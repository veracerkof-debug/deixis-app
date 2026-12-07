package app.deixis.phone

import app.deixis.core.Connection
import app.deixis.core.DeixisJson
import app.deixis.core.Content
import app.deixis.core.FileStatus
import app.deixis.core.AfterZero
import app.deixis.core.CountdownContent
import app.deixis.core.SetTimer
import app.deixis.core.SetOverlays
import app.deixis.core.Overlays
import app.deixis.core.QrTargets
import app.deixis.core.LowerThird
import app.deixis.core.OverlaySample
import app.deixis.core.OverlaySamples
import app.deixis.core.DenyReason
import app.deixis.core.DefaultBibles
import app.deixis.core.Discovery
import app.deixis.core.HostPort
import app.deixis.core.FILE_LIMIT_BYTES
import app.deixis.core.FileRef
import app.deixis.core.ImageContent
import app.deixis.core.MediaKind
import app.deixis.core.Mode
import app.deixis.core.PairingCode
import app.deixis.core.LostWindows
import app.deixis.core.PairingException
import app.deixis.core.PdfContent
import app.deixis.core.ReceiverInfo
import app.deixis.core.ReceiverServer
import app.deixis.core.ReceiverState
import app.deixis.core.ScreenContent
import app.deixis.core.ScreenStream
import app.deixis.core.ScriptureContent
import app.deixis.core.ScriptureOptions
import app.deixis.core.SenderClient
import app.deixis.core.TextContent
import app.deixis.core.SongFormats
import app.deixis.core.TextStyle
import app.deixis.core.VAlign
import app.deixis.core.UploadSource
import app.deixis.core.VideoAction
import app.deixis.core.VideoCommand
import app.deixis.core.VideoContent
import app.deixis.core.buildScriptureSlides
import app.deixis.core.BibleRef
import app.deixis.core.mediaKindOf
import app.deixis.core.mimeOf
import app.deixis.core.splitIntoSlides
import app.deixis.core.Docx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.io.File
import java.io.InputStream
import java.time.LocalDate

/** Экран, на который можно показать. */
data class Target(val id: String, val name: String, val host: String, val port: Int, val kind: Kind, val platform: String = "") {
    /** LOCAL — экран на том же устройстве, что пульт (компьютер: пульт в окне, зал на мониторах). */
    enum class Kind { NETWORK, CABLE, MIRACAST, MANUAL, DLNA, LOCAL }

    /** Как экран подключён — подпись в списке устройств. */
    val via: String
        get() = when {
            kind == Kind.LOCAL -> L.thisComputerHead
            kind == Kind.CABLE -> L.cableHdmi
            kind == Kind.MIRACAST -> L.miracast
            kind == Kind.DLNA -> "DLNA"
            platform.startsWith("desktop") -> L.deixisDesktop
            platform == "android-screen" -> L.deixisPhoneBoard
            platform == "android-tv" -> "Deixis TV"
            else -> "Deixis"
        }

    /** Значок: проектор, телевизор, компьютер, телефон. */
    val icon: String
        get() = when {
            kind == Kind.CABLE || kind == Kind.MIRACAST -> "proj"
            kind == Kind.LOCAL -> "laptop"
            platform.startsWith("desktop") -> "laptop"
            platform == "android-screen" -> "phone"
            else -> "tv"
        }
}

/** Состояние экрана для полосы на главном и раздела «Устройства». */
enum class OutState {
    ONLINE, SYNC, CONNECTING, OFFLINE, PIN;
    val text: String get() = when (this) { ONLINE -> L.stOnline; SYNC -> L.stSync; CONNECTING -> L.stConnecting; OFFLINE -> L.stOffline; PIN -> L.stPin }
}

data class OutputView(val target: Target, val state: OutState, val info: ReceiverInfo?, /** Отклик экрана, мс; null — не измерен. */ val ms: Int? = null)

/** Файл, который не передаётся из-за размера. */
data class LargeFile(val uri: String, val name: String, val mime: String)

/** Подключённый экран: своя связь, свои переданные файлы. */
/** Запрос на подключение к экрану [target]: решает оператор. */
data class Approval(val target: Target, val request: app.deixis.core.ConnectRequest)

private class Output(@Volatile var target: Target, val client: SenderClient) {
    val syncing = MutableStateFlow(0)
    /** Команды («чёрный», пауза, громкость), которые этот экран не принял: пульт показывает «не дошло» и повторяет после возврата связи. */
    val missed = MutableStateFlow<Set<Missed>>(emptySet())
    /** Не принятые видеокоманды: последняя по каждой цели (воспроизведение, громкость, повтор). */
    val pendingVideo = java.util.concurrent.ConcurrentHashMap<String, VideoCommand>()
    /** Экрану отправлен «Чёрный»/«Логотип» вместо слайда: при возврате в обычный режим слайд посылается заново. */
    @Volatile var stale = false
    /** Слайд, который уже раз досылался из-за пропавшего на экране файла: второй раз подряд — сообщение оператору. */
    @Volatile var missingFor: Cue? = null
    var jobs: List<Job> = emptyList()
    /** Хэши файлов, которые уже целиком на этом экране. */
    val delivered = mutableSetOf<String>()
    /** Что этот пульт последним показал здесь: по нему переподключение понимает, что слать нечего. */
    var lastShown: Pair<Cue, Content>? = null
    /** Файлы, отправленные заранее, идут по одному: зал не ждёт, пока делится канал между ними. */
    val ahead = Mutex()
    /** Фоновые передачи «заранее» этого экрана: закрытие экрана отменяет их. */
    val aheadJobs: MutableSet<Job> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Оператор менял показ на этом пульте, и экран это не подтвердил (не было связи, команда пропала): при возврате связи слайд досылается. Иначе берётся то, что на экране. */
    @Volatile var dirtyShow = false
    /** То же для слоя поверх показа. Режим («Чёрный», «Логотип») помнит [missed]. */
    @Volatile var dirtyOverlays = false
    /** Сверка хэшей файлов с экраном: одна на экран, обрывается вместе со связью. */
    @Volatile var refresh: Job? = null
}

/** Что именно не дошло до экрана. */
enum class Missed { MODE, VIDEO }

/** Файл элемента на экранах: на скольких он целиком, что передаётся сейчас, остался ли обрывок. */
data class OnScreens(val screens: Int, val done: Int, val transfer: Controller.Transfer?, val partial: Boolean)

/** Размер для людей: «4,2 МБ», «320 МБ», «1,3 ГБ». */
fun mb(bytes: Long): String {
    val m = bytes / 1_048_576.0
    return when {
        m >= 1024 -> "%.1f ${L.gb}".format(m / 1024)
        m >= 10 -> "%.0f ${L.mb}".format(m)
        else -> "%.1f ${L.mb}".format(m)
    }
}

/** Логика пульта без экрана: экраны, библиотека, сетлисты, «Сейчас» и «Предпросмотр». */
@OptIn(ExperimentalCoroutinesApi::class)
class Controller(val platform: Platform) {

    init { L.onComputer = platform.features.desktop }

