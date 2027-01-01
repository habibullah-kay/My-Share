package com.habibitservice.myshare

import android.annotation.SuppressLint
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build

/**
 * QR Wi-Fi Direct: the receiver creates its own P2P group
 * and puts the group SSID/passphrase (plus group-owner IP,
 * port and session token) in the QR. The sender scans,
 * joins that group directly — no shared Wi-Fi, no peer
 * discovery, no accept prompt — then connects to the
 * receiver socket with the QR token as usual.
 *
 * Every failure here is silent fallback: the LAN address
 * in the same QR and the old discovery flow still work.
 * Joining by SSID/passphrase needs Android 10+ (API 29,
 * WifiP2pConfig.Builder); older senders use LAN/discovery.
 */

internal fun MainActivity.payloadGroupJoinable(): Boolean =
    Build.VERSION.SDK_INT >= 29

/**
 * Receiver: make sure a group we own exists for the QR.
 * Reuses a group we already own; never removes a group we
 * merely joined (that may be the user's own connection).
 */
@SuppressLint("MissingPermission")
/** Persisted QR group identity: same SSID/passphrase on
 * every Receive entry, across cancel, re-entry and activity
 * recreate, so the QR never changes under the scanner.
 * Generated once, then reused for the life of the install. */
internal fun MainActivity.persistedQrGroup(): Pair<String,String> {
    var name = prefs.getString("qrGroupName", "") ?: ""
    var pass = prefs.getString("qrGroupPass", "") ?: ""
    if (!isValidGroup(name, pass)) {
        name = "DIRECT-MS-" + randomText(6)
        pass = randomText(16)
        // commit(), not apply(): a reinstall/force-stop right
        // after generation must not lose the identity and
        // mint a new SSID next Receive.
        prefs.edit().putString("qrGroupName", name)
            .putString("qrGroupPass", pass).commit()
    }
    return name to pass
}

internal fun MainActivity.createQrGroup() {
    if (role != 2 || qrGroupCreating) return
    // Even with a remembered SSID, verify we still own
    // that group; if the system dropped it, recreate it
    // with the same persisted name/passphrase.
    val manager = p2p ?: return
    val currentChannel = channel ?: return
    qrGroupCreating = true

    try {
        manager.requestGroupInfo(currentChannel) { group ->
            if (role != 2) {
                qrGroupCreating = false
                return@requestGroupInfo
            }
            when {
                group != null && group.isGroupOwner -> {
                    val (wantName, _) = persistedQrGroup()
                    val actual = group.networkName ?: ""
                    if (actual != wantName &&
                        group.clientList.isEmpty() &&
                        !qrGroupCorrectiveTried
                    ) {
                        // A leftover/system group with a random
                        // name: adopting it overwrote the
                        // persisted SSID, so the QR kept
                        // changing. Remove the empty group and
                        // recreate with the persisted name once.
                        qrGroupCorrectiveTried = true
                        CrashLog.note(
                            this,
                            "qr group foreign ssid=$actual " +
                                "want=$wantName, recreating"
                        )
                        try {
                            manager.removeGroup(
                                currentChannel,
                                object : WifiP2pManager.ActionListener {
                                    override fun onSuccess() {
                                        if (role == 2) startQrGroup(
                                            manager, currentChannel
                                        ) else qrGroupCreating = false
                                    }
                                    override fun onFailure(r: Int) {
                                        qrGroupCreating = false
                                        if (role == 2) createQrGroup()
                                    }
                                }
                            )
                        } catch (_: Exception) {
                            qrGroupCreating = false
                        }
                    } else {
                        storeQrGroup(
                            actual,
                            group.passphrase ?: ""
                        )
                    }
                }
                group != null -> {
                    // Joined someone else's group: leave it
                    // alone, QR stays LAN/discovery only.
                    qrGroupSsid = ""
                    qrGroupPass = ""
                    qrGroupHost = ""
                    qrGroupCreating = false
                    CrashLog.note(
                        this, "qr group skipped: not owner"
                    )
                }
                else -> startQrGroup(manager, currentChannel)
            }
        }
    } catch (_: Exception) {
        qrGroupCreating = false
    }
}

