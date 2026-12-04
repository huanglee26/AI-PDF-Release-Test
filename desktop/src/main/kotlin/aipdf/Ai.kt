package aipdf

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit

/** One AI model, whichever engine runs it. */
interface Ai {
    val label: String
    val vision: Boolean
    suspend fun generate(content: String, image: String? = null, onText: (String) -> Unit)
    fun close()
}

/** Small Gemma 4 models (E2B/E4B .litertlm) on Google's LiteRT-LM, GPU first. Can read pictures. */
class LiteAi(path: String, gpu: Boolean, cacheDir: File) : Ai {
    private var engine: Engine
    override var label = ""; private set
    override var vision = false; private set

    init {
        cacheDir.mkdirs()
        fun make(g: Boolean, v: Boolean): Engine {
            val b = if (g) Backend.GPU() else Backend.CPU()
            val cfg = if (v) EngineConfig(modelPath = path, backend = b, visionBackend = if (g) Backend.GPU() else Backend.CPU(), cacheDir = cacheDir.path)
                      else EngineConfig(modelPath = path, backend = b, cacheDir = cacheDir.path)
            return Engine(cfg).also { it.initialize() }
        }
        var e: Engine? = null
        val why = ArrayList<String>()
        val marker = File(APP_DIR, "gpu-trying")
        if (gpu) runCatching { marker.writeText(path) }
        for ((g, v) in listOf(true to true, true to false, false to true, false to false)) {
            if (g && !gpu) continue
            e = runCatching { make(g, v) }.onFailure { why += "${if (g) "GPU" else "CPU"}${if (v) "+vision" else ""}: ${it.message ?: it.javaClass.simpleName}" }.getOrNull()
            if (!g) marker.delete()
            if (e != null) { label = "${File(path).name} (${if (g) "GPU" else "CPU"})"; vision = v; break }
        }
        if (e == null) runCatching { File(APP_DIR, "model.log").appendText("${java.time.LocalDateTime.now()} $path\n" + why.joinToString("\n") + "\n") }
        marker.delete()
        engine = e ?: throw IllegalStateException(
            if (!File(path).exists()) "The model file is missing"
            else "This PC couldn't run this model. It may be short on memory (it has ${Models.ramGb} GB) or too old for it. " +
                "Try Gemma 4 E2B, or keep using search without AI. (" + (why.lastOrNull() ?: "unknown") + "; details in model.log)")
    }

    override suspend fun generate(content: String, image: String?, onText: (String) -> Unit) {
        val sb = StringBuilder()
        engine.createConversation(ConversationConfig(samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.2))).use { conv ->
            val flow = if (image != null && vision) conv.sendMessageAsync(Contents.of(Content.ImageFile(image), Content.Text(content)))
                       else conv.sendMessageAsync(content)
            flow.collect { m ->
                val s = m.toString()
                if (sb.isNotEmpty() && s.length >= sb.length && s.startsWith(sb)) { sb.setLength(0); sb.append(s) } else sb.append(s)
                onText(sb.toString())
            }
        }
    }

    override fun close() { runCatching { engine.close() } }
}

/**
 * Big models (.gguf) on llama.cpp's server, bundled with the app, using the graphics card through Vulkan
 * (works with NVIDIA, AMD and Intel). If the model doesn't fit in graphics memory, part of it runs on the processor.
 */
class LlamaAi(model: File, gpu: Boolean, progress: (String) -> Unit) : Ai {
    private val port = ServerSocket(0).use { it.localPort }
    private var proc: Process
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    override var label = ""; private set
    override val vision = false

    init {
        val exe = server() ?: throw IllegalStateException("The big-model engine is missing from this install")
        var started: Process? = null
        // all layers on the GPU first; if that runs out of graphics memory, put fewer there
        for (layers in if (gpu) listOf(999, 32, 20, 10, 0) else listOf(0)) {
            progress(if (layers == 0) "Loading on the processor…" else "Loading on the graphics card…")
            val p = ProcessBuilder(exe.path, "-m", model.path, "--host", "127.0.0.1", "--port", "$port",
                "-ngl", "$layers", "-c", "8192", "--jinja")
                .directory(exe.parentFile).redirectErrorStream(true).redirectOutput(File(APP_DIR, "llama.log")).start()
            if (waitReady(p)) { started = p; label = "${model.name} (" + (if (layers == 999) "GPU" else if (layers == 0) "CPU" else "GPU + CPU") + ")"; break }
            p.destroy(); p.waitFor(5, TimeUnit.SECONDS)
        }
        proc = started ?: throw IllegalStateException("The model could not be loaded. See llama.log in the app data folder.")
    }

