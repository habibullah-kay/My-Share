package com.habibitservice.myshare

import android.annotation.SuppressLint
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object DirectTransfer {

    const val PORT = 8988
    const val BUFFER_SIZE = 256 * 1024

    const val FILE_START: Byte = 1
    const val SAVE_ACK: Byte = 2
    const val RESUME_OFFSET: Byte = 3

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
                    throw IOException("ফাইল ছোট হয়ে গেছে")
                }

                remaining -= count
            }
        }
    }
}

// ---------- Wi-Fi Direct: খোঁজা ও সংযোগ ----------

internal fun MainActivity.p2pListener(ok: String?): WifiP2pManager.ActionListener {
    val activity = this

    return object : WifiP2pManager.ActionListener {

        override fun onSuccess() {
            if (ok != null) activity.show(ok)
        }

        override fun onFailure(reason: Int) {
            val why = when (reason) {
                WifiP2pManager.P2P_UNSUPPORTED -> "এই ফোনে Wi-Fi Direct নেই"
                WifiP2pManager.BUSY -> "ফোন ব্যস্ত, কিছুক্ষণ পরে চেষ্টা করুন"
                else ->
                    "Wi-Fi ও Location চালু আছে কিনা দেখুন। না হলে সেটিংস থেকে Nearby মোড দিন"
            }

            activity.show("সমস্যা (কোড $reason): $why")
        }
    }
}

@SuppressLint("MissingPermission")
internal fun MainActivity.directWait() {
    val manager = p2p
    val currentChannel = channel

    if (manager == null || currentChannel == null) {
        show("এই ফোনে Wi-Fi Direct নেই")
        return
    }

    try {
        manager.discoverPeers(
            currentChannel,
            p2pListener(
                "প্রেরকের জন্য অপেক্ষা করছি...\nঅন্য ফোনে QR স্ক্যান করতে বা Send চাপতে বলুন"
            )
        )
    } catch (_: SecurityException) {
        show("সব পারমিশন Allow করুন")
    }
}

@SuppressLint("MissingPermission")
internal fun MainActivity.directSearch() {
    val manager = p2p
    val currentChannel = channel

    if (manager == null || currentChannel == null) {
        show("এই ফোনে Wi-Fi Direct নেই")
        return
    }

    searching = true

    try {
        manager.discoverPeers(
            currentChannel,
            p2pListener("ফোন খোঁজা হচ্ছে...")
        )
    } catch (_: SecurityException) {
        show("সব পারমিশন Allow করুন")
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
        show("সব পারমিশন Allow করুন")
    }
}

internal fun MainActivity.showPeers(devices: List<WifiP2pDevice>) {
    if (!searching) return

    val box = peersBox ?: return
    box.removeAllViews()

    if (devices.isEmpty()) {
        show("ফোন খোঁজা হচ্ছে...")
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

        show("“$pairName” খোঁজা হচ্ছে… না পেলে নিচ থেকে বাছুন:")
    } else {
        show("ফোন বেছে নিন:")
    }

    for (device in devices) {
        val name = (device.deviceName ?: "").ifBlank { device.deviceAddress }

        val row = tv("📱  $name", 17f, "#14532D", true)
        row.background = solid("#E8F5E9", 18)
        row.setPadding(dp(18), dp(16), dp(18), dp(16))
        row.setOnClickListener { connectTo(device) }

        val params = lp(-1, -2)
        params.topMargin = dp(10)
        box.addView(row, params)
    }
}

@SuppressLint("MissingPermission")
internal fun MainActivity.connectTo(device: WifiP2pDevice) {
    val manager = p2p ?: return
    val currentChannel = channel ?: return
    val activity = this

    val config = WifiP2pConfig()
    config.deviceAddress = device.deviceAddress
    config.wps.setup = WpsInfo.PBC
    config.groupOwnerIntent = 0

    show("অনুরোধ পাঠানো হয়েছে।\nঅন্য ফোনে আসা অনুরোধ Accept করুন।")

    try {
        manager.connect(
            currentChannel,
            config,
            object : WifiP2pManager.ActionListener {

                override fun onSuccess() {}

                override fun onFailure(reason: Int) {
                    activity.pairConnecting = false
                    activity.show("সংযোগ অনুরোধ ব্যর্থ (কোড $reason)। আবার চেষ্টা করুন।")
                }
            }
        )
    } catch (_: SecurityException) {
        pairConnecting = false
        show("সব পারমিশন Allow করুন")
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
        show("সব পারমিশন Allow করুন")
    }
}

