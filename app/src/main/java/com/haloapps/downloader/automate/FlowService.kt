package com.haloapps.downloader.automate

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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.haloapps.downloader.MainActivity
import com.haloapps.downloader.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps a flow running while you use other apps: a foreground service with a progress
 * notification (and Stop button), plus a wake lock so the phone doesn't sleep mid-run.
 */
class FlowService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Automations running", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Automations finished", NotificationManager.IMPORTANCE_DEFAULT))
        }
        ServiceCompat.startForeground(
            this, ID, build(runner?.status?.value),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "halo:automate")
            .apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        val r = runner
        if (r == null) {
            stopSelf()
            return
        }
        com.haloapps.downloader.ui.HaloWebView.setKeepAlive(true)
        scope.launch {
            r.status.collect { st ->
                if (st == null || st.finished) {
                    com.haloapps.downloader.ui.HaloWebView.setKeepAlive(false)
                    if (st != null) finishedNotice(st)
                    ServiceCompat.stopForeground(this@FlowService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    runCatching { NotificationManagerCompat.from(this@FlowService).notify(ID, build(st)) }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) runner?.stop()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.release() }
        super.onDestroy()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 4200,
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_BROWSER, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun build(st: RunStatus?) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher_foreground)
        .setContentTitle("Halo is running “${st?.flowName ?: "a flow"}”")
        .setContentText(
            listOfNotNull(
                st?.takeIf { it.rows > 1 }?.let { "Row ${it.row}/${it.rows}" },
                st?.step?.take(80),
                st?.let { "${it.downloads} downloads" },
            ).joinToString(" · "),
        )
        .setStyle(NotificationCompat.BigTextStyle().bigText(st?.step ?: "Starting…"))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(openApp())
        .addAction(
            0, "Stop",
            PendingIntent.getService(
                this, 4201, Intent(this, FlowService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        .build()

    private fun finishedNotice(st: RunStatus) {
        val n = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("“${st.flowName}” ${if (st.step.startsWith("Stopped")) "stopped" else "finished"}")
            .setContentText("${st.downloads} downloads${if (st.failedDownloads > 0) " (${st.failedDownloads} failed)" else ""} · ${st.okRows} done, ${st.failedRows} failed")
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(ID + 1, n) }
    }

    companion object {
        private const val ID = 4100
        private const val CHANNEL = "automate_running"
        private const val CHANNEL_DONE = "automate_done"
        private const val ACTION_STOP = "com.haloapps.downloader.STOP_FLOW"

        /** The app's flow runner (set once by the view model). */
        @Volatile
        var runner: FlowRunner? = null

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, FlowService::class.java)) }
        }
    }
}
