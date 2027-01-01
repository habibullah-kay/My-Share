package com.habibitservice.myshare

import android.annotation.SuppressLint
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import java.io.FileInputStream
import java.io.IOException

internal object DirectTransfer {

    const val PORT = 8988
    const val BUFFER_SIZE = 256 * 1024

    const val FILE_START: Byte = 1
    const val SAVE_ACK: Byte = 2
    const val RESUME_OFFSET: Byte = 3
    const val MSG_HELLO: Byte = 10
    const val MSG_QR_AUTH: Byte = 11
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
    // Listen on the current address right away: a sender
    // scanning the QR connects to this socket directly,
    // without waiting for discovery or a group. Also
    // reopens the listener on the reconnect wait.
    startAcceptServer()
    // Create the Wi-Fi Direct group whose SSID/passphrase
    // go into the QR, so scanning works with no shared
    // Wi-Fi. Failure is silent: LAN QR + discovery remain.
    createQrGroup()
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
                "Step 1/4: Waiting for the sender… (keep this screen open)"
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
            p2pListener("Step 1/4: Searching for phones...")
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

    if (!searching || qrScanConnecting) return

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
    // Never stack a second PBC request (second system prompt)
    // on top of a QR join or an already pending request.
    if (qrScanConnecting || pairGroupJoining) return
    if (pairConnecting && lastDirectDevice?.deviceAddress ==
        device.deviceAddress
    ) return
    pairConnecting = true
    lastDirectDevice = device
    val manager = p2p ?: return
    val currentChannel = channel ?: return
    val activity = this

    val config = WifiP2pConfig()
    config.deviceAddress = device.deviceAddress
    config.wps.setup = WpsInfo.PBC
    config.groupOwnerIntent = 0

    show("Step 2/4: Request sent. Accept it on the other phone.")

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

    // Capture the link this broadcast is about: the callback is
    // async, and a newer link may replace it meanwhile.
    val generation = controlGeneration
    try {
        manager.requestConnectionInfo(currentChannel) { info ->
            if (info != null && info.groupFormed &&
                pairGroupJoining && !info.isGroupOwner
            ) {
                // Joined the receiver's QR group: connect to
                // its socket with the QR token (not the plain
                // group-client path in startLink).
                pairGroupJoining = false
                val host = info.groupOwnerAddress?.hostAddress
                    ?: pairHost
                CrashLog.note(this, "qr group joined host=$host")
                if (host.isNotEmpty() && dataOut == null &&
                    !intentionalStop
                ) {
                    connectQrDirect(
                        host,
                        if (pairPort > 0) pairPort else port,
                        pairSecret,
                        viaP2pGroup = true
                    ) { qrDiscoveryFallback() }
                }
            } else if (info != null && info.groupFormed &&
                qrScanConnecting && role != 2
            ) {
                // Repeat broadcast for the QR group we just
                // joined: the QR-token socket owns this link.
                // startLink here would open a second, tokenless
                // connection beside it.
                CrashLog.noteThrottled(
                    this, "qr-group-repeat",
                    "qr group broadcast ignored, QR socket owns link"
                )
            } else if (info != null && info.groupFormed) {
                if (role == 2 && info.isGroupOwner &&
                    qrGroupSsid.isEmpty()
                ) {
                    readQrGroupInfo()
                }
                startLink(info)
            } else if (dataOut != null && controlViaP2pGroup &&
                generation == controlGeneration
            ) {
                // Only a group link dies with its group. A QR/LAN
                // link (controlViaP2pGroup=false) has no group by
                // design; tearing it down here closed the socket
                // mid-send (ClosedChannelException after hello).
                CrashLog.note(
                    this,
                    "p2p group gone, linkLost gen=$generation"
                )
                linkLost(true, generation)
            } else if (dataOut != null) {
                CrashLog.noteThrottled(
                    this, "p2p-link-kept",
                    "p2p no group but link kept " +
                        "viaP2p=$controlViaP2pGroup gen=$generation " +
                        "current=$controlGeneration"
                )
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
