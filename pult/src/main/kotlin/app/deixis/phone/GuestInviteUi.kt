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

/** Строки приглашения докладчика: русский, узбекский латиницей, английский; без «ты» и «вы». */
private object GL {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) { Lang.RU -> ru; Lang.UZ -> uz; Lang.EN -> en }

    // i18n:off
    val head get() = t("Приглашённый докладчик", "Taklif etilgan ma’ruzachi", "Guest speaker")
    val note get() = t(
        "QR для докладчика: он показывает и присылает файлы, но не управляет залом и настройками. Одноразовый, в зал не выводится; показывать только на этом пульте.",
        "Ma’ruzachi uchun QR: u fayllarni ko‘rsatadi va yuboradi, lekin zal va sozlamalarni boshqarmaydi. Bir martalik, zalga chiqarilmaydi; faqat shu pultda ko‘rsatiladi.",
        "QR for a speaker: shows and sends files but does not control the hall or settings. Single-use, never sent to the hall; show it only on this remote.",
    )
    val show get() = t("Пригласить докладчика", "Ma’ruzachini taklif qilish", "Invite a speaker")
    val revoke get() = t("Отозвать", "Bekor qilish", "Revoke")
    val hide get() = t("Скрыть", "Yashirish", "Hide")
    val revoked get() = t("Приглашения отозваны", "Takliflar bekor qilindi", "Invitations revoked")
    val revokeFail get() = t("Не удалось отозвать приглашения", "Takliflarni bekor qilib bo‘lmadi", "Could not revoke the invitations")
    val fail get() = t("Экран не выдал приглашение: нужны права администратора и свежая версия экрана", "Ekran taklif bermadi: administrator huquqi va ekranning yangi versiyasi kerak", "The screen did not issue an invitation: administrator rights and a recent screen version are needed")
    val expired get() = t("Срок приглашения вышел. Создать новое.", "Taklif muddati tugadi. Yangisini yarating.", "The invitation has expired. Create a new one.")
    fun hours(n: Int) = t("$n ч", "$n soat", "$n h")
    fun left(minutes: Int) = t("Ещё около $minutes мин; после входа приглашение гаснет", "Yana taxminan $minutes daq; kirgandan keyin taklif o‘chadi", "About $minutes min left; the invitation stops working after one sign-in")
    // i18n:on
}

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
