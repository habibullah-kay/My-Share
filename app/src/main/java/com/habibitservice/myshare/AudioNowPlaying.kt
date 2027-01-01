package com.habibitservice.myshare

import android.app.AlertDialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

// Full-screen Now Playing, mockup v9 (2026-12-26, user
// approved "বসাও"): full-screen cover, black-glass shade,
// coral colour, plain reference-style icons (repeat arrow
// with a small gap). Top: chevron · Song | Lyrics · theme
// · ⋮. Right rail: heart / EQ / playlist. Seek line with
// the time pill riding on it, 10-second buttons either
// side. Bottom: shuffle · prev · big white round
// play-pause · next · repeat. Every button works; speed,
// sleep, A-B, crossfade etc. stay in the ⋮ menu, share
// stays there as "Send with My Share".

internal fun MainActivity.showAudioPlayer() {
    intent?.removeExtra(
        MediaNotificationService.EXTRA_OPEN_PLAYER
    )
    clearRefs()
    val track = AudioEngine.current
    if (track == null) {
        showAudioList()
        return
    }
    PlayerFeatures.load(this)
    val prefs = getSharedPreferences("settings", 0)
    // Buttons referenced inside their own click handlers.
    lateinit var themeBtn: PlayerGlyphView
    lateinit var menuBtn: PlayerGlyphView
    lateinit var eqBtn: PlayerGlyphView
    lateinit var playlistBtn: PlayerGlyphView
    lateinit var back10: PlayerGlyphView
    lateinit var forward10: PlayerGlyphView
    lateinit var shuffleBtn: PlayerGlyphView
    lateinit var prevBtn: PlayerGlyphView
    lateinit var nextBtn: PlayerGlyphView
    lateinit var repeatBtn: PlayerGlyphView

    val root = FrameLayout(this).apply {
        setBackgroundColor(Color.BLACK)
    }
    // Full-screen cover; coral ground until art loads.
    val cover = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = gradient("#8A3B28", "#2A140E", 0)
    }
    root.addView(cover, FrameLayout.LayoutParams(-1, -1))
    // No-art cover from the mockup (coral circles + disc).
    val noArt = NoArtCoverView(this)
    root.addView(noArt, FrameLayout.LayoutParams(-1, -1))
    // Black-glass shade + diagonal shine over the cover.
    val glass = BlackGlassView(this).apply {
        style = prefs.getInt("playerGlass", 0).coerceIn(0, 2)
    }
    root.addView(glass, FrameLayout.LayoutParams(-1, -1))

    // Lyrics sheet over the cover's middle; hidden until
    // the Lyrics tab is tapped.
    val lyricsText = tv("", 17f, "#FFFFFF").apply {
        setLineSpacing(dp(6).toFloat(), 1f)
        setPadding(dp(28), dp(8), dp(28), dp(24))
    }
    val lyricsScroll = ScrollView(this).apply {
        visibility = View.GONE
        isVerticalScrollBarEnabled = false
        addView(
            lyricsText,
            FrameLayout.LayoutParams(-1, -2)
        )
    }
    root.addView(
        lyricsScroll,
        FrameLayout.LayoutParams(-1, -1).apply {
            topMargin = dp(92)
            bottomMargin = dp(334)
        }
    )

    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(16), dp(24), dp(26))
    }
    root.addView(content, FrameLayout.LayoutParams(-1, -1))

    // ---- Top bar: chevron · Song | Lyrics · theme · ⋮ ----
    val topBar = FrameLayout(this)
    val chevron = playerGlyphButton(
        this, PlayerGlyph.CHEVRON_DOWN, 44, 9,
        description = "Back"
    ) { animExit(root) { showAudioList() } }
    topBar.addView(
        chevron,
        FrameLayout.LayoutParams(dp(44), dp(44)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
    )
    val songTab = tv("Song", 19f, "#FFFFFF", true).apply {
        isClickable = true
        contentDescription = "Song"
        setPadding(dp(6), dp(8), dp(2), dp(8))
    }
    val tabDivider = tv("|", 17f, "#8A766C").apply {
        setPadding(dp(4), dp(8), dp(4), dp(8))
    }
    val lyricsTab = tv("Lyrics", 19f, "#B8A79E").apply {
        isClickable = true
        contentDescription = "Lyrics"
        setPadding(dp(2), dp(8), dp(6), dp(8))
    }
    // Grey check badge: shown only when this file really
    // has embedded lyrics.
    val lyricsBadge = PlayerGlyphView(
        this, PlayerGlyph.CHECK_BADGE, "#9A8B82"
    ).apply {
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            .apply { leftMargin = dp(2) }
    }
    val tabRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(songTab)
        addView(tabDivider)
        addView(lyricsTab)
        addView(lyricsBadge)
    }
    topBar.addView(
        tabRow,
        FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER
        }
    )
    themeBtn = playerGlyphButton(
        this, PlayerGlyph.THEME, 44, 10,
        description = "Player theme"
    ) {
        animPress(themeBtn)
        glass.style = (glass.style + 1) % 3
        prefs.edit().putInt("playerGlass", glass.style).apply()
        Toast.makeText(
            this,
            when (glass.style) {
                1 -> "Coral glass"
                2 -> "Clear cover"
                else -> "Black glass"
            },
            Toast.LENGTH_SHORT
        ).show()
    }
    menuBtn = playerGlyphButton(
        this, PlayerGlyph.DOTS, 44, 14,
        description = "More options"
    ) {
        animPress(menuBtn)
        showAudioPlayerMenu()
    }
    val topRight = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(themeBtn)
        addView(menuBtn)
    }
    topBar.addView(
        topRight,
        FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
    )
    content.addView(
        topBar,
        LinearLayout.LayoutParams(-1, dp(48))
    )

    content.addView(
        View(this), LinearLayout.LayoutParams(0, 0, 1f)
    )

    // ---- Title/artist left, heart/EQ/playlist rail right ----
    val title = tv(track.title, 30f, "#FFFFFF", true).apply {
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    val artist = tv(track.artist, 16f, "#C9B8AE").apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(0, dp(5), 0, 0)
    }
    val titleCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.BOTTOM
        setPadding(0, 0, dp(12), dp(4))
        addView(title)
        addView(artist)
    }
    lateinit var heartBtn: PlayerGlyphView
    heartBtn = playerGlyphButton(
        this, PlayerGlyph.HEART, 46, 8,
        description = "Favourite"
    ) {
        val cur = AudioEngine.current ?: return@playerGlyphButton
        val added = toggleFavorite(this, cur)
        animTogglePop(heartBtn)
        refreshHeart(heartBtn, cur)
        Toast.makeText(
            this,
            if (added) {
                "Added to favorites"
            } else {
                "Removed from favorites"
            },
            Toast.LENGTH_SHORT
        ).show()
    }
    eqBtn = playerGlyphButton(
        this, PlayerGlyph.EQ, 46, 10,
        description = "Equalizer"
    ) {
        animPress(eqBtn)
        val names = arrayOf("Flat", "Bass", "Treble", "Vocal")
        AlertDialog.Builder(this)
            .setTitle("Equalizer")
            .setSingleChoiceItems(
                names, PlayerFeatures.eqPreset
            ) { dialog, which ->
                PlayerFeatures.eqPreset = which
                PlayerFeatures.save(this)
                AudioEngine.player?.let { attachAudioFx(it) }
                Toast.makeText(
                    this, "Equalizer: ${names[which]}",
                    Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
            }
            .create().also { animShowDialog(it) }
    }
    playlistBtn = playerGlyphButton(
        this, PlayerGlyph.PLAYLIST, 46, 10,
        description = "Playlist"
    ) {
        animPress(playlistBtn)
        showQueueDialog()
    }
    val rail = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END
        addView(heartBtn)
        addView(
            eqBtn,
            LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                topMargin = dp(6)
            }
        )
        addView(
            playlistBtn,
            LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                topMargin = dp(6)
            }
        )
    }
    val titleRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM
        addView(
            titleCol,
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        addView(rail)
    }
    content.addView(titleRow)

    // ---- Seek: -10s · pill line · +10s ----
    val seekPill = SeekPillView(this).apply {
        label = "0:00/" +
            durationText(track.durationMs).ifEmpty { "0:00" }
    }
    fun playerDuration(): Int = try {
        AudioEngine.player?.duration ?: 0
    } catch (e: Exception) {
        CrashLog.note(
            this, "player duration: ${e.javaClass.simpleName}"
        )
        0
    }
    fun pillLabel(posMs: Int, durMs: Int): String =
        durationText(posMs.toLong()).ifEmpty { "0:00" } +
            "/" + durationText(durMs.toLong()).ifEmpty { "0:00" }
    fun seekBy(delta: Int) {
        audioSeekBy(delta)
        val dur = playerDuration()
        if (dur > 0) {
            val pos = try {
                AudioEngine.player?.currentPosition ?: 0
            } catch (e: Exception) {
                CrashLog.note(
                    this,
                    "player position: ${e.javaClass.simpleName}"
                )
                0
            }
            seekPill.fraction = pos.toFloat() / dur
            seekPill.label = pillLabel(pos, dur)
        }
    }
    seekPill.onScrub = { fraction ->
        val dur = playerDuration()
        if (dur > 0) {
            seekPill.label =
                pillLabel((dur * fraction).toInt(), dur)
        }
    }
    seekPill.onSeek = { fraction ->
        val dur = playerDuration()
        if (dur > 0) {
            try {
                val target = (dur * fraction).toInt()
                    .coerceIn(0, maxOf(0, dur - 1000))
                AudioEngine.player?.seekTo(target)
                AudioEngine.pausedPositionMs = target
                if (AudioEngine.state ==
                    AudioEngine.STATE_COMPLETED
                ) {
                    AudioEngine.state = AudioEngine.STATE_PAUSED
                    notifyAudioChange()
                }
                seekPill.label = pillLabel(target, dur)
            } catch (e: Exception) {
                CrashLog.note(
                    this,
                    "seek failed: ${e.javaClass.simpleName} " +
                        "${e.message}"
                )
            }
        }
    }
    back10 = playerGlyphButton(
        this, PlayerGlyph.REPLAY10, 46, 7,
        description = "Back 10 seconds"
    ) {
        animPress(back10)
        seekBy(-10_000)
    }
    forward10 = playerGlyphButton(
        this, PlayerGlyph.FORWARD10, 46, 7,
        description = "Forward 10 seconds"
    ) {
        animPress(forward10)
        seekBy(10_000)
    }
    val seekRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(back10)
        addView(
            seekPill,
            LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                leftMargin = dp(6)
                rightMargin = dp(6)
            }
        )
        addView(forward10)
    }
    content.addView(
        seekRow,
        LinearLayout.LayoutParams(-1, dp(46)).apply {
            topMargin = dp(14)
        }
    )

    // ---- Controls: shuffle · prev · play · next · repeat ----
    shuffleBtn = playerGlyphButton(
        this, PlayerGlyph.SHUFFLE, 52, 13,
        description = "Shuffle"
    ) {
        AudioEngine.shuffle = !AudioEngine.shuffle
        animTogglePop(shuffleBtn)
        notifyAudioChange()
        Toast.makeText(
            this,
            if (AudioEngine.shuffle) {
                "Shuffle on"
            } else {
                "Shuffle off"
            },
            Toast.LENGTH_SHORT
        ).show()
    }
    prevBtn = playerGlyphButton(
        this, PlayerGlyph.PREV, 52, 14,
        description = "Previous song"
    ) {
        animSlidePress(prevBtn, -1)
        audioPrevTrack(this)
    }
    val playGlyph = PlayerGlyphView(
        this, PlayerGlyph.PAUSE, "#2A140E"
    ).apply {
        setPadding(dp(23), dp(23), dp(23), dp(23))
        isClickable = false
        isFocusable = false
    }
    val playBtn = FrameLayout(this).apply {
        background = solid("#FFFFFF", 999)
        elevation = dp(10).toFloat()
        isClickable = true
        isFocusable = true
        contentDescription = "Play or pause"
        addView(playGlyph, FrameLayout.LayoutParams(-1, -1))
        setOnClickListener {
            // Icon swap in refreshPlayer is the only
            // animation; nothing else on screen moves.
            audioTogglePlay(this@showAudioPlayer)
        }
    }
    nextBtn = playerGlyphButton(
        this, PlayerGlyph.NEXT, 52, 14,
        description = "Next song"
    ) {
        animSlidePress(nextBtn, 1)
        audioNextTrack(this)
    }
    repeatBtn = playerGlyphButton(
        this, PlayerGlyph.REPEAT, 52, 11,
        description = "Repeat"
    ) {
        animTogglePop(repeatBtn, spin = true)
        AudioEngine.repeatMode = (AudioEngine.repeatMode + 1) % 3
        notifyAudioChange()
        Toast.makeText(
            this,
            when (AudioEngine.repeatMode) {
                1 -> "Repeat all"
                2 -> "Repeat this song"
                else -> "Repeat off"
            },
            Toast.LENGTH_SHORT
        ).show()
    }
    fun centred(btn: View): FrameLayout =
        FrameLayout(this).apply {
            addView(
                btn,
                FrameLayout.LayoutParams(dp(52), dp(52)).apply {
                    gravity = Gravity.CENTER
                }
            )
        }
    val controls = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(centred(shuffleBtn), LinearLayout.LayoutParams(0, dp(80), 1f))
        addView(centred(prevBtn), LinearLayout.LayoutParams(0, dp(80), 1f))
        addView(
            playBtn,
            LinearLayout.LayoutParams(dp(80), dp(80)).apply {
                leftMargin = dp(6)
                rightMargin = dp(6)
            }
        )
        addView(centred(nextBtn), LinearLayout.LayoutParams(0, dp(80), 1f))
        addView(centred(repeatBtn), LinearLayout.LayoutParams(0, dp(80), 1f))
    }
    content.addView(
        controls,
        LinearLayout.LayoutParams(-1, dp(80)).apply {
            topMargin = dp(16)
        }
    )

    // ---- Song | Lyrics switch ----
    var showingLyrics = false
    fun setLyricsTab(show: Boolean) {
        showingLyrics = show
        songTab.setTextColor(
            Color.parseColor(if (show) "#B8A79E" else "#FFFFFF")
        )
        songTab.setTypeface(
            songTab.typeface,
            if (show) {
                android.graphics.Typeface.NORMAL
            } else {
                android.graphics.Typeface.BOLD
            }
        )
        lyricsTab.setTextColor(
            Color.parseColor(if (show) "#FFFFFF" else "#B8A79E")
        )
        lyricsTab.setTypeface(
            lyricsTab.typeface,
            if (show) {
                android.graphics.Typeface.BOLD
            } else {
                android.graphics.Typeface.NORMAL
            }
        )
        lyricsScroll.animate().cancel()
        if (show) {
            lyricsScroll.visibility = View.VISIBLE
            lyricsScroll.alpha = 0f
            lyricsScroll.animate().alpha(1f)
                .setDuration(220).start()
        } else {
            lyricsScroll.animate().alpha(0f)
                .setDuration(180)
                .withEndAction {
                    if (!showingLyrics) {
                        lyricsScroll.visibility = View.GONE
                    }
                }.start()
        }
    }
    songTab.setOnClickListener { setLyricsTab(false) }
    lyricsTab.setOnClickListener { setLyricsTab(true) }

    // ---- Gestures: double-tap ±10s, swipe volume (round
    // centre indicator), long-press 2x. Buttons win their
    // own touches; empty cover area takes the gestures. ----
    val levelIndicator = LevelIndicator(this, root)
    var swipeStartVolume = 0f
    DoubleTapSeek(
        this, root, onSeek = { seekBy(it) },
        onSwipeStart = {
            swipeStartVolume = volumeFraction(this)
        },
        onSwipeMove = { dy ->
            val f = (swipeStartVolume + dy * 1.2f)
                .coerceIn(0f, 1f)
            setVolumeFraction(this, f)
            levelIndicator.show(
                if (f <= 0f) AppIcon.VOLUME_OFF
                else AppIcon.VOLUME, f, 1
            )
        },
        onSwipeEnd = { levelIndicator.hideSoon() },
        onLongPressStart = {
            applySpeed(AudioEngine.player, 2f)
            levelIndicator.show(AppIcon.PLAY, 0.5f, 1)
        },
        onLongPressEnd = {
            applySpeed(AudioEngine.player, PlayerFeatures.speed)
            levelIndicator.hideSoon()
        }
    ).installOn(root)

    val coverLoader = AudioCoverLoader(
        this, pool, cover, noArt,
        lyricsBadge, lyricsText, lyricsScroll
    )

    // ---- Refresh: button state always matches playback ----
    fun syncPlayGlyph(animate: Boolean) {
        val want = if (AudioEngine.displayPlaying) {
            PlayerGlyph.PAUSE
        } else {
            PlayerGlyph.PLAY
        }
        if (playGlyph.glyph == want) return
        if (!animate) {
            playBtn.animate().cancel()
            playGlyph.setGlyph(want)
            playBtn.scaleX = 1f
            playBtn.scaleY = 1f
            playBtn.alpha = 1f
            return
        }
        playBtn.tag = want
        playBtn.animate().cancel()
        playBtn.animate().scaleX(0.86f).scaleY(0.86f)
            .alpha(0.55f).setDuration(90)
            .withEndAction {
                if (playBtn.tag != want) return@withEndAction
                playGlyph.setGlyph(want)
                playBtn.animate().scaleX(1f).scaleY(1f)
                    .alpha(1f).setDuration(180).start()
            }.start()
    }

    var shownUri: String? = null
    fun refreshPlayer() {
        val cur = AudioEngine.current ?: return
        val uri = cur.item.uri.toString()
        if (shownUri != null && shownUri != uri) {
            seekPill.fraction = 0f
        }
        shownUri = uri
        animTextSwap(title, cur.title)
        animTextSwap(artist, cur.artist)
        syncPlayGlyph(animate = true)
        shuffleBtn.setGlyphColor(
            if (AudioEngine.shuffle) "#FFFFFF" else "#9A8478"
        )
        repeatBtn.setGlyph(
            if (AudioEngine.repeatMode == 2) {
                PlayerGlyph.REPEAT_ONE
            } else {
                PlayerGlyph.REPEAT
            },
            if (AudioEngine.repeatMode > 0) {
                "#FFFFFF"
            } else {
                "#9A8478"
            }
        )
        refreshHeart(heartBtn, cur)
        coverLoader.loadArt(cur)
        coverLoader.loadLyrics(cur)
    }

    AudioEngine.onChange = {
        runOnUiThread {
            if (screen == "audioPlayer") refreshPlayer()
        }
    }

    val handler = Handler(Looper.getMainLooper())
    val ticker = object : Runnable {
        override fun run() {
            if (screen != "audioPlayer") return
            // Button must always match real playback, even
            // if a state change arrived without a refresh
            // (the preview30 autoplay icon bug).
            syncPlayGlyph(animate = false)
            try {
                val mp = AudioEngine.player
                if (mp != null && !seekPill.scrubbing) {
                    val dur = mp.duration
                    val pos = mp.currentPosition
                    if (dur > 0) {
                        seekPill.fraction =
                            pos.toFloat() / dur
                        seekPill.label = pillLabel(pos, dur)
                    }
                }
            } catch (e: Exception) {
                CrashLog.note(
                    this@showAudioPlayer,
                    "player ticker: ${e.javaClass.simpleName}"
                )
            }
            handler.postDelayed(this, 500)
        }
    }
    handler.post(ticker)

    setScreen("audioPlayer", root)
    applyStatus()
    refreshPlayer()
    animEnter(topBar, titleRow, seekRow, controls)
}

// Heart state: red filled when favourite, white outline
// when not.
private fun MainActivity.refreshHeart(
    heartBtn: PlayerGlyphView,
    track: Track
) {
    val favourite = isFavorite(this, track)
    heartBtn.filled = favourite
    heartBtn.setGlyphColor(
        if (favourite) "#FF3B30" else "#FFFFFF"
    )
}

