package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs).
// How answers are asked for and checked: the prompts, the number check, and repeat detection. Pure Kotlin.

/**
 * One source passage for the AI: book name, its unit ("p.", "ch."…), page, text, and whether it's a children's book.
 * [ref] is the app's own record of the passage (handed back when the answer is done).
 */
class Src(val book: String, val unit: String, val page: Int, val text: String, val pediatric: Boolean = false, val ref: Any? = null) {
    fun with(text: String) = Src(book, unit, page, text, pediatric, ref)
}

object AnswerKit {
    private fun norm(l: String) = l.lowercase().replace(Regex("\\[[\\d,\\s]+\\]|[^a-z0-9]+"), " ").trim()

    /** True when the text keeps repeating: a line seen 3 times, or the last stretch already written twice before. */
    fun looping(sb: CharSequence): Boolean {
        val s = sb.toString()
        // a number that runs on ("10000000", "0.7777777"): the model is stuck on digits
        if (RUN_ON.containsMatchIn(s)) return true
        val lines = s.lines().map(::norm).filter { it.length > 20 }
        if (lines.groupingBy { it }.eachCount().values.any { it >= 3 }) return true
        if (s.length < 400) return false
        val tail = s.takeLast(120)
        var n = 0; var i = s.indexOf(tail)
        while (i >= 0 && n < 3) { n++; i = s.indexOf(tail, i + 1) }
        return n >= 3
    }

    private val RUN_ON = Regex("(\\d)\\1{5,}")

    private fun indent(l: String) = l.length - l.trimStart().length
    /** A heading, a label ("**Children:**") or a bullet with points under it: what follows belongs to it. */
    private fun opens(l: String, next: String?): Boolean { val t = l.trim()
        return t.isNotEmpty() && (t.startsWith("#") || t.trimEnd('*', '_', ' ').endsWith(":") || next != null && next.isNotBlank() && indent(next) > indent(l)) }

    /** Keeps the first copy of each repeated line. The same advice under two headings ("Mild", "Severe") is kept under both, unless the AI is stuck (3 times or more). */
    fun unloop(s: String): String {
        val ls = s.lines(); val seen = HashSet<String>(); val times = ls.map(::norm).groupingBy { it }.eachCount(); var part = ""
        return ls.filterIndexed { i, l ->
            val k = norm(l)
            if (opens(l, ls.getOrNull(i + 1))) part = k
            k.length <= 20 || seen.add(if (times.getValue(k) >= 3) k else "$part|$k")
        }.joinToString("\n")
    }
    private const val RULES = """You are a careful study assistant. Answer from the numbered SOURCES.
Rules:
- Answer the question directly first, in 1 to 2 sentences. Then combine what ALL the relevant sources say into one answer; do not just list what each source mentions.
- Each source starts with its book section in [square brackets], e.g. [Roseola › Treatment]. A passage is about its section's topic even when it doesn't repeat the name.
- Put the source number in square brackets after each point or sentence, like [2]. Cite once per point, not after every phrase.
- Never invent numbers, doses or units: every number must come from the sources, from the QUESTION (such as the patient's weight or age), or from a calculation you show.
- Say that something is not covered only if no source addresses it. Never say the sources don't cover a topic when they give relevant information.
- Sources marked PEDIATRIC are about children: say so when you give their doses or values.
- If something is not in the sources, say so plainly.
- Copy numbers, doses, units, formulas and names exactly as written (use the values in the QUESTION exactly as given). Write everything else in your own clear words, in complete sentences with correct grammar.
- Write the books' short forms in full words (e.g. childn → children, overwt → overweight, w/ → with, pts → patients, yr → years).
- Books often name things differently from the question. If the sources describe the steps of a process, a flowchart, boxes (Box A, Box B...) or a recommended approach, that IS the algorithm or procedure asked for: present it as numbered steps, with "If yes →" / "If no →" branches where the source has them. Write each decision as its own numbered step (a question), then "If yes → …" and "If no → …" on their own lines, saying "go to step N" when the steps continue.
- If the sources only partly answer the question, answer that part and say what is missing. If none of the sources is relevant, reply only: Not found in your library.
- Format with Markdown: **bold** only for key terms, "- " for bullet points, "1. " for steps, "### " for short headings.
- Write symbols as plain characters (→ ≥ ≤ × ± °), never LaTeX such as $\\rightarrow$."""

    /** Settings → AI freedom: how much the model may add beyond your books (always marked). */
    fun freedomRule(freedom: String) = when (freedom) {
        "balanced" -> "FREEDOM: Mostly from the sources. You may add a short explanation from general knowledge to connect facts or explain a term; " +
            "end each such sentence with (general knowledge). Never give numbers or doses from general knowledge."
        "open" -> "FREEDOM: Answer from the sources first. Then you may add a final section \"### 💡 Suggestions (not from your books)\" " +
            "with up to 3 practical points or ideas of your own. Do not put numbers or doses in that section unless the sources give them."
        else -> "FREEDOM: Strict. Use only the sources. Do not add anything from general knowledge."
    }

    fun styleRule(style: String) = when (style) {
        "quick" -> "STYLE: Answer in 2 to 4 sentences (under 120 words). No headings. Never repeat a point."
        "notes" -> "STYLE: Study notes, under 450 words. Start with a one-line summary, then ### headings with at most 10 bullet points in total; bold the key terms; end with ### Key takeaways (2 to 3 bullets). Never repeat a point."
        "simple" -> "STYLE: Explain simply, as to a first-year student, under 220 words. Main idea first, short sentences, and explain any technical term in plain words. Never repeat a point."
        else -> "STYLE: Start with a one-sentence direct answer. Then explain the key points as a list of at most 6 bullet points, each a full sentence, under 320 words in total. Never repeat a point. Only if part of the question is not covered, say so in one short line at the end."
    }

    /** When the question gives values (a weight, an age…), the AI applies the book's formula and shows its working. */
    private const val CALC = "CALCULATION: The QUESTION gives values (such as a weight, age or dose). If a source gives a formula, rule or per-kg amount for this, apply it to those values:\n" +
        "- Write a short section \"### Working\" with one step per line, each as an equation with units. Use only + − × ÷, the source's numbers and the question's values, " +
        "exactly as given; do not change the question's values. When a rule has parts (\"the first …, the next …, each one over …\"), first work out how much falls in " +
        "each part, then use THAT amount in the next step.\n" +
        "  Example of the method (not medical): a taxi charges 40 per km for the first 2 km and 10 per km after that; for a 7 km trip:\n" +
        "  First 2 km × 40 = 80\n  Remaining 7 km − 2 km = 5 km\n  5 km × 10 = 50\n  Total 80 + 50 = 130\n" +
        "- Then give the result in bold with its unit and cite the source of the formula, for example: **Total: 1820 mL/day (about 76 mL/hour)** [1].\n" +
        "- If no source gives a formula for it, say so instead of calculating."

    private const val NO_WORKING = "Do not write a Working section and do not write the formula out again: the app's calculation above is shown to the reader. " +
        "Say in a few sentences what the result means, using what the sources say about it. Don't mention topics the question didn't ask about."

    /** "VALUES FROM THE QUESTION: 36 kg, 4 years", so a small model can't misread "36kg" as 6 kg. */
    fun givenValues(q: String): String? {
        val vs = Regex("(\\d+(?:\\.\\d+)?)\\s*(kg|lbs?|g|mg|mcg|ml|mL|L|years?|yrs?|y/o|yo|months?|mos?|weeks?|wks?|days?|hours?|hrs?|cm|m2|m²|%)(?![A-Za-z])", RegexOption.IGNORE_CASE)
            .findAll(q).map { "${it.groupValues[1]} ${it.groupValues[2]}" }.distinct().toList()
        return if (vs.isEmpty()) null else "VALUES FROM THE QUESTION (use exactly these, unchanged): " + vs.joinToString(", ")
    }

    /** The answer's shape for the kind of question (a dose, a treatment, criteria…). Quick answers stay as a few sentences. */
    fun shape(q: String, style: String): String = if (style == "quick") "" else when (SearchKit.qtype(q)) {
        SearchKit.QType.DOSE -> "FORMAT: Give the dose exactly as the source writes it: drug, amount and unit, route, how often, maximum and duration " +
            "(only the parts the sources give). If it differs for children and adults, or by weight or age, give each on its own line."
        SearchKit.QType.TREAT -> "FORMAT: Give the first-line treatment first, then the alternatives, how long to treat, and when to refer or admit " +
            "(only what the sources say)."
        SearchKit.QType.DIAGNOSE -> "FORMAT: Give the criteria or tests as a numbered list, with the exact cut-off values from the sources."
        SearchKit.QType.SIGNS -> "FORMAT: List the signs and symptoms as bullet points; put warning or danger signs in a list of their own."
        SearchKit.QType.CAUSE -> "FORMAT: Give the main cause first, then the others as bullet points."
        SearchKit.QType.DEFINE -> "FORMAT: Start with a one-sentence definition, then the key features as bullet points."
        SearchKit.QType.COMPARE -> "FORMAT: Compare them in a small table, one row per feature."
        else -> "FORMAT: If the question asks for criteria, steps, causes or a list, use a numbered list. If it asks to compare, use a small table."
    }

    /** Rough length limit (characters) per answer style, a little above the words asked for. */
    fun budget(style: String) = when (style) { "quick" -> 1000; "simple" -> 1700; "notes" -> 3400; else -> 2500 }

    /** Styles that first plan which source answers what ("thinking first"). Careful answers pick the lines first instead. */
    fun plans(style: String) = style == "detailed" || style == "notes"

    /** How tables reach the AI (see RichSection.indexText). */
    const val TABLE_ROWS = "Tables in the sources are written one row per line: | Column: value | Column: value |. " +
        "Take the numbers for a patient only from the row whose range fits them (for example the >20 kg row for 36 kg), and keep each number with its own column."

    private fun isTable(t: String) = t.lines().count { it.trimStart().startsWith("| ") } >= 2

