package app.deixis.receiver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Загрузка обновления в фоне: видимая служба с процессорным WakeLock и Wi-Fi без сна не даёт системе остановить
 * приложение и связь, когда окно ушло в фон. Саму загрузку ведёт `Updater` (с докачкой); служба только держит процесс
 * и показывает ход в шторке. Запускается и закрывается [ApkUpdates.keepAliveWhileDownloading] по фазе загрузки.
 * Если система не даёт запустить службу (фон, Android 12+), загрузка идёт как прежде, пока жив процесс, а докачка
 * подхватит с места обрыва.
 */
class UpdateDownloadService : Service() {
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val n = notification(this, -1f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, n)
        cpu = runCatching {
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "deixis:update").apply { setReferenceCounted(false); acquire(WAKE_LIMIT_MS) }
        }.getOrNull()
        wifi = runCatching {
            @Suppress("DEPRECATION")
            applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "deixis:update").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        runCatching { cpu?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    companion object {
        const val ID = 4107
        private const val CHANNEL = "update"
        /** Предохранитель: блокировка процессора снимается сама, если служба по ошибке не закрылась. */
        private const val WAKE_LIMIT_MS = 30L * 60 * 1000

        /** Уведомление с ходом загрузки; [progress] < 0 — ход неизвестен. */
        fun notification(context: Context, progress: Float): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, Words.updateChannel, NotificationManager.IMPORTANCE_LOW))
            val b = Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(Words.updateDownloading)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
            if (progress >= 0f) b.setProgress(100, (progress * 100).toInt().coerceIn(0, 100), false) else b.setProgress(0, 0, true)
            return b.build()
        }

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, UpdateDownloadService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, UpdateDownloadService::class.java)) }
        }

        fun progress(context: Context, progress: Float) {
            runCatching { context.getSystemService(NotificationManager::class.java).notify(ID, notification(context, progress)) }
        }
    }
}
