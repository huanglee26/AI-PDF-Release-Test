package com.makitian.aipdf

import kotlin.math.exp

/**
 * Picking the passages that best answer a question (the same on the phone and the PC).
 * Each platform finds candidates (words + meaning); this file decides which of them fit best:
 * section titles, the kind of question, pages that only list words (index, contents, references),
 * a second, sharper look by a small model, and keeping to the one book that clearly answers.
 */
object SearchKit {
    /** A candidate passage: [score] from the word and meaning search, [label] its chapter › section (may be blank). */
    data class Cand(val key: Long, val fileId: Long, val page: Int, val text: String, val label: String, val score: Double)

    /** Which improvements to use (all on; the search check also runs with them off to compare). */
    data class Opts(val junk: Boolean = true, val labels: Boolean = true, val type: Boolean = true, val focus: Boolean = true, val rerank: Boolean = true) {
        companion object { val OFF = Opts(false, false, false, false, false) }
    }

    // ---------------- pages that list words rather than explain them ----------------

    private val INDEX_ENTRY = Regex("[A-Za-z)]\\s*,\\s*\\d{1,4}\\b(?!\\s*(?:mg|ml|mL|kg|%|°|mm|mmol|g\\b|h\\b|hours|days|years|minutes))")
    private val LEADER = Regex("\\.{4,}\\s*\\d{1,4}|…+\\s*\\d{1,4}")
    private val REF = Regex("\\bet al\\b|\\bdoi\\s*:|\\b(?:19|20)\\d{2}\\s*;\\s*\\d+|\\bPMID\\b", RegexOption.IGNORE_CASE)
    private val HEAD = Regex("^\\s*(index|contents|table of contents|references|bibliography|further reading)\\b", RegexOption.IGNORE_CASE)

    /** 0 = an ordinary page; up to 1 = an index, contents or reference list (it has every word but answers nothing). */
    fun junk(text: String): Double {
        val t = text.take(3000)
        if (t.length < 60) return 0.0
        var s = 0.0
        val idx = INDEX_ENTRY.findAll(t).count()
        if (idx >= 6) s = maxOf(s, minOf(1.0, 0.35 + idx / 16.0))
        val toc = LEADER.findAll(t).count()
        if (toc >= 4) s = maxOf(s, minOf(1.0, 0.35 + toc / 10.0))
        val refs = REF.findAll(t).count()
        if (refs >= 5) s = maxOf(s, minOf(1.0, 0.35 + refs / 14.0))
        if (HEAD.containsMatchIn(t.take(160)) && (idx >= 3 || toc >= 2 || refs >= 2)) s = maxOf(s, 0.85)
        return s
    }

    // ---------------- the kind of question ----------------

    enum class QType { DOSE, TREAT, DIAGNOSE, SIGNS, CAUSE, DEFINE, COMPARE, OTHER }

    fun qtype(q: String): QType {
        val t = q.lowercase()
        return when {
            Regex("\\bdos(e|es|age|ing)\\b|\\bhow much\\b|mg/kg|\\bmaintenance fluid|\\bfluid rate|\\bcalculat|\\brate for\\b|\\bregimen\\b|\\bhow many (mg|ml|tablets)").containsMatchIn(t) -> QType.DOSE
            Regex("\\bdifference\\b|\\bvs\\.?\\b|\\bversus\\b|\\bcompare").containsMatchIn(t) -> QType.COMPARE
            Regex("\\btreat|\\bmanag|\\btherap|drug of choice|first[- ]line|\\bantibiotic|\\bwhat to (do|give)\\b|\\bdrugs? (that|to|for)\\b|\\bfirst drug\\b").containsMatchIn(t) -> QType.TREAT
            Regex("\\bdiagnos|\\btest(s)? for\\b|\\bwork-?up\\b|\\bcriteria\\b|\\bconfirm\\b|\\bdetect").containsMatchIn(t) -> QType.DIAGNOSE
            Regex("\\bsymptom|\\bsigns?\\b|\\bpresent(s|ation)\\b|\\bmanifestation|\\bclinical features?").containsMatchIn(t) -> QType.SIGNS
            Regex("\\bcause|\\betiolog|\\bwhy\\b|\\brisk factor|\\bpathophysiol|\\bmechanism").containsMatchIn(t) -> QType.CAUSE
            Regex("^\\s*(what (is|are)|define|definition|meaning of|what does .* mean)\\b").containsMatchIn(t) -> QType.DEFINE
            else -> QType.OTHER
        }
    }

