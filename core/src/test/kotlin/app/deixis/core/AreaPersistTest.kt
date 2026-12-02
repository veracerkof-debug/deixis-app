package app.deixis.core

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Область показа хранится на экране: перезапуск её не стирает, любой пульт видит одно и то же. */
class AreaPersistTest {
    private fun core(dir: File) = ReceiverCore(ReceiverInfo("pc", "Экран", "test", "0"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()))

    @Test
    fun areaSurvivesARestartAndResetClearsIt() {
        val dir = createTempDirectory("area").toFile()
        val a = ProjectionArea(listOf(0.1f, 0.1f, 0.9f, 0.05f, 0.95f, 0.9f, 0.05f, 0.95f), grid = true)
        val first = core(dir)
        assertNull(first.apply(SetArea(a)))
        assertEquals(a.corners, first.state.value.area?.corners)

        val second = core(dir)                                           // экран перезапустили
        assertEquals(a.corners, second.state.value.area?.corners)
        assertEquals(false, second.state.value.area?.grid, "сетка настройки не переживает перезапуск")

        assertNull(second.apply(SetArea(null)))                          // сброс с любого пульта
        assertNull(core(dir).state.value.area)
    }
}
