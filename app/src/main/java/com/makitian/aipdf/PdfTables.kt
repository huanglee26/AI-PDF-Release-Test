package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs). Pure Kotlin.

/**
 * Tables on PDF pages, read row by row. A PDF's text runs a table's cells together ("Cefalexin 25 mg/kg every 6 hours 500 mg
 * every 6 hours 5 days"), so a small AI can take a number from the wrong column. From the position of each letter, the rows and
 * columns are found again and written the way Word tables already are: | Drug: Cefalexin | Children: 25 mg/kg every 6 hours | …
 * Used on the pages given to the AI, when the answer is written (the library itself isn't read again).
 */
object PdfTables {
    /** One letter and its box (any units, y growing downwards). */
    class Glyph(val c: Char, val x1: Float, val y1: Float, val x2: Float, val y2: Float)

    private class Cell(val text: String, val x1: Float, val x2: Float)
    private class Line(val y: Float, val cells: List<Cell>) { val text get() = cells.joinToString("  ") { it.text } }

    /** The page's lines, each split into cells where there is a wide gap. */
    private fun lines(gs: List<Glyph>): Pair<List<Line>, Float> {
        val ok = gs.filter { !it.c.isWhitespace() && it.x2 > it.x1 && it.y2 > it.y1 }
        if (ok.size < 20) return emptyList<Line>() to 0f
        val h = ok.map { it.y2 - it.y1 }.sorted()[ok.size / 2]
        // a line: letters whose boxes overlap it top to bottom (a full stop or a raised "+" sits low or high, but still on the line)
        val rows = ArrayList<MutableList<Glyph>>()
        val tops = ArrayList<Float>(); val bottoms = ArrayList<Float>()
        for (g in ok.sortedBy { (it.y1 + it.y2) / 2 }) {
            val k = rows.lastIndex
            val over = if (k >= 0) minOf(g.y2, bottoms[k]) - maxOf(g.y1, tops[k]) else 0f
            if (k >= 0 && over >= (g.y2 - g.y1) * 0.5f) { rows[k] += g; tops[k] = minOf(tops[k], g.y1); bottoms[k] = maxOf(bottoms[k], g.y2) }
            else { rows += mutableListOf(g); tops += g.y1; bottoms += g.y2 }
        }
        // the page's usual gap between words: a column gap must be much wider, so a word or a number is never split
        val gaps = rows.flatMap { r -> r.sortedBy { it.x1 }.zipWithNext { a, b -> b.x1 - a.x2 } }.filter { it > h * 0.12f && it < h * 1.1f }.sorted()
        val wordGap = gaps.getOrNull(gaps.size / 2) ?: (h * 0.3f)
        val colGap = maxOf(h * 1.1f, wordGap * 3f)
        val out = rows.mapIndexed { i, r ->
            val sorted = r.sortedBy { it.x1 }
            val cells = ArrayList<Cell>()
            val sb = StringBuilder(); var cx1 = sorted[0].x1; var lastX2 = sorted[0].x1
            var prev: Char? = null
            for (g in sorted) {
                val gap = g.x1 - lastX2
                // never between the parts of a number ("2.0", "1,840")
                val inNumber = prev != null && (prev.isDigit() || prev == '.' || prev == ',') && (g.c.isDigit() || g.c == '.' || g.c == ',')
                if (sb.isNotEmpty() && gap > colGap && !inNumber) { cells += Cell(sb.toString(), cx1, lastX2); sb.setLength(0); cx1 = g.x1 }
                else if (sb.isNotEmpty() && gap > h * 0.18f && !inNumber) sb.append(' ')
                sb.append(g.c); lastX2 = maxOf(lastX2, g.x2); prev = g.c
            }
            cells += Cell(sb.toString(), cx1, lastX2)
            Line((tops[i] + bottoms[i]) / 2, cells)
        }
        return out to h
    }

    /** A block of lines laid out in columns: at least a header and 2 rows, short cells, numbers in the rows. */
    private class Table(val from: Int, val to: Int, val cols: List<Float>)

