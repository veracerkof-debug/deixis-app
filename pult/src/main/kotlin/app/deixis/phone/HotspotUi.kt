package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** Строка «Моя точка доступа» на экране «Устройства»: открывает окно со всеми тремя способами. */
@Composable
fun HotspotCell(hs: HotspotControl, ui: Ui) {
    Cell(L.hotspot, L.hotspotSub, kind = "devs", onClick = { ui.sheet(L.hotspot) { HotspotPanel(hs) } })
}

/** Запись QR для подключения к Wi-Fi: имя и пароль со спецсимволами экранируются. */
internal fun wifiPayload(ssid: String, pass: String): String {
    fun esc(x: String) = x.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")
    return if (pass.isBlank()) "WIFI:T:nopass;S:${esc(ssid)};;" else "WIFI:T:WPA;S:${esc(ssid)};P:${esc(pass)};;"
}

/**
 * Точка доступа: три способа на выбор оператора. «Системная» — настройки телефона (с интернетом), имя и пароль вводятся
 * один раз ради QR. «Авто» — сеть без интернета, которую включает и выключает Deixis; имя и пароль даёт Android.
 * «Своя» — сеть без интернета с именем и паролем оператора (Wi-Fi Direct, имя получит приставку DIRECT-DX-).
 */
@Composable
fun HotspotPanel(hs: HotspotControl?) {
    val platform = LocalHost.current.platform
    val prefs = remember { platform.prefs("class-wifi") }
    val modes = buildList {
        add("system" to L.hotspotSystem)
        if (hs?.auto != null) add("auto" to L.hotspotAuto)
        if (hs?.custom != null) add("custom" to L.hotspotCustom)
    }
    var mode by remember { mutableStateOf(prefs.getString("mode", "system")?.takeIf { m -> modes.any { it.first == m } } ?: "system") }
    GHead(CL.wifi)
    if (modes.size > 1) Seg(modes.map { it.second }, modes.indexOfFirst { it.first == mode }.coerceAtLeast(0), Modifier.fillMaxWidth()) { mode = modes[it].first; prefs.edit { putString("mode", mode) } }
    when (mode) {
        "auto" -> hs?.auto?.let { LocalMode(it, null) }
        "custom" -> hs?.custom?.let { LocalMode(it, prefs) }
        else -> SystemMode(hs, prefs)
    }
}

@Composable
private fun SystemMode(hs: HotspotControl?, prefs: Prefs) {
    var ssid by remember { mutableStateOf(prefs.getString("ssid", "") ?: "") }
    var pass by remember { mutableStateOf(prefs.getString("pass", "") ?: "") }
    hs?.let { Group(Modifier.padding(top = T.gapS)) { Cell(L.hotspotSystemOpen, L.hotspotSub, kind = "devs", onClick = { it.openSettings() }) } }
    Field(ssid, CL.wifiName) { ssid = it; prefs.edit { putString("ssid", it) } }
    Field(pass, CL.wifiPass) { pass = it; prefs.edit { putString("pass", it) } }
    if (ssid.isNotBlank()) {
        Row(Modifier.fillMaxWidth().padding(top = T.gapS), horizontalArrangement = Arrangement.Center) { Qr(wifiPayload(ssid, pass)) }
        Note(CL.wifiNote)
    }
}

/** Своя сеть: включить / выключить, имя и пароль (у «Своей» вводятся, у «Авто» приходят от системы), QR подключения. */
@Composable
private fun LocalMode(net: LocalHotspot, prefs: Prefs?) {
    val st by net.state.collectAsState()
    var name by remember { mutableStateOf(prefs?.getString("cname", "") ?: "") }
    var pass by remember { mutableStateOf(prefs?.getString("cpass", "") ?: "") }
    if (prefs != null) {
        Field(name, CL.wifiName) { name = it; prefs.edit { putString("cname", it) } }
        Field(pass, L.hotspotPassMin) { pass = it; prefs.edit { putString("cpass", it) } }
    }
    when (val s = st) {
        is LocalState.On -> {
            Group(Modifier.padding(top = T.gapS)) {
                Cell(CL.wifiName, s.ssid, kind = null, chevron = null)
                Sep(T.gutter)
                Cell(CL.wifiPass.substringBefore(" ("), s.pass.ifEmpty { "—" }, kind = null, chevron = null)
            }
            Row(Modifier.fillMaxWidth().padding(top = T.gapS), horizontalArrangement = Arrangement.Center) { Qr(wifiPayload(s.ssid, s.pass)) }
            Note(L.hotspotLocalNote)
            Btn(L.hotspotOff, Modifier.padding(top = T.gapS), kind = BtnKind.RED) { net.stop() }
        }
        LocalState.Starting -> Note(L.hotspotStarting)
        else -> {
            if (s is LocalState.Failed) Note(L.hotspotFailed(s.reason))
            Btn(L.hotspotOn, Modifier.padding(top = T.gapS), kind = BtnKind.TINT) { net.start(name, pass) }
            Note(L.hotspotLocalNote)
        }
    }
}
