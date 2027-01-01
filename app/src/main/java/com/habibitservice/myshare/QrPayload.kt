package com.habibitservice.myshare

/**
 * Pure QR payload logic (no Android types) so encode/decode
 * and address choice can be unit-tested off-device.
 *
 * Wire format stays the flat JSON object older builds already
 * parse with JSONObject, so an old scanner simply ignores the
 * new keys and uses discovery exactly as before:
 *   app, v, m (mode), i (session id), n (device name),
 *   s (session secret / token), a (Wi-Fi Direct MAC),
 *   h (receiver's current IP), p (receiver's listen port)
 * When h/p are present the scanner connects straight to that
 * socket and skips discovery entirely.
 */
internal data class QrPayload(
    val mode: String,
    val id: String,
    val name: String,
    val secret: String,
    val mac: String,
    val host: String,
    val port: Int,
    // Wi-Fi Direct group the receiver created for this QR
    // (empty on LAN-only / old codes) and its LAN address.
    val groupSsid: String = "",
    val groupPass: String = "",
    val lanHost: String = "",
    // Receiver identity fingerprint (preview27): lets the
    // scanner match the receiver's LAN multicast announce
    // when the address in the QR went stale. Old builds
    // ignore the extra key.
    val fingerprint: String = ""
)

internal fun encodeQrPayload(
    id: String,
    name: String,
    secret: String,
    mac: String,
    host: String,
    port: Int,
    groupSsid: String = "",
    groupPass: String = "",
    lanHost: String = "",
    fingerprint: String = ""
): String {
    val group = isValidGroup(groupSsid, groupPass)
    val sb = StringBuilder()
    sb.append("{\"app\":\"myshare\",\"v\":")
    sb.append(if (group) 4 else 3)
    sb.append(",\"m\":\"a\"")
    appendQrField(sb, "i", id)
    appendQrField(sb, "n", name)
    appendQrField(sb, "s", secret)
    if (mac.isNotEmpty()) appendQrField(sb, "a", mac)
    if (isValidIpv4(host) && port in 1..65535) {
        appendQrField(sb, "h", host)
        sb.append(",\"p\":").append(port)
    }
    if (group) {
        appendQrField(sb, "g", groupSsid)
        appendQrField(sb, "k", groupPass)
    }
    if (isValidIpv4(lanHost) && lanHost != host) {
        appendQrField(sb, "l", lanHost)
    }
    if (isValidFingerprint(fingerprint)) {
        appendQrField(sb, "f", fingerprint)
    }
    sb.append('}')
    return sb.toString()
}

private fun appendQrField(sb: StringBuilder, key: String, value: String) {
    sb.append(",\"").append(key).append("\":\"")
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
 * Parses a flat JSON object with string/number values (the
 * only shapes this app writes, old and new). Returns null
 * when the text is not a My Share QR payload. A malformed
 * host/port is dropped, never trusted: the caller then
 * falls back to discovery.
 */
internal fun decodeQrPayload(raw: String): QrPayload? {
    val fields = parseFlatJsonObject(raw) ?: return null
    if (fields["app"] != "myshare") return null

    val host = fields["h"] ?: ""
    val port = fields["p"]?.toIntOrNull() ?: 0
    val direct = isValidIpv4(host) && port in 1..65535

    return QrPayload(
        mode = fields["m"] ?: "",
        id = fields["i"] ?: "",
        name = fields["n"] ?: "",
        secret = fields["s"] ?: "",
        mac = fields["a"] ?: "",
        host = if (direct) host else "",
        port = if (direct) port else 0,
        groupSsid = if (isValidGroup(
                fields["g"] ?: "", fields["k"] ?: ""
            )
        ) fields["g"] ?: "" else "",
        groupPass = if (isValidGroup(
                fields["g"] ?: "", fields["k"] ?: ""
            )
        ) fields["k"] ?: "" else "",
        lanHost = (fields["l"] ?: "").takeIf { isValidIpv4(it) } ?: "",
        fingerprint = (fields["f"] ?: "")
            .takeIf { isValidFingerprint(it) } ?: ""
    )
}

/**
 * A Wi-Fi Direct group credential pair from a QR: Android
 * group names start with DIRECT-, passphrases are 8-63
 * chars. Anything else is dropped, never joined.
 */
internal fun isValidGroup(ssid: String, pass: String): Boolean =
    ssid.startsWith("DIRECT-") && ssid.length in 8..32 &&
        pass.length in 8..63 &&
        ssid.none { it.code < 0x20 } && pass.none { it.code < 0x20 }

internal fun isValidIpv4(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4) return false
    for (part in parts) {
        if (part.isEmpty() || part.length > 3) return false
        if (part.length > 1 && part[0] == '0') return false
        val value = part.toIntOrNull() ?: return false
        if (value !in 0..255) return false
    }
    // 0.0.0.0 and 255.255.255.255 are never a phone.
    return host != "0.0.0.0" && host != "255.255.255.255"
}

/**
 * Chooses the address the receiver puts in its QR from the
 * phone's current interfaces (interface name to IPv4).
 * A formed Wi-Fi Direct group (p2p*) wins, then the phone's
 * own hotspot (ap*), then the Wi-Fi it is joined to (wlan*),
 * then anything else private. Loopback and link-local
 * addresses are never advertised.
 */
internal fun pickCurrentIp(candidates: List<Pair<String, String>>): String {
    fun rank(name: String): Int {
        val n = name.lowercase()
        return when {
            n.startsWith("p2p") -> 0
            n.startsWith("ap") -> 1
            n.startsWith("wlan") -> 2
            n.startsWith("rmnet") || n.startsWith("ccmni") ||
                n.startsWith("tun") || n.startsWith("dummy") -> 9
            else -> 3
        }
    }

    return candidates
        .filter { (_, ip) ->
            isValidIpv4(ip) &&
                !ip.startsWith("127.") &&
                !ip.startsWith("169.254.")
        }
        .sortedBy { (name, _) -> rank(name) }
        .firstOrNull { (name, _) -> rank(name) < 9 }
        ?.second ?: ""
}

internal fun parseFlatJsonObject(raw: String): Map<String, String>? {
    var i = 0
    val n = raw.length

    fun skipWs() {
        while (i < n && raw[i].isWhitespace()) i++
    }

    fun parseString(): String? {
        if (i >= n || raw[i] != '"') return null
        i++
        val sb = StringBuilder()
        while (i < n) {
            val c = raw[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= n) return null
                    when (val e = raw[i++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            if (i + 4 > n) return null
                            val code = raw.substring(i, i + 4)
                                .toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            i += 4
                        }
                        else -> return null
                    }
                }
                else -> sb.append(c)
            }
        }
        return null
    }

    skipWs()
    if (i >= n || raw[i] != '{') return null
    i++

    val out = mutableMapOf<String, String>()
    skipWs()
    if (i < n && raw[i] == '}') return out

    while (true) {
        skipWs()
        val key = parseString() ?: return null
        skipWs()
        if (i >= n || raw[i] != ':') return null
        i++
        skipWs()
        if (i < n && raw[i] == '"') {
            out[key] = parseString() ?: return null
        } else {
            // Number / boolean / null: read to , or }
            val start = i
            while (i < n && raw[i] != ',' && raw[i] != '}') i++
            if (start == i) return null
            out[key] = raw.substring(start, i).trim()
        }
        skipWs()
        if (i >= n) return null
        when (raw[i]) {
            ',' -> i++
            '}' -> return out
            else -> return null
        }
    }
}