    private fun waitReady(p: Process): Boolean {
        repeat(600) {
            if (!p.isAlive) return false
            val ok = runCatching {
                http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port/health")).timeout(Duration.ofSeconds(2)).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 200
            }.getOrDefault(false)
            if (ok) return true
            Thread.sleep(500)
        }
        return false
    }

    override suspend fun generate(content: String, image: String?, onText: (String) -> Unit) {
        val body = JSONObject().put("stream", true).put("temperature", 0.2).put("top_p", 0.9).put("max_tokens", 2000)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content))).toString()
        val req = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/v1/chat/completions"))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val sb = StringBuilder()
        val res = http.send(req, HttpResponse.BodyHandlers.ofLines())
        if (res.statusCode() != 200) throw IllegalStateException("Model error ${res.statusCode()}")
        val it = res.body().iterator()
        while (it.hasNext()) {
            kotlinx.coroutines.currentCoroutineContext().let { ctx -> if (ctx[kotlinx.coroutines.Job]?.isActive == false) return }
            val line = it.next()
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data == "[DONE]") break
            val piece = runCatching { JSONObject(data).getJSONArray("choices").getJSONObject(0).getJSONObject("delta").optString("content", "") }.getOrDefault("")
            if (piece.isNotEmpty()) { sb.append(piece); onText(sb.toString()) }
        }
    }

    override fun close() { runCatching { proc.destroy(); if (!proc.waitFor(5, TimeUnit.SECONDS)) proc.destroyForcibly() } }

    companion object {
        /** The bundled llama-server.exe (inside the app's resources folder). */
        fun server(): File? {
            val dirs = listOfNotNull(System.getProperty("compose.application.resources.dir"), "resources/windows", "../resources/windows")
            return dirs.map { File(it, "llama/llama-server.exe") }.firstOrNull { it.exists() }
        }

        /** Graphics cards and their memory, as llama.cpp sees them. */
        fun gpus(): List<Pair<String, Long>> = runCatching {
            val exe = server() ?: return emptyList()
            val p = ProcessBuilder(exe.path, "--list-devices").directory(exe.parentFile).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); p.waitFor(20, TimeUnit.SECONDS)
            Regex("""(?m)^\s*\w+\d+:\s*(.+?)\s*\((\d+)\s*MiB""").findAll(out).map { it.groupValues[1] to it.groupValues[2].toLong() }.toList()
        }.getOrDefault(emptyList())
    }
}

/** What the AI is told: grounded in the sources, cited, no guessing. */
object Prompts {
    private const val RULES = """You are a careful study assistant. Answer using ONLY the numbered SOURCES.
Rules:
- Every fact must come from the sources. Put the source number in square brackets after each point or sentence, like [2]. Cite once per point, not after every phrase.
- Never add facts, numbers, doses, names or examples that are not in the sources. Do not guess. If something is not in the sources, say so plainly.
- Copy numbers, doses, units, formulas and names exactly as written. Write everything else in your own clear words, in complete sentences with correct grammar.
- Books often name things differently from the question. If the sources describe the steps of a process, a flowchart, boxes (Box A, Box B...) or a recommended approach, that IS the algorithm or procedure asked for: present it as numbered steps, with "If yes →" / "If no →" branches where the source has them.
- If the sources only partly answer the question, answer that part and say what is missing. If none of the sources is relevant, reply only: Not found in your library.
- Format with Markdown: **bold** only for key terms, "- " for bullet points, "1. " for steps, "### " for short headings.
- Write symbols as plain characters (→ ≥ ≤ × ± °), never LaTeX."""

