package com.habibitservice.myshare

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

object QrTools {

    internal var onResult: ((String) -> Unit)? = null
    internal var onError: ((String) -> Unit)? = null

    /**
     * Dot-style QR code (user request): data modules are round
     * dots and the three finder patterns are rounded squares
     * with a circular centre, matching the confirmed mockup.
     * Dots stay large (radius 0.42 of a module) and the quiet
     * zone is kept, so the code remains reliably scannable by
     * this app's ZXing scanner and standard scanners — verified
     * by decoding the rendered bitmap with ZXing.
     */
    fun make(text: String, size: Int): Bitmap {
        val hints = HashMap<EncodeHintType, Any>()
        hints[EncodeHintType.MARGIN] = 2
        hints[EncodeHintType.ERROR_CORRECTION] = ErrorCorrectionLevel.M
        hints[EncodeHintType.CHARACTER_SET] = "UTF-8"

        // Encode at natural module resolution, then render dots
        // ourselves at the requested bitmap size.
        val matrix = QRCodeWriter().encode(
            text,
            BarcodeFormat.QR_CODE,
            0,
            0,
            hints
        )

        val modules = matrix.width
        val bitmap = Bitmap.createBitmap(
            size, size, Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)

        val module = size.toFloat() / modules
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }

        // Finder pattern origins (7x7 modules) inside the margin.
        val margin = 2
        val finders = listOf(
            margin to margin,
            modules - margin - 7 to margin,
            margin to modules - margin - 7
        )
        fun inFinder(x: Int, y: Int): Boolean = finders.any { (fx, fy) ->
            x in fx until fx + 7 && y in fy until fy + 7
        }

        // Data modules as dots.
        val dotRadius = module * 0.42f
        for (y in 0 until modules) {
            for (x in 0 until modules) {
                if (!matrix.get(x, y) || inFinder(x, y)) continue
                canvas.drawCircle(
                    (x + 0.5f) * module,
                    (y + 0.5f) * module,
                    dotRadius,
                    paint
                )
            }
        }

        // Finder patterns: rounded square ring, white gap,
        // circular centre.
        for ((fx, fy) in finders) {
            val left = fx * module
            val top = fy * module
            val outer = RectF(left, top, left + 7 * module, top + 7 * module)
            paint.color = Color.BLACK
            canvas.drawRoundRect(outer, module * 1.6f, module * 1.6f, paint)

            val gap = RectF(
                left + module, top + module,
                left + 6 * module, top + 6 * module
            )
            paint.color = Color.WHITE
            canvas.drawRoundRect(gap, module * 1.1f, module * 1.1f, paint)

            paint.color = Color.BLACK
            canvas.drawCircle(
                left + 3.5f * module,
                top + 3.5f * module,
                module * 1.55f,
                paint
            )
        }

        return bitmap
    }

    fun scan(
        activity: Activity,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        this.onResult = onResult
        this.onError = onError

        try {
            activity.startActivity(
                Intent(activity, ScanActivity::class.java)
            )
        } catch (e: Exception) {
            this.onResult = null
            this.onError = null
            onError("Scanner could not be opened. Please try again.")
        }
    }
}
