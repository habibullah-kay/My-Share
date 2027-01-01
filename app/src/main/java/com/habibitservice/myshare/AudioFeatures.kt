package com.habibitservice.myshare

import android.app.AlertDialog
import android.content.Context
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

// ---------- Player features (2026-12-20) ----------
//
// Speed to 4x, sleep timer, A-B repeat, resume last
// position, equalizer + bass boost, loudness normalize,
// crossfade, gapless, favorites / playlists / recently
// played. Settings persist in "settings" preferences.

internal object PlayerFeatures {
    var speed = 1f
    var sleepAtMs = 0L
    var abA = -1
    var abB = -1
    var crossfadeSec = 0
    var gapless = false
    var normalize = false
    var bassLevel = 0 // 0..1000
    var eqPreset = 0 // 0 flat, 1 bass, 2 treble, 3 vocal
    var loaded = false
    var nextPlayer: MediaPlayer? = null
    var nextIndex = -1
    var crossfading = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = context.getSharedPreferences("settings", 0)
        speed = p.getFloat("playSpeed", 1f)
        crossfadeSec = p.getInt("crossfadeSec", 0)
        gapless = p.getBoolean("gapless", false)
        normalize = p.getBoolean("normalize", false)
        bassLevel = p.getInt("bassLevel", 0)
        eqPreset = p.getInt("eqPreset", 0)
    }

    fun save(context: Context) {
        context.getSharedPreferences("settings", 0).edit()
            .putFloat("playSpeed", speed)
            .putInt("crossfadeSec", crossfadeSec)
            .putBoolean("gapless", gapless)
            .putBoolean("normalize", normalize)
            .putInt("bassLevel", bassLevel)
            .putInt("eqPreset", eqPreset)
            .apply()
    }
}

internal fun applySpeed(player: MediaPlayer?, speed: Float) {
    try {
        if (player != null &&
            android.os.Build.VERSION.SDK_INT >= 23
        ) {
            player.playbackParams =
                player.playbackParams.setSpeed(speed)
        }
    } catch (_: Exception) {
    }
}

// EQ + bass + loudness attached to the player's session.
private var eq: Equalizer? = null
private var bass: BassBoost? = null
private var loud: LoudnessEnhancer? = null

internal fun attachAudioFx(player: MediaPlayer) {
    try {
        eq?.release(); bass?.release(); loud?.release()
    } catch (_: Exception) {
    }
    eq = null; bass = null; loud = null
    try {
        val session = player.audioSessionId
        eq = Equalizer(0, session).apply {
            enabled = true
            val bands = numberOfBands.toInt()
            val range = bandLevelRange
            val max = range[1].toInt()
            for (i in 0 until bands) {
                val frac = if (bands <= 1) 0f
                else i.toFloat() / (bands - 1)
                val level = when (PlayerFeatures.eqPreset) {
                    1 -> ((1f - frac) * max * 0.8f).toInt()
                    2 -> (frac * max * 0.8f).toInt()
                    3 -> ((1f - kotlin.math.abs(frac - 0.5f) * 2f) *
                        max * 0.7f).toInt()
                    else -> 0
                }
                setBandLevel(i.toShort(), level.toShort())
            }
        }
        bass = BassBoost(0, session).apply {
            enabled = PlayerFeatures.bassLevel > 0
            if (strengthSupported) {
                setStrength(
                    PlayerFeatures.bassLevel
                        .coerceIn(0, 1000).toShort()
                )
            }
        }
        loud = LoudnessEnhancer(session).apply {
            enabled = PlayerFeatures.normalize
            if (PlayerFeatures.normalize) setTargetGain(350)
        }
    } catch (_: Exception) {
    }
}

// ---------- Resume last position + recently played ----------

internal fun saveResumePosition(context: Context) {
    val track = AudioEngine.current ?: return
    val pos = try {
        AudioEngine.player?.currentPosition ?: return
    } catch (_: Exception) {
        return
    }
    context.getSharedPreferences("settings", 0).edit()
        .putInt("resume_" + track.item.uri.hashCode(), pos)
        .apply()
}

