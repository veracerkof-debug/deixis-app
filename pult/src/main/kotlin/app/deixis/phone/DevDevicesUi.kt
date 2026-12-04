package app.deixis.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * «Устройства (Dev)»: только у Deixis Dev. Карточки по устройствам — и по тем, что подключены сейчас, и по тем, что нет:
 * последнее подключение и синхронизация, последний снимок (версия, редакция, память, диск, сеть) и журнал, сохранённый у пульта
 * (см. [DeviceLedger]). Подключённые сверху, остальные — по давности.
 */
@Composable
fun DevDevicesEntry(c: Controller) {
    if (c.platform.edition != Edition.DEV) return
    val ui = LocalUi.current
    val count = c.ledger.state.collectAsState().value.devices.size
    GHead(DD.title)
    Group { Cell(DD.title, DD.entrySub(count), kind = "tv", onClick = { ui.push(DD.title) { DevDevicesSheet(c) } }) }
}

@Composable
fun DevDevicesSheet(c: Controller) {
    val ui = LocalUi.current
    val st by c.ledger.state.collectAsState()
    if (st.devices.isEmpty()) { Note(DD.empty); return }
    val (on, off) = devicesOrdered(st).partition { it.id in st.online }
    if (on.isNotEmpty()) {
        GHead(DD.online(on.size))
        on.forEach { d -> DeviceCard(c, d, true) { ui.push(d.name.ifBlank { d.id }) { DeviceLogSheet(c, d.id) } } }
    }
    if (off.isNotEmpty()) {
        GHead(DD.offline(off.size))
        off.forEach { d -> DeviceCard(c, d, false) { ui.push(d.name.ifBlank { d.id }) { DeviceLogSheet(c, d.id) } } }
    }
    Note(DD.note(DeviceLedger.MAX_DEVICES))
}

/** Порядок на странице: подключённые сверху, затем по давности (свежие выше). */
internal fun devicesOrdered(st: LedgerState): List<LedgerDevice> =
    st.devices.sortedWith(compareByDescending<LedgerDevice> { it.id in st.online }.thenByDescending { it.lastSeen })

@Composable
private fun DeviceCard(c: Controller, d: LedgerDevice, online: Boolean, onLog: () -> Unit) {
    val p = P.current
    val info = d.info
    val sys = info?.system
    Column(Modifier.fillMaxWidth().padding(bottom = T.gap).clip(RoundedCornerShape(T.rCard)).background(p.cell)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = T.gutter, vertical = T.gap), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gap)) {
            Icon(ddIcon(d.platform), if (online) p.ink else p.l2)
            Column(Modifier.weight(1f)) {
                Txt(d.name.ifBlank { d.id }, T.fBody, p.ink, FontWeight.Medium, lines = 1)
                Txt(listOf(ddPlatform(d.platform), d.appVersion.takeIf { it.isNotBlank() }?.let { "Deixis $it" }, d.edition.takeIf { it.isNotBlank() }).filterNotNull().filter { it.isNotBlank() }.joinToString(" · "), T.fSub, p.l2, lines = 2)
            }
            Tag(if (online) DD.stOn else DD.stOff, online)
        }
        Sep(T.gutter)
        Cell(if (online) DD.connectedNow else DD.lastConnected, if (online) ddStamp(d.lastConnectedAt).let { DD.since(it) } else ddStamp(d.lastConnectedAt), chevron = null)
        Sep(T.gutter)
        Cell(DD.lastSync, if (d.lastSyncAt > 0) ddStamp(d.lastSyncAt) else DD.never, chevron = null)
        if (info != null && sys != null) {
            Sep(T.gutter)
            Cell(DD.snapshot(ddStamp(d.infoAt)), listOf(
                "${sys.os} · ${sys.arch}".trim(),
                "${DD.heap} ${ddMb(sys.heapUsed)} / ${ddMb(sys.heapMax)}",
                if (sys.ramTotal > 0) "${DD.ram} ${DD.free} ${ddMb(sys.ramFree)} / ${ddMb(sys.ramTotal)}" else null,
                if (sys.diskTotal > 0) "${DD.disk} ${DD.free} ${ddMb(sys.diskFree)} / ${ddMb(sys.diskTotal)}" else null,
                "${DD.files} ${ddMb(info.storageUsed)} / ${ddMb(info.storageLimit)}",
            ).filterNotNull().joinToString("\n"), chevron = null)
            Sep(T.gutter)
            Cell(DD.network, (sys.network.joinToString("\n").ifEmpty { d.address }).ifBlank { DD.none }, chevron = null)
        } else {
            Sep(T.gutter)
            Cell(DD.noSnapshot, d.address.ifBlank { DD.noSnapshotSub }, chevron = null)
        }
        Row(Modifier.fillMaxWidth().padding(T.gap), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
            Btn(DD.log, Modifier.weight(1f), icon = "copy", kind = BtnKind.TINT, onClick = onLog)
            if (!online) Btn(DD.forget, Modifier.weight(1f), icon = "close", kind = BtnKind.RED) { c.ledger.forget(d.id) }
        }
    }
}

