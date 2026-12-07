package com.mrgnstr.harmony.core.tempo

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mrgnstr.harmony.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runs [TempoIndexer.indexLibrary] as a foreground service, so it carries on while the app is in the background: the
 * notification shows the progress and has a Stop button. A partial wake lock keeps the CPU running with the screen off, and a
 * Wi-Fi lock keeps Wi-Fi from dozing between downloads. Each song is saved as soon as it is done, so a pass that is stopped (or
 * that Android 15+ ends after its 6-hour daily allowance for this kind of service) carries on from there next time.
 */
@AndroidEntryPoint
class TempoIndexService : Service() {
    @Inject lateinit var indexer: TempoIndexer

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            work?.cancel()
            if (work == null) stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, progressNotification(indexer.state.value),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (work?.isActive == true) return START_NOT_STICKY
        acquireLocks()
        val notifications = getSystemService(NotificationManager::class.java)
        val updates = scope.launch {
            // At most two updates a second (the system drops faster ones anyway); a StateFlow keeps only the latest meanwhile.
            indexer.state.collect { s ->
                if (s.running) notifications.notify(NOTIFICATION_ID, progressNotification(s))
                delay(500)
            }
        }
        work = scope.launch {
            try {
                indexer.indexLibrary()
            } finally {
                updates.cancel()
                val s = indexer.state.value
                ServiceCompat.stopForeground(this@TempoIndexService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                if (s.total > 0) notifications.notify(DONE_ID, doneNotification(s))
                work = null
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: the daily allowance for data-sync services ran out. Stop; the next pass picks up where this one left off. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        work?.cancel()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun acquireLocks() {
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Harmony:TempoIndex")
            .apply { setReferenceCounted(false); acquire(12 * 60 * 60 * 1000L) }
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_HIGH_PERF else WifiManager.WIFI_MODE_FULL
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)?.createWifiLock(mode, "Harmony:TempoIndex")
            ?.apply { setReferenceCounted(false); acquire() }
    }

    private fun progressNotification(s: TempoIndexer.State) = NotificationCompat.Builder(this, ensureChannel(this))
        .setSmallIcon(R.drawable.ic_stat_tempo)
        .setContentTitle("Analysing tempo")
        .setContentText(if (s.total == 0) "Finding songs…" else "${s.done} of ${s.total}" + (s.current?.let { " · $it" } ?: ""))
        .setProgress(s.total, s.done, s.total == 0)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setContentIntent(openApp())
        .addAction(0, "Stop", PendingIntent.getService(this, 1, Intent(this, TempoIndexService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .build()

    private fun doneNotification(s: TempoIndexer.State) = NotificationCompat.Builder(this, ensureChannel(this))
        .setSmallIcon(R.drawable.ic_stat_tempo)
        .setContentTitle(
            when {
                s.error != null -> "Tempo analysis stopped"
                s.done < s.total -> "Tempo analysis paused"
                else -> "Tempo analysis finished"
            },
        )
        .setContentText(
            (s.error?.let { "$it. " } ?: "") + "${s.done - s.failed} of ${s.total} songs analysed" +
                (if (s.failed > 0) ", ${s.failed} failed" else "") + (if (s.done < s.total) ". Start it again in Settings to carry on." else ""),
        )
        .setSilent(true)
        .setAutoCancel(true)
        .setContentIntent(openApp())
        .build()

    // MainActivity by name: core never imports the app layer.
    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent().setClassName(packageName, "com.mrgnstr.harmony.app.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val ACTION_STOP = "com.mrgnstr.harmony.tempo.STOP"
        private const val NOTIFICATION_ID = 4101
        private const val DONE_ID = 4102
        private const val CHANNEL = "tempo_analysis"

        fun start(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(DONE_ID)
            ContextCompat.startForegroundService(context, Intent(context, TempoIndexService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TempoIndexService::class.java).setAction(ACTION_STOP))
        }

        private fun ensureChannel(context: Context): String {
            if (Build.VERSION.SDK_INT >= 26) {
                context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(CHANNEL, "Tempo analysis", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Progress while the library's tempo is analysed"
                    },
                )
            }
            return CHANNEL
        }
    }
}
