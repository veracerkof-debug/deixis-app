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

/** Строки блока «Питание»: свои, чтобы не трогать общий словарь [L]; те же три языка, без «ты» и «вы». */
private object LPower {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) {
        Lang.RU -> ru
        Lang.UZ -> uz
        Lang.EN -> en
    }

    // i18n:off
    val title get() = t("Питание", "Quvvat", "Power")
    val screenOff get() = t("Погасить", "O‘chirib qo‘yish", "Screen off")
    val lock get() = t("Заблокировать", "Qulflash", "Lock")
    val sleep get() = t("Сон", "Uyqu", "Sleep")
    val shutdown get() = t("Выключить", "O‘chirish", "Shut down")
    val restart get() = t("Перезапустить", "Qayta ishga tushirish", "Restart")
    val wake get() = t("Разбудить", "Uyg‘otish", "Wake")
    val cancel get() = t("Отмена", "Bekor qilish", "Cancel")
    val confirmShutdown get() = t("Выключить устройство? Включить его можно будет только по сети или вручную.", "Qurilma o‘chirilsinmi? Uni faqat tarmoq orqali yoki qo‘lda yoqish mumkin.", "Shut the device down? It can be turned on again only over the network or by hand.")
    val confirmRestart get() = t("Перезапустить устройство? Показ прервётся.", "Qurilma qayta ishga tushirilsinmi? Namoyish to‘xtaydi.", "Restart the device? The show will stop.")
    val sent get() = t("Команда отправлена.", "Buyruq yuborildi.", "Command sent.")
    val failed get() = t("Устройство не приняло команду.", "Qurilma buyruqni qabul qilmadi.", "The device did not accept the command.")
    val wakeSent get() = t("Сигнал пробуждения отправлен.", "Uyg‘otish signali yuborildi.", "Wake signal sent.")
    val note get() = t(
        "Питание устройства по сети. Разбудить можно, если устройство подключено по кабелю и в нём включено «Пробуждение по сети».",
        "Qurilma quvvatini tarmoq orqali boshqarish. Uyg‘otish uchun qurilma kabel bilan ulangan va «Tarmoq orqali uyg‘otish» yoqilgan bo‘lishi kerak.",
        "Remote device power. Waking works if the device is on a cable and Wake-on-LAN is enabled in it.",
    )
    val androidNote get() = t(
        "На Android без прав администратора устройства возможен только сон: подсветка гаснет, дальше устройство засыпает само.",
    // i18n:on
        "Android’da qurilma administratori huquqlarisiz faqat uyqu mumkin: yoritish o‘chadi, so‘ng qurilma o‘zi uxlaydi.",
        "On Android without device-admin rights only sleep is possible: the backlight goes off and the device then sleeps by itself.",
    )

    fun label(a: PowerAction) = when (a) {
        PowerAction.SCREEN_OFF -> screenOff
        PowerAction.LOCK -> lock
        PowerAction.SLEEP -> sleep
        PowerAction.SHUTDOWN -> shutdown
        PowerAction.RESTART -> restart
        PowerAction.WAKE -> wake
    }
}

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