    private fun tables(ls: List<Line>, h: Float): List<Table> {
        val out = ArrayList<Table>()
        var i = 0
        while (i < ls.size) {
            if (ls[i].cells.size < 2) { i++; continue }
            var j = i
            while (j + 1 < ls.size && ls[j + 1].y - ls[j].y < h * 3f && (ls[j + 1].cells.size >= 2 || continues(ls[j + 1], ls[i].cells, h))) j++
            val block = ls.subList(i, j + 1)
            val multi = block.filter { it.cells.size >= 2 }
            val cells = multi.flatMap { it.cells }
            val short = cells.map { it.text.length }.sorted().let { it[it.size / 2] } <= 30
            val numbers = multi.count { l -> l.cells.any { c -> c.text.any { it.isDigit() } } } * 2 >= multi.size
            // the columns: cell starts that line up in at least half the rows
            val starts = cells.map { it.x1 }.sorted()
            val cols = ArrayList<MutableList<Float>>()
            starts.forEach { x -> if (cols.isNotEmpty() && x - cols.last().last() < h * 1.5f) cols.last() += x else cols += mutableListOf(x) }
            val lined = cols.filter { it.size * 2 >= multi.size }.map { it.average().toFloat() }
            if (multi.size >= 3 && short && numbers && lined.size >= 2) out += Table(i, j, lined)
            i = j + 1
        }
        return out
    }

    /** A one-cell line under a row that sits in one of its later columns: the rest of a cell that wrapped. */
    private fun continues(l: Line, header: List<Cell>, h: Float) =
        l.cells.size == 1 && header.drop(1).any { kotlin.math.abs(it.x1 - l.cells[0].x1) < h * 1.5f }

    /** The table written one row per line, with the column names (from the first row, when it has no numbers). */
    private fun rows(ls: List<Line>, t: Table, h: Float): List<String> {
        fun col(c: Cell) = t.cols.indices.minByOrNull { kotlin.math.abs(t.cols[it] - c.x1) } ?: 0
        val grid = ArrayList<Array<String>>()
        for (k in t.from..t.to) {
            val l = ls[k]
            val row = Array(t.cols.size) { "" }
            l.cells.forEach { c -> val n = col(c); row[n] = (row[n] + " " + c.text).trim() }
            if (l.cells.size == 1 && grid.isNotEmpty() && continues(l, ls[t.from].cells, h)) {
                val n = col(l.cells[0]); grid.last()[n] = (grid.last()[n] + " " + l.cells[0].text).trim()
            } else grid += row
        }
        val head = grid.first().takeIf { r -> r.none { c -> c.any { it.isDigit() } } && r.count { it.isNotEmpty() } >= 2 }
        val body = if (head != null) grid.drop(1) else grid
        return body.map { r ->
            "| " + r.indices.filter { r[it].isNotEmpty() }.joinToString(" | ") { k -> head?.get(k)?.takeIf { it.isNotEmpty() }?.let { "$it: ${r[k]}" } ?: r[k] } + " |"
        }
    }

    private fun sig(s: String) = s.filter { it.isLetterOrDigit() || it in ".,%/+-–<>≥≤" }.toList().sorted()

    private val SHORT_WORDS = setOf("a", "an", "as", "at", "be", "by", "do", "if", "in", "is", "it", "no", "of", "on", "or", "so", "to", "up", "we",
        "mg", "kg", "ml", "dl", "iv", "im", "po", "bp", "hr", "rr", "k", "na", "cl", "ca", "mm", "cm", "g", "l", "x", "vs", "id", "tb", "hb", "ct", "ecg")

    /**
     * Text whose words are broken up ("s erum", "c ardi ac p ati ents"): a scanned page's text layer with uneven spacing.
     * True when more than 1 in 6 words is a stray one or two letters.
     */
    fun uneven(text: String): Boolean {
        val ws = Regex("[A-Za-z]+").findAll(text).map { it.value }.toList()
        if (ws.size < 20) return false
        return ws.count { it.length <= 2 && it.lowercase() !in SHORT_WORDS }.toDouble() / ws.size > 1.0 / 6
    }

    /** Worth looking for a table on this page (several short lines with numbers, or many very short lines): a quick check while reading books. */
    fun likely(text: String): Boolean {
        val ls = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val numbered = ls.count { l -> l.length < 140 && NUM.findAll(l).count() >= 2 }
        return numbered >= 3 || ls.count { it.length <= 25 } >= 12 || ls.any { CAPTION.containsMatchIn(it) }
    }

    // ---------------- tables with a caption ("TABLE 86.2 …") whose cells run over several lines ----------------

