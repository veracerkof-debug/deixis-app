package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import app.deixis.core.TextStyle as SlideStyle

/** Вид слайдов: списком, крупные или мелкие плитки (настройка `slideView`; «auto» — как раньше). */
object SlideViews {
    const val AUTO = "auto"
    const val LIST = "list"
    const val BIG = "big"
    const val SMALL = "small"
    private val ORDER = listOf(LIST, BIG, SMALL)
    fun index(view: String): Int = ORDER.indexOf(view)
    fun of(index: Int): String = ORDER.getOrElse(index) { AUTO }
}

/** Переключатель вида слайдов: «Список / Крупно / Мелко». Пока вид не выбран, ни один не отмечен. */
@Composable
fun SlideViewSeg(c: Controller, view: String, modifier: Modifier = Modifier) {
    Seg(listOf(L.viewList, L.viewBig, L.viewSmall), SlideViews.index(view), modifier) { i -> c.setSettings { it.copy(slideView = SlideViews.of(i)) } }
}

/** Слайд строкой в виде «список»: уменьшенный экран слева, номер и подпись справа (для текста — сам текст). */
@Composable
fun SlideListRow(slide: Slide, item: LibItem, style: SlideStyle, num: Int, frame: Frame, modifier: Modifier) {
    val p = P.current
    val (label, text) = when (slide) {
        is Slide.Text -> slide.label to slide.text
        is Slide.Scripture -> slide.content.ref to slide.content.blocks.joinToString("\n") { it.text }
        else -> null to ""
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(T.gap), verticalAlignment = Alignment.CenterVertically) {
        SlideView(slide, item, style, Modifier.width(T.listThumb), num = num, frame = frame)
        Column(Modifier.padding(vertical = T.gapXs)) {
            Txt(label?.takeIf { it.isNotBlank() } ?: L.slideN(num), T.fSub, p.ink, FontWeight.SemiBold, lines = 1)
            if (text.isNotBlank()) Txt(text, T.fSub, p.l2, lines = 2)
        }
    }
}
