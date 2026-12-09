package app.deixis.phone

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.deixis.core.DevInfo
import app.deixis.core.DevLog
import app.deixis.diag.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «Устройство (Dev)»: только у Deixis Dev. Подключённое устройство (ТВ, компьютер, телефон-экран) показывает администратору-
 * разработчику свои характеристики, память и журнал программы — когда что-то сломалось, а найти причину в самой программе
 * нельзя. Право даёт экран, и только по ключу «моих устройств» (см. docs/dev/ECOSYSTEM.md); без него лист сообщает об этом.
 */
@Composable
fun DevToolsEntry(c: Controller, t: Target) {
    if (c.platform.edition != Edition.DEV) return
    val ui = LocalUi.current
    GHead(L.devTitle)
    Group {
        Cell(L.devTitle, L.devEntrySub, kind = "info", onClick = { ui.push(L.devTitle) { DevToolsSheet(c, t) } })
        // i18n:off
        Cell("Лицензии", "Выдать код, продлить, отозвать", kind = "info", onClick = { ui.push("Лицензии") { LicenseIssueSheet(c, t) } })
        Cell("Учебник с GitHub", "Обновить «Интерактивный русский»", kind = "info", onClick = { ui.push("Учебник с GitHub") { TextbookSyncSheet(c) } })
        // i18n:on
    }
}

