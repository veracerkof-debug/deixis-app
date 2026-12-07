package app.deixis.phone

import androidx.compose.runtime.Composable

/** Строка «Моя точка доступа» на экране «Устройства»: открывает системные настройки, где оператор включает свою точку (своё имя и пароль). */
@Composable
fun HotspotCell(hs: HotspotControl, ui: Ui) {
    Cell(L.hotspot, L.hotspotSub, kind = "devs", onClick = { hs.openSettings() })
}
