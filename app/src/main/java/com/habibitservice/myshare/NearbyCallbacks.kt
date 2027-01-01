package com.habibitservice.myshare

import android.app.AlertDialog
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload

internal fun MainActivity.createConnectionCallback():
    ConnectionLifecycleCallback {

    val activity = this

    return object : ConnectionLifecycleCallback() {

        override fun onConnectionInitiated(
            id: String,
            info: ConnectionInfo
        ) {
            val raw = info.endpointName
            activity.lastNearbyName = raw

            // The other phone appears on the radar with its
            // brand badge and name.
            activity.foundPeerNames.clear()
            activity.foundPeerNames.add(niceName(raw))
            activity.refreshRadarPeers()
            if (activity.role == 2) {
                activity.show("Phone found: ${niceName(raw)}")
            }

            if (activity.role != 2 && activity.pairSecret.isNotEmpty()) {
                // Sender: QR scanned; it accepts and sends proof itself
                activity.proofToSend = makeProof(
                    activity.pairSecret,
                    info.authenticationDigits
                )
                activity.client.acceptConnection(id, activity.payloads)

            } else if (
                activity.role == 2 &&
                activity.qrSecret.isNotEmpty() &&
                raw.startsWith("MSQ|")
            ) {
                // Receiver: accepts nothing until proof arrives
                activity.expectedProof = makeProof(
                    activity.qrSecret,
                    info.authenticationDigits
                )
                activity.awaitingProof = true
                activity.client.acceptConnection(id, activity.payloads)

                activity.host.postDelayed({
                    if (activity.awaitingProof) {
                        activity.awaitingProof = false
                        activity.client.disconnectFromEndpoint(id)
                        activity.show("Verification failed, connection cancelled")
                    }
                }, 10000)

            } else {
                AlertDialog.Builder(activity)
                    .setTitle("Connect with ${niceName(raw)}?")
                    .setMessage(
                        "Check the code matches on both phones: ${info.authenticationDigits}"
                    )
                    .setCancelable(false)
                    .setPositiveButton("Yes") { _, _ ->
                        activity.client.acceptConnection(
                            id,
                            activity.payloads
                        )
                    }
                    .setNegativeButton("No") { _, _ ->
                        activity.client.rejectConnection(id)
                    }
                    .show()
            }
        }

        override fun onConnectionResult(
            id: String,
            result: ConnectionResolution
        ) {
            if (result.status.isSuccess) {
                activity.client.stopAdvertising()
                activity.client.stopDiscovery()
                activity.endpoint = id

                if (activity.role != 2 && activity.pairSecret.isNotEmpty()) {
                    activity.show("Verifying…")
                    activity.client.sendPayload(
                        id,
                        Payload.fromBytes(
                            ("AUTH|" + activity.proofToSend).toByteArray()
                        )
                    )
                } else if (activity.awaitingProof) {
                    activity.show("Verifying…")
                } else {
                    activity.onConnected()
                }
            } else {
                activity.awaitingProof = false
                activity.showStartProblem(
                    retry = null,
                    fallback = "Connection failed, please try again"
                )
            }
        }

        override fun onDisconnected(id: String) {
            activity.endpoint = null
            activity.nearbyManifestSent = false
            activity.sendingId = null
            // Allow onConnected to re-send the remaining queue.
            activity.sendingNow = false
            activity.awaitingProof = false

            val midQueue = activity.nearbyQueue.isNotEmpty() ||
                activity.incoming.isNotEmpty()
            val canRetry = midQueue && !activity.intentionalStop &&
                !TransferSession.cancelled &&
                activity.nearbyRetryAttempts < TransferConfig.RECONNECT_ATTEMPTS

            if (canRetry) {
                activity.nearbyRetryAttempts++
                val delaySec = when (activity.nearbyRetryAttempts) {
                    1 -> 5L
                    2 -> 10L
                    else -> 20L
                }
                val note = "Connection lost. Reconnecting in ${delaySec}s " +
                    "(attempt ${activity.nearbyRetryAttempts}/" +
                    "${TransferConfig.RECONNECT_ATTEMPTS})… " +
                    "the current file will be sent again."
                TransferSession.reconnecting(note)
                activity.show(note)

                android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed({
                        if (activity.intentionalStop ||
                            TransferSession.cancelled ||
                            activity.endpoint != null
                        ) {
                            return@postDelayed
                        }
                        // Filter discovery to the same phone, then the
                        // normal connection flow takes over. On connect,
                        // onConnected re-sends the remaining queue.
                        if (activity.lastNearbyName.isNotEmpty()) {
                            activity.pairId = idOf(activity.lastNearbyName)
                        }
                        if (activity.role == 2) {
                            activity.nearbyReceive()
                        } else {
                            activity.nearbyDiscover()
                        }
                    }, delaySec * 1000)
            } else {
                activity.show("Disconnected")
                if (TransferSession.active) {
                    activity.endTransferSession(false, "Disconnected")
                }
            }
        }
    }
}

