package com.habibitservice.myshare

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// ---------- Media list cache (preview9) ----------
//
// Audio/video lists used to rescan everything on every open:
// audio merged every volume, ran a 31-extension Files-table
// query and then walked the whole storage tree (up to 60k
// entries) before showing a single song; video re-ran the
// full MediaStore query with no cache at all. That is why
// the lists took so long to appear.
//
// Now: memory cache first (instant), disk cache second
// (instant after a restart, loaded in the background), then
// a fast MediaStore pass, and only then the expensive deep
// audio scan — throttled to at most once per 30 minutes
// unless the user taps refresh. Each stage is delivered to
// the screen as soon as it is ready, so cached songs show
// immediately and fresh ones replace them quietly.

internal object MediaCache {
    class Slot(
        val entries: List<Entry>,
        val savedAt: Long,
        val deepAt: Long
    )

    val memory = HashMap<String, Slot>()
    val diskLoaded = HashSet<String>()
    val refreshing = HashMap<String, MutableList<(List<Entry>, Boolean) -> Unit>>()
}

private const val DEEP_SCAN_INTERVAL_MS = 30L * 60 * 1000

internal fun MainActivity.mediaCacheKey(kind: Int): String {
    val filter = when (kind) {
        0 -> if (photosFilterOn()) "f1" else "f0"
        2 -> if (musicFilterOn()) "f1" else "f0"
        else -> "f0"
    }
    return "kind$kind-$filter"
}

/** Instant memory-cache peek (null when nothing cached yet). */
internal fun MainActivity.peekCategory(kind: Int): List<Entry>? =
    synchronized(MediaCache) {
        MediaCache.memory[mediaCacheKey(kind)]?.entries
    }

private fun MainActivity.cacheFile(key: String): File =
    File(filesDir, "media-cache-$key.json")

private fun entrySignature(entries: List<Entry>): Long {
    var hash = entries.size.toLong()
    for (e in entries) {
        hash = hash * 31 + e.item.uri.hashCode()
        hash = hash * 31 + e.item.size
        hash = hash * 31 + e.item.modified
    }
    return hash
}

private fun MainActivity.readDiskCache(key: String): MediaCache.Slot? {
    return try {
        val file = cacheFile(key)
        if (!file.isFile || file.length() == 0L) return null
        val root = JSONObject(file.readText())
        val rows = root.getJSONArray("entries")
        val out = ArrayList<Entry>(rows.length())
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            out += Entry(
                Item(
                    Uri.parse(o.getString("uri")),
                    o.getString("name"),
                    o.getLong("size"),
                    o.getLong("modified")
                ),
                o.optString("subtitle"),
                o.getInt("kind"),
                o.optLong("mediaId", -1L),
                o.optString("pkg").ifEmpty { null },
                o.optLong("durationMs", 0L),
                o.optString("folderKey"),
                o.optString("folderName"),
                o.optString("title"),
                o.optLong("albumId", -1L)
            )
        }
        MediaCache.Slot(
            out,
            root.optLong("savedAt", 0L),
            root.optLong("deepAt", 0L)
        )
    } catch (_: Exception) {
        null
    }
}

private fun MainActivity.writeDiskCache(
    key: String,
    slot: MediaCache.Slot
) {
    try {
        val rows = JSONArray()
        for (e in slot.entries) {
            rows.put(
                JSONObject()
                    .put("uri", e.item.uri.toString())
                    .put("name", e.item.name)
                    .put("size", e.item.size)
                    .put("modified", e.item.modified)
                    .put("subtitle", e.subtitle)
                    .put("kind", e.kind)
                    .put("mediaId", e.mediaId)
                    .put("pkg", e.pkg ?: "")
                    .put("durationMs", e.durationMs)
                    .put("folderKey", e.folderKey)
                    .put("folderName", e.folderName)
                    .put("title", e.title)
                    .put("albumId", e.albumId)
            )
        }
        val root = JSONObject()
            .put("savedAt", slot.savedAt)
            .put("deepAt", slot.deepAt)
            .put("entries", rows)
        val tmp = File(filesDir, "media-cache-$key.tmp")
        tmp.writeText(root.toString())
        tmp.renameTo(cacheFile(key))
    } catch (_: Exception) {
    }
}

private fun MainActivity.storeCache(
    key: String,
    entries: List<Entry>,
    deepAt: Long
) {
    val slot = MediaCache.Slot(
        entries, System.currentTimeMillis(), deepAt
    )
    synchronized(MediaCache) {
        MediaCache.memory[key] = slot
        MediaCache.diskLoaded += key
    }
    writeDiskCache(key, slot)
}

/**
 * Refresh a category in stages. [onStage] is called on a
 * background thread with (entries, isFinal); callers hop to
 * the UI thread themselves. Cached entries are delivered
 * first, then the fast pass, then the full/deep result.
 * Concurrent refreshes of the same category are merged.
 */
