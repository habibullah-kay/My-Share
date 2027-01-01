package com.habibitservice.myshare

import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Toast
import android.widget.VideoView

// Full-screen video player (2026-12-20): black, top bar,
// centre video, seek, Glass Orb controls, double-tap ±10s,
// Fit/Full, mute, Send, immersive fullscreen.

internal fun MainActivity.playVideoItem(item: Item) {
    VideoState.from = "files"
    showVideoPlayer(item)
}

internal fun MainActivity.showVideoPlayer(item: Item) {
    clearRefs()
    // Music and video should not fight for the speaker.
    try {
        if (AudioEngine.isPlaying) {
            AudioEngine.player?.pause()
            notifyAudioChange()
        }
    } catch (_: Exception) {
    }
    VideoState.muted = false
    VideoState.item = item

    val root = FrameLayout(this).apply {
        setBackgroundColor(Color.BLACK)
    }
    val stage = FrameLayout(this).apply {
        setBackgroundColor(Color.BLACK)
    }
    root.addView(stage, FrameLayout.LayoutParams(-1, -1))
    val video = VideoView(this)
    stage.addView(
        video,
        FrameLayout.LayoutParams(-1, -1).apply {
            gravity = Gravity.CENTER
        }
    )

    // Fit vs Full (crop-fill), remembered.
    var fillScreen = prefs.getBoolean("videoFillScreen", false)
    var videoW = 0
    var videoH = 0
    fun applyVideoScale() {
        if (videoW <= 0 || videoH <= 0) return
        val sw = stage.width
        val sh = stage.height
        if (sw <= 0 || sh <= 0) return
        val scaleX = sw.toFloat() / videoW
        val scaleY = sh.toFloat() / videoH
        val scale = if (fillScreen) {
            maxOf(scaleX, scaleY)
        } else {
            minOf(scaleX, scaleY)
        }
        val w = (videoW * scale).toInt().coerceAtLeast(1)
        val h = (videoH * scale).toInt().coerceAtLeast(1)
        val lp = video.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            lp.gravity = Gravity.CENTER
            video.layoutParams = lp
        }
    }
    stage.addOnLayoutChangeListener {
            _, left, top, right, bottom,
            oldLeft, oldTop, oldRight, oldBottom ->
        if (right - left != oldRight - oldLeft ||
            bottom - top != oldBottom - oldTop
        ) {
            applyVideoScale()
        }
    }

    // Pinch zoom + pan (double-tap resets when zoomed).
    var zoom = 1f
    var panX = 0f
    var panY = 0f
    fun applyZoom() {
        val maxPanX = stage.width * (zoom - 1f) / 2f
        val maxPanY = stage.height * (zoom - 1f) / 2f
        panX = panX.coerceIn(-maxPanX, maxPanX)
        panY = panY.coerceIn(-maxPanY, maxPanY)
        video.scaleX = zoom
        video.scaleY = zoom
        video.translationX = panX
        video.translationY = panY
    }
    fun resetZoom(animate: Boolean) {
        zoom = 1f; panX = 0f; panY = 0f
        if (animate) {
            video.animate().scaleX(1f).scaleY(1f)
                .translationX(0f).translationY(0f)
                .setDuration(220).start()
        } else {
            applyZoom()
        }
    }

    var playlist: List<Entry> = emptyList()
    var playlistIndex = -1
    fun playEntry(e: Entry) {
        try {
            video.stopPlayback()
        } catch (_: Exception) {
        }
        showVideoPlayer(e.item)
    }
    fun playNeighbour(delta: Int) {
        val target = playlistIndex + delta
        if (target in playlist.indices) {
            playEntry(playlist[target])
        } else {
            Toast.makeText(
                this,
                if (delta < 0) "No previous video"
                else "No next video",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val topBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(12), dp(10), dp(26))
        background = gradient("#80000000", "#00000000", 0)
    }
    val backBtn = appIconView(
        this, AppIcon.CHEVRON_LEFT, 44, "#FFFFFF", insetDp = 5
    ).apply {
        isClickable = true
        setOnClickListener {
            animPress(this)
            animExit(root) { handleBack() }
        }
    }
    topBar.addView(backBtn)
    topBar.addView(
        tv(item.name, 16f, "#FFFFFF", true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setPadding(dp(6), 0, dp(6), 0)
        },
        LinearLayout.LayoutParams(0, -2, 1f)
    )
    val menuBtn = appIconView(
        this, AppIcon.DOTS, 44, "#FFFFFF", insetDp = 5
    ).apply { isClickable = true }
    topBar.addView(menuBtn)
    root.addView(
        topBar,
        FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.TOP
        }
    )

    val centrePlay = appIconView(
        this, AppIcon.PLAY, 84, "#FFFFFF", insetDp = 6
    ).apply {
        isClickable = true
        visibility = View.GONE
    }
    root.addView(
        centrePlay,
        FrameLayout.LayoutParams(dp(84), dp(84)).apply {
            gravity = Gravity.CENTER
        }
    )

    val bottomBar = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(30), dp(18), dp(14))
        background = gradient("#00000000", "#80000000", 0)
    }
    val seekRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val timeNow = tv("0:00", 13f, "#FFFFFF")
    val timeTotal = tv("0:00", 13f, "#FFFFFF")
    val seek = SeekBar(this).apply {
        max = 1000
        progressTintList = android.content.res.ColorStateList
            .valueOf(Color.WHITE)
        progressBackgroundTintList =
            android.content.res.ColorStateList
                .valueOf(Color.parseColor("#66FFFFFF"))
        thumbTintList = android.content.res.ColorStateList
            .valueOf(Color.WHITE)
        setPadding(dp(10), dp(10), dp(10), dp(10))
    }
    seekRow.addView(timeNow)
    seekRow.addView(seek, LinearLayout.LayoutParams(0, -2, 1f))
    seekRow.addView(timeTotal)
    bottomBar.addView(seekRow)

    val controls = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, 0)
    }
    fun control(
        icon: AppIcon, size: Int, action: () -> Unit
    ): AppIconView = appIconView(
        this, icon, 48, "#FFFFFF",
        insetDp = (48 - size - 12) / 2
    ).apply {
        isClickable = true
        setOnClickListener { animPress(this); action() }
    }

    val playlistSheet = buildVideoPlaylistSheet(
        root, { playlist }, { playlistIndex },
        { playEntry(it) }
    )
    val sheet = playlistSheet.sheet
    fun renderPlaylist() = playlistSheet.render()

    val subtitleBtn = control(AppIcon.SUBTITLE, 27) {
        showVideoSubtitles()
    }
    val eqBtn = control(AppIcon.EQUALIZER, 25) {
        showVideoEqualizer()
    }
    val prevBtn = control(AppIcon.PREV, 28) {
        playNeighbour(-1)
    }
    val playBtn = appIconView(
        this, AppIcon.PAUSE, 56, "#FFFFFF", insetDp = 4
    ).apply { isClickable = true }
    val nextBtn = control(AppIcon.NEXT, 28) {
        playNeighbour(1)
    }
    val rotateBtn = control(AppIcon.ROTATE_SCREEN, 25) {
        toggleVideoFullscreen()
    }
    val playlistBtn = control(AppIcon.PLAYLIST, 26) {
        if (sheet.visibility == View.VISIBLE) {
            animSheet(sheet, false)
        } else {
            renderPlaylist()
            animSheet(sheet, true)
        }
    }
    subtitleBtn.setOnClickListener {
        animTogglePop(subtitleBtn); showVideoSubtitles()
    }
    eqBtn.setOnClickListener {
        animTogglePop(eqBtn); showVideoEqualizer()
    }
    prevBtn.setOnClickListener {
        animSlidePress(prevBtn, -1); playNeighbour(-1)
    }
    nextBtn.setOnClickListener {
        animSlidePress(nextBtn, 1); playNeighbour(1)
    }
    rotateBtn.setOnClickListener {
        animTogglePop(rotateBtn, spin = true)
        toggleVideoFullscreen()
    }
    playlistBtn.setOnClickListener {
        animTogglePop(playlistBtn)
        if (sheet.visibility == View.VISIBLE) {
            animSheet(sheet, false)
        } else {
            renderPlaylist()
            animSheet(sheet, true)
        }
    }
    controls.addView(subtitleBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
    controls.addView(eqBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
    controls.addView(prevBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
    controls.addView(playBtn, LinearLayout.LayoutParams(dp(56), dp(56)))
    controls.addView(nextBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
    controls.addView(rotateBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
    controls.addView(playlistBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
    bottomBar.addView(controls)
    root.addView(
        bottomBar,
        FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM
        }
    )
    // Sheet must sit above the bottom bar.
    sheet.bringToFront()

    fun refreshPlayIcon() {
        val playing = try {
            video.isPlaying
        } catch (_: Exception) {
            false
        }
        animIconSwap(
            playBtn,
            if (playing) AppIcon.PAUSE else AppIcon.PLAY
        )
        centrePlay.setIcon(
            if (playing) AppIcon.PAUSE else AppIcon.PLAY
        )
        // Centre icon only when paused; no flash pop
        // over the whole video on every play press.
        if (playing) {
            centrePlay.animate().cancel()
            centrePlay.visibility = View.GONE
        } else {
            animCentrePop(centrePlay, stay = true)
        }
    }
    fun togglePlay() {
        try {
            if (video.isPlaying) video.pause() else video.start()
        } catch (_: Exception) {
        }
        refreshPlayIcon()
    }
    centrePlay.setOnClickListener { togglePlay() }
    playBtn.setOnClickListener { togglePlay() }
    var barsVisible = true
    val barsHandler = Handler(Looper.getMainLooper())
    var barsRunnable: Runnable? = null
    fun scheduleBarsHide() {
        barsRunnable?.let { barsHandler.removeCallbacks(it) }
        val r = Runnable {
            if (screen == "videoPlayer" && barsVisible &&
                sheet.visibility != View.VISIBLE &&
                try { video.isPlaying } catch (_: Exception) {
                    false
                }
            ) {
                barsVisible = false
                animBar(topBar, false, fromTop = true)
                animBar(bottomBar, false, fromTop = false)
            }
        }
        barsRunnable = r
        barsHandler.postDelayed(r, 3500)
    }
    fun toggleBars() {
        barsVisible = !barsVisible
        animBar(topBar, barsVisible, fromTop = true)
        animBar(bottomBar, barsVisible, fromTop = false)
        if (barsVisible) scheduleBarsHide()
    }
    val levelIndicator = LevelIndicator(this, root)
    var swipeSide = 1
    var swipeStartLevel = 0f
    DoubleTapSeek(
        this,
        stage,
        onSeek = { delta ->
            try {
                val dur = video.duration
                if (dur > 0) {
                    val target = (video.currentPosition + delta)
                        .coerceIn(0, dur)
                    video.seekTo(target)
                    animSeekTo(seek, target * 1000 / dur)
                    timeNow.text = durationText(target.toLong())
                }
            } catch (_: Exception) {
            }
        },
        onSingleTap = {
            if (sheet.visibility == View.VISIBLE) {
                animSheet(sheet, false)
            } else {
                toggleBars()
            }
        },
        onSwipeStart = { x ->
            swipeSide = if (x < stage.width / 2f) -1 else 1
            swipeStartLevel = if (swipeSide < 0) {
                brightnessFraction(this)
            } else {
                volumeFraction(this)
            }
        },
        onSwipeMove = { dy ->
            val f = (swipeStartLevel + dy * 1.2f)
                .coerceIn(0f, 1f)
            if (swipeSide < 0) {
                setBrightnessFraction(this, f)
                levelIndicator.show(AppIcon.BRIGHTNESS, f, -1)
            } else {
                setVolumeFraction(this, f)
                levelIndicator.show(
                    if (f <= 0f) AppIcon.VOLUME_OFF
                    else AppIcon.VOLUME, f, 1
                )
            }
        },
        onSwipeEnd = { levelIndicator.hideSoon() },
        onLongPressStart = {
            applySpeed(VideoState.player, 2f)
            levelIndicator.show(AppIcon.PLAY, 0.5f, 1)
        },
        onLongPressEnd = {
            applySpeed(VideoState.player, PlayerFeatures.speed)
            levelIndicator.hideSoon()
        },
        onPinch = { factor ->
            zoom = (zoom * factor).coerceIn(1f, 4f)
            if (zoom <= 1.01f) {
                zoom = 1f; panX = 0f; panY = 0f
            }
            applyZoom()
        },
        onPan = { dx, dy ->
            panX += dx; panY += dy
            applyZoom()
        },
        isZoomed = { zoom > 1.01f },
        onZoomReset = { resetZoom(animate = true) }
    ).installOn(stage)

    var seeking = false
    seek.setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(
                bar: SeekBar?, progress: Int, fromUser: Boolean
            ) {
                if (fromUser) {
                    val dur = try {
                        video.duration
                    } catch (_: Exception) {
                        0
                    }
                    if (dur > 0) {
                        timeNow.text =
                            durationText(dur * progress / 1000L)
                    }
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                seeking = true
                bar?.animate()?.scaleY(1.6f)
                    ?.setDuration(160)?.start()
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                seeking = false
                bar?.animate()?.scaleY(1f)
                    ?.setDuration(180)?.start()
                scheduleBarsHide()
                val dur = try {
                    video.duration
                } catch (_: Exception) {
                    0
                }
                if (dur > 0 && bar != null) {
                    try {
                        video.seekTo(dur * bar.progress / 1000)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    )

    // ⋮ menu: Send, Fit/Full, Mute, Full screen.
    menuBtn.setOnClickListener {
        animPress(menuBtn)
        showVideoPlayerMenu(
            item,
            fillScreen = { fillScreen },
            onSend = {
                try {
                    video.pause()
                } catch (_: Exception) {
                }
                exitVideoFullscreen()
                picked.clear()
                picked[item.uri.toString()] = item
                startSending()
            },
            onToggleFill = {
                fillScreen = !fillScreen
                prefs.edit()
                    .putBoolean("videoFillScreen", fillScreen)
                    .apply()
                applyVideoScale()
                resetZoom(animate = false)
                animRotateSettle(stage)
                Toast.makeText(
                    this,
                    if (fillScreen) "Full screen"
                    else "Fit screen",
                    Toast.LENGTH_SHORT
                ).show()
            },
            videoPosition = {
                try {
                    video.currentPosition
                } catch (_: Exception) {
                    0
                }
            }
        )
    }

    fun applyLayout() {
        val landscape = resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        setImmersive(VideoState.fullscreen || landscape)
        animRotateSettle(stage)
        stage.post { applyVideoScale() }
    }
    VideoState.rootView = stage
    VideoState.applyLayout = { applyLayout() }

    VideoState.positionMs = {
        try { video.currentPosition } catch (_: Exception) { 0 }
    }
    VideoState.isPlayingNow = {
        try { video.isPlaying } catch (_: Exception) { false }
    }
    VideoState.pauseNow = {
        try { video.pause() } catch (_: Exception) { }
        refreshPlayIcon()
    }
    video.setOnPreparedListener { mp ->
        VideoState.player = mp
        PlayerFeatures.load(this)
        videoW = mp.videoWidth
        videoH = mp.videoHeight
        applyVideoScale()
        if (VideoState.muted) mp.setVolume(0f, 0f)
        timeTotal.text = durationText(video.duration.toLong())
        // Start FIRST (preview29): tapping a video plays it
        // straight away. Resume seek and speed run after, so
        // nothing ahead of start() can leave it paused.
        startVideoGuarded(video)
        val resumeAt = if (VideoState.resumePositionMs > 0) {
            VideoState.resumePositionMs
        } else {
            prefs.getInt("vresume_" + item.uri.hashCode(), 0)
        }
        if (resumeAt > 5000 &&
            resumeAt < video.duration - 10000
        ) {
            try {
                video.seekTo(resumeAt)
            } catch (e: Exception) {
                CrashLog.note(
                    this, "video resume seek: ${e.message}"
                )
            }
        }
        VideoState.resumePositionMs = 0
        applySpeed(mp, PlayerFeatures.speed)
        refreshPlayIcon()
    }
    video.setOnCompletionListener {
        syncPlayIcon(playBtn, false)
        syncPlayIcon(centrePlay, false)
        animCentrePop(centrePlay, stay = true)
        seek.progress = 1000
    }
    video.setOnErrorListener { _, what, extra ->
        guardVideoError(
            video, what, extra,
            onSpurious = { refreshPlayIcon() },
            onRealError = {
                Toast.makeText(
                    this,
                    "This video could not be played on " +
                        "this phone. Use ⋮ → Send " +
                        "with My Share to send it.",
                    Toast.LENGTH_LONG
                ).show()
                syncPlayIcon(playBtn, false)
                syncPlayIcon(centrePlay, false)
                animCentrePop(centrePlay, stay = true)
            }
        )
        true
    }
    try {
        video.setVideoURI(item.uri)
    } catch (_: Exception) {
        Toast.makeText(
            this, "This video could not be opened",
            Toast.LENGTH_LONG
        ).show()
    }

    val handler = Handler(Looper.getMainLooper())
    val ticker = object : Runnable {
        override fun run() {
            if (screen != "videoPlayer") return
            // Button must always match real playback.
            val playingNow = try {
                video.isPlaying
            } catch (_: Exception) {
                false
            }
            syncPlayIcon(playBtn, playingNow)
            syncPlayIcon(centrePlay, playingNow)
            if (playingNow &&
                centrePlay.visibility == View.VISIBLE
            ) {
                centrePlay.animate().cancel()
                centrePlay.visibility = View.GONE
            }
            try {
                val dur = video.duration
                val pos = video.currentPosition
                if (PlayerFeatures.sleepAtMs > 0 &&
                    System.currentTimeMillis() >=
                    PlayerFeatures.sleepAtMs
                ) {
                    PlayerFeatures.sleepAtMs = 0
                    if (video.isPlaying) {
                        video.pause()
                        refreshPlayIcon()
                    }
                }
                if (PlayerFeatures.abA >= 0 &&
                    PlayerFeatures.abB > PlayerFeatures.abA &&
                    pos >= PlayerFeatures.abB
                ) {
                    video.seekTo(PlayerFeatures.abA)
                }
                prefs.edit().putInt(
                    "vresume_" + item.uri.hashCode(), pos
                ).apply()
                if (dur > 0 && !seeking) {
                    seek.progress = pos * 1000 / dur
                    timeNow.text = durationText(pos.toLong())
                    timeTotal.text = durationText(dur.toLong())
                }
            } catch (_: Exception) {
            }
            handler.postDelayed(this, 500)
        }
    }
    handler.post(ticker)

    setScreen("videoPlayer", root)
    applyStatus()
    applyLayout()
    topBar.alpha = 0f
    topBar.translationY = -70f
    bottomBar.alpha = 0f
    bottomBar.translationY = 70f
    root.post {
        animBar(topBar, true, fromTop = true)
        animBar(bottomBar, true, fromTop = false)
        scheduleBarsHide()
    }

    // Playlist for prev/next + sheet, off the UI thread.
    pool.execute {
        val all = try {
            loadCategory(1)
        } catch (_: Exception) {
            emptyList()
        }
        runOnUiThread {
            if (screen != "videoPlayer") return@runOnUiThread
            playlist = all
            playlistIndex = all.indexOfFirst {
                it.item.uri == item.uri
            }
            if (sheet.visibility == View.VISIBLE) renderPlaylist()
        }
    }
}