@Composable
fun DevToolsSheet(c: Controller, t: Target) {
    val ui = LocalUi.current
    val host = LocalHost.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<DevInfo?>(null) }
    var log by remember { mutableStateOf<DevLog?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var level by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var shown by remember { mutableIntStateOf(PAGE) }
    var tick by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    var auto by remember { mutableStateOf(false) }
    val levels = listOf(Log.Level.DEBUG, Log.Level.INFO, Log.Level.WARN, Log.Level.ERROR)

    // Обновление — по кнопке; «Автообновление» включает повтор, пока лист открыт.
    LaunchedEffect(t.id, tick, auto, level, query, shown) {
        val client = c.clientOf(t)
        while (true) {
            if (client != null) withContext(Dispatchers.IO) {
                info = client.devInfo()
                log = client.devLog(level = levels[level], limit = shown, text = query)
            }
            loaded = true
            if (!auto) break
            delay(AUTO_MS)
        }
    }

    val i = info
    if (i == null) {
        Note(if (loaded) L.devNoRights else L.devLoading)
        Btn(L.diagAgain, Modifier.fillMaxWidth().padding(top = T.gap), icon = "refresh") { loaded = false; tick++ }
        return
    }

    Seg(listOf(DT.tabOverview, L.devSpecs, L.devLog), tab, Modifier.fillMaxWidth().padding(bottom = T.gap)) { tab = it }
    if (tab == 0) {
        // i18n:off
        Group {
            Cell(L.devSettingsTitle, L.devSettingsSub, kind = "info", onClick = { ui.push(L.devSettingsTitle) { DeviceSettingsSheet(c, t) } })
            Sep(T.gutter)
            Cell("Файлы устройства", "Смотреть, забрать текст, положить, удалить — папка данных «${i.device}»", kind = "info", onClick = { ui.push("Файлы устройства") { DevFilesSheet(c, t) } })
            Sep(T.gutter)
            Cell("Обновить устройство без интернета", "Установщик с этого устройства — на «${i.device}»", kind = "info", onClick = { ui.push("Обновление без интернета") { UpdatePushSheet(c, t, i) } })
            Sep(T.gutter)
            Cell("Склад установщиков", "Все сборки (телефон, ТВ, Windows, Mac, Linux) хранятся здесь и уходят по Wi-Fi", kind = "info", onClick = { ui.push("Склад установщиков") { InstallersSheet(c) } })
        }
        // i18n:on

        GHead(L.devNow)
        Group {
            Cell(L.devShowing, i.showing, chevron = null)
            Sep(T.gutter)
            Cell(L.devRemotes(i.connected.size, i.viewers), i.connected.joinToString("\n") { it.sender + if (it.address.isNotBlank()) " · ${it.address}" else "" }.ifEmpty { L.devNone }, chevron = null)
        }
    }
    if (tab == 1) {
        GHead(L.devSpecs)
        val s = i.system
        Group {
            Cell(i.device, listOf(i.platform, "Deixis ${i.appVersion}", i.edition).filter { it.isNotBlank() }.joinToString(" · "), chevron = null)
            Sep(T.gutter)
            Cell(L.devSystem, "${s.os} · ${s.arch} · ${s.runtime}", chevron = null)
            Sep(T.gutter)
            Cell(L.devCpu, "${s.cpu} · ${L.devCores(s.cores)}" + if (s.load >= 0) " · ${L.devLoad} ${"%.2f".format(Locale.ROOT, s.load)}" else "", chevron = null)
            Sep(T.gutter)
            Cell(L.devHeap, "${devMb(s.heapUsed)} / ${devMb(s.heapMax)}", chevron = null)
            if (s.ramTotal > 0) { Sep(T.gutter); Cell(L.devRam, "${L.devFree} ${devMb(s.ramFree)} / ${devMb(s.ramTotal)}", chevron = null) }
            if (s.diskTotal > 0) { Sep(T.gutter); Cell(L.devDisk, "${L.devFree} ${devMb(s.diskFree)} / ${devMb(s.diskTotal)}", chevron = null) }
            Sep(T.gutter)
            Cell(L.devShowFiles, "${devMb(i.storageUsed)} / ${devMb(i.storageLimit)}", chevron = null)
            Sep(T.gutter)
            Cell(L.devUptime, uptime(s.uptimeSec), chevron = null)
            Sep(T.gutter)
            Cell(L.devNetwork, s.network.joinToString("\n").ifEmpty { L.devNone }, chevron = null)
        }
    }
    if (tab == 2) {
        GHead(L.devLog)
        val st = i.log
        Note("${L.devLogOnDisk}: ${devMb(st.diskUsed)} / ${devMb(st.diskLimit)} · ${L.devLogInMemory}: ${st.memoryEntries} · ${L.devLogLevel}: ${st.minLevel}")
        Seg(listOf(L.devLvlAll, L.devLvlInfo, L.devLvlWarn, L.devLvlError), level, Modifier.fillMaxWidth().padding(top = T.gapS)) { level = it; shown = PAGE }
        Spacer(Modifier.height(T.gapS))
        Field(query, L.devFilterHint) { query = it; shown = PAGE }
        Group(Modifier.padding(top = T.gap)) { SwitchRow(L.devAuto, auto) { auto = it } }

        val entries = log?.entries.orEmpty().asReversed()
        if (entries.isEmpty()) Note(L.devLogEmpty, Modifier.padding(top = T.gap))
        else Group(Modifier.padding(top = T.gap)) {
            entries.forEachIndexed { n, e ->
                if (n > 0) Sep(T.gutter)
                Cell(
                    e.message.lineSequence().firstOrNull().orEmpty(), "${STAMP.format(Date(e.at))} · ${e.level.name} · ${e.tag}",
                    kind = when (e.level) { Log.Level.ERROR -> "close"; Log.Level.WARN -> "info"; else -> null },
                    chevron = null,
                    onClick = { host.platform.copyText(e.toString() + e.message.lineSequence().drop(1).joinToString("") { "\n$it" }); ui.toast(L.copied) },
                )
            }
        }
        if (entries.size >= shown) {
            Btn(L.devMore, Modifier.fillMaxWidth().padding(top = T.gapS), icon = "refresh") { shown += PAGE }
        }

        Spacer(Modifier.height(T.gap))
        Btn(L.devRefresh, Modifier.fillMaxWidth(), icon = "refresh") { tick++ }
        Spacer(Modifier.height(T.gapS))
        Btn(L.devCopyLog, Modifier.fillMaxWidth(), icon = "copy", enabled = entries.isNotEmpty()) {
            host.platform.copyText(entries.asReversed().joinToString("\n") { it.toString() })
            ui.toast(L.copied)
        }
        Spacer(Modifier.height(T.gapS))
        Btn(L.devShareFile, Modifier.fillMaxWidth(), icon = "send", kind = BtnKind.TINT) {
            scope.launch {
                val text = withContext(Dispatchers.IO) { c.clientOf(t)?.devLogFile() }
                if (text == null) ui.toast(L.failedShort)
                else runCatching { host.platform.shareFile(L.devTitle, "deixis-${i.platform}-log.txt", text) }.onFailure { ui.toast(it.message ?: L.failedShort) }
            }
        }
        Note(L.devPrivacy)
    }
}

