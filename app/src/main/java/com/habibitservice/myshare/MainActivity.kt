package com.habibitservice.myshare

import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.*
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private data class Item(val uri: Uri, val name: String, val size: Long, val modified: Long)

private class Entry(val item: Item, val subtitle: String)

class MainActivity : Activity() {
    private val client by lazy { Nearby.getConnectionsClient(this) }
    private val serviceId = "com.habibitservice.myshare"
    private val port = 8988
    private val folderName = "My Share"
    private val resumeHint = "আবার সংযোগ করে সেন্ড চাপলে যেখানে থেমেছিল সেখান থেকে চলবে"
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val hasDirect by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
    }
    private var useDirect = true

    private lateinit var status: TextView
    private lateinit var fileInfo: TextView
    private lateinit var qualityInfo: TextView
    private lateinit var modeInfo: TextView
    private lateinit var progress: ProgressBar
    private lateinit var pickButton: Button
    private lateinit var systemPickButton: Button
    private lateinit var sendButton: Button
    private lateinit var peersBox: LinearLayout

    private var pending: (() -> Unit)? = null
    private var browserReload: (() -> Unit)? = null
    @Volatile private var items: List<Item> = emptyList()
    @Volatile private var sendingNow = false
    @Volatile private var receivingNow = false
    @Volatile private var failNote = ""

    // Nearby মোড
    private var endpoint: String? = null
    private var sendingId: Long? = null
    private var nearbyQueue = mutableListOf<Item>()
    private var nearbyTotal = 0
    private var nearbyDone = 0
    private var nearbyLastDetail = ""
    private val names = mutableMapOf<Long, String>()
    private val incoming = mutableMapOf<Long, Payload>()
    private val done = mutableSetOf<Long>()
    private val startTimes = mutableMapOf<Long, Long>()

    // Wi-Fi Direct মোড
    private var p2p: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false
    private var searching = false
    @Volatile private var linking = false
    @Volatile private var socket: Socket? = null
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var dataOut: DataOutputStream? = null
    @Volatile private var ackLatch: CountDownLatch? = null
    @Volatile private var offsetLatch: CountDownLatch? = null
    @Volatile private var ackOk = false
    @Volatile private var offsetValue = 0L
    private val sendLock = Any()

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!useDirect) return
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) show("Wi-Fi চালু করুন")
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> loadPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> checkConnection()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        useDirect = hasDirect && prefs.getBoolean("direct", true)

        Thread {
            File(cacheDir, "outbox").deleteRecursively()
            cleanOldPartials()
        }.start()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        val title = TextView(this).apply {
            text = "MyShare"
            textSize = 30f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#1565C0"))
        }
        modeInfo = label("", "#EDE7F6")
        status = label("ফাইল পাঠাতে বা গ্রহণ করতে বাটন চাপুন", "#E3F2FD")
        qualityInfo = label("সংযোগের মান: -", "#E8F5E9")
        fileInfo = label("কোনো ফাইল বাছাই করা হয়নি", "#FFF3E0")
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progress.max = 100
        progress.minimumHeight = dp(24)
        peersBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(title)
        add(root, button("⚙  সেটিংস", "#546E7A") { openSettings() })
        add(root, modeInfo)
        add(root, status)
        add(root, qualityInfo)
        add(root, progress)
        add(root, button("⬇  গ্রহণ করুন", "#2E7D32") { withPermissions { receive() } })
        add(root, button("🔍  ফোন খুঁজুন", "#1565C0") { withPermissions { discover() } })
        add(root, peersBox)
        pickButton = button("📁  ফাইল বাছাই করুন", "#EF6C00") { openBrowser() }
        add(root, pickButton)
        systemPickButton = button("🗂  অন্য জায়গা থেকে (ফাইল ম্যানেজার)", "#8D6E63") { pickFile() }
        add(root, systemPickButton)
        add(root, fileInfo)
        sendButton = button("📤  সেন্ড করুন", "#6A1B9A") { sendFile() }
        add(root, sendButton)
        updateModeLabel()
        updateButtons()

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
            addView(root)
        })

        if (hasDirect) {
            p2p = getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            channel = p2p?.initialize(this, mainLooper, null)
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(p2pReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(p2pReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        browserReload?.invoke()
    }

    // ---------- UI সাহায্যকারী ----------

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: String) = GradientDrawable().apply {
        setColor(Color.parseColor(color))
        cornerRadius = dp(16).toFloat()
    }

    private fun label(value: String, color: String) = TextView(this).apply {
        text = value
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#263238"))
        setPadding(dp(16), dp(18), dp(16), dp(18))
        background = rounded(color)
    }

    private fun add(parent: LinearLayout, view: View) {
        val params = LinearLayout.LayoutParams(-1, -2)
        params.topMargin = dp(14)
        parent.addView(view, params)
    }

    private fun button(value: String, color: String, action: () -> Unit) = Button(this).apply {
        text = value
        textSize = 17f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = rounded(color)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        setOnClickListener { action() }
    }

    private fun setEnabledLook(button: Button, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.4f
    }

    private fun isReady() = if (useDirect) dataOut != null else endpoint != null

    private fun updateButtons() {
        val busy = sendingId != null || sendingNow || receivingNow
        setEnabledLook(pickButton, !busy)
        setEnabledLook(systemPickButton, !busy)
        setEnabledLook(sendButton, !busy && items.isNotEmpty() && isReady())
    }

    private fun sizeText(bytes: Long): String = when {
        bytes < 0 -> "সাইজ অজানা"
        bytes >= 1048576 -> "%.1f MB".format(bytes / 1048576.0)
        else -> "${bytes / 1024} KB"
    }

    private fun updateFileInfo() {
        val list = items
        fileInfo.text = when {
            list.isEmpty() -> "কোনো ফাইল বাছাই করা হয়নি"
            list.size == 1 -> "প্রস্তুত: ${list[0].name} (${sizeText(list[0].size)})"
            else -> {
                val total = if (list.any { it.size < 0 }) -1L else list.sumOf { it.size }
                "প্রস্তুত: ${list.size} টি ফাইল (${sizeText(total)})"
            }
        }
    }

    private fun updateModeLabel() {
        val mode = if (useDirect) "মোড: Wi-Fi Direct (দ্রুত)" else "মোড: Nearby (সহজ)"
        modeInfo.text = "$mode\nসেভ হবে: Download/$folderName"
    }

    private fun show(message: String) { status.text = message }

    private fun openSettings() {
        val list = arrayOf("Nearby — সহজ ও স্থিতিশীল", "Wi-Fi Direct — সর্বোচ্চ গতি")
        AlertDialog.Builder(this)
            .setTitle("ট্রান্সফার মোড (দুই ফোনেই একই মোড দিন)")
            .setSingleChoiceItems(list, if (useDirect) 1 else 0) { dialog, which ->
                val direct = which == 1
                if (direct && !hasDirect) {
                    show("এই ফোনে Wi-Fi Direct নেই")
                } else if (direct != useDirect) {
                    useDirect = direct
                    prefs.edit().putBoolean("direct", direct).apply()
                    fullReset()
                    updateModeLabel()
                    show("মোড বদলানো হয়েছে। এবার সংযোগ করুন।")
                }
                dialog.dismiss()
            }
            .setNeutralButton("অসম্পূর্ণ ফাইল মুছুন") { _, _ -> clearPartials() }
            .setNegativeButton("বন্ধ করুন", null)
            .show()
    }

    // ---------- পারমিশন ----------

    private fun permissions(): Array<String> {
        val list = mutableListOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            list += listOf(BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= 33) list += NEARBY_WIFI_DEVICES
        if (Build.VERSION.SDK_INT <= 28) list += WRITE_EXTERNAL_STORAGE
        return list.toTypedArray()
    }

    private fun withPermissions(action: () -> Unit) {
        val granted = permissions().all {
            checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }
        if (granted) action() else {
            pending = action
            requestPermissions(permissions(), 1)
        }
    }

    private fun mediaPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_AUDIO)
        } else {
            arrayOf(READ_EXTERNAL_STORAGE)
        }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        if (requestCode == 3) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                showBrowser()
            } else {
                show("ফাইল দেখার অনুমতি Allow করুন")
            }
            return
        }
        if (grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        ) pending?.invoke() else show("সব পারমিশন Allow করুন")
        pending = null
    }

    private fun locationReady(): Boolean {
        if (Build.VERSION.SDK_INT > 32) return true
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        val on = if (Build.VERSION.SDK_INT >= 28) {
            lm.isLocationEnabled
        } else {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
        if (!on) show("Location (GPS) চালু করুন, তারপর আবার চেষ্টা করুন")
        return on
    }

    @SuppressLint("InlinedApi")
    private fun openAllFilesSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (x: Exception) {
                show("ফোনের সেটিংসে গিয়ে MyShare-কে 'সব ফাইলের অনুমতি' দিন")
            }
        }
    }

    // ---------- রিসেট ----------

    @SuppressLint("MissingPermission")
    private fun fullReset() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        endpoint = null
        sendingId = null
        nearbyQueue.clear()
        nearbyDone = 0
        searching = false
        peersBox.removeAllViews()
        val m = p2p
        val c = channel
        if (m != null && c != null) {
            try { m.stopPeerDiscovery(c, null) } catch (e: Exception) {}
            try { m.cancelConnect(c, null) } catch (e: Exception) {}
        }
        linkLost(false)
        progress.progress = 0
        qualityInfo.text = "সংযোগের মান: -"
        updateButtons()
    }

    private fun receive() {
        if (!locationReady()) return
        fullReset()
        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            status.postDelayed({ directWait() }, 800)
        } else nearbyReceive()
    }

    private fun discover() {
        if (!locationReady()) return
        fullReset()
        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            status.postDelayed({ directSearch() }, 800)
        } else nearbyDiscover()
    }

    // ---------- অ্যাপের ভেতরের ফাইল ব্রাউজার ----------

    private fun openBrowser() {
        val need = mediaPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (need.isEmpty()) showBrowser() else requestPermissions(need.toTypedArray(), 3)
    }

    private fun dateText(ms: Long): String =
        if (ms <= 0) "" else SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(ms))

    private fun subtitleOf(size: Long, modified: Long): String {
        val date = dateText(modified)
        return if (date.isEmpty()) sizeText(size) else "${sizeText(size)} • $date"
    }

    private fun loadCategory(which: Int): List<Entry> = when (which) {
        0 -> queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        1 -> queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        2 -> queryMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        3 -> queryDocs()
        else -> queryApps()
    }

    private fun queryMedia(collection: Uri): List<Entry> {
        val out = ArrayList<Entry>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        contentResolver.query(
            collection, projection, null, null,
            MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            while (c.moveToNext()) {
                val name = c.getString(nameIdx)
                val size = c.getLong(sizeIdx)
                val modified = c.getLong(dateIdx) * 1000
                if (name != null && size > 0) {
                    val uri = ContentUris.withAppendedId(collection, c.getLong(idIdx))
                    out += Entry(Item(uri, safeName(name), size, modified), subtitleOf(size, modified))
                }
            }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun queryDocs(): List<Entry> {
        val out = ArrayList<Entry>()
        val exts = listOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv",
            "rtf", "odt", "ods", "odp", "epub", "zip", "rar", "7z"
        )
        val nameColumn = MediaStore.MediaColumns.DISPLAY_NAME
        val where = "(" + exts.joinToString(" OR ") { "LOWER($nameColumn) LIKE ?" } +
            ") AND " + MediaStore.MediaColumns.SIZE + " > 0"
        val args = exts.map { "%." + it }.toTypedArray()
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA
        )
        contentResolver.query(
            collection, projection, where, args,
            MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val dataIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            while (c.moveToNext()) {
                val name = c.getString(nameIdx)
                val path = c.getString(dataIdx)
                var size = c.getLong(sizeIdx)
                var modified = c.getLong(dateIdx) * 1000
                var uri: Uri = ContentUris.withAppendedId(collection, c.getLong(idIdx))
                var ok = name != null
                if (ok && Build.VERSION.SDK_INT >= 30) {
                    val f = if (path != null) File(path) else null
                    if (f != null && f.isFile && f.canRead()) {
                        uri = Uri.fromFile(f)
                        size = f.length()
                        modified = f.lastModified()
                    } else {
                        ok = false
                    }
                }
                if (ok && name != null) {
                    out += Entry(Item(uri, safeName(name), size, modified), subtitleOf(size, modified))
                }
            }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun queryApps(): List<Entry> {
        val pm = packageManager
        val out = ArrayList<Entry>()
        for (info in pm.getInstalledApplications(0)) {
            val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val updated = (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (system && !updated) continue
            val file = File(info.sourceDir ?: "")
            if (!file.isFile || !file.canRead()) continue
            val appName = pm.getApplicationLabel(info).toString()
            val split = info.splitSourceDirs?.isNotEmpty() == true
            val size = file.length()
            val modified = file.lastModified()
            var subtitle = subtitleOf(size, modified)
            if (split) subtitle += " • ⚠ স্প্লিট অ্যাপ"
            out += Entry(Item(Uri.fromFile(file), safeName(appName) + ".apk", size, modified), subtitle)
        }
        return out.sortedBy { it.item.name.lowercase() }
    }

    private fun showBrowser() {
        val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        val picked = LinkedHashMap<String, Item>()
        var entries: List<Entry> = emptyList()
        var tab = 0
        var generation = 0

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            fitsSystemWindows = true
        }
        val header = TextView(this).apply {
            text = "ফাইল বাছাই করুন"
            textSize = 20f
            setTextColor(Color.parseColor("#1565C0"))
            setPadding(dp(16), dp(14), dp(16), dp(8))
        }
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabRow)
        }
        val captions = listOf("🖼 ছবি", "🎬 ভিডিও", "🎵 অডিও", "📄 ডকুমেন্ট", "📱 অ্যাপ")
        val tabButtons = captions.map { caption ->
            Button(this).apply {
                text = caption
                isAllCaps = false
                textSize = 15f
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(14), dp(6), dp(14), dp(6))
            }
        }
        for (b in tabButtons) {
            val lp = LinearLayout.LayoutParams(-2, dp(44))
            lp.rightMargin = dp(8)
            tabRow.addView(b, lp)
        }

        val list = ListView(this).apply { divider = null }
        val message = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#546E7A"))
            setPadding(dp(24), dp(24), dp(24), dp(12))
        }
        val permButton = button("🔓  সব ফাইলের অনুমতি দিন", "#2E7D32") { openAllFilesSettings() }
        val emptyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(message, LinearLayout.LayoutParams(-1, -2))
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.leftMargin = dp(24)
            lp.rightMargin = dp(24)
            addView(permButton, lp)
        }
        val frame = FrameLayout(this).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(emptyBox, FrameLayout.LayoutParams(-1, -1))
        }
        val summary = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#263238"))
            setBackgroundColor(Color.parseColor("#FFF3E0"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val adapter = object : BaseAdapter() {
            override fun getCount() = entries.size
            override fun getItem(position: Int): Any = entries[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                    textSize = 16f
                    setTextColor(Color.parseColor("#263238"))
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                val e = entries[position]
                val on = picked.containsKey(e.item.uri.toString())
                row.text = (if (on) "✅  " else "⬜  ") + e.item.name + "\n      " + e.subtitle
                row.setBackgroundColor(if (on) Color.parseColor("#E3F2FD") else Color.WHITE)
                return row
            }
        }
        list.adapter = adapter

        fun updateSummary() {
            val total = picked.values.sumOf { maxOf(it.size, 0L) }
            summary.text = "নির্বাচিত: ${picked.size} টি (${sizeText(total)})"
        }

        fun styleTabs() {
            tabButtons.forEachIndexed { i, b ->
                val on = i == tab
                b.background = rounded(if (on) "#1565C0" else "#ECEFF1")
                b.setTextColor(if (on) Color.WHITE else Color.parseColor("#263238"))
            }
        }

        fun load() {
            generation++
            val mine = generation
            entries = emptyList()
            adapter.notifyDataSetChanged()
            list.visibility = View.GONE
            emptyBox.visibility = View.VISIBLE
            permButton.visibility = View.GONE
            message.text = "লোড হচ্ছে..."
            if (tab == 3 && Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                message.text = "ডকুমেন্ট ও জিপ ফাইল দেখতে 'সব ফাইলের অনুমতি' লাগবে। নিচের বাটন চেপে অনুমতি দিয়ে ফিরে আসুন।"
                permButton.visibility = View.VISIBLE
                return
            }
            val which = tab
            Thread {
                val result = try {
                    loadCategory(which)
                } catch (e: Exception) {
                    emptyList<Entry>()
                }
                runOnUiThread {
                    if (mine == generation) {
                        entries = result
                        adapter.notifyDataSetChanged()
                        if (result.isEmpty()) {
                            message.text = if (which == 3) {
                                "কিছু পাওয়া যায়নি। না পেলে 'অন্য জায়গা থেকে' বাটন ব্যবহার করুন।"
                            } else {
                                "কিছু পাওয়া যায়নি (অনুমতি দেওয়া আছে কিনা দেখুন)"
                            }
                        } else {
                            list.visibility = View.VISIBLE
                            emptyBox.visibility = View.GONE
                        }
                    }
                }
            }.start()
        }

        tabButtons.forEachIndexed { index, b ->
            b.setOnClickListener {
                tab = index
                styleTabs()
                load()
            }
        }

        list.setOnItemClickListener { _, _, position, _ ->
            val e = entries[position]
            val key = e.item.uri.toString()
            if (picked.containsKey(key)) {
                picked.remove(key)
            } else {
                picked[key] = e.item
            }
            adapter.notifyDataSetChanged()
            updateSummary()
        }

        val allButton = button("☑ সব", "#00838F") {
            val keys = entries.map { it.item.uri.toString() }
            val allOn = keys.isNotEmpty() && keys.all { picked.containsKey(it) }
            if (allOn) {
                keys.forEach { picked.remove(it) }
            } else {
                entries.forEach { picked[it.item.uri.toString()] = it.item }
            }
            adapter.notifyDataSetChanged()
            updateSummary()
        }
        val cancelButton = button("✖ বাতিল", "#78909C") { dialog.dismiss() }
        val okButton = button("✔ নিশ্চিত", "#2E7D32") {
            if (picked.isEmpty()) {
                Toast.makeText(this@MainActivity, "আগে কিছু বাছাই করুন", Toast.LENGTH_SHORT).show()
            } else {
                items = picked.values.toList()
                updateFileInfo()
                updateButtons()
                dialog.dismiss()
            }
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        for (b in listOf(allButton, cancelButton, okButton)) {
            b.textSize = 15f
            val lp = LinearLayout.LayoutParams(0, -2, 1f)
            lp.leftMargin = dp(4)
            lp.rightMargin = dp(4)
            bottom.addView(b, lp)
        }

        root.addView(header)
        root.addView(tabScroll)
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(summary, LinearLayout.LayoutParams(-1, -2))
        root.addView(bottom, LinearLayout.LayoutParams(-1, -2))

        browserReload = { load() }
        dialog.setOnDismissListener { browserReload = null }
        dialog.setContentView(root)
        dialog.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )
        dialog.show()
        styleTabs()
        updateSummary()
        load()
    }

    // ---------- সিস্টেম ফাইল-পিকার ----------

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(intent, 2)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 2 || resultCode != RESULT_OK) return
        val uris = mutableListOf<Uri>()
        val clip = data?.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) uris += clip.getItemAt(i).uri
        } else {
            data?.data?.let { uris += it }
        }
        if (uris.isEmpty()) return
        items = uris.map { Item(it, fileName(it), fileSize(it), fileModified(it)) }
        updateFileInfo()
        updateButtons()
    }

    private fun safeName(raw: String): String {
        var s = raw.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim()
        if (s.isEmpty() || s == "." || s == "..") s = "file_${System.currentTimeMillis()}"
        if (s.length > 150) {
            val dot = s.lastIndexOf('.')
            s = if (dot > 0 && s.length - dot <= 10) s.take(140) + s.substring(dot) else s.take(150)
        }
        return s
    }

    private fun fileName(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use {
                val column = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && it.moveToFirst()) return safeName(it.getString(column))
            }
        } catch (e: Exception) {}
        return "file_${System.currentTimeMillis()}"
    }

    private fun fileSize(uri: Uri): Long {
        try {
            contentResolver.query(uri, null, null, null, null)?.use {
                val column = it.getColumnIndex(OpenableColumns.SIZE)
                if (column >= 0 && it.moveToFirst() && !it.isNull(column)) return it.getLong(column)
            }
        } catch (e: Exception) {}
        return -1L
    }

    private fun fileModified(uri: Uri): Long {
        try {
            contentResolver.query(uri, null, null, null, null)?.use {
                val column = it.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                if (column >= 0 && it.moveToFirst() && !it.isNull(column)) return it.getLong(column)
            }
        } catch (e: Exception) {}
        return 0L
    }

    private fun sendFile() {
        val list = items
        if (list.isEmpty()) return show("আগে ফাইল বাছাই করুন")
        if (useDirect) {
            sendDirect(list)
            return
        }
        if (endpoint == null) return show("আগে সংযোগ করুন")
        nearbyQueue = list.toMutableList()
        nearbyTotal = list.size
        nearbyDone = 0
        sendNextNearby()
    }

    private fun sendFailed(message: String) {
        sendingId = null
        show(message)
        updateButtons()
    }

    // ---------- অসম্পূর্ণ ফাইল (রিজিউমের জন্য) ----------

    private fun partialDir(): File {
        val base = getExternalFilesDir("partial") ?: File(filesDir, "partial")
        base.mkdirs()
        return base
    }

    private fun partialFile(name: String, size: Long, modified: Long): File {
        val bytes = MessageDigest.getInstance("SHA-1").digest("$name|$size|$modified".toByteArray())
        val hex = bytes.joinToString("") { "%02x".format(it) }.take(24)
        return File(partialDir(), "$hex.part")
    }

    private fun cleanOldPartials() {
        try {
            val limit = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
            partialDir().listFiles()?.forEach { if (it.lastModified() < limit) it.delete() }
        } catch (e: Exception) {}
    }

    private fun clearPartials() {
        val files = partialDir().listFiles() ?: emptyArray()
        val total = files.sumOf { it.length() }
        files.forEach { it.delete() }
        show("অসম্পূর্ণ ফাইল মুছেছে: ${files.size} টি (${sizeText(total)})")
    }

    // ---------- Download/My Share ফোল্ডারে সেভ ----------

    private fun uniqueFile(dir: File, name: String): File {
        var file = File(dir, name)
        if (!file.exists()) return file
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (file.exists()) {
            file = File(dir, "$base ($i)$ext")
            i++
        }
        return file
    }

    @Suppress("DEPRECATION")
    private fun saveToMyShare(rawName: String, write: (OutputStream) -> Unit): String {
        val name = safeName(rawName)
        if (Build.VERSION.SDK_INT >= 29) {
            val ext = name.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/" + folderName
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("ফাইল তৈরি করা যায়নি")
            try {
                val stream = contentResolver.openOutputStream(uri)
                    ?: throw IOException("ফাইল খোলা যায়নি")
                stream.use { write(it) }
                val finished = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                contentResolver.update(uri, finished, null, null)
            } catch (e: Exception) {
                try { contentResolver.delete(uri, null, null) } catch (x: Exception) {}
                throw e
            }
            return name
        }
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            folderName
        )
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("My Share ফোল্ডার বানানো যায়নি, Storage পারমিশন দিন")
        }
        val target = uniqueFile(dir, name)
        try {
            FileOutputStream(target).use { write(it) }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        MediaScannerConnection.scanFile(this, arrayOf(target.absolutePath), null, null)
        return target.name
    }

    // ---------- Nearby মোড ----------

    private fun nearbyReceive() {
        val options = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_POINT_TO_POINT)
            .setConnectionType(ConnectionType.DISRUPTIVE)
            .build()
        client.startAdvertising(Build.MODEL, serviceId, connection, options)
            .addOnSuccessListener { show("প্রেরকের জন্য অপেক্ষা করছি...") }
            .addOnFailureListener { show("সমস্যা: ${it.message}") }
    }

    private fun nearbyDiscover() {
        val options = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        client.startDiscovery(serviceId, discovery, options)
            .addOnSuccessListener { show("ফোন খোঁজা হচ্ছে...") }
            .addOnFailureListener { show("সমস্যা: ${it.message}") }
    }

    private fun sendNextNearby() {
        val target = endpoint ?: return sendFailed("সংযোগ নেই")
        val item = nearbyQueue.firstOrNull()
        if (item == null) {
            sendingId = null
            show("সব ফাইল পাঠানো হয়েছে ✅ ($nearbyDone টি)\n$nearbyLastDetail")
            updateFileInfo()
            updateButtons()
            return
        }
        try {
            val pfd = contentResolver.openFileDescriptor(item.uri, "r")
                ?: return sendFailed("ফাইল খোলা যায়নি: ${item.name}")
            val payload = Payload.fromFile(pfd)
            sendingId = payload.id
            progress.progress = 0
            show("পাঠানো শুরু হচ্ছে... (${nearbyDone + 1}/$nearbyTotal)")
            updateButtons()
            val info = "${payload.id}|${item.name}"
            client.sendPayload(target, Payload.fromBytes(info.toByteArray()))
                .addOnFailureListener { sendFailed("নাম পাঠানো যায়নি: ${it.message}") }
            client.sendPayload(target, payload)
                .addOnFailureListener { sendFailed("ফাইল পাঠানো যায়নি: ${it.message}") }
        } catch (e: Exception) {
            sendFailed("ফাইল খোলা যায়নি: ${e.message}")
        }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            if (payload.type == Payload.Type.BYTES) {
                val parts = String(payload.asBytes()!!).split("|", limit = 2)
                val fileId = parts[0].toLong()
                names[fileId] = parts[1]
                saveIfReady(fileId)
            } else if (payload.type == Payload.Type.FILE) {
                incoming[payload.id] = payload
                show("ফাইল আসছে...")
            }
        }

        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {
            val fileId = update.payloadId
            val sending = fileId == sendingId
            if (!sending && fileId !in incoming) return
            val now = SystemClock.elapsedRealtime()
            val start = startTimes.getOrPut(fileId) { now }
            val seconds = (now - start) / 1000.0
            val megabytes = update.bytesTransferred / 1048576.0
            val speed = if (seconds > 0.5) megabytes / seconds else 0.0
            val detail = "%.1f MB, %.2f MB/s".format(megabytes, speed)
            val percent = if (update.totalBytes > 0) {
                (update.bytesTransferred * 100 / update.totalBytes).toInt()
            } else 0
            progress.progress = percent
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> {
                    val text = if (sending) {
                        "পাঠানো হচ্ছে (${nearbyDone + 1}/$nearbyTotal)"
                    } else "গ্রহণ করা হচ্ছে"
                    show("$text: $percent%\n$detail")
                }
                PayloadTransferUpdate.Status.SUCCESS -> {
                    progress.progress = 100
                    startTimes.remove(fileId)
                    if (sending) {
                        val finished = nearbyQueue.firstOrNull()
                        if (finished != null) {
                            nearbyQueue.removeAt(0)
                            items = items - finished
                        }
                        nearbyDone++
                        nearbyLastDetail = detail
                        sendingId = null
                        updateFileInfo()
                        sendNextNearby()
                    } else {
                        done += fileId
                        saveIfReady(fileId)
                    }
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> {
                    startTimes.remove(fileId)
                    if (sending) sendFailed("পাঠানো ব্যর্থ ($detail)")
                    else show("গ্রহণ ব্যর্থ ($detail)")
                }
            }
        }
    }

    private val connection = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            AlertDialog.Builder(this@MainActivity)
                .setTitle("${info.endpointName} এর সাথে যুক্ত হবেন?")
                .setMessage("দুই ফোনে কোড মিলিয়ে নিন: ${info.authenticationDigits}")
                .setCancelable(false)
                .setPositiveButton("হ্যাঁ") { _, _ -> client.acceptConnection(id, payloads) }
                .setNegativeButton("না") { _, _ -> client.rejectConnection(id) }
                .show()
        }

        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                client.stopAdvertising()
                client.stopDiscovery()
                endpoint = id
                show("সংযোগ হয়েছে ✅")
                updateButtons()
            } else show("সংযোগ হয়নি, আবার চেষ্টা করুন")
        }

        override fun onBandwidthChanged(id: String, info: BandwidthInfo) {
            val level = when (info.quality) {
                BandwidthInfo.Quality.HIGH -> "দ্রুত 🚀"
                BandwidthInfo.Quality.MEDIUM -> "মাঝারি"
                else -> "ধীর 🐢"
            }
            qualityInfo.text = "সংযোগের মান: $level"
        }

        override fun onDisconnected(id: String) {
            endpoint = null
            sendingId = null
            show("সংযোগ বিচ্ছিন্ন")
            updateButtons()
        }
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            client.stopDiscovery()
            val options = ConnectionOptions.Builder()
                .setConnectionType(ConnectionType.DISRUPTIVE)
                .build()
            client.requestConnection(Build.MODEL, id, connection, options)
                .addOnFailureListener { show("সমস্যা: ${it.message}") }
        }

        override fun onEndpointLost(id: String) {}
    }

    private fun saveIfReady(fileId: Long) {
        if (fileId !in done) return
        val name = names[fileId] ?: return
        val source = incoming[fileId]?.asFile()?.asUri() ?: return
        done -= fileId
        incoming.remove(fileId)
        names.remove(fileId)
        Thread {
            val message = try {
                val saved = saveToMyShare(name) { out ->
                    contentResolver.openInputStream(source)!!.use { it.copyTo(out, 256 * 1024) }
                }
                "সেভ হয়েছে ✅ $folderName/$saved"
            } catch (e: Exception) {
                "সেভ করা যায়নি: ${e.message}"
            }
            runOnUiThread { show(message) }
        }.start()
    }

    // ---------- Wi-Fi Direct মোড ----------

    private fun listener(ok: String?) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() {
            if (ok != null) show(ok)
        }

        override fun onFailure(reason: Int) {
            val why = when (reason) {
                WifiP2pManager.P2P_UNSUPPORTED -> "এই ফোনে Wi-Fi Direct নেই"
                WifiP2pManager.BUSY -> "ফোন ব্যস্ত, কিছুক্ষণ পরে চেষ্টা করুন"
                else -> "Wi-Fi ও Location চালু আছে কিনা দেখুন। না হলে সেটিংস থেকে Nearby মোড দিন"
            }
            show("সমস্যা (কোড $reason): $why")
        }
    }

    @SuppressLint("MissingPermission")
    private fun directWait() {
        val m = p2p
        val c = channel
        if (m == null || c == null) return show("এই ফোনে Wi-Fi Direct নেই")
        try {
            m.discoverPeers(
                c,
                listener("প্রেরকের জন্য অপেক্ষা করছি...\nঅন্য ফোনে 'ফোন খুঁজুন' চাপুন")
            )
        } catch (e: SecurityException) {
            show("সব পারমিশন Allow করুন")
        }
    }

    @SuppressLint("MissingPermission")
    private fun directSearch() {
        val m = p2p
        val c = channel
        if (m == null || c == null) return show("এই ফোনে Wi-Fi Direct নেই")
        searching = true
        try {
            m.discoverPeers(c, listener("ফোন খোঁজা হচ্ছে..."))
        } catch (e: SecurityException) {
            show("সব পারমিশন Allow করুন")
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadPeers() {
        val m = p2p ?: return
        val c = channel ?: return
        try {
            m.requestPeers(c) { list -> showPeers(list.deviceList.toList()) }
        } catch (e: SecurityException) {
            show("সব পারমিশন Allow করুন")
        }
    }

    private fun showPeers(devices: List<WifiP2pDevice>) {
        if (!searching) return
        peersBox.removeAllViews()
        if (devices.isEmpty()) {
            show("ফোন খোঁজা হচ্ছে...")
            return
        }
        show("ফোন বেছে নিন:")
        for (d in devices) {
            val name = (d.deviceName ?: "").ifBlank { d.deviceAddress }
            add(peersBox, button("📱  $name", "#00838F") { connectTo(d) })
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectTo(device: WifiP2pDevice) {
        val m = p2p ?: return
        val c = channel ?: return
        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = 0
        }
        show("অনুরোধ পাঠানো হয়েছে।\nঅন্য ফোনে আসা অনুরোধ Accept করুন।")
        try {
            m.connect(c, config, listener(null))
        } catch (e: SecurityException) {
            show("সব পারমিশন Allow করুন")
        }
    }

    @SuppressLint("MissingPermission")
    private fun checkConnection() {
        val m = p2p ?: return
        val c = channel ?: return
        try {
            m.requestConnectionInfo(c) { info ->
                if (info != null && info.groupFormed) startLink(info)
                else if (dataOut != null) linkLost(true)
            }
        } catch (e: SecurityException) {
            show("সব পারমিশন Allow করুন")
        }
    }

    private fun startLink(info: WifiP2pInfo) {
        if (linking || dataOut != null) return
        linking = true
        show("সংযোগ তৈরি হচ্ছে...")
        Thread {
            var ok = false
            try {
                val s: Socket
                if (info.isGroupOwner) {
                    val server = ServerSocket()
                    server.setReuseAddress(true)
                    server.setReceiveBufferSize(1 shl 20)
                    server.bind(InetSocketAddress(port))
                    server.setSoTimeout(60000)
                    serverSocket = server
                    s = server.accept()
                    server.close()
                    serverSocket = null
                } else {
                    val host = info.groupOwnerAddress?.hostAddress
                        ?: throw IOException("প্রেরকের ঠিকানা পাওয়া যায়নি")
                    var made: Socket? = null
                    var tries = 0
                    while (made == null && tries < 30) {
                        try {
                            val t = Socket()
                            t.setReceiveBufferSize(1 shl 20)
                            t.connect(InetSocketAddress(host, port), 3000)
                            made = t
                        } catch (e: Exception) {
                            tries++
                            Thread.sleep(500)
                        }
                    }
                    s = made ?: throw IOException("সংযোগ করা যায়নি")
                }
                s.setTcpNoDelay(true)
                s.setSendBufferSize(1 shl 20)
                socket = s
                val out = DataOutputStream(BufferedOutputStream(s.getOutputStream(), 262144))
                val input = DataInputStream(BufferedInputStream(s.getInputStream(), 262144))
                dataOut = out
                ok = true
                runOnUiThread {
                    searching = false
                    peersBox.removeAllViews()
                    qualityInfo.text = "সংযোগের মান: Wi-Fi Direct 🚀"
                    show("সংযোগ হয়েছে ✅")
                    updateButtons()
                }
                readLoop(input, out)
            } catch (e: Exception) {
                val message = e.message ?: ""
                val connectedBefore = ok
                runOnUiThread {
                    if (!connectedBefore) show("সংযোগ ব্যর্থ: $message")
                }
            }
            val announce = ok
            runOnUiThread { linkLost(announce) }
        }.start()
    }

    // বার্তার ধরন: 1 = ফাইল শুরু, 2 = সেভ নিশ্চিত, 3 = কতটুকু আছে (রিজিউম)
    private fun readLoop(input: DataInputStream, out: DataOutputStream) {
        val buffer = ByteArray(256 * 1024)
        while (true) {
            when (input.readByte().toInt()) {
                1 -> receiveFile(input, out, buffer)
                2 -> {
                    ackOk = input.readByte().toInt() == 1
                    ackLatch?.countDown()
                }
                3 -> {
                    offsetValue = input.readLong()
                    offsetLatch?.countDown()
                }
                else -> throw IOException("অজানা ডেটা")
            }
        }
    }

    private fun setReceiving(value: Boolean) {
        receivingNow = value
        runOnUiThread { updateButtons() }
    }

    private fun receiveFile(input: DataInputStream, out: DataOutputStream, buffer: ByteArray) {
        val name = safeName(input.readUTF())
        val size = input.readLong()
        val modified = input.readLong()
        val partial = partialFile(name, size, modified)
        var offset = if (partial.exists()) partial.length() else 0L
        if (offset > size) {
            partial.delete()
            offset = 0L
        }
        val free = partial.parentFile?.usableSpace ?: 0L
        if (free < (size - offset) + (32L shl 20)) {
            synchronized(sendLock) {
                out.writeByte(3)
                out.writeLong(-1L)
                out.flush()
            }
            val need = sizeText(size - offset)
            runOnUiThread { show("জায়গা নেই: কমপক্ষে $need খালি করে আবার চেষ্টা করুন") }
            return
        }
        setReceiving(true)
        val start = SystemClock.elapsedRealtime()
        var got = offset
        try {
            synchronized(sendLock) {
                out.writeByte(3)
                out.writeLong(offset)
                out.flush()
            }
            if (offset > 0) {
                val from = sizeText(offset)
                runOnUiThread { show("পুনরায় শুরু: $from থেকে") }
            }
            try {
                var last = 0L
                FileOutputStream(partial, true).use { stream ->
                    while (got < size) {
                        val want = minOf(buffer.size.toLong(), size - got).toInt()
                        val n = input.read(buffer, 0, want)
                        if (n < 0) throw EOFException()
                        stream.write(buffer, 0, n)
                        got += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - last > 250) {
                            last = now
                            reportProgress("গ্রহণ করা হচ্ছে", got, size, start, offset)
                        }
                    }
                }
            } catch (e: Exception) {
                failNote = "গ্রহণ অসম্পূর্ণ: ${sizeText(got)} / ${sizeText(size)} সংরক্ষিত আছে"
                throw e
            }
            runOnUiThread { show("$folderName ফোল্ডারে সেভ হচ্ছে...") }
            var saveOk = true
            var message: String
            try {
                val saved = saveToMyShare(name) { o ->
                    partial.inputStream().use { it.copyTo(o, 256 * 1024) }
                }
                partial.delete()
                message = "সেভ হয়েছে ✅ $folderName/$saved"
            } catch (e: Exception) {
                saveOk = false
                message = "সেভ করা যায়নি: ${e.message}\nজায়গা খালি করে প্রেরককে আবার সেন্ড করতে বলুন"
            }
            synchronized(sendLock) {
                out.writeByte(2)
                out.writeByte(if (saveOk) 1 else 0)
                out.flush()
            }
            reportDone(message, size - offset, start)
        } finally {
            setReceiving(false)
        }
    }

    private fun skipTo(input: FileInputStream, offset: Long) {
        try {
            input.channel.position(offset)
        } catch (e: Exception) {
            var left = offset
            val junk = ByteArray(64 * 1024)
            while (left > 0) {
                val n = input.read(junk, 0, minOf(junk.size.toLong(), left).toInt())
                if (n < 0) throw IOException("ফাইল ছোট হয়ে গেছে")
                left -= n
            }
        }
    }

    private fun sendDirect(list: List<Item>) {
        val out = dataOut ?: return show("আগে সংযোগ করুন")
        sendingNow = true
        failNote = ""
        progress.progress = 0
        show("পাঠানো শুরু হচ্ছে...")
        updateButtons()
        Thread {
            val total = list.size
            var bytes = 0L
            val begin = SystemClock.elapsedRealtime()
            var dirty = false
            try {
                for ((index, item) in list.withIndex()) {
                    val prefix = "পাঠানো হচ্ছে (${index + 1}/$total)"
                    val pfd = contentResolver.openFileDescriptor(item.uri, "r")
                        ?: throw IOException("ফাইল খোলা যায়নি: ${item.name}")
                    try {
                        var size = pfd.statSize
                        if (size < 0) size = item.size
                        if (size < 0) throw IOException("ফাইলের সাইজ জানা যায়নি: ${item.name}")
                        val offLatch = CountDownLatch(1)
                        val ackL = CountDownLatch(1)
                        offsetValue = 0L
                        ackOk = false
                        offsetLatch = offLatch
                        ackLatch = ackL
                        var sentFrom = 0L
                        val start = SystemClock.elapsedRealtime()
                        synchronized(sendLock) {
                            dirty = true
                            out.writeByte(1)
                            out.writeUTF(item.name)
                            out.writeLong(size)
                            out.writeLong(item.modified)
                            out.flush()
                            if (!offLatch.await(30, TimeUnit.SECONDS)) {
                                throw IOException("প্রাপক সাড়া দেয়নি")
                            }
                            val offset = offsetValue
                            if (offset < 0) throw IOException("প্রাপকের ফোনে জায়গা নেই")
                            if (offset > size) throw IOException("অফসেট ঠিক নেই")
                            sentFrom = offset
                            val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
                            stream.use { src ->
                                if (offset > 0) skipTo(src, offset)
                                val buffer = ByteArray(256 * 1024)
                                var sent = offset
                                var last = 0L
                                while (sent < size) {
                                    val want = minOf(buffer.size.toLong(), size - sent).toInt()
                                    val n = src.read(buffer, 0, want)
                                    if (n < 0) throw IOException("ফাইল মাঝপথে বদলে গেছে: ${item.name}")
                                    out.write(buffer, 0, n)
                                    sent += n
                                    val now = SystemClock.elapsedRealtime()
                                    if (now - last > 250) {
                                        last = now
                                        reportProgress(prefix, sent, size, start, offset)
                                    }
                                }
                            }
                            out.flush()
                        }
                        var acked = false
                        var waited = 0
                        while (!acked && waited < 600 && dataOut != null) {
                            acked = ackL.await(1, TimeUnit.SECONDS)
                            waited++
                        }
                        if (!acked) throw IOException("নিশ্চিতকরণ পাওয়া যায়নি")
                        dirty = false
                        if (!ackOk) {
                            throw IOException("প্রাপকের ফোনে সেভ হয়নি। জায়গা খালি করে আবার সেন্ড করুন")
                        }
                        bytes += size - sentFrom
                    } finally {
                        try { pfd.close() } catch (e: Exception) {}
                    }
                    runOnUiThread {
                        items = items - item
                        updateFileInfo()
                    }
                }
                val seconds = maxOf((SystemClock.elapsedRealtime() - begin) / 1000.0, 0.001)
                val speed = bytes / 1048576.0 / seconds
                runOnUiThread {
                    sendingNow = false
                    progress.progress = 100
                    show("সব ফাইল পাঠানো হয়েছে ✅ ($total টি)\n" + "%.2f MB/s (গড়)".format(speed))
                    updateButtons()
                }
            } catch (e: Exception) {
                val note = "পাঠানো ব্যর্থ: ${e.message ?: "অজানা সমস্যা"}"
                failNote = note
                if (dirty) {
                    try { socket?.close() } catch (x: Exception) {}
                }
                runOnUiThread {
                    sendingNow = false
                    show(note + "\n" + resumeHint)
                    updateButtons()
                }
            }
        }.start()
    }

    private fun reportProgress(label: String, current: Long, total: Long, start: Long, base: Long = 0L) {
        val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
        val mb = current / 1048576.0
        val speed = if (seconds > 0.3) (current - base) / 1048576.0 / seconds else 0.0
        val percent = if (total > 0) (current * 100 / total).toInt() else 0
        runOnUiThread {
            progress.progress = percent
            show("$label: $percent%\n" + "%.1f MB • %.2f MB/s".format(mb, speed))
        }
    }

    private fun reportDone(text: String, transferred: Long, start: Long) {
        val seconds = maxOf((SystemClock.elapsedRealtime() - start) / 1000.0, 0.001)
        val speed = transferred / 1048576.0 / seconds
        runOnUiThread {
            progress.progress = 100
            show(text + "\n" + "%.2f MB/s (গড়)".format(speed))
        }
    }

    private fun linkLost(announce: Boolean) {
        val hadLink = dataOut != null || socket != null
        try { socket?.close() } catch (e: Exception) {}
        try { serverSocket?.close() } catch (e: Exception) {}
        dataOut = null
        socket = null
        serverSocket = null
        linking = false
        sendingNow = false
        receivingNow = false
        val m = p2p
        val c = channel
        if (m != null && c != null) {
            try { m.removeGroup(c, null) } catch (e: Exception) {}
        }
        if (announce && hadLink) {
            show(if (failNote.isNotEmpty()) failNote + "\n" + resumeHint else "সংযোগ বিচ্ছিন্ন")
        }
        failNote = ""
        updateButtons()
    }

    override fun onDestroy() {
        try { client.stopAllEndpoints() } catch (e: Exception) {}
        client.stopAdvertising()
        client.stopDiscovery()
        try { socket?.close() } catch (e: Exception) {}
        try { serverSocket?.close() } catch (e: Exception) {}
        val m = p2p
        val c = channel
        if (m != null && c != null) {
            try { m.removeGroup(c, null) } catch (e: Exception) {}
        }
        if (receiverRegistered) {
            try { unregisterReceiver(p2pReceiver) } catch (e: Exception) {}
        }
        super.onDestroy()
    }
}
