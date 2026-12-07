package app.deixis.phone

import android.content.Intent
import android.provider.Settings

/**
 * Своя точка доступа телефона — системная, с именем и паролем оператора. Приложение её не создаёт (никаких новых сетей) и
 * включить сама не может: открываются системные настройки точки доступа, а при их отсутствии — беспроводные настройки.
 */
class AndroidHotspot(private val app: android.app.Application) : HotspotControl {
    override fun openSettings() {
        val tether = Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")
        val tries = listOf(tether, Intent("android.settings.TETHER_SETTINGS"), Intent(Settings.ACTION_WIRELESS_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        for (i in tries) if (runCatching { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}
