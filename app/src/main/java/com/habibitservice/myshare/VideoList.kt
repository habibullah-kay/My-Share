package com.habibitservice.myshare

import android.graphics.Color
import android.media.MediaPlayer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView

// ---------- Video list + player (v1.1.0, phone) ----------
//
// Confirmed mockup mockup-video-player-v1.png: video surface
// with top bar, centre play/pause, seek bar + times, Send /
// Full screen / Mute actions and a "More videos" list.
// Fullscreen is landscape immersive; rotating the phone does
// the same. Unsupported files get a plain message.

internal object VideoState {
    var fullscreen = false
    var from = "list" // list | files | history
    var applyLayout: (() -> Unit)? = null
    var player: MediaPlayer? = null
    var muted = false
    var rootView: android.view.View? = null
    // Background play (MX style): current item + hooks the
    // activity uses to hand playback to the service.
    var item: Item? = null
    var resumePositionMs = 0
    var positionMs: (() -> Int)? = null
    var isPlayingNow: (() -> Boolean)? = null
    var pauseNow: (() -> Unit)? = null
}

internal fun MainActivity.showVideoList() {
    withMediaPermission { buildVideoList() }
}

internal fun MainActivity.buildVideoList() {
    clearRefs()
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = gradient("#FFC0AC", "#FFF3EE", 0)
    }
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(22), dp(20), dp(8))
    }
    root.addView(mediaTopIcons("video"))
    header.addView(tv("Videos", 28f, "#351A12", true))
    val countLabel = tv("Loading videos…", 13f, "#6B3A2C", true)
    header.addView(countLabel)
    root.addView(header)

    val list = ListView(this).apply {
        divider = android.graphics.drawable.ColorDrawable(
            android.graphics.Color.TRANSPARENT
        )
        dividerHeight = dp(9)
        setPadding(dp(20), dp(6), dp(20), dp(12))
        clipToPadding = false
    }
    root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

    var entries: List<Entry> = emptyList()
    // Pagination (preview9): first page only, more on scroll.
    var visibleLimit = 60
    val activity = this
    val adapter = object : BaseAdapter() {
        override fun getCount(): Int =
            minOf(visibleLimit, entries.size)
        override fun getItem(position: Int): Any = entries[position]
        override fun getItemId(position: Int): Long =
            position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup
        ): View {
            val e = entries[position]
            // Recycled row (preview9).
            @Suppress("UNCHECKED_CAST")
            val holder = convertView?.tag as? Array<View>
            val card: LinearLayout
            val thumb: ImageView
            val play: AppIconView
            val nameView: android.widget.TextView
            val subView: android.widget.TextView
            if (holder != null && convertView is LinearLayout) {
                card = convertView
                thumb = holder[0] as ImageView
                play = holder[1] as AppIconView
                nameView = holder[2] as android.widget.TextView
                subView = holder[3] as android.widget.TextView
            } else {
                card = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = solid("#FFFFFF", 16)
                    setPadding(dp(11), dp(10), dp(13), dp(10))
                    layoutParams = android.widget.AbsListView
                        .LayoutParams(-1, -2)
                    isClickable = true
                }
                val thumbBox = FrameLayout(activity).apply {
                    background = gradient("#C85035", "#F98D73", 10)
                }
                thumb = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                roundClip(thumb, 10)
                thumbBox.addView(
                    thumb, FrameLayout.LayoutParams(-1, -1)
                )
                play = appIconView(
                    activity, AppIcon.PLAY, 20, "#FFFFFF"
                )
                thumbBox.addView(
                    play,
                    FrameLayout.LayoutParams(dp(20), dp(20)).apply {
                        gravity = Gravity.CENTER
                    }
                )
                card.addView(
                    thumbBox,
                    LinearLayout.LayoutParams(dp(78), dp(50))
                )
                val texts = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(13), 0, dp(8), 0)
                }
                nameView = tv("", 15f, "#351A12", true).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils
                        .TruncateAt.END
                }
                subView = tv("", 12f, "#7A625B", true)
                texts.addView(nameView)
                texts.addView(subView)
                card.addView(
                    texts, LinearLayout.LayoutParams(0, -2, 1f)
                )
                card.tag = arrayOf<View>(
                    thumb, play, nameView, subView
                )
            }
            card.setOnClickListener {
                VideoState.from = "list"
                showVideoPlayer(e.item)
            }
            bindThumbIcon(
                thumb, e, play, AppIcon.PLAY,
                keepPlaceholder = true, color = "#FFFFFF"
            )
            nameView.text = e.item.name
            subView.text = listOf(
                durationText(e.durationMs),
                sizeText(e.item.size),
                dateText(e.item.modified)
            ).filter { it.isNotEmpty() }.joinToString(" • ")
            return card
        }
    }
    list.adapter = adapter
    list.setOnScrollListener(
        object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(
                view: android.widget.AbsListView?,
                scrollState: Int
            ) {
            }

            override fun onScroll(
                view: android.widget.AbsListView?,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int
            ) {
                if (visibleLimit < entries.size &&
                    firstVisibleItem + visibleItemCount >=
                    totalItemCount - 10
                ) {
                    visibleLimit += 60
                    adapter.notifyDataSetChanged()
                }
            }
        }
    )
    setScreen("videoList", withBottomBar(root, "files"))
    applyStatus()

    // Cached videos paint instantly; quick/full refresh
    // stages replace them quietly (preview9).
    refreshCategory(1) { loaded, isFinal ->
        runOnUiThread {
            if (screen != "videoList") return@runOnUiThread
            if (loaded.isEmpty() && !isFinal &&
                entries.isNotEmpty()
            ) {
                return@runOnUiThread
            }
            entries = loaded
            countLabel.text = when {
                loaded.isNotEmpty() -> "${loaded.size} videos"
                isFinal -> "No videos found on this phone"
                else -> "Loading videos…"
            }
            adapter.notifyDataSetChanged()
        }
    }
}
