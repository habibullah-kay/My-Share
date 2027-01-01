package com.habibitservice.myshare

import android.annotation.SuppressLint
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.ParcelFileDescriptor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.File
import java.io.IOException
import java.io.PushbackInputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object DirectTransfer {

    const val PORT = 8988
    const val BUFFER_SIZE = 256 * 1024

    const val FILE_START: Byte = 1
    const val SAVE_ACK: Byte = 2
    const val RESUME_OFFSET: Byte = 3
    const val MSG_HELLO: Byte = 10
    const val MSG_DATA_CHANNEL: Byte = 20
    const val META_MAGIC = 0x4D53524D

    fun skipTo(input: FileInputStream, offset: Long) {
        require(offset >= 0) { "Invalid file offset" }

        try {
            input.channel.position(offset)
        } catch (_: Exception) {
            var remaining = offset
            val buffer = ByteArray(64 * 1024)

            while (remaining > 0) {
                val count = input.read(
                    buffer,
                    0,
                    minOf(buffer.size.toLong(), remaining).toInt()
                )

                if (count < 0) {
                    throw IOException("File is too small")
                }

                remaining -= count
            }
        }
    }
}

// ---------- Wi-Fi Direct: discovery and connection ----------

internal fun MainActivity.p2pListener(ok: String?): WifiP2pManager.ActionListener {
    val activity = this

    return object : WifiP2pManager.ActionListener {

        override fun onSuccess() {
            if (ok != null) activity.show(ok)
        }

        override fun onFailure(reason: Int) {
            when (reason) {
                WifiP2pManager.P2P_UNSUPPORTED ->
                    if (!activity.autoFallbackUsed) {
                        activity.switchToNearby(activity.role == 2)
                    } else {
                        activity.show("Could not start. Please try again.")
                    }
                WifiP2pManager.BUSY ->
                    activity.show(
                        "Phone is busy, please try again in a moment"
                    )
                else -> if (activity.currentNeed() != null) {
                    activity.showStartProblem(
                        retry = {
                            if (activity.role == 2) {
                                activity.receive()
                            } else {
                                activity.discover()
                            }
                        },
                        fallback = "Could not start. Please try again."
                    )
                } else if (!activity.autoFallbackUsed) {
                    // Direct could not start and no switch is
                    // off: fall back to Nearby automatically.
                    activity.switchToNearby(activity.role == 2)
                } else {
                    activity.show(
                        "Could not start. Check that Wi-Fi " +
                            "and Location are on, then try again."
                    )
                }
            }
        }
    }
}

@SuppressLint("MissingPermission")
internal fun MainActivity.directWait() {
    val manager = p2p
    val currentChannel = channel

    if (manager == null || currentChannel == null) {
        if (!autoFallbackUsed) {
            switchToNearby(receiving = true)
        } else {
            show("Could not start. Please try again.")
        }
        return
    }

    try {
        manager.discoverPeers(
            currentChannel,
            p2pListener(
                "Waiting for the sender…"
            )
        )
    } catch (_: SecurityException) {
        showStartProblem(
            retry = { receive() },
            fallback = "Permission is needed to connect. " +
                "Allow it, then try again."
        )
    }
}

@SuppressLint("MissingPermission")
internal fun MainActivity.directSearch() {
    val manager = p2p
    val currentChannel = channel

    if (manager == null || currentChannel == null) {
        if (!autoFallbackUsed) {
            switchToNearby(receiving = false)
        } else {
            show("Could not start. Please try again.")
        }
        return
    }

    searching = true

    try {
        manager.discoverPeers(
            currentChannel,
            p2pListener("Searching for phones...")
        )
    } catch (_: SecurityException) {
        showStartProblem(
            retry = { discover() },
            fallback = "Permission is needed to connect. " +
                "Allow it, then try again."
        )
    }
}

@SuppressLint("MissingPermission")
internal fun MainActivity.loadPeers() {
    val manager = p2p ?: return
    val currentChannel = channel ?: return

    try {
        manager.requestPeers(currentChannel) { list ->
            showPeers(list.deviceList.toList())
        }
    } catch (_: SecurityException) {
        showStartProblem(
            retry = null,
            fallback = "Permission is needed to connect. " +
                "Allow it, then try again."
        )
    }
}

internal fun MainActivity.showPeers(devices: List<WifiP2pDevice>) {
    // While receiving, phones seen nearby appear as blips on
    // the radar (first at the bottom-right, with brand badge
    // and name); the connection flow itself is unchanged.
    if (role == 2 && screen == "radar") {
        val names = devices
            .filter { it.deviceAddress != ownP2pAddress }
            .map {
                (it.deviceName ?: "").ifBlank { it.deviceAddress ?: "" }
            }
            .filter { it.isNotBlank() }
        if (names != foundPeerNames) {
            val firstFound = foundPeerNames.isEmpty() && names.isNotEmpty()
            foundPeerNames.clear()
            foundPeerNames.addAll(names)
            refreshRadarPeers()
            if (firstFound) show("Phone found: ${names.first()}")
        }
        return
    }

    if (!searching) return

    deviceItems = devices
    deviceRefresh?.invoke()

    if (devices.isEmpty()) {
        show("Searching for phones...")
        return
    }

    val pairing = pairName.isNotEmpty() || pairAddr.isNotEmpty()

    if (pairing) {
        if (pairConnecting) return

        val byAddress = devices.firstOrNull {
            pairAddr.isNotEmpty() && it.deviceAddress.equals(pairAddr, true)
        }

        val match = byAddress ?: devices.firstOrNull {
            pairName.isNotEmpty() && it.deviceName == pairName
        }

        if (match != null) {
            pairConnecting = true
            connectTo(match)
            return
        }

        show("Searching for “$pairName”… if not found, choose from the list:")
    } else {
        show("Choose a phone:")
    }
}

@SuppressLint("MissingPermission")
internal fun MainActivity.connectTo(device: WifiP2pDevice) {
    lastDirectDevice = device
    val manager = p2p ?: return
    val currentChannel = channel ?: return
    val activity = this

    val config = WifiP2pConfig()
    config.deviceAddress = device.deviceAddress
    config.wps.setup = WpsInfo.PBC
    config.groupOwnerIntent = 0

    show("Request sent.\nAccept the incoming request on the other phone.")

    try {
        manager.connect(
            currentChannel,
            config,
            object : WifiP2pManager.ActionListener {

                override fun onSuccess() {}

                override fun onFailure(reason: Int) {
                    activity.pairConnecting = false
                    activity.showStartProblem(
                        retry = null,
                        fallback = "Connection request failed. " +
                            "Please try again."
                    )
                }
            }
        )
    } catch (_: SecurityException) {
        pairConnecting = false
        showStartProblem(
            retry = null,
            fallback = "Permission is needed to connect. " +
                "Allow it, then try again."
        )
    }
}