// ---------- Wi-Fi Direct: সকেট সংযোগ ----------

internal fun MainActivity.startLink(info: WifiP2pInfo) {
    if (linking || dataOut != null) return

    linking = true
    show("সংযোগ তৈরি হচ্ছে...")

    Thread {
        var ok = false

        try {
            val s: Socket

            if (info.isGroupOwner) {
                val server = ServerSocket()
                server.reuseAddress = true
                server.receiveBufferSize = 1 shl 20
                server.bind(InetSocketAddress(port))
                server.soTimeout = 60000
                serverSocket = server

                s = server.accept()

                server.close()
                serverSocket = null

            } else {
                val address = info.groupOwnerAddress?.hostAddress
                    ?: throw IOException("প্রেরকের ঠিকানা পাওয়া যায়নি")

                var made: Socket? = null
                var tries = 0

                while (made == null && tries < TransferConfig.CONNECTION_RETRIES) {
                    try {
                        val t = Socket()
                        t.receiveBufferSize = 1 shl 20
                        t.connect(
                            InetSocketAddress(address, port),
                            TransferConfig.CONNECT_TIMEOUT
                        )
                        made = t
                    } catch (_: Exception) {
                        tries++
                        Thread.sleep(500)
                    }
                }

                s = made ?: throw IOException("সংযোগ করা যায়নি")
            }

            s.tcpNoDelay = true
            s.sendBufferSize = 1 shl 20
            socket = s

            val out = DataOutputStream(
                BufferedOutputStream(s.getOutputStream(), 262144)
            )
            val input = DataInputStream(
                BufferedInputStream(s.getInputStream(), 262144)
            )

            dataOut = out
            ok = true

            runOnUiThread { onConnected() }

            readLoop(input, out)

        } catch (e: Exception) {
            val message = e.message ?: ""
            val connectedBefore = ok

            runOnUiThread {
                if (!connectedBefore) {
                    show("সংযোগ ব্যর্থ: $message")
                }
            }
        }

        val announce = ok
        runOnUiThread { linkLost(announce) }

    }.start()
}

// বার্তার ধরন: 1 = ফাইল শুরু, 2 = সেভ নিশ্চিত, 3 = কতটুকু আছে (রিজিউম)
internal fun MainActivity.readLoop(
    input: DataInputStream,
    out: DataOutputStream
) {
    val buffer = ByteArray(DirectTransfer.BUFFER_SIZE)

    while (true) {
        when (input.readByte().toInt()) {

            1 -> receiveFile(input, out, buffer)

            2 -> {
                ackOk = input.readByte().toInt() == 1
                ackLatch?.countDown()
            }

            3 -> {
                offsetValue = input.readLong()
                offsetLatch?.countDown()
            }

            else -> throw IOException("অজানা ডেটা")
        }
    }
}

internal fun MainActivity.reportReceiving(value: Boolean) {
    receivingNow = value
}

