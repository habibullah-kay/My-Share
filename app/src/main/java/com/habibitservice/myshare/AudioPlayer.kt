package com.habibitservice.myshare

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast

// ---------- Audio list + player (v1.1.0, phone) ----------
//
// Confirmed mockups mockup-final-nav-v2.png /
// mockup-phone-files-audio-v1.png: Now Playing with round disc
// art, seek bar, shuffle/prev/play/next/repeat and playlist.
// Playback lives in a process-wide engine, so music keeps
// playing while moving around the app. MediaNotificationService
// mirrors it into a media notification (play/pause/prev/next);
// the control functions below take a plain Context so the
// service can drive the same engine without an Activity.

internal class Track(
    val item: Item,
    val title: String,
    val artist: String,
    val albumId: Long = -1L,
    val durationMs: Long = 0L
)

internal object AudioEngine {
    var player: MediaPlayer? = null
    var queue: List<Track> = emptyList()
    var index: Int = -1
    var shuffle = false
    var repeatMode = 0 // 0 off, 1 all, 2 one
    var onChange: (() -> Unit)? = null
    // Application context, remembered so the notification
    // service can be started/refreshed from anywhere.
    var appContext: Context? = null
    var focusRequest: AudioFocusRequest? = null
    var resumeOnFocusGain = false
    // Explicit player state. isPlaying alone cannot tell
    // Preparing/Paused/Completed/Error apart, which is how
    // "pause, then play does nothing" happened: start() in
    // Preparing/Error throws IllegalStateException and was
    // swallowed, leaving a dead player on screen.
    var state = STATE_IDLE
    var wantPlaying = false
    var pausedPositionMs = 0
    var focusListener: AudioManager.OnAudioFocusChangeListener? = null

    const val STATE_IDLE = 0
    const val STATE_PREPARING = 1
    const val STATE_PLAYING = 2
    const val STATE_PAUSED = 3
    const val STATE_COMPLETED = 4
    const val STATE_ERROR = 5

    val current: Track? get() = queue.getOrNull(index)
    val isPlaying: Boolean
        get() = try {
            player?.isPlaying == true
        } catch (_: Exception) {
            false
        }

    // What the play/pause button should show. A track that is
    // still preparing but set to play on ready counts as
    // playing: showing a Play button there invited a tap that
    // toggled wantPlaying off and cancelled the autoplay
    // (preview29: tap a song, player opens, nothing plays
    // until the centre button is pressed again).
    val displayPlaying: Boolean
        get() = isPlaying || state == STATE_PLAYING ||
            (state == STATE_PREPARING && wantPlaying)
}

internal fun entryToTrack(e: Entry): Track = Track(
    e.item,
    e.title.ifEmpty { e.item.name },
    e.subtitle.substringBefore(" • ")
        .takeIf { it.isNotEmpty() && !it.contains("MB") && !it.contains("KB") }
        ?: "Unknown artist",
    e.albumId,
    e.durationMs
)

// Ask for media permission when a list needs it, then continue.
internal fun MainActivity.withMediaPermission(action: () -> Unit) {
    val need = mediaPermissions().filter {
        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }
    if (need.isEmpty() || hasAllFilesAccess()) {
        action()
    } else {
        mediaPending = action
        requestPermissions(need.toTypedArray(), MEDIA_LIST_REQUEST)
    }
}

// Play a single file (from Files/History): playlist becomes
// the phone's audio list when the song is in it.
internal fun MainActivity.playAudioItem(item: Item) {
    pool.execute {
        val all = try {
            loadCategory(2).map { entryToTrack(it) }
        } catch (_: Exception) {
            emptyList()
        }
        val idx = all.indexOfFirst {
            it.item.uri == item.uri || it.item.name == item.name
        }
        runOnUiThread {
            if (idx >= 0) {
                playTracks(all, idx)
            } else {
                playTracks(
                    listOf(
                        Track(
                            item,
                            item.name.substringBeforeLast('.'),
                            "Unknown artist"
                        )
                    ), 0
                )
            }
        }
    }
}