    private val CUES = mapOf(
        QType.DOSE to Regex("(?i)\\b\\d+(?:\\.\\d+)?\\s*(?:to\\s*\\d+\\s*)?(?:mg|g|mcg|microgram|ml|mL|units?)(?:/kg)?\\b|\\bdos(?:e|age|ing)\\b|\\bevery \\d+|\\btwice daily|\\bonce daily|\\bthree times|/kg/h|/kg/day|\\bmL/kg\\b"),
        QType.TREAT to Regex("(?i)\\btreat(?:ment|ed)?\\b|\\bmanagement\\b|\\btherapy\\b|first[- ]line|\\bgive\\b|\\brecommended\\b|\\bdrug of choice\\b|\\badmi(?:t|ssion)\\b"),
        QType.DIAGNOSE to Regex("(?i)\\bdiagnos\\w*|\\bcriteria\\b|\\btest\\b|\\blaboratory\\b|\\bconfirm\\w*|\\bX-ray\\b|\\bsmear\\b|\\bculture"),
        QType.SIGNS to Regex("(?i)\\bsigns?\\b|\\bsymptoms?\\b|\\bpresents? with\\b|\\bmanifestations?\\b|\\bfeatures\\b"),
        QType.CAUSE to Regex("(?i)\\bcaus\\w*|\\betiolog\\w*|\\bpathogenesis\\b|\\brisk factors?\\b|\\bbecause\\b|\\bmechanism\\b"),
        QType.DEFINE to Regex("(?i)\\b(?:is|are) (?:a|an|the)\\b|\\bis defined as\\b|\\brefers to\\b|\\bdefinition\\b|\\bmeans\\b"),
    )

    /** 0..1: how much the passage looks like the kind of answer asked for (a dose, a treatment, a definition…). */
    fun typeFit(qt: QType, text: String, label: String): Double {
        val cue = CUES[qt] ?: return 0.0
        val inLabel = if (cue.containsMatchIn(label)) 0.5 else 0.0
        val n = cue.findAll(text.take(2000)).count()
        val inText = when (qt) { QType.DEFINE -> if (cue.containsMatchIn(text.take(300))) 0.5 else 0.0; else -> minOf(0.5, n * 0.12) }
        return inLabel + inText
    }

    // ---------------- does a page say what something is? ----------------

    private val WHAT_IS = Regex("(?i)^\\s*(?:what(?:'s|’s| is| are)(?: meant by| the (?:definition|meaning) of)?|what do(?:es)?(?: you mean by)?|define|(?:the )?(?:definition|meaning) of)\\s+(?:an?\\s+|the\\s+)?(.+?)(?:\\s+mean)?\\s*[?.!]*\\s*$")
    private val NOT_A_NAME = Regex("(?i)\\b(?:of|for|in|to|and|or|with|from|on|by|if|is|are|normal|usual|average|best|next|first|most|value|values|range|level|levels|dose|difference|my|this|that|it)\\b|\\d{3,}")
    // "the stages", "risk factors": a list about something, not a thing with a definition
    private val PART_OF = Regex("(?i)\\b(?:types|classes|stages?|steps?|factors?|criteria|(?:contra)?indications?|guidelines?|formulas?|mechanisms?|functions?|roles?|examples?|advantages|disadvantages|" +
        "benefits|(?<!relative |absolute |attributable )risks?|effects?|treatments|schedules?|procedures|requirements?|findings|results?|parts|components|names?|uses)\\b")
    /** The thing a "what is …?" question asks about ("cerebral palsy"); null for other questions ("what is the normal sodium"). */
    fun term(question: String): String? {
        if (qtype(question).let { it != QType.DEFINE && it != QType.OTHER }) return null
        val t = WHAT_IS.find(question)?.groupValues?.get(1)?.trim()?.replace('’', '\'') ?: return null
        return t.takeIf { it.length in 3..60 && it.split(Regex("\\s+")).size <= 4 && !NOT_A_NAME.containsMatchIn(it) &&
            !AnswerKit.asks(it.split(Regex("[^\\p{L}]+")).lastOrNull { w -> w.isNotEmpty() } ?: "") && !PART_OF.containsMatchIn(it) }
    }

    // after "dengue is …" these say something about it, not what it is
    private const val PLAIN = "un\\w*|common\\w*|rare\\w*|seen|found|listed|associated|considered|present|suspected|treated|managed|diagnosed|confirmed|often|also|not|no|more|less|most|least|likely|given|used|important|discussed|described|shown|" +
        "reported|estimated|responsible|possible|usually|typically|generally|frequently|sometimes|rarely|still|now|very|highly|much|being|been|prominent|mentioned|at|in|on|of|by|to|for|from|with|within|under|needed|required|" +
        "indicated|recommended|available|effective|thought|believed|covered|based|preventable|curable|difficult|easy|higher|lower|greater|similar|different|complicated|followed|preceded|increas\\w*|decreas\\w*|" +
        "made|done|performed|known|as|and|or|if|when|where|why|how|what|there|this|that|these|those|all|both|many|some|several|only|even|already|especially|particularly|then|so|too|it|they|we|you|caused|characteristic|prevalent|endemic|fatal|self|best|better|worse"

