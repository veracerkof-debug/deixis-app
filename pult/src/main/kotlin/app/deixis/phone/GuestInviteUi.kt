package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import app.deixis.core.AdminCodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MS_IN_MINUTE = 60_000L

/**
 * «Пригласить докладчика»: срок 1/4/24 ч, QR ссылки гостя, «Отозвать». Рисуется только в листе пульта, в зал не уходит
 * (как QR учителя). Гость показывает и шлёт файлы, но не управляет экраном.
 */
@Composable
internal fun GuestInvite(c: Controller, ui: Ui) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<AdminCodeInfo?>(null) }
    var pick by remember { mutableStateOf(T.inviteHoursDefault) }
    var left by remember { mutableStateOf(0) }
    var expired by remember { mutableStateOf(false) }
    fun issue() {
        scope.launch {
            val got = c.guestInvite(T.inviteHours[pick])
            if (got == null) { ui.toast(GL.fail); return@launch }
            info = got; expired = false
        }
    }
    LaunchedEffect(info) {
        val i = info ?: return@LaunchedEffect
        while (true) {
            val ms = i.expiresAt - System.currentTimeMillis()
            if (ms <= 0) { info = null; expired = true; break }
            left = ((ms + MS_IN_MINUTE - 1) / MS_IN_MINUTE).toInt()
            delay(T.refreshMs)
        }
    }
    GHead(GL.head)
    Note(GL.note)
    val i = info
    if (i == null) {
        if (expired) Note(GL.expired)
        Seg(T.inviteHours.map { GL.hours(it) }, pick) { pick = it }
        Btn(GL.show, Modifier.fillMaxWidth().padding(top = T.gapS), icon = "send", kind = BtnKind.TINT) { issue() }
        return
    }
    Group {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(T.gutter)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(T.gapS)) {
                Qr(i.uri, T.qr)
                Txt(GL.left(left), T.fSub, P.current.l2)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(T.gapXs)) {
        Pill(GL.revoke, tint = true) {
            scope.launch {
                if (c.revokeGuestInvites()) { info = null; ui.toast(GL.revoked) } else ui.toast(GL.revokeFail)
            }
        }
        Pill(GL.hide) { info = null }
    }
}
