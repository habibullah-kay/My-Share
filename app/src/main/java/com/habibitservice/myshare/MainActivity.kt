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
import android.view.WindowManager
import android.widget.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import java.io.File

class MainActivity : Activity() {
    private val client by lazy { Nearby.getConnectionsClient(this) }
    private val serviceId = "com.habibitservice.myshare"
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var pickButton: Button
    private var endpoint: String? = null
    private var pending: (() -> Unit)? = null
    private val names = mutableMapOf<Long, String>()
    private val incoming = mutableMapOf<Long, Payload>()
    private val done = mutableSetOf<Long>()
    private val outgoing = mutableSetOf<Long>()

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
        status = TextView(this).apply {
            text = "ফাইল পাঠাতে বা গ্রহণ করতে বাটন চাপুন"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#263238"))
            setPadding(dp(16), dp(24), dp(16), dp(24))
            background = rounded("#E3F2FD")
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)

        root.addView(title)
        add(root, status)
        add(root, button("⬇  গ্রহণ করুন", "#2E7D32") { withPermissions { receive() } })
        add(root, button("⬆  পাঠান (ফোন খুঁজুন)", "#1565C0") { withPermissions { discover() } })
        pickButton = button("📁  ফাইল বাছাই করুন", "#EF6C00") { pickFile() }
        enablePick(false)
        add(root, pickButton)
        add(root, progress)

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

    private fun add(parent: LinearLayout, view: android.view.View) {
        val params = LinearLayout.LayoutParams(-1, -2)
        params.topMargin = dp(16)
        parent.addView(view, params)
    }

    private fun button(label: String, color: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 17f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = rounded(color)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        setOnClickListener { action() }
    }

    private fun enablePick(enabled: Boolean) {
        pickButton.isEnabled = enabled
        pickButton.alpha = if (enabled) 1f else 0.4f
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
        enablePick(false)
        progress.progress = 0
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

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            if (payload.type == Payload.Type.BYTES) {
                val parts = String(payload.asBytes()!!).split("|", limit = 2)
                val fileId = parts[0].toLong()
                names[fileId] = parts[1].replace("/", "_")
                saveIfReady(fileId)
            } else if (payload.type == Payload.Type.FILE) {
                incoming[payload.id] = payload
            }
        }

        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {
            val fileId = update.payloadId
            if (fileId !in incoming && fileId !in outgoing) return
            if (update.totalBytes > 0) {
                progress.progress = (update.bytesTransferred * 100 / update.totalBytes).toInt()
            }
            when (update.status) {
                PayloadTransferUpdate.Status.SUCCESS -> {
                    if (outgoing.remove(fileId)) show("ফাইল পাঠানো হয়েছে")
                    else { done += fileId; saveIfReady(fileId) }
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> show("ট্রান্সফার ব্যর্থ")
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
                enablePick(true)
                show("সংযোগ হয়েছে ✅")
            } else show("সংযোগ হয়নি, আবার চেষ্টা করুন")
        }

        override fun onDisconnected(id: String) {
            endpoint = null
            enablePick(false)
            show("সংযোগ বিচ্ছিন্ন")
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
        val target = endpoint ?: return show("আগে সংযোগ করুন")
        try {
            val descriptor = contentResolver.openFileDescriptor(uri, "r") ?: return
            val payload = Payload.fromFile(descriptor)
            outgoing += payload.id
            val info = "${payload.id}|${fileName(uri)}"
            client.sendPayload(target, Payload.fromBytes(info.toByteArray()))
            client.sendPayload(target, payload)
            show("পাঠানো হচ্ছে...")
        } catch (e: Exception) {
            show("ফাইল খোলা যায়নি: ${e.message}")
        }
    }

    private fun fileName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use {
            val column = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && it.moveToFirst()) return it.getString(column)
        }
        return "file_${System.currentTimeMillis()}"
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