internal fun MainActivity.createDiscoveryCallback():
    EndpointDiscoveryCallback {

    val activity = this

    return object : EndpointDiscoveryCallback() {

        override fun onEndpointFound(
            id: String,
            info: DiscoveredEndpointInfo
        ) {
            if (activity.pairId.isNotEmpty() &&
                idOf(info.endpointName) != activity.pairId
            ) {
                return
            }
            activity.lastNearbyName = info.endpointName

            // Show the found phone on the search radar before
            // connecting, exactly as before.
            activity.foundPeerNames.clear()
            activity.foundPeerNames.add(niceName(info.endpointName))
            activity.refreshRadarPeers()
            activity.show("Phone found: ${niceName(info.endpointName)}")

            activity.client.stopDiscovery()

            val me = if (activity.pairSecret.isNotEmpty()) {
                "MSQ|${activity.pairId}|${activity.deviceName()}"
            } else {
                "MS|0|${activity.deviceName()}"
            }

            val options = ConnectionOptions.Builder()
                .setConnectionType(ConnectionType.DISRUPTIVE)
                .build()

            activity.client.requestConnection(
                me,
                id,
                activity.connection,
                options
            ).addOnFailureListener {
                activity.showStartProblem(
                    retry = null,
                    fallback = "Could not connect. Please try again."
                )
            }
        }

        override fun onEndpointLost(id: String) {}
    }
}

internal fun MainActivity.saveIfReady(fileId: Long) {
    if (fileId !in done) return

    val name = names[fileId] ?: return
    val payload = incoming[fileId] ?: return
    val source = payload.asFile()?.asUri() ?: return
    val size = payload.asFile()?.size ?: 0L

    done -= fileId
    incoming.remove(fileId)
    names.remove(fileId)
    val queueIndex = nearbyIncomingIndices.remove(fileId)
        ?: TransferSession.nextPendingIndex() ?: -1

    Thread {
        try {
            val saved = saveToMyShare(name) { out ->
                contentResolver.openInputStream(source)!!
                    .use { it.copyTo(out, 1024 * 1024) }
            }

            addHistory(saved, size, false)
            nearbyRetryAttempts = 0
            if (nearbyReceiveTotalFiles == 0) {
                TransferSession.ensureFileQueue(size, saved)
            }
            updateTransfer(
                false, saved, size, size, 0.0,
                "nearby-recv|$nearbyReceiveCompletedFiles|$size",
                queueIndex
            )
            completeTransferFile(false)
            nearbyReceiveCompletedFiles++
            nearbyReceiveCompletedBytes += size
            show("Saved: ${saveLocationName()}/$saved")
            TransferSession.waiting("Saved: ${saveLocationName()}/$saved")

        } catch (e: Exception) {
            show("Could not save the file. Check storage space, then try again.")
            TransferSession.waiting()
        }
    }.start()
}

/**
 * Removes one queue file on the Nearby transport, from either phone.
 * Pending files are dropped from the queue and signalled with a
 * REMOVE payload so both lists and overall totals stay in sync.
 * The running file's payload is cancelled and the queue moves to
 * the next file; while paused or reconnecting the head of the queue
 * is simply dropped and the next manifest syncs the peer.
 */
internal fun MainActivity.nearbyRemoveQueueItem(
    index: Int,
    fromPeer: Boolean = false
) {
    val item = TransferSession.queueItem(index) ?: return
    if (item.status == TransferSession.QueueStatus.DONE ||
        item.status == TransferSession.QueueStatus.SKIPPED ||
        item.status == TransferSession.QueueStatus.REMOVED
    ) {
        return
    }
    val sendingSide = role != 2
    val running = item.status == TransferSession.QueueStatus.RUNNING ||
        index == TransferSession.currentQueueIndex ||
        (sendingSide && sendingId != null &&
            nearbyQueueIndices.firstOrNull() == index) ||
        (!sendingSide && nearbyIncomingIndices.values.contains(index))

    TransferSession.removeQueueItem(index) ?: return

    if (sendingSide) {
        nearbyTotal = TransferSession.totalFiles
        nearbyTotalBytes = TransferSession.overallBytesTotal
        val position = nearbyQueueIndices.indexOf(index)
        if (running && sendingId != null) {
            nearbyRemovingCurrentIndex = index
            try { client.cancelPayload(sendingId!!) } catch (_: Exception) {}
        } else if (position >= 0) {
            // Pending, paused head, or reconnect head: drop it now.
            if (position < nearbyQueue.size) nearbyQueue.removeAt(position)
            nearbyQueueIndices.removeAt(position)
        }
    } else {
        nearbyReceiveTotalFiles = TransferSession.totalFiles
        nearbyReceiveTotalBytes = TransferSession.overallBytesTotal
        if (running) {
            val payloadId = nearbyIncomingIndices.entries
                .firstOrNull { it.value == index }?.key
            if (payloadId != null) {
                nearbyRemovingCurrentIndex = index
                try { client.cancelPayload(payloadId) } catch (_: Exception) {}
            }
        }
    }

    if (!fromPeer) {
        val target = endpoint
        if (target != null) {
            try {
                client.sendPayload(
                    target,
                    Payload.fromBytes("REMOVE|$index".toByteArray())
                )
            } catch (_: Exception) {
                // Disconnected: the next queue manifest syncs it.
            }
        }
    }

    refreshTransferUi(TransferSession.sending, force = true)

    if (sendingSide && nearbyQueue.isEmpty() && sendingId == null &&
        TransferSession.queueComplete
    ) {
        show("File removed. No files left in the queue.")
        endTransferSession(true, "File removed")
    }
}
