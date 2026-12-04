package com.makitian.aipdf

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig

/**
 * Offline model: .litertlm files (Gemma 4) on Google's LiteRT-LM. Tries GPU first, falls back to CPU.
 * (Older .task models used MediaPipe's LLM Inference, which Google has retired.)
 */
class Llm(private val ctx: Context) {
    private var lm: Engine? = null
    var backend = ""; private set
    /** True when the loaded model can look at pictures. */
    var vision = false; private set
    val ready get() = lm != null
    /** Models with a short memory get shorter sources (none of the current ones). */
    val small = false

    fun load(path: String, gpu: Boolean) {
        close()
        require(path.endsWith(".litertlm", true)) { "Older .task models aren't supported anymore. Download Gemma 4 E2B or E4B in Settings." }
        // try with picture understanding first (Gemma 4 can read images), then text only
        fun make(gpu: Boolean, vis: Boolean): Engine {
            val b = if (gpu) Backend.GPU() else Backend.CPU()
            val cfg = if (vis) EngineConfig(modelPath = path, backend = b, visionBackend = if (gpu) Backend.GPU() else Backend.CPU())
                      else EngineConfig(modelPath = path, backend = b)
            return Engine(cfg).also { it.initialize() }
        }
        for ((g, v) in listOf(true to true, true to false, false to true, false to false)) {
            if (g && !gpu) continue
            runCatching { lm = make(g, v); backend = if (g) "GPU" else "CPU"; vision = v }
            if (lm != null) break
        }
        if (lm == null) { lm = make(false, false); backend = "CPU"; vision = false }
    }

    /** How freely the model writes (Settings → AI freedom): low sticks to the text, higher is more natural. */
    @Volatile var temperature = 0.2

    /** Streams the answer; onText always receives the full text so far. */
    /**
     * Streams the answer; onText always receives the full text so far.
     * [maxChars]: stop at the first sentence end after this length. Returns true if it stopped because it was looping.
     */
    suspend fun generate(content: String, image: String? = null, temp: Double? = null, maxChars: Int = 6000, onText: (String) -> Unit): Boolean {
        val sb = StringBuilder()
        var looped = false
        lm?.let { engine ->
            // a short list of next-word choices: far fewer slipped digits ("4000" for "400"); the loop guard handles repeats
            engine.createConversation(ConversationConfig(samplerConfig = SamplerConfig(topK = 5, topP = 0.8, temperature = temp ?: temperature))).use { conv ->
                val flow = if (image != null && vision) conv.sendMessageAsync(Contents.of(Content.ImageFile(image), Content.Text(content)))
                           else conv.sendMessageAsync(content)
                try {
                    flow.collect { m ->
                        val s = m.toString()
                        // some versions stream the whole text so far, others only the new piece
                        if (sb.isNotEmpty() && s.length >= sb.length && s.startsWith(sb)) { sb.setLength(0); sb.append(s) } else sb.append(s)
                        // small models sometimes get stuck repeating the same line: stop there and keep one copy
                        if (looping(sb)) { looped = true; onText(unloop(sb.toString())); throw Stuck }
                        // word budget for the answer style: end at a full sentence once it's reached
                        if (sb.length > maxChars && (sb.endsWith(".") || sb.endsWith("\n"))) { onText(sb.toString()); throw Stuck }
                        onText(sb.toString())
                    }
                } catch (e: Stuck) { /* stopped on purpose */ }
            }
        }
        return looped
    }

    /** Asks the model for extra search words (synonyms, technical terms) for a question. */
    suspend fun keywords(q: String): String {
        var out = ""
        generate("List up to 8 search keywords, including synonyms, abbreviations and technical terms a textbook would use, " +
            "for finding the answer to this question. Reply with the keywords only, separated by commas.\nQuestion: $q", temp = 0.2) { out = it }
        return out.take(300)
    }

    fun close() {
        vision = false
        runCatching { lm?.close() }; lm = null
    }

    private object Stuck : Exception() { private fun readResolve(): Any = Stuck }

    companion object {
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
        private fun sources(hits: List<Hit>, max: Int, firstMax: Int = max, cap: Int? = null) = buildString {
            append("SOURCES:\n")
            // total text is capped: more passages means shorter ones (see Settings → Passages per answer)
            var budget = cap ?: (max * maxOf(5, hits.size) + (firstMax - max))
            hits.forEachIndexed { i, h ->
                val room = minOf(if (i == 0) firstMax else max, budget)
                if (room < 150) return@forEachIndexed
                val text = h.text.take(room)
                budget -= text.length
                val peds = if (Db.pediatric(h.book)) " — PEDIATRIC" else ""
                append("[${i + 1}] (${h.book}, ${Formats.unit(h.kind)} ${h.page}$peds) $text\n\n")
            }
        }

        fun prompt(q: String, hits: List<Hit>, prevQ: String?, prevA: String?, style: String, max: Int, figure: Int = -1, firstMax: Int = max,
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

        fun comparePrompt(q: String, hits: List<Hit>, max: Int) = buildString {
            append(RULES).append("\n")
            append("Each SOURCE comes from a different book. Under a ### heading per book, give 1 to 3 bullet points on what it says about the QUESTION. ")
            append("Then add ### Agreements and ### Differences. If a book does not address the question, say so.\n\n")
            append(sources(hits, max))
            append("QUESTION: $q")
        }

        fun checkPrompt(q: String, hits: List<Hit>, draft: String, max: Int, firstMax: Int = max, freedom: String = "strict") = buildString {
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
    }
}