    /** The text says what [term] is ("… is a group of", "… refers to", "… , a disorder of", a heading followed by "A progressive …"), not only that it exists. */
    fun defines(term: String, text: String): Boolean {
        val t = text.replace('’', '\'')
        // one ending more or less ("antibody", "antibodies") and a short form in brackets ("(CP)") are fine
        val w = term.trim().split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) } + "(?:s|es)?(?:\\s*\\([^)\\n]{1,40}\\))?"
        val says = "(?:is|are|was)\\s+(?:best\\s+|usually\\s+|generally\\s+)?(?:defined|described as|characteri[sz]ed|an?\\s|the\\s|any\\s|one of|due to|caused by)|refers? to|means\\s|describes|denotes|comprises|encompasses|(?:can|may) be defined|represents?\\s+an?\\s|(?:is|are)\\s+(?!(?:$PLAIN)\\b)\\p{L}"
        return Regex("(?i)(?<![\\p{L}-])$w\\s*(?:\\*\\*)?\\s*(?:$says|,\\s+(?:an?|the|which is)\\s|[:–—]\\s*(?:an?|the)\\s)").containsMatchIn(t) ||
            Regex("(?im)(?:^|\\]|■|•)\\s*(?:\\d[\\d.]*\\s+)?$w\\s*\\n\\s*(?:an?|the)\\s+\\p{L}").containsMatchIn(t) ||
            Regex("(?i)\\b(?:called|known as|termed)\\s+(?:an?\\s+|the\\s+)?$w").containsMatchIn(t)
    }

    // ---------------- where a table or figure was taken from ----------------

    // "From Lee RW, Poretti A, et al. A diagnostic approach for cerebral palsy … 2014;16:821–844." under a table on something else
    private val CREDIT = Regex("(?:^|(?<=[\\n.;:\\]] )|(?<=[\\n\\]]))(?:(?:Adapted|Modified|Reprinted|Reproduced|Redrawn|Data|Taken)\\b[^\\n]{0,60}?\\bfrom|From|Courtesy(?: of)?|Sources?:)\\s+(?:the\\s+)?" +
        "\\p{Lu}[\\p{L}'’-]+(?:\\s+\\p{Lu}[\\p{L}'’-]+)?\\s+\\p{Lu}{1,3}\\b\\s*[,.&;:](?=[^\\n]*(?:\\bet al\\b|\\b(?:19|20)\\d\\d\\b)|[^\\n]*\\n[^\\n]*\\b(?:19|20)\\d\\d\\s*[;:])[^\\n]*(?:\\n[^\\n]*\\b(?:19|20)\\d\\d\\s*[;:]\\s*\\d[^\\n]*)?")
    /** The passage without the lines that only name the article a table or figure comes from, and without entries of a reference list: their titles are often about something else. */
    fun body(text: String): String {
        val t = if ("rom" in text || "ourtesy" in text || "ource" in text) text.replace(CREDIT, " ") else text
        return if (t.lineSequence().none(BookText::isReference)) t else t.lineSequence().filterNot(BookText::isReference).joinToString("\n")
    }

    private val VAGUE = Regex("(?i)\\b(?:common(?:ly|est)?|main|typical|usual|major|most|general)\\b")
    /**
     * The words a page should have. A follow-up that doesn't name its subject ("What are the common symptoms?") takes it from the
     * question before ([whole] = both), or any page with "common" and "symptoms" would do.
     */
    fun focus(question: String, whole: String): String =
        if (whole == question || !AnswerKit.open(question) && !AnswerKit.details(question)) question else whole.replace(VAGUE, " ").trim().ifEmpty { question }

    // ---------------- section titles ----------------

    private fun stem(w: String) = w.lowercase().let { if (it.length > 5) it.take(it.length - 2) else it }

    /** 0..1: how many of the question's main words are in the chapter or section title. */
    fun labelFit(core: List<String>, label: String): Double {
        if (label.isBlank() || core.isEmpty()) return 0.0
        val l = label.lowercase()
        val words = core.filter { it.length >= 3 }.distinct().ifEmpty { return 0.0 }
        return words.count { l.contains(stem(it)) }.toDouble() / words.size
    }

    /** Section titles for each page from a book's contents list (page, title, depth): the two deepest levels, "Dengue › Treatment". */
    fun labels(outline: List<Triple<Int, String, Int>>, pages: Int): Array<String?> {
        val out = arrayOfNulls<String>(pages + 1)
        if (outline.isEmpty()) return out
        val sorted = outline.withIndex().sortedWith(compareBy({ it.value.first }, { it.index })).map { it.value }
        val path = ArrayList<String>(); var k = 0
        for (p in 1..pages) {
            while (k < sorted.size && sorted[k].first <= p) {
                val (_, title, depth) = sorted[k]
                while (path.size > depth) path.removeAt(path.size - 1)
                while (path.size < depth) path += ""
                path += title.trim().take(90); k++
            }
            out[p] = path.filter { it.isNotBlank() }.takeLast(2).joinToString(" › ").ifBlank { null }
        }
        return out
    }

    // ---------------- putting it together ----------------

    private fun sigmoid(x: Float) = 1.0 / (1.0 + exp(-x.toDouble()))

    /** How many of the best candidates get the sharper second look. */
    const val RERANK_TOP = 20

    /**
     * Orders the candidates, best first. [rerank] scores (question, passages) with the small model, or returns null
     * when it isn't available; it is only asked about the best [RERANK_TOP].
     */
    fun rank(cands: List<Cand>, question: String, core: List<String>, o: Opts = Opts(),
             rerank: ((List<String>) -> FloatArray?)? = null): List<Pair<Cand, Double>> {
        if (cands.isEmpty()) return emptyList()
        val max = cands.maxOf { it.score }.takeIf { it > 0 } ?: 1.0
        val qt = qtype(question)
        val junkOf = HashMap<Long, Double>()
        // "what is …?": a page that says what it is comes before pages that only mention it
        val asked = if (o.type && qt == QType.DEFINE) term(question) else null
        val topic = if (o.junk) AnswerKit.topic(question) else emptyList()
        val pre = cands.map { c ->
            val base = c.score / max
            val lb = if (o.labels) 0.12 * labelFit(core, c.label) else 0.0
            val tb = (if (o.type) 0.06 * typeFit(qt, c.text, c.label) else 0.0) + if (asked != null && defines(asked, c.text)) 0.2 else 0.0
            // the subject only comes up in the title of an article a table was taken from: the page is about something else
            val credit = topic.isNotEmpty() && c.text.lowercase().let { t -> topic.any { it in t } } && (c.label + " " + body(c.text)).lowercase().let { t -> topic.none { it in t } }
            val jk = if (credit) 1.0 else if (o.junk) junk(c.text) else 0.0
            junkOf[c.key] = jk
            c to (base + lb + tb) * (1 - 0.75 * jk)
        }.sortedByDescending { it.second }
        if (!o.rerank || rerank == null) return pre
        val top = pre.take(RERANK_TOP)
        val rr = runCatching { rerank(top.map { (c, _) -> (if (c.label.isNotBlank()) c.label + ". " else "") + c.text.take(1400) }) }.getOrNull()
        if (rr == null || rr.size != top.size) return pre
        val maxPre = top.first().second.takeIf { it > 0 } ?: 1.0
        val sharp = top.mapIndexed { i, (c, p) -> c to (0.7 * sigmoid(rr[i]) + 0.3 * p / maxPre) * (1 - 0.5 * (junkOf[c.key] ?: 0.0)) }
        val rest = pre.drop(RERANK_TOP).map { (c, p) -> c to 0.3 * p / maxPre - 0.01 }
        return (sharp + rest).sortedByDescending { it.second }
    }

    /**
     * The passages to send: one per page. When one book clearly answers (most of the best passages are from it), keep to
     * that book; otherwise let a few books have a say, but only with passages that fit nearly as well as the best.
     */
    fun pick(ranked: List<Pair<Cand, Double>>, limit: Int, o: Opts = Opts()): List<Cand> {
        val seen = HashSet<Pair<Long, Int>>()
        val pages = ranked.filter { seen.add(it.first.fileId to it.first.page) }
        if (pages.isEmpty()) return emptyList()
        val top = pages.first().second
        val best = pages.groupBy { it.first.fileId }.mapValues { (_, v) -> v.first().second }
        val lead = pages.first().first.fileId
        val second = best.filterKeys { it != lead }.values.maxOrNull() ?: Double.NEGATIVE_INFINITY
        val focused = o.focus && pages.take(5).count { it.first.fileId == lead } >= 3 && second < top * 0.85
        val out = ArrayList<Cand>()
        if (focused) {
            pages.filter { it.first.fileId == lead }.take(limit).forEach { out += it.first }
            pages.filter { it.first.fileId != lead && it.second >= top * 0.8 }.forEach { if (out.size < limit) out += it.first }
            return out
        }
        // spread: each book's best page if it fits fairly well, then up to two per book, then anything
        val per = HashMap<Long, Int>()
        fun take(cap: Int, floor: Double) {
            for ((c, s) in pages) {
                if (out.size >= limit) return
                if (c in out || s < floor || (per[c.fileId] ?: 0) >= cap) continue
                out += c; per[c.fileId] = (per[c.fileId] ?: 0) + 1
            }
        }
        take(1, if (o.focus) top * 0.6 else Double.NEGATIVE_INFINITY)
        take(2, Double.NEGATIVE_INFINITY)
        take(Int.MAX_VALUE, Double.NEGATIVE_INFINITY)
        // best first
        val order = pages.withIndex().associate { (i, p) -> p.first.key to i }
        return out.sortedBy { order[it.key] ?: Int.MAX_VALUE }
    }

    // ---------------- what the AI reads ----------------

    /**
     * The part of a passage that matters: the sentences with the question's words and those around them, about [max]
     * characters, instead of the whole page. Short passages and tables are kept whole.
     */
    fun trim(text: String, terms: List<String>, max: Int = 1000): String {
        if (text.length <= max * 1.3) return text
        val tableLike = text.lines().count { it.trimStart().startsWith("| ") } >= 2 || Regex("(\\|.*){3,}|\\t.*\\t").findAll(text).count() >= 3
        if (tableLike) return text.take(2400)
        val stems = terms.filter { it.length >= 3 }.map { stem(it) }.distinct()
        if (stems.isEmpty()) return text.take(max)
        val sents = Regex("[^.!?\\n]+(?:[.!?]+|\\n|$)").findAll(text).map { it.value }.filter { it.isNotBlank() }.toList()
        if (sents.size < 3) return text.take(max)
        val sc = sents.map { s -> val l = s.lowercase(); stems.count { l.contains(it) } }
        val bestI = sc.indices.maxByOrNull { sc[it] } ?: 0
        var a = bestI; var b = bestI; var len = sents[bestI].length
        while (len < max && (a > 0 || b < sents.lastIndex)) {
            val left = if (a > 0) sc[a - 1] else -1; val right = if (b < sents.lastIndex) sc[b + 1] else -1
            if (right >= left && b < sents.lastIndex) { b++; len += sents[b].length } else if (a > 0) { a--; len += sents[a].length } else break
        }
        val body = sents.subList(a, b + 1).joinToString("").trim()
        return (if (a > 0) "… " else "") + body + (if (b < sents.lastIndex) " …" else "")
    }

    private val PAGE_LABEL = Regex("^\\s*\\[[^\\]\\n]{1,160}\\]\\s*")
    private fun row(l: String) = l.trimStart().startsWith("| ")

    /**
     * A passage with the rest of its section from the pages around it: a table that runs on to the next page, a sentence cut
     * at the page end, or one that started on the page before. At most [room] characters are added.
     */
    fun widen(text: String, prev: String?, next: String?, room: Int = 600): String {
        var out = text
        val body = text.trimEnd()
        if (!next.isNullOrBlank()) {
            val n = next.replace(PAGE_LABEL, "").trimStart()
            val nl = n.lines()
            val add = when {
                // the table goes on: its rows at the top of the next page
                body.lines().lastOrNull()?.let(::row) == true && nl.firstOrNull()?.let(::row) == true -> nl.takeWhile(::row).joinToString("\n")
                // the last sentence is cut at the page end: the rest of it
                body.isNotEmpty() && body.last() !in ".!?:)\"”" && !row(body.lines().last()) ->
                    Regex("^[^\\n]*?[.!?](?=\\s|$)").find(n.take(room))?.value ?: ""
                else -> ""
            }
            if (add.isNotBlank()) out = out.trimEnd() + (if (row(add)) "\n" else " ") + add.take(room)
        }
        if (!prev.isNullOrBlank()) {
            val p = prev.trimEnd()
            val first = text.replace(PAGE_LABEL, "").trimStart()
            // the page starts in the middle of a sentence: its beginning, from the page before
            if (first.isNotEmpty() && first[0].isLowerCase() && !row(p.lines().last())) {
                val cut = maxOf(p.lastIndexOf(". "), p.lastIndexOf(".\n"), p.lastIndexOf('\n'))
                val tail = p.substring(if (cut >= 0) cut + 1 else 0).trim()
                if (tail.isNotEmpty() && tail.length <= room) {
                    val label = PAGE_LABEL.find(text)?.value ?: ""
                    out = label + tail + " " + text.substring(label.length).trimStart()
                }
            }
        }
        return out
    }

    private val STOP = setOf("the", "and", "for", "with", "what", "which", "who", "how", "are", "is", "was", "can", "does", "should", "when", "why",
        "that", "this", "from", "into", "about", "give", "take", "you", "your", "its", "not", "has", "have", "there", "their", "any", "all")

    /** The question's own words (3+ letters, not little words like "what" or "the"). */
    fun words(q: String) = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}-]+").findAll(q.lowercase()).map { it.value }.filter { it.length >= 3 && it !in STOP }.distinct().toList()

    // ---------------- words to search with ----------------

    private val AGE = Regex("(?i)\\b(?:aged?\\s+)?(\\d{1,3}(?:\\.\\d)?)\\s*-?\\s*(years?|yrs?|y|months?|mos?|mo|weeks?|wks?|days?|d)\\s*-?\\s*(?:old|of age)\\b" +
        "|\\b(\\d{1,3})\\s*(?:y/?o|yo|yrs?/o)\\b|\\baged\\s+(\\d{1,3})\\b")

    /**
     * The question as words to search with: an age ("5 years old", "8-month-old", "70 y/o") becomes the age group the books
     * use (infant, child, adolescent, adult, elderly), instead of "years" and "old", which are on almost every page.
     */
    fun ageless(q: String): String = AGE.replace(q) { m ->
        val n = (m.groupValues[1].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }).toDoubleOrNull() ?: return@replace m.value
        val unit = m.groupValues[2].lowercase()
        val years = when { unit.startsWith("m") -> n / 12; unit.startsWith("w") -> n / 52; unit.startsWith("d") -> n / 365; else -> n }
        when {
            years < 1 -> "infant"
            years < 13 -> "child"
            years < 18 -> "adolescent"
            years >= 65 -> "elderly"
            else -> "adult"
        }
    }

    // everyday words a small AI adds as "keywords" that match pages on every other topic
    private val NOT_KEYWORDS = setOf("household", "households", "home", "family", "families", "contact", "contacts", "people", "person", "persons",
        "individual", "individuals", "year", "years", "yr", "yrs", "old", "age", "aged", "month", "months", "week", "weeks", "day", "days",
        "common", "general", "typical", "case", "cases", "report", "study", "studies", "patient", "patients", "question", "answer", "textbook",
        "information", "guide", "guideline", "overview", "approach", "options", "option", "best", "recommended", "first", "line", "keywords")

    /**
     * The AI's extra search words, minus everyday words ("household", "years old"), ages and numbers, unless the question itself uses them.
     * At most 8, kept as the AI wrote them (comma-separated).
     */
    fun keepKeywords(ai: String, question: String): String {
        val asked = question.lowercase()
        return ai.replace(Regex("(?i)^\\s*(keywords?|search keywords?)\\s*:"), "").split(',', '\n', ';')
            .map { k -> ageless(k.trim().trim('-', '*', '•', '.', ' ')) }
            .map { k -> k.split(Regex("\\s+")).filter { w -> val l = w.lowercase(); asked.contains(l) || (l !in NOT_KEYWORDS && !l.any { it.isDigit() }) }.joinToString(" ") }
            .filter { it.length >= 3 }.distinctBy { it.lowercase() }.take(8).joinToString(", ")
    }

    // ---------------- clearer questions ----------------

    private enum class Ask { DEFINE, CAUSE, SIGNS, DIAGNOSE, TREAT, DOSE, COMPLICATIONS, USES, SIDE_EFFECTS, CONTRAINDICATIONS }

    // looks like a medicine: common drug-name endings and a few everyday names
    private val DRUG = Regex("(?i)(cillin|mycin|micin|cycline|floxacin|azole|olol|pril|sartan|statin|dipine|mab|nib|vir|tidine|prazole|semide|thiazide|" +
        "parin|platin|taxel|sone|olone|amol|profen|fenac|caine|xaban|gatran|gliptin|glitazone|formin|tropium|terol|phylline|azepam|azolam|azepine)$|" +
        "^(paracetamol|acetaminophen|aspirin|ibuprofen|insulin|heparin|warfarin|morphine|salbutamol|albuterol|amoxicillin|ceftriaxone|metformin|oxytocin|magnesium sulfate|ors)$")

    // what a short question asks about, written before the topic ("management of stye") or after it ("stye treatment")
    private val ASKS = listOf(
        Ask.TREAT to "management|treatment|treatments|therapy|tx|mx|manage|treat|how to treat|how to manage|drug of choice|drugs? for",
        Ask.CAUSE to "causes?|etiology|aetiology|cause of|risk factors?|pathophysiology",
        Ask.SIGNS to "signs and symptoms|signs & symptoms|s/sx|symptoms?|signs?|clinical features?|presentation|manifestations?",
        Ask.DIAGNOSE to "diagnosis|diagnose|dx|work-?up|tests?|labs?|criteria",
        Ask.DOSE to "doses?|dosage|dosing",
        Ask.COMPLICATIONS to "complications?",
        Ask.SIDE_EFFECTS to "side effects|adverse effects|adverse reactions|adrs?",
        Ask.USES to "uses|indications?|used for",
        Ask.CONTRAINDICATIONS to "contraindications?|contraindicated",
        Ask.DEFINE to "what is|what are|what's|define|definition|meaning",
    )
    // diseases whose names end in "s" but are one thing ("diabetes is…")
    private val SINGULAR_S = Regex("(?i)(ss|us|is|sis|itis|osis|asis|diabetes|measles|mumps|rabies|scabies|herpes|rickets|shingles|tetanus|lupus|AIDS|sepsis)$")

    private fun phrase(a: Ask, t: String): String {
        val plural = t.split(' ').last().let { w -> w.length > 3 && w.endsWith("s", true) && !SINGULAR_S.containsMatchIn(w) && w != w.uppercase() }
        val be = if (plural) "are" else "is"
        return when (a) {
            Ask.DEFINE -> "What $be $t?"
            Ask.CAUSE -> "What causes $t?"
            Ask.SIGNS -> "What are the signs and symptoms of $t?"
            Ask.DIAGNOSE -> "How $be $t diagnosed?"
            Ask.TREAT -> "What is the management of $t?"
            Ask.DOSE -> "What is the dose of $t?"
            Ask.COMPLICATIONS -> "What are the complications of $t?"
            Ask.USES -> "What $be $t used for?"
            Ask.SIDE_EFFECTS -> "What are the side effects of $t?"
            Ask.CONTRAINDICATIONS -> "What are the contraindications to $t?"
        }
    }

    /**
     * Clearer, full-sentence versions of a very short question: "management for stye" → "What is the management of stye?",
     * "What causes stye?", "How is stye diagnosed?", "What are the signs and symptoms of stye?". What was asked comes first.
     */
    fun clearer(q: String, medical: Boolean = true): List<String> {
        var t = q.trim().trimEnd('?', '.', '!', ' ').replace(Regex("\\s+"), " ")
        if (t.isBlank()) return emptyList()
        // any course: plain study questions
        if (!medical) return listOf("What is $t?", "Explain $t simply", "Key points about $t", "Examples of $t")
        var asked: Ask? = null
        for ((a, words) in ASKS) {
            val before = Regex("(?i)^(?:the\\s+)?(?:$words)\\s+(?:(?:of|for|in|to|on)\\s+)?(.+)$").find(t)
            val after = Regex("(?i)^(.+?)\\s+(?:$words)$").find(t)
            val m = before ?: after
            if (m != null && m.groupValues[1].isNotBlank()) { asked = a; t = m.groupValues[1].trim(); break }
        }
        // "a stye" stays as typed; a capital only because it started the sentence goes ("Stye" → "stye"), abbreviations stay ("TB")
        t = t.split(' ').let { ws -> ws.mapIndexed { i, w -> if (i == 0 && w.length > 1 && w[0].isUpperCase() && w.drop(1).all { it.isLowerCase() } && ws.size == 1) w.lowercase() else w } }.joinToString(" ")
        // a medicine gets medicine questions ("What causes paracetamol?" makes no sense)
        val drug = asked == Ask.DOSE || DRUG.containsMatchIn(t)
        val rest = if (drug) listOf(Ask.DOSE, Ask.USES, Ask.SIDE_EFFECTS, Ask.CONTRAINDICATIONS) else listOf(Ask.DEFINE, Ask.CAUSE, Ask.DIAGNOSE, Ask.TREAT, Ask.SIGNS)
        val order = listOfNotNull(asked) + rest.filter { it != asked }
        return order.take(4).map { phrase(it, t) }
    }

    // ---------------- the search check ----------------

    /** A question and the page(s) that answer it ([books] are names or parts of names). */
    data class Probe(val question: String, val answers: List<Pair<String, Int>>)
    /** Where the first right page came (1 = top; 0 = not in the results). */
    data class ProbeResult(val probe: Probe, val rank: Int, val got: List<Pair<String, Int>>)

    /** [find] gives the results as (book, page, printed page number or 0): a probe's page may be either. */
    fun check(probes: List<Probe>, find: (String) -> List<Triple<String, Int, Int>>): List<ProbeResult> = probes.map { p ->
        val got = runCatching { find(p.question) }.getOrDefault(emptyList())
        val r = got.indexOfFirst { (b, pg, pr) -> p.answers.any { (ab, ap) -> (ap == pg || (pr > 0 && ap == pr)) && b.contains(ab, ignoreCase = true) } } + 1
        ProbeResult(p, r, got.map { (b, pg, pr) -> b to (if (pr > 0) pr else pg) })
    }

    fun summary(rs: List<ProbeResult>): String {
        val n = rs.size.coerceAtLeast(1)
        val top1 = rs.count { it.rank == 1 }; val top3 = rs.count { it.rank in 1..3 }
        return "Right page first: $top1 of ${rs.size} · in the top 3: $top3 of ${rs.size} (${top3 * 100 / n}%)"
    }

    /** One probe per line: question ⇥ book ⇥ page. */
    fun encode(ps: List<Probe>) = ps.joinToString("\n") { p -> p.question.replace('\t', ' ').replace('\n', ' ') + "\t" + p.answers.first().first + "\t" + p.answers.first().second }
    fun decode(s: String?): List<Probe> = (s ?: "").lines().mapNotNull { l ->
        val f = l.split('\t'); if (f.size < 3) null else f[2].trim().toIntOrNull()?.let { Probe(f[0], listOf(f[1] to it)) }
    }
}

