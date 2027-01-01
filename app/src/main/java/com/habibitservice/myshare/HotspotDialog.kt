package com.habibitservice.myshare

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Hotspot guidance for search / receive (user order
 * 2026-12-26: "হটস্পট ডায়ালগটা চালু করো").
 *
 * Search over the LAN only finds the other phone when both
 * phones share one network (same Wi-Fi, or one joined to
 * the other's hotspot). Without that, search silently
 * found nothing. Now, when search or receive starts with
 * no shared network, a dialog explains the hotspot way,
 * opens the system hotspot settings, and restarts the
 * search when the user comes back. "Continue anyway"
 * keeps the existing Wi-Fi Direct / Nearby flow, which
 * does not need a shared network.
 */

internal const val HOTSPOT_SETTINGS_REQUEST = 42

private object HotspotDialogState {
    var awaitingReturn = false
    var awaitingReceiving = false
    var lastShownAtMs = 0L
    var suppressNext = false
}

/**
 * True when this phone is on a shared local network:
 * joined to a Wi-Fi / hotspot (wlan interface with an
 * IPv4 address) or running its own hotspot (ap
 * interface). Mobile data alone does not count, and a
 * Wi-Fi Direct group (p2p) does not either: the group is
 * created by Receive itself, so counting it would hide
 * the dialog exactly when it is needed.
 */
internal fun MainActivity.hasSharedNetwork(): Boolean {
    return try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        var shared = false
        while (!shared && interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            val name = iface.name.lowercase()
            if (!name.startsWith("wlan") &&
                !name.startsWith("ap")
            ) {
                continue
            }
            try {
                if (!iface.isUp || iface.isLoopback) continue
            } catch (e: Exception) {
                CrashLog.note(
                    this,
                    "hotspot check iface $name: ${e.message}"
                )
                continue
            }
            val addresses = iface.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address is Inet4Address &&
                    !address.isLoopbackAddress
                ) {
                    val ip = address.hostAddress ?: ""
                    if (isValidIpv4(ip) &&
                        !ip.startsWith("169.254.")
                    ) {
                        shared = true
                        break
                    }
                }
            }
        }
        shared
    } catch (e: Exception) {
        CrashLog.note(
            this,
            "hotspot check failed: " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        // Unknown: do not nag with the dialog.
        true
    }
}

/**
 * Show the hotspot dialog when search/receive starts
 * without a shared network. Search keeps running behind
 * the dialog; dismissing it changes nothing.
 */
internal fun MainActivity.maybeShowHotspotDialog(
    receiving: Boolean
) {
    if (isFinishing || isReady() || TransferSession.active) {
        return
    }
    if (HotspotDialogState.awaitingReturn) return
    if (hasSharedNetwork()) {
        HotspotDialogState.lastShownAtMs = 0L
        return
    }
    if (HotspotDialogState.suppressNext) {
        HotspotDialogState.suppressNext = false
        return
    }
    val now = System.currentTimeMillis()
    if (now - HotspotDialogState.lastShownAtMs < 30_000L) {
        return
    }
    HotspotDialogState.lastShownAtMs = now
    CrashLog.note(
        this,
        "hotspot dialog shown receiving=$receiving"
    )

    val dialog = AlertDialog.Builder(this)
        .setTitle("No shared network")
        .setMessage(
            "The two phones are not on the same network, " +
                "so search may not find the other phone.\n\n" +
                "1. Turn on the hotspot on one phone.\n" +
                "2. Join that hotspot from the other " +
                "phone's Wi-Fi.\n" +
                "3. Come back here — search starts again " +
                "by itself.\n\n" +
                "No internet is needed. Or continue " +
                "without a hotspot: Wi-Fi Direct and " +
                "Nearby still work, and the QR code " +
                "connects directly."
        )
        .setPositiveButton("Open hotspot settings") { _, _ ->
            openHotspotSettings(receiving)
        }
        .setNegativeButton("Continue anyway", null)
        .create()
    animShowDialog(dialog)
}

/** Open the system hotspot (tethering) settings page. */
private fun MainActivity.openHotspotSettings(
    receiving: Boolean
) {
    HotspotDialogState.awaitingReturn = true
    HotspotDialogState.awaitingReceiving = receiving
    // Coming back restarts the search; do not pop the
    // dialog again on that restart even if the hotspot
    // is still off.
    HotspotDialogState.suppressNext = true

    val attempts = listOf(
        Intent("android.settings.TETHER_SETTINGS"),
        Intent().setComponent(
            ComponentName(
                "com.android.settings",
                "com.android.settings.TetherSettings"
            )
        ),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS)
    )
    for (intent in attempts) {
        try {
            startActivityForResult(
                intent, HOTSPOT_SETTINGS_REQUEST
            )
            CrashLog.note(
                this,
                "hotspot settings opened: " +
                    (intent.action ?: intent.component.toString())
            )
            return
        } catch (e: Exception) {
            CrashLog.note(
                this,
                "hotspot settings attempt failed: " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }
    HotspotDialogState.awaitingReturn = false
    Toast.makeText(
        this,
        "Open Settings, turn on the hotspot, then " +
            "search again.",
        Toast.LENGTH_LONG
    ).show()
}

/**
 * Back from hotspot settings (activity result or resume,
 * whichever comes first): restart the flow the user was
 * in, so the now-shared network is searched right away.
 */
internal fun MainActivity.onHotspotSettingsReturn() {
    if (!HotspotDialogState.awaitingReturn) return
    HotspotDialogState.awaitingReturn = false
    if (isFinishing || isReady() || TransferSession.active) {
        return
    }
    val receiving = HotspotDialogState.awaitingReceiving
    val shared = hasSharedNetwork()
    CrashLog.note(
        this,
        "hotspot settings return receiving=$receiving " +
            "sharedNetwork=$shared"
    )
    Toast.makeText(
        this,
        if (shared) {
            "Shared network found. Searching again…"
        } else {
            "Still no shared network. Searching again…"
        },
        Toast.LENGTH_SHORT
    ).show()

    if (receiving) {
        // Re-entry keeps the same QR/group and refreshes
        // the QR address + LAN announce for the new
        // network.
        if (role == 2) receive()
    } else if (role == 1 || role == 3) {
        discover()
    }
}
