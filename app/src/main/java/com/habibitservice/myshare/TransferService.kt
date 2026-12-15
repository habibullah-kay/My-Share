package com.habibitservice.myshare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Foreground service that keeps an active transfer alive while the app
 * is minimised or the screen is off.
 *
 * Type choice: connectedDevice (not dataSync). The transfer is a live
 * interaction with a nearby external device over Bluetooth / Wi-Fi /
 * Nearby Connections, which is exactly what connectedDevice covers;
 * dataSync is for deferred sync work and is time-capped on Android 15+.
 * The app already holds BLUETOOTH_CONNECT / NEARBY_WIFI_DEVICES, which
 * satisfy the connectedDevice permission requirement.
 *
 * The service itself does no I/O: the engine lives in the transfer
 * threads and TransferSession. This service only shows the progress
 * notification, forwards Pause/Resume/Cancel actions, and holds a
 * partial WakeLock while bytes are actually moving.
 */
internal class TransferService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastShown = ""

    private val ticker = object : Runnable {
        override fun run() {
            if (!TransferSession.active) {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            refresh()
            handler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> TransferSession.requestPause()
            ACTION_RESUME -> TransferSession.requestResume()
            ACTION_CANCEL -> TransferSession.requestCancel()
        }

        if (!TransferSession.active) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        } catch (_: Exception) {
            // Foreground start not allowed right now (e.g. started from
            // background on Android 12+). The transfer itself continues;
            // the service simply will not be foreground.
            stopSelf()
            return START_NOT_STICKY
        }

        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun refresh() {
        // WakeLock only while bytes are moving; released when waiting,
        // paused, reconnecting, finished, cancelled or in error.
        if (TransferSession.state == TransferSession.State.TRANSFERRING) {
            acquireWakeLock()
        } else {
            releaseWakeLock()
        }

        val key = "${TransferSession.state}|${TransferSession.percent()}|" +
            "${TransferSession.currentPercent()}|" +
            "${TransferSession.completedFiles}/${TransferSession.totalFiles}|" +
            "${TransferSession.fileName}|${"%.1f".format(TransferSession.speedMbps)}"
        if (key == lastShown) return
        lastShown = key

        val manager = getSystemService(NotificationManager::class.java)
        try {
            manager?.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "MyShare:Transfer"
            ).apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "File transfer",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Progress of the current file transfer"
                setShowBadge(false)
            }
        )
    }

    private fun actionIntent(action: String, code: Int): PendingIntent {
        val intent = Intent(this, TransferService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getService(this, code, intent, flags)
    }

    private fun buildNotification(): Notification {
        val session = TransferSession
        val percent = session.percent()

        val title = when (session.state) {
            TransferSession.State.PAUSED -> "Transfer paused"
            TransferSession.State.RECONNECTING -> "Reconnecting…"
            TransferSession.State.WAITING ->
                if (session.sending) "Preparing to send" else "Waiting for files"
            else -> if (session.sending) "Sending files" else "Receiving files"
        }

        val parts = mutableListOf<String>()
        if (session.overallBytesTotal > 0) {
            parts += "Overall $percent%"
        }
        if (session.fileName.isNotEmpty()) {
            parts += if (session.currentBytesTotal > 0) {
                "${session.fileName} ${session.currentPercent()}%"
            } else {
                session.fileName
            }
        }
        if (session.totalFiles > 0) {
            parts += "${session.completedFiles} of " +
                "${session.totalFiles} files"
        }
        if (session.speedMbps > 0.05) {
            parts += "%.1f MB/s".format(session.speedMbps)
        }
        if (parts.isEmpty() && session.message.isNotEmpty()) {
            parts += session.message
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        builder
            .setSmallIcon(R.drawable.ic_share)
            .setColor(getColor(R.color.primary))
            .setContentTitle(title)
            .setContentText(parts.joinToString(" • "))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)

        if (session.overallBytesTotal > 0) {
            builder.setProgress(100, percent, false)
        } else {
            builder.setProgress(0, 0, true)
        }

        if (session.paused) {
            builder.addAction(
                Notification.Action.Builder(
                    null, "Resume", actionIntent(ACTION_RESUME, 2)
                ).build()
            )
        } else {
            builder.addAction(
                Notification.Action.Builder(
                    null, "Pause", actionIntent(ACTION_PAUSE, 1)
                ).build()
            )
        }
        builder.addAction(
            Notification.Action.Builder(
                null, "Cancel", actionIntent(ACTION_CANCEL, 3)
            ).build()
        )

        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "transfer"
        private const val NOTIFICATION_ID = 41
        const val ACTION_PAUSE = "com.habibitservice.myshare.PAUSE"
        const val ACTION_RESUME = "com.habibitservice.myshare.RESUME"
        const val ACTION_CANCEL = "com.habibitservice.myshare.CANCEL"

        fun start(context: Context) {
            try {
                val intent = Intent(context, TransferService::class.java)
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                // Background-start restriction: transfer continues without
                // the foreground service rather than crashing.
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, TransferService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
