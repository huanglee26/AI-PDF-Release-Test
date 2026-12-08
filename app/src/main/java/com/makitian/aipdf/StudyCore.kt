package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs).
// Quizzes and flashcards: asking the AI, checking each item against the book, spaced review. Pure Kotlin.

import kotlin.math.ceil
import kotlin.math.max

/** A quiz or a flashcard deck, made from a chapter, a page range or a topic. */
data class Deck(val id: Long, val name: String, val kind: String, val fileId: Long, val fromPage: Int, val toPage: Int,
                val created: Long, val count: Int = 0, val due: Int = 0) {
    val isQuiz get() = kind == "quiz"
}

/**
 * One question or card. type: "mcq" (answer = index of the right choice), "tf" (answer = "True"/"False"),
 * or "card" (answer = the back of the card). due/ivl/ease/reps: spaced review (ivl in days).
 */
data class StudyItem(val id: Long, val deckId: Long, val type: String, val front: String, val choices: List<String>, val answer: String,
                     val why: String, val fileId: Long, val page: Int, val due: Long = 0, val ivl: Double = 0.0, val ease: Double = 2.5, val reps: Int = 0) {
    val rightIndex get() = answer.toIntOrNull() ?: -1
    /** The answer as words, for cards, exports and checks. */
    val answerText get() = when (type) { "mcq" -> choices.getOrNull(rightIndex) ?: ""; else -> answer }
}

/** What to make: kind "quiz"/"cards"; type "mcq"/"tf"/"case" for quizzes; level "easy"/"medium"/"hard". */
data class StudyReq(val kind: String, val type: String, val level: String, val count: Int, val title: String,
                    val fileId: Long = 0, val from: Int = 0, val to: Int = 0, val topic: String? = null)

/** Builds questions and cards with the AI, one part of the text at a time, and keeps only those the text supports. */
object StudyMaker {
    /** A piece of the source: pages (book, page, text) of up to about [size] characters. */
    class Part(val pages: List<Triple<Long, Int, String>>) { val text get() = pages.joinToString("\n") { it.third } }

    fun parts(pages: List<Triple<Long, Int, String>>, size: Int = 1800, clean: (String) -> String = { it }): List<Part> {
        val out = ArrayList<Part>(); var cur = ArrayList<Triple<Long, Int, String>>(); var len = 0
        for ((f, p, t0) in pages) {
            val t = clean(t0).trim()
            if (t.length < 80) continue
            // a long page is split; a short one joins the next
            t.chunked(size).forEach { piece ->
                if (len + piece.length > size && cur.isNotEmpty()) { out += Part(cur); cur = ArrayList(); len = 0 }
                cur += Triple(f, p, piece); len += piece.length
            }
        }
        if (cur.isNotEmpty()) out += Part(cur)
        return out
    }

    /** At most [n] parts, spread evenly over the chapter (not just its first pages). */
    fun spread(parts: List<Part>, n: Int): List<Part> =
        if (parts.size <= n) parts else List(n) { k -> parts[(k * parts.size) / n] }

    private fun levelRule(level: String) = when (level) {
        "easy" -> "Level: basic recall of definitions, names and key facts."
        "hard" -> "Level: board-exam. Ask the student to apply a fact: the best next step, the most likely cause or the correct choice in a situation."
        else -> "Level: understanding: causes, mechanisms, features, and when to use what."
    }

    fun prompt(r: StudyReq, n: Int, text: String, avoid: List<String>): String = buildString {
        val avoidLine = if (avoid.isEmpty()) "" else "Do not repeat these: " + avoid.takeLast(12).joinToString("; ") { it.take(70) } + "\n"
        when {
            r.kind == "cards" -> {
                append("Make exactly $n flashcards from the TEXT below, for a student to memorise.\n")
                append("Rules:\n- Each card tests one important fact stated in the TEXT. Use nothing that is not in the TEXT.\n")
                append("- FRONT is a short question or a term. BACK is the answer in under 25 words.\n")
                append("- Copy numbers, doses, units and names exactly as written.\n$avoidLine")
                append("Write the cards in exactly this format, with a line --- between cards:\nFRONT: <question or term>\nBACK: <answer>\n")
            }
            r.type == "tf" -> {
                append("Write exactly $n true-or-false statements from the TEXT below, for a student.\n")
                append("Rules:\n- Each statement is about one important fact in the TEXT. About half are true; a false one changes one detail of a fact in the TEXT.\n")
                append("- WHY gives the correct fact as written in the TEXT.\n- Copy numbers, doses, units and names exactly.\n- ${levelRule(r.level)}\n$avoidLine")
                append("Write them in exactly this format, with a line --- between them:\nS: <statement>\nANSWER: True or False\nWHY: <the correct fact>\n")
            }
            else -> {
                append("Write exactly $n multiple-choice questions from the TEXT below, for a student.\n")
                append("Rules:\n- Each question tests one important fact stated in the TEXT. Use nothing that is not in the TEXT.\n")
                if (r.type == "case") append("- Start each question with a short case (2 to 3 sentences about a patient or situation), then ask about it.\n")
                append("- 4 choices, exactly one correct. Wrong choices must be believable, ideally other items from the TEXT. Never use \"all of the above\" or \"none of the above\".\n")
                append("- Copy numbers, doses, units and names exactly.\n- ${levelRule(r.level)}\n$avoidLine")
                append("Write each question in exactly this format, with a line --- between questions:\nQ: <question>\nA) <choice>\nB) <choice>\nC) <choice>\nD) <choice>\nANSWER: <A, B, C or D>\nWHY: <one sentence with the fact from the TEXT>\n")
            }
        }
        append("\nTEXT:\n").append(text)
    }