internal fun resumePositionFor(
    context: Context,
    track: Track
): Int = context.getSharedPreferences("settings", 0)
    .getInt("resume_" + track.item.uri.hashCode(), 0)

internal fun recordRecent(context: Context, track: Track) {
    val p = context.getSharedPreferences("settings", 0)
    val list = try {
        JSONArray(p.getString("recentTracks", "[]"))
    } catch (_: Exception) {
        JSONArray()
    }
    val uri = track.item.uri.toString()
    val out = JSONArray()
    out.put(
        JSONObject().put("uri", uri)
            .put("name", track.item.name)
            .put("title", track.title)
            .put("artist", track.artist)
    )
    for (i in 0 until list.length()) {
        val o = list.optJSONObject(i) ?: continue
        if (o.optString("uri") != uri && out.length() < 30) {
            out.put(o)
        }
    }
    p.edit().putString("recentTracks", out.toString()).apply()
}

internal fun storedTracks(
    context: Context,
    key: String
): List<Track> {
    val p = context.getSharedPreferences("settings", 0)
    val list = try {
        JSONArray(p.getString(key, "[]"))
    } catch (_: Exception) {
        JSONArray()
    }
    val out = mutableListOf<Track>()
    for (i in 0 until list.length()) {
        val o = list.optJSONObject(i) ?: continue
        val uri = o.optString("uri")
        if (uri.isEmpty()) continue
        out.add(
            Track(
                Item(
                    android.net.Uri.parse(uri),
                    o.optString("name", "Song"), 0L, 0L
                ),
                o.optString("title", "Song"),
                o.optString("artist", "Unknown artist")
            )
        )
    }
    return out
}

internal fun isFavorite(context: Context, track: Track): Boolean =
    storedTracks(context, "favoriteTracks")
        .any { it.item.uri == track.item.uri }

internal fun toggleFavorite(
    context: Context,
    track: Track
): Boolean {
    val current = storedTracks(context, "favoriteTracks")
    val exists = current.any { it.item.uri == track.item.uri }
    val next = if (exists) {
        current.filter { it.item.uri != track.item.uri }
    } else {
        listOf(track) + current
    }
    val arr = JSONArray()
    next.forEach {
        arr.put(
            JSONObject().put("uri", it.item.uri.toString())
                .put("name", it.item.name)
                .put("title", it.title)
                .put("artist", it.artist)
        )
    }
    context.getSharedPreferences("settings", 0).edit()
        .putString("favoriteTracks", arr.toString()).apply()
    return !exists
}

// Playlists: name -> JSONArray of track objects.
internal fun playlistNames(context: Context): List<String> {
    val p = context.getSharedPreferences("settings", 0)
    val obj = try {
        JSONObject(p.getString("playlists", "{}"))
    } catch (_: Exception) {
        JSONObject()
    }
    return obj.keys().asSequence().toList().sorted()
}

internal fun playlistTracks(
    context: Context,
    name: String
): List<Track> {
    val p = context.getSharedPreferences("settings", 0)
    val obj = try {
        JSONObject(p.getString("playlists", "{}"))
    } catch (_: Exception) {
        JSONObject()
    }
    val arr = obj.optJSONArray(name) ?: return emptyList()
    val tmp = context.getSharedPreferences("settings", 0)
    tmp.edit().putString("_pl_tmp", arr.toString()).apply()
    return storedTracks(context, "_pl_tmp")
}

internal fun addToPlaylist(
    context: Context,
    name: String,
    track: Track
) {
    val p = context.getSharedPreferences("settings", 0)
    val obj = try {
        JSONObject(p.getString("playlists", "{}"))
    } catch (_: Exception) {
        JSONObject()
    }
    val arr = obj.optJSONArray(name) ?: JSONArray()
    var exists = false
    for (i in 0 until arr.length()) {
        if (arr.optJSONObject(i)?.optString("uri") ==
            track.item.uri.toString()
        ) {
            exists = true
        }
    }
    if (!exists) {
        arr.put(
            JSONObject().put("uri", track.item.uri.toString())
                .put("name", track.item.name)
                .put("title", track.title)
                .put("artist", track.artist)
        )
    }
    obj.put(name, arr)
    p.edit().putString("playlists", obj.toString()).apply()
}

