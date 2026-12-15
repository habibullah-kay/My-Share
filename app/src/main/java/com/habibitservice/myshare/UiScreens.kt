package com.habibitservice.myshare

import android.app.AlertDialog
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// UI render throttle: progress callbacks may arrive far more often
// than the screen needs; rendering is capped so it never throttles
// the transfer itself.
private var lastUiRenderMs = 0L

// ---------- General helpers ----------

internal fun MainActivity.clearRefs() {
    homeTitle = null
    homeSub = null
    radarSub = null
    qrImage = null
    radarView = null

    tTitle = null
    tStatus = null
    tCurrentPercent = null
    tOverallPercent = null
    tGaugeCurrent = null
    tGaugeOverall = null
    tCurrentSpeed = null
    tCurrentEta = null
    tCurrentSize = null
    tOverallSpeed = null
    tOverallEta = null
    tOverallSize = null
    tQueueList = null
    renderedQueueVersion = -1
    queueRowViews.clear()
    tNote = null
    tPause = null

    selectReload = null
    selectRefresh = null
    selectBack = null
    deviceRefresh = null
}

internal fun MainActivity.inflateScreen(layout: Int): View =
    layoutInflater.inflate(layout, host, false)

internal fun MainActivity.setScreen(name: String, view: View) {
    screen = name

    overlay.removeAllViews()
    host.removeAllViews()
    host.addView(view, FrameLayout.LayoutParams(-1, -1))

    val root = host.parent as? View
    if (name == "radar") {
        root?.setBackgroundResource(R.drawable.bg_radar_screen)
    } else {
        root?.setBackgroundColor(getColor(R.color.background))
    }
}

internal fun MainActivity.show(message: String) {
    lastMessage = message
    if (TransferSession.active) TransferSession.message = message

    if (Looper.myLooper() == Looper.getMainLooper()) {
        applyStatus()
    } else {
        runOnUiThread { applyStatus() }
    }
}

internal fun MainActivity.applyStatus() {
    refreshHome()

    // One status line only: on the radar screen the title is
    // the status ("Waiting for the sender…" appears once, with
    // no duplicated instruction line under it); status changes
    // such as phone found / connecting replace that same line.
    radarSub?.text = when {
        screen == "radar" && lastMessage.startsWith("Waiting for the sender") ->
            "Waiting for the sender…"
        screen == "radar" && lastMessage.isNotEmpty() ->
            lastMessage.substringBefore("\n")
        screen == "radar" -> "Waiting for the sender…"
        lastMessage.isNotEmpty() -> lastMessage
        role == 2 -> "Waiting for the sender…"
        else -> "Check My Share is open on the other phone too"
    }

    if (lastMessage.isNotEmpty()) {
        tNote?.text = lastMessage
    }
}

internal fun MainActivity.refreshHome() {
    // Home shows no connection/mode status text (removed at the
    // user's request); status lives on the radar/transfer screens.
}

internal fun fileGlyph(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()

    return when (ext) {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" -> "🖼"
        "mp4", "mkv", "avi", "mov", "3gp", "webm" -> "🎬"
        "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus" -> "🎵"
        "apk" -> "🤖"
        "zip", "rar", "7z" -> "🗜"
        "xls", "xlsx", "csv" -> "📊"
        "ppt", "pptx" -> "📽"
        else -> "📄"
    }
}

// ---------- Home ----------