internal fun MainActivity.refreshCategory(
    kind: Int,
    forceDeep: Boolean = false,
    onStage: (List<Entry>, Boolean) -> Unit
) {
    val key = mediaCacheKey(kind)
    val cached = peekCategory(kind)
    if (cached != null) {
        // Show what we have right away; refresh behind it.
        onStage(cached, false)
    }
    val first = synchronized(MediaCache) {
        val waiting = MediaCache.refreshing[key]
        if (waiting != null) {
            waiting += onStage
            false
        } else {
            MediaCache.refreshing[key] = mutableListOf(onStage)
            true
        }
    }
    if (!first) return

    pool.execute {
        var lastSignature = cached?.let { entrySignature(it) }
        fun emit(entries: List<Entry>, isFinal: Boolean) {
            val signature = entrySignature(entries)
            if (signature == lastSignature && !isFinal) return
            lastSignature = signature
            val callbacks = synchronized(MediaCache) {
                MediaCache.refreshing[key]?.toList() ?: emptyList()
            }
            callbacks.forEach { cb ->
                try {
                    cb(entries, isFinal)
                } catch (_: Exception) {
                }
            }
        }

        try {
            // Disk cache (first open after a restart).
            var slot = synchronized(MediaCache) {
                MediaCache.memory[key]
            }
            if (slot == null) {
                val fromDisk = synchronized(MediaCache) {
                    if (key in MediaCache.diskLoaded) {
                        null
                    } else {
                        MediaCache.diskLoaded += key
                        readDiskCache(key)
                    }
                }
                if (fromDisk != null) {
                    slot = fromDisk
                    synchronized(MediaCache) {
                        MediaCache.memory[key] = fromDisk
                    }
                    emit(fromDisk.entries, false)
                }
            }
            val deepAt = slot?.deepAt ?: 0L
            val deepDue = forceDeep || slot == null ||
                System.currentTimeMillis() - deepAt >
                DEEP_SCAN_INTERVAL_MS

            when (kind) {
                2 -> {
                    // Fast pass: audio collections only.
                    val fast = try {
                        loadAudioFast()
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (fast.isNotEmpty()) emit(fast, false)
                    if (deepDue) {
                        // Deep pass: Files table + folder scan.
                        val full = try {
                            loadAllAudio()
                        } catch (_: Exception) {
                            fast
                        }
                        val merged = if (full.size >= fast.size) {
                            full
                        } else {
                            fast
                        }
                        storeCache(
                            key, merged, System.currentTimeMillis()
                        )
                        emit(merged, true)
                    } else {
                        // Merge fast results over the cache so
                        // newly indexed songs appear, without
                        // dropping deep-scan-only songs.
                        val merged = mergeEntries(
                            fast, slot?.entries ?: emptyList()
                        )
                        storeCache(key, merged, deepAt)
                        emit(merged, true)
                    }
                }
                1, 0 -> {
                    // Quick pass: newest items first, capped,
                    // so the list paints before the full query.
                    val quick = try {
                        queryMediaLimited(kind, 200)
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (quick.isNotEmpty()) emit(quick, false)
                    val full = try {
                        loadCategoryFresh(kind)
                    } catch (_: Exception) {
                        quick
                    }
                    storeCache(key, full, System.currentTimeMillis())
                    emit(full, true)
                }
                else -> {
                    val full = try {
                        loadCategoryFresh(kind)
                    } catch (_: Exception) {
                        emptyList()
                    }
                    storeCache(key, full, System.currentTimeMillis())
                    emit(full, true)
                }
            }
        } catch (_: Exception) {
            emit(cached ?: emptyList(), true)
        } finally {
            synchronized(MediaCache) {
                MediaCache.refreshing.remove(key)
            }
        }
    }
}

private fun mergeEntries(
    primary: List<Entry>,
    extra: List<Entry>
): List<Entry> {
    val seen = HashSet<String>()
    val out = ArrayList<Entry>(primary.size + extra.size)
    for (e in primary + extra) {
        val key = e.item.name.lowercase() + "|" + e.item.size
        if (seen.add(key) && seen.add(e.item.uri.toString())) {
            out += e
        }
    }
    return out.sortedWith(
        compareBy(
            { it.title.ifEmpty { it.item.name }.lowercase() },
            { it.item.name.lowercase() }
        )
    )
}

/**
 * Synchronous category load for background callers: returns
 * the cache when there is one (and refreshes behind it),
 * otherwise computes and caches the full result.
 */
internal fun MainActivity.loadCategoryCached(kind: Int): List<Entry> {
    peekCategory(kind)?.let { cached ->
        refreshCategory(kind) { _, _ -> }
        return cached
    }
    val key = mediaCacheKey(kind)
    val fromDisk = synchronized(MediaCache) {
        if (key in MediaCache.diskLoaded) {
            null
        } else {
            MediaCache.diskLoaded += key
            readDiskCache(key)
        }
    }
    if (fromDisk != null) {
        synchronized(MediaCache) {
            MediaCache.memory[key] = fromDisk
        }
        refreshCategory(kind) { _, _ -> }
        return fromDisk.entries
    }
    val full = loadCategoryFresh(kind)
    storeCache(key, full, System.currentTimeMillis())
    return full
}

/** Warm audio/video caches quietly after app start. */
internal fun MainActivity.prewarmMediaCache() {
    pool.execute {
        for (kind in listOf(2, 1)) {
            try {
                refreshCategory(kind) { _, _ -> }
            } catch (_: Exception) {
            }
        }
    }
}
