package com.makitian.aipdf

/**
 * Search results without an AI model, easy to scan: grouped by book (best book first), the section name, the few sentences
 * or table rows that best match the question with its words and numbers in bold, a definition first. Shared by both apps.
 */
object ResultKit {
    /** One passage found: its book, folder, kind (pdf, epub…), page and text (a "[section] " label may start it). */
    class In(val fileId: Long, val book: String, val folder: String, val kind: String, val page: Int, val text: String, val rank: Int)

    /** A sentence or table row worth showing. */
    /** [header]: for a table row, the table's first row (its column names). */
    class Line(val text: String, val page: Int, val table: Boolean, val definition: Boolean, val score: Double, val header: String? = null)

    /** One book's results. */
    class Group(val fileId: Long, val book: String, val folder: String, val kind: String, val section: String?, val lines: List<Line>,
                val passages: List<In>, val rank: Int) {
        val matches get() = passages.size
        val hasTable get() = lines.any { it.table } || passages.any { p -> p.text.lines().any(::isRow) }
    }

    private fun isRow(l: String) = l.count { it == '|' } >= 2

    /** Each word of the question as a pattern that also finds its other endings (dose, doses, dosing). */
    fun patterns(terms: List<String>): List<Regex> = terms.filter { it.length >= 2 }.distinct().map { t ->
        Regex("(?i)\\b" + Regex.escape(if (t.length > 5) t.take(t.length - 2) else t) + "[\\p{L}]*")
    }

    private val NUMBER = Regex("(?i)\\b\\d+(?:[.,]\\d+)?(?:\\s*(?:–|-|to)\\s*\\d+(?:[.,]\\d+)?)?\\s*(?:mg|mcg|µg|g|kg|mL|ml|L|mmol|mEq|units?|IU|%|mmHg|hours?|hrs?|h|days?|weeks?|min(?:utes)?)(?:\\s*/\\s*(?:kg|day|dose|h|hr|hour|min|m²|L|dL))*\\b")

    /** Sentences of a passage (table rows stay whole). */
    fun pieces(text: String): List<Pair<String, Boolean>> = piecesWithHeaders(text).map { it.first to it.second }

    /** Sentences and table rows; each row with its table's first row (column names). */
    fun piecesWithHeaders(text: String): List<Triple<String, Boolean, String?>> {
        val out = ArrayList<Triple<String, Boolean, String?>>()
        var header: String? = null; var inTable = false
        for (l in text.lines()) {
            val t = l.trim()
            if (t.isEmpty()) continue
            if (isRow(t)) {
                val row = t.trim('|', ' ').replace(Regex("\\s*\\|\\s*"), " | ")
                if (!inTable) { header = row; inTable = true; continue }
                if (row.length in 3..500) out += Triple(row, true, header)
            } else {
                inTable = false; header = null
                t.split(Regex("(?<=[.!?])\\s+(?=[\\p{Lu}\\d•(])")).map { it.trim() }.filter { it.length in 12..500 }.forEach { out += Triple(it, false, null) }
            }
        }
        return out
    }

    /** Groups passages by book: the best book first, its best few lines, at most [perBook] lines each. */
    fun group(question: String, terms: List<String>, hits: List<In>, perBook: Int = 3): List<Group> {
        val pats = patterns(terms)
        val qWords = patterns(Regex("[\\p{L}\\d]{3,}").findAll(question.lowercase()).map { it.value }.filter { it !in STOP }.toList())
        val topic = qWords.firstOrNull()
        return hits.groupBy { it.fileId }.map { (id, ps) ->
            val sorted = ps.sortedBy { it.rank }
            val lines = sorted.flatMap { p ->
                val (_, body) = AiText.splitLabel(p.text)
                piecesWithHeaders(body).map { (s, row, header) ->
                    val hit = pats.count { it.containsMatchIn(s) }.toDouble() / maxOf(1, pats.size)
                    val q = qWords.count { it.containsMatchIn(s) }.toDouble() / maxOf(1, qWords.size)
                    val def = !row && topic != null && Regex("(?i)^(?:an?\\s+|the\\s+)?" + topic.pattern.removePrefix("(?i)") + "[^.]{0,60}?\\b(?:is|are|refers to|is defined as|means)\\b").containsMatchIn(s)
                    val nums = if (NUMBER.containsMatchIn(s)) 0.15 else 0.0
                    Line(s, p.page, row, def, q * 0.6 + hit * 0.3 + nums + (if (def) 0.5 else 0.0) - p.rank * 0.002, header)
                }
            }.filter { it.score > 0.12 }.distinctBy { it.text.lowercase().take(80) }
            // a definition first, then the best lines in page order
            val best = lines.sortedByDescending { it.score }.take(perBook)
            val def = best.firstOrNull { it.definition }
            val shown = listOfNotNull(def) + best.filter { it !== def }.sortedBy { it.page }
            val first = sorted.first()
            Group(id, first.book, first.folder, first.kind, sorted.firstNotNullOfOrNull { AiText.splitLabel(it.text).first }, shown, sorted, first.rank)
        }.filter { it.lines.isNotEmpty() || it.passages.isNotEmpty() }.sortedBy { it.rank }
    }