    /** The sources for the prompt, with a total size cap so long questions can't overload the model. */
    private fun sources(q: String, hits: List<Src>, max: Int, firstMax: Int = max, cap: Int? = null) = buildString {
        val words = SearchKit.words(q)
        append("SOURCES:\n")
        // total text is capped: more passages means shorter ones (see Settings → Passages per answer)
        var budget = cap ?: (max * maxOf(5, hits.size) + (firstMax - max))
        hits.forEachIndexed { i, h ->
            // a table is never cut: half a table gives wrong numbers
            val table = isTable(h.text)
            val room = if (table) maxOf(minOf(if (i == 0) firstMax else max, budget), minOf(h.text.length, 2400)) else minOf(if (i == 0) firstMax else max, budget)
            if (room < 150) return@forEachIndexed
            // a long page: the part around the question's words, not just its start
            val text = (if (h.text.length > room) SearchKit.trim(h.text, words, room) else h.text).take(room)
            budget -= text.length
            val peds = if (h.pediatric) " — PEDIATRIC" else ""
            append("[${i + 1}] (${h.book}, ${h.unit} ${h.page}$peds) $text\n\n")
        }
    }

    fun prompt(q0: String, hits: List<Src>, prevQ: String?, prevA: String?, style: String, max: Int, figure: Int = -1, firstMax: Int = max,
               freedom: String = "strict", cap: Int? = null, calc: String = "", facts: Boolean = false, undefined: String? = null) = buildString {
        // "36kg" → "36 kg": small models misread numbers stuck to units
        val q = Calc.spaced(q0)
        append(RULES).append("\n").append(freedomRule(freedom)).append("\n").append(styleRule(style)).append(" ").append(shape(q, style)).append("\n\n")
        if (facts) append("Each source below gives only its lines that answer the question (picked from the book page). Use the ones about exactly what " +
            "was asked; leave out facts about other diseases, drugs or topics.\n\n")
        val before = q.substringAfter(FOLLOWS, "").trim().removeSuffix(")")
        val own = q.substringBefore(FOLLOWS).trim()
        if (before.isNotEmpty() && gives(own)) append("The QUESTION gives the patient's details for this question: \"$before\". Answer that question for this patient ($own): " +
            "use only what fits this age, weight and condition, and start with the amounts for this patient.\n\n")
        else if (before.isNotEmpty() && open(own)) append("The QUESTION is a follow-up and is still about: \"$before\". " +
            "A source about another condition or thing does not answer it: never give its facts as the answer. If no source is about this, reply only: Not found in your library.\n\n")
        if (undefined != null) append("No source says what $undefined is: they only mention it. Do not make up a definition from those mentions. " +
            "Give only what the sources really say about it, each point once, and leave out places that merely name it in a list.\n\n")
        if (figure >= 0) append("The attached image is the page of source [${figure + 1}]. Use it to follow flowcharts, boxes, arrows, tables and figures " +
            "(for a flowchart, give the steps in order with their Yes/No branches), and to read numbers and formulas (fractions, decimal points) " +
            "that the text of a scanned page may have misread. Numbers must still match the sources or the picture.\n\n")
        if (plans(style)) append("First write NOTES: and, in a few short lines, list which source answers which part of the question. " +
            "Then write ANSWER: followed by the answer for the reader.\n\n")
        if (q.any { it.isDigit() }) {
            // the app has worked the sum out: the AI explains it and doesn't redo it (two jobs at once garble a small AI's numbers)
            if (calc.isNotBlank()) append(calc).append("\n").append(NO_WORKING).append("\n")
            else append(CALC).append("\n")
            append(TABLE_ROWS).append("\n"); givenValues(q)?.let { append(it).append("\n") }
            append("\n")
        }
        if (prevQ != null && prevA != null)
            append("EARLIER IN THIS CHAT (only to understand the question, not a source):\nQ: $prevQ\nA: ${prevA.take(500)}\n\n")
        append(sources(q, hits, max, firstMax, cap))
        append("QUESTION: $q")
    }

    fun comparePrompt(q: String, hits: List<Src>, max: Int) = buildString {
        append(RULES).append("\n")
        append("Each SOURCE comes from a different book. Under a ### heading per book, give 1 to 3 bullet points on what it says about the QUESTION. ")
        append("Then add ### Agreements and ### Differences. If a book does not address the question, say so.\n\n")
        append(sources(q, hits, max))
        append("QUESTION: $q")
    }

    fun checkPrompt(q: String, hits: List<Src>, draft: String, max: Int, firstMax: Int = max, freedom: String = "strict") = buildString {
        append("You are checking a DRAFT answer against its SOURCES.\n")
        if (freedom != "strict") append("Keep sentences marked (general knowledge) and any \"Suggestions (not from your books)\" section, " +
            "but remove numbers or doses from them that the sources don't give. Check everything else as below.\n")
        append("Rewrite the draft so that every statement is supported by the sources: remove or correct anything that is not, ")
        append("keep the [n] citations pointing to the right source, keep all numbers exactly as in the sources, fix grammar, ")
        append("and keep the same Markdown format and length. ")
        append("Keep any ### Working section: check that each step uses the source's formula and the QUESTION's values exactly, and keep every step. ")
        append("Say each point once: join points that say the same thing. Output only the corrected answer, one time, without the draft.\n\n")
        append(sources(q, hits, max, firstMax))
        append("QUESTION: $q\n\nDRAFT:\n$draft")
    }

    /** One more try when the app found wrong arithmetic in the working: it lists the steps to redo. */
    fun fixMathPrompt(q: String, hits: List<Src>, draft: String, errors: List<String>, max: Int) = buildString {
        append("You are correcting the ### Working of a DRAFT answer. These steps have wrong arithmetic:\n")
        errors.forEach { append("- ").append(it).append("\n") }
        append("\nRedo the working step by step from the formula in the SOURCES and the values in the QUESTION. Check that each step uses the right amount ")
        append("(for example the amount left over from the step before), that each result is right, and that the total adds up. ")
        append("Keep the rest of the answer and the [n] citations. Output only the corrected answer.\n\n")
        append(sources(q, hits, max))
        append("QUESTION: $q\n\nDRAFT:\n$draft")
    }

    fun followUpPrompt(q: String, answer: String) =
        "A student asked: \"$q\"\nThe answer was:\n${answer.take(1200)}\n\n" +
        "Suggest 3 short follow-up questions the student might ask next about the same topic. " +
        "Each under 12 words, one per line, no numbering, no other text."

    private val ABBREV = listOf(
        "childn" to "children", "overwt" to "overweight", "wt" to "weight",
        "w/o" to "without", "w/" to "with", "pts" to "patients", "pt" to "patient", "yr" to "years", "yrs" to "years",
        "wk" to "week", "wks" to "weeks", "mth" to "month", "mths" to "months", "hr" to "hours", "hrs" to "hours",
        "inj" to "injection", "tab" to "tablet", "tabs" to "tablets", "cap" to "capsule", "caps" to "capsules",
        "soln" to "solution", "susp" to "suspension", "approx" to "approximately", "admin" to "administration",
        "hx" to "history", "tx" to "treatment", "dx" to "diagnosis", "sx" to "symptoms", "infx" to "infection",
        "impairmt" to "impairment",
        "max" to "maximum",
    ).filter { it.first != it.second }
    private val ABBREV_RE = ABBREV.map { (k, v) ->
        Regex("(?<![\\w/])" + Regex.escape(k) + (if (k.endsWith("/")) "" else "(?![\\w/])"), RegexOption.IGNORE_CASE) to v
    }

    // ---------------- the same point said again in other words ----------------

    private val TOKEN = Regex("[\\p{L}\\d](?:[\\p{L}\\d'’.,/%+-]*[\\p{L}\\d%])?")
    private val LITTLE = setOf("a", "an", "the", "and", "or", "of", "in", "on", "at", "to", "for", "by", "with", "as", "is", "are", "was", "were", "be", "been", "being", "it", "its",
        "they", "their", "this", "that", "these", "those", "which", "who", "there", "can", "may", "could", "also", "some", "such", "other", "like", "including", "include", "among",
        // words that tell the reader nothing about the thing itself
        "condition", "conditions", "listed", "considered", "present", "presents", "prominent", "characterized", "characterised", "seen", "found", "various", "alongside",
        "issues", "form", "forms", "mentioned", "described", "known")
    private val NEGATING = setOf("no", "not", "never", "without", "avoid", "except", "unless", "only", "neither", "nor", "cannot", "don't", "doesn't", "isn't", "aren't", "contraindicated")

    /** One sentence of an answer by what it says: its telling words and numbers in order, whether something is denied, and its citations. */
    private class Point(val line: Int, val start: Int, val end: Int, val words: List<String>, val not: Set<String>, val cites: Set<Int>, val alone: Boolean, val indent: Int)

    /** [a]'s words all come in [b], in the same order ("high fever, low platelets" isn't "low fever, high platelets"). */
    private fun within(a: List<String>, b: List<String>): Boolean { var i = 0; for (w in b) if (i < a.size && a[i] == w) i++; return i == a.size }
    /** [a] says nothing that [b] doesn't: same words in order, same numbers, same "not", and no page of its own. */
    private fun covered(a: Point, b: Point) = a.words.size >= 3 && a.not == b.not && b.cites.containsAll(a.cites) && within(a.words, b.words)

