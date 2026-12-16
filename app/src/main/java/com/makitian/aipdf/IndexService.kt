package com.makitian.aipdf

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The library index, shared by the app screens and the background indexing service. */
object Lib {
    class Holder(ctx: Context) {
        val db = Db(ctx)
        val emb = Embedder(ctx)
        val indexer = Indexer(ctx, db, emb)
    }
    private var inst: Holder? = null
    @Synchronized fun get(ctx: Context) = inst ?: Holder(ctx.applicationContext).also { inst = it }

    fun statusFile(ctx: Context) = java.io.File(ctx.filesDir, "index_status")
    /** Reading rules from Settings ("charging=1", "lowbat=1"), read by the background reader. */
    fun rulesFile(ctx: Context) = java.io.File(ctx.filesDir, "index_rules")
    /** Export progress, written by the export process and shown in the app. */
    fun exportFile(ctx: Context) = java.io.File(ctx.filesDir, "export_status")

    /** Where the time of the last reading went (shown in Settings). */
    fun timesFile(ctx: Context) = java.io.File(ctx.filesDir, "index_times")

    /**
     * Reading runs on low-priority threads, so opening the app and scrolling stay smooth while books are read.
     * One step above Android's "background" level (10): threads at that level are kept on the slowest cores.
     */
    const val READING = android.os.Process.THREAD_PRIORITY_BACKGROUND - 1
    val background: kotlinx.coroutines.CoroutineDispatcher by lazy {
        java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
            Thread({ android.os.Process.setThreadPriority(READING); r.run() }, "reader").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }

    /** (busy, status) from the background reader; busy only if it reported in the last 15 s. */
    fun readStatus(ctx: Context): Pair<Boolean, String>? = runCatching {
        val l = statusFile(ctx).readText().split("\n", limit = 3)
        val fresh = System.currentTimeMillis() - l[0].toLong() < 15_000
        (l[1] == "1" && fresh) to l.getOrElse(2) { "" }
    }.getOrNull()

    var books by mutableStateOf(emptyList<Book>())
    var status by mutableStateOf("")
    var busy by mutableStateOf(false)
}

/**
 * Reads (indexes) the library in its own process with a notification, so big books keep going
 * when you leave the app, and a crash while reading a book can't close the app you're using.
 * Progress is shared with the app through a small status file.
 */
class IndexService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var text = "Getting ready…"
    @Volatile private var running = false

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this, "index")
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
    }

    private fun writeStatus() = runCatching {
        Lib.statusFile(this).writeText("${System.currentTimeMillis()}\n${if (running) 1 else 0}\n$text")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val tree = intent?.getStringExtra("tree")
        // never reset the text of a reading that's already running
        if (runCatching { startFg(if (job?.isActive == true) text else "Getting ready…") }.isFailure) {
            // Android refuses background reading now: tell the app, so it doesn't look as if reading goes on
            if (job?.isActive != true) { text = PAUSED; running = false; writeStatus() }
            stopSelf(); return START_NOT_STICKY
        }
        val lib = Lib.get(this)
        if (action == ACTION_STOP) {
            // Stop button: finish the current page batch, then stop (progress is kept)
            text = "Stopping…"; why = "Reading stopped. Tap Continue or Sync to go on."; show(text)
            lib.indexer.stop = true
            if (job?.isActive != true) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            return START_NOT_STICKY
        }
        if (job?.isActive == true) {
            // Sync while reading: stop the current run and start over with a fresh scan of the folder
            if (tree != null && intent.getBooleanExtra("fresh", false)) { lastTree = tree; restart = true; lib.indexer.stop = true; text = "Starting over with a fresh scan…" }
            return START_REDELIVER_INTENT
        }
        if (tree == null) { stopSelf(); return START_NOT_STICKY }
        run(tree, lib)
        // if this process is ended (out of memory, crash), Android restarts it and reading continues
        return START_REDELIVER_INTENT
    }

    /** Why reading ended early, for the app to show (null: Android ended it). */
    @Volatile private var why: String? = null
    private var beat: Job? = null

    /** Android 15 and later: background reading may run 6 hours a day while the app isn't open; then it must end at once. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        why = "Paused: Android allows 6 hours of reading a day in the background. It goes on when you open the app."
        Lib.get(this).indexer.stop = true
        beat?.cancel(); text = why!!; running = false; writeStatus()
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    @Volatile private var restart = false
    @Volatile private var lastTree: String? = null

    private fun run(tree: String, lib: Lib.Holder) {
        val wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aipdf:index").apply { acquire(6 * 60 * 60 * 1000L) }
        running = true; why = null; writeStatus()
        // heartbeat: keeps the app's status and the notification in step with the real progress
        val beat = scope.launch { while (true) { writeStatus(); show(text); kotlinx.coroutines.delay(3000) } }
        this.beat = beat
        job = scope.launch {
            var last = 0L
            try {
                text = lib.indexer.sync(Indexer.places(tree)) { s ->
                    text = s
                    val now = System.currentTimeMillis()
                    if (now - last > 1500) { last = now; show(s); writeStatus() }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                text = why ?: PAUSED
            } catch (e: Throwable) {
                text = "Sync error: ${e.message}"
            } finally {
                beat.cancel()
                runCatching { wake.release() }
                lib.indexer.stop = false
                val again = restart; restart = false
                if (again && lastTree != null) {
                    text = "Starting over with a fresh scan…"
                    run(lastTree!!, lib)
                } else {
                    running = false; writeStatus()
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                }
            }
        }
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("index") == null)
            nm.createNotificationChannel(NotificationChannel("index", "Reading your books", NotificationManager.IMPORTANCE_LOW))
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            android.app.PendingIntent.getActivity(this, 0, it, android.app.PendingIntent.FLAG_IMMUTABLE)
        }
        return Notification.Builder(this, "index")
            .setSmallIcon(R.drawable.ic_launcher_mono)
            .setContentTitle("AI-PDF is reading your books")
            .setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true)
            .apply { if (open != null) setContentIntent(open) }
            .addAction(Notification.Action.Builder(null, "Stop",
                android.app.PendingIntent.getService(this, 3, Intent(this, IndexService::class.java).setAction(ACTION_STOP),
                    android.app.PendingIntent.FLAG_IMMUTABLE)).build())
            .build()
    }

    private fun startFg(text: String) {
        val n = notification(text)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, n)
    }

    private fun show(text: String) = runCatching { getSystemService(NotificationManager::class.java).notify(1, notification(text)) }

    override fun onDestroy() { scope.coroutineContext[Job]?.cancel(); super.onDestroy() }

    companion object {
        const val ACTION_STOP = "com.makitian.aipdf.STOP_READING"
        private const val PAUSED = "Paused by Android. It goes on when you open the app."
    }
}