/** Журнал устройства из хранилища пульта: фильтры по уровню и тексту, «Скопировать», «Поделиться файлом». */
@Composable
fun DeviceLogSheet(c: Controller, id: String) {
    val ui = LocalUi.current
    val host = LocalHost.current
    val st by c.ledger.state.collectAsState()
    val d = st.devices.firstOrNull { it.id == id }
    if (d == null) { Note(DD.empty); return }
    val online = id in st.online
    var level by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var shown by remember { mutableIntStateOf(DD_PAGE) }
    val all = remember(d.logAt, d.logSince) { LedgerLog.parse(c.ledger.log(id)) }
    val lines = LedgerLog.filter(all, "DIWE"[level], query).asReversed()

    Note(if (online) DD.logLive(ddStamp(d.logAt)) else DD.logOffline(ddStamp(d.infoAt.coerceAtLeast(d.logAt))))
    Seg(listOf(L.devLvlAll, L.devLvlInfo, L.devLvlWarn, L.devLvlError), level, Modifier.fillMaxWidth().padding(top = T.gapS)) { level = it; shown = DD_PAGE }
    Spacer(Modifier.height(T.gapS))
    Field(query, L.devFilterHint) { query = it; shown = DD_PAGE }

    if (lines.isEmpty()) Note(if (all.isEmpty()) DD.logNone else L.devLogEmpty, Modifier.padding(top = T.gap))
    else Group(Modifier.padding(top = T.gap)) {
        lines.take(shown).forEachIndexed { n, l ->
            if (n > 0) Sep(T.gutter)
            Cell(
                l.text, null,
                kind = when (l.level) { 'E' -> "close"; 'W' -> "info"; else -> null },
                chevron = null,
                onClick = { host.platform.copyText(l.text); ui.toast(L.copied) },
            )
        }
    }
    if (lines.size > shown) Btn(L.devMore, Modifier.fillMaxWidth().padding(top = T.gapS), icon = "refresh") { shown += DD_PAGE }

    Spacer(Modifier.height(T.gap))
    Btn(L.devCopyLog, Modifier.fillMaxWidth(), icon = "copy", enabled = lines.isNotEmpty()) {
        host.platform.copyText(lines.asReversed().joinToString("\n") { it.text })
        ui.toast(L.copied)
    }
    Spacer(Modifier.height(T.gapS))
    Btn(L.devShareFile, Modifier.fillMaxWidth(), icon = "send", kind = BtnKind.TINT, enabled = all.isNotEmpty()) {
        runCatching { host.platform.shareFile(DD.title, "deixis-${d.platform.ifBlank { "device" }}-${d.name.filter { it.isLetterOrDigit() }.ifEmpty { "log" }}-log.txt", c.ledger.log(id)) }
            .onFailure { ui.toast(it.message ?: L.failedShort) }
    }
    Note(L.devPrivacy)
}

private const val DD_PAGE = 200

private fun ddIcon(platform: String) = when {
    platform.startsWith("desktop") -> "laptop"
    platform == "android-screen" -> "phone"
    else -> "tv"
}

private fun ddPlatform(platform: String) = when {
    platform.startsWith("desktop") -> DD.pc
    platform == "android-screen" -> DD.phone
    platform == "android-tv" -> "TV"
    else -> platform
}

private fun ddMb(bytes: Long): String = if (bytes >= 1_073_741_824L) "%.1f ${L.devGb}".format(Locale.ROOT, bytes / 1_073_741_824.0) else "${bytes / 1_048_576} ${L.devMb}"

private val DD_TIME = SimpleDateFormat("HH:mm", Locale.ROOT)
private val DD_DATE_TIME = SimpleDateFormat("dd.MM HH:mm", Locale.ROOT)