    /**
     * Takes out a sentence that only says an earlier one again in other words (or the shorter of the two). Careful on purpose: steps,
     * tables and working are never touched, and points under different headings ("Children", "Adults") aren't compared.
     */
    fun dropRepeats(answer: String): String {
        val lines = answer.lines(); val gone = HashMap<Int, MutableList<IntRange>>()
        val block = ArrayList<Point>()
        fun remove(p: Point) { gone.getOrPut(p.line) { ArrayList() } += p.start until p.end }
        lines.forEachIndexed { li, line ->
            val t = line.trim()
            if (t.isEmpty()) return@forEachIndexed
            // a heading or a label ("**Children:**") starts something new
            if (t.startsWith("#") || t.trimEnd('*', '_', ' ').endsWith(":")) { block.clear(); return@forEachIndexed }
            if (t.startsWith("|") || t.startsWith("_") || t.startsWith(">") || t[0].isDigit() || '=' in t || '→' in t || "⚠" in t) return@forEachIndexed
            val bullet = t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ")
            // a bullet with points of its own under it stays
            val indent = indent(line); val parent = lines.getOrNull(li + 1)?.let { it.isNotBlank() && indent(it) > indent } == true
            // points under one bullet aren't compared with those under another ("- Mild dehydration", "- Severe dehydration")
            if (parent) block.clear() else block.removeAll { it.indent > indent }
            val ends = ArrayList<Int>(); var i = 0
            while (i < line.length) {
                if (line[i] in ".!?") {
                    // the citation after the full stop belongs to the sentence
                    var e = i + 1; CITE.find(line, e)?.takeIf { line.substring(e, it.range.first).isBlank() }?.let { e = it.range.last + 1 }
                    val next = line.substring(e).trimStart()
                    if (e < line.length && line[e] == ' ' && next.isNotEmpty() && next.trimStart('*').firstOrNull()?.isUpperCase() == true) ends += e
                    i = maxOf(e, i + 1)
                } else i++
            }
            ends += line.length
            var a = 0
            for (e in ends) {
                val piece = line.substring(a, e)
                val cites = CITE.findAll(piece).flatMap { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }.toSet()
                val all = TOKEN.findAll(piece.replace(CITE, " ").lowercase()).map { it.value.replace('’', '\'') }.toList()
                val words = all.filter { it !in LITTLE && it !in NEGATING }.map { if (it.length > 4 && it.endsWith("s") && !it.endsWith("ss")) it.dropLast(1) else it }
                val p = Point(li, a, e, words, all.filter { it in NEGATING }.toSet(), cites, bullet && ends.size == 1 && !parent, indent)
                val before = block.firstOrNull { covered(p, it) }
                if (before != null && !parent) remove(p)
                else {
                    // the new one says more than an earlier bullet: that one goes
                    block.filter { it.alone && it.line != li && covered(it, p) }.forEach { remove(it); block -= it }
                    block += p
                }
                a = e
            }
        }
        if (gone.isEmpty()) return answer
        return lines.mapIndexedNotNull { li, line ->
            val cut = gone[li] ?: return@mapIndexedNotNull line
            val kept = StringBuilder(line); cut.sortedByDescending { it.first }.forEach { kept.delete(it.first, it.last + 1) }
            kept.toString().trimEnd().takeIf { k -> k.any { it.isLetterOrDigit() } }?.let { k -> if (line.trimStart().first() in "-*•" && k.trimStart().firstOrNull() !in listOf('-', '*', '•')) " ".repeat(indent(line)) + "- " + k.trim() else k }
        }.joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    /** Tidies an answer: repeated lines and points, the books' short forms written in full, doubled numbers, stuttered "& &". */
    fun tidy(answer: String): String {
        var t = dropRepeats(unloop(answer))
        ABBREV_RE.forEach { (re, v) -> t = t.replace(re) { m -> if (m.value.first().isUpperCase()) v.replaceFirstChar { it.uppercase() } else v } }
        t = t.replace(Regex("(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s+\\1(?![\\d.])"), "$1")
        t = t.replace(Regex("&\\s+&"), "&")
        return t
    }

    /** Math written as LaTeX ($20 \\text{ mL} \\times 10$) turned into plain text (20 mL × 10), which the reader and the checks understand. */
    fun delatex(t0: String): String {
        // a stray "$" left from math markup ("mL/hr$"); "$5" stays
        val t = if (t0.contains('\\')) t0 else t0.replace(Regex("\\$(?!\\d)"), "")
        if (!t.contains('\\')) return t
        // $…$ and $$…$$ around math (only when it holds a LaTeX command, so "$5" stays)
        var s = t.replace(Regex("\\$\\$?([^$\\n]*?)\\$\\$?")) { m -> if (m.groupValues[1].contains('\\')) m.groupValues[1] else m.value }
        repeat(3) {
            s = s.replace(Regex("\\\\(?:text|mathrm|textrm|operatorname)\\s*\\{([^{}]*)\\}"), "$1")
                .replace(Regex("\\\\(?:mathbf|textbf|boldsymbol)\\s*\\{([^{}]*)\\}"), "**$1**")
                .replace(Regex("\\\\(?:dfrac|tfrac|frac)\\s*\\{([^{}]*)\\}\\s*\\{([^{}]*)\\}"), "($1) ÷ ($2)")
        }
        listOf("\\left" to "", "\\right" to "", "\\rightarrow" to "→", "\\Rightarrow" to "⇒", "\\times" to "×", "\\cdot" to "×", "\\div" to "÷",
            "\\approx" to "≈", "\\leq" to "≤", "\\geq" to "≥", "\\le" to "≤", "\\ge" to "≥", "\\pm" to "±", "\\%" to "%", "\\quad" to " ",
            "\\degree" to "°", "^\\circ" to "°", "\\mu" to "µ", "\\to" to "→", "\\," to " ", "\\;" to " ", "\\ " to " ")
            .forEach { (a, b) -> s = s.replace(a, b) }
        return s.replace(Regex("\\$(?!\\d)"), "").replace(Regex("[ \\t]{2,}"), " ")
    }

    /** Books for children (shown as PEDIATRIC so their doses aren't mistaken for adult ones). */
    /**
     * Text the AI engine can take: characters outside the basic set (emoji such as 📘, math letters such as 𝑥) make the
     * engine close the app, so they are left out (a math letter becomes its plain letter when it has one).
     */
    fun forEngine(s: String): String {
        if (s.none { it.isSurrogate() || it == '\u0000' }) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) {
                val cp = Character.toCodePoint(c, s[i + 1])
                // 𝐀–𝟿 (math bold, italic…): the plain letter or digit
                val plain = java.text.Normalizer.normalize(String(Character.toChars(cp)), java.text.Normalizer.Form.NFKC)
                if (plain.length == 1 && !plain[0].isSurrogate()) sb.append(plain)
                i += 2; continue
            }
            if (!c.isSurrogate() && c != '\u0000') sb.append(c)
            i++
        }
        return sb.toString()
    }

    fun pediatric(name: String) = Regex("(?i)p(a)?ediatric|\\bpedia\\b|nelson|neonat|child").containsMatchIn(name)

    fun keywordsPrompt(q: String) = "List up to 8 search keywords, including synonyms, abbreviations and technical terms a textbook would use, " +
            "for finding the answer to this question. Only words for the medical topic itself: diseases, organisms, drugs, tests, procedures. " +
            "No ages, people, places or everyday words. Reply with the keywords only, separated by commas.\nQuestion: $q"

    /**
     * Safety check on the answer: removes citations to sources that don't exist, and marks every number
     * that isn't in the source the sentence cites (or in any source, if it cites none) with ⚠️.
     */
    private val UNITS = setOf("mg", "mcg", "µg", "g", "kg", "ml", "l", "dl", "mmol", "meq", "iu", "u", "units", "unit", "%", "mmhg", "mm", "cm", "h", "hr", "min")
    private val NUM_UNIT = Regex("(?<![\\d./])(\\d+(?:\\.\\d+)?(?:/\\d+(?:\\.\\d+)?)?)(?![\\d])(?!\\.\\d)(\\s*(?:%|[A-Za-zµ][A-Za-zµ/]*))?")

    fun guard(answer0: String, sources: List<String>, question: String = "", whole: Boolean = true, extra: String = ""): String {
        fun norm(s: String) = s.replace(Regex("[\u2013\u2014\u2212]"), "-").replace(Regex("(?<=\\d),(?=\\d{3})"), "").replace('\u00A0', ' ')
        // the arithmetic in the answer is redone in code first; its results (and the question's own values) count as checked
        // checked once already (while it was written): take off the old notes so they aren't added twice
        val clean = answer0.replace(Regex("\\n*_⚠️ marks a number that isn't in the book page it cites\\. Check the original page before using it\\._"), "")
            .replace(Regex("^_⚠️ This answer doesn't use the value you gave \\([^)]*\\)\\. Check it before using it\\._\\n*"), "")
        val (answer, results) = MathCheck.fix(delatex(clean))
        val given = NUM_UNIT.findAll(norm(question)).map { it.groupValues[1] }.toSet()
        val texts = sources.map { norm(it) }
        // also the app's own calculation (Calc), whose numbers are right by construction
        val all = texts.joinToString(" ") + " " + (given + results + MathCheck.CONSTANTS).joinToString(" ") + " " + norm(extra)
        var flagged = false
        val fixed = answer.replace(Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]")) { m ->
            val ok = m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..sources.size }
            if (ok.isEmpty()) "" else "[" + ok.joinToString(", ") + "]"
        }.lines().joinToString("\n") { raw ->
            val line = norm(raw)
            val cited = Regex("\\[([\\d,\\s]+)\\]").findAll(line).flatMap { it.groupValues[1].split(',') }
                .mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..sources.size }.toSet()
            val src = if (cited.isEmpty()) all else cited.joinToString(" ") { texts[it - 1] }
            val body = line.replace(Regex("\\[[\\d,\\s]+\\]"), "").replace(Regex("\\(working this out gives [^)]*\\)"), "")
            fun has(src: String, n: String) = Regex("(?<![\\d./])${Regex.escape(n)}(?![\\d])(?!\\.\\d)(?!/\\d)").containsMatchIn(src)
            val bad = LinkedHashSet<String>()
            // every number (also ratios like 875/125), with the unit after it: a dose is checked even if it's one digit
            NUM_UNIT.findAll(body).forEach { m ->
                val n = m.groupValues[1]
                val unit = Regex("[A-Za-zµ%]+").find(m.groupValues[2])?.value?.lowercase()
                val dose = unit != null && unit in UNITS
                if ((n.length == 1 && !dose) || has(src, n) || has(all, n)) return@forEach
                // never changed, only marked: a "near" book number may belong to another row or another patient
                bad += n
            }
            var out = line
            if (bad.isNotEmpty()) flagged = true
            // mark the number itself, so it's clear which one to check
            out = bad.fold(out) { acc, n -> acc.replace(Regex("(?<![\\d./])${Regex.escape(n)}(?![\\d])(?!\\.\\d)(?!/\\d)(?!\\s*\\**⚠)"), "$n⚠️") }
            if (bad.isEmpty()) raw else out
        }
        // the answer should be about the patient asked about: warn if a weight or age from the question is missing
        val missing = if (!whole || fixed.trimStart().startsWith("Not found", true)) emptyList() else
            Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*(kg|kilos?|years?|yrs?|y/o|months?|mos?|weeks?|wks?|days?)\\b").findAll(norm(question))
                .filter { m -> !Regex("(?<![\\d.])${Regex.escape(m.groupValues[1])}(?![\\d])").containsMatchIn(norm(fixed + " " + extra)) }
                .map { it.value.trim() }.toList()
        val warned = if (missing.isEmpty()) fixed else
            "_⚠️ This answer doesn't use the value you gave (${missing.joinToString(", ")}). Check it before using it._\n\n$fixed"
        return if (flagged) "$warned\n\n_⚠️ marks a number that isn't in the book page it cites. Check the original page before using it._" else warned
    }

    /**
     * Numbers are checked against the books line by line while the answer is written, so a slipped digit
     * is fixed on screen within a line instead of at the very end. Keep one [LiveFix] per answer.
     */
    class LiveFix(private val sources: List<String>, private val question: String = "", private val extra: String = "") {
        private val lineFix = HashMap<String, String>()
        fun apply(t: String): String {
            val cut = t.lastIndexOf('\n')
            if (cut < 0) return t
            val done = t.substring(0, cut).lines().joinToString("\n") { l ->
                if (l.none { it.isDigit() }) l else lineFix.getOrPut(l) { runCatching { guard(l, sources, question, whole = false, extra = extra).substringBefore("\n\n_⚠️") }.getOrDefault(l) }
            }
            return done + t.substring(cut)
        }
    }

    // ---------------- "the sources don't cover…" when they do ----------------

    private val GAP = Regex("(?i)\\b(?:the |these |your )?(?:provided )?(?:sources?|books?|passages?|texts?)\\b[^.\\n]{0,40}?\\b(?:do(?:es)?n['’]t|do(?:es)? not)\\s+" +
        "(?:specifically |explicitly |clearly )?(?:cover|provide|mention|include|contain|address|give|discuss|describe|list|specify|detail)\\s+(?:any |specific |the |details (?:on|about|of) |information (?:on|about|regarding) )*([^.\\n]{6,160})")

    /** One sentence that says the books don't cover something, and that something (the words after "cover"). */
    class Gap(val line: Int, val sentence: String, val topic: String)

    /**
     * Sentences that say the books don't cover something a passage does mention (most of its meaning words are in one passage),
     * like "The sources do not cover additional options for severe exacerbations" when the page lists them.
     */
    fun falseGaps(answer: String, texts: List<String>, question: String = ""): List<Gap> {
        val out = ArrayList<Gap>()
        answer.lines().forEachIndexed { li, line ->
            Regex("[^.!?\\n]+[.!?]?").findAll(line).forEach { m ->
                val g = GAP.find(m.value) ?: return@forEach
                val topic = g.groupValues[1].replace(Regex("\\[[\\d,\\s]+\\]"), "").trim().trimEnd('.', ',', ';')
                val w = meaning(topic)
                if (w.size < 2) return@forEach
                // at least half of its meaning words (and 2 or more) are on one page
                val need = maxOf(2, kotlin.math.ceil(w.size * 0.5).toInt())
                if (texts.any { t -> val k = keys(t); w.count { it in k } >= need })
                    out += Gap(li, m.value.trim(), topic)
            }
        }
        return out
    }

    /** One more look at a part the AI said the books don't cover: answer only that part, or NONE. */
    fun gapPrompt(q: String, topic: String, hits: List<Src>, max: Int) = buildString {
        append(RULES).append("\n")
        append("Answer ONLY this part of the question, in 1 to 4 bullet points (\"- \") with the source number after each, like [2]: ")
        append(topic).append(". If no source says anything about it, reply only: NONE\n\n")
        append(sources(q + " " + topic, hits, max))
        append("QUESTION: $q — the part about: $topic")
    }

    /** The answer with each false "not covered" sentence replaced by what the books do say ([found]; empty: the sentence is just taken out). */
    fun fillGaps(answer: String, found: List<Pair<Gap, String>>): String {
        var t = answer
        found.forEach { (g, add) -> t = t.replace(g.sentence, if (add.isBlank()) "" else "\n" + add.trim() + "\n") }
        return t.lines().filterNot { it.trim() in setOf("-", "*", "•") }.joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    // ---------------- scanned pages ----------------

    // letters read as digits or digits as letters by a scan's text layer ("XIOO" for ×100, "1O0"), a decimal point lost ("4 0;")
    private val MISREAD = Regex("\\b[xX×][IlO]{2,}\\b|\\b\\d+[OIl]+\\d*\\b|\\b[OIl]\\d+\\b|\\b\\d \\d\\b(?=\\s*[;,)]|\\s+(?:mmol|mg|mEq|%))")

    /** A scanned page whose text was read badly: words broken up ("s erum") or digits and letters mixed up ("XIOO"). */
    fun damaged(text: String) = PdfTables.uneven(text) || MISREAD.findAll(text).count() >= 2

    /** The note under an answer that cites such a page. */
    /**
     * A question about a drug's maximum ("maximum dose of amoxicillin per dose") whose answer leaves out the maximum a source gives
     * for that drug ("Amoxicillin | 40 mg/kg/dose | Maximum: 2 g per dose"): a line with the book's maximum, cited. Null otherwise.
     */
    fun maxNote(question: String, answer: String, sources: List<String>): String? {
        if (!Regex("(?i)\\bmax(?:imum|\\.)?\\b|\\bceiling\\b|\\bnot (?:to )?exceed\\b|\\bup to\\b").containsMatchIn(question)) return null
        val names = Regex("[\\p{L}]{5,}").findAll(question.lowercase()).map { it.value }
            .filter { it !in setOf("maximum", "children", "child", "adult", "adults", "doses", "daily", "infant", "patient", "what", "which") }.toList()
        if (names.isEmpty()) return null
        val amount = "(\\d[\\d,]*(?:\\.\\d+)?\\s*(?:mg|mcg|µg|g|mL|units?|IU)(?:\\s*/\\s*(?:kg|day|dose|24\\s*h))*(?:\\s+(?:per|a|each)\\s+(?:dose|day))?)"
        for ((i, s) in sources.withIndex()) for (line in s.lines()) {
            val l = line.lowercase()
            if (names.none { n -> l.contains(n.take(maxOf(5, n.length - 2))) }) continue
            val m = Regex("(?i)\\bmax(?:imum|\\.)?(?:\\s+(?:dose|daily dose|single dose))?\\s*(?:[:|=]\\s*|of\\s+|is\\s+)?$amount").find(line) ?: continue
            val v = m.groupValues[1].trim()
            val num = Regex("\\d[\\d,]*(?:\\.\\d+)?").find(v)!!.value.replace(",", "")
            // already in the answer (as a maximum or at all): nothing to add
            if (Regex("(?<![\\d.])" + Regex.escape(num) + "(?![\\d.])").containsMatchIn(answer.replace(Regex("\\[[\\d,\\s]+]"), "").replace(",", ""))) return null
            return "_The book's maximum: **$v** [${i + 1}]._"
        }
        return null
    }

    fun scanNote(n: List<Int>) = "_Source ${n.joinToString(", ") { "[$it]" }} ${if (n.size == 1) "is a scanned page" else "are scanned pages"} " +
        "whose text may be misread (numbers, decimal points, formulas). Check them on the page itself._"

    // ---------------- follow-ups, the working, and the patient ----------------

    /**
     * A short follow-up ("the weight is 70kg") with the question before it, so the sums and the AI see the whole case:
     * "the weight is 70kg (follow-up to: if the creatinine is 105, what is the gfr of a 65 year old male)". The newest words come first.
     */
    fun followUp(q: String, prevQ: String?): String =
        if (prevQ.isNullOrBlank() || SearchKit.words(q).size >= 5 && !open(q) && !gives(q) || prevQ.contains("(follow-up to:")) q else "$q (follow-up to: $prevQ)"

    private val WORKING = Regex("(?i)^\\s*(#{1,4}\\s*|\\*\\*)?\\s*(working|calculation|computation)s?\\s*:?\\s*(\\*\\*)?\\s*:?\\s*$")

    // a result line: "**BMI: 19.0 kg/m²** [1]"
    private val RESULT_LINE = Regex("^[-*•\\s]*\\**[^.:\\n]{1,60}:\\s*\\**\\s*[\\d.,]+[^.]*$")

    /** A line of working: an equation, a result line, or a short line of numbers with + − × ÷. */
    private fun workingLine(x: String) = x.contains('=') || x.contains('≈') || RESULT_LINE.matches(x) ||
        (x.any { it.isDigit() } && Regex("[×÷*/+−]\\s*\\(?\\d").containsMatchIn(x) && meaning(x).size < 6)

    /**
     * The answer without the AI's working: the "Working" heading and the working lines under it (equations, results).
     * What follows them (an explanation, bullet points, the next heading) stays.
     */
    fun dropWorking(t: String): String {
        val out = ArrayList<String>()
        var skip = false
        for (l in t.lines()) {
            if (WORKING.matches(l)) { skip = true; continue }
            if (skip) {
                val x = l.trim()
                if (x.isEmpty() || workingLine(x)) continue
                skip = false
                if (out.isNotEmpty() && out.last().isNotBlank()) out += ""
            }
            out += l
        }
        return out.joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    /**
     * When the app has done the sum: the AI's own arithmetic in its sentences ("18 kg × 4 mL/kg + … = 88 mL/hr") and remarks about
     * "the prompt" are taken out too, since the box at the top has the working. Other sentences on those lines stay.
     */
    fun dropSums(t: String): String = t.lines().mapNotNull { line ->
        if (line.trimStart().startsWith("|") || line.trimStart().startsWith("#")) return@mapNotNull line
        val parts = Regex("(?<=[.!?])\\s+(?=[A-Z(*])").split(line)
        val keep = parts.filterNot { p -> (p.contains('=') && p.count { it.isDigit() } >= 2 && Regex("[×x*+÷/−-]\\s*\\(?\\d").containsMatchIn(p)) ||
            Regex("(?i)\\bthe (prompt|app calculation|provided calculation)\\b").containsMatchIn(p) }
        when {
            keep.size == parts.size -> line
            keep.isEmpty() || keep.all { it.isBlank() } -> null
            else -> keep.joinToString(" ")
        }
    }.joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim()

    // words just before a number that make it a range or a comparison, not this patient's result
    private val COMPARE = Regex("(?i)([<>≤≥]|\\b(below|above|less than|more than|under|over|between|from|at least|up to|greater|lower|higher|exceeds?|than|normal|range|cut-?offs?|targets?|aim|goal|if)\\b)[^.\\d]{0,20}$")

    /** A result's number and unit pattern: "31.5 kg/m²" → 31.5 and a pattern for "kg/m²" (also written kg/m2). */
    private fun unitPattern(u: String) = u.trim().split(Regex("\\s+")).joinToString("\\s*") { w ->
        Regex.escape(w).replace("²", "\\E(?:²|2|\\^2)\\Q") }.replace("\\Q\\E", "")

    const val CORRECTED_NOTE = "_A result in the AI's text that differed from the app's calculation was changed to the app's (see its working at the top)._"

    /**
     * A sentence giving this patient's result in the same unit as one of the app's [results] ("31.5 kg/m²"), but another number
     * ("… 70 kg and 149 cm is 19.0 kg/m²"), gets the app's number: the app's sum is exact. Ranges and comparisons ("below 18.5 kg/m²"),
     * and units the app gives two different results in, are left alone. Only a sentence about this patient is changed: it has one of
     * the question's own values ("70 kg") or says "patient". Returns the text and whether anything changed.
     */
    fun toApp(answer: String, results: List<String>, question: String): Pair<String, Boolean> {
        val asked = Regex("\\d+(?:\\.\\d+)?").findAll(Calc.spaced(question)).map { it.value }.toSet()
        val parsed = results.mapNotNull { r -> Regex("^\\s*([\\d,]+(?:\\.\\d+)?)\\s+([^()\\d][^()]*?)\\s*(?:\\(|$)").find(r)?.let { m ->
            m.groupValues[1] to m.groupValues[2].trim() } }.filter { it.second.isNotEmpty() && !it.second.startsWith("to ") }
        val byUnit = parsed.groupBy { it.second.lowercase().replace("²", "2") }.filterValues { l -> l.map { it.first }.distinct().size == 1 }
        var text = answer; var changed = false
        // longest units first, so "mL/min/1.73 m²" isn't read as "mL/min"
        for ((_, l) in byUnit.entries.sortedByDescending { it.key.length }) {
            val (num, unit) = l.first()
            val want = num.replace(",", "").toDouble()
            val rx = Regex("(?<![\\d.,])(\\d[\\d,]*(?:\\.\\d+)?)\\s*(?=${unitPattern(unit)}(?![/\\w]))", RegexOption.IGNORE_CASE)
            text = text.lines().joinToString("\n") { line ->
                if (line.trimStart().startsWith("|") || line.trimStart().startsWith("**Calculated")) line
                else rx.replace(line) { m ->
                    val got = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return@replace m.value
                    val before = line.substring(0, m.range.first)
                    val start = maxOf(before.lastIndexOf(". "), before.lastIndexOf("; ")) + 1
                    val end = line.indexOf(". ", m.range.last).let { if (it < 0) line.length else it }
                    val sentence = line.substring(start, end)
                    val patient = Regex("(?i)\\bpatient\\b").containsMatchIn(sentence) ||
                        Regex("(?<![\\d.])(\\d+(?:\\.\\d+)?)(?![\\d.])").findAll(sentence.replace(m.value, " ")).any { it.value in asked }
                    val tol = maxOf(0.051, kotlin.math.abs(want) * 0.006)
                    if (!patient || kotlin.math.abs(got - want) <= tol || COMPARE.containsMatchIn(before) || Regex("[–-]\\s*$").containsMatchIn(before) ||
                        Regex("^\\s*(?:-|–|to)\\s*\\d").containsMatchIn(line.substring(m.range.last + 1))) m.value
                    else { changed = true; m.value.replace(m.groupValues[1], num) }
                }
            }
        }
        return text to changed
    }

    const val GARBLED_NOTE = "_The AI's working had several numbers that aren't in your books, so it was taken out. Check the formula on the source page._"

    /** A Working section with a line of 3 or more ⚠️ numbers (the AI's arithmetic went wrong) is replaced by a short note. */
    fun dropGarbled(t: String): String {
        val ls = t.lines()
        val at = ls.indexOfFirst { WORKING.matches(it) }
        if (at < 0) return t
        val end = (at + 1 until ls.size).firstOrNull { ls[it].trimStart().startsWith("#") || WORKING.matches(ls[it]) } ?: ls.size
        if ((at + 1 until end).none { i -> Regex("⚠").findAll(ls[i]).count() >= 3 }) return t
        return (ls.subList(0, at) + listOf(GARBLED_NOTE) + ls.subList(end, ls.size)).joinToString("\n")
    }

    private val PATIENT = Regex("(?i)\\b(a|an)\\s+(\\d+(?:\\.\\d+)?\\s*-?\\s*(?:kg|kilos?|kilograms?|-?\\s*years?[ -]old|y/?o)\\s+)" +
        "(child|kid|boy|girl|infant|baby|newborn|neonate|toddler|adolescent|teenager|man|woman|adult|elderly (?:man|woman|patient)|male|female)\\b")
    private fun group(w: String) = when (w.lowercase().substringBefore(' ')) {
        "child", "kid", "boy", "girl", "toddler" -> "child"; "infant", "baby", "newborn", "neonate" -> "infant"
        "adolescent", "teenager" -> "adolescent"; "man", "woman", "adult", "elderly", "male", "female" -> "adult"; else -> ""
    }

    /**
     * The patient in the answer is the one asked about: "a 70 kg child" when the question is about a 65-year-old (or doesn't say
     * a child at all) becomes "a 70 kg patient". A man or woman when the question says the other is changed the same way.
     */
    fun samePatient(answer: String, q: String): String {
        val low = q.lowercase()
        val years = Regex("\\b(\\d{1,3})\\s*-?\\s*(?:years?|yrs?|y/?o|year-old)").find(low)?.groupValues?.get(1)?.toIntOrNull()
        val months = Regex("\\b(\\d{1,2})\\s*-?\\s*(?:months?|mos?|weeks?|wks?|days?)\\s*-?\\s*old").containsMatchIn(low)
        val said = SearchKit.ageless(q).lowercase()
        val male = Regex("\\b(male|man|men|boy|he|his|mr)\\b").containsMatchIn(low)
        val female = Regex("\\b(female|woman|women|girl|she|her|mrs|ms|pregnant)\\b").containsMatchIn(low)
        fun fits(noun: String): Boolean {
            val n = noun.lowercase()
            if (Regex("\\b${Regex.escape(n.substringBefore(' '))}").containsMatchIn(low)) return true
            if (n in setOf("man", "male", "boy") && female && !male) return false
            if (n in setOf("woman", "female", "girl") && male && !female) return false
            return when (group(n)) {
                "child" -> (years != null && years < 13) || Regex("\\b(child|children|kid|boy|girl|pediatric|paediatric)").containsMatchIn(said)
                "infant" -> months || (years != null && years < 1) || Regex("\\b(infant|baby|newborn|neonat)").containsMatchIn(said)
                "adolescent" -> (years != null && years in 10..19) || Regex("\\b(adolescent|teen)").containsMatchIn(said)
                "adult" -> (years != null && years >= 18) || Regex("\\b(adult|elderly|man|woman|male|female)").containsMatchIn(said)
                else -> true
            }
        }
        return PATIENT.replace(answer) { m -> if (fits(m.groupValues[3])) m.value else m.groupValues[1] + " " + m.groupValues[2] + "patient" }
    }

    // ---------------- Careful answers: pick the lines first, then write from them ----------------

    private val LABEL = Regex("^\\s*\\[[^\\]\\n]{1,160}\\]\\s*")

    /** A passage split into lines the AI can pick by number: table rows, headings and sentences (very short pieces joined). */
    fun lines(text: String, room: Int = 1400): List<String> {
        val body = text.replace(LABEL, "").take(room)
        val out = ArrayList<String>()
        body.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { l ->
            if (l.startsWith("| ")) { out += l; return@forEach }
            // sentences, but not at decimals ("7.0 mmol") or short forms ("e.g.")
            Regex("(?<=[a-z\\)%][.!?])\\s+(?=[A-Z(])").split(l).map { it.trim() }.filter { it.isNotEmpty() }.forEach { out += it }
        }
        val joined = ArrayList<String>()
        // a few words on their own that aren't a sentence (a cut-off end) go with the line before
        out.forEach { l -> if (joined.isNotEmpty() && l.length < 25 && !l.endsWith(".") && !l.startsWith("| ") && !joined.last().startsWith("| ") && !joined.last().endsWith(":")) joined[joined.lastIndex] = joined.last() + " " + l else joined += l }
        return joined.take(40)
    }

    /** Step 1 of a careful answer: which numbered lines of each source answer the question. */
    fun pickPrompt(q: String, srcs: List<Src>, room: Int = 1400, first: Int = 1) = buildString {
        append("You are choosing the lines of each SOURCE that answer a QUESTION. Each source is split into numbered lines.\n")
        append("Reply with one line per source, in this form:\n[1] 2, 3, 5\n[2] none\n")
        append("List a line if it gives facts the answer needs (names, numbers, doses, steps, criteria, warnings). ")
        append("A line about another disease, drug or topic than the one asked about does not help. ")
        append("Write none if the source doesn't help answer this question. Reply with the list only.\n\n")
        append("SOURCES:\n")
        srcs.forEachIndexed { i, s ->
            append("[${i + first}] (${s.book}, ${s.unit} ${s.page})\n")
            lines(s.text, room).forEachIndexed { j, l -> append("  ${j + 1}) ").append(l).append("\n") }
            append("\n")
        }
        append("QUESTION: ${Calc.spaced(q)}")
    }

    /** The AI's picks: source number → its line numbers (empty = "none"). Sources it skipped are left out. */
    fun parsePick(out: String, first: Int, count: Int): Map<Int, List<Int>> {
        val m = LinkedHashMap<Int, List<Int>>()
        out.lines().forEach { l ->
            val r = Regex("^\\s*\\*{0,2}\\[?(?:source\\s*)?(\\d+)\\]?\\*{0,2}\\s*[:.)\\-–]?\\s*(.*)$", RegexOption.IGNORE_CASE).find(l) ?: return@forEach
            val k = r.groupValues[1].toInt()
            if (k !in first until first + count || k in m) return@forEach
            val rest = r.groupValues[2]
            m[k] = if (Regex("(?i)^\\s*(none|no|nothing|n/a|-)\\b").containsMatchIn(rest)) emptyList()
                else Regex("\\d+").findAll(rest).map { it.value.toInt() }.filter { it in 1..40 }.distinct().toList()
        }
        return m
    }

    /** The lines (from 1) that share at least 2 meaning words with the question, best first (at most 3), with how many. */
    fun matchLines(q: String, text: String, room: Int = 1400): List<Pair<Int, Int>> {
        val w = meaning(q)
        if (w.isEmpty()) return emptyList()
        return lines(text, room).mapIndexed { i, l -> val k = keys(l); (i + 1) to w.count { it in k } }
            .filter { it.second >= 2 }.sortedByDescending { it.second }.take(3)
    }

    /** The source cut down to the picked lines (with the heading line just above a picked line, and the section label). */
    fun facts(s: Src, picked: List<Int>, room: Int = 1400): Src {
        val ls = lines(s.text, room)
        val keep = sortedSetOf<Int>()
        picked.filter { it in 1..ls.size }.forEach { i ->
            keep += i
            val above = ls.getOrNull(i - 2)
            if (above != null && above.length < 70 && !above.trimEnd().endsWith(".") && !above.startsWith("| ")) keep += i - 1
        }
        if (keep.isEmpty()) return s
        val label = LABEL.find(s.text)?.value?.trim()
        return s.with(listOfNotNull(label).plus(keep.map { ls[it - 1] }).joinToString("\n"))
    }

    // ---------------- does the book back up each sentence? ----------------

    private val COMMON = setOf("should", "would", "could", "also", "used", "uses", "given", "give", "include", "includes", "including", "such", "these",
        "those", "which", "within", "after", "before", "more", "most", "less", "need", "needs", "other", "others", "first", "then", "than", "them",
        "they", "will", "while", "where", "there", "here", "each", "every", "only", "very", "some", "when", "what", "into", "onto", "over", "under",
        "both", "either", "like", "make", "makes", "help", "helps", "important", "usually", "often", "always", "patient", "patients", "source",
        "sources", "book", "books", "according", "recommended", "recommends", "based", "however", "therefore", "because", "about", "this", "that",
        "with", "from", "have", "been", "being", "their", "your", "require", "requires", "required", "therapy", "option", "options", "alternative",
        "specific", "specifically", "involves", "involve", "type", "types", "form", "forms", "certain", "various", "includes", "approach",
        "follow-up", "follow", "does", "were")

    private fun key(w: String) = if (w.length > 5) w.take(5) else w

    /** The words of a sentence that carry its meaning, cut to short stems. */
    fun meaning(s: String) = Regex("[\\p{L}][\\p{L}-]{3,}").findAll(s.lowercase()).map { it.value }.filter { it !in COMMON }.map(::key).distinct().toList()

    // words of a question that say what kind of answer is wanted, not what it's about
    private val ASKING = setOf("dose", "doses", "dosage", "treat", "treated", "treatment", "manage", "management", "diagnose", "diagnosed", "diagnosis",
        "signs", "symptoms", "cause", "causes", "child", "children", "adult", "adults", "drug", "drugs", "type", "much", "many", "oral", "rate", "start",
        "started", "line", "effects", "side", "maximum", "minimum", "normal", "define", "definition", "mean", "means", "explain", "describe", "long",
        "often", "common", "commonly", "main", "major", "typical", "usual", "clinical", "features", "presentation", "manifestations", "complications", "list", "tell",
        "test", "tests", "given", "best", "recommended", "infant", "baby", "elderly", "adolescent").map(::key).toSet()

    /** What the question is about: its meaning words without the ones that ask for a kind of answer ("dose", "treatment"…). */
    fun topic(q: String) = WORD.findAll(q.lowercase()).map { it.value }.filter { it !in COMMON && !asks(it) }.map(::key).distinct().toList()
    private val WORD = Regex("[\\p{L}][\\p{L}-]{3,}")
    /** The word asks for a kind of answer ("symptoms", "dose") rather than naming a thing ("complement" isn't "complications"). */
    fun asks(word: String): Boolean { val w = word.lowercase(); val k = key(w)
        return k in ASKING && (k != "compl" || w.startsWith("complica")) && (k != "prese" || w.startsWith("present")) && (k != "effec" || w.startsWith("effect") && w != "effector") }

    /** The same for a question joined to the one before it: its own subject, else that of the one before ("What are the symptoms? (follow-up to: what is cerebral palsy?)"). */
    fun about(q: String): List<String> {
        val i = q.indexOf(FOLLOWS)
        if (i < 0) return topic(q)
        val own = q.substring(0, i)
        return if (open(own) || gives(own)) topic(sought(q.substring(i + FOLLOWS.length))) else topic(own)
    }
    private const val FOLLOWS = "(follow-up to:"

    // two- and three-letter words that aren't the name of anything (TB, UTI, HIV, flu and T3 are)
    private val SMALL = ("a an the is are was be do did does has had can may of in on at to for by with and or if so as it its he she his her him they we us you me my our how who why what " +
        "when not no yes ok any all too now one two new old per day mg ml kg cm mm lb iu mcg hr hrs min yr yrs mo wk vs via iv im po sc pm am bid tid qid prn use see get got let say go up out off " +
        "were else just once well ever even still really exactly but than then due yet age sex man men boy kid ii iii eg ie etc max ave avg far few big bad set put ask").split(' ').toSet()
    // words that fit any subject: "What is the prognosis?", "dose in severe cases"
    private val ANY = ("severe mild moderate acute chronic case cases prevention prevent prevented prognosis risk risks factor factors stage stages spread last lasts work works happen happens safe dangerous serious worse better " +
        "outcome outcomes mortality survival incidence prevalence epidemiology etiology pathophysiology pathogenesis mechanism action indication indications contraindication contraindications precaution precautions interaction interactions " +
        "monitor monitoring difference differences example examples step steps procedure criteria classification investigation investigations laboratory labs finding findings result results duration frequency route onset amount range value values " +
        "percentage history examination physical differential differentials medication medications medicine medicines pregnancy pregnant women woman people person newborn newborns neonate neonates neonatal pediatric older younger male female boys girls kids " +
        "year years month months week weeks day days hour hours daily weekly year-old years-old month-old months-old know avoid check choose disease condition infection disorder illness same next again cure cured curable warning danger " +
        "page pages show tell please thank thanks short shorter simple simply summary summarize table details detail answer question").split(' ').toSet()
    private val NAME = Regex("(?<![\\p{L}\\d])\\p{L}[\\p{L}\\d-]*")
    private val ONE_WORD = Regex("(?i)^\\s*(?:what (?:is|are)|what's|define)\\s+(?:an?\\s+)?[\\p{L}-]+\\s*[?.!]*\\s*$")
    /** Where [q] first names what it is about; null when it doesn't. */
    private fun named(q: String): Int? { val one = ONE_WORD.containsMatchIn(q)
        return NAME.findAll(q.lowercase()).firstOrNull { m ->
            val w = m.value
            w !in SMALL && if (w.length >= 4 && w.none { it.isDigit() }) w !in COMMON && !asks(w) && (one || w !in ANY) else w.length >= 2
        }?.range?.first?.coerceAtMost(q.length) }
    // "Who gets it?", "Can paracetamol make it worse?"; but in "What is dengue and how is it treated?" it is dengue
    private val OBJECT = Regex("(?i)\\b(?:it|them)\\b|\\b(?:this|these|those)\\b(?=\\s*(?:[?.!,]|$|disease|condition|illness|disorder|infection))")
    private val CLAUSE = Regex("(?i)[,;:.?!]|\\b(?:and|or|if|when|while|but|because|since|that|which|where|how|what|why|who|so|as|before|after|until)\\b")
    private val REFERS = Regex("(?i)\\b(?:it|its|they|their|them|this|these|those|he|she|him|her)\\b|\\bthe (?:disease|condition|drug|medicine|infection|patient)\\b")
    // ---- a reply that gives the patient ("7 years old, 24kg, no kidney problems") ----
    private const val N = "\\d+(?:\\.\\d+)?"
    private val BODY = Regex("(?i)(?:\\b(?:aged?|weigh(?:s|ing|t)?|wt|height|ht|body weight)\\s*(?:is|of|:|=)?\\s*)?(?<![\\d.])$N\\s*-?\\s*(?:(?:years?|yrs?|y/?o|y|months?|mos?|weeks?|wks?|days?)(?:[\\s-]*(?:old|of age))?|kgs?|kilos?|kilograms?|lbs?|pounds?|cm)\\b|\\bage[d:]?\\s*(?:is|of)?\\s*\\d{1,3}\\b")
    // no problem with the kidneys, not pregnant: worth knowing, but not what to look for in the books
    private const val ILL = "(?:known\\s+|any\\s+|history of\\s+|a\\s+)*(?:(?:kidneys?|renal|liver|hepatic)(?:\\s+(?:and|or)\\s+(?:kidneys?|renal|liver))?(?:\\s+(?:problems?|disease|function|failure|impairment|issues?|injury))?|pregnan(?:t|cy)|breast-?feeding|lactating|(?:drug\\s+)?allerg(?:y|ies)|allergic)\\b"
    private val CLEAR = Regex("(?i)\\b(?:(?:has|with)\\s+)?(?:no|not|without|normal|denies)\\s+$ILL(?:\\s*,?\\s*(?:or|nor)\\s+$ILL)*|\\b(?:kidneys?|renal function|kidney function|liver)\\s+(?:is|are)\\s+(?:normal|fine|ok|okay)\\b")
    private val STATE = Regex("(?i)\\b(?:kidneys?|renal|liver|hepatic)\\s+(?:problems?|disease|function|failure|impairment|issues?|injury)\\b|\\bpregnant\\b|\\bbreast-?feeding\\b|\\blactating\\b|\\b(?:no|mild|moderate|severe|some|minimal)\\s+dehydration\\b|" +
        "\\b(?:creatinine|creat|crcl|egfr|albumin|sodium|potassium|bp|hr|rr|temp(?:erature)?|spo2|glucose)\\s*(?:is|of|:|=)?\\s*\\d+(?:[./]\\d+)*\\s*(?:mg/dl|[µu]mol/l|mmol/l|meq/l|g/dl|g/l|%|mmhg|°?c\\b)?|" +
        "\\b(?:child|children|kid|boy|girl|male|female|man|woman|infant|baby|toddler|newborn|neonate|adult|adolescent|teenager|elderly)\\b")
    private val LINKS = ("a an the is are was and with no not but or of he she his her it its him patient pt my our old otherwise healthy well known years year about around only just for in on has have " +
        "m f to this that they yes ok okay so i think approximately approx roughly").split(' ').toSet()
    /** [q] only gives the patient's details: it goes with the question before. */
    fun details(q: String): Boolean {
        if ('?' in q) return false
        val left = q.replace(CLEAR, " \u0001 ").replace(BODY, " \u0001 ").replace(STATE, " \u0001 ")
        return '\u0001' in left && Regex("[\\p{L}\\d]+").findAll(left.lowercase()).all { it.value in LINKS }
    }
    private val ASKS = Regex("(?i)\\?|\\b(?:what|how|why|when|where|which|who|should|can|could|does|do|give|calculate|compute|dose|treat(?:ment)?)\\b")
    /** [q] starts with the patient's age or weight and asks nothing ("7 years old, 24 kg, with vomiting"). */
    private fun gives(q: String) = details(q) || BODY.find(q)?.let { m -> q.take(m.range.first).all { !it.isLetterOrDigit() } } == true && !ASKS.containsMatchIn(q)
    /** The words of [q] worth looking for: without "no kidney problems", "not pregnant" (their pages would come up instead). */
    fun sought(q: String): String = q.replace(CLEAR, " ").replace(Regex("\\s*,(?:\\s*,)+"), ",").replace(Regex("[,\\s]+(?=\\(follow-up|$)"), " ").replace(Regex("\\s{2,}"), " ").trim().trimStart(',', ' ').ifEmpty { q }
    /** What to search with: the question, with the one before when it goes on from it. [few]: it has few words of its own. */
    fun search(q: String, before: String?, last: String?, few: Boolean): String = when {
        before == null -> q
        gives(q) -> sought("$before $q").replace(Regex("(?i)(?<![\\d.])$N\\s*(?:kgs?|kilos?|kilograms?|lbs?|pounds?|cm)\\b"), " ").replace(Regex("\\s*,(?=\\s*(?:,|$))"), "").replace(Regex("\\s{2,}"), " ").trim()
        open(q) -> "$q $before"
        few -> "$q ${last ?: before}"
        else -> q
    }
    /** The line that asks for the patient's details starts with this. */
    const val ASKED = "To work out the exact dose for your patient"
    /** The question of the last message of [chat] (user or not, text), joined to the one before when it goes on from it. */
    fun case(chat: List<Pair<Boolean, String>>): String {
        val i = chat.indexOfLast { it.first }; if (i < 0) return ""
        val q = chat[i].second
        return followUp(q, before(q, chat.take(i).filter { it.first }.map { it.second }, chat.take(i).lastOrNull { !it.first }?.second?.contains(ASKED) == true))
    }

    /** [q] leaves its subject to the question before: "What are the common symptoms?", "Does it cause liver damage?". Not "What is TB?" or "What is dengue and how is it treated?". */
    fun open(q: String): Boolean {
        val name = named(q) ?: return true
        if (details(q)) return true
        if (WORD.findAll(q.lowercase()).count { it.value.let { w -> w !in COMMON && w !in SMALL && w !in ANY && !asks(w) } } > 2) return false
        REFERS.find(q)?.let { if (it.range.first < name) return true }
        return OBJECT.find(q, name)?.let { !CLAUSE.containsMatchIn(q.substring(name, it.range.first)) } == true
    }
    private val GOES_ON = Regex("(?i)^\\s*(?:and|also|or|but|then|what about|how about|same|in|for|with|if)\\b")

    /**
     * [wanted]: the last answer asked for the patient's details.
     * The question before, when [q] goes on from it (null: [q] stands alone). For one that names no subject, the last question that
     * did, so "how is it treated?" still knows what "it" is; a patient's values stay with the next short questions.
     */
    fun before(q: String, asked: List<String>, wanted: Boolean = false): String? {
        val last = asked.lastOrNull() ?: return null
        fun value(s: String) = SearchKit.words(s).size < 5 && s.any { it.isDigit() }
        if (open(q) || wanted && gives(q)) {
            val i = asked.indexOfLast { !open(it) && !gives(it) }
            // the patient's details given since then belong to it too
            if (i >= 0) return (asked.drop(i + 1).filter(::gives).asReversed() + asked[i] + (if (i > 0 && value(asked[i])) listOf(asked[i - 1]) else emptyList())).joinToString(", ")
        }
        val goesOn = open(q) || GOES_ON.containsMatchIn(q) || SearchKit.words(q).size < 5 && SearchKit.term(q) == null && (q.any { it.isDigit() } || last.any { it.isDigit() })
        if (!goesOn) return null
        return asked.getOrNull(asked.size - 2)?.takeIf { followUp(last, it) != last }?.let { "$last, $it" } ?: last
    }

    /** The text has the word stem. */
    private fun keys(text: String) = Regex("[\\p{L}][\\p{L}-]{3,}").findAll(text.lowercase()).map { key(it.value) }.toHashSet()

    /**
     * 0..1: how much of the sentence's meaning words the text has. Words from the question don't need backing (they restate it),
     * and words spelled out from a short form the text uses count ("percutaneous coronary intervention" for PCI).
     */
    fun backed(sentence: String, text: String, question: String = ""): Double {
        val asked = meaning(question).toSet()
        val w = meaning(sentence).filter { it !in asked }
        // a sentence that only restates the question (one new word or none) has nothing to check
        if (w.size < 2) return 1.0
        val have = keys(text)
        val shorts = Regex("\\b[A-Z][A-Z0-9]{1,5}\\b").findAll(text).map { it.value.filter { c -> c.isLetter() } }.filter { it.length >= 2 }.toSet()
        val spelled = HashSet<String>()
        if (shorts.isNotEmpty()) {
            val words = Regex("[\\p{L}][\\p{L}-]*").findAll(sentence).map { it.value }.toList()
            for (n in 2..5) for (i in 0..words.size - n) {
                val run = words.subList(i, i + n)
                if (run.joinToString("") { it.first().uppercase() } in shorts) run.forEach { spelled += key(it.lowercase()) }
            }
        }
        return w.count { it in have || it in spelled }.toDouble() / w.size
    }

    // a sentence about the books themselves ("the sources don't cover…", "this is from the section on…"): nothing to back up
    private val ABOUT_BOOKS = Regex("(?i)\\b(sources?|books?|library|passages?|sections?|pages?)\\b[^.]*\\b(do(es)?n['’]t|do(es)? not|not)\\b|not (covered|mentioned|found|provided)|" +
        "\\b(is|are) (found|derived|taken) (in|from)\\b|\\baccording to the (sources?|books?)\\b|not relevant|\\bthe question (does not|doesn['’]t)")

    /** One sentence of an answer, where it sits, and the sources it cites. */
    class Sentence(val line: Int, val start: Int, val end: Int, val text: String, val cites: List<Int>)

    private val CITE = Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]")

    /**
     * The sentences worth checking: not headings, working steps, tables, notes or general-knowledge lines,
     * and with at least 4 meaning words. A sentence's citations may stand just after its full stop.
     */
    fun sentences(answer: String): List<Sentence> {
        val out = ArrayList<Sentence>()
        var free = false
        answer.lines().forEachIndexed { li, line ->
            val t = line.trim()
            if (t.startsWith("#")) { free = t.contains("not from your books", true) || t.contains("Working", true); return@forEachIndexed }
            if (free || t.isEmpty() || t.startsWith("|") || t.startsWith("_") || t.contains("(general knowledge)", true) || t.startsWith("**Calculated")) return@forEachIndexed
            if (t.contains('=') && t.any { it.isDigit() }) return@forEachIndexed
            val lineCites = CITE.findAll(line).flatMap { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }.distinct().toList()
            var a = 0
            var i = 0
            while (i <= line.length) {
                val end = i == line.length || (line[i] in ".!?" && (i + 1 == line.length || line[i + 1] == ' '))
                if (end) {
                    var e = minOf(i + 1, line.length)
                    // "… fever. [2]": the citation after the full stop belongs to this sentence
                    CITE.find(line, e)?.takeIf { it.range.first <= e + 1 && line.substring(e, it.range.first).isBlank() }?.let { e = it.range.last + 1 }
                    val piece = line.substring(a, e)
                    val cites = CITE.findAll(piece).flatMap { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }.distinct().toList()
                    val plain = piece.replace(CITE, "").replace("**", "").trim().trimStart('-', '*', '•', ' ').replace(Regex("^\\d+\\.\\s+"), "")
                    if (meaning(plain).size >= 4 && !ABOUT_BOOKS.containsMatchIn(plain)) out += Sentence(li, a, e, plain, cites.ifEmpty { lineCites })
                    if (e >= line.length) break
                    a = e; i = e
                    continue
                }
                i++
            }
        }
        return out
    }

    /** Share of the answer's checkable sentences that the cited pages (or, without a citation, any page) back up. */
    fun backedShare(answer: String, texts: List<String>, question: String = ""): Double {
        val ss = sentences(answer)
        if (ss.isEmpty()) return 1.0
        return ss.count { s -> val src = s.cites.filter { it in 1..texts.size }.map { texts[it - 1] }.ifEmpty { texts }; src.any { backed(s.text, it, question) >= SUPPORTED } }.toDouble() / ss.size
    }

    /** Above an answer to "what is …?" when no page found says what it is. */
    fun undefinedNote(term: String) = "_The pages found mention $term but don't clearly say what it is. This is what they say about it._"

    const val SUPPORTED = 0.5
    const val UNBACKED_NOTE = "_⚠️ after a sentence: your books' pages don't clearly say this. Check it before using it._"

    // ---------------- what a dose answer still needs to know ----------------

    /**
     * For a dose question: what the books' dose depends on that the question doesn't say (the weight, child or adult,
     * kidney problems, pregnancy), as one line asking for it. Null when nothing is missing.
     */
    fun askBack(q: String, texts: List<String>, box: Boolean = false): String? {
        if (SearchKit.qtype(q) != SearchKit.QType.DOSE) return null
        val all = texts.joinToString("\n")
        // the books don't have this drug or topic at all: nothing to ask
        val topic = topic(q)
        if (topic.isNotEmpty() && texts.none { t -> t.lowercase().let { l -> topic.all { l.contains(it) } } }) return null
        val low = q.lowercase()
        val adult = Regex("\\badults?\\b").containsMatchIn(low)
        val young = Regex("\\b(child|children|kid|infant|baby|newborn|neonat|toddler|pediatric|paediatric|adolescent|boy|girl)").containsMatchIn(low)
        val age = adult || young || Regex("\\b\\d+\\s*-?\\s*(years?|yrs?|months?|mos?|weeks?|y/?o)\\b|\\belderly\\b").containsMatchIn(low)
        val need = ArrayList<String>()
        val years = Regex("\\b(\\d{1,3})\\s*-?\\s*(?:years?|yrs?|y/?o)\\b").find(low)?.groupValues?.get(1)?.toIntOrNull()
        val small = years?.let { it < 10 } ?: (young && !Regex("adolescent|girl").containsMatchIn(low) || Regex("\\b\\d+\\s*-?\\s*(?:months?|mos?|weeks?|days?)\\s*-?\\s*old").containsMatchIn(low))
        if (Calc.weight(q) == null && !adult && Calc.perKgFor(q, texts)) need += "the weight"
        if (!age && Regex("(?i)\\bchild").containsMatchIn(all) && Regex("(?i)\\badult").containsMatchIn(all)) need += "whether it's for a child or an adult"
        // "under 2 years: 50–100 mL after each stool"
        if (young && years == null && !Regex("\\b\\d+\\s*-?\\s*(?:months?|mos?|weeks?|days?)\\b").containsMatchIn(low) && Regex("(?i)(?:under|below|younger than|less than|older than|over|<|>|≥|≤)\\s*\\d+\\s*(?:years?|yrs?|months?|mos?)\\b").containsMatchIn(all)) need += "the age"
        if (Regex("diarrh|gastroent|dehydrat|rehydrat|\\bors\\b|vomit").containsMatchIn(low) && !Regex("(?:no|some|mild|moderate|severe|minimal)\\s+dehydrat").containsMatchIn(low) &&
            Regex("(?i)\\b(some|mild|moderate|severe|minimal)\\b[^.|\\n]{0,20}dehydrat").findAll(all).map { it.groupValues[1].lowercase() }.distinct().count() >= 2) need += "how dehydrated (none, some or severe)"
        if (!Regex("kidney|renal|crcl|creatinine|egfr").containsMatchIn(low) && Regex("(?i)renal (impairment|failure|function)|kidney (function|problems?|disease)|creatinine clearance|\\bCrCl\\b|\\beGFR\\b").containsMatchIn(all))
            need += "any kidney problems"
        if (!small && !Regex("pregnan|breastfe|lactat").containsMatchIn(low) && Regex("(?i)pregnan|breastfe|lactat").containsMatchIn(all)) need += "pregnancy or breastfeeding, if either applies"
        if (need.isEmpty()) return null
        val list = if (need.size == 1) need[0] else need.dropLast(1).joinToString(", ") + " and " + need.last()
        return "_$ASKED, " + (if (box) "fill in the calculator below, or reply with " else "tell me ") + list +
            (if ("the weight" in need) (if (box) " (for example “7 years old, 24 kg, no kidney problems”)" else " (for example “… for a 20 kg child”)") else "") + "._"
    }

    /** "Not found" though passages were found: the answer to retry with a more careful look. */
    val MISSED = Regex("(?i)^\\s*(not found|the (provided )?sources do not|the sources don't|none of the sources)")
    const val LOOK_AGAIN = "\n\nLook again carefully. The sources may use different words for the same thing " +
        "(synonyms, abbreviations, drug or brand names). If any source answers the question or part of it, answer that part with citations. " +
        "Only if truly nothing is relevant, start with \"Not found\"."
    const val NO_REPEAT = "\n\nWrite each point only once. Do not repeat any sentence."
}