/**
 * «Настройки устройства»: администратор-разработчик читает и правит настройки подключённого экрана — название, режим зала после
 * запуска и громкость видео по умолчанию. Правка записывается на самом устройстве (`/api/dev/settings`) и сохраняется после перезапуска;
 * область показа и память файлов показаны для справки, меняются в своих окнах. Сбой связи ничего не меняет на экране и в зале.
 */
@Composable
fun DeviceSettingsSheet(c: Controller, t: Target) {
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<app.deixis.core.DeviceSettingsInfo?>(null) }
    var name by remember { mutableStateOf("") }
    var start by remember { mutableIntStateOf(0) }
    var volume by remember { mutableIntStateOf(100) }
    var tick by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    val modes = listOf(app.deixis.core.DeviceSettings.START_NORMAL, app.deixis.core.DeviceSettings.START_BLACK, app.deixis.core.DeviceSettings.START_LOGO)

    LaunchedEffect(t.id, tick) {
        val got = c.clientOf(t)?.let { cl -> withContext(Dispatchers.IO) { cl.devSettings() } }
        info = got
        got?.let { name = it.settings.name; start = modes.indexOf(it.settings.startMode).coerceAtLeast(0); volume = it.settings.defaultVolume }
        loaded = true
    }

    val i = info
    if (i == null) {
        Note(if (loaded) L.devNoRights else L.devLoading)
        Btn(L.diagAgain, Modifier.fillMaxWidth().padding(top = T.gap), icon = "refresh") { loaded = false; tick++ }
        return
    }
    val draft = app.deixis.core.DeviceSettings(name.trim(), modes[start], volume)
    val changed = draft != i.settings

    GHead(L.devSetName)
    Field(name, i.announcedName) { if (it.length <= app.deixis.core.DeviceSettings.NAME_MAX && it.none { ch -> ch.isISOControl() }) name = it }
    Note(L.devSetNameNote(i.announcedName))
    GHead(L.devSetStart)
    Seg(listOf(L.devSetStartNormal, L.devSetStartBlack, L.devSetStartLogo), start, Modifier.fillMaxWidth()) { start = it }
    Group { Cell(L.devSetVolume, null, chevron = null) { Stepper("$volume", { volume = (volume - VOLUME_STEP).coerceAtLeast(0) }, { volume = (volume + VOLUME_STEP).coerceAtMost(100) }) } }

    GHead(L.devSetOther)
    Group {
        Cell(L.devSetArea, if (i.area == null) L.devSetAreaFull else L.devSetAreaCustom, chevron = null)
        Sep(T.gutter)
        Cell(L.devShowFiles, "${devMb(i.storageLimit)}", chevron = null)
    }
    Spacer(Modifier.height(T.gap))
    Btn(L.save, Modifier.fillMaxWidth(), icon = "check", kind = BtnKind.TINT, enabled = changed && !saving) {
        saving = true
        scope.launch {
            val saved = withContext(Dispatchers.IO) { c.clientOf(t)?.devSettingsPut(draft) }
            saving = false
            if (saved == null) ui.toast(L.failedShort) else { info = saved; ui.toast(L.saved) }
        }
    }
    Spacer(Modifier.height(T.gapS))
    Btn(L.devSetReset, Modifier.fillMaxWidth(), icon = "refresh", enabled = draft != app.deixis.core.DeviceSettings()) { name = ""; start = 0; volume = 100 }
}

/** Состояние обновления сайта учебника: общее для проверки при запуске (Wi-Fi) и кнопки в «Обновлениях». */
object TextbookSiteStatus {
    var newer by androidx.compose.runtime.mutableStateOf<Boolean?>(null)
    var busy by androidx.compose.runtime.mutableStateOf(false)
    var progress by androidx.compose.runtime.mutableStateOf("")
    var version by androidx.compose.runtime.mutableStateOf("")
}