internal fun MainActivity.receiveFile(
    input: DataInputStream,
    out: DataOutputStream,
    buffer: ByteArray
) {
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
        runOnUiThread {
            show("জায়গা নেই: কমপক্ষে $need খালি করে আবার চেষ্টা করুন")
        }
        return
    }

    reportReceiving(true)

    runOnUiThread {
        if (screen != "transfer") beginTransfer(false)
    }

    val start = SystemClock.elapsedRealtime()
    var got = offset

    try {
        synchronized(sendLock) {
            out.writeByte(3)
            out.writeLong(offset)
            out.flush()
        }

        if (offset > 0) {
            val from = sizeText(offset)
            runOnUiThread { show("পুনরায় শুরু: $from থেকে") }
        }

        try {
            var last = 0L

            FileOutputStream(partial, true).use { stream ->
                while (got < size) {
                    val want = minOf(buffer.size.toLong(), size - got).toInt()
                    val n = input.read(buffer, 0, want)

                    if (n < 0) throw EOFException()

                    stream.write(buffer, 0, n)
                    got += n

                    val now = SystemClock.elapsedRealtime()

                    if (now - last > 250) {
                        last = now

                        val seconds = maxOf((now - start) / 1000.0, 0.3)
                        val speed = (got - offset) / 1048576.0 / seconds

                        updateTransfer(false, "1 ফাইল", size, got, speed, name)
                    }
                }
            }
        } catch (e: Exception) {
            failNote =
                "গ্রহণ অসম্পূর্ণ: ${sizeText(got)} / ${sizeText(size)} সংরক্ষিত আছে"
            throw e
        }

        runOnUiThread { show("$folderName ফোল্ডারে সেভ হচ্ছে...") }

        var saveOk = true
        var savedName = name
        var message: String

        try {
            savedName = saveToMyShare(name) { target ->
                partial.inputStream().use { it.copyTo(target, 256 * 1024) }
            }

            partial.delete()
            message = "সেভ হয়েছে ✅ $folderName/$savedName"

        } catch (e: Exception) {
            saveOk = false
            message =
                "সেভ করা যায়নি: ${e.message}\nজায়গা খালি করে প্রেরককে আবার পাঠাতে বলুন"
        }

        synchronized(sendLock) {
            out.writeByte(2)
            out.writeByte(if (saveOk) 1 else 0)
            out.flush()
        }

        val seconds = maxOf((SystemClock.elapsedRealtime() - start) / 1000.0, 0.001)
        val average = (size - offset) / 1048576.0 / seconds

        if (saveOk) {
            addHistory(savedName, size, false)
        }

        updateTransfer(false, "1 ফাইল", size, size, average, savedName)
        show(message)

    } finally {
        reportReceiving(false)
    }
}

// ---------- Wi-Fi Direct: পাঠানো ----------

internal fun MainActivity.sendFile() {
    val list = items

    if (list.isEmpty()) {
        show("আগে ফাইল বাছাই করুন")
        return
    }

    if (useDirect) {
        sendDirect(list)
        return
    }

    if (endpoint == null) {
        show("আগে সংযোগ করুন")
        return
    }

    beginTransfer(true)

    nearbyQueue = list.toMutableList()
    nearbyTotal = list.size
    nearbyTotalBytes = list.sumOf { maxOf(it.size, 0L) }
    nearbyDoneBytes = 0L
    nearbyDone = 0

    sendNextNearby()
}