@SuppressLint("MissingPermission")
private fun MainActivity.startQrGroup(
    manager: WifiP2pManager,
    currentChannel: WifiP2pManager.Channel
) {
    val listener = object : WifiP2pManager.ActionListener {
        override fun onSuccess() {
            // Group formed; credentials + owner address
            // arrive via group/connection info. Retry a few
            // times: info can lag formation by a moment.
            for (delayMs in longArrayOf(300, 1200, 3000)) {
                host.postDelayed({
                    if (role == 2 && qrGroupSsid.isEmpty()) {
                        readQrGroupInfo()
                    }
                }, delayMs)
            }
        }

        override fun onFailure(reason: Int) {
            qrGroupCreating = false
            CrashLog.note(
                this@startQrGroup,
                "qr group create failed reason=$reason"
            )
        }
    }
    try {
        if (Build.VERSION.SDK_INT >= 29) {
            // Persisted name/passphrase: recreating the
            // group (cancel, re-entry, recreate) yields the
            // exact same SSID, never a new one every few
            // seconds.
            val (name, pass) = persistedQrGroup()
            val config = WifiP2pConfig.Builder()
                .setNetworkName(name)
                .setPassphrase(pass)
                .build()
            manager.createGroup(currentChannel, config, listener)
        } else {
            @Suppress("DEPRECATION")
            manager.createGroup(currentChannel, listener)
        }
    } catch (_: Exception) {
        qrGroupCreating = false
    }
}

/** Receiver: read formed group credentials into the QR. */
@SuppressLint("MissingPermission")
internal fun MainActivity.readQrGroupInfo() {
    if (role != 2) return
    val manager = p2p ?: return
    val currentChannel = channel ?: return
    try {
        manager.requestGroupInfo(currentChannel) { group ->
            if (group != null && group.isGroupOwner &&
                role == 2
            ) {
                storeQrGroup(
                    group.networkName ?: "",
                    group.passphrase ?: ""
                )
            }
        }
    } catch (_: Exception) {
    }
}

private fun MainActivity.storeQrGroup(ssid: String, pass: String) {
    qrGroupCreating = false
    // Same group reported again by a broadcast: keep it,
    // no duplicate log / QR refresh.
    if (ssid == qrGroupSsid && pass == qrGroupPass &&
        qrGroupHost.isNotEmpty()
    ) return
    if (!isValidGroup(ssid, pass)) {
        CrashLog.note(this, "qr group info incomplete")
        return
    }
    qrGroupSsid = ssid
    qrGroupPass = pass
    // Never let a foreign/system group overwrite the
    // persisted identity. Only if we already tried the
    // corrective recreate and the system still renamed the
    // group do we adopt the actual name (committed), so
    // later recreates request that same SSID.
    val (wantName, _) = persistedQrGroup()
    if (ssid != wantName && qrGroupCorrectiveTried) {
        prefs.edit().putString("qrGroupName", ssid)
            .putString("qrGroupPass", pass).commit()
        CrashLog.note(
            this, "qr group system renamed $wantName -> $ssid, adopted"
        )
    }
    // Group-owner address: connection info is authoritative,
    // the p2p interface address is the fallback.
    val manager = p2p
    val currentChannel = channel
    if (manager != null && currentChannel != null) {
        try {
            fun askHost(triesLeft: Int) {
                manager.requestConnectionInfo(currentChannel) { info ->
                    val ownerHost =
                        info?.groupOwnerAddress?.hostAddress
                    qrGroupHost = if (!ownerHost.isNullOrEmpty()) {
                        ownerHost
                    } else {
                        currentIpAddress()
                    }
                    if (qrGroupHost.isEmpty() && triesLeft > 0 &&
                        role == 2
                    ) {
                        // Group formed but owner address not
                        // reported yet (log: host= empty).
                        host.postDelayed({ askHost(triesLeft - 1) }, 700)
                        return@requestConnectionInfo
                    }
                    if (qrGroupHost.isEmpty()) {
                        CrashLog.noteThrottled(
                            this, "qr-group-no-host",
                            "qr group ssid=$ssid host unknown yet"
                        )
                    } else {
                        CrashLog.note(
                            this,
                            "qr group ready ssid=$ssid host=$qrGroupHost"
                        )
                    }
                    refreshQr()
                }
            }
            askHost(3)
            return
        } catch (_: Exception) {
        }
    }
    qrGroupHost = currentIpAddress()
    refreshQr()
}

