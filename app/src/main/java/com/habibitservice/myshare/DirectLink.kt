package com.habibitservice.myshare

import android.net.wifi.p2p.WifiP2pInfo
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.PushbackInputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch

// ---------- Wi-Fi Direct: socket connection ----------
//
// One control socket (headers, offsets, hashes, acks) plus up to
// PARALLEL_STREAMS extra data sockets opened by the non-group-owner
// side. Large files are split into ranges sent in parallel over the
// data sockets; small files and old peers stay single-stream.
//
// Protocol v2 (peer hello received):
//   HELLO(10) version
//   FILE_START_V2(4) name size modified proposedStreams
//   RESUME_RANGES(5) actualStreams, absolute offset per range
//   ... range bytes (data sockets, or control socket if 1 stream)
//   HASHES(7) SHA-256 per range of the bytes sent in this session,
//             computed while streaming on both sides (single pass,
//             the file is never re-read for hashing)
//   SAVE_ACK(2) 1 saved / 0 save failed / 2 hash mismatch, resend
// Protocol v1 (no hello): original single-stream format, unchanged.

internal fun MainActivity.refreshDataChannels() {
    dataChannels = dataChannelMap.entries
        .sortedBy { it.key }
        .map { it.value }
}

internal fun MainActivity.tuneSocket(channel: SocketChannel) {
    try {
        channel.socket().tcpNoDelay = true
        channel.socket().sendBufferSize = TransferConfig.SOCKET_BUFFER
        channel.socket().receiveBufferSize = TransferConfig.SOCKET_BUFFER
    } catch (_: Exception) {
    }
}

internal fun MainActivity.startLink(info: WifiP2pInfo) {
    if (linking || dataOut != null) return
    // Group owner already listening: waiting for a peer is
    // not linking. Leaving linking=true here made idle
    // resets look busy and tear the QR group down.
    if (info.isGroupOwner && serverChannel?.isOpen == true) {
        return
    }

    linking = true
    show("Step 3/4: Connecting...")

    Thread {
        try {
            if (info.isGroupOwner) {
                // Same listener the QR direct address uses;
                // already open while receiving, so the group
                // address is served the moment the group forms.
                if (!startAcceptServer()) {
                    throw IOException("Could not listen")
                }
                // Listening only; peer has not connected yet.
                linking = false
            } else {
                val address = info.groupOwnerAddress?.hostAddress
                    ?: throw IOException("Sender address not found")

                var control: SocketChannel? = null
                var tries = 0
                while (control == null && tries < TransferConfig.CONNECTION_RETRIES) {
                    var candidate: SocketChannel? = null
                    try {
                        candidate = SocketChannel.open()
                        candidate.socket().receiveBufferSize =
                            TransferConfig.SOCKET_BUFFER
                        candidate.socket().sendBufferSize =
                            TransferConfig.SOCKET_BUFFER
                        // Bounded per try (was an unbounded
                        // blocking connect): the group owner's
                        // listener may lag group formation, so
                        // retry, but never hang on one attempt.
                        candidate.socket().connect(
                            InetSocketAddress(address, port),
                            3000
                        )
                        control = candidate
                    } catch (_: Exception) {
                        try { candidate?.close() } catch (_: Exception) {}
                        tries++
                        Thread.sleep(250)
                    }
                }

                val channel = control ?: throw IOException("Could not connect")
                tuneSocket(channel)
                setupControl(channel, viaP2pGroup = true)
                openDataChannels(address, port)
            }
        } catch (e: Exception) {
            if (dataOut == null && !intentionalStop) {
                runOnUiThread {
                    show("Connection failed. Please try again.")
                }
                linking = false
            }
        }
    }.start()
}

/**
 * Extra data sockets for parallel ranges, opened in
 * parallel so they are ready together instead of one
 * connect at a time. An old peer has no listener left,
 * these simply fail and the transfer stays single-stream.
 */
