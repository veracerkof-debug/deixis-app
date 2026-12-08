package app.deixis.phone

import android.content.Intent
import android.provider.Settings

/**
 * Точка доступа телефона. Системная (с интернетом): приложение её включить не может, открываются системные настройки.
 * Своя сеть без интернета ([auto] — имя и пароль от Android, [custom] — Wi-Fi Direct с именем и паролем оператора): приложение
 * включает и выключает её само, по кнопке оператора.
 */
class AndroidHotspot(private val app: android.app.Application) : HotspotControl {
    override val auto: LocalHotspot by lazy { AutoHotspot(app) }
    override val custom: LocalHotspot? by lazy { if (android.os.Build.VERSION.SDK_INT >= 29) CustomHotspot(app) else null }
    override fun openSettings() {
        val tether = Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")
        val tries = listOf(tether, Intent("android.settings.TETHER_SETTINGS"), Intent(Settings.ACTION_WIRELESS_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        for (i in tries) if (runCatching { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}
