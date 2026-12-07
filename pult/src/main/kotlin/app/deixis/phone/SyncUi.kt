package app.deixis.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.deixis.core.Ecosystem
import app.deixis.core.sync.WaitReason
import app.deixis.core.sync.WaitingItem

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