/**
 * What the app learns from your books while reading them, with no AI: abbreviations spelled out in the text
 * ("dengue haemorrhagic fever (DHF)"), and the entries of a book's own index ("Dengue, 45–48, 112").
 */
object Learn {
    private val SMALL = setOf("of", "and", "the", "in", "for", "to", "with", "on", "a", "an", "by", "or", "&")
    private val ABBR = Regex("\\(([A-Z][A-Za-z0-9]{1,7})s?\\)")

    /** "full name (ABBR)" pairs, both lower-case: the abbreviation's capitals are the first letters of the words before it. */
    fun abbreviations(text: String): List<Pair<String, String>> = ABBR.findAll(text).mapNotNull { m ->
        val abbr = m.groupValues[1]
        val caps = abbr.filter { it.isUpperCase() || it.isDigit() }.lowercase()
        if (caps.length < 2 || abbr.count { it.isUpperCase() } < 2) return@mapNotNull null
        val words = Regex("[\\p{L}][\\p{L}'-]*|&").findAll(text.substring(maxOf(0, m.range.first - 160), m.range.first)).map { it.value }.toList()
        // walk back over the words, matching the capitals from the last one
        var i = caps.length - 1; var k = words.size - 1; var start = -1
        while (k >= 0 && i >= 0) {
            val w = words[k].lowercase()
            when {
                w.first() == caps[i] -> { i--; start = k
                    // "haemorrhagic" may give two letters of "DHF"? no: one word, one letter (hyphenated words may give more)
                    w.split('-').drop(1).asReversed().forEach { part -> if (i >= 0 && part.firstOrNull() == caps[i]) i-- } }
                w in SMALL && start >= 0 -> {}
                else -> return@mapNotNull null
            }
            k--
        }
        if (i >= 0 || start < 0) return@mapNotNull null
        val full = words.subList(start, words.size).joinToString(" ").lowercase()
        if (full.length < 6 || full.split(' ').size < 2) null else abbr.lowercase() to full
    }.distinct().toList()

