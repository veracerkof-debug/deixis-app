package app.deixis.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.deixis.core.Ecosystem

/** Строки блока «Глубокая синхронизация»: свои, чтобы не трогать общий словарь [L]; те же три языка. */
private object LSync {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) {
        Lang.RU -> ru
        Lang.UZ -> uz
        Lang.EN -> en
    }

    val title get() = t("Глубокая синхронизация", "Chuqur sinxronlash", "Deep sync")
    val sub get() = t(
        "Устройства с одним ключом сами обмениваются данными в сети. Файлы до 100 МБ — сами, тяжелее — по согласию.",
        "Bir xil kalitli qurilmalar tarmoqda ma'lumot almashadi. 100 MB gacha fayllar o'zi, og'irlari — rozilik bilan.",
        "Devices with the same key exchange data on the network. Files up to 100 MB go on their own, heavier ones need consent.",
    )
    val needKey get() = t(
        "Нужен ключ «Моих устройств»: задать его в настройках доступа.",
        "«Mening qurilmalarim» kaliti kerak: kirish sozlamalarida belgilanadi.",
        "A My Devices key is needed: set it in access settings.",
    )
}

/**
 * Блок настроек «Глубокая синхронизация». Тумблер виден только когда задан ключ экосистемы ([Ecosystem.valid]);
 * включённый тумблер — действие оператора: только после него в сети поднимается сервер синхронизации
 * ([app.deixis.core.sync.SyncHost]) и идёт поиск своих устройств. Выключен — сети нет.
 * Пока нигде не подключён: вызывается из настроек, когда их перерабатывают.
 */
@Composable
fun SyncSettingsBlock(c: Controller) {
    val s by c.settings.collectAsState()
    GHead(LSync.title)
    if (!Ecosystem.valid(s.ecosystemKey)) {
        Note(LSync.needKey)
        return
    }
    Group {
        SwitchRow(LSync.title, s.deepSync, LSync.sub) { on -> c.setSettings { it.copy(deepSync = on) } }
    }
}
