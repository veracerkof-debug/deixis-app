package app.deixis.core

import app.deixis.diag.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Сопряжение: приёмник показывает PIN, источник вводит его один раз и получает постоянный токен.
 * После пяти неверных PIN код меняется, а новые попытки с того же адреса не принимаются какое-то время (30 с,
 * дальше вдвое дольше, до 10 мин) — так четырёхзначный PIN не подобрать перебором из той же сети. Пауза — для
 * каждого адреса своя: чужое устройство, перебирающее PIN, не закрывает сопряжение настоящему пульту.
 * Этот же компьютер (loopback) паузы не получает.
 */
class Pairing(
    private val tokens: TokenStore,
    private val random: SecureRandom = SecureRandom(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Где хранится политика доступа (режим и свой PIN); null — только в памяти. */
    private val policyFile: File? = null,
) {

    /** Кто и как может подключиться к этому экрану: см. [AccessPolicy]. */
    @Volatile
    var policy: AccessPolicy = loadPolicy()
        private set

    @Volatile
    var pin: String = policy.fixedPin ?: newPin()
        private set

    /** Токен, выданный по ключу экосистемы: вход «своих» устройств не ждёт «Разрешить» оператора. */
    @Volatile var lastEco: String? = null
        private set

    /** Токен, выданный по коду учителя ([redeemAdminCode]): сам оператор вошёл со второго устройства, «Разрешить» не ждёт. */
    @Volatile var lastAdmin: String? = null
        private set

    /** Токен, выданный по приглашению гостя ([redeemGuestInvite]): оператор сам позвал докладчика, «Разрешить» не ждёт. */
    @Volatile var lastInvite: String? = null
        private set

    /** Токены, выданные без ожидания «Разрешить» (ключ экосистемы, код администратора, приглашение гостя): последние несколько, под замком. */
    private val approvalFree = LinkedHashSet<String>()

    private fun markApprovalFree(token: String) {
        approvalFree.add(token)
        while (approvalFree.size > MAX_APPROVAL_FREE) approvalFree.remove(approvalFree.first())
    }

    /** Токен выдан по ключу экосистемы, коду администратора или приглашению: «Разрешить» оператора не ждёт. Читается под замком, как и выдаётся. */
    @Synchronized
    fun skipsApproval(token: String): Boolean = token in approvalFree

    /** Одноразовые приглашения гостя («приглашённый докладчик»): двенадцать цифр и срок; действующих сразу несколько. */
    private val guestInvites = mutableListOf<AdminCodeState>()

    /**
     * Выдаёт приглашение приглашённому докладчику: одноразовая ссылка (QR) на [ttlMs] (по умолчанию [GUEST_INVITE_TTL_MS], часы).
     * Вход по ней даёт токен гостя ([isGuest]): показывает и шлёт файлы, но не управляет экраном; токен гаснет в тот же срок
     * ([PairedSender.expiresAt]), а не через 90 дней. Само приглашение гаснет после первого входа.
     */
    @Synchronized
    fun issueGuestInvite(ttlMs: Long = GUEST_INVITE_TTL_MS): IssuedAdminCode {
        val now = clock()
        guestInvites.removeAll { now > it.expiresAt }
        while (guestInvites.size >= MAX_GUEST_INVITES) guestInvites.removeAt(0)
        val code = (0 until GUEST_CODE_LENGTH).joinToString("") { random.nextInt(10).toString() }
        val until = now + ttlMs.coerceIn(GUEST_INVITE_MIN_MS, GUEST_INVITE_MAX_MS)
        guestInvites += AdminCodeState(code, until)
        Log.i(Log.Tag.PAIR, "Выдано приглашение гостя (до ${(until - now) / 60_000} мин)")
        return IssuedAdminCode(code, until)
    }

    @Synchronized
    fun guestInvitesActive(): Int = guestInvites.count { clock() <= it.expiresAt }

    /** Отозвать все выданные приглашения гостя и войти по ним уже нельзя; уже вошедшие гости остаются до своего срока. */
    @Synchronized
    fun revokeGuestInvites() { guestInvites.clear() }

    /** [text] содержит действующее приглашение гостя: такой текст нельзя выводить в зал. */
    @Synchronized
    fun leaksGuestInvite(text: String): Boolean = guestInvites.any { clock() <= it.expiresAt && text.contains(it.code) }

    /**
     * Вход по приглашению: токен гостя (не администратора, не Dev) со сроком, равным сроку приглашения.
     * Просроченное и повторное отклоняется; неверные коды считаются, как неверные PIN.
     */
    @Synchronized
    fun redeemGuestInvite(code: String, sender: String, from: String? = null, secure: Boolean = false): Result {
        val now = clock()
        val local = from == null || from in LOOPBACK_ADDRESSES
        val a = if (local) null else { if (from!! !in attempts) trimAttempts(); attempts.getOrPut(from) { Attempts() } }
        if (a != null && (now < a.lockedUntil || now < globalLockedUntil)) return Result.Denied(DenyReason.TOO_MANY_ATTEMPTS)
        guestInvites.removeAll { now > it.expiresAt }
        val live = guestInvites.firstOrNull { constantTimeEquals(code, it.code) }
        if (live == null) {
            if (a != null) {
                a.failures++
                if (noteGlobalFailure(now) || a.failures >= MAX_FAILURES) {
                    a.failures = 0
                    a.lockedUntil = now + a.lockMs
                    a.lockMs = (a.lockMs * 2).coerceAtMost(LOCK_MAX_MS)
                    Log.w(Log.Tag.PAIR, "Приглашение гостя: $MAX_FAILURES неверных подряд с $from, пауза")
                    return Result.Denied(DenyReason.TOO_MANY_ATTEMPTS)
                }
            }
            Log.w(Log.Tag.PAIR, "Приглашение гостя отклонено: «$sender»${from?.let { ", адрес $it" }.orEmpty()}")
            return Result.Denied(DenyReason.WRONG_PIN)
        }
        guestInvites.remove(live)
        val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        tokens.add(PairedSender(token, sender, now, secure, guest = true, dev = false, expiresAt = live.expiresAt))
        lastInvite = token
        markApprovalFree(token)
        from?.let { attempts.remove(it) }
        Log.i(Log.Tag.PAIR, "Вход гостя по приглашению: «$sender»${from?.let { ", адрес $it" }.orEmpty()}")
        return Result.Ok(token)
    }

    /** Одноразовый код входа администратором: десять цифр и срок. Один действующий за раз. */
    private class AdminCodeState(val code: String, val expiresAt: Long)
    private var adminCode: AdminCodeState? = null

    /**
     * Выдаёт код входа администратором (учитель со второго устройства). Прежний код гаснет. Код живёт [ADMIN_CODE_TTL_MS]
     * и гаснет после первого входа. Его знает только оператор, показывает его только пульт, в зал он не попадает.
     */
    @Synchronized
    fun issueAdminCode(): IssuedAdminCode {
        val code = (0 until ADMIN_CODE_LENGTH).joinToString("") { random.nextInt(10).toString() }
        val until = clock() + ADMIN_CODE_TTL_MS
        adminCode = AdminCodeState(code, until)
        Log.i(Log.Tag.PAIR, "Выдан одноразовый код входа администратором (на ${ADMIN_CODE_TTL_MS / 60_000} мин)")
        return IssuedAdminCode(code, until)
    }

    /** Код входа администратором ещё действует (для проверки и экрана оператора; сам код не отдаёт). */
    @Synchronized
    fun adminCodeActive(): Boolean = adminCode?.let { clock() <= it.expiresAt } == true

    /** Отозвать выданный код, не дожидаясь срока. */
    @Synchronized
    fun revokeAdminCode() { adminCode = null }

    /** [text] содержит действующий код администратора: такой текст нельзя выводить в зал. */
    @Synchronized
    fun leaksAdminCode(text: String): Boolean = adminCode?.let { text.contains(it.code) } == true

    /**
     * Вход по коду администратора: даёт настоящий токен администратора (не гостя) даже на «открытом» экране.
     * Просроченный и повторный код отклоняется; код после входа гаснет. Неверные коды считаются, как неверные PIN:
     * после пяти с одного адреса — пауза.
     */
    @Synchronized
    fun redeemAdminCode(code: String, sender: String, from: String? = null, secure: Boolean = false): Result {
        val now = clock()
        val local = from == null || from in LOOPBACK_ADDRESSES
        val a = if (local) null else { if (from!! !in attempts) trimAttempts(); attempts.getOrPut(from) { Attempts() } }
        if (a != null && (now < a.lockedUntil || now < globalLockedUntil)) return Result.Denied(DenyReason.TOO_MANY_ATTEMPTS)
        val live = adminCode?.takeIf { now <= it.expiresAt }
        if (adminCode != null && live == null) adminCode = null
        if (live == null || !constantTimeEquals(code, live.code)) {
            if (a != null) {
                a.failures++
                if (noteGlobalFailure(now) || a.failures >= MAX_FAILURES) {
                    a.failures = 0
                    a.lockedUntil = now + a.lockMs
                    a.lockMs = (a.lockMs * 2).coerceAtMost(LOCK_MAX_MS)
                    Log.w(Log.Tag.PAIR, "Код администратора: $MAX_FAILURES неверных подряд с $from, пауза")
                    return Result.Denied(DenyReason.TOO_MANY_ATTEMPTS)
                }
            }
            Log.w(Log.Tag.PAIR, "Код администратора отклонён: «$sender»${from?.let { ", адрес $it" }.orEmpty()}")
            return Result.Denied(DenyReason.WRONG_PIN)
        }
        adminCode = null
        val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        tokens.add(PairedSender(token, sender, now, secure, guest = false, dev = false))
        lastAdmin = token
        markApprovalFree(token)
        from?.let { attempts.remove(it) }
        Log.i(Log.Tag.PAIR, "Вход администратором по одноразовому коду: «$sender»${from?.let { ", адрес $it" }.orEmpty()}")
        return Result.Ok(token)
    }

    /** Меняет режим и свой PIN (4–8 цифр; null — PIN каждый раз новый). Неверный PIN отклоняется. */
    @Synchronized
    fun setPolicy(p: AccessPolicy): Boolean {
        val fixed = p.fixedPin?.takeIf { it.isNotEmpty() }
        if (fixed != null && !FIXED_PIN.matches(fixed)) return false
        val eco = p.ecosystemKey?.takeIf { Ecosystem.valid(it) }
        val next = AccessPolicy(p.mode, fixed, eco)
        // Ужесточение режима не оставляет ранее выданных токенов: каждому придётся войти по новым правилам.
        if (next.mode == AccessMode.PIN_ALWAYS && policy.mode != AccessMode.PIN_ALWAYS) forgetAll()
        policy = next
        policyFile?.let { tryWriteDurably(it, DeixisJson.encodeToString(AccessPolicy.serializer(), next), "политика доступа") }
        if (fixed != null) { pin = fixed; onPinChanged(pin) } else rotate()
        return true
    }

    private fun loadPolicy(): AccessPolicy =
        policyFile?.let { f -> readDurably(f, "политика доступа") { DeixisJson.decodeFromString(AccessPolicy.serializer(), it) } } ?: AccessPolicy()

    /** Попытки одного адреса: сколько ошибок подряд, до какого времени закрыт, следующая пауза. */
    private class Attempts(var failures: Int = 0, var lockedUntil: Long = 0L, var lockMs: Long = LOCK_FIRST_MS)
    private val attempts = LinkedHashMap<String, Attempts>()

    /** Код этого экрана (`ReceiverInfo.id`): подпись входа Dev вида `dev2:` годится только на нём. Пусто — такие подписи не принимаются, остаётся прежний вид. */
    @Volatile var screenId: String = ""

    /** Подписи входа Dev, уже принятые: повтор подслушанной подписи не пускает. */
    private val devReplay = DevAuth.Replay()

    /** Вызывается при смене PIN, чтобы экран приёмника показал новый. */
    var onPinChanged: (String) -> Unit = {}

    @Synchronized
    fun pair(pin: String, sender: String, from: String? = null, secure: Boolean = false, edition: String = ""): Result {
        // Двенадцать цифр — приглашение гостя (докладчика): токен гостя со сроком.
        if (pin.length == GUEST_CODE_LENGTH && pin.all { it in '0'..'9' }) return redeemGuestInvite(pin, sender, from, secure)
        // Десять цифр — код входа администратором из QR учителя: свой путь, свой срок, права не гостя.
        if (pin.length == ADMIN_CODE_LENGTH && pin.all { it in '0'..'9' }) return redeemAdminCode(pin, sender, from, secure)
        val now = clock()
        val local = from == null || from in LOOPBACK_ADDRESSES
        val a = if (local) null else { if (from!! !in attempts) trimAttempts(); attempts.getOrPut(from) { Attempts() } }
        // Администратор: подпись закрытым ключом автора — вход без PIN и без счётчика попыток, права Dev.
        val admin = edition == DEV_EDITION && DevAuth.verify(sender, pin, now, screenId = screenId, replay = devReplay)
        if (a != null && !admin && (now < a.lockedUntil || now < globalLockedUntil)) { Log.w(Log.Tag.PAIR, "Сопряжение отклонено: пауза после неверных PIN, адрес $from"); return Result.Denied(DenyReason.TOO_MANY_ATTEMPTS) }
        val open = policy.mode == AccessMode.OPEN
        val eco = policy.ecosystemKey?.let { Ecosystem.verify(it, sender, pin, now) } == true
        if (!open && !eco && !admin && !constantTimeEquals(pin, this.pin)) {
            if (a == null) { Log.w(Log.Tag.PAIR, "Сопряжение отклонено: неверный PIN, «$sender»"); return Result.Denied(DenyReason.WRONG_PIN) }
            a.failures++
            if (noteGlobalFailure(now) || a.failures >= MAX_FAILURES) {
                rotate()
                a.failures = 0
                a.lockedUntil = now + a.lockMs
                a.lockMs = (a.lockMs * 2).coerceAtMost(LOCK_MAX_MS)
                Log.w(Log.Tag.PAIR, "Сопряжение: $MAX_FAILURES неверных PIN подряд с $from, PIN сменён, пауза")
                return Result.Denied(DenyReason.TOO_MANY_ATTEMPTS)
            }
            Log.w(Log.Tag.PAIR, "Сопряжение отклонено: неверный PIN (${a.failures} из $MAX_FAILURES), «$sender», адрес $from")
            return Result.Denied(DenyReason.WRONG_PIN)
        }
        val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val guest = open && !eco && !admin && !constantTimeEquals(pin, this.pin)
        // Deixis Dev — инструмент разработчика, он управляет всеми версиями по умолчанию: права Dev получает тот, кто объявил
        // Dev и доказал доступ (ключ экосистемы или верный PIN экрана). Гость открытого экрана без PIN прав Dev не получает.
        val dev = edition == DEV_EDITION && !guest
        tokens.add(PairedSender(token, sender, now, secure, guest = guest, dev = dev))
        Log.i(Log.Tag.PAIR, "Сопряжение выдано: «$sender»${from?.let { ", адрес $it" }.orEmpty()}${if (eco) ", по ключу экосистемы" else ""}${if (admin) ", администратор по подписи автора" else ""}${if (guest) ", гость" else ""}${if (dev) ", права Dev" else ""}${if (edition == DEV_EDITION && !dev) " (гость открытого экрана: права Dev не выданы)" else ""}")
        if (eco) { lastEco = token; markApprovalFree(token) }
        from?.let { attempts.remove(it) }
        if (!eco && !admin) rotate()
        return Result.Ok(token)
    }

    /** Время неверных попыток со всех адресов за последние [GLOBAL_WINDOW_MS]: перебор с множества адресов не обходит паузу по адресу. */
    private val globalFailures = ArrayDeque<Long>()
    private var globalLockedUntil = 0L

    /**
     * Записывает неверную попытку (не с этого устройства). Набралось [GLOBAL_MAX_FAILURES] за окно — общая пауза
     * [GLOBAL_LOCK_MS] для всех адресов и PIN меняется; true. Обычный ввод (пара ошибок мимо) пауз не вызывает.
     */
    private fun noteGlobalFailure(now: Long): Boolean {
        globalFailures.addLast(now)
        while (globalFailures.isNotEmpty() && now - globalFailures.first() > GLOBAL_WINDOW_MS) globalFailures.removeFirst()
        if (globalFailures.size < GLOBAL_MAX_FAILURES) return false
        globalFailures.clear()
        globalLockedUntil = now + GLOBAL_LOCK_MS
        Log.w(Log.Tag.PAIR, "Неверных PIN со всех адресов: $GLOBAL_MAX_FAILURES за ${GLOBAL_WINDOW_MS / 60_000} мин, общая пауза ${GLOBAL_LOCK_MS / 1000} с, PIN сменён")
        rotate()
        return true
    }

    private fun trimAttempts() {
        while (attempts.size >= MAX_TRACKED) attempts.remove(attempts.keys.first())
    }

    /**
     * Токен действителен. [secure] — запрос пришёл по шифрованному каналу. Токен, однажды прошедший по нему,
     * по открытому HTTP больше не принимается: его нельзя подсмотреть в сети и нельзя «откатить» пульт на HTTP.
     */
    fun isValid(token: String?, secure: Boolean = false): Boolean {
        if (token == null) return false
        val s = tokens.all().firstOrNull { constantTimeEquals(it.token, token) } ?: return false
        val now = clock()
        // Токен живёт TOKEN_TTL_MS после последнего использования: утёкший и забытый ключ от экрана перестаёт работать.
        if (now - maxOf(s.pairedAt, s.usedAt) > TOKEN_TTL_MS) {
            tokens.remove(s.token)
            return false
        }
        if (s.expiresAt > 0 && now > s.expiresAt) {
            tokens.remove(s.token)
            return false
        }
        if (s.secure && !secure) return false
        // Метка использования и «ходит по шифрованному» — одной атомарной правкой: токен ни на миг не исчезает из списка.
        val touch = now - s.usedAt > TOUCH_EVERY_MS
        val mark = secure && !s.secure
        if (touch || mark) tokens.update(s.token) { it.copy(usedAt = if (touch) now else it.usedAt, secure = it.secure || mark) }
        return true
    }

    fun senders(): List<PairedSender> = tokens.all()

    /** Токен выдан «открытым экраном» без PIN: такой пульт показывает, но не управляет экраном (память, обновление, доступ). */
    fun isGuest(token: String?): Boolean = token != null && tokens.all().firstOrNull { constantTimeEquals(it.token, token) }?.guest == true

    /** Токен Deixis Dev: выдан по ключу экосистемы устройству, объявившему себя Dev. Только такой токен открывает `/api/dev/…`. */
    fun isDev(token: String?): Boolean = token != null && tokens.all().firstOrNull { constantTimeEquals(it.token, token) }?.dev == true

    fun forget(token: String) = tokens.remove(token)

    /** Забыть все сопряжения: каждому пульту придётся ввести PIN заново. */
    fun forgetAll() = tokens.all().forEach { tokens.remove(it.token) }

    @Synchronized
    private fun rotate() {
        // Свой PIN оператора не меняется после входа; перебор по-прежнему закрывает пауза по адресу.
        pin = policy.fixedPin ?: newPin()
        onPinChanged(pin)
    }

    private fun newPin() = (random.nextInt(9000) + 1000).toString()

    sealed interface Result {
        data class Ok(val token: String) : Result
        data class Denied(val reason: DenyReason) : Result
    }

    companion object {
        const val MAX_FAILURES = 5
        const val LOCK_FIRST_MS = 30_000L
        const val LOCK_MAX_MS = 10 * 60_000L
        /** Срок жизни токена без использования: 90 дней. */
        const val TOKEN_TTL_MS = 90L * 24 * 60 * 60_000L
        /** Метка использования обновляется не чаще раза в сутки, чтобы не писать файл на каждый запрос. */
        private const val TOUCH_EVERY_MS = 24L * 60 * 60_000L
        /** Сколько адресов помнится: старые забываются, память не растёт от перебора адресов. */
        private const val MAX_TRACKED = 256
        private const val MAX_APPROVAL_FREE = 32
        /** Общий счётчик неверных кодов со всех адресов: столько за окно — общая пауза и новый PIN. */
        const val GLOBAL_MAX_FAILURES = 20
        const val GLOBAL_WINDOW_MS = 10L * 60_000L
        const val GLOBAL_LOCK_MS = 2L * 60_000L
        /** Как Deixis Dev называет себя в запросе сопряжения ([app.deixis.phone.Edition.DEV] — `dev`). */
        const val DEV_EDITION = "dev"
        /** Код входа администратором: десять цифр (PIN — 4–8, не пересекается). */
        const val ADMIN_CODE_LENGTH = 10
        /** Срок кода входа администратором: 5 минут. */
        const val ADMIN_CODE_TTL_MS = 5L * 60_000L
        /** Приглашение гостя: двенадцать цифр (не пересекается с PIN 4–8 и кодом администратора 10). */
        const val GUEST_CODE_LENGTH = 12
        /** Срок приглашения и токена гостя по умолчанию: 4 часа; можно от 5 минут до суток. */
        const val GUEST_INVITE_TTL_MS = 4L * 60 * 60_000L
        const val GUEST_INVITE_MIN_MS = 5L * 60_000L
        const val GUEST_INVITE_MAX_MS = 24L * 60 * 60_000L
        /** Сколько приглашений действует одновременно: старейшее гаснет. */
        private const val MAX_GUEST_INVITES = 16
        private val FIXED_PIN = Regex("[0-9]{4,8}")
        private val LOOPBACK_ADDRESSES = setOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "localhost")
    }
}

