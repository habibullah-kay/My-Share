package com.habibitservice.myshare

import android.app.AlertDialog
import android.widget.Toast

// Now Playing ⋮ menu, split out of AudioNowPlaying.kt
// (500-700 line rule): shuffle/repeat/playlist, speed,
// sleep timer, A-B repeat, EQ/bass/normalize, crossfade,
// gapless, favorites, playlists, send.

internal fun MainActivity.showAudioPlayerMenu() {
    val cur = AudioEngine.current ?: return
    // ⋮ menu: shuffle, repeat, send with My Share.
        PlayerFeatures.load(this)
        val items = arrayOf(
            if (AudioEngine.shuffle) "Shuffle: On" else "Shuffle: Off",
            when (AudioEngine.repeatMode) {
                1 -> "Repeat: All"
                2 -> "Repeat: This song"
                else -> "Repeat: Off"
            },
            "Playlist",
            "Speed: ${PlayerFeatures.speed}x",
            "Sleep timer",
            when {
                PlayerFeatures.abA < 0 -> "A-B repeat: set A"
                PlayerFeatures.abB < 0 -> "A-B repeat: set B"
                else -> "A-B repeat: clear"
            },
            "Equalizer: " + arrayOf(
                "Flat", "Bass", "Treble", "Vocal"
            )[PlayerFeatures.eqPreset],
            "Bass boost: ${PlayerFeatures.bassLevel / 10}%",
            if (PlayerFeatures.normalize) {
                "Volume normalize: On"
            } else {
                "Volume normalize: Off"
            },
            "Crossfade: ${PlayerFeatures.crossfadeSec}s",
            if (PlayerFeatures.gapless) {
                "Gapless: On"
            } else {
                "Gapless: Off"
            },
            if (isFavorite(this, cur)) {
                "Remove from favorites"
            } else {
                "Add to favorites"
            },
            "Add to playlist",
            "Send with My Share"
        )
        AlertDialog.Builder(this)
            .setTitle(cur.title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        AudioEngine.shuffle = !AudioEngine.shuffle
                        notifyAudioChange()
                    }
                    1 -> {
                        AudioEngine.repeatMode =
                            (AudioEngine.repeatMode + 1) % 3
                        notifyAudioChange()
                    }
                    2 -> showQueueDialog()
                    3 -> showSpeedDialog(PlayerFeatures.speed) {
                        PlayerFeatures.speed = it
                        PlayerFeatures.save(this)
                        applySpeed(AudioEngine.player, it)
                    }
                    4 -> showSleepDialog { }
                    5 -> {
                        val pos = try {
                            AudioEngine.player?.currentPosition ?: 0
                        } catch (_: Exception) {
                            0
                        }
                        when {
                            PlayerFeatures.abA < 0 -> {
                                PlayerFeatures.abA = pos
                                Toast.makeText(
                                    this, "A set — tap again for B",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            PlayerFeatures.abB < 0 -> {
                                if (pos > PlayerFeatures.abA) {
                                    PlayerFeatures.abB = pos
                                    Toast.makeText(
                                        this, "A-B repeat on",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                            else -> {
                                PlayerFeatures.abA = -1
                                PlayerFeatures.abB = -1
                                Toast.makeText(
                                    this, "A-B repeat off",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                    6 -> {
                        PlayerFeatures.eqPreset =
                            (PlayerFeatures.eqPreset + 1) % 4
                        PlayerFeatures.save(this)
                        AudioEngine.player?.let { attachAudioFx(it) }
                        Toast.makeText(
                            this,
                            "Equalizer: " + arrayOf(
                                "Flat", "Bass", "Treble", "Vocal"
                            )[PlayerFeatures.eqPreset],
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    7 -> {
                        PlayerFeatures.bassLevel =
                            (PlayerFeatures.bassLevel + 250) % 1250
                        if (PlayerFeatures.bassLevel > 1000) {
                            PlayerFeatures.bassLevel = 0
                        }
                        PlayerFeatures.save(this)
                        AudioEngine.player?.let { attachAudioFx(it) }
                        Toast.makeText(
                            this,
                            "Bass boost: " +
                                "${PlayerFeatures.bassLevel / 10}%",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    8 -> {
                        PlayerFeatures.normalize =
                            !PlayerFeatures.normalize
                        PlayerFeatures.save(this)
                        AudioEngine.player?.let { attachAudioFx(it) }
                    }
                    9 -> {
                        PlayerFeatures.crossfadeSec = when (
                            PlayerFeatures.crossfadeSec
                        ) {
                            0 -> 3; 3 -> 5; 5 -> 10; else -> 0
                        }
                        PlayerFeatures.save(this)
                        Toast.makeText(
                            this,
                            "Crossfade: " +
                                "${PlayerFeatures.crossfadeSec}s",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    10 -> {
                        PlayerFeatures.gapless =
                            !PlayerFeatures.gapless
                        PlayerFeatures.save(this)
                    }
                    11 -> {
                        val added = toggleFavorite(this, cur)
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
                    12 -> showAddToPlaylistDialog(cur)
                    13 -> {
                        try {
                            if (AudioEngine.isPlaying) {
                                AudioEngine.player?.pause()
                                AudioEngine.state =
                                    AudioEngine.STATE_PAUSED
                                AudioEngine.wantPlaying = false
                                notifyAudioChange()
                            }
                        } catch (_: Exception) {
                        }
                        picked.clear()
                        picked[cur.item.uri.toString()] = cur.item
                        startSending()
                    }
                }
            }
            .create().also { animShowDialog(it) }
}

// Current queue as a playlist; tapping a song plays it.
// Shared by the ⋮ menu and the playlist rail button.
internal fun MainActivity.showQueueDialog() {
    val queue = AudioEngine.queue
    if (queue.isEmpty()) {
        Toast.makeText(
            this, "Playlist is empty", Toast.LENGTH_SHORT
        ).show()
        return
    }
    val names = queue.mapIndexed { i, t ->
        if (i == AudioEngine.index) {
            "Now playing: ${t.title}"
        } else {
            t.title
        }
    }.toTypedArray()
    AlertDialog.Builder(this)
        .setTitle("Playlist")
        .setItems(names) { _, i -> startTrack(i) }
        .create()
        .also { animShowDialog(it) }
}
