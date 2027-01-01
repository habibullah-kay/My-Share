package com.habibitservice.myshare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

// ---------- Media notification for the audio player ----------
//
// Foreground service (mediaPlayback type) that mirrors
// AudioEngine into a system media notification: track title,
// artist, album art, prev / play-pause / next / stop actions,
// plus a MediaSession so lock-screen and headset controls
// work too. Tapping the notification opens MainActivity with
// EXTRA_OPEN_PLAYER (see report: MainActivity routing).
//
// Action routing: notification buttons are PendingIntents back
// into this service (ACTION_* below); MediaSession callbacks
// (lock screen / headset) land in the same handlers. Both call
// the shared transport functions in AudioPlayer.kt
// (audioTogglePlay / audioPrevTrack / audioNextTrack /
// audioStopPlayback), which drive AudioEngine and then call
// notifyAudioChange(), which refreshes this notification via
// sync(). Same process, so no IPC is involved.
//
// Icons are drawn bitmaps (no emoji, no dependency on
// AppIcons.kt): white transport glyphs on transparency, the
// way system media notifications tint them.

internal class MediaNotificationService : Service() {

    private var session: MediaSession? = null
    private var artForUri: Uri? = null
    private var artBitmap: Bitmap? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        session = MediaSession(this, "MyShareMusic").apply {
            setCallback(object : MediaSession.Callback() {
                // Idempotent, not toggles: the system sends
                // onPause to an already-paused player (and
                // onPlay to a playing one); toggling there
                // inverted the user's intent.
                override fun onPlay() {
                    // Preparing-to-play already counts as
                    // playing; toggling there would cancel it.
                    if (!AudioEngine.displayPlaying) {
                        handle(ACTION_TOGGLE)
                    }
                }

                override fun onPause() {
                    // Only a really-playing track can pause. A
                    // system onPause landing while the track is
                    // still preparing used to toggle wantPlaying
                    // off and silently cancel the autoplay.
                    if (AudioEngine.isPlaying) {
                        handle(ACTION_TOGGLE)
                    }
                }
                override fun onSkipToNext() = handle(ACTION_NEXT)
                override fun onSkipToPrevious() =
                    handle(ACTION_PREV)
                override fun onStop() = handle(ACTION_STOP)
                override fun onSeekTo(pos: Long) {
                    try {
                        AudioEngine.player?.seekTo(pos.toInt())
                    } catch (_: Exception) {
                    }
                    refresh()
                }
            }, Handler(Looper.getMainLooper()))
            isActive = true
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        val action = intent?.action
        if (action != null && action != ACTION_REFRESH) {
            handle(action)
        }
        if (AudioEngine.current == null ||
            AudioEngine.player == null
        ) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
            foreground = true
        } catch (_: Exception) {
            // Started from the background where Android 12+
            // forbids it. Playback itself is unaffected; the
            // next in-app state change retries via sync().
            stopSelf()
            return START_NOT_STICKY
        }
        updateSession()
        return START_STICKY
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

    // One entry point for notification buttons and
    // MediaSession (lock-screen/headset) controls alike.
    private fun handle(action: String) {
        when (action) {
            ACTION_TOGGLE -> audioTogglePlay(this)
            ACTION_NEXT -> audioNextTrack(this)
            ACTION_PREV -> audioPrevTrack(this)
            ACTION_STOP -> {
                audioStopPlayback()
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
                stopSelf()
            }
        }
        // audio*() already called notifyAudioChange() -> sync()
        // -> refresh(); refresh again is harmless and covers
        // the seek-to-0 prev case.
        if (action != ACTION_STOP) refresh()
    }