    private val CAPTION = Regex("^(?:TABLE|Table)\\s+[A-Z]?\\d+(?:[.\\-–]\\d+)*\\b")
    private val AFTER = Regex("^(?:Abbreviations?|Notes?|Sources?|Adapted|Reprinted|Reproduced|Modified|FIGURE|Figure|TABLE|Table|BOX|Box)\\b|^[*†‡§¶]\\s*\\p{L}")
    private val VALUE = Regex("^[<>≤≥~±−–-]?\\s*\\d|^(?:NA|NR|N/A|—|–|-)$")
    private val TIGHT = Regex("(?<=[(\\[]) | (?=[)\\],;]|\\.(?:\\s|$))")

    private class Word(var text: String, val x1: Float, var x2: Float)
    private class Row(val y: Float, val words: List<Word>)
    private class Sheet(val rows: List<Row>, val letter: Float, val space: Float)
    /** [first]: the heading's line; [group]: rows under a group name ("Age group – Under 65"). */
    private class Read(val first: Int, val head: List<String>, val rows: List<List<String>>, val group: Map<Int, String>)

    private fun said(ws: List<Word>) = ws.joinToString(" ") { it.text }.replace(TIGHT, "")
    private fun <T : Comparable<T>> middle(l: List<T>) = l.sorted()[l.size / 2]
    private fun numeric(c: Char) = c in '0'..'9' || c == '.' || c == ','

