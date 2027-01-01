package com.habibitservice.myshare

import android.annotation.SuppressLint
import android.content.Intent
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.widget.Toast
import com.google.android.gms.nearby.connection.Payload
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal fun randomText(len: Int): String {
    val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val random = SecureRandom()
    val sb = StringBuilder()

    for (i in 0 until len) {
        sb.append(chars[random.nextInt(chars.length)])
    }

    return sb.toString()
}

internal fun makeProof(secret: String, digits: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))

    val out = mac.doFinal(("myshare|" + digits).toByteArray())

    return out.joinToString("") { "%02x".format(it) }
}

internal fun validMac(address: String): Boolean =
    Regex("^([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}$").matches(address) &&
        address != "02:00:00:00:00:00"

internal fun niceName(raw: String): String {
    val parts = raw.split("|", limit = 3)

    return if (parts.size == 3 && parts[0].startsWith("MS")) {
        parts[2]
    } else {
        raw
    }
}

internal fun idOf(raw: String): String =
    raw.split("|").getOrNull(1) ?: ""

internal fun MainActivity.clearPairing() {
    pairId = ""
    pairSecret = ""
    pairName = ""
    pairAddr = ""
    pairHost = ""
    pairPort = 0
    pairLanHost = ""
    pairGroupSsid = ""
    pairGroupPass = ""
    pairFingerprint = ""
    lanFallbackTried = false
    pairGroupJoining = false
    qrScanConnecting = false
    pairConnecting = false
    proofToSend = ""

    qrId = ""
    qrSecret = ""
    expectedProof = ""
    awaitingProof = false
}

internal fun MainActivity.buildQrText(): String {
    // The QR carries the receiver's current address first:
    // a scanner on the same network connects straight to
    // IP:port and skips discovery. Name/MAC/secret stay in
    // the code so discovery (and older builds, which ignore
    // the address keys) still work when direct cannot.
    return encodeQrPayload(
        id = qrId,
        name = if (ownP2pName.isNotBlank()) ownP2pName else deviceName(),
        secret = qrSecret,
        mac = if (validMac(ownP2pAddress)) ownP2pAddress else "",
        // Only advertise an address that is really listening.
        // Group address first (works with no shared Wi-Fi),
        // LAN address beside it for the same-network fast path.
        host = if (serverChannel?.isOpen == true) {
            qrGroupHost.ifEmpty { currentIpAddress() }
        } else {
            ""
        },
        port = port,
        groupSsid = if (serverChannel?.isOpen == true) {
            qrGroupSsid
        } else {
            ""
        },
        groupPass = if (serverChannel?.isOpen == true) {
            qrGroupPass
        } else {
            ""
        },
        lanHost = if (serverChannel?.isOpen == true) {
            currentIpAddress()
        } else {
            ""
        },
        fingerprint = deviceFingerprint()
    )
}

internal fun MainActivity.refreshQr() {
    val image = qrImage ?: return

    if (role != 2 || qrId.isEmpty()) return

    try {
        val text = buildQrText()
        // Re-rendering the dot QR is wasted work when the
        // address/name did not change (own-device updates
        // fire repeatedly while receiving).
        if (text == lastQrText && image === lastQrImage) return
        lastQrText = text
        lastQrImage = image
        image.setImageBitmap(QrTools.make(text, 700))
    } catch (e: Exception) {
        show("Could not create the QR code. Please try again.")
    }
}

@Suppress("DEPRECATION")
internal fun MainActivity.deviceFrom(intent: Intent): WifiP2pDevice? =
    if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(
            WifiP2pManager.EXTRA_WIFI_P2P_DEVICE,
            WifiP2pDevice::class.java
        )
    } else {
        intent.getParcelableExtra<WifiP2pDevice>(
            WifiP2pManager.EXTRA_WIFI_P2P_DEVICE
        )
    }

internal fun MainActivity.rememberOwn(device: WifiP2pDevice?) {
    if (device == null) return

    ownP2pName = device.deviceName ?: ""
    ownP2pAddress = device.deviceAddress ?: ""

    refreshQr()
}

internal fun MainActivity.readOwnDevice() {
    val manager = p2p ?: return
    val currentChannel = channel ?: return

    if (Build.VERSION.SDK_INT >= 29) {
        try {
            manager.requestDeviceInfo(currentChannel) { device ->
                rememberOwn(device)
            }
        } catch (_: SecurityException) {
        }
    }
}