    // Re-post the notification + session state from the
    // engine. Safe to call from any thread state change.
    fun refresh() {
        if (AudioEngine.current == null ||
            AudioEngine.player == null
        ) {
            if (foreground) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
            }
            stopSelf()
            return
        }
        if (!foreground) {
            // Not foreground yet: re-enter through
            // onStartCommand so startForeground() is called
            // properly (not via sync(): that would loop back
            // into refresh()).
            try {
                val intent = Intent(
                    this, MediaNotificationService::class.java
                ).setAction(ACTION_REFRESH)
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            } catch (_: Exception) {
            }
            return
        }
        updateSession()
        try {
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    private fun updateSession() {
        val s = session ?: return
        val track = AudioEngine.current ?: return
        val dur = try {
            AudioEngine.player?.duration?.toLong() ?: 0L
        } catch (_: Exception) {
            0L
        }.takeIf { it > 0 } ?: track.durationMs
        val pos = try {
            AudioEngine.player?.currentPosition?.toLong() ?: 0L
        } catch (_: Exception) {
            0L
        }
        try {
            s.setMetadata(
                MediaMetadata.Builder()
                    .putString(
                        MediaMetadata.METADATA_KEY_TITLE,
                        track.title
                    )
                    .putString(
                        MediaMetadata.METADATA_KEY_ARTIST,
                        track.artist
                    )
                    .putLong(
                        MediaMetadata.METADATA_KEY_DURATION, dur
                    )
                    .apply {
                        // Bold coral fallback art too, so the
                        // lock-screen media controls take the
                        // coral colour even without album art.
                        putBitmap(
                            MediaMetadata.METADATA_KEY_ALBUM_ART,
                            artBitmap ?: boldCoralArt()
                        )
                    }
                    .build()
            )
            s.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_SEEK_TO or
                            PlaybackState.ACTION_STOP
                    )
                    .setState(
                        when {
                            AudioEngine.isPlaying ->
                                PlaybackState.STATE_PLAYING
                            AudioEngine.displayPlaying ->
                                PlaybackState.STATE_BUFFERING
                            else -> PlaybackState.STATE_PAUSED
                        },
                        pos,
                        if (AudioEngine.isPlaying) 1f else 0f
                    )
                    .build()
            )
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(): Notification {
        val track = AudioEngine.current
        val playing = AudioEngine.displayPlaying
        loadArtIfNeeded(track)

        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                .putExtra(EXTRA_OPEN_PLAYER, true),
            pendingFlags()
        )

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder
            .setSmallIcon(Icon.createWithBitmap(noteIcon()))
            .setContentTitle(track?.title ?: "My Share Music")
            .setContentText(track?.artist ?: "")
            .setSubText("My Share")
            .setContentIntent(openIntent)
            .setDeleteIntent(actionIntent(ACTION_STOP, 14))
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            // Bold Coral (mockup v2 style 3): coral accent and,
            // where the system allows, a colourised card. The
            // gradient itself can only live in the album art —
            // MediaStyle background/layout belong to the system.
            .setColor(Color.parseColor("#E86A4E"))
        if (Build.VERSION.SDK_INT >= 26) {
            builder.setColorized(true)
        }
        (artBitmap ?: boldCoralArt()).let {
            builder.setLargeIcon(it)
        }

        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithBitmap(transportIcon("prev")),
                "Previous",
                actionIntent(ACTION_PREV, 11)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithBitmap(
                    transportIcon(if (playing) "pause" else "play")
                ),
                if (playing) "Pause" else "Play",
                actionIntent(ACTION_TOGGLE, 12)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithBitmap(transportIcon("next")),
                "Next",
                actionIntent(ACTION_NEXT, 13)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithBitmap(transportIcon("stop")),
                "Stop",
                actionIntent(ACTION_STOP, 14)
            ).build()
        )

        val style = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        session?.sessionToken?.let { style.setMediaSession(it) }
        builder.setStyle(style)
        return builder.build()
    }

    // Album art for the large icon / session, loaded off the
    // UI thread and cached per track; re-posts when ready.
    private fun loadArtIfNeeded(track: Track?) {
        if (track == null || artForUri == track.item.uri) return
        artForUri = track.item.uri
        artBitmap = null
        val uri = track.item.uri
        val albumId = track.albumId
        Thread {
            var bmp: Bitmap? = null
            try {
                if (albumId > 0) {
                    val artUri = Uri.parse(
                        "content://media/external/audio/albumart/" +
                            albumId
                    )
                    contentResolver.openInputStream(artUri)?.use {
                        bmp = BitmapFactory.decodeStream(it)
                    }
                }
            } catch (_: Exception) {
            }
            if (bmp == null) {
                try {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(this, uri)
                    val bytes = mmr.embeddedPicture
                    if (bytes != null) {
                        bmp = BitmapFactory.decodeByteArray(
                            bytes, 0, bytes.size
                        )
                    }
                    mmr.release()
                } catch (_: Exception) {
                }
            }
            val loaded = bmp
            if (loaded != null) {
                Handler(Looper.getMainLooper()).post {
                    if (artForUri == uri) {
                        artBitmap = loaded
                        refresh()
                    }
                }
            }
        }.start()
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
                CHANNEL_ID,
                "Music player",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description =
                    "Playback controls for the song now playing"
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
        this,
        code,
        Intent(this, MediaNotificationService::class.java)
            .setAction(action),
        pendingFlags()
    )

    companion object {
        private const val CHANNEL_ID = "music"
        private const val NOTIFICATION_ID = 42
        const val ACTION_TOGGLE =
            "com.habibitservice.myshare.MUSIC_TOGGLE"
        const val ACTION_NEXT =
            "com.habibitservice.myshare.MUSIC_NEXT"
        const val ACTION_PREV =
            "com.habibitservice.myshare.MUSIC_PREV"
        const val ACTION_STOP =
            "com.habibitservice.myshare.MUSIC_STOP"
        private const val ACTION_REFRESH =
            "com.habibitservice.myshare.MUSIC_REFRESH"
        // MainActivity extra: notification tap should open the
        // Now Playing screen.
        const val EXTRA_OPEN_PLAYER = "open_audio_player"

        @Volatile
        private var instance: MediaNotificationService? = null

        // Called from notifyAudioChange() on every playback
        // state change. Starts the service when a track is
        // loaded, refreshes it in place when already running,
        // stops it when playback was released.
        fun sync(context: Context?) {
            val ctx = context ?: return
            if (AudioEngine.current == null ||
                AudioEngine.player == null
            ) {
                instance?.refresh()
                try {
                    ctx.stopService(
                        Intent(
                            ctx,
                            MediaNotificationService::class.java
                        )
                    )
                } catch (_: Exception) {
                }
                return
            }
            val running = instance
            if (running != null) {
                running.refresh()
                return
            }
            try {
                val intent = Intent(
                    ctx, MediaNotificationService::class.java
                ).setAction(ACTION_REFRESH)
                if (Build.VERSION.SDK_INT >= 26) {
                    ctx.startForegroundService(intent)
                } else {
                    ctx.startService(intent)
                }
            } catch (_: Exception) {
                // Background-start restriction; playback
                // continues, next state change retries.
            }
        }

        // Position-only refresh (double-tap seek).
        fun refreshFromEngine() {
            instance?.refresh()
        }
    }
}