    fun styleRule(style: String) = when (style) {
        "quick" -> "STYLE: Answer in 2 to 4 sentences. No headings."
        "notes" -> "STYLE: Study notes. Start with a one-line summary, then ### headings with bullet points; bold the key terms; end with ### Key takeaways (2 to 3 bullets)."
        "simple" -> "STYLE: Explain simply, as to a first-year student. Main idea first, short sentences, and explain any technical term in plain words."
        else -> "STYLE: Start with a one-sentence direct answer. Then explain the key points as a list, each point a full sentence. End with one short line on anything the sources do not cover."
    }

    fun plans(style: String) = style == "detailed" || style == "notes"

    private fun sources(hits: List<Hit>, max: Int, firstMax: Int = max) = buildString {
        append("SOURCES:\n")
        hits.forEachIndexed { i, h -> append("[${i + 1}] (${h.book}, ${Formats.unit(h.kind)} ${h.page}) ${h.text.take(if (i == 0) firstMax else max)}\n\n") }
    }

    fun answer(q: String, hits: List<Hit>, prevQ: String?, prevA: String?, style: String, max: Int, figure: Int, firstMax: Int = max) = buildString {
        append(RULES).append("\n").append(styleRule(style)).append("\n\n")
        if (figure >= 0) append("The attached image is the page of source [${figure + 1}]. Use it to follow flowcharts, boxes, arrows, tables and figures. Numbers must still match the sources.\n\n")
        if (plans(style)) append("First write NOTES: and, in a few short lines, list which source answers which part of the question. Then write ANSWER: followed by the answer for the reader.\n\n")
        if (prevQ != null && prevA != null) append("EARLIER IN THIS CHAT (only to understand the question, not a source):\nQ: $prevQ\nA: ${prevA.take(500)}\n\n")
        append(sources(hits, max, firstMax)).append("QUESTION: $q")
    }

    fun check(q: String, hits: List<Hit>, draft: String, max: Int, firstMax: Int = max) = buildString {
        append("You are checking a DRAFT answer against its SOURCES.\nRewrite the draft so that every statement is supported by the sources: remove or correct anything that is not, ")
        append("keep the [n] citations pointing to the right source, keep all numbers exactly as in the sources, fix grammar, and keep the same Markdown format and length. Output only the corrected answer.\n\n")
        append(sources(hits, max, firstMax)).append("QUESTION: $q\n\nDRAFT:\n$draft")
    }

    fun keywords(q: String) = "List up to 8 search keywords, including synonyms and technical terms a textbook would use, " +
        "for finding the answer to this question. Reply with the keywords only, separated by commas.\nQuestion: $q"

    fun followUps(q: String, a: String) = "A student asked: \"$q\"\nThe answer was:\n${a.take(1200)}\n\n" +
        "Suggest 3 short follow-up questions the student might ask next about the same topic. Each under 12 words, one per line, no numbering, no other text."

    /** Removes citations to sources that don't exist and flags numbers that appear in none of the sources. */
    fun guard(answer: String, hits: List<Hit>): String {
        val src = hits.joinToString(" ") { it.text }.replace(",", "")
        var flagged = false
        val fixed = answer.replace(Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]")) { m ->
            val ok = m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..hits.size }
            if (ok.isEmpty()) "" else "[" + ok.joinToString(", ") + "]"
        }.lines().joinToString("\n") { line ->
            val nums = Regex("(?<![\\[\\d.])\\d+(?:[.,]\\d+)?(?![\\d\\]])").findAll(line.replace(Regex("\\[[\\d,\\s]+\\]"), ""))
                .map { it.value.replace(",", "") }.filter { it.length > 1 || line.contains("%") }.toList()
            if (nums.any { n -> !Regex("(?<![\\d.])${Regex.escape(n)}(?![\\d])").containsMatchIn(src) }) { flagged = true; "$line ⚠️" } else line
        }
        return if (flagged) "$fixed\n\n_⚠️ marks a number that isn't in the sources. Check the original page._" else fixed
    }
}

/** minRamGb: the least total memory (RAM) the PC needs; okRamGb: comfortable; vramGb: graphics memory for full speed (big models). */
data class ModelInfo(val name: String, val note: String, val repo: String, val pattern: String, val sizeMb: Int, val big: Boolean,
                     val minRamGb: Int = 8, val okRamGb: Int = 8, val vramGb: Int = 0)

