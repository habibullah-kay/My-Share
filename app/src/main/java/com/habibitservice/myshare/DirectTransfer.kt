
package com.habibitservice.myshare

import java.io.FileInputStream
import java.io.IOException

internal object DirectTransfer {

    const val PORT = 8988
    const val BUFFER_SIZE = 256 * 1024

    const val FILE_START: Byte = 1
    const val SAVE_ACK: Byte = 2
    const val RESUME_OFFSET: Byte = 3

    fun skipTo(input: FileInputStream, offset: Long) {
        require(offset >= 0) { "Invalid file offset" }

        try {
            input.channel.position(offset)
        } catch (_: Exception) {
            var remaining = offset
            val buffer = ByteArray(64 * 1024)

            while (remaining > 0) {
                val count = input.read(
                    buffer,
                    0,
                    minOf(buffer.size.toLong(), remaining).toInt()
                )

                if (count < 0) {
                    throw IOException("ফাইল ছোট হয়ে গেছে")
                }

                remaining -= count
            }
        }
    }
}
