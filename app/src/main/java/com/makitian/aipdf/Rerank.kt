package com.makitian.aipdf

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.LongBuffer
import java.text.Normalizer

/**
 * The second, sharper look at the best passages: a small model (ms-marco-MiniLM-L-6-v2, about 23 MB, downloaded once)
 * reads the question and each passage together and scores how well that passage answers it.
 * The same on the phone and the PC.
 */
class Reranker private constructor(model: File, vocab: File, threads: Int) : AutoCloseable {
    companion object {
        private const val BASE = "https://huggingface.co/Xenova/ms-marco-MiniLM-L-6-v2/resolve/main/"
        const val MODEL = "rerank-minilm-q.onnx"
        const val VOCAB = "rerank-vocab.txt"
        const val SIZE_MB = 23

        fun present(dir: File) = File(dir, MODEL).length() > 1_000_000 && File(dir, VOCAB).length() > 10_000

        /** Downloads the model once; [progress] gets a short status line. False if it couldn't. */
        fun download(dir: File, progress: (String) -> Unit, onError: (Throwable) -> Unit = {}): Boolean = runCatching {
            dir.mkdirs()
            for ((path, name) in listOf("vocab.txt" to VOCAB, "onnx/model_quantized.onnx" to MODEL)) {
                val out = File(dir, name)
                if (out.length() > 10_000) continue
                val part = File(dir, "$name.part")
                var url = URL(BASE + path); var con: HttpURLConnection
                var hops = 0
                while (true) {
                    con = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20_000; readTimeout = 60_000; instanceFollowRedirects = false
                        setRequestProperty("User-Agent", "AI-PDF")
                    }
                    val code = con.responseCode
                    if (code in 300..399 && hops++ < 6) { url = URL(url, con.getHeaderField("Location")); con.disconnect(); continue }
                    check(code == 200) { "HTTP $code" }
                    break
                }
                val total = con.contentLengthLong
                con.inputStream.use { inp ->
                    part.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16); var got = 0L; var n: Int; var shown = -1L
                        while (inp.read(buf).also { n = it } >= 0) {
                            o.write(buf, 0, n); got += n
                            if (total > 0 && name == MODEL && got * 100 / total != shown) { shown = got * 100 / total; progress("Downloading… $shown%") }
                        }
                    }
                }
                check(part.length() > 0 && (total <= 0 || part.length() == total)) { "download cut off" }
                out.delete(); check(part.renameTo(out)) { "couldn't save" }
            }
            present(dir)
        }.onFailure(onError).getOrDefault(false)

        @Volatile private var open: Pair<File, Reranker>? = null

        /** Lets go of the loaded model (to free memory); it loads again when next needed. */
        @Synchronized fun release() { open?.second?.close(); open = null }

        /** The model, loaded once; null if it isn't downloaded or can't run here. */
        @Synchronized fun get(dir: File, threads: Int = 2, onError: (Throwable) -> Unit = {}): Reranker? {
            open?.let { if (it.first == dir) return it.second }
            if (!present(dir)) return null
            return runCatching { Reranker(File(dir, MODEL), File(dir, VOCAB), threads) }.onFailure(onError).getOrNull()?.also { open = dir to it }
        }
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(model.path, OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads.coerceIn(1, 4)) })
    private val ids = HashMap<String, Int>().also { m -> vocab.readLines().forEachIndexed { i, w -> m[w] = i } }
    private val unk = ids["[UNK]"] ?: 100
    private val cls = ids["[CLS]"] ?: 101
    private val sep = ids["[SEP]"] ?: 102

    /** Word pieces of a text, lower case and without accents, as the model was trained with. */
    private fun pieces(text: String, max: Int): List<Int> {
        val t = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        val words = ArrayList<String>(); val cur = StringBuilder()
        fun flush() { if (cur.isNotEmpty()) { words += cur.toString(); cur.setLength(0) } }
        for (ch in t) when {
            ch.isWhitespace() || ch.isISOControl() -> flush()
            !ch.isLetterOrDigit() -> { flush(); words += ch.toString() }
            else -> cur.append(ch)
        }
        flush()
        val out = ArrayList<Int>()
        for (w in words) {
            if (out.size >= max) break
            if (w.length > 100) { out += unk; continue }
            var start = 0; val ps = ArrayList<Int>()
            while (start < w.length) {
                var end = w.length; var found: Int? = null
                while (start < end) { ids[(if (start > 0) "##" else "") + w.substring(start, end)]?.let { found = it }; if (found != null) break; end-- }
                if (found == null) { ps.clear(); ps += unk; break }
                ps += found!!; start = end
            }
            out += ps
        }
        return out.take(max)
    }

    /** How well each passage answers the question (higher is better; about -10 to 10). */
    @Synchronized fun score(question: String, passages: List<String>, maxTokens: Int = 256): FloatArray {
        if (passages.isEmpty()) return FloatArray(0)
        val q = pieces(question, 48)
        val rows = passages.map { p ->
            val room = maxTokens - q.size - 3
            val body = pieces(p, room.coerceAtLeast(16))
            Pair(listOf(cls) + q + sep, body + sep)
        }
        val len = rows.maxOf { it.first.size + it.second.size }
        val n = rows.size
        val idA = LongArray(n * len); val mask = LongArray(n * len); val types = LongArray(n * len)
        rows.forEachIndexed { i, (a, b) ->
            var j = 0
            for (v in a) { idA[i * len + j] = v.toLong(); mask[i * len + j] = 1; j++ }
            for (v in b) { idA[i * len + j] = v.toLong(); mask[i * len + j] = 1; types[i * len + j] = 1; j++ }
        }
        val shape = longArrayOf(n.toLong(), len.toLong())
        val inputs = HashMap<String, OnnxTensor>()
        try {
            inputs["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(idA), shape)
            inputs["attention_mask"] = OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape)
            inputs["token_type_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(types), shape)
            session.run(inputs.filterKeys { it in session.inputNames }).use { res ->
                @Suppress("UNCHECKED_CAST")
                val logits = res.get(0).value as Array<FloatArray>
                return FloatArray(n) { logits[it][0] }
            }
        } finally { inputs.values.forEach { it.close() } }
    }

    override fun close() { runCatching { session.close() } }
}
