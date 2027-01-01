package com.habibitservice.myshare

import android.os.ParcelFileDescriptor
import android.os.Handler
import android.os.Looper
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Sends one file. Returns (bytes sent this session, ack code).
 * Ack: 1 saved, 0 save failed, 2 hash mismatch (resend).
 */
internal fun MainActivity.sendDirectOne(
    item: Item,
    out: DataOutputStream,
    noDelta: Boolean,
    onProgress: (itemDone: Long, itemSize: Long) -> Unit
): Pair<Long, Int> {
    val pfd = contentResolver.openFileDescriptor(item.uri, "r")
        ?: throw IOException("Could not open file: ${item.name}")

    try {
        var size = pfd.statSize
        if (size < 0) size = item.size
        if (size < 0) throw IOException("Could not get file size: ${item.name}")

        val source = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        val channel = source.channel

        if (peerVersion < 2) {
            return sendDirectOneV1(item, out, source, size, onProgress)
        }

        // Restored simple engine: single stream always.
        val proposed = 1

        val ackWait = CountDownLatch(1)
        ackOk = false
        ackLatch = ackWait

        // Dedup: offer the cached full-file hash if we have one.
        // No cached hash means no extra read pass unless the
        // receiver asks (it only asks when a candidate exists).
        val hashKey = "send|${item.uri}|$size|${item.modified}"
        // Never offer a hash for a large file: it makes the
        // receiver hash its whole copy before replying.
        // Restored engine: never offer a hash, never wait for
        // dedup/delta checking. Bytes stream immediately.
        var fullHash: ByteArray? = null
        CrashLog.note(
            this,
            "send file name=${item.name} size=$size " +
                "proposed=$proposed cachedHash=${fullHash != null}"
        )
        show("Sending file info: ${item.name}")

        fun sendHeader() {
            synchronized(sendLock) {
                if (peerVersion >= 3) {
                    out.writeByte(14)
                    out.writeUTF(item.name)
                    out.writeLong(size)
                    out.writeLong(item.modified)
                    out.writeInt(proposed)
                    var options = 0
                    if (fullHash != null) options = options or 1
                    options = options or 2 // no dedup/delta
                    out.writeByte(options)
                    fullHash?.let { out.write(it) }
                } else {
                    out.writeByte(4)
                    out.writeUTF(item.name)
                    out.writeLong(size)
                    out.writeLong(item.modified)
                    out.writeInt(proposed)
                }
                out.flush()
            }
        }

        fun awaitReply(wait: CountDownLatch): LongArray {
            var waitedSec = 0
            while (!wait.await(1, TimeUnit.SECONDS)) {
                waitedSec++
                if (TransferSession.cancelled) {
                    throw IOException("Cancelled")
                }
                if (waitedSec % 5 == 0) {
                    show(
                        "Waiting for the other phone… " +
                            "${waitedSec}s (keep My Share open " +
                            "on both phones)"
                    )
                    CrashLog.note(
                        this,
                        "send still waiting for reply ${waitedSec}s"
                    )
                }
                if (waitedSec >=
                    TransferConfig.REPLY_TIMEOUT_SECONDS
                ) {
                    CrashLog.note(
                        this,
                        "send reply timeout after ${waitedSec}s"
                    )
                    throw IOException(
                        "The other phone did not respond. " +
                            "Keep My Share open on both phones " +
                            "and tap Send again"
                    )
                }
            }
            CrashLog.note(
                this,
                "send reply after ${waitedSec}s code=" +
                    "${rangesValue.firstOrNull()}"
            )
            return rangesValue
        }

        val firstWait = CountDownLatch(1)
        rangesLatch = firstWait
        sendHeader()
        CrashLog.note(this, "send header sent name=${item.name} size=$size")
        show("Waiting for the other phone to accept: ${item.name}")
        var reply = awaitReply(firstWait)

        // Receiver has a candidate copy and wants our hash.
        if (reply.isNotEmpty() && reply[0] == -3L) {
            if (fullHash == null) {
                show("Checking if the other phone already has this file… 0%")
                CrashLog.note(this, "send hash check start size=$size")
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteBuffer.allocateDirect(
                    TransferConfig.STREAM_BUFFER
                )
                var position = 0L
                while (position < size) {
                    if (!TransferSession.awaitIfPaused()) {
                        throw IOException("Cancelled")
                    }
                    buffer.clear()
                    buffer.limit(
                        minOf(buffer.capacity().toLong(), size - position)
                            .toInt()
                    )
                    val n = channel.read(buffer, position)
                    if (n < 0) throw IOException("File changed while checking")
                    buffer.flip()
                    digest.update(buffer)
                    position += n
                    if (size > 0 && position % (16L * 1024 * 1024) < n) {
                        val pct = position * 100 / size
                        show(
                            "Checking if the other phone already " +
                                "has this file… $pct%"
                        )
                    }
                }
                CrashLog.note(this, "send hash check done")
                fullHash = digest.digest()
                HashCache.put(this, hashKey, fullHash)
            }
            synchronized(sendLock) {
                out.writeByte(11)
                out.write(fullHash)
                out.flush()
            }
            reply = awaitReply(CountDownLatch(1).also { rangesLatch = it })
        }

        // Dedup skip: identical file already on the receiver.
        if (reply.isNotEmpty() && reply[0] == -2L) {
            return 0L to 4
        }

        // Delta offer.
        if (reply.isNotEmpty() && reply[0] == -4L) {
            val hash = fullHash
                ?: throw IOException("Delta without file hash")
            val deltaResult = sendDelta(
                item, out, channel, size, hash, onProgress
            )
            if (deltaResult != null) return deltaResult
            // Aborted: receiver now sends the normal ranges reply.
            reply = awaitReply(CountDownLatch(1).also { rangesLatch = it })
        }

        val streams = if (reply.isNotEmpty()) reply[0].toInt() else 0
        if (streams <= 0) {
            throw IOException("No space on the receiver's phone")
        }
        val offsets = LongArray(streams) { reply.getOrElse(it + 1) { 0L } }
        val ranges = splitRanges(size, streams)
        for (i in ranges.indices) {
            if (offsets[i] < ranges[i].first || offsets[i] > ranges[i].second) {
                throw IOException("Invalid resume offset")
            }
        }

        CrashLog.note(
            this,
            "send streaming streams=$streams offsets=" +
                offsets.joinToString(",")
        )
        show("Step 4/4: Sending: ${item.name}")
        val digests = Array(streams) { MessageDigest.getInstance("SHA-256") }
        val sentPerRange = LongArray(streams)
        val errors = arrayOfNulls<Exception>(streams)

        fun sendRange(index: Int) {
            val range = ranges[index]
            var position = offsets[index]
            val buffer = ByteBuffer.allocateDirect(TransferConfig.STREAM_BUFFER)
            val dataChannel = if (streams > 1) dataChannels[index] else null

            while (position < range.second) {
                if (!TransferSession.awaitIfPaused()) {
                    throw IOException("Cancelled")
                }
                buffer.clear()
                buffer.limit(
                    minOf(buffer.capacity().toLong(), range.second - position)
                        .toInt()
                )
                val n = channel.read(buffer, position)
                if (n < 0) {
                    throw IOException("File changed during transfer: ${item.name}")
                }
                buffer.flip()
                // Hash while streaming: the file is read exactly once.
                digests[index].update(buffer.duplicate())

                if (dataChannel != null) {
                    while (buffer.hasRemaining()) dataChannel.write(buffer)
                } else {
                    synchronized(sendLock) {
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        out.write(bytes)
                    }
                }

                position += n
                sentPerRange[index] = position - offsets[index]
                val itemDone = ranges.indices.sumOf {
                    (offsets[it] - ranges[it].first) + sentPerRange[it]
                }
                onProgress(itemDone, size)
            }
        }

        if (streams == 1) {
            sendRange(0)
            synchronized(sendLock) { out.flush() }
        } else {
            val threads = ranges.indices.map { index ->
                Thread {
                    try {
                        sendRange(index)
                    } catch (e: Exception) {
                        errors[index] = e
                    }
                }.apply { start() }
            }
            threads.forEach { it.join() }
            errors.firstOrNull { it != null }?.let { throw it }
        }

        synchronized(sendLock) {
            out.writeByte(7)
            digests.forEach { out.write(it.digest()) }
            out.flush()
        }

        var acked = false
        var waited = 0
        while (!acked && waited < 600 && dataOut != null) {
            acked = ackWait.await(1, TimeUnit.SECONDS)
            waited++
        }
        if (!acked) throw IOException("No confirmation received")

        // ackLatch only carried ok/not-ok in v1; v2 reuses ackOk plus
        // ackCode for the hash-mismatch case.
        return sentPerRange.sum() to ackCode
    } finally {
        try { pfd.close() } catch (_: Exception) {}
    }
}

