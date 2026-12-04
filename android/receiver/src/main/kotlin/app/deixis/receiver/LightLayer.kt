package app.deixis.receiver

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import app.deixis.core.light.LightClock
import app.deixis.core.light.LightEngine
import app.deixis.core.light.LightState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Светильник (только Deixis Dev): весь экран — цвет по [LightEngine], поверх показа, без интерфейса и без курсора.
 * Живые режимы перерисовываются 25 раз в секунду, неподвижные — один раз. Экран держится включённым и яркость окна
 * поднимается до предела (приглушает сам цвет, а не подсветка); при выключении всё возвращается как было.
 */
@Composable
fun LightLayer(light: LightState) {
    val clock = remember { LightClock() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val live = light.on && light.mode.animated
    LaunchedEffect(live) {
        while (live && isActive) {
            delay(TICK_MS)
            now = System.currentTimeMillis()
        }
    }
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window
        val before = window?.attributes?.screenBrightness
        val keep = view.keepScreenOn
        view.keepScreenOn = true
        window?.let { w -> runCatching { w.attributes = w.attributes.also { it.screenBrightness = 1f } } }
        onDispose {
            view.keepScreenOn = keep
            window?.let { w -> runCatching { w.attributes = w.attributes.also { it.screenBrightness = before ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } } }
        }
    }
    // Кадр считается при рисовании: меняется только [now] или состояние — пересчитывается один прямоугольник.
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Color(LightEngine.color(light, clock.time(light, now))))
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private const val TICK_MS = 40L
