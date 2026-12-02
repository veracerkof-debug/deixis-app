package app.deixis.desktop

import app.deixis.core.SceneBackground
import app.deixis.phone.SceneVideoMaker
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Ролики живых фонов для слабых экранов. Имя файла — сцена и отпечаток её настроек: правка сцены даёт новый файл,
 * а прежние ролики этой сцены тут же удаляются (оператор правил — старое видео не нужно). Считает один фоновый поток:
 * компьютер не должен тормозить показ ради ролика.
 */
class SceneVideoCache(private val dir: File) : SceneVideoMaker {
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "scene-video").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    private fun stem(bg: SceneBackground) = bg.look.filter { it.isLetterOrDigit() } + "-"
    private fun name(bg: SceneBackground) = stem(bg) + Integer.toHexString("${bg.key}|${bg.energy}|${bg.quiet}|$VERSION".hashCode()) + ".mp4"

    override fun ready(bg: SceneBackground): File? = File(dir, name(bg)).takeIf { it.isFile && it.length() > 0 }

    override fun prepare(bg: SceneBackground) {
        val file = File(dir, name(bg))
        if (file.isFile || !inFlight.add(file.name)) return
        exec.execute {
            try {
                val t0 = System.currentTimeMillis()
                // Прежние ролики этой сцены (до правки) больше не нужны.
                dir.listFiles { f -> f.name.startsWith(stem(bg)) && f.name != file.name }?.forEach { it.delete() }
                val tmp = File(dir, file.name + ".part")
                val ok = SceneVideo.render(bg, tmp)
                if (ok && tmp.renameTo(file)) app.deixis.diag.Log.i("scenevideo", "ролик «${bg.look}» готов за ${System.currentTimeMillis() - t0} мс, ${file.length() / 1024} КБ")
                else { tmp.delete(); app.deixis.diag.Log.w("scenevideo", "ролик «${bg.look}» не получился") }
            } finally { inFlight.remove(file.name) }
        }
    }

    private companion object { const val VERSION = 1 }
}
