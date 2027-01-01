package com.habibitservice.myshare

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import java.io.DataOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Responsive design-canvas scaling (preview31): the UI is
 * designed on a 390x844dp canvas and the density is
 * adjusted by BOTH dimensions, so every phone, small or
 * large, short or tall, lays out at the same proportion
 * and fixed screens (home, receive/QR, transfer, players)
 * fit without scrolling. Width alone was not enough: a
 * short phone still overflowed vertically (receive screen
 * scrolled). Lists still scroll; that is their job. The
 * cap keeps tablets from blowing up, and the user's
 * font-size setting is preserved on top.
 */
internal fun MainActivity.attachBaseContextBody(
    newBase: Context,
    superAttach: (Context) -> Unit
) {
    val metrics = newBase.resources.displayMetrics
    val widthDp = metrics.widthPixels / metrics.density
    val heightDp = metrics.heightPixels / metrics.density
    val scale = if (widthDp <= heightDp) {
        // Portrait: fit the whole 390x844 canvas.
        minOf(widthDp / 390f, heightDp / 844f)
            .coerceIn(0.70f, 1.30f)
    } else {
        // Landscape (video): scale by the short side.
        (heightDp / 390f).coerceIn(0.85f, 1.18f)
    }
    if (scale == 1f) {
        superAttach(newBase)
        return
    }
    val config = Configuration(newBase.resources.configuration)
    val newDensity = metrics.density * scale
    config.densityDpi = (newDensity * 160f).toInt()
    val context = newBase.createConfigurationContext(config)
    val scaled = context.resources.displayMetrics
    scaled.density = newDensity
    scaled.scaledDensity = newDensity * config.fontScale
    scaled.densityDpi = config.densityDpi
    superAttach(context)
}

internal fun MainActivity.onCreateBody() {

    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

    // Transport is automatic now; drop the old stored mode
    // choice so existing installs migrate cleanly.
    prefs.edit().remove("direct").apply()
    useDirect = hasDirect && wifiDirectOn()

    Thread {
        File(cacheDir, "outbox").deleteRecursively()
        cleanOldPartials()
    }.start()

    setContentView(R.layout.activity_main)

    host = findViewById(R.id.mainHost)
    overlay = findViewById(R.id.mainOverlay)

    // Predictive back (Android 13+): route to the same logic
    // as the legacy onBackPressed override.
    if (Build.VERSION.SDK_INT >= 33) {
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
        ) { handleBack() }
    }

    showHome()
    registerTransferControls()
    // Warm the audio/video caches quietly so the lists open
    // instantly (preview9). Only when media access exists.
    if (hasAllFilesAccess() || mediaPermissions().all {
            checkSelfPermission(it) ==
                PackageManager.PERMISSION_GRANTED
        }
    ) {
        prewarmMediaCache()
    }

    // Quiet update check, at most once a day; silent when
    // offline or no release exists yet.
    host.postDelayed({
        if (screen == "home" && !TransferSession.active) {
            checkForUpdates(manual = false)
        }
    }, 1500)

    // If a transfer is still running (activity was destroyed and
    // recreated, or reopened from the notification), rebind the UI
    // to the live session instead of starting from home.
    if (TransferSession.active) {
        if (role == 0) role = if (TransferSession.sending) 1 else 2
        beginTransfer(TransferSession.sending)
        refreshTransferUi(TransferSession.sending, force = true)
        if (TransferSession.message.isNotEmpty()) {
            show(TransferSession.message)
        }
    }

    if (hasDirect) {

        p2p = getSystemService(
            Context.WIFI_P2P_SERVICE
        ) as? WifiP2pManager

        channel = p2p?.initialize(this, mainLooper, null)

        val filter = IntentFilter()
        filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        filter.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        filter.addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)

        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                p2pReceiver,
                filter,
                Context.RECEIVER_EXPORTED
            )
        } else {
            registerReceiver(p2pReceiver, filter)
        }

        receiverRegistered = true
    }

    handleShareIntent(intent)

    // Opened (or recreated) from the media notification:
    // go straight to the player when a song is loaded.
    if (intent.getBooleanExtra(
            MediaNotificationService.EXTRA_OPEN_PLAYER, false
        ) && AudioEngine.current != null
    ) {
        showAudioPlayer()
    }
    if (intent.getBooleanExtra(
            VideoBackgroundService.EXTRA_OPEN_VIDEO, false
        )
    ) {
        val item = VideoBackground.item ?: VideoState.item
        if (item != null && screen != "videoPlayer") {
            showVideoPlayer(item)
        }
    }
}