/** В «Обновлениях»: учебник (сайт и книга для показа) и другие версии приложения. Сеть — по кнопке; проверка при запуске — только на Wi-Fi и без загрузки. */
@Composable
fun UpdatesDevSection(c: Controller) {
    val host = LocalHost.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val site = host.textbookSite
    val sync = rememberTextbookSync(c, ui)
    if (sync != null) {
        val s = TextbookSiteStatus
        GHead(DT.textbook)
        Group {
            if (site != null) {
                Cell(DT.site, when {
                    s.busy -> s.progress
                    s.newer == true -> DT.siteNewer
                    s.version.isNotBlank() -> DT.siteVersion(s.version)
                    else -> DT.siteBundled
                }, chevron = null)
                Sep(T.gutter)
            }
            Cell(DT.book, if (sync.busy) sync.progress else if (sync.have.isBlank()) L.tbNotLoaded else L.tbVersion(sync.have), chevron = null)
        }
        Btn(DT.updateTextbook, Modifier.fillMaxWidth().padding(top = T.gap), icon = "refresh", kind = if (s.newer == true) BtnKind.TINT else BtnKind.PLAIN, enabled = !s.busy && !sync.busy) {
            if (site == null) { sync.run(); return@Btn }
            s.busy = true; s.progress = DT.siteChecking
            scope.launch {
                val v = withContext(Dispatchers.IO) { site.update { d, n -> s.progress = DT.siteDownloading(d, n) } }
                s.busy = false; s.progress = ""
                if (v == null) ui.toast(DT.siteFailed)
                else { s.version = v; s.newer = false; ui.toast(DT.siteDone) }
                sync.run()
            }
        }
        Note(DT.textbookNote)
    }
    if (c.platform.edition == Edition.DEV) {
        GHead(DT.others)
        Group { Cell(DT.installers, DT.installersSub, kind = "info", onClick = { ui.push(DT.installers) { InstallersSheet(c) } }) }
    }
}

private object DT {
    // i18n:off
    val tabOverview get() = tr("Обзор", "Umumiy", "Overview")
    val textbook get() = tr("Учебник", "Darslik", "Textbook")
    val site get() = tr("Сайт учебника", "Darslik sayti", "Textbook site")
    val book get() = tr("Книга для показа", "Ko‘rsatuv kitobi", "Book for the show")
    val siteBundled get() = tr("Вшитая в приложение", "Ilovaga o‘rnatilgan", "Built into the app")
    val siteNewer get() = tr("Есть новая версия", "Yangi versiya bor", "A newer version is available")
    fun siteVersion(v: String) = tr("Версия $v", "Versiya $v", "Version $v")
    val siteChecking get() = tr("Проверка…", "Tekshirilmoqda…", "Checking…")
    fun siteDownloading(d: Int, n: Int) = tr("Загрузка $d из $n", "Yuklanmoqda $d / $n", "Downloading $d of $n")
    val siteFailed get() = tr("Не удалось обновить учебник: прежний остаётся", "Darslikni yangilab bo‘lmadi: avvalgisi qoladi", "Could not update the textbook: the old one stays")
    val siteDone get() = tr("Учебник обновлён", "Darslik yangilandi", "Textbook updated")
    val updateTextbook get() = tr("Обновить учебник", "Darslikni yangilash", "Update textbook")
    val textbookNote get() = tr("Скачивается с GitHub по кнопке (около 30 МБ при первом обновлении). При запуске на Wi-Fi приложение только проверяет, есть ли новое.", "GitHub’dan tugma bosilganda yuklanadi (birinchi marta taxminan 30 MB). Wi-Fi’da ishga tushganda faqat yangisi borligini tekshiradi.", "Downloaded from GitHub on tap (about 30 MB the first time). On Wi-Fi at launch the app only checks whether there is something new.")
    val others get() = tr("Другие версии", "Boshqa versiyalar", "Other versions")
    val installers get() = tr("Установщики для других устройств", "Boshqa qurilmalar uchun o‘rnatgichlar", "Installers for other devices")
    val installersSub get() = tr("Телефон, ТВ, Windows, Mac, Linux: скачать и раздать по Wi-Fi", "Telefon, TV, Windows, Mac, Linux: yuklab Wi-Fi orqali tarqatish", "Phone, TV, Windows, Mac, Linux: download and share over Wi-Fi")
    // i18n:on
}