/** Выданный код администратора и когда он гаснет (миллисекунды с 1970). */
data class IssuedAdminCode(val code: String, val expiresAt: Long)

@Serializable
data class PairedSender(
    val token: String,
    val sender: String,
    val pairedAt: Long,
    /** Токен получен или уже использован по шифрованному каналу: по открытому HTTP он больше не принимается. */
    val secure: Boolean = false,
    /** Когда токен использовали в последний раз (0 — ни разу после сопряжения). */
    val usedAt: Long = 0L,
    /** Вошёл на «открытый экран» без PIN: только показ ([Pairing.isGuest]). */
    val guest: Boolean = false,
    /** Deixis Dev с проверенным ключом экосистемы: исключительные права администратора-разработчика ([Pairing.isDev]). */
    val dev: Boolean = false,
    /** Токен гостя по приглашению ([Pairing.issueGuestInvite]) гаснет в этот момент (мс с 1970); 0 — без срока (обычные 90 дней). */
    val expiresAt: Long = 0L,
)

interface TokenStore {
    fun all(): List<PairedSender>
    fun add(sender: PairedSender)
    fun remove(token: String)

    /**
     * Меняет запись токена на месте одной операцией (под замком хранилища): читатели видят либо прежнюю, либо новую запись,
     * токен ни на миг не пропадает. Нет такого токена — ничего.
     */
    fun update(token: String, change: (PairedSender) -> PairedSender)