internal fun MainActivity.showHome() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_home)

    // Keep Send/Receive around the upper-middle on tall phones,
    // midway between the original and over-lowered positions.
    // Short screens get almost no extra space and simply scroll.
    val metrics = resources.displayMetrics
    val screenHeightDp = metrics.heightPixels / metrics.density
    // +53dp replaces the removed "Ready to share" text block so
    // Send/Receive keep their midway height.
    val spacerDp = ((screenHeightDp - 620f) * 0.07f)
        .coerceIn(2f, 26f) + 53f
    val spacer = v.findViewById<View>(R.id.homeHeroSpacer)
    val spacerParams = spacer.layoutParams
    spacerParams.height = dp(spacerDp.toInt())
    spacer.layoutParams = spacerParams

    v.findViewById<View>(R.id.btnSend).setOnClickListener {
        openSelect()
    }

    v.findViewById<View>(R.id.btnReceive).setOnClickListener {
        role = 2
        beginAutoTransport()
        withPermissions { receive() }
    }

    v.findViewById<View>(R.id.btnScan).setOnClickListener {
        scanQr()
    }

    v.findViewById<View>(R.id.btnSettings).setOnClickListener {
        showSettings()
    }

    v.findViewById<View>(R.id.btnSeeAllHistory).setOnClickListener {
        showHistory()
    }

    // Recent transfers under Send/Receive (newest first, capped);
    // tapping a row opens the full history screen.
    val historyList =
        v.findViewById<LinearLayout>(R.id.layoutHomeHistory)
    val historyEmpty =
        v.findViewById<View>(R.id.layoutHomeHistoryEmpty)
    val records = readHistory().take(20)

    historyList.removeAllViews()
    for (record in records) {
        val row = layoutInflater.inflate(
            R.layout.item_history, historyList, false
        )
        bindHistoryRow(row, record)
        row.setOnClickListener { showHistory() }
        historyList.addView(row)
    }

    historyList.visibility =
        if (records.isEmpty()) View.GONE else View.VISIBLE
    historyEmpty.visibility =
        if (records.isEmpty()) View.VISIBLE else View.GONE

    bindAdBanner(v)

    setScreen("home", v)
    applyStatus()
}

// "Today, 9:05 AM" / "Yesterday, 6:20 PM" / "12/12/2026, 6:20 PM"
internal fun historyTimeText(time: Long): String {
    val dayMs = 24L * 60 * 60 * 1000
    val startOfToday = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
    val clock = SimpleDateFormat("h:mm a", Locale.getDefault())
        .format(Date(time))

    return when {
        time >= startOfToday -> "Today, $clock"
        time >= startOfToday - dayMs -> "Yesterday, $clock"
        else -> SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
            .format(Date(time)) + ", " + clock
    }
}

// Shared history row binding for the home list and the full
// history screen, matching the confirmed mockup row.
internal fun MainActivity.bindHistoryRow(
    row: View,
    record: TransferRecord
) {
    row.findViewById<TextView>(R.id.txtHistoryIcon).text =
        queueTypeLabel(record.name)

    row.findViewById<TextView>(R.id.txtHistoryName).text = record.name

    row.findViewById<TextView>(R.id.txtHistoryDetails).text =
        sizeText(record.size) + " • " + historyTimeText(record.time)

    val direction =
        row.findViewById<TextView>(R.id.txtHistoryDirection)
    if (record.sent) {
        direction.text = "↑ Sent"
        direction.setBackgroundResource(R.drawable.bg_pill_sent)
        direction.setTextColor(
            android.graphics.Color.parseColor("#B23E24")
        )
    } else {
        direction.text = "↓ Received"
        direction.setBackgroundResource(R.drawable.bg_pill_received)
        direction.setTextColor(
            android.graphics.Color.WHITE
        )
    }
}

// ---------- Settings, History, About ----------

internal fun MainActivity.showSettings() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_settings)

    v.findViewById<TextView>(R.id.txtSaveLocation).text =
        saveLocationSubtitle()

    val saveFolderRow = v.findViewById<View>(R.id.settingSaveFolder)
    saveFolderRow.setOnClickListener {
        chooseSaveLocation()
    }
    saveFolderRow.setOnLongClickListener {
        resetSaveLocation()
    }

    val versionName = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }
    v.findViewById<TextView>(R.id.txtUpdateVersion).text =
        "Version $versionName"
    v.findViewById<View>(R.id.settingCheckUpdate).setOnClickListener {
        checkForUpdates(manual = true)
    }

    v.findViewById<View>(R.id.settingHistory).setOnClickListener {
        showHistory()
    }

    v.findViewById<View>(R.id.settingClearPartials).setOnClickListener {
        clearPartials()
        Toast.makeText(this, lastMessage, Toast.LENGTH_SHORT).show()
    }

    v.findViewById<View>(R.id.settingAbout).setOnClickListener {
        showAbout()
    }

    v.findViewById<View>(R.id.settingCrashLog).setOnClickListener {
        showCrashLog()
    }

    setScreen("settings", v)
}

