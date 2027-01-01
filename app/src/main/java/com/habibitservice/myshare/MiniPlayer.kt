package com.habibitservice.myshare

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout

// Dark mini-player bar above the bottom nav (confirmed mockup
// mockup-audio-list-v1.png): disc art, title, elapsed/total,
// prev/pause/next. Shown while audio is loaded; tapping the
// bar (not the buttons) opens the full player.

internal fun MainActivity.miniPlayerBar(): View {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = solid("#351A12", 18)
        elevation = dp(6).toFloat()
        setPadding(dp(13), dp(10), dp(10), dp(10))
        isClickable = true
        visibility = View.GONE
        setOnClickListener { showAudioPlayer() }
    }

    val artBox = android.widget.FrameLayout(this).apply {
        background = solid("#2B211E", 999)
    }
    val art = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    roundClip(art, 999)
    artBox.addView(art, android.widget.FrameLayout.LayoutParams(-1, -1))
    val glyph = appIconView(this, AppIcon.MUSIC, 24, "#FFC0AC")
    artBox.addView(
        glyph,
        android.widget.FrameLayout.LayoutParams(dp(24), dp(24)).apply {
            gravity = Gravity.CENTER
        }
    )
    bar.addView(artBox, LinearLayout.LayoutParams(dp(46), dp(46)))

    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), 0, dp(6), 0)
    }
    val title = tv("", 14f, "#FFFFFF", true).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    val times = tv("", 12f, "#FFC0AC", true)
    texts.addView(title)
    texts.addView(times)
    bar.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

    fun btn(icon: AppIcon, size: Int, action: () -> Unit) =
        appIconView(
            this, icon, 40, "#FFFFFF", insetDp = (40 - size) / 2
        ).apply {
            isClickable = true
            setOnClickListener { action() }
        }
    bar.addView(btn(AppIcon.PREV, 24) { audioPrev() })
    val playBtn = btn(AppIcon.PAUSE, 26) { audioTogglePlay(this) }
    bar.addView(playBtn)
    bar.addView(btn(AppIcon.NEXT, 24) { audioNext() })

    val artSpin = android.animation.ObjectAnimator
        .ofFloat(artBox, "rotation", 0f, 360f).apply {
            duration = 9000
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator =
                android.view.animation.LinearInterpolator()
        }

    var artForUri: Uri? = null
    fun refresh() {
        val cur = AudioEngine.current
        if (cur == null || AudioEngine.player == null) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE
        if (AudioEngine.displayPlaying) {
            if (!artSpin.isStarted) artSpin.start()
            else if (artSpin.isPaused) artSpin.resume()
        } else if (artSpin.isStarted && !artSpin.isPaused) {
            artSpin.pause()
        }
        title.text = cur.title
        playBtn.setIcon(
            if (AudioEngine.displayPlaying) {
                AppIcon.PAUSE
            } else {
                AppIcon.PLAY
            }
        )
        try {
            val mp = AudioEngine.player
            val pos = mp?.currentPosition?.toLong() ?: 0L
            val dur = mp?.duration?.toLong() ?: cur.durationMs
            times.text = durationText(pos).ifEmpty { "0:00" } +
                " / " + durationText(dur).ifEmpty { "0:00" }
        } catch (_: Exception) {
        }
        if (artForUri != cur.item.uri) {
            artForUri = cur.item.uri
            art.setImageDrawable(null)
            glyph.visibility = View.VISIBLE
            loadAlbumArt(cur) { bmp ->
                if (artForUri == cur.item.uri && bmp != null) {
                    art.setImageBitmap(bmp)
                    glyph.visibility = View.GONE
                }
            }
        }
    }

    val handler = Handler(Looper.getMainLooper())
    val ticker = object : Runnable {
        override fun run() {
            if (screen != "audioList" && screen != "files") return
            if (intent?.getBooleanExtra(
                    MediaNotificationService.EXTRA_OPEN_PLAYER,
                    false
                ) == true && AudioEngine.current != null
            ) {
                showAudioPlayer()
                return
            }
            refresh()
            handler.postDelayed(this, 500)
        }
    }
    handler.post(ticker)
    refresh()

    val wrap = LinearLayout(this).apply {
        setPadding(dp(20), dp(4), dp(20), dp(10))
        addView(bar, LinearLayout.LayoutParams(-1, -2))
    }
    // Hide the whole wrap (and its padding) when nothing plays.
    val wrapTicker = object : Runnable {
        override fun run() {
            if (screen != "audioList" && screen != "files") return
            wrap.visibility =
                if (bar.visibility == View.VISIBLE) View.VISIBLE
                else View.GONE
            handler.postDelayed(this, 500)
        }
    }
    handler.post(wrapTicker)
    wrap.visibility = bar.visibility
    return wrap
}

// Album art with cache + negative cache (preview9): this
// used to decode the full-size cover, and on a miss open
// the whole song with MediaMetadataRetriever, on EVERY row
// bind — scrolling the audio list re-did it endlessly.
private val albumArtMisses =
    java.util.Collections.synchronizedSet(HashSet<String>())

internal fun MainActivity.loadAlbumArt(
    track: Track,
    done: (android.graphics.Bitmap?) -> Unit
) {
    val key = "album:" + track.albumId + ":" +
        track.item.uri.toString()
    thumbs.get(key)?.let {
        done(it)
        return
    }
    if (key in albumArtMisses) {
        done(null)
        return
    }
    pool.execute {
        var bmp: android.graphics.Bitmap? = null
        try {
            if (track.albumId > 0) {
                val artUri = Uri.parse(
                    "content://media/external/audio/albumart/" +
                        track.albumId
                )
                bmp = decodeSampled(artUri, 192)
            }
        } catch (_: Exception) {
        }
        if (bmp == null) {
            try {
                val mmr = android.media.MediaMetadataRetriever()
                mmr.setDataSource(this, track.item.uri)
                val bytes = mmr.embeddedPicture
                if (bytes != null) {
                    val bounds = BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size, bounds
                    )
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= 192 &&
                        bounds.outHeight / (sample * 2) >= 192
                    ) {
                        sample *= 2
                    }
                    bmp = BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options().apply {
                            inSampleSize = sample
                        }
                    )
                }
                mmr.release()
            } catch (_: Exception) {
            }
        }
        if (bmp != null) {
            thumbs.put(key, bmp)
        } else {
            albumArtMisses += key
        }
        val loaded = bmp
        runOnUiThread { done(loaded) }
    }
}

internal fun MainActivity.audioPrev() {
    audioPrevTrack(this)
}

internal fun MainActivity.audioNext() {
    audioNextTrack(this)
}
