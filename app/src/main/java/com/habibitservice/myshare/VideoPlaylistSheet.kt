package com.habibitservice.myshare

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

// Video playlist sheet, split out of VideoPlayer.kt
// (500-700 line rule). Returns sheet + render function.

internal class VideoPlaylistSheet(
    val sheet: LinearLayout,
    val render: () -> Unit
)

internal fun MainActivity.buildVideoPlaylistSheet(
    root: FrameLayout,
    playlist: () -> List<Entry>,
    playlistIndex: () -> Int,
    playEntry: (Entry) -> Unit
): VideoPlaylistSheet {
    // Playlist sheet (hidden until the playlist icon).
    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = solid("#F21A120E", 24)
        setPadding(dp(18), dp(10), dp(18), dp(14))
        visibility = View.GONE
    }
    val handle = View(this).apply {
        background = solid("#66FFFFFF", 999)
    }
    sheet.addView(
        handle,
        LinearLayout.LayoutParams(dp(56), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(10)
        }
    )
    sheet.addView(tv("Playlist", 16f, "#FFFFFF", true))
    val sheetScroll = ScrollView(this)
    val sheetBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(8), 0, 0)
    }
    sheetScroll.addView(sheetBox)
    sheet.addView(sheetScroll, LinearLayout.LayoutParams(-1, dp(260)))
    root.addView(
        sheet,
        FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM
        }
    )

    fun renderPlaylist() {
        sheetBox.removeAllViews()
        if (playlist().isEmpty()) {
            sheetBox.addView(
                tv("No other videos found", 13f, "#CFCFCF")
            )
            return
        }
        playlist().forEachIndexed { i, e ->
            val now = i == playlistIndex()
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                if (now) background = solid("#26FFFFFF", 12)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                isClickable = true
                setOnClickListener { playEntry(e) }
            }
            val thumbBox = FrameLayout(this).apply {
                background = gradient("#C85035", "#F98D73", 9)
            }
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            roundClip(thumb, 9)
            thumbBox.addView(thumb, FrameLayout.LayoutParams(-1, -1))
            val playMark = appIconView(
                this, AppIcon.PLAY, 18, "#FFFFFF", insetDp = 1
            )
            thumbBox.addView(
                playMark,
                FrameLayout.LayoutParams(dp(18), dp(18)).apply {
                    gravity = Gravity.CENTER
                }
            )
            row.addView(
                thumbBox, LinearLayout.LayoutParams(dp(72), dp(46))
            )
            bindThumbIcon(
                thumb, e, null, AppIcon.PLAY,
                keepPlaceholder = true, color = "#FFFFFF"
            )
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(6), 0)
            }
            texts.addView(
                tv(e.item.name, 14f, "#FFFFFF", now).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils
                        .TruncateAt.END
                }
            )
            texts.addView(
                tv(
                    listOf(
                        durationText(e.durationMs),
                        sizeText(e.item.size)
                    ).filter { it.isNotEmpty() }
                        .joinToString(" • "),
                    12f, "#CFCFCF"
                )
            )
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            sheetBox.addView(row)
        }
    }

    return VideoPlaylistSheet(sheet) { renderPlaylist() }
}
