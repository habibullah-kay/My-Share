package com.habibitservice.myshare

import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.*
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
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
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private val client by lazy { Nearby.getConnectionsClient(this) }
    private val serviceId = "com.habibitservice.myshare"
    private val port = 8988
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private var useDirect = false

    private lateinit var status: TextView
    private lateinit var fileInfo: TextView
    private lateinit var qualityInfo: TextView
    private lateinit var modeInfo: TextView
    private lateinit var progress: ProgressBar
    private lateinit var pickButton: Button
    private lateinit var sendButton: Button
    private lateinit var peersBox: LinearLayout

    private var pending: (() -> Unit)? = null
    private var cachedFile: File? = null
    private var copying = false
    @Volatile private var sendingNow = false

    // Nearby মোড
    private var endpoint: String? = null
    private var sendingId: Long? = null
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
        useDirect = prefs.getBoolean("direct", false)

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
        pickButton = button("📁  ফাইল বাছাই করুন", "#EF6C00") { pickFile() }
        add(root, pickButton)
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

        if (packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) {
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
        val busy = copying || sendingId != null || sendingNow
        setEnabledLook(pickButton, !busy)
        setEnabledLook(sendButton, !busy && cachedFile != null && isReady())
    }

    private fun updateModeLabel() {
        modeInfo.text = if (useDirect) "মোড: Wi-Fi Direct (দ্রুত)" else "মোড: Nearby (সহজ)"
    }

    private fun show(message: String) { status.text = message }

    private fun openSettings() {
        val items = arrayOf("Nearby — সহজ ও স্থিতিশীল", "Wi-Fi Direct — সর্বোচ্চ গতি")
        AlertDialog.Builder(this)
            .setTitle("ট্রান্সফার মোড (দুই ফোনেই একই মোড দিন)")
            .setSingleChoiceItems(items, if (useDirect) 1 else 0) { dialog, which ->
                val direct = which == 1
                if (direct != useDirect) {
                    useDirect = direct
                    prefs.edit().putBoolean("direct", direct).apply()
                    fullReset()
                    updateModeLabel()
                    show("মোড বদলানো হয়েছে। এবার সংযোগ করুন।")
                }
                dialog.dismiss()
            }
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

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        if (grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        ) pending?.invoke() else show("সব পারমিশন Allow করুন")
        pending = null
    }

    // ---------- রিসেট ----------

    @SuppressLint("MissingPermission")
    private fun fullReset() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        endpoint = null
        sendingId = null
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
        fullReset()
        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            status.postDelayed({ directWait() }, 800)
        } else nearbyReceive()
    }

    private fun discover() {
        fullReset()
        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            status.postDelayed({ directSearch() }, 800)
        } else nearbyDiscover()
    }

    // ---------- ফাইল বাছাই ও ক্যাশ ----------

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        startActivityForResult(intent, 2)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 2 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        copyToCache(uri)
    }

    private fun copyToCache(uri: Uri) {
        copying = true
        cachedFile = null
        fileInfo.text = "ক্যাশে জমা হচ্ছে..."
        updateButtons()
        Thread {
            var result: File? = null
            var error = ""
            try {
                val folder = File(cacheDir, "outbox")
                folder.deleteRecursively()
                folder.mkdirs()
                val file = File(folder, fileName(uri).replace("/", "_"))
                contentResolver.openInputStream(uri)!!.use { input ->
                    file.outputStream().use { input.copyTo(it, 256 * 1024) }
                }
                result = file
            } catch (e: Exception) {
                error = e.message ?: "অজানা সমস্যা"
            }
            runOnUiThread {
                copying = false
                cachedFile = result
                val file = result
                fileInfo.text = if (file != null) {
                    "প্রস্তুত: ${file.name} (${file.length() / 1024} KB)"
                } else "ক্যাশে জমা হয়নি: $error"
                updateButtons()
            }
        }.start()
    }

    private fun fileName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use {
            val column = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && it.moveToFirst()) return it.getString(column)
        }
        return "file_${System.currentTimeMillis()}"
    }

    private fun sendFile() {
        val file = cachedFile ?: return show("আগে ফাইল বাছাই করুন")
        if (useDirect) {
            sendDirect(file)
            return
        }
        val target = endpoint ?: return show("আগে সংযোগ করুন")
        try {
            val payload = Payload.fromFile(file)
            sendingId = payload.id
            progress.progress = 0
            show("পাঠানো শুরু হচ্ছে...")
            updateButtons()
            val info = "${payload.id}|${file.name}"
            client.sendPayload(target, Payload.fromBytes(info.toByteArray()))
                .addOnFailureListener { sendFailed("নাম পাঠানো যায়নি: ${it.message}") }
            client.sendPayload(target, payload)
                .addOnFailureListener { sendFailed("ফাইল পাঠানো যায়নি: ${it.message}") }
        } catch (e: Exception) {
            sendFailed("ফাইল খোলা যায়নি: ${e.message}")
        }
    }

    private fun sendFailed(message: String) {
        sendingId = null
        show(message)
        updateButtons()
    }

    // ---------- Downloads-এ সেভ ----------

    private inner class Dest(val uri: Uri?, val file: File?, val stream: OutputStream) {
        fun finish() {
            if (uri != null && Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                contentResolver.update(uri, values, null, null)
            }
        }

        fun discard() {
            try {
                if (uri != null) contentResolver.delete(uri, null, null) else file?.delete()
            } catch (e: Exception) {}
        }
    }

    private fun openDownload(name: String): Dest {
        if (Build.VERSION.SDK_INT >= 29) {
            val ext = name.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            val stream = contentResolver.openOutputStream(uri)!!
            return Dest(uri, null, stream)
        }
        val file = File(getExternalFilesDir(null), "${System.currentTimeMillis()}_$name")
        return Dest(null, file, FileOutputStream(file))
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

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            if (payload.type == Payload.Type.BYTES) {
                val parts = String(payload.asBytes()!!).split("|", limit = 2)
                val fileId = parts[0].toLong()
                names[fileId] = parts[1].replace("/", "_")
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
                    val text = if (sending) "পাঠানো হচ্ছে" else "গ্রহণ করা হচ্ছে"
                    show("$text: $percent%\n$detail")
                }
                PayloadTransferUpdate.Status.SUCCESS -> {
                    progress.progress = 100
                    startTimes.remove(fileId)
                    if (sending) {
                        sendingId = null
                        cachedFile?.delete()
                        cachedFile = null
                        fileInfo.text = "কোনো ফাইল বাছাই করা হয়নি"
                        show("ফাইল পাঠানো হয়েছে ✅\n$detail")
                        updateButtons()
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
        Thread {
            val message = try {
                val dest = openDownload(name)
                try {
                    contentResolver.openInputStream(source)!!.use { input ->
                        dest.stream.use { input.copyTo(it, 256 * 1024) }
                    }
                    dest.finish()
                } catch (e: Exception) {
                    dest.discard()
                    throw e
                }
                "সেভ হয়েছে ✅ $name"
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
                else -> "Wi-Fi ও Location চালু আছে কিনা দেখুন"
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
                    val host = info.groupOwnerAddress.hostAddress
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

    private fun readLoop(input: DataInputStream, out: DataOutputStream) {
        val buffer = ByteArray(256 * 1024)
        while (true) {
            when (input.readByte().toInt()) {
                1 -> receiveFile(input, out, buffer)
                2 -> ackLatch?.countDown()
                else -> throw IOException("অজানা ডেটা")
            }
        }
    }

    private fun receiveFile(input: DataInputStream, out: DataOutputStream, buffer: ByteArray) {
        val name = input.readUTF().replace("/", "_").replace("\\", "_")
        val size = input.readLong()
        val dest = openDownload(name)
        val start = SystemClock.elapsedRealtime()
        var last = 0L
        var got = 0L
        try {
            dest.stream.use { stream ->
                while (got < size) {
                    val want = minOf(buffer.size.toLong(), size - got).toInt()
                    val n = input.read(buffer, 0, want)
                    if (n < 0) throw EOFException()
                    stream.write(buffer, 0, n)
                    got += n
                    val now = SystemClock.elapsedRealtime()
                    if (now - last > 250) {
                        last = now
                        reportProgress("গ্রহণ করা হচ্ছে", got, size, start)
                    }
                }
            }
        } catch (e: Exception) {
            dest.discard()
            throw e
        }
        dest.finish()
        synchronized(sendLock) {
            out.writeByte(2)
            out.flush()
        }
        reportDone("সেভ হয়েছে ✅ $name", got, start)
    }

    private fun sendDirect(file: File) {
        val out = dataOut ?: return show("আগে সংযোগ করুন")
        sendingNow = true
        progress.progress = 0
        show("পাঠানো শুরু হচ্ছে...")
        updateButtons()
        Thread {
            val start = SystemClock.elapsedRealtime()
            val size = file.length()
            val latch = CountDownLatch(1)
            ackLatch = latch
            try {
                synchronized(sendLock) {
                    out.writeByte(1)
                    out.writeUTF(file.name)
                    out.writeLong(size)
                    val buffer = ByteArray(256 * 1024)
                    var sent = 0L
                    var last = 0L
                    file.inputStream().use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            sent += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - last > 250) {
                                last = now
                                reportProgress("পাঠানো হচ্ছে", sent, size, start)
                            }
                        }
                    }
                    out.flush()
                }
                val acked = latch.await(120, TimeUnit.SECONDS)
                val seconds = maxOf((SystemClock.elapsedRealtime() - start) / 1000.0, 0.001)
                val speed = size / 1048576.0 / seconds
                runOnUiThread {
                    sendingNow = false
                    if (acked) {
                        progress.progress = 100
                        cachedFile?.delete()
                        cachedFile = null
                        fileInfo.text = "কোনো ফাইল বাছাই করা হয়নি"
                        show("ফাইল পাঠানো হয়েছে ✅\n" + "%.2f MB/s (গড়)".format(speed))
                    } else {
                        show("নিশ্চিতকরণ পাওয়া যায়নি। আবার চেষ্টা করুন।")
                    }
                    updateButtons()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    sendingNow = false
                    show("পাঠানো ব্যর্থ: ${e.message}")
                    updateButtons()
                }
            }
        }.start()
    }

    private fun reportProgress(label: String, done: Long, total: Long, start: Long) {
        val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
        val mb = done / 1048576.0
        val speed = if (seconds > 0.3) mb / seconds else 0.0
        val percent = if (total > 0) (done * 100 / total).toInt() else 0
        runOnUiThread {
            progress.progress = percent
            show("$label: $percent%\n" + "%.1f MB • %.2f MB/s".format(mb, speed))
        }
    }

    private fun reportDone(text: String, total: Long, start: Long) {
        val seconds = maxOf((SystemClock.elapsedRealtime() - start) / 1000.0, 0.001)
        val speed = total / 1048576.0 / seconds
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
        val m = p2p
        val c = channel
        if (m != null && c != null) {
            try { m.removeGroup(c, null) } catch (e: Exception) {}
        }
        if (announce && hadLink) show("সংযোগ বিচ্ছিন্ন")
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