internal fun MainActivity.sendDirectOneV1(
    item: Item,
    out: DataOutputStream,
    source: ParcelFileDescriptor.AutoCloseInputStream,
    size: Long,
    onProgress: (itemDone: Long, itemSize: Long) -> Unit
): Pair<Long, Int> {
    val offsetWait = CountDownLatch(1)
    val ackWait = CountDownLatch(1)
    offsetValue = 0L
    ackOk = false
    offsetLatch = offsetWait
    ackLatch = ackWait

    var sentFrom = 0L

    synchronized(sendLock) {
        out.writeByte(1)
        out.writeUTF(item.name)
        out.writeLong(size)
        out.writeLong(item.modified)
        out.flush()

        if (!offsetWait.await(30, TimeUnit.SECONDS)) {
            throw IOException("Receiver did not respond")
        }
        val offset = offsetValue
        if (offset < 0) throw IOException("No space on the receiver's phone")
        if (offset > size) throw IOException("Invalid offset")
        sentFrom = offset

        if (offset > 0) DirectTransfer.skipTo(source, offset)

        val buffer = ByteArray(TransferConfig.STREAM_BUFFER)
        var sent = offset
        while (sent < size) {
            if (!TransferSession.awaitIfPaused()) {
                throw IOException("Cancelled")
            }
            val want = minOf(buffer.size.toLong(), size - sent).toInt()
            val n = source.read(buffer, 0, want)
            if (n < 0) {
                throw IOException("File changed during transfer: ${item.name}")
            }
            out.write(buffer, 0, n)
            sent += n
            onProgress(sent, size)
        }
        out.flush()
    }

    var acked = false
    var waited = 0
    while (!acked && waited < 600 && dataOut != null) {
        acked = ackWait.await(1, TimeUnit.SECONDS)
        waited++
    }
    if (!acked) throw IOException("No confirmation received")

    return (size - sentFrom) to if (ackOk) 1 else 0
}


