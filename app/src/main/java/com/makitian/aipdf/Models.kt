package com.makitian.aipdf

import java.net.HttpURLConnection
import java.net.URL

data class ModelInfo(val name: String, val note: String, val repo: String, val file: String, val sizeMb: Int, val gated: Boolean)

object Models {
    val LIST = listOf(
        ModelInfo("Gemma 4 E4B", "Best answers", "litert-community/gemma-4-E4B-it-litert-lm", "gemma-4-E4B-it.litertlm", 3650, false),
        ModelInfo("Gemma 4 E2B", "Faster", "litert-community/gemma-4-E2B-it-litert-lm", "gemma-4-E2B-it.litertlm", 2580, false),
        // text only (can't read page pictures); thinking is off in this file
        ModelInfo("Qwen3.5 4B", "Try-out: slower than Gemma, needs a strong phone · can't read page pictures", "litert-community/Qwen3.5-4B", "Qwen3.5-4B_mixed_int4.litertlm", 2750, false),
    )
    const val TOKEN_PAGE = "https://huggingface.co/settings/tokens"
    fun page(m: ModelInfo) = "https://huggingface.co/${m.repo}"

    /** Finds the real download address. Returns the URL and whether it still needs the token. */
    fun resolve(m: ModelInfo, token: String): Pair<String, Boolean> {
        val url = "https://huggingface.co/${m.repo}/resolve/main/${m.file}?download=true"
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.requestMethod = "HEAD"
        if (token.isNotBlank()) c.setRequestProperty("Authorization", "Bearer $token")
        val code = c.responseCode
        val loc = c.getHeaderField("Location")
        c.disconnect()
        return when {
            code in 300..399 && loc != null -> URL(URL(url), loc).let { it.toString() to (it.host == "huggingface.co") }
            code == 200 -> url to true
            code == 401 || code == 403 -> throw Exception("No access. Open the model's License page, tap Agree, and check your token.")
            code == 404 -> throw Exception("Model file not found on Hugging Face.")
            else -> throw Exception("Hugging Face error $code")
        }
    }
}
