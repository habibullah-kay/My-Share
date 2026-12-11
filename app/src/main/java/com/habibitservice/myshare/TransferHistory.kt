
package com.habibitservice.myshare

import org.json.JSONArray
import org.json.JSONObject

internal data class TransferRecord(
    val name: String,
    val size: Long,
    val time: Long,
    val sent: Boolean
)

internal fun MainActivity.addHistory(
    name: String,
    size: Long,
    sent: Boolean
) {
    synchronized(prefs) {
        try {
            val old = JSONArray(
                prefs.getString("history", "[]")
            )

            val out = JSONArray()

            out.put(
                JSONObject()
                    .put("n", name)
                    .put("s", size)
                    .put("t", System.currentTimeMillis())
                    .put("d", if (sent) 1 else 0)
            )

            for (i in 0 until minOf(old.length(), 99)) {
                out.put(old.get(i))
            }

            prefs.edit()
                .putString("history", out.toString())
                .apply()

        } catch (_: Exception) {
        }
    }
}

internal fun MainActivity.readHistory(): List<TransferRecord> {
    val records = mutableListOf<TransferRecord>()

    try {
        val array = JSONArray(
            prefs.getString("history", "[]")
        )

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue

            records.add(
                TransferRecord(
                    name = item.optString("n"),
                    size = item.optLong("s"),
                    time = item.optLong("t"),
                    sent = item.optInt("d") == 1
                )
            )
        }
    } catch (_: Exception) {
    }

    return records
}

internal fun MainActivity.clearHistory() {
    prefs.edit()
        .remove("history")
        .apply()
}
