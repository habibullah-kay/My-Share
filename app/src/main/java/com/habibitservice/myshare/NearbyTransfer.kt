package com.habibitservice.myshare

import android.app.AlertDialog
import android.os.SystemClock
import android.util.Base64
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlin.math.max

internal fun MainActivity.nearbyReceive() {
    val options = AdvertisingOptions.Builder()
        .setStrategy(Strategy.P2P_POINT_TO_POINT)
        .setConnectionType(ConnectionType.DISRUPTIVE)
        .build()

    client.startAdvertising("MS|$qrId|${deviceName()}", serviceId, connection, options)
        .addOnSuccessListener { show("Waiting for the sender…") }
        .addOnFailureListener {
            showStartProblem(
                retry = { receive() },
                fallback = "Could not start receiving. " +
                    "Check Wi-Fi, Bluetooth and Location are on, " +
                    "then try again."
            )
        }
}

internal fun MainActivity.nearbyDiscover() {
    val options = DiscoveryOptions.Builder()
        .setStrategy(Strategy.P2P_POINT_TO_POINT)
        .build()

    client.startDiscovery(serviceId, discovery, options)
        .addOnSuccessListener { show("Searching for phones...") }
        .addOnFailureListener {
            showStartProblem(
                retry = { discover() },
                fallback = "Could not start searching. " +
                    "Check Wi-Fi, Bluetooth and Location are on, " +
                    "then try again."
            )
        }
}

internal fun MainActivity.sendFailed(message: String) {
    sendingId = null
    if (nearbyPaused || TransferSession.cancelled) return
    show(message)
    endTransferSession(false, message)
}

internal fun MainActivity.sendNextNearby() {
    val target = endpoint ?: return sendFailed("No connection")
    while (nearbyQueue.isNotEmpty() &&
        TransferSession.isRemoved(nearbyQueueIndices.firstOrNull() ?: -1)
    ) {
        nearbyQueue.removeAt(0)
        if (nearbyQueueIndices.isNotEmpty()) nearbyQueueIndices.removeAt(0)
    }
    val item = nearbyQueue.firstOrNull()

    if (item == null) {
        sendingId = null
        refreshTransferUi(true, force = true)
        show("All files sent ✅ ($nearbyDone)")
        endTransferSession(true, "All files sent")
        return
    }

    if (nearbyPaused) {
        show("Paused. Resuming will re-send the current file.")
        return
    }
    TransferSession.transferring()

    try {
        val pfd = contentResolver.openFileDescriptor(item.uri, "r")
            ?: return sendFailed("Could not open file: ${item.name}")

        val payload = Payload.fromFile(pfd)
        sendingId = payload.id

        show("Starting to send... (${nearbyDone + 1}/$nearbyTotal)")

        // Queue manifest: totals before every file, plus the full
        // file list once per connection (and again after reconnect)
        // so the receiver shows the same queue rows. Older receivers
        // simply ignore the unknown bytes payloads.
        val queueInfo = "QUEUE|$nearbyTotal|$nearbyTotalBytes|" +
            "$nearbyDone|$nearbyDoneBytes"
        client.sendPayload(target, Payload.fromBytes(queueInfo.toByteArray()))
            .addOnFailureListener {
                sendFailed("Could not send the file. Please try again.")
            }
        if (!nearbyManifestSent) {
            nearbyManifestSent = true
            for (entry in TransferSession.queueItems) {
                val encodedName = Base64.encodeToString(
                    entry.name.toByteArray(Charsets.UTF_8),
                    Base64.URL_SAFE or Base64.NO_WRAP
                )
                val statusCode = when (entry.status) {
                    TransferSession.QueueStatus.DONE -> 1
                    TransferSession.QueueStatus.SKIPPED -> 2
                    TransferSession.QueueStatus.REMOVED -> 3
                    else -> 0
                }
                val itemInfo = "QITEM|${entry.index}|$statusCode|" +
                    "${entry.size}|$encodedName"
                client.sendPayload(
                    target, Payload.fromBytes(itemInfo.toByteArray())
                )
            }
        }

        val info = "${payload.id}|${item.name}"

        client.sendPayload(target, Payload.fromBytes(info.toByteArray()))
            .addOnFailureListener {
                sendFailed("Could not send the file. Please try again.")
            }

        client.sendPayload(target, payload)
            .addOnFailureListener {
                sendFailed("Could not send the file. Please try again.")
            }
    } catch (e: Exception) {
        sendFailed("Could not open the file.")
    }
}