@SuppressLint("MissingPermission")
internal fun MainActivity.checkConnection() {
    val manager = p2p ?: return
    val currentChannel = channel ?: return

    try {
        manager.requestConnectionInfo(currentChannel) { info ->
            if (info != null && info.groupFormed) {
                startLink(info)
            } else if (dataOut != null) {
                linkLost(true)
            }
        }
    } catch (_: SecurityException) {
        showStartProblem(
            retry = null,
            fallback = "Permission is needed to connect. " +
                "Allow it, then try again."
        )
    }
}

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

/**
 * Local address of this phone on the Wi-Fi Direct group interface.
 * As group owner the group address is reported by the framework (usually
 * 192.168.49.1); if it is missing we fall back to the interface address so
 * the server still binds to a single, group-only address instead of 0.0.0.0.
 */
private fun groupOwnerAddress(info: WifiP2pInfo): String {
    info.groupOwnerAddress?.hostAddress?.let { return it }

    return NetworkInterface.getNetworkInterfaces()
        ?.toList()
        ?.firstOrNull { iface ->
            iface.isUp && !iface.isLoopback &&
                iface.name.startsWith("p2p", ignoreCase = true)
        }
        ?.inetAddresses
        ?.toList()
        ?.firstOrNull { it is Inet4Address }
        ?.hostAddress
        ?: throw IOException("Group owner address not found")
}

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

    linking = true
    show("Connecting...")

    Thread {
        try {
            if (info.isGroupOwner) {
                val server = ServerSocketChannel.open()
                server.socket().reuseAddress = true
                server.socket().receiveBufferSize = TransferConfig.SOCKET_BUFFER
                // Bind only to the Wi-Fi Direct group interface, never to
                // 0.0.0.0: the peer reaches us on the group owner address,
                // and nothing else on another network (mobile data, home
                // Wi-Fi) should be able to open a control socket.
                server.bind(
                    InetSocketAddress(
                        InetAddress.getByName(groupOwnerAddress(info)),
                        port
                    )
                )
                serverChannel = server
                serverSocket = server.socket()

                // Accept loop: control socket first, then data sockets.
                while (true) {
                    val channel = server.accept()
                    tuneSocket(channel)
                    Thread { handleAccepted(channel) }.start()
                }
            } else {
                val address = info.groupOwnerAddress?.hostAddress
                    ?: throw IOException("Sender address not found")

                var control: SocketChannel? = null
                var tries = 0
                while (control == null && tries < TransferConfig.CONNECTION_RETRIES) {
                    try {
                        val candidate = SocketChannel.open()
                        candidate.socket().receiveBufferSize =
                            TransferConfig.SOCKET_BUFFER
                        candidate.socket().sendBufferSize =
                            TransferConfig.SOCKET_BUFFER
                        candidate.connect(InetSocketAddress(address, port))
                        control = candidate
                    } catch (_: Exception) {
                        tries++
                        Thread.sleep(500)
                    }
                }

                val channel = control ?: throw IOException("Could not connect")
                tuneSocket(channel)
                setupControl(channel)

                // Extra data sockets for parallel ranges. An old peer
                // has no listener left, these simply fail and the
                // transfer stays single-stream.
                Thread {
                    for (index in 0 until TransferConfig.PARALLEL_STREAMS) {
                        try {
                            val extra = SocketChannel.open()
                            extra.socket().receiveBufferSize =
                                TransferConfig.SOCKET_BUFFER
                            extra.socket().sendBufferSize =
                                TransferConfig.SOCKET_BUFFER
                            extra.connect(InetSocketAddress(address, port))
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
                            break
                        }
                    }
                }.start()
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

internal fun MainActivity.handleAccepted(channel: SocketChannel) {
    try {
        val raw = PushbackInputStream(
            BufferedInputStream(channel.socket().getInputStream(), 262144), 1
        )
        val first = raw.read()
        if (first == DirectTransfer.MSG_DATA_CHANNEL.toInt()) {
            val index = raw.read()
            if (index >= 0) {
                dataChannelMap[index] = channel
                refreshDataChannels()
            }
            return
        }
        if (first >= 0) raw.unread(first)
        setupControl(channel, raw)
    } catch (_: Exception) {
        try { channel.close() } catch (_: Exception) {}
    }
}

internal fun MainActivity.setupControl(
    channel: SocketChannel,
    existingInput: PushbackInputStream? = null
) {
    if (dataOut != null) {
        try { channel.close() } catch (_: Exception) {}
        return
    }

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
    helloLatch = CountDownLatch(1)

    TransferSession.socketCloser = {
        try { channel.close() } catch (_: Exception) {}
        dataChannels.forEach { try { it.close() } catch (_: Exception) {} }
        try { serverChannel?.close() } catch (_: Exception) {}
    }

    // Hello handshake: tells the peer we speak protocol v2.
    try {
        synchronized(sendLock) {
            out.writeByte(DirectTransfer.MSG_HELLO.toInt())
            out.writeByte(TransferConfig.PROTOCOL_VERSION)
            out.flush()
        }
    } catch (_: Exception) {
    }

    runOnUiThread { onConnected() }

    Thread {
        var announce = true
        try {
            readLoop(input, out)
        } catch (_: Exception) {
            // Link dropped or closed; handled in linkLost.
        }
        runOnUiThread { linkLost(announce) }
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
                ackOk = ackCode == 1
                ackLatch?.countDown()
            }

            3 -> {
                offsetValue = input.readLong()
                offsetLatch?.countDown()
            }

            5 -> {
                val actual = input.readInt()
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
                helloLatch?.countDown()
            }

            else -> throw IOException("Unknown data")
        }
    }
}

internal fun MainActivity.reportReceiving(value: Boolean) {
    receivingNow = value
}

// ---------- Range bookkeeping (resume with parallel streams) ----------

internal fun splitRanges(size: Long, streams: Int): List<Pair<Long, Long>> {
    if (size <= 0) return listOf(0L to 0L)
    val count = minOf(streams.toLong(), maxOf(1L, size)).toInt()
    val base = size / count
    val ranges = mutableListOf<Pair<Long, Long>>()
    var start = 0L
    for (i in 0 until count) {
        val end = if (i == count - 1) size else start + base
        ranges += start to end
        start = end
    }
    return ranges
}

internal fun metaFile(partial: File): File =
    File(partial.parentFile, partial.name + ".meta")

internal fun readMeta(partial: File, size: Long, streams: Int): LongArray? {
    val meta = metaFile(partial)
    if (!meta.exists() || !partial.exists()) return null
    return try {
        DataInputStream(meta.inputStream().buffered()).use { input ->
            if (input.readInt() != DirectTransfer.META_MAGIC) return null
            if (input.readLong() != size) return null
            if (input.readInt() != streams) return null
            val received = LongArray(streams) { input.readLong() }
            val ranges = splitRanges(size, streams)
            for (i in received.indices) {
                val length = ranges[i].second - ranges[i].first
                if (received[i] < 0 || received[i] > length) return null
            }
            received
        }
    } catch (_: Exception) {
        null
    }
}

internal fun writeMeta(partial: File, size: Long, received: LongArray) {
    try {
        DataOutputStream(
            BufferedOutputStream(FileOutputStream(metaFile(partial)))
        ).use { out ->
            out.writeInt(DirectTransfer.META_MAGIC)
            out.writeLong(size)
            out.writeInt(received.size)
            received.forEach { out.writeLong(it) }
        }
    } catch (_: Exception) {
    }
}

// ---------- Receiving ----------

internal fun MainActivity.receiveFile(
    input: DataInputStream,
    out: DataOutputStream,
    buffer: ByteArray
) {
    // Protocol v1 receiver (old sender): single stream, offset resume.
    val name = safeName(input.readUTF())
    val size = input.readLong()
    val modified = input.readLong()

    val partial = partialFile(name, size, modified)
    var offset = if (partial.exists()) partial.length() else 0L
    if (offset > size) {
        partial.delete()
        offset = 0L
    }

    val free = partial.parentFile?.usableSpace ?: 0L
    if (free < (size - offset) + (32L shl 20)) {
        synchronized(sendLock) {
            out.writeByte(3)
            out.writeLong(-1L)
            out.flush()
        }
        val need = sizeText(size - offset)
        runOnUiThread { show("Not enough space: free at least $need and try again") }
        return
    }

    reportReceiving(true)
    runOnUiThread { if (screen != "transfer") beginTransfer(false) }
    TransferSession.ensureFileQueue(size, name)
    TransferSession.transferring()

    val start = SystemClock.elapsedRealtime()
    var got = offset
    var smoothed = 0.0

    try {
        synchronized(sendLock) {
            out.writeByte(3)
            out.writeLong(offset)
            out.flush()
        }
        if (offset > 0) {
            val from = sizeText(offset)
            runOnUiThread { show("Resuming from $from") }
        }

        try {
            var last = 0L
            FileOutputStream(partial, true).use { stream ->
                while (got < size) {
                    if (!TransferSession.awaitIfPaused()) {
                        throw IOException("Cancelled")
                    }
                    val want = minOf(buffer.size.toLong(), size - got).toInt()
                    val n = input.read(buffer, 0, want)
                    if (n < 0) throw EOFException()
                    stream.write(buffer, 0, n)
                    got += n

                    val now = SystemClock.elapsedRealtime()
                    if (now - last > 200) {
                        last = now
                        val seconds = maxOf((now - start) / 1000.0, 0.3)
                        val instant = (got - offset) / 1048576.0 / seconds
                        smoothed = if (smoothed == 0.0) instant
                        else smoothed * 0.7 + instant * 0.3
                        updateTransfer(
                            false, name, got, size, smoothed,
                            "direct-recv|${TransferSession.completedFiles}|$name|$size",
                            TransferSession.nextPendingIndex()
                                ?: TransferSession.completedFiles
                        )
                    }
                }
            }
        } catch (e: Exception) {
            failNote = "Receive incomplete: ${sizeText(got)} / ${sizeText(size)} saved"
            throw e
        }

        finishReceive(name, size, partial, out, start, offset)
    } finally {
        reportReceiving(false)
    }
}

internal fun MainActivity.receiveFileV2(
    input: DataInputStream,
    out: DataOutputStream,
    v3: Boolean
) {
    val name = safeName(input.readUTF())
    val size = input.readLong()
    val modified = input.readLong()
    val proposed = input.readInt().coerceIn(1, TransferConfig.PARALLEL_STREAMS)

    var senderHash: ByteArray? = null
    var noDelta = !v3
    if (v3) {
        val options = input.readByte().toInt()
        noDelta = options and 2 != 0
        if (options and 1 != 0) {
            senderHash = ByteArray(32).also { input.readFully(it) }
        }
    }

    TransferSession.ensureFileQueue(size, name)

    // Dedup / delta decision (Direct only). Cheap pre-check first:
    // a same-named file must actually exist in the save folder.
    // History alone never causes a skip.
    if (v3 && size > 0) {
        val candidate = findReceivedCandidate(name)
        val historyHint = readHistory().any {
            !it.sent && it.name == name && it.size == size
        }
        if (candidate != null && (candidate.size == size || !noDelta)) {
            if (senderHash == null) {
                // Ask the sender for the file hash (it caches it, so
                // this extra pass happens at most once per file).
                synchronized(sendLock) {
                    out.writeByte(5)
                    out.writeInt(-3)
                    out.flush()
                }
                val marker = input.readByte().toInt()
                if (marker != 11) throw IOException("Missing file hash")
                senderHash = ByteArray(32).also { input.readFully(it) }
            }

            // Dedup: identical size + SHA-256 already on this device.
            if (candidate.size == size) {
                val existing = candidateHash(candidate)
                if (existing != null &&
                    MessageDigest.isEqual(existing, senderHash)
                ) {
                    synchronized(sendLock) {
                        out.writeByte(5)
                        out.writeInt(-2)
                        out.flush()
                    }
                    runOnUiThread {
                        if (screen != "transfer") beginTransfer(false)
                    }
                    updateTransfer(
                        false, name, size, size, 0.0,
                        "direct-recv|${TransferSession.completedFiles}|$name|$size",
                        TransferSession.nextPendingIndex()
                            ?: TransferSession.completedFiles
                    )
                    completeTransferFile(false, skipped = true)
                    show("Already on device — skipped: $name")
                    TransferSession.waiting("Already on device — skipped")
                    return
                }
            }

            // Delta: older version of the same-named file exists.
            if (!noDelta && size >= TransferConfig.DELTA_MIN_BYTES &&
                candidate.size > 0
            ) {
                val handled = receiveDelta(
                    input, out, name, size, modified, candidate, senderHash
                )
                if (handled) return
                // Delta aborted by sender: fall through to full transfer.
            }
        } else if (historyHint) {
            // History says we received it before but the file is gone:
            // transfer normally, never skip on history alone.
        }
    }

    // Data sockets may still be connecting; give them a moment.
    if (proposed > 1) {
        var waited = 0
        while (dataChannels.size < proposed && waited < 20) {
            Thread.sleep(100)
            waited++
        }
    }

    val streams = if (proposed > 1 && dataChannels.size >= 2) {
        minOf(proposed, dataChannels.size)
    } else {
        1
    }
    val ranges = splitRanges(size, streams)
    val partial = partialFile(name, size, modified)

    var received = readMeta(partial, size, streams)
    if (received == null) {
        received = LongArray(streams)
        if (streams == 1 && partial.exists()) {
            // Single-stream partial from an earlier session: append.
            received[0] = minOf(partial.length(), size)
        } else if (partial.exists()) {
            // Layout changed (different stream count): restart clean
            // rather than guess which bytes are valid.
            partial.delete()
            metaFile(partial).delete()
        }
    }

    val alreadyHave = received.sum()
    val remaining = size - alreadyHave
    val free = partial.parentFile?.usableSpace ?: 0L
    if (free < remaining + (32L shl 20)) {
        synchronized(sendLock) {
            out.writeByte(5)
            out.writeInt(0)
            out.flush()
        }
        val need = sizeText(remaining)
        runOnUiThread { show("Not enough space: free at least $need and try again") }
        return
    }

    reportReceiving(true)
    runOnUiThread { if (screen != "transfer") beginTransfer(false) }
    TransferSession.transferring()

    val start = SystemClock.elapsedRealtime()
    val digests = Array(streams) { MessageDigest.getInstance("SHA-256") }
    val receivedNow = received.copyOf()
    val progressLock = Any()
    var lastUi = 0L
    var smoothed = 0.0
    var lastMeta = 0L

    fun reportProgress() {
        val now = SystemClock.elapsedRealtime()
        synchronized(progressLock) {
            if (now - lastMeta > 2000) {
                lastMeta = now
                writeMeta(partial, size, receivedNow)
            }
            if (now - lastUi <= 200) return
            lastUi = now
            val done = receivedNow.sum()
            val seconds = maxOf((now - start) / 1000.0, 0.3)
            val instant = (done - alreadyHave) / 1048576.0 / seconds
            smoothed = if (smoothed == 0.0) instant
            else smoothed * 0.7 + instant * 0.3
            updateTransfer(
                false, name, done, size, smoothed,
                "direct-recv|${TransferSession.completedFiles}|$name|$size",
                TransferSession.nextPendingIndex()
                    ?: TransferSession.completedFiles
            )
        }
    }

    try {
        // Prepare the partial file for positional range writes.
        RandomAccessFile(partial, "rw").use { raf ->
            if (raf.length() < size) raf.setLength(size)
        }
        writeMeta(partial, size, receivedNow)

        synchronized(sendLock) {
            out.writeByte(5)
            out.writeInt(streams)
            for (i in ranges.indices) {
                out.writeLong(ranges[i].first + receivedNow[i])
            }
            out.flush()
        }

        if (alreadyHave > 0) {
            val from = sizeText(alreadyHave)
            runOnUiThread { show("Resuming from $from") }
        }

        try {
            if (streams == 1) {
                val buffer = ByteArray(TransferConfig.STREAM_BUFFER)
                var position = receivedNow[0]
                RandomAccessFile(partial, "rw").use { raf ->
                    raf.seek(position)
                    while (position < size) {
                        if (!TransferSession.awaitIfPaused()) {
                            throw IOException("Cancelled")
                        }
                        val want = minOf(
                            buffer.size.toLong(), size - position
                        ).toInt()
                        val n = input.read(buffer, 0, want)
                        if (n < 0) throw EOFException()
                        digests[0].update(buffer, 0, n)
                        raf.write(buffer, 0, n)
                        position += n
                        receivedNow[0] = position
                        reportProgress()
                    }
                }
            } else {
                val errors = arrayOfNulls<Exception>(streams)
                val fileChannel = RandomAccessFile(partial, "rw").channel
                val threads = ranges.mapIndexed { index, range ->
                    Thread {
                        try {
                            val channel = dataChannels[index]
                            val buffer = ByteBuffer.allocateDirect(
                                TransferConfig.STREAM_BUFFER
                            )
                            var position = range.first + receivedNow[index]
                            while (position < range.second) {
                                if (!TransferSession.awaitIfPaused()) {
                                    throw IOException("Cancelled")
                                }
                                buffer.clear()
                                buffer.limit(
                                    minOf(
                                        buffer.capacity().toLong(),
                                        range.second - position
                                    ).toInt()
                                )
                                val n = channel.read(buffer)
                                if (n < 0) throw EOFException()
                                buffer.flip()
                                digests[index].update(buffer.duplicate())
                                var written = 0
                                while (buffer.hasRemaining()) {
                                    written += fileChannel.write(
                                        buffer, position + written
                                    )
                                }
                                position += n
                                receivedNow[index] = position - range.first
                                reportProgress()
                            }
                        } catch (e: Exception) {
                            errors[index] = e
                        }
                    }.apply { start() }
                }
                threads.forEach { it.join() }
                try { fileChannel.close() } catch (_: Exception) {}
                errors.firstOrNull { it != null }?.let { throw it }
            }
        } catch (e: Exception) {
            writeMeta(partial, size, receivedNow)
            failNote = "Receive incomplete: " +
                "${sizeText(receivedNow.sum())} / ${sizeText(size)} saved"
            throw e
        }

        writeMeta(partial, size, receivedNow)

        // Session hashes, computed while streaming on both sides.
        val marker = input.readByte().toInt()
        if (marker != 7) throw IOException("Missing integrity check")
        var hashesOk = true
        for (i in 0 until streams) {
            val expected = ByteArray(32)
            input.readFully(expected)
            if (!MessageDigest.isEqual(digests[i].digest(), expected)) {
                hashesOk = false
            }
        }

        if (!hashesOk) {
            partial.delete()
            metaFile(partial).delete()
            synchronized(sendLock) {
                out.writeByte(2)
                out.writeByte(2)
                out.flush()
            }
            show("File was damaged in transfer. Asking the sender to send it again…")
            TransferSession.waiting()
            return
        }

        finishReceive(name, size, partial, out, start, alreadyHave)
    } finally {
        reportReceiving(false)
    }
}

internal fun MainActivity.finishReceive(
    name: String,
    size: Long,
    partial: File,
    out: DataOutputStream,
    start: Long,
    alreadyHave: Long
) {
    // Integrity was verified in-stream, so acknowledge and
    // complete immediately — the sender and the UI do not wait
    // for the final move into the save folder.
    synchronized(sendLock) {
        out.writeByte(2)
        out.writeByte(1)
        out.flush()
    }

    val seconds = maxOf((SystemClock.elapsedRealtime() - start) / 1000.0, 0.001)
    val average = (size - alreadyHave) / 1048576.0 / seconds

    updateTransfer(
        false, name, size, size, average,
        "direct-recv|${TransferSession.completedFiles}|$name|$size",
        TransferSession.nextPendingIndex()
            ?: TransferSession.completedFiles
    )
    completeTransferFile(false)
    directRetryAttempts = 0

    var savedName = name
    var message: String
    try {
        savedName = saveFinishedPartial(partial, name)
        metaFile(partial).delete()
        message = "Saved ✅ ${saveLocationName()}/$savedName"
        addHistory(savedName, size, false)
    } catch (e: Exception) {
        // Partial is kept, so sending again resumes/completes
        // without re-transferring verified bytes unnecessarily.
        message = "Could not save the file.\n" +
            "Free up space and ask the sender to send again"
    }

    show(message)
    // Stay in the foreground service, ready for the next file.
    TransferSession.waiting(message)
}

// ---------- Delta transfer (Direct only, single stream) ----------
//
// Block-aligned delta: the receiver hashes its existing copy block by
// block (while copying it to the partial file in the same pass), the
// sender transmits only blocks whose hashes differ, the receiver
// writes them into the copy and verifies the FULL SHA-256. Any
// mismatch or protocol problem falls back to a full transfer.
// Insertions that shift all later content reduce the benefit (blocks
// no longer align); correctness is never affected.

internal fun deltaBlockSizeFor(size: Long): Int = when {
    size <= 16L * 1024 * 1024 -> 256 * 1024
    size <= 256L * 1024 * 1024 -> 512 * 1024
    else -> 1024 * 1024
}

/**
 * Returns true when the file was fully handled (saved, or fallback
 * requested via ack 3). Returns false when the sender aborted delta
 * and the caller should continue with a normal full transfer.
 */
internal fun MainActivity.receiveDelta(
    input: DataInputStream,
    out: DataOutputStream,
    name: String,
    size: Long,
    modified: Long,
    candidate: ReceivedCandidate,
    senderHash: ByteArray
): Boolean {
    val blockSize = deltaBlockSizeFor(maxOf(size, candidate.size))
    val partial = partialFile(name, size, modified)
    val start = SystemClock.elapsedRealtime()

    reportReceiving(true)
    runOnUiThread { if (screen != "transfer") beginTransfer(false) }
    TransferSession.transferring()
    show("Sending only changed parts: $name")

    try {
        // Hash candidate blocks while copying it to the partial file.
        val blockHashes = mutableListOf<ByteArray>()
        val source = openCandidate(candidate)
            ?: return false
        source.use { stream ->
            FileOutputStream(partial).use { target ->
                val buffer = ByteArray(blockSize)
                while (true) {
                    var filled = 0
                    while (filled < blockSize) {
                        val n = stream.read(buffer, filled, blockSize - filled)
                        if (n < 0) break
                        filled += n
                    }
                    if (filled == 0) break
                    val digest = MessageDigest.getInstance("SHA-256")
                    digest.update(buffer, 0, filled)
                    blockHashes += digest.digest()
                    target.write(buffer, 0, filled)
                    if (filled < blockSize) break
                }
            }
        }
        RandomAccessFile(partial, "rw").use { it.setLength(size) }
        metaFile(partial).delete()

        synchronized(sendLock) {
            out.writeByte(5)
            out.writeInt(-4)
            out.writeInt(blockSize)
            out.writeInt(blockHashes.size)
            blockHashes.forEach { out.write(it) }
            out.flush()
        }

        when (val marker = input.readByte().toInt()) {
            13 -> {
                // Sender decided too much changed; full transfer next.
                partial.delete()
                show("Too much changed. Receiving the full file…")
                TransferSession.waiting()
                return false
            }
            12 -> Unit
            else -> throw IOException("Delta protocol error ($marker)")
        }

        val changedCount = input.readInt()
        val totalBlocks = ((size + blockSize - 1) / blockSize).toInt()
        var receivedBytes = 0L
        var lastUi = 0L

        RandomAccessFile(partial, "rw").use { raf ->
            val buffer = ByteArray(TransferConfig.STREAM_BUFFER)
            repeat(changedCount) {
                val index = input.readInt()
                val length = input.readInt()
                if (index < 0 || index >= totalBlocks || length < 0 ||
                    length > blockSize
                ) {
                    throw IOException("Delta block out of range")
                }
                raf.seek(index.toLong() * blockSize)
                var remaining = length
                while (remaining > 0) {
                    if (!TransferSession.awaitIfPaused()) {
                        throw IOException("Cancelled")
                    }
                    val n = input.read(
                        buffer, 0, minOf(buffer.size, remaining)
                    )
                    if (n < 0) throw EOFException()
                    raf.write(buffer, 0, n)
                    remaining -= n
                    receivedBytes += n
                }

                val now = SystemClock.elapsedRealtime()
                if (now - lastUi > 200) {
                    lastUi = now
                    val matched = size - changedCount.toLong() * blockSize
                    val done = (maxOf(matched, 0L) + receivedBytes)
                        .coerceAtMost(size)
                    val seconds = maxOf((now - start) / 1000.0, 0.3)
                    updateTransfer(
                        false, name, done, size,
                        receivedBytes / 1048576.0 / seconds,
                        "direct-recv|${TransferSession.completedFiles}|$name|$size",
                        TransferSession.nextPendingIndex()
                            ?: TransferSession.completedFiles
                    )
                }
            }
        }

        // Full-file verification is mandatory for delta.
        val marker = input.readByte().toInt()
        if (marker != 7) throw IOException("Missing integrity check")
        val expected = ByteArray(32).also { input.readFully(it) }
        val actual = partial.inputStream().buffered().use {
            HashCache.hashStream(it)
        }

        if (!MessageDigest.isEqual(actual, expected) ||
            !MessageDigest.isEqual(actual, senderHash)
        ) {
            partial.delete()
            synchronized(sendLock) {
                out.writeByte(2)
                out.writeByte(3)
                out.flush()
            }
            show("Changed-parts copy did not verify. Receiving the full file…")
            TransferSession.waiting()
            return true
        }

        HashCache.put(
            this,
            "recv|${partial.absolutePath}|$size|${partial.lastModified()}",
            actual
        )
        finishReceive(name, size, partial, out, start, 0L)
        return true
    } finally {
        reportReceiving(false)
    }
}

/**
 * Sender side of delta. Returns (bytes sent, ack code) like
 * sendDirectOne, or null when delta was aborted and the caller
 * should continue with a normal full transfer on the same link.
 */
internal fun MainActivity.sendDelta(
    item: Item,
    out: DataOutputStream,
    channel: java.nio.channels.FileChannel,
    size: Long,
    fullHash: ByteArray,
    onProgress: (itemDone: Long, itemSize: Long) -> Unit
): Pair<Long, Int>? {
    val blockSize = deltaBlockSize
    val receiverHashes = deltaBlockHashes
    if (blockSize <= 0) return null

    val totalBlocks = ((size + blockSize - 1) / blockSize).toInt()
    val changed = mutableListOf<Int>()
    var matchedBytes = 0L

    // Compare aligned blocks; hash while reading each block once.
    val buffer = ByteBuffer.allocateDirect(blockSize)
    for (index in 0 until totalBlocks) {
        if (!TransferSession.awaitIfPaused()) throw IOException("Cancelled")
        val start = index.toLong() * blockSize
        val length = minOf(blockSize.toLong(), size - start).toInt()
        buffer.clear()
        buffer.limit(length)
        var read = 0
        while (read < length) {
            val n = channel.read(buffer, start + read)
            if (n < 0) throw IOException("File changed during transfer")
            read += n
        }
        buffer.flip()
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(buffer.duplicate())
        val mine = digest.digest()
        val theirs = receiverHashes.getOrNull(index)
        if (theirs != null && length == blockSize &&
            MessageDigest.isEqual(mine, theirs)
        ) {
            matchedBytes += length
        } else if (theirs != null && index == totalBlocks - 1 &&
            MessageDigest.isEqual(mine, theirs)
        ) {
            matchedBytes += length
        } else {
            changed += index
        }
    }

    val changedBytes = changed.sumOf {
        minOf(blockSize.toLong(), size - it.toLong() * blockSize)
    }

    if (changedBytes > size * TransferConfig.DELTA_ABORT_RATIO) {
        synchronized(sendLock) {
            out.writeByte(13)
            out.flush()
        }
        show("Too much changed. Sending the full file…")
        return null
    }

    show("Sending only changed parts: ${item.name}")

    val ackWait = CountDownLatch(1)
    ackLatch = ackWait

    synchronized(sendLock) {
        out.writeByte(12)
        out.writeInt(changed.size)
        out.flush()
    }

    var sent = 0L
    val sendBuffer = ByteBuffer.allocateDirect(TransferConfig.STREAM_BUFFER)
    for (index in changed) {
        val start = index.toLong() * blockSize
        val length = minOf(blockSize.toLong(), size - start).toInt()
        synchronized(sendLock) {
            out.writeInt(index)
            out.writeInt(length)
            out.flush()
        }
        var position = start
        val end = start + length
        while (position < end) {
            if (!TransferSession.awaitIfPaused()) {
                throw IOException("Cancelled")
            }
            sendBuffer.clear()
            sendBuffer.limit(
                minOf(sendBuffer.capacity().toLong(), end - position).toInt()
            )
            val n = channel.read(sendBuffer, position)
            if (n < 0) throw IOException("File changed during transfer")
            sendBuffer.flip()
            val bytes = ByteArray(sendBuffer.remaining())
            sendBuffer.get(bytes)
            synchronized(sendLock) { out.write(bytes) }
            position += n
            sent += n
            onProgress(
                (matchedBytes + sent).coerceAtMost(size), size
            )
        }
        synchronized(sendLock) { out.flush() }
    }

    synchronized(sendLock) {
        out.writeByte(7)
        out.write(fullHash)
        out.flush()
    }

    var acked = false
    var waited = 0
    while (!acked && waited < 600 && dataOut != null) {
        acked = ackWait.await(1, TimeUnit.SECONDS)
        waited++
    }
    if (!acked) throw IOException("No confirmation received")

    return sent to ackCode
}

// ---------- Sending ----------

internal fun MainActivity.sendFile() {
    val list = items

    if (list.isEmpty()) {
        show("Select files first")
        return
    }

    intentionalStop = false

    if (useDirect) {
        sendDirect(list)
        return
    }

    if (endpoint == null) {
        show("Connect first")
        return
    }

    // On reconnect the remaining queue and its original totals are
    // still here; keep them so overall progress continues instead
    // of restarting from the remainder.
    val continuingNearby = nearbyQueue.isNotEmpty() &&
        nearbyTotal > 0 && TransferSession.active

    beginTransfer(true)

    if (!continuingNearby) {
        nearbyQueue = list.toMutableList()
        nearbyQueueIndices = list.indices.toMutableList()
        nearbyTotal = list.size
        nearbyTotalBytes = list.sumOf { maxOf(it.size, 0L) }
        nearbyDoneBytes = 0L
        nearbyDone = 0
        nearbyManifestSent = false
        TransferSession.setQueueItems(
            list.mapIndexed { index, item ->
                TransferSession.QueueItem(index, item.name, item.size)
            },
            0, 0L,
            preserveStatuses = false
        )
    } else {
        TransferSession.beginQueue(
            nearbyTotal, nearbyTotalBytes, nearbyDone, nearbyDoneBytes
        )
    }
    nearbyPaused = false

    sendNextNearby()
}

internal fun MainActivity.sendDirect(
    list: List<Item>,
    continuing: Boolean = false
) {
    val out = dataOut

    if (out == null) {
        show("Connect first")
        return
    }

    if (!continuing || directQueueTotalFiles == 0) {
        directQueueTotalFiles = list.size
        directQueueTotalBytes = list.sumOf { maxOf(it.size, 0L) }
        directQueueCompletedFiles = 0
        directQueueCompletedBytes = 0L
        directQueueIndices = list.indices.toList()
    } else if (directQueueIndices.size != list.size) {
        directQueueIndices = if (directRetryIndices.size == list.size) {
            directRetryIndices
        } else {
            list.indices.map { directQueueCompletedFiles + it }
        }
    }
    directActiveList = list
    directActiveIndices = directQueueIndices

    sendingNow = true
    failNote = ""
    beginTransfer(true)
    if (continuing && TransferSession.queueItems.isNotEmpty()) {
        TransferSession.setQueueItems(
            TransferSession.queueItems,
            directQueueCompletedFiles,
            directQueueCompletedBytes
        )
    } else {
        TransferSession.setQueueItems(
            list.mapIndexed { position, item ->
                TransferSession.QueueItem(
                    directQueueIndices.getOrElse(position) { position },
                    item.name,
                    item.size
                )
            },
            directQueueCompletedFiles,
            directQueueCompletedBytes,
            preserveStatuses = continuing
        )
    }
    directQueueTotalFiles = TransferSession.totalFiles
    directQueueTotalBytes = TransferSession.overallBytesTotal
    TransferSession.transferring()

    Thread {
        val total = directQueueTotalFiles
        val indices = directActiveIndices
        val begin = SystemClock.elapsedRealtime()
        var sessionBytes = 0L
        var currentIndex = 0
        var smoothed = 0.0
        var lastUi = 0L
        var lastSpeedMs = 0L
        var lastItemDone = -1L
        var lastSpeedIndex = -1
        val progressLock = Any()

        fun reportProgress(item: Item, itemDone: Long, itemSize: Long) {
            val now = SystemClock.elapsedRealtime()
            synchronized(progressLock) {
                if (now - lastUi <= 200) return
                lastUi = now
                // Current-file speed from logical progress deltas.
                // The first report of an attempt only sets the
                // baseline, so a resume offset or delta-matched
                // bytes do not appear as an instant speed spike.
                if (lastSpeedIndex != currentIndex ||
                    lastItemDone < 0 || itemDone < lastItemDone
                ) {
                    lastSpeedIndex = currentIndex
                    lastItemDone = itemDone
                    lastSpeedMs = now
                    smoothed = 0.0
                } else if (now > lastSpeedMs) {
                    val instant = (itemDone - lastItemDone) /
                        1048576.0 / ((now - lastSpeedMs) / 1000.0)
                    smoothed = if (smoothed == 0.0) instant
                    else smoothed * 0.7 + instant * 0.3
                    lastItemDone = itemDone
                    lastSpeedMs = now
                }
                updateTransfer(
                    true,
                    item.name,
                    itemDone,
                    itemSize,
                    smoothed,
                    "direct-send|${indices.getOrElse(currentIndex) { currentIndex }}|" +
                        "${item.uri}|${item.name}|${item.size}",
                    indices.getOrElse(currentIndex) { currentIndex }
                )
            }
        }

        try {
            // Give the hello handshake a brief chance; no hello means
            // an old peer and protocol v1.
            helloLatch?.await(2, TimeUnit.SECONDS)
            helloLatch = null

            // Queue manifest (protocol v4): the receiver shows the
            // same current-file and overall percents as the sender.
            // On reconnect this re-declares the original queue with
            // the already-completed baseline, so overall progress
            // continues instead of restarting from the remainder.
            if (peerVersion >= 5) {
                synchronized(sendLock) {
                    out.writeByte(16)
                    out.writeInt(directQueueTotalFiles)
                    out.writeLong(directQueueTotalBytes)
                    out.writeInt(directQueueCompletedFiles)
                    out.writeLong(directQueueCompletedBytes)
                    val entries = TransferSession.queueItems
                    out.writeInt(entries.size)
                    for (entry in entries) {
                        out.writeInt(entry.index)
                        out.writeUTF(entry.name)
                        out.writeLong(entry.size)
                        out.writeByte(
                            when (entry.status) {
                                TransferSession.QueueStatus.DONE -> 1
                                TransferSession.QueueStatus.SKIPPED -> 2
                                TransferSession.QueueStatus.REMOVED -> 3
                                else -> 0
                            }
                        )
                    }
                    out.flush()
                }
            } else if (peerVersion >= 4) {
                synchronized(sendLock) {
                    out.writeByte(15)
                    out.writeInt(directQueueTotalFiles)
                    out.writeLong(directQueueTotalBytes)
                    out.writeInt(directQueueCompletedFiles)
                    out.writeLong(directQueueCompletedBytes)
                    out.flush()
                }
            }

            for ((index, item) in list.withIndex()) {
                currentIndex = index
                val queueIndex = indices.getOrElse(index) { index }
                if (TransferSession.isRemoved(queueIndex)) continue
                directCurrentQueueIndex = queueIndex
                var ack = 2
                var hashRetries = 0
                var noDelta = false

                while (ack == 2 || ack == 3) {
                    if (TransferSession.cancelled) {
                        throw IOException("Cancelled")
                    }
                    val sentSession = sendDirectOne(
                        item, out, noDelta,
                        onProgress = { itemDone, itemSize ->
                            reportProgress(item, itemDone, itemSize)
                        }
                    )
                    sessionBytes += sentSession.first
                    ack = sentSession.second

                    if (ack == 2 || ack == 3) {
                        // 2 = damaged in transfer, 3 = delta copy did
                        // not verify. Either way: full transfer, no delta.
                        noDelta = true
                        hashRetries++
                        if (hashRetries > 2) {
                            throw IOException(
                                "File kept arriving damaged: ${item.name}"
                            )
                        }
                        show("Sending the full file again…")
                    }
                }

                if (ack == 4) {
                    // Dedup: identical file already on the receiver.
                    reportProgress(item, maxOf(item.size, 0L), maxOf(item.size, 0L))
                    completeTransferFile(true, skipped = true)
                    directQueueCompletedFiles++
                    directQueueCompletedBytes += maxOf(item.size, 0L)
                    directCurrentQueueIndex = -1
                    directRetryAttempts = 0
                    show("Already on device — skipped: ${item.name}")
                    runOnUiThread { items = items - item }
                    continue
                }

                if (ack != 1) {
                    throw IOException(
                        "Not saved on the receiver's phone. " +
                            "Free up space and send again"
                    )
                }

                reportProgress(item, maxOf(item.size, 0L), maxOf(item.size, 0L))
                completeTransferFile(true)
                directQueueCompletedFiles++
                directQueueCompletedBytes += maxOf(item.size, 0L)
                directCurrentQueueIndex = -1
                directRetryAttempts = 0
                addHistory(item.name, item.size, true)
                runOnUiThread { items = items - item }
            }

            val seconds = maxOf(
                (SystemClock.elapsedRealtime() - begin) / 1000.0, 0.001
            )
            val speed = sessionBytes / 1048576.0 / seconds
            refreshTransferUi(true, force = true)

            runOnUiThread {
                sendingNow = false
                show("All files sent ✅ ($total) • Average " +
                    "%.1f MB/s".format(speed))
            }
            endTransferSession(true, "All files sent")

        } catch (e: Exception) {
            sendingNow = false

            if (directCancelCurrentIndex >= 0 &&
                !TransferSession.cancelled && !intentionalStop
            ) {
                // The running file was removed with its row cross.
                // The link was closed to abort it cleanly; reconnect
                // and continue with the remaining queue. The partial
                // file stays on the receiver for a future resume.
                directCancelCurrentIndex = -1
                directCurrentQueueIndex = -1
                TransferSession.clearCurrentCancel()
                val remainingPairs = list.withIndex()
                    .filter { (position, _) ->
                        position > currentIndex &&
                            !TransferSession.isRemoved(
                                indices.getOrElse(position) { position }
                            )
                    }
                if (remainingPairs.isEmpty()) {
                    directRetryQueue = emptyList()
                    directRetryIndices = emptyList()
                    refreshTransferUi(true, force = true)
                    show("File removed. No files left in the queue.")
                    endTransferSession(true, "File removed")
                } else {
                    directRetryQueue = remainingPairs.map { it.value }
                    directRetryIndices = remainingPairs.map { pair ->
                        indices.getOrElse(pair.index) { pair.index }
                    }
                    val note = "File removed. Reconnecting to continue " +
                        "with the next file…"
                    TransferSession.reconnecting(note)
                    show(note)
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (directRetryQueue.isEmpty() || intentionalStop ||
                            TransferSession.cancelled
                        ) {
                            return@postDelayed
                        }
                        val device = lastDirectDevice ?: return@postDelayed
                        pairAddr = device.deviceAddress ?: ""
                        pairName = device.deviceName ?: ""
                        pairConnecting = false
                        searching = true
                        directSearch()
                    }, 1000)
                }
                return@Thread
            }

            if (TransferSession.cancelled || intentionalStop) {
                // cancelTransfer() already reported and ended the session.
                return@Thread
            }

            val remaining = list.subList(currentIndex, list.size)
            directRetryIndices = indices.subList(
                minOf(currentIndex, indices.size), indices.size
            )
            val canRetry = lastDirectDevice != null &&
                directRetryAttempts < TransferConfig.RECONNECT_ATTEMPTS

            if (canRetry) {
                directRetryAttempts++
                directRetryQueue = remaining
                val delaySec = when (directRetryAttempts) {
                    1 -> 5L
                    2 -> 10L
                    else -> 20L
                }
                val note = "Connection lost. Reconnecting in ${delaySec}s " +
                    "(attempt $directRetryAttempts/${TransferConfig.RECONNECT_ATTEMPTS})… " +
                    "the file will continue where it stopped."
                failNote = note
                TransferSession.reconnecting(note)
                show(note)

                Handler(Looper.getMainLooper()).postDelayed({
                    if (directRetryQueue.isEmpty() || intentionalStop ||
                        TransferSession.cancelled
                    ) {
                        return@postDelayed
                    }
                    val device = lastDirectDevice ?: return@postDelayed
                    pairAddr = device.deviceAddress ?: ""
                    pairName = device.deviceName ?: ""
                    pairConnecting = false
                    searching = true
                    directSearch()
                }, delaySec * 1000)
            } else {
                val note = "Send failed. Please try again."
                failNote = note
                show(note + "\n" + resumeHint)
                endTransferSession(false, note)
            }
        }
    }.start()
}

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

        val proposed = if (size >= TransferConfig.PARALLEL_MIN_BYTES &&
            dataChannels.size >= 2
        ) {
            minOf(TransferConfig.PARALLEL_STREAMS, dataChannels.size)
        } else {
            1
        }

        val ackWait = CountDownLatch(1)
        ackOk = false
        ackLatch = ackWait

        // Dedup: offer the cached full-file hash if we have one.
        // No cached hash means no extra read pass unless the
        // receiver asks (it only asks when a candidate exists).
        val hashKey = "send|${item.uri}|$size|${item.modified}"
        var fullHash = if (peerVersion >= 3) {
            HashCache.get(this, hashKey)
        } else {
            null
        }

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
                    if (noDelta) options = options or 2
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

        fun awaitReply(): LongArray {
            val wait = CountDownLatch(1)
            rangesLatch = wait
            if (!wait.await(60, TimeUnit.SECONDS)) {
                throw IOException("Receiver did not respond")
            }
            return rangesValue
        }

        sendHeader()
        var reply = awaitReply()

        // Receiver has a candidate copy and wants our hash.
        if (reply.isNotEmpty() && reply[0] == -3L) {
            if (fullHash == null) {
                show("Checking if the other phone already has this file…")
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
                }
                fullHash = digest.digest()
                HashCache.put(this, hashKey, fullHash)
            }
            synchronized(sendLock) {
                out.writeByte(11)
                out.write(fullHash)
                out.flush()
            }
            reply = awaitReply()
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
            reply = awaitReply()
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

internal fun MainActivity.linkLost(announce: Boolean) {
    val hadLink = dataOut != null || socket != null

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

    val manager = p2p
    val currentChannel = channel
    if (manager != null && currentChannel != null) {
        try { manager.removeGroup(currentChannel, null) } catch (_: Exception) {}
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
            tTitle?.text = "⚠ Reconnecting"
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
            val delaySec = when (directRetryAttempts) {
                1 -> 5L
                2 -> 10L
                else -> 20L
            }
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
            tTitle?.text = "⚠ Disconnected"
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
