package com.habibitservice.myshare

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Android side of the LAN announce (see LanAnnounce.kt for
 * the LocalSend concept this adapts) plus the protocol-v7
 * device-info exchange on the Direct control socket.
 *
 * While this phone waits on the Receive screen it announces
 * itself on the multicast group; a sender whose QR address
 * went stale listens for the announce carrying the QR
 * fingerprint and reconnects to the announced address,
 * still proving the QR token. No UI change: discovery
 * results are only used inside the existing QR flow, and
 * device info is logged, not shown.
 */

internal const val MSG_DEVICE_INFO = 22

/**
 * Stable identity fingerprint: SHA-256 of a random
 * per-install secret kept in app-private preferences.
 * LocalSend fingerprints its TLS certificate; My Share has
 * no certificate, so this identifies the install only and
 * is not encryption or proof by itself (the QR token is
 * the proof). The secret itself never leaves the phone.
 */
internal fun MainActivity.deviceFingerprint(): String {
    return try {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        var secret = prefs.getString("device_identity_secret", "") ?: ""
        if (secret.length < 32) {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            secret = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString("device_identity_secret", secret).apply()
            CrashLog.note(this, "device identity created")
        }
        MessageDigest.getInstance("SHA-256")
            .digest(secret.toByteArray())
            .joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        CrashLog.note(
            this,
            "device fingerprint fallback: " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        MessageDigest.getInstance("SHA-256")
            .digest((Build.MODEL + "|" + deviceName()).toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

internal fun MainActivity.ownDeviceInfoJson(announce: Boolean): String =
    encodeLanAnnounce(
        alias = ownP2pName.ifBlank { deviceName() },
        version = TransferConfig.PROTOCOL_VERSION.toString(),
        deviceModel = Build.MODEL ?: "",
        fingerprint = deviceFingerprint(),
        port = port,
        announce = announce
    )

private fun MainActivity.acquireMulticastLock(
    tag: String
): WifiManager.MulticastLock? {
    return try {
        val wifi = applicationContext
            .getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifi.createMulticastLock(tag).apply {
            setReferenceCounted(false)
            acquire()
        }
    } catch (e: Exception) {
        CrashLog.note(
            this,
            "multicast lock failed: " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        null
    }
}

private fun MainActivity.releaseMulticastLock(
    lock: WifiManager.MulticastLock?
) {
    try {
        if (lock?.isHeld == true) lock.release()
    } catch (e: Exception) {
        CrashLog.note(this, "multicast lock release failed: ${e.message}")
    }
}

/**
 * Announce while waiting to receive. Idempotent; the
 * thread stops itself when the link comes up, the accept
 * server closes, or Receive is left. Burst first
 * (100/500/2000 ms, like LocalSend) because the network
 * may not be ready, then every 5 s.
 */
internal fun MainActivity.startLanAnnounce() {
    synchronized(this) {
        if (lanAnnounceRunning) return
        lanAnnounceRunning = true
    }
    Thread {
        val lock = acquireMulticastLock("myshare-lan-announce")
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket()
            socket.broadcast = true
            val group = InetAddress.getByName(LAN_MULTICAST_GROUP)
            CrashLog.note(
                this,
                "lan announce start group=$LAN_MULTICAST_GROUP" +
                    ":$LAN_MULTICAST_PORT"
            )
            val delays = longArrayOf(100, 500, 2000, 5000)
            var round = 0
            while (role == 2 && !intentionalStop &&
                serverChannel?.isOpen == true && dataOut == null
            ) {
                val payload = ownDeviceInfoJson(announce = true)
                    .toByteArray(Charsets.UTF_8)
                try {
                    socket.send(
                        DatagramPacket(
                            payload, payload.size,
                            group, LAN_MULTICAST_PORT
                        )
                    )
                } catch (e: Exception) {
                    CrashLog.noteThrottled(
                        this, "lan-announce-send",
                        "lan announce send failed: " +
                            "${e.javaClass.simpleName}: ${e.message}"
                    )
                }
                Thread.sleep(delays[minOf(round, delays.lastIndex)])
                round++
            }
        } catch (e: Exception) {
            CrashLog.note(
                this,
                "lan announce stopped: " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        } finally {
            try {
                socket?.close()
            } catch (e: Exception) {
                CrashLog.note(this, "lan announce socket close: ${e.message}")
            }
            releaseMulticastLock(lock)
            synchronized(this) { lanAnnounceRunning = false }
            CrashLog.note(this, "lan announce end")
        }
    }.start()
}

/**
 * One-shot listen for the QR receiver's announce. Calls
 * [onResult] exactly once (peer or null) on a worker
 * thread; the caller hops to the UI thread.
 */
internal fun MainActivity.listenForLanPeer(
    qrFingerprint: String,
    timeoutMs: Long,
    onResult: (LanPeer?) -> Unit
) {
    Thread {
        val lock = acquireMulticastLock("myshare-lan-listen")
        var socket: MulticastSocket? = null
        var found: LanPeer? = null
        try {
            val group = InetAddress.getByName(LAN_MULTICAST_GROUP)
            socket = MulticastSocket(LAN_MULTICAST_PORT).apply {
                reuseAddress = true
                soTimeout = 500
                joinGroup(group)
            }
            CrashLog.note(
                this,
                "lan listen start timeoutMs=$timeoutMs"
            )
            val deadline = System.currentTimeMillis() + timeoutMs
            val own = deviceFingerprint()
            while (found == null &&
                System.currentTimeMillis() < deadline &&
                !intentionalStop && dataOut == null
            ) {
                val buffer = ByteArray(4096)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val raw = String(
                    packet.data, 0, packet.length, Charsets.UTF_8
                )
                val host = packet.address?.hostAddress ?: ""
                val peer = decodeLanAnnounce(raw, host) ?: continue
                if (peer.fingerprint == own) continue
                if (lanPeerMatchesQr(peer, qrFingerprint)) {
                    found = peer
                } else {
                    CrashLog.noteThrottled(
                        this, "lan-peer-other",
                        "lan peer ignored alias=${peer.alias} " +
                            "host=$host (fingerprint mismatch)"
                    )
                }
            }
            try {
                socket.leaveGroup(group)
            } catch (e: Exception) {
                CrashLog.note(this, "lan leave group: ${e.message}")
            }
        } catch (e: Exception) {
            CrashLog.note(
                this,
                "lan listen failed: " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        } finally {
            try {
                socket?.close()
            } catch (e: Exception) {
                CrashLog.note(this, "lan listen socket close: ${e.message}")
            }
            releaseMulticastLock(lock)
        }
        CrashLog.note(
            this,
            if (found != null) {
                "lan listen found alias=${found.alias} " +
                    "host=${found.host}:${found.port}"
            } else {
                "lan listen timeout, no matching peer"
            }
        )
        onResult(found)
    }.start()
}

/**
 * Protocol v7 device info, sent once per control link and
 * only to a v7 peer (older peers would reject message 22).
 * Callers that are about to send another control message
 * (native start) call this inside the same sendLock block
 * so device info can never land after it.
 */
internal fun MainActivity.sendDeviceInfoIfNeeded(out: DataOutputStream) {
    synchronized(sendLock) {
        if (peerVersion < 7 || deviceInfoSent) return
        try {
            out.writeByte(MSG_DEVICE_INFO)
            out.writeUTF(ownDeviceInfoJson(announce = false))
            out.flush()
            deviceInfoSent = true
            CrashLog.note(this, "device info sent")
        } catch (e: Exception) {
            CrashLog.note(
                this,
                "device info send failed: " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }
}

internal fun MainActivity.handleDeviceInfo(raw: String) {
    val peer = decodeLanAnnounce(raw)
    if (peer == null) {
        CrashLog.note(this, "device info ignored: unparsable")
        return
    }
    peerDeviceInfo =
        "${peer.alias} (${peer.deviceModel}) v${peer.version}"
    CrashLog.note(
        this,
        "device info peer=$peerDeviceInfo " +
            "fingerprint=${peer.fingerprint.take(12)}…"
    )
    if (pairFingerprint.isNotEmpty() &&
        peer.fingerprint != pairFingerprint
    ) {
        // QR token already authenticated this link; a
        // mismatch means the QR came from another install.
        // Log it plainly, do not silently trust the alias.
        CrashLog.note(
            this,
            "device info fingerprint does not match scanned QR"
        )
    }
}