/** How well a model suits this PC, in plain words. */
enum class Fit(val label: String) { GOOD("Fits this PC"), SLOW("Runs, but slowly on this PC"), NO("Not enough memory on this PC") }

object Models {
    val LIST = listOf(
        ModelInfo("Gemma 4 E4B", "Good answers, runs on most PCs", "litert-community/gemma-4-E4B-it-litert-lm", "gemma-4-E4B-it.litertlm", 3650, false, 12, 16),
        ModelInfo("Gemma 4 E2B", "Fastest, for older and office PCs", "litert-community/gemma-4-E2B-it-litert-lm", "gemma-4-E2B-it.litertlm", 2580, false, 8, 8),
        ModelInfo("Gemma 4 12B", "Better answers · best with ~10 GB graphics memory", "bartowski/gemma-4-12B-it-GGUF", "Q4_K_M.gguf", 7660, true, 16, 16, 10),
        ModelInfo("Gemma 4 26B A4B", "Much better · best with 16–24 GB graphics memory", "unsloth/gemma-4-26B-A4B-it-GGUF", "UD-Q4_K_M.gguf", 17000, true, 32, 32, 20),
        ModelInfo("Gemma 4 31B", "Best answers · needs a 24 GB graphics card", "ggml-org/gemma-4-31B-it-GGUF", "Q4_K_M.gguf", 19000, true, 32, 48, 24),
    )

    /** This PC's total memory in GB (0 if unknown). */
    val ramGb: Int by lazy {
        runCatching {
            (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean)
                .totalMemorySize.let { ((it + (512L shl 20)) shr 30).toInt() }
        }.getOrDefault(0)
    }

    fun fit(m: ModelInfo, vramMb: Long): Fit {
        val ram = ramGb
        if (ram in 1 until m.minRamGb) return Fit.NO
        if (m.big) return if (vramMb >= m.vramGb * 1024L * 0.9) Fit.GOOD else Fit.SLOW
        return if (ram == 0 || ram >= m.okRamGb) Fit.GOOD else Fit.SLOW
    }

    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build()

    /** Exact file name in the repo (looked up, so renamed files still work). */
    fun fileName(m: ModelInfo): String {
        if (!m.pattern.endsWith(".gguf")) return m.pattern
        val res = client.send(HttpRequest.newBuilder(URI("https://huggingface.co/api/models/${m.repo}")).GET().build(), HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) throw Exception("Model not found on Hugging Face (error ${res.statusCode()})")
        val files = JSONObject(res.body()).getJSONArray("siblings").let { a -> List(a.length()) { a.getJSONObject(it).getString("rfilename") } }
        return files.filter { it.endsWith(m.pattern) && !it.contains("/") && !it.startsWith("mmproj") }.minByOrNull { it.length }
            ?: throw Exception("No ${m.pattern} file in ${m.repo}")
    }

    fun local(m: ModelInfo, dir: File): File? = dir.listFiles()?.firstOrNull { it.name.endsWith(m.pattern) && it.name.contains(m.name.split(' ').last(), true) }

    /** Downloads with resume support; progress gets (bytes so far, total). */
    fun download(m: ModelInfo, dir: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean): File {
        dir.mkdirs()
        val name = fileName(m)
        val out = File(dir, name); val part = File(dir, "$name.part")
        val have = if (part.exists()) part.length() else 0L
        val req = HttpRequest.newBuilder(URI("https://huggingface.co/${m.repo}/resolve/main/$name?download=true"))
            .apply { if (have > 0) header("Range", "bytes=$have-") }.GET().build()
        val res = client.send(req, HttpResponse.BodyHandlers.ofInputStream())
        if (res.statusCode() !in listOf(200, 206)) throw Exception("Download failed (error ${res.statusCode()})")
        val append = res.statusCode() == 206
        val total = res.headers().firstValueAsLong("content-length").orElse(-1).let { if (it > 0) it + (if (append) have else 0) else -1 }
        var got = if (append) have else 0L
        res.body().use { inp ->
            java.io.FileOutputStream(part, append).use { o ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    if (cancelled()) throw InterruptedException("Cancelled")
                    val r = inp.read(buf); if (r < 0) break
                    o.write(buf, 0, r); got += r; progress(got, total)
                }
            }
        }
        out.delete(); part.renameTo(out)
        return out
    }
}
