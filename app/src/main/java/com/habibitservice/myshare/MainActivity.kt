package com.habibitservice.myshare

import android.Manifest.permission.*
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.TextUtils
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.webkit.MimeTypeMap
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import org.json.JSONArray
import org.json.JSONObject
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin

private data class Item(val uri: Uri, val name: String, val size: Long, val modified: Long)

private class Entry(
    val item: Item,
    val subtitle: String,
    val kind: Int,
    val mediaId: Long = -1L,
    val pkg: String? = null
)

private class Square(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}

private class Cell(
    val root: Square,
    val tile: FrameLayout,
    val img: ImageView,
    val glyph: TextView,
    val label: TextView,
    val badge: TextView
)

private class Bar(context: Context) : View(context) {
    var value = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CFE8D5") }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22C55E") }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        val r = h / 2f
        c.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, track)
        val w = width * value
        if (w > 0f) c.drawRoundRect(0f, 0f, maxOf(w, h), h, r, r, fill)
    }
}

private class RadarView(context: Context) : View(context) {
    private var angle = 0f
    private var animator: ValueAnimator? = null
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#6669F0AE")
    }
    private val sweep = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#B9F6CA") }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3300E676") }
    private val spots = arrayOf(
        floatArrayOf(20f, 0.55f), floatArrayOf(75f, 0.85f), floatArrayOf(140f, 0.7f),
        floatArrayOf(200f, 0.9f), floatArrayOf(255f, 0.5f), floatArrayOf(320f, 0.78f)
    )

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        sweep.shader = SweepGradient(
            w / 2f, h / 2f,
            intArrayOf(Color.TRANSPARENT, Color.parseColor("#AA00E676")),
            floatArrayOf(0.72f, 1f)
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 2600
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                angle = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - 4f
        for (i in 1..4) c.drawCircle(cx, cy, r * i / 4f, ring)
        c.drawCircle(cx, cy, r * 0.28f, core)
        c.save()
        c.rotate(angle, cx, cy)
        c.drawCircle(cx, cy, r, sweep)
        c.restore()
        for (s in spots) {
            val rad = Math.toRadians(s[0].toDouble())
            val pulse = 0.5 + 0.5 * sin(Math.toRadians((angle + s[0]).toDouble()))
            dot.alpha = (60 + 195 * pulse).toInt().coerceIn(0, 255)
            c.drawCircle(
                cx + (r * s[1] * cos(rad)).toFloat(),
                cy + (r * s[1] * sin(rad)).toFloat(),
                7f, dot
            )
        }
    }
}

