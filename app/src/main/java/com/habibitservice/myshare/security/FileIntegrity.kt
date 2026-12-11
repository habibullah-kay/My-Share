package com.habibitservice.myshare.security

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

object FileIntegrity {
    private const val BUFFER_SIZE = 256 * 1024

    fun sha256(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)

        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            if (count > 0) digest.update(buffer, 0, count)
        }
        return digest.digest()
    }

    fun sha256(file: File): ByteArray =
        file.inputStream().buffered().use { sha256(it) }

    fun verify(file: File, expectedHash: ByteArray): Boolean {
        if (!file.exists() || !file.isFile || expectedHash.size != 32) {
            return false
        }
        return MessageDigest.isEqual(sha256(file), expectedHash)
    }
}
