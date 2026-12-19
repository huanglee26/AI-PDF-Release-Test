package com.makitian.aipdf

import kotlin.coroutines.cancellation.CancellationException

// Shared by the phone and PC apps (the same file is in both, only the package line differs).
// How one answer is written and checked, step by step. Pure Kotlin: the app hands in its AI, the passages found and where to show the answer.

/** Where an answer is shown while it's written. */
interface AnswerView {
    var status: String
    var text: String
    var followUps: List<String>
    /** Which of the passages has its page picture shown (-1: none). */
    var figure: Int
    /** The passages the answer uses, in citation order ([1] is the first). */
    fun showSources(used: List<Src>)
}

/**
 * What was asked, and how. [question] has the spelling fixes; [typed] is as typed (for weights and doses).
 * [image]: the picture of the page shown with the answer (AnswerView.figure), for an AI that can look at it.
 */
class Ask(
    val question: String, val typed: String, val prevQ: String?, val prevA: String?,
    val style: String, val freedom: String, val compare: Boolean,
    val max: Int, val firstMax: Int, val cap: Int,
    val image: String? = null, val calcOn: Boolean = true,
    /** Light mode (Qwen): one AI pass per answer; the app's own checks stand in for the AI's re-read, and "Ask next" comes on request. */
    val light: Boolean = false,
    /** Medical tools on (Settings): asking back for a weight, and adding a drug's maximum dose. */
    val medical: Boolean = true,
    /** Settings → Book words: for doses, numbers and criteria the AI picks the book's lines and the app copies them word for word. */
    val bookWords: Boolean = true,
)

/**
 * Writes one answer:
 * 1. a passage that doesn't help is swapped for the next best one;
 * 2. Careful style: the AI first picks the lines of each passage that answer the question (a passage with none is swapped too),
 *    then writes only from those lines;
 * 3. the answer is checked: numbers against the books, the arithmetic redone, and (Careful) every sentence against the page it
 *    cites, looking in the other passages, the next best ones and one more search before marking it ⚠️;
 * 4. the app's own sums go on top, and a dose question that misses the weight (or age, kidney problems…) asks for it.
 */
