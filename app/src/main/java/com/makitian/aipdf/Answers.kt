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
- Never invent numbers, doses or units: every number must come from the sources, from the QUESTION (such as the patient's weight or age), or from a calculation you show.
- Say that something is not covered only if no source addresses it. Never say the sources don't cover a topic when they give relevant information.
- Sources marked PEDIATRIC are about children: say so when you give their doses or values.
- If something is not in the sources, say so plainly.
- Copy numbers, doses, units, formulas and names exactly as written (use the values in the QUESTION exactly as given). Write everything else in your own clear words, in complete sentences with correct grammar.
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

    /** When the question gives values (a weight, an age…), the AI applies the book's formula and shows its working. */
    private const val CALC = "CALCULATION: The QUESTION gives values (such as a weight, age or dose). If a source gives a formula, rule or per-kg amount for this, apply it to those values:\n" +
        "- Write a short section \"### Working\" with one step per line, each as an equation with units. Use only + − × ÷, the source's numbers and the question's values, " +
        "exactly as given; do not change the question's values. When a rule has parts (\"the first …, the next …, each one over …\"), first work out how much falls in " +
        "each part, then use THAT amount in the next step.\n" +
        "  Example of the method (not medical): a taxi charges 40 per km for the first 2 km and 10 per km after that; for a 7 km trip:\n" +
        "  First 2 km × 40 = 80\n  Remaining 7 km − 2 km = 5 km\n  5 km × 10 = 50\n  Total 80 + 50 = 130\n" +
        "- Then give the result in bold with its unit and cite the source of the formula, for example: **Total: 1820 mL/day (about 76 mL/hour)** [1].\n" +
        "- If no source gives a formula for it, say so instead of calculating."

    /** "VALUES FROM THE QUESTION: 36 kg, 4 years", so a small model can't misread "36kg" as 6 kg. */
    fun givenValues(q: String): String? {
        val vs = Regex("(\\d+(?:\\.\\d+)?)\\s*(kg|g|mg|mcg|ml|mL|L|years?|yrs?|y/o|yo|months?|mos?|weeks?|wks?|days?|hours?|hrs?|cm|m2|m²|%)(?![A-Za-z])", RegexOption.IGNORE_CASE)
            .findAll(q).map { "${it.groupValues[1]} ${it.groupValues[2]}" }.distinct().toList()
        return if (vs.isEmpty()) null else "VALUES FROM THE QUESTION (use exactly these, unchanged): " + vs.joinToString(", ")
    }

    /** Match the answer's shape to what was asked. */
    private const val SHAPE = "FORMAT: If the question asks for criteria, steps, causes or a list, use a numbered list. " +
        "If it asks to compare, use a small table. For a dose, give the amount, unit, route and how often exactly as the source writes them."

    /** Rough length limit (characters) per answer style, a little above the words asked for. */
    fun budget(style: String) = when (style) { "quick" -> 1000; "simple" -> 1700; "notes" -> 3400; else -> 2500 }

    /** Styles that first plan which source answers what ("thinking first"). */
    fun plans(style: String) = style == "detailed" || style == "notes"

    /** The sources for the prompt, with a total size cap so long questions can't overload the model. */
    private fun sources(q: String, hits: List<Src>, max: Int, firstMax: Int = max, cap: Int? = null) = buildString {
        val words = SearchKit.words(q)
        append("SOURCES:\n")
        // total text is capped: more passages means shorter ones (see Settings → Passages per answer)
        var budget = cap ?: (max * maxOf(5, hits.size) + (firstMax - max))
        hits.forEachIndexed { i, h ->
            val room = minOf(if (i == 0) firstMax else max, budget)
            if (room < 150) return@forEachIndexed
            // a long page: the part around the question's words, not just its start
            val text = (if (h.text.length > room) SearchKit.trim(h.text, words, room) else h.text).take(room)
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
        if (q.any { it.isDigit() }) { append(CALC).append("\n"); givenValues(q)?.let { append(it).append("\n") }; append("\n") }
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
        append("Output only the corrected answer.\n\n")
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

    /** Writes out short forms and removes stuttered repeats ("10 10 yr & & adolescents" → "10 years & adolescents"). */

    /** Tidies an answer: repeated lines, the books' short forms written in full, doubled numbers. */
    fun tidy(answer: String): String {
        var t = unloop(answer)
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

    fun guard(answer0: String, sources: List<String>, question: String = "", whole: Boolean = true): String {
        fun norm(s: String) = s.replace(Regex("[\u2013\u2014\u2212]"), "-").replace(Regex("(?<=\\d),(?=\\d{3})"), "").replace('\u00A0', ' ')
        // the arithmetic in the answer is redone in code first; its results (and the question's own values) count as checked
        // checked once already (while it was written): take off the old notes so they aren't added twice
        val clean = answer0.replace(Regex("\\n*_⚠️ marks a number that isn't in the book page it cites\\. Check the original page before using it\\._"), "")
            .replace(Regex("^_⚠️ This answer doesn't use the value you gave \\([^)]*\\)\\. Check it before using it\\._\\n*"), "")
        val (answer, results) = MathCheck.fix(delatex(clean))
        val given = NUM_UNIT.findAll(norm(question)).map { it.groupValues[1] }.toSet()
        val texts = sources.map { norm(it) }
        val all = texts.joinToString(" ") + " " + (given + results + MathCheck.CONSTANTS).joinToString(" ")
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
            val calcLine = Regex("[=≈×÷]").containsMatchIn(body)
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
                // a step of a calculation is only marked, never changed: its numbers may be the patient's, not the book's
                if (calcLine) { bad += n; return@forEach }
                // the model slipped on a digit ("8775/125 mg" for the book's "875/125 mg", "1.1" for "11.1"):
                // use the book's number when exactly one number in the sources is that close (and has the same unit)
                val near = NUM_UNIT.findAll(texts.joinToString(" ")).map { it.groupValues[1] to Regex("[A-Za-zµ%]+").find(it.groupValues[2])?.value?.lowercase() }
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
            out = bad.fold(out) { acc, n -> acc.replace(Regex("(?<![\\d./])${Regex.escape(n)}(?![\\d])(?!\\.\\d)(?!/\\d)(?!\\s*\\**⚠)"), "$n⚠️") }
            if (repair.isEmpty() && bad.isEmpty()) raw else out
        }
        // the answer should be about the patient asked about: warn if a weight or age from the question is missing
        val missing = if (!whole || fixed.trimStart().startsWith("Not found", true)) emptyList() else
            Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*(kg|kilos?|years?|yrs?|y/o|months?|mos?|weeks?|wks?|days?)\\b").findAll(norm(question))
                .filter { m -> !Regex("(?<![\\d.])${Regex.escape(m.groupValues[1])}(?![\\d])").containsMatchIn(norm(fixed)) }
                .map { it.value.trim() }.toList()
        val warned = if (missing.isEmpty()) fixed else
            "_⚠️ This answer doesn't use the value you gave (${missing.joinToString(", ")}). Check it before using it._\n\n$fixed"
        return if (flagged) "$warned\n\n_⚠️ marks a number that isn't in the book page it cites. Check the original page before using it._" else warned
    }

    /**
     * Numbers are checked against the books line by line while the answer is written, so a slipped digit
     * is fixed on screen within a line instead of at the very end. Keep one [LiveFix] per answer.
     */
    class LiveFix(private val sources: List<String>, private val question: String = "") {
        private val lineFix = HashMap<String, String>()
        fun apply(t: String): String {
            val cut = t.lastIndexOf('\n')
            if (cut < 0) return t
            val done = t.substring(0, cut).lines().joinToString("\n") { l ->
                if (l.none { it.isDigit() }) l else lineFix.getOrPut(l) { runCatching { guard(l, sources, question, whole = false).substringBefore("\n\n_⚠️") }.getOrDefault(l) }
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