class MainActivity : Activity() {
    private val appTitle = "My Share"
    private val client by lazy { Nearby.getConnectionsClient(this) }
    private val serviceId = "com.habibitservice.myshare"
    private val port = 8988
    private val folderName = "My Share"
    private val resumeHint = "আবার সংযোগ করে Send চাপলে যেখানে থেমেছিল সেখান থেকে চলবে"
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val hasDirect by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
    }
    private var useDirect = true

    private lateinit var host: FrameLayout
    private lateinit var overlay: FrameLayout
    private var screen = ""
    private var role = 0 // 0 কিছু না, 1 পাঠাচ্ছি, 2 নিচ্ছি, 3 শুধু সংযোগ
    @Volatile private var lastMessage = ""
    private val thumbs = LruCache<String, Bitmap>(120)
    private val pool = Executors.newFixedThreadPool(4)

    private var homeTitle: TextView? = null
    private var homeSub: TextView? = null
    private var radarSub: TextView? = null
    private var peersBox: LinearLayout? = null
    private var tTitle: TextView? = null
    private var tFiles: TextView? = null
    private var tSize: TextView? = null
    private var tSpeed: TextView? = null
    private var tDone: TextView? = null
    private var tLeft: TextView? = null
    private var tName: TextView? = null
    private var tNote: TextView? = null
    private var tBar: Bar? = null
    private var selectReload: (() -> Unit)? = null
    private var selectRefresh: (() -> Unit)? = null

    private var pending: (() -> Unit)? = null
    private val picked = LinkedHashMap<String, Item>()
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
    private var nearbyTotalBytes = 0L
    private var nearbyDoneBytes = 0L
    private var nearbyLastSpeed = 0.0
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
        window.statusBarColor = Color.parseColor("#0A4B27")
        window.navigationBarColor = Color.parseColor("#0A4B27")
        useDirect = hasDirect && prefs.getBoolean("direct", true)

        Thread {
            File(cacheDir, "outbox").deleteRecursively()
            cleanOldPartials()
        }.start()

        val rootFrame = FrameLayout(this).apply {
            fitsSystemWindows = true
            background = gradient("#1FA64F", "#0A4B27", 0)
        }
        host = FrameLayout(this)
        overlay = FrameLayout(this)
        rootFrame.addView(host, FrameLayout.LayoutParams(-1, -1))
        rootFrame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(rootFrame)
        showHome()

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
        selectReload?.invoke()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when (screen) {
            "home" -> super.onBackPressed()
            "radar" -> cancelAll()
            "transfer" -> {
                if (sendingNow || receivingNow || sendingId != null) confirmCancel() else showHome()
            }
            else -> showHome()
        }
    }

    // ---------- ডিজাইন সাহায্যকারী ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun solid(color: String, radius: Int, stroke: String? = null, strokeDp: Int = 0) =
        GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(strokeDp), Color.parseColor(stroke))
        }

    private fun gradient(top: String, bottom: String, radius: Int) =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor(top), Color.parseColor(bottom))
        ).apply { cornerRadius = dp(radius).toFloat() }

    private fun tv(text: String, size: Float, color: String, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

    private fun pill(label: String, top: String, bottom: String, action: () -> Unit): TextView =
        tv(label, 18f, "#FFFFFF", true).apply {
            gravity = Gravity.CENTER
            background = gradient(top, bottom, 28)
            setPadding(dp(20), dp(15), dp(20), dp(15))
            setOnClickListener { action() }
        }

    private fun iconButton(glyph: String, action: () -> Unit): TextView =
        tv(glyph, 20f, "#FFFFFF").apply {
            gravity = Gravity.CENTER
            background = solid("#33FFFFFF", 22)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) }
            setOnClickListener { action() }
        }

    private fun loop(v: View, a: ObjectAnimator) {
        a.repeatCount = ValueAnimator.INFINITE
        a.repeatMode = ValueAnimator.REVERSE
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) {
                if (!a.isStarted) a.start()
            }

            override fun onViewDetachedFromWindow(x: View) {
                a.cancel()
            }
        })
        a.start()
    }

    private fun pulse(v: View) {
        loop(
            v,
            ObjectAnimator.ofPropertyValuesHolder(
                v,
                PropertyValuesHolder.ofFloat("scaleX", 1f, 1.18f),
                PropertyValuesHolder.ofFloat("scaleY", 1f, 1.18f)
            ).setDuration(800)
        )
    }

    private fun bob(v: View, delay: Long) {
        val a = ObjectAnimator.ofFloat(v, "translationY", 0f, -dp(10).toFloat()).setDuration(1300)
        a.startDelay = delay
        loop(v, a)
    }

    private fun sizeText(bytes: Long): String = when {
        bytes < 0 -> "সাইজ অজানা"
        bytes >= 1073741824L -> "%.2f GB".format(bytes / 1073741824.0)
        bytes >= 1048576 -> "%.1f MB".format(bytes / 1048576.0)
        else -> "${bytes / 1024} KB"
    }

    private fun secText(s: Long): String =
        if (s < 60) "$s সেকেন্ড" else "${s / 60} মি ${s % 60} সে"

    private fun fmtFiles(n: Int) = "$n ফাইল"

    private fun deviceName(): String = try {
        Settings.Global.getString(contentResolver, "device_name") ?: Build.MODEL
    } catch (e: Exception) {
        Build.MODEL
    }

    private fun clearRefs() {
        homeTitle = null; homeSub = null; radarSub = null; peersBox = null
        tTitle = null; tFiles = null; tSize = null; tSpeed = null
        tDone = null; tLeft = null; tName = null; tNote = null; tBar = null
        selectReload = null; selectRefresh = null
    }

    private fun setScreen(name: String, view: View) {
        screen = name
        overlay.removeAllViews()
        host.removeAllViews()
        host.addView(view, FrameLayout.LayoutParams(-1, -1))
    }

    private fun show(message: String) {
        lastMessage = message
        if (Looper.myLooper() == Looper.getMainLooper()) applyStatus() else runOnUiThread { applyStatus() }
    }

    private fun applyStatus() {
        refreshHome()
        radarSub?.text = if (lastMessage.isNotEmpty()) lastMessage
        else if (role == 2) "অন্য ফোনে Send চাপতে বলুন"
        else "অন্য ফোনেও My Share খোলা আছে কিনা দেখুন"
        tNote?.text = lastMessage
    }

    private fun isReady() = if (useDirect) dataOut != null else endpoint != null

    private fun refreshHome() {
        homeTitle?.text = if (isReady()) "সংযোগ আছে ✅" else "শেয়ার করতে প্রস্তুত"
        homeSub?.text = if (lastMessage.isNotEmpty()) lastMessage
        else (if (useDirect) "Wi-Fi Direct (দ্রুত)" else "Nearby") + " • সেভ হবে: Download/$folderName"
    }

    // ---------- Home ----------

    private fun bigButton(glyph: String, label: String, light: Boolean, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = if (light) gradient("#8BE79A", "#1FA64F", 28)
            else solid("#0E5C30", 28, "#5FD08A", 2)
            elevation = dp(6).toFloat()
            addView(tv(glyph, 44f, "#FFFFFF", true).apply { gravity = Gravity.CENTER })
            addView(tv(label, 24f, "#FFFFFF", true).apply { gravity = Gravity.CENTER })
            setOnClickListener { action() }
        }

    private fun nav(active: Int): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EAF7EC"))
                val r = dp(26).toFloat()
                setCornerRadii(floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f))
            }
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        val tabs = listOf(Triple("🏠", "Home", 0), Triple("🕘", "History", 1), Triple("ℹ", "About", 2))
        for ((glyph, label, i) in tabs) {
            val on = i == active
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(tv(glyph, 22f, "#14532D").apply { gravity = Gravity.CENTER })
                addView(tv(label, 13f, if (on) "#14532D" else "#6B8F77", on).apply { gravity = Gravity.CENTER })
                setOnClickListener {
                    when (i) {
                        0 -> showHome()
                        1 -> showHistory()
                        else -> showAbout()
                    }
                }
            }
            row.addView(item, lp(0, -2, 1f))
        }
        return row
    }

    private fun shell(active: Int, content: View): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sv = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        col.addView(sv, lp(-1, 0, 1f))
        col.addView(nav(active), lp(-1, -2))
        return col
    }

    private fun showHome() {
        clearRefs()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(12))
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv("📲", 26f, "#FFFFFF").apply {
            gravity = Gravity.CENTER
            background = solid("#33FFFFFF", 16)
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        })
        head.addView(tv(appTitle, 28f, "#FFFFFF", true).apply { setPadding(dp(12), 0, 0, 0) }, lp(0, -2, 1f))
        head.addView(iconButton("📡") { scanDevices() })
        head.addView(iconButton("⚙") { openSettings() })
        content.addView(head)

        content.addView(
            tv("──  মুহূর্তে ফাইল শেয়ার  ──", 16f, "#D9F7E0").apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(14))
            }
        )

        val row = LinearLayout(this)
        row.addView(bigButton("➤", "Send", true) { openSelect() }, lp(0, dp(150), 1f).apply { rightMargin = dp(8) })
        row.addView(
            bigButton("⬇", "Receive", false) { role = 2; withPermissions { receive() } },
            lp(0, dp(150), 1f).apply { leftMargin = dp(8) }
        )
        content.addView(row)

        val titleView = tv("", 18f, "#14532D", true)
        val subView = tv("", 14f, "#37674A")
        homeTitle = titleView
        homeSub = subView
        val tick = tv("✔", 18f, "#FFFFFF", true).apply {
            gravity = Gravity.CENTER
            background = solid("#22C55E", 20)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
            addView(titleView)
            addView(subView)
        }
        val card = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = solid("#EAF7EC", 24)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(tick)
            addView(textCol, lp(0, -2, 1f))
            addView(tv("📶", 24f, "#14532D"))
        }
        content.addView(card, lp(-1, -2).apply { topMargin = dp(16) })

        val art = FrameLayout(this)
        art.addView(
            tv("📱", 80f, "#FFFFFF"),
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START).apply { leftMargin = dp(36) }
        )
        art.addView(
            tv("📱", 80f, "#FFFFFF"),
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END).apply { rightMargin = dp(36) }
        )
        val swap = tv("⇄", 44f, "#FFFFFF", true)
        art.addView(swap, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        pulse(swap)
        val floats = listOf(
            "🖼" to (Gravity.TOP or Gravity.START),
            "▶️" to (Gravity.TOP or Gravity.CENTER_HORIZONTAL),
            "📄" to (Gravity.TOP or Gravity.END),
            "🎵" to (Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        )
        floats.forEachIndexed { i, p ->
            val v = tv(p.first, 26f, "#FFFFFF")
            art.addView(v, FrameLayout.LayoutParams(-2, -2, p.second).apply {
                setMargins(dp(60), dp(4), dp(60), dp(4))
            })
            bob(v, i * 300L)
        }
        content.addView(art, lp(-1, dp(170)).apply { topMargin = dp(10) })

        content.addView(
            tv("⚡  দ্রুত  •  সহজ  •  ইন্টারনেট ছাড়া", 15f, "#FFFFFF", true).apply {
                gravity = Gravity.CENTER
                background = solid("#0E5C30", 26, "#5FD08A", 1)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            },
            lp(-1, -2).apply { topMargin = dp(10); bottomMargin = dp(14) }
        )

        setScreen("home", shell(0, content))
        applyStatus()
    }

    // ---------- History ও About ----------

    private fun addHistory(name: String, size: Long, sent: Boolean) {
        synchronized(prefs) {
            try {
                val old = JSONArray(prefs.getString("history", "[]"))
                val out = JSONArray()
                out.put(
                    JSONObject().put("n", name).put("s", size)
                        .put("t", System.currentTimeMillis()).put("d", if (sent) 1 else 0)
                )
                for (i in 0 until minOf(old.length(), 99)) out.put(old.get(i))
                prefs.edit().putString("history", out.toString()).apply()
            } catch (e: Exception) {
            }
        }
    }

    private fun showHistory() {
        clearRefs()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(12))
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv("History", 26f, "#FFFFFF", true), lp(0, -2, 1f))
        head.addView(iconButton("🗑") {
            prefs.edit().remove("history").apply()
            showHistory()
        })
        content.addView(head)
        val arr = try {
            JSONArray(prefs.getString("history", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        if (arr.length() == 0) {
            content.addView(
                tv("এখনো কিছু পাঠানো বা নেওয়া হয়নি", 16f, "#D9F7E0").apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(60), 0, 0)
                },
                lp(-1, -2)
            )
        }
        val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val sent = o.optInt("d") == 1
            val icon = tv(if (sent) "⬆" else "⬇", 18f, "#FFFFFF", true).apply {
                gravity = Gravity.CENTER
                background = solid(if (sent) "#1B8F4C" else "#2E7D9B", 20)
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
                addView(tv(o.optString("n"), 15f, "#14532D", true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(
                    tv(
                        sizeText(o.optLong("s")) + " • " + fmt.format(Date(o.optLong("t"))) +
                            (if (sent) " • পাঠানো" else " • পাওয়া"),
                        12f, "#37674A"
                    )
                )
            }
            val rowView = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = solid("#EAF7EC", 18)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                addView(icon)
                addView(col, lp(0, -2, 1f))
            }
            content.addView(rowView, lp(-1, -2).apply { topMargin = dp(10) })
        }
        setScreen("history", shell(1, content))
    }

    private fun showAbout() {
        clearRefs()
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(12))
        }
        content.addView(tv("About", 26f, "#FFFFFF", true))
        val lines = listOf(
            "ইন্টারনেট বা রাউটার ছাড়াই এক ফোন থেকে আরেক ফোনে ফাইল পাঠান।",
            "• Wi-Fi Direct মোড: দ্রুত। মাঝপথে থামলে বাকি অংশ থেকে চালু হয়।",
            "• Nearby মোড: সহজ, তবে Google Play Services লাগে।",
            "• পাওয়া সব ফাইল সেভ হয়: Download/$folderName",
            "• দুই ফোনেই একই মোড ও একই ভার্সন রাখুন।"
        )
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = solid("#EAF7EC", 24)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            addView(tv(appTitle, 22f, "#14532D", true))
            addView(tv("সংস্করণ $version", 14f, "#37674A").apply { setPadding(0, 0, 0, dp(8)) })
            for (l in lines) addView(tv(l, 15f, "#1B4332").apply { setPadding(0, dp(6), 0, 0) })
        }
        content.addView(card, lp(-1, -2).apply { topMargin = dp(14) })
        setScreen("about", shell(2, content))
    }

    // ---------- Radar ----------

    private fun showRadar() {
        clearRefs()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(10), dp(20), dp(20))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(iconButton("←") { cancelAll() })
        top.addView(tv(appTitle, 20f, "#FFFFFF", true).apply { setPadding(dp(12), 0, 0, 0) }, lp(0, -2, 1f))
        col.addView(top, lp(-1, -2))

        val radar = FrameLayout(this)
        radar.addView(RadarView(this), FrameLayout.LayoutParams(-1, -1))
        radar.addView(
            tv("📱", 34f, "#FFFFFF").apply {
                gravity = Gravity.CENTER
                background = solid("#0E5C30", 36, "#69F0AE", 2)
            },
            FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER)
        )
        col.addView(radar, lp(dp(280), dp(280)).apply { topMargin = dp(16) })
        col.addView(
            tv(
                if (role == 2) "প্রেরকের জন্য অপেক্ষা করছি…" else "আশেপাশের ফোন খোঁজা হচ্ছে…",
                22f, "#FFFFFF", true
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(14), 0, dp(6))
            },
            lp(-1, -2)
        )
        val sub = tv("", 15f, "#D9F7E0").apply { gravity = Gravity.CENTER }
        radarSub = sub
        col.addView(sub, lp(-1, -2))
        if (role == 2) {
            col.addView(
                tv("আপনার ফোনের নাম: ${deviceName()}", 14f, "#B9F6CA").apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                },
                lp(-1, -2)
            )
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        peersBox = box
        col.addView(ScrollView(this).apply { addView(box) }, lp(-1, 0, 1f))
        col.addView(
            pill("✖  Cancel", "#1B7A43", "#0E5C30") { cancelAll() },
            lp(-1, -2).apply { topMargin = dp(10) }
        )
        setScreen("radar", col)
        applyStatus()
    }

    private fun cancelAll() {
        fullReset()
        role = 0
        lastMessage = ""
        showHome()
    }

    private fun confirmCancel() {
        AlertDialog.Builder(this)
            .setTitle("সংযোগ বন্ধ করবেন?")
            .setMessage("চলমান ট্রান্সফার থেমে যাবে। Wi-Fi Direct মোডে আবার পাঠালে বাকি অংশ থেকে চলবে।")
            .setPositiveButton("বন্ধ করুন") { _, _ ->
                cancelAll()
                show("সংযোগ বন্ধ করা হয়েছে")
            }
            .setNegativeButton("না", null)
            .show()
    }

    // ---------- ট্রান্সফার স্ক্রিন ----------

    private fun beginTransfer(sending: Boolean) {
        clearRefs()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(16))
        }
        val titleView = tv(if (sending) "পাঠানো হচ্ছে…" else "অপেক্ষা করছি…", 20f, "#FFFFFF", true)
            .apply { setPadding(dp(12), 0, 0, 0) }
        tTitle = titleView
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(iconButton("←") { showHome() })
        top.addView(titleView, lp(0, -2, 1f))
        top.addView(iconButton("✖") { confirmCancel() })
        col.addView(top, lp(-1, -2))

        val files = tv("—", 22f, "#14532D", true)
        val size = tv("", 15f, "#37674A")
        val speed = tv("0.0 MB/s", 22f, "#14532D", true)
        val doneView = tv("", 14f, "#37674A")
        val leftView = tv("", 14f, "#37674A")
        val nameView = tv("", 13f, "#37674A").apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
        }
        val bar = Bar(this)
        tFiles = files; tSize = size; tSpeed = speed
        tDone = doneView; tLeft = leftView; tName = nameView; tBar = bar

        val left = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(tv("📚", 38f, "#14532D"))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
                addView(files)
                addView(size)
            })
        }
        val right = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(tv("⏱", 30f, "#14532D"))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
                addView(speed)
            })
        }
        val stats = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        stats.addView(left, lp(0, -2, 1f))
        stats.addView(View(this).apply { setBackgroundColor(Color.parseColor("#C8E6C9")) }, lp(dp(1), dp(46)))
        stats.addView(right, lp(0, -2, 1f))

        val counts = LinearLayout(this).apply {
            setPadding(0, dp(8), 0, 0)
            addView(doneView, lp(0, -2, 1f))
            addView(leftView)
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = solid("#F1FAF2", 26)
            setPadding(dp(18), dp(18), dp(18), dp(16))
            addView(stats)
            addView(bar, LinearLayout.LayoutParams(-1, dp(12)).apply { topMargin = dp(18) })
            addView(counts)
            addView(nameView)
        }
        col.addView(card, lp(-1, -2).apply { topMargin = dp(14) })

        val art = FrameLayout(this)
        art.addView(
            tv("📱", 56f, "#FFFFFF"),
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START).apply { leftMargin = dp(30) }
        )
        art.addView(
            tv("📱", 56f, "#FFFFFF"),
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END).apply { rightMargin = dp(30) }
        )
        val dots = tv("•  •  •   ⇄   •  •  •", 20f, "#B9F6CA", true)
        art.addView(dots, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        loop(dots, ObjectAnimator.ofFloat(dots, "alpha", 0.35f, 1f).setDuration(700))
        col.addView(art, lp(-1, dp(100)).apply { topMargin = dp(12) })

        val note = tv("", 15f, "#D9F7E0").apply { gravity = Gravity.CENTER }
        tNote = note
        col.addView(note, lp(-1, -2).apply { topMargin = dp(6) })
        col.addView(View(this), lp(-1, 0, 1f))

        val buttons = LinearLayout(this)
        buttons.addView(
            pill("🏠  Home", "#1B7A43", "#0E5C30") { showHome() },
            lp(0, -2, 1f).apply { rightMargin = dp(6) }
        )
        buttons.addView(
            pill("✖  বন্ধ করুন", "#2E7D5B", "#0E5C30") { confirmCancel() },
            lp(0, -2, 1f).apply { leftMargin = dp(6) }
        )
        col.addView(buttons, lp(-1, -2))
        setScreen("transfer", col)
        applyStatus()
    }

    private fun updateTransfer(sending: Boolean, files: String, total: Long, done: Long, speed: Double, name: String) {
        runOnUiThread {
            tFiles?.text = files
            tSize?.text = sizeText(total)
            tSpeed?.text = "%.1f MB/s".format(speed)
            tBar?.value = if (total > 0) done.toFloat() / total else 0f
            tDone?.text = "${sizeText(done)} / ${sizeText(total)}"
            val left = if (speed > 0.05 && total > done) ((total - done) / 1048576.0 / speed).toLong() else 0L
            tLeft?.text = if (left > 0) "~" + secText(left) else ""
            tName?.text = name
            tTitle?.text = if (total > 0 && done >= total) "✅ সম্পন্ন"
            else if (sending) "পাঠানো হচ্ছে…" else "গ্রহণ করা হচ্ছে…"
        }
    }

    // ---------- সেটিংস ----------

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
                    role = 0
                    show("মোড বদলানো হয়েছে। এবার Send বা Receive চাপুন।")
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
                buildSelect()
            } else {
                Toast.makeText(this, "ফাইল দেখার অনুমতি Allow করুন", Toast.LENGTH_LONG).show()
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

    // ---------- রিসেট ও শুরু ----------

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
        peersBox?.removeAllViews()
        val m = p2p
        val c = channel
        if (m != null && c != null) {
            try { m.stopPeerDiscovery(c, null) } catch (e: Exception) {}
            try { m.cancelConnect(c, null) } catch (e: Exception) {}
        }
        linkLost(false)
    }

    private fun receive() {
        if (!locationReady()) return
        role = 2
        fullReset()
        lastMessage = ""
        showRadar()
        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            host.postDelayed({ if (role == 2) directWait() }, 800)
        } else nearbyReceive()
    }

    private fun discover() {
        if (!locationReady()) return
        fullReset()
        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            host.postDelayed({ if (role == 1 || role == 3) directSearch() }, 800)
        } else nearbyDiscover()
    }

    private fun scanDevices() {
        role = 3
        lastMessage = ""
        withPermissions {
            showRadar()
            discover()
        }
    }

    private fun startSending() {
        if (picked.isEmpty()) {
            Toast.makeText(this, "আগে কিছু বাছাই করুন", Toast.LENGTH_SHORT).show()
            return
        }
        items = picked.values.toList()
        role = 1
        if (isReady()) sendFile() else withPermissions {
            lastMessage = ""
            showRadar()
            discover()
        }
    }

    private fun onConnected() {
        searching = false
        peersBox?.removeAllViews()
        when {
            role == 1 && items.isNotEmpty() -> sendFile()
            role == 2 -> {
                beginTransfer(false)
                show("সংযোগ হয়েছে ✅ প্রেরকের ফাইলের অপেক্ষা করছি...")
            }
            else -> {
                lastMessage = ""
                showHome()
                show("সংযোগ হয়েছে ✅ এবার Send চাপুন")
            }
        }
    }

    private fun sendFile() {
        val list = items
        if (list.isEmpty()) return show("আগে ফাইল বাছাই করুন")
        if (useDirect) {
            sendDirect(list)
            return
        }
        if (endpoint == null) return show("আগে সংযোগ করুন")
        beginTransfer(true)
        nearbyQueue = list.toMutableList()
        nearbyTotal = list.size
        nearbyTotalBytes = list.sumOf { maxOf(it.size, 0L) }
        nearbyDoneBytes = 0L
        nearbyDone = 0
        sendNextNearby()
    }

    // ---------- ফাইল বাছাই (অ্যাপের ভেতরে) ----------

    private fun openSelect() {
        val need = mediaPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (need.isEmpty()) buildSelect() else requestPermissions(need.toTypedArray(), 3)
    }

    private fun dateText(ms: Long): String =
        if (ms <= 0) "" else SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(ms))

    private fun subtitleOf(size: Long, modified: Long): String {
        val date = dateText(modified)
        return if (date.isEmpty()) sizeText(size) else "${sizeText(size)} • $date"
    }

    private fun loadCategory(kind: Int): List<Entry> = when (kind) {
        0 -> queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 0)
        1 -> queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 1)
        2 -> queryMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 2)
        3 -> queryFiles(true)
        4 -> queryApps()
        else -> queryFiles(false)
    }

    private fun queryMedia(collection: Uri, kind: Int): List<Entry> {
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
                    val id = c.getLong(idIdx)
                    val uri = ContentUris.withAppendedId(collection, id)
                    out += Entry(Item(uri, safeName(name), size, modified), subtitleOf(size, modified), kind, id)
                }
            }
        }
        return out
    }

    private val docExts = listOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv",
        "rtf", "odt", "ods", "odp", "epub", "zip", "rar", "7z"
    )

    @Suppress("DEPRECATION")
    private fun queryFiles(docs: Boolean): List<Entry> {
        val out = ArrayList<Entry>()
        val nameColumn = MediaStore.MediaColumns.DISPLAY_NAME
        val likes = docExts.joinToString(" OR ") { "LOWER($nameColumn) LIKE ?" }
        val args = docExts.map { "%.$it" }.toTypedArray()
        val sizeOk = MediaStore.MediaColumns.SIZE + " > 0"
        val where = if (docs) "($likes) AND $sizeOk"
        else MediaStore.Files.FileColumns.MEDIA_TYPE + " = 0 AND NOT ($likes) AND $sizeOk"
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA
        )
        val kind = if (docs) 3 else 5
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
                if (!docs && out.size >= 500) break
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
                    out += Entry(Item(uri, safeName(name), size, modified), subtitleOf(size, modified), kind)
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
            out += Entry(
                Item(Uri.fromFile(file), safeName(appName) + ".apk", size, modified),
                subtitle, 4, -1L, info.packageName
            )
        }
        return out.sortedBy { it.item.name.lowercase() }
    }

    @Suppress("DEPRECATION")
    private fun loadThumb(e: Entry): Bitmap? {
        val key = e.item.uri.toString()
        thumbs.get(key)?.let { return it }
        var bmp: Bitmap? = null
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                bmp = contentResolver.loadThumbnail(e.item.uri, Size(240, 240), null)
            } else if (e.kind == 0) {
                bmp = MediaStore.Images.Thumbnails.getThumbnail(
                    contentResolver, e.mediaId, MediaStore.Images.Thumbnails.MINI_KIND, null
                )
            } else if (e.kind == 1) {
                bmp = MediaStore.Video.Thumbnails.getThumbnail(
                    contentResolver, e.mediaId, MediaStore.Video.Thumbnails.MINI_KIND, null
                )
            }
        } catch (x: Exception) {
        }
        if (bmp != null) thumbs.put(key, bmp)
        return bmp
    }

    private fun docColor(ext: String): String = when (ext) {
        "PDF" -> "#FFCDD2"
        "DOC", "DOCX", "TXT", "RTF", "ODT" -> "#BBDEFB"
        "XLS", "XLSX", "CSV", "ODS" -> "#C8E6C9"
        "PPT", "PPTX", "ODP" -> "#FFE0B2"
        "ZIP", "RAR", "7Z" -> "#FFF9C4"
        else -> "#E0E0E0"
    }

    private fun glyphFor(e: Entry): String = when (e.kind) {
        0 -> "🖼"
        1 -> "🎬"
        2 -> "🎵"
        3 -> "📄"
        4 -> "🤖"
        else -> "📁"
    }

    private fun makeCell(): Cell {
        val root = Square(this)
        val tile = FrameLayout(this)
        tile.clipToOutline = true
        tile.outlineProvider = ViewOutlineProvider.BACKGROUND
        val img = ImageView(this)
        val glyph = tv("", 30f, "#263238", true).apply { gravity = Gravity.CENTER }
        val label = tv("", 10f, "#FFFFFF").apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(2), dp(4), dp(2))
            background = ColorDrawable(Color.parseColor("#99000000"))
        }
        val badge = tv("✓", 13f, "#FFFFFF", true).apply {
            gravity = Gravity.CENTER
            background = solid("#22C55E", 11)
        }
        tile.addView(img, FrameLayout.LayoutParams(-1, -1))
        tile.addView(glyph, FrameLayout.LayoutParams(-1, -1))
        tile.addView(label, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        tile.addView(
            badge,
            FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(5)
                rightMargin = dp(5)
            }
        )
        root.addView(tile, FrameLayout.LayoutParams(-1, -1))
        val cell = Cell(root, tile, img, glyph, label, badge)
        root.tag = cell
        return cell
    }

    private fun bindCell(cell: Cell, e: Entry, selected: Boolean) {
        val key = e.item.uri.toString()
        val ext = e.item.name.substringAfterLast('.', "").uppercase()
        val base = when (e.kind) {
            0, 1 -> "#CFD8DC"
            2 -> "#F8BBD0"
            3 -> docColor(ext)
            4 -> "#E8F5E9"
            else -> "#ECEFF1"
        }
        cell.tile.background = solid(base, 14, if (selected) "#22C55E" else null, if (selected) 3 else 0)
        cell.badge.visibility = if (selected) View.VISIBLE else View.GONE
        cell.img.tag = key
        cell.img.setImageDrawable(null)
        cell.img.setPadding(0, 0, 0, 0)
        cell.img.scaleType = ImageView.ScaleType.CENTER_CROP
        cell.img.visibility = View.GONE
        cell.glyph.visibility = View.GONE
        cell.glyph.setTextColor(Color.parseColor("#263238"))
        cell.glyph.textSize = 30f
        cell.label.visibility = View.VISIBLE
        cell.label.text = e.item.name
        when (e.kind) {
            0, 1 -> {
                cell.img.visibility = View.VISIBLE
                cell.label.visibility = View.GONE
                if (e.kind == 1) {
                    cell.glyph.visibility = View.VISIBLE
                    cell.glyph.text = "▶"
                    cell.glyph.setTextColor(Color.WHITE)
                }
                val cached = thumbs.get(key)
                if (cached != null) {
                    cell.img.setImageBitmap(cached)
                } else {
                    pool.execute {
                        val b = loadThumb(e)
                        if (b != null) {
                            runOnUiThread { if (cell.img.tag == key) cell.img.setImageBitmap(b) }
                        }
                    }
                }
            }
            2 -> {
                cell.glyph.visibility = View.VISIBLE
                cell.glyph.text = "🎵"
            }
            3 -> {
                cell.glyph.visibility = View.VISIBLE
                cell.glyph.text = ext.take(4).ifEmpty { "FILE" }
                cell.glyph.textSize = 18f
            }
            4 -> {
                cell.img.visibility = View.VISIBLE
                cell.img.scaleType = ImageView.ScaleType.FIT_CENTER
                cell.img.setPadding(dp(18), dp(10), dp(18), dp(26))
                try {
                    cell.img.setImageDrawable(packageManager.getApplicationIcon(e.pkg ?: ""))
                } catch (x: Exception) {
                }
            }
            else -> {
                cell.glyph.visibility = View.VISIBLE
                cell.glyph.text = "📁"
            }
        }
    }

    private fun flyToSend(from: View, bmp: Bitmap?, glyph: String, target: View) {
        val a = IntArray(2)
        val o = IntArray(2)
        val t = IntArray(2)
        from.getLocationInWindow(a)
        overlay.getLocationInWindow(o)
        target.getLocationInWindow(t)
        val size = from.width
        if (size <= 0) return
        val chip: View = if (bmp != null) {
            ImageView(this).apply {
                setImageBitmap(bmp)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = solid("#C8E6C9", 14)
                clipToOutline = true
                outlineProvider = ViewOutlineProvider.BACKGROUND
            }
        } else {
            tv(glyph, 26f, "#14532D").apply {
                gravity = Gravity.CENTER
                background = solid("#C8E6C9", 14)
            }
        }
        val params = FrameLayout.LayoutParams(size, size)
        params.leftMargin = a[0] - o[0]
        params.topMargin = a[1] - o[1]
        overlay.addView(chip, params)
        val dx = (t[0] + target.width / 2f) - (a[0] + size / 2f)
        val dy = (t[1] + target.height / 2f) - (a[1] + size / 2f)
        chip.animate()
            .translationX(dx).translationY(dy)
            .scaleX(0.18f).scaleY(0.18f).alpha(0.7f)
            .setDuration(450)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                overlay.removeView(chip)
                target.animate().scaleX(1.07f).scaleY(1.07f).setDuration(100).withEndAction {
                    target.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                }.start()
            }
            .start()
    }

    private fun buildSelect() {
        clearRefs()
        picked.clear()
        for (x in items) picked[x.uri.toString()] = x
        var tab = 0
        var generation = 0
        var entries: List<Entry> = emptyList()
        val kinds = intArrayOf(0, 1, 3, 2, 4, 5)
        val catNames = arrayOf("ছবি", "ভিডিও", "অডিও", "ডকুমেন্ট", "অ্যাপ", "অন্যান্য")
        val catGlyphs = arrayOf("🖼", "▶", "🎵", "📄", "🤖", "•••")
        val catColors = arrayOf("#2196F3", "#FF7043", "#EC407A", "#1E88E5", "#43A047", "#78909C")

        val summary = tv("", 13f, "#D9F7E0")
        val countBadge = tv("0", 14f, "#14532D", true).apply {
            gravity = Gravity.CENTER
            background = solid("#FFFFFF", 14)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { leftMargin = dp(10) }
        }
        val sendBtn = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = gradient("#7BE08A", "#1FA64F", 30)
            setPadding(dp(20), dp(16), dp(20), dp(16))
            elevation = dp(6).toFloat()
            addView(tv("➤  Send", 20f, "#FFFFFF", true))
            addView(countBadge)
            setOnClickListener { startSending() }
        }

        val grid = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = dp(6)
            verticalSpacing = dp(6)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = ColorDrawable(Color.TRANSPARENT)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
        val adapter = object : BaseAdapter() {
            override fun getCount() = entries.size
            override fun getItem(position: Int): Any = entries[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val cell = (convertView?.tag as? Cell) ?: makeCell()
                val e = entries[position]
                bindCell(cell, e, picked.containsKey(e.item.uri.toString()))
                return cell.root
            }
        }
        grid.adapter = adapter

        val message = tv("", 16f, "#37674A").apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(12))
        }
        val permButton = pill("🔓  সব ফাইলের অনুমতি দিন", "#2EAF5E", "#1B8F4C") { openAllFilesSettings() }
        val emptyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(message, LinearLayout.LayoutParams(-1, -2))
            addView(permButton, LinearLayout.LayoutParams(-1, -2).apply {
                leftMargin = dp(24)
                rightMargin = dp(24)
            })
        }
        val frame = FrameLayout(this).apply {
            addView(grid, FrameLayout.LayoutParams(-1, -1))
            addView(emptyBox, FrameLayout.LayoutParams(-1, -1))
        }

        fun updateCount() {
            countBadge.text = picked.size.toString()
            sendBtn.alpha = if (picked.isEmpty()) 0.55f else 1f
            val total = picked.values.sumOf { maxOf(it.size, 0L) }
            summary.text = "নির্বাচিত: ${picked.size} টি (${sizeText(total)})"
        }

        fun load() {
            generation++
            val mine = generation
            val which = tab
            entries = emptyList()
            adapter.notifyDataSetChanged()
            grid.visibility = View.GONE
            emptyBox.visibility = View.VISIBLE
            permButton.visibility = View.GONE
            message.text = "লোড হচ্ছে..."
            val needAll = (which == 3 || which == 5) && Build.VERSION.SDK_INT >= 30 &&
                !Environment.isExternalStorageManager()
            if (needAll) {
                message.text = "এই ট্যাবের ফাইল দেখতে 'সব ফাইলের অনুমতি' লাগবে। নিচের বাটন চেপে অনুমতি দিয়ে ফিরে আসুন।"
                permButton.visibility = View.VISIBLE
                return
            }
            pool.execute {
                val result = try {
                    loadCategory(which)
                } catch (e: Exception) {
                    emptyList<Entry>()
                }
                runOnUiThread {
                    if (mine == generation && screen == "select") {
                        entries = result
                        adapter.notifyDataSetChanged()
                        if (result.isEmpty()) {
                            message.text = "কিছু পাওয়া যায়নি। না পেলে উপরের 🗂 বাটন ব্যবহার করুন।"
                        } else {
                            grid.visibility = View.VISIBLE
                            emptyBox.visibility = View.GONE
                        }
                    }
                }
            }
        }

        fun toggleAll() {
            val keys = entries.map { it.item.uri.toString() }
            val allOn = keys.isNotEmpty() && keys.all { picked.containsKey(it) }
            if (allOn) {
                for (k in keys) picked.remove(k)
            } else {
                for (e in entries) picked[e.item.uri.toString()] = e.item
            }
            adapter.notifyDataSetChanged()
            updateCount()
        }

        val chipViews = ArrayList<LinearLayout>()
        val chipRow = LinearLayout(this).apply { setPadding(dp(2), dp(2), dp(2), dp(8)) }
        fun styleChips() {
            chipViews.forEachIndexed { i, v ->
                v.background = if (kinds[i] == tab) solid("#BFE8C7", 18) else null
            }
        }
        for (kind in kinds) {
            val circle = tv(catGlyphs[kind], 18f, "#FFFFFF", true).apply {
                gravity = Gravity.CENTER
                background = solid(catColors[kind], 22)
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            }
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                addView(circle)
                addView(tv(catNames[kind], 12f, "#14532D").apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(3), 0, 0)
                })
                setOnClickListener {
                    tab = kind
                    styleChips()
                    load()
                }
            }
            chipViews += chip
            chipRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(2) })
        }

        grid.setOnItemClickListener { _, view, position, _ ->
            if (position >= entries.size) return@setOnItemClickListener
            val e = entries[position]
            val key = e.item.uri.toString()
            if (picked.containsKey(key)) {
                picked.remove(key)
            } else {
                picked[key] = e.item
                flyToSend(view, thumbs.get(key), glyphFor(e), sendBtn)
            }
            adapter.notifyDataSetChanged()
            updateCount()
        }

        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(tv("ফাইল বাছাই করুন", 20f, "#FFFFFF", true))
            addView(summary)
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(10))
            addView(iconButton("←") { showHome() })
            addView(titleBox, lp(0, -2, 1f))
            addView(iconButton("☑") { toggleAll() })
            addView(iconButton("🗂") { pickFile() })
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = solid("#EAF7EC", 26)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addView(HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
            })
            addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar)
            addView(panel, LinearLayout.LayoutParams(-1, 0, 1f).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
            })
            addView(sendBtn, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(24), dp(12), dp(24), dp(16))
            })
        }

        selectRefresh = {
            adapter.notifyDataSetChanged()
            updateCount()
        }
        selectReload = { load() }
        setScreen("select", root)
        styleChips()
        updateCount()
        load()
    }

    // ---------- সিস্টেম ফাইল-পিকার (অন্য জায়গার ফাইলের জন্য) ----------

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(intent, 2)
    }

    @Suppress("OVERRIDE_DEPRECATION")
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
        for (u in uris) picked[u.toString()] = Item(u, fileName(u), fileSize(u), fileModified(u))
        selectRefresh?.invoke()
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
        } catch (e: Exception) {
        }
        return "file_${System.currentTimeMillis()}"
    }

    private fun fileSize(uri: Uri): Long {
        try {
            contentResolver.query(uri, null, null, null, null)?.use {
                val column = it.getColumnIndex(OpenableColumns.SIZE)
                if (column >= 0 && it.moveToFirst() && !it.isNull(column)) return it.getLong(column)
            }
        } catch (e: Exception) {
        }
        return -1L
    }

    private fun fileModified(uri: Uri): Long {
        try {
            contentResolver.query(uri, null, null, null, null)?.use {
                val column = it.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                if (column >= 0 && it.moveToFirst() && !it.isNull(column)) return it.getLong(column)
            }
        } catch (e: Exception) {
        }
        return 0L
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
        } catch (e: Exception) {
        }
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

    private fun sendFailed(message: String) {
        sendingId = null
        show(message)
    }

    private fun sendNextNearby() {
        val target = endpoint ?: return sendFailed("সংযোগ নেই")
        val item = nearbyQueue.firstOrNull()
        if (item == null) {
            sendingId = null
            updateTransfer(
                true, fmtFiles(nearbyTotal), nearbyTotalBytes, nearbyTotalBytes, nearbyLastSpeed, ""
            )
            show("সব ফাইল পাঠানো হয়েছে ✅ ($nearbyDone টি)")
            return
        }
        try {
            val pfd = contentResolver.openFileDescriptor(item.uri, "r")
                ?: return sendFailed("ফাইল খোলা যায়নি: ${item.name}")
            val payload = Payload.fromFile(pfd)
            sendingId = payload.id
            show("পাঠানো শুরু হচ্ছে... (${nearbyDone + 1}/$nearbyTotal)")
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
                if (screen != "transfer") beginTransfer(false)
                show("ফাইল আসছে...")
            }
        }

        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {
            val fileId = update.payloadId
            val sending = fileId == sendingId
            if (!sending && fileId !in incoming) return
            val now = SystemClock.elapsedRealtime()
            val start = startTimes.getOrPut(fileId) { now }
            val seconds = maxOf((now - start) / 1000.0, 0.5)
            val moved = update.bytesTransferred
            val speed = moved / 1048576.0 / seconds
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> {
                    if (sending) {
                        val current = nearbyQueue.firstOrNull()?.name ?: ""
                        updateTransfer(
                            true, fmtFiles(nearbyTotal), nearbyTotalBytes, nearbyDoneBytes + moved,
                            speed, "(${nearbyDone + 1}/$nearbyTotal) $current"
                        )
                    } else {
                        updateTransfer(false, "1 ফাইল", update.totalBytes, moved, speed, names[fileId] ?: "")
                    }
                }
                PayloadTransferUpdate.Status.SUCCESS -> {
                    startTimes.remove(fileId)
                    if (sending) {
                        val finished = nearbyQueue.firstOrNull()
                        if (finished != null) {
                            nearbyQueue.removeAt(0)
                            items = items - finished
                            nearbyDoneBytes += maxOf(finished.size, 0L)
                            addHistory(finished.name, finished.size, true)
                        }
                        nearbyDone++
                        nearbyLastSpeed = speed
                        sendingId = null
                        sendNextNearby()
                    } else {
                        done += fileId
                        saveIfReady(fileId)
                    }
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> {
                    startTimes.remove(fileId)
                    if (sending) sendFailed("পাঠানো ব্যর্থ")
                    else show("গ্রহণ ব্যর্থ")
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
                onConnected()
            } else show("সংযোগ হয়নি, আবার চেষ্টা করুন")
        }

        override fun onDisconnected(id: String) {
            endpoint = null
            sendingId = null
            show("সংযোগ বিচ্ছিন্ন")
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
        val payload = incoming[fileId] ?: return
        val source = payload.asFile()?.asUri() ?: return
        val size = payload.asFile()?.size ?: 0L
        done -= fileId
        incoming.remove(fileId)
        names.remove(fileId)
        Thread {
            try {
                val saved = saveToMyShare(name) { out ->
                    contentResolver.openInputStream(source)!!.use { it.copyTo(out, 256 * 1024) }
                }
                addHistory(saved, size, false)
                updateTransfer(false, "1 ফাইল", size, size, 0.0, saved)
                show("সেভ হয়েছে ✅ $folderName/$saved")
            } catch (e: Exception) {
                show("সেভ করা যায়নি: ${e.message}")
            }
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
            m.discoverPeers(c, listener("প্রেরকের জন্য অপেক্ষা করছি...\nঅন্য ফোনে Send চাপতে বলুন"))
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
        val box = peersBox ?: return
        box.removeAllViews()
        if (devices.isEmpty()) {
            show("ফোন খোঁজা হচ্ছে...")
            return
        }
        show("ফোন বেছে নিন:")
        for (d in devices) {
            val name = (d.deviceName ?: "").ifBlank { d.deviceAddress }
            val row = tv("📱  $name", 17f, "#14532D", true).apply {
                background = solid("#E8F5E9", 18)
                setPadding(dp(18), dp(16), dp(18), dp(16))
                setOnClickListener { connectTo(d) }
            }
            box.addView(row, lp(-1, -2).apply { topMargin = dp(10) })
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
                runOnUiThread { onConnected() }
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
        runOnUiThread { if (screen != "transfer") beginTransfer(false) }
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
                            val sec = maxOf((now - start) / 1000.0, 0.3)
                            updateTransfer(false, "1 ফাইল", size, got, (got - offset) / 1048576.0 / sec, name)
                        }
                    }
                }
            } catch (e: Exception) {
                failNote = "গ্রহণ অসম্পূর্ণ: ${sizeText(got)} / ${sizeText(size)} সংরক্ষিত আছে"
                throw e
            }
            runOnUiThread { show("$folderName ফোল্ডারে সেভ হচ্ছে...") }
            var saveOk = true
            var savedName = name
            var message: String
            try {
                savedName = saveToMyShare(name) { o ->
                    partial.inputStream().use { it.copyTo(o, 256 * 1024) }
                }
                partial.delete()
                message = "সেভ হয়েছে ✅ $folderName/$savedName"
            } catch (e: Exception) {
                saveOk = false
                message = "সেভ করা যায়নি: ${e.message}\nজায়গা খালি করে প্রেরককে আবার পাঠাতে বলুন"
            }
            synchronized(sendLock) {
                out.writeByte(2)
                out.writeByte(if (saveOk) 1 else 0)
                out.flush()
            }
            val secs = maxOf((SystemClock.elapsedRealtime() - start) / 1000.0, 0.001)
            val avg = (size - offset) / 1048576.0 / secs
            if (saveOk) addHistory(savedName, size, false)
            updateTransfer(false, "1 ফাইল", size, size, avg, savedName)
            show(message)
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
        beginTransfer(true)
        Thread {
            val total = list.size
            var bytes = 0L
            var completed = 0L
            val grand = list.sumOf { maxOf(it.size, 0L) }
            val begin = SystemClock.elapsedRealtime()
            var dirty = false
            try {
                for ((index, item) in list.withIndex()) {
                    val pfd = contentResolver.openFileDescriptor(item.uri, "r")
                        ?: throw IOException("ফাইল খোলা যায়নি: ${item.name}")
                    try {
                        var size = pfd.statSize
                        if (size < 0) size = item.size
                        if (size < 0) throw IOException("ফাইলের সাইজ জানা যায়নি: ${item.name}")
                        val overall = maxOf(grand, completed + size)
                        val offLatch = CountDownLatch(1)
                        val ackL = CountDownLatch(1)
                        offsetValue = 0L
                        ackOk = false
                        offsetLatch = offLatch
                        ackLatch = ackL
                        var sentFrom = 0L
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
                                        val sec = maxOf((now - begin) / 1000.0, 0.3)
                                        val speed = (bytes + (sent - offset)) / 1048576.0 / sec
                                        updateTransfer(
                                            true, fmtFiles(total), overall, completed + sent, speed,
                                            "(${index + 1}/$total) ${item.name}"
                                        )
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
                            throw IOException("প্রাপকের ফোনে সেভ হয়নি। জায়গা খালি করে আবার পাঠান")
                        }
                        bytes += size - sentFrom
                        completed += size
                        addHistory(item.name, size, true)
                    } finally {
                        try { pfd.close() } catch (e: Exception) {}
                    }
                    runOnUiThread {
                        items = items - item
                    }
                }
                val seconds = maxOf((SystemClock.elapsedRealtime() - begin) / 1000.0, 0.001)
                val speed = bytes / 1048576.0 / seconds
                val finalCompleted = completed
                updateTransfer(true, fmtFiles(total), finalCompleted, finalCompleted, speed, "")
                runOnUiThread {
                    sendingNow = false
                    show("সব ফাইল পাঠানো হয়েছে ✅ ($total টি) • গড় " + "%.1f MB/s".format(speed))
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
                }
            }
        }.start()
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
            tTitle?.text = "⚠ সংযোগ বিচ্ছিন্ন"
            show(if (failNote.isNotEmpty()) failNote + "\n" + resumeHint else "সংযোগ বিচ্ছিন্ন")
        }
        failNote = ""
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
        pool.shutdownNow()
        super.onDestroy()
    }
}
