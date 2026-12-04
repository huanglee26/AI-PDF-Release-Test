package com.makitian.aipdf

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File

/**
 * Opens PDFs for text work without copying them: a 650 MB textbook used to be copied in full
 * every time a page was highlighted, which ran the phone out of memory and storage.
 */
object PdfBox {
    class Opened(val doc: PDDocument, private val fd: ParcelFileDescriptor?) : AutoCloseable {
        override fun close() { runCatching { doc.close() }; runCatching { fd?.close() } }
    }

    /** A private copy of the document (caller closes it). Reads the file in place when possible. */
    fun open(ctx: Context, uri: Uri): Opened {
        val fd = runCatching { ctx.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (fd != null) {
            val direct = runCatching { PDDocument.load(File("/proc/self/fd/${fd.fd}"), MemoryUsageSetting.setupTempFileOnly()) }.getOrNull()
            if (direct != null) return Opened(direct.also { it.resourceCache = null }, fd)
            runCatching { fd.close() }
        }
        // cloud files and other streams: fall back to a temporary copy
        val doc = ctx.contentResolver.openInputStream(uri)!!.use { PDDocument.load(it, MemoryUsageSetting.setupTempFileOnly()) }
        return Opened(doc.also { it.resourceCache = null }, null)
    }

    private val lock = Any()
    private var key: String? = null
    private var cur: Opened? = null

    /** Above this size PDFBox isn't used in the app itself: it holds the book's structure in the app's memory. */
    private const val MAX_SHARED = 120L shl 20

    /** One shared, read-only document for the reader (highlights, selections, contents). */
    fun <T> shared(ctx: Context, uri: Uri, block: (PDDocument) -> T): T = synchronized(lock) {
        val size = runCatching { ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
        check(size <= MAX_SHARED) { "This book is too big for this step" }
        if (key != uri.toString() || cur == null) { cur?.close(); cur = null; cur = open(ctx, uri); key = uri.toString() }
        block(cur!!.doc)
    }

    fun release() = synchronized(lock) { cur?.close(); cur = null; key = null }
}
