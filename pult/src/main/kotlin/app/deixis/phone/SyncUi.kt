package app.deixis.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.deixis.core.Ecosystem
import app.deixis.core.sync.WaitReason
import app.deixis.core.sync.WaitingItem

/** Строки блока «Глубокая синхронизация»: свои, чтобы не трогать общий словарь [L]; те же три языка. */
private object LSync {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) {
        Lang.RU -> ru
        Lang.UZ -> uz
        Lang.EN -> en
    }

    // i18n:off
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
    val now get() = t("Синхронизация идёт…", "Sinxronlash ketmoqda…", "Syncing…")
    val idle get() = t("Ждёт своих устройств в сети", "Tarmoqdagi o'z qurilmalarini kutmoqda", "Waiting for your devices on the network")
    fun last(time: String, got: Int, sent: Int, failed: Int) = t(
        "Последний обмен в $time: получено $got, отправлено $sent" + if (failed > 0) ", не вышло $failed" else "",
        "So'nggi almashuv $time da: olindi $got, yuborildi $sent" + if (failed > 0) ", bo'lmadi $failed" else "",
        "Last exchange at $time: received $got, sent $sent" + if (failed > 0) ", failed $failed" else "",
    )
    val waiting get() = t("Ждут согласия или места", "Rozilik yoki joy kutmoqda", "Waiting for consent or space")
    val run get() = t("Синхронизировать", "Sinxronlash", "Sync")
    val big get() = t("тяжелее 100 МБ — нужно согласие", "100 MB dan og'ir — rozilik kerak", "over 100 MB — needs consent")
    val noSpace get() = t("на втором устройстве не хватает места", "ikkinchi qurilmada joy yetmaydi", "not enough space on the other device")
    val toThem get() = t("отдать", "yuborish", "send")
    val fromThem get() = t("взять", "olish", "receive")
    // i18n:on
}

/**
 * Блок настроек «Глубокая синхронизация». Тумблер виден только когда задан ключ экосистемы ([Ecosystem.valid]);
 * включённый тумблер — действие оператора: только после него в сети поднимается сервер синхронизации
 * ([app.deixis.core.sync.SyncHost]) и идёт поиск своих устройств. Выключен — сети нет.
 * Стоит на странице настроек «Данные и память».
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
    if (!s.deepSync) return
    val st by c.syncState.collectAsState()
    val waiting by c.syncWaiting.collectAsState()
    @Suppress("UNUSED_VARIABLE") val data by c.data.collectAsState()
    Note(
        when {
            st.running -> LSync.now
            st.lastAt == 0L -> LSync.idle
            else -> LSync.last(java.time.LocalTime.ofInstant(java.time.Instant.ofEpochMilli(st.lastAt), java.time.ZoneId.systemDefault()).withSecond(0).withNano(0).toString(), st.pulled, st.pushed, st.failed)
        },
    )
    if (waiting.isNotEmpty()) {
        GHead(LSync.waiting)
        Group {
            waiting.forEachIndexed { i, w ->
                if (i > 0) Sep(T.gutter)
                Cell(waitTitle(c, w), mb(w.entry.size) + " · " + (if (w.direction == app.deixis.core.sync.SyncDirection.PUSH) LSync.toThem else LSync.fromThem) + " · " + (if (w.reason == WaitReason.TOO_BIG) LSync.big else LSync.noSpace), chevron = null)
            }
        }
    }
    Btn(LSync.run, kind = BtnKind.TINT, enabled = !st.running) { c.syncNow() }
}

/** Что за запись ждёт: название элемента для файла и песни, имя модуля Библии, иначе сам id. */
private fun waitTitle(c: Controller, w: WaitingItem): String {
    val id = w.entry.id
    val key = id.substringAfter(':', id)
    return when (id.substringBefore(':')) {
        "file", "item" -> c.data.value.items.firstOrNull { it.id == key }?.title ?: key
        "setlist" -> c.data.value.setlists.firstOrNull { it.id == key }?.title ?: key
        else -> key
    }
}