/**
 * Sender: join the group named in the scanned QR. The
 * connection broadcast then lands in checkConnection,
 * which connects to the group owner with the QR token.
 * [onFail] runs (UI thread) on refusal or timeout so the
 * caller can fall back to discovery.
 */
@SuppressLint("MissingPermission")
internal fun MainActivity.joinQrGroup(onFail: () -> Unit) {
    val manager = p2p
    val currentChannel = channel
    if (manager == null || currentChannel == null ||
        Build.VERSION.SDK_INT < 29
    ) {
        onFail()
        return
    }
    if (pairGroupJoining) return
    pairGroupJoining = true
    stopDiscoveryForQr()
    show("Joining Wi-Fi Direct group…")
    CrashLog.note(this, "qr group join ssid=$pairGroupSsid")

    val attempt = autoAttempt
    host.postDelayed({
        if (pairGroupJoining && attempt == autoAttempt &&
            dataOut == null && !intentionalStop
        ) {
            pairGroupJoining = false
            CrashLog.note(this, "qr group join timeout")
            onFail()
        }
    }, QR_GROUP_JOIN_TIMEOUT_MS)

    // Already a member of this exact group (e.g. rescanned):
    // connect to the owner socket directly. Calling connect()
    // again is what re-showed the system connection prompt.
    try {
        manager.requestGroupInfo(currentChannel) { group ->
            if (!pairGroupJoining) return@requestGroupInfo
            if (group != null && !group.isGroupOwner &&
                group.networkName == pairGroupSsid
            ) {
                pairGroupJoining = false
                CrashLog.note(this, "qr group already joined")
                val host = pairHost
                if (host.isNotEmpty() && dataOut == null &&
                    !intentionalStop
                ) {
                    connectQrDirect(
                        host,
                        if (pairPort > 0) pairPort else port,
                        pairSecret,
                        viaP2pGroup = true
                    ) { onFail() }
                } else {
                    onFail()
                }
                return@requestGroupInfo
            }
            connectQrGroup(manager, currentChannel, onFail)
        }
    } catch (_: Exception) {
        pairGroupJoining = false
        onFail()
    }
}

@SuppressLint("MissingPermission")
private fun MainActivity.connectQrGroup(
    manager: WifiP2pManager,
    currentChannel: WifiP2pManager.Channel,
    onFail: () -> Unit
) {
    try {
        // SSID + passphrase from the QR pre-authorizes the
        // join: no WPS/PBC accept prompt on either phone.
        val config = WifiP2pConfig.Builder()
            .setNetworkName(pairGroupSsid)
            .setPassphrase(pairGroupPass)
            .build()
        manager.connect(
            currentChannel,
            config,
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    // Request accepted; group formation is
                    // reported by the connection broadcast.
                }

                override fun onFailure(reason: Int) {
                    if (!pairGroupJoining) return
                    pairGroupJoining = false
                    CrashLog.note(
                        this@connectQrGroup,
                        "qr group join failed reason=$reason"
                    )
                    if (!intentionalStop && dataOut == null) {
                        onFail()
                    }
                }
            }
        )
    } catch (_: Exception) {
        pairGroupJoining = false
        onFail()
    }
}

private const val QR_GROUP_JOIN_TIMEOUT_MS = 15000L