/**
 * Removes one queue file on the Direct transport, from either phone.
 *
 * Pending file: marked removed on both sides (message 17), the
 * sender skips it, overall totals shrink immediately.
 *
 * Running file: there is no clean in-band way to abort one file on
 * the socket protocol (bytes already in flight on the control/data
 * sockets cannot be un-read), so the link is closed and the queue
 * reconnects for the remaining files (message 18 informs the peer).
 * The partial file stays on the receiver, so sending that file
 * again later still resumes. Removing while paused keeps the pause;
 * removing while reconnecting just drops the file from the retry
 * queue and the next manifest syncs both sides.
 */
internal fun MainActivity.directRemoveQueueItem(
    index: Int,
    fromPeer: Boolean = false
) {
    if (nativeEngineActive) {
        // The native manifest is fixed for the whole queue, so
        // removing one file stops the native transfer instead
        // of silently sending a removed file. Resume state is
        // kept; reconnect to send the rest.
        TransferSession.removeQueueItem(index)
        intentionalStop = true
        try {
            NativeTransfer.nativeCancel()
        } catch (e: Throwable) {
            CrashLog.note(this, "native cancel failed: ${e.message}")
        }
        show(
            "File removed. Transfer stopped — " +
                "reconnect to send the rest."
        )
        refreshTransferUi(TransferSession.sending, force = true)
        return
    }
    val item = TransferSession.queueItem(index) ?: return
    if (item.status == TransferSession.QueueStatus.DONE ||
        item.status == TransferSession.QueueStatus.SKIPPED ||
        item.status == TransferSession.QueueStatus.REMOVED
    ) {
        return
    }
    val inRetryQueue = directRetryIndices.contains(index)
    val running = !inRetryQueue && (
        item.status == TransferSession.QueueStatus.RUNNING ||
            index == directCurrentQueueIndex ||
            index == TransferSession.currentQueueIndex
        )

    TransferSession.removeQueueItem(index) ?: return
    if (role == 1) {
        directQueueTotalFiles = TransferSession.totalFiles
        directQueueTotalBytes = TransferSession.overallBytesTotal
    }

    if (!fromPeer) {
        try {
            val out = dataOut
            if (out != null) {
                synchronized(sendLock) {
                    out.writeByte(if (running) 18 else 17)
                    out.writeInt(index)
                    out.flush()
                }
            }
        } catch (_: Exception) {
            // Link already down; the next queue manifest syncs the
            // removed status to the peer.
        }
    }

    if (inRetryQueue && dataOut == null) {
        val pairs = directRetryQueue.zip(directRetryIndices)
            .filter { it.second != index }
        directRetryQueue = pairs.map { it.first }
        directRetryIndices = pairs.map { it.second }
        refreshTransferUi(TransferSession.sending, force = true)
        if (directRetryQueue.isEmpty() && TransferSession.queueComplete) {
            show("File removed. No files left in the queue.")
            endTransferSession(true, "File removed")
        }
        return
    }

    if (running) {
        directCancelCurrentIndex = index
        if (role == 1) {
            // Prepare the remaining queue before closing the link so
            // linkLost does not end the session; the sender thread's
            // cancel-current handler schedules the reconnect.
            val position = directActiveIndices.indexOf(index)
            val remaining = directActiveList.withIndex()
                .filter { (pos, _) ->
                    pos > position &&
                        !TransferSession.isRemoved(
                            directActiveIndices.getOrElse(pos) { pos }
                        )
                }
            directRetryQueue = remaining.map { it.value }
            directRetryIndices = remaining.map { pair ->
                directActiveIndices.getOrElse(pair.index) { pair.index }
            }
        }
        try { socket?.close() } catch (_: Exception) {}
        dataChannels.forEach { try { it.close() } catch (_: Exception) {} }
    }

    refreshTransferUi(TransferSession.sending, force = true)
}

