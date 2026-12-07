package app.deixis.phone

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.deixis.receiver.ApkUpdates
import app.deixis.receiver.ScreenRole
import app.deixis.receiver.ScreenUpdateHost
import app.deixis.receiver.ReceiverRuntime
import app.deixis.receiver.ReceiverScreen
import app.deixis.receiver.VlcPlayer
import app.deixis.receiver.followAway
import app.deixis.receiver.guardBackOnHall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Универсальный Deixis как экран: тот же приёмник, что в Deixis TV. На телевизоре, приставке
 * и устройстве без сенсорного экрана приложение открывается сразу так; на телефоне, планшете,
 * доске — по плитке «Стать экраном». Сеть открывается только здесь, по действию человека.
 */
class ScreenActivity : ComponentActivity() {

    private lateinit var player: VlcPlayer
    private var restoreCrashHandler: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        val runtime = ScreenRuntime.get(this)
        if (BuildConfig.EDITION == "dev") AndroidPower.current = java.lang.ref.WeakReference(this)
        ScreenRole.mark(this, true)
        LuminaireLaunch.markExited(this, false)
        player = VlcPlayer(this) { runtime.core.reportError(it) }
        // Падение посреди показа: окно экрана поднимается заново, без системного окна об остановке (CrashRestart).
        val self = this
        restoreCrashHandler = app.deixis.receiver.CrashRestart.install(this, java.io.File(filesDir, "last-crash.txt"), { e ->
            "Deixis (экран) · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · " +
                "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n" + e.stackTraceToString().lines().take(16).joinToString("\n")
        }) { Intent(self, ScreenActivity::class.java) }
        setContent { ReceiverScreen(runtime, player, overscan = isTelevision(this), onExit = { finishAndRemoveTask() }) }
        // Окно в фоне не должно усыплять приёмник: служба с WakeLock на время режима экрана.
        ScreenService.start(this)
        // «Уйти с экранов»: Deixis уходит назад, на экране — то, что под ним.
        followAway(runtime)
        guardBackOnHall()
    }

    /** Касание или клавиша будит погашенный командой экран (только Deixis Dev). */
    override fun onUserInteraction() {
        super.onUserInteraction()
        if (BuildConfig.EDITION == "dev") AndroidPower.restore(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onDestroy() {
        player.release()
        // Выход из режима экрана закрывает приёмник: телефон больше не ждёт подключений.
        if (isFinishing) { restoreCrashHandler?.invoke(); ScreenService.stop(this); ScreenRuntime.stop(); ScreenRole.mark(this, false); LuminaireLaunch.markExited(this, true) }
        super.onDestroy()
    }

    companion object {
        /** Телевизор, приставка или устройство без сенсорного экрана: пультом здесь не пользуются. */
        fun isTelevision(context: Context): Boolean {
            val ui = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
            return ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
                !context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        }
    }
}

/** Во весь экран, без панелей Android: на выводе в зал не бывает интерфейса. */
@Suppress("DEPRECATION")
internal fun android.app.Activity.hideSystemBars() {
    // Окно создаётся при первом обращении к decorView: без него Android 11 падает на insetsController.
    val decor = window.decorView
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        window.setDecorFitsSystemWindows(false)
        decor.windowInsetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    } else {
        decor.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
}

/** Приёмник живёт, пока открыт режим экрана: поворот или пауза не рвут связь с пультом. */
private object ScreenRuntime {
    private var runtime: ReceiverRuntime? = null
    private var started: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Synchronized
    fun get(context: Context): ReceiverRuntime = runtime ?: run {
        val app = context.applicationContext
        val name = Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL
        val platform = if (ScreenActivity.isTelevision(app)) "android-tv" else "android-screen"
        ReceiverRuntime(app, name, platform, File(app.filesDir, "screen")).also { rt ->
            runtime = rt
            // Светильником может стать экран любой версии; управляет только Dev. Назначенный светильником сразу светит последнее состояние.
            rt.core.enableLight()
            // Пульт может обновить этот экран, как Deixis TV.
            if (BuildConfig.EDITION == "dev") rt.core.power = AndroidPower()
            val phone = app as PhoneApp
            if (!ApkUpdates.fromPlay(app)) rt.core.updates = ScreenUpdateHost(app, rt.core, phone.updater, scope)
            // Сбой запуска не роняет приложение: пульт телефона работает и без экрана на нём.
            started = scope.launch { runCatching { rt.start() }.onFailure { android.util.Log.e("Deixis", "Экран не запустился", it) } }
        }
    }

    @Synchronized
    fun stop() {
        val rt = runtime ?: return
        val job = started
        // Закрыть можно только запущенный сервер: если запуск ещё идёт, закрытие ждёт его.
        scope.launch { job?.join(); rt.stop() }
        runtime = null
        started = null
    }
}
