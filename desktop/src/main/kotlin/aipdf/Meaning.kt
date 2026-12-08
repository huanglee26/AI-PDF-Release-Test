package aipdf

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.LongBuffer
import java.text.Normalizer

/**
 * Search by meaning on the PC: a small sentence model (all-MiniLM-L6-v2, about 23 MB, downloaded once) turns each passage
 * and each question into a list of numbers, so "heart attack" finds a page about "myocardial infarction".
 */
object Meaning {
    val dir get() = File(APP_DIR, "meaning")
    val model get() = File(dir, "minilm-l6-q.onnx")
    val vocab get() = File(dir, "vocab.txt")
    private const val BASE = "https://huggingface.co/Xenova/all-MiniLM-L6-v2/resolve/main/"

    fun present() = model.length() > 1_000_000 && vocab.length() > 10_000

    /** Downloads the model (once). [progress] gets a short status line. */
    fun download(progress: (String) -> Unit): Boolean = runCatching {
        dir.mkdirs()
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build()
        for ((url, out) in listOf(BASE + "vocab.txt" to vocab, BASE + "onnx/model_quantized.onnx" to model)) {
            if (out.exists() && out.length() > 10_000) continue
            val part = File(out.path + ".part")
            val res = http.send(HttpRequest.newBuilder(URI(url)).header("User-Agent", "AI-PDF").build(), HttpResponse.BodyHandlers.ofInputStream())
            check(res.statusCode() == 200) { "HTTP ${res.statusCode()}" }
            val total = res.headers().firstValueAsLong("content-length").orElse(-1)
            res.body().use { inp ->
                part.outputStream().use { o ->
                    val buf = ByteArray(1 shl 16); var got = 0L; var n: Int
                    while (inp.read(buf).also { n = it } >= 0) {
                        o.write(buf, 0, n); got += n
                        if (total > 0 && out == model) progress("Downloading search by meaning… ${got * 100 / total}%")
                    }
                }
            }
            check(part.length() > 0) { "empty download" }
            out.delete(); part.renameTo(out)
        }
        present()
    }.onFailure { ErrorLog.add("meaning download", it) }.getOrDefault(false)

    @Volatile private var enc: Encoder? = null
    @Synchronized fun encoder(): Encoder? = enc ?: if (present()) runCatching { Encoder(model, vocab) }
        .onFailure { ErrorLog.add("meaning model", it) }.getOrNull()?.also { enc = it } else null
}

/** The BERT word-piece tokenizer (lower case, accents removed), as the model was trained with. */
class WordPiece(vocabLines: List<String>) {
    private val ids = HashMap<String, Int>(vocabLines.size * 2).also { m -> vocabLines.forEachIndexed { i, w -> m[w] = i } }
    private val unk = ids["[UNK]"] ?: 100
    val cls = ids["[CLS]"] ?: 101
    val sep = ids["[SEP]"] ?: 102

    private fun words(text: String): List<String> {
        val t = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        val out = ArrayList<String>(); val cur = StringBuilder()
        fun flush() { if (cur.isNotEmpty()) { out += cur.toString(); cur.setLength(0) } }
        for (ch in t) {
            when {
                ch.isWhitespace() || ch.isISOControl() -> flush()
                !ch.isLetterOrDigit() -> { flush(); out += ch.toString() }
                else -> cur.append(ch)
            }
        }
        flush()
        return out
    }

    fun encode(text: String, max: Int): IntArray {
        val out = ArrayList<Int>(max); out += cls
        loop@ for (w in words(text)) {
            if (w.length > 100) { out += unk; if (out.size >= max - 1) break; continue }
            var start = 0; val pieces = ArrayList<Int>()
            while (start < w.length) {
                var end = w.length; var found: Int? = null
                while (start < end) {
                    val sub = (if (start > 0) "##" else "") + w.substring(start, end)
                    ids[sub]?.let { found = it }
                    if (found != null) break
                    end--
                }
                if (found == null) { pieces.clear(); pieces += unk; break }
                pieces += found!!; start = end
            }
            for (p in pieces) { if (out.size >= max - 1) break@loop; out += p }
        }
        out += sep
        return out.toIntArray()
    }
}

class Encoder(model: File, vocab: File) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(model.path, OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(maxOf(1, minOf(4, Runtime.getRuntime().availableProcessors() / 2)))
    })
    private val tok = WordPiece(vocab.readLines())

    /** Meaning vectors (384 numbers, length 1) for each text. */
    @Synchronized fun embed(texts: List<String>, maxTokens: Int = 256): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        val enc = texts.map { tok.encode(it.take(3000), maxTokens) }
        val len = enc.maxOf { it.size }
        val n = enc.size
        val ids = LongArray(n * len); val mask = LongArray(n * len); val types = LongArray(n * len)
        enc.forEachIndexed { i, e -> e.forEachIndexed { j, v -> ids[i * len + j] = v.toLong(); mask[i * len + j] = 1 } }
        val shape = longArrayOf(n.toLong(), len.toLong())
        val inputs = HashMap<String, OnnxTensor>()
        try {
            inputs["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape)
            inputs["attention_mask"] = OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape)
            if ("token_type_ids" in session.inputNames) inputs["token_type_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(types), shape)
            session.run(inputs.filterKeys { it in session.inputNames }).use { res ->
                @Suppress("UNCHECKED_CAST")
                val hidden = res.get(0).value as Array<Array<FloatArray>>   // [n][len][384]
                return List(n) { i ->
                    val dim = hidden[i][0].size
                    val v = FloatArray(dim); var count = 0
                    for (j in 0 until len) if (mask[i * len + j] == 1L) { count++; val h = hidden[i][j]; for (d in 0 until dim) v[d] += h[d] }
                    var norm = 0.0
                    for (d in 0 until dim) { v[d] /= maxOf(1, count); norm += v[d] * v[d] }
                    val s = Math.sqrt(norm).toFloat().takeIf { it > 0f } ?: 1f
                    for (d in 0 until dim) v[d] /= s
                    v
                }
            }
        } finally { inputs.values.forEach { it.close() } }
    }

    override fun close() { runCatching { session.close() } }
}