internal fun MainActivity.showHistory() {
    historyFromHome = screen == "home"
    clearRefs()

    val v = inflateScreen(R.layout.activity_history)
    val list = v.findViewById<ListView>(R.id.listHistory)
    val empty = v.findViewById<View>(R.id.layoutHistoryEmpty)

    val activity = this
    var records = readHistory()

    val adapter = object : BaseAdapter() {

        override fun getCount(): Int = records.size

        override fun getItem(position: Int): Any = records[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup?
        ): View {
            val row = convertView
                ?: activity.layoutInflater.inflate(R.layout.item_history, parent, false)

            activity.bindHistoryRow(row, records[position])

            return row
        }
    }

    list.adapter = adapter

    fun refresh() {
        records = readHistory()
        adapter.notifyDataSetChanged()

        val has = records.isNotEmpty()
        list.visibility = if (has) View.VISIBLE else View.GONE
        empty.visibility = if (has) View.GONE else View.VISIBLE
    }


    v.findViewById<View>(R.id.btnClearHistory).setOnClickListener {
        clearHistory()
        refresh()
    }

    setScreen("history", v)
    refresh()
}

internal fun MainActivity.showAbout() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_about)

    val version = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    v.findViewById<TextView>(R.id.txtAppVersion).text = version


    setScreen("about", v)
}

// ---------- Receive (Radar and QR) ----------

internal fun MainActivity.showRadar() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_radar)

    // Radar from the confirmed mockup, slightly smaller than
    // before and capped by both screen dimensions so the
    // bigger QR card remains reachable by scrolling.
    val container = v.findViewById<FrameLayout>(R.id.radarContainer)
    val metrics = resources.displayMetrics
    val size = minOf(
        dp(208),
        (metrics.widthPixels * 0.60f).toInt(),
        (metrics.heightPixels * 0.27f).toInt()
    ).coerceAtLeast(dp(168))
    val params = container.layoutParams
    params.width = size
    params.height = size
    container.layoutParams = params

    v.findViewById<TextView>(R.id.radarMode).text =
        if (useDirect) "Wi-Fi Direct" else "Nearby"

    val radar = v.findViewById<RadarView>(R.id.radarAnimation)
    radar.darkTheme = true
    radar.sweeping = true
    radarView = radar

    // Single status line: the title carries the status.
    radarSub = v.findViewById(R.id.radarTitle)

    val nameLine = v.findViewById<TextView>(R.id.radarDeviceName)
    nameLine.text = "Your phone name: ${deviceName()}"
    nameLine.visibility = View.VISIBLE

    v.findViewById<View>(R.id.qrCard).visibility = View.VISIBLE
    qrImage = v.findViewById(R.id.imgQr)


    v.findViewById<View>(R.id.btnRadarCancel).setOnClickListener {
        cancelAll()
    }

    setScreen("radar", v)
    refreshRadarPeers()
    applyStatus()
    refreshQr()
}

/**
 * Pushes the currently found phones onto the radar as blips:
 * the Wi-Fi Direct device list on the send search screen,
 * otherwise the names reported by discovery/connection events
 * (Nearby endpoint, or Direct peers seen while receiving).
 */
internal fun MainActivity.refreshRadarPeers() {
    val radar = radarView ?: return
    radar.peers = when {
        screen == "devices" && deviceItems.isNotEmpty() ->
            deviceItems.map {
                RadarPeer(
                    (it.deviceName ?: "").ifBlank { it.deviceAddress ?: "" }
                )
            }
        else -> foundPeerNames.map { RadarPeer(it) }
    }
}

// ---------- Send (nearby device list) ----------

