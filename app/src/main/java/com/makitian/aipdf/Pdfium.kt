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
    @JvmStatic private external fun nMeta(doc: Long, tag: String): String?
    @JvmStatic private external fun nText(doc: Long, index: Int): String?
    @JvmStatic private external fun nOutline(doc: Long): String?
    @JvmStatic private external fun nExport(doc: Long, range: String?, outFd: Int): Boolean
    @JvmStatic private external fun nChars(doc: Long, index: Int): FloatArray?
    @JvmStatic private external fun nLinks(doc: Long, index: Int): String?
    @JvmStatic private external fun nLines(doc: Long, index: Int): String?
    @JvmStatic private external fun nOutBegin(doc: Long, range: String?): Long
    @JvmStatic private external fun nOutDraw(out: Long, index: Int, lens: IntArray, colors: IntArray, widths: FloatArray, pts: FloatArray,
                                              boxes: FloatArray, boxColors: IntArray, noteXY: FloatArray, notes: Array<String>): Boolean
    @JvmStatic private external fun nOutSave(out: Long, fd: Int): Boolean
    @JvmStatic private external fun nOutClose(out: Long)

    /** A page's characters in reading order with their boxes (relative 0..1, top-left origin; -1 = no box). */
    class PageChars(val text: String, val boxes: FloatArray) {
        val size get() = text.length
        fun has(i: Int) = i in 0 until size && boxes[i * 4] >= 0f
        fun left(i: Int) = boxes[i * 4]; fun top(i: Int) = boxes[i * 4 + 1]
        fun right(i: Int) = boxes[i * 4 + 2]; fun bottom(i: Int) = boxes[i * 4 + 3]
    }
    private val CONTROL = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\uFFFE\\uFFFF]")
    /** A link on the page: to another page (from 0) or to a web address. */
    class Link(val rect: android.graphics.RectF, val page: Int?, val uri: String?)

    class Doc(ctx: Context, uri: Uri) : AutoCloseable {
        private val h: Long
        init {
            check(ok) { "PDFium isn't available" }
            h = ctx.contentResolver.openFileDescriptor(uri, "r")!!.use { nOpen(it.fd) }
            check(h != 0L) { "PDFium couldn't open this PDF" }
        }
        val pages: Int = nCount(h)

        /** The title stored in the file ("" if none). */
        fun title(): String = runCatching { nMeta(h, "Title") ?: "" }.getOrDefault("").trim()

        /** Page text (index from 0), two-column pages read column by column. */
        fun text(index: Int): String = (nText(h, index) ?: "")
            .replace("\r\n", "\n").replace('\r', '\n')
            .replace('\u0002', '-')
            .replace(CONTROL, "")
            .let(BookText::dots)

        /** Bookmarks: (page from 1, title, depth from 0). */
        fun outline(): List<Triple<Int, String, Int>> = (nOutline(h) ?: "").lines().mapNotNull { l ->
            val p = l.split('\t', limit = 3)
            if (p.size < 3) return@mapNotNull null
            val page = p[1].toIntOrNull() ?: return@mapNotNull null
            val title = p[2].trim()
            if (page < 0 || title.isEmpty()) null else Triple(page + 1, title, p[0].toIntOrNull() ?: 0)
        }

        fun chars(index: Int): PageChars {
            val v = nChars(h, index) ?: FloatArray(0)
            val n = v.size / 5
            val sb = StringBuilder(n); val boxes = FloatArray(n * 4)
            for (i in 0 until n) {
                val code = v[i * 5].toInt()
                sb.append(if (code in 1..0xFFFF) code.toChar() else ' ')
                System.arraycopy(v, i * 5 + 1, boxes, i * 4, 4)
            }
            return PageChars(sb.toString(), boxes)
        }

        fun links(index: Int): List<Link> = (nLinks(h, index) ?: "").lines().mapNotNull { l ->
            val p = l.split('\t', limit = 3)
            if (p.size < 3) return@mapNotNull null
            val n = p[0].trim().split(' ').mapNotNull { it.toFloatOrNull() }
            if (n.size < 4) return@mapNotNull null
            val r = android.graphics.RectF(n[0], n[1], n[2], n[3])
            if (p[1] == "P") p[2].trim().toIntOrNull()?.let { Link(r, it, null) } else Link(r, null, p[2].trim())
        }

        /** Each text line on a page with its largest font size (for finding chapter titles). */
        fun lines(index: Int): List<Pair<Float, String>> = (nLines(h, index) ?: "").lines().mapNotNull { l ->
            val t = l.indexOf('\t'); if (t <= 0) null else l.substring(0, t).toFloatOrNull()?.let { it to l.substring(t + 1).trim() }
        }

        /**
         * Writes the book, or only [pages] (from 1, in order), with your pen strokes, highlights and notes drawn in,
         * all inside PDFium (the book is never loaded into the app's memory).
         */
        fun exportWithNotes(pages: List<Int>?, annots: List<Annot>, outFd: Int, phase: (String) -> Unit = {}): Boolean {
            val out = nOutBegin(h, pages?.let { ranges(it) })
            if (out == 0L) return false
            try {
                val order = pages?.distinct()?.sorted()
                val byPage = annots.filter { it.type != "texthl" }.groupBy { it.page }
                var done = 0
                for ((page, list) in byPage) {
                    val index = if (order == null) page - 1 else order.indexOf(page)
                    if (index < 0) continue
                    val lens = ArrayList<Int>(); val colors = ArrayList<Int>(); val widths = ArrayList<Float>(); val pts = ArrayList<Float>()
                    val boxes = ArrayList<Float>(); val boxColors = ArrayList<Int>(); val noteXY = ArrayList<Float>(); val notes = ArrayList<String>()
                    fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a * 255).toInt() shl 24)
                    list.forEach { a ->
                        when (a.type) {
                            "ink" -> Ink.decode(a.data)?.takeIf { it.pts.size >= 2 }?.let { st ->
                                // a pressure line: short pieces, each as thick as the pen was pressed there
                                if (st.tool != "hl" && st.pr != null && st.pr.size == st.pts.size) {
                                    for (k in 1 until st.pts.size) {
                                        lens += 2; widths += st.width * pressureFactor((st.pr[k - 1] + st.pr[k]) / 2f); colors += withAlpha(a.color, 1f)
                                        pts += st.pts[k - 1].x; pts += st.pts[k - 1].y; pts += st.pts[k].x; pts += st.pts[k].y
                                    }
                                    return@let
                                }
                                lens += st.pts.size; widths += st.width
                                colors += withAlpha(a.color, if (st.tool == "hl") 0.35f else 1f)
                                st.pts.forEach { p -> pts += p.x; pts += p.y }
                            }
                            "rect", "hl" -> {
                                val bs = Ink.boxes(a)
                                bs.forEach { r -> boxes += r.left; boxes += r.top; boxes += r.right; boxes += r.bottom; boxColors += withAlpha(a.color, 0.35f) }
                                if (a.note.isNotBlank()) bs.firstOrNull()?.let { r -> noteXY += r.right; noteXY += r.top; notes += a.note }
                            }
                            // sticky notes become PDF notes; study covers stay in the app only
                            "sticky" -> if (a.note.isNotBlank()) Ink.box(a)?.let { r -> noteXY += r.left; noteXY += r.top; notes += a.note }
                        }
                    }
                    if (!nOutDraw(out, index, lens.toIntArray(), colors.toIntArray(), widths.toFloatArray(), pts.toFloatArray(),
                            boxes.toFloatArray(), boxColors.toIntArray(), noteXY.toFloatArray(), notes.toTypedArray())) return false
                    if (++done % 20 == 0) phase("Adding your notes… page $done of ${byPage.size}")
                }
                phase("Saving…")
                return nOutSave(out, outFd)
            } finally { nOutClose(out) }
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
