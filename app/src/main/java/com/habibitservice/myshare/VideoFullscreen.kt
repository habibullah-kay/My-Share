package com.habibitservice.myshare

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController

internal fun MainActivity.toggleVideoFullscreen() {
    if (VideoState.fullscreen) {
        exitVideoFullscreen()
    } else {
        animFullscreenChange(VideoState.rootView, true) {
            VideoState.fullscreen = true
            requestedOrientation =
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            VideoState.applyLayout?.invoke()
        }
    }
}

internal fun MainActivity.exitVideoFullscreen() {
    if (!VideoState.fullscreen &&
        resources.configuration.orientation !=
        Configuration.ORIENTATION_LANDSCAPE
    ) {
        setImmersive(false)
        return
    }
    animFullscreenChange(VideoState.rootView, false) {
        VideoState.fullscreen = false
        requestedOrientation =
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        setImmersive(false)
        VideoState.applyLayout?.invoke()
    }
    // Allow rotation again once back in portrait.
    host.postDelayed({
        if (screen == "videoPlayer" && !VideoState.fullscreen) {
            requestedOrientation =
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }, 600)
}

internal fun MainActivity.setImmersive(on: Boolean) {
    try {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController
            if (on) {
                controller?.hide(
                    WindowInsets.Type.statusBars() or
                        WindowInsets.Type.navigationBars()
                )
                controller?.systemBarsBehavior =
                    WindowInsetsController
                        .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller?.show(
                    WindowInsets.Type.statusBars() or
                        WindowInsets.Type.navigationBars()
                )
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (on) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    } catch (_: Exception) {
    }
}

// Leaving the player: restore portrait + system bars.
internal fun MainActivity.leaveVideoPlayer() {
    VideoState.fullscreen = false
    VideoState.applyLayout = null
    VideoState.rootView = null
    VideoState.player = null
    VideoState.positionMs = null
    VideoState.isPlayingNow = null
    VideoState.pauseNow = null
    try {
        val attrs = window.attributes
        attrs.screenBrightness = -1f
        window.attributes = attrs
    } catch (_: Exception) {
    }
    requestedOrientation =
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    setImmersive(false)
}

internal fun MainActivity.enterVideoPip() {
    if (android.os.Build.VERSION.SDK_INT < 26) {
        android.widget.Toast.makeText(
            this, "Picture in picture needs Android 8+",
            android.widget.Toast.LENGTH_SHORT
        ).show()
        return
    }
    try {
        val params = android.app.PictureInPictureParams
            .Builder()
            .setAspectRatio(android.util.Rational(16, 9))
            .build()
        enterPictureInPictureMode(params)
    } catch (_: Exception) {
        android.widget.Toast.makeText(
            this, "Picture in picture is not available",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}
