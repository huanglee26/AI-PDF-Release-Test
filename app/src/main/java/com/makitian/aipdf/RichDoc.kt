package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs).
// Turns Word (.docx) and EPUB books into formatted sections: paragraphs with bold/italic/colour,
// headings, bullet and numbered lists, tables and pictures. Pure Kotlin: no Android or desktop classes.

/** A styled stretch of a section's text: [start, end). */
class RichStyle(
    val start: Int, val end: Int,
    val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false,
    val color: Int? = null, val back: Int? = null, val script: Int = 0, val size: Float = 1f, val mono: Boolean = false,
)

/** A picture inside the book file: [key] is its path in the zip; [ratio] is height/width (0 = unknown). */
class RichImage(val key: String, val ratio: Float, val widthPt: Float)

sealed class RichBlock {
    /**
     * One paragraph: text [start, end) of the section (without its line end). [heading] 1–6 (0 = none);
     * [marker] is the bullet or number shown before a list item ("" = not a list); [level] is its indent step.
     */
    class Para(
        val start: Int, val end: Int, val heading: Int = 0, val marker: String = "", val level: Int = 0,
        val align: Char = 'l', val back: Int? = null, val quote: Boolean = false, val images: List<RichImage> = emptyList(),
    ) : RichBlock()

    /** A table; [widths] are the columns' shares of the width (empty = equal). */
    class Table(val widths: List<Float>, val rows: MutableList<Row> = ArrayList()) : RichBlock()
    class Row(val header: Boolean, val cells: MutableList<Cell> = ArrayList())
    class Cell(val span: Int, val back: Int?, val paras: MutableList<Para> = ArrayList())
}

class RichSection(val text: String, val styles: List<RichStyle>, val blocks: List<RichBlock>) {
    /**
     * The section's text for searching and for the AI: paragraphs as they are, and each table row on one line with its
     * column names ("| Weight (kg): <10 kg | Hourly: 4 mL/kg/hr | Daily: 100 mL/kg/day |"), so a row's numbers stay together.
     */
    fun indexText(): String = buildString {
        fun para(p: RichBlock.Para) = text.substring(p.start.coerceIn(0, text.length), p.end.coerceIn(0, text.length)).trim()
        for (b in blocks) when (b) {
            is RichBlock.Para -> { val t = para(b); if (t.isNotEmpty()) append(t).append('\n') }
            is RichBlock.Table -> {
                val rows = b.rows.map { r -> r.cells.map { c -> c.paras.joinToString(" ") { para(it) }.replace(Regex("\\s+"), " ").trim() } }.filter { r -> r.any { it.isNotEmpty() } }
                if (rows.isEmpty()) continue
                // the first row names the columns when it's marked as a header or has no numbers
                val head = rows.first().takeIf { h -> b.rows.first().header || (rows.size > 1 && h.none { c -> c.any { it.isDigit() } } && h.all { it.length <= 40 }) }
                append('\n')
                for (r in if (head != null) rows.drop(1) else rows) {
                    append("| ")
                    append(r.mapIndexedNotNull { i, c -> if (c.isEmpty()) null else head?.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { "$it: $c" } ?: c }.joinToString(" | "))
                    append(" |\n")
                }
                append('\n')
            }
        }
    }.trim()
}

object RichDoc {
    // ====================================================================================
    // Building sections
    // ====================================================================================

    private class Where(val table: Int, val row: Int, val cell: Int, val header: Boolean, val span: Int, val back: Int?, val widths: List<Float>)

    private class Builder {
        val sections = ArrayList<RichSection>()
        var sb = StringBuilder(); var styles = ArrayList<RichStyle>(); var blocks = ArrayList<RichBlock>()
        private var tableId = -1; private var rowId = -1

        fun style(start: Int, end: Int, s: Fmt) {
            if (end <= start || s.plain) return
            val last = styles.lastOrNull()
            if (last != null && last.end == start && s.same(last)) { styles[styles.lastIndex] = s.toStyle(last.start, end); return }
            styles += s.toStyle(start, end)
        }

        fun add(p: RichBlock.Para, w: Where?) {
            if (w == null) { blocks += p; tableId = -1; return }
            var t = blocks.lastOrNull() as? RichBlock.Table
            if (t == null || tableId != w.table) { t = RichBlock.Table(w.widths); blocks += t; tableId = w.table; rowId = -1 }
            if (rowId != w.row || t.rows.isEmpty()) { t.rows += RichBlock.Row(w.header); rowId = w.row }
            val row = t.rows.last()
            while (row.cells.size <= w.cell) row.cells += RichBlock.Cell(if (row.cells.size == w.cell) w.span else 1, if (row.cells.size == w.cell) w.back else null)
            row.cells[w.cell].paras += p
        }