    private val ENTRY = Regex("^\\s*([\\p{L}][^\\d\\n]{1,70}?)[,:]?\\s+((?:\\d{1,4}(?:\\s*[–-]\\s*\\d{1,4})?[a-z]?(?:\\s*,\\s*|\\s*$))+)")

    /** A page of a book's own index: most lines are "term, 12, 45–47". */
    fun isIndexPage(text: String): Boolean {
        val ls = text.lines().map { it.trim() }.filter { it.length >= 3 }
        return ls.size >= 12 && ls.count { ENTRY.containsMatchIn(it) } >= ls.size * 0.45
    }

    /** The entries of an index page: term (lower-case) → its pages. */
    fun indexEntries(text: String): List<Pair<String, List<Int>>> = text.lines().mapNotNull { l ->
        val m = ENTRY.find(l) ?: return@mapNotNull null
        val term = m.groupValues[1].trim(' ', ',', ':', '.').lowercase()
        if (term.length < 3 || term.count { it.isLetter() } < 3) return@mapNotNull null
        val pages = Regex("(\\d{1,4})(?:\\s*[–-]\\s*(\\d{1,4}))?").findAll(m.groupValues[2]).flatMap { p ->
            val a = p.groupValues[1].toInt(); val b = p.groupValues[2].toIntOrNull()?.let { if (it < a) (a.toString().dropLast(it.toString().length) + it).toIntOrNull() ?: a else it } ?: a
            (a..minOf(b, a + 5)).asSequence()
        }.distinct().take(12).toList()
        if (pages.isEmpty()) null else term to pages
    }

