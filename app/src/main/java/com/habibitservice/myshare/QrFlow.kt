package com.habibitservice.myshare

import android.content.Intent
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.widget.Toast
import com.google.android.gms.nearby.connection.Payload
import org.json.JSONObject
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
    pairConnecting = false
    proofToSend = ""

    qrId = ""
    qrSecret = ""
    expectedProof = ""
    awaitingProof = false
}

internal fun MainActivity.buildQrText(): String {
    val o = JSONObject()

    // Automatic transport: the QR carries everything both
    // paths need (Wi-Fi Direct name/address and the Nearby
    // secret), so the scanner can try Direct first and fall
    // back to Nearby on its own.
    o.put("app", "myshare")
    o.put("v", 2)
    o.put("m", "a")
    o.put("i", qrId)
    o.put("n", if (ownP2pName.isNotBlank()) ownP2pName else deviceName())
    o.put("s", qrSecret)

    if (validMac(ownP2pAddress)) {
        o.put("a", ownP2pAddress)
    }

    return o.toString()
}

internal fun MainActivity.refreshQr() {
    val image = qrImage ?: return

    if (role != 2 || qrId.isEmpty()) return

    try {
        image.setImageBitmap(QrTools.make(buildQrText(), 700))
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
    val o = try {
        JSONObject(raw)
    } catch (_: Exception) {
        null
    }

    if (o == null || o.optString("app") != "myshare") {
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
    val mode = o.optString("m")
    beginAutoTransport()
    when (mode) {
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

    pairId = o.optString("i")
    pairSecret = o.optString("s")
    pairName = o.optString("n")
    pairAddr = o.optString("a")
    pairConnecting = false

    if (!(role == 1 && screen == "radar")) {
        role = 3
    }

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