        fun flush() {
            sections += RichSection(sb.toString(), styles, blocks)
            sb = StringBuilder(); styles = ArrayList(); blocks = ArrayList(); tableId = -1; rowId = -1
        }
    }

    /** Character formatting while reading. */
    private data class Fmt(
        val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false,
        val color: Int? = null, val back: Int? = null, val script: Int = 0, val size: Float = 1f, val mono: Boolean = false,
    ) {
        val plain get() = this == PLAIN
        fun toStyle(s: Int, e: Int) = RichStyle(s, e, bold, italic, underline, strike, color, back, script, size, mono)
        fun same(r: RichStyle) = bold == r.bold && italic == r.italic && underline == r.underline && strike == r.strike &&
            color == r.color && back == r.back && script == r.script && size == r.size && mono == r.mono
    }
    private val PLAIN = Fmt()

    private fun hex(s: String?): Int? = s?.trim()?.removePrefix("#")?.let { h ->
        when {
            h.length == 6 && h.all { it.isLetterOrDigit() } -> h.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
            h.length == 3 && h.all { it.isLetterOrDigit() } -> h.map { "$it$it" }.joinToString("").toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
            else -> null
        }
    }

    private val NAMED = mapOf(
        "yellow" to 0xFFFFFF00.toInt(), "green" to 0xFF00FF00.toInt(), "cyan" to 0xFF00FFFF.toInt(), "magenta" to 0xFFFF00FF.toInt(),
        "blue" to 0xFF0000FF.toInt(), "red" to 0xFFFF0000.toInt(), "darkblue" to 0xFF000080.toInt(), "darkcyan" to 0xFF008080.toInt(),
        "darkgreen" to 0xFF008000.toInt(), "darkmagenta" to 0xFF800080.toInt(), "darkred" to 0xFF800000.toInt(), "darkyellow" to 0xFF808000.toInt(),
        "darkgray" to 0xFF808080.toInt(), "lightgray" to 0xFFC0C0C0.toInt(), "black" to 0xFF000000.toInt(), "white" to 0xFFFFFFFF.toInt(),
        "gray" to 0xFF808080.toInt(), "grey" to 0xFF808080.toInt(), "orange" to 0xFFFFA500.toInt(), "purple" to 0xFF800080.toInt(),
        "navy" to 0xFF000080.toInt(), "teal" to 0xFF008080.toInt(), "maroon" to 0xFF800000.toInt(), "olive" to 0xFF808000.toInt(),
    )

    private fun color(s: String?): Int? {
        val v = s?.trim()?.lowercase() ?: return null
        if (v == "auto" || v == "none" || v == "transparent" || v == "inherit" || v.isEmpty()) return null
        NAMED[v]?.let { return it }
        Regex("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)").find(v)?.let { m ->
            val (r, g, b) = m.destructured
            return (0xFF000000.toInt() or (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255))
        }
        return hex(v)
    }

    // ====================================================================================
    // Word (.docx)
    // ====================================================================================

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private fun attr(tag: String, name: String) = Regex("$name=\"([^\"]*)\"").find(tag)?.groupValues?.get(1)

    /** On/off property such as <w:b/>, <w:b w:val="0"/>; null when absent. */
    private fun flag(pr: String, name: String): Boolean? {
        val m = Regex("<w:$name(\\s[^>]*)?/?>").find(pr) ?: return null
        val v = m.groupValues[1].let { attr(it, "w:val") } ?: return true
        return v !in setOf("0", "false", "off", "none")
    }

    private fun runFmt(pr: String): Fmt {
        if (pr.isEmpty()) return PLAIN
        val rStyle = attr(Regex("<w:rStyle [^>]*>").find(pr)?.value ?: "", "w:val")?.lowercase() ?: ""
        val vert = attr(Regex("<w:vertAlign [^>]*>").find(pr)?.value ?: "", "w:val")
        val sz = attr(Regex("<w:sz [^>]*>").find(pr)?.value ?: "", "w:val")?.toFloatOrNull()
        val fonts = Regex("<w:rFonts [^>]*>").find(pr)?.value ?: ""
        val u = Regex("<w:u(\\s[^>]*)?/?>").find(pr)?.let { attr(it.value, "w:val") ?: "single" }
        return Fmt(
            bold = flag(pr, "b") ?: (rStyle.contains("strong") || rStyle.contains("bold")),
            italic = flag(pr, "i") ?: rStyle.contains("emphasis"),
            underline = (u != null && u != "none") || rStyle.contains("hyperlink"),
            strike = (flag(pr, "strike") ?: false) || (flag(pr, "dstrike") ?: false),
            color = color(attr(Regex("<w:color [^>]*>").find(pr)?.value ?: "", "w:val")) ?: if (rStyle.contains("hyperlink")) 0xFF1565C0.toInt() else null,
            back = color(attr(Regex("<w:highlight [^>]*>").find(pr)?.value ?: "", "w:val"))
                ?: color(attr(Regex("<w:shd [^>]*>").find(pr)?.value ?: "", "w:fill")),
            script = when (vert) { "superscript" -> 1; "subscript" -> -1; else -> 0 },
            size = if (sz != null && sz > 0 && sz < 18) 0.85f else 1f,   // small print (under 9 pt)
            mono = fonts.contains("Courier", true) || fonts.contains("Consolas", true) || rStyle.contains("code"),
        )
    }