    /** Index terms that fit a question: every word of the term is in the question (term "dengue fever" for "dengue fever fluids"). */
    fun fits(term: String, questionWords: Set<String>): Boolean {
        val ws = Regex("[\\p{L}]{3,}").findAll(term).map { it.value }.filter { it !in SMALL }.toList()
        return ws.isNotEmpty() && ws.all { w -> questionWords.any { q -> q.startsWith(w.take(maxOf(4, w.length - 2))) || w.startsWith(q.take(maxOf(4, q.length - 2))) } }
    }
}

/**
 * Meaning vectors of every passage kept in memory as small whole numbers (-127..127), in plain arrays: about 100 bytes a passage
 * (a library of 1,000 books, some 800,000 passages, takes about 90 MB). Ids must be added in increasing order.
 */
class VecIndex(val dim: Int, capacity: Int = 1024) {
    var ids = LongArray(capacity); private set
    var files = LongArray(capacity); private set
    var data = ByteArray(capacity * dim); private set
    var size = 0; private set

    fun add(id: Long, file: Long, v: (Int) -> Float) {
        if (size == ids.size) {
            val n = ids.size * 2
            ids = ids.copyOf(n); files = files.copyOf(n); data = data.copyOf(n * dim)
        }
        ids[size] = id; files[size] = file
        val o = size * dim
        for (j in 0 until dim) data[o + j] = Math.round(v(j) * 127f).coerceIn(-127, 127).toByte()
        size++
    }

