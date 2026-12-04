package com.makitian.aipdf

import android.graphics.RectF

/** A text selection on a PDF page: page (from 0) and the first/last character, in reading order. */
data class Sel(val page: Int, val a: Int, val b: Int) {
    val start get() = minOf(a, b)
    val end get() = maxOf(a, b)
}

/** Finding, growing and drawing text selections on PDF pages, from PDFium's character boxes. */
object TextSel {
    /** The character under a point (relative 0..1), or the nearest one on that line; null if nothing is close. */
    fun hit(c: Pdfium.PageChars, x: Float, y: Float, strict: Boolean = false): Int? {
        var best = -1; var bestD = Float.MAX_VALUE
        for (i in 0 until c.size) {
            if (!c.has(i)) continue
            val l = c.left(i); val t = c.top(i); val r = c.right(i); val b = c.bottom(i)
            if (x in l..r && y in t..b) return i
            if (strict) continue
            val h = (b - t).coerceAtLeast(0.004f)
            // same line counts much more than distance across the page
            val dy = if (y < t) t - y else if (y > b) y - b else 0f
            val dx = if (x < l) l - x else if (x > r) x - r else 0f
            val d = dx + dy * 6f + (if (dy > h) 1f else 0f)
            if (d < bestD) { bestD = d; best = i }
        }
        return if (best >= 0 && bestD < 0.08f) best else null
    }

    private fun wordChar(ch: Char) = ch.isLetterOrDigit() || ch == '\'' || ch == '’'

    /** The whole word (or number like 875/125, 11.1) around a character. */
    fun word(c: Pdfium.PageChars, i: Int): IntRange {
        val t = c.text
        if (i !in t.indices) return i..i
        if (!wordChar(t[i])) return i..i
        fun inside(k: Int) = k in t.indices && (wordChar(t[k]) ||
            (t[k] in "./,-%" && k - 1 >= 0 && k + 1 < t.length && t[k - 1].isLetterOrDigit() && t[k + 1].isLetterOrDigit()))
        var s = i; var e = i
        while (inside(s - 1)) s--
        while (inside(e + 1)) e++
        return s..e
    }

    /** Highlight boxes for a selection: one per line. */
    fun lines(c: Pdfium.PageChars, s: Int, e: Int): List<RectF> {
        val out = ArrayList<RectF>(); var cur: RectF? = null
        for (i in s..e.coerceAtMost(c.size - 1)) {
            if (!c.has(i)) continue
            val l = c.left(i); val t = c.top(i); val r = c.right(i); val b = c.bottom(i)
            val k = cur
            if (k != null && t < k.bottom && b > k.top && l >= k.left - (b - t)) k.union(l, t, r, b)
            else { k?.let { out += it }; cur = RectF(l, t, r, b) }
        }
        cur?.let { out += it }
        return out
    }

    /** The selected text, with line breaks and end-of-line hyphens joined up. */
    fun text(c: Pdfium.PageChars, s: Int, e: Int): String {
        if (c.size == 0) return ""
        return c.text.substring(s.coerceIn(0, c.size - 1), (e + 1).coerceIn(0, c.size))
            .replace(Regex("[\\u0002\\u00AD]\\s*(\\r?\\n)?"), "")
            .replace(Regex("\\s+"), " ").trim()
    }

    private val REF = Regex("(?i)\\b(tables?|fig(?:ure)?s?\\.?|box|algorithm|appendix|chapter|section)\\s+([A-Z]?\\d+(?:[.\\-–]\\d+)*[A-Za-z]?)")

    /**
     * A reference like "Table 765.3" or "Fig. 2" under the tapped character: the name to show, then the
     * ways to search for it (as written, and the usual other spellings).
     */
    fun reference(c: Pdfium.PageChars, i: Int): Pair<String, List<String>>? {
        val from = (i - 60).coerceAtLeast(0); val to = (i + 60).coerceAtMost(c.size)
        val window = c.text.substring(from, to).replace(Regex("[\\r\\n]"), " ")
        val m = REF.findAll(window).firstOrNull { i - from in it.range } ?: return null
        val kind = m.groupValues[1].lowercase().trimEnd('.', 's')
        val n = m.groupValues[2].replace('–', '-')
        val names = when {
            kind.startsWith("table") -> listOf("Table $n")
            kind.startsWith("fig") -> listOf("Figure $n", "Fig. $n", "Fig $n")
            else -> listOf(kind.replaceFirstChar { it.uppercase() } + " $n")
        }
        return names[0] to (listOf(m.value.replace(Regex("\\s+"), " ")) + names).distinct()
    }
}
