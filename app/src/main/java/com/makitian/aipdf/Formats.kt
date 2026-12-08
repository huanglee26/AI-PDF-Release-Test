package com.makitian.aipdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import java.util.zip.ZipInputStream

/** Reading EPUB and TXT books (PDF is handled by PDFBox / PdfRenderer). */
object Formats {
    fun kindOf(name: String) = name.substringAfterLast('.', "").lowercase().takeIf { it in setOf("pdf", "epub", "txt", "docx") }

    /** Label for a location inside a book: page, chapter or part. */
    fun unit(kind: String) = when (kind) { "epub" -> "ch."; "txt" -> "part"; "docx" -> "sec."; else -> "p." }
    fun unitPlural(kind: String) = when (kind) { "epub" -> "chapters"; "txt" -> "parts"; "docx" -> "sections"; else -> "pages" }

    fun htmlToText(html: String) = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString()

    // ---------- TXT: split into ~3000-character parts at line ends ----------
    fun txtParts(ctx: Context, uri: Uri): List<String> {
        val t = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        val out = ArrayList<String>(); var s = 0
        while (s < t.length) {
            var e = minOf(t.length, s + 3000)
            if (e < t.length) { val nl = t.lastIndexOf('\n', e); if (nl > s + 1500) e = nl + 1 }
            out += t.substring(s, e); s = e
        }
        return out.filter { it.isNotBlank() }
    }

    // ---------- Word (.docx) ----------
    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /** Sections of a Word file: a new section starts at each main heading (or every ~4000 characters). Headings are bold. */
    fun docxSections(ctx: Context, uri: Uri): List<CharSequence> {
        val xml = readZip(ctx, uri) { it == "word/document.xml" }["word/document.xml"]?.decodeToString() ?: return emptyList()
        val out = ArrayList<CharSequence>()
        var cur = SpannableStringBuilder()
        Regex("<w:p[ >].*?</w:p>|<w:p/>", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { m ->
            val p = m.value
            val text = unescape(Regex("<w:t(?: [^>]*)?>(.*?)</w:t>|<w:tab/>|<w:br/>", RegexOption.DOT_MATCHES_ALL).findAll(p)
                .joinToString("") { t -> when { t.value.startsWith("<w:tab") -> "\t"; t.value.startsWith("<w:br") -> "\n"; else -> t.groupValues[1] } })
            val style = Regex("<w:pStyle w:val=\"([^\"]+)\"").find(p)?.groupValues?.get(1)?.lowercase() ?: ""
            val heading = style.startsWith("heading") || style == "title"
            val major = style == "title" || style == "heading1" || style == "heading 1"
            if (cur.isNotEmpty() && ((heading && major) || cur.length > 4000)) { out += cur; cur = SpannableStringBuilder() }
            if (text.isBlank()) { if (cur.isNotEmpty()) cur.append("\n"); return@forEach }
            val start = cur.length
            cur.append(text).append("\n")
            if (heading) {
                cur.setSpan(StyleSpan(android.graphics.Typeface.BOLD), start, cur.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                cur.setSpan(RelativeSizeSpan(if (major) 1.35f else 1.15f), start, cur.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (cur.isNotBlank()) out += cur
        return out
    }

    // ---------- EPUB ----------
    private class Opf(val dir: String, val items: Map<String, Map<String, String>>, val spine: List<String>, val text: String)

    private fun readZip(ctx: Context, uri: Uri, want: (String) -> Boolean): Map<String, ByteArray> {
        val m = HashMap<String, ByteArray>()
        ZipInputStream(ctx.contentResolver.openInputStream(uri)!!.buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory && want(e.name)) m[e.name] = z.readBytes()
            }
        }
        return m
    }

    private fun attrs(tag: String) = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""").findAll(tag)
        .associate { it.groupValues[1] to it.groupValues[2].ifEmpty { it.groupValues[3] } }

    private fun parseOpf(files: Map<String, ByteArray>): Opf? {
        val container = files["META-INF/container.xml"]?.decodeToString() ?: return null
        val path = Regex("full-path\\s*=\\s*[\"']([^\"']+)").find(container)?.groupValues?.get(1) ?: return null
        val opf = files[path]?.decodeToString() ?: return null
        val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val items = Regex("<(?:\\w+:)?item\\b[^>]*>").findAll(opf).map { attrs(it.value) }
            .filter { it["id"] != null }.associateBy { it["id"]!! }
        val spine = Regex("<(?:\\w+:)?itemref\\b[^>]*>").findAll(opf).mapNotNull { attrs(it.value)["idref"] }.toList()
        return Opf(dir, items, spine, opf)
    }

    private fun resolve(dir: String, href: String): String {
        val parts = ArrayList<String>()
        (dir + Uri.decode(href.substringBefore('#'))).split('/').forEach {
            when (it) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex); else -> parts += it }
        }
        return parts.joinToString("/")
    }

    private val isText = { n: String -> n.lowercase().let { it.endsWith(".xhtml") || it.endsWith(".html") || it.endsWith(".htm") || it.endsWith(".opf") || it.endsWith(".xml") } }

    /** Chapters in reading order, as cleaned HTML. Empty chapters are skipped. */
    fun epubChapters(ctx: Context, uri: Uri): List<String> = epubChapterFiles(ctx, uri).map { it.second }

    /** The same chapters with their path in the book file (for their pictures): (path, html). */
    fun epubChapterFiles(ctx: Context, uri: Uri): List<Pair<String, String>> {
        val files = readZip(ctx, uri, isText)
        val opf = parseOpf(files) ?: return emptyList()
        return opf.spine.mapNotNull { id -> opf.items[id]?.get("href")?.let { resolve(opf.dir, it) }?.let { path -> files[path]?.decodeToString()?.let { path to it } } }
            .map { (path, html) -> path to html.replace(Regex("(?is)<head.*?</head>|<style.*?</style>|<script.*?</script>"), "") }
            .filter { htmlToText(it.second).isNotBlank() }
    }

    /** Small files of a book (Word's XML parts), by name. */
    fun zipFiles(ctx: Context, uri: Uri, want: (String) -> Boolean): Map<String, ByteArray> = readZip(ctx, uri, want)

    fun epubCover(ctx: Context, uri: Uri, width: Int): Bitmap? = runCatching {
        val opf = parseOpf(readZip(ctx, uri, isText)) ?: return null
        val item = opf.items.values.firstOrNull { it["properties"]?.contains("cover-image") == true }
            ?: Regex("<meta\\b[^>]*name\\s*=\\s*[\"']cover[\"'][^>]*>").find(opf.text)?.let { attrs(it.value)["content"] }?.let { opf.items[it] }
            ?: opf.items.values.firstOrNull { it["media-type"]?.startsWith("image") == true && (it["id"] + it["href"]).contains("cover", true) }
            ?: return null
        val path = resolve(opf.dir, item["href"] ?: return null)
        val bytes = readZip(ctx, uri) { it == path }[path] ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= width) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}