    /** The page's lines as words. Text printed sideways along the edge is left out; raised letters stay with the line they touch. */
    private fun sheet(gs: List<Glyph>): Sheet? {
        val ok = gs.filter { !it.c.isWhitespace() && it.x2 > it.x1 && it.y2 > it.y1 }
        if (ok.size < 40) return null
        val h = middle(ok.map { it.y2 - it.y1 }); val w = middle(ok.map { it.x2 - it.x1 })
        fun below(a: Glyph, b: Glyph): Boolean {
            val dy = kotlin.math.abs((a.y1 + a.y2) - (b.y1 + b.y2)) / 2
            return minOf(a.x2, b.x2) - maxOf(a.x1, b.x1) > 0.3f * minOf(a.x2 - a.x1, b.x2 - b.x1) && dy > h * 0.15f && dy < h * 3f
        }
        val keep = ArrayList<Glyph>(); var i = 0
        while (i < ok.size) {
            var j = i
            while (j + 1 < ok.size && below(ok[j], ok[j + 1])) j++
            if (j - i >= 4) i = j + 1 else { keep += ok[i]; i++ }
        }
        class Band(val gs: MutableList<Glyph>, var top: Float, var bottom: Float)
        val bands = ArrayList<Band>()
        for (g in keep.sortedBy { (it.y1 + it.y2) / 2 }) {
            val b = bands.lastOrNull()
            if (b != null && minOf(g.y2, b.bottom) - maxOf(g.y1, b.top) >= (g.y2 - g.y1) * 0.5f) { b.gs += g; b.top = minOf(b.top, g.y1); b.bottom = maxOf(b.bottom, g.y2) }
            else bands += Band(mutableListOf(g), g.y1, g.y2)
        }
        val merged = ArrayList<Band>()
        for (b in bands) {
            val a = merged.lastOrNull()
            if (a != null) {
                val small = if (a.gs.size < b.gs.size) a else b
                if (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) > 0.15f * (small.bottom - small.top) && small.gs.size * 4 <= maxOf(a.gs.size, b.gs.size)) {
                    a.gs += b.gs; a.top = minOf(a.top, b.top); a.bottom = maxOf(a.bottom, b.bottom); continue
                }
            }
            merged += b
        }
        val gaps = ArrayList<Float>()
        val rows = merged.map { b ->
            val ws = ArrayList<Word>()
            for (g in b.gs.sortedBy { it.x1 }) {
                val c = if (g.c == '\u0002' || g.c == '￾' || g.c == '­') '-' else g.c
                val last = ws.lastOrNull(); val gap = if (last != null) g.x1 - last.x2 else 0f
                // a number is never cut ("15%" has a wide space after the narrow 1)
                if (last != null && (gap <= w * 0.3f || gap <= w * 0.6f && numeric(last.text.last()) && numeric(c))) { last.text += c; last.x2 = maxOf(last.x2, g.x2) }
                else { if (last != null) gaps += gap; ws += Word(c.toString(), g.x1, g.x2) }
            }
            Row(middle(b.gs.map { it.y2 }), ws)
        }
        val usual = gaps.filter { it < w * 2.5f }
        return Sheet(rows, w, if (usual.isEmpty()) w * 0.5f else middle(usual))
    }

    /**
     * A narrow letter leaves a wide space after it ("SPG1 1", "I nfancy"): two words that the page's own text writes as one are one.
     */
    private fun joined(s: Sheet, text: String): Sheet {
        val page = " " + text.replace(Regex("\\s+"), " ") + " "
        return Sheet(s.rows.map { r ->
            val out = ArrayList<Word>()
            for (x in r.words) {
                val a = out.lastOrNull()
                if (a != null && x.x1 - a.x2 <= s.letter * 1.3f && !page.contains(a.text + " " + x.text) && page.contains(a.text + x.text)) { a.text += x.text; a.x2 = maxOf(a.x2, x.x2) }
                else out += Word(x.text, x.x1, x.x2)
            }
            Row(r.y, out)
        }, s.letter, s.space)
    }

    private fun split(ws: List<Word>, gap: Float): List<List<Word>> {
        val out = ArrayList<MutableList<Word>>()
        for (x in ws) if (out.isNotEmpty() && x.x1 - out.last().last().x2 <= gap) out.last() += x else out += mutableListOf(x)
        return out
    }

    private val MARK = Regex("^[*†‡§¶#]+$")
    /** The column names on a line; a footnote mark standing alone ("CHARACTERISTICS †") belongs to the name before it. */
    private fun titles(ws: List<Word>, gap: Float): List<List<Word>> {
        val out = ArrayList<List<Word>>()
        for (c in split(ws, gap)) if (out.isNotEmpty() && c.all { MARK.matches(it.text) }) out[out.lastIndex] = out.last() + c else out += c
        return out
    }

    /**
     * The table under the caption on line [at]: the columns from the empty space between them, the rows from the first column
     * (a line set in from the edge goes on with the row above) or from the wider space between rows. Null when that isn't clear.
     */
    private fun read(s: Sheet, at: Int): Read? {
        val w = s.letter; val gap = s.space; val big = maxOf(gap * 2.4f, w * 1.3f)
        val k0 = (at + 1..minOf(at + 4, s.rows.lastIndex)).firstOrNull { split(s.rows[it].words, big).size >= 2 } ?: return null
        // names over several lines: the columns come from the fullest of them ("CHILDHOOD … NEUROIMAGING" above "HSP FORM  HSP TYPE  …")
        var k = k0; var most = titles(s.rows[k0].words, big).size
        for (q in k0 + 1..minOf(k0 + 3, s.rows.lastIndex - 1)) {
            val c = titles(s.rows[q].words, big).size; val below = s.rows[q + 1].y - s.rows[q].y
            if (c > most && (k0 until q).all { (s.rows[it + 1].y - s.rows[it].y) * 1.15f < below }) { k = q; most = c }
        }
        val heads = titles(s.rows[k].words, big); val n = heads.size
        val plain = heads.map { c -> c.filter { !MARK.matches(it.text) }.ifEmpty { c } }
        var left = FloatArray(n) { plain[it].first().x1 }; var right = FloatArray(n) { plain[it].last().x2 }
        // a line's words put into the columns (null: it runs across them)
        fun place(ws: List<Word>): List<List<Word>>? {
            val l = left.copyOf(); val r = right.copyOf(); val put = List(n) { ArrayList<Word>() }
            for (x in ws) {
                var hit = (0 until n).filter { x.x1 < r[it] + gap && x.x2 > l[it] - gap }
                if (hit.size > 1) { hit = hit.filter { x.x1 < r[it] && x.x2 > l[it] }; if (hit.size != 1) return null }
                val c = hit.firstOrNull() ?: (0 until n).minByOrNull { maxOf(l[it] - x.x2, x.x1 - r[it]) } ?: return null
                l[c] = minOf(l[c], x.x1); r[c] = maxOf(r[c], x.x2)
                if ((0 until n - 1).any { r[it] + gap * 0.6f > l[it + 1] }) return null
                put[c] += x
            }
            // running text goes from one column into the next with ordinary spaces
            val steps = (0 until n - 1).filter { put[it].isNotEmpty() && put[it + 1].isNotEmpty() }
            if (steps.isNotEmpty() && steps.all { put[it + 1].first().x1 - put[it].last().x2 < gap * 1.6f }) return null
            left = l; right = r
            return put
        }
        val above = (k0 until k).map { place(s.rows[it].words) ?: return null }
        class Got(val space: Float, val cells: List<List<Word>>)
        val got = ArrayList<Got>(); var y = s.rows[k].y
        for (j in k + 1..s.rows.lastIndex) {
            val line = s.rows[j]
            if (AFTER.containsMatchIn(said(line.words))) break
            val d = line.y - y
            if (got.isNotEmpty() && d > 2.4f * middle(got.map { it.space })) break
            val put = place(line.words)
            // the end must be a new line at the left edge, below a finished row; anything else means the table was misread
            if (put == null) { if (line.words.first().x1 > left[0] + w * 2) return null; break }
            got += Got(d, put); y = line.y
        }
        if (got.size < 2) return null
        val pitch = got.map { it.space }.sorted()[got.size / 5]
        // column names over several lines: the wider space comes after their last line
        var more = 0
        if (got[0].space <= pitch * 1.2f) {
            more = (1 until minOf(4, got.size - 1)).firstOrNull { got[it].space > pitch * 1.2f } ?: 0
            if (got.take(more).any { g -> g.cells.all { it.isNotEmpty() } }) more = 0
        }
        val head = List(n) { c -> (above.map { it[c] } + listOf(heads[c]) + got.take(more).map { it.cells[c] }).filter { it.isNotEmpty() }.joinToString(" ") { said(it) } }
        val body = got.drop(more)
        val edge = FloatArray(n) { c -> body.mapNotNull { it.cells[c].firstOrNull()?.x1 }.minOrNull() ?: 0f }
        fun setIn(g: Got, c: Int) = g.cells[c].isNotEmpty() && g.cells[c].first().x1 - edge[c] > w * 0.45f
        val hanging = body.any { setIn(it, 0) } || body.sumOf { g -> (1 until n).count { setIn(g, it) } } >= 3
        val wraps = body.any { it.cells[0].isEmpty() }
        val apart = body.drop(1).filter { it.space > pitch * 1.25f }
        val rows = ArrayList<MutableList<String>>(); val group = HashMap<Int, String>()
        var name: String? = null; var level: Float? = null
        for ((i, g) in body.withIndex()) {
            val named = g.cells[0].isNotEmpty(); val tx = g.cells.map { said(it) }; val others = tx.drop(1).filter { it.isNotEmpty() }
            var fresh = when {
                i == 0 -> true
                hanging -> named && !setIn(g, 0)
                apart.isNotEmpty() && apart.all { it.cells[0].isNotEmpty() } -> g.space > pitch * 1.25f
                !wraps -> true
                else -> return null
            }
            var sub = false
            if (!fresh && named && others.isNotEmpty() && hanging) {
                // a first cell set in, with its own values: a row of a group ("Under 65   40   44"), not the rest of the row above
                val x = g.cells[0].first().x1; val lv = level
                if (lv != null && kotlin.math.abs(x - lv) < w * 0.45f) sub = true
                else if (lv == null && rows.last().drop(1).all { it.isEmpty() }) sub = true
                else if (others.all { VALUE.containsMatchIn(it) }) sub = true
                else if ((1 until n).none { setIn(g, it) }) return null
                if (sub) { fresh = true; level = x }
            } else if (fresh) { level = null; name = null }
            if (fresh) {
                if (sub) { val nm = name ?: rows.last()[0]; name = nm; group[rows.size] = nm }
                rows += tx.toMutableList()
            } else tx.forEachIndexed { c, t -> rows.last()[c] = (rows.last()[c] + " " + t).trim() }
        }
        if (rows.count { r -> r.drop(1).any { it.isNotEmpty() } } < 2 || rows.any { it[0].isEmpty() }) return null
        return Read(k0, head, rows, group)
    }

    private fun counted(c: Char) = c.isLetterOrDigit() || c in ".,%/+<>≥≤–"
    private fun letters(s: String) = s.filter(::counted).toList().sorted()
    private val NUMBERS = Regex("\\d+(?:[.,]\\d+)*")
    private fun numbers(s: String) = NUMBERS.findAll(s).map { it.value }.toList().sorted()

    /** The text with the tables [done] written row by row; those in [left] were seen, but aren't clear enough. */
    private class Outcome(val text: String, val done: Set<String>, val left: Set<String>)

    /** Writes every captioned table that can be read for certain into [text]. */
    private fun captioned(text: String, gs: List<Glyph>): Outcome {
        val nothing = Outcome(text, emptySet(), emptySet())
        val s = sheet(gs)?.let { joined(it, text) } ?: return nothing
        // a scanned page's text layer with unevenly spaced letters: left as it is
        if (uneven(s.rows.joinToString("\n") { said(it.words) })) return nothing
        var out = text; val finished = HashSet<String>(); val left = HashSet<String>()
        for ((i, line) in s.rows.withIndex()) {
            val cap = CAPTION.find(said(line.words))?.value ?: continue
            val t = read(s, i)
            if (t == null) { left += cap; continue }
            val title = letters((i until t.first).joinToString(" ") { said(s.rows[it].words) })
            val cells = t.head + t.rows.flatten(); val all = letters(cells.joinToString(" "))
            fun after(from: Int, n: Int): Int { var a = from; var c = 0; while (a < out.length && c < n) { if (counted(out[a])) c++; a++ }; return a }
            // the page's text must hold exactly these letters, signs and numbers right after the caption, or nothing is changed
            var done = false
            for (m in Regex(cap.filter { !it.isWhitespace() }.map { Regex.escape(it.toString()) }.joinToString("\\s*")).findAll(out).toList()) {
                val a = after(m.range.first, title.size); val b = after(a, all.size)
                if (letters(out.substring(m.range.first, a)) != title || letters(out.substring(a, b)) != all) continue
                if (numbers(out.substring(a, b)) != numbers(cells.joinToString(" \n "))) continue
                out = out.substring(0, a).trimEnd() + "\n" + written(t).joinToString("\n") + "\n" + out.substring(b).trimStart()
                done = true; break
            }
            if (done) finished += cap else left += cap
        }
        return Outcome(out, finished, left - finished)
    }

    /** One line per row, with the column names; a long row goes over several lines, each starting with the row's name. */
    private fun written(t: Read): List<String> = t.rows.flatMapIndexed { i, r ->
        val first = t.head[0] + ": " + (t.group[i]?.let { "$it – " } ?: "") + r[0]
        val lines = ArrayList<MutableList<String>>().apply { add(mutableListOf(first)) }
        for (c in 1 until r.size) {
            if (r[c].isEmpty()) continue
            val part = t.head[c] + ": " + r[c]
            if (lines.last().size > 1 && lines.last().sumOf { it.length } + part.length > 700) lines += mutableListOf(first)
            lines.last() += part
        }
        lines.map { "| " + it.joinToString(" | ") + " |" }
    }

    private fun names(text: String) = text.lines().mapNotNull { CAPTION.find(it.trim())?.value }.toSet()

    /** Captioned tables on the whole page, else in each column of a two-column page. */
    private fun captions(text: String, gs: List<Glyph>): Outcome {
        val whole = captioned(text, gs)
        if (whole.done.containsAll(names(text))) return whole
        val ok = gs.filter { !it.c.isWhitespace() && it.x2 > it.x1 }
        val x1 = ok.minOfOrNull { it.x1 } ?: return whole; val x2 = ok.maxOf { it.x2 }; val m = (x2 - x1) * 0.009f
        fun across(x: Float) = ok.count { it.x1 < x + m && it.x2 > x - m }
        val mid = (38..62).map { x1 + (x2 - x1) * it / 100f }.minWithOrNull(compareBy<Float>({ across(it) }, { kotlin.math.abs(it - (x1 + x2) / 2) })) ?: return whole
        if (across(mid) * 5 > ok.size) return whole
        var out = whole
        for (half in listOf(gs.filter { it.x2 <= mid }, gs.filter { it.x1 >= mid })) {
            val o = captioned(out.text, half)
            val done = out.done + o.done
            out = Outcome(o.text, done, out.left + o.left - done)
        }
        return out
    }

    /**
     * A passage of a book read before its tables were understood: when most of its words come from a table on its page, the
     * table's rows instead. Null: the passage stays as it is. [page]: the page's text.
     */
    fun forPassage(passage: String, page: String, gs: List<Glyph>): String? {
        if (passage.lines().any { it.startsWith("| ") }) return null
        val full = captions(page, gs)
        if (full.done.isEmpty()) return if (full.left.isEmpty()) rebuild(passage, gs) else null
        val lines = full.text.lines(); val words = Regex("\\p{L}{4,}").findAll(passage.lowercase()).map { it.value }.toSet()
        if (words.size < 4) return null
        var best: String? = null; var most = 0.6
        var i = 0
        while (i < lines.size) {
            if (!lines[i].startsWith("| ")) { i++; continue }
            var j = i; while (j + 1 < lines.size && lines[j + 1].startsWith("| ")) j++
            val rows = lines.subList(i, j + 1).joinToString("\n"); val low = rows.lowercase()
            val share = words.count { it in low }.toDouble() / words.size
            if (share >= most) {
                // a long table: the whole rows that fit the passage best, in their order (the AI gets about 2,400 characters of a table)
                var room = 2000
                val keep = (i..j).sortedByDescending { r -> val l = lines[r].lowercase(); words.count { it in l } }.filter { r -> (lines[r].length <= room).also { if (it) room -= lines[r].length } }.sorted()
                most = share; best = (if (i > 0) lines[i - 1].takeLast(200) + "\n" else "") + keep.joinToString("\n") { lines[it] } +
                    (if (keep.size < j - i + 1) "\n(The table has more rows on this page.)" else "")
            }
            i = j + 1
        }
        return best?.let { (Regex("^\\[[^\\]]{1,200}\\]\\s*").find(passage)?.value ?: "") + it }
    }
    private val NUM = Regex("\\d+(?:[.,]\\d+)?")

    /** A cell's words as a pattern that allows any spaces or line breaks between them. */
    private fun loose(s: String) = Regex(s.trim().split(Regex("\\s+")).joinToString("\\s*") { Regex.escape(it) })

    /**
     * [text] (the page's text as the library has it) with each table it holds written row by row, from the letters' positions
     * [gs]. Null when there's no table or the table can't be found in the text (then the text is used as it is).
     */
    fun rebuild(text: String, gs: List<Glyph>): String? {
        if (text.lineSequence().any { CAPTION.containsMatchIn(it.trim()) }) {
            val o = captions(text, gs)
            // a captioned table that isn't clear is left as plain text: rows put together wrongly would be worse
            if (o.done.isNotEmpty()) return o.text
            if (o.left.isNotEmpty()) return null
        }
        val (ls, h) = lines(gs)
        if (ls.isEmpty()) return null
        // a scanned page's text layer with unevenly spaced letters ("s erum", "c ardi ac"): left as it is
        if (uneven(ls.joinToString("\n") { it.text })) return null
        var out = text
        var changed = false
        for (t in tables(ls, h).asReversed()) {
            val firstCell = ls[t.from].cells.first().text
            val lastCell = ls[t.to].cells.last().text
            val second = ls[t.from].cells.getOrNull(1)?.text ?: continue
            // the table's first cell, followed soon by its second one, and its last cell after that
            val start = loose(firstCell).findAll(out).firstOrNull { m -> loose(second).find(out, m.range.last + 1)?.let { it.range.first - m.range.last < 200 } == true } ?: continue
            // the last row's first cell, then its last cell (the first time each appears after the start)
            val lastRow = loose(ls[t.to].cells.first().text).find(out, start.range.first) ?: continue
            val end = loose(lastCell).find(out, lastRow.range.first)?.takeIf { it.range.first - start.range.first < 4000 } ?: continue
            val written = rows(ls, t, h)
            if (written.isEmpty()) continue
            // the rows must hold exactly the letters, digits and signs of the text they replace (column names aside), or nothing is changed
            val heads = ls[t.from].cells.map { it.text }
            val named = heads.size >= 2 && heads.none { c -> c.any { it.isDigit() } }
            val body = if (named) written.joinToString(" ") { r -> heads.fold(r) { acc, hd -> acc.replace("$hd:", " ") } } + " " + heads.joinToString(" ")
                else written.joinToString(" ")
            if (sig(out.substring(start.range.first, end.range.last + 1)) != sig(body)) continue
            out = out.substring(0, start.range.first).trimEnd() + "\n" + written.joinToString("\n") + "\n" + out.substring(end.range.last + 1).trimStart()
            changed = true
        }
        return if (changed) out else null
    }
}