/** «12:40» для сегодняшнего времени, «03.12 12:40» для прежнего; 0 — «ни разу». */
internal fun ddStamp(at: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (at <= 0) return DD.never
    val a = Calendar.getInstance().apply { timeInMillis = at }
    val n = Calendar.getInstance().apply { timeInMillis = nowMs }
    val same = a.get(Calendar.YEAR) == n.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == n.get(Calendar.DAY_OF_YEAR)
    return (if (same) DD_TIME else DD_DATE_TIME).format(Date(at))
}

// ——— Строки: приватный объект (ru / uz латиницей / en), общий Strings.kt не трогается ———

private fun trD(ru: String, uz: String, en: String): String = when (I18n.lang) {
    Lang.RU -> ru
    Lang.UZ -> uz
    Lang.EN -> en
}

private object DD {
    // i18n:off
    val title get() = trD("Устройства (Dev)", "Qurilmalar (Dev)", "Devices (Dev)")
    fun entrySub(n: Int) = trD("Карточки, последний снимок и журналы устройств: $n", "Kartochkalar, oxirgi holat va qurilma jurnallari: $n", "Cards, last snapshot and logs per device: $n")
    val empty get() = trD("Устройств пока нет. Они появятся после первого подключения.", "Hozircha qurilma yo‘q. Birinchi ulanishdan keyin paydo bo‘ladi.", "No devices yet. They appear after the first connection.")
    fun online(n: Int) = trD("В сети · $n", "Tarmoqda · $n", "Online · $n")
    fun offline(n: Int) = trD("Не в сети · $n", "Tarmoqda emas · $n", "Offline · $n")
    fun note(max: Int) = trD(
        "У пульта хранится до $max устройств; у каждого — последний снимок и хвост журнала. Старое вытесняется.",
        "Pultda $max tagacha qurilma saqlanadi; har birining oxirgi holati va jurnal dumi bor. Eskisi siqib chiqariladi.",
        "The remote keeps up to $max devices; each has its last snapshot and a log tail. The oldest are dropped.",
    )
    val stOn get() = trD("в сети", "tarmoqda", "online")
    val stOff get() = trD("не в сети", "tarmoqda emas", "offline")
    val connectedNow get() = trD("Подключено", "Ulangan", "Connected")
    fun since(t: String) = trD("с $t", "$t dan", "since $t")
    val lastConnected get() = trD("Последнее подключение", "Oxirgi ulanish", "Last connected")
    val lastSync get() = trD("Последняя синхронизация", "Oxirgi sinxronlash", "Last sync")
    val never get() = trD("ни разу", "hech qachon", "never")
    fun snapshot(t: String) = trD("Снимок от $t", "$t dagi holat", "Snapshot from $t")
    val heap get() = trD("Память программы", "Dastur xotirasi", "Program memory")
    val ram get() = trD("ОЗУ", "Operativ xotira", "RAM")
    val disk get() = trD("Диск", "Disk", "Disk")
    val free get() = L.devFree
    val files get() = L.devShowFiles
    val network get() = L.devNetwork
    val none get() = L.devNone
    val noSnapshot get() = trD("Снимка нет", "Holat yo‘q", "No snapshot")
    val noSnapshotSub get() = trD("Устройство не выдало характеристики: нужен ключ «моих устройств» на обоих", "Qurilma xususiyatlarni bermadi: ikkalasida “mening qurilmalarim” kaliti kerak", "The device gave no specs: both need the “my devices” key")
    val log get() = trD("Журнал", "Jurnal", "Log")
    val forget get() = trD("Убрать запись", "Yozuvni olib tashlash", "Remove entry")
    val pc get() = trD("Компьютер", "Kompyuter", "Computer")
    val phone get() = trD("Телефон", "Telefon", "Phone")
    val logNone get() = trD("Журнал этого устройства ещё не получен", "Bu qurilma jurnali hali olinmagan", "No log from this device yet")
    fun logLive(t: String) = trD("Устройство на связи. Журнал обновлён в $t, дальше раз в минуту.", "Qurilma aloqada. Jurnal $t da yangilandi, keyin har daqiqada.", "Device is online. Log updated at $t, then every minute.")
    fun logOffline(t: String) = trD("Не в сети: сохранённый журнал, снимок от $t.", "Tarmoqda emas: saqlangan jurnal, $t dagi holat.", "Offline: saved log, snapshot from $t.")
    // i18n:on
}
