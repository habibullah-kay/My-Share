package com.habibitservice.myshare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.drawable.Icon
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

// ---------- Video background play (MX Player style) ----------
//
// When enabled (⋮ menu, default on) and the app is minimised
// or the screen turns off while a video is playing, playback
// hands over to this foreground service: audio keeps playing
// with notification + lock-screen controls. Tapping the
// notification returns to the video player at the same
// position. Stop ends background playback.

internal fun videoBackgroundPlayOn(context: Context): Boolean =
    context.getSharedPreferences("settings", 0)
        .getBoolean("videoBackgroundPlay", true)

internal object VideoBackground {
    var active = false
    var item: Item? = null
    var positionMs = 0
    var playing = false
}

internal class VideoBackgroundService : Service() {
    private var player: MediaPlayer? = null
    private var session: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        session = MediaSession(this, "MyShareVideo").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = setPlaying(true)
                override fun onPause() = setPlaying(false)
                override fun onStop() = stopBackground()
                override fun onSeekTo(pos: Long) {
                    try {
                        player?.seekTo(pos.toInt())
                    } catch (_: Exception) {
                    }
                    refresh()
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> setPlaying(!VideoBackground.playing)
            ACTION_STOP -> {
                stopBackground()
                return START_NOT_STICKY
            }
            ACTION_START -> startPlayback(intent)
        }
        if (player == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(
                    NOTIFICATION_ID, buildNotification()
                )
            }
        } catch (_: Exception) {
            stopBackground()
            return START_NOT_STICKY
        }
        updateSession()
        return START_STICKY
    }

    private fun startPlayback(intent: Intent) {
        val uriText = intent.getStringExtra(EXTRA_URI) ?: return
        val name = intent.getStringExtra(EXTRA_NAME) ?: "Video"
        val pos = intent.getIntExtra(EXTRA_POS, 0)
        VideoBackground.item = Item(
            Uri.parse(uriText), name, 0L, 0L
        )
        VideoBackground.positionMs = pos
        try {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(this@VideoBackgroundService,
                    Uri.parse(uriText))
                setWakeMode(
                    this@VideoBackgroundService,
                    PowerManager.PARTIAL_WAKE_LOCK
                )
                setOnPreparedListener {
                    if (pos > 0) seekTo(pos)
                    start()
                    VideoBackground.playing = true
                    refresh()
                }
                setOnCompletionListener { stopBackground() }
                setOnErrorListener { _, _, _ ->
                    stopBackground(); true
                }
                prepareAsync()
            }
            VideoBackground.active = true
            VideoBackground.playing = true
        } catch (_: Exception) {
            VideoBackground.active = false
            player = null
        }
    }

    private fun setPlaying(play: Boolean) {
        try {
            if (play) player?.start() else player?.pause()
            VideoBackground.playing = play
        } catch (_: Exception) {
        }
        refresh()
    }

    // Hand position back to the video player and stop.
    fun reclaim(): Int {
        val pos = try {
            player?.currentPosition ?: VideoBackground.positionMs
        } catch (_: Exception) {
            VideoBackground.positionMs
        }
        stopBackground()
        return pos
    }

    private fun stopBackground() {
        VideoBackground.active = false
        VideoBackground.playing = false
        try {
            player?.stop()
        } catch (_: Exception) {
        }
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        try {
            session?.isActive = false
            session?.release()
        } catch (_: Exception) {
        }
        session = null
        super.onDestroy()
    }

    private fun refresh() {
        if (player == null) return
        updateSession()
        try {
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    private fun updateSession() {
        val s = session ?: return
        try {
            val pos = player?.currentPosition?.toLong() ?: 0L
            s.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_SEEK_TO or
                            PlaybackState.ACTION_STOP
                    )
                    .setState(
                        if (VideoBackground.playing) {
                            PlaybackState.STATE_PLAYING
                        } else {
                            PlaybackState.STATE_PAUSED
                        },
                        pos,
                        if (VideoBackground.playing) 1f else 0f
                    )
                    .build()
            )
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 51,
            Intent(this, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                .putExtra(EXTRA_OPEN_VIDEO, true),
            pendingFlags()
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder
            .setSmallIcon(Icon.createWithBitmap(transportIcon("play")))
            .setContentTitle(
                VideoBackground.item?.name ?: "My Share Video"
            )
            .setContentText("Background play")
            .setSubText("My Share")
            .setContentIntent(openIntent)
            .setDeleteIntent(actionIntent(ACTION_STOP, 53))
            .setOngoing(VideoBackground.playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColor(Color.parseColor("#E86A4E"))
        if (Build.VERSION.SDK_INT >= 26) {
            builder.setColorized(true)
        }
        builder.setLargeIcon(boldCoralArt())
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithBitmap(
                    transportIcon(
                        if (VideoBackground.playing) {
                            "pause"
                        } else {
                            "play"
                        }
                    )
                ),
                if (VideoBackground.playing) "Pause" else "Play",
                actionIntent(ACTION_TOGGLE, 52)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithBitmap(transportIcon("stop")),
                "Stop",
                actionIntent(ACTION_STOP, 53)
            ).build()
        )
        val style = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1)
        session?.sessionToken?.let { style.setMediaSession(it) }
        builder.setStyle(style)
        return builder.build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager =
            getSystemService(NotificationManager::class.java)
                ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) {
            return
        }
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, "Video background play",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description =
                    "Audio controls while a video plays " +
                        "in the background"
                setShowBadge(false)
            }
        )
    }

    private fun pendingFlags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 23) {
                PendingIntent.FLAG_IMMUTABLE
            } else {
                0
            }

    private fun actionIntent(
        action: String,
        code: Int
    ): PendingIntent = PendingIntent.getService(
        this, code,
        Intent(this, VideoBackgroundService::class.java)
            .setAction(action),
        pendingFlags()
    )

    companion object {
        private const val CHANNEL_ID = "video_background"
        private const val NOTIFICATION_ID = 43
        const val ACTION_START =
            "com.habibitservice.myshare.VIDEO_BG_START"
        const val ACTION_TOGGLE =
            "com.habibitservice.myshare.VIDEO_BG_TOGGLE"
        const val ACTION_STOP =
            "com.habibitservice.myshare.VIDEO_BG_STOP"
        const val EXTRA_URI = "video_bg_uri"
        const val EXTRA_NAME = "video_bg_name"
        const val EXTRA_POS = "video_bg_pos"
        const val EXTRA_OPEN_VIDEO = "open_video_player"

        @Volatile
        private var instance: VideoBackgroundService? = null

        fun start(context: Context, item: Item, positionMs: Int) {
            try {
                val intent = Intent(
                    context, VideoBackgroundService::class.java
                ).setAction(ACTION_START)
                    .putExtra(EXTRA_URI, item.uri.toString())
                    .putExtra(EXTRA_NAME, item.name)
                    .putExtra(EXTRA_POS, positionMs)
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        // Returns resume position, or -1 if not active.
        fun reclaimPosition(): Int {
            val svc = instance ?: return -1
            if (!VideoBackground.active) return -1
            return svc.reclaim()
        }
    }
}
