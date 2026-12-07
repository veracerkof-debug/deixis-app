package app.deixis.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Файл для отправки: телефон отдаёт его из своего хранилища, компьютер — с диска. */
interface UploadSource {
    val name: String
    val size: Long
    val mime: String
    fun open(): InputStream
}

sealed interface Connection {
    data object Idle : Connection
    data object Connecting : Connection
    data class Connected(val receiver: ReceiverInfo) : Connection
    data class Lost(val reason: String) : Connection
    data class Denied(val reason: DenyReason) : Connection
}

/**
 * Экран отказался принять файл (не совпал размер или хэш, нет места): повторять то же бессмысленно. [noSpace] — отказ из-за
 * места, а не из-за самого файла: хэш пересчитывать не нужно.
 */
class UploadRejectedException(message: String, val noSpace: Boolean = false) : IOException(message)

class PairingException(val reason: DenyReason) : Exception("Сопряжение отклонено: $reason")

/**
 * Связь источника с одним приёмником. Держит управляющий канал, сама переподключается
 * с нарастающей паузой и передаёт файлы с докачкой.
 */
class SenderClient(
    host: String,
    port: Int,
    private val senderName: String,
    private val scope: CoroutineScope,
    tlsPort: Int = 0,
    fingerprint: String? = null,
) {
    /** Адрес экрана; меняется [relocate], когда экран получил другой IP (Wi-Fi, точка доступа). */
    @Volatile var host: String = host
        private set
    @Volatile var port: Int = port
        private set

    /**
     * Шифрованный вход экрана и отпечаток его сертификата (TlsIdentity). Известен — вся связь идёт по TLS
     * с проверкой отпечатка и на открытый HTTP уже не откатывается. Неизвестен (старое сопряжение) — пульт
     * узнаёт его у экрана и запоминает ([onPinned]); дальше — только по TLS.
     */
    @Volatile var tlsPort: Int = tlsPort
        private set
    @Volatile var fingerprint: String? = fingerprint?.takeIf { it.isNotEmpty() }
        private set

    /** Версия этой программы (`dev` — Deixis Dev): уходит в запросе сопряжения; права она даёт только вместе с ключом экосистемы. */
    @Volatile var edition: String = ""

    /** Отпечаток экрана узнан впервые: пульт запоминает его рядом с токеном. */
    @Volatile var onPinned: (tlsPort: Int, fingerprint: String) -> Unit = { _, _ -> }

    private val secure: Boolean get() = fingerprint != null && tlsPort > 0
    private fun base() = if (secure) "https://$host:$tlsPort" else "http://$host:$port"
    private fun wsBase() = if (secure) "wss://$host:$tlsPort" else "ws://$host:$port"

    @Volatile private var http = client(this.fingerprint)

    private fun client(fp: String?) = HttpClient(CIO) {
        install(WebSockets)
        install(HttpTimeout) {
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 30_000
        }
        if (fp != null) engine { https { trustManager = PinnedTrustManager(fp) } }
    }

    /** Замок для полей адреса и отпечатка: [relocate], [trust], [adopt] и цикл связи работают из разных потоков. */
    private val lock = Any()

    /**
     * Экран тот же, а адрес другой (сменился IP): дальнейшие попытки идут на новый адрес. Пока связь есть, ничего не меняется;
     * потеряна — повтор запускается сразу, не дожидаясь паузы. Отказ «по адресу другой сертификат» ([Connection.Denied] с
     * UNTRUSTED_SCREEN) на новом адресе тоже снимается: подключение начинается заново, а отпечаток всё равно не пустит чужого.
     * Без запомненного отпечатка адрес не меняется: проверить, что там тот же экран, нечем, а токен ушёл бы тому, кто назвался
     * тем же id. Вызывать можно из любого потока. Возвращает true, если адрес сменился.
     */
    fun relocate(host: String, port: Int): Boolean {
        val restart: String?
        synchronized(lock) {
            if (sameDevice || host.isEmpty() || port <= 0 || (host == this.host && port == this.port)) return false
            if (!secure) return false
            val c = _connection.value
            if (c is Connection.Connected) return false
            // Отказ по другой причине (токен не принят и т. п.) новый адрес не лечит.
            if (c is Connection.Denied && c.reason != DenyReason.UNTRUSTED_SCREEN) return false
            app.deixis.diag.Log.i(app.deixis.diag.Log.Tag.CONN, "Экран перешёл на другой адрес: ${this.host}:${this.port} → $host:$port")
            this.host = host
            this.port = port
            restart = token?.takeIf { loop != null }
        }
        restart?.let { connect(it) }
        return true
    }

    /** Запомненный ранее отпечаток экрана: связь сразу по шифрованному каналу (до [pair] или [connect]). */
    fun trust(tlsPort: Int, fingerprint: String) {
        val old: HttpClient
        synchronized(lock) {
            if (secure || tlsPort <= 0 || fingerprint.length != FINGERPRINT_LENGTH) return
            this.tlsPort = tlsPort
            this.fingerprint = fingerprint
            old = http
            http = client(fingerprint)
        }
        old.close()
    }

    /**
     * Экран сообщил свой шифрованный вход: связь переходит на него. Отпечаток, раз запомненный, не меняется:
     * другой сертификат по тому же адресу — это другое устройство.
     */
    private fun adopt(info: ReceiverInfo) {
        if (secure || info.tlsPort <= 0 || info.fingerprint.length != FINGERPRINT_LENGTH) return
        // Экран на этом же устройстве (пульт компьютера): связь не выходит в сеть, шифровать нечего.
        // Шифрованный вход пометил бы токен «только по шифрованному каналу», и экран перестал бы считать
        // пульт «этим компьютером» (и пускать по нему повторный запуск программы).
        if (sameDevice) return
        val old: HttpClient
        synchronized(lock) {
            if (secure) return
            tlsPort = info.tlsPort
            fingerprint = info.fingerprint
            old = http
            http = client(info.fingerprint)
        }
        scope.launch { delay(OLD_CLIENT_GRACE_MS); old.close() }
        onPinned(info.tlsPort, info.fingerprint)
    }

    /**
     * Шифрованный порт экрана мог смениться (перезапуск, порт занят — экран берёт свободный), а запомненный остался прежним:
     * тогда «соединение отклонено» навсегда, пока человек не сопряжёт экран заново. Открытый порт экрана отвечает на `/info`:
     * если отпечаток тот же (то же устройство), берём новый порт и запоминаем его. Чужой отпечаток не принимается.
     */
    private suspend fun refreshTlsPort() {
        val fp = fingerprint ?: return
        if (tlsPort <= 0) return
        val info = runCatching {
            val r = http.get("http://$host:$port/info")
            if (r.status != HttpStatusCode.OK) null else DeixisJson.decodeFromString(ReceiverInfo.serializer(), r.bodyAsText())
        }.getOrNull() ?: return
        if (info.fingerprint != fp || info.tlsPort <= 0 || info.tlsPort == tlsPort) return
        app.deixis.diag.Log.i(app.deixis.diag.Log.Tag.CONN, "Шифрованный порт экрана $host сменился: $tlsPort → ${info.tlsPort}")
        tlsPort = info.tlsPort
        onPinned(info.tlsPort, fp)
    }

    private val _connection = MutableStateFlow<Connection>(Connection.Idle)
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    private val _state = MutableStateFlow<ReceiverState?>(null)
    /** Состояние приёмника, как он его прислал. */
    val state: StateFlow<ReceiverState?> = _state.asStateFlow()
    private val _latency = MutableStateFlow<Int?>(null)
    /** Отклик экрана, мс (сглаженный): по нему видно, слабая ли связь. null — пока не измерен или связи нет. */
    val latency: StateFlow<Int?> = _latency.asStateFlow()

    private val _errors = MutableSharedFlow<ErrorMsg>(extraBufferCapacity = 16)
    val errors: SharedFlow<ErrorMsg> = _errors.asSharedFlow()

    @Volatile
    var token: String? = null
        private set

    /**
     * Этот пульт подтверждает подключения к экрану: после входа экран шлёт ему, кто ждёт «Разрешить»
     * и кто на связи ([peers]). Пересылка показа между экранами этого не включает.
     */
    @Volatile var approver: Boolean = false

    /** Экран на этом же устройстве (пульт компьютера по 127.0.0.1): связь остаётся без шифрования. */
    @Volatile var sameDevice: Boolean = false

    private val _peers = MutableStateFlow<PeersState?>(null)
    /** Кто подключён к экрану и кто ждёт подтверждения; null — экран не прислал (нет связи, старая версия). */
    val peers: StateFlow<PeersState?> = _peers.asStateFlow()

    /** Пустить или нет устройство, которое ждёт подтверждения. */
    fun answer(id: String, allow: Boolean) = send(ConnectAnswer(id, allow))

    /** Отключить пульт и забыть его: вернуться он сможет только по PIN и с подтверждением. */
    fun kick(id: String) = send(Kick(id))

    private val _viewKey = MutableStateFlow<String?>(null)
    /** Ключ страницы для зрителей этого приёмника; null, пока нет связи или приёмник старой версии. */
    val viewKey: StateFlow<String?> = _viewKey.asStateFlow()

    @Volatile
    private var receiverId: String? = null

    /** Ссылка для зрителей по IP-адресу (её показывает QR-код на телефоне). */
    fun viewUrl(): String? = _viewKey.value?.let { "http://$host:$port/view?k=$it" }

    /** Та же ссылка по имени в локальной сети (deixis-ab12.local): работает, даже если у приёмника сменился IP. */
    fun viewLocalUrl(): String? {
        val key = _viewKey.value ?: return null
        val id = receiverId ?: return null
        return "http://${localHostName(id)}.local:$port/view?k=$key"
    }

    @Volatile private var loop: Job? = null
    @Volatile private var outbox = Channel<Sent>(Channel.BUFFERED)

    /** Команда в очереди пульта: [writtenAt] — когда она целиком ушла в сокет (0 — ещё нет). */
    private class Sent(val msg: Msg) { @Volatile var writtenAt = 0L }

    /** Отправленное, о чём экран ещё не подтвердил ответом на проверку связи ([Pong] на ping, посланный позже). Под [pendingLock]. */
    private val unconfirmed = ArrayList<Sent>()
    private val pendingLock = Any()
    /** Команды, которые не дошли до экрана при последнем обрыве: забирает [takeUndelivered]. */
    private var undelivered = emptyList<Msg>()
    /** Сколько раз подряд экран ответил «токен не знаю»: сопряжение считается потерянным только со второго ответа. */
    @Volatile private var unknownStrikes = 0

    /** Первое подключение: PIN с экрана приёмника. Возвращает токен для следующих подключений. */
    /** [onAwaiting] — PIN верный, экран ждёт «Разрешить» у своего оператора (до минуты). */
    suspend fun pair(pin: String, onAwaiting: () -> Unit = {}): String {
        // Шифрованный вход экрана — до PIN: тогда PIN и токен не видны в сети.
        if (!secure) runCatching { info() }.getOrNull()?.let(::adopt) else refreshTlsPort()
        var result: Result<String>? = null
        try {
            pairSession(pin, onAwaiting) { result = it }
        } catch (e: Exception) {
            if (e.isUntrusted()) throw PairingException(DenyReason.UNTRUSTED_SCREEN)
            throw e
        }
        val t = result!!.getOrThrow()
        token = t
        return t
    }

    private suspend fun pairSession(pin: String, onAwaiting: () -> Unit, done: (Result<String>) -> Unit) {
        http.webSocket(urlString = "${wsBase()}/ws") {
            send(Frame.Text(PairRequest(PROTOCOL_VERSION, senderName, pin, edition).encode()))
            suspend fun next(ms: Long) = withTimeoutOrNull(ms) { (incoming.receiveCatching().getOrNull() as? Frame.Text)?.readText()?.let(::decodeMsg) }
            // Без ответа за 10 с — обычная ошибка связи, а не отмена (иначе её проглотил бы обработчик отмены выше).
            var reply = next(10_000)
            // Экран ждёт решения оператора: ответ придёт, когда тот нажмёт «Разрешить» или «Отклонить».
            if (reply is AwaitingApproval) { onAwaiting(); reply = next(reply.timeoutMs + 10_000) }
            done(when (reply) {
                is Paired -> Result.success(reply.token)
                is Denied -> Result.failure(PairingException(reply.reason))
                else -> Result.failure(IOException("Неожиданный ответ приёмника"))
            })
        }
    }

    @Volatile private var settled: kotlin.reflect.KClass<out Connection>? = null

    /** Смена состояния связи; в журнал — только переход между устойчивыми состояниями (повторные попытки при обрыве его не засоряют). */
    private fun conn(next: Connection) {
        // Связь не работает: что ушло без подтверждения — недоставлено; собирается до того, как пульт увидит новое состояние
        // (и ещё раз после: команда могла проскочить в окно между проверкой и сменой состояния).
        val down = next is Connection.Lost || next is Connection.Denied
        if (down) collectUndelivered()
        _connection.value = next
        if (down) collectUndelivered()
        if (next is Connection.Connecting || next is Connection.Idle) { if (next is Connection.Idle) settled = null; return }
        if (settled == next::class) return
        settled = next::class
        val to = "$host:$port"
        when (next) {
            is Connection.Connected -> app.deixis.diag.Log.i(app.deixis.diag.Log.Tag.CONN, "Связь с экраном $to установлена")
            is Connection.Denied -> app.deixis.diag.Log.w(app.deixis.diag.Log.Tag.CONN, "Экран $to не пустил: ${next.reason}")
            is Connection.Lost -> app.deixis.diag.Log.w(app.deixis.diag.Log.Tag.CONN, "Связь с экраном $to потеряна: ${next.reason}")
            else -> Unit
        }
    }

    /** Подключается по токену и держит связь, пока не вызван [close]. */
    fun connect(token: String) {
        synchronized(lock) { startLoop(token) }
    }

    private fun startLoop(token: String) {
        this.token = token
        loop?.cancel()
        unknownStrikes = 0
        loop = scope.launch {
            var pause = 500L
            while (isActive) {
                // Своя очередь на каждую сессию: команды, застрявшие в оборванной, не приходят потом
                // в новую — в зал не возвращается слайд, который давно пролистали.
                outbox.close()
                collectUndelivered()
                outbox = Channel(Channel.BUFFERED)
                conn(Connection.Connecting)
                try {
                    // Старое сопряжение без шифрования: узнать у экрана его шифрованный вход и перейти на него.
                    if (!secure) runCatching { info() }.getOrNull()?.let(::adopt)
                    http.webSocket(urlString = "${wsBase()}/ws") {
                        if (runSession(token)) { pause = 500L; unknownStrikes = 0 }
                    }
                    if (_connection.value is Connection.Denied) return@launch
                    conn(Connection.Lost("Связь закрыта"))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutdatedPultException) {
                    // Экран прислал то, чего эта версия не разбирает (новый тип содержимого): повторять бессмысленно.
                    app.deixis.diag.Log.w(app.deixis.diag.Log.Tag.CONN, "Экран $host:$port прислал неизвестное: нужен пульт новее", e)
                    conn(Connection.Denied(DenyReason.INCOMPATIBLE_VERSION))
                    return@launch
                } catch (e: Exception) {
                    if (e.isUntrusted()) {
                        // По адресу экрана — другой сертификат: токен туда не отправляется, связь не повторяется
                        // (пока [relocate] не принесёт другой адрес).
                        conn(Connection.Denied(DenyReason.UNTRUSTED_SCREEN))
                        return@launch
                    }
                    conn(Connection.Lost(e.message ?: e::class.simpleName.orEmpty()))
                    // Экран перезапустился и взял другой шифрованный порт: запомненный больше не отвечает.
                    refreshTlsPort()
                }
                // «Токен не знаю» перепроверяется через паузу: один такой ответ (экран только поднялся, перезапуск) пару не стирает.
                delay(if (unknownStrikes > 0) UNKNOWN_RECHECK_MS else pause)
                pause = (pause * 2).coerceAtMost(2_000)
            }
        }
    }

    /** Экран прислал кадр, который эта версия пульта не разбирает: пульт старее экрана. */
    private class OutdatedPultException(what: String) : Exception("Пульт старее экрана: $what")

    /**
     * Разбор кадра экрана. Неизвестное сообщение от более новой версии пропускается ([decodeMsg] даёт null), но не состояние
     * экрана (welcome, status): их без нового типа содержимого не разобрать, а пропуск оставил бы пульт «связанным» и слепым.
     */
    private fun decode(text: String): Msg? {
        decodeMsg(text)?.let { return it }
        val head = text.take(120)
        if (STATE_FRAME.containsMatchIn(head)) throw OutdatedPultException(head)
        return null
    }

    /** Возвращает true, если сессия дошла до welcome. */
    private suspend fun DefaultClientWebSocketSession.runSession(token: String): Boolean = coroutineScope {
        send(Frame.Text(Hello(PROTOCOL_VERSION, senderName, token).encode()))
        // withTimeoutOrNull: истёкшее ожидание — обрыв связи, после него цикл подключается заново. withTimeout бросил бы
        // отмену, и цикл переподключения молча закончился бы навсегда.
        when (val first = withTimeoutOrNull(10_000) { (incoming.receiveCatching().getOrNull() as? Frame.Text)?.readText()?.let(::decode) }) {
            is Welcome -> {
                unknownStrikes = 0
                _state.value = first.state
                receiverId = first.receiver.id
                _viewKey.value = first.viewKey
                conn(Connection.Connected(first.receiver))
            }
            is Denied -> {
                // Первый ответ «токен не знаю» не окончателен: ответ может быть случайным (экран перезапускается, сброс на лету).
                if (first.reason == DenyReason.UNKNOWN_TOKEN && ++unknownStrikes < UNKNOWN_CONFIRMS) return@coroutineScope false
                conn(Connection.Denied(first.reason))
                return@coroutineScope false
            }
            else -> return@coroutineScope false
        }
        // Своя проверка связи: при пропаже Wi-Fi TCP молчит долго, а зал ждать не может.
        var lastPong = System.currentTimeMillis()
        val pinger = launch {
            while (isActive) {
                delay(1_000)
                // Исключение рушит сессию, и цикл в connect() переподключается.
                if (System.currentTimeMillis() - lastPong > 5_000) throw IOException("Нет ответа приёмника")
                send(Frame.Text(Ping(System.currentTimeMillis()).encode()))
            }
        }
        val box = outbox
        val writer = launch {
            for (sent in box) {
                send(Frame.Text(sent.msg.encode()))
                sent.writtenAt = System.currentTimeMillis()
            }
        }
        if (approver) send(Frame.Text(ApproverReady().encode()))
        try {
            for (frame in incoming) {
                if (frame !is Frame.Text) continue
                when (val msg = decode(frame.readText())) {
                    is Status -> _state.value = msg.state
                    is Pong -> {
                        lastPong = System.currentTimeMillis()
                        // Всё, что целиком ушло в сокет до этого ping, экран получил (TCP не переставляет): подтверждено.
                        synchronized(pendingLock) { unconfirmed.removeAll { it.writtenAt in 1..msg.t } }
                        val rtt = (lastPong - msg.t).toInt().coerceIn(0, 60_000)
                        _latency.value = _latency.value?.let { (it * 3 + rtt) / 4 } ?: rtt
                    }
                    is ErrorMsg -> _errors.tryEmit(msg)
                    is Peers -> _peers.value = msg.state
                    else -> Unit
                }
            }
        } finally {
            pinger.cancel()
            writer.cancel()
            _peers.value = null
            _latency.value = null
            // Не подтверждённое до обрыва (и не успевшее уйти из очереди) считается недоставленным.
            collectUndelivered()
        }
        true
    }

    /** Из очереди отправленного — в [undelivered]: то, что ушло после последнего подтверждённого ping, или не ушло совсем. */
    private fun collectUndelivered() {
        val lost = synchronized(pendingLock) { unconfirmed.map { it.msg }.also { unconfirmed.clear() } }
        if (lost.isEmpty()) return
        synchronized(pendingLock) { undelivered = (undelivered + lost).takeLast(UNDELIVERED_KEEP) }
    }

    /**
     * Команды, которые пульт отправил, но экран, судя по оборвавшейся связи, мог не получить (после последнего подтверждённого
     * ответа на проверку связи). Забирает и очищает; пульт повторяет их по возвращении связи.
     */
    fun takeUndelivered(): List<Msg> = synchronized(pendingLock) { undelivered.also { undelivered = emptyList() } }

    /**
     * Отправляет команду. Без связи команда не копится: устаревший слайд,
     * показанный через минуту после переподключения, хуже, чем ничего.
     * true — команда ушла в очередь связи; что она дошла, подтверждает только следующий ответ экрана на проверку связи:
     * не подтверждённое до обрыва вернётся через [takeUndelivered].
     */
    fun send(msg: Msg): Boolean {
        if (_connection.value !is Connection.Connected) return false
        val sent = Sent(msg)
        synchronized(pendingLock) { unconfirmed += sent }
        val ok = outbox.trySend(sent).isSuccess
        if (!ok) synchronized(pendingLock) { unconfirmed -= sent }
        return ok
    }

    fun show(content: Content, next: Content? = null) = send(Show(content, next))
    /** Указка на странице книги: доли страницы; [on] = false — убрать. Страница заново не уходит. */
    fun bookPointer(x: Float, y: Float, on: Boolean = true) = send(BookPointer(x, y, on))
    fun mode(mode: Mode, logo: LogoStyle? = null, logoImage: FileRef? = null) = send(SetMode(mode, logo, logoImage))
    fun area(area: ProjectionArea?) = send(SetArea(area))
    fun video(command: VideoCommand) = send(command)

    /**
     * Передаёт файл на приёмник. Если часть уже есть, докачивает с того места.
     * Сетевые сбои повторяет до [attempts] раз.
     */
    suspend fun upload(
        source: UploadSource,
        sha256: String? = null,
        /** Сколько неудач подряд без продвижения терпится; докачка, которая сдвинулась, сбрасывает счёт. */
        attempts: Int = 6,
        onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> },
    ): FileRef {
        val t = token ?: error("Нет сопряжения")
        val sha = sha256 ?: withContext(Dispatchers.IO) { source.open().use(::sha256Of) }
        val ref = FileRef(sha, source.name, source.size, source.mime)
        var lastError: Exception? = null
        var failures = 0
        var reached = -1L
        // Большой файл по Wi-Fi рвётся: передача продолжается с места обрыва, пока она движется.
        while (failures < attempts) {
            try {
                val status = fileStatus(sha, t)
                onProgress(status.bytes, source.size)
                if (status.complete) return ref
                if (status.bytes > reached) { reached = status.bytes; failures = 0 }
                val response = http.put("${base()}/files/$sha?offset=${status.bytes}") {
                    header("Authorization", "Bearer $t")
                    header(ReceiverServer.HEADER_SIZE, source.size.toString())
                    setBody(StreamBody(source, status.bytes, onProgress))
                }
                if (response.status == HttpStatusCode.OK) {
                    val after = DeixisJson.decodeFromString(FileStatus.serializer(), response.bodyAsText())
                    if (after.complete) return ref
                } else if (response.status == HttpStatusCode.BadRequest || response.status == HttpStatusCode.InsufficientStorage) {
                    throw UploadRejectedException(response.bodyAsText(), noSpace = response.status == HttpStatusCode.InsufficientStorage)
                }
                // 409: экран ещё дописывает прежний кусок или ждёт другого смещения — подождать и спросить снова.
            } catch (e: CancellationException) {
                throw e
            } catch (e: UploadRejectedException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
            failures++
            delay(minOf(UPLOAD_RETRY_MS shl failures.coerceAtMost(4), UPLOAD_RETRY_MAX_MS))
        }
        throw IOException(uploadError(source.name, lastError), lastError)
    }


    /**
     * Просит приёмник взять файл из Holyrics на его компьютере (фото, видео, фон темы).
     * Работает, если приёмник — Deixis для компьютера на том же ПК, что и Holyrics ([ReceiverInfo.holyrics]).
     */
    suspend fun importFromHolyrics(req: HolyricsMediaRequest): FileRef {
        val t = token ?: error("Нет сопряжения")
        val r = http.post("${base()}/holyrics/media") {
            header("Authorization", "Bearer $t")
            setBody(DeixisJson.encodeToString(HolyricsMediaRequest.serializer(), req))
        }
        if (r.status != HttpStatusCode.OK) throw IOException(r.bodyAsText().ifBlank { "Приёмник не взял файл из Holyrics" })
        return DeixisJson.decodeFromString(FileRef.serializer(), r.bodyAsText())
    }

    /** Просит приёмник перевести переданную презентацию в PDF ([ReceiverInfo.convert]). */
    suspend fun convert(ref: FileRef): Converted {
        val t = token ?: error("Нет сопряжения")
        val r = http.post("${base()}/convert") {
            header("Authorization", "Bearer $t")
            setBody(DeixisJson.encodeToString(FileRef.serializer(), ref))
        }
        if (r.status != HttpStatusCode.OK) throw IOException(r.bodyAsText().ifBlank { "Приёмник не перевёл презентацию" })
        return DeixisJson.decodeFromString(Converted.serializer(), r.bodyAsText())
    }

    /**
     * Кто этот приёмник: постоянный id, настоящее имя, платформа (без сопряжения). По id один и тот же экран,
     * введённый по IP и найденный в сети, остаётся одним устройством.
     */
    suspend fun info(): ReceiverInfo {
        val r = http.get("${base()}/info")
        if (r.status != HttpStatusCode.OK) throw IOException("Приёмник ответил ${r.status}")
        return DeixisJson.decodeFromString(ReceiverInfo.serializer(), r.bodyAsText())
    }

    /**
     * Обновления приёмника: без [req] — состояние, с ним — действие («check», «install») или настройки.
     * null — приёмник не обновляется с пульта (старая версия или телефон со своими настройками).
     */
    suspend fun update(req: UpdateRequest? = null): UpdateState? {
        val t = token ?: return null
        val url = "${base()}/api/update"
        val r = if (req == null) http.get(url) { header("Authorization", "Bearer $t") }
        else http.post(url) {
            header("Authorization", "Bearer $t")
            setBody(DeixisJson.encodeToString(UpdateRequest.serializer(), req))
        }
        if (r.status != HttpStatusCode.OK) return null
        return DeixisJson.decodeFromString(UpdateState.serializer(), r.bodyAsText())
    }

    /** Приём AirPlay на экране: без [enabled] — состояние, с ним — включить или выключить. null — экран без AirPlay. */
    suspend fun airPlay(enabled: Boolean? = null): Boolean? =
        airPlayState(enabled?.let { app.deixis.core.airplay.AirPlayState(it) })?.enabled

    /** Полное состояние AirPlay (с режимом допуска и паролем): без [req] — прочитать, с ним — записать. null — нет AirPlay, отказ или сбой. */
    suspend fun airPlayState(req: app.deixis.core.airplay.AirPlayState? = null): app.deixis.core.airplay.AirPlayState? {
        val t = token ?: return null
        val url = "${base()}/api/airplay"
        val r = if (req == null) http.get(url) { header("Authorization", "Bearer $t") }
        else http.post(url) {
            header("Authorization", "Bearer $t")
            setBody(DeixisJson.encodeToString(app.deixis.core.airplay.AirPlayState.serializer(), req))
        }
        if (r.status != HttpStatusCode.OK) return null
        return DeixisJson.decodeFromString(app.deixis.core.airplay.AirPlayState.serializer(), r.bodyAsText())
    }

    /**
     * Трансляция экрана компьютера: без [select] — список источников, с ним — начать источник (id) или
     * остановить (пустая строка). null — экран не компьютер или старая версия.
     */
    suspend fun capture(select: String? = null): CaptureState? {
        val t = token ?: return null
        val url = "${base()}/api/capture"
        val r = if (select == null) http.get(url) { header("Authorization", "Bearer $t") }
        else http.post(url) {
            header("Authorization", "Bearer $t")
            setBody(DeixisJson.encodeToString(CaptureRequest.serializer(), CaptureRequest(select.ifEmpty { null })))
        }
        if (r.status != HttpStatusCode.OK) return null
        return DeixisJson.decodeFromString(CaptureState.serializer(), r.bodyAsText())
    }

    /**
     * Мониторы компьютера (выходы): без [set] — список, с ним — включить монитор или сменить раскладку.
     * null — экран не компьютер или старая версия.
     */
    suspend fun outputs(set: MonitorRequest? = null): OutputsState? {
        val t = token ?: return null
        val r = if (set == null) http.get("${base()}/api/outputs") { header("Authorization", "Bearer $t") }
        else http.post("${base()}/api/outputs/monitor") {
            header("Authorization", "Bearer $t")
            setBody(DeixisJson.encodeToString(MonitorRequest.serializer(), set))
        }
        if (r.status != HttpStatusCode.OK) return null
        return DeixisJson.decodeFromString(OutputsState.serializer(), r.bodyAsText())
    }

    /** Библиотека и сетлисты пульта этого компьютера (текст `library.json`); null — не компьютер, старая версия или нет связи. */
    suspend fun library(): String? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/library") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        r.bodyAsText()
    }.getOrNull()

    /** Отдать свою библиотеку компьютеру (текст `library.json`): он сольёт её со своей. false — не принял, старая версия или нет связи. */
    suspend fun pushLibrary(text: String): Boolean = runCatching {
        val t = token ?: return false
        http.put("${base()}/api/library") { header("Authorization", "Bearer $t"); setBody(text) }.status == HttpStatusCode.NoContent
    }.getOrDefault(false)

    /** Память экрана: занято, лимит, свободно, файлы; null — старая версия экрана или нет связи. */
    suspend fun storage(): StorageInfo? = storageCall { http.get("${base()}/api/storage") { header("Authorization", "Bearer $it") } }
    suspend fun setStorageLimit(bytes: Long): StorageInfo? = storageCall { http.put("${base()}/api/storage?limit=$bytes") { header("Authorization", "Bearer $it") } }
    suspend fun clearStorage(): StorageInfo? = storageCall { http.post("${base()}/api/storage/clear") { header("Authorization", "Bearer $it") } }
    suspend fun deleteStored(sha: String): StorageInfo? = storageCall { http.delete("${base()}/api/storage?sha=$sha") { header("Authorization", "Bearer $it") } }

    /** Звуковой выход экрана; [name] — выбрать (пустая строка — по умолчанию). null — экран не умеет, нет прав или связи. */
    suspend fun audioOut(name: String? = null): AudioOutState? = runCatching {
        val t = token ?: return null
        val r = if (name == null) http.get("${base()}/api/audio-out") { header("Authorization", "Bearer $t") }
        else http.put("${base()}/api/audio-out") { header("Authorization", "Bearer $t"); parameter("name", name) }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(AudioOutState.serializer(), r.bodyAsText())
    }.getOrNull()

    private suspend fun storageCall(call: suspend (String) -> io.ktor.client.statement.HttpResponse): StorageInfo? = runCatching {
        val t = token ?: return null
        val r = call(t)
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(StorageInfo.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Политика доступа экрана (только администратор); null — старая версия экрана, нет прав или нет связи. */
    suspend fun access(next: AccessPolicy? = null): AccessPolicy? = runCatching {
        val t = token ?: return null
        val r = if (next == null) http.get("${base()}/api/access") { header("Authorization", "Bearer $t") }
        else http.put("${base()}/api/access") { header("Authorization", "Bearer $t"); setBody(DeixisJson.encodeToString(AccessPolicy.serializer(), next)) }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(AccessPolicy.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Что экран умеет из питания (только Deixis Dev); null — не умеет, не Dev, старая версия или нет прав. */
    suspend fun powerState(): PowerState? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/power") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(PowerState.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Питание экрана: true — экран принял команду. «Опасные» (выключение, перезапуск) идут только с [confirm]. */
    suspend fun power(action: PowerAction, confirm: Boolean = false): Boolean = runCatching {
        val t = token ?: return false
        http.post("${base()}/api/power?action=${action.id}${if (confirm) "&confirm=1" else ""}") { header("Authorization", "Bearer $t") }.status == HttpStatusCode.Accepted
    }.getOrDefault(false)

    /** Светильник экрана (только Deixis Dev): без [put] — прочитать, с ним — записать. null — экран не умеет (404), нет прав или нет связи. */
    suspend fun light(put: app.deixis.core.light.LightPut? = null): app.deixis.core.light.LightInfo? = runCatching {
        val t = token ?: return null
        val r = if (put == null) http.get("${base()}/api/light") { header("Authorization", "Bearer $t") }
        else http.put("${base()}/api/light") { header("Authorization", "Bearer $t"); setBody(DeixisJson.encodeToString(app.deixis.core.light.LightPut.serializer(), put)) }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(app.deixis.core.light.LightInfo.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Диагностика экрана на языке [lang]; null — старая версия экрана. */
    suspend fun diagnostics(lang: String?): app.deixis.diag.DiagReport? {
        val t = token ?: return null
        val r = http.get("${base()}/api/diagnostics?lang=${lang.orEmpty()}") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        return DeixisJson.decodeFromString(app.deixis.diag.DiagReport.serializer(), r.bodyAsText())
    }

    /** Сводка устройства для Deixis Dev; null — нет прав (токен не Dev), старая версия экрана или нет связи. */
    suspend fun devInfo(): DevInfo? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/dev/info") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(DevInfo.serializer(), r.bodyAsText())
    }.getOrNull()

    /**
     * Deixis Dev: поставить на экране установщик из [file] без интернета (обычная передача файла, потом команда).
     * Возвращает null при успехе, иначе причину для оператора.
     */
    suspend fun pushUpdate(file: File, version: String, onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> }): String? {
        val t = token ?: return "Нет сопряжения"
        val sha = withContext(Dispatchers.IO) { sha256Of(file) }
        val source = object : UploadSource {
            override val name = file.name
            override val size = file.length()
            override val mime = "application/octet-stream"
            override fun open() = file.inputStream()
        }
        try { upload(source, sha, onProgress = onProgress) } catch (e: Exception) { return e.message ?: "Файл не передался" }
        val r = runCatching {
            http.post("${base()}/api/update/package?sha=$sha&version=$version&name=${java.net.URLEncoder.encode(file.name, "UTF-8")}") { header("Authorization", "Bearer $t") }
        }.getOrNull() ?: return "Нет связи с экраном"
        return when (r.status) {
            HttpStatusCode.Accepted -> null
            HttpStatusCode.Conflict -> "На экране идёт показ: уберите его и повторите"
            HttpStatusCode.BadRequest -> "Файл не подходит этому устройству"
            HttpStatusCode.Unauthorized -> "Нет прав: нужен Deixis Dev с ключом «Моих устройств»"
            HttpStatusCode.NotImplemented -> "Это устройство не принимает обновления по сети"
            else -> "Экран ответил ${r.status.value}"
        }
    }

    /** Deixis Dev ставит код лицензии на экран (продление). true — экран принял. */
    suspend fun licenseInstall(token: String): Boolean = runCatching {
        val t = this.token ?: return false
        http.put("${base()}/api/license") { header("Authorization", "Bearer $t"); setBody(token) }.status == HttpStatusCode.Accepted
    }.getOrDefault(false)

    /** Deixis Dev досрочно отзывает лицензию [id] на экране. true — экран принял. */
    suspend fun licenseRevoke(id: String): Boolean = runCatching {
        val t = this.token ?: return false
        http.post("${base()}/api/license/revoke") { header("Authorization", "Bearer $t"); setBody(id) }.status == HttpStatusCode.Accepted
    }.getOrDefault(false)

    /** Журнал устройства для Deixis Dev: с момента [since] (мс), не ниже [level], с [text], до [limit] записей. */
    suspend fun devLog(since: Long = 0L, level: app.deixis.diag.Log.Level = app.deixis.diag.Log.Level.DEBUG, limit: Int = 500, text: String? = null): DevLog? = runCatching {
        val t = token ?: return null
        val q = "since=$since&level=${level.name}&limit=$limit" + (text?.takeIf { it.isNotBlank() }?.let { "&q=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
        val r = http.get("${base()}/api/dev/log?$q") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(DevLog.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Файл журнала устройства целиком (хвост не больше [max] байт); null — нет прав или связи. */
    suspend fun devLogFile(max: Long = 8L * 1_048_576): String? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/dev/log/file?max=$max") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        r.bodyAsText()
    }.getOrNull()

    /** Deixis Dev: настройки устройства; null — нет прав, старая версия экрана или нет связи. */
    suspend fun devSettings(): DeviceSettingsInfo? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/dev/settings") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(DeviceSettingsInfo.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Deixis Dev: записать настройки устройства; возвращает то, что теперь на экране, null — не принято. */
    suspend fun devSettingsPut(next: DeviceSettings): DeviceSettingsInfo? = runCatching {
        val t = token ?: return null
        val r = http.put("${base()}/api/dev/settings") { header("Authorization", "Bearer $t"); setBody(DeixisJson.encodeToString(DeviceSettings.serializer(), next)) }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(DeviceSettingsInfo.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Deixis Dev: список папки данных устройства; null — нет прав, нет папки или связи. */
    suspend fun devFiles(path: String = ""): DevFileList? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/dev/files") { header("Authorization", "Bearer $t"); parameter("path", path) }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(DevFileList.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Deixis Dev: содержимое файла из данных устройства; null — нет прав, файла или связи. */
    suspend fun devFileGet(path: String): ByteArray? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/dev/files") { header("Authorization", "Bearer $t"); parameter("path", path) }
        if (r.status != HttpStatusCode.OK) return null
        r.body<ByteArray>()
    }.getOrNull()

    /** Deixis Dev: записать файл в данные устройства. */
    suspend fun devFilePut(path: String, bytes: ByteArray): Boolean = runCatching {
        val t = token ?: return false
        http.put("${base()}/api/dev/files") { header("Authorization", "Bearer $t"); parameter("path", path); setBody(bytes) }.status == HttpStatusCode.NoContent
    }.getOrDefault(false)

    /** Deixis Dev: удалить файл или папку из данных устройства. */
    suspend fun devFileDelete(path: String): Boolean = runCatching {
        val t = token ?: return false
        http.delete("${base()}/api/dev/files") { header("Authorization", "Bearer $t"); parameter("path", path) }.status == HttpStatusCode.NoContent
    }.getOrDefault(false)

    /** QR и PIN этого экрана для нового телефона; null — нет сопряжения или старая версия экрана. */
    suspend fun pairingInfo(): PairingInfo? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/pairing") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(PairingInfo.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Одноразовая ссылка входа администратором (QR учителя); null — экран не выдал (старая версия, нет прав). */
    suspend fun adminCode(): AdminCodeInfo? = runCatching {
        val t = token ?: return null
        val r = http.post("${base()}/api/pairing/admin-code") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(AdminCodeInfo.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Приглашение докладчика на [hours] часов (экран ограничивает 1..24): ссылка гостя и срок; null — экран не выдал. */
    suspend fun guestInvite(hours: Int): AdminCodeInfo? = runCatching {
        val t = token ?: return null
        val r = http.post("${base()}/api/pairing/guest-invite?hours=$hours") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(AdminCodeInfo.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Отозвать неиспользованные приглашения докладчиков. */
    suspend fun revokeGuestInvites(): Boolean = runCatching {
        val t = token ?: return false
        http.delete("${base()}/api/pairing/guest-invite") { header("Authorization", "Bearer $t") }.status == HttpStatusCode.NoContent
    }.getOrDefault(false)

    /** QR и код подключения на экран этого приёмника (или убрать). false — экран не принял (старая версия). */
    suspend fun connectCard(on: Boolean, kind: String = "web"): Boolean = runCatching {
        val t = token ?: return false
        http.post("${base()}/api/connect-card?on=${if (on) 1 else 0}&kind=$kind") { header("Authorization", "Bearer $t") }.status == HttpStatusCode.NoContent
    }.getOrDefault(false)

    /** Результат открытия живой игры на экране. */
    sealed interface QuizOpenResult {
        data object Ok : QuizOpenResult
        /** Экран проверил файл и не принял: замечания с путями. */
        data class Invalid(val issues: List<app.deixis.core.quiz.QuizIssue>) : QuizOpenResult
        /** Экран не ответил или не умеет живую игру (старая версия). */
        data object Failed : QuizOpenResult
    }

    /** Открыть живую игру из файла викторины на этом экране; [join] — адрес, который экран покажет в зале. */
    suspend fun quizOpen(json: String, join: String?): QuizOpenResult = runCatching {
        val t = token ?: return QuizOpenResult.Failed
        val q = if (join != null) "?join=" + java.net.URLEncoder.encode(join, "UTF-8") else ""
        val r = http.post("${base()}/api/quiz/open$q") { header("Authorization", "Bearer $t"); setBody(json) }
        when (r.status) {
            HttpStatusCode.OK -> QuizOpenResult.Ok
            HttpStatusCode.UnprocessableEntity ->
                QuizOpenResult.Invalid(DeixisJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(app.deixis.core.quiz.QuizIssue.serializer()), r.bodyAsText()))
            else -> QuizOpenResult.Failed
        }
    }.getOrDefault(QuizOpenResult.Failed)

    /** Команда ведущему игры: start, close, board, next, end. false — сейчас невозможна или экран не ответил. */
    suspend fun quizCommand(command: String): Boolean = runCatching {
        val t = token ?: return false
        http.post("${base()}/api/quiz/$command") { header("Authorization", "Bearer $t") }.status == HttpStatusCode.NoContent
    }.getOrDefault(false)

    /** Ход живой игры; null — игры нет, экран старый или нет связи. */
    suspend fun quizState(): app.deixis.core.quiz.QuizHostState? = runCatching {
        val t = token ?: return null
        val r = http.get("${base()}/api/quiz/state") { header("Authorization", "Bearer $t") }
        if (r.status != HttpStatusCode.OK) return null
        DeixisJson.decodeFromString(app.deixis.core.quiz.QuizHostState.serializer(), r.bodyAsText())
    }.getOrNull()

    /** Адрес страницы игрока: по нему игроки заходят с телефонов. */
    fun playUrl(): String? = _viewKey.value?.let { "http://$host:$port/play?k=$it" }

    /** Журнал экрана целиком (для отправки автору); null — старая версия экрана. */
    suspend fun screenLog(): String? {
        val t = token ?: return null
        val r = http.get("${base()}/api/diagnostics/log") { header("Authorization", "Bearer $t") }
        return if (r.status == HttpStatusCode.OK) r.bodyAsText() else null
    }

    /** Сколько файла уже на экране: целиком, частью (передача оборвалась) или нисколько. */
    suspend fun fileStatus(sha: String): FileStatus = fileStatus(sha, token ?: error("Нет сопряжения"))

    private suspend fun fileStatus(sha: String, token: String): FileStatus {
        val r = http.get("${base()}/files/$sha") { header("Authorization", "Bearer $token") }
        if (r.status != HttpStatusCode.OK) throw IOException("Приёмник ответил ${r.status}")
        return DeixisJson.decodeFromString(FileStatus.serializer(), r.bodyAsText())
    }

    /**
     * Открывает демонстрацию экрана на приёмнике. [onKeyRequest] вызывается, когда нужен ключевой кадр:
     * подключился зритель, оборвалась связь или кадры пришлось выбросить.
     */
    fun openStream(onKeyRequest: () -> Unit = {}): ScreenStream {
        val t = token ?: error("Нет сопряжения")
        return ScreenStream(scope, onKeyRequest) { session ->
            http.webSocket(urlString = "${wsBase()}/stream", request = {
                header("Authorization", "Bearer $t")
            }) { session(this) }
        }
    }

    /** Звук трансляции экрана — своим соединением, рядом с картинкой ([openStream]). */
    fun openAudio(): AudioSender = audioSender(scope, http, "${wsBase()}/audio", token ?: error("Нет сопряжения"))

    private fun Throwable.isUntrusted(): Boolean = generateSequence(this) { it.cause }.take(10).any { it is UntrustedScreenException }

    fun close() {
        loop?.cancel()
        loop = null
        outbox.close()
        conn(Connection.Idle)
        http.close()
    }

    private class StreamBody(
        private val source: UploadSource,
        private val offset: Long,
        private val onProgress: (Long, Long) -> Unit,
    ) : OutgoingContent.WriteChannelContent() {
        override val contentLength: Long = source.size - offset
        override val contentType: ContentType = ContentType.Application.OctetStream

        override suspend fun writeTo(channel: ByteWriteChannel) {
            withContext(Dispatchers.IO) {
                source.open().use { input ->
                    var skipped = 0L
                    while (skipped < offset) {
                        val n = input.skip(offset - skipped)
                        if (n <= 0) throw IOException("Не удалось перейти к позиции $offset")
                        skipped += n
                    }
                    val buf = ByteArray(64 * 1024)
                    var sent = offset
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        channel.writeFully(buf, 0, n)
                        sent += n
                        onProgress(sent, source.size)
                    }
                }
            }
        }
    }
}

/**
 * Поток кадров экрана на приёмник. Кадры не копятся: если сеть не успевает, всё до следующего
 * ключевого кадра выбрасывается. Зал видит короткую остановку, но не отстаёт от телефона.
 */
class ScreenStream internal constructor(
    scope: CoroutineScope,
    /** Нужен ключевой кадр. Кодировщик подставляет сюда свой обработчик, когда создан. */
    @Volatile var onKeyRequest: () -> Unit,
    private val open: suspend (suspend (DefaultClientWebSocketSession) -> Unit) -> Unit,
) {
    private val queue = Channel<StreamFrame>(QUEUE_FRAMES)
    private val queued = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var config: StreamFrame? = null
    @Volatile private var dropping = true
    private var seq = 0L
    /** Последний кадр, о котором приёмник сообщил, что получил его. */
    @Volatile private var acked = -1L

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    /** Сколько кадров выброшено из-за медленной сети: для подсказки «слабый Wi-Fi». */
    @Volatile var dropped = 0L
        private set

    private val job = scope.launch(Dispatchers.IO) {
        while (isActive) {
            try {
                open { ws ->
                    synchronized(this@ScreenStream) { acked = seq - 1 }
                    config?.let { ws.send(Frame.Binary(true, it.encode())) }
                    _connected.value = true
                    val keys = launch {
                        for (f in ws.incoming) {
                            if (f !is Frame.Text) continue
                            val text = f.readText()
                            if (text.contains("\"key\"")) onKeyRequest()
                            ACK.find(text)?.groupValues?.get(1)?.toLongOrNull()?.let { a -> if (a > acked) acked = a }
                        }
                    }
                    try {
                        for (f in queue) {
                            queued.decrementAndGet()
                            ws.send(Frame.Binary(true, f.encode()))
                        }
                    } finally {
                        keys.cancel()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            _connected.value = false
            // После обрыва приёмник начинает с ключевого кадра.
            dropping = true
            while (queue.tryReceive().isSuccess) queued.decrementAndGet()
            onKeyRequest()
            delay(500)
        }
    }

    /** Кадр от кодировщика (Annex-B). Не блокирует: кодировщик никогда не ждёт сеть. */
    @Synchronized
    fun send(key: Boolean, isConfig: Boolean, ptsUs: Long, data: ByteArray) {
        if (isConfig) {
            val f = StreamFrame(false, true, 0, ptsUs, data)
            config = f
            if (!queue.trySend(f).isSuccess) dropping = true else queued.incrementAndGet()
            return
        }
        if (dropping && !key) { dropped++; return }
        // В пути больше LAG_FRAMES кадров — сеть не успевает, даже если очередь пуста: данные осели в буферах.
        if (queued.get() >= LAG_FRAMES || seq - 1 - acked >= LAG_FRAMES || !queue.trySend(StreamFrame(key, false, seq++, ptsUs, data)).isSuccess) {
            dropping = true
            dropped++
            onKeyRequest()
            return
        }
        queued.incrementAndGet()
        dropping = false
    }

    fun close() {
        job.cancel()
        queue.close()
        _connected.value = false
    }

    private companion object {
        val ACK = Regex("\"ack\":(\\d+)")
        const val QUEUE_FRAMES = 64
        /** Больше этого в очереди — сеть не успевает (около трети секунды при 30 кадрах). */
        const val LAG_FRAMES = 10
    }
}

private val STATE_FRAME = Regex("\"type\"\\s*:\\s*\"(welcome|status)\"")
private const val UPLOAD_RETRY_MS = 250L
/** Через сколько повторить вход после ответа «токен не знаю». */
private const val UNKNOWN_RECHECK_MS = 2_000L
/** Сколько ответов «токен не знаю» подряд нужно, чтобы сопряжение считалось потерянным. */
private const val UNKNOWN_CONFIRMS = 2
/** Сколько недоставленных команд помнится (хвост за один обрыв). */
private const val UNDELIVERED_KEEP = 64
/** Длина отпечатка сертификата экрана (SHA-256, base64url). */
private const val FINGERPRINT_LENGTH = 43
/** Старый клиент закрывается не сразу: идущая передача файла успевает закончиться. */
private const val OLD_CLIENT_GRACE_MS = 30_000L
private const val UPLOAD_RETRY_MAX_MS = 5_000L

/** Понятная причина, без адресов и названий классов: её читает ведущий во время показа. */
internal fun uploadError(name: String, e: Exception?): String {
    val text = generateSequence(e as Throwable?) { it.cause }.mapNotNull { it.message }.joinToString(" ").lowercase()
    val why = when {
        "timeout" in text || "timed out" in text || "connect" in text || "refused" in text || "unreachable" in text ->
            "экран не отвечает. Проверьте, что он включён и в той же сети; уже переданное не пропадёт"
        "busy" in text -> "экран ещё принимает этот файл"
        else -> "связь оборвалась; уже переданное не пропадёт"
    }
    return "«$name» не передан: $why"
}
