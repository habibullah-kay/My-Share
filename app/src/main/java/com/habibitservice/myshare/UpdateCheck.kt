package com.habibitservice.myshare

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// ---------- In-app update dialog (GitHub Releases) ----------
//
// Distribution is GitHub Releases first (Play later). The check
// asks GitHub for the latest release of habibullah-kay/My-Share
// and prompts only when its tag is strictly newer than the
// installed versionName. Preview builds ("1.0.preview") count
// as older than the matching release ("v1.0.0"), so the dialog
// can be tested before the first release. Offline or no
// release yet: silent, no dialog, no error codes. "Later"
// remembers that version and does not re-prompt for it.

private const val UPDATE_API =
    "https://api.github.com/repos/habibullah-kay/My-Share/releases/latest"

private const val PREF_LAST_UPDATE_CHECK = "last_update_check"
private const val PREF_DISMISSED_UPDATE = "dismissed_update_version"
private const val UPDATE_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

/** Numeric version parts, e.g. "v1.0.1" -> [1, 0, 1]. */
private fun versionParts(raw: String): List<Int> =
    raw.trim().removePrefix("v").removePrefix("V")
        .substringBefore('-')
        .split('.')
        .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

/**
 * True when [releaseTag] is strictly newer than [current].
 * A preview build of the same numbers ("1.0.preview" vs
 * "v1.0.0") is older than the release.
 */
internal fun isNewerRelease(releaseTag: String, current: String): Boolean {
    val release = versionParts(releaseTag)
    val installed = versionParts(current)
    val count = maxOf(release.size, installed.size)
    for (i in 0 until count) {
        val r = release.getOrElse(i) { 0 }
        val c = installed.getOrElse(i) { 0 }
        if (r != c) return r > c
    }
    return current.contains("preview", ignoreCase = true)
}

internal fun MainActivity.checkForUpdates(manual: Boolean) {
    val now = System.currentTimeMillis()
    if (!manual) {
        val last = prefs.getLong(PREF_LAST_UPDATE_CHECK, 0L)
        if (now - last < UPDATE_CHECK_INTERVAL_MS) return
    }
    prefs.edit().putLong(PREF_LAST_UPDATE_CHECK, now).apply()

    Thread {
        val release = try {
            fetchLatestRelease()
        } catch (_: Exception) {
            null
        }

        runOnUiThread {
            if (isFinishing) return@runOnUiThread

            if (release == null) {
                if (manual) {
                    Toast.makeText(
                        this,
                        "Could not check for updates. " +
                            "Check your internet connection.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return@runOnUiThread
            }

            val current = try {
                packageManager.getPackageInfo(packageName, 0)
                    .versionName ?: ""
            } catch (_: Exception) {
                ""
            }

            if (!isNewerRelease(release.tag, current)) {
                if (manual) {
                    Toast.makeText(
                        this,
                        "You're up to date",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return@runOnUiThread
            }

            if (!manual &&
                prefs.getString(PREF_DISMISSED_UPDATE, "") == release.tag
            ) {
                return@runOnUiThread
            }

            showUpdateDialog(release)
        }
    }.start()
}

private class ReleaseInfo(
    val tag: String,
    val notes: String,
    val downloadUrl: String
)

private fun fetchLatestRelease(): ReleaseInfo? {
    val connection = URL(UPDATE_API).openConnection()
        as HttpURLConnection
    connection.connectTimeout = 5000
    connection.readTimeout = 5000
    connection.setRequestProperty(
        "Accept", "application/vnd.github+json"
    )
    connection.setRequestProperty("User-Agent", "MyShare-Android")

    try {
        // 404 until the first release is published: silent.
        if (connection.responseCode != 200) return null

        val body = connection.inputStream.bufferedReader()
            .use { it.readText() }
        val json = JSONObject(body)
        val tag = json.optString("tag_name")
        if (tag.isEmpty()) return null

        // Prefer the APK asset; fall back to the release page.
        var download = json.optString("html_url")
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    download = asset.optString("browser_download_url")
                    break
                }
            }
        }
        if (download.isEmpty()) return null

        return ReleaseInfo(
            tag = tag,
            notes = json.optString("body").trim(),
            downloadUrl = download
        )
    } finally {
        connection.disconnect()
    }
}

private fun MainActivity.showUpdateDialog(release: ReleaseInfo) {
    val version = release.tag.removePrefix("v").removePrefix("V")
    val notes = release.notes
        .replace(Regex("[#>*`_]"), "")
        .trim()
        .take(500)

    val message = buildString {
        append("Version ")
        append(version)
        append(" is available.")
        if (notes.isNotEmpty()) {
            append("\n\n")
            append(notes)
        }
    }

    AlertDialog.Builder(this)
        .setIcon(R.mipmap.ic_launcher)
        .setTitle("Update available")
        .setMessage(message)
        .setPositiveButton("Update now") { _, _ ->
            try {
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse(release.downloadUrl)
                    )
                )
            } catch (_: Exception) {
                Toast.makeText(
                    this,
                    "Could not open the download page.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        .setNegativeButton("Later") { _, _ ->
            prefs.edit()
                .putString(PREF_DISMISSED_UPDATE, release.tag)
                .apply()
        }
        .show()
}
