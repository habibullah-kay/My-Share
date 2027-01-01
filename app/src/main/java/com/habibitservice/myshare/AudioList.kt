package com.habibitservice.myshare

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView

// ---------- Audio list screen (split out preview9) ----------
// Cached songs paint instantly (MediaCache), refresh stages
// replace them quietly, rows are recycled and paginated.

internal fun MainActivity.showAudioList() {
    withMediaPermission { buildAudioList() }
}

internal fun MainActivity.buildAudioList() {
    clearRefs()
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = gradient("#FFC0AC", "#FFF3EE", 0)
    }
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(4))
    }
    root.addView(mediaTopIcons("audio"))
    val titleRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    titleRow.addView(
        tv("Audio", 28f, "#351A12", true),
        LinearLayout.LayoutParams(0, -2, 1f)
    )
    val refreshBtn = appIconView(
        this, AppIcon.REFRESH, 38, ICON_CORAL_DARK, insetDp = 6
    ).apply {
        isClickable = true
        contentDescription = "Refresh songs"
        setOnClickListener { audioReload?.invoke() }
    }
    titleRow.addView(
        refreshBtn, LinearLayout.LayoutParams(dp(38), dp(38))
    )
    header.addView(titleRow)
    val countLabel = tv("Loading songs…", 13f, "#6B3A2C", true)
    header.addView(countLabel)
    root.addView(header)

    // Search box (mockup-audio-list-v1.png).
    val search = android.widget.EditText(this).apply {
        hint = "Search songs"
        setAppIconStart(AppIcon.SEARCH, 18, "#B98A7C")
        textSize = 15f
        setTextColor(android.graphics.Color.parseColor("#351A12"))
        setHintTextColor(android.graphics.Color.parseColor("#B98A7C"))
        background = solid("#FFFFFF", 16)
        setPadding(dp(16), dp(13), dp(16), dp(13))
        isSingleLine = true
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
    }
    val searchWrap = LinearLayout(this).apply {
        setPadding(dp(20), dp(10), dp(20), dp(6))
        addView(search, LinearLayout.LayoutParams(-1, -2))
    }
    root.addView(searchWrap)

    val list = ListView(this).apply {
        divider = android.graphics.drawable.ColorDrawable(
            android.graphics.Color.TRANSPARENT
        )
        dividerHeight = dp(9)
        setPadding(dp(20), dp(6), dp(20), dp(12))
        clipToPadding = false
    }
    root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    root.addView(miniPlayerBar())

    var allTracks: List<Track> = emptyList()
    var tracks: List<Track> = emptyList()

    // Favorites / Recent / Playlists quick access.
    val chips = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(20), dp(4), dp(20), dp(6))
    }
    fun chip(label: String, action: () -> Unit) {
        chips.addView(
            tv(label, 13f, "#C85035", true).apply {
                background = solid("#FFFFFF", 999)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                isClickable = true
                setOnClickListener { animPress(this); action() }
            },
            LinearLayout.LayoutParams(-2, -2).apply {
                rightMargin = dp(8)
            }
        )
    }
    fun playStored(list: List<Track>, emptyMsg: String) {
        if (list.isEmpty()) {
            android.widget.Toast.makeText(
                this, emptyMsg, android.widget.Toast.LENGTH_SHORT
            ).show()
        } else {
            // Prefer full library tracks (art/duration).
            val full = list.map { stored ->
                allTracks.firstOrNull {
                    it.item.uri == stored.item.uri
                } ?: stored
            }
            playTracks(full, 0)
        }
    }
    chip("Favorites") {
        playStored(
            storedTracks(this, "favoriteTracks"),
            "No favorites yet — add from the player menu"
        )
    }
    chip("Recent") {
        playStored(
            storedTracks(this, "recentTracks"),
            "Nothing played yet"
        )
    }
    chip("Playlists") {
        val names = playlistNames(this)
        if (names.isEmpty()) {
            android.widget.Toast.makeText(
                this,
                "No playlists yet — add from the player menu",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        } else {
            android.app.AlertDialog.Builder(this)
                .setTitle("Playlists")
                .setItems(names.toTypedArray()) { _, i ->
                    playStored(
                        playlistTracks(this, names[i]),
                        "Playlist is empty"
                    )
                }
                .create().also { animShowDialog(it) }
        }
    }
    root.addView(chips, 3)
    // Pagination (preview9): render the first page only;
    // scrolling near the end reveals the next page, so a
    // library of thousands never builds thousands of rows.
    var visibleLimit = 80
    val activity = this
    val adapter = object : BaseAdapter() {
        override fun getCount(): Int =
            minOf(visibleLimit, tracks.size)
        override fun getItem(position: Int): Any = tracks[position]
        override fun getItemId(position: Int): Long =
            position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup
        ): View {
            val track = tracks[position]
            val now = AudioEngine.current?.item?.uri ==
                track.item.uri && AudioEngine.player != null
            // Recycled row (preview9): rows used to be built
            // from scratch on every bind, which made scrolling
            // a long list stutter. Views are kept in the tag.
            @Suppress("UNCHECKED_CAST")
            val holder = convertView?.tag as? Array<View>
            val card: LinearLayout
            val art: ImageView
            val glyph: AppIconView
            val titleView: android.widget.TextView
            val subView: android.widget.TextView
            val durView: android.widget.TextView
            if (holder != null && convertView is LinearLayout) {
                card = convertView
                art = holder[0] as ImageView
                glyph = holder[1] as AppIconView
                titleView = holder[2] as android.widget.TextView
                subView = holder[3] as android.widget.TextView
                durView = holder[4] as android.widget.TextView
            } else {
                card = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(13), dp(10))
                    layoutParams = android.widget.AbsListView
                        .LayoutParams(-1, -2)
                    isClickable = true
                }
                val artBox = android.widget.FrameLayout(activity).apply {
                    background = solid("#2B211E", 999)
                }
                art = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                roundClip(art, 999)
                artBox.addView(
                    art,
                    android.widget.FrameLayout.LayoutParams(-1, -1)
                )
                glyph = appIconView(
                    activity, AppIcon.MUSIC, 22, "#FFC0AC"
                )
                artBox.addView(
                    glyph,
                    android.widget.FrameLayout.LayoutParams(
                        dp(22), dp(22)
                    ).apply { gravity = Gravity.CENTER }
                )
                card.addView(
                    artBox, LinearLayout.LayoutParams(dp(48), dp(48))
                )
                val texts = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(13), 0, dp(8), 0)
                }
                titleView = tv("", 15f, "#351A12", true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils
                        .TruncateAt.END
                }
                subView = tv("", 12f, "#7A625B", true)
                texts.addView(titleView)
                texts.addView(subView)
                card.addView(
                    texts, LinearLayout.LayoutParams(0, -2, 1f)
                )
                durView = tv("", 13f, "#7A625B", true)
                card.addView(durView)
                card.tag = arrayOf<View>(
                    art, glyph, titleView, subView, durView
                )
            }
            card.background = if (now) {
                solid("#FFF1E8", 16, "#C85035", 2)
            } else {
                solid("#FFFFFF", 16)
            }
            card.setOnClickListener {
                // Tapping a song plays it straight away and
                // opens the player (preview29). The loaded
                // song used to only open the player, so if it
                // was paused it stayed paused until the centre
                // play button was pressed. Only a song already
                // playing (or preparing to play) just opens.
                val isCurrent =
                    AudioEngine.current?.item?.uri ==
                        track.item.uri &&
                        AudioEngine.player != null
                when {
                    isCurrent && AudioEngine.displayPlaying ->
                        showAudioPlayer()
                    isCurrent -> {
                        audioTogglePlay(activity)
                        showAudioPlayer()
                    }
                    else -> playTracks(tracks, position)
                }
            }
            art.tag = track.item.uri.toString()
            art.setImageDrawable(null)
            glyph.visibility = View.VISIBLE
            glyph.setIcon(
                if (now && AudioEngine.isPlaying) {
                    AppIcon.PLAY
                } else {
                    AppIcon.MUSIC
                },
                "#FFC0AC"
            )
            loadAlbumArt(track) { bmp ->
                if (bmp != null &&
                    art.tag == track.item.uri.toString()
                ) {
                    art.setImageBitmap(bmp)
                    if (!now) glyph.visibility = View.GONE
                }
            }
            titleView.text = track.title
            subView.text =
                track.artist + " • " + sizeText(track.item.size)
            durView.text = if (track.durationMs > 0) {
                durationText(track.durationMs)
            } else {
                ""
            }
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
                if (visibleLimit < tracks.size &&
                    firstVisibleItem + visibleItemCount >=
                    totalItemCount - 10
                ) {
                    visibleLimit += 80
                    adapter.notifyDataSetChanged()
                }
            }
        }
    )

    fun applyFilter() {
        visibleLimit = 80
        val q = search.text.toString().trim().lowercase()
        tracks = if (q.isEmpty()) {
            allTracks
        } else {
            allTracks.filter {
                it.title.lowercase().contains(q) ||
                    it.artist.lowercase().contains(q) ||
                    it.item.name.lowercase().contains(q)
            }
        }
        countLabel.text = when {
            allTracks.isEmpty() -> "No songs found on this phone"
            q.isEmpty() -> "${allTracks.size} songs"
            else -> "${tracks.size} of ${allTracks.size} songs"
        }
        adapter.notifyDataSetChanged()
    }
    search.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int
        ) {
        }

        override fun onTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int
        ) {
            applyFilter()
        }

        override fun afterTextChanged(s: android.text.Editable?) {}
    })

    setScreen("audioList", withBottomBar(root, "files"))
    applyStatus()

    // Cached first (preview9): songs from the cache show
    // instantly, then fast/deep refresh stages replace them
    // quietly. The refresh button forces the deep scan;
    // returning to the screen only does the cheap pass.
    var loading = false
    fun reload(forceDeep: Boolean) {
        if (loading && !forceDeep) return
        loading = true
        if (allTracks.isEmpty()) {
            countLabel.text = "Loading songs…"
        }
        refreshCategory(2, forceDeep) { entries, isFinal ->
            runOnUiThread {
                if (screen != "audioList") {
                    if (isFinal) loading = false
                    return@runOnUiThread
                }
                if (isFinal) loading = false
                allTracks = entries.map { entryToTrack(it) }
                applyFilter()
            }
        }
    }
    audioReload = { reload(forceDeep = true) }
    reload(forceDeep = false)
}

