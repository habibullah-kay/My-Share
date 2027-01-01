package com.habibitservice.myshare

import java.io.File

/**
 * Kotlin side of the C++ transfer engine (libmyshare_engine.so).
 *
 * Kotlin still owns the UI, QR scan, Wi-Fi Direct discovery/group and
 * the authenticated control connection. When that socket is ready,
 * detach its fd (ParcelFileDescriptor.detachFd) and call send/receive
 * on a worker thread; the native engine owns the fd from then on and
 * closes it. Progress/log callbacks arrive on native worker threads,
 * so hop to the UI thread before touching views. Pause/cancel may be
 * called from any thread (notification actions included).
 */
internal object NativeTransfer {

    init {
        System.loadLibrary("myshare_engine")
    }

    interface Callback {
        fun onProgress(
            fileIndex: Int, fileDone: Long, fileTotal: Long,
            overallDone: Long, overallTotal: Long, resumedBytes: Long
        )
        fun onLog(message: String)
        /** Receiver: manifest before data moves; false declines. */
        fun onManifest(names: Array<String>, sizes: LongArray): Boolean
    }

    /** Returns "" on success, otherwise a human-readable error. */
    external fun nativeSend(
        controlFd: Int, host: String, token: String,
        paths: Array<String>, names: Array<String>,
        sizes: LongArray, modifiedMs: LongArray,
        streams: Int, protocolVersion: Int, callback: Callback
    ): String

    /** Returns "" on success, otherwise a human-readable error. */
    external fun nativeReceive(
        controlFd: Int, token: String, saveDir: String,
        streams: Int, callback: Callback
    ): String

    external fun nativeSetPaused(paused: Boolean)
    external fun nativeCancel()

    fun send(
        controlFd: Int, host: String, token: String,
        files: List<File>, streams: Int = 4,
        protocolVersion: Int = 2, callback: Callback
    ): String = nativeSend(
        controlFd, host, token,
        files.map { it.absolutePath }.toTypedArray(),
        files.map { it.name }.toTypedArray(),
        LongArray(files.size) { files[it].length() },
        LongArray(files.size) { files[it].lastModified() },
        streams, protocolVersion, callback
    )

    fun receive(
        controlFd: Int, token: String, saveDir: File,
        streams: Int = 4, callback: Callback
    ): String = nativeReceive(
        controlFd, token, saveDir.absolutePath, streams, callback
    )
}
