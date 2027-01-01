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

internal fun MainActivity.isReady(): Boolean =
    if (useDirect) dataOut != null else endpoint != null

// Reset and start

internal fun MainActivity.fullReset() {

    autoAttempt++
    intentionalStop = true
    sendingNow = false
    directRetryQueue = emptyList()
    directRetryAttempts = 0
    nearbyRetryAttempts = 0
    nearbyPaused = false
    if (TransferSession.active) {
        TransferSession.finish(false)
        TransferService.stop(this)
    }
    TransferSession.reset()

    client.stopAdvertising()
    client.stopDiscovery()
    client.stopAllEndpoints()

    endpoint = null
    sendingId = null
    nearbyQueue.clear()
    nearbyQueueIndices.clear()
    nearbyRemovingCurrentIndex = -1
    nearbyManifestSent = false
    nearbyIncomingIndices.clear()
    nearbyDone = 0
    nearbyTotal = 0
    nearbyTotalBytes = 0L
    nearbyDoneBytes = 0L
    nearbyReceiveTotalFiles = 0
    nearbyReceiveTotalBytes = 0L
    nearbyReceiveCompletedFiles = 0
    nearbyReceiveCompletedBytes = 0L
    directQueueTotalFiles = 0
    directQueueTotalBytes = 0L
    directQueueCompletedFiles = 0
    directQueueCompletedBytes = 0L
    directQueueIndices = emptyList()
    directRetryIndices = emptyList()
    directCurrentQueueIndex = -1
    directCancelCurrentIndex = -1
    directActiveList = emptyList()
    directActiveIndices = emptyList()
    searching = false
    foundPeerNames.clear()
    refreshRadarPeers()

    deviceItems = emptyList()
    deviceRefresh?.invoke()

    val manager = p2p
    val currentChannel = channel

    if (manager != null && currentChannel != null) {

        try {
            manager.stopPeerDiscovery(currentChannel, null)
        } catch (_: Exception) {
        }

        try {
            manager.cancelConnect(currentChannel, null)
        } catch (_: Exception) {
        }
    }

    linkLost(false)
}

internal fun MainActivity.receive() {

    // Already waiting on the Receive screen: keep the same
    // QR/group. Re-entering (broadcast, permission retry,
    // double tap) must not fullReset and mint a new SSID
    // every few seconds.
    if (role == 2 && screen == "radar" && qrId.isNotEmpty()) {
        CrashLog.noteThrottled(
            this, "receive-reentry",
            "receive re-entry kept group ssid=$qrGroupSsid"
        )
        startAcceptServer()
        startLanAnnounce()
        if (useDirect) createQrGroup()
        refreshQr()
        return
    }

    if (!locationReady()) {
        openNeedSystemUi(NeedKind.LOCATION_SERVICES) { receive() }
        return
    }

    role = 2
    fullReset()
    intentionalStop = false
    lastMessage = ""

    qrId = randomText(6)
    qrSecret = randomText(16)
    // Keep the persisted QR group across cancel/re-entry:
    // clearing it + removeGroup() minted a brand-new SSID
    // on every Receive entry (log: new DIRECT-MS-xxxxxx
    // every few seconds). createQrGroup() reuses the group
    // we still own, or recreates it with the same name.
    if (qrGroupSsid.isEmpty()) {
        val (name, _) = persistedQrGroup()
        // Only claim it once group info confirms we own it;
        // createQrGroup checks that before showing in QR.
        qrGroupCreating = false
        CrashLog.note(
            this, "receive start persisted group ssid=$name"
        )
    }
    expectedProof = ""
    awaitingProof = false

    // Listen on the current address before the QR is shown,
    // so the IP:port in the code is connectable the moment
    // it is scanned (same Wi-Fi / hotspot: no discovery).
    startAcceptServer()
    startLanAnnounce()
    showRadar()
    // The address can appear/change just after Receive is
    // tapped (Wi-Fi still joining); refresh the QR so it
    // always carries the current one.
    val qrAttempt = autoAttempt
    for (delayMs in longArrayOf(1500, 4000)) {
        host.postDelayed({
            if (role == 2 && qrAttempt == autoAttempt) refreshQr()
        }, delayMs)
    }

    if (useDirect) {
        readOwnDevice()
        // Create the QR group and start waiting now, not
        // after a delay: the sooner the group credentials
        // are in the QR, the sooner a scan connects.
        directWait()
        scheduleAutoFallback(receiving = true)
    } else {
        nearbyReceive()
    }

    // No shared network: explain the hotspot way and
    // offer the system hotspot settings (waiting keeps
    // running behind the dialog).
    maybeShowHotspotDialog(receiving = true)
}