internal fun MainActivity.onConfigurationChangedBody(
    newConfig: android.content.res.Configuration
) {
    if (screen == "videoPlayer") {
        VideoState.applyLayout?.invoke()
    }
}

internal fun MainActivity.onNewIntentBody(intent: Intent) {
    setIntent(intent)
    handleShareIntent(intent)
    // Media-notification tap while the app was already open.
    if (intent.getBooleanExtra(
            MediaNotificationService.EXTRA_OPEN_PLAYER, false
        ) && AudioEngine.current != null
    ) {
        showAudioPlayer()
    }
}

internal fun MainActivity.onPauseBody() {
    // MX-style background play: hand a playing video to
    // the foreground service when minimised / screen off.
    if (screen == "videoPlayer" &&
        videoBackgroundPlayOn(this) &&
        VideoState.isPlayingNow?.invoke() == true
    ) {
        val item = VideoState.item
        if (item != null) {
            VideoBackgroundService.start(
                this, item,
                VideoState.positionMs?.invoke() ?: 0
            )
            VideoState.pauseNow?.invoke()
        }
    }
}

internal fun MainActivity.onResumeBody() {
    shakeWatchStart()
    // Returning from background play: reclaim position.
    if (VideoBackground.active) {
        val pos = VideoBackgroundService.reclaimPosition()
        val item = VideoBackground.item ?: VideoState.item
        if (pos >= 0 && item != null &&
            screen == "videoPlayer"
        ) {
            VideoState.resumePositionMs = pos
            showVideoPlayer(item)
        } else if (pos >= 0 && item != null) {
            VideoState.resumePositionMs = pos
            showVideoPlayer(item)
        }
    }
    filesOnResume()
    onNeedReturn()
    // Back from hotspot settings without an activity
    // result on some phones: restart the search here.
    onHotspotSettingsReturn()
    selectReload?.invoke()
    // Audio list no longer rescans on every resume
    // (preview9): cache + background refresh handle it,
    // the refresh button forces a deep scan.
}

internal fun MainActivity.handleBack() {

    if (overlay.childCount > 0) {
        overlay.removeAllViews()
        return
    }

    when (screen) {

        "home" -> finish()

        "files" -> if (!filesBack()) showHome()

        "audioList", "videoList" -> showFiles()

        "audioPlayer" -> showAudioList()

        "videoPlayer" -> {
            if (VideoState.fullscreen ||
                resources.configuration.orientation ==
                android.content.res.Configuration
                    .ORIENTATION_LANDSCAPE
            ) {
                exitVideoFullscreen()
            } else {
                leaveVideoPlayer()
                when (VideoState.from) {
                    "files" -> showFiles()
                    "history" -> showHistory()
                    else -> showVideoList()
                }
            }
        }

        "radar", "devices" -> cancelAll()

        "about" -> if (aboutFromMenu) {
            aboutFromMenu = false
            showHome()
        } else {
            showSettings()
        }

        "history" ->
            if (historyFromHome) showHome() else showSettings()

        "select" -> {
            if (selectBack?.invoke() != true) showHome()
        }

        "transferDone" -> showHome()

        "transfer" -> {
            if (sendingNow || receivingNow || sendingId != null) {
                confirmCancel()
            } else {
                showHome()
            }
        }

        else -> showHome()
    }
}

// Permissions