internal fun MainActivity.showDevices() {
    clearRefs()

    deviceItems = emptyList()

    val v = inflateScreen(R.layout.activity_devices)
    val list = v.findViewById<ListView>(R.id.listDevices)
    val empty = v.findViewById<View>(R.id.layoutNoDevices)
    val radar = v.findViewById<RadarView>(R.id.deviceRadar)
    radar.darkTheme = false
    radarView = radar
    // Tapping a blip does exactly what tapping the device in
    // the list does.
    radar.onPeerTap = { index ->
        deviceItems.getOrNull(index)?.let { connectTo(it) }
    }

    radarSub = v.findViewById(R.id.txtDeviceSearchStatus)

    val activity = this

    val adapter = object : BaseAdapter() {

        override fun getCount(): Int = activity.deviceItems.size

        override fun getItem(position: Int): Any = activity.deviceItems[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup?
        ): View {
            val row = convertView
                ?: activity.layoutInflater.inflate(R.layout.item_device, parent, false)

            val device = activity.deviceItems[position]

            val name = (device.deviceName ?: "")
                .ifBlank { device.deviceAddress ?: "" }

            row.findViewById<TextView>(R.id.txtDeviceName).text = name
            row.findViewById<TextView>(R.id.txtDeviceStatus).text =
                "Found nearby"

            row.findViewById<View>(R.id.btnConnectDevice).setOnClickListener {
                activity.connectTo(device)
            }

            return row
        }
    }

    list.adapter = adapter

    deviceRefresh = {
        adapter.notifyDataSetChanged()

        val has = deviceItems.isNotEmpty()

        list.visibility = if (has) View.VISIBLE else View.GONE
        empty.visibility =
            if (!has && !searching) View.VISIBLE else View.GONE
        radar.sweeping = searching
        refreshRadarPeers()
    }


    v.findViewById<View>(R.id.btnStopDeviceSearch).setOnClickListener {
        cancelAll()
    }

    v.findViewById<View>(R.id.btnRefreshDevices).setOnClickListener {
        pairConnecting = false
        withPermissions { discover() }
    }

    v.findViewById<View>(R.id.btnDevicesScanQr).setOnClickListener {
        scanQr()
    }

    setScreen("devices", v)
    applyStatus()
    deviceRefresh?.invoke()
}

internal fun MainActivity.cancelAll() {
    fullReset()
    clearPairing()
    role = 0
    lastMessage = ""
    showHome()
}

internal fun MainActivity.confirmCancel() {
    AlertDialog.Builder(this)
        .setTitle("Disconnect?")
        .setMessage(
            "The current transfer will stop. You can also minimise the app instead: the transfer keeps running in the background. In Wi-Fi Direct mode, sending again will continue from where it stopped."
        )
        .setPositiveButton("Close") { _, _ ->
            cancelAll()
            show("Disconnected")
        }
        .setNegativeButton("No", null)
        .show()
}

// ---------- Transfer screen ----------