internal fun MainActivity.sendDirect(list: List<Item>) {
    val out = dataOut

    if (out == null) {
        show("আগে সংযোগ করুন")
        return
    }

    sendingNow = true
    failNote = ""

    beginTransfer(true)

    Thread {
        val total = list.size
        var bytes = 0L
        var completed = 0L
        val grand = list.sumOf { maxOf(it.size, 0L) }
        val begin = SystemClock.elapsedRealtime()
        var dirty = false

        try {
            for ((index, item) in list.withIndex()) {

                val pfd = contentResolver.openFileDescriptor(item.uri, "r")
                    ?: throw IOException("ফাইল খোলা যায়নি: ${item.name}")

                try {
                    var size = pfd.statSize

                    if (size < 0) size = item.size

                    if (size < 0) {
                        throw IOException("ফাইলের সাইজ জানা যায়নি: ${item.name}")
                    }

                    val overall = maxOf(grand, completed + size)

                    val offsetWait = CountDownLatch(1)
                    val ackWait = CountDownLatch(1)

                    offsetValue = 0L
                    ackOk = false
                    offsetLatch = offsetWait
                    ackLatch = ackWait

                    var sentFrom = 0L

                    synchronized(sendLock) {
                        dirty = true

                        out.writeByte(1)
                        out.writeUTF(item.name)
                        out.writeLong(size)
                        out.writeLong(item.modified)
                        out.flush()

                        if (!offsetWait.await(30, TimeUnit.SECONDS)) {
                            throw IOException("প্রাপক সাড়া দেয়নি")
                        }

                        val offset = offsetValue

                        if (offset < 0) {
                            throw IOException("প্রাপকের ফোনে জায়গা নেই")
                        }

                        if (offset > size) {
                            throw IOException("অফসেট ঠিক নেই")
                        }

                        sentFrom = offset

                        val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)

                        stream.use { source ->
                            if (offset > 0) {
                                DirectTransfer.skipTo(source, offset)
                            }

                            val buffer = ByteArray(DirectTransfer.BUFFER_SIZE)
                            var sent = offset
                            var last = 0L

                            while (sent < size) {
                                val want = minOf(buffer.size.toLong(), size - sent).toInt()
                                val n = source.read(buffer, 0, want)

                                if (n < 0) {
                                    throw IOException("ফাইল মাঝপথে বদলে গেছে: ${item.name}")
                                }

                                out.write(buffer, 0, n)
                                sent += n

                                val now = SystemClock.elapsedRealtime()

                                if (now - last > 250) {
                                    last = now

                                    val seconds = maxOf((now - begin) / 1000.0, 0.3)
                                    val speed =
                                        (bytes + (sent - offset)) / 1048576.0 / seconds

                                    updateTransfer(
                                        true,
                                        fmtFiles(total),
                                        overall,
                                        completed + sent,
                                        speed,
                                        "(${index + 1}/$total) ${item.name}"
                                    )
                                }
                            }
                        }

                        out.flush()
                    }

                    var acked = false
                    var waited = 0

                    while (!acked && waited < 600 && dataOut != null) {
                        acked = ackWait.await(1, TimeUnit.SECONDS)
                        waited++
                    }

                    if (!acked) {
                        throw IOException("নিশ্চিতকরণ পাওয়া যায়নি")
                    }

                    dirty = false

                    if (!ackOk) {
                        throw IOException(
                            "প্রাপকের ফোনে সেভ হয়নি। জায়গা খালি করে আবার পাঠান"
                        )
                    }

                    bytes += size - sentFrom
                    completed += size

                    addHistory(item.name, size, true)

                } finally {
                    try {
                        pfd.close()
                    } catch (_: Exception) {
                    }
                }

                runOnUiThread {
                    items = items - item
                }
            }

            val seconds = maxOf((SystemClock.elapsedRealtime() - begin) / 1000.0, 0.001)
            val speed = bytes / 1048576.0 / seconds
            val finalCompleted = completed

            updateTransfer(true, fmtFiles(total), finalCompleted, finalCompleted, speed, "")

            runOnUiThread {
                sendingNow = false
                show(
                    "সব ফাইল পাঠানো হয়েছে ✅ ($total টি) • গড় " +
                        "%.1f MB/s".format(speed)
                )
            }

        } catch (e: Exception) {
            val note = "পাঠানো ব্যর্থ: ${e.message ?: "অজানা সমস্যা"}"
            failNote = note

            if (dirty) {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }

            runOnUiThread {
                sendingNow = false
                show(note + "\n" + resumeHint)
            }
        }
    }.start()
}

internal fun MainActivity.linkLost(announce: Boolean) {
    val hadLink = dataOut != null || socket != null

    try {
        socket?.close()
    } catch (_: Exception) {
    }

    try {
        serverSocket?.close()
    } catch (_: Exception) {
    }

    dataOut = null
    socket = null
    serverSocket = null
    linking = false
    sendingNow = false
    receivingNow = false

    val manager = p2p
    val currentChannel = channel

    if (manager != null && currentChannel != null) {
        try {
            manager.removeGroup(currentChannel, null)
        } catch (_: Exception) {
        }
    }

    if (announce && hadLink) {
        tTitle?.text = "⚠ সংযোগ বিচ্ছিন্ন"

        show(
            if (failNote.isNotEmpty()) failNote + "\n" + resumeHint
            else "সংযোগ বিচ্ছিন্ন"
        )
    }

    failNote = ""
}
