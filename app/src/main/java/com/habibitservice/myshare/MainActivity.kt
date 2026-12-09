package com.habibitservice.myshare

import android.Manifest.permission.*
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import java.io.File

class MainActivity : Activity() {
    private val client by lazy { Nearby.getConnectionsClient(this) }
    private val serviceId = "com.habibitservice.myshare"
    private lateinit var status: TextView
    private lateinit var fileInfo: TextView
    private lateinit var progress: ProgressBar
    private lateinit var pickButton: Button
    private lateinit var sendButton: Button
    private var endpoint: String? = null
    private var pending: (() -> Unit)? = null
    private var cachedFile: File? = null
    private var sendingId: Long? = null
    private var copying = false
    private val names = mutableMapOf<Long, String>()
    private val incoming = mutableMapOf<Long, Payload>()
    private val done = mutableSetOf<Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
        status = label("ফাইল পাঠাতে বা গ্রহণ করতে বাটন চাপুন", "#E3F2FD")
        fileInfo = label("কোনো ফাইল বাছাই করা হয়নি", "#FFF3E0")
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progress.max = 100
        progress.minimumHeight = dp(24)

        root.addView(title)
        add(root, status)
        add(root, progress)
        add(root, button("⬇  গ্রহণ করুন", "#2E7D32") { withPermissions { receive() } })
        add(root, button("🔍  ফোন খুঁজুন", "#1565C0") { withPermissions { discover() } })
        pickButton = button("📁  ফাইল বাছাই করুন", "#EF6C00") { pickFile() }
        add(root, pickButton)
        add(root, fileInfo)
        sendButton = button("📤  সেন্ড করুন", "#6A1B9A") { sendFile() }
        add(root, sendButton)
        updateButtons()

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
            addView(root)
        })
    }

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

    private fun updateButtons() {
        val busy = copying || sendingId != null
        setEnabledLook(pickButton, !busy)
        setEnabledLook(sendButton, !busy && cachedFile != null && endpoint != null)
    }

    private fun show(message: String) { status.text = message }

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

    private fun reset() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        endpoint = null
        sendingId = null
        progress.progress = 0
        updateButtons()
    }

    private fun receive() {
        reset()
        val options = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        client.startAdvertising(Build.MODEL, serviceId, connection, options)
            .addOnSuccessListener { show("প্রেরকের জন্য অপেক্ষা করছি...") }
            .addOnFailureListener { show("সমস্যা: ${it.message}") }
    }

    private fun discover() {
        reset()
        val options = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        client.startDiscovery(serviceId, discovery, options)
            .addOnSuccessListener { show("ফোন খোঁজা হচ্ছে...") }
            .addOnFailureListener { show("সমস্যা: ${it.message}") }
    }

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
                    file.outputStream().use { input.copyTo(it) }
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
        val target = endpoint ?: return show("আগে সংযোগ করুন")
        val file = cachedFile ?: return show("আগে ফাইল বাছাই করুন")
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
            val sentKb = update.bytesTransferred / 1024
            val percent = if (update.totalBytes > 0) {
                (update.bytesTransferred * 100 / update.totalBytes).toInt()
            } else 0
            progress.progress = percent
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> {
                    val text = if (sending) "পাঠানো হচ্ছে" else "গ্রহণ করা হচ্ছে"
                    show("$text: $percent% ($sentKb KB)")
                }
                PayloadTransferUpdate.Status.SUCCESS -> {
                    progress.progress = 100
                    if (sending) {
                        sendingId = null
                        cachedFile?.delete()
                        cachedFile = null
                        fileInfo.text = "কোনো ফাইল বাছাই করা হয়নি"
                        show("ফাইল পাঠানো হয়েছে ✅")
                        updateButtons()
                    } else {
                        done += fileId
                        saveIfReady(fileId)
                    }
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> {
                    if (sending) sendFailed("পাঠানো ব্যর্থ ($sentKb KB)")
                    else show("গ্রহণ ব্যর্থ ($sentKb KB)")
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
            client.requestConnection(Build.MODEL, id, connection)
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
                contentResolver.openInputStream(source)!!.use { input ->
                    if (Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, name)
                        }
                        val target = contentResolver.insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                        )!!
                        contentResolver.openOutputStream(target)!!.use { input.copyTo(it) }
                        "Downloads ফোল্ডারে সেভ হয়েছে: $name"
                    } else {
                        val file = File(getExternalFilesDir(null), "${fileId}_$name")
                        file.outputStream().use { input.copyTo(it) }
                        "সেভ হয়েছে: ${file.absolutePath}"
                    }
                }
            } catch (e: Exception) {
                "সেভ করা যায়নি: ${e.message}"
            }
            runOnUiThread { show(message) }
        }.start()
    }

    override fun onDestroy() {
        client.stopAllEndpoints()
        client.stopAdvertising()
        client.stopDiscovery()
        super.onDestroy()
    }
}