/**
 * Automatic transport fallback: Wi-Fi Direct gets a head
 * start; if nobody connects/found in time, switch this same
 * flow to Nearby Connections without asking the user. The
 * other phone runs the same logic, so both sides converge
 * on Nearby even if they started at different moments.
 */
internal fun MainActivity.scheduleAutoFallback(receiving: Boolean) {
    if (autoFallbackUsed || !hasDirect) return
    val attempt = autoAttempt
    val delay = if (receiving) 15000L else 12000L
    host.postDelayed({
        if (attempt != autoAttempt || autoFallbackUsed) return@postDelayed
        if (intentionalStop || isReady()) return@postDelayed
        // A QR Wi-Fi Direct group is waiting for a scan;
        // switching to Nearby would abandon it.
        if (receiving && qrGroupSsid.isNotEmpty()) {
            return@postDelayed
        }
        if (!receiving && pairGroupJoining) return@postDelayed
        if (receiving) {
            if (role != 2 || screen != "radar") return@postDelayed
        } else {
            if ((role != 1 && role != 3) || !searching) {
                return@postDelayed
            }
            // Peers already listed: let the user choose.
            if (deviceItems.isNotEmpty() || pairConnecting) {
                return@postDelayed
            }
        }
        switchToNearby(receiving)
    }, delay)
}

internal fun MainActivity.switchToNearby(receiving: Boolean) {
    if (autoFallbackUsed) return
    autoFallbackUsed = true
    useDirect = false
    searching = !receiving

    val manager = p2p
    val currentChannel = channel
    if (manager != null && currentChannel != null) {
        try {
            manager.stopPeerDiscovery(currentChannel, null)
        } catch (_: Exception) {
        }
    }

    updateRadarModeChip()
    show(
        if (receiving) {
            "Still waiting… trying another way to connect."
        } else {
            "Still searching… trying another way to connect."
        }
    )

    // Bluetooth is only needed now that Nearby is being
    // tried, so its panel opens at this point, not before.
    if (!bluetoothOn()) {
        openNeedSystemUi(NeedKind.BLUETOOTH) {
            if (receiving) {
                if (role == 2) nearbyReceive()
            } else {
                nearbyDiscover()
            }
        }
    } else if (receiving) {
        nearbyReceive()
    } else {
        nearbyDiscover()
    }
}

internal fun MainActivity.updateRadarModeChip() {
    if (screen != "radar") return
    host.findViewById<android.widget.TextView>(R.id.radarMode)
        ?.text = if (useDirect) "Wi-Fi Direct" else "Nearby"
}

/** Fresh user action: restart automatic transport choice. */
internal fun MainActivity.beginAutoTransport() {
    autoFallbackUsed = false
    useDirect = hasDirect && wifiDirectOn()
}

internal fun MainActivity.discover() {

    if (!locationReady()) {
        openNeedSystemUi(NeedKind.LOCATION_SERVICES) { discover() }
        return
    }

    fullReset()
    intentionalStop = false
    searching = true
    deviceRefresh?.invoke()

    if (useDirect) {
        show("Preparing...")
        val attempt = autoAttempt
        host.postDelayed({
            if ((role == 1 || role == 3) &&
                attempt == autoAttempt
            ) {
                directSearch()
            }
        }, 400)
        scheduleAutoFallback(receiving = false)
    } else {
        nearbyDiscover()
    }

    // No shared network: explain the hotspot way and
    // offer the system hotspot settings (search keeps
    // running behind the dialog).
    maybeShowHotspotDialog(receiving = false)
}

internal fun MainActivity.startSending() {

    if (sendingNow && !TransferSession.active) sendingNow = false
    if (sendingNow) {
        Toast.makeText(
            this,
            "Already sending",
            Toast.LENGTH_SHORT
        ).show()
        return
    }

    if (picked.isEmpty()) {
        Toast.makeText(
            this,
            "Select something first",
            Toast.LENGTH_SHORT
        ).show()
        return
    }

    feedbackSound()
    items = picked.values.toList()
    role = 1
    // Drop stale status (e.g. "Connected. Now tap Send" from
    // connecting before files were chosen) so it can never
    // sit on the transfer screen as a dead-end instruction.
    lastMessage = ""
    intentionalStop = false
    directRetryAttempts = 0
    nearbyRetryAttempts = 0
    if (!isReady()) beginAutoTransport()

    if (isReady()) {
        sendFile()
    } else {
        withPermissions {
            clearPairing()
            lastMessage = ""
            showDevices()
            discover()
        }
    }
}

