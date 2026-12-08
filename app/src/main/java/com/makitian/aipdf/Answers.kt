package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs).
// How answers are asked for and checked: the prompts, the number check, and repeat detection. Pure Kotlin.

/** One source passage for the AI: book name, its unit ("p.", "ch."…), page, text, and whether it's a children's book. */
class Src(val book: String, val unit: String, val page: Int, val text: String, val pediatric: Boolean = false)

object AnswerKit {
    private fun norm(l: String) = l.lowercase().replace(Regex("\\[[\\d,\\s]+\\]|[^a-z0-9]+"), " ").trim()

    /** True when the text keeps repeating: a line seen 3 times, or the last stretch already written twice before. */
    fun looping(sb: CharSequence): Boolean {
        val s = sb.toString()
        val lines = s.lines().map(::norm).filter { it.length > 20 }
        if (lines.groupingBy { it }.eachCount().values.any { it >= 3 }) return true
        if (s.length < 400) return false
        val tail = s.takeLast(120)
        var n = 0; var i = s.indexOf(tail)
        while (i >= 0 && n < 3) { n++; i = s.indexOf(tail, i + 1) }
        return n >= 3
    }

    /** Keeps the first copy of each repeated line. */
    fun unloop(s: String): String {
        val seen = HashSet<String>()
        return s.lines().filter { l -> val k = norm(l); k.length <= 20 || seen.add(k) }.joinToString("\n")
    }
    private const val RULES = """You are a careful study assistant. Answer from the numbered SOURCES.
Rules:
- Answer the question directly first, in 1 to 2 sentences. Then combine what ALL the relevant sources say into one answer; do not just list what each source mentions.
- Each source starts with its book section in [square brackets], e.g. [Roseola › Treatment]. A passage is about its section's topic even when it doesn't repeat the name.
- Put the source number in square brackets after each point or sentence, like [2]. Cite once per point, not after every phrase.
- Never invent numbers, doses or units: every number must come from the sources.
- Say that something is not covered only if no source addresses it. Never say the sources don't cover a topic when they give relevant information.
- Sources marked PEDIATRIC are about children: say so when you give their doses or values.
- If something is not in the sources, say so plainly.
- Copy numbers, doses, units, formulas and names exactly as written. Write everything else in your own clear words, in complete sentences with correct grammar.
- Write the books' short forms in full words (e.g. childn → children, overwt → overweight, w/ → with, pts → patients, yr → years).
- Books often name things differently from the question. If the sources describe the steps of a process, a flowchart, boxes (Box A, Box B...) or a recommended approach, that IS the algorithm or procedure asked for: present it as numbered steps, with "If yes →" / "If no →" branches where the source has them.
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
    } + " " + SHAPE

    /** Match the answer's shape to what was asked. */
    private const val SHAPE = "FORMAT: If the question asks for criteria, steps, causes or a list, use a numbered list. " +
        "If it asks to compare, use a small table. For a dose, give the amount, unit, route and how often exactly as the source writes them."

    /** Rough length limit (characters) per answer style, a little above the words asked for. */
    fun budget(style: String) = when (style) { "quick" -> 1000; "simple" -> 1700; "notes" -> 3400; else -> 2500 }

    /** Styles that first plan which source answers what ("thinking first"). */
    fun plans(style: String) = style == "detailed" || style == "notes"

    /** The sources for the prompt, with a total size cap so long questions can't overload the model. */
    private fun sources(hits: List<Src>, max: Int, firstMax: Int = max, cap: Int? = null) = buildString {
        append("SOURCES:\n")
        // total text is capped: more passages means shorter ones (see Settings → Passages per answer)
        var budget = cap ?: (max * maxOf(5, hits.size) + (firstMax - max))
        hits.forEachIndexed { i, h ->
            val room = minOf(if (i == 0) firstMax else max, budget)
            if (room < 150) return@forEachIndexed
            val text = h.text.take(room)
            budget -= text.length
            val peds = if (h.pediatric) " — PEDIATRIC" else ""
            append("[${i + 1}] (${h.book}, ${h.unit} ${h.page}$peds) $text\n\n")
        }
    }

    fun prompt(q: String, hits: List<Src>, prevQ: String?, prevA: String?, style: String, max: Int, figure: Int = -1, firstMax: Int = max,
               freedom: String = "strict", cap: Int? = null) = buildString {
        append(RULES).append("\n").append(freedomRule(freedom)).append("\n").append(styleRule(style)).append("\n\n")
        if (figure >= 0) append("The attached image is the page of source [${figure + 1}]. Use it to follow flowcharts, boxes, arrows, tables and figures " +
            "(for a flowchart, give the steps in order with their Yes/No branches). Numbers must still match the sources.\n\n")
        if (plans(style)) append("First write NOTES: and, in a few short lines, list which source answers which part of the question. " +
            "Then write ANSWER: followed by the answer for the reader.\n\n")
        if (prevQ != null && prevA != null)
            append("EARLIER IN THIS CHAT (only to understand the question, not a source):\nQ: $prevQ\nA: ${prevA.take(500)}\n\n")
        append(sources(hits, max, firstMax, cap))
        append("QUESTION: $q")
    }

    fun comparePrompt(q: String, hits: List<Src>, max: Int) = buildString {
        append(RULES).append("\n")
        append("Each SOURCE comes from a different book. Under a ### heading per book, give 1 to 3 bullet points on what it says about the QUESTION. ")
        append("Then add ### Agreements and ### Differences. If a book does not address the question, say so.\n\n")
        append(sources(hits, max))
        append("QUESTION: $q")
    }

    fun checkPrompt(q: String, hits: List<Src>, draft: String, max: Int, firstMax: Int = max, freedom: String = "strict") = buildString {
        append("You are checking a DRAFT answer against its SOURCES.\n")
        if (freedom != "strict") append("Keep sentences marked (general knowledge) and any \"Suggestions (not from your books)\" section, " +
            "but remove numbers or doses from them that the sources don't give. Check everything else as below.\n")
        append("Rewrite the draft so that every statement is supported by the sources: remove or correct anything that is not, ")
        append("keep the [n] citations pointing to the right source, keep all numbers exactly as in the sources, fix grammar, ")
        append("and keep the same Markdown format and length. Output only the corrected answer.\n\n")
        append(sources(hits, max, firstMax))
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

    /** Writes out short forms and removes stuttered repeats ("10 10 yr & & adolescents" → "10 years & adolescents"). */

    /** Tidies an answer: repeated lines, the books' short forms written in full, doubled numbers. */
    fun tidy(answer: String): String {
        var t = unloop(answer)
        ABBREV_RE.forEach { (re, v) -> t = t.replace(re) { m -> if (m.value.first().isUpperCase()) v.replaceFirstChar { it.uppercase() } else v } }
        t = t.replace(Regex("(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s+\\1(?![\\d.])"), "$1")
        t = t.replace(Regex("&\\s+&"), "&")
        return t
    }

    /** Books for children (shown as PEDIATRIC so their doses aren't mistaken for adult ones). */
    fun pediatric(name: String) = Regex("(?i)p(a)?ediatric|\\bpedia\\b|nelson|neonat|child").containsMatchIn(name)

    fun keywordsPrompt(q: String) = "List up to 8 search keywords, including synonyms, abbreviations and technical terms a textbook would use, " +
            "for finding the answer to this question. Reply with the keywords only, separated by commas.\nQuestion: $q"

    /**
     * Safety net against made-up details: removes citations to sources that don't exist,
     * and flags any number that appears in none of the sources.
     */
    /**
     * Safety check on the answer: removes citations to sources that don't exist, and marks every number
     * that isn't in the source the sentence cites (or in any source, if it cites none) with ⚠️.
     */
    private val UNITS = setOf("mg", "mcg", "µg", "g", "kg", "ml", "l", "dl", "mmol", "meq", "iu", "u", "units", "unit", "%", "mmhg", "mm", "cm", "h", "hr", "min")
    private val NUM_UNIT = Regex("(?<![\\d./])(\\d+(?:\\.\\d+)?(?:/\\d+(?:\\.\\d+)?)?)(?![\\d])(?!\\.\\d)(\\s*(?:%|[A-Za-zµ][A-Za-zµ/]*))?")

    fun guard(answer: String, sources: List<String>): String {
        fun norm(s: String) = s.replace(Regex("[\u2013\u2014\u2212]"), "-").replace(Regex("(?<=\\d),(?=\\d{3})"), "").replace('\u00A0', ' ')
        val texts = sources.map { norm(it) }
        val all = texts.joinToString(" ")
        var flagged = false
        val fixed = answer.replace(Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]")) { m ->
            val ok = m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..sources.size }
            if (ok.isEmpty()) "" else "[" + ok.joinToString(", ") + "]"
        }.lines().joinToString("\n") { raw ->
            val line = norm(raw)
            val cited = Regex("\\[([\\d,\\s]+)\\]").findAll(line).flatMap { it.groupValues[1].split(',') }
                .mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..sources.size }.toSet()
            val src = if (cited.isEmpty()) all else cited.joinToString(" ") { texts[it - 1] }
            val body = line.replace(Regex("\\[[\\d,\\s]+\\]"), "")
            fun has(src: String, n: String) = Regex("(?<![\\d./])${Regex.escape(n)}(?![\\d])(?!\\.\\d)(?!/\\d)").containsMatchIn(src)
            fun lev(a: String, b: String): Int {
                val d = IntArray(b.length + 1) { it }
                for (i in 1..a.length) {
                    var prev = d[0]; d[0] = i
                    for (j in 1..b.length) { val t = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t }
                }
                return d[b.length]
            }
            // the model stutters on digits ("4111%" for "41%", "8775" for "875"): compare with repeats squashed
            fun squash(x: String) = x.replace(Regex("(\\d)\\1+"), "$1")
            val repair = HashMap<String, String>()
            val bad = LinkedHashSet<String>()
            // every number (also ratios like 875/125), with the unit after it: a dose is checked even if it's one digit
            NUM_UNIT.findAll(body).forEach { m ->
                val n = m.groupValues[1]
                val unit = Regex("[A-Za-zµ%]+").find(m.groupValues[2])?.value?.lowercase()
                val dose = unit != null && unit in UNITS
                if ((n.length == 1 && !dose) || has(src, n) || has(all, n)) return@forEach
                // the model slipped on a digit ("8775/125 mg" for the book's "875/125 mg", "1.1" for "11.1"):
                // use the book's number when exactly one number in the sources is that close (and has the same unit)
                val near = NUM_UNIT.findAll(all).map { it.groupValues[1] to Regex("[A-Za-zµ%]+").find(it.groupValues[2])?.value?.lowercase() }
                    .filter { (c, _) -> c != n && c.length >= 2 && (lev(n, c) <= 1 || squash(n) == squash(c) || (c.length >= 3 && (n.startsWith(c) || n.endsWith(c) || c.startsWith(n) || c.endsWith(n)))) }
                    .toList()
                val sameUnit = if (unit != null) near.filter { it.second != null && (it.second!!.startsWith(unit) || unit.startsWith(it.second!!)) } else near
                val fits = sameUnit.map { it.first }.distinct()
                if (fits.size == 1 && (unit != null || n.length >= 3)) repair[n] = fits[0] else bad += n
            }
            var out = line
            repair.forEach { (n, r) -> out = out.replace(Regex("(?<![\\d./])${Regex.escape(n)}(?![\\d])(?!\\.\\d)(?!/\\d)"), r) }
            if (bad.isNotEmpty()) flagged = true
            // mark the number itself, so it's clear which one to check
            out = bad.fold(out) { acc, n -> acc.replace(Regex("(?<![\\d./])${Regex.escape(n)}(?![\\d])(?!\\.\\d)(?!/\\d)"), "$n⚠️") }
            if (repair.isEmpty() && bad.isEmpty()) raw else out
        }
        return if (flagged) "$fixed\n\n_⚠️ marks a number that isn't in the book page it cites. Check the original page before using it._" else fixed
    }

    /**
     * Numbers are checked against the books line by line while the answer is written, so a slipped digit
     * is fixed on screen within a line instead of at the very end. Keep one [LiveFix] per answer.
     */
    class LiveFix(private val sources: List<String>) {
        private val lineFix = HashMap<String, String>()
        fun apply(t: String): String {
            val cut = t.lastIndexOf('\n')
            if (cut < 0) return t
            val done = t.substring(0, cut).lines().joinToString("\n") { l ->
                if (l.none { it.isDigit() }) l else lineFix.getOrPut(l) { runCatching { guard(l, sources).substringBefore("\n\n_⚠️") }.getOrDefault(l) }
            }
            return done + t.substring(cut)
        }
    }

    /** "Not found" though passages were found: the answer to retry with a more careful look. */
    val MISSED = Regex("(?i)^\\s*(not found|the (provided )?sources do not|the sources don't|none of the sources)")
    const val LOOK_AGAIN = "\n\nLook again carefully. The sources may use different words for the same thing " +
        "(synonyms, abbreviations, drug or brand names). If any source answers the question or part of it, answer that part with citations. " +
        "Only if truly nothing is relevant, start with \"Not found\"."
    const val NO_REPEAT = "\n\nWrite each point only once. Do not repeat any sentence."
}
