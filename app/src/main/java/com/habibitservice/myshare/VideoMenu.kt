package com.habibitservice.myshare

import android.app.AlertDialog
import android.widget.Toast

// Video ⋮ menu, split out of VideoPlayer.kt
// (500-700 line rule).

internal fun MainActivity.showVideoPlayerMenu(
    item: Item,
    fillScreen: () -> Boolean,
    onSend: () -> Unit,
    onToggleFill: () -> Unit,
    videoPosition: () -> Int
) {
        val items = arrayOf(
            "Send with My Share",
            if (fillScreen()) "Fit screen" else "Full screen (fill)",
            if (VideoState.muted) "Unmute" else "Mute",
            if (videoBackgroundPlayOn(this)) {
                "Background play: On"
            } else {
                "Background play: Off"
            },
            "Rotate / full screen",
            "Speed: ${PlayerFeatures.speed}x",
            "Sleep timer",
            when {
                PlayerFeatures.abA < 0 -> "A-B repeat: set A"
                PlayerFeatures.abB < 0 -> "A-B repeat: set B"
                else -> "A-B repeat: clear"
            },
            "Picture in picture"
        )
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> onSend()
                    1 -> onToggleFill()
                    2 -> {
                        VideoState.muted = !VideoState.muted
                        try {
                            val v = if (VideoState.muted) 0f else 1f
                            VideoState.player?.setVolume(v, v)
                        } catch (_: Exception) {
                        }
                    }
                    3 -> {
                        val on = !videoBackgroundPlayOn(this)
                        prefs.edit()
                            .putBoolean("videoBackgroundPlay", on)
                            .apply()
                        Toast.makeText(
                            this,
                            if (on) {
                                "Background play on — audio " +
                                    "continues with screen off"
                            } else {
                                "Background play off"
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    4 -> toggleVideoFullscreen()
                    5 -> showSpeedDialog(PlayerFeatures.speed) {
                        PlayerFeatures.speed = it
                        PlayerFeatures.save(this)
                        applySpeed(VideoState.player, it)
                    }
                    6 -> showSleepDialog { }
                    7 -> {
                        val pos = videoPosition()
                        when {
                            PlayerFeatures.abA < 0 ->
                                PlayerFeatures.abA = pos
                            PlayerFeatures.abB < 0 -> {
                                if (pos > PlayerFeatures.abA) {
                                    PlayerFeatures.abB = pos
                                }
                            }
                            else -> {
                                PlayerFeatures.abA = -1
                                PlayerFeatures.abB = -1
                            }
                        }
                    }
                    8 -> enterVideoPip()
                }
            }
            .create().also { animShowDialog(it) }
}