    /** Токен ходит только по шифрованному каналу. */
    fun markSecure(token: String) = update(token) { if (it.secure) it else it.copy(secure = true) }

    /** Запоминает время последнего использования токена. */
    fun touch(token: String, now: Long) = update(token) { it.copy(usedAt = now) }
}

class MemoryTokenStore : TokenStore {
    private val list = mutableListOf<PairedSender>()
    @Synchronized override fun all() = list.toList()
    @Synchronized override fun add(sender: PairedSender) { list += sender }
    @Synchronized override fun remove(token: String) { list.removeAll { it.token == token } }
    @Synchronized override fun update(token: String, change: (PairedSender) -> PairedSender) {
        val i = list.indexOfFirst { it.token == token }
        if (i >= 0) list[i] = change(list[i])
    }
}

/** Токены сопряжённых источников в JSON-файле. Запись надёжная ([writeDurably]); нечитаемый файл откладывается в `.bad`, а не пропадает молча. */
class FileTokenStore(private val file: File) : TokenStore {
    private val serializer = ListSerializer(PairedSender.serializer())
    private var cache: MutableList<PairedSender> = load()

    @Synchronized override fun all() = cache.toList()
    @Synchronized override fun add(sender: PairedSender) { cache += sender; save() }
    @Synchronized override fun remove(token: String) { cache.removeAll { it.token == token }; save() }
    @Synchronized override fun update(token: String, change: (PairedSender) -> PairedSender) {
        val i = cache.indexOfFirst { it.token == token }
        if (i < 0) return
        cache[i] = change(cache[i])
        save()
    }

