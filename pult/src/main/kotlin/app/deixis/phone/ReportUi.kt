package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.deixis.diag.Log

/** Что прикладывается к отчёту из журнала. */
enum class ReportLog(val minutes: Long) { NONE(0), TEN(10), HOUR(60), ALL(Long.MAX_VALUE / 120_000) }

/**
 * Отчёт о проблеме или идея, как в Melete: описание, журнал за выбранное время, «Показать, что будет отправлено», «Отправить», «Скопировать».
 * Ничего не уходит само. В отчёте: версия, система, язык, число материалов и сетлистов — без названий и текстов; идея — без журнала.
 */
fun reportText(c: Controller, what: String, log: ReportLog, idea: Boolean): String = buildString {
    // i18n:off
    appendLine(what.trim().ifEmpty { "-" }.take(if (idea) 900 else 2000))
    appendLine()
    appendLine("— ${c.platform.appLabel}")
    val d = c.data.value
    appendLine("— ${c.platform.edition.appName} · ${d.settings.lang} · материалов ${d.items.size}, сетлистов ${d.setlists.size}")
    // i18n:on
    if (!idea && log != ReportLog.NONE) {
        val from = System.currentTimeMillis() - log.minutes * 60_000
        val lines = Log.recent().filter { it.at >= from }.takeLast(400)
        appendLine()
        appendLine("— " + L.reportLogTitle)
        lines.forEach { appendLine(it.toString()) }
    }
}.take(200_000)

@Composable
fun ReportSheet(c: Controller, ui: Ui, idea: Boolean) {
    var what by remember { mutableStateOf("") }
    var log by remember { mutableStateOf(ReportLog.TEN) }
    var preview by remember { mutableStateOf(false) }
    Note(if (idea) L.ideaIntro else L.reportIntro)
    Field(what, if (idea) L.ideaHint else L.reportHint, single = false, minHeight = T.btn * 3) { what = it.take(if (idea) 900 else 2000) }
    if (!idea) {
        GHead(L.reportLogTitle)
        Group {
            listOf(ReportLog.NONE to L.reportLogNone, ReportLog.TEN to L.reportLog10, ReportLog.HOUR to L.reportLogHour, ReportLog.ALL to L.reportLogAll).forEachIndexed { i, (k, name) ->
                if (i > 0) Sep(T.gutter)
                Cell(name, null, if (log == k) "check" else null, chevron = null, onClick = { log = k })
            }
        }
    }
    Row(Modifier.padding(top = T.gap), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
        Btn(L.reportPreview, Modifier.weight(1f)) { preview = !preview }
        Btn(L.copy, Modifier.weight(1f)) { c.platform.copyText(reportText(c, what, log, idea)); ui.toast(L.copied) }
    }
    if (preview) Note(reportText(c, what, log, idea).take(3000), Modifier.padding(top = T.gapS))
    Btn(L.reportSend, kind = BtnKind.TINT, modifier = Modifier.padding(top = T.gapS)) {
        runCatching { c.platform.shareFile(if (idea) L.ideaSubject else L.problemSubject, if (idea) "deixis-idea.txt" else "deixis-report.txt", reportText(c, what, log, idea)) }
            .onFailure { ui.toast(it.message ?: L.failedShort) }
    }
    Note(L.reportNote)
}
