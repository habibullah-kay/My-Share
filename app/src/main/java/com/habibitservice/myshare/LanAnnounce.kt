package com.habibitservice.myshare

/**
 * LAN discovery announce, adapted from LocalSend
 * (https://github.com/localsend/localsend, Apache-2.0):
 * a device waiting to receive periodically announces a
 * small JSON device-info object to a UDP multicast group
 * (alias, protocol version, device model/type, fingerprint,
 * listen port, protocol). This is our own implementation
 * and wire format ("protocol":"myshare", own port), not
 * LocalSend-compatible and no LocalSend code is copied;
 * see NOTICE in the app assets.
 *
 * The announce never carries the QR session secret. It only
 * lets a phone that already scanned the QR find the
 * receiver's current LAN address again (matched by the
 * fingerprint in the QR) when the address in the QR is
 * stale; connecting still requires the QR token.
 *
 * Pure logic (no Android types) so encode/decode/match can
 * be unit-tested off-device.
 */

internal const val LAN_MULTICAST_GROUP = "224.0.0.167"
internal const val LAN_MULTICAST_PORT = 53318

internal data class LanPeer(
    val alias: String,
    val version: String,
    val deviceModel: String,
    val deviceType: String,
    val fingerprint: String,
    val port: Int,
    val protocol: String,
    val announce: Boolean,
    // Sender address of the UDP packet; not in the JSON.
    val host: String = ""
)

internal fun encodeLanAnnounce(
    alias: String,
    version: String,
    deviceModel: String,
    fingerprint: String,
    port: Int,
    announce: Boolean
): String {
    val sb = StringBuilder()
    sb.append('{')
    appendLanField(sb, "alias", alias, first = true)
    appendLanField(sb, "version", version)
    appendLanField(sb, "deviceModel", deviceModel)
    appendLanField(sb, "deviceType", "mobile")
    appendLanField(sb, "fingerprint", fingerprint)
    sb.append(",\"port\":").append(port)
    appendLanField(sb, "protocol", "myshare")
    sb.append(",\"announce\":").append(if (announce) "true" else "false")
    sb.append('}')
    return sb.toString()
}

private fun appendLanField(
    sb: StringBuilder,
    key: String,
    value: String,
    first: Boolean = false
) {
    if (!first) sb.append(',')
    sb.append('"').append(key).append("\":\"")
    for (c in value) {
        when (c) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (c.code < 0x20) {
                sb.append("\\u%04x".format(c.code))
            } else {
                sb.append(c)
            }
        }
    }
    sb.append('"')
}

/**
 * Parses one announce/device-info object. Returns null for
 * anything that is not a My Share announce with a usable
 * fingerprint and port; unknown fields are ignored.
 */
internal fun decodeLanAnnounce(raw: String, host: String = ""): LanPeer? {
    val fields = parseFlatJsonObject(raw) ?: return null
    if (fields["protocol"] != "myshare") return null
    val fingerprint = fields["fingerprint"] ?: return null
    if (!isValidFingerprint(fingerprint)) return null
    val port = fields["port"]?.toIntOrNull() ?: return null
    if (port !in 1..65535) return null
    val alias = fields["alias"] ?: return null
    if (alias.isEmpty() || alias.length > 128) return null
    return LanPeer(
        alias = alias,
        version = fields["version"] ?: "",
        deviceModel = fields["deviceModel"] ?: "",
        deviceType = fields["deviceType"] ?: "",
        fingerprint = fingerprint,
        port = port,
        protocol = "myshare",
        announce = fields["announce"] == "true",
        host = host
    )
}

/** SHA-256 hex fingerprint of this phone's identity. */
internal fun isValidFingerprint(value: String): Boolean =
    value.length == 64 && value.all {
        it in '0'..'9' || it in 'a'..'f'
    }

/**
 * A discovered peer is the QR receiver only when the
 * fingerprint matches the one in the scanned QR. Alias
 * alone is never trusted (two phones can share a name).
 */
internal fun lanPeerMatchesQr(peer: LanPeer, qrFingerprint: String): Boolean =
    qrFingerprint.isNotEmpty() &&
        peer.fingerprint == qrFingerprint &&
        isValidIpv4(peer.host)