// ---------- Drawn notification icons (no emoji) ----------

private fun iconCanvas(size: Int = 96): Pair<Bitmap, Canvas> {
    val bmp = Bitmap.createBitmap(
        size, size, Bitmap.Config.ARGB_8888
    )
    return bmp to Canvas(bmp)
}

private fun whitePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    style = Paint.Style.FILL
}

// prev / play / pause / next / stop glyphs, white on
// transparency so the system tints them like other media apps.
internal fun transportIcon(kind: String): Bitmap {
    val (bmp, canvas) = iconCanvas()
    val paint = whitePaint()
    fun triangle(left: Float, top: Float, bottom: Float, right: Float) {
        val path = Path().apply {
            moveTo(left, top)
            lineTo(left, bottom)
            lineTo(right, (top + bottom) / 2f)
            close()
        }
        canvas.drawPath(path, paint)
    }
    fun triangleLeft(
        right: Float, top: Float, bottom: Float, left: Float
    ) {
        val path = Path().apply {
            moveTo(right, top)
            lineTo(right, bottom)
            lineTo(left, (top + bottom) / 2f)
            close()
        }
        canvas.drawPath(path, paint)
    }
    when (kind) {
        "play" -> triangle(30f, 20f, 76f, 78f)
        "pause" -> {
            canvas.drawRect(28f, 20f, 42f, 76f, paint)
            canvas.drawRect(54f, 20f, 68f, 76f, paint)
        }
        "next" -> {
            triangle(22f, 24f, 72f, 62f)
            canvas.drawRect(66f, 24f, 78f, 72f, paint)
        }
        "prev" -> {
            triangleLeft(74f, 24f, 72f, 34f)
            canvas.drawRect(18f, 24f, 30f, 72f, paint)
        }
        else -> { // stop: rounded square
            canvas.drawRoundRect(26f, 26f, 70f, 70f, 8f, 8f, paint)
        }
    }
    return bmp
}

