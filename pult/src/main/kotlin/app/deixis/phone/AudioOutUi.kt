package app.deixis.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch

/** Звуковой выход экрана (колонки проектора, Bluetooth, USB) для звука трансляции; блок скрыт, если экран выбор не умеет. */
@Composable
fun ScreenAudioOut(c: Controller, t: Target) {
    var st by remember { mutableStateOf<app.deixis.core.AudioOutState?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(t.id) { st = c.screenAudioOut(t) }
    val s = st ?: return
    GHead(L.audioOutHead)
    Group {
        Cell(L.byDefault, L.audioOutDefaultSubScreen, if (s.selected == null) "check" else null, chevron = null, onClick = { scope.launch { c.screenAudioOut(t, "")?.let { st = it } } })
        s.devices.forEach { d -> Sep(); Cell(d, null, if (s.selected == d) "check" else null, chevron = null, onClick = { scope.launch { c.screenAudioOut(t, d)?.let { st = it } } }) }
    }
    Note(L.audioOutNoteScreen)
}