    /** Gives back the room kept for more (after loading). */
    fun trim(): VecIndex { if (ids.size > size) { ids = ids.copyOf(size); files = files.copyOf(size); data = data.copyOf(size * dim) }; return this }

    /** Where passage [id] is (-1 if it has no vector). */
    fun indexOf(id: Long): Int { val i = java.util.Arrays.binarySearch(ids, 0, size, id); return if (i >= 0) i else -1 }

    fun cosine(qv: FloatArray, i: Int): Float { var s = 0f; val o = i * dim; for (j in 0 until dim) s += qv[j] * data[o + j]; return s / 127f }

    /** The [k] passages closest in meaning to [qv] (only in [allowed] books when given), best first. */
    fun top(qv: FloatArray, k: Int, allowed: Set<Long>? = null): List<Long> {
        if (qv.size != dim || k <= 0) return emptyList()
        // a small min-heap of the best k so far: no list of every passage, no full sort
        val hs = FloatArray(k); val hi = IntArray(k); var n = 0
        fun down(i0: Int) { var i = i0; while (true) { val l = 2 * i + 1; val r = l + 1; var m = i
            if (l < n && hs[l] < hs[m]) m = l; if (r < n && hs[r] < hs[m]) m = r; if (m == i) return
            val ts = hs[i]; hs[i] = hs[m]; hs[m] = ts; val ti = hi[i]; hi[i] = hi[m]; hi[m] = ti; i = m } }
        var lastFile = Long.MIN_VALUE; var lastOk = true
        for (i in 0 until size) {
            if (allowed != null) { val f = files[i]; if (f != lastFile) { lastFile = f; lastOk = f in allowed }; if (!lastOk) continue }
            val s = cosine(qv, i)
            if (n < k) { hs[n] = s; hi[n] = i; n++; var c = n - 1
                while (c > 0) { val p = (c - 1) / 2; if (hs[p] <= hs[c]) break; val ts = hs[p]; hs[p] = hs[c]; hs[c] = ts; val ti = hi[p]; hi[p] = hi[c]; hi[c] = ti; c = p } }
            else if (s > hs[0]) { hs[0] = s; hi[0] = i; down(0) }
        }
        return (0 until n).sortedByDescending { hs[it] }.map { ids[hi[it]] }
    }
}