internal fun MainActivity.openDataChannels(address: String, targetPort: Int) {
    for (index in 0 until TransferConfig.PARALLEL_STREAMS) {
        Thread {
            try {
                val extra = SocketChannel.open()
                extra.socket().receiveBufferSize =
                    TransferConfig.SOCKET_BUFFER
                extra.socket().sendBufferSize =
                    TransferConfig.SOCKET_BUFFER
                extra.socket().connect(
                    InetSocketAddress(address, targetPort),
                    3000
                )
                tuneSocket(extra)
                val hello = ByteBuffer.wrap(
                    byteArrayOf(
                        DirectTransfer.MSG_DATA_CHANNEL,
                        index.toByte()
                    )
                )
                while (hello.hasRemaining()) extra.write(hello)
                dataChannelMap[index] = extra
                refreshDataChannels()
            } catch (_: Exception) {
            }
        }.start()
    }
}

internal fun MainActivity.handleAccepted(channel: SocketChannel) {
    if (nativeEngineActive) {
        // Native engine owns the link; stray/Kotlin data
        // channels must not join beside it.
        try { channel.close() } catch (_: Exception) {}
        return
    }
    try {
        // A stray connection (port scan, stale peer) must not
        // park this thread forever waiting for a first byte.
        try { channel.socket().soTimeout = 10000 } catch (_: Exception) {}
        val raw = PushbackInputStream(
            BufferedInputStream(channel.socket().getInputStream(), 262144), 1
        )
        val first = raw.read()
        if (first < 0) {
            // Connected and went away without speaking: not
            // a peer, never hand it to the control setup.
            try { channel.close() } catch (_: Exception) {}
            return
        }
        if (first == DirectTransfer.MSG_DATA_CHANNEL.toInt()) {
            val index = raw.read()
            try { channel.socket().soTimeout = 0 } catch (_: Exception) {}
            if (index >= 0) {
                dataChannelMap[index] = channel
                refreshDataChannels()
            }
            return
        }
        var qrAuth = false
        if (first == DirectTransfer.MSG_QR_AUTH.toInt()) {
            qrAuth = true
            // QR direct sender proving the session token from
            // the QR it scanned. A wrong or stale token (no
            // QR session waiting) is refused; discovery and
            // manual connects send no token and are unchanged.
            val token = DataInputStream(raw).readUTF()
            val expected = qrSecret
            if (expected.isEmpty() || !MessageDigest.isEqual(
                    token.toByteArray(), expected.toByteArray()
                )
            ) {
                try { channel.close() } catch (_: Exception) {}
                return
            }
            // Ack before the hello, so a refused sender knows
            // at once and falls back to discovery instead of
            // believing it connected.
            val ack = channel.socket().getOutputStream()
            ack.write(DirectTransfer.MSG_QR_AUTH.toInt())
            ack.flush()
        } else {
            raw.unread(first)
        }
        try { channel.socket().soTimeout = 0 } catch (_: Exception) {}
        CrashLog.note(this, "recv accept qrAuth=$qrAuth")
        // QR-authenticated over LAN/hotspot has no P2P group;
        // QR-authenticated from the group subnet (or any
        // unauthenticated group client) rides the group, so
        // group loss must tear it down.
        val remote = try {
            channel.socket().inetAddress?.hostAddress ?: ""
        } catch (_: Exception) {
            ""
        }
        val fromGroup = qrGroupSsid.isNotEmpty() &&
            remote.startsWith("192.168.49.")
        setupControl(
            channel, raw, viaP2pGroup = !qrAuth || fromGroup
        )
    } catch (_: Exception) {
        try { channel.close() } catch (_: Exception) {}
    }
}

