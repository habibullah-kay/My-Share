
package com.habibitservice.myshare

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Camera
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Suppress("DEPRECATION")
class ScanActivity : Activity(), SurfaceHolder.Callback {

    private lateinit var root: FrameLayout
    private lateinit var surface: SurfaceView
    private var holder: SurfaceHolder? = null
    private var surfaceReady = false
    private var askedPermission = false
    private var camera: Camera? = null
    private var previewW = 0
    private var previewH = 0
    private var torchOn = false

    private val worker = Executors.newSingleThreadExecutor()
    private val reader = QRCodeReader()

    private val hints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
    )

    @Volatile private var busy = false
    @Volatile private var finished = false

    private var lastDecode = 0L
    private var resultText: String? = null
    private var errorText: String? = null

    private fun d(v: Int) =
        (v * resources.displayMetrics.density).toInt()

    private fun pill(
        label: String,
        color: String,
        action: () -> Unit
    ): TextView =
        TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(d(18), d(12), d(18), d(12))

            background = GradientDrawable().apply {
                setColor(Color.parseColor(color))
                cornerRadius = d(24).toFloat()
            }

            setOnClickListener { action() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        surface = SurfaceView(this)
        surface.holder.addCallback(this)

        root.addView(
            surface,
            FrameLayout.LayoutParams(-1, -1)
        )

        root.addView(
            FrameOverlay(this),
            FrameLayout.LayoutParams(-1, -1)
        )

        val title = TextView(this).apply {
            text = "Scan QR code"
            textSize = 22f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }

        root.addView(
            title,
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
                topMargin = d(48)
            }
        )

        val hint = TextView(this).apply {
            text = "Point the camera at the QR code shown on the receiving phone"
            textSize = 15f
            setTextColor(Color.parseColor("#D9F7E0"))
            gravity = Gravity.CENTER
            setPadding(d(24), 0, d(24), d(14))
        }

        val flash = pill("Flash: OFF", "#455A64") {}
        flash.setOnClickListener {
            toggleTorch(flash)
        }

        val cancel = pill("Cancel", "#C62828") {
            finished = true
            finish()
        }

        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
        }

        row.addView(
            flash,
            LinearLayout.LayoutParams(-2, -2).apply {
                rightMargin = d(10)
            }
        )

        row.addView(
            cancel,
            LinearLayout.LayoutParams(-2, -2).apply {
                leftMargin = d(10)
            }
        )

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL

            addView(
                hint,
                LinearLayout.LayoutParams(-1, -2)
            )

            addView(
                row,
                LinearLayout.LayoutParams(-2, -2)
            )
        }

        root.addView(
            bottom,
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                bottomMargin = d(40)
            }
        )

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        tryStart()
    }

    override fun onPause() {
        releaseCamera()
        super.onPause()
    }

    override fun surfaceCreated(h: SurfaceHolder) {
        holder = h
        surfaceReady = true
        tryStart()
    }

    override fun surfaceChanged(
        h: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int
    ) {}

    override fun surfaceDestroyed(h: SurfaceHolder) {
        surfaceReady = false
        releaseCamera()
    }

    private fun tryStart() {
        if (finished || !surfaceReady || camera != null) return

        if (
            checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            if (!askedPermission) {
                askedPermission = true
                requestPermissions(
                    arrayOf(Manifest.permission.CAMERA),
                    21
                )
            }
            return
        }

        openCamera()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode != 21) return

        if (
            grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            tryStart()
        } else {
            fail("Camera permission is needed to scan QR codes")
        }
    }

    private fun backCameraId(): Int {
        for (i in 0 until Camera.getNumberOfCameras()) {
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(i, info)

            if (
                info.facing ==
                Camera.CameraInfo.CAMERA_FACING_BACK
            ) return i
        }

        return 0
    }

    private fun pickSize(params: Camera.Parameters): Camera.Size {
        val dm = resources.displayMetrics
        val longSide =
            max(dm.widthPixels, dm.heightPixels).toDouble()
        val shortSide =
            min(dm.widthPixels, dm.heightPixels).toDouble()

        val target = longSide / shortSide

        var best: Camera.Size? = null
        var bestScore = Double.MAX_VALUE

        for (s in params.supportedPreviewSizes) {
            if (s.width > 1600 || s.width < 640) continue

            val ratio = s.width.toDouble() / s.height
            val score =
                abs(ratio - target) * 10 +
                abs(s.width - 1280) / 1280.0

            if (score < bestScore) {
                bestScore = score
                best = s
            }
        }

        return best ?: params.previewSize
    }

    private fun openCamera() {
        if (Camera.getNumberOfCameras() == 0) {
            fail("No camera found on this phone")
            return
        }

        try {
            val id = backCameraId()
            val cam = Camera.open(id)

            val info = Camera.CameraInfo()
            Camera.getCameraInfo(id, info)

            val params = cam.parameters
            val size = pickSize(params)

            params.setPreviewSize(size.width, size.height)
            params.previewFormat = ImageFormat.NV21

            if (
                params.supportedFocusModes?.contains(
                    Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                ) == true
            ) {
                params.focusMode =
                    Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            }

            cam.parameters = params

            val degrees = when (
                windowManager.defaultDisplay.rotation
            ) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }

            val display =
                (info.orientation - degrees + 360) % 360

            cam.setDisplayOrientation(display)
            cam.setPreviewDisplay(holder)
            cam.setPreviewCallback { data, _ ->
                onFrame(data)
            }

            cam.startPreview()

            camera = cam
            previewW = size.width
            previewH = size.height

            fit(display)

        } catch (e: Exception) {
            releaseCamera()
            fail("Camera could not be opened: ${e.message}")
        }
    }

    private fun fit(display: Int) {
        val swap = display == 90 || display == 270

        val vw = if (swap) previewH else previewW
        val vh = if (swap) previewW else previewH

        val cw = root.width
        val ch = root.height

        if (cw == 0 || ch == 0) {
            root.post { fit(display) }
            return
        }

        val scale = max(
            cw.toFloat() / vw,
            ch.toFloat() / vh
        )

        surface.layoutParams = FrameLayout.LayoutParams(
            (vw * scale).toInt(),
            (vh * scale).toInt(),
            Gravity.CENTER
        )
    }

    private fun onFrame(data: ByteArray?) {
        if (data == null || busy || finished) return

        val now = SystemClock.elapsedRealtime()

        if (now - lastDecode < 150) return

        lastDecode = now
        busy = true

        val w = previewW
        val h = previewH

        try {
            worker.execute {
                try {
                    if (w > 0 && h > 0 && data.size >= w * h) {
                        val source = PlanarYUVLuminanceSource(
                            data,
                            w,
                            h,
                            0,
                            0,
                            w,
                            h,
                            false
                        )

                        val bitmap = BinaryBitmap(
                            HybridBinarizer(source)
                        )

                        val text = reader.decode(
                            bitmap,
                            hints
                        ).text

                        if (!text.isNullOrEmpty()) {
                            runOnUiThread {
                                succeed(text)
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    reader.reset()
                    busy = false
                }
            }
        } catch (_: Exception) {
            busy = false
        }
    }

    private fun toggleTorch(button: TextView) {
        val cam = camera ?: return

        try {
            val params = cam.parameters
            val modes = params.supportedFlashModes

            if (
                modes == null ||
                !modes.contains(Camera.Parameters.FLASH_MODE_TORCH)
            ) {
                Toast.makeText(
                    this,
                    "Flash is not available",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }

            torchOn = !torchOn

            params.flashMode =
                if (torchOn) {
                    Camera.Parameters.FLASH_MODE_TORCH
                } else {
                    Camera.Parameters.FLASH_MODE_OFF
                }

            cam.parameters = params

            button.text =
                if (torchOn) "Flash: ON" else "Flash: OFF"

        } catch (_: Exception) {
        }
    }

    private fun releaseCamera() {
        val cam = camera ?: return
        camera = null

        try {
            cam.setPreviewCallback(null)
            cam.stopPreview()
        } catch (_: Exception) {
        }

        try {
            cam.release()
        } catch (_: Exception) {
        }

        torchOn = false
    }

    private fun succeed(text: String) {
        if (finished) return

        finished = true
        resultText = text
        finish()
    }

    private fun fail(message: String) {
        if (finished) return

        finished = true
        errorText = message
        finish()
    }

    override fun onDestroy() {
        releaseCamera()
        worker.shutdownNow()

        val ok = QrTools.onResult
        val bad = QrTools.onError

        QrTools.onResult = null
        QrTools.onError = null

        val text = resultText
        val error = errorText

        if (isFinishing) {
            val handler = Handler(Looper.getMainLooper())

            if (text != null) {
                handler.post { ok?.invoke(text) }
            } else if (error != null) {
                handler.post { bad?.invoke(error) }
            }
        }

        super.onDestroy()
    }
}
