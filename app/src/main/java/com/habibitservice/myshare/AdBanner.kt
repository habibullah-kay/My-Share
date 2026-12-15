package com.habibitservice.myshare

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// ---------- Own house-ad banner (remote config) ----------
//
// The home banner is the owner's own advertisement, changeable
// without an app update: the app fetches a small JSON file the
// owner controls (his GitHub repo by default) and shows the
// banner image it points to. Schema:
//
//   {
//     "enabled": true,
//     "imageUrl": "https://…/banner.png",
//     "linkUrl": "https://…",
//     "title": "optional text"
//   }
//
// enabled=false, an invalid config, or a failed fetch with no
// cache collapses the slot completely (no empty gap). The
// config and image are cached, so the ad shows instantly and
// refreshes in the background at most once per 6 hours (with
// no cache yet, each home visit retries so first setup is
// quick). Plain HTTPS GET only: no tracking, no personal
// data sent.

private const val AD_CONFIG_URL =
    "https://raw.githubusercontent.com/habibullah-kay/My-Share/main/ad.json"

private const val PREF_AD_CONFIG = "ad_config_json"
private const val PREF_AD_IMAGE_URL = "ad_image_url"
private const val PREF_AD_LAST_FETCH = "ad_last_fetch"
private const val AD_FETCH_INTERVAL_MS = 6L * 60 * 60 * 1000
private const val AD_IMAGE_FILE = "ad_banner.img"

private class AdConfig(
    val enabled: Boolean,
    val imageUrl: String,
    val linkUrl: String,
    val title: String
) {
    val valid: Boolean
        get() = enabled &&
            (isHttps(imageUrl) || title.isNotEmpty()) &&
            (linkUrl.isEmpty() || isHttps(linkUrl))
}

private fun isHttps(url: String): Boolean =
    url.startsWith("https://", ignoreCase = true)

private fun parseAdConfig(json: String?): AdConfig? {
    if (json.isNullOrEmpty()) return null
    return try {
        val obj = JSONObject(json)
        AdConfig(
            enabled = obj.optBoolean("enabled", false),
            imageUrl = obj.optString("imageUrl").trim(),
            linkUrl = obj.optString("linkUrl").trim(),
            title = obj.optString("title").trim()
        )
    } catch (_: Exception) {
        null
    }
}

/** Show the cached ad (if any) and refresh it when stale. */
internal fun MainActivity.bindAdBanner(homeRoot: View) {
    val slot = homeRoot.findViewById<View>(R.id.layoutAdBanner)
        ?: return
    val image = homeRoot.findViewById<ImageView>(R.id.imgAdBanner)
    val titleView = homeRoot.findViewById<TextView>(R.id.txtAdTitle)

    fun show(config: AdConfig?) {
        if (config == null || !config.valid) {
            slot.visibility = View.GONE
            return
        }
        val file = File(cacheDir, AD_IMAGE_FILE)
        val bitmap = if (isHttps(config.imageUrl) &&
            prefs.getString(PREF_AD_IMAGE_URL, "") == config.imageUrl &&
            file.exists()
        ) {
            decodeAdBitmap(file)
        } else {
            null
        }
        when {
            bitmap != null -> {
                image.setImageBitmap(bitmap)
                image.visibility = View.VISIBLE
                titleView.visibility = View.GONE
            }
            config.title.isNotEmpty() -> {
                titleView.text = config.title
                titleView.visibility = View.VISIBLE
                image.visibility = View.GONE
            }
            else -> {
                // Image configured but not downloaded yet:
                // keep the slot collapsed until it arrives.
                slot.visibility = View.GONE
                return
            }
        }
        slot.contentDescription =
            config.title.ifEmpty { "Advertisement" }
        slot.setOnClickListener {
            if (isHttps(config.linkUrl)) {
                try {
                    startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(config.linkUrl))
                    )
                } catch (_: Exception) {
                    // No browser available: do nothing.
                }
            }
        }
        slot.visibility = View.VISIBLE
    }

    val cachedJson = prefs.getString(PREF_AD_CONFIG, null)
    show(parseAdConfig(cachedJson))

    val now = System.currentTimeMillis()
    val last = prefs.getLong(PREF_AD_LAST_FETCH, 0L)
    if (cachedJson != null && now - last < AD_FETCH_INTERVAL_MS) return
    prefs.edit().putLong(PREF_AD_LAST_FETCH, now).apply()

    Thread {
        val freshJson = try {
            httpGetText(AD_CONFIG_URL)
        } catch (_: Exception) {
            null
        } ?: return@Thread // Offline: keep showing the cache.

        val config = parseAdConfig(freshJson)
        if (config == null || !config.valid) {
            // Disabled or invalid: clear the cache and collapse.
            prefs.edit()
                .remove(PREF_AD_CONFIG)
                .remove(PREF_AD_IMAGE_URL)
                .apply()
            File(cacheDir, AD_IMAGE_FILE).delete()
            runOnUiThread { if (!isFinishing) show(null) }
            return@Thread
        }

        // Download the image when it changed or is missing.
        val file = File(cacheDir, AD_IMAGE_FILE)
        if (isHttps(config.imageUrl) &&
            (prefs.getString(PREF_AD_IMAGE_URL, "") != config.imageUrl ||
                !file.exists())
        ) {
            val downloaded = try {
                httpDownload(config.imageUrl, file)
            } catch (_: Exception) {
                false
            }
            if (!downloaded && config.title.isEmpty()) {
                // Keep any previous cached ad rather than
                // showing a broken slot.
                return@Thread
            }
            if (downloaded) {
                prefs.edit()
                    .putString(PREF_AD_IMAGE_URL, config.imageUrl)
                    .apply()
            }
        }

        prefs.edit().putString(PREF_AD_CONFIG, freshJson).apply()
        runOnUiThread { if (!isFinishing) show(config) }
    }.start()
}

private fun decodeAdBitmap(file: File): android.graphics.Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 1200) sample *= 2
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    } catch (_: Exception) {
        null
    }
}

private fun httpGetText(url: String): String? {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 5000
    connection.readTimeout = 5000
    connection.setRequestProperty("User-Agent", "MyShare-Android")
    try {
        if (connection.responseCode != 200) return null
        return connection.inputStream.bufferedReader()
            .use { it.readText() }
            .take(64 * 1024)
    } finally {
        connection.disconnect()
    }
}

private fun httpDownload(url: String, dest: File): Boolean {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 5000
    connection.readTimeout = 15000
    connection.setRequestProperty("User-Agent", "MyShare-Android")
    try {
        if (connection.responseCode != 200) return false
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        connection.inputStream.use { input ->
            tmp.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > 4L * 1024 * 1024) {
                        tmp.delete()
                        return false
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
        if (tmp.length() == 0L) {
            tmp.delete()
            return false
        }
        dest.delete()
        return tmp.renameTo(dest)
    } finally {
        connection.disconnect()
    }
}