class AnswerFlow(
    /** The AI: writes for a prompt (with a page picture or not), streaming the text so far; true if it got stuck repeating itself. */
    private val gen: suspend (prompt: String, image: String?, temp: Double, maxChars: Int, onText: (String) -> Unit) -> Boolean,
    /** The sharper look's scores of passages for a question (null when it's off). */
    private val score: ((String, List<String>) -> FloatArray?)? = null,
    /** One more search of the library (for a sentence the passages don't back up); null for none. */
    private val more: (suspend (String) -> List<Src>)? = null,
) {
    companion object {
        const val MAX_SWAPS = 3
        const val MAX_SEARCHES = 2
        fun temp(freedom: String) = when (freedom) { "open" -> 0.5; "balanced" -> 0.35; else -> 0.25 }
        fun careful(style: String) = style == "careful"
        private fun same(a: Src, b: Src) = a.book == b.book && a.page == b.page && a.unit == b.unit
        private val CITES = Regex("\\s*\\[\\d+(?:\\s*,\\s*\\d+)*\\]")
    }

    /** The passage has at least one of the question's meaning words (and the sharper look doesn't rule it out). */
    private fun helps(q: String, s: Src, sc: Float?): Boolean =
        (AnswerKit.meaning(q).isEmpty() || AnswerKit.backed(q, s.text) > 0.0) && (sc == null || sc > -7f)

    private fun next(q: String, reserve: ArrayDeque<Src>, used: List<Src>): Src? {
        while (reserve.isNotEmpty()) {
            val r = reserve.removeFirst()
            if (used.any { same(it, r) }) continue
            val sc = runCatching { score?.invoke(q, listOf(r.text.take(1200)))?.firstOrNull() }.getOrNull()
            if (helps(q, r, sc)) return r
        }
        return null
    }

    /**
     * About something else: another passage has every word of what the question is about (its topic) and this one has none
     * ("amoxicillin pneumonia": a page on cefalexin for skin infections). Never true when no passage has the whole topic,
     * so books that use other words for it (heart attack / myocardial infarction) are left alone.
     */
    private fun offTopic(topic: List<String>, s: Src, all: List<Src>): Boolean {
        if (topic.isEmpty()) return false
        val low = s.text.lowercase()
        if (topic.any { low.contains(it) }) return false
        return all.any { o -> o !== s && o.text.lowercase().let { t -> topic.all { t.contains(it) } } }
    }

    /**
     * Swaps passages that don't help for the next best ones (never the one whose picture is shown); one about something else
     * than the question is left out if nothing better is found. Returns how many were swapped.
     */
    private fun screen(q: String, srcs: MutableList<Src>, reserve: ArrayDeque<Src>, keep: Src?): Int {
        val topic = AnswerKit.topic(q)
        val off = srcs.filter { it !== keep && offTopic(topic, it, srcs) }.toSet()
        if (reserve.isEmpty()) { if (off.isNotEmpty() && off.size < srcs.size) srcs.removeAll { it in off }; return 0 }
        val sc = runCatching { score?.invoke(q, srcs.map { it.text.take(1200) }) }.getOrNull()?.takeIf { it.size == srcs.size }
        val best = sc?.maxOrNull()
        var swaps = 0
        val gone = HashSet<Src>()
        for (i in srcs.indices) {
            if (srcs[i] === keep) continue
            val far = sc != null && best != null && sc[i] < -7f && best - sc[i] > 6f
            if (helps(q, srcs[i], null) && !far && srcs[i] !in off) continue
            val r = if (swaps < MAX_SWAPS) next(q, reserve, srcs)?.takeIf { !offTopic(topic, it, srcs) } else null
            if (r != null) { srcs[i] = r; swaps++ } else if (srcs[i] in off) gone += srcs[i]
        }
        if (gone.size < srcs.size) srcs.removeAll { it in gone }
        return swaps
    }

    /** Step 1 of a careful answer: the AI's picked lines for each passage (null: it didn't say). */
    private suspend fun pick(q: String, list: List<Src>, room: Int): List<List<Int>?> {
        var out = ""
        runCatching { gen(AnswerKit.pickPrompt(q, list, room), null, 0.1, 400) { out = it } }.onFailure { if (it is CancellationException) throw it }
        val m = AnswerKit.parsePick(out, 1, list.size)
        // the lines sharing most words with the question are added too: a small AI can miss the one line that answers
        return list.indices.map { i ->
            val ai = m[i + 1] ?: return@map null
            val code = AnswerKit.matchLines(q, list[i].text, room)
            if (ai.isEmpty()) code.filter { it.second >= 3 }.map { it.first } else (ai + code.map { it.first }).distinct().sorted()
        }
    }

    /** Book words: the AI picks the lines that answer [q]; the answer is its one-line summary and those lines as written. Null: answer as usual. */
    private suspend fun bookWords(q: String, srcs: List<Src>, a: Ask): String? {
        val lines = AnswerKit.bookLines(q, srcs, a.max, a.firstMax)
        if (lines.size < 2) return null
        var out = ""
        runCatching { gen(AnswerKit.bookPrompt(q, srcs, lines), null, 0.1, 700) { out = it } }.onFailure { if (it is CancellationException) throw it }
        val (sum, ids0) = AnswerKit.parseBook(out, lines.size) ?: return null
        // a small AI can miss the one line that answers: the line sharing most words with the question (with a number) goes in too
        val w = AnswerKit.meaning(q)
        val best = lines.indices.maxByOrNull { k -> val l = lines[k].second; w.count { l.lowercase().contains(it) } * 10 + (if (l.any(Char::isDigit)) 1 else 0) }
        val topic = AnswerKit.topic(q)
        val ids = if (best != null && best !in ids0 && ids0.size < 3 && w.count { lines[best].second.lowercase().contains(it) } >= 2 && lines[best].second.any(Char::isDigit) &&
            (topic.isEmpty() || topic.any { lines[best].second.lowercase().contains(it) }))
            ids0 + best else ids0
        return AnswerKit.bookAnswer(sum, lines, ids)
    }

    /** Writes the answer into [view] and returns the passages it uses. */
    suspend fun write(a: Ask, first: List<Src>, reserve0: List<Src>, view: AnswerView): List<Src> {
        val q = a.question
        val careful = careful(a.style) && !a.compare
        val srcs = first.toMutableList()
        val reserve = ArrayDeque(reserve0)
        // the passage whose page picture is shown stays in
        val keep = first.getOrNull(view.figure)
        fun publish() { view.showSources(srcs.toList()); view.figure = keep?.let { k -> srcs.indexOfFirst { it === k } } ?: -1 }

        // 1. passages that don't help are swapped for the next best ones
        var swaps = if (a.compare) 0 else screen(q, srcs, reserve, keep)
        publish()

        // 2. Careful: pick the lines that answer the question; a passage with none is swapped (a few times at most)
        var factSrcs: List<Src>? = null
        val room = maxOf(a.max, 900)
        val bookOk = a.bookWords && !a.compare && a.style != "notes" && a.style != "simple" && (a.image == null || view.figure < 0) && AnswerKit.numberQuestion(q)
        // (Book words picks the lines itself)
        if (careful && !bookOk) {
            view.status = "Picking the lines that answer it…"
            val picks = pick(q, srcs, room).toMutableList()
            if (picks.any { it != null }) {
                var round = 0
                while (round < 2 && swaps < MAX_SWAPS) {
                    val none = srcs.indices.filter { picks[it]?.isEmpty() == true && srcs[it] !== keep }
                    if (none.isEmpty()) break
                    val repl = ArrayList<Pair<Int, Src>>()
                    for (i in none) { if (swaps >= MAX_SWAPS) break; next(q, reserve, srcs + repl.map { it.second })?.let { repl += i to it; swaps++ } }
                    if (repl.isEmpty()) break
                    view.status = "Reading the next best page…"
                    repl.forEach { (i, r) -> srcs[i] = r }
                    val again = pick(q, repl.map { it.second }, room)
                    repl.forEachIndexed { k, (i, _) -> picks[i] = again[k] }
                    round++
                }
                // passages that still don't help are left out (unless none helps: then the AI reads them all and can say so)
                if (srcs.indices.any { picks[it]?.isEmpty() != true }) {
                    val drop = srcs.indices.filter { picks[it]?.isEmpty() == true && srcs[it] !== keep }.toSet()
                    val kept = srcs.indices.filter { it !in drop }
                    val keptPicks = kept.map { picks[it] }
                    val keptSrcs = kept.map { srcs[it] }
                    srcs.clear(); srcs.addAll(keptSrcs)
                    factSrcs = srcs.mapIndexed { i, s -> keptPicks[i]?.takeIf { it.isNotEmpty() }?.let { AnswerKit.facts(s, it, room) } ?: s }
                }
            }
            publish()
        }

        // 3. the app's own sums, from the passages used
        val texts0 = srcs.map { it.text }
        val calcLines = if (a.calcOn && !a.compare) runCatching { Calc.work(a.typed, texts0) }.getOrDefault(emptyList()) else emptyList()
        val calcText = Calc.block(calcLines)

        // 4. write (Book words: doses, numbers and criteria come as the book's own lines, picked by the AI)
        var plain = ""
        var notFound = false
        var corrected = false
        val book = if (bookOk) {
            view.status = "Picking the book's lines…"
            bookWords(q, srcs, a)
        } else null
        if (book != null) { plain = book; view.text = book } else {
        val figure = view.figure
        var image = if (figure >= 0) a.image else null
        fun prompt(): String = if (a.compare) AnswerKit.comparePrompt(q, srcs, a.max)
            else AnswerKit.prompt(q, factSrcs ?: srcs, a.prevQ, a.prevA, a.style, a.max, if (image != null) figure else -1, a.firstMax, a.freedom,
                a.cap, Calc.forAi(calcLines), facts = factSrcs != null)
        val live = AnswerKit.LiveFix(texts0, q, calcText)
        val plans = !a.compare && AnswerKit.plans(a.style)
        // the answer as the AI wrote it (the screen shows it with the numbers checked); every later step works on this clean copy,
        // so the AI never sees, copies or jumbles the app's ⚠️ marks
        var raw = ""
        fun shown(t: String) { plain = t; view.text = live.apply(t) }
        val show: (String) -> Unit = { t ->
            raw = t
            if (plans) { val i = t.indexOf("ANSWER:"); if (i >= 0) { view.status = ""; shown(t.substring(i + 7).trimStart()) } }
            else { view.status = ""; shown(t) }
        }
        val budget = AnswerKit.budget(a.style) + if (plans) 800 else 0
        // doses and numbers: the AI's surest words (a slipped digit is less likely)
        val t = if (a.freedom == "strict" && AnswerKit.numberQuestion(q)) 0.1 else temp(a.freedom)
        suspend fun write(extra: String = "", tt: Double = t): Boolean = try {
            gen(prompt() + extra, image, tt, budget, show)
        } catch (e: CancellationException) { throw e } catch (e: Throwable) {
            // reading the picture failed: answer from the text alone (the picture is still shown)
            if (image == null) throw e
            image = null
            view.status = "Answering from the text…"; shown(""); raw = ""
            gen(prompt() + extra, null, tt, budget, show)
        }
        view.status = if (image != null) "Reading the figure…" else if (plans) "Thinking…" else "Writing…"
        // it got stuck repeating itself (or a number ran on, "10000000"): write it once more and keep the better one
        if (write()) {
            val firstText = plain
            view.status = "Rewriting to avoid repetition…"; shown("")
            write(AnswerKit.NO_REPEAT, t + 0.2)
            if (plain.length < firstText.length / 2) shown(firstText)
        }
        // the model skipped the plan format: everything except a stray NOTES block
        if (plain.isBlank()) shown(raw.substringAfter("ANSWER:").replace(Regex("(?s)^\\s*NOTES:.*?\\n\\n"), "").trim())
        // "not found" although passages were found: one more careful look at the whole passages, since books often use other words
        if (!a.compare && AnswerKit.MISSED.containsMatchIn(plain)) {
            val firstText = plain
            factSrcs = null
            view.status = "Looking again more carefully…"; shown("")
            write(AnswerKit.LOOK_AGAIN)
            if (plain.isBlank()) shown(raw.substringAfter("ANSWER:").trim())
            if (plain.isBlank()) shown(firstText)
        }
        // a stray "Not found in your library." line after an answer with citations
        if (Regex("\\[\\d").containsMatchIn(plain) && !plain.trim().startsWith("Not found", true))
            plain = plain.lines().filterNot { Regex("(?i)^\\s*_?not found in your library\\.?_?\\s*$").matches(it) }.joinToString("\n").trim()
        // the app worked the sum out itself: its box is the working, so the AI's own (often garbled) working goes
        if (calcLines.isNotEmpty()) plain = AnswerKit.dropSums(AnswerKit.dropWorking(plain))
        notFound = plain.trim().startsWith("Not found", true)

        // 5. check
        // the AI re-reads its draft against the passages (Detailed, Study notes, Explain simply; Careful checks each sentence below instead)
        if (!careful && !a.light && a.style != "quick" && !a.compare && !notFound) {
            view.status = "Double-checking against your books…"
            val draft = plain; var checked = ""
            runCatching { gen(AnswerKit.checkPrompt(q, srcs, draft, (a.max * 0.75).toInt(), (a.firstMax * 0.75).toInt(), a.freedom), null, 0.3, draft.length + 600) { checked = it } }
                .onFailure { if (it is CancellationException) throw it }
            if (checked.trim().length >= draft.length * 0.4) plain = checked.trim()
            if (calcLines.isNotEmpty()) plain = AnswerKit.dropSums(AnswerKit.dropWorking(plain))
        }
        // wrong arithmetic in the working: one more careful try, kept only if it has fewer mistakes
        val wrong = if (a.compare) emptyList() else MathCheck.errors(plain)
        if (wrong.isNotEmpty()) {
            view.status = "Checking the calculation…"
            var redone = ""
            runCatching { gen(AnswerKit.fixMathPrompt(q, srcs, plain, wrong, a.max), null, 0.2, plain.length + 800) { redone = it } }
                .onFailure { if (it is CancellationException) throw it }
            if (redone.trim().length >= plain.length * 0.4 && MathCheck.errors(redone).size < wrong.size) plain = redone.trim()
        }
        // a result the AI states differently from the app's exact sum gets the app's number
        val formulas = calcLines.filter { it.source == 0 && it.what != "Dose" }.map { it.result }
        if (formulas.isNotEmpty()) AnswerKit.toApp(plain, formulas, a.typed).let { (t2, c) -> plain = t2; corrected = c }
        // "the books don't cover …" for something a passage does mention: one more look at that part (light mode: the claim goes)
        if (!a.compare && !notFound) {
            val gaps = AnswerKit.falseGaps(plain, srcs.map { it.text }, q).take(2)
            if (gaps.isNotEmpty()) {
                if (!a.light) view.status = "Looking again at what the books say…"
                val found = gaps.map { g ->
                    var add = ""
                    if (!a.light) runCatching { gen(AnswerKit.gapPrompt(q, g.topic, srcs, a.max), null, 0.2, 700) { add = it } }
                        .onFailure { if (it is CancellationException) throw it }
                    g to add.trim().takeUnless { it.isBlank() || it.trimStart().startsWith("NONE", true) || AnswerKit.MISSED.containsMatchIn(it) }.orEmpty()
                }
                plain = AnswerKit.fillGaps(plain, found)
            }
        }
        }
        var text = AnswerKit.tidy(plain)
        // Careful: each sentence against the page it cites (others, the next best pages, one more search; else ⚠️)
        if (careful && !notFound && book == null) {
            view.status = "Checking each line against your books…"
            text = support(q, text, srcs, reserve)
            publish()
        }
        text = AnswerKit.guard(text, srcs.map { it.text }, q, extra = calcText)
        // a working whose numbers are mostly not in the books (garbled) is taken out rather than covered in ⚠️
        text = AnswerKit.dropGarbled(text)
        // the patient the answer talks about is the one asked about ("a 70 kg child" for a 65-year-old man → "a 70 kg patient")
        text = AnswerKit.samePatient(text, q)
        if (notFound) text = text.trim() + "\n\nThe closest passages are linked below. Open one to check it yourself."
        else if (!a.compare && a.medical) AnswerKit.askBack(a.typed, srcs.map { it.text })?.takeIf { calcLines.isEmpty() }?.let { text += "\n\n$it" }
        // a cited page that's a badly read scan: say so, so its numbers are checked on the page
        if (!notFound) srcs.indices.filter { i -> Regex("\\[(?:\\d+\\s*,\\s*)*${i + 1}(?:\\s*,\\s*\\d+)*\\]").containsMatchIn(text) && AnswerKit.damaged(srcs[i].text) }
            .takeIf { it.isNotEmpty() }?.let { text += "\n\n" + AnswerKit.scanNote(it.map { i -> i + 1 }) }
        // asked for a maximum and the answer leaves out the one the book gives: add it
        if (!notFound && !a.compare && a.medical) AnswerKit.maxNote(q, text, srcs.map { it.text })?.let { text += "\n\n$it" }
        if (calcText.isNotEmpty()) text = calcText + "\n\n" + text + (if (corrected) "\n\n" + AnswerKit.CORRECTED_NOTE else "") +
            if (Calc.disagrees(calcLines, text)) "\n\n" + Calc.DISAGREE else ""
        view.text = text
        view.status = ""

        // 6. follow-up questions (light mode: only when asked for, with suggest())
        if (!notFound && !a.light) runCatching {
            var f = ""
            gen(AnswerKit.followUpPrompt(q, text), null, 0.4, 600) { f = it }
            view.followUps = f.lines().map { AnswerKit.delatex(it.trim().trimStart('-', '*', '•', ' ').trim()) }
                .filter { it.length in 8..120 && it.endsWith("?") }.take(3)
        }.onFailure { if (it is CancellationException) throw it }
        return srcs.toList()
    }

    /** "Ask next" questions for an answer, on request (light mode). */
    suspend fun suggest(question: String, answer: String): List<String> {
        var f = ""
        runCatching { gen(AnswerKit.followUpPrompt(question, answer), null, 0.4, 600) { f = it } }.onFailure { if (it is CancellationException) throw it }
        return f.lines().map { AnswerKit.delatex(it.trim().trimStart('-', '*', '•', ' ').trim()) }.filter { it.length in 8..120 && it.endsWith("?") }.take(3)
    }

    /**
     * Each sentence against the page it cites. If that page doesn't say it, another of the answer's pages, the next best pages or
     * one more search may: the citation is changed to that page. Otherwise the sentence is marked ⚠️.
     */
    private suspend fun support(q: String, answer: String, srcs: MutableList<Src>, reserve: ArrayDeque<Src>): String {
        val ss = AnswerKit.sentences(answer)
        if (ss.isEmpty()) return answer
        val lines = answer.lines().toMutableList()
        val edits = HashMap<Int, MutableList<Triple<Int, Int, String>>>()
        var searches = 0; var flagged = false
        for (s in ss) {
            fun ok(src: Src) = AnswerKit.backed(s.text, src.text, q) >= AnswerKit.SUPPORTED
            val cited = s.cites.filter { it in 1..srcs.size }
            if (cited.isNotEmpty() && cited.any { ok(srcs[it - 1]) }) continue
            var at = srcs.indexOfFirst { ok(it) }
            if (at < 0) {
                val r = reserve.firstOrNull { r -> srcs.none { same(it, r) } && ok(r) }
                if (r != null) { reserve.remove(r); srcs += r; at = srcs.lastIndex }
                else if (more != null && searches < MAX_SEARCHES) {
                    searches++
                    val found = runCatching { more!!.invoke(s.text) }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
                        .firstOrNull { f -> srcs.none { same(it, f) } && ok(f) }
                    if (found != null) { srcs += found; at = srcs.lastIndex }
                }
            }
            val piece = lines[s.line].substring(s.start, s.end)
            val lead = piece.takeWhile { it == ' ' }
            val old = CITES.findAll(piece).joinToString("") { it.value.trim() }
            var body = piece.trim().replace(CITES, "")
            val end = body.takeLastWhile { it in ".!?" }
            body = body.dropLast(end.length).trimEnd()
            val fixed = if (at >= 0) "$lead$body [${at + 1}]$end" else { flagged = true; "$lead$body${if (old.isEmpty()) "" else " $old"} ⚠️$end" }
            edits.getOrPut(s.line) { mutableListOf() } += Triple(s.start, s.end, fixed + if (piece.endsWith(" ") && !fixed.endsWith(" ")) " " else "")
        }
        edits.forEach { (li, es) ->
            var l = lines[li]
            es.sortedByDescending { it.first }.forEach { (x, y, t) -> l = l.substring(0, x) + t + l.substring(y) }
            lines[li] = l
        }
        val out = lines.joinToString("\n")
        return if (flagged) out + "\n\n" + AnswerKit.UNBACKED_NOTE else out
    }
}