// ---------- Periodic checker: sleep, A-B, resume,
// crossfade trigger, gapless preparation ----------

private val featureHandler = Handler(Looper.getMainLooper())
private var featureRunnable: Runnable? = null
private var lastResumeSave = 0L

internal fun startFeatureChecker(context: Context) {
    featureRunnable?.let { featureHandler.removeCallbacks(it) }
    val app = context.applicationContext
    val r = object : Runnable {
        override fun run() {
            try {
                featureTick(app)
            } catch (_: Exception) {
            }
            featureHandler.postDelayed(this, 500)
        }
    }
    featureRunnable = r
    featureHandler.postDelayed(r, 500)
}

private fun featureTick(context: Context) {
    val mp = AudioEngine.player ?: return
    if (!AudioEngine.isPlaying) return
    val pos = mp.currentPosition
    val dur = mp.duration
    // Sleep timer.
    if (PlayerFeatures.sleepAtMs > 0 &&
        System.currentTimeMillis() >= PlayerFeatures.sleepAtMs
    ) {
        PlayerFeatures.sleepAtMs = 0
        audioTogglePlay(context)
        Toast.makeText(
            context, "Sleep timer: playback paused",
            Toast.LENGTH_SHORT
        ).show()
        return
    }
    // A-B repeat.
    if (PlayerFeatures.abA >= 0 && PlayerFeatures.abB >
        PlayerFeatures.abA && pos >= PlayerFeatures.abB
    ) {
        mp.seekTo(PlayerFeatures.abA)
        return
    }
    // Resume position, saved every few seconds.
    val now = System.currentTimeMillis()
    if (now - lastResumeSave > 5000) {
        lastResumeSave = now
        saveResumePosition(context)
    }
    if (dur <= 0) return
    val remaining = dur - pos
    // Crossfade into the next track.
    if (PlayerFeatures.crossfadeSec > 0 &&
        !PlayerFeatures.crossfading &&
        remaining <= PlayerFeatures.crossfadeSec * 1000 &&
        AudioEngine.repeatMode != 2
    ) {
        val next = nextTrackIndex() ?: return
        PlayerFeatures.crossfading = true
        fadeOutAndRelease(mp, PlayerFeatures.crossfadeSec)
        audioStartTrack(
            context, next, fadeInSec = PlayerFeatures.crossfadeSec
        )
        return
    }
    // Gapless: prepare the next player ahead of time.
    if (PlayerFeatures.gapless &&
        PlayerFeatures.crossfadeSec == 0 &&
        PlayerFeatures.nextPlayer == null &&
        remaining < 20000 && AudioEngine.repeatMode != 2
    ) {
        val next = nextTrackIndex() ?: return
        prepareGaplessNext(context, next)
    }
}

internal fun nextTrackIndex(): Int? {
    val q = AudioEngine.queue
    if (q.isEmpty()) return null
    return when {
        AudioEngine.shuffle && q.size > 1 -> {
            var n = AudioEngine.index
            while (n == AudioEngine.index) n = q.indices.random()
            n
        }
        AudioEngine.index < q.lastIndex -> AudioEngine.index + 1
        AudioEngine.repeatMode == 1 -> 0
        else -> null
    }
}

private fun prepareGaplessNext(context: Context, index: Int) {
    val track = AudioEngine.queue.getOrNull(index) ?: return
    try {
        val next = MediaPlayer()
        next.setDataSource(context, track.item.uri)
        next.setOnPreparedListener {
            try {
                AudioEngine.player?.setNextMediaPlayer(it)
                PlayerFeatures.nextPlayer = it
                PlayerFeatures.nextIndex = index
            } catch (_: Exception) {
                it.release()
            }
        }
        next.setOnErrorListener { p, _, _ ->
            p.release()
            if (PlayerFeatures.nextPlayer === p) {
                PlayerFeatures.nextPlayer = null
            }
            true
        }
        next.prepareAsync()
    } catch (_: Exception) {
    }
}

