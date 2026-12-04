package app.deixis.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import app.deixis.core.StorageInfo
import kotlinx.coroutines.launch

/** Лимиты памяти экрана, ГБ (0 — по умолчанию). */
private val LIMITS_GB = listOf(1, 2, 5, 10, 20, 50)

/**
 * «Память экрана»: сколько занято файлами Deixis, лимит, свободно на устройстве, список файлов с кнопкой «Убрать»
 * и «Очистить». Управляет главное устройство; экран отвечает только сопряжённым пультам. Работает и для Smart TV.
 */
@Composable
fun ScreenStorage(c: Controller, t: Target) {
    var info by remember { mutableStateOf<StorageInfo?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(t.id) { info = c.screenStorage(t) { it.storage() }; loaded = true }
    fun run(op: suspend (app.deixis.core.SenderClient) -> StorageInfo?) { scope.launch { c.screenStorage(t, op)?.let { info = it } } }
    GHead(L.storageTitle)
    val i = info
    if (i == null) { Note(if (loaded) L.storageNone else L.linkToScreen); return }
    val p = P.current
    Group {
        Cell(L.storageUsed(mb(i.used), mb(i.limit)), L.storageFree(mb(i.free)), chevron = null)
        Box(Modifier.fillMaxWidth().padding(horizontal = T.gutter, vertical = T.gapS).height(T.progressLine).clip(RoundedCornerShape(T.rPill)).background(p.fill)) {
            Box(Modifier.fillMaxWidth((i.used.toFloat() / i.limit.coerceAtLeast(1)).coerceIn(0f, 1f)).height(T.progressLine).clip(RoundedCornerShape(T.rPill)).background(p.tint))
        }
    }
    GHead(L.storageLimit)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(T.gapXs)) {
        for (g in LIMITS_GB) Pill("$g ${L.gb}", tint = i.limit == g * 1_073_741_824L) { run { it.setStorageLimit(g * 1_073_741_824L) } }
    }
    Btn(L.storageClear, Modifier.padding(top = T.gap).fillMaxWidth(), icon = "close", enabled = i.files.any { !it.onScreen }) { run { it.clearStorage() } }
    if (i.files.isNotEmpty()) {
        GHead(L.storageFiles(i.files.size))
        Group {
            i.files.forEachIndexed { n, f ->
                if (n > 0) Sep(T.gutter)
                Cell(c.titleOfHash(f.sha) ?: L.storageFile(f.sha.take(8)), mb(f.size) + if (f.onScreen) " · ${L.storageOnScreen}" else "", chevron = null) {
                    if (!f.onScreen) Pill(L.storageRemove) { run { it.deleteStored(f.sha) } }
                }
            }
        }
    }
}
