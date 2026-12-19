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
    /** [long]: short labels in the first column, longer text in the others (a guideline's "Drug | What to give" table). */
    private class Table(val from: Int, val to: Int, val cols: List<Float>, val long: Boolean = false)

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
            // long text beside short labels: the labels (first column) are short, and most rows have a label
            val labels = if (lined.size >= 2) multi.mapNotNull { l -> l.cells.firstOrNull()?.takeIf { kotlin.math.abs(it.x1 - lined[0]) < h * 1.5f } } else emptyList()
            val long = !short && lined.size >= 2 && labels.size * 2 >= multi.size && labels.map { it.text.length }.sorted()[labels.size / 2] <= 30
            if (multi.size >= 3 && (short || long) && numbers && lined.size >= 2) out += Table(i, j, lined, long)
            i = j + 1
        }
        return out
    }

    /** A one-cell line under a row that sits in one of its later columns: the rest of a cell that wrapped. */
    private fun continues(l: Line, header: List<Cell>, h: Float) =
        l.cells.size == 1 && (header.drop(1).any { kotlin.math.abs(it.x1 - l.cells[0].x1) < h * 1.5f } ||
            // a label that wrapped ("Anti platelet" / "therapy"): the first column again, starting with a small letter
            (header.isNotEmpty() && kotlin.math.abs(header[0].x1 - l.cells[0].x1) < h * 1.5f && l.cells[0].text.firstOrNull()?.isLowerCase() == true))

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
            } else if (grid.isNotEmpty() && (row[0].firstOrNull()?.isLowerCase() == true || (t.long && row[0].isEmpty()))) {
                // a row that goes on over several lines: a label that wrapped ("Anti platelet" / "therapy"), or in a long table a line with no label
                row.indices.forEach { n -> if (row[n].isNotEmpty()) grid.last()[n] = (grid.last()[n] + " " + row[n]).trim() }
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
        return numbered >= 3 || ls.count { it.length <= 25 } >= 12
    }
    private val NUM = Regex("\\d+(?:[.,]\\d+)?")

    /** A cell's words as a pattern that allows any spaces or line breaks between them. */
    private fun loose(s: String) = Regex(s.trim().split(Regex("\\s+")).joinToString("\\s*") { Regex.escape(it) })

    /**
     * [text] (the page's text as the library has it) with each table it holds written row by row, from the letters' positions
     * [gs]. Null when there's no table or the table can't be found in the text (then the text is used as it is).
     */
    fun rebuild(text: String, gs: List<Glyph>): String? {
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
