package com.makitian.aipdf

import java.io.File

/**
 * The page pictures the app makes (a figure or table page the AI reads, a page shown in an answer or in search results):
 * kept as JPEG in a cache folder that stays under a size limit (oldest pictures go first), plus the ones you chose to keep,
 * in a folder that clearing the cache doesn't touch. Shared by the phone and PC apps.
 */
object PicStore {
    class Pic(val file: File, val fileId: Long, val page: Int, val kept: Boolean) {
        val time get() = file.lastModified()
        val bytes get() = file.length()
    }

    private val NAME = Regex("^(\\d+)_(\\d+)\\.(jpg|png)$")
    fun name(fileId: Long, page: Int) = "${fileId}_$page.jpg"

    /** The picture of a page if there is one (a kept one first); marked as just used, so it is the last to go. */
    fun find(cache: File, kept: File, fileId: Long, page: Int): File? {
        val f = listOf(File(kept, name(fileId, page)), File(cache, name(fileId, page)), File(cache, "${fileId}_$page.png")).firstOrNull { it.isFile && it.length() > 0 }
        if (f != null && f.parentFile == cache) f.setLastModified(System.currentTimeMillis())
        return f
    }

    /** Where a new picture of this page goes. */
    fun target(cache: File, fileId: Long, page: Int) = File(cache.apply { mkdirs() }, name(fileId, page))

    /** Every picture, newest first; a kept one hides the cached copy of the same page. */
    fun list(cache: File, kept: File): List<Pic> {
        fun read(dir: File, k: Boolean) = dir.listFiles().orEmpty().mapNotNull { f ->
            NAME.find(f.name)?.let { m -> Pic(f, m.groupValues[1].toLong(), m.groupValues[2].toInt(), k) }
        }
        val keptPics = read(kept, true)
        val keys = keptPics.map { it.fileId to it.page }.toSet()
        return (keptPics + read(cache, false).filter { (it.fileId to it.page) !in keys }).sortedByDescending { it.time }
    }

    /** Keep a picture: it moves out of the cache, so clearing or the size limit won't remove it. */
    fun keep(cache: File, kept: File, p: Pic): Pic {
        if (p.kept) return p
        kept.mkdirs()
        val to = File(kept, name(p.fileId, p.page))
        p.file.copyTo(to, overwrite = true); p.file.delete()
        return Pic(to, p.fileId, p.page, true)
    }

    /** No longer kept: back into the cache (it may be removed when the cache is full). */
    fun unkeep(cache: File, p: Pic): Pic {
        if (!p.kept) return p
        cache.mkdirs()
        val to = File(cache, name(p.fileId, p.page))
        p.file.copyTo(to, overwrite = true); p.file.delete()
        return Pic(to, p.fileId, p.page, false)
    }

    fun size(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Removes the oldest pictures until the folder is under [maxBytes] (0: no limit). Returns how many went. */
    fun trim(cache: File, maxBytes: Long): Int {
        if (maxBytes <= 0) return 0
        val files = cache.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        var n = 0
        for (f in files) { if (total <= maxBytes) break; total -= f.length(); if (f.delete()) n++ }
        return n
    }

    fun clear(dir: File) = dir.listFiles().orEmpty().forEach { it.deleteRecursively() }

    /** The size limits offered in Settings, in MB (0: no limit). */
    val LIMITS = listOf(100, 300, 1000, 0)
    fun limitLabel(mb: Int) = when (mb) { 0 -> "No limit"; 1000 -> "1 GB"; else -> "$mb MB" }

    /** A question that is about a picture: a figure, diagram, chart, algorithm, flowchart, table, image, X-ray, ECG… */
    val VISUAL = Regex("(?i)\\b(figure|fig\\.|diagram|chart|graph|algorithm|flow ?chart|table|image|picture|photo|illustration|x-?ray|radiograph|ct scan|mri|ecg|ekg|histolog\\w*|smear|map|anatomy|drawing)s?\\b")
}
