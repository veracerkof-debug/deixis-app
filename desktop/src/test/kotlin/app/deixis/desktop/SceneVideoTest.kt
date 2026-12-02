package app.deixis.desktop

import app.deixis.core.SceneBackground
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SceneVideoTest {
    @Test fun rendersALoopingMp4() {
        assertTrue(SceneVideo.available, "в сборке FFmpeg нет ни H.264, ни MPEG-4")
        val f = File.createTempFile("scene", ".mp4")
        try {
            val ok = SceneVideo.render(SceneBackground("cross"), f, w = 320, h = 180, fps = 10, loopSec = 2.0, fadeSec = 1.0)
            assertTrue(ok, "ролик не получился")
            val ms = VideoProbe.durationMs(f)
            assertTrue(ms in 1500..2500, "длительность $ms мс, ждали около 2000")
            assertTrue(f.length() > 2000, "файл почти пустой: ${f.length()}")
            assertTrue(VideoProbe.frame(f, 500, 160) != null, "кадр не читается")
        } finally { f.delete() }
    }
}
