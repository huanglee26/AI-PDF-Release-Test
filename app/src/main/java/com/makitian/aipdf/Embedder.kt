package com.makitian.aipdf

import android.content.Context
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder

/** Small bundled sentence model that turns text into "meaning" vectors (fully offline). */
class Embedder(private val ctx: Context) {
    private val te: TextEmbedder? by lazy {
        runCatching {
            TextEmbedder.createFromOptions(ctx, TextEmbedder.TextEmbedderOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("embedder.tflite").build())
                .setL2Normalize(true).build())
        }.getOrNull()
    }

    @Synchronized
    fun embed(text: String): FloatArray? = runCatching {
        te?.embed(text.take(2000))?.embeddingResult()?.embeddings()?.get(0)?.floatEmbedding()
    }.getOrNull()
}