/**
 * Redoes the arithmetic in an answer ("10 kg × 100 mL/kg = 1000 mL", "1820 ÷ 24 = 76"): small AI models slip on sums,
 * so every step written as an equation is recalculated, and a wrong one is marked ⚠️ with the right result.
 */
object MathCheck {
    /** Numbers a calculation may use without a source: hours, minutes, days, and metric conversions. */
    val CONSTANTS = setOf("24", "60", "100", "1000", "7", "12", "365", "30")

    private val UNIT_WORDS = setOf("kg", "g", "mg", "mcg", "µg", "ug", "ml", "l", "dl", "h", "hr", "hrs", "hour", "hours", "d", "day", "days",
        "min", "mins", "minute", "minutes", "m", "m2", "m²", "cm", "kcal", "cal", "meq", "mmol", "mol", "iu", "u", "units", "unit", "drops", "drop",
        "gtt", "tab", "tabs", "tablet", "tablets", "dose", "doses", "week", "weeks", "wk", "month", "months", "year", "years", "yr", "yrs", "%",
        "per", "bsa", "kg/m2", "kg/m²", "times", "puffs", "vials", "vial", "amp", "amps")

    private sealed class Tok { data class N(val v: Double, val s: String, val at: IntRange) : Tok(); data class Op(val c: Char) : Tok(); data object Eq : Tok(); data object U : Tok(); data object Stop : Tok() }

