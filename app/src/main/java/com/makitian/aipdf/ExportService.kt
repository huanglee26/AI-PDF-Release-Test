package com.makitian.aipdf

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Saves a PDF (whole book, pages or a chapter) in its own process with a progress notification,
 * so a 1,000-page export doesn't run out of the app's memory or stop when you leave the app.
 */
class ExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var busy = false

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this, "export")
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
    }

    /** Shared with the app (another process): state, title, detail, output file. */
    private fun status(state: String, title: String, detail: String, out: Uri?) = runCatching {
        Lib.exportFile(this).writeText(listOf(System.currentTimeMillis(), state, title, detail, out?.toString() ?: "").joinToString("\n"))
    }

    @Volatile private var out: Uri? = null
    @Volatile private var name = "PDF"

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            // stop at once: this process only exports, and the half-written file is removed
            status("cancelled", "Export cancelled", name, null)
            show("Export cancelled", name, false, null)
            out?.let { runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, it) } }
            android.os.Process.killProcess(android.os.Process.myPid())
            return START_NOT_STICKY
        }
        if (runCatching { startFg("Getting ready…") }.isFailure) { stopSelf(); return START_NOT_STICKY }
        if (intent == null || busy) { if (!busy) stopSelf(); return START_NOT_STICKY }
        val src = Uri.parse(intent.getStringExtra("src")); val dest = intent.data!!
        // (a folder chosen for parts is never deleted on cancel: only the part being written)
        out = if (intent.hasExtra("parts")) null else dest
        val bookId = intent.getLongExtra("book", -1); name = intent.getStringExtra("name") ?: "PDF"
        val pages = intent.getIntArrayExtra("pages")?.toList()
        val notes = intent.getBooleanExtra("notes", true)
        // split into equal parts: [dest] is a folder; each part is its own PDF in it
        val parts = intent.getIntArrayExtra("parts")?.toList()?.chunked(2)?.mapNotNull { if (it.size == 2) it[0]..it[1] else null }
        busy = true
        val wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aipdf:export").apply { acquire(60 * 60 * 1000L) }
        scope.launch {
            val started = System.currentTimeMillis()
            var phase = "Getting ready…"
            val title = "Exporting $name"
            val ticker = launch {
                while (true) {
                    val s = (System.currentTimeMillis() - started) / 1000
                    val detail = "$phase · ${s / 60}:${"%02d".format(s % 60)}"
                    show(phase, "$name · ${s / 60}:${"%02d".format(s % 60)}", true, null)
                    status("running", title, detail, dest)
                    // a damaged file that PDFBox has to scan in full: stop instead of hanging
                    if (phase.startsWith("Opening") && s > 60) {
                        val why = "This PDF is damaged and too slow to open for export on this phone."
                        status("failed", "Couldn't save the PDF", why, null); show("Couldn't save the PDF", why, false, null)
                        out?.let { o -> runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, o) } }
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                    delay(2000)
                }
            }
            CrashLog.crumb("exporting \"$name\"")
            var saved = 0
            val result = runCatching {
                val annots = if (notes && bookId >= 0) Db(this@ExportService).annots(bookId) else emptyList()
                if (parts == null) {
                    if (!exportWithPdfium(src, dest, pages, annots) { phase = it })
                        PdfTools.export(this@ExportService, src, dest, pages, annots) { phase = it }
                } else {
                    val folder = android.provider.DocumentsContract.buildDocumentUriUsingTree(dest, android.provider.DocumentsContract.getTreeDocumentId(dest))
                    for ((k, r) in parts.withIndex()) {
                        val tag = "Part ${k + 1} of ${parts.size} (p. ${r.first}–${r.last})"
                        phase = "$tag: getting ready…"
                        val file = android.provider.DocumentsContract.createDocument(contentResolver, folder, "application/pdf", TitleKit.partName(name, r))
                            ?: error("Couldn't make a file in that folder")
                        out = file
                        val pg = r.toList()
                        if (!exportWithPdfium(src, file, pg, annots) { phase = "$tag: $it" })
                            PdfTools.export(this@ExportService, src, file, pg, annots) { phase = "$tag: $it" }
                        saved++
                    }
                }
            }
            ticker.cancel(); CrashLog.crumb(null)
            val e = result.exceptionOrNull()
            val n = pages?.size
            val (t, d) = when {
                e == null && parts != null -> "${parts.size} PDFs saved" to "$name, in parts of ${parts.first().count()} pages, is in the folder you chose."
                e != null && saved > 0 -> "Saved $saved of ${parts?.size} parts" to "Part ${saved + 1} failed: ${e.message ?: e.javaClass.simpleName}. Try smaller parts."
                e == null -> "PDF saved" to "$name${if (n != null) " · $n pages" else ""} is in the folder you chose."
                e is OutOfMemoryError -> "Couldn't save the PDF" to "Too large to export in one go on this phone. Try fewer pages (for example 300 at a time)."
                else -> "Couldn't save the PDF" to "${e.javaClass.simpleName}: ${e.message ?: "unknown error"}. Try fewer pages."
            }
            val opened = if (e == null && parts == null) dest else null
            status(if (e == null) "done" else "failed", t, d, opened)
            show(t, d, false, opened)
            runCatching { wake.release() }
            busy = false
            stopForeground(STOP_FOREGROUND_DETACH); stopSelf()
        }
        return START_NOT_STICKY
    }

    /**
     * Copies the pages and draws your notes in, all with PDFium (native, fast, copes with damaged and huge books).
     * Returns false if PDFium isn't available or fails, so PDFBox does the export instead.
     */
    private fun exportWithPdfium(src: Uri, dest: Uri, pages: List<Int>?, annots: List<Annot>, phase: (String) -> Unit): Boolean {
        if (!Pdfium.ok) return false
        val tmp = java.io.File(cacheDir, "export.pdf").apply { delete() }
        val order = pages?.distinct()?.sorted()
        phase(if (order != null) "Copying ${order.size} pages…" else "Copying the book…")
        val made = runCatching {
            Pdfium.Doc(this, src).use { d ->
                android.os.ParcelFileDescriptor.open(tmp, android.os.ParcelFileDescriptor.MODE_WRITE_ONLY or
                    android.os.ParcelFileDescriptor.MODE_CREATE or android.os.ParcelFileDescriptor.MODE_TRUNCATE).use {
                    if (annots.none { a -> a.type != "texthl" }) d.export(order, it.fd) else d.exportWithNotes(order, annots, it.fd, phase)
                }
            }
        }.getOrDefault(false)
        try {
            if (!made || tmp.length() == 0L) return false
            phase("Saving…")
            contentResolver.openOutputStream(dest)!!.use { o -> tmp.inputStream().use { it.copyTo(o, 1 shl 16) } }
            return true
        } finally { tmp.delete() }
    }

    private fun notification(title: String, text: String, ongoing: Boolean, done: Uri? = null): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("export") == null)
            nm.createNotificationChannel(NotificationChannel("export", "Exporting PDFs", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "export")
            .setSmallIcon(R.drawable.ic_launcher_mono)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(ongoing).setOnlyAlertOnce(true)
            .apply { if (ongoing) setProgress(0, 0, true) }
            .apply {
                if (ongoing) addAction(Notification.Action.Builder(null, "Cancel", android.app.PendingIntent.getService(this@ExportService, 4,
                    Intent(this@ExportService, ExportService::class.java).setAction(ACTION_CANCEL), android.app.PendingIntent.FLAG_IMMUTABLE)).build())
                if (done != null) setContentIntent(android.app.PendingIntent.getActivity(this@ExportService, 5,
                    Intent(Intent.ACTION_VIEW).setDataAndType(done, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true)
            }
            .build()
    }

    private fun startFg(text: String) {
        val n = notification("Exporting PDF", text, true)
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(2, n)
    }

    private fun show(title: String, text: String, ongoing: Boolean, done: Uri?) =
        runCatching { getSystemService(NotificationManager::class.java).notify(2, notification(title, text, ongoing, done)) }

    companion object { const val ACTION_CANCEL = "com.makitian.aipdf.CANCEL_EXPORT" }
}