internal fun fadeOutAndRelease(
    player: MediaPlayer,
    seconds: Int
) {
    val steps = (seconds * 10).coerceAtLeast(1)
    var step = 0
    val handler = Handler(Looper.getMainLooper())
    val r = object : Runnable {
        override fun run() {
            step++
            val v = (1f - step.toFloat() / steps)
                .coerceIn(0f, 1f)
            try {
                player.setVolume(v, v)
            } catch (_: Exception) {
            }
            if (step < steps) {
                handler.postDelayed(this, 100)
            } else {
                try {
                    player.release()
                } catch (_: Exception) {
                }
            }
        }
    }
    handler.post(r)
}

internal fun fadeIn(player: MediaPlayer, seconds: Int) {
    if (seconds <= 0) return
    try {
        player.setVolume(0f, 0f)
    } catch (_: Exception) {
    }
    val steps = (seconds * 10).coerceAtLeast(1)
    var step = 0
    val handler = Handler(Looper.getMainLooper())
    val r = object : Runnable {
        override fun run() {
            step++
            val v = (step.toFloat() / steps).coerceIn(0f, 1f)
            try {
                player.setVolume(v, v)
            } catch (_: Exception) {
            }
            if (step < steps) handler.postDelayed(this, 100)
        }
    }
    handler.post(r)
}

// ---------- Dialogs (audio ⋮ menu) ----------

internal fun MainActivity.showSpeedDialog(
    current: Float,
    onPick: (Float) -> Unit
) {
    val speeds = floatArrayOf(
        0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f
    )
    val labels = speeds.map {
        (if (it == current) "● " else "") +
            (if (it == it.toInt().toFloat()) {
                "${it.toInt()}x"
            } else {
                "${it}x"
            })
    }.toTypedArray()
    AlertDialog.Builder(this)
        .setTitle("Playback speed")
        .setItems(labels) { _, i -> onPick(speeds[i]) }
        .create().also { animShowDialog(it) }
}

internal fun MainActivity.showSleepDialog(onPick: () -> Unit) {
    val mins = intArrayOf(0, 5, 10, 15, 30, 45, 60)
    val labels = mins.map {
        if (it == 0) "Off" else "$it minutes"
    }.toTypedArray()
    AlertDialog.Builder(this)
        .setTitle("Sleep timer")
        .setItems(labels) { _, i ->
            PlayerFeatures.sleepAtMs = if (mins[i] == 0) {
                0
            } else {
                System.currentTimeMillis() + mins[i] * 60_000L
            }
            Toast.makeText(
                this,
                if (mins[i] == 0) {
                    "Sleep timer off"
                } else {
                    "Sleep timer: ${mins[i]} minutes"
                },
                Toast.LENGTH_SHORT
            ).show()
            onPick()
        }
        .create().also { animShowDialog(it) }
}

internal fun MainActivity.showAddToPlaylistDialog(track: Track) {
    val names = playlistNames(this)
    val items = (names + "＋ New playlist").toTypedArray()
    AlertDialog.Builder(this)
        .setTitle("Add to playlist")
        .setItems(items) { _, i ->
            if (i < names.size) {
                addToPlaylist(this, names[i], track)
                Toast.makeText(
                    this, "Added to ${names[i]}",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                val input = EditText(this).apply {
                    hint = "Playlist name"
                }
                AlertDialog.Builder(this)
                    .setTitle("New playlist")
                    .setView(input)
                    .setPositiveButton("Create") { _, _ ->
                        val name = input.text.toString().trim()
                        if (name.isNotEmpty()) {
                            addToPlaylist(this, name, track)
                            Toast.makeText(
                                this, "Added to $name",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .create().also { animShowDialog(it) }
            }
        }
        .create().also { animShowDialog(it) }
}