    /**
     * Items written by the model (still to be checked). Small models drift from the format
     * ("**Question 1:**", "1. Q:", "(A)", "Correct answer: B) …", "Explanation:"), so the reply is tidied first.
     */
    fun parse(r: StudyReq, out: String): List<StudyItem> {
        val tidy = out.replace("\r", "").lines().joinToString("\n") { l ->
            l.replace(Regex("\\*\\*|__|`"), "")
                .replace(Regex("^\\s*(?:#+\\s*)?(?:\\d+[.)]\\s+)(?=(?:Q|S|FRONT|Question|Statement)\\b)", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^(\\s*)(?:Question|Q)\\s*\\d*\\s*[:.)]", RegexOption.IGNORE_CASE), "$1Q:")
                .replace(Regex("^(\\s*)Statement\\s*\\d*\\s*[:.)]", RegexOption.IGNORE_CASE), "$1S:")
                .replace(Regex("^(\\s*)(?:Correct answer|Right answer|Answer)\\s*(?:is)?\\s*[:.)-]", RegexOption.IGNORE_CASE), "$1ANSWER:")
                .replace(Regex("^(\\s*)(?:Explanation|Rationale|Reason|Why)\\s*[:.)-]", RegexOption.IGNORE_CASE), "$1WHY:")
                .replace(Regex("^(\\s*)(?:Front|Term)\\s*[:.)-]", RegexOption.IGNORE_CASE), "$1FRONT:")
                .replace(Regex("^(\\s*)(?:Back|Definition)\\s*[:.)-]", RegexOption.IGNORE_CASE), "$1BACK:")
        }
        val blocks = tidy.split(Regex("\\n\\s*-{3,}\\s*\\n|\\n(?=\\s*(?:Q|S|FRONT)\\s*:)"))
        // the value after "NAME:", or on the next line if the model put it there
        fun field(b: String, name: String): String? {
            val m = Regex("(?im)^\\s*$name\\s*:[ \\t]*(.*)$").find(b) ?: return null
            val v = m.groupValues[1].trim().ifEmpty { b.substring(m.range.last + 1).lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "" }
            return v.trim('*', ' ').ifEmpty { null }
        }
        return blocks.mapNotNull { b ->
            when {
                r.kind == "cards" -> {
                    val f = field(b, "FRONT") ?: field(b, "Q") ?: return@mapNotNull null
                    val back = field(b, "BACK") ?: field(b, "ANSWER") ?: return@mapNotNull null
                    StudyItem(0, 0, "card", f, emptyList(), back, "", 0, 0)
                }
                r.type == "tf" -> {
                    val st = field(b, "S") ?: field(b, "Q") ?: return@mapNotNull null
                    val a = field(b, "ANSWER")?.lowercase() ?: return@mapNotNull null
                    val v = when { a.startsWith("t") -> "True"; a.startsWith("f") -> "False"; else -> return@mapNotNull null }
                    StudyItem(0, 0, "tf", st, emptyList(), v, field(b, "WHY") ?: "", 0, 0)
                }
                else -> {
                    val q = field(b, "Q") ?: return@mapNotNull null
                    val ch = listOf("A", "B", "C", "D").map { l ->
                        Regex("(?im)^\\s*(?:[-•*]\\s*)?\\(?$l\\s*[).:\\]-]\\s*(.+)$").find(b)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
                    }
                    if (ch.map { it.lowercase() }.distinct().size < 4 || ch.any { Regex("(?i)all of the above|none of the above").containsMatchIn(it) }) return@mapNotNull null
                    val ans = field(b, "ANSWER") ?: return@mapNotNull null
                    // the choice's own words ("B) Orthostatic hypotension"), else the letter ("B", "(B)", "Option B")
                    val na = norm(ans)
                    val a = ch.withIndex().filter { (_, c) -> norm(c).let { it.length >= 3 && na.contains(it) } }.maxByOrNull { it.value.length }?.let { 'A' + it.index }
                        ?: Regex("(?i)^\\W*(?:option\\s+|choice\\s+)?([ABCD])(?![a-z])").find(ans)?.groupValues?.get(1)?.uppercase()?.first()
                        ?: return@mapNotNull null
                    StudyItem(0, 0, "mcq", q, ch, (a - 'A').toString(), field(b, "WHY") ?: "", 0, 0)
                }
            }
        }
    }

    /**
     * Text made comparable: PDF ligatures (ﬁ → fi), odd dashes, quotes, dots and spaces evened out,
     * words split across lines joined, thousands commas dropped.
     */
    fun norm(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).lowercase()
        .replace(Regex("[\u2010-\u2015\u2212]"), "-").replace(Regex("[\u2018\u2019\u201C\u201D`´]"), "'")
        .replace('\u00B7', '.').replace('\u00D7', 'x').replace('\u00B5', 'μ')
        .replace(Regex("(\\p{L})-\\s*\\n\\s*(\\p{L})"), "$1$2")
        .replace(Regex("(\\d),(\\d{3})(?!\\d)"), "$1$2")
        .replace(Regex("\\s+"), " ")

    private fun words(s: String) = Regex("[a-z0-9]+(?:[./][0-9]+)?").findAll(norm(s)).map { it.value }
        .filter { it.length >= 4 || it.any(Char::isDigit) }.filter { it !in STOP }.toList()
    private val STOP = setOf("which", "what", "with", "that", "this", "from", "most", "following", "true", "false", "about",
        "their", "there", "these", "those", "have", "been", "were", "when", "does", "into", "than", "they", "will", "should", "would",
        "because", "text", "states", "stated", "correct", "answer", "patient", "option")

    /** A word is in the text if it, or its stem (syncopal ~ syncope, causes ~ cause), is. */
    private fun has(t: String, w: String) = t.contains(w) || (w.length >= 6 && !w.any(Char::isDigit) && t.contains(w.take(w.length - 2).take(7)))

    /** Why the last items were thrown out (for the message when nothing is kept). */
    @Volatile var lastReject = ""

    /**
     * Is the item's answer really in the text? Numbers in the answer and explanation must be in the text exactly;
     * most of their words must appear. (The question itself isn't checked for numbers: a case invents an age,
     * and a false statement changes a detail on purpose.)
     */
    fun supported(it: StudyItem, text: String): Boolean {
        val t = norm(text)
        val key = when (it.type) { "tf" -> it.why.ifBlank { if (it.answer == "True") it.front else "" }; else -> it.answerText + " " + it.why }
        if (key.isBlank()) { lastReject = "no explanation"; return false }
        val numText = when (it.type) { "tf" -> it.why.ifBlank { if (it.answer == "True") it.front else "" }; else -> it.answerText + " " + it.why }
        val nums = Regex("\\d+(?:[.,/]\\d+)*").findAll(norm(numText)).map { m -> m.value }.toList()
        nums.firstOrNull { n -> !t.contains(n) }?.let { lastReject = "number $it not in the text"; return false }
        val w = words(key).distinct()
        if (w.isEmpty()) return (it.answerText.length <= 40 && t.contains(norm(it.answerText).trim())).also { ok -> if (!ok) lastReject = "answer not in the text" }
        val hit = w.count { has(t, it) }
        return (hit >= max(1, ceil(w.size * 0.6).toInt())).also { ok -> if (!ok) lastReject = "only $hit of ${w.size} words in the text" }
    }

    /** The page (book, page) the item comes from: the one sharing most words with its answer. */
    fun pageOf(it: StudyItem, part: Part): Pair<Long, Int> {
        val w = words(it.answerText + " " + it.why + " " + it.front)
        val best = part.pages.maxByOrNull { (_, _, t) -> val l = norm(t); w.count { has(l, it) } } ?: part.pages.first()
        return best.first to best.second
    }

    fun similar(a: String, b: String): Boolean {
        val x = words(a).toSet(); val y = words(b).toSet()
        if (x.isEmpty() || y.isEmpty()) return a.equals(b, true)
        return x.intersect(y).size.toDouble() / minOf(x.size, y.size) > 0.8
    }

    // ---------- spaced review (a simple form of the method most flashcard apps use) ----------
    fun review(it: StudyItem, grade: Int, now: Long = System.currentTimeMillis()): StudyItem {
        // grade: 0 again, 1 hard, 2 good, 3 easy
        val day = 86_400_000L
        return when (grade) {
            0 -> it.copy(reps = 0, ivl = 0.0, ease = max(1.3, it.ease - 0.2), due = now + 60_000L)
            1 -> { val i = max(1.0, it.ivl * 1.2); it.copy(reps = it.reps + 1, ivl = i, ease = max(1.3, it.ease - 0.15), due = now + (i * day).toLong()) }
            else -> {
                var i = when (it.reps) { 0 -> 1.0; 1 -> 3.0; else -> it.ivl * it.ease }
                var e = it.ease
                if (grade == 3) { i *= 1.3; e += 0.15 }
                it.copy(reps = it.reps + 1, ivl = i, ease = e, due = now + (i * day).toLong())
            }
        }
    }

    fun nextIn(it: StudyItem, grade: Int): String {
        val d = review(it, grade, 0).due
        return when { d < 3_600_000L -> "1 min"; d < 86_400_000L * 1.5 -> "1 day"; else -> "${(d / 86_400_000L)} days" }
    }

    // ---------- export ----------
    /** Tab-separated file Anki imports directly (front, back). */
    fun anki(items: List<StudyItem>): String = items.joinToString("\n") { i ->
        fun clean(s: String) = s.replace('\t', ' ').replace("\n", "<br>")
        val front = when (i.type) {
            "mcq" -> i.front + "<br>" + i.choices.mapIndexed { k, c -> "${'A' + k}) $c" }.joinToString("<br>")
            "tf" -> i.front + "<br>(True or false?)"
            else -> i.front
        }
        val back = when (i.type) {
            "mcq" -> "${'A' + i.rightIndex}) ${i.answerText}" + if (i.why.isNotBlank()) "<br>${i.why}" else ""
            "tf" -> i.answer + if (i.why.isNotBlank()) "<br>${i.why}" else ""
            else -> i.answer
        } + " (p. ${i.page})"
        clean(front) + "\t" + clean(back)
    }

    // ---------- quiz requests typed in Ask ----------
    private val INTENT = Regex("(?i)\\b(quiz|mcqs?|multiple[- ]choice|flash ?cards?|practice questions?|exam questions?|test me|true or false|true/false)\\b")
    fun isRequest(q: String) = INTENT.containsMatchIn(q)

    /** Settings → Most questions per quiz: the choices, and how long a set takes. */
    val LIMITS = listOf(30, 50, 100, 200)
    val SIZES = listOf(5, 10, 20, 30, 50, 100, 200)

    /** A plain warning for big sets (null for 30 or fewer). */
    fun bigSetWarning(count: Int, pc: Boolean): String? = if (count <= 30) null else
        "$count ${if (pc) "takes about ${count / 3}–${count / 2} minutes on most PCs" else "takes about ${count / 2}–$count minutes on a phone"}. " +
        "Keep the app open while they're written${if (pc) "" else " (the phone may get warm)"}. " +
        "The AI only keeps what it can check against the pages, so a short chapter may give fewer, and some may be alike."

    /** "draft 5 multiple choice questions on myocardial infarction" → (quiz, mcq, 5, "myocardial infarction"). */
    fun fromQuestion(q: String, max: Int = 30): StudyReq {
        val cards = Regex("(?i)flash ?cards?").containsMatchIn(q)
        val tf = Regex("(?i)true or false|true/false").containsMatchIn(q)
        val case = Regex("(?i)\\b(case|vignette|clinical scenario)").containsMatchIn(q)
        val n = Regex("\\b(\\d{1,3})\\b").find(q)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, max) ?: if (cards) 10 else 5
        val topic = q.replace(Regex("(?i)^.*?\\b(on|about|regarding|covering|for)\\s+"), "")
            .replace(Regex("(?i)\\b(please|draft|make|create|give me|write|generate|quiz me|test me|\\d+|multiple[- ]choice|mcqs?|questions?|quiz|flash ?cards?|true or false|true/false|case[- ]based|vignettes?|practice|exam)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim(' ', '?', '.', ':').ifBlank { q }
        return StudyReq(if (cards) "cards" else "quiz", if (tf) "tf" else if (case) "case" else "mcq", if (case) "hard" else "medium", n,
            (if (cards) "Flashcards: " else "Quiz: ") + topic.replaceFirstChar { it.uppercase() }, topic = topic)
    }
}