internal fun MainActivity.beginTransfer(sending: Boolean) {
    clearRefs()

    val v = inflateScreen(R.layout.activity_transfer)

    tTitle = v.findViewById(R.id.txtTransferTitle)
    tNote = v.findViewById(R.id.txtTransferSubtitle)
    tStatus = v.findViewById(R.id.txtTransferStatus)
    tCurrentPercent = v.findViewById(R.id.txtCurrentFilePercent)
    tOverallPercent = v.findViewById(R.id.txtOverallPercent)
    tGaugeCurrent = v.findViewById(R.id.gaugeCurrentFile)
    tGaugeOverall = v.findViewById(R.id.gaugeAllFiles)
    tCurrentSpeed = v.findViewById(R.id.txtCurrentSpeed)
    tCurrentEta = v.findViewById(R.id.txtCurrentEta)
    tCurrentSize = v.findViewById(R.id.txtCurrentSize)
    tOverallSpeed = v.findViewById(R.id.txtOverallSpeed)
    tOverallEta = v.findViewById(R.id.txtOverallEta)
    tOverallSize = v.findViewById(R.id.txtOverallSize)
    tQueueList = v.findViewById(R.id.queueList)
    renderedQueueVersion = -1
    queueRowViews.clear()

    tTitle?.text = if (sending) "Sending files" else "Waiting for files"
    tStatus?.text = if (sending) "Sending" else "Waiting"

    // Foreground service + session: transfer survives minimising,
    // screen off and activity recreation from here on.
    startTransferSession(sending)
    maybeBatteryWarning()

    tPause = v.findViewById(R.id.btnPauseTransfer)
    tPause?.setOnClickListener {
        if (TransferSession.paused) {
            TransferSession.requestResume()
        } else {
            TransferSession.requestPause()
        }
        refreshPauseButton()
        refreshTransferUi(sending, force = true)
    }
    refreshPauseButton()

    v.findViewById<View>(R.id.btnCancelTransfer).setOnClickListener {
        if (TransferSession.active) {
            AlertDialog.Builder(this)
                .setTitle("Cancel transfer?")
                .setMessage(
                    "The current transfer will stop. In Wi-Fi Direct mode " +
                        "the partial file is kept, so sending again continues " +
                        "where it stopped."
                )
                .setPositiveButton("Cancel transfer") { _, _ ->
                    TransferSession.requestCancel()
                }
                .setNegativeButton("Keep going", null)
                .show()
        } else {
            confirmCancel()
        }
    }

    setScreen("transfer", v)
    applyStatus()
    refreshTransferUi(sending, force = true)
}

/**
 * Reports logical progress of the running file. The queue totals were
 * declared separately (sender queue / receiver manifest), so this
 * only advances the current-file level; TransferSession derives the
 * overall level from completed files plus this file.
 */
internal fun MainActivity.updateTransfer(
    sending: Boolean,
    name: String,
    currentDone: Long,
    currentTotal: Long,
    speed: Double,
    currentKey: String,
    queueIndex: Int = -1
) {
    // Session first (notification + rebind read from here), then UI.
    TransferSession.updateCurrent(
        name, currentDone, currentTotal, speed, currentKey, queueIndex
    )
    refreshTransferUi(sending)
}

/** Marks the running file complete and renders immediately. */
internal fun MainActivity.completeTransferFile(
    sending: Boolean,
    skipped: Boolean = false
) {
    TransferSession.markCurrentComplete(skipped)
    refreshTransferUi(sending, force = true)
}

private fun gaugeEtaText(
    remainingBytes: Long,
    speedMbps: Double,
    finished: Boolean,
    held: Boolean
): String {
    if (finished || remainingBytes <= 0L) return "0s left"
    if (held || speedMbps <= 0.05) return "—"
    val seconds = kotlin.math.ceil(
        remainingBytes / 1048576.0 / speedMbps
    ).toLong().coerceAtLeast(1L)
    return when {
        seconds < 60L -> "${seconds}s left"
        seconds < 3600L ->
            "${seconds / 60L}m ${seconds % 60L}s left"
        else -> "${seconds / 3600L}h ${(seconds % 3600L) / 60L}m left"
    }
}

private fun gaugeSizeText(bytes: Long): String = when {
    bytes >= 1073741824L ->
        String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
    bytes >= 104857600L ->
        String.format(Locale.US, "%.0f MB", bytes / 1048576.0)
    bytes >= 1048576L ->
        String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes > 0L -> "${bytes / 1024L} KB"
    else -> "0 MB"
}

private fun gaugeSizeLine(done: Long, total: Long): String {
    val safeDone = if (total > 0L) done.coerceIn(0L, total) else 0L
    val totalText = if (total > 0L) gaugeSizeText(total) else "—"
    return "${gaugeSizeText(safeDone)} / $totalText"
}

