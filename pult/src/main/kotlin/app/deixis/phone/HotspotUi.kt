package app.deixis.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/** Строка «Своя точка доступа» на экране «Устройства»: включается кнопкой; с QR для входа в сеть и именем с паролем. */
@Composable
fun HotspotCell(hs: HotspotControl, ui: Ui) {
    val info by hs.info.collectAsState()
    val err by hs.error.collectAsState()
    Cell(L.hotspot, if (info != null) L.hotspotOn else L.hotspotSub, kind = "devs", chevron = null) {
        Pill(if (info != null) L.hotspotOff else L.hotspotStart, tint = info == null) {
            if (info != null) hs.set(false) else { hs.set(true) }
        }
    }
    info?.let { i ->
        Note(L.hotspotCreds(i.ssid, i.password))
        Qr(i.wifiQr)
    }
    if (err != null && info == null) Note(L.hotspotFail)
}
