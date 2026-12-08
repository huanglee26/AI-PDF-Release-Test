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
        generate(AnswerKit.keywordsPrompt(q), temp = 0.2) { out = it }
        return out.take(300)
    }

    fun close() {
        vision = false
        runCatching { lm?.close() }; lm = null
    }

    private object Stuck : Exception() { private fun readResolve(): Any = Stuck }

    companion object {
        // the prompts and checks are shared with the PC app (Answers.kt)
        fun looping(sb: CharSequence) = AnswerKit.looping(sb)
        fun unloop(s: String) = AnswerKit.unloop(s)
        fun freedomRule(freedom: String) = AnswerKit.freedomRule(freedom)
        fun styleRule(style: String) = AnswerKit.styleRule(style)
        fun budget(style: String) = AnswerKit.budget(style)
        fun plans(style: String) = AnswerKit.plans(style)
        fun src(hits: List<Hit>) = hits.map { Src(it.book, Formats.unit(it.kind), it.page, it.text, Db.pediatric(it.book)) }
        fun prompt(q: String, hits: List<Hit>, prevQ: String?, prevA: String?, style: String, max: Int, figure: Int = -1, firstMax: Int = max,
                   freedom: String = "strict", cap: Int? = null, calc: String = "") = AnswerKit.prompt(q, src(hits), prevQ, prevA, style, max, figure, firstMax, freedom, cap, calc)
        fun comparePrompt(q: String, hits: List<Hit>, max: Int) = AnswerKit.comparePrompt(q, src(hits), max)
        fun checkPrompt(q: String, hits: List<Hit>, draft: String, max: Int, firstMax: Int = max, freedom: String = "strict") =
            AnswerKit.checkPrompt(q, src(hits), draft, max, firstMax, freedom)
        fun followUpPrompt(q: String, answer: String) = AnswerKit.followUpPrompt(q, answer)
    }
}
