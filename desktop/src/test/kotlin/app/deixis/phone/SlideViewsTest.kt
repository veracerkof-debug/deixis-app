package app.deixis.phone

import kotlin.test.Test
import kotlin.test.assertEquals

class SlideViewsTest {
    @Test
    fun switchMapsToViewsAndBack() {
        for (v in listOf(SlideViews.LIST, SlideViews.BIG, SlideViews.SMALL)) assertEquals(v, SlideViews.of(SlideViews.index(v)))
        assertEquals(-1, SlideViews.index(SlideViews.AUTO), "пока вид не выбран, ни один сегмент не отмечен")
        assertEquals(SlideViews.AUTO, SlideViews.of(7))
    }
}
