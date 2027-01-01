package com.habibitservice.myshare

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local-only crash log. No analytics SDK, nothing leaves the device:
 * uncaught exceptions are written to app-private storage (last few
 * kept, older pruned) and can be viewed/shared from Settings only
 * when the user chooses to.
 */
internal object CrashLog {

    private const val KEEP = 5

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                write(app, thread, error)
            } catch (_: Exception) {
            }
            // Hand back to the system handler so the crash behaves
            // normally (process ends, system dialog as usual).
            previous?.uncaughtException(thread, error)
        }
    }

    private fun dir(context: Context): File =
        File(context.filesDir, "crash-logs").apply { mkdirs() }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(Date())
        val fileStamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
            .format(Date())

        val version = try {
            context.packageManager
                .getPackageInfo(context.packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }

        val trace = StringWriter().also {
            error.printStackTrace(PrintWriter(it))
        }.toString()

        val text = buildString {
            appendLine("My Share crash log")
            appendLine("Time: $stamp")
            appendLine("App version: $version")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Thread: ${thread.name}")
            appendLine()
            append(trace)
        }

        File(dir(context), "crash-$fileStamp.txt").writeText(text)
        prune(context)
    }

    private fun prune(context: Context) {
        val files = dir(context).listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(KEEP).forEach { it.delete() }
    }

    /**
     * Timestamped diagnostic line, appended to a transfer log in
     * the same folder the Settings crash-log viewer reads, so a
     * stuck transfer can be diagnosed from one screenshot.
     */
    @Synchronized
    fun note(context: Context, message: String) {
        try {
            val stamp = SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US
            ).format(Date())
            val file = File(dir(context), "transfer-log.txt")
            if (file.exists() && file.length() > 256 * 1024) {
                file.writeText("")
            }
            file.appendText("$stamp  $message\n")
        } catch (_: Exception) {
        }
    }

    private val lastThrottled = HashMap<String, Long>()

    /**
     * Like [note], but the same key is written at most once a
     * minute. For repeat-prone diagnostics (stale-socket and
     * broadcast notices) that would otherwise flood the log
     * and bury the one line that matters.
     */
    @Synchronized
    fun noteThrottled(context: Context, key: String, message: String) {
        val now = System.currentTimeMillis()
        val last = lastThrottled[key] ?: 0L
        if (now - last < 60_000L) return
        lastThrottled[key] = now
        note(context, message)
    }

    fun files(context: Context): List<File> =
        dir(context).listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    fun latestText(context: Context): String? =
        files(context).firstOrNull()?.let {
            try {
                it.readText()
            } catch (_: Exception) {
                null
            }
        }

    fun clear(context: Context) {
        files(context).forEach { it.delete() }
    }
}

internal class MyShareApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}
