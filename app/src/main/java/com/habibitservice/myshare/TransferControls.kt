package com.habibitservice.myshare

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

// ---------- Session / service wiring ----------

internal fun MainActivity.registerTransferControls() {
    TransferSession.onPause = { pauseTransfer() }
    TransferSession.onResume = { resumeTransfer() }
    TransferSession.onCancel = { cancelTransfer() }
}

internal fun MainActivity.startTransferSession(sending: Boolean) {
    registerTransferControls()
    TransferSession.start(sending)
    requestNotificationPermission()
    TransferService.start(this)
}

internal fun MainActivity.endTransferSession(success: Boolean, message: String = "") {
    TransferSession.finish(success, message)
    TransferService.stop(this)
    // Battery dialog deferred during the transfer: now
    // that nothing is moving, it may show (once).
    if (batteryWarningPending) {
        batteryWarningPending = false
        android.os.Handler(android.os.Looper.getMainLooper())
            .postDelayed({ maybeBatteryWarning() }, 800)
    }
}

// ---------- Pause / resume / cancel ----------

/**
 * Direct (socket): transfer threads block in TransferSession.awaitIfPaused
 * between chunks, so pause is exact and resume continues mid-file.
 *
 * Nearby: the Payload API has no pause. Pausing cancels the current
 * payload and keeps the queue; resuming re-sends the current file from
 * the start. That is stated in the UI text rather than faked.
 */
internal fun MainActivity.pauseTransfer() {
    if (useDirect) {
        if (nativeEngineActive) {
            try {
                NativeTransfer.nativeSetPaused(true)
            } catch (e: Throwable) {
                CrashLog.note(this, "native pause failed: ${e.message}")
            }
        }
        show("Paused")
        refreshTransferControlsUi()
        return
    }
    nearbyPaused = true
    sendingId?.let {
        try { client.cancelPayload(it) } catch (_: Exception) {}
    }
    incoming.keys.toList().forEach {
        try { client.cancelPayload(it) } catch (_: Exception) {}
    }
    show(
        if (sendingId != null || nearbyQueue.isNotEmpty()) {
            "Paused. Resuming will re-send the current file."
        } else {
            "Paused. The sender will need to send this file again."
        }
    )
    refreshTransferControlsUi()
}

internal fun MainActivity.resumeTransfer() {
    show("Resuming…")
    refreshTransferControlsUi()
    if (useDirect) {
        if (nativeEngineActive) {
            try {
                NativeTransfer.nativeSetPaused(false)
            } catch (e: Throwable) {
                CrashLog.note(this, "native resume failed: ${e.message}")
            }
        }
        return
    }
    nearbyPaused = false
    if (endpoint != null && sendingId == null && nearbyQueue.isNotEmpty()) {
        sendNextNearby()
    }
}

internal fun MainActivity.cancelTransfer() {
    intentionalStop = true
    directRetryQueue = emptyList()
    nearbyRetryAttempts = 0
    directRetryAttempts = 0

    if (useDirect) {
        if (nativeEngineActive) {
            // Native engine owns the fd; cancel it directly.
            // Resume bitmap stays, so resending continues.
            try {
                NativeTransfer.nativeCancel()
            } catch (e: Throwable) {
                CrashLog.note(this, "native cancel failed: ${e.message}")
            }
        }
        // Closing the link unblocks the I/O threads. The partial file
        // is kept, so reconnecting and sending again resumes it.
        try { socket?.close() } catch (_: Exception) {}
        dataChannels.forEach { try { it.close() } catch (_: Exception) {} }
        show("Transfer cancelled. Reconnect and send again to continue.")
    } else {
        nearbyPaused = false
        sendingId?.let {
            try { client.cancelPayload(it) } catch (_: Exception) {}
        }
        incoming.keys.toList().forEach {
            try { client.cancelPayload(it) } catch (_: Exception) {}
        }
        nearbyQueue.clear()
        nearbyQueueIndices.clear()
        nearbyRemovingCurrentIndex = -1
        nearbyManifestSent = false
        sendingId = null
        show("Transfer cancelled")
    }

    sendingNow = false
    receivingNow = false
    endTransferSession(false, "Transfer cancelled")
    refreshTransferControlsUi()
}

