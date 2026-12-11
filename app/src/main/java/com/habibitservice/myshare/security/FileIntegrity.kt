package com.habibitservice.myshare.security

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * SHA-256 দিয়ে ফাইলের অখণ্ডতা যাচাই।
 * বড় ফাইলও অল্প মেমোরি ব্যবহার করে পরীক্ষা করে।
 */
object FileIntegrity {

    private const val BUFFER_SIZE = 256 * 1024

    fun sha256(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)

        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            if (count > 0) {
                digest.update(buffer, 0, count)
            }
        }

        return digest.digest()
    }

    fun sha256(file: File): ByteArray {
        require(file.exists() && file.isFile) {
            "ফাইল পাওয়া যায়নি"
        }

        return file.inputStream().buffered().use {
            sha256(it)
        }
    }

    fun sha256Hex(file: File): String {
        return sha256(file).toHex()
    }

    fun verify(file: File, expectedHash: ByteArray): Boolean {
        if (!file.exists() || !file.isFile) return false
        if (expectedHash.size != 32) return false

        val actualHash = sha256(file)

        return MessageDigest.isEqual(actualHash, expectedHash)
    }

    private fun ByteArray.toHex(): String {
        return joinToString("") { byte ->
            "%02x".format(byte.toInt() and 0xff)
        }
    }
}
