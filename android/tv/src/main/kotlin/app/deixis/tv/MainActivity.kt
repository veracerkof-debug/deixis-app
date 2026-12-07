package app.deixis.tv

import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import java.io.File
import app.deixis.receiver.ReceiverRuntime
import app.deixis.receiver.ReceiverScreen
import app.deixis.receiver.ScreenRole
import app.deixis.receiver.VlcPlayer
import app.deixis.receiver.followAway
import app.deixis.receiver.guardBackOnHall

class MainActivity : ComponentActivity() {

    private var player: VlcPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        val app = application as DeixisTvApp
        val runtime = app.runtime
        val error = app.startError
        if (runtime == null || error != null) {
            // Приёмник не запустился: в зал ничего не печатается (чёрный экран), причина — в журнале и файле для отчёта.
            hallBlack(error ?: "Приёмник не создан")
            return
        }
        // libVLC — родная библиотека: если она не загрузилась на этом процессоре, видно причину, а не пустое закрытие.
        val vlc = try { VlcPlayer(this) { runtime.core.reportError(it) } } catch (e: Throwable) {
            android.util.Log.e("DeixisTV", "libVLC не запустился", e)
            hallBlack("libVLC: " + e.stackTraceToString().lines().take(12).joinToString("\n"))
            return
        }
        player = vlc
        // После обновления экран откроется сам (PackageReplacedReceiver).
        ScreenRole.mark(this, true)
        setContent { ReceiverScreen(runtime, vlc, overscan = true, onExit = { exitApp(runtime) }) }
        // «Уйти с экранов»: Deixis уходит назад, на ТВ — главный экран или другой вход.
        followAway(runtime)
        guardBackOnHall()
    }

    /** Сбой запуска не выходит в зал: чёрный экран, причина — в журнале Android и в файле `start-error.txt` для отчёта. */
    private fun hallBlack(reason: String) {
        android.util.Log.e("DeixisTV", reason)
        runCatching { File(filesDir, "start-error.txt").writeText(reason) }
        setContent { Box(Modifier.fillMaxSize().background(Color.Black)) }
    }

    /**
     * «Выйти» на экране подключения: приём останавливается, автозапуск после обновления и включения выключается,
     * приложение закрывается. Приёмник живёт в процессе, а не в окне, поэтому после остановки процесс завершается.
     */
    private fun exitApp(runtime: ReceiverRuntime) {
        ScreenRole.mark(this, false)
        Thread {
            runCatching { runtime.stop() }
            runOnUiThread { finishAndRemoveTask() }
            runCatching { Thread.sleep(EXIT_GRACE_MS) }
            android.os.Process.killProcess(android.os.Process.myPid())
        }.apply { isDaemon = true; start() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onDestroy() {
        player?.release()
        if (isFinishing) ScreenRole.mark(this, false)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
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
}

private const val EXIT_GRACE_MS = 400L
