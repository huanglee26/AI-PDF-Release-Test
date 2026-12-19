package com.makitian.aipdf

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File

/**
 * Keeps a record of what the app was doing, so a crash can be reported and never repeated in a loop.
 * Uses small files (not preferences) because the background reader runs in its own process.
 * - Java crashes: full error saved.
 * - Native crashes / out of memory: the last "breadcrumb" plus Android's own exit reason.
 */
object CrashLog {
    private lateinit var app: Context
    private var proc = "app"
    private fun f(name: String) = File(app.filesDir, "crash").apply { mkdirs() }.let { File(it, name) }

    fun install(ctx: Context, process: String = "app") {
        app = ctx.applicationContext; proc = process
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                f("crash_$proc.txt").writeText(buildString {
                    append(header()).append("\n")
                    append("Was doing: ${read("crumb_$proc") ?: "-"}\n")
                    append("Thread: ${t.name}\n\n")
                    append(e.stackTraceToString().take(6000))
                })
            }
            previous?.uncaughtException(t, e)
        }
    }

    private fun header() = "AI-PDF ${version()} · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}"
    private fun version() = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: ""
    private fun read(name: String) = runCatching { f(name).takeIf { it.exists() }?.readText() }.getOrNull()

    /** What this process is doing right now (written immediately, so it survives native crashes). */
    fun crumb(what: String?) = runCatching { if (what == null) f("crumb_$proc").delete() else f("crumb_$proc").writeText(what) }

    /** True when the person closed the app themselves (swiped it away in Recent apps, or "Close all"). */
    private fun closedByUser(process: String): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val name = app.packageName + if (process == "app") "" else ":$process"
        val r = runCatching {
            app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName, 0, 10)
                .firstOrNull { it.processName == name }?.reason
        }.getOrNull()
        return r == ApplicationExitInfo.REASON_USER_REQUESTED || r == ApplicationExitInfo.REASON_USER_STOPPED
    }

    /** Android's own reason for the last time a process of this app ended (out of memory, native crash…). */
    private fun exitReason(process: String): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val name = app.packageName + if (process == "app") "" else ":$process"
        val e = runCatching {
            (app.getSystemService(ActivityManager::class.java)).getHistoricalProcessExitReasons(app.packageName, 0, 10)
                .firstOrNull { it.processName == name }
        }.getOrNull() ?: return null
        val why = when (e.reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone ran low on memory"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash inside a native library (PDF or AI engine)"
            ApplicationExitInfo.REASON_CRASH -> "app error"
            ApplicationExitInfo.REASON_ANR -> "not responding"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too many resources"
            ApplicationExitInfo.REASON_SIGNALED -> "stopped by the system (signal ${e.status})"
            else -> "reason ${e.reason}"
        }
        return "Android says: $why. ${e.description ?: ""} (memory in use: ${e.pss / 1024} MB)"
    }

    // ---- a crash while the app opens: reported before the screens are drawn, and the next start is a safe one ----

    /** This start follows a crash while opening: the AI model and the library check wait (they load when needed). */
    @Volatile var safeStart = false

    /** The app is opening: marked until it has run for 20 seconds. */
    fun markStart() {
        runCatching { f("opening").writeText(System.currentTimeMillis().toString()) }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { f("opening").delete() } }, 20_000)
    }

    /** The report when the last run closed within 20 seconds of opening (not swiped away by the person); null otherwise. Cleared once read. */
    fun openingCrash(): String? {
        if (read("opening") == null) return null
        runCatching { f("opening").delete() }
        if (read("crash_app.txt") == null && closedByUser("app")) return null
        val text = read("crash_app.txt") ?: (header() + "\nThe app closed while opening.\n" + (exitReason("app") ?: "(no error details)"))
        runCatching { f("crash_app.txt").delete(); f("crumb_app").delete() }
        return text
    }

    /** A report from the last run of the app or the background reader, if one crashed. Cleared once read. */
    /** True when the last report was only about background reading, which recovers by itself. */
    @Volatile var backgroundOnly = false; private set

    fun takeReport(): String? {
        val from = ArrayList<String>()
        val readerBusy = Lib.readStatus(app)?.first == true
        val parts = listOf("app" to "The app", "index" to "Background reading").mapNotNull { (p, label) ->
            if (p == "index" && readerBusy) return@mapNotNull null
            val full = read("crash_$p.txt")
            val crumb = read("crumb_$p")
            val text = when {
                full != null -> full
                crumb != null && closedByUser(p) -> null   // swiped away from Recent apps: not a crash
                crumb != null -> "$label closed while: $crumb\n${exitReason(p) ?: "(no error details)"}"
                else -> null
            }
            f("crash_$p.txt").delete(); runCatching { f("crumb_$p").delete() }
            if (text != null) from += p
            text
        }
        backgroundOnly = from == listOf("index")
        return if (parts.isEmpty()) null else header() + "\n" + parts.joinToString("\n\n")
    }

    // ---- attempts per book (or per page of a big book), so one bad spot can't crash it in a loop ----
    private fun key(k: String) = "try_" + Integer.toHexString(k.hashCode())
    fun attempts(k: String) = read(key(k))?.toIntOrNull() ?: 0
    fun startAttempt(k: String) { runCatching { f(key(k)).writeText((attempts(k) + 1).toString()) } }
    fun clearAttempts(k: String) { runCatching { f(key(k)).delete() } }
    fun clearAllAttempts(prefix: String) { runCatching { f("x").parentFile!!.listFiles()?.filter { it.name.startsWith("try_") }?.forEach { it.delete() } } }
}
