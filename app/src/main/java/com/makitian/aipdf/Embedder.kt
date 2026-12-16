package com.makitian.aipdf

import android.content.Context
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder

/** Small bundled sentence model that turns text into "meaning" vectors (fully offline). */
class Embedder(private val ctx: Context) {
    private fun open(): TextEmbedder? = runCatching {
        TextEmbedder.createFromOptions(ctx, TextEmbedder.TextEmbedderOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("embedder.tflite").build())
            .setL2Normalize(true).build())
    }.getOrNull()
    private val te: TextEmbedder? by lazy { open() }
    private fun vector(t: TextEmbedder, text: String): FloatArray? = runCatching {
        t.embed(text.take(2000)).embeddingResult().embeddings()[0].floatEmbedding()
    }.getOrNull()

    @Synchronized
    fun embed(text: String): FloatArray? = te?.let { vector(it, text) }

    // ---- many passages, while reading books: a few copies of the model side by side ----
    private val copies = ArrayList<TextEmbedder>()
    /** How many passages are worked on at once: some of the phone's cores stay free for what you're doing. */
    private val hands: Int by lazy {
        val low = ctx.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true
        if (low) 1 else (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)
    }

    /** The vectors of [texts], in order: the same as [embed] gives one by one. */
    fun embedAll(texts: List<String>): List<FloatArray?> = synchronized(copies) {
        // (a handful is done sooner than the copies would be ready)
        while (texts.size >= 64 && copies.size < hands - 1) copies += open() ?: break
        val out = arrayOfNulls<FloatArray>(texts.size)
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        fun work(one: (String) -> FloatArray?) { while (true) { val i = next.getAndIncrement(); if (i >= texts.size) return; out[i] = one(texts[i]) } }
        val others = copies.map { t ->
            Thread({ runCatching { android.os.Process.setThreadPriority(Lib.READING) }; work { vector(t, it) } }, "meaning").apply { isDaemon = true; start() }
        }
        work(::embed)
        others.forEach { it.join() }
        out.toList()
    }

    /** Gives back the memory of the extra copies when the reading is over. */
    fun rest() = synchronized(copies) { copies.forEach { runCatching { it.close() } }; copies.clear() }
}