internal fun MainActivity.refreshTransferUi(
    sending: Boolean,
    force: Boolean = false
) {
    val nowMs = android.os.SystemClock.elapsedRealtime()
    val finishedNow = TransferSession.queueComplete ||
        TransferSession.state == TransferSession.State.DONE
    if (!force && !finishedNow && nowMs - lastUiRenderMs < 150) return
    lastUiRenderMs = nowMs

    runOnUiThread {
        val session = TransferSession
        val overallPercent = session.percent()
        val currentPercent = session.currentPercent()
        val finished = session.queueComplete ||
            session.state == TransferSession.State.DONE

        // Two half-circle gauges: current file (left) and
        // all files overall (right), per the confirmed mockup.
        tGaugeCurrent?.percent = currentPercent
        tCurrentPercent?.text = "$currentPercent%"
        tGaugeOverall?.percent = overallPercent
        tOverallPercent?.text = "$overallPercent%"

        // Speed, time remaining and sizes live in the gauge itself,
        // under the percent. Both cards use the same EMA-smoothed wire
        // speed; the remaining byte counts are the same logical
        // counts behind the percents, so delta-matched bytes and
        // dedup-skipped files stay consistent with the gauges.
        val stopped = session.state == TransferSession.State.FAILED ||
            session.state == TransferSession.State.CANCELLED
        val speedText = when {
            finished -> "Done"
            session.paused -> "Paused"
            stopped -> "Stopped"
            else -> String.format(
                Locale.US, "%.1f MB/s", session.speedMbps
            )
        }
        tCurrentSpeed?.text = speedText
        tOverallSpeed?.text = speedText
        tCurrentEta?.text = gaugeEtaText(
            session.currentBytesTotal - session.currentBytesDone,
            session.speedMbps,
            finished,
            session.paused || stopped
        )
        tOverallEta?.text = gaugeEtaText(
            session.overallBytesTotal - session.overallBytesDone,
            session.speedMbps,
            finished,
            session.paused || stopped
        )
        tCurrentSize?.text = gaugeSizeLine(
            session.currentBytesDone, session.currentBytesTotal
        )
        tOverallSize?.text = gaugeSizeLine(
            session.overallBytesDone, session.overallBytesTotal
        )

        // The subtitle now carries status messages only; speed and
        // ETA are in the gauges above, not duplicated here.
        if (lastMessage.isEmpty()) {
            tNote?.text = if (finished) {
                "All files are done"
            } else {
                "Keep the devices connected"
            }
        }

        tTitle?.text = when {
            finished -> "✅ Completed"
            sending -> "Sending files"
            session.state == TransferSession.State.WAITING &&
                session.totalFiles == 0 -> "Waiting for files"
            else -> "Receiving files"
        }

        tStatus?.text = when {
            finished -> "Done"
            session.paused -> "Paused"
            session.state == TransferSession.State.RECONNECTING ->
                "Reconnecting"
            session.state == TransferSession.State.WAITING -> "Waiting"
            sending -> "Sending"
            else -> "Receiving"
        }

        renderQueueList()
        refreshPauseButton()
    }
}

// ---------- Queue list ----------
//
// The full queue under the progress readouts. Pending files are
// faded, the running file carries its own progress bar and percent
// on its row, completed files show a check, and pending/running
// rows have a cross to remove that one file. The list is rebuilt
// only when queue membership/status changes (queueVersion); each
// progress tick updates just the running row.

// 0 = image, 1 = video, -1 = anything else (type tile).
private fun queueMediaKind(name: String): Int =
    when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif" -> 0
        "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v" -> 1
        else -> -1
    }

private fun queueTypeLabel(name: String): String {
    val ext = name.substringAfterLast('.', "")
        .uppercase(Locale.US)
        .filter { it.isLetterOrDigit() }
    return if (ext.isEmpty()) "FILE" else ext.take(4)
}