    /** [text] with the question's words and the doses/numbers in **bold**, as ranges (start, end) for the apps to style. */
    fun boldRanges(text: String, terms: List<String>): List<IntRange> {
        val r = (patterns(terms).flatMap { p -> p.findAll(text).map { it.range } } + NUMBER.findAll(text).map { it.range }).sortedBy { it.first }
        val out = ArrayList<IntRange>()
        for (x in r) { val l = out.lastOrNull(); if (l != null && x.first <= l.last + 1) out[out.size - 1] = l.first..maxOf(l.last, x.last) else out += x }
        return out
    }

    fun bold(text: String, terms: List<String>): String {
        val rs = boldRanges(text, terms); if (rs.isEmpty()) return text
        val sb = StringBuilder(); var i = 0
        for (r in rs) { sb.append(text, i, r.first).append("**").append(text, r.first, r.last + 1).append("**"); i = r.last + 1 }
        return sb.append(text.substring(i)).toString()
    }

    /** The same results as plain Markdown (for history, copying and sharing). */
    fun markdown(groups: List<Group>, terms: List<String>, unit: (String) -> String): String = buildString {
        append(HEADER).append("\n\n")
        for (g in groups) {
            append("📘 **").append(g.book).append("** · ").append(g.matches).append(if (g.matches == 1) " match" else " matches").append('\n')
            g.section?.let { append("_").append(it).append("_\n") }
            for (l in g.lines) append("- ").append(if (l.header != null) "${l.header}: " else "").append(bold(l.text, terms)).append(" (").append(unit(g.kind)).append(' ').append(l.page).append(")\n")
            append('\n')
        }
    }.trim()

    /**
     * The question and the passages, packed for an online AI (Claude, ChatGPT, Gemini): numbered, with book and page, and an instruction
     * to answer only from them and cite them. At most about [maxChars] characters (the best passages first).
     */
    fun forAi(question: String, groups: List<Group>, unit: (String) -> String, maxChars: Int = 24_000): String {
        val ps = groups.flatMap { g -> g.passages.map { g to it } }.sortedBy { it.second.rank }
        val sb = StringBuilder()
        sb.append("Answer my question using ONLY the passages below, which come from my own books. Cite the passages you use like [2]. ")
            .append("If they don't answer it, say what is missing instead of guessing. Keep doses and numbers exactly as written.\n\n")
            .append("Question: ").append(question.trim()).append("\n\nPassages:\n")
        var n = 0
        for ((g, p) in ps) {
            val (section, body) = AiText.splitLabel(p.text)
            val head = "\n[${n + 1}] ${g.book}, ${unit(g.kind)} ${p.page}" + (section?.let { " ($it)" } ?: "") + "\n"
            if (sb.length + head.length + body.length > maxChars && n > 0) break
            sb.append(head).append(body.trim().take(maxChars)).append('\n'); n++
        }
        return sb.toString().trim()
    }

    const val HEADER = "🔎 **Search results** (no AI model loaded: the best lines from your books)"

    /** A message that holds search results (so the app shows them as results). */
    fun isResults(text: String) = text.startsWith("🔎 **Search results**")

    private val STOP = setOf("what", "which", "when", "where", "who", "why", "how", "the", "and", "for", "with", "does", "is", "are", "of", "in", "a",
        "an", "to", "on", "do", "can", "should", "give", "given", "tell", "me", "about", "from", "that", "this", "patient", "patients")
}