    private fun isUnit(w: String) = w.lowercase().split('/').all { it in UNIT_WORDS || it.isEmpty() }

    private fun tokens(line0: String): List<Tok> {
        // **bold** and __bold__ marks are not multiplication, and a list's "- " or "* " is not a minus
        // (spaces keep the positions the same)
        val line = line0.replace("**", "  ").replace("__", "  ").replace('⚠', ' ').replace('\uFE0F', ' ').replace(Regex("^(\\s*)[-*+•–−](\\s)")) { m -> m.groupValues[1] + " " + m.groupValues[2] }
        val out = ArrayList<Tok>()
        val rx = Regex("(\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)|([+\\-−–×*÷/()=≈])|([A-Za-zµ²%][A-Za-zµ²%/]*)|(\\S)")
        for (m in rx.findAll(line)) {
            val g = m.groupValues
            out += when {
                g[1].isNotEmpty() -> Tok.N(g[1].replace(",", "").toDouble(), g[1], m.range)
                g[2].isNotEmpty() -> when (g[2][0]) { '=', '≈' -> Tok.Eq; '−', '–' -> Tok.Op('-'); '×', '*' -> Tok.Op('*'); '÷' -> Tok.Op('/'); else -> Tok.Op(g[2][0]) }
                g[3].isNotEmpty() -> if (g[3] == "x" || g[3] == "X") Tok.Op('*') else if (isUnit(g[3])) Tok.U else Tok.Stop
                else -> Tok.Stop
            }
        }
        return out
    }

