package com.habibitservice.myshare

import android.os.Handler
import android.os.Looper

// ---------- Auto-retry after a native-start stall ----------
//
// Log 2026-12-26 (preview32, A23 -> S10): hello and device
// info exchanged both ways, then the sender's native start
// write stalled for the full 12s watchdog and the receiver
// never saw message 19. Three manual attempts stalled the
// same way, and the native failure path ended the session
// with "try again" -- the existing auto-reconnect in
// sendDirect only covers exceptions from the Kotlin
// protocol, and onConnected had already cleared the QR
// pairing, so no rejoin was even possible.
//
// Fix: keep a copy of the scanned pairing (and, on the
// receiver, its own QR id/secret) across onConnected, and
// let a native-start failure schedule a reconnect + resend
// of the same queue, up to RECONNECT_ATTEMPTS times.

/** Save pairing for a possible retry; called in onConnected. */
internal fun MainActivity.rememberPairingForRetry() {
    if (pairSecret.isNotEmpty()) {
        retryPairSecret = pairSecret
        retryPairHost = pairHost
        retryPairPort = pairPort
        retryPairLanHost = pairLanHost
        retryPairGroupSsid = pairGroupSsid
        retryPairGroupPass = pairGroupPass
        retryPairFingerprint = pairFingerprint
    }
}

/**
 * Native start failed before any file byte moved (write
 * stall or ack timeout). Returns true when an auto-retry
 * was scheduled; the caller must not end the session then.
 */
internal fun MainActivity.scheduleNativeStartRetry(
    list: List<Item>,
    indices: List<Int>,
    reason: String
): Boolean {
    if (intentionalStop || TransferSession.cancelled) return false
    val canRejoin = retryPairSecret.isNotEmpty() &&
        (retryPairGroupSsid.isNotEmpty() ||
            retryPairHost.isNotEmpty() ||
            retryPairLanHost.isNotEmpty())
    if (!canRejoin ||
        directRetryAttempts >= TransferConfig.RECONNECT_ATTEMPTS
    ) {
        CrashLog.note(
            this,
            "native start retry not possible: $reason " +
                "canRejoin=$canRejoin " +
                "attempts=$directRetryAttempts"
        )
        return false
    }
    directRetryAttempts++
    val attempt = directRetryAttempts
    directRetryQueue = list
    directRetryIndices = indices
    sendingNow = false
    val note = "Connection stalled. Reconnecting " +
        "(attempt $attempt/${TransferConfig.RECONNECT_ATTEMPTS})…"
    failNote = note
    TransferSession.reconnecting(note)
    show(note)
    CrashLog.note(
        this,
        "native start auto-retry $attempt/" +
            "${TransferConfig.RECONNECT_ATTEMPTS}: $reason"
    )
    Handler(Looper.getMainLooper()).postDelayed({
        if (directRetryQueue.isEmpty() || intentionalStop ||
            TransferSession.cancelled || dataOut != null
        ) {
            return@postDelayed
        }
        // Restore the scanned pairing so the QR join paths
        // work exactly as after the scan. onConnected then
        // sees directRetryQueue and resends automatically.
        pairSecret = retryPairSecret
        pairHost = retryPairHost
        pairPort = retryPairPort
        pairLanHost = retryPairLanHost
        pairGroupSsid = retryPairGroupSsid
        pairGroupPass = retryPairGroupPass
        pairFingerprint = retryPairFingerprint
        lanFallbackTried = false
        qrScanConnecting = true
        pairConnecting = true
        stopDiscoveryForQr()
        show("Reconnecting…")
        if (pairGroupSsid.isNotEmpty() && hasDirect &&
            payloadGroupJoinable()
        ) {
            joinQrGroup { qrDiscoveryFallback() }
        } else {
            val host = pairLanHost.ifEmpty { pairHost }
            if (host.isNotEmpty()) {
                connectQrDirect(
                    host,
                    if (pairPort > 0) pairPort else port,
                    pairSecret
                ) { qrDiscoveryFallback() }
            } else {
                qrDiscoveryFallback()
            }
        }
    }, 2000)
    return true
}