internal fun MainActivity.scanQr() {
    QrTools.scan(
        this,
        { raw -> onQrScanned(raw) },
        { message ->
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    )
}

internal fun MainActivity.onQrScanned(raw: String) {
    val payload = decodeQrPayload(raw)

    if (payload == null) {
        Toast.makeText(
            this,
            "This is not a My Share QR code",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    // Old QR codes pinned a mode ("d"/"n"); new ones are
    // automatic ("a"). Old codes are still understood: that
    // session simply uses the transport the code names.
    feedbackSound()
    beginAutoTransport()
    when (payload.mode) {
        "d" -> {
            if (!hasDirect) {
                Toast.makeText(
                    this,
                    "This phone cannot use the connection in that QR code. Please tap Receive on the other phone and scan again.",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
            autoFallbackUsed = true
        }
        "n" -> {
            useDirect = false
            autoFallbackUsed = true
        }
    }

    pairId = payload.id
    pairSecret = payload.secret
    pairName = payload.name
    pairAddr = payload.mac
    pairHost = payload.host
    pairPort = payload.port
    pairLanHost = payload.lanHost
    pairGroupSsid = payload.groupSsid
    pairGroupPass = payload.groupPass
    pairFingerprint = payload.fingerprint
    lanFallbackTried = false
    // One connection attempt only, owned by the QR flow.
    // Stop the running peer discovery (and any pending PBC
    // request it started) so it cannot race the QR join and
    // show the system accept prompt a second time.
    qrScanConnecting = true
    pairConnecting = true
    stopDiscoveryForQr()

    // Files already chosen (Send flow, Files screen, player):
    // stay the sender so connecting sends them at once, with
    // no extra Send tap. Previously role dropped to 3 here
    // unless the radar screen was showing, which landed on
    // "Connected. Now tap Send".
    stageFilesSelection()
    if (items.isNotEmpty() || picked.isNotEmpty()) {
        if (items.isEmpty()) items = picked.values.toList()
        role = 1
    } else if (role != 2) {
        role = 3
    }

    if (pairHost.isNotEmpty() && payload.mode != "n") {
        // Order: same-network LAN address first (fastest),
        // then join the Wi-Fi Direct group named in the QR
        // (no shared Wi-Fi needed), then old discovery.
        lastMessage = ""
        showDevices()
        val lan = pairLanHost.ifEmpty {
            if (pairGroupSsid.isEmpty()) pairHost else ""
        }
        val canGroup = pairGroupSsid.isNotEmpty() && hasDirect &&
            payloadGroupJoinable()
        qrRaceLanFailed = false
        qrRaceGroupFailed = false
        if (lan.isNotEmpty() && canGroup) {
            // Race both paths at once, like a Wi-Fi QR scan:
            // no waiting for the LAN attempt to time out
            // before the group join even starts. First socket
            // to connect wins; the loser is ignored/cancelled
            // (dataOut guard + cancel in onConnected).
            connectQrDirect(lan, pairPort, pairSecret) {
                qrRaceLanFailed = true
                if (qrRaceGroupFailed) qrDiscoveryFallback()
            }
            joinQrGroup {
                qrRaceGroupFailed = true
                if (qrRaceLanFailed) qrDiscoveryFallback()
            }
        } else if (lan.isNotEmpty()) {
            connectQrDirect(lan, pairPort, pairSecret) {
                qrGroupOrDiscovery()
            }
        } else {
            qrGroupOrDiscovery()
        }
        return
    }

    qrDiscoveryFallback()
}

/** Join the QR Wi-Fi Direct group, else discovery. */
internal fun MainActivity.qrGroupOrDiscovery() {
    if (pairGroupSsid.isNotEmpty() && hasDirect &&
        payloadGroupJoinable()
    ) {
        joinQrGroup { qrDiscoveryFallback() }
    } else {
        qrDiscoveryFallback()
    }
}

internal fun MainActivity.qrDiscoveryFallback() {
    if (intentionalStop || dataOut != null) return
    // QR address(es) failed: before old discovery, listen
    // briefly for the receiver's LAN multicast announce
    // (matched by the QR fingerprint) in case its address
    // changed after the QR was shown. Connecting still
    // proves the QR token, so a stray announce cannot
    // hijack the session.
    if (pairFingerprint.isNotEmpty() && !lanFallbackTried &&
        pairSecret.isNotEmpty()
    ) {
        lanFallbackTried = true
        show("Searching…")
        val fingerprint = pairFingerprint
        val secret = pairSecret
        listenForLanPeer(fingerprint, 3500) { peer ->
            runOnUiThread {
                if (intentionalStop || dataOut != null) {
                    // User cancelled or another path connected.
                } else if (peer != null) {
                    connectQrDirect(peer.host, peer.port, secret) {
                        qrDiscoveryFallback()
                    }
                } else {
                    qrDiscoveryFallback()
                }
            }
        }
        return
    }
    // QR paths exhausted: hand connection ownership back to
    // discovery (its accept prompt is expected from here).
    qrScanConnecting = false
    pairConnecting = false
    show("Searching…")
    withPermissions {
        lastMessage = ""
        showDevices()
        discover()
    }
}

internal fun MainActivity.handleAuth(id: String, text: String) {
    if (role == 2 && awaitingProof &&
        MessageDigest.isEqual(text.toByteArray(), expectedProof.toByteArray())
    ) {
        awaitingProof = false
        client.sendPayload(id, Payload.fromBytes("AUTHOK".toByteArray()))
        onConnected()
    } else {
        awaitingProof = false
        client.disconnectFromEndpoint(id)
        endpoint = null
        show("QR code did not match, connection cancelled")
    }
}

internal fun MainActivity.handleAuthOk() {
    if (role != 2 && pairSecret.isNotEmpty()) {
        onConnected()
    }
}

/** Stop peer discovery + pending connect before a QR join. */
@SuppressLint("MissingPermission")
internal fun MainActivity.stopDiscoveryForQr() {
    searching = false
    val manager = p2p ?: return
    val currentChannel = channel ?: return
    try {
        manager.stopPeerDiscovery(currentChannel, null)
    } catch (_: Exception) {
    }
    if (!pairGroupJoining) {
        try {
            manager.cancelConnect(currentChannel, null)
        } catch (_: Exception) {
        }
    }
}