    /** Value of an expression of numbers and + − × ÷ ( ); null if it isn't one. */
    private fun eval(t: List<Tok>): Double? {
        val x = t.filter { it !is Tok.U }
        if (x.count { it is Tok.N } < 2 || x.none { it is Tok.Op && it.c != '(' && it.c != ')' }) return null
        var i = 0
        fun peek() = x.getOrNull(i)
        fun expr(): Double? {
            fun atom(): Double? = when (val k = peek()) {
                is Tok.N -> { i++; k.v }
                is Tok.Op -> when (k.c) {
                    '(' -> { i++; val v = expr(); if ((peek() as? Tok.Op)?.c == ')') { i++; v } else null }
                    '-' -> { i++; atom()?.let { -it } }
                    else -> null
                }
                else -> null
            }
            fun term(): Double? {
                var v = atom() ?: return null
                while (true) {
                    val o = (peek() as? Tok.Op)?.c ?: break
                    if (o != '*' && o != '/') break
                    i++; val r = atom() ?: return null
                    v = if (o == '*') v * r else { if (r == 0.0) return null; v / r }
                }
                return v
            }
            var v = term() ?: return null
            while (true) {
                val o = (peek() as? Tok.Op)?.c ?: break
                if (o != '+' && o != '-') break
                i++; val r = term() ?: return null
                v = if (o == '+') v + r else v - r
            }
            return v
        }
        val v = expr() ?: return null
        return if (i == x.size) v else null
    }

