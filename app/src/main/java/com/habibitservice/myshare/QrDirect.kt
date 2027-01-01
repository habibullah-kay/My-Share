package com.habibitservice.myshare

import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel

/**
 * QR direct address: the receiver listens on its current
 * network address right away and puts that IP:port in the
 * QR, so the sender connects straight to the socket and
 * skips peer discovery, group formation and the accept
 * prompt. This works when both phones already share a
 * network (same Wi-Fi, or one joined to the other's
 * hotspot). When they do not, the direct attempt fails
 * fast and the existing discovery flow takes over.
 */

/** This phone's current IPv4 address, or "" when it has none. */
internal fun MainActivity.currentIpAddress(): String {
    val candidates = mutableListOf<Pair<String, String>>()
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            try {
                if (!iface.isUp || iface.isLoopback) continue
            } catch (_: Exception) {
                continue
            }
            val addresses = iface.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address is Inet4Address && !address.isLoopbackAddress) {
                    address.hostAddress?.let {
                        candidates += iface.name to it
                    }
                }
            }
        }
    } catch (_: Exception) {
    }
    return pickCurrentIp(candidates)
}

/**
 * Opens the shared accept loop on [port] if it is not open
 * already. One listener serves every path: QR direct (LAN /
 * hotspot address) and Wi-Fi Direct group owner (the group
 * address), so the two can never fight over the port.
 * linkLost()/fullReset() close it as before.
 */
internal fun MainActivity.startAcceptServer(): Boolean {
    synchronized(this) {
        val existing = serverChannel
        if (existing != null && existing.isOpen) return true

        return try {
            val server = ServerSocketChannel.open()
            server.socket().reuseAddress = true
            server.socket().receiveBufferSize = TransferConfig.SOCKET_BUFFER
            // Listen on one real interface address instead of 0.0.0.0.
            // The peer always arrives on the address this phone advertises
            // (QR host / Wi-Fi Direct group address), so binding there
            // changes nothing for a legitimate transfer, but it stops an
            // unknown device on mobile data or another Wi-Fi network from
            // opening a control socket. When no usable address exists yet
            // the wildcard bind is kept, otherwise receiving could not start.
            val bindAddress = currentIpAddress().takeIf { it.isNotEmpty() }
            if (bindAddress != null) {
                server.bind(InetSocketAddress(bindAddress, port))
            } else {
                server.bind(InetSocketAddress(port))
            }
            serverChannel = server
            serverSocket = server.socket()
            // Announce on the LAN while waiting to receive
            // (self-gates on role/server/link; see
            // LanDiscovery.kt).
            startLanAnnounce()

            Thread {
                try {
                    while (true) {
                        val channel = server.accept()
                        tuneSocket(channel)
                        Thread { handleAccepted(channel) }.start()
                    }
                } catch (_: Exception) {
                    // Listener closed (link lost / reset): the
                    // fields are cleared by linkLost, or by us
                    // when this is still the current listener.
                    synchronized(this@startAcceptServer) {
                        if (serverChannel === server) {
                            serverChannel = null
                            serverSocket = null
                        }
                    }
                }
            }.start()
            true
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Sender side of a scanned QR address: connect straight to
 * the receiver's socket, prove the QR session token, and
 * hand the socket to the normal Direct control setup.
 * [onFail] runs on the UI thread when the address cannot be
 * reached, so the caller can fall back to discovery; it is
 * not called when the user already cancelled meanwhile.
 */
internal fun MainActivity.connectQrDirect(
    host: String,
    targetPort: Int,
    token: String,
    viaP2pGroup: Boolean = false,
    onFail: () -> Unit
) {
    val attempt = autoAttempt
    show("Connecting directly…")

    Thread {
        var channel: SocketChannel? = null
        try {
            val candidate = SocketChannel.open()
            candidate.socket().receiveBufferSize =
                TransferConfig.SOCKET_BUFFER
            candidate.socket().sendBufferSize =
                TransferConfig.SOCKET_BUFFER
            // Bounded wait: a stale address (other network)
            // must fail in seconds, not hang the flow.
            candidate.socket().connect(
                InetSocketAddress(host, targetPort),
                QR_DIRECT_TIMEOUT_MS
            )
            channel = candidate
            tuneSocket(candidate)

            // Session token first; the receiver checks it
            // against the secret in its own QR before the
            // usual hello handshake starts.
            val out = DataOutputStream(candidate.socket().getOutputStream())
            out.writeByte(DirectTransfer.MSG_QR_AUTH.toInt())
            out.writeUTF(token)
            out.flush()

            candidate.socket().soTimeout = QR_DIRECT_TIMEOUT_MS
            val ack = candidate.socket().getInputStream().read()
            candidate.socket().soTimeout = 0
            if (ack != DirectTransfer.MSG_QR_AUTH.toInt()) {
                throw java.io.IOException("QR session refused")
            }

            if (attempt != autoAttempt || intentionalStop ||
                dataOut != null
            ) {
                try { candidate.close() } catch (_: Exception) {}
                return@Thread
            }

            setupControl(candidate, viaP2pGroup = viaP2pGroup)
            openDataChannels(host, targetPort)
        } catch (_: Exception) {
            try { channel?.close() } catch (_: Exception) {}
            runOnUiThread {
                if (attempt == autoAttempt && !intentionalStop &&
                    dataOut == null
                ) {
                    onFail()
                }
            }
        }
    }.start()
}

private const val QR_DIRECT_TIMEOUT_MS = 1500
