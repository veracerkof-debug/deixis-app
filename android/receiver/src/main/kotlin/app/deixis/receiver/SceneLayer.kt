package app.deixis.receiver

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import app.deixis.core.SceneBackground
import app.deixis.core.effects.QualityGovernor
import app.deixis.core.effects.SceneCost
import app.deixis.core.effects.SceneRenderer
import app.deixis.core.effects.SceneText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Живой фон под слайдом: кадры считает ядро ([SceneRenderer], общий с компьютером) в фоновом потоке, здесь они рисуются
 * на весь экран. Качество подбирает сторож по времени кадра этого устройства. Сбой гасит только фон: слайд остаётся.
 */
@Composable
fun SceneLayer(bg: SceneBackground) {
    val metrics = LocalContext.current.resources.displayMetrics
    var tick by remember { mutableLongStateOf(0L) }
    val holder = remember { arrayOfNulls<Bitmap>(1) }
    val prev = remember { arrayOfNulls<Bitmap>(1) }
    val fadeAt = remember { longArrayOf(0L) }
    val fadeMs = remember { longArrayOf(0L) }
    // Реакция на звук: микрофон нужен только пока она включена; считается лишь громкость, запись не ведётся.
    val ctx = LocalContext.current
    val micLevel = remember { doubleArrayOf(0.0) }
    var hasMic by remember { androidx.compose.runtime.mutableStateOf(androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) }
    val askMic = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { hasMic = it }
    val micWanted = bg.mic > 0f
    LaunchedEffect(micWanted, hasMic) {
        if (!micWanted) { micLevel[0] = 0.0; return@LaunchedEffect }
        if (!hasMic) { runCatching { askMic.launch(android.Manifest.permission.RECORD_AUDIO) }; return@LaunchedEffect }
        withContext(Dispatchers.IO) {
            val rate = 16000
            val min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC, rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 2))
            } catch (e: Throwable) { return@withContext }
            val meter = app.deixis.core.effects.MicMeter()
            val buf = ShortArray(800)
            try {
                if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) return@withContext
                rec.startRecording()
                while (isActive) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) micLevel[0] = meter.feed(buf, n, n / rate.toDouble())
                }
            } catch (e: Throwable) { /* нет микрофона — фон работает как обычно */ }
            finally { runCatching { rec.stop(); rec.release() }; micLevel[0] = 0.0 }
        }
    }
    // Меняется часть песни (энергия, «тише», кривая) — расчёт идёт дальше с того же места, без перезапуска анимации:
    // перезапускается только при смене самой сцены. Раньше любой слайд с другой энергией начинал фон заново.
    val live = androidx.compose.runtime.rememberUpdatedState(bg)
    LaunchedEffect(bg.key) {
        val scene = SceneText.sceneFor(bg) ?: return@LaunchedEffect
        val governor = QualityGovernor(warmTicks = QualityGovernor.WARM_TICKS)
        var renderer: SceneRenderer? = null
        var pixels = IntArray(0)
        var calibration = 1.0
        var ema = 0.0
        var frames = 0
        var statNs = System.nanoTime()
        var perfNs = statNs
        var last = statNs
        var fps = 0.0
        var built = false
        var pendingBmp: Bitmap? = null
        var rampStart = System.nanoTime()
        var seenEnergy = bg.energy; var seenTo = bg.energyTo; var seenRamp = bg.rampSec
        var crashes = 0
        while (true) try {
            withContext(Dispatchers.Default) {
                while (isActive) {
                    val t0 = System.nanoTime()
                    val bgNow = live.value
                    if (bgNow.energy != seenEnergy || bgNow.energyTo != seenTo || bgNow.rampSec != seenRamp) {
                        seenEnergy = bgNow.energy; seenTo = bgNow.energyTo; seenRamp = bgNow.rampSec; rampStart = t0
                    }
                    if (!built) {
                        val tier = governor.tier
                        val w = (tier.width * CRISP).coerceIn(MIN_W, MAX_W)
                        val h = (w.toLong() * metrics.heightPixels / metrics.widthPixels.coerceAtLeast(1)).toInt().coerceAtLeast(MIN_W * 9 / 16)
                        val old = renderer
                        val r = SceneRenderer(scene, w, h, tier.width)
                        if (old != null) r.restore(old.time, old.energy) else r.jumpEnergy(bgNow.energy.toDouble().coerceIn(0.0, 1.0))
                        r.contourEnabled = tier.contour
                        r.decorEnabled = tier.fx
                        r.particleScale = tier.particles
                        r.dropped = SceneCost.plan(scene, BUDGET_MS, calibration, tier.width).dropped.toSet()
                        renderer = r; pixels = IntArray(w * h); built = true; ema = 0.0
                        pendingBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    }
                    val r = renderer ?: break
                    r.quiet = bgNow.quiet?.toDouble() ?: scene.quiet
                    r.advance((t0 - last) / 1e9, bgNow.energyWithMic((t0 - rampStart) / 1e9, if (bgNow.mic > 0f) micLevel[0] else 0.0), energyTauSec = if (bgNow.mic > 0f) 0.25 else 1.2)
                    last = t0
                    r.render(pixels, null)
                    // Новый кадр после смены качества сначала рисуется в новый битмап, и только потом он заменяет прежний:
                    // иначе на кадр-другой показывался бы пустой (фон «мигал» и исчезал).
                    val bmp = pendingBmp ?: holder[0]
                    if (bmp != null && bmp.width * bmp.height == pixels.size) {
                        for (i in pixels.indices) pixels[i] = pixels[i] or (0xFF shl 24)
                        bmp.setPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                        if (pendingBmp != null) {
                            // Новый битмап (первый кадр сцены или смена качества) проявляется поверх прежнего, а не подменяет резко.
                            prev[0] = holder[0]; holder[0] = pendingBmp; pendingBmp = null
                            fadeAt[0] = System.nanoTime(); fadeMs[0] = if (prev[0] == null) FADE_IN_MS else FADE_SWITCH_MS
                        }
                        tick++
                    }
                    val ms = (System.nanoTime() - t0) / 1e6
                    ema = if (ema == 0.0) ms else ema * 0.9 + ms * 0.1
                    frames++
                    val now = System.nanoTime()
                    if (now - statNs >= 500_000_000L) {
                        fps = frames / ((now - statNs) / 1e9)
                        frames = 0; statNs = now
                        // Раз в 30 с — строка в журнал экрана: пульт забирает журнал сам, и по нему видно, как тянул слабый экран.
                        if (now - perfNs >= 30_000_000_000L) { perfNs = now; app.deixis.diag.Log.i("perf", "живой фон: ${"%.1f".format(fps)} к/с, кадр ${"%.1f".format(ema)} мс, уровень ${governor.tier.name}") }
                        val pred = SceneCost.plan(scene, 0.0, 1.0, r.softW).keptMs
                        if (pred > 0.5) calibration = (calibration * 0.7 + (ema / pred) * 0.3).coerceIn(0.25, 2.0)
                        val d = governor.tick(ema, fps, TARGET_FPS, now / 1_000_000)
                        if (d != null) {
                            built = false
                            app.deixis.diag.Log.i("scene", "качество живого фона: ${governor.tier.name} (${d.reason}); кадр ${"%.1f".format(ema)} мс")
                        }
                    }
                    delay((FRAME_MS - ms.toLong()).coerceAtLeast(2))
                }
            }
            break
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Сбой расчёта кадра раньше молча гасил фон до следующего слайда: через секунду он «уходил в пассив».
            // Теперь причина идёт в журнал (его пульт забирает сам), а расчёт перезапускается — слайд не остаётся без фона.
            crashes++
            app.deixis.diag.Log.w("scene", "живой фон упал (раз $crashes): ${e.javaClass.simpleName}: ${e.message}", e)
            if (crashes > 5) { holder[0] = null; break } // слайд остаётся без фона
            delay(1_500)
            built = false; renderer = null
        }
    }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val paintPrev = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    Canvas(Modifier.fillMaxSize()) {
        tick.let { }
        val bmp = holder[0] ?: return@Canvas
        val dst = android.graphics.Rect(0, 0, size.width.toInt(), size.height.toInt())
        val f = if (fadeMs[0] > 0) ((System.nanoTime() - fadeAt[0]) / 1e6 / fadeMs[0]).coerceIn(0.0, 1.0).toFloat() else 1f
        val pv = prev[0]
        if (f >= 1f) prev[0] = null
        // Нет прежней картинки — новая проявляется; есть — новая под ней, прежняя гаснет.
        paint.alpha = if (pv == null) (255 * f).toInt() else 255
        drawIntoCanvas { it.nativeCanvas.drawBitmap(bmp, null, dst, paint) }
        if (pv != null && f < 1f) {
            paintPrev.alpha = (255 * (1f - f)).toInt()
            drawIntoCanvas { it.nativeCanvas.drawBitmap(pv, null, dst, paintPrev) }
        }
    }
}

/** Интервал между кадрами расчёта: 20 к/с. Фон медленный, а ядру телефона среднего класса нужно ~40 мс на кадр — 30 к/с он не тянул и сторож сбрасывал фон до голого вида. */
private const val FRAME_MS = 50L
/** Плавность: первое появление фона и смена качества (мс). */
private const val FADE_IN_MS = 900L
private const val FADE_SWITCH_MS = 450L
/** Цель частоты для сторожа качества: фон фоновый, 24 к/с достаточно; выше цель — зря роняет качество на слабых. */
private const val TARGET_FPS = 12
/** Бюджет расчёта кадра: слои отключаются, только если кадр не укладывается в него (раньше 20 мс — слои уходили на любом среднем телефоне). */
private const val BUDGET_MS = 45.0
private const val CRISP = 2
private const val MIN_W = 320
private const val MAX_W = 960