internal fun MainActivity.onRequestPermissionsResultBody(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray
) {
    if (requestCode == MEDIA_LIST_REQUEST) {
        val action = mediaPending
        mediaPending = null
        if (grantResults.any {
                it == PackageManager.PERMISSION_GRANTED
            } || hasAllFilesAccess()
        ) {
            action?.invoke()
        } else if (action != null) {
            // Still show the list screen; it will simply
            // find nothing and say so plainly.
            action.invoke()
        }
        if (screen == "files" && hasAllFilesAccess()) {
            showFiles()
        }
        return
    }

    if (requestCode == 4) {
        // Notification permission: denied only hides the progress
        // notification; the transfer and service still run.
        return
    }

    if (requestCode == 3) {

        if (grantResults.any {
                it == PackageManager.PERMISSION_GRANTED
            }
        ) {
            buildSelect()
        } else {
            Toast.makeText(
                this,
                "Please allow file access permission",
                Toast.LENGTH_LONG
            ).show()
        }

        return
    }

    if (needAwaitingReturn) {
        // Continue the started flow if allowed now; a plain
        // message once if still denied (no looping).
        onNeedReturn()
    } else if (
        grantResults.isNotEmpty() &&
        grantResults.all {
            it == PackageManager.PERMISSION_GRANTED
        }
    ) {
        pending?.invoke()
    } else {
        Toast.makeText(
            this,
            "Permission is still off. Allow it, then try again.",
            Toast.LENGTH_LONG
        ).show()
    }

    pending = null
}

// System file picker result

internal fun MainActivity.onActivityResultBody(
    requestCode: Int,
    resultCode: Int,
    data: Intent?
) {
    if (requestCode == FILES_TREE_REQUEST) {
        if (resultCode == Activity.RESULT_OK) onFilesTreePicked(data)
        return
    }

    if (requestCode == SAVE_LOCATION_REQUEST) {
        if (resultCode == Activity.RESULT_OK) onSaveLocationPicked(data)
        return
    }

    if (requestCode == NEED_SYSTEM_UI_REQUEST) {
        // Back from a Wi-Fi/Bluetooth/Location system panel
        // or Settings page: continue if it is fixed now.
        onNeedReturn()
        return
    }

    if (requestCode == HOTSPOT_SETTINGS_REQUEST) {
        // Back from hotspot settings: search again on the
        // (possibly) new shared network.
        onHotspotSettingsReturn()
        return
    }

    if (requestCode != 2 || resultCode != Activity.RESULT_OK) return

    val uris = mutableListOf<Uri>()
    val clip = data?.clipData

    if (clip != null) {

        for (i in 0 until clip.itemCount) {
            uris += clip.getItemAt(i).uri
        }

    } else {

        data?.data?.let {
            uris += it
        }
    }

    for (uri in uris) {
        picked[uri.toString()] = Item(
            uri,
            fileName(uri),
            fileSize(uri),
            fileModified(uri)
        )
    }

    selectRefresh?.invoke()
}

internal fun MainActivity.onDestroyBody(superDestroy: () -> Unit) {

    // A live transfer outlives the activity: the foreground service
    // keeps the process up and TransferSession keeps the state, so
    // do not tear down sockets/endpoints here. The UI rebinds on
    // recreate. Only a deliberate cancel/reset stops the engine.
    if (TransferSession.active) {
        superDestroy()
        return
    }

    try {
        client.stopAllEndpoints()
    } catch (_: Exception) {
    }

    client.stopAdvertising()
    client.stopDiscovery()

    try {
        socket?.close()
    } catch (_: Exception) {
    }

    try {
        serverSocket?.close()
    } catch (_: Exception) {
    }

    // Keep our QR group across activity recreate; the
    // persisted SSID is reused on the next Receive.
    if (qrGroupSsid.isEmpty()) {
        val manager = p2p
        val currentChannel = channel
        if (manager != null && currentChannel != null) {
            try {
                manager.removeGroup(currentChannel, null)
            } catch (_: Exception) {
            }
        }
    }

    if (receiverRegistered) {
        try {
            unregisterReceiver(p2pReceiver)
        } catch (_: Exception) {
        }
    }

    pool.shutdownNow()

    superDestroy()
}