private const val VOLUME_STEP = 10
private const val PAGE = 200
private const val AUTO_MS = 3_000L
private val STAMP = SimpleDateFormat("dd.MM HH:mm:ss.SSS", Locale.ROOT)

private fun devMb(bytes: Long): String = if (bytes >= 1_073_741_824L) "%.1f ${L.devGb}".format(Locale.ROOT, bytes / 1_073_741_824.0) else "${bytes / 1_048_576} ${L.devMb}"

private fun uptime(sec: Long): String {
    val d = sec / 86_400; val h = sec % 86_400 / 3_600; val m = sec % 3_600 / 60
    return if (d > 0) "${d}d ${h}h ${m}m" else if (h > 0) "${h}h ${m}m" else "${m}m ${sec % 60}s"
}

// ——— Строки листа: расширения L (ru / uz латиницей / en), чтобы не трогать общий Strings.kt ———

private fun tr(ru: String, uz: String, en: String): String = when (I18n.lang) {
    Lang.RU -> ru
    Lang.UZ -> uz
    Lang.EN -> en
}

// i18n:off
val L.devTitle: String get() = tr("Устройство (Dev)", "Qurilma (Dev)", "Device (Dev)")
val L.devEntrySub: String get() = tr("Характеристики, память и журнал программы на этом устройстве", "Bu qurilmadagi dastur xususiyatlari, xotirasi va jurnali", "Specs, memory and the program log of this device")
val L.devNoRights: String get() = tr(
    "Нет доступа. Журнал устройства открыт только Deixis Dev, подключённой по общему ключу «моих устройств»: нужен один и тот же ключ на обоих устройствах, подключение заново.",
    "Ruxsat yo‘q. Qurilma jurnali faqat “mening qurilmalarim” umumiy kaliti bilan ulangan Deixis Dev uchun ochiq: ikkala qurilmada bir xil kalit kerak, qayta ulanish lozim.",
    "No access. The device log is open only to Deixis Dev connected with the shared “my devices” key: both devices need the same key, then connect again.",
)
val L.devLoading: String get() = tr("Запрашивается…", "So‘ralmoqda…", "Requesting…")
val L.devSpecs: String get() = tr("Характеристики", "Xususiyatlar", "Specifications")
val L.devSystem: String get() = tr("Система", "Tizim", "System")
val L.devCpu: String get() = tr("Процессор", "Protsessor", "Processor")
fun L.devCores(n: Int): String = tr("ядер: $n", "yadrolar: $n", "cores: $n")
val L.devLoad: String get() = tr("нагрузка", "yuklama", "load")
val L.devHeap: String get() = tr("Память программы", "Dastur xotirasi", "Program memory")
val L.devRam: String get() = tr("Оперативная память", "Operativ xotira", "RAM")
val L.devDisk: String get() = tr("Диск", "Disk", "Disk")
val L.devFree: String get() = tr("свободно", "bo‘sh", "free")
val L.devShowFiles: String get() = tr("Файлы показа", "Ko‘rsatuv fayllari", "Show files")
val L.devUptime: String get() = tr("Работает", "Ishlamoqda", "Uptime")
val L.devNetwork: String get() = tr("Сеть", "Tarmoq", "Network")
val L.devNone: String get() = tr("нет", "yo‘q", "none")
val L.devNow: String get() = tr("Сейчас", "Hozir", "Now")
val L.devShowing: String get() = tr("В зале", "Zalda", "In the hall")
fun L.devRemotes(n: Int, viewers: Int): String = tr("На связи: пультов $n, зрителей $viewers", "Aloqada: pultlar $n, tomoshabinlar $viewers", "Connected: remotes $n, viewers $viewers")
val L.devLog: String get() = tr("Журнал", "Jurnal", "Log")
val L.devLogOnDisk: String get() = tr("на диске", "diskda", "on disk")
val L.devLogInMemory: String get() = tr("в памяти записей", "xotirada yozuvlar", "entries in memory")
val L.devLogLevel: String get() = tr("уровень", "daraja", "level")
val L.devLvlAll: String get() = tr("Все", "Hammasi", "All")
val L.devLvlInfo: String get() = tr("Инфо", "Info", "Info")
val L.devLvlWarn: String get() = tr("Предупр.", "Ogoh.", "Warn")
val L.devLvlError: String get() = tr("Ошибки", "Xatolar", "Errors")
val L.devFilterHint: String get() = tr("Фильтр по тексту или тегу", "Matn yoki teg bo‘yicha filtr", "Filter by text or tag")
val L.devAuto: String get() = tr("Автообновление", "Avtoyangilash", "Auto refresh")
val L.devLogEmpty: String get() = tr("Записей нет", "Yozuvlar yo‘q", "No entries")
val L.devMore: String get() = tr("Показать ещё", "Yana ko‘rsatish", "Show more")
val L.devRefresh: String get() = tr("Обновить", "Yangilash", "Refresh")
val L.devCopyLog: String get() = tr("Скопировать показанное", "Ko‘rsatilganni nusxalash", "Copy shown entries")
val L.devShareFile: String get() = tr("Поделиться файлом журнала", "Jurnal faylini ulashish", "Share the log file")
val L.devPrivacy: String get() = tr(
    "В журнале нет названий и текстов материалов, PIN и ключей. Нажатие на запись копирует её.",
    "Jurnalda materiallar nomlari va matnlari, PIN va kalitlar yo‘q. Yozuvni bosish uni nusxalaydi.",
    "The log holds no titles or texts of materials, no PINs or keys. Tapping an entry copies it.",
)
val L.devMb: String get() = tr("МБ", "MB", "MB")
val L.devGb: String get() = tr("ГБ", "GB", "GB")
val L.devSettingsTitle: String get() = tr("Настройки устройства", "Qurilma sozlamalari", "Device settings")
val L.devSettingsSub: String get() = tr("Название, режим зала после запуска, громкость по умолчанию", "Nomi, ishga tushgandan keyingi zal rejimi, standart ovoz", "Name, hall mode after start, default volume")
val L.devSetName: String get() = tr("Название", "Nomi", "Name")
fun L.devSetNameNote(announced: String): String = tr(
    "Название в окне «Устройство (Dev)». Сетевое имя в списке устройств — «$announced» — меняется после перезапуска программы на устройстве. Пусто — как есть.",
    "“Qurilma (Dev)” oynasidagi nom. Qurilmalar ro‘yxatidagi tarmoq nomi — “$announced” — qurilmada dastur qayta ishga tushganda o‘zgaradi. Bo‘sh — o‘zgarishsiz.",
    "The name in the “Device (Dev)” window. The network name in the device list — “$announced” — changes after the program restarts on the device. Empty — as is.",
)
val L.devSetStart: String get() = tr("В зале после запуска", "Ishga tushgandan keyin zalda", "In the hall after start")
val L.devSetStartNormal: String get() = tr("Как есть", "O‘zgarishsiz", "As is")
val L.devSetStartBlack: String get() = tr("Чёрный", "Qora", "Black")
val L.devSetStartLogo: String get() = tr("Логотип", "Logotip", "Logo")
val L.devSetVolume: String get() = tr("Громкость видео по умолчанию, %", "Standart video ovozi, %", "Default video volume, %")
val L.devSetOther: String get() = tr("Меняется в своих окнах", "O‘z oynalarida o‘zgaradi", "Changed in their own windows")
val L.devSetArea: String get() = tr("Область показа", "Ko‘rsatish hududi", "Display area")
val L.devSetAreaFull: String get() = tr("Весь экран", "Butun ekran", "Full screen")
val L.devSetAreaCustom: String get() = tr("Задана", "Belgilangan", "Set")
val L.devSetReset: String get() = tr("Вернуть умолчания", "Standartga qaytarish", "Restore defaults")
// i18n:on