    private fun fmt(v: Double, like: String): String {
        val dec = like.substringAfter('.', "").length
        val r = if (dec == 0) Math.round(v).toDouble() else Math.round(v * Math.pow(10.0, dec.toDouble())) / Math.pow(10.0, dec.toDouble())
        val s = if (dec == 0) r.toLong().toString() else String.format(java.util.Locale.US, "%.${dec}f", r)
        return if (like.contains(',')) s.substringBefore('.').reversed().chunked(3).joinToString(",").reversed() + (if (dec > 0) "." + s.substringAfter('.') else "") else s
    }

    /** The answer with wrong results replaced, and every result (as written) so the number check accepts it. */
    fun fix(text: String): Pair<String, Set<String>> = check(text).let { it.first to it.second }

    /** The steps whose arithmetic is wrong, as "the step — but working it out gives N". */
    fun errors(text: String): List<String> = check(text).third

    private fun check(text: String): Triple<String, Set<String>, List<String>> {
        val errors = ArrayList<String>()
        val results = HashSet<String>()
        val lines = text.lines().map { line ->
            if (!line.contains('=') && !line.contains('≈')) return@map line
            val toks = tokens(line)
            var out = line
            var shift = 0
            // each run: expression = number (= number …)
            var k = 0
            while (k < toks.size) {
                if (toks[k] !is Tok.Eq) { k++; continue }
                var a = k - 1
                while (a >= 0 && (toks[a] is Tok.N || toks[a] is Tok.Op || toks[a] is Tok.U)) a--
                var left = toks.subList(a + 1, k)
                // "(36 kg − 20 kg = 16 kg)": an opening bracket before the sum isn't part of it
                while (left.isNotEmpty() && (left[0] as? Tok.Op)?.c == '(' && left.count { (it as? Tok.Op)?.c == '(' } > left.count { (it as? Tok.Op)?.c == ')' })
                    left = left.drop(1)
                // the stated result: the first number after "=", if it stands alone (not the start of another expression)
                var b = k + 1
                while (b < toks.size && toks[b] is Tok.U) b++
                val stated = toks.getOrNull(b) as? Tok.N
                val next = toks.drop(b + 1).firstOrNull { it !is Tok.U }
                val value = eval(left)
                if (stated != null && value != null && !(next is Tok.Op && next.c != '(' && next.c != ')')) {
                    // a result is often quoted rounded later ("75.8 mL/hour … about 76 mL/hour")
                    results += Math.round(value).toString(); results += String.format(java.util.Locale.US, "%.1f", value)
                    val dec = stated.s.substringAfter('.', "").length
                    val tol = maxOf(0.5 * Math.pow(10.0, -dec.toDouble()), Math.abs(value) * 0.005)
                    if (Math.abs(value - stated.v) <= tol) results += stated.s.replace(",", "")
                    else {
                        // not replaced: a wrong result may come from a wrong amount in the step, so the step is marked for checking
                        val good = fmt(value, stated.s)
                        val e0 = stated.at.last + 1 + shift
                        val rep = "⚠️ (working this out gives $good: check this step)"
                        // already marked (the answer is checked while it's written and again at the end)
                        if (!out.substring(e0).trimStart().startsWith("⚠")) { out = out.substring(0, e0) + rep + out.substring(e0); shift += rep.length }
                        errors += line.trim().replace("**", "") + " — but working it out gives $good"
                    }
                }
                k++
            }
            out
        }
        return Triple(lines.joinToString("\n"), results, errors)
    }
}