internal fun MainActivity.playTracks(tracks: List<Track>, index: Int) {
    // Media notification needs POST_NOTIFICATIONS on
    // Android 13+ (asked once per session, shared helper).
    requestNotificationPermission()
    AudioEngine.queue = tracks
    startTrack(index)
    showAudioPlayer()
}

internal fun MainActivity.startTrack(index: Int) {
    AudioEngine.appContext = applicationContext
    audioStartTrack(this, index)
}

// Start a queue item. Context-based (not Activity) so the
// media notification service can skip tracks in the
// background; the engine itself is process-wide.
internal fun audioStartTrack(
    context: Context,
    index: Int,
    seekMs: Int = 0,
    fadeInSec: Int = 0
) {
    val track = AudioEngine.queue.getOrNull(index) ?: return
    PlayerFeatures.load(context)
    PlayerFeatures.crossfading = false
    PlayerFeatures.abA = -1
    PlayerFeatures.abB = -1
    // Gapless next player belongs to the old track only.
    try {
        PlayerFeatures.nextPlayer?.release()
    } catch (_: Exception) {
    }
    PlayerFeatures.nextPlayer = null
    PlayerFeatures.nextIndex = -1
    recordRecent(context, track)
    startFeatureChecker(context)
    // Resume last position when starting fresh.
    val resumeMs = if (seekMs == 0) {
        resumePositionFor(context, track)
    } else {
        0
    }
    val startMs = if (seekMs > 0) seekMs else resumeMs
    AudioEngine.appContext = context.applicationContext
    AudioEngine.index = index
    AudioEngine.state = AudioEngine.STATE_PREPARING
    AudioEngine.wantPlaying = true
    AudioEngine.pausedPositionMs = startMs
    requestAudioFocus(context)
    try {
        // Drop the old player's listeners before releasing it:
        // a stale prepared/error/completion callback must never
        // flip the new track's state or cancel its autoplay.
        AudioEngine.player?.apply {
            setOnPreparedListener(null)
            setOnCompletionListener(null)
            setOnErrorListener(null)
            release()
        }
    } catch (e: Exception) {
        CrashLog.note(
            context, "audio old player release: ${e.message}"
        )
    }
    val mp = MediaPlayer()
    AudioEngine.player = mp
    try {
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        )
        mp.setDataSource(context, track.item.uri)
        mp.setOnPreparedListener { prepared ->
            if (prepared !== AudioEngine.player) return@setOnPreparedListener
            // Start FIRST (preview29 autoplay fix): tapping a
            // song must play it straight away. EQ/speed/seek
            // used to run before start() inside one try, so a
            // failure in any of them silently skipped start()
            // and the player sat paused until the centre play
            // button rebuilt the track. A pause pressed while
            // preparing (wantPlaying false) still wins.
            if (AudioEngine.wantPlaying) {
                try {
                    prepared.start()
                    AudioEngine.state = AudioEngine.STATE_PLAYING
                } catch (e: Exception) {
                    // Only a real failure gets the error
                    // message: if the player is in fact
                    // playing, the exception was spurious
                    // (preview31: song played, error toast
                    // showed anyway).
                    if (AudioEngine.isPlaying) {
                        AudioEngine.state =
                            AudioEngine.STATE_PLAYING
                        CrashLog.note(
                            context,
                            "audio start exception ignored, " +
                                "playing: " +
                                "${e.javaClass.simpleName}"
                        )
                    } else {
                        AudioEngine.state =
                            AudioEngine.STATE_ERROR
                        CrashLog.note(
                            context,
                            "audio autoplay start failed: " +
                                "${e.javaClass.simpleName}: " +
                                "${e.message}"
                        )
                        Toast.makeText(
                            context,
                            "This audio file could not be played",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } else {
                AudioEngine.state = AudioEngine.STATE_PAUSED
            }
            try {
                if (startMs > 0 &&
                    startMs < prepared.duration - 10000
                ) {
                    prepared.seekTo(startMs)
                }
            } catch (e: Exception) {
                CrashLog.note(
                    context, "audio resume seek: ${e.message}"
                )
            }
            attachAudioFx(prepared)
            applySpeed(prepared, PlayerFeatures.speed)
            if (fadeInSec > 0) fadeIn(prepared, fadeInSec)
            notifyAudioChange()
        }
        mp.setOnCompletionListener { completed ->
            if (completed === AudioEngine.player) {
                audioOnTrackComplete(context)
            }
        }
        mp.setOnErrorListener { failed, what, extra ->
            if (failed !== AudioEngine.player) {
                return@setOnErrorListener true
            }
            // Some phones fire a spurious error (metadata /
            // codec warning) while the song keeps playing
            // (preview31 report). Wait briefly and only
            // treat it as a failure if playback really
            // stopped: not playing and position not moving.
            val posAtError = try {
                failed.currentPosition
            } catch (e: Exception) {
                CrashLog.note(
                    context,
                    "audio error pos read: ${e.message}"
                )
                -1
            }
            Handler(Looper.getMainLooper()).postDelayed({
                if (failed !== AudioEngine.player) {
                    return@postDelayed
                }
                val posNow = try {
                    failed.currentPosition
                } catch (e: Exception) {
                    CrashLog.note(
                        context,
                        "audio error recheck: ${e.message}"
                    )
                    -1
                }
                val stillPlaying = AudioEngine.isPlaying ||
                    (posAtError >= 0 && posNow > posAtError)
                if (stillPlaying) {
                    AudioEngine.state =
                        AudioEngine.STATE_PLAYING
                    AudioEngine.wantPlaying = true
                    CrashLog.note(
                        context,
                        "audio spurious error ignored " +
                            "what=$what extra=$extra " +
                            "pos=$posAtError->$posNow"
                    )
                } else {
                    AudioEngine.state =
                        AudioEngine.STATE_ERROR
                    AudioEngine.wantPlaying = false
                    CrashLog.note(
                        context,
                        "audio player error what=$what " +
                            "extra=$extra " +
                            "track=${track.item.name}"
                    )
                    Toast.makeText(
                        context,
                        "This audio file could not be played",
                        Toast.LENGTH_LONG
                    ).show()
                }
                notifyAudioChange()
            }, 700)
            true
        }
        mp.prepareAsync()
    } catch (e: Exception) {
        CrashLog.note(
            context,
            "audio start failed: " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        // No error message while audio is actually playing.
        if (AudioEngine.isPlaying) {
            AudioEngine.state = AudioEngine.STATE_PLAYING
        } else {
            AudioEngine.state = AudioEngine.STATE_ERROR
            Toast.makeText(
                context,
                "This audio file could not be played",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    notifyAudioChange()
}

// Shared transport controls: Now Playing, mini-player and the
// media notification all route through these.
internal fun audioTogglePlay(context: Context) {
    AudioEngine.appContext = context.applicationContext
    val mp = AudioEngine.player
    // Keep state honest if the player moved on its own.
    if (mp != null && AudioEngine.isPlaying) {
        AudioEngine.state = AudioEngine.STATE_PLAYING
    }
    when {
        // Released (notification Stop) or never started:
        // restart the current queue item.
        mp == null -> {
            if (AudioEngine.current != null) {
                audioStartTrack(context, AudioEngine.index)
                return
            }
        }
        AudioEngine.state == AudioEngine.STATE_PLAYING -> {
            try {
                AudioEngine.pausedPositionMs = mp.currentPosition
                saveResumePosition(context)
                mp.pause()
            } catch (_: Exception) {
            }
            AudioEngine.state = AudioEngine.STATE_PAUSED
            AudioEngine.wantPlaying = false
            // A manual pause must not auto-resume later when
            // audio focus comes back.
            AudioEngine.resumeOnFocusGain = false
        }
        AudioEngine.state == AudioEngine.STATE_PREPARING -> {
            // start()/pause() are illegal while preparing;
            // record the intent, onPrepared honours it.
            AudioEngine.wantPlaying = !AudioEngine.wantPlaying
        }
        AudioEngine.state == AudioEngine.STATE_PAUSED -> {
            requestAudioFocus(context)
            try {
                mp.start()
                AudioEngine.state = AudioEngine.STATE_PLAYING
                AudioEngine.wantPlaying = true
            } catch (_: Exception) {
                // Player died under us (error/release): rebuild
                // it at the paused position instead of doing
                // nothing forever.
                audioStartTrack(
                    context,
                    AudioEngine.index,
                    AudioEngine.pausedPositionMs
                )
                return
            }
        }
        AudioEngine.state == AudioEngine.STATE_COMPLETED -> {
            requestAudioFocus(context)
            try {
                mp.seekTo(0)
                mp.start()
                AudioEngine.state = AudioEngine.STATE_PLAYING
                AudioEngine.wantPlaying = true
            } catch (_: Exception) {
                audioStartTrack(context, AudioEngine.index)
                return
            }
        }
        else -> { // ERROR / IDLE with a stale player object
            audioStartTrack(
                context,
                AudioEngine.index,
                AudioEngine.pausedPositionMs
            )
            return
        }
    }
    notifyAudioChange()
}

internal fun audioPrevTrack(context: Context) {
    val pos = try {
        AudioEngine.player?.currentPosition ?: 0
    } catch (_: Exception) {
        0
    }
    if (pos > 4000 || AudioEngine.index <= 0) {
        try {
            AudioEngine.player?.seekTo(0)
            AudioEngine.pausedPositionMs = 0
            if (AudioEngine.state ==
                AudioEngine.STATE_COMPLETED
            ) {
                AudioEngine.state = AudioEngine.STATE_PAUSED
            }
        } catch (_: Exception) {
        }
        notifyAudioChange()
    } else {
        audioStartTrack(context, AudioEngine.index - 1)
    }
}

internal fun audioNextTrack(context: Context) {
    if (AudioEngine.shuffle && AudioEngine.queue.size > 1) {
        var next = AudioEngine.index
        while (next == AudioEngine.index) {
            next = AudioEngine.queue.indices.random()
        }
        audioStartTrack(context, next)
    } else if (AudioEngine.index < AudioEngine.queue.lastIndex) {
        audioStartTrack(context, AudioEngine.index + 1)
    } else if (AudioEngine.repeatMode == 1 &&
        AudioEngine.queue.isNotEmpty()
    ) {
        audioStartTrack(context, 0)
    }
}

// Double-tap seek: jump by deltaMs, clamped to the track.
internal fun audioSeekBy(deltaMs: Int) {
    try {
        val mp = AudioEngine.player ?: return
        val dur = mp.duration
        if (dur <= 0) return
        // Clamp before the very end: seeking onto duration
        // fires completion and kills a paused player.
        val target = (mp.currentPosition + deltaMs)
            .coerceIn(0, maxOf(0, dur - 1000))
        mp.seekTo(target)
        AudioEngine.pausedPositionMs = target
        if (AudioEngine.state == AudioEngine.STATE_COMPLETED) {
            AudioEngine.state = AudioEngine.STATE_PAUSED
        }
    } catch (_: Exception) {
    }
    // Keep the notification / lock-screen position honest
    // without a full UI refresh.
    MediaNotificationService.refreshFromEngine()
}

// Notification Stop: release the player and drop the
// notification. The queue stays, so the audio list (or the
// player screen's play button) can restart the same song.
internal fun audioStopPlayback() {
    try {
        AudioEngine.player?.release()
    } catch (_: Exception) {
    }
    AudioEngine.player = null
    AudioEngine.resumeOnFocusGain = false
    AudioEngine.state = AudioEngine.STATE_IDLE
    AudioEngine.wantPlaying = false
    AudioEngine.pausedPositionMs = 0
    notifyAudioChange()
}

internal fun audioOnTrackComplete(context: Context) {
    // Gapless: the prepared next player is already playing.
    val gapNext = PlayerFeatures.nextPlayer
    if (gapNext != null && PlayerFeatures.nextIndex >= 0) {
        PlayerFeatures.nextPlayer = null
        val idx = PlayerFeatures.nextIndex
        PlayerFeatures.nextIndex = -1
        try {
            AudioEngine.player?.release()
        } catch (_: Exception) {
        }
        AudioEngine.player = gapNext
        AudioEngine.index = idx
        AudioEngine.state = AudioEngine.STATE_PLAYING
        AudioEngine.wantPlaying = true
        PlayerFeatures.abA = -1
        PlayerFeatures.abB = -1
        attachAudioFx(gapNext)
        applySpeed(gapNext, PlayerFeatures.speed)
        AudioEngine.current?.let { recordRecent(context, it) }
        notifyAudioChange()
        return
    }
    AudioEngine.state = AudioEngine.STATE_COMPLETED
    AudioEngine.wantPlaying = false
    when {
        AudioEngine.repeatMode == 2 ->
            audioStartTrack(context, AudioEngine.index)
        AudioEngine.shuffle && AudioEngine.queue.size > 1 -> {
            var next = AudioEngine.index
            while (next == AudioEngine.index) {
                next = AudioEngine.queue.indices.random()
            }
            audioStartTrack(context, next)
        }
        AudioEngine.index < AudioEngine.queue.lastIndex ->
            audioStartTrack(context, AudioEngine.index + 1)
        AudioEngine.repeatMode == 1 && AudioEngine.queue.isNotEmpty() ->
            audioStartTrack(context, 0)
        else -> notifyAudioChange()
    }
}

internal fun notifyAudioChange() {
    AudioEngine.onChange?.invoke()
    // Mirror every state change into the media notification
    // (starts it on first play, refreshes title/icon after).
    MediaNotificationService.sync(AudioEngine.appContext)
    // Mirror the same change into the home-screen widget.
    MusicWidgetProvider.updateAll(AudioEngine.appContext)
    MusicWidgetGlowProvider.updateAll(AudioEngine.appContext)
}

internal fun requestAudioFocus(context: Context) {
    // Simultaneous playback: do not take audio focus, so
    // other apps keep playing alongside My Share.
    if (simultaneousPlaybackOn(context)) return
    try {
        val am = context.getSystemService(Context.AUDIO_SERVICE)
            as AudioManager
        // One listener for the life of the engine. Creating a
        // fresh listener+request on every play/pause stacked
        // registrations, and a stale one could pause a player
        // the user had just resumed by hand.
        val listener = AudioEngine.focusListener
            ?: AudioManager.OnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        if (AudioEngine.isPlaying) {
                            AudioEngine.resumeOnFocusGain =
                                change ==
                                    AudioManager
                                        .AUDIOFOCUS_LOSS_TRANSIENT
                            try {
                                AudioEngine.pausedPositionMs =
                                    AudioEngine.player
                                        ?.currentPosition ?: 0
                                AudioEngine.player?.pause()
                            } catch (_: Exception) {
                            }
                            AudioEngine.state =
                                AudioEngine.STATE_PAUSED
                            AudioEngine.wantPlaying = false
                            notifyAudioChange()
                        }
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        if (AudioEngine.resumeOnFocusGain &&
                            AudioEngine.state ==
                            AudioEngine.STATE_PAUSED
                        ) {
                            AudioEngine.resumeOnFocusGain = false
                            try {
                                AudioEngine.player?.start()
                                AudioEngine.state =
                                    AudioEngine.STATE_PLAYING
                                AudioEngine.wantPlaying = true
                            } catch (_: Exception) {
                            }
                            notifyAudioChange()
                        }
                    }
                }
            }.also { AudioEngine.focusListener = it }
        if (Build.VERSION.SDK_INT >= 26) {
            val req = AudioEngine.focusRequest
                ?: AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN
                ).setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(
                            AudioAttributes.CONTENT_TYPE_MUSIC
                        ).build()
                ).setOnAudioFocusChangeListener(listener).build()
                    .also { AudioEngine.focusRequest = it }
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                listener, AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    } catch (_: Exception) {
    }
}