    /**
     * Необработанное исключение любой фоновой работы пульта не роняет приложение: запись в журнал и одно сообщение оператору
     * (не чаще раза в [CRASH_TOAST_MS]). Показ в зале это не трогает: пульт — только пульт.
     */
    private val crashGuard = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        if (e is kotlinx.coroutines.CancellationException) return@CoroutineExceptionHandler
        // i18n:off — запись журнала: его читает разработчик, а не оператор
        app.deixis.diag.Log.e(app.deixis.diag.Log.Tag.CONN, "Сбой фоновой работы пульта", e)
        // i18n:on
        val now = System.currentTimeMillis()
        if (now - lastCrashToast > CRASH_TOAST_MS) {
            lastCrashToast = now
            messages.tryEmit(L.backgroundFailure)
        }
    }
    @Volatile private var lastCrashToast = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + crashGuard)

    /**
     * Связь с экранами (цикл переподключения, проверка связи, разбор состояния экрана) живёт вне главного потока: зависший
     * интерфейс дольше 5 с не рвёт связь и не гасит зал.
     */
    private val linkScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + crashGuard)
    private val prefs = platform.prefs("tokens")
    private val deviceName = platform.deviceName
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val progress = MutableStateFlow<String?>(null)

    // ——— Библиотека, сетлисты, настройки ———
    // Профили: у каждого своя библиотека, настройки и копии (Profiles.kt). Открыт один.
    private val profileStore = Profiles(platform.filesDir)
    val profiles = MutableStateFlow(profileStore.load())
    private var currentBackups = profileStore.backupsOf(platform, profiles.value.active)
    private var store = bind(Store(platform, profileStore.dirOf(profiles.value.active), currentBackups))
    val data = MutableStateFlow(store.data)
    /** Копии открытого профиля. */
    val backups: Backups get() = currentBackups

    /**
     * Открыть другой профиль: его библиотека, сетлисты, темы и вид пульта. Показ в зале не трогается —
     * идёт, пока оператор не покажет что-то из нового профиля; предпросмотр очищается.
     */
    /** Хранилище открытого профиля сообщает оператору, если изменения не записались (нет места). */
    private fun bind(s: Store): Store = s.also {
        it.onSaveFailed = {
            val now = System.currentTimeMillis()
            if (now - lastSaveWarning > SAVE_WARNING_MS) {
                lastSaveWarning = now
                scope.launch { messages.emit(L.noSpace) }
            }
        }
    }
    @Volatile private var lastSaveWarning = 0L

    /**
     * Изменение данных профиля [profileId], даже если его уже закрыли: перевод и разбор файлов идут секунды,
     * и результат ложится туда, где файл добавляли, а не в открытый сейчас профиль.
     */
    private fun editIn(profileId: String, change: (StoreData) -> StoreData) {
        if (profileId == profiles.value.active) edit(change)
        // Удалённый за это время профиль не воскрешается: его папка не создаётся заново.
        else if (profiles.value.list.any { it.id == profileId }) bind(Store(platform, profileStore.dirOf(profileId), profileStore.backupsOf(platform, profileId))).update(change)
    }

    fun switchProfile(id: String) {
        val book = profiles.value
        if (id == book.active || book.list.none { it.id == id }) return
        val b = profileStore.backupsOf(platform, id)
        val s = bind(Store(platform, profileStore.dirOf(id), b))
        val logoBefore = settings.value.logo to settings.value.logoImage
        // Показ в зале не прерывается: его элемент и оформление уходят с оператором, слои поверх — тоже,
        // иначе пульт нового профиля не видел бы (и не мог убрать) то, что сейчас на экране.
        carryLive()
        val onAir = data.value.overlays
        currentBackups = b
        store = s
        preview.value = null
        draft.value = null
        profiles.value = profileStore.save(book.copy(active = id))
        data.value = s.data
        // Язык — из настроек нового профиля.
        I18n.apply(s.data.settings.lang)
        if (!onAir.isEmpty) edit { it.copy(overlays = onAir) }
        // Заставка «Логотип» в зале — логотипом нового профиля.
        if (s.data.settings.logo to s.data.settings.logoImage != logoBefore && mode.value == Mode.LOGO) outs.value.forEach { sendMode(it, Mode.LOGO) }
        scope.launch(Dispatchers.IO) { runCatching { b.daily(s.data) } }
        scope.launch { messages.emit(L.profileNamed(profiles.value.current.name)) }
    }

    fun createProfile(name: String, kind: ProfileKind, accent: Accent) {
        val (book, p) = try { profileStore.create(profiles.value, name, kind, accent, data.value.settings.lang) } catch (e: java.io.IOException) {
            scope.launch { messages.emit(e.message ?: L.profileCreateFailed) }
            return
        }
        profiles.value = book
        switchProfile(p.id)
    }

    fun editProfile(p: Profile) {
        profiles.value = profileStore.save(profiles.value.copy(list = profiles.value.list.map { if (it.id == p.id) p else it }))
    }

    fun deleteProfile(id: String) { profiles.value = profileStore.delete(profiles.value, id) }

    /** Библиотека и сетлисты этого пульта текстом `library.json`: компьютер отдаёт их телефону (`GET /api/library`). */
    fun libraryText(): String = DeixisJson.encodeToString(StoreData.serializer(), data.value)

    /**
     * Взять библиотеку и сетлисты компьютера [t] на этот телефон: отдельный профиль «<имя компьютера>», чтобы
     * ничего своего не затереть. Песни, тексты, Писание и сетлисты — целиком; файлы (фото, видео, PDF) лежат на
     * компьютере и показываются оттуда, пока лежат в хранилище экрана (до суток). false — компьютер не ответил.
     */
    suspend fun importComputerLibrary(t: Target): Boolean {
        val o = outs.value.firstOrNull { it.target.id == t.id } ?: return false
        val text = withContext(Dispatchers.IO) { runCatching { o.client.library() }.getOrNull() } ?: return false
        val read = withContext(Dispatchers.Default) { StoreRead.read(text) } ?: return false
        val name = o.info()?.name ?: t.name
        val lang = data.value.settings.lang
        // Пути к файлам — пути компьютера: на телефоне они ничего не значат.
        val imported = read.data.copy(localFiles = emptyMap(), settings = read.data.settings.copy(lang = lang))
        withContext(Dispatchers.Main) {
            createProfile(name, ProfileKind.WORK, Accent.BLUE)
            data.value = store.replace(imported)
            outs.value.filter { it.client.connection.value is Connection.Connected }.forEach { refreshStored(it) }
        }
        return true
    }

    /**
     * Слить библиотеку компьютера с текущей: ничего не теряется. Новое добавляется, у совпавших по id побеждает более
     * свежая правка; удаления не переносятся (удалённое на одном устройстве остаётся на другом). false — компьютер не ответил.
     */
    suspend fun mergeComputerLibrary(t: Target): Boolean {
        val o = outs.value.firstOrNull { it.target.id == t.id } ?: return false
        val text = withContext(Dispatchers.IO) { runCatching { o.client.library() }.getOrNull() } ?: return false
        val read = withContext(Dispatchers.Default) { StoreRead.read(text) } ?: return false
        withContext(Dispatchers.Main) {
            edit { LibraryMerge.merge(it, read.data.copy(localFiles = emptyMap())) }
            outs.value.filter { it.client.connection.value is Connection.Connected }.forEach { refreshStored(it) }
        }
        return true
    }

    /**
     * Слить присланную телефоном библиотеку (текст `library.json`) со своей: то же правило, что у [mergeComputerLibrary].
     * Перед слиянием — копия текущей. false — не разобрать или копия не сохранилась (тогда ничего не меняется).
     */
    suspend fun mergeLibraryText(text: String): Boolean {
        val read = withContext(Dispatchers.Default) { StoreRead.read(text) } ?: return false
        return withContext(Dispatchers.Main) {
            if (runCatching { backups.save(store.data, "before-merge") }.isFailure) return@withContext false
            edit { LibraryMerge.merge(it, read.data.copy(localFiles = emptyMap())) }
            true
        }
    }

    /** Отдать библиотеку этого пульта компьютеру [t]: он сольёт её со своей. false — компьютер не принял. */
    suspend fun pushLibraryToComputer(t: Target): Boolean {
        val o = outs.value.firstOrNull { it.target.id == t.id } ?: return false
        val text = libraryText()
        return withContext(Dispatchers.IO) { o.client.pushLibrary(text) }
    }

    /** Копия сейчас (кнопка в настройках или перед обновлением). */
    fun backupNow(reason: String = "manual"): String = backups.save(store.data, reason)

    /** Восстановить библиотеку из копии; текущая сначала сохраняется копией. */
    fun restore(d: StoreData) {
        // Без копии текущей библиотеки восстановление не идёт: обещание «прежнее сохранится копией» держится.
        if (runCatching { backups.save(store.data, "before-restore") }.isFailure) {
            scope.launch { messages.emit(L.restoreAborted) }
            return
        }
        data.value = store.replace(d)
    }
    /** Правка данных. Попутно проставляются миги правок сетлистов, тем и настроек: по ним устройства решают, чья правка новее. */
    private fun edit(change: (StoreData) -> StoreData) { data.value = store.update { d -> stampChanges(d, change(d)) } }

    val settings: StateFlow<AppSettings> = data.map { it.settings }.stateIn(scope, SharingStarted.Eagerly, store.data.settings)
    /** Первая регистрация: имена и внутренний ID устройства (создаётся один раз, не меняется). */
    fun register(owner: String, nick: String, device: String) = setSettings {
        it.copy(registered = true, ownerName = owner.trim(), nickname = nick.trim(), deviceLabel = device.trim(),
            deviceUid = it.deviceUid.ifEmpty { "dx-" + Store.newId() + Store.newId() })
    }

    /** Версия программы определяет, какие разделы вообще бывают: Deixis — без учебника, Education — без церковного раздела. */
    fun forEdition(s: AppSettings): AppSettings {
        val e = platform.edition
        return s.copy(
            education = if (!e.textbook) false else if (e.textbookFixed) true else s.education,
            church = if (!e.church) false else s.church,
            role = e.fixedRole ?: if (e.roles) s.role else UserRole.TEACHER,
        )
    }

    /** Ученик (версия Education) — только пользователь: показ, чтение, игры; управление экранами, данными и уроками — у учителя. */
    val isTeacher: Boolean get() = settings.value.role == UserRole.TEACHER
    fun can(f: RoleFeature): Boolean = !guest.value && RoleAccess.can(settings.value.role, f)

    // ——— Приглашённый докладчик ———
    // Роль гостя приходит не из списка устройств (Peers), а из того, как пульт вошёл: по 12-значному коду приглашения.
    // Запоминается рядом с токеном экрана; пока такой экран среди подключённых — пульт гостя.
    private val guestTick = MutableStateFlow(0)
    private fun guestKey(t: Target) = "${key(t)}.guest"
    private fun markGuest(t: Target, on: Boolean) {
        prefs.edit { if (on) putInt(guestKey(t), 1) else remove(guestKey(t)) }
        guestTick.value++
    }
    /** Этот пульт — гость хотя бы на одном подключённом экране: ему скрыты управление залом и настройки администратора. */
    val guest: StateFlow<Boolean> by lazy { combine(outs, guestTick) { l, _ -> l.any { prefs.getInt(guestKey(it.target), 0) == 1 } }.stateIn(scope, SharingStarted.Eagerly, false) }

    /** Приглашение докладчика на [hours] часов у главного экрана; null — экран не выдал (нет прав, старая версия, нет связи). */
    suspend fun guestInvite(hours: Int): app.deixis.core.AdminCodeInfo? = primary.value?.client?.let { withContext(Dispatchers.IO) { runCatching { it.guestInvite(hours) }.getOrNull() } }

    /** Отозвать неиспользованные приглашения; false — не вышло. */
    suspend fun revokeGuestInvites(): Boolean = primary.value?.client?.let { withContext(Dispatchers.IO) { runCatching { it.revokeGuestInvites() }.getOrDefault(false) } } ?: false

    fun setSettings(change: (AppSettings) -> AppSettings) {
        val before = settings.value.logo to settings.value.logoImage
        edit { it.copy(settings = forEdition(change(it.settings))) }
        // Язык пульта меняется сразу: корень интерфейса пересоздаётся по I18n.flow.
        I18n.apply(data.value.settings.lang)
        // Другой вид «Логотипа» или своя картинка видны сразу, если логотип сейчас в зале.
        if (settings.value.logo to settings.value.logoImage != before && mode.value == Mode.LOGO) outs.value.forEach { sendMode(it, Mode.LOGO) }
        // Регистр меняется сразу и в зале.
        live.value?.let { c -> if (c.slide is Slide.Text || c.slide is Slide.Scripture) deliver(c) }
    }

    // ——— Пульт Holyrics: Библия Deixis показывает стихи в Holyrics ———

    /** Что умеет пульт Holyrics для вкладки «Библия»; задаёт HolyricsSource. */
    interface HolyricsRemote {
        fun showBible(p: BiblePick)
        fun toggleKey(key: app.deixis.core.HolyricsKey)
    }
    var holyricsRemote: HolyricsRemote? = null
    /** Последнее место, отправленное в Holyrics из «Библии» (в режиме пульта Holyrics это и есть «в зале»). */
    val holyricsVerse = MutableStateFlow<BiblePick?>(null)
    /** Режим «Пульт Holyrics»: Библия, «Чёрный» и «Очистить» идут в Holyrics. */
    fun toHolyrics(): Boolean = settings.value.workMode == WorkMode.HOLYRICS && holyricsRemote != null

    fun item(id: String?): LibItem? = id?.let { i -> data.value.items.firstOrNull { it.id == i } ?: carried[i] }

    /**
     * Что сейчас в зале, но уже не в библиотеке открытого профиля (элемент удалили или сменили профиль):
     * показ продолжается — «Дальше» листает его же, тем же оформлением, — пока в зал не уйдёт другое.
     */
    private val carried = mutableMapOf<String, LibItem>()
    private val carriedStyles = mutableMapOf<String, TextStyle>()

    /** Унести элемент из зала (и отсчёт) с собой: вызывается перед удалением и сменой профиля. */
    private fun carryLive() {
        carried.clear(); carriedStyles.clear()
        for (id in listOfNotNull(live.value?.source?.itemId, timer.value?.itemId)) {
            data.value.items.firstOrNull { it.id == id }?.let { carried[id] = it }
        }
        live.value?.source?.itemId?.let { id -> carriedStyles[id] = styleFor(live.value).let { st -> if (settings.value.caps) st.copy(caps = false) else st } }
    }

    /** Модули Библии: встроенные копируются при первом запуске, поэтому открываются не на главном потоке. */
    val bible by lazy { BibleLibrary(platform) }
    val bibleModules = MutableStateFlow<List<app.deixis.core.BibleModule>>(emptyList())
    /** Вкладка «Библия»: открытое место и история живут вместе с пультом. */
    val desk by lazy { BibleDesk(this, scope) }

    // ——— Экраны ———
    private val found = MutableStateFlow<List<Target>>(emptyList())

    /** Имя экрана Deixis по адресу (Deixis для компьютера рядом с Holyrics): подпись найденного Holyrics. */
    fun screenName(host: String): String? = found.value.firstOrNull { it.host == host }?.name
    private val cable = MutableStateFlow<Target?>(null)
    /** Адреса экранов, введённые вручную или взятые из QR: те, что уже подключались, помнятся между запусками ([persistManual]). */
    private val manual = MutableStateFlow<List<Target>>(readManual())
    val dlna: DlnaOut = platform.dlna ?: NoDlna

    /** Все экраны, которые видит телефон: кабель или Миракаст, найденные в сети, введённые вручную, DLNA. */
    val targets: StateFlow<List<Target>> = combine(cable, found, manual, dlna.found) { c, f0, m, d ->
        // Свой же экран (компьютер), найденный в сети, — не второй экран, а тот же.
        val f = f0.filter { x -> c == null || x.id != c.id }
        listOfNotNull(c) + f + m.filter { x -> f.none { it.id == x.id || (it.host == x.host && it.port == x.port) } } +
            d.map { Target(it.id, it.name, it.host, 0, Target.Kind.DLNA) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val outs = MutableStateFlow<List<Output>>(emptyList())
    private val dlnaTarget = MutableStateFlow<Target?>(null)
    val needPin = MutableStateFlow<Target?>(null)
    /** Имя экрана, которому предложено отправить файлы текущего сетлиста заранее; null — предложения нет. */
    val syncOffer = MutableStateFlow<String?>(null)
    private val syncAsked = HashSet<String>()
    fun answerSyncOffer(yes: Boolean) {
        syncOffer.value = null
        if (yes) scope.launch { messages.emit(if (sendSetAhead() > 0) L.sendingBackground else L.noScreens) }
    }

    /** Имена экранов, до которых не дошла последняя команда («чёрный», пауза, громкость); пусто — всё доставлено. */
    val undelivered: StateFlow<List<String>> = outs.flatMapLatest { list ->
        if (list.isEmpty()) flowOf(emptyList())
        else combine(list.map { o -> o.missed.map { m -> if (m.isEmpty()) null else nameOf(o.target, null) } }) { it.toList().filterNotNull() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Подключённые экраны с состоянием: показ идёт на все сразу. */
    val outputs: StateFlow<List<OutputView>> = outs.flatMapLatest { list ->
        if (list.isEmpty()) flowOf(emptyList())
        else combine(list.map { o -> combine(o.client.connection, o.syncing, o.client.latency) { conn, sync, ms -> view(o.target, conn, sync, ms) } }) { it.toList() }
    }.combine(dlnaTarget) { list, d -> list + listOfNotNull(d?.let { OutputView(it, OutState.ONLINE, null) }) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Пока подключён хотя бы один экран, связь держит видимая служба: в фоне Android иначе усыпляет сеть. */
    fun keepAlive() {
        if (outs.value.isNotEmpty() || dlnaTarget.value != null) platform.keepAlive()
    }

    private val keepAliveJob = scope.launch {
        outputs.map { it.isNotEmpty() }.distinctUntilChanged().collect { if (it) platform.keepAlive() }
    }

    private fun view(t: Target, c: Connection, sync: Int, ms: Int?) = OutputView(
        t,
        when {
            c is Connection.Connected && sync > 0 -> OutState.SYNC
            c is Connection.Connected -> OutState.ONLINE
            // Экран прислал то, чего этот пульт не разбирает: вводить PIN бессмысленно, нужно обновить пульт.
            c is Connection.Denied && c.reason == DenyReason.INCOMPATIBLE_VERSION -> OutState.OFFLINE
            c is Connection.Denied -> OutState.PIN
            c is Connection.Lost -> OutState.OFFLINE
            else -> OutState.CONNECTING
        },
        (c as? Connection.Connected)?.receiver,
        ms,
    )

    /** Главный экран: по нему видно состояние показа, через него идут зрители, трансляция и Holyrics. */
    private val primary: StateFlow<Output?> = outs.map { it.firstOrNull() }.stateIn(scope, SharingStarted.Eagerly, null)
    val receiverState: StateFlow<ReceiverState?> = primary.flatMapLatest { it?.client?.state ?: dlna.state }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val receiverInfo: StateFlow<ReceiverInfo?> = primary.flatMapLatest { o -> o?.client?.connection?.map { (it as? Connection.Connected)?.receiver } ?: flowOf(null) }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val viewUrl: StateFlow<String?> = primary.flatMapLatest { o ->
        o?.client?.viewKey?.map { k ->
            when {
                k == null || o.target.kind == Target.Kind.CABLE || o.target.kind == Target.Kind.MIRACAST -> null
                // Свой экран — по 127.0.0.1, а зрителям нужен адрес этого устройства в сети.
                o.target.kind == Target.Kind.LOCAL -> platform.lanAddress?.let { "http://$it:${o.target.port}/view?k=$k" }
                else -> o.client.viewUrl()
            }
        } ?: flowOf(null)
    }.stateIn(scope, SharingStarted.Eagerly, null)
    val viewLocalUrl: StateFlow<String?> = primary.flatMapLatest { o ->
        o?.client?.viewKey?.map { k -> if (k != null && o.target.kind == Target.Kind.NETWORK) o.client.viewLocalUrl() else null } ?: flowOf(null)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Код открытого класса, если он есть: подставляется в QR «Войти в класс». Заполняет раздел «Класс» при открытии комнаты. */
    val classCode = MutableStateFlow<String?>(null)

    /** Адрес главного экрана без пути (`http://ip:порт`): от него строятся ссылки QR на класс и учебник. */
    fun qrBase(): String? = QrTargets.baseOf(viewUrl.value)

    /** Одноразовая ссылка входа учителя администратором со второго устройства; null — экран не выдал. Только для пульта. */
    suspend fun teacherCode(): app.deixis.core.AdminCodeInfo? = primary.value?.client?.let { withContext(Dispatchers.IO) { it.adminCode() } }

    /** Формат экрана в зале для проверки интерфейса без экрана (только отладочная сборка). */
    val testRatio = MutableStateFlow<Float?>(null)

    // ——— «Сейчас» и «Предпросмотр» ———
    val live = MutableStateFlow<Cue?>(null)
    val preview = MutableStateFlow<Cue?>(null)
    /** Правка оформления: видна только в предпросмотре до «Применить в зал». */
    val draft = MutableStateFlow<TextStyle?>(null)
    /** Режим, если экранов нет (для полосы кнопок); с экраном — его состояние. */
    private val localMode = MutableStateFlow(Mode.NORMAL)
    val mode: StateFlow<Mode> = combine(receiverState, localMode) { s, m -> s?.mode ?: m }.stateIn(scope, SharingStarted.Eagerly, Mode.NORMAL)

    val sharing = MutableStateFlow(false)
    private var screenStream: ScreenStream? = null

    private var browseJob: Job? = null
    private var dlnaSearch: Job? = null

    init {
        // Журналы экранов забираются сами: с проектора или ТВ-бокса их не достать, а разбирать лаги и сбои надо по ним.
        scope.launch(Dispatchers.IO) { delay(10_000); while (true) { runCatching { collectScreenLogs() }; delay(SCREEN_LOG_EVERY_MS) } }
    }

    init {
        // Язык пульта — до первых сообщений; дальше следует за настройками (восстановление копии, другой профиль).
        I18n.apply(store.data.settings.lang)
        scope.launch { settings.collect { I18n.apply(it.lang) } }
        scope.launch(Dispatchers.IO) {
            bibleModules.value = runCatching { bible.modules() }.getOrDefault(emptyList())
            warmScripture()
        }
        watchCountdown()
        if (store.recovered) scope.launch { messages.emit(L.libRecovered) }
        if (store.skippedNewer > 0) scope.launch { messages.emit(L.libNewer(store.skippedNewer)) }
        // Ежедневная резервная копия при запуске.
        scope.launch(Dispatchers.IO) { runCatching { backups.daily(store.data) } }
        edit { it.copy(settings = forEdition(it.settings)) }
        seedDemo()
        convertOldDocuments()
        // Прежние настройки (до библиотеки) переносятся один раз.
        val old = platform.prefs("settings")
        if (old.contains("caps") || old.contains("church")) {
            edit { it.copy(settings = it.settings.copy(caps = old.getBoolean("caps", false), church = old.getBoolean("church", true))) }
            old.edit { clear() }
        }
        // Экраны, к которым подключались, подключаются снова, как только найдутся.
        scope.launch {
            targets.collect { list ->
                val want = prefs.getStringSet("outputs", emptySet()).orEmpty()
                list.filter { it.kind != Target.Kind.DLNA && it.id in want && outs.value.none { o -> o.target.id == it.id } }
                    .forEach { t -> prefs.getString(key(t), null)?.let { open(t, it) } }
            }
        }
    }

    /** Место в уроке, на котором остановились: книга, глава, урок и страница. Запоминается при каждом листании. */
    data class LastLesson(val bookId: String, val chapterId: String, val lessonId: String, val page: Int, val title: String = "")

    private val lessonPos = platform.prefs("bookpos")

    fun lastLesson(): LastLesson? {
        val b = lessonPos.getString("book", null) ?: return null
        val ch = lessonPos.getString("chapter", null) ?: return null
        val l = lessonPos.getString("lesson", null) ?: return null
        return LastLesson(b, ch, l, lessonPos.getInt("page", 0), lessonPos.getString("title", null).orEmpty())
    }

    /** Пульт на виду у оператора (экран открыт). Сам по себе поиск не включает: см. [searching] и [DISCOVERY_NEED_MS]. */
    private val pultVisible = MutableStateFlow(false)
    /** Сколько экранов интерфейса сейчас показывают список экранов («Подключить», «Устройства»). */
    private val searchScreens = MutableStateFlow(0)
    private var discoveryWatch: Job? = null

    /**
     * Экран подключения открыт ([on]) или закрыт: пока он открыт, идёт поиск экранов. Вызывается парой из composable
     * (DisposableEffect), счётчик не даёт двум открытым спискам выключить поиск друг другу.
     */
    fun searching(on: Boolean) { searchScreens.update { (it + if (on) 1 else -1).coerceAtLeast(0) } }

    /**
     * Сеть — только по действию оператора: поиск идёт, пока пульт на виду и (открыт список экранов, либо потеряна связь
     * с запомненным экраном — первые [DISCOVERY_NEED_MS] после потери или запуска). Остальное время опрос молчит.
     */
    fun startDiscovery() {
        pultVisible.value = true
        if (discoveryWatch != null) return
        discoveryWatch = scope.launch {
            pultVisible.flatMapLatest { visible ->
                if (!visible) flowOf(false)
                else combine(searchScreens, lostRemembered()) { n, lost -> n > 0 || lost }
            }.distinctUntilChanged().collectLatest { on -> if (on) startBrowse() else stopBrowse() }
        }
        probeKnownLoop()
    }

    fun stopDiscovery() { pultVisible.value = false }

    /**
     * Есть запомненный экран без связи, и его окно ещё открыто. У каждого потерянного экрана своё окно в [DISCOVERY_NEED_MS] ([LostWindows]):
     * недоступный экран не держит опрос вечно, но и не глушит автопереподключение остальных (прежде был один общий признак на всех).
     */
    private fun lostRemembered(): kotlinx.coroutines.flow.Flow<Boolean> = kotlinx.coroutines.flow.channelFlow {
        val windows = LostWindows(DISCOVERY_NEED_MS)
        outputs.map {
            val want = prefs.getStringSet("outputs", emptySet()).orEmpty()
            want.filter { id -> it.none { v -> v.target.id == id && (v.state == OutState.ONLINE || v.state == OutState.SYNC) } }.toSet()
        }.distinctUntilChanged().collectLatest { lost ->
            val until = windows.update(lost, System.currentTimeMillis())
            while (true) {
                val left = until - System.currentTimeMillis()
                send(left > 0)
                if (left <= 0) break
                delay(left)
            }
        }
    }.distinctUntilChanged()

    /**
     * Раз в [KNOWN_PROBE_MS], пока пульт на виду и поиск выключен: короткая проба запомненных адресов потерянных экранов (десяток соединений,
     * не подсеть). Экран ушёл на другой порт из 47830–47839 или сменил адрес на запомненный — его связь переносится туда ([relocateOutputs]).
     */
    private fun probeKnownLoop() = scope.launch(Dispatchers.IO) {
        pultVisible.flatMapLatest { v -> if (!v) kotlinx.coroutines.flow.emptyFlow<Unit>() else kotlinx.coroutines.flow.flow { while (true) { delay(KNOWN_PROBE_MS); emit(Unit) } } }.collect {
            if (browseJob != null) return@collect
            val k = knownAddresses()
            if (k.isEmpty()) return@collect
            val hits = runCatching { Discovery.probeKnown(k) }.getOrDefault(emptyList())
            if (hits.isNotEmpty()) relocateOutputs(hits.map { Target(it.id, it.name, it.host, it.port, Target.Kind.NETWORK, it.platform) })
        }
    }

    // Счётчик пользователей блокировки multicast: поиск экранов и синхронизация берут её независимо, и один не должен снимать её у другого.
    private val multicastUsers = java.util.concurrent.atomic.AtomicInteger(0)
    private fun multicastOn() { if (multicastUsers.incrementAndGet() == 1) platform.multicast(true) }
    private fun multicastOff() { if (multicastUsers.updateAndGet { (it - 1).coerceAtLeast(0) } == 0) platform.multicast(false) }

    private fun startBrowse() {
        if (browseJob != null) return
        multicastOn()
        browseJob = scope.launch(Dispatchers.IO) {
            // Сеть сменилась (Wi-Fi включили, переключили, точка доступа появилась или пропала) — поиск открывается заново на новом
            // адресе: JmDNS привязан к интерфейсу, опрос — к подсети. Сети нет — ждём её, ничего не опрашивая.
            Discovery.netFlow(kicks = platform.networkKicks).collectLatest { net ->
                // Найденное в прежней сети теперь недостижимо: показывать его — вводить в заблуждение. Связь с подключёнными не трогается.
                found.value = emptyList()
                if (net == null) { Discovery.reportNoNet(); return@collectLatest }
                try {
                    Discovery.browse(net.address, net.prefix, known = ::knownAddresses, calm = ::allRememberedConnected, extra = net.others).collect { list ->
                        found.value = list.map { Target(it.id, it.name, it.host, it.port, Target.Kind.NETWORK, it.platform) }
                        relocateOutputs(found.value)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    app.deixis.diag.Log.w("net", "поиск экранов остановился", e)
                }
            }
        }
        dlnaSearch = dlna.search(scope)
    }

    // ——— Адреса экранов между запусками ———
    private val netPrefs = platform.prefs("net")

    /** Все запомненные экраны на связи: опрос подсети можно делать редко. Пусто или кто-то не на связи — обычная частота. */
    private fun allRememberedConnected(): Boolean {
        val want = prefs.getStringSet("outputs", emptySet()).orEmpty()
        return want.isNotEmpty() && want.all { id -> outs.value.any { it.target.id == id && it.client.connection.value is Connection.Connected } }
    }

    /**
     * Куда ещё стучаться при поиске, кроме своей подсети: последний известный адрес каждого запомненного экрана
     * (он мог остаться на нестандартном порту или в соседней сети) и введённые вручную. Те, что сейчас на связи, не нужны.
     */
    private fun knownAddresses(): List<HostPort> {
        val live = outs.value.filter { it.client.connection.value is Connection.Connected }.map { it.target.id }.toSet()
        val out = LinkedHashSet<HostPort>()
        for (id in prefs.getStringSet("outputs", emptySet()).orEmpty()) {
            if (id in live) continue
            val a = netPrefs.getString("addr.$id", null) ?: continue
            val port = a.substringAfterLast(':', "").toIntOrNull() ?: continue
            out += HostPort(a.substringBeforeLast(':'), port)
        }
        for (t in manual.value) if (t.id !in live && t.kind == Target.Kind.MANUAL) out += HostPort(t.host, t.port)
        return out.toList()
    }

    /** Экран ответил по этому адресу: запомнить его как последний известный (и, если введён вручную, — на следующий запуск). */
    private fun rememberAddress(t: Target) {
        if (t.kind != Target.Kind.NETWORK && t.kind != Target.Kind.MANUAL) return
        netPrefs.edit { putString("addr.${t.id}", "${t.host}:${t.port}") }
        if (t.kind == Target.Kind.MANUAL) persistManual(t)
    }

    private fun persistManual(t: Target) {
        val rows = (readManual().filter { it.id != t.id && !(it.host == t.host && it.port == t.port) } + t).takeLast(MANUAL_KEEP)
        netPrefs.edit { putString("manual", rows.joinToString("\n") { listOf(it.id, it.host, it.port, it.name, it.platform).joinToString("\t") { f -> f.toString().replace('\t', ' ').replace('\n', ' ') } }) }
    }

    /**
     * «Забыть» запомненный адрес, введённый вручную: он уходит из списка, опрос по нему прекращается и на следующий запуск
     * не вспоминается. Экран, найденный в сети обычным поиском, остаётся в списке. Сопряжение (токен) не трогается.
     */
    fun forgetManual(t: Target) {
        if (t.kind != Target.Kind.MANUAL) return
        manual.value = manual.value.filter { it.id != t.id && !(it.host == t.host && it.port == t.port) }
        val rows = readManual().filter { it.id != t.id && !(it.host == t.host && it.port == t.port) }
        netPrefs.edit {
            putString("manual", rows.joinToString("\n") { listOf(it.id, it.host, it.port, it.name, it.platform).joinToString("\t") { f -> f.toString().replace('\t', ' ').replace('\n', ' ') } })
            putString("addr.${t.id}", null)
        }
        if (found.value.none { it.id == t.id } && outs.value.none { it.target.id == t.id }) remember(t, false)
    }

    private fun readManual(): List<Target> = runCatching {
        platform.prefs("net").getString("manual", null).orEmpty().lines().mapNotNull { row ->
            val f = row.split('\t')
            if (f.size < 5 || f[1].isBlank()) null
            else f[2].toIntOrNull()?.let { port -> Target(f[0], f[3], f[1], port, Target.Kind.MANUAL, f[4]) }
        }
    }.getOrDefault(emptyList())

    /**
     * Экран, с которым связь потеряна, снова найден в сети с тем же id, но по другому адресу (сменился IP, другая сеть):
     * дальнейшие попытки идут на новый адрес. Пока связь есть, адрес не трогается.
     */
    private fun relocateOutputs(list: List<Target>) {
        // Поиск работает в потоке ввода-вывода, а список экранов и их адреса меняет главный: переезд — только там.
        scope.launch {
            for (o in outs.value) {
                val f = list.firstOrNull { it.id == o.target.id && it.kind == Target.Kind.NETWORK } ?: continue
                if (o.target.kind == Target.Kind.LOCAL || (f.host == o.target.host && f.port == o.target.port)) continue
                if (o.client.relocate(f.host, f.port)) { o.target = o.target.copy(host = f.host, port = f.port); rememberAddress(o.target) }
            }
        }
    }

    private fun stopBrowse() {
        // Блокировку снимает только тот, кто её взял: stopBrowse зовётся и без запущенного поиска, и при работающей синхронизации.
        val was = browseJob != null
        browseJob?.cancel(); browseJob = null
        dlnaSearch?.cancel(); dlnaSearch = null
        if (was) multicastOff()
    }

    fun isConnected(t: Target) = outs.value.any { it.target.id == t.id || (it.client.connection.value as? Connection.Connected)?.receiver?.id == t.id } ||
        dlnaTarget.value?.id == t.id
    fun isPaired(t: Target) = t.kind == Target.Kind.DLNA || prefs.getString(key(t), null) != null

    /** Подключает экран к показу; первый раз спрашивает PIN. */
    fun connect(t: Target) {
        if (isConnected(t)) return
        if (t.kind == Target.Kind.DLNA) {
            val r = dlna.found.value.firstOrNull { it.id == t.id } ?: return
            scope.launch {
                runCatching { dlna.open(r, scope) }.onSuccess { dlnaTarget.value = t; live.value?.let(::deliver) }
                    .onFailure { messages.emit("«${r.name}»: ${it.message}") }
            }
            return
        }
        val token = prefs.getString(key(t), null)
        if (token != null) { open(t, token); return }
        // Свои устройства с общим ключом входят без PIN; не вышло (у экрана другой ключ) — обычный запрос PIN.
        // Пустой или негодный ключ экосистемы не отправляется: экран считал бы это неверным PIN и тратил бы попытки настоящего.
        val eco = settings.value.ecosystemKey.takeIf { app.deixis.core.Ecosystem.valid(it) }
        val adminKey = adminKey()
        if ((eco == null && adminKey == null) || t.kind == Target.Kind.LOCAL) { needPin.value = t; return }
        scope.launch {
            val c = client(t)
            try {
                // Deixis Dev: подпись ключом автора пускает администратором на любое устройство без PIN; не вышло — ключ экосистемы, затем PIN.
                // Подпись, которую не удалось собрать (старый экран, плохой ключ), на экран не уходит и попыток не тратит;
                // отказ «слишком много попыток» второй заход не повторяет.
                var locked = false
                val tk = adminKey?.let { k ->
                    val si = runCatching { c.info() }.getOrNull()
                    (if (si != null) app.deixis.core.DevAuth.proofFor(k, senderName(), si.id, si.appVersion)
                    else app.deixis.core.DevAuth.proof(k, senderName()))?.let { pr ->
                        val ca = client(t)
                        try {
                            try { ca.pair(pr) } catch (e: PairingException) { if (e.reason == DenyReason.TOO_MANY_ATTEMPTS) locked = true; null } catch (e: Exception) { null }
                        } finally { ca.close() }
                    }
                } ?: if (eco != null && !locked) c.pair(app.deixis.core.Ecosystem.proof(eco, senderName())) else throw PairingException(DenyReason.WRONG_PIN)
                prefs.edit { putString(key(t), tk) }
                open(t, tk)
                messages.emit(L.connectedTo(t.name))
            } catch (e: Exception) { needPin.value = t } finally { c.close() }
        }
    }

    /** Связь с подключённым экраном — для листа «Устройство (Dev)»; null — экран не подключён. */
    fun clientOf(t: Target): SenderClient? = outs.value.firstOrNull { it.target.id == t.id }?.client

    /** Обновление подключённого экрана (ТВ, проектор, компьютер). null — этот экран так не обновляется. */
    suspend fun screenUpdate(t: Target, req: app.deixis.core.UpdateRequest? = null): app.deixis.core.UpdateState? =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { runCatching { it.update(req) }.getOrNull() }

    /** Трансляция экрана компьютера: список или выбор источника ([select] — id, пустая строка — стоп). null — не компьютер. */
    suspend fun screenCapture(t: Target, select: String? = null): app.deixis.core.CaptureState? =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { runCatching { it.capture(select) }.getOrNull() }

    /** Экран и его QR с кодом: к нему подключается новый телефон или пульт. */
    data class ConnectInfo(val target: Target, val name: String, val pin: String, val uri: String?, val shown: Boolean, val appUri: String? = null, val shownKind: String = "web")

    /** QR и PIN каждого подключённого экрана Deixis — свой экран компьютера первым. */
    suspend fun connectInfos(): List<ConnectInfo> = outs.value
        .filter { it.client.connection.value is Connection.Connected }
        .sortedBy { if (it.target.kind == Target.Kind.LOCAL) 0 else 1 }
        .mapNotNull { o ->
            val p = withContext(Dispatchers.IO) { o.client.pairingInfo() } ?: return@mapNotNull null
            val name = if (o.target.kind == Target.Kind.LOCAL) L.thisComputerHead else o.info()?.name ?: o.target.name
            ConnectInfo(o.target, name, p.pin, p.uri, o.client.state.value?.connectCard == true, p.appUri, o.client.state.value?.connectKind ?: "web")
        }

    /** «QR и код на экран» — заставка подключения на экране [t] (или убрать её). false — экран не умеет (старая версия). */
    /** QR входа в игру на главном экране (или убрать); показан ли он сейчас. */
    suspend fun playCard(on: Boolean): Boolean = primary.value?.client?.let { withContext(Dispatchers.IO) { it.connectCard(on, "play") } } ?: false
    fun playCardShown(): Boolean = primary.value?.client?.state?.value?.let { it.connectCard && it.connectKind == "play" } == true

    suspend fun connectCard(t: Target, on: Boolean, kind: String = "web"): Boolean =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { withContext(Dispatchers.IO) { it.connectCard(on, kind) } } ?: false

    /**
     * Диагностика: это устройство и каждый подключённый экран Deixis. Пара — название и отчёт
     * (null — экран не ответил: старая версия или нет связи).
     */
    suspend fun diagnoseAll(): List<Pair<String, app.deixis.diag.DiagReport?>> {
        val lang = I18n.lang.code
        val me = withContext(Dispatchers.IO) {
            app.deixis.diag.Diagnostics.run(platform.diagnostics(), app.deixis.diag.Lang(lang), platform.deviceName, platform.appLabel)
        }
        val screens = outs.value.filter { it.client.connection.value is Connection.Connected && it.target.kind != Target.Kind.LOCAL }
        // Свой экран компьютера проверяется вместе с пультом: тот же процесс, отдельный отчёт не нужен — но его проверки нужны.
        val local = outs.value.firstOrNull { it.target.kind == Target.Kind.LOCAL && it.client.connection.value is Connection.Connected }
        val localReport = local?.let { o -> withContext(Dispatchers.IO) { runCatching { o.client.diagnostics(lang) }.getOrNull() } }
        val mine = if (localReport != null) me.copy(checks = me.checks + localReport.checks.filter { r -> me.checks.none { it.id == r.id } }) else me
        return listOf(L.thisDevice to mine) + screens.map { o ->
            (o.info()?.name ?: o.target.name) to withContext(Dispatchers.IO) { runCatching { o.client.diagnostics(lang) }.getOrNull() }
        }
    }

    /** Отчёт целиком: итоги проверок и журналы этого устройства и экранов — текстом для автора. */
    suspend fun diagnosticsText(reports: List<Pair<String, app.deixis.diag.DiagReport?>>): String = buildString {
        for ((name, r) in reports) {
            appendLine("===== $name =====")
            appendLine(r?.toText() ?: L.diagNoAnswer)
            appendLine()
        }
        appendLine("===== ${L.diagLogOf(platform.deviceName)} =====")
        appendLine(app.deixis.diag.Log.logFile?.takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }
            ?: app.deixis.diag.Log.recent().joinToString("\n"))
        // Новый запуск (в том числе после обновления) начинает журнал заново: прежний — отдельным блоком, а не потерян.
        app.deixis.diag.Log.previousFile?.let { f ->
            val old = runCatching { f.readText() }.getOrNull()?.takeLast(MAX_SCREEN_LOG)?.takeIf { it.isNotBlank() }
            if (old != null) {
                appendLine()
                appendLine("===== ${L.diagPrevLogOf(platform.deviceName)} =====")
                appendLine(old)
            }
        }
        for (o in outs.value.filter { it.client.connection.value is Connection.Connected }) {
            val log = withContext(Dispatchers.IO) { runCatching { o.client.screenLog() }.getOrNull() } ?: continue
            appendLine()
            appendLine("===== ${L.diagLogOf(o.info()?.name ?: o.target.name)} =====")
            appendLine(log.takeLast(MAX_SCREEN_LOG))
        }
    }

    private fun Output.info() = (client.connection.value as? Connection.Connected)?.receiver

    private val screenLogDir: File get() = File(platform.filesDir, "screen-logs").apply { mkdirs() }

    /** Забрать журналы всех подключённых экранов и сохранить у пульта; экран перезапустили — прежний журнал остаётся рядом. */
    private suspend fun collectScreenLogs() {
        for (o in outs.value.filter { it.client.connection.value is Connection.Connected && it.target.kind != Target.Kind.LOCAL }) {
            val text = runCatching { o.client.screenLog() }.getOrNull()?.takeLast(MAX_SCREEN_LOG)?.takeIf { it.isNotBlank() } ?: continue
            val safe = (o.info()?.name ?: o.target.name).filter { it.isLetterOrDigit() || it in " -_" }.trim().ifEmpty { "screen" }
            val f = File(screenLogDir, "$safe.txt")
            if (f.isFile) {
                val old = runCatching { f.readText() }.getOrDefault("")
                // Другая первая строка — экран запускали заново: прежний журнал не затираем.
                if (old.isNotBlank() && old.lineSequence().firstOrNull() != text.lineSequence().firstOrNull()) runCatching { f.copyTo(File(screenLogDir, "$safe.prev.txt"), overwrite = true) }
            }
            runCatching { f.writeText(text) }
        }
    }

    /** Сохранённые журналы экранов: самый свежий первым. */
    fun savedScreenLogs(): List<File> = screenLogDir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }?.sortedByDescending { it.lastModified() }.orEmpty()

    /** Мониторы подключённого компьютера: без [set] — список, с ним — включить или сменить раскладку. null — не компьютер. */
    suspend fun screenOutputs(t: Target, set: app.deixis.core.MonitorRequest? = null): app.deixis.core.OutputsState? =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { runCatching { it.outputs(set) }.getOrNull() }

    /** Приём AirPlay на подключённом экране: без [on] — состояние. null — сборка экрана без AirPlay или старая версия. */
    /** Доступ к экрану по сети (администратор): [next] null — прочитать, иначе записать. null в ответе — нет прав или старая версия экрана. */
    suspend fun screenAccess(t: Target, next: app.deixis.core.AccessPolicy? = null): app.deixis.core.AccessPolicy? =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { withContext(Dispatchers.IO) { runCatching { it.access(next) }.getOrNull() } }

    // ——— Питание экрана (только Deixis Dev, PowerUi.kt) ———
    /** Что экран умеет из питания; запоминает его MAC для «Разбудить». null — не умеет, не Dev или нет связи. */
    suspend fun screenPower(t: Target): app.deixis.core.PowerState? {
        val o = outs.value.firstOrNull { it.target.id == t.id } ?: return null
        o.info()?.mac?.takeIf { it.isNotBlank() }?.let { mac -> prefs.edit { putString("mac.${t.id}", mac) } }
        return withContext(Dispatchers.IO) { runCatching { o.client.powerState() }.getOrNull() }
    }

    suspend fun screenPowerDo(t: Target, action: app.deixis.core.PowerAction, confirm: Boolean = false): Boolean =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { withContext(Dispatchers.IO) { it.power(action, confirm) } } ?: false

    /** MAC экрана, если известен (ответ приёмника при подключении); пусто — будить нечем. */
    fun screenMac(t: Target): String = prefs.getString("mac.${t.id}", null).orEmpty()

    /** Магический пакет Wake-on-LAN на экран [t]; false — MAC неизвестен. */
    suspend fun wakeScreen(t: Target): Boolean {
        val mac = screenMac(t).takeIf { it.isNotBlank() } ?: return false
        return withContext(Dispatchers.IO) { app.deixis.core.WakeOnLan.send(mac, listOfNotNull("255.255.255.255", app.deixis.core.WakeOnLan.subnetBroadcast(t.host))) }
    }

    suspend fun screenAirPlay(t: Target, on: Boolean? = null): Boolean? =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { runCatching { it.airPlay(on) }.getOrNull() }

    fun disconnect(t: Target) {
        if (dlnaTarget.value?.id == t.id) { dlna.close(); dlnaTarget.value = null; return }
        val o = outs.value.firstOrNull { it.target.id == t.id } ?: return
        if (o === primary.value && (sharing.value || screenStream != null)) platform.stopScreenShare()
        close(o)
        remember(t, false)
        markGuest(t, false)
    }

    /** Повторить связь с экраном, который пропал. */
    fun retry(t: Target) {
        val o = outs.value.firstOrNull { it.target.id == t.id } ?: return connect(t)
        val token = prefs.getString(key(t), null) ?: return
        // Адрес — свежий: экран мог получить другой IP, пока пульт стучался по старому.
        val fresh = found.value.firstOrNull { it.id == t.id && it.kind == Target.Kind.NETWORK && t.kind != Target.Kind.LOCAL }
            ?.let { t.copy(host = it.host, port = it.port) } ?: t
        close(o)
        open(fresh, token)
    }

    /**
     * Связь с экраном с запомненным отпечатком его сертификата: по шифрованному каналу и только с ним.
     * Отпечаток узнан впервые (старое сопряжение, сопряжение по PIN) — запоминается рядом с токеном.
     */
    private fun client(t: Target): SenderClient {
        val k = key(t)
        // Свой экран (127.0.0.1) — без шифрования: связь не выходит из устройства (запомненное прежде не берётся).
        val c = if (t.kind == Target.Kind.LOCAL) SenderClient(t.host, t.port, senderName(), linkScope).apply { sameDevice = true }
        else SenderClient(t.host, t.port, senderName(), linkScope, prefs.getInt("$k.tp", 0), prefs.getString("$k.fp", null))
        c.onPinned = { tp, fp -> prefs.edit { putInt("$k.tp", tp); putString("$k.fp", fp) } }
        // Deixis Dev объявляет себя при сопряжении: права администратора-разработчика экран даёт только вместе с ключом экосистемы.
        c.edition = platform.edition.id
        // Этот телефон — пульт оператора: подтверждает новые подключения к экрану.
        c.approver = true
        return c
    }

    /** Устройства, которые ввели верный PIN на экранах этого пульта и ждут «Разрешить». */
    val approvals: StateFlow<List<Approval>> = outs.flatMapLatest { list ->
        if (list.isEmpty()) flowOf(emptyList())
        else combine(list.map { o -> o.client.peers.map { p -> p?.requests.orEmpty().map { Approval(o.target, it) } } }) { it.toList().flatten() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun answerConnect(a: Approval, allow: Boolean) {
        outs.value.firstOrNull { it.target.id == a.target.id }?.client?.answer(a.request.id, allow)
    }

    /** Закрытый ключ автора, если это Deixis Dev и ключ сохранён («Ключ автора» в выдаче лицензий). */
    private fun adminKey(): String? =
        if (platform.edition != Edition.DEV) null else platform.prefs("license-dev").getString("priv", null)?.takeIf { it.isNotBlank() }

    /** Как экран видит этот телефон: имя профиля и устройство («Алексей · Redmi 9T»). */
    private fun senderName(): String {
        val p = profiles.value.let { ps -> ps.list.firstOrNull { it.id == ps.active } }
        return listOfNotNull(p?.name?.trim()?.takeIf { it.isNotEmpty() }, deviceName).joinToString(" · ")
    }

    /** Память экрана: операция по цели; null — нет связи или экран старый. [op] получает клиент экрана. */
    suspend fun screenStorage(t: Target, op: suspend (SenderClient) -> app.deixis.core.StorageInfo?): app.deixis.core.StorageInfo? =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { withContext(Dispatchers.IO) { runCatching { op(it) }.getOrNull() } }

    /** Звуковой выход экрана: без [name] — прочитать, с ним — выбрать (пусто — по умолчанию). null — экран не умеет или нет связи. */
    suspend fun screenAudioOut(t: Target, name: String? = null): app.deixis.core.AudioOutState? =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { withContext(Dispatchers.IO) { runCatching { it.audioOut(name) }.getOrNull() } }

    /** Светильник экрана (только Deixis Dev): без [put] — прочитать, с ним — записать. null — экран не светильник (не Dev, старая версия) или нет связи. */
    suspend fun screenLight(t: Target, put: app.deixis.core.light.LightPut? = null): app.deixis.core.light.LightInfo? =
        outs.value.firstOrNull { it.target.id == t.id }?.client?.let { withContext(Dispatchers.IO) { runCatching { it.light(put) }.getOrNull() } }

    /** Название файла в библиотеке по хэшу (на экране лежат только хэши); null — файла нет в библиотеке. */
    fun titleOfHash(sha: String): String? = data.value.items.firstOrNull { data.value.hashes[it.id]?.sha256.equals(sha, ignoreCase = true) }?.title

    fun pair(t: Target, pin: String) = scope.launch {
        val c = client(t)
        try {
            // Экран с открытым пультом оператора пускает только после «Разрешить» на нём: сказать об этом сразу.
            val token = c.pair(pin.trim()) { scope.launch { messages.emit(L.waitApproval(t.name)) } }
            prefs.edit { putString(key(t), token) }
            markGuest(t, pin.trim().length == app.deixis.core.Pairing.GUEST_CODE_LENGTH)
            needPin.value = null
            open(t, token)
            messages.emit(L.connectedTo(t.name))
        } catch (e: PairingException) {
            messages.emit(
                when (e.reason) {
                    DenyReason.WRONG_PIN -> L.wrongPin
                    DenyReason.TOO_MANY_ATTEMPTS -> L.tooMany
                    DenyReason.INCOMPATIBLE_VERSION -> L.oldVersion
                    DenyReason.UNKNOWN_TOKEN -> if (pin.trim().length == app.deixis.core.Pairing.GUEST_CODE_LENGTH) L.inviteExpired else L.unknownToken
                    DenyReason.UNTRUSTED_SCREEN -> L.untrustedScreen(t.name)
                    DenyReason.NOT_APPROVED -> L.notApproved(t.name)
                },
            )
        } catch (e: Exception) {
            // Причина — в журнал: тост «нет связи» её не показывает (отказ порта, TLS, таймаут).
            // i18n:off
            app.deixis.diag.Log.w(app.deixis.diag.Log.Tag.CONN, "Не удалось войти на ${t.name}: ${e::class.simpleName}: ${e.message}")
            // i18n:on
            messages.emit(L.noLinkWith(t.name))
        } finally {
            c.close()
        }
    }

    /** Адрес вида 192.168.1.20[:порт] или ссылка из QR-кода приёмника. */
    fun addManual(input: String) {
        val code = PairingCode.parse(input.trim())
        if (code != null) {
            if (code.alt.isEmpty()) { addFromCode(code, code.host); return }
            // QR с несколькими адресами экрана (Wi-Fi, своя точка доступа, кабель): все спрашиваются сразу, берётся первый, где отвечает
            // тот самый экран (тот же id и отпечаток); никто не ответил — основной адрес, как у старой версии.
            scope.launch {
                val host = withContext(Dispatchers.IO) { Discovery.firstReachable(code.hosts(), code.port, code.id, code.fingerprint) } ?: code.host
                addFromCode(code, host)
            }
            return
        }
        val host = input.trim().substringBefore(':')
        if (host.isEmpty()) return
        val port = input.substringAfter(':', "").toIntOrNull() ?: ReceiverServer.DEFAULT_PORT
        // Сначала спросить экран, кто он: тот же экран, найденный в сети, останется одним устройством,
        // с настоящим именем и тем же сопряжением. Экран старой версии или без ответа — по адресу.
        scope.launch {
            val probe = SenderClient(host, port, senderName(), linkScope)
            val info = try { probe.info() } catch (e: Exception) { null } finally { probe.close() }
            val t = if (info != null) Target(info.id, info.name, host, port, Target.Kind.MANUAL, info.platform)
            else Target("$host:$port", host, host, port, Target.Kind.MANUAL)
            if (isConnected(t)) { messages.emit(L.alreadyConnected(t.name)); return@launch }
            manual.value = manual.value.filter { it.id != t.id } + t
            connect(t)
        }
    }

    private fun addFromCode(code: PairingCode, host: String) {
        val t = Target(code.id.ifEmpty { "$host:${code.port}" }, code.name.ifEmpty { host }, host, code.port, Target.Kind.MANUAL)
        // Отпечаток из QR-кода — с самого экрана: ему верится сразу (и после переустановки экрана тоже).
        if (code.fingerprint.isNotEmpty()) prefs.edit { putInt("${key(t)}.tp", code.tlsPort); putString("${key(t)}.fp", code.fingerprint) }
        manual.value = manual.value.filter { it.id != t.id } + t
        pair(t, code.pin)
    }

    /** Тот же экран в нескольких видах (по адресу и найденный в сети): сравнение по id приёмника. */
    fun sameScreen(a: Target, o: OutputView): Boolean = a.id == o.target.id || a.id == o.info?.id

    /** Кабель HDMI или Миракаст: приёмник в этом же телефоне, сопряжение не нужно. */
    fun setCable(t: Target?, token: String?) {
        val old = cable.value
        if (t != null && token != null) {
            prefs.edit { putString(key(t), token) }
            cable.value = t
            // Тот же экран по другому адресу (приёмник начат заново) — переподключиться, а не слать в пустоту.
            if (!isConnected(t) || outs.value.none { it.target == t }) open(t, token)
        } else {
            old?.let { c -> outs.value.firstOrNull { it.target.id == c.id }?.let(::close) }
            cable.value = null
        }
    }

    fun cableToken(): String? = prefs.getString("cable", null)

    private fun open(t: Target, token: String) {
        val prev = outs.value.firstOrNull { it.target.id == t.id }
        prev?.let(::close)
        val c = client(t)
        c.connect(token)
        val o = Output(t, c)
        if (prev != null) {
            // Тот же экран заново (повтор связи, смена адреса): что оператор менял, а экран не подтвердил, не теряется.
            o.missed.value = prev.missed.value
            o.pendingVideo.putAll(prev.pendingVideo)
            o.dirtyShow = prev.dirtyShow
            o.dirtyOverlays = prev.dirtyOverlays
            o.stale = prev.stale
        } else {
            // Первое подключение к экрану: что оператор уже показал на этом пульте — уходит на экран; пустое состояние пульта
            // экран не затирает (в зале мог показывать другой пульт).
            if (localMode.value != Mode.NORMAL) o.missed.value = setOf(Missed.MODE)
            o.dirtyShow = live.value != null
            o.dirtyOverlays = !overlays.value.isEmpty
        }
        // Кабель — первым: он рядом и самый надёжный.
        val near = t.kind == Target.Kind.CABLE || t.kind == Target.Kind.MIRACAST || t.kind == Target.Kind.LOCAL
        outs.value = if (near) listOf(o) + outs.value else outs.value + o
        if (!near) remember(t, true)
        o.jobs = listOf(
            // «forbidden» — гость нажал то, что ему не положено: экран ничего не менял, это не сбой.
            scope.launch {
                c.errors.collect {
                    when (it.code) {
                        "forbidden" -> Unit
                        "missing_file" -> onMissingFile(o, it.message)
                        else -> messages.emit(it.message)
                    }
                }
            },
            scope.launch {
                var was = false
                c.connection.collect {
                    if (it is Connection.Denied && it.reason == DenyReason.UNTRUSTED_SCREEN) {
                        // По адресу экрана отвечает другой сертификат: токен туда не отправляется. Подключение заново —
                        // только по QR-коду с экрана (в нём настоящий отпечаток), а не по PIN, который ушёл бы чужому.
                        messages.emit(L.untrustedScreen(t.name))
                    }
                    if (it is Connection.Denied && it.reason == DenyReason.INCOMPATIBLE_VERSION) {
                        // Экран новее пульта (прислал то, чего пульт не разбирает) или версии протокола разошлись: связь не повторяется.
                        messages.emit(L.updatePultFor(t.name))
                    }
                    if (it is Connection.Denied && it.reason == DenyReason.UNKNOWN_TOKEN) {
                        // Приёмник дважды подряд (с паузой) ответил, что не знает телефон — забыл его (сброс, переустановка):
                        // спрашиваем PIN заново. Один такой ответ сопряжение не стирает.
                        // Гость — приглашение истекло: PIN у него нет, нужна новая ссылка.
                        val wasGuest = prefs.getInt(guestKey(t), 0) == 1
                        prefs.edit { remove(key(t)) }
                        if (wasGuest) { markGuest(t, false); messages.emit(L.inviteExpired); close(o); remember(t, false) } else needPin.value = t
                    }
                    // Подключился или вернулся — сразу получает то, что сейчас в зале. Если на экране уже
                    // ровно это, ничего не шлётся: видео не начинается заново, слайд не мигает.
                    val now = it is Connection.Connected
                    if (!now) o.refresh?.cancel()
                    // Что пульт послал, а связь оборвалась раньше подтверждения, — не доставлено: повторится при возврате связи.
                    if (!now || !was) noteUndelivered(o, c.takeUndelivered())
                    if (now && !was) {
                        rememberAddress(o.target)
                        refreshStored(o)
                        // Первое подключение к экрану за это включение пульта: предложить заранее отправить файлы текущего сетлиста.
                        if (syncAsked.add(o.target.id) && activeSet.value?.items.orEmpty().mapNotNull(::item).any(::canSendAhead)) syncOffer.value = o.target.name
                        restoreOn(o)
                        if (o.dirtyOverlays) sendOverlays(o, overlays.value)
                    }
                    was = now
                }
            },
            scope.launch {
                var last: String? = null
                c.state.collect { s -> s?.error?.takeIf { it != last }?.let { messages.emit(it) }; last = s?.error }
            },
        ) + listOfNotNull(if (platform.edition == Edition.DEV) scope.launch(Dispatchers.IO) { watchForLedger(o) } else null)
    }

    /**
     * Что пульт отправил, а связь оборвалась раньше подтверждения экрана: считается недоставленным и повторится по возвращении
     * связи (режим, показ, слой поверх, видеокоманды). Команда в мёртвое соединение иначе выглядела бы доставленной.
     */
    private fun noteUndelivered(o: Output, lost: List<app.deixis.core.Msg>) {
        for (m in lost) when (m) {
            is app.deixis.core.SetMode -> o.missed.value = o.missed.value + Missed.MODE
            is app.deixis.core.Show -> { o.dirtyShow = true; o.lastShown = null }
            is SetOverlays -> o.dirtyOverlays = true
            is VideoCommand -> if (m.action != VideoAction.SEEK) { o.pendingVideo[videoKey(m)] = m; o.missed.value = o.missed.value + Missed.VIDEO }
            else -> Unit
        }
    }

    private fun videoKey(cmd: VideoCommand) = when (cmd.action) { VideoAction.PLAY, VideoAction.PAUSE -> "playback"; else -> cmd.action.name }

    /**
     * Экран вернулся. Досылается только то, что оператор менял на этом пульте, пока связи не было (или что экран не подтвердил):
     * режим («Чёрный», «Логотип»; Show сбросил бы его в обычный), потом, если режим обычный, слайд, затем не дошедшие
     * видеокоманды. Остальное берётся с экрана ([SenderClient.state] из welcome): на экране мог работать другой пульт,
     * и старый слайд или режим этого пульта не должен его затирать. В «Чёрном» слайд не шлётся: он придёт при возврате режима.
     */
    private fun restoreOn(o: Output) {
        val c = o.client
        val screen = c.state.value
        val modeDirty = Missed.MODE in o.missed.value
        if (modeDirty) sendMode(o, localMode.value)
        else if (screen != null && o === primary.value && localMode.value != screen.mode) localMode.value = screen.mode
        // Режим на экране сверяется с тем, что на нём сейчас (welcome), а не с памятью пульта.
        val want = if (modeDirty || screen == null) localMode.value else screen.mode
        // Идёт урок или игра: экран получает их текущую страницу или вопрос, а не слайд, оставшийся в библиотеке.
        val other = surface()
        if (other != Surface.LIVE) {
            if (want != Mode.NORMAL) { o.stale = true; retryVideo(o); return }
            o.stale = false
            redeliver(o)
            retryVideo(o)
            return
        }
        val cue = live.value
        if (cue == null) o.dirtyShow = false
        if (!o.dirtyShow || cue == null) {
            if (want == Mode.NORMAL) o.stale = false
            retryVideo(o)
            return
        }
        val last = o.lastShown
        val same = last != null && last.first == cue && screen?.content == last.second
        if (want != Mode.NORMAL) { o.stale = !same; retryVideo(o); return }
        o.stale = false
        if (same) { o.dirtyShow = false; retryVideo(o) } else scope.launch {
            // Видео — с того места, где оно идёт на первом экране, а не с начала.
            val at = if (cue.slide is Slide.Movie) leaderVideoMs(o) else null
            deliverTo(o, if (at != null) cue.copy(startMs = at) else cue).join()
            if (at != null) o.lastShown = o.lastShown?.let { cue to it.second }
            retryVideo(o)
        }
    }

    /** Заново послать одному экрану то, что сейчас в зале: страницу урока, вопрос игры или слайд показа. */
    private fun redeliver(o: Output) {
        when (surface()) {
            Surface.BOOK -> book.current()?.let { content -> scope.launch { runCatching { o.client.show(content) } } }
            Surface.QUIZ -> quiz.current()?.let { content -> scope.launch { runCatching { o.client.show(content) } } }
            Surface.LIVE -> live.value?.let { deliverTo(o, it) }
        }
    }

    /** Где идёт видео на другом подключённом экране (первом по списку); null — другого экрана с видео нет. */
    private fun leaderVideoMs(except: Output): Long? = outs.value.firstOrNull { it !== except && it.client.connection.value is Connection.Connected && it.client.state.value?.video != null }
        ?.client?.state?.value?.video?.positionMs

    /** «Синхронизировать видео»: все экраны перематываются на место, где идёт видео на первом из них. */
    fun syncVideo() {
        val lead = outs.value.firstOrNull { it.client.connection.value is Connection.Connected && it.client.state.value?.video != null } ?: return
        val pos = lead.client.state.value?.video?.positionMs ?: return
        outs.value.filter { it !== lead }.forEach { sendVideo(it, VideoCommand(VideoAction.SEEK, positionMs = pos)) }
    }

    /** Больше одного подключённого экрана: кнопка «Синхронизировать видео» имеет смысл. */
    val canSyncVideo: StateFlow<Boolean> = outputs.map { l -> l.count { it.state == OutState.ONLINE || it.state == OutState.SYNC } > 1 }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** Связь хотя бы с одним экраном потеряна: читалка урока говорит об этом, страницы в зал не доходят. */
    val linkLost: StateFlow<Boolean> = outputs.map { l -> l.any { it.state == OutState.OFFLINE } }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * Файл пропал на экране (он чистит старые через сутки), а пульт считал его переданным: список переданных сбрасывается
     * и показ идёт заново, файл досылается. Если не вышло и со второго раза на тот же слайд — тогда говорим оператору.
     */
    private fun onMissingFile(o: Output, message: String) {
        o.delivered.clear()
        val cue = live.value
        val files = cue != null && (cue.slide is Slide.Movie || cue.slide is Slide.Picture || cue.slide is Slide.Page)
        if (cue != null && files && surface() == Surface.LIVE && o.missingFor != cue && !(o.lastShown?.first == cue)) {
            o.missingFor = cue
            deliverTo(o, cue)
        } else scope.launch { messages.emit(message) }
    }

    private fun retryVideo(o: Output) {
        val cmds = o.pendingVideo.values.toList()
        o.pendingVideo.clear()
        if (cmds.isEmpty()) { o.missed.value = o.missed.value - Missed.VIDEO; return }
        cmds.forEach { sendVideo(o, it) }
    }

    /** Видеокоманда одному экрану; не принята — запоминается и повторяется после возврата связи. */
    private fun sendVideo(o: Output, cmd: VideoCommand) {
        val key = videoKey(cmd)
        if (cmd.action == VideoAction.SEEK) { o.client.video(cmd); return }
        if (o.client.video(cmd)) {
            o.pendingVideo.remove(key)
            if (o.pendingVideo.isEmpty()) o.missed.value = o.missed.value - Missed.VIDEO
        } else {
            o.pendingVideo[key] = cmd
            o.missed.value = o.missed.value + Missed.VIDEO
        }
    }

    /** Журнал устройств Deixis Dev: что известно об устройствах, в том числе сейчас не подключённых (страница «Устройства (Dev)»). */
    val ledger: DeviceLedger by lazy { DeviceLedger(File(platform.filesDir, "device-ledger")) }

    /**
     * Пока Dev-пульт подключён к экрану: запись о подключении, затем раз в [LEDGER_EVERY_MS] снимок `/api/dev/info` и новые
     * записи журнала `/api/dev/log` (дописываются к хвосту у пульта). При отключении остаётся всё, что получено в последний раз.
     */
    private suspend fun watchForLedger(o: Output) {
        val id = o.target.id
        try {
            o.client.connection.collectLatest { cn ->
                if (cn !is Connection.Connected) { ledger.disconnected(id); return@collectLatest }
                val r = cn.receiver
                ledger.connected(id, nameOf(o.target, r), r.platform.ifBlank { o.target.platform }, r.appVersion, o.target.host)
                while (true) {
                    runCatching {
                        o.client.devInfo()?.let { ledger.recordInfo(id, it) }
                        val since = ledger.device(id)?.logSince?.let { if (it > 0) it + 1 else 0L } ?: 0L
                        o.client.devLog(since = since, limit = LEDGER_LOG_BATCH)?.let { l ->
                            ledger.appendLog(id, l.entries.joinToString("\n") { e -> e.toString() }, l.entries.maxOfOrNull { e -> e.at } ?: 0L)
                        }
                    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    delay(LEDGER_EVERY_MS)
                }
            }
        } finally { ledger.disconnected(id) }
    }

    private fun close(o: Output) {
        o.jobs.forEach { it.cancel() }
        o.aheadJobs.forEach { it.cancel() }
        o.refresh?.cancel()
        o.client.close()
        outs.value = outs.value - o
    }

    private fun remember(t: Target, on: Boolean) {
        val set = prefs.getStringSet("outputs", emptySet()).orEmpty().toMutableSet()
        if (on) set += t.id else set -= t.id
        prefs.edit { putStringSet("outputs", set) }
    }

    // ——— Слайды элементов ———
    private val scriptureCache = java.util.concurrent.ConcurrentHashMap<BiblePick, List<ScriptureContent>>()

    /**
     * Слайды всех мест Писания в библиотеке — заранее, в фоне: иначе первый показ сетлиста с Писанием
     * читает базу модуля прямо при отрисовке списка, и прокрутка подтормаживает.
     */
    private fun warmScripture() {
        for (it in data.value.items) {
            val pick = it.bible ?: continue
            if (scriptureCache.containsKey(pick)) continue
            runCatching { scripture(pick) }
        }
    }

    fun slidesOf(item: LibItem): List<Slide> = when (item.kind) {
        Kind.SONG, Kind.TEXT -> item.slides.mapIndexed { i, s -> Slide.Text(s, item.labels.getOrNull(i)) }
        Kind.BIBLE -> item.bible?.let { scripture(it) }.orEmpty().map { Slide.Scripture(it) }
        Kind.PHOTO -> listOf(Slide.Picture)
        Kind.VIDEO -> listOf(Slide.Movie)
        Kind.COUNTDOWN -> listOf(Slide.Countdown(item.countdown ?: CountdownSpec()))
        Kind.PRESENTATION, Kind.FILE -> {
            val pages = if (item.mime == "application/pdf") item.pages else data.value.conversions[item.id]?.pages ?: 0
            if (pages > 0) (0 until pages).map { Slide.Page(it) } else listOf(Slide.Pending)
        }
    }

    fun sourceOf(item: LibItem) = Source(item.id, item.title, item.kind, slidesOf(item), item.style)

    fun scripture(pick: BiblePick): List<ScriptureContent> {
        scriptureCache[pick]?.let { return it }
        val modules = pick.modules.mapNotNull { f -> bibleModules.value.firstOrNull { it.fileName == f } }
        // Модули ещё грузятся (первый запуск) или перевода нет: пустое не запоминается — повторится, когда появятся.
        if (modules.isEmpty()) return emptyList()
        return buildScriptureSlides(BibleRef(pick.book, pick.chapter, pick.from, pick.to), modules, pick.options).also { scriptureCache[pick] = it }
    }

    // ——— Показ ———
    /** Касание слайда: если этот элемент уже в зале — сразу в зал, иначе в предпросмотр. */
    fun tap(cue: Cue) {
        val l = live.value
        if (l != null && l.source.itemId != null && l.source.itemId == cue.source.itemId && !settings.value.alwaysPreview) goLive(cue)
        else preview.value = cue
    }

    fun toPreview(cue: Cue) {
        preview.value = cue
        // Файл из предпросмотра заранее идёт на экраны: «В зал» потом без ожидания.
        item(cue.source.itemId)?.let(::sendAhead)
    }

    /** «В зал»: предпросмотр (и правка оформления) уходят на экраны. */
    fun previewToLive() {
        // Правка сохраняется без повторной отправки прежнего слайда: в зал сразу идёт новый (без мигания).
        draft.value?.let { applyDraft(draftScope, deliverLive = false) }
        preview.value?.let { goLive(it); messages.tryEmit(L.inHall) }
    }

    /** Видео в зал с позиции предпросмотра. */
    /** Как видео ложится на экран. Если оно сейчас в зале — меняется сразу, фильм не начинается заново. */
    fun setVideoFit(itemId: String, fit: app.deixis.core.VideoFit, backdrop: app.deixis.core.VideoBackdrop) {
        edit { d -> d.copy(items = d.items.map { if (it.id == itemId) it.copy(videoFit = fit, videoBackdrop = backdrop) else it }) }
        live.value?.takeIf { it.source.itemId == itemId }?.let { cue ->
            // Позиция — та, где фильм идёт сейчас: экраны не перематывают его назад.
            deliver(cue.copy(startMs = receiverState.value?.video?.positionMs ?: cue.startMs))
        }
    }

    fun goLiveVideo(cue: Cue, startMs: Long) = goLive(cue.copy(startMs = startMs.coerceAtLeast(0)))

    // ——— Обратный отсчёт ———

    /** Идущий отсчёт: мгновение нуля по часам телефона или остаток на паузе. Экраны привязывают остаток к своим часам. */
    data class CountdownRun(val itemId: String, val endsAt: Long, val pausedLeft: Long?, val spec: CountdownSpec) {
        val running get() = pausedLeft == null
        fun left(now: Long = System.currentTimeMillis()) = pausedLeft ?: (endsAt - now)
    }

    val timer = MutableStateFlow<CountdownRun?>(null)
    private var advancedFor: String? = null

    private fun countdownContent(item: LibItem, spec: CountdownSpec, cue: Cue?): CountdownContent {
        val run = timer.value?.takeIf { it.itemId == item.id } ?: startTimer(item, spec)
        val base = styleFor(cue)
        return CountdownContent(
            id = item.id, remainingMs = run.left(), running = run.running, label = spec.label, labelPosition = spec.labelPosition,
            format = spec.format, decimals = spec.decimals, afterZero = spec.afterZero, font = spec.font,
            style = base.copy(sizePercent = spec.sizePercent, valign = spec.valign, color = spec.color ?: base.color),
        )
    }

    private fun startTimer(item: LibItem, spec: CountdownSpec): CountdownRun {
        val run = CountdownRun(item.id, System.currentTimeMillis() + spec.startMs(), null, spec)
        timer.value = run
        advancedFor = null
        return run
    }

    /** Отправить отсчёт на все экраны: в зале он меняется, если он там, иначе — только в «Сцене». */
    private fun pushTimer() {
        val run = timer.value
        val item = run?.let { item(it.itemId) }
        val content = if (run != null && item != null) countdownContent(item, run.spec, live.value?.takeIf { it.source.itemId == item.id }) else null
        outs.value.forEach { it.client.send(SetTimer(content)) }
    }

    fun timerToggle() {
        val r = timer.value ?: return
        val now = System.currentTimeMillis()
        timer.value = if (r.running) r.copy(pausedLeft = r.left(now)) else r.copy(endsAt = now + (r.pausedLeft ?: 0), pausedLeft = null)
        pushTimer()
    }

    fun timerAdd(deltaMs: Long) {
        val r = timer.value ?: return
        timer.value = if (r.running) r.copy(endsAt = r.endsAt + deltaMs) else r.copy(pausedLeft = (r.pausedLeft ?: 0) + deltaMs)
        advancedFor = null
        pushTimer()
    }

    fun timerRestart() {
        val r = timer.value ?: return
        timer.value = r.copy(endsAt = System.currentTimeMillis() + r.spec.startMs(), pausedLeft = null)
        advancedFor = null
        pushTimer()
    }

    /** Убрать отсчёт и из зала (если он там), и из «Сцены». */
    fun timerStop() {
        val r = timer.value ?: return
        timer.value = null
        outs.value.forEach { it.client.send(SetTimer(null)) }
        if (live.value?.source?.itemId == r.itemId) { live.value = null; outs.value.forEach { it.client.mode(Mode.BLACK) } }
    }

    /** После нуля «Дальше»: следующий элемент активного сетлиста уходит в зал сам. */
    private fun watchCountdown() = scope.launch {
        while (true) {
            // Без идущего отсчёта ждать его появления, а не просыпаться пять раз в секунду весь день.
            // Пауза — первой: цикл запускается из конструктора раньше, чем объявлен `timer`.
            kotlinx.coroutines.delay(200)
            val r = timer.value ?: run { timer.first { it != null }; null } ?: continue
            if (r.spec.afterZero != AfterZero.NEXT || r.left() > 0 || advancedFor == r.itemId) continue
            val cue = live.value?.takeIf { it.source.itemId == r.itemId } ?: continue
            advancedFor = r.itemId
            val set = data.value.setlists.firstOrNull { it.id == data.value.active } ?: continue
            val at = set.items.indexOf(r.itemId)
            if (at < 0) continue // отсчёт не из сетлиста — «дальше» некуда
            val nextId = set.items.getOrNull(at + 1) ?: continue
            item(nextId)?.let { kotlinx.coroutines.withContext(Dispatchers.Main) { goLive(Cue(sourceOf(it), 0)) } }
        }
    }

    fun goLive(cue: Cue) {
        // Отсчёт, который снова идёт в зал после нуля, начинается заново.
        if (cue.slide is Slide.Countdown) timer.value?.takeIf { it.itemId == cue.source.itemId && it.left() <= 0 }?.let { timer.value = null }
        live.value = cue
        surfaceNow = Surface.LIVE
        localMode.value = Mode.NORMAL
        if (preview.value?.same(cue) == true) preview.value = null
        // Сначала — в зал; список «Недавнее» обновляется после и только когда в нём что-то меняется.
        deliver(cue)
        cue.source.itemId?.let { id -> if (data.value.recent.firstOrNull() != id) edit { d -> d.copy(recent = (listOf(id) + d.recent.filter { it != id }).take(12)) } }
    }

    /** Что сейчас в зале из того, что ведёт пульт: показ из библиотеки, страница открытого урока или вопрос игры. */
    enum class Surface { LIVE, BOOK, QUIZ }
    @Volatile private var surfaceNow = Surface.LIVE

    /** Активный источник: урок или игра считаются активными, только пока открыты на пульте и были показаны последними. */
    fun surface(): Surface = when {
        surfaceNow == Surface.BOOK && book.state.value != null -> Surface.BOOK
        surfaceNow == Surface.QUIZ && quiz.state.value != null -> Surface.QUIZ
        else -> Surface.LIVE
    }

    /**
     * «Дальше / назад» с кнопок шторки, Bluetooth-кликера и клавиш громкости. Открытый урок листает страницы; идущая игра
     * кнопками не листается (вопрос не должен затираться слайдом); иначе — слайды показа.
     */
    fun step(delta: Int) {
        when (surface()) {
            Surface.BOOK -> { book.go(delta); return }
            Surface.QUIZ -> return
            Surface.LIVE -> Unit
        }
        val c = live.value ?: return
        val i = c.index + delta
        if (i < 0 || i >= c.source.slides.size) return
        goLive(c.copy(index = i))
    }

    fun previewStep(delta: Int) {
        val c = preview.value ?: return
        if (c.source.slides.isEmpty()) return
        val i = (c.index + delta).coerceIn(0, c.source.slides.lastIndex)
        preview.value = c.copy(index = i)
    }

    /**
     * «Чёрный», «Логотип», «Очистить», «Уйти с экранов»; повторное нажатие возвращает показ.
     * «Уйти» прячет Deixis на всех экранах: на них снова то, что было до Deixis.
     */
    /** Область показа экрана [t]: сохраняется и сразу уходит на экран; null — на весь экран. [grid] — показать сетку настройки. */
    fun setArea(t: Target, area: app.deixis.core.ProjectionArea?, save: Boolean = true) {
        if (save) setSettings { s -> s.copy(areas = if (area == null) s.areas - t.id else s.areas + (t.id to area.copy(grid = false))) }
        outs.value.firstOrNull { it.target.id == t.id }?.client?.area(area)
    }

    /**
     * Область показа экрана: источник правды — сам экран (он её помнит и отдаёт любому пульту), а не этот телефон.
     * Экран не отвечает или старой версии — последнее, что этот пульт знал.
     */
    fun areaOf(t: Target): app.deixis.core.ProjectionArea? {
        val st = outs.value.firstOrNull { it.target.id == t.id }?.client?.state?.value
        return if (st != null) st.area?.copy(grid = false) else settings.value.areas[t.id]
    }

    fun mode(m: Mode) {
        if (guest.value) return
        val next = if (mode.value == m) Mode.NORMAL else m
        localMode.value = next
        outs.value.forEach { o ->
            sendMode(o, next)
            // Экран вернулся в «Чёрном» и слайд ему не слали: вернулся обычный режим — слайд, который идёт в зале, посылается заново.
            if (next == Mode.NORMAL && o.stale) { o.stale = false; redeliver(o) }
        }
        dlna.logo = settings.value.logo
        dlna.logoPicture = settings.value.logoImage?.let { localFile(it.sha256) }
        if (dlnaTarget.value != null) scope.launch { runCatching { dlna.toggle(m) } }
    }

    /**
     * Режим одному экрану. Своя картинка «Логотипа» сначала передаётся на экран; не передалась — экран
     * покажет знак. Пока файл шёл, режим могли сменить: устаревшая команда не отправляется.
     */
    private fun sendMode(o: Output, m: Mode) {
        val logo = settings.value.logo
        val img = settings.value.logoImage
        if (m != Mode.LOGO || img == null) { noteMode(o, o.client.mode(m, logo, null)); return }
        scope.launch {
            val ok = deliverLocal(o, img)
            if (mode.value == Mode.LOGO || localMode.value == Mode.LOGO) noteMode(o, o.client.mode(Mode.LOGO, logo, img.takeIf { ok }))
        }
    }

    private fun noteMode(o: Output, sent: Boolean) {
        o.missed.value = if (sent) o.missed.value - Missed.MODE else o.missed.value + Missed.MODE
    }

    fun video(action: VideoAction, deltaMs: Long = 0, volume: Int? = null, positionMs: Long? = null) {
        val v = receiverState.value?.video
        val cmd = when (action) {
            VideoAction.SEEK -> VideoCommand(action, positionMs = (positionMs ?: ((v?.positionMs ?: 0) + deltaMs)).coerceAtLeast(0))
            VideoAction.LOOP -> VideoCommand(action, loop = !(v?.loop ?: false))
            VideoAction.VOLUME -> VideoCommand(action, volume = volume ?: 100)
            else -> VideoCommand(action)
        }
        outs.value.forEach { sendVideo(it, cmd) }
        if (dlnaTarget.value != null) scope.launch { runCatching { dlna.video(action, deltaMs) } }
    }

    /** Оформление слайда: слайд → элемент → сетлист → всегда; правка видна только предпросмотру. */
    fun styleFor(cue: Cue?, withDraft: Boolean = false): TextStyle {
        if (withDraft) draft.value?.let { return it }
        // Правка на ходу: пока она идёт, оформление в зале — правимое, для текущего и следующих слайдов.
        if (cue != null) tune.value?.let { t -> return if (settings.value.caps) t.copy(caps = true) else t }
        val d = data.value
        val id = cue?.source?.itemId
        val base = (id?.let { d.styles["slide:$it:${cue?.index}"] ?: d.styles["item:$it"] ?: if (d.items.none { i -> i.id == it }) carriedStyles[it] else null })
            ?: d.active?.takeIf { a -> id == null || d.setlists.firstOrNull { it.id == a }?.items?.contains(id) == true }?.let { d.styles["set:$it"] }
            ?: cue?.source?.style
            ?: d.styles["all"]
            ?: TextStyle()
        val withCaps = if (settings.value.caps) base.copy(caps = true) else base
        // Живой фон: энергия по части песни (припев ярче куплета).
        return app.deixis.core.effects.SectionEnergy.styled(withCaps, (cue?.slide as? Slide.Text)?.label)
    }

    /**
     * Заглавные из общей настройки добавляются при показе ([styleFor]), поэтому в сохраняемое оформление их не пишем.
     * Заглавные, включённые в самой теме при выключенной общей настройке, сохраняются.
     */
    private fun unbaked(st: TextStyle): TextStyle = if (settings.value.caps) st.copy(caps = false) else st

    enum class StyleScope { SLIDE, ITEM, SET, ALL }

    /** Куда сохраняется правка оформления при «В зал»: по умолчанию — на весь документ (песню), как в Holyrics. */
    var draftScope = StyleScope.ITEM

    /** Оформление по умолчанию: любой слайд, у которого нет своего (элемента, сетлиста). */
    fun defaultStyle(): TextStyle = data.value.styles["all"] ?: TextStyle()

    fun setDefaultStyle(st: TextStyle) {
        edit { it.copy(styles = it.styles + ("all" to unbaked(st))) }
        live.value?.let(::deliver)
    }

    /**
     * Правка темы на ходу: оформление правится прямо во время показа, и каждое изменение сразу уходит в зал.
     * Это явный режим (полоса «Тема правится в зале»): [tuneKeep] сохраняет, [tuneRevert] возвращает как было.
     */
    val tune = MutableStateFlow<TextStyle?>(null)
    fun tuneStart() { if (tune.value == null) tune.value = styleFor(live.value) }
    fun tuneSet(st: TextStyle) { tune.value = st; live.value?.let(::deliver) }
    fun tuneRevert() { tune.value = null; live.value?.let(::deliver) }
    fun tuneKeep(to: StyleScope) {
        val st = tune.value ?: return
        tune.value = null
        draft.value = st
        applyDraft(to, cue = live.value)
    }

    fun startDraft() { draft.value = draft.value ?: styleFor(preview.value ?: live.value) }
    fun cancelDraft() { draft.value = null }

    /** Сохраняет правку оформления и показывает её в зале. */
    fun applyDraft(to: StyleScope, deliverLive: Boolean = true, cue: Cue? = preview.value ?: live.value) {
        val st = draft.value ?: return
        val id = cue?.source?.itemId
        val key = when (to) {
            StyleScope.SLIDE -> id?.let { "slide:$it:${cue?.index}" }
            StyleScope.ITEM -> id?.let { "item:$it" }
            StyleScope.SET -> data.value.active?.let { "set:$it" }
            StyleScope.ALL -> "all"
        } ?: "all"
        edit { d ->
            // На весь документ — как в Holyrics: прежнее оформление отдельных слайдов этого документа снимается.
            val cleared = if (to == StyleScope.ITEM && id != null) d.styles.filterKeys { !it.startsWith("slide:$id:") } else d.styles
            d.copy(styles = cleared + (key to unbaked(st)))
        }
        draft.value = null
        if (deliverLive) live.value?.let(::deliver)
    }

    private fun deliver(cue: Cue) {
        outs.value.forEach { deliverTo(it, cue) }
        if (dlnaTarget.value != null) scope.launch {
            runCatching { contentForDlna(cue)?.let { dlna.show(it) } }.onFailure { messages.emit(it.message ?: L.tvNoAnswer) }
        }
    }

    private fun deliverTo(o: Output, cue: Cue) = scope.launch {
        // Показ менял оператор: пока экран не подтвердил (нет связи, команда пропала), при возврате связи слайд досылается.
        o.dirtyShow = true
        if (o.client.connection.value !is Connection.Connected) return@launch
        try {
            val content = contentFor(o, cue) ?: return@launch
            // Пока файл шёл, в зал могли отправить другое: устаревший слайд не показывается.
            if (live.value == cue || live.value?.same(cue) == true) {
                if (o.client.show(content, nextFor(o, cue))) { o.lastShown = cue to content; o.dirtyShow = false }
            }
        } catch (e: Exception) {
            messages.emit("«${o.target.name}»: ${e.message ?: L.showFailedLower}")
        }
    }

    private suspend fun contentFor(o: Output, cue: Cue): Content? {
        val item = item(cue.source.itemId)
        return when (val s = cue.slide) {
            is Slide.Text -> TextContent(s.text, style = withBackground(o, styleFor(cue)))
            is Slide.Scripture -> s.content.copy(style = withBackground(o, styleFor(cue)))
            is Slide.Screen -> if (o === primary.value) ScreenContent(s.width, s.height) else null
            is Slide.Countdown -> item?.let { countdownContent(it, s.spec, cue) }
            is Slide.Picture -> item?.let { ImageContent(fileOn(o, it)) }
            is Slide.Movie -> item?.let {
                VideoContent(fileOn(o, it), startMs = cue.startMs, fit = it.videoFit, backdrop = it.videoBackdrop, backdropColor = styleFor(cue).background)
            }
            is Slide.Page -> item?.let { pageOn(o, it, s.index) }
            is Slide.Pending -> item?.let { convertOn(o, it, cue) }
            null -> null
        }
    }

    /** Следующий слайд для вида «Сцена» на компьютере: только то, что не требует передачи файла. */
    private fun nextFor(o: Output, cue: Cue): Content? {
        val next = cue.copy(index = cue.index + 1, startMs = 0)
        return when (val s = next.slide) {
            is Slide.Text -> TextContent(s.text, style = styleFor(next).copy(backgroundImage = null, backgroundVideo = null))
            is Slide.Scripture -> s.content.copy(style = styleFor(next).copy(backgroundImage = null, backgroundVideo = null))
            is Slide.Page -> {
                val item = item(cue.source.itemId)
                val ref = item?.let { data.value.hashes[it.id] }?.takeIf { it.sha256 in o.delivered && item.mime == "application/pdf" }
                    ?: item?.let { data.value.conversions[it.id] }?.takeIf { it.output == o.target.id }?.pdf
                ref?.let { PdfContent(it, s.index) }
            }
            else -> null
        }
    }

    /** Фон темы — картинка телефона: передаётся на экран один раз; если не вышло, слайд показывается без неё. */
    private suspend fun withBackground(o: Output, style0: TextStyle): TextStyle {
        val style = weakVideo(o, style0)
        // Видеофон передаётся так же, как картинка фона; не передался — слайд идёт без него, а не ждёт.
        val st = style.backgroundVideo?.let { v -> if (deliverLocal(o, v)) style else style.copy(backgroundVideo = null) } ?: style
        val ref = st.backgroundImage ?: return st
        if (ref.sha256 in o.delivered) return st
        val uri = data.value.localFiles[ref.sha256] ?: run {
            // Файл фона потерян (переустановка, очистка): слайд идёт без картинки — об этом пишем, а не молчим.
            // i18n:off — запись журнала: его читает разработчик, а не оператор
            app.deixis.diag.Log.w("theme", "фон «${ref.name}» не найден на телефоне — слайд без картинки")
            // i18n:on
            return st.copy(backgroundImage = null)
        }
        return try {
            val src = object : UploadSource {
                override val name = ref.name
                override val size = ref.size
                override val mime = ref.mime
                override fun open(): InputStream = platform.open(uri) ?: error(L.themeBgUnavailable)
            }
            o.client.upload(src, sha256 = ref.sha256)
            o.delivered += ref.sha256
            st
        } catch (e: Exception) {
            // i18n:off — запись журнала: его читает разработчик, а не оператор
            app.deixis.diag.Log.w("theme", "фон «${ref.name}» не передан на «${o.target.name}»", e)
            // i18n:on
            messages.emit(L.themeBgNotSent(e.message))
            st.copy(backgroundImage = null)
        }
    }

    /** Ролики живых фонов, уже внесённые в localFiles: путь → ссылка (хэш считается один раз). */
    private val sceneRefs = HashMap<String, FileRef>()

    /**
     * Слабый экран: живой фон идёт на него готовым видео (его считает этот компьютер), а не рисуется на месте.
     * Ролика ещё нет — расчёт ставится в очередь, слайд идёт без фона и получит его при следующем показе.
     */
    private suspend fun weakVideo(o: Output, style: TextStyle): TextStyle {
        val bg = style.backgroundScene ?: return style
        if (o.target.id !in settings.value.weakScreens) return style
        val maker = platform.sceneVideo ?: return style
        val file = maker.ready(bg) ?: run { maker.prepare(bg); return style.copy(backgroundScene = null) }
        val ref = withContext(Dispatchers.IO) {
            synchronized(sceneRefs) { sceneRefs[file.path] }?.takeIf { it.size == file.length() } ?: run {
                val sha = file.inputStream().use { hashWithProgress(it, file.length()) {} }
                FileRef(sha, file.name, file.length(), "video/mp4").also { r -> synchronized(sceneRefs) { sceneRefs[file.path] = r } }
            }
        }
        if (data.value.localFiles[ref.sha256] == null) withContext(Dispatchers.Main) { edit { d -> d.copy(localFiles = d.localFiles + (ref.sha256 to platform.fileUri(file))) } }
        return style.copy(backgroundScene = null, backgroundVideo = ref)
    }

    /** Включить или выключить «слабый экран». Включили — ролики готовых фонов считаются заранее, пока оператор готовится. */
    fun setWeak(t: Target, on: Boolean) {
        setSettings { it.copy(weakScreens = if (on) it.weakScreens + t.id else it.weakScreens - t.id) }
        if (on) platform.sceneVideo?.let { m -> app.deixis.core.effects.SceneLooks.IDS.forEach { id -> m.prepare(app.deixis.core.SceneBackground(id)) } }
    }

    /** Имя устройства: своё, если оператор переименовал, иначе то, что сообщил сам экран. */
    fun nameOf(t: Target, info: ReceiverInfo? = null): String = settings.value.deviceNames[t.id]?.takeIf { it.isNotBlank() } ?: info?.name ?: t.name

    /** Значок устройства: свой, если оператор выбрал, иначе по виду устройства. */
    fun iconOf(t: Target): String = settings.value.deviceIcons[t.id] ?: t.icon

    /** Переименовать и сменить значок; пустое имя и null — как было у устройства. */
    fun setDevice(t: Target, name: String?, icon: String?) = setSettings { s ->
        s.copy(
            deviceNames = if (name.isNullOrBlank()) s.deviceNames - t.id else s.deviceNames + (t.id to name.trim()),
            deviceIcons = if (icon == null) s.deviceIcons - t.id else s.deviceIcons + (t.id to icon),
        )
    }

    fun isWeak(t: Target): Boolean = t.id in settings.value.weakScreens

    /** Файл телефона (фон темы, видеофон) на экран; true — он там есть. */
    private suspend fun deliverLocal(o: Output, ref: FileRef): Boolean {
        if (ref.sha256 in o.delivered) return true
        val uri = data.value.localFiles[ref.sha256] ?: return false
        return try {
            o.client.upload(object : UploadSource {
                override val name = ref.name
                override val size = ref.size
                override val mime = ref.mime
                override fun open(): InputStream = platform.open(uri) ?: error(L.bgFileUnavailable)
            }, sha256 = ref.sha256)
            o.delivered += ref.sha256
            true
        } catch (e: Exception) {
            // i18n:off — запись журнала: его читает разработчик, а не оператор
            app.deixis.diag.Log.w("theme", "файл «${ref.name}» не передан на «${o.target.name}»", e)
            // i18n:on
            messages.emit(L.fileNotSent(ref.name, e.message))
            false
        }
    }

    // ——— Поверх показа ———

    val overlays: StateFlow<Overlays> = data.map { it.overlays }.stateIn(scope, SharingStarted.Eagerly, store.data.overlays)
    val overlayDrafts: StateFlow<OverlayDrafts> = data.map { it.overlayDrafts }.stateIn(scope, SharingStarted.Eagerly, store.data.overlayDrafts)

    /** Слой целиком: сохраняется и сразу идёт на все экраны; заготовки пополняются тем, что показали. */
    fun setOverlays(o: Overlays) {
        edit { d ->
            val drafts = d.overlayDrafts
            d.copy(
                overlays = o,
                overlayDrafts = drafts.copy(
                    lowerThirds = o.lowerThird?.let { lt -> (listOf(lt) + drafts.lowerThirds.filter { it.title != lt.title || it.subtitle != lt.subtitle }).take(OVERLAY_DRAFTS) } ?: drafts.lowerThirds,
                    tickers = o.ticker?.let { t -> (listOf(t.text) + drafts.tickers.filter { it != t.text }).take(OVERLAY_DRAFTS) } ?: drafts.tickers,
                    logo = o.logo ?: drafts.logo,
                ),
            )
        }
        outs.value.forEach { sendOverlays(it, o) }
    }

    /**
     * Примеры слоя: картинки примеров копируются в память телефона один раз и передаются экрану, как
     * любой логотип. Нужны, чтобы посмотреть слой и его движение, ничего не набирая.
     */
    suspend fun overlaySamples(): List<OverlaySample> = withContext(Dispatchers.IO) {
        val dir = java.io.File(platform.filesDir, "overlay-samples").apply { mkdirs() }
        val refs = OverlaySamples.images.associateWith { name ->
            val ref = OverlaySamples.ref(name)
            val f = java.io.File(dir, name)
            if (!f.isFile || f.length() != ref.size) f.writeBytes(OverlaySamples.bytes(name))
            ref to platform.fileUri(f)
        }
        withContext(Dispatchers.Main) {
            val missing = refs.values.filter { (ref, uri) -> data.value.localFiles[ref.sha256] != uri }
            if (missing.isNotEmpty()) edit { d -> d.copy(localFiles = d.localFiles + missing.associate { (ref, uri) -> ref.sha256 to uri }) }
        }
        OverlaySamples.all { name -> refs.getValue(name).first }
    }

    fun forgetLowerThird(lt: LowerThird) = edit { d -> d.copy(overlayDrafts = d.overlayDrafts.copy(lowerThirds = d.overlayDrafts.lowerThirds - lt)) }
    fun forgetTicker(text: String) = edit { d -> d.copy(overlayDrafts = d.overlayDrafts.copy(tickers = d.overlayDrafts.tickers - text)) }

    /** Логотип с телефона: файл передаётся один раз; не передался — слой идёт без логотипа, а не ждёт. */
    private fun sendOverlays(o: Output, layer: Overlays) = scope.launch {
        // Слой менял оператор: не подтверждён экраном — при возврате связи уходит снова; подтверждён — экран свой слой помнит сам.
        o.dirtyOverlays = true
        if (o.client.connection.value !is Connection.Connected) return@launch
        val logo = layer.logo
        val shown = if (logo != null && !deliverLocal(o, logo.file)) layer.copy(logo = null) else layer
        // Пока файл шёл, слой могли сменить: устаревший не отправляется.
        if (overlays.value == layer && o.client.send(SetOverlays(shown))) o.dirtyOverlays = false
    }

    // ——— Темы ———

    // Встроенные темы — на языке пульта: список пересобирается и при смене языка.
    val themes: StateFlow<List<Theme>> = combine(data, I18n.flow) { d, _ -> BUILT_IN_THEMES + d.themes }.stateIn(scope, SharingStarted.Eagerly, BUILT_IN_THEMES + store.data.themes)

    fun saveTheme(t: Theme) = edit { d ->
        val own = t.copy(builtIn = false)
        d.copy(themes = if (d.themes.any { it.id == t.id }) d.themes.map { if (it.id == t.id) own else it } else d.themes + own)
    }

    fun deleteTheme(id: String) = edit { d -> d.copy(themes = d.themes.filter { it.id != id }).withDeleted("theme:$id") }

    /** Фото телефона как фон темы: хэш считается сразу, файл передаётся при показе. */
    suspend fun backgroundFrom(uri: String): FileRef = withContext(Dispatchers.IO) {
        platform.keep(uri)
        val meta = platform.meta(uri)
        val name = meta.name.ifBlank { "background.jpg" }
        // HEIC/HEIF компьютер и многие экраны не читают: фон сразу становится JPEG, чтобы тема на них не осталась чёрной.
        if (name.lowercase().let { it.endsWith(".heic") || it.endsWith(".heif") } || meta.mime?.lowercase()?.let { it == "image/heic" || it == "image/heif" } == true) {
            val jpegName = name.substringBeforeLast('.') + ".jpg"
            val dir = File(platform.filesDir, "backgrounds").apply { mkdirs() }
            val out = File(dir, "bg-${Store.newId()}-$jpegName")
            if (!platform.heicToJpeg(uri, out)) {
                // i18n:off — запись журнала: его читает разработчик, а не оператор
                app.deixis.diag.Log.w("theme", "фон «$name»: HEIC не удалось перевести в JPEG")
                // i18n:on
                error(L.cantRead(name))
            }
            val sha = out.inputStream().use { hashWithProgress(it, out.length()) {} }
            val ref = FileRef(sha, jpegName, out.length(), "image/jpeg")
            val converted = platform.fileUri(out)
            withContext(Dispatchers.Main) { edit { d -> d.copy(localFiles = d.localFiles + (sha to converted)) } }
            return@withContext ref
        }
        var size = 0L
        val sha = (platform.open(uri) ?: error(L.cantOpenFile)).use { input ->
            val counted = object : java.io.FilterInputStream(input) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) size += it }
            }
            hashWithProgress(counted, meta.size) {}
        }
        val ref = FileRef(sha, name, meta.size.takeIf { it > 0 } ?: size, meta.mime ?: mimeOf(name))
        withContext(Dispatchers.Main) { edit { d -> d.copy(localFiles = d.localFiles + (sha to uri)) } }
        ref
    }

    fun localFile(sha: String): String? = data.value.localFiles[sha]

    private suspend fun pageOn(o: Output, item: LibItem, page: Int): Content? {
        if (item.mime == "application/pdf") return PdfContent(fileOn(o, item), page)
        val conv = data.value.conversions[item.id] ?: return null
        // Переведённый PDF лежит на том компьютере, который переводил.
        return if (conv.output == o.target.id) PdfContent(conv.pdf, page) else null.also {
            messages.emit(L.convertedOn(item.title, outs.value.firstOrNull { it.target.id == conv.output }?.target?.name ?: L.computerLoc))
        }
    }

    /** Презентация или документ: компьютер переводит их в PDF; телевизор так не умеет. */
    private suspend fun convertOn(o: Output, item: LibItem, cue: Cue): Content? {
        val info = (o.client.connection.value as? Connection.Connected)?.receiver ?: return null
        val doc = mediaKindOf(item.title) == MediaKind.DOCUMENT
        if (!info.convert || (doc && !info.documents)) {
            if (outs.value.none { (it.client.connection.value as? Connection.Connected)?.receiver?.convert == true }) {
                messages.emit(if (doc) L.docsNeedPdf
                else L.pptxNeedPdf)
            }
            return null
        }
        val ref = fileOn(o, item)
        progress.value = L.convertingPdf(item.title)
        val conv = try { o.client.convert(ref) } finally { progress.value = null }
        conv.warning?.let { messages.emit(it) }
        edit { d -> d.copy(conversions = d.conversions + (item.id to Conversion(o.target.id, conv.file, conv.pages))) }
        // Теперь у элемента есть страницы: в зале и в списке — первая страница.
        val updated = item(item.id) ?: return null
        val next = Cue(sourceOf(updated), cue.index.coerceAtMost(conv.pages - 1))
        if (live.value?.source?.itemId == item.id) live.value = next
        return PdfContent(conv.file, next.index)
    }

    /** Файл элемента на экране: хэш считается один раз, передача — только если файла там ещё нет. */
    private suspend fun fileOn(o: Output, item: LibItem): FileRef {
        val known = data.value.hashes[item.id]
        if (known != null && known.sha256 in o.delivered) return known
        // Одна передача на файл и экран: листание во время передачи ждёт её, а не начинает вторую
        // (экран принимает файл один раз и вторую отклонил бы).
        val key = "${o.target.id}/${item.id}"
        val job = synchronized(sending) {
            sending[key]?.takeIf { it.isActive } ?: scope.async {
                try { sendFile(o, item) } finally { synchronized(sending) { sending.remove(key) } }
            }.also { sending[key] = it }
        }
        return job.await()
    }

    private val sending = mutableMapOf<String, Deferred<FileRef>>()
    private val WEAK_LINK_MS = 300
    private val WEAK_LINK_AHEAD = 2

    /**
     * Файлы элемента — на все подключённые экраны заранее, в фоне: в зале остаётся то, что там идёт,
     * а показ потом начинается сразу. Презентация с телефона, PDF, фото и видео.
     */
    fun sendAhead(item: LibItem): Int {
        if (!canSendAhead(item)) return 0
        val ready = outs.value.filter { it.client.connection.value is Connection.Connected }
        ready.forEach { o ->
            val key = "${o.target.id}/${item.id}"
            val sha = data.value.hashes[item.id]?.sha256
            if (sha != null && sha in o.delivered) return@forEach
            val job = scope.launch {
                var failures = 0
                try {
                    // Очередь переживает обрыв связи: пока экрана нет, она ждёт его возвращения (попытки не тратятся), потом
                    // докачивает с места обрыва. Отказ при живой связи — не больше [AHEAD_FAILURES] раз подряд.
                    while (isActive && o in outs.value) {
                        transfers.update { if (key in it) it else it + (key to Transfer(item.id, o.target.id, o.target.name, item.title, 0, item.size, queued = true)) }
                        o.client.connection.first { it is Connection.Connected }
                        try {
                            // По одному файлу на экран: каждый доходит быстрее, чем все вместе по общему каналу.
                            o.ahead.withLock { fileOn(o, item) }
                            return@launch
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (o.client.connection.value !is Connection.Connected) continue
                            if (++failures >= AHEAD_FAILURES) { messages.emit("«${o.target.name}»: ${e.message}"); return@launch }
                            delay(AHEAD_RETRY_MS)
                        }
                    }
                } finally {
                    transfers.update { if (it[key]?.queued == true) it - key else it }
                }
            }
            o.aheadJobs += job
            job.invokeOnCompletion { o.aheadJobs -= job }
        }
        return ready.size
    }

    /** Все фото, видео и PDF выбранного сетлиста — на экраны заранее, по очереди. Возвращает, сколько файлов. */
    fun sendSetAhead(): Int {
        val ids = activeSet.value?.items.orEmpty()
        val files = ids.mapNotNull(::item).filter(::canSendAhead)
        if (outs.value.none { it.client.connection.value is Connection.Connected }) return -1
        // Связь слабая (отклик экрана ≥ 300 мс): заранее — только ближайшие файлы, остальные уйдут сами, когда понадобятся.
        val weak = outs.value.any { (it.client.latency.value ?: 0) >= WEAK_LINK_MS }
        val chosen = if (weak) files.take(WEAK_LINK_AHEAD) else files
        chosen.forEach { sendAhead(it) }
        if (weak && chosen.size < files.size) scope.launch { messages.emit(L.weakLinkGentle) }
        return chosen.size
    }

    /** У элемента есть файл, который экран хранит у себя: фото, видео, PDF. */
    fun canSendAhead(item: LibItem): Boolean = item.uri != null && when (item.kind) {
        Kind.PHOTO, Kind.VIDEO -> true
        Kind.PRESENTATION, Kind.FILE -> item.mime == "application/pdf"
        else -> false
    }

    private suspend fun sendFile(o: Output, item: LibItem): FileRef {
        val uri = item.uri ?: error(L.fileNotFound(item.title))
        val source = sourceFor(uri, item)
        // Запомненный хэш годится, пока размер файла тот же: файл пересохранили — хэш считается заново.
        var known = data.value.hashes[item.id]?.takeIf { source.size <= 0 || it.size == source.size }
        val key = "${o.target.id}/${item.id}"
        var shown = -1
        // Ход передачи: только вперёд и не чаще, чем меняется десятая доля процента.
        fun report(bytes: Long, preparing: Boolean) {
            val total = source.size
            val tenths = if (total > 0) (bytes * 1000 / total).toInt() else 1000
            if (!preparing && tenths <= shown) return
            if (!preparing) shown = tenths
            val before = transfers.value[key]
            if (before != null && !preparing && !before.preparing && bytes < before.sent) return
            // Скорость: раз в полсекунды, сглаживание — полоса не прыгает.
            var speed = before?.speed ?: 0L
            if (!preparing) {
                val now = System.currentTimeMillis()
                val mark = speedMarks.getOrPut(key) { longArrayOf(now, bytes) }
                if (now - mark[0] >= 500) {
                    val inst = (bytes - mark[1]).coerceAtLeast(0) * 1000 / (now - mark[0])
                    speed = if (speed == 0L) inst else (speed * 7 + inst * 3) / 10
                    mark[0] = now; mark[1] = bytes
                }
            }
            transfers.update { it + (key to Transfer(item.id, o.target.id, o.target.name, item.title, bytes, total, preparing, speed = speed)) }
        }
        o.syncing.value++
        try {
            report(0, preparing = true)
            // Хэш большого файла считается долго: показываем ход и запоминаем его сразу — второй экран
            // и проверка «что уже на экране» его не считают заново.
            var rehashed = known == null
            while (true) {
                val sha = known?.sha256 ?: withContext(Dispatchers.IO) {
                    var last = -1
                    source.open().use { input ->
                        hashWithProgress(input, source.size) { p -> if (p != last) { last = p; report(source.size * p / 100, preparing = true) } }
                    }
                }.also { sha -> edit { d -> d.copy(hashes = d.hashes + (item.id to FileRef(sha, source.name, source.size, source.mime))) } }
                try {
                    val ref = o.client.upload(source, sha256 = sha) { sent, _ -> report(sent, preparing = false) }
                    o.delivered += ref.sha256
                    noteStored(o, FileStatus(ref.sha256, ref.size, true))
                    return ref
                } catch (e: app.deixis.core.UploadRejectedException) {
                    // Экран не принял файл (хэш или размер не сошлись): запомненный хэш устарел. Сбрасывается и считается один раз заново.
                    if (rehashed || e.noSpace) throw e
                    rehashed = true
                    known = null
                    edit { d -> d.copy(hashes = d.hashes - item.id) }
                    o.delivered -= sha
                    shown = -1
                    report(0, preparing = true)
                }
            }
        } finally {
            o.syncing.value--
            speedMarks.remove(key)
            transfers.update { it - key }
        }
    }

    // ——— Файлы на экранах ———

    /** Передача файла на экран; ключ — «экран/элемент». */
    data class Transfer(
        val itemId: String, val outputId: String, val screen: String, val title: String,
        val sent: Long, val total: Long,
        /** Считается хэш: файл ещё не идёт по сети. */
        val preparing: Boolean = false,
        /** Отправлен заранее и ждёт своей очереди. */
        val queued: Boolean = false,
        /** Скорость передачи, байт в секунду (сглаженная); 0 — ещё не измерена. */
        val speed: Long = 0,
    ) {
        /** Сколько осталось, секунд; null — скорость ещё неизвестна. */
        val etaSec: Long? get() = if (preparing || speed <= 0 || total <= sent) null else (total - sent) / speed

        val percent: Int get() = if (total <= 0) 100 else (sent * 100 / total).toInt().coerceIn(0, 100)

        /** ««Maus.pdf» → ADT-3: 37 % · 120 из 320 МБ». */
        val text: String get() = when {
            queued -> L.transferQueued(title, screen)
            preparing -> L.transferPreparing(title, percent)
            else -> L.transferSending(title, screen, percent, mb(sent), mb(total))
        }
    }

    val transfers = MutableStateFlow<Map<String, Transfer>>(emptyMap())
    private val speedMarks = java.util.concurrent.ConcurrentHashMap<String, LongArray>()

    /** Ход для окна «Сейчас»: перевод, Holyrics или передача файла, которого ждёт зал. Фоновые — не здесь. */
    val busy: StateFlow<String?> by lazy {
        combine(progress, transfers, live) { p, t, l ->
            p ?: l?.source?.itemId?.let { id -> t.values.firstOrNull { it.itemId == id && !it.queued }?.text }
        }.stateIn(scope, SharingStarted.Eagerly, null)
    }

    /** Что лежит на экранах: id экрана → хэш → сколько байт там уже есть. */
    val stored = MutableStateFlow<Map<String, Map<String, FileStatus>>>(emptyMap())

    private fun noteStored(o: Output, st: FileStatus) {
        val id = o.target.id
        stored.update { it + (id to (it[id].orEmpty() + (st.sha256 to st))) }
    }

    /**
     * Экран подключился: спросить, какие файлы библиотеки на нём уже есть (отправленные раньше
     * лежат там сутки). Целиком лежащие больше не передаются — показ начинается сразу.
     */
    private fun refreshStored(o: Output) {
        o.refresh?.cancel()
        o.refresh = scope.launch {
            val hashes = data.value.items.filter(::canSendAhead).mapNotNull { data.value.hashes[it.id]?.sha256 }.distinct()
            if (hashes.isEmpty()) return@launch
            // Одним запросом: что на экране лежит целиком (память экрана). Без него (старый экран, нет прав) — по файлу, но пока связь жива.
            val onScreen = withContext(Dispatchers.IO) { try { o.client.storage() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null } }
                ?.files?.associateBy { it.sha.lowercase() }
            val inSet = activeSet.value?.items.orEmpty().mapNotNull(::item).mapNotNull { data.value.hashes[it.id]?.sha256?.lowercase() }.toSet()
            for (sha in hashes) {
                ensureActive()
                if (o.client.connection.value !is Connection.Connected) return@launch
                val file = onScreen?.get(sha.lowercase())
                if (file != null) { o.delivered += sha; noteStored(o, FileStatus(sha, file.size, true)); continue }
                // Целиком файла нет; обрывок (докачка) проверяется только у того, что нужно в ближайшем показе, а не у всей библиотеки.
                if (onScreen != null && sha.lowercase() !in inSet) { noteStored(o, FileStatus(sha, 0, false)); continue }
                val st = try { o.client.fileStatus(sha) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null } ?: continue
                if (st.complete) o.delivered += sha
                noteStored(o, st)
            }
        }
    }

    /** Как файл элемента лежит на подключённых экранах; null — у элемента нет такого файла или экранов нет. */
    fun onScreens(item: LibItem, screens: List<OutputView>, transfers: Map<String, Transfer>, stored: Map<String, Map<String, FileStatus>>): OnScreens? {
        if (!canSendAhead(item)) return null
        val online = screens.filter { it.state == OutState.ONLINE || it.state == OutState.SYNC }.filter { it.target.kind != Target.Kind.DLNA }
        if (online.isEmpty()) return null
        val sha = data.value.hashes[item.id]?.sha256
        val done = online.count { o -> sha != null && stored[o.target.id]?.get(sha)?.complete == true }
        val moving = online.mapNotNull { o -> transfers["${o.target.id}/${item.id}"] }
        val partial = sha != null && online.any { o -> stored[o.target.id]?.get(sha)?.let { !it.complete && it.bytes > 0 } == true }
        return OnScreens(online.size, done, moving.firstOrNull { !it.queued } ?: moving.firstOrNull(), partial)
    }

    private fun hashWithProgress(input: InputStream, size: Long, onProgress: (Int) -> Unit): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        var done = 0L
        var last = -1
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
            done += n
            val p = if (size > 0) (done * 100 / size).toInt() else 0
            if (p != last) { last = p; onProgress(p) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun contentForDlna(cue: Cue): Content? {
        val item = item(cue.source.itemId)
        return when (val s = cue.slide) {
            is Slide.Text -> TextContent(s.text, style = styleFor(cue))
            is Slide.Scripture -> s.content.copy(style = styleFor(cue))
            is Slide.Picture -> item?.let { ImageContent(dlna.register(sourceFor(it.uri ?: error(L.fileNotFound(it.title)), it))) }
            is Slide.Movie -> item?.let { VideoContent(dlna.register(sourceFor(it.uri ?: error(L.fileNotFound(it.title)), it))) }
            is Slide.Page -> item?.takeIf { it.mime == "application/pdf" }?.let { PdfContent(dlna.register(sourceFor(it.uri ?: error(L.fileNotFound(it.title)), it)), s.index) }
            else -> null
        }
    }

    private suspend fun sourceFor(uri: String, item: LibItem): UploadSource = withContext(Dispatchers.IO) {
        // Переведённая на телефоне презентация уходит как PDF.
        val name = if (item.mime == "application/pdf" && !item.title.lowercase().endsWith(".pdf")) item.title.substringBeforeLast('.') + ".pdf" else item.title
        if (item.kind == Kind.PHOTO && (name.lowercase().endsWith(".heic") || name.lowercase().endsWith(".heif"))) heicToJpeg(uri, name)
        else if (item.size > 0) object : UploadSource {
            override val name = name
            override val size = item.size
            override val mime = item.mime ?: mimeOf(name)
            override fun open(): InputStream = platform.open(uri) ?: error(L.fileUnavailable(name))
        } else {
            val tmp = File(platform.cacheDir, "upload-" + name.replace('/', '_'))
            (platform.open(uri) ?: error(L.fileUnavailable(name))).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            fileSource(tmp, name)
        }
    }

    // ——— Библиотека ———
    /** Файлы телефона в библиотеку: доступ к ним сохраняется, сам файл не копируется. */
    fun importFiles(uris: List<String>, preferPresentation: Boolean = false, then: (LibItem) -> Unit = {}) = scope.launch {
        // Перевод презентации идёт секунды: если за это время сменили профиль, файл ложится в тот профиль,
        // где его добавляли, а не в открытый.
        val target = profiles.value.active
        for (uri in uris) {
            try {
                val item = withContext(Dispatchers.IO) { describe(uri, preferPresentation) }
                if (item == null) { messages.emit(L.unsupported); continue }
                if (target != profiles.value.active) { editIn(target) { d -> d.copy(items = listOf(item) + d.items) }; continue }
                edit { d -> d.copy(items = listOf(item) + d.items) }
                then(item)
            } catch (e: Exception) {
                messages.emit(e.message ?: L.cantOpenFile)
            }
        }
    }

    /**
     * Демо-материалы при первом запуске: презентация, PDF, фото, видео, песни, текст, Писание и сетлист «Демо»,
     * чтобы приложение можно было попробовать сразу. Удаляются как обычные элементы библиотеки.
     */
    private fun seedDemo(force: Boolean = false) = scope.launch {
        if (data.value.demoSeeded && !force) return@launch
        edit { it.copy(demoSeeded = true) }
        val files = withContext(Dispatchers.IO) {
            val dir = File(platform.filesDir, "demo").apply { mkdirs() }
            platform.demoFiles().sorted().mapNotNull { name ->
                runCatching {
                    val f = File(dir, name)
                    // Новая версия демо-набора заменяет прежние файлы с тем же именем.
                    // Размер в APK известен только у несжатых файлов (фото, видео); сжатые копируются всегда.
                    val size = runCatching { platform.demoSize(name) }.getOrDefault(-1L)
                    if (!f.isFile || size < 0 || f.length() != size) platform.openDemo(name).use { input -> f.outputStream().use { input.copyTo(it) } }
                    describe(platform.fileUri(f), preferPresentation = false)?.let { it.copy(title = name.substringBeforeLast('.'), demo = true) }
                }.getOrNull()
            }
        }
        // i18n:off — содержимое демо-набора (песни, тексты, имена файлов и тем), а не интерфейс.
        val star = LibItem(Store.newId(), Kind.SONG, "Коль славен наш Господь в Сионе", slides = listOf(
            "Коль славен наш Господь в Сионе,\nНе может изъяснить язык.\nВелик Он в небесах на троне,\nВ былинках на земле велик.",
            "Везде, Господь, везде Ты славен,\nВо дни, в нощи сияньем равен.",
            "Тебя Твой агнец златорунный\nВ себе изображает нам;\nПсалтирью мы десятиструнной\nТебе приносим фимиам.",
        ), labels = listOf("Куплет 1", "Припев", "Куплет 2"))
        val grace = LibItem(Store.newId(), Kind.SONG, "Amazing Grace", slides = listOf(
            "Amazing grace! How sweet the sound\nThat saved a wretch like me!\nI once was lost, but now am found;\nWas blind, but now I see.",
            "'Twas grace that taught my heart to fear,\nAnd grace my fears relieved;\nHow precious did that grace appear\nThe hour I first believed.",
        ), labels = listOf("Verse 1", "Verse 2"))
        val news = LibItem(Store.newId(), Kind.TEXT, "Объявления", slides = listOf(
            "Добро пожаловать!\nНачало в 10:00",
            "Чай после встречи\nв малом зале",
            "Молодёжная встреча\nв пятницу в 19:00",
        ))
        val john = LibItem(Store.newId(), Kind.BIBLE, "Ин 3:16–17", bible = BiblePick(500, 3, 16, 17, DefaultBibles.FILES, ScriptureOptions(sideBySide = true)))
        // Псалмы у Синодального и KJV пронумерованы по-разному (Пс 22 — это Ps 23): псалом — одним переводом.
        val psalm = LibItem(Store.newId(), Kind.BIBLE, "Пс 22:1–4", bible = BiblePick(230, 22, 1, 4, listOf(DefaultBibles.FILES.first()), ScriptureOptions()))
        val texts = listOf(star, grace, news, john, psalm).map { it.copy(demo = true) }

        // Темы на фото и видео из набора: так сразу видно, как выглядят свои темы в зале.
        suspend fun bg(prefix: String) = files.firstOrNull { it.title.startsWith(prefix) }?.uri?.let { u -> runCatching { backgroundFrom(u) }.getOrNull() }
        val sunset = bg("Горы на закате")
        val night = bg("Звёздная ночь")
        val morning = bg("Утро в горах")
        val glow = bg("Огни")
        fun theme(name: String, style: TextStyle) = Theme(Store.newId(), name, style.copy(name = name), demo = true)
        val themes = listOfNotNull(
            sunset?.let { theme("Горы на закате", TextStyle(backgroundImage = it, shadow = true, shadowColor = 0xCC000000)) },
            night?.let { theme("Звёздная ночь", TextStyle(backgroundImage = it, color = 0xFFF4EEDF, shadow = true)) },
            morning?.let { theme("Утренний туман", TextStyle(backgroundImage = it, color = 0xFF14232E, shadow = false, valign = VAlign.TOP)) },
            glow?.let { theme("Тёплые огни", TextStyle(backgroundVideo = it, color = 0xFFFFF4E6, shadow = true)) },
        )
        // Живые фоны — часть демо-набора: песни с частями (куплет, припев, бридж) на интерактивных темах; «Вернуть демо» ставит их заново.
        val liveDemo = listOf(
            Triple("Господь — мой Пастырь", "cross", listOf("Куплет 1" to "Господь — мой Пастырь,\nя ни в чём не буду нуждаться", "Припев" to "Слава Ему вовеки,\nОн — наш Бог и Спаситель", "Бридж" to "Аллилуйя,\nАллилуйя")),
            Triple("Слава в вышних", "heart", listOf("Куплет 1" to "Слава в вышних Богу,\nи на земли мир", "Припев" to "В человецех благоволение,\nславим Имя Твоё")),
            Triple("Огонь Твой", "cross", listOf("Куплет 1" to "Огонь Твой сошёл на нас,\nмы горим для Тебя", "Припев" to "Свят, свят, свят,\nГосподь Саваоф")),
            Triple("Тихая ночь", "star", listOf("Куплет 1" to "Тихая ночь, святая ночь,\nвсё спит, лишь звезда горит")),
        )
        val liveSongs = liveDemo.map { (title, _, parts) -> LibItem(Store.newId(), Kind.SONG, title, slides = parts.map { it.second }, labels = parts.map { it.first }).copy(demo = true) }
        val liveThemes = liveDemo.map { (_, look, _) -> theme(L.sceneName(look), TextStyle(color = 0xFFFFFFFF, shadow = true, backgroundScene = app.deixis.core.SceneBackground(look))) }
        val liveStyles = liveSongs.mapIndexed { i, song -> "item:${song.id}" to liveThemes[i].style }.toMap()
        fun styleOf(name: String) = themes.firstOrNull { it.name == name }?.style
        val styles = listOfNotNull(
            styleOf("Звёздная ночь")?.let { "item:${star.id}" to it },
            styleOf("Тёплые огни")?.let { "item:${grace.id}" to it },
            styleOf("Утренний туман")?.let { "item:${news.id}" to it },
            styleOf("Горы на закате")?.let { "item:${john.id}" to it },
            styleOf("Звёздная ночь")?.let { "item:${psalm.id}" to it },
        ).toMap()

        // Сетлист — как настоящая встреча: объявления, песни, Писание, лекция, фото, видео.
        fun file(prefix: String) = files.firstOrNull { it.title.startsWith(prefix) }
        val order = liveSongs + listOfNotNull(news, star, john, grace, psalm, file("Лекция"), file("Город"), file("Конспект"),
            file("Горы на закате"), file("Звёздная ночь"), file("Утро"), file("Тёплые"), file("Огни"))
        // i18n:on
        val all = liveSongs + texts + files
        val demo = Setlist(Store.newId(), DEMO_SET, LocalDate.now().toString(), (order + all).map { it.id }.distinct())
        edit { d ->
            d.copy(
                items = all + d.items,
                // Первый запуск: пустой «Сегодня» уступает место «Демо»; при «Вернуть демо» своё не трогаем.
                setlists = d.setlists.filter { force || it.items.isNotEmpty() || it.id != d.active } + demo,
                active = demo.id,
                themes = d.themes + themes + liveThemes,
                styles = d.styles + styles + liveStyles,
            )
        }
    }

    /** Вернуть демо-набор (после «Убрать»): песни, тексты, файлы, темы и сетлист «Демо» заново. */
    fun restoreDemo() {
        if (hasDemo()) removeDemo(keepFiles = true)
        seedDemo(force = true)
    }

    private fun describe(uri: String, preferPresentation: Boolean): LibItem? {
        platform.keep(uri)
        val meta = platform.meta(uri)
        val name = meta.name.ifBlank { "file" }
        val size = meta.size
        val mime = meta.mime ?: mimeOf(name)
        val kind = when (mediaKindOf(name) ?: kindFromMime(mime)) {
            MediaKind.IMAGE -> Kind.PHOTO
            MediaKind.VIDEO -> Kind.VIDEO
            MediaKind.PDF -> if (preferPresentation) Kind.PRESENTATION else Kind.FILE
            MediaKind.PRESENTATION -> Kind.PRESENTATION
            MediaKind.DOCUMENT -> Kind.FILE
            MediaKind.TEXT -> Kind.TEXT
            null -> return null
        }
        val id = Store.newId()
        val ext = name.substringAfterLast('.', "").lowercase()
        // PPTX и DOCX переводятся в PDF прямо на телефоне: превью страниц и показ на любом экране без компьютера.
        if ((kind == Kind.PRESENTATION || ext in Docx.FORMATS) && platform.canConvertHere(ext)) return convertHere(id, name, uri, kind)
        return when (kind) {
            Kind.TEXT -> {
                val text = (platform.open(uri) ?: error(L.cantOpenFile)).use { it.readBytes().decodeToString() }
                // ChordPro и OpenLyrics — песня с частями «Куплет», «Припев»; чужой XML не подходит вовсе.
                val song = SongFormats.import(name, text)
                when {
                    song != null && song.slides.isNotEmpty() ->
                        LibItem(id, Kind.SONG, song.title.ifBlank { name.substringBeforeLast('.') }, slides = song.slides, labels = song.labels)
                    name.lowercase().endsWith(".xml") -> return null
                    else -> LibItem(id, Kind.TEXT, name.substringBeforeLast('.'), slides = splitIntoSlides(text))
                }
            }
            Kind.VIDEO -> {
                val dur = runCatching { platform.videoDurationMs(uri) }.getOrDefault(0L)
                LibItem(id, kind, name, uri = uri, mime = mime, size = size, durationMs = dur)
            }
            else -> {
                val pages = if (mime == "application/pdf" || name.lowercase().endsWith(".pdf"))
                    runCatching { platform.pdfPages(uri) }.getOrDefault(0)
                else 0
                LibItem(id, kind, name, uri = uri, mime = if (pages > 0) "application/pdf" else mime, size = size, pages = pages)
            }
        }
    }

    /** Перевод презентации или документа Word в PDF на самом телефоне; элемент библиотеки — уже PDF. */
    private fun convertHere(id: String, name: String, uri: String, kind: Kind): LibItem {
        progress.value = L.convertingPdf(name)
        try {
            val ext = name.substringAfterLast('.', "").lowercase()
            val src = File(platform.cacheDir, "convert-$id.$ext")
            (platform.open(uri) ?: error(L.cantOpenFile)).use { input -> src.outputStream().use { input.copyTo(it) } }
            val out = File(File(platform.filesDir, "converted").apply { mkdirs() }, "$id.pdf")
            val warning = try { platform.convertToPdf(src, ext, out) } finally { src.delete() }
            val outUri = platform.fileUri(out)
            val pages = platform.pdfPages(outUri)
            warning?.let { messages.tryEmit(it) }
            return LibItem(id, kind, name, uri = outUri, mime = "application/pdf", size = out.length(), pages = pages)
        } finally {
            progress.value = null
        }
    }

    /**
     * Документы Word, добавленные до встроенного перевода, показывались заглушкой «Переведётся при показе»:
     * переводятся один раз, в фоне, тот же элемент становится PDF со страницами.
     */
    private fun convertOldDocuments() = scope.launch {
        val profile = profiles.value.active
        val old = data.value.items.filter { it.uri != null && it.mime != "application/pdf" && it.pages == 0 && it.title.substringAfterLast('.', "").lowercase() in Docx.FORMATS }
        for (item in old) {
            val done = withContext(Dispatchers.IO) { runCatching { convertHere(item.id, item.title, item.uri!!, item.kind) }.getOrNull() } ?: continue
            // Профиль могли сменить, пока шёл перевод: документ остаётся в своём профиле и только заменяется там.
            editIn(profile) { d ->
                if (d.items.none { it.id == item.id }) d
                else d.copy(items = d.items.map { if (it.id == item.id) done.copy(style = item.style) else it },
                    // Прежний хэш — от файла Word: передаётся теперь PDF.
                    hashes = d.hashes - item.id, conversions = d.conversions - item.id)
            }
        }
    }

    /** Перенесённое из Holyrics — в библиотеку, темы и сетлист плейлиста (повторный перенос обновляет). */
    fun importHolyrics(haul: HolyricsHaul) = edit { d -> HolyricsImport.merge(d, haul) }

    fun saveItem(item0: LibItem) = edit { d ->
        val item = item0.copy(modified = System.currentTimeMillis())
        val exists = d.items.any { it.id == item.id }
        d.copy(items = if (exists) d.items.map { if (it.id == item.id) item else it } else listOf(item) + d.items)
    }

    fun deleteItem(id: String) {
        // В зале этот элемент — показ идёт дальше, пока не уйдёт другое; предпросмотр с ним закрывается.
        if (live.value?.source?.itemId == id || timer.value?.itemId == id) carryLive()
        if (preview.value?.source?.itemId == id) preview.value = null
        val showing = live.value?.source?.itemId == id
        edit { d ->
            val demo = d.items.firstOrNull { it.id == id }?.let(::isDemo) == true
            d.copy(
                items = d.items.filter { it.id != id },
                setlists = d.setlists.map { s -> s.copy(items = s.items.filter { it != id }) },
                recent = d.recent - id,
                styles = d.styles.filterKeys { k -> k != "item:$id" && !k.startsWith("slide:$id:") },
                hashes = d.hashes - id,
                conversions = d.conversions - id,
            ).let { if (demo) it else it.withDeleted("item:$id") }
        }
        // Переведённый PDF нужен, пока презентация в зале.
        if (!showing) File(File(platform.filesDir, "converted"), "$id.pdf").delete()
    }

    // ——— Сетлисты ———
    val activeSet: StateFlow<Setlist?> = data.map { d -> (d.setlists.firstOrNull { it.id == d.active } ?: d.setlists.firstOrNull())?.let { s -> if (s.items.size == s.items.toSet().size) s else s.copy(items = s.items.distinct()) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    fun pickSet(id: String) = edit { it.copy(active = id) }

    fun newSet(title: String, date: LocalDate): Setlist {
        val s = Setlist(Store.newId(), title.ifBlank { L.newSet }, date.toString())
        edit { d -> d.copy(setlists = listOf(s) + d.setlists, active = s.id) }
        return s
    }

    fun saveSet(s: Setlist) = edit { d -> d.copy(setlists = d.setlists.map { if (it.id == s.id) s else it }) }

    fun duplicateSet(id: String, date: LocalDate) = edit { d ->
        val s = d.setlists.firstOrNull { it.id == id } ?: return@edit d
        val copy = s.copy(id = Store.newId(), date = date.toString())
        d.copy(setlists = listOf(copy) + d.setlists)
    }

    /** Удаляет сетлист; если он был на главном — на главный встаёт ближайший по дате. Элементы библиотеки остаются. */
    fun deleteSet(id: String) = edit { d ->
        val rest = d.setlists.filter { it.id != id }
        val next = if (d.active == id) rest.minByOrNull { kotlin.math.abs(it.day.toEpochDay() - LocalDate.now().toEpochDay()) }?.id else d.active
        d.copy(setlists = rest, active = next, styles = d.styles - "set:$id").let { if (d.setlists.firstOrNull { s -> s.id == id }?.title == DEMO_SET) it else it.withDeleted("setlist:$id") }
    }

    /** Есть ли ещё что-то из демо-набора первого запуска. */
    fun hasDemo(): Boolean = data.value.let { d -> d.items.any(::isDemo) || d.setlists.any { it.title == DEMO_SET } }

    /**
     * Демо-элемент: с меткой или из папки демо-файлов. Старые наборы (до метки) узнаются по содержимому, а не только
     * по названию: своя песня «Amazing Grace» или свои «Объявления» не демо.
     */
    private fun isDemo(it: LibItem) = it.demo || it.uri?.contains("/files/demo/") == true || when (it.kind) {
        Kind.SONG, Kind.TEXT -> DEMO_STARTS[it.title]?.let { start -> it.slides.firstOrNull()?.startsWith(start) } == true
        Kind.BIBLE -> it.title in DEMO_TITLES && it.bible?.book in setOf(500, 230)
        else -> false
    }

    /** Убирает демо-набор: песни, тексты, файлы, сетлист «Демо», демо-темы. Своё не трогает. */
    fun removeDemo(keepFiles: Boolean = false) {
        val d0 = data.value
        val ids = d0.items.filter(::isDemo).map { it.id }.toSet()
        if (live.value?.source?.itemId in ids) { live.value = null; outs.value.forEach { it.client.mode(Mode.BLACK) } }
        if (preview.value?.source?.itemId in ids) preview.value = null
        edit { d ->
            // Сетлист «Демо» уходит, только если в нём одни демо-элементы; в свой «Демо» пользователь мог добавить своё.
            val sets = d.setlists.filter { s -> !(s.title == DEMO_SET && s.items.all { it in ids }) }.map { s -> s.copy(items = s.items.filter { it !in ids }) }
            d.copy(
                items = d.items.filter { it.id !in ids },
                setlists = sets,
                active = d.active?.takeIf { a -> sets.any { it.id == a } } ?: sets.firstOrNull()?.id,
                recent = d.recent.filter { it !in ids },
                themes = d.themes.filter { t -> !t.demo && !(t.name == "Горы" && t.style.backgroundImage?.let { b -> d.localFiles[b.sha256]?.contains("/files/demo/") } == true) },
                styles = d.styles.filterKeys { k -> ids.none { id -> k == "item:$id" || k.startsWith("slide:$id:") } },
                hashes = d.hashes - ids, conversions = d.conversions - ids,
            )
        }
        // Папка демо-файлов общая для всех профилей: стирается, только если профиль один.
        val shared = profiles.value.list.size > 1
        if (!keepFiles) scope.launch(Dispatchers.IO) {
            if (!shared) File(platform.filesDir, "demo").deleteRecursively()
            ids.forEach { File(File(platform.filesDir, "converted"), "$it.pdf").delete() }
        }
    }

    /**
     * Тема на ходу — из панели тем на главном: сразу в зал, для всего, что сейчас в зале (песня, документ),
     * и остаётся у него. Нет ничего в зале — у того, что в предпросмотре.
     */
    fun applyTheme(st: TextStyle) {
        val cue = live.value ?: preview.value ?: return
        val id = cue.source.itemId
        val style = unbaked(st)
        if (id != null) edit { d -> d.copy(styles = d.styles.filterKeys { !it.startsWith("slide:$id:") } + ("item:$id" to style)) }
        else {
            // Разовый показ (текст, Holyrics) — без элемента библиотеки: тема только у этого показа.
            if (live.value == cue) live.value = cue.copy(source = cue.source.copy(style = style))
            else preview.value = cue.copy(source = cue.source.copy(style = style))
        }
        draft.value = null
        live.value?.let(::deliver)
    }

    /**
     * Тема, перенесённая на песню или документ ([index] = null) или на один слайд: остаётся у него;
     * если он сейчас в зале — сразу и там.
     */
    fun applyThemeTo(itemId: String, index: Int?, st: TextStyle) {
        val style = unbaked(st)
        edit { d ->
            if (index == null) d.copy(styles = d.styles.filterKeys { !it.startsWith("slide:$itemId:") } + ("item:$itemId" to style))
            else d.copy(styles = d.styles + ("slide:$itemId:$index" to style))
        }
        live.value?.takeIf { it.source.itemId == itemId }?.let(::deliver)
    }

    /** Тема того, что сейчас в зале (или в предпросмотре): для отметки в панели тем. */
    fun currentStyle(): TextStyle = styleFor(live.value ?: preview.value).copy(caps = false, name = null)

    fun addToSet(itemId: String) = edit { d ->
        // Нет выбранного сетлиста — тот, что на главном (первый), а нет ни одного — новый на сегодня.
        val a = d.active?.takeIf { a -> d.setlists.any { it.id == a } } ?: d.setlists.firstOrNull()?.id
        if (a == null) {
            val set = Setlist(Store.newId(), L.today, LocalDate.now().toString(), listOf(itemId))
            return@edit d.copy(setlists = d.setlists + set, active = set.id)
        }
        d.copy(active = a, setlists = d.setlists.map { if (it.id == a && itemId !in it.items) it.copy(items = it.items + itemId) else it })
    }

    fun moveInSet(itemId: String, delta: Int) = edit { d ->
        val a = d.active ?: return@edit d
        d.copy(setlists = d.setlists.map { s ->
            if (s.id != a) return@map s
            val i = s.items.indexOf(itemId)
            val j = (i + delta).coerceIn(0, s.items.lastIndex)
            if (i < 0 || i == j) s else s.copy(items = s.items.toMutableList().apply { add(j, removeAt(i)) })
        })
    }

    fun removeFromSet(itemId: String) = edit { d ->
        val a = d.active ?: return@edit d
        d.copy(setlists = d.setlists.map { if (it.id == a) it.copy(items = it.items - itemId) else it })
    }

    // ——— Разовые показы: текст, Писание, Holyrics ———
    fun textSource(text: String, title: String = L.tText): Source? {
        val slides = splitIntoSlides(text)
        return if (slides.isEmpty()) null else Source(null, title, Kind.TEXT, slides.map { Slide.Text(it) })
    }

    /** Слайды из другой программы (Holyrics): с её оформлением и подписями. */
    fun showSlides(title: String, slides: List<String>, style: TextStyle?, labels: List<String?> = emptyList(), index: Int = 0) {
        if (slides.isEmpty()) return
        val src = Source(null, title, Kind.SONG, slides.mapIndexed { i, s -> Slide.Text(s, labels.getOrNull(i)) }, style)
        goLive(Cue(src, index.coerceIn(0, slides.lastIndex)))
    }

    /** Прохождение викторины: вопросы идут на все подключённые экраны, пульт ведёт игру сам. */
    val quiz = QuizSession(scope, { content ->
        surfaceNow = Surface.QUIZ
        for (o in outs.value) if (o.client.connection.value is Connection.Connected) runCatching { o.client.show(content) }
    })

    /** Книги (учебники): файлы в папке `books`; урок книги идёт на экраны страницами под формат главного экрана. */
    val books = BookStore(File(platform.filesDir, "books"))
    val book = BookSession({ content -> surfaceNow = Surface.BOOK; for (o in outs.value) if (o.client.connection.value is Connection.Connected) runCatching { o.client.show(content) } }, { screenRatio(receiverInfo.value) }, { x, y, on -> for (o in outs.value) if (o.client.connection.value is Connection.Connected) runCatching { o.client.bookPointer(x, y, on) } })

    init {
        scope.launch {
            book.state.map { s -> s?.let { LastLesson(it.book.id, it.chapter.id, it.lesson.id, it.index, BookText.plain(it.lesson.title)) } }
                .distinctUntilChanged().collect { p ->
                    if (p != null) lessonPos.edit { putString("book", p.bookId); putString("chapter", p.chapterId); putString("lesson", p.lessonId); putInt("page", p.page); putString("title", p.title) }
                }
        }
    }

    /** Ведущий живой игры: игра идёт на главном экране, пульт открывает её и шлёт команды. */
    /** Свои уроки: файлы в папке пульта; редактор держит открытый урок в [lessonDraft]. */
    val lessons = LessonStore(File(platform.filesDir, "lessons"))
    private val drafts = HashMap<String, LessonDraft>()
    fun lessonDraft(id: String): LessonDraft? = drafts[id] ?: lessons.read(id)?.let { LessonDraft(id, it, lessons, scope) }?.also { drafts[id] = it }
    fun dropLessonDraft(id: String) { drafts.remove(id)?.flush() }

    val quizHost = QuizHostSession(scope, { primary.value?.client }, { viewUrl.value?.replace("/view?k=", "/play?k=") })

    /** Есть ли куда открыть живую игру: подключённый главный экран Deixis. */
    fun canHostQuiz(): Boolean = primary.value?.client?.connection?.value is Connection.Connected

    /** Показывать ли пояснение после ответа — по настройке файла. */
    fun quizShowExplanations(s: QuizSession.State) = s.file.settings.showExplanations

    fun showImage(ref: FileRef) = showRemote(ref, false)
    fun showVideo(ref: FileRef) = showRemote(ref, true)

    /** Файл уже на главном экране (например из Holyrics): показывается без передачи. */
    private fun showRemote(ref: FileRef, video: Boolean) {
        val src = Source(null, ref.name, if (video) Kind.VIDEO else Kind.PHOTO, listOf(if (video) Slide.Movie else Slide.Picture))
        live.value = Cue(src, 0)
        primary.value?.client?.show(if (video) VideoContent(ref) else ImageContent(ref))
    }

    suspend fun importFromHolyrics(req: app.deixis.core.HolyricsMediaRequest): FileRef? {
        val o = outs.value.firstOrNull { (it.client.connection.value as? Connection.Connected)?.receiver?.holyrics == true } ?: return null
        progress.value = L.fromHolyrics(req.name)
        return try { o.client.importFromHolyrics(req) } finally { progress.value = null }
    }

    fun importBible(uri: String) = scope.launch {
        try {
            val m = withContext(Dispatchers.IO) { bible.import(uri) }
            bibleModules.value = withContext(Dispatchers.IO) { bible.modules() }
            scriptureCache.clear()
            withContext(Dispatchers.IO) { warmScripture() }
            messages.emit(L.translationAdded(m.title))
        } catch (e: Exception) {
            messages.emit(e.message ?: L.cantAddModule)
        }
    }

    fun removeBible(fileName: String) {
        bible.remove(fileName)
        if (fileName !in DefaultBibles.FILES) edit { it.withDeleted("bible:$fileName") }
        bible.selected = bible.selected - fileName
        bibleModules.value = bible.modules()
        scriptureCache.clear()
        scope.launch(Dispatchers.IO) { warmScripture() }
    }

    // ——— Демонстрация экрана ———
    /** Куда идёт трансляция экрана телефона: выбранный экран; null — главный (первый). */
    val mirrorTarget = MutableStateFlow<String?>(null)

    /** Ссылка для браузера на трансляцию экрана выбранного (или главного) экрана. */
    fun mirrorBrowserUrl(): String? = mirrorOutput()?.client?.viewUrl()?.let { "$it&screen=1" }

    private fun mirrorOutput(): Output? =
        mirrorTarget.value?.let { id -> outs.value.firstOrNull { it.target.id == id && it.client.connection.value is Connection.Connected } } ?: primary.value

    fun openScreenStream(): ScreenStream? {
        val o = mirrorOutput() ?: return null
        if (o.client.connection.value !is Connection.Connected) return null
        screenStream?.close()
        return o.client.openStream().also { screenStream = it }
    }

    private var screenAudio: app.deixis.core.AudioSender? = null

    /** Звук трансляции на тот же экран, что и картинка; null — нет связи. */
    fun openScreenAudio(): app.deixis.core.AudioSender? {
        val o = mirrorOutput() ?: return null
        if (o.client.connection.value !is Connection.Connected) return null
        screenAudio?.close()
        val a = o.client.openAudio()
        screenAudio = a
        // Экран старой версии звука не принимает: картинка идёт, а звук — нет. Подсказать один раз.
        scope.launch {
            kotlinx.coroutines.delay(SOUND_CHECK_MS)
            if (a.unsupported && screenAudio === a) messages.emit(L.screenNoAudio)
        }
        return a
    }

    fun soundFailed(reason: String?) = scope.launch { messages.emit(L.noSoundBecause(reason ?: L.phoneSoundNA)) }

    fun showScreen(width: Int, height: Int) = scope.launch {
        sharing.value = true
        val cue = Cue(Source(null, L.screenShare, null, listOf(Slide.Screen(width, height))), 0)
        live.value = cue
        mirrorOutput()?.client?.show(ScreenContent(width, height))
    }

    fun screenStopped(error: String?) = scope.launch {
        screenAudio?.close()
        screenAudio = null
        screenStream?.close()
        screenStream = null
        val wasSharing = sharing.value
        sharing.value = false
        if (live.value?.slide is Slide.Screen) {
            live.value = null
            // Последний кадр мог захватить шторку уведомлений: в зале остаётся чёрный экран, а не он.
            if (wasSharing) mirrorOutput()?.client?.mode(Mode.BLACK)
        }
        error?.let { messages.emit(it) }
    }

    /** Проверка перед началом: какие экраны требуют внимания. */
    fun check(): String {
        val list = outputs.value
        if (list.isEmpty()) return L.noneConnected
        val bad = list.filter { it.state != OutState.ONLINE }
        return if (bad.isEmpty()) L.allReady else L.needsAttention + bad.joinToString { "${it.target.name} (${it.state.text})" }
    }

    /** Большой файл: не передаётся, показывается демонстрацией экрана. */
    fun largeFor(item: LibItem): LargeFile? =
        if (item.size > FILE_LIMIT_BYTES && item.uri != null) LargeFile(item.uri, item.title, item.mime ?: mimeOf(item.title)) else null

    private fun heicToJpeg(uri: String, name: String): UploadSource {
        val jpegName = name.substringBeforeLast('.') + ".jpg"
        val tmp = File(platform.cacheDir, "upload-$jpegName")
        if (!platform.heicToJpeg(uri, tmp)) error(L.cantRead(name))
        return fileSource(tmp, jpegName)
    }

    private fun fileSource(file: File, name: String) = object : UploadSource {
        override val name = name
        override val size = file.length()
        override val mime = mimeOf(name)
        override fun open(): InputStream = file.inputStream()
    }

    private fun kindFromMime(mime: String?): MediaKind? = when {
        mime == null -> null
        mime.startsWith("image/") -> MediaKind.IMAGE
        mime.startsWith("video/") || mime.startsWith("audio/") -> MediaKind.VIDEO
        mime == "application/pdf" -> MediaKind.PDF
        mime.startsWith("text/") -> MediaKind.TEXT
        else -> null
    }

    private fun key(t: Target) = when (t.kind) {
        Target.Kind.CABLE, Target.Kind.MIRACAST -> "cable"
        Target.Kind.LOCAL -> "local"
        else -> t.id
    }

    // ——— Глубинная синхронизация своих устройств ———
    // Работает только при включённом тумблере и заданном ключе экосистемы: сервер для своих устройств, поиск их в сети
    // и обмен — раз в [SYNC_EVERY_MS] и сразу, когда в сети появляется новое устройство. Новых служб Android не заводится:
    // всё идёт, пока приложение живо (служба связи с экранами у него и так есть).

    /** Итог последнего обмена и идёт ли он сейчас. */
    data class SyncState(val running: Boolean = false, val lastAt: Long = 0, val pulled: Int = 0, val pushed: Int = 0, val failed: Int = 0, val conflicts: Int = 0, val peers: Int = 0)

    val syncState = MutableStateFlow(SyncState())
    /** Записи, что ждут согласия оператора (тяжелее 100 МБ) или места у принимающего устройства. */
    val syncWaiting = MutableStateFlow<List<app.deixis.core.sync.WaitingItem>>(emptyList())

    private val syncKick = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val syncApproved = mutableSetOf<String>()
    @Volatile private var syncPeers: List<app.deixis.core.sync.FoundSyncPeer> = emptyList()

    /** Данные пульта для синхронизации. Правки идут через главный поток, как и все остальные. */
    val syncStore: PultSyncStore by lazy {
        PultSyncStore(
            filesDir = platform.filesDir,
            read = { store.data },
            edit = { change -> kotlinx.coroutines.runBlocking(Dispatchers.Main.immediate) { edit(change) } },
            backup = { d, reason -> backups.save(d, reason) },
            bibles = object : SyncBibleFiles {
                override fun files() = bible.files()
                override fun place(name: String, src: File) = bible.place(name, src)
                override fun remove(name: String) = bible.remove(name)
            },
            openUri = { runCatching { platform.open(it) }.getOrNull() },
            fileSize = { runCatching { platform.meta(it).size }.getOrDefault(0L) },
            fileUri = { platform.fileUri(it) },
            isDemo = ::isDemo,
            isDemoSetlist = { it.title == DEMO_SET },
            normalizeSettings = ::forEdition,
            onOutside = { scope.launch(Dispatchers.IO) { bibleModules.value = bible.modules(); scriptureCache.clear(); warmScripture() } },
        )
    }

    /** «Синхронизировать»: обменяться сейчас; ждущее согласия (тяжелее 100 МБ) — принять. */
    fun syncNow(approveWaiting: Boolean = true) {
        if (approveWaiting) synchronized(syncApproved) { syncApproved += syncWaiting.value.map { it.entry.id } }
        syncKick.trySend(Unit)
    }

    private fun startSync() {
        scope.launch {
            settings.map { it.deepSync && app.deixis.core.Ecosystem.valid(it.ecosystemKey) }.distinctUntilChanged().collectLatest { on ->
                syncState.value = SyncState()
                syncWaiting.value = emptyList()
                // i18n:off
                if (on) runCatching { runSync() }.onFailure { if (it !is kotlinx.coroutines.CancellationException) app.deixis.diag.Log.w("sync", "синхронизация остановлена", it) }
                // i18n:on
            }
        }
    }

    private suspend fun runSync() = withContext(Dispatchers.IO) {
        if (settings.value.deviceUid.isEmpty()) withContext(Dispatchers.Main) { setSettings { it.copy(deviceUid = "dx-" + Store.newId() + Store.newId()) } }
        val uid = settings.value.deviceUid
        val key = { settings.value.ecosystemKey.takeIf { app.deixis.core.Ecosystem.valid(it) } }
        val tmp = File(platform.cacheDir, "sync").apply { mkdirs() }
        val name = settings.value.deviceLabel.ifEmpty { deviceName }
        val host = app.deixis.core.sync.SyncHost(syncStore, key, uid, name, tmpDir = tmp)
        val client = app.deixis.core.sync.SyncClient(syncStore, key, uid, tmpDir = tmp, findPeers = { syncPeers })
        multicastOn()
        try {
            host.start()
            val watcher = launch {
                while (true) {
                    runCatching {
                        app.deixis.core.sync.SyncDiscovery.browse().collect { list ->
                            val known = syncPeers.map { it.id }.toSet()
                            syncPeers = list
                            if (list.any { it.id != uid && it.id !in known }) syncKick.trySend(Unit)
                        }
                    // i18n:off
                    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else app.deixis.diag.Log.w("sync", "поиск своих устройств не удался", it) }
                    // i18n:on
                    delay(SYNC_RETRY_MS)
                }
            }
            val ticker = launch { while (true) { delay(SYNC_EVERY_MS); syncKick.trySend(Unit) } }
            syncKick.trySend(Unit)
            try {
                for (k in syncKick) syncCycle(client, uid)
            } finally { watcher.cancel(); ticker.cancel() }
        } finally {
            host.stop()
            client.close()
            syncPeers = emptyList()
            multicastOff()
        }
    }

    private suspend fun syncCycle(client: app.deixis.core.sync.SyncClient, uid: String) {
        syncState.update { it.copy(running = true) }
        val approved = synchronized(syncApproved) { syncApproved.toSet() }
        val reports = runCatching { client.syncAll(approved) }.getOrDefault(emptyList())
        // Пир с другим ключом или не ответивший — не ошибка оператору: он просто не «свой».
        val ok = reports.filter { it.error == null }
        val waiting = ok.flatMap { it.waiting }.distinctBy { it.entry.id to it.direction }
        synchronized(syncApproved) { syncApproved.retainAll(waiting.map { it.entry.id }.toSet()) }
        syncWaiting.value = waiting
        if (platform.edition == Edition.DEV) ok.forEach { ledger.synced(it.peer) }
        syncState.value = SyncState(false, System.currentTimeMillis(), ok.sumOf { it.pulled }, ok.sumOf { it.pushed }, ok.sumOf { it.failed }, ok.sumOf { it.conflicts }, syncPeers.count { it.id != uid })
    }

    // Запуск — в самом конце: к этому месту все поля класса уже созданы.
    init { startSync() }
}

private const val SYNC_EVERY_MS = 5 * 60_000L
private const val SYNC_RETRY_MS = 30_000L
private const val LEDGER_EVERY_MS = 60_000L
private const val LEDGER_LOG_BATCH = 5_000

/** Журнал экрана в отчёте — последние полмегабайта: начало дня обычно не нужно. */
private const val MAX_SCREEN_LOG = 512 * 1024
private const val SCREEN_LOG_EVERY_MS = 45_000L
/** Сколько последних плашек и строк помнит пульт. */
private const val OVERLAY_DRAFTS = 8

/** Демо-набор первого запуска: сетлист и элементы, которые убираются кнопкой в настройках. */
private const val DEMO_SET = "Демо"
/** Через сколько проверить, принял ли экран звук (три попытки соединения). */
private const val SOUND_CHECK_MS = 4_000L
/** Сколько введённых вручную адресов экранов помнится между запусками. */
private const val MANUAL_KEEP = 8
/** Сколько после потери связи с запомненным экраном (или запуска пульта) идёт поиск без открытого списка экранов. */
private const val DISCOVERY_NEED_MS = 120_000L
/** Как часто пробовать запомненные адреса потерянных экранов, пока поиск выключен. */
private const val KNOWN_PROBE_MS = 45_000L
/** Предупреждение «не сохраняется» — не чаще раза в 30 секунд, а не на каждое изменение. */
private const val SAVE_WARNING_MS = 30_000L
/** Сообщение о сбое фоновой работы — не чаще раза в это время. */
private const val CRASH_TOAST_MS = 10_000L
/** Отправка «заранее»: сколько отказов подряд при живой связи терпится и пауза между ними. */
private const val AHEAD_FAILURES = 3
private const val AHEAD_RETRY_MS = 2_000L
/** Начало первого слайда демо-песен и текстов старых наборов (до метки demo). */
// i18n:off — названия демо-набора: по ним узнаются его старые элементы, это данные, а не интерфейс.
private val DEMO_STARTS = mapOf(
    "Коль славен наш Господь в Сионе" to "Коль славен наш Господь в Сионе",
    "Amazing Grace" to "Amazing grace! How sweet the sound",
    "Объявления" to "Добро пожаловать!",
)
private val DEMO_TITLES = setOf("Коль славен наш Господь в Сионе", "Amazing Grace", "Объявления", "Ин 3:16–17", "Пс 22:1–4")
// i18n:on