/** Row cross on the transfer screen: remove just that one file. */
internal fun MainActivity.removeQueueItem(index: Int) {
    if (useDirect) {
        directRemoveQueueItem(index)
    } else {
        nearbyRemoveQueueItem(index)
    }
}

/** Keeps Pause/Resume and the gauge speed readouts in sync when the
 *  action comes from the notification instead of the screen. */
internal fun MainActivity.refreshTransferControlsUi() {
    runOnUiThread {
        refreshPauseButton()
        if (screen == "transfer") {
            refreshTransferUi(TransferSession.sending, force = true)
        }
    }
}

internal fun MainActivity.refreshPauseButton() {
    val button = tPause ?: return
    val active = TransferSession.active
    button.isEnabled = active
    button.alpha = if (active) 1f else 0.45f
    button.text = if (TransferSession.paused) "Resume" else "Pause"
    button.setAppIconStart(
        if (TransferSession.paused) AppIcon.PLAY else AppIcon.PAUSE,
        16, "#FFFFFF"
    )
}

// ---------- Notification permission (API 33+) ----------

internal fun MainActivity.requestNotificationPermission() {
    if (Build.VERSION.SDK_INT < 33) return
    if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    ) return
    // Asked once per app session; if denied the foreground service
    // still runs, its notification is simply not shown.
    if (notifAsked) return
    notifAsked = true
    try {
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4)
    } catch (_: Exception) {
    }
}

// ---------- Battery optimisation warning ----------

/**
 * One-time, non-blocking: some phones kill background transfers unless
 * the app is exempt from battery optimisation. Shown once before a
 * transfer, dismissal is remembered, declining never blocks sending.
 */
internal fun MainActivity.maybeBatteryWarning() {
    if (batteryWarningShown) return
    if (prefs.getBoolean("batteryWarnDismissed", false)) return
    // Never interrupt a live transfer (2026-12-25: the
    // dialog + system settings covered the 0% screen).
    // Defer to endTransferSession.
    if (TransferSession.active || sendingNow || receivingNow) {
        batteryWarningPending = true
        CrashLog.note(this, "battery warning deferred: transfer active")
        return
    }

    val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        ?: return
    if (power.isIgnoringBatteryOptimizations(packageName)) return

    if (isFinishing || isDestroyed) return
    batteryWarningShown = true
    CrashLog.note(this, "battery warning shown (no transfer active)")

    AlertDialog.Builder(this)
        .setTitle("Keep transfers running")
        .setMessage(
            "Some phones stop file transfers when the screen turns off. " +
                "Allow My Share to run without battery optimisation so " +
                "large files finish in the background."
        )
        .setPositiveButton("Open settings") { _, _ ->
            prefs.edit().putBoolean("batteryWarnDismissed", true).apply()
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                try {
                    startActivity(
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    )
                } catch (_: Exception) {
                    Toast.makeText(
                        this,
                        "Open Settings > Battery to allow My Share",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        .setNegativeButton("Not now") { _, _ ->
            prefs.edit().putBoolean("batteryWarnDismissed", true).apply()
        }
        .show()
}

// ---------- Crash log viewer ----------

internal fun MainActivity.showCrashLog() {
    val text = CrashLog.latestText(this)
    if (text == null) {
        AlertDialog.Builder(this)
            .setTitle("Crash log")
            .setMessage("No crashes recorded. Good news.")
            .setPositiveButton("Close", null)
            .show()
        return
    }

    val count = CrashLog.files(this).size
    val view = TextView(this).apply {
        setText(text)
        textSize = 12f
        setPadding(dp(18), dp(12), dp(18), dp(12))
        setTextIsSelectable(true)
    }
    val scroll = ScrollView(this).apply { addView(view) }

    AlertDialog.Builder(this)
        .setTitle("Crash log ($count saved)")
        .setView(scroll)
        .setPositiveButton("Share") { _, _ ->
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "My Share crash log")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(Intent.createChooser(send, "Share crash log"))
        }
        .setNeutralButton("Clear") { _, _ ->
            CrashLog.clear(this)
            Toast.makeText(this, "Crash log cleared", Toast.LENGTH_SHORT).show()
        }
        .setNegativeButton("Close", null)
        .show()
}