internal fun MainActivity.linkLost(
    announce: Boolean,
    generation: Long? = null
) {
    if (generation != null && generation != controlGeneration) {
        CrashLog.noteThrottled(
            this, "stale-linkLost",
            "stale linkLost ignored gen=$generation " +
                "current=$controlGeneration"
        )
        return
    }
    val hadLink = dataOut != null || socket != null
    val hadServer = serverSocket != null || serverChannel != null
    // linking alone is not busy: as group owner startLink
    // sets it while merely waiting for a peer, so counting
    // it made every idle reset log + removeGroup().
    val busy = sendingNow || receivingNow ||
        TransferSession.active
    if (!hadLink && dataChannels.isEmpty() && !busy) {
        // Idle reset: no peer link, nothing was lost. Truly
        // silent (no log, no generation bump) even though the
        // accept server is open — hadServer made every idle
        // reset log linkLost hadLink=false and removeGroup(),
        // so the QR group was recreated with a new SSID every
        // few seconds while Receive stayed open.
        val waitingReceive = role == 2 && screen == "radar" &&
            qrId.isNotEmpty() && !intentionalStop
        if (waitingReceive) return
        linking = false
        // Leaving Receive/Cancel: tear down server + group
        // silently.
        try { serverSocket?.close() } catch (_: Exception) {}
        try { serverChannel?.close() } catch (_: Exception) {}
        serverSocket = null
        serverChannel = null
        // Do NOT removeGroup()/clear the QR group here:
        // it persists across cancel/re-entry so the SSID
        // (and QR) stays stable. Explicit exit leaves the
        // group for the next Receive to reuse.
        qrGroupCreating = false
        controlViaP2pGroup = false
        peerVersion = 1
        receivingNow = false
        helloLatch?.countDown()
        rangesLatch?.countDown()
        ackLatch?.countDown()
        offsetLatch?.countDown()
        return
    }
    CrashLog.note(
        this,
        "linkLost announce=$announce gen=$controlGeneration " +
            "viaP2p=$controlViaP2pGroup sending=$sendingNow " +
            "receiving=$receivingNow hadLink=$hadLink"
    )
    // Invalidate the ending link so its read thread / closer
    // can never act on a link that replaces it.
    synchronized(this) { controlGeneration++ }
    controlViaP2pGroup = false

    try { socket?.close() } catch (_: Exception) {}
    try { serverSocket?.close() } catch (_: Exception) {}
    try { serverChannel?.close() } catch (_: Exception) {}
    dataChannels.forEach { try { it.close() } catch (_: Exception) {} }
    dataChannelMap.clear()
    dataChannels = emptyList()

    dataOut = null
    socket = null
    serverSocket = null
    serverChannel = null
    linking = false
    peerVersion = 1
    helloLatch?.countDown()
    rangesLatch?.countDown()
    ackLatch?.countDown()
    offsetLatch?.countDown()
    receivingNow = false

    // Keep our own QR group alive for the next Receive;
    // only leave a group we merely joined as sender.
    if (qrGroupSsid.isEmpty()) {
        val manager = p2p
        val currentChannel = channel
        if (manager != null && currentChannel != null) {
            try { manager.removeGroup(currentChannel, null) } catch (_: Exception) {}
        }
    }

    if (!hadLink) return

    when {
        intentionalStop || TransferSession.cancelled -> {
            sendingNow = false
            if (TransferSession.active) {
                endTransferSession(false, "Disconnected")
            }
        }

        directRetryQueue.isNotEmpty() -> {
            // Sender auto-reconnect already scheduled in sendDirect.
            tTitle?.text = "Reconnecting"
        }

        TransferSession.queueComplete && TransferSession.active -> {
            sendingNow = false
            receivingNow = false
            refreshTransferUi(TransferSession.sending, force = true)
            endTransferSession(true, "All files sent")
        }

        role == 2 && TransferSession.active &&
            directRetryAttempts < TransferConfig.RECONNECT_ATTEMPTS -> {
            directRetryAttempts++
            // Reopen the listener almost at once: the sender
            // now auto-retries a stalled native start after
            // 2s (preview33), and a closed listener would
            // refuse that retry. The QR id/secret survive
            // onConnected, so its token is still accepted.
            val delaySec = 1L
            val note = "Connection lost. Waiting for the sender to " +
                "reconnect (attempt $directRetryAttempts/" +
                "${TransferConfig.RECONNECT_ATTEMPTS})…"
            TransferSession.clearCurrentCancel()
            directCancelCurrentIndex = -1
            TransferSession.reconnecting(note)
            show(note)
            Handler(Looper.getMainLooper()).postDelayed({
                if (role == 2 && !intentionalStop &&
                    TransferSession.active && dataOut == null
                ) {
                    directWait()
                }
            }, delaySec * 1000)
        }

        announce -> {
            sendingNow = false
            tTitle?.text = "Disconnected"
            show(
                if (failNote.isNotEmpty()) failNote + "\n" + resumeHint
                else "Disconnected"
            )
            if (TransferSession.active) {
                endTransferSession(false, "Disconnected")
            }
        }
    }

    failNote = ""
}
