package app.deixis.phone

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Компьютер: горизонтальные ряды (полка тем и прочие) листаются колесом и перетаскиванием мышью, а окна
 * «Сейчас» и «Предпросмотр» делят высоту колонки, не вылезая из неё. Рендер — тем же общим кодом, что в окне пульта.
 */
class DeskScrollTest {
    private val primary = PointerButtons(isPrimaryPressed = true)

    @Test fun wheelMovesRowOnlyWhereItCanGo() {
        // Обычное колесо (вертикальное) — вбок, боковое — как есть.
        assertEquals(T.wheelStep, wheelDelta(0f, 1f))
        assertEquals(-T.wheelStep, wheelDelta(0f, -1f))
        assertEquals(T.wheelStep, wheelDelta(1f, 5f))
        // В начале ряда колесо «назад» уходит странице, в конце — «вперёд»; иначе ряд забирает его себе.
        assertFalse(wheelFits(-60f, canBack = false, canForward = true))
        assertTrue(wheelFits(60f, canBack = false, canForward = true))
        assertFalse(wheelFits(60f, canBack = true, canForward = false))
        assertTrue(wheelFits(-60f, canBack = true, canForward = false))
    }

    @Test fun wheelAndMouseDragScrollAScrollStateRow() {
        lateinit var state: ScrollState
        val scene = ImageComposeScene(width = 400, height = 200, density = Density(1f)) {
            state = rememberScrollState()
            Row(Modifier.fillMaxWidth().height(100.dp).hScroll(state)) {
                repeat(20) { Box(Modifier.width(100.dp).height(100.dp).background(Color.Gray)) }
            }
        }
        scene.render(0)
        val at = Offset(200f, 50f)
        scene.sendPointerEvent(PointerEventType.Move, at)
        scene.sendPointerEvent(PointerEventType.Scroll, at, scrollDelta = Offset(0f, 2f))
        scene.render(16_000_000)
        assertEquals((2 * T.wheelStep).toInt(), state.value, "колесо должно листать ряд вбок")

        val before = state.value
        scene.sendPointerEvent(PointerEventType.Press, Offset(300f, 50f), type = PointerType.Mouse, buttons = primary)
        for (x in listOf(280f, 250f, 200f, 150f)) scene.sendPointerEvent(PointerEventType.Move, Offset(x, 50f), type = PointerType.Mouse, buttons = primary)
        scene.sendPointerEvent(PointerEventType.Release, Offset(150f, 50f), type = PointerType.Mouse)
        scene.render(32_000_000)
        assertTrue(state.value > before + 100, "перетаскивание влево должно листать ряд вперёд: $before -> ${state.value}")
        scene.close()
    }

    @Test fun wheelScrollsALazyRowToo() {
        lateinit var state: LazyListState
        val scene = ImageComposeScene(width = 400, height = 200, density = Density(1f)) {
            state = rememberLazyListState()
            LazyRow(Modifier.fillMaxWidth().height(100.dp).mouseScrollX(state), state) {
                items((0 until 30).toList()) { Box(Modifier.width(100.dp).height(100.dp).background(Color.Gray)) }
            }
        }
        scene.render(0)
        val at = Offset(200f, 50f)
        scene.sendPointerEvent(PointerEventType.Move, at)
        repeat(4) { scene.sendPointerEvent(PointerEventType.Scroll, at, scrollDelta = Offset(0f, 1f)) }
        scene.render(16_000_000)
        assertTrue(state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0, "колесо должно листать ленту")
        scene.close()
    }

    @Test fun monitorsFitTheirColumn() {
        val col = 370.dp
        // Места много: окна в обычных пропорциях, ничего не ужимается.
        assertEquals(1f, monitorSlotMin(col, 900.dp))
        // Места мало: окно становится шире квадрата, и два окна с подписями укладываются в высоту.
        val avail = 500.dp
        val slot = monitorSlotMin(col, avail)
        assertTrue(slot > 1f)
        val used = (col / slot) * 2 + MONITOR_CHROME * 2
        assertTrue(used <= avail + 0.5.dp, "окна не помещаются: $used из $avail")
        // Совсем мало места: слот не падает ниже квадрата и не делится на ноль.
        assertEquals(1f, monitorSlotMin(col, 100.dp))
    }
}