internal fun MainActivity.createPayloadCallback(): PayloadCallback {
    val activity = this

    return object : PayloadCallback() {

        override fun onPayloadReceived(id: String, payload: Payload) {
            if (payload.type == Payload.Type.BYTES) {
                val bytes = payload.asBytes() ?: return
                val text = String(bytes)

                if (text.startsWith("AUTH|")) {
                    activity.handleAuth(id, text.substring(5))
                    return
                }

                if (text == "AUTHOK") {
                    activity.handleAuthOk()
                    return
                }

                if (text.startsWith("QUEUE|")) {
                    val q = text.split("|")
                    val qFiles = q.getOrNull(1)?.toIntOrNull() ?: 0
                    val qBytes = q.getOrNull(2)?.toLongOrNull() ?: 0L
                    val qDoneFiles = q.getOrNull(3)?.toIntOrNull() ?: 0
                    val qDoneBytes = q.getOrNull(4)?.toLongOrNull() ?: 0L
                    if (qFiles > 0 && qBytes >= 0 &&
                        qDoneFiles in 0..qFiles && qDoneBytes >= 0
                    ) {
                        activity.nearbyReceiveTotalFiles = qFiles
                        activity.nearbyReceiveTotalBytes = qBytes
                        activity.nearbyReceiveCompletedFiles = qDoneFiles
                        activity.nearbyReceiveCompletedBytes = qDoneBytes
                        if (TransferSession.queueComplete &&
                            qDoneFiles == 0
                        ) {
                            TransferSession.reset()
                        }
                        TransferSession.start(false)
                        TransferSession.beginQueue(
                            qFiles, qBytes, qDoneFiles, qDoneBytes
                        )
                        if (activity.screen != "transfer") {
                            activity.beginTransfer(false)
                        }
                        activity.refreshTransferUi(false, force = true)
                    }
                    return
                }

                if (text.startsWith("QITEM|")) {
                    val q = text.split("|", limit = 5)
                    val qIndex = q.getOrNull(1)?.toIntOrNull()
                    val qStatus = when (q.getOrNull(2)?.toIntOrNull()) {
                        1 -> TransferSession.QueueStatus.DONE
                        2 -> TransferSession.QueueStatus.SKIPPED
                        3 -> TransferSession.QueueStatus.REMOVED
                        else -> TransferSession.QueueStatus.PENDING
                    }
                    val qSize = q.getOrNull(3)?.toLongOrNull() ?: 0L
                    val qName = try {
                        String(
                            Base64.decode(
                                q.getOrNull(4) ?: "",
                                Base64.URL_SAFE or Base64.NO_WRAP
                            ),
                            Charsets.UTF_8
                        )
                    } catch (_: Exception) {
                        ""
                    }
                    if (qIndex != null && qIndex >= 0 && qName.isNotEmpty()) {
                        TransferSession.start(false)
                        TransferSession.upsertQueueItem(
                            TransferSession.QueueItem(
                                qIndex, qName, qSize, qStatus,
                                if (qStatus ==
                                    TransferSession.QueueStatus.DONE ||
                                    qStatus ==
                                    TransferSession.QueueStatus.SKIPPED
                                ) qSize else 0L
                            )
                        )
                        if (activity.screen != "transfer") {
                            activity.beginTransfer(false)
                        }
                        activity.refreshTransferUi(false, force = true)
                    }
                    return
                }

                if (text.startsWith("REMOVE|")) {
                    val removedIndex =
                        text.substringAfter('|').toIntOrNull()
                    if (removedIndex != null) {
                        activity.nearbyRemoveQueueItem(
                            removedIndex, fromPeer = true
                        )
                    }
                    return
                }

                if (activity.awaitingProof) {
                    activity.client.disconnectFromEndpoint(id)
                    return
                }

                val parts = text.split("|", limit = 2)
                val fileId = parts[0].toLongOrNull() ?: return
                if (parts.size < 2) return

                activity.names[fileId] = parts[1]
                activity.saveIfReady(fileId)

            } else if (payload.type == Payload.Type.FILE) {

                if (activity.awaitingProof) {
                    activity.client.disconnectFromEndpoint(id)
                    return
                }

                activity.incoming[payload.id] = payload
                TransferSession.nextPendingIndex()?.let { queueIndex ->
                    activity.nearbyIncomingIndices[payload.id] = queueIndex
                }

                if (activity.screen != "transfer") {
                    activity.beginTransfer(false)
                }

                activity.show("File incoming...")
            }
        }

        override fun onPayloadTransferUpdate(
            id: String,
            update: PayloadTransferUpdate
        ) {
            val fileId = update.payloadId
            val sending = fileId == activity.sendingId

            if (!sending && fileId !in activity.incoming) return

            val now = SystemClock.elapsedRealtime()
            val start = activity.startTimes.getOrPut(fileId) { now }
            val seconds = max((now - start) / 1000.0, 0.5)
            val moved = update.bytesTransferred
            val speed = moved / 1048576.0 / seconds

            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> {
                    if (sending) {
                        val current = activity.nearbyQueue.firstOrNull()
                        activity.updateTransfer(
                            true,
                            current?.name ?: "",
                            moved,
                            update.totalBytes,
                            speed,
                            "nearby-send|${activity.nearbyDone}|" +
                                "${current?.uri}|${current?.name}|" +
                                "${current?.size}",
                            activity.nearbyQueueIndices.firstOrNull() ?: -1
                        )
                    } else {
                        if (activity.nearbyReceiveTotalFiles == 0) {
                            TransferSession.ensureFileQueue(
                                update.totalBytes,
                                activity.names[fileId] ?: ""
                            )
                        }
                        activity.updateTransfer(
                            false,
                            activity.names[fileId] ?: "",
                            moved,
                            update.totalBytes,
                            speed,
                            "nearby-recv|" +
                                "${activity.nearbyReceiveCompletedFiles}|" +
                                "${update.totalBytes}",
                            activity.nearbyIncomingIndices[fileId]
                                ?: TransferSession.nextPendingIndex() ?: -1
                        )
                    }
                }

                PayloadTransferUpdate.Status.SUCCESS -> {
                    activity.startTimes.remove(fileId)

                    if (sending) {
                        val finished =
                            activity.nearbyQueue.firstOrNull()

                        if (finished != null) {
                            activity.updateTransfer(
                                true,
                                finished.name,
                                update.totalBytes,
                                update.totalBytes,
                                speed,
                                "nearby-send|${activity.nearbyDone}|" +
                                    "${finished.uri}|${finished.name}|" +
                                    "${finished.size}",
                                activity.nearbyQueueIndices
                                    .firstOrNull() ?: -1
                            )
                            activity.completeTransferFile(true)
                            activity.nearbyQueue.removeAt(0)
                            if (activity.nearbyQueueIndices.isNotEmpty()) {
                                activity.nearbyQueueIndices.removeAt(0)
                            }
                            activity.items = activity.items - finished
                            activity.nearbyDoneBytes +=
                                maxOf(finished.size, 0L)

                            activity.addHistory(
                                finished.name,
                                finished.size,
                                true
                            )
                        }

                        activity.nearbyDone++
                        activity.nearbyRetryAttempts = 0
                        activity.nearbyLastSpeed = speed
                        activity.sendingId = null
                        activity.sendNextNearby()

                    } else {
                        activity.done += fileId
                        activity.saveIfReady(fileId)
                    }
                }

                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> {
                    activity.startTimes.remove(fileId)

                    when {
                        activity.nearbyRemovingCurrentIndex >= 0 -> {
                            val removedIndex =
                                activity.nearbyRemovingCurrentIndex
                            activity.nearbyRemovingCurrentIndex = -1
                            if (sending) {
                                activity.sendingId = null
                                if (activity.nearbyQueueIndices
                                        .firstOrNull() == removedIndex
                                ) {
                                    if (activity.nearbyQueue.isNotEmpty()) {
                                        activity.nearbyQueue.removeAt(0)
                                    }
                                    if (activity.nearbyQueueIndices
                                            .isNotEmpty()
                                    ) {
                                        activity.nearbyQueueIndices
                                            .removeAt(0)
                                    }
                                }
                                activity.show(
                                    "File removed. Continuing with " +
                                        "the next file."
                                )
                                if (!activity.nearbyPaused) {
                                    activity.sendNextNearby()
                                }
                            } else {
                                activity.incoming.remove(fileId)
                                activity.nearbyIncomingIndices
                                    .remove(fileId)
                                activity.show(
                                    "File removed. Waiting for " +
                                        "the next file."
                                )
                                TransferSession.waiting()
                                activity.refreshTransferUi(
                                    false, force = true
                                )
                            }
                        }

                        // Pause cancels the payload on purpose; the
                        // queue is kept and resume re-sends this file
                        // from the start (Nearby has no mid-file resume).
                        activity.nearbyPaused -> {
                            if (sending) activity.sendingId = null
                            else activity.incoming.remove(fileId)
                            activity.show(
                                "Paused. Resuming will re-send the current file."
                            )
                        }

                        TransferSession.cancelled -> {
                            if (sending) activity.sendingId = null
                            else activity.incoming.remove(fileId)
                        }

                        sending -> activity.sendFailed("Send failed")

                        else -> {
                            activity.incoming.remove(fileId)
                            activity.show(
                                "Receive failed. Ask the sender to send again."
                            )
                            TransferSession.waiting()
                        }
                    }
                }
            }
        }
    }
}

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
            show("Saved ✅ ${saveLocationName()}/$saved")
            TransferSession.waiting("Saved ✅ ${saveLocationName()}/$saved")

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