internal fun MainActivity.setupControl(
    channel: SocketChannel,
    existingInput: PushbackInputStream? = null,
    viaP2pGroup: Boolean = false
) {
    if (dataOut != null) {
        CrashLog.note(this, "control refused: link already up")
        try { channel.close() } catch (_: Exception) {}
        return
    }

    val generation = synchronized(this) { ++controlGeneration }
    controlViaP2pGroup = viaP2pGroup
    CrashLog.note(
        this, "control connected gen=$generation viaP2p=$viaP2pGroup"
    )
    socket = channel.socket()
    val out = DataOutputStream(
        BufferedOutputStream(channel.socket().getOutputStream(), 262144)
    )
    val input = DataInputStream(
        existingInput ?: BufferedInputStream(
            channel.socket().getInputStream(), 262144
        )
    )
    dataOut = out
    peerVersion = 1
    deviceInfoSent = false
    peerDeviceInfo = ""
    helloLatch = CountDownLatch(1)

    TransferSession.socketCloser = {
        // A stale closer must not close the current link.
        if (generation == controlGeneration) {
            try { channel.close() } catch (_: Exception) {}
            dataChannels.forEach { try { it.close() } catch (_: Exception) {} }
            try { serverChannel?.close() } catch (_: Exception) {}
        }
    }

    // Hello handshake: v6 only when the native engine library
    // actually loads on this phone, otherwise announce v5 so
    // the peer stays on the Kotlin protocol.
    try {
        synchronized(sendLock) {
            out.writeByte(DirectTransfer.MSG_HELLO.toInt())
            out.writeByte(
                if (nativeAvailable()) {
                    TransferConfig.PROTOCOL_VERSION
                } else {
                    5
                }
            )
            out.flush()
        }
    } catch (_: Exception) {
    }

    runOnUiThread { onConnected() }

    Thread {
        try {
            readLoop(input, out)
            CrashLog.note(this, "control EOF gen=$generation")
        } catch (e: Exception) {
            CrashLog.note(
                this,
                "control read ended gen=$generation " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        }
        runOnUiThread {
            if (nativeEngineActive) {
                // Read loop handed the socket to the C++ engine
                // (or acked its start); the native send/receive
                // handler owns completion and cleanup.
                CrashLog.note(
                    this, "control read loop yielded to native engine"
                )
            } else if (generation == controlGeneration &&
                dataOut === out
            ) {
                linkLost(true, generation)
            } else {
                // Stale socket ending: a newer link owns the
                // session now, this EOF must not kill it.
                CrashLog.noteThrottled(
                    this, "stale-eof",
                    "stale control EOF ignored gen=$generation " +
                        "current=$controlGeneration"
                )
            }
        }
    }.start()
}

// Message types: 1 file start v1, 2 save ack, 3 resume offset v1,
// 4 file start v2, 5 resume ranges, 7 session hashes, 10 hello.
internal fun MainActivity.readLoop(
    input: DataInputStream,
    out: DataOutputStream
) {
    val buffer = ByteArray(DirectTransfer.BUFFER_SIZE)

    while (true) {
        when (input.readByte().toInt()) {

            1 -> receiveFile(input, out, buffer)

            4 -> receiveFileV2(input, out, false)

            14 -> receiveFileV2(input, out, true)

            15 -> {
                // Queue manifest: lets the receiver show overall
                // progress (all files) beside the running file.
                val queueFiles = input.readInt()
                val queueBytes = input.readLong()
                val queueDoneFiles = input.readInt()
                val queueDoneBytes = input.readLong()
                CrashLog.note(
                    this,
                    "recv manifest v4 files=$queueFiles bytes=$queueBytes"
                )
                if (queueFiles > 0 && queueBytes >= 0 &&
                    queueDoneFiles in 0..queueFiles && queueDoneBytes >= 0
                ) {
                    TransferSession.start(false)
                    TransferSession.beginQueue(
                        queueFiles, queueBytes,
                        queueDoneFiles, queueDoneBytes
                    )
                    runOnUiThread {
                        if (screen != "transfer") beginTransfer(false)
                        refreshTransferUi(false, force = true)
                    }
                }
            }

            16 -> {
                // Queue manifest with the full file list (v5).
                val queueFiles = input.readInt()
                val queueBytes = input.readLong()
                val queueDoneFiles = input.readInt()
                val queueDoneBytes = input.readLong()
                val entryCount = input.readInt()
                val entries = mutableListOf<TransferSession.QueueItem>()
                repeat(entryCount.coerceIn(0, 10000)) {
                    val entryIndex = input.readInt()
                    val entryName = input.readUTF()
                    val entrySize = input.readLong()
                    val entryStatus = when (input.readByte().toInt()) {
                        1 -> TransferSession.QueueStatus.DONE
                        2 -> TransferSession.QueueStatus.SKIPPED
                        3 -> TransferSession.QueueStatus.REMOVED
                        else -> TransferSession.QueueStatus.PENDING
                    }
                    entries += TransferSession.QueueItem(
                        entryIndex, entryName, entrySize, entryStatus,
                        if (entryStatus == TransferSession.QueueStatus.DONE ||
                            entryStatus == TransferSession.QueueStatus.SKIPPED
                        ) entrySize else 0L
                    )
                }
                CrashLog.note(
                    this,
                    "recv manifest v5 files=$queueFiles bytes=$queueBytes " +
                        "entries=${entries.size}"
                )
                if (queueFiles >= 0 && queueBytes >= 0) {
                    TransferSession.start(false)
                    TransferSession.setQueueItems(
                        entries, queueDoneFiles, queueDoneBytes
                    )
                    runOnUiThread {
                        if (screen != "transfer") beginTransfer(false)
                        refreshTransferUi(false, force = true)
                    }
                }
            }

            17 -> {
                // Peer removed a pending file from the queue.
                val removedIndex = input.readInt()
                directRemoveQueueItem(removedIndex, fromPeer = true)
            }

            18 -> {
                // Peer removed the running file. On the sender this
                // aborts just that file and reconnects for the rest;
                // on the receiver the sender is about to do the same.
                val removedIndex = input.readInt()
                directRemoveQueueItem(removedIndex, fromPeer = true)
            }

            2 -> {
                ackCode = input.readByte().toInt()
                CrashLog.note(this, "send ack received code=$ackCode")
                ackOk = ackCode == 1
                ackLatch?.countDown()
            }

            3 -> {
                offsetValue = input.readLong()
                offsetLatch?.countDown()
            }

            5 -> {
                val actual = input.readInt()
                CrashLog.note(this, "send ranges reply actual=$actual")
                when {
                    actual > 0 -> {
                        val offsets = LongArray(actual) { input.readLong() }
                        rangesValue = longArrayOf(actual.toLong()) + offsets
                    }
                    actual == -4 -> {
                        // Delta offer: block size + per-block hashes
                        deltaBlockSize = input.readInt()
                        val count = input.readInt()
                        deltaBlockHashes = List(count) {
                            ByteArray(32).also { hash -> input.readFully(hash) }
                        }
                        rangesValue = longArrayOf(-4L)
                    }
                    else -> rangesValue = longArrayOf(actual.toLong())
                }
                rangesLatch?.countDown()
            }

            10 -> {
                peerVersion = input.readByte().toInt()
                CrashLog.note(this, "hello received peerVersion=$peerVersion")
                helloLatch?.countDown()
                // v7 peers exchange device info (message 22);
                // older peers never see it.
                sendDeviceInfoIfNeeded(out)
            }

            MSG_DEVICE_INFO -> {
                handleDeviceInfo(input.readUTF())
            }

            MSG_NATIVE_START -> {
                // Sender hands the link to the C++ engine. This
                // thread becomes the native receiver; returning
                // afterwards ends the Kotlin read loop.
                val token = input.readUTF()
                CrashLog.note(this, "native start received")
                receiveNative(token, out)
                return
            }

            MSG_NATIVE_ACK -> {
                // Receiver acked native start. Stop reading here
                // so this buffered reader cannot consume native
                // protocol bytes; the send thread takes the fd.
                CrashLog.note(this, "native ack received")
                nativeAckLatch?.countDown()
                return
            }

            else -> throw IOException("Unknown data")
        }
    }
}

internal fun MainActivity.reportReceiving(value: Boolean) {
    receivingNow = value
}
