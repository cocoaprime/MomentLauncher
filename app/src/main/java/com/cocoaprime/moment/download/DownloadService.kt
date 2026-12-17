package com.cocoaprime.moment.download

import android.Manifest
import android.app.*
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.cocoaprime.moment.MainActivity
import com.cocoaprime.moment.catalog.LocalGameStore

/** Explicitly user-started. No bind, external callers, restart intent or unattended retry. */
internal class DownloadService : Service(), TransferHost {
    private val queue by lazy { LocalGameStore.get(applicationContext).queue }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var lastUpdate = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "Game downloads", NotificationManager.IMPORTANCE_LOW)
            )
            ServiceCompat.startForeground(this, ID, notification("Preparing download", null),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: RuntimeException) {
            queue.serviceUnavailable()
            stopSelf()
            return START_NOT_STICKY
        }
        queue.attach(this)
        return START_NOT_STICKY
    }

    private fun notification(status: String, progress: Int?): Notification {
        val open = Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Moment downloads")
            .setContentText(status)
            .setContentIntent(pending)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, progress ?: 0, progress == null)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun show(remaining: Int, phase: Phase, percent: Int, running: Int) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastUpdate < 1_000) return
        lastUpdate = now
        val stage = if (running > 1) "$running active" else when (phase) {
            Phase.RECEIVING -> "Downloading"
            Phase.VERIFYING -> "Verifying"
            else -> "Preparing"
        }
        // Notification settings may change mid-transfer. The in-app queue remains authoritative.
        try {
            notifications.notify(ID, notification("$stage  ·  $remaining remaining",
                percent.takeIf { running == 1 && phase != Phase.QUEUED }))
        } catch (_: SecurityException) {
            // Notification permission was revoked.
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        queue.serviceUnavailable(this)
        finish()
    }

    override fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        queue.serviceUnavailable(this)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "moment_transfers"
        private const val ID = 31

        fun request(app: Context) {
            checkNotNull(app.startForegroundService(Intent(app, DownloadService::class.java)))
        }
    }
}
