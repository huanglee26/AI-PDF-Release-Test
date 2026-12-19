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
    /**
     * Writes an answer, passing the text so far to [onText]. Stops near [maxChars] (at a sentence end) and when
     * the text starts repeating itself; returns true in that last case (the caller may try again).
     */
    suspend fun generate(content: String, image: String? = null, temp: Double? = null, maxChars: Int = 6000, onText: (String) -> Unit): Boolean
    fun close()
}

/** Small Gemma 4 models (E2B/E4B .litertlm) on Google's LiteRT-LM, GPU first. Can read pictures. */
/** [maxTokens]: the most text (question + answer) the engine keeps room for; smaller uses less memory (null: the model's own limit). */
class LiteAi(path: String, gpu: Boolean, cacheDir: File, maxTokens: Int? = null) : Ai {
    private var engine: Engine
    override var label = ""; private set
    override var vision = false; private set

    init {
        cacheDir.mkdirs()
        fun make(g: Boolean, v: Boolean): Engine {
            val b = if (g) Backend.GPU() else Backend.CPU()
            val cfg = if (v) EngineConfig(modelPath = path, backend = b, visionBackend = if (g) Backend.GPU() else Backend.CPU(), maxNumTokens = maxTokens, cacheDir = cacheDir.path)
                      else EngineConfig(modelPath = path, backend = b, maxNumTokens = maxTokens, cacheDir = cacheDir.path)
            return Engine(cfg).also { it.initialize() }
        }
        var e: Engine? = null
        val why = ArrayList<String>()
        val marker = File(APP_DIR, "gpu-trying")
        if (gpu) runCatching { marker.writeText(path) }
        // a text-only model (Qwen) isn't asked for picture reading at all
        val canSee = !File(path).name.contains("qwen", true)
        for ((g, v) in listOf(true to true, true to false, false to true, false to false)) {
            if (g && !gpu) continue
            if (v && !canSee) continue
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

    override suspend fun generate(content: String, image: String?, temp: Double?, maxChars: Int, onText: (String) -> Unit): Boolean {
        val sb = StringBuilder()
        var looped = false
        // a short list of next-word choices: far fewer slipped digits; the repeat check handles loops
        engine.createConversation(ConversationConfig(samplerConfig = SamplerConfig(topK = if ((temp ?: 0.25) <= 0.15) 1 else 5, topP = 0.8, temperature = temp ?: 0.25))).use { conv ->
            // (emoji and other rare characters crash the engine: left out)
            val text = AnswerKit.forEngine(content)
            val flow = if (image != null && vision) conv.sendMessageAsync(Contents.of(Content.ImageFile(image), Content.Text(text)))
                       else conv.sendMessageAsync(text)
            try {
                flow.collect { m ->
                    val s = m.toString()
                    if (sb.isNotEmpty() && s.length >= sb.length && s.startsWith(sb)) { sb.setLength(0); sb.append(s) } else sb.append(s)
                    if (AnswerKit.looping(sb)) { looped = true; onText(AnswerKit.unloop(sb.toString())); throw Stuck }
                    if (sb.length > maxChars && (sb.endsWith(".") || sb.endsWith("\n"))) { onText(sb.toString()); throw Stuck }
                    onText(sb.toString())
                }
            } catch (e: Stuck) { /* stopped on purpose */ }
        }
        return looped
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

    override suspend fun generate(content: String, image: String?, temp: Double?, maxChars: Int, onText: (String) -> Unit): Boolean {
        val body = JSONObject().put("stream", true).put("temperature", temp ?: 0.25).put("top_p", 0.8).put("top_k", if ((temp ?: 0.25) <= 0.15) 1 else 5).put("max_tokens", 2500)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content))).toString()
        val req = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/v1/chat/completions"))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val sb = StringBuilder()
        val res = http.send(req, HttpResponse.BodyHandlers.ofLines())
        if (res.statusCode() != 200) throw IllegalStateException("Model error ${res.statusCode()}")
        val lines = res.body()
        try {
            val it = lines.iterator()
            while (it.hasNext()) {
                kotlinx.coroutines.currentCoroutineContext().let { ctx -> if (ctx[kotlinx.coroutines.Job]?.isActive == false) return false }
                val line = it.next()
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val piece = runCatching { JSONObject(data).getJSONArray("choices").getJSONObject(0).getJSONObject("delta").optString("content", "") }.getOrDefault("")
                if (piece.isEmpty()) continue
                sb.append(piece)
                if (AnswerKit.looping(sb)) { onText(AnswerKit.unloop(sb.toString())); return true }
                onText(sb.toString())
                if (sb.length > maxChars && (sb.endsWith(".") || sb.endsWith("\n"))) break
            }
        } finally { runCatching { lines.close() } }
        return false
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

/** Search results as sources for the shared prompts (AnswerKit). */
/** Passages for the AI (the shared answer code keeps each Hit to hand back). */
fun srcs(hits: List<Hit>) = hits.map { Src(it.book, Formats.unit(it.kind), it.page, it.text, AnswerKit.pediatric(it.book), it) }

/** PDF pages' tables written row by row (PdfTables), each book opened once; a page stays as it is if that fails. */
fun withTables(hs: List<Hit>): List<Hit> {
    if (hs.none { it.kind == "pdf" }) return hs
    val done = HashMap<Pair<Long, Int>, String?>()
    hs.filter { it.kind == "pdf" }.groupBy { it.fileId }.forEach { (_, l) ->
        runCatching {
            Formats.openPdf(File(l[0].path)).use { doc -> l.forEach { h -> done[h.fileId to h.page] = runCatching { PdfTables.rebuild(h.text, Formats.glyphs(doc, h.page)) }.getOrNull() } }
        }
    }
    return hs.map { h -> done[h.fileId to h.page]?.let { h.copy(text = it) } ?: h }
}

/** Thrown to stop an answer on purpose (long enough, or repeating). */
private object Stuck : Exception() { private fun readResolve(): Any = Stuck }

/** minRamGb: the least total memory (RAM) the PC needs; okRamGb: comfortable; vramGb: graphics memory for full speed (big models). */
data class ModelInfo(val name: String, val note: String, val repo: String, val pattern: String, val sizeMb: Int, val big: Boolean,
                     val minRamGb: Int = 8, val okRamGb: Int = 8, val vramGb: Int = 0)

/** How well a model suits this PC, in plain words. */
enum class Fit(val label: String) { GOOD("Fits this PC"), SLOW("Runs, but slowly on this PC"), NO("Not enough memory on this PC") }

object Models {
    val LIST = listOf(
        ModelInfo("Gemma 4 E4B", "Good answers, runs on most PCs", "litert-community/gemma-4-E4B-it-litert-lm", "gemma-4-E4B-it.litertlm", 3650, false, 12, 16),
        ModelInfo("Gemma 4 E2B", "Fastest, for older and office PCs", "litert-community/gemma-4-E2B-it-litert-lm", "gemma-4-E2B-it.litertlm", 2580, false, 8, 8),
        // text only (can't read page pictures); thinking is off in this file
        ModelInfo("Qwen3.5 4B", "Try-out: much slower than Gemma without a graphics card · can't read page pictures", "litert-community/Qwen3.5-4B", "Qwen3.5-4B_mixed_int4.litertlm", 2750, false, 8, 16),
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
