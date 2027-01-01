package com.habibitservice.myshare

import android.app.AlertDialog
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast

// Video player tools: equalizer (real audiofx on the
// video's audio session) and embedded subtitle track
// selection. Split out of VideoPlayer.kt (line cap).

internal object VideoEqState {
    var equalizer: Equalizer? = null
}

internal fun MainActivity.showVideoEqualizer() {
    val mp = VideoState.player
    if (mp == null) {
        Toast.makeText(
            this, "Video is still loading",
            Toast.LENGTH_SHORT
        ).show()
        return
    }
    try {
        val eq = VideoEqState.equalizer ?: Equalizer(
            0, mp.audioSessionId
        ).apply { enabled = true }
            .also { VideoEqState.equalizer = it }
        val bands = eq.numberOfBands.toInt()
        val range = eq.bandLevelRange
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(6))
        }
        for (band in 0 until bands) {
            val freq = eq.getCenterFreq(band.toShort()) / 1000
            val label = if (freq >= 1000) {
                "${freq / 1000} kHz"
            } else {
                "$freq Hz"
            }
            box.addView(tv(label, 13f, "#351A12", true))
            val slider = SeekBar(this).apply {
                max = (range[1] - range[0]).toInt()
                progress = eq.getBandLevel(band.toShort()) -
                    range[0]
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(
                            bar: SeekBar?, progress: Int,
                            fromUser: Boolean
                        ) {
                            if (fromUser) {
                                try {
                                    eq.setBandLevel(
                                        band.toShort(),
                                        (progress + range[0])
                                            .toShort()
                                    )
                                } catch (_: Exception) {
                                }
                            }
                        }

                        override fun onStartTrackingTouch(
                            bar: SeekBar?
                        ) {
                        }

                        override fun onStopTrackingTouch(
                            bar: SeekBar?
                        ) {
                        }
                    }
                )
            }
            box.addView(slider)
        }
        AlertDialog.Builder(this)
            .setTitle("Equalizer")
            .setView(box)
            .setPositiveButton("Done", null)
            .setNeutralButton("Flat") { _, _ ->
                try {
                    for (band in 0 until bands) {
                        eq.setBandLevel(band.toShort(), 0)
                    }
                } catch (_: Exception) {
                }
            }
            .create().also { animShowDialog(it) }
    } catch (_: Exception) {
        Toast.makeText(
            this,
            "Equalizer is not available on this phone",
            Toast.LENGTH_SHORT
        ).show()
    }
}

internal fun MainActivity.showVideoSubtitles() {
    val mp = VideoState.player
    val tracks = try {
        mp?.trackInfo?.withIndex()?.filter {
            it.value.trackType ==
                MediaPlayer.TrackInfo
                    .MEDIA_TRACK_TYPE_SUBTITLE ||
                it.value.trackType ==
                MediaPlayer.TrackInfo
                    .MEDIA_TRACK_TYPE_TIMEDTEXT
        } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }
    if (mp == null || tracks.isEmpty()) {
        Toast.makeText(
            this, "No subtitle track in this video",
            Toast.LENGTH_SHORT
        ).show()
        return
    }
    val labels = mutableListOf("Off")
    tracks.forEachIndexed { i, t ->
        val lang = t.value.language
        labels.add(
            if (lang.isNullOrEmpty() || lang == "und") {
                "Subtitle ${i + 1}"
            } else {
                "Subtitle: $lang"
            }
        )
    }
    AlertDialog.Builder(this)
        .setTitle("Subtitles")
        .setItems(labels.toTypedArray()) { _, which ->
            try {
                if (which == 0) {
                    tracks.forEach {
                        try {
                            mp.deselectTrack(it.index)
                        } catch (_: Exception) {
                        }
                    }
                } else {
                    mp.selectTrack(tracks[which - 1].index)
                }
            } catch (_: Exception) {
                Toast.makeText(
                    this,
                    "This subtitle track could not be shown",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        .create().also { animShowDialog(it) }
}

// Error guard: spurious errors can fire while playback
// continues. Only call onRealError if the video really
// stopped (not playing and position frozen after 700ms).
internal fun MainActivity.guardVideoError(
    video: android.widget.VideoView,
    what: Int,
    extra: Int,
    onSpurious: () -> Unit,
    onRealError: () -> Unit
) {
    val posAtError = try {
        video.currentPosition
    } catch (e: Exception) {
        CrashLog.note(this, "video error pos: ${e.message}")
        -1
    }
    android.os.Handler(
        android.os.Looper.getMainLooper()
    ).postDelayed({
        if (screen != "videoPlayer") return@postDelayed
        val posNow = try {
            video.currentPosition
        } catch (e: Exception) {
            CrashLog.note(
                this, "video error recheck: ${e.message}"
            )
            -1
        }
        val playing = try {
            video.isPlaying
        } catch (e: Exception) {
            CrashLog.note(
                this, "video error playing: ${e.message}"
            )
            false
        }
        if (playing ||
            (posAtError >= 0 && posNow > posAtError)
        ) {
            CrashLog.note(
                this,
                "video spurious error ignored what=$what " +
                    "extra=$extra pos=$posAtError->$posNow"
            )
            onSpurious()
        } else {
            onRealError()
        }
    }, 700)
}

// Start playback; error toast only if not actually playing.
internal fun MainActivity.startVideoGuarded(
    video: android.widget.VideoView
) {
    try {
        video.start()
    } catch (e: Exception) {
        CrashLog.note(
            this,
            "video autoplay start failed: " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        val playing = try {
            video.isPlaying
        } catch (e2: Exception) {
            CrashLog.note(
                this, "video isPlaying: ${e2.message}"
            )
            false
        }
        if (!playing) {
            Toast.makeText(
                this,
                "This video could not be played on " +
                    "this phone. Use ⋮ → Send with " +
                    "My Share to send it.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