    private class Level(val fmt: String, val text: String, val start: Int)

    /** numId → levels (numFmt, lvlText, start) from numbering.xml. */
    private fun numbering(xml: String?): Map<String, List<Level>> {
        if (xml == null) return emptyMap()
        val abstract = HashMap<String, List<Level>>()
        Regex("<w:abstractNum\\b[^>]*w:abstractNumId=\"([^\"]+)\"[^>]*>(.*?)</w:abstractNum>", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { a ->
            val levels = ArrayList<Level>()
            Regex("<w:lvl\\b[^>]*w:ilvl=\"(\\d+)\"[^>]*>(.*?)</w:lvl>", RegexOption.DOT_MATCHES_ALL).findAll(a.groupValues[2]).forEach { l ->
                val i = l.groupValues[1].toInt(); val body = l.groupValues[2]
                while (levels.size <= i) levels += Level("bullet", "•", 1)
                levels[i] = Level(
                    attr(Regex("<w:numFmt [^>]*>").find(body)?.value ?: "", "w:val") ?: "bullet",
                    unescape(attr(Regex("<w:lvlText [^>]*>").find(body)?.value ?: "", "w:val") ?: "•"),
                    attr(Regex("<w:start [^>]*>").find(body)?.value ?: "", "w:val")?.toIntOrNull() ?: 1)
            }
            abstract[a.groupValues[1]] = levels
        }
        val out = HashMap<String, List<Level>>()
        Regex("<w:num\\b[^>]*w:numId=\"([^\"]+)\"[^>]*>(.*?)</w:num>", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { n ->
            attr(Regex("<w:abstractNumId [^>]*>").find(n.groupValues[2])?.value ?: "", "w:val")?.let { abstract[it] }?.let { out[n.groupValues[1]] = it }
        }
        return out
    }

    private fun roman(n: Int): String {
        var x = n; val sb = StringBuilder()
        listOf(1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc", 50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i")
            .forEach { (v, s) -> while (x >= v) { sb.append(s); x -= v } }
        return sb.toString()
    }

    private fun letters(n: Int): String { var x = n; val sb = StringBuilder(); while (x > 0) { x--; sb.insert(0, 'a' + x % 26); x /= 26 }; return sb.toString() }

    private fun fmtNum(n: Int, f: String) = when (f) {
        "lowerLetter" -> letters(n); "upperLetter" -> letters(n).uppercase()
        "lowerRoman" -> roman(n); "upperRoman" -> roman(n).uppercase()
        "none" -> ""
        else -> n.toString()
    }

    /** Word's bullet characters are often private symbols of the Symbol/Wingdings fonts. */
    private fun bullet(t: String) = when {
        t.isEmpty() -> "•"
        t[0] in ''..'' -> when (t[0]) { '', '' -> "▪"; '', '' -> "➢"; '' -> "✓"; else -> "•" }
        t == "o" -> "◦"
        else -> t
    }

    /**
     * Sections of a Word file. Exactly the same text and the same section breaks as the app's index
     * (a new section at each main heading or after ~4000 characters), so highlights and search stay in place.
     */
    fun docx(file: (String) -> ByteArray?): List<RichSection> {
        val xml = file("word/document.xml")?.decodeToString() ?: return emptyList()
        val rels = file("word/_rels/document.xml.rels")?.decodeToString() ?: ""
        val relMap = Regex("<Relationship\\b[^>]*>").findAll(rels).mapNotNull { m ->
            val id = attr(m.value, "Id") ?: return@mapNotNull null
            val target = attr(m.value, "Target") ?: return@mapNotNull null
            id to if (target.startsWith("/")) target.removePrefix("/") else resolve("word/", target)
        }.toMap()
        val nums = numbering(file("word/numbering.xml")?.decodeToString())

        // ---- where the tables, rows and cells are (top level; a table inside a cell is read as part of that cell) ----
        class CellAt(val s: Int, val e: Int, val w: Where)
        val cells = ArrayList<CellAt>()
        run {
            var depth = 0; var tIdx = -1; var rIdx = -1; var cIdx = -1
            var rowStart = 0; var cellStart = 0; var tableStart = 0
            var widths = emptyList<Float>(); var header = false
            Regex("<w:tbl[ >]|</w:tbl>|<w:tr[ >]|</w:tr>|<w:tc[ >]|</w:tc>").findAll(xml).forEach { m ->
                when (m.value) {
                    "</w:tbl>" -> depth--
                    "</w:tr>" -> {}
                    "</w:tc>" -> if (depth == 1) {
                        val body = xml.substring(cellStart, m.range.first)
                        val tcPr = Regex("<w:tcPr>(.*?)</w:tcPr>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1) ?: ""
                        val span = attr(Regex("<w:gridSpan [^>]*>").find(tcPr)?.value ?: "", "w:val")?.toIntOrNull() ?: 1
                        val back = color(attr(Regex("<w:shd [^>]*>").find(tcPr)?.value ?: "", "w:fill"))
                        cells += CellAt(cellStart, m.range.last + 1, Where(tIdx, rIdx, cIdx, header, span, back, widths))
                    }
                    else -> when {
                        m.value.startsWith("<w:tbl") -> {
                            depth++
                            if (depth == 1) {
                                tIdx++; rIdx = -1; tableStart = m.range.first
                                val grid = Regex("<w:tblGrid>(.*?)</w:tblGrid>", RegexOption.DOT_MATCHES_ALL).find(xml, tableStart)?.groupValues?.get(1) ?: ""
                                val ws = Regex("<w:gridCol [^>]*w:w=\"(\\d+)\"").findAll(grid).map { it.groupValues[1].toFloat() }.toList()
                                widths = if (ws.isNotEmpty() && ws.sum() > 0) ws.map { it / ws.sum() } else emptyList()
                            }
                        }
                        m.value.startsWith("<w:tr") -> if (depth == 1) {
                            rIdx++; cIdx = -1; rowStart = m.range.first
                            val end = xml.indexOf("<w:tc", rowStart).let { if (it < 0) xml.length else it }
                            header = xml.substring(rowStart, end).contains("<w:tblHeader")
                        }
                        m.value.startsWith("<w:tc") -> if (depth == 1) { cIdx++; cellStart = m.range.first }
                    }
                }
            }
        }
        fun cellOf(pos: Int): Where? {
            var lo = 0; var hi = cells.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) / 2; val c = cells[mid]
                when { pos < c.s -> hi = mid - 1; pos >= c.e -> lo = mid + 1; else -> return c.w }
            }
            return null
        }

        // ---- pictures ----
        class Pic(val at: Int, val img: RichImage)
        val pics = Regex("<w:drawing>(.*?)</w:drawing>|<w:pict>(.*?)</w:pict>", RegexOption.DOT_MATCHES_ALL).findAll(xml).mapNotNull { m ->
            val id = Regex("r:(?:embed|id)=\"([^\"]+)\"").find(m.value)?.groupValues?.get(1) ?: return@mapNotNull null
            val key = relMap[id] ?: return@mapNotNull null
            val ext = Regex("<wp:extent [^>]*>").find(m.value)?.value
            val cx = ext?.let { attr(it, "cx")?.toFloatOrNull() } ?: 0f
            val cy = ext?.let { attr(it, "cy")?.toFloatOrNull() } ?: 0f
            Pic(m.range.first, RichImage(key, if (cx > 0) cy / cx else 0f, cx / 12700f))
        }.toList()
        var picAt = 0

        // ---- paragraphs (the same pattern and text rules as the index) ----
        val b = Builder()
        val counters = HashMap<String, IntArray>()
        val textRx = Regex("<w:r(?:\\s[^>]*)?>|<w:rPr>(.*?)</w:rPr>|<w:t(?: [^>]*)?>(.*?)</w:t>|<w:tab/>|<w:br/>", RegexOption.DOT_MATCHES_ALL)
        val paras = Regex("<w:p[ >].*?</w:p>|<w:p/>", RegexOption.DOT_MATCHES_ALL).findAll(xml).toList()
        paras.forEachIndexed { pi, m ->
            val p = m.value
            val pPr = Regex("<w:pPr>(.*?)</w:pPr>", RegexOption.DOT_MATCHES_ALL).find(p)?.groupValues?.get(1) ?: ""
            val style = Regex("<w:pStyle w:val=\"([^\"]+)\"").find(p)?.groupValues?.get(1)?.lowercase() ?: ""
            val heading = style.startsWith("heading") || style == "title"
            val major = style == "title" || style == "heading1" || style == "heading 1"
            // pictures up to the end of this paragraph (or before the next one) belong to it
            val nextStart = paras.getOrNull(pi + 1)?.range?.first ?: xml.length
            val imgs = ArrayList<RichImage>()
            while (picAt < pics.size && pics[picAt].at < nextStart) { imgs += pics[picAt].img; picAt++ }

            if (b.sb.isNotEmpty() && ((heading && major) || b.sb.length > 4000)) b.flush()

            // list marker
            var marker = ""; var level = 0
            Regex("<w:numPr>(.*?)</w:numPr>", RegexOption.DOT_MATCHES_ALL).find(pPr)?.groupValues?.get(1)?.let { np ->
                val numId = attr(Regex("<w:numId [^>]*>").find(np)?.value ?: "", "w:val")
                val ilvl = attr(Regex("<w:ilvl [^>]*>").find(np)?.value ?: "", "w:val")?.toIntOrNull() ?: 0
                val levels = numId?.let { nums[it] }
                if (numId != null && numId != "0" && levels != null) {
                    val lv = levels.getOrNull(ilvl) ?: Level("bullet", "•", 1)
                    level = ilvl + 1
                    marker = if (lv.fmt == "bullet") bullet(lv.text) else {
                        val c = counters.getOrPut(numId) { IntArray(9) }
                        if (ilvl in 0..8) { c[ilvl]++; for (k in ilvl + 1 until 9) c[k] = 0 }
                        Regex("%(\\d)").replace(lv.text) { r ->
                            val k = r.groupValues[1].toInt() - 1
                            val l = levels.getOrNull(k) ?: lv
                            fmtNum((l.start - 1) + maxOf(1, c.getOrElse(k) { 1 }), l.fmt)
                        }
                    }
                }
            }
            val ind = Regex("<w:ind [^>]*>").find(pPr)?.value
            val left = (ind?.let { attr(it, "w:left") ?: attr(it, "w:start") })?.toIntOrNull() ?: 0
            if (marker.isEmpty()) level = (left / 720).coerceIn(0, 6)
            val align = when (attr(Regex("<w:jc [^>]*>").find(pPr)?.value ?: "", "w:val")) {
                "center" -> 'c'; "right", "end" -> 'r'; "both", "distribute" -> 'j'; else -> 'l'
            }
            val pBack = color(attr(Regex("<w:shd [^>]*>").find(pPr)?.value ?: "", "w:fill"))
            val hLevel = when {
                style == "title" -> 1
                heading -> style.filter { it.isDigit() }.toIntOrNull()?.coerceIn(1, 6) ?: 2
                else -> 0
            }

            // text and its formatting, run by run
            val start = b.sb.length
            var fmt = PLAIN
            val pieces = StringBuilder()
            data class Piece(val s: Int, val e: Int, val f: Fmt)
            val runs = ArrayList<Piece>()
            textRx.findAll(p).forEach { t ->
                val v = t.value
                when {
                    v.startsWith("<w:rPr>") -> fmt = runFmt(t.groupValues[1])
                    v.startsWith("<w:r") -> fmt = PLAIN
                    v.startsWith("<w:tab") -> { runs += Piece(pieces.length, pieces.length + 1, fmt); pieces.append('\t') }
                    v.startsWith("<w:br") -> pieces.append('\n')
                    else -> { val s = unescape(t.groupValues[2]); runs += Piece(pieces.length, pieces.length + s.length, fmt); pieces.append(s) }
                }
            }
            val text = pieces.toString()
            val where = cellOf(m.range.first)
            if (text.isBlank()) {
                if (b.sb.isNotEmpty()) b.sb.append("\n")
                b.add(RichBlock.Para(start, start, hLevel, "", level, align, pBack, false, imgs), where)
                return@forEachIndexed
            }
            b.sb.append(text)
            runs.forEach { r -> b.style(start + r.s, start + r.e, r.f) }
            b.sb.append("\n")
            b.add(RichBlock.Para(start, start + text.length, hLevel, marker, level, align, pBack, false, imgs), where)
        }
        if (b.sb.isNotBlank()) b.flush()
        else if (b.blocks.any { it is RichBlock.Para && it.images.isNotEmpty() } && b.sections.isNotEmpty()) {
            // pictures after the last text: keep them at the end of the last section
            val last = b.sections.removeAt(b.sections.lastIndex)
            val n = last.text.length
            val extra = b.blocks.filterIsInstance<RichBlock.Para>().filter { it.images.isNotEmpty() }.map { RichBlock.Para(n, n, images = it.images) }
            b.sections += RichSection(last.text, last.styles, last.blocks + extra)
        }
        return b.sections
    }

    /** Resolves a relative link against a folder in the zip ("OEBPS/text/" + "../img/a.png" → "OEBPS/img/a.png"). */
    fun resolve(dir: String, href: String): String {
        val parts = ArrayList<String>()
        (dir + decodeUrl(href.substringBefore('#').substringBefore('?'))).split('/').forEach {
            when (it) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex); else -> parts += it }
        }
        return parts.joinToString("/")
    }

    private fun decodeUrl(s: String): String {
        if (!s.contains('%')) return s
        val out = java.io.ByteArrayOutputStream(); var i = 0
        while (i < s.length) {
            val hex = if (s[i] == '%' && i + 3 <= s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) { out.write(hex); i += 3 }
            else {
                val j = s.indexOf('%', i + 1).let { if (it < 0) s.length else it }
                val bytes = s.substring(i, j).toByteArray(); out.write(bytes, 0, bytes.size); i = j
            }
        }
        return out.toByteArray().decodeToString()
    }

    // ====================================================================================
    // EPUB chapters (XHTML)
    // ====================================================================================

    private val ENT = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ensp" to " ", "emsp" to " ",
        "thinsp" to " ", "mdash" to "—", "ndash" to "–", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
        "laquo" to "«", "raquo" to "»", "bull" to "•", "middot" to "·", "deg" to "°", "times" to "×", "divide" to "÷", "plusmn" to "±",
        "micro" to "µ", "copy" to "©", "reg" to "®", "trade" to "™", "sect" to "§", "para" to "¶", "frac12" to "½", "frac14" to "¼",
        "frac34" to "¾", "le" to "≤", "ge" to "≥", "ne" to "≠", "asymp" to "≈", "minus" to "−", "rarr" to "→", "larr" to "←", "uarr" to "↑",
        "darr" to "↓", "harr" to "↔", "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "Delta" to "Δ", "mu" to "μ",
        "pi" to "π", "sigma" to "σ", "Sigma" to "Σ", "omega" to "ω", "Omega" to "Ω", "lambda" to "λ", "theta" to "θ", "kappa" to "κ",
        "eacute" to "é", "egrave" to "è", "aacute" to "á", "agrave" to "à", "iacute" to "í", "oacute" to "ó", "uacute" to "ú", "ntilde" to "ñ",
        "uuml" to "ü", "ouml" to "ö", "auml" to "ä", "ccedil" to "ç", "szlig" to "ß", "shy" to "", "zwnj" to "", "zwj" to "", "dagger" to "†",
        "Dagger" to "‡", "prime" to "′", "Prime" to "″", "infin" to "∞", "sup2" to "²", "sup3" to "³", "sup1" to "¹", "ordm" to "º", "ordf" to "ª",
        "cent" to "¢", "pound" to "£", "euro" to "€", "yen" to "¥", "check" to "✓",
    )

    private fun entities(s: String): String {
        if (!s.contains('&')) return s
        return Regex("&(#x[0-9a-fA-F]+|#\\d+|[A-Za-z][A-Za-z0-9]*);").replace(s) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
                else -> ENT[e] ?: m.value
            }
        }
    }

    private fun hattrs(tag: String) = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""").findAll(tag)
        .associate { it.groupValues[1].lowercase() to entities(it.groupValues[2].ifEmpty { it.groupValues[3] }.ifEmpty { it.groupValues[4] }) }

    private fun css(style: String?, name: String): String? =
        style?.split(';')?.map { it.split(':', limit = 2) }?.firstOrNull { it.size == 2 && it[0].trim().equals(name, true) }?.get(1)?.trim()

    private val BLOCK = setOf("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "pre", "section", "article", "header",
        "footer", "aside", "nav", "figure", "figcaption", "dt", "dd", "dl", "ul", "ol", "table", "tr", "td", "th", "caption", "hr",
        "address", "center", "main", "body", "tbody", "thead", "tfoot", "html", "hgroup", "details", "summary")
    private val SKIP = setOf("head", "script", "style", "title", "noscript")
    private val VOID = setOf("br", "img", "hr", "meta", "link", "input", "col", "area", "base", "wbr", "source", "image")

    /**
     * One EPUB chapter as a formatted section. [dir] is the chapter's folder in the zip (for pictures).
     */
    fun html(html: String, dir: String): RichSection {
        val b = Builder()
        class Frame(val tag: String, val fmt: Fmt)
        val stack = ArrayList<Frame>()
        fun fmtNow() = stack.lastOrNull()?.fmt ?: PLAIN

        // the paragraph being written
        val cur = StringBuilder()
        val runs = ArrayList<Triple<Int, Int, Fmt>>()
        val imgs = ArrayList<RichImage>()
        var heading = 0; var align = 'l'; var quote = 0; var pre = 0
        var pendingMarker = ""; var listLevel = 0
        class ListCtx(val ordered: Boolean, var n: Int)
        val lists = ArrayList<ListCtx>()
        // tables
        var tableDepth = 0; var tIdx = -1; var rIdx = -1; var cIdx = -1
        var rowHeader = false; var cellSpan = 1; var cellBack: Int? = null; var inCell = false; var inThead = false; var cellFilled = false
        var widths = emptyList<Float>()

        fun finish(closingCell: Boolean = false) {
            val text = cur.toString().trimEnd(' ', '\t')
            // an empty cell is kept (once) so the table keeps its shape; other empty paragraphs are dropped
            if (text.isBlank() && imgs.isEmpty() && !(closingCell && inCell && !cellFilled)) { cur.setLength(0); runs.clear(); return }
            val start = b.sb.length
            val clean = if (text.isBlank()) "" else text
            b.sb.append(clean)
            runs.forEach { (s, e, f) -> b.style(start + minOf(s, clean.length), start + minOf(e, clean.length), f) }
            if (clean.isNotEmpty()) b.sb.append("\n")
            val where = if (inCell && tableDepth >= 1) Where(tIdx, rIdx, cIdx, rowHeader, cellSpan, cellBack, widths) else null
            if (where != null) cellFilled = true
            if (clean.isNotEmpty() || imgs.isNotEmpty() || where != null)
                b.add(RichBlock.Para(start, start + clean.length, heading, pendingMarker, if (pendingMarker.isNotEmpty()) listLevel else quote,
                    align, null, quote > 0, imgs.toList()), where)
            if (clean.isNotEmpty() || imgs.isNotEmpty()) pendingMarker = ""
            cur.setLength(0); runs.clear(); imgs.clear()
        }

        fun text(raw: String) {
            var t = entities(raw)
            if (pre == 0) {
                t = t.replace(Regex("[ \\t\\r\\n\\f]+"), " ")
                if (cur.isEmpty() || cur.last() == ' ' || cur.last() == '\n') t = t.trimStart(' ')
            }
            if (t.isEmpty()) return
            runs += Triple(cur.length, cur.length + t.length, fmtNow())
            cur.append(t)
        }

        fun push(tag: String, a: Map<String, String>) {
            var f = fmtNow()
            when (tag) {
                "b", "strong", "th", "dt" -> f = f.copy(bold = true)
                "i", "em", "cite", "var", "dfn" -> f = f.copy(italic = true)
                "u", "ins" -> f = f.copy(underline = true)
                "s", "strike", "del" -> f = f.copy(strike = true)
                "sup" -> f = f.copy(script = 1)
                "sub" -> f = f.copy(script = -1)
                "code", "kbd", "tt", "samp" -> f = f.copy(mono = true)
                "small" -> f = f.copy(size = 0.85f)
                "big" -> f = f.copy(size = 1.15f)
                "a" -> if (a["href"] != null && !a["href"]!!.startsWith("#")) f = f.copy(underline = true, color = 0xFF1565C0.toInt())
                "mark" -> f = f.copy(back = 0xFFFFF59D.toInt())
                "figcaption", "caption" -> f = f.copy(italic = true)
            }
            val st = a["style"]
            css(st, "font-weight")?.let { w -> if (w == "bold" || w == "bolder" || (w.toIntOrNull() ?: 0) >= 600) f = f.copy(bold = true) else if (w == "normal") f = f.copy(bold = false) }
            css(st, "font-style")?.let { if (it == "italic" || it == "oblique") f = f.copy(italic = true) }
            css(st, "text-decoration")?.let { if (it.contains("underline")) f = f.copy(underline = true); if (it.contains("line-through")) f = f.copy(strike = true) }
            (css(st, "color") ?: a["color"].takeIf { tag == "font" })?.let { c -> color(c)?.let { f = f.copy(color = it) } }
            css(st, "background-color")?.let { c -> if (tag !in setOf("td", "th", "tr", "table")) color(c)?.let { f = f.copy(back = it) } }
            css(st, "vertical-align")?.let { if (it == "super") f = f.copy(script = 1) else if (it == "sub") f = f.copy(script = -1) }
            stack += Frame(tag, f)
        }

        fun pop(tag: String) {
            val i = stack.indexOfLast { it.tag == tag }
            if (i >= 0) while (stack.size > i) stack.removeAt(stack.lastIndex)
        }

        val tok = Regex("<!--.*?-->|<!\\[CDATA\\[(.*?)]]>|<(/?)([A-Za-z][\\w:.-]*)((?:[^>\"']|\"[^\"]*\"|'[^']*')*?)(/?)>|<[!?][^>]*>|([^<]+)",
            RegexOption.DOT_MATCHES_ALL)
        var skip: String? = null
        for (m in tok.findAll(html)) {
            val g = m.groupValues
            if (skip != null) { if (g[2] == "/" && g[3].lowercase().substringAfter(':') == skip) skip = null; continue }
            when {
                g[6].isNotEmpty() -> text(g[6])
                g[1].isNotEmpty() -> text(g[1])
                g[3].isEmpty() -> {}
                else -> {
                    val tag = g[3].lowercase().substringAfter(':')
                    val closing = g[2] == "/"
                    val selfClose = g[5] == "/" || tag in VOID
                    if (!closing && tag in SKIP && !selfClose) { skip = tag; continue }
                    val a = if (closing) emptyMap() else hattrs(g[4])
                    if (closing) {
                        if (tag in BLOCK) finish(closingCell = (tag == "td" || tag == "th") && tableDepth == 1)
                        when (tag) {
                            "h1", "h2", "h3", "h4", "h5", "h6" -> heading = 0
                            "blockquote" -> quote = maxOf(0, quote - 1)
                            "pre" -> pre = maxOf(0, pre - 1)
                            "ul", "ol" -> { if (lists.isNotEmpty()) lists.removeAt(lists.lastIndex); listLevel = lists.size; pendingMarker = "" }
                            "thead" -> inThead = false
                            "li" -> pendingMarker = ""
                            "td", "th" -> if (tableDepth == 1) inCell = false
                            "table" -> { tableDepth = maxOf(0, tableDepth - 1); if (tableDepth == 0) inCell = false }
                        }
                        if (tag in setOf("p", "div", "td", "th", "li", "center", "h1", "h2", "h3", "h4", "h5", "h6")) align = 'l'
                        pop(tag)
                        continue
                    }
                    if (tag in BLOCK) finish()
                    when (tag) {
                        "br" -> { runs += Triple(cur.length, cur.length + 1, fmtNow()); cur.append('\n') }
                        "img", "image" -> {
                            val src = a["src"] ?: a["xlink:href"] ?: a["href"]
                            if (src != null && !src.startsWith("data:")) {
                                val w = a["width"]?.filter { it.isDigit() || it == '.' }?.toFloatOrNull() ?: 0f
                                val h = a["height"]?.filter { it.isDigit() || it == '.' }?.toFloatOrNull() ?: 0f
                                imgs += RichImage(resolve(dir, src), if (w > 0 && h > 0) h / w else 0f, w * 0.75f)
                            }
                            a["alt"]?.takeIf { it.isNotBlank() && src == null }?.let { text(it) }
                        }
                        "h1", "h2", "h3", "h4", "h5", "h6" -> heading = tag[1].digitToInt()
                        "blockquote" -> quote++
                        "pre" -> pre++
                        "ul", "ol" -> { lists += ListCtx(tag == "ol", (a["start"]?.toIntOrNull() ?: 1) - 1); listLevel = lists.size }
                        "li" -> {
                            val l = lists.lastOrNull()
                            pendingMarker = if (l == null) "•" else if (l.ordered) { l.n++; "${a["value"]?.toIntOrNull()?.also { l.n = it } ?: l.n}." }
                                            else if (lists.size % 2 == 0) "◦" else "•"
                        }
                        "table" -> {
                            tableDepth++
                            if (tableDepth == 1) {
                                tIdx++; rIdx = -1; widths = emptyList()
                            }
                        }
                        "thead" -> inThead = true
                        "tr" -> if (tableDepth == 1) { rIdx++; cIdx = -1; rowHeader = inThead }
                        "td", "th" -> if (tableDepth == 1) {
                            cIdx++; inCell = true; cellFilled = false; cellSpan = a["colspan"]?.toIntOrNull()?.coerceIn(1, 20) ?: 1
                            cellBack = color(css(a["style"], "background-color") ?: css(a["style"], "background") ?: a["bgcolor"])
                            if (tag == "th" && cIdx == 0 && rIdx == 0) rowHeader = true
                        }
                        "hr" -> {}
                    }
                    (css(a["style"], "text-align") ?: a["align"])?.lowercase()?.let { v ->
                        if (tag in BLOCK) align = when (v) { "center" -> 'c'; "right", "end" -> 'r'; "justify" -> 'j'; else -> 'l' }
                    }
                    if (tag == "center") align = 'c'
                    if (!selfClose) push(tag, a)
                }
            }
        }
        finish()
        return RichSection(b.sb.toString(), b.styles, b.blocks)
    }
}

/** Colours that stay readable on the page (dark text colours are lightened in Night, light ones darkened by day). */
object RichColors {
    fun lum(c: Int): Double {
        fun ch(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((c shr 16) and 0xFF) + 0.7152 * ch((c shr 8) and 0xFF) + 0.0722 * ch(c and 0xFF)
    }

    fun mix(a: Int, b: Int, t: Float): Int {
        fun m(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0)
    }

    fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    /** [c] adjusted until it reads well on [bg]. */
    fun readable(c: Int, bg: Int): Int {
        if (contrast(c, bg) >= 4.0) return c
        val toward = if (lum(bg) < 0.4) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        var t = 0.2f
        while (t < 1f) { val m = mix(c, toward, t); if (contrast(m, bg) >= 4.0) return m; t += 0.15f }
        return toward
    }

    /** A cell or paragraph shading shown on this page: light shading becomes a soft tint on a dark page. */
    fun shade(s: Int, page: Int): Int = if (lum(page) < 0.4 && lum(s) > 0.35) mix(page, s, 0.22f) else s

    /** Plain text colour on a background. */
    fun ink(bg: Int) = if (lum(bg) < 0.4) 0xFFDDDDDD.toInt() else 0xFF1E1E1E.toInt()
}
