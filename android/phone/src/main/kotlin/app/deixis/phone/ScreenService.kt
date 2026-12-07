package app.deixis.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import app.deixis.receiver.Words

/**
 * Телефон или планшет в режиме экрана: видимая служба с тихим уведомлением и процессорным WakeLock держит приёмник
 * живым, когда окно ушло в фон («Уйти с экранов», звонок, погасший дисплей) и Android включает Doze. Без неё сервер
 * экрана теряет связь с пультом. Wi-Fi без сна держит сам приёмник (`ReceiverRuntime.holdWifi`).
 * Канал самый тихий: ни звука, ни всплывающей плашки — в зал уведомление не попадает; в шторке оно видно только оператору.
 * Запускается из [ScreenActivity] (окно на переднем плане — Android это разрешает) и закрывается вместе с экраном.
 */
class ScreenService : Service() {
    private var cpu: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val n = notification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTIFICATION_ID, n)
        cpu = runCatching {
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "deixis:screen").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        runCatching { cpu?.release() }
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, Words.screenChannel, NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, ScreenActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_deixis)
            .setContentTitle(Words.screenOn)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val CHANNEL = "screen"
        private const val NOTIFICATION_ID = 9

        /** Из фона Android не даёт начать такую службу: тогда экран работает как раньше, без неё. */
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, ScreenService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ScreenService::class.java)) }
        }
    }
}
