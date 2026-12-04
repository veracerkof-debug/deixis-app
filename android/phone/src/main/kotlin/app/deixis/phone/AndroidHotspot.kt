package app.deixis.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Точка доступа телефона (LocalOnlyHotspot): Wi-Fi без роутера для пульта и экранов. Интернета не раздаёт, включается кнопкой,
 * выключается кнопкой или с закрытием приложения. Разрешение: «устройства поблизости» (Android 13+) или геолокация (ниже).
 */
class AndroidHotspot(private val app: android.app.Application) : HotspotControl {
    override val info = MutableStateFlow<HotspotInfo?>(null)
    override val error = MutableStateFlow<String?>(null)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    /** Окно запроса разрешения: задаёт экран приложения; после ответа вызывается [set] ещё раз. */
    var askPermission: (() -> Unit)? = null

    val permission: String get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

    @Suppress("DEPRECATION")
    override fun set(on: Boolean) {
        error.value = null
        if (!on) { stop(); return }
        if (info.value != null) return
        if (Build.VERSION.SDK_INT < 26) { error.value = "Android 8+"; return }
        if (app.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) { askPermission?.invoke() ?: run { error.value = "permission" }; return }
        val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    info.value = if (Build.VERSION.SDK_INT >= 30) r.softApConfiguration.let { HotspotInfo(it.ssid.orEmpty(), it.passphrase.orEmpty()) }
                    else r.wifiConfiguration?.let { HotspotInfo(it.SSID.orEmpty(), it.preSharedKey.orEmpty()) }
                }
                override fun onStopped() { reservation = null; info.value = null }
                override fun onFailed(reason: Int) { reservation = null; info.value = null; error.value = "code $reason" }
            }, Handler(Looper.getMainLooper()))
        } catch (e: SecurityException) { error.value = "permission" } catch (e: Exception) { error.value = e.message ?: "error" }
    }

    fun stop() { runCatching { reservation?.close() }; reservation = null; info.value = null }
}
