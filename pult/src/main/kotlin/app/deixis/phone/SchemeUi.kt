package app.deixis.phone

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import app.deixis.core.book.BDrill
import app.deixis.core.book.BScheme
import app.deixis.core.book.DrillState
import app.deixis.core.book.SchemeState
import app.deixis.core.book.SchemeView
import kotlinx.coroutines.launch

/**
 * Кнопки схемы-таблицы — только на телефоне учителя, за слайдом: выбор варианта, слои подсветки, открытие строк.
 * В зал уходит только таблица в новом виде; ни кнопок, ни подсказок там нет.
 */
@Composable
fun SchemeControls(c: Controller, b: BScheme, key: String) {
    val live by c.book.live.collectAsState()
    val scope = rememberCoroutineScope()
    val p = P.current
    val st = live.scheme(b.id)
    if (b.variants.isEmpty()) return
    val v = SchemeView.variantOf(b, st)
    val on = SchemeView.layersOn(b, st)
    val open = SchemeView.rowsOpen(b, st, v)
    fun change(f: (SchemeState) -> SchemeState) { scope.launch { c.book.updateScheme(b.id, key, f) } }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(T.gapS)) {
        if (b.title.isNotBlank()) Txt(BookText.plain(b.title), T.fSheet, p.ink, FontWeight.Bold)
        if (b.variants.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
            b.variants.forEach { x -> Pill(BookText.plain(x.label), tint = x.id == v.id) { change { it.copy(variant = x.id, rows = if (b.reveal == "all") null else SchemeView.rowsOpen(b, it, x).coerceAtMost(x.rows.size)) } } }
        }
        if (b.layers.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
            b.layers.forEach { l -> Pill(BookText.plain(l.label), tint = l.id in on) { change { cur -> val now = SchemeView.layersOn(b, cur); cur.copy(layers = if (l.id in now) now - l.id else now + l.id) } } }
        }
        if (b.reveal != "all") Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
            Pill("−") { change { it.copy(rows = (open - 1).coerceAtLeast(0)) } }
            Pill("+") { change { it.copy(rows = (open + 1).coerceAtMost(v.rows.size)) } }
            Pill(L.schemeAll) { change { it.copy(rows = v.rows.size) } }
            Txt(L.schemeRowsOf(open, v.rows.size), T.fLabel, p.l2)
        }
    }
}

/** Упражнение у доски на телефоне учителя: пример, вопрос и варианты; нажатый вариант окрашивается и в зале. */
@Composable
fun DrillControls(c: Controller, b: BDrill, key: String) {
    val live by c.book.live.collectAsState()
    val scope = rememberCoroutineScope()
    val p = P.current
    val st = live.drill(b.id)
    val item = b.items.getOrNull(st.item) ?: return
    val step = item.steps.getOrNull(st.step)
    val picked = st.picked[st.step]
    fun change(f: (DrillState) -> DrillState) { scope.launch { c.book.updateDrill(b.id, key, f) } }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(T.gapS)) {
        if (b.title.isNotBlank()) Txt(BookText.plain(b.title), T.fSheet, p.ink, FontWeight.Bold)
        Txt(L.drillItemOf(st.item + 1, b.items.size), T.fLabel, p.l2)
        Txt(BookText.plain(item.w), T.fBody, p.ink, FontWeight.SemiBold)
        if (step != null) {
            Txt(BookText.plain(step.q), T.fBody, p.tintText, FontWeight.Bold)
            step.options.forEach { o ->
                val kind = when { picked == null -> BtnKind.PLAIN; o == step.answer -> BtnKind.TINT; o == picked -> BtnKind.RED; else -> BtnKind.PLAIN }
                Btn(BookText.plain(o), Modifier.fillMaxWidth(), kind = kind, enabled = picked == null) { change { it.copy(picked = it.picked + (it.step to o)) } }
            }
        } else if (item.why.isNotBlank()) Txt(BookText.plain(item.why), T.fLabel, p.l2)
        val last = st.item == b.items.lastIndex && st.step >= item.steps.size - 1
        Btn(if (last && picked != null) L.drillRestart else L.drillNext, Modifier.fillMaxWidth().padding(top = T.gapXs), kind = BtnKind.TINT, enabled = picked != null || step == null) {
            change { cur ->
                when {
                    cur.step < item.steps.size - 1 -> cur.copy(step = cur.step + 1)
                    cur.item < b.items.lastIndex -> DrillState(item = cur.item + 1)
                    else -> DrillState()
                }
            }
        }
    }
}
