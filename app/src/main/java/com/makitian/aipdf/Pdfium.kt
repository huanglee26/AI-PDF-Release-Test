package com.makitian.aipdf

import android.content.Context
import android.net.Uri

/**
 * PDFium, Google's PDF engine (as in Chrome and Android), bundled with the app.
 * Native code: big or damaged books don't touch the app's memory limit.
 * If it isn't available for any reason, callers fall back to Android's engine / PDFBox.
 */
object Pdfium {
    val ok: Boolean by lazy {
        runCatching { System.loadLibrary("pdfium"); System.loadLibrary("aipdf"); true }.getOrDefault(false)
    }

    @JvmStatic private external fun nOpen(fd: Int): Long
    @JvmStatic private external fun nClose(doc: Long)
    @JvmStatic private external fun nCount(doc: Long): Int
    @JvmStatic private external fun nText(doc: Long, index: Int): String?
    @JvmStatic private external fun nOutline(doc: Long): String?
    @JvmStatic private external fun nExport(doc: Long, range: String?, outFd: Int): Boolean

    class Doc(ctx: Context, uri: Uri) : AutoCloseable {
        private val h: Long
        init {
            check(ok) { "PDFium isn't available" }
            h = ctx.contentResolver.openFileDescriptor(uri, "r")!!.use { nOpen(it.fd) }
            check(h != 0L) { "PDFium couldn't open this PDF" }
        }
        val pages: Int = nCount(h)

        /** Page text (index from 0), two-column pages read column by column. */
        fun text(index: Int): String = (nText(h, index) ?: "")
            .replace("\r\n", "\n").replace('\r', '\n')
            .replace('\u0002', '-')
            .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\uFFFE\\uFFFF]"), "")

        /** Bookmarks: (page from 1, title, depth from 0). */
        fun outline(): List<Triple<Int, String, Int>> = (nOutline(h) ?: "").lines().mapNotNull { l ->
            val p = l.split('\t', limit = 3)
            if (p.size < 3) return@mapNotNull null
            val page = p[1].toIntOrNull() ?: return@mapNotNull null
            val title = p[2].trim()
            if (page < 0 || title.isEmpty()) null else Triple(page + 1, title, p[0].toIntOrNull() ?: 0)
        }

        /** Copies pages (from 1; null = all) into a new PDF on the given file descriptor. */
        fun export(pages: List<Int>?, outFd: Int): Boolean = nExport(h, pages?.let { ranges(it) }, outFd)

        override fun close() = nClose(h)
    }

    /** [1,2,3,7,9,10] -> "1-3,7,9-10" */
    fun ranges(p: List<Int>): String {
        val s = p.distinct().sorted()
        val out = ArrayList<String>()
        var i = 0
        while (i < s.size) {
            var j = i
            while (j + 1 < s.size && s[j + 1] == s[j] + 1) j++
            out += if (j > i) "${s[i]}-${s[j]}" else "${s[i]}"
            i = j + 1
        }
        return out.joinToString(",")
    }

    /** Section label for every page from the bookmarks: the two deepest levels, e.g. "Roseola › Treatment". */
    fun labels(outline: List<Triple<Int, String, Int>>, pages: Int): Array<String?> {
        val out = arrayOfNulls<String>(pages + 1)
        if (outline.isEmpty()) return out
        val sorted = outline.withIndex().sortedWith(compareBy({ it.value.first }, { it.index })).map { it.value }
        val path = ArrayList<String>()
        var k = 0
        for (p in 1..pages) {
            while (k < sorted.size && sorted[k].first <= p) {
                val (_, title, depth) = sorted[k]
                while (path.size > depth) path.removeAt(path.size - 1)
                while (path.size < depth) path += ""
                path += title.take(90)
                k++
            }
            out[p] = Db.labelParts(path.filter { it.isNotBlank() && !Db.junkLabel(it) }.joinToString(" › ")).split(" › ").takeLast(2).joinToString(" › ").ifBlank { null }
        }
        return out
    }
}