/** Files-screen selection not yet staged into picked/items
 * (user selected, then scanned instead of tapping Send):
 * stage it so connecting auto-sends with no extra tap. */
internal fun MainActivity.stageFilesSelection() {
    if (picked.isEmpty() && items.isEmpty() &&
        FilesState.selection.isNotEmpty()
    ) {
        for ((_, item) in FilesState.selection) {
            picked[item.uri.toString()] = item
        }
        CrashLog.note(
            this, "staged files selection=${picked.size}"
        )
    }
}

internal fun MainActivity.onConnected() {
  try {
    stageFilesSelection()
    CrashLog.note(
        this,
        "onConnected role=$role items=${items.size} " +
            "picked=${picked.size} sendingNow=$sendingNow " +
            "useDirect=$useDirect retry=${directRetryQueue.size}"
    )

    // LAN socket won the QR race while a group join was
    // still pending: cancel it so joining the group cannot
    // switch networks under the live transfer.
    if (pairGroupJoining) {
        pairGroupJoining = false
        val manager = p2p
        val currentChannel = channel
        if (manager != null && currentChannel != null) {
            try {
                manager.cancelConnect(currentChannel, null)
            } catch (_: Exception) {
            }
        }
    }
    autoAttempt++
    searching = false
    // Keep what an auto-retry needs before clearing: the
    // sender's scanned QR pairing (to rejoin without a
    // rescan) and the receiver's own QR id/secret (so the
    // sender's retry token is still accepted on this
    // Receive session). Log 2026-12-26: both were wiped
    // here, so a stalled native start could never retry.
    rememberPairingForRetry()
    val keepQrId = if (role == 2) qrId else ""
    val keepQrSecret = if (role == 2) qrSecret else ""
    clearPairing()
    if (keepQrId.isNotEmpty()) qrId = keepQrId
    if (keepQrSecret.isNotEmpty()) qrSecret = keepQrSecret
    deviceItems = emptyList()
    deviceRefresh?.invoke()

    when {

        role == 1 && directRetryQueue.isNotEmpty() -> {
            val queue = directRetryQueue
            directRetryQueue = emptyList()
            show("Reconnected. Continuing where it stopped…")
            sendDirect(queue, continuing = true)
        }

        role == 1 && items.isNotEmpty() -> {
            sendFile()
        }

        // Connected by QR scan with files chosen but items not
        // staged yet: send straight away, no extra tap.
        picked.isNotEmpty() && role != 2 -> {
            items = picked.values.toList()
            role = 1
            sendFile()
        }

        role == 2 -> {
            beginTransfer(false)
            show("Connected. Waiting for the sender's files...")
            // Watchdog: connected + hello but no manifest in
            // 15s means the sender is not sending (no files
            // staged there, or its send died). Say so instead
            // of waiting forever at 0% (log 2026-12-21).
            val gen = controlGeneration
            host.postDelayed({
                if (role == 2 && gen == controlGeneration &&
                    dataOut != null && !nativeEngineActive &&
                    TransferSession.queueItems.isEmpty() &&
                    TransferSession.totalFiles == 0
                ) {
                    CrashLog.note(
                        this,
                        "recv watchdog: connected 15s, " +
                            "no manifest from sender"
                    )
                    show(
                        "Connected, but the sender has not " +
                            "sent any file yet. Ask the sender " +
                            "to select a file and tap Send."
                    )
                }
            }, 15000)
        }

        else -> {
            CrashLog.note(
                this,
                "onConnected: no files staged, " +
                    "waiting for user to select"
            )
            lastMessage = ""
            showHome()
            show("Connected. Now tap Send")
        }
    }
  } catch (e: Throwable) {
    // A UI-thread crash here kills the app right after
    // connecting (sender "crashed once", receiver left
    // waiting then EOF). Log it and stay alive instead.
    CrashLog.note(
        this,
        "onConnected failed: ${e.javaClass.simpleName}: " +
            "${e.message}"
    )
    try {
        show("Connected. Now tap Send")
    } catch (_: Throwable) {
    }
  }
}
