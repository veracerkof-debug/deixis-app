package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.deixis.core.PowerAction
import app.deixis.core.PowerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Действия блока, в порядке показа. «Перезапустить» — тоже «опасное» и тоже с подтверждением. */
private val POWER_ORDER = listOf(PowerAction.SCREEN_OFF, PowerAction.LOCK, PowerAction.SLEEP, PowerAction.SHUTDOWN, PowerAction.RESTART)

/**
 * Блок «Питание» в листе экрана — только Deixis Dev ([Edition.DEV]); в остальных версиях не рисуется вовсе.
 * Кнопки — по списку, который сам экран назвал поддерживаемым (GET /api/power). «Разбудить» — пока известен MAC экрана
 * (запоминается при подключении), даже если экран сейчас выключен и списка нет.
 */
@Composable
fun ScreenPower(c: Controller, t: Target) {
    if (c.platform.edition != Edition.DEV) return
    val scope = rememberCoroutineScope()
    var state by remember(t.id) { mutableStateOf<PowerState?>(null) }
    var confirm by remember(t.id) { mutableStateOf<PowerAction?>(null) }
    var result by remember(t.id) { mutableStateOf<String?>(null) }
    var mac by remember(t.id) { mutableStateOf(c.screenMac(t)) }
    LaunchedEffect(t.id) {
        while (true) {
            state = c.screenPower(t)
            mac = c.screenMac(t)
            delay(POWER_POLL_MS)
        }
    }
    val actions = POWER_ORDER.filter { a -> state?.actions?.contains(a.id) == true }
    if (actions.isEmpty() && mac.isBlank()) return
    GHead(LPower.title)
    val pending = confirm
    if (pending != null) {
        Note(if (pending == PowerAction.RESTART) LPower.confirmRestart else LPower.confirmShutdown)
        Row(Modifier.fillMaxWidth().padding(top = T.gapS), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
            Btn(LPower.cancel, Modifier.weight(1f)) { confirm = null }
            Btn(LPower.label(pending), Modifier.weight(1f), kind = BtnKind.DANGER) {
                confirm = null
                scope.launch { result = if (c.screenPowerDo(t, pending, confirm = true)) LPower.sent else LPower.failed }
            }
        }
    } else {
        actions.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(top = T.gapS), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                row.forEach { a ->
                    Btn(LPower.label(a), Modifier.weight(1f), kind = if (a.dangerous) BtnKind.RED else BtnKind.PLAIN) {
                        if (a.dangerous) confirm = a
                        else scope.launch { result = if (c.screenPowerDo(t, a)) LPower.sent else LPower.failed }
                    }
                }
                if (row.size == 1) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            }
        }
        if (mac.isNotBlank()) {
            Btn(LPower.wake, Modifier.fillMaxWidth().padding(top = T.gapS), kind = BtnKind.TINT) {
                scope.launch { result = if (c.wakeScreen(t)) LPower.wakeSent else LPower.failed }
            }
        }
    }
    result?.let { Note(it) }
    Note(LPower.note)
    if (t.platform.startsWith("android")) Note(LPower.androidNote)
}

private const val POWER_POLL_MS = 5_000L