// Small icon: a music note (stem, flag, note head).
private fun noteIcon(): Bitmap {
    val (bmp, canvas) = iconCanvas()
    val paint = whitePaint()
    canvas.drawRect(56f, 14f, 64f, 64f, paint) // stem
    val flag = Path().apply { // flag curving right
        moveTo(56f, 14f)
        quadTo(84f, 20f, 82f, 42f)
        quadTo(72f, 30f, 56f, 30f)
        close()
    }
    canvas.drawPath(flag, paint)
    canvas.save()
    canvas.rotate(-18f, 42f, 68f)
    canvas.drawOval(24f, 56f, 60f, 80f, paint) // note head
    canvas.restore()
    return bmp
}

// Bold Coral fallback art (mockup v2 style 3), shared by the
// notification large icon, lock-screen media controls and the
// home-screen widget: full-bleed coral gradient with a glass
// sheen, inner shadow and a white disc + note. This is where
// the gradient can live — the MediaStyle card background and
// layout are owned by the system and cannot be customised.
private var cachedBoldArt: Bitmap? = null

internal fun boldCoralArt(): Bitmap {
    cachedBoldArt?.let { return it }
    val size = 512
    val (bmp, canvas) = iconCanvas(size)
    val gradient = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(
            0f, 0f, size.toFloat(), size.toFloat(),
            intArrayOf(
                Color.parseColor("#FFB199"),
                Color.parseColor("#F98D73"),
                Color.parseColor("#C85035")
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), gradient)
    // glass sheen across the top
    val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(
            0f, 0f, 0f, size * 0.55f,
            Color.parseColor("#59FFFFFF"),
            Color.TRANSPARENT,
            android.graphics.Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, 0f, size.toFloat(), size * 0.55f, sheen)
    // inner shadow pooling at the bottom
    val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(
            0f, size * 0.55f, 0f, size.toFloat(),
            Color.TRANSPARENT,
            Color.parseColor("#59000000"),
            android.graphics.Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, size * 0.55f, size.toFloat(), size.toFloat(), shade)
    // white glass disc + note
    val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#33FFFFFF")
        style = Paint.Style.FILL
    }
    canvas.drawCircle(256f, 256f, 150f, disc)
    val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E8C47C")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    canvas.drawCircle(256f, 256f, 150f, rim)
    val paint = whitePaint()
    canvas.drawRect(292f, 150f, 312f, 318f, paint)
    val flag = Path().apply {
        moveTo(292f, 150f)
        quadTo(368f, 166f, 362f, 232f)
        quadTo(336f, 196f, 292f, 196f)
        close()
    }
    canvas.drawPath(flag, paint)
    canvas.save()
    canvas.rotate(-18f, 256f, 330f)
    canvas.drawOval(206f, 298f, 306f, 362f, paint)
    canvas.restore()
    cachedBoldArt = bmp
    return bmp
}
