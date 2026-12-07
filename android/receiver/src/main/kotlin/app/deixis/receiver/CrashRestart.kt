package app.deixis.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.SystemClock
import app.deixis.core.CrashLoop
import java.io.File
import kotlin.system.exitProcess

/**
 * Падение экрана посреди показа: причина записывается, окно поднимается заново через пару секунд, процесс завершается
 * без системного окна «Приложение остановлено» (его не видно в зале). Защита от круга — [CrashLoop]: ранние падения
 * подряд перестают перезапускаться. Оговорка Android 10+: запуск окна из фона разрешён, если приложению даны «Поверх
 * других окон» (на ТВ — SYSTEM_ALERT_WINDOW в манифесте) — как и у автозапуска ([BootReceiver]); иначе перезапуск молча
 * не происходит и экран открывают вручную. Чёрный экран в зале на время перезапуска система не гарантирует.
 */
object CrashRestart {
    /**
     * Ставит обработчик необработанных ошибок. [restart] — что открыть после падения (`null` — не перезапускать);
     * [crashFile] — куда записать причину. Возвращает функцию, которая возвращает прежний обработчик.
     */
    fun install(context: Context, crashFile: File, describe: (Throwable) -> String, restart: () -> Intent?): () -> Unit {
        val ctx = context.applicationContext
        val startedAt = SystemClock.elapsedRealtime()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val handler = Thread.UncaughtExceptionHandler { t, e ->
            runCatching { app.deixis.diag.Log.e(app.deixis.diag.Log.Tag.CRASH, "Необработанная ошибка в потоке ${t.name}", e) }
            runCatching { crashFile.writeText(describe(e)) }
            val scheduled = runCatching { schedule(ctx, startedAt, restart) }.getOrDefault(false)
            if (scheduled || previous == null) {
                // Без системного окна: процесс просто завершается, окно поднимет будильник.
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
            // Перезапуск не поставлен (круг падений или нет что открывать): как раньше, штатным путём.
            previous.uncaughtException(t, e)
        }
        Thread.setDefaultUncaughtExceptionHandler(handler)
        return { if (Thread.getDefaultUncaughtExceptionHandler() === handler) Thread.setDefaultUncaughtExceptionHandler(previous) }
    }

    private fun schedule(context: Context, startedAt: Long, restart: () -> Intent?): Boolean {
        val intent = restart() ?: return false
        val log = File(context.filesDir, "crash-restarts.txt")
        val now = System.currentTimeMillis()
        val decision = CrashLoop.decide(CrashLoop.parse(runCatching { log.readText() }.getOrNull()), now, SystemClock.elapsedRealtime() - startedAt)
        runCatching { log.writeText(CrashLoop.format(decision.history)) }
        if (!decision.restart) return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val pending = PendingIntent.getActivity(context, RESTART_CODE, intent, flags)
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        // Точное время не нужно (и разрешения на него нет): неточный будильник сработает почти сразу, даже при Doze.
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + CrashLoop.DELAY_MS, pending)
        return true
    }

    private const val RESTART_CODE = 7011
}