    private fun load(): MutableList<PairedSender> =
        readDurably(file, "сопряжённые пульты") { DeixisJson.decodeFromString(serializer, it).toMutableList() } ?: mutableListOf()

    private fun save() {
        if (!tryWriteDurably(file, DeixisJson.encodeToString(serializer, cache), "сопряжённые пульты")) return
        // Токены читает только владелец (на компьютере; на Android папка приложения и так закрыта), как ключ TLS.
        runCatching { file.setReadable(false, false); file.setReadable(true, true) }
    }
}

private fun constantTimeEquals(a: String, b: String): Boolean =
    MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

/**
 * Как экран пускает новые устройства. [PIN_ONCE] — PIN один раз, дальше устройство помнится; [PIN_ALWAYS] — PIN при каждом
 * подключении (устройство не запоминается); [OPEN] — без PIN: подключиться и показывать может любой, кто видит экран в сети
 * (данных экрана он не получает). Новое устройство по-прежнему может ждать «Разрешить» оператора ([Peers]), кроме [OPEN].
 */
@Serializable
enum class AccessMode { PIN_ONCE, PIN_ALWAYS, OPEN }

/** Политика доступа экрана; [fixedPin] — PIN, который поставил оператор (4–8 цифр), иначе код новый после каждого входа. */
@Serializable
data class AccessPolicy(
    val mode: AccessMode = AccessMode.PIN_ONCE,
    val fixedPin: String? = null,
    /** Ключ экосистемы «моих устройств»: устройства с ним входят без PIN ([Ecosystem]). */
    val ecosystemKey: String? = null,
)
