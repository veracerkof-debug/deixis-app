package app.deixis.phone

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Разрешение, нужное для своей сети: «Устройства поблизости» с Android 13, геолокация раньше. */
internal fun hotspotPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

private fun granted(app: Application) = app.checkSelfPermission(hotspotPermission()) == PackageManager.PERMISSION_GRANTED

/** Спрашивает разрешение через прозрачное окно и после ответа вызывает [then] (на главном потоке). */
private fun askPermission(app: Application, then: (Boolean) -> Unit) {
    HotspotPermissionActivity.pending = then
    app.startActivity(android.content.Intent(app, HotspotPermissionActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Сеть без интернета, которую Android создаёт по запросу приложения (LocalOnlyHotspot): имя и пароль даёт система. */
class AutoHotspot(private val app: Application) : LocalHotspot {
    private val _state = MutableStateFlow<LocalState>(LocalState.Off)
    override val state: StateFlow<LocalState> = _state
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    override fun start(name: String, pass: String) {
        if (_state.value is LocalState.On || _state.value is LocalState.Starting) return
        if (!granted(app)) { askPermission(app) { ok -> if (ok) start(name, pass) else _state.value = LocalState.Failed("permission") }; return }
        _state.value = LocalState.Starting
        val wm = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        runCatching {
            wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                @Suppress("DEPRECATION")
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    val (ssid, key) = if (Build.VERSION.SDK_INT >= 30) r.softApConfiguration.let { (it.ssid ?: "") to (it.passphrase ?: "") }
                    else r.wifiConfiguration.let { (it?.SSID ?: "").trim('"') to (it?.preSharedKey ?: "").trim('"') }
                    _state.value = if (ssid.isEmpty()) LocalState.Failed("unsupported") else LocalState.On(ssid, key)
                }
                override fun onStopped() { reservation = null; _state.value = LocalState.Off }
                override fun onFailed(reason: Int) { reservation = null; _state.value = LocalState.Failed(reason.toString()) }
            }, Handler(Looper.getMainLooper()))
        }.onFailure { _state.value = LocalState.Failed("unsupported") }
    }

    override fun stop() {
        runCatching { reservation?.close() }
        reservation = null
        _state.value = LocalState.Off
    }
}

/** Своя сеть с именем и паролем оператора: группа Wi-Fi Direct. Имя Android требует начинать с `DIRECT-`; нужен Android 10+. */
class CustomHotspot(private val app: Application) : LocalHotspot {
    private val _state = MutableStateFlow<LocalState>(LocalState.Off)
    override val state: StateFlow<LocalState> = _state
    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null

    override fun start(name: String, pass: String) {
        if (Build.VERSION.SDK_INT < 29) { _state.value = LocalState.Failed("unsupported"); return }
        if (_state.value is LocalState.On || _state.value is LocalState.Starting) return
        if (name.isBlank() || pass.length < 8) { _state.value = LocalState.Failed("input"); return }
        if (!granted(app)) { askPermission(app) { ok -> if (ok) start(name, pass) else _state.value = LocalState.Failed("permission") }; return }
        _state.value = LocalState.Starting
        runCatching {
            val m = app.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
            val ch = m.initialize(app, Looper.getMainLooper(), null)
            manager = m; channel = ch
            val ssid = "DIRECT-DX-" + name.trim()
            val cfg = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).enablePersistentMode(false).build()
            @Suppress("MissingPermission")
            m.createGroup(ch, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { _state.value = LocalState.On(ssid, pass) }
                override fun onFailure(reason: Int) { _state.value = LocalState.Failed(reason.toString()) }
            })
        }.onFailure { _state.value = LocalState.Failed("unsupported") }
    }

    override fun stop() {
        val m = manager; val ch = channel
        if (m != null && ch != null) runCatching {
            @Suppress("MissingPermission")
            m.removeGroup(ch, object : WifiP2pManager.ActionListener { override fun onSuccess() {}; override fun onFailure(reason: Int) {} })
        }
        _state.value = LocalState.Off
    }
}
