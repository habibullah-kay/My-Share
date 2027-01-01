package com.habibitservice.myshare

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.View
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.ExecutorService

// Cover art + embedded lyrics loading for Now Playing,
// split out of AudioNowPlaying.kt (500-700 line rule).
// Same track is never reloaded, so button presses do not
// flicker the cover; results are dropped if the screen
// moved on or the track changed while loading.

internal class AudioCoverLoader(
    private val activity: MainActivity,
    private val pool: ExecutorService,
    private val cover: ImageView,
    private val noArt: View,
    private val lyricsBadge: View,
    private val lyricsText: TextView,
    private val lyricsScroll: ScrollView
) {
    private var artUri: String? = null
    private var lyricsUri: String? = null

    private fun stillCurrent(t: Track): Boolean =
        activity.screen == "audioPlayer" &&
            AudioEngine.current?.item?.uri == t.item.uri

    fun loadArt(t: Track) {
        if (artUri == t.item.uri.toString()) return
        artUri = t.item.uri.toString()
        cover.setImageDrawable(null)
        noArt.visibility = View.VISIBLE
        pool.execute {
            var bmp: Bitmap? = null
            try {
                if (t.albumId > 0) {
                    val albumArtUri = Uri.parse(
                        "content://media/external/audio/" +
                            "albumart/" + t.albumId
                    )
                    activity.contentResolver
                        .openInputStream(albumArtUri)?.use {
                            bmp = BitmapFactory.decodeStream(it)
                        }
                }
            } catch (e: Exception) {
                CrashLog.note(
                    activity,
                    "album art: ${e.javaClass.simpleName}"
                )
            }
            if (bmp == null) {
                var mmr: MediaMetadataRetriever? = null
                try {
                    mmr = MediaMetadataRetriever()
                    mmr.setDataSource(activity, t.item.uri)
                    val bytes = mmr.embeddedPicture
                    if (bytes != null) {
                        bmp = BitmapFactory.decodeByteArray(
                            bytes, 0, bytes.size
                        )
                    }
                } catch (e: Exception) {
                    CrashLog.note(
                        activity,
                        "embedded art: ${e.javaClass.simpleName}"
                    )
                } finally {
                    try {
                        mmr?.release()
                    } catch (e: Exception) {
                        CrashLog.note(
                            activity,
                            "retriever release: " +
                                e.javaClass.simpleName
                        )
                    }
                }
            }
            activity.runOnUiThread {
                if (!stillCurrent(t)) return@runOnUiThread
                if (bmp != null) {
                    cover.setImageBitmap(bmp)
                    noArt.visibility = View.GONE
                    cover.alpha = 0.35f
                    cover.animate().alpha(1f)
                        .setDuration(260).start()
                }
            }
        }
    }

    fun loadLyrics(t: Track) {
        if (lyricsUri == t.item.uri.toString()) return
        lyricsUri = t.item.uri.toString()
        lyricsBadge.visibility = View.GONE
        lyricsText.text = "Loading lyrics…"
        lyricsScroll.scrollTo(0, 0)
        pool.execute {
            val text = loadEmbeddedLyrics(activity, t.item.uri)
            activity.runOnUiThread {
                if (!stillCurrent(t)) return@runOnUiThread
                if (text != null) {
                    lyricsBadge.visibility = View.VISIBLE
                    lyricsText.text = text
                } else {
                    lyricsText.text = "No lyrics in this file."
                }
            }
        }
    }
}
