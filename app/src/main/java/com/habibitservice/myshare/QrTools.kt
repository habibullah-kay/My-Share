
package com.habibitservice.myshare

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

object QrTools {

    internal var onResult: ((String) -> Unit)? = null
    internal var onError: ((String) -> Unit)? = null

    fun make(text: String, size: Int): Bitmap {
        val hints = HashMap<EncodeHintType, Any>()
        hints[EncodeHintType.MARGIN] = 1
        hints[EncodeHintType.ERROR_CORRECTION] = ErrorCorrectionLevel.M
        hints[EncodeHintType.CHARACTER_SET] = "UTF-8"

        val matrix = QRCodeWriter().encode(
            text,
            BarcodeFormat.QR_CODE,
            size,
            size,
            hints
        )

        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)

        for (y in 0 until h) {
            for (x in 0 until w) {
                pixels[y * w + x] =
                    if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }

        return Bitmap.createBitmap(
            w,
            h,
            Bitmap.Config.ARGB_8888
        ).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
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
            onError("Scanner could not be opened: ${e.message}")
        }
    }
}