private fun MainActivity.renderQueueList() {
    val container = tQueueList ?: return
    val session = TransferSession

    if (renderedQueueVersion == session.queueVersion) {
        updateRunningQueueRow()
        return
    }
    renderedQueueVersion = session.queueVersion
    container.removeAllViews()
    queueRowViews.clear()

    if (session.queueItems.isEmpty()) {
        container.addView(TextView(this).apply {
            text = "Files will appear here"
            textSize = 14f
            setTextColor(getColor(R.color.text_secondary))
            alpha = 0.6f
            setPadding(dp(4), dp(8), dp(4), dp(8))
        })
        return
    }

    for (item in session.queueItems) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(
                if (item.status == TransferSession.QueueStatus.RUNNING) {
                    R.drawable.bg_card_selected
                } else {
                    R.drawable.bg_card
                }
            )
            elevation = dp(1).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            alpha = when (item.status) {
                TransferSession.QueueStatus.PENDING -> 0.45f
                TransferSession.QueueStatus.REMOVED -> 0.35f
                else -> 1f
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // Row tile: real image/video thumbnail where available
        // (sender side, matched from the picked items), otherwise
        // the coral type tile. Loading reuses the existing
        // thumbnail cache/pool and never blocks the UI tick.
        val tile = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        }
        val tileLabel = TextView(this).apply {
            text = queueTypeLabel(item.name)
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.primary_dark))
            setBackgroundResource(R.drawable.bg_icon_container)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val tileImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "File preview"
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        tile.addView(tileLabel)
        tile.addView(tileImage)
        roundClip(tileImage, 14)
        val mediaKind = queueMediaKind(item.name)
        if (session.sending && mediaKind >= 0) {
            val source = items.firstOrNull {
                it.name == item.name && it.size == item.size
            } ?: picked.values.firstOrNull {
                it.name == item.name && it.size == item.size
            }
            if (source != null) {
                bindThumb(
                    tileImage,
                    Entry(source, "", mediaKind),
                    tileLabel,
                    queueTypeLabel(item.name)
                )
            }
        }
        top.addView(tile)

        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
        }
        middle.addView(TextView(this).apply {
            text = item.name
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.text_primary))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        val statusText = when (item.status) {
            TransferSession.QueueStatus.PENDING -> "Pending"
            TransferSession.QueueStatus.RUNNING -> "Running"
            TransferSession.QueueStatus.DONE -> "Done"
            TransferSession.QueueStatus.SKIPPED -> "Skipped"
            TransferSession.QueueStatus.REMOVED -> "Removed"
        }
        middle.addView(TextView(this).apply {
            text = "${sizeText(item.size)} • $statusText"
            textSize = 13f
            setTextColor(getColor(R.color.text_secondary))
        })
        top.addView(middle)

        val percent = when {
            item.status == TransferSession.QueueStatus.DONE ||
                item.status == TransferSession.QueueStatus.SKIPPED -> 100
            item.size > 0 ->
                (item.doneBytes * 100 / item.size).toInt()
                    .coerceIn(0, 100)
            else -> 0
        }
        top.addView(TextView(this).apply {
            tag = "percent"
            text = when (item.status) {
                TransferSession.QueueStatus.DONE -> "✓ 100%"
                TransferSession.QueueStatus.SKIPPED -> "✓ Skipped"
                TransferSession.QueueStatus.REMOVED -> "Removed"
                else -> "$percent%"
            }
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.primary_dark))
        })

        if (item.status == TransferSession.QueueStatus.PENDING ||
            item.status == TransferSession.QueueStatus.RUNNING
        ) {
            val index = item.index
            top.addView(Button(this).apply {
                text = "×"
                textSize = 20f
                contentDescription = "Remove file"
                setTextColor(getColor(R.color.primary_dark))
                setBackgroundResource(R.drawable.bg_icon_container)
                minWidth = 0
                minimumWidth = 0
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    .apply { marginStart = dp(10) }
                setOnClickListener { removeQueueItem(index) }
            })
        }

        row.addView(top)
        row.addView(ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            tag = "progress"
            max = 100
            progress = percent
            progressDrawable = getDrawable(R.drawable.progress_bar)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(7)
            ).apply { topMargin = dp(10) }
        })

        container.addView(row)
        queueRowViews[item.index] = row
    }
}

private fun MainActivity.updateRunningQueueRow() {
    val session = TransferSession
    val row = queueRowViews[session.currentQueueIndex] ?: return
    val percent = session.currentPercent()
    (row.findViewWithTag<View>("progress") as? ProgressBar)?.progress =
        percent
    (row.findViewWithTag<View>("percent") as? TextView)?.text =
        "$percent%"
}

