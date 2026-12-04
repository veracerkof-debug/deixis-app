package app.deixis.phone

import android.app.Activity
import android.view.WindowManager
import app.deixis.core.PowerAction
import app.deixis.core.PowerControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * Питание Android-экрана с дистанции — только Deixis Dev. Без root и без прав администратора устройства Android позволяет
 * одно: погасить экран и дать системе уснуть самой. Поэтому [PowerAction.SCREEN_OFF] и [PowerAction.SLEEP] — одно и то же:
 * подсветка в ноль, «не гасить экран» снимается, дальше устройство засыпает по тайм-ауту системы (на ТВ и приставке без него
 * экран остаётся тёмным). «Заблокировать», «Выключить» и «Перезапустить» без `DevicePolicyManager` (админ устройства
 * включается вручную в настройках) невозможны и в [supported] не входят. Яркость и «не гасить» возвращаются при касании
 * или новом показе ([restore]).
 */
class AndroidPower : PowerControl {
    override val supported: Set<PowerAction> = setOf(PowerAction.SCREEN_OFF, PowerAction.SLEEP)

    override suspend fun perform(action: PowerAction): Boolean = withContext(Dispatchers.Main) {
        val w = current?.get()?.takeIf { !it.isFinishing }?.window ?: return@withContext false
        w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        w.attributes = w.attributes.also { it.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF }
        true
    }

    companion object {
        /** Окно экрана, которое гасится; заполняет [ScreenActivity]. */
        @Volatile var current: WeakReference<Activity>? = null

        /** Вернуть подсветку и «не гасить экран»: экран снова показывает. */
        fun restore(a: Activity) {
            val w = a.window
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (w.attributes.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                w.attributes = w.attributes.also { it.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }
}
