package aipdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.jsoup.Jsoup
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile
import javax.imageio.ImageIO

/** Reading PDF, EPUB and TXT books. */
object Formats {
    fun kindOf(name: String) = name.substringAfterLast('.', "").lowercase().takeIf { it in setOf("pdf", "epub", "txt", "docx") }
    fun unit(kind: String) = when (kind) { "epub" -> "ch."; "txt" -> "part"; "docx" -> "sec."; else -> "p." }
    fun unitPlural(kind: String) = when (kind) { "epub" -> "chapters"; "txt" -> "parts"; "docx" -> "sections"; else -> "pages" }

    fun openPdf(f: File): PDDocument = Loader.loadPDF(f, IOUtils.createTempFileOnlyStreamCache())

    // ---------- TXT ----------
    fun txtParts(f: File): List<String> {
        val t = f.readText()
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

    /**
     * Sections of a Word file: a new one starts at each main heading (or after ~4000 characters).
     * The same text as the reader shows (and as the phone app reads), so search results land in the right place.
     */
    fun docxSections(f: File): List<String> = docxRich(f).map { it.text }

    /** The text to search and give the AI: tables row by row (see [RichSection.indexText]). */
    fun docxIndex(f: File): List<String> = runCatching { docxRich(f).map { it.indexText() }.takeIf { it.isNotEmpty() }!! }.getOrElse { docxSections(f) }
    fun epubIndex(f: File): List<String> = runCatching { epubChapterFiles(f).map { (dir, html) -> RichDoc.html(html, dir).indexText() }.takeIf { it.isNotEmpty() }!! }
        .getOrElse { epubChapters(f) }

    /** The Word file with its layout: headings, lists, tables, pictures. */
    fun docxRich(f: File): List<RichSection> = ZipFile(f).use { z ->
        RichDoc.docx { name -> if (name.startsWith("word/media/")) null else z.getEntry(name)?.let { e -> z.getInputStream(e).use { it.readBytes() } } }
    }

    /** A Word, EPUB or TXT book for the reader (Word and EPUB with their layout and pictures). */
    fun openText(f: File, kind: String): TextDoc = when (kind) {
        "docx" -> runCatching { docxRich(f).takeIf { it.isNotEmpty() }!!.let { r -> TextDoc(r.map { it.text }, r, java.util.zip.ZipFile(f)) } }
            .getOrElse { TextDoc(docxSections(f)) }
        "epub" -> runCatching {
            val r = epubChapterFiles(f).map { (dir, html) -> RichDoc.html(html, dir) }
            TextDoc(r.map { it.text }, r, java.util.zip.ZipFile(f))
        }.getOrElse { TextDoc(epubChapters(f)) }
        else -> TextDoc(txtParts(f))
    }

    // ---------- EPUB ----------
    private class Opf(val dir: String, val items: Map<String, Map<String, String>>, val spine: List<String>, val text: String)

    private fun attrs(tag: String) = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""").findAll(tag)
        .associate { it.groupValues[1] to it.groupValues[2].ifEmpty { it.groupValues[3] } }

    private fun ZipFile.text(name: String) = getEntry(name)?.let { e -> getInputStream(e).use { it.readBytes().decodeToString() } }

    private fun parseOpf(z: ZipFile): Opf? {
        val container = z.text("META-INF/container.xml") ?: return null
        val path = Regex("full-path\\s*=\\s*[\"']([^\"']+)").find(container)?.groupValues?.get(1) ?: return null
        val opf = z.text(path) ?: return null
        val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val items = Regex("<(?:\\w+:)?item\\b[^>]*>").findAll(opf).map { attrs(it.value) }.filter { it["id"] != null }.associateBy { it["id"]!! }
        val spine = Regex("<(?:\\w+:)?itemref\\b[^>]*>").findAll(opf).mapNotNull { attrs(it.value)["idref"] }.toList()
        return Opf(dir, items, spine, opf)
    }

    private fun resolve(dir: String, href: String): String {
        val parts = ArrayList<String>()
        (dir + URLDecoder.decode(href.substringBefore('#'), "UTF-8")).split('/').forEach {
            when (it) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex); else -> parts += it }
        }
        return parts.joinToString("/")
    }

    /** Chapters in reading order, as plain text with paragraph breaks. */
    fun epubChapters(f: File): List<String> = ZipFile(f).use { z ->
        val opf = parseOpf(z) ?: return emptyList()
        opf.spine.mapNotNull { id -> opf.items[id]?.get("href")?.let { z.text(resolve(opf.dir, it)) } }
            .map { htmlToText(it) }.filter { it.isNotBlank() }
    }

    /** The same chapters with their folder in the book file (for pictures): (folder, html). */
    fun epubChapterFiles(f: File): List<Pair<String, String>> = ZipFile(f).use { z ->
        val opf = parseOpf(z) ?: return emptyList()
        opf.spine.mapNotNull { id -> opf.items[id]?.get("href")?.let { resolve(opf.dir, it) }?.let { path -> z.text(path)?.let { path to it } } }
            .filter { htmlToText(it.second).isNotBlank() }
            .map { (path, html) -> path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } to html }
    }

    fun htmlToText(html: String): String {
        val d = Jsoup.parse(html)
        d.select("script, style, head").remove()
        d.select("br").append("\\n")
        d.select("p, div, h1, h2, h3, h4, h5, h6, li, tr, blockquote").prepend("\\n\\n")
        return d.body()?.text()?.replace("\\n", "\n")?.replace(Regex("\n{3,}"), "\n\n")?.trim() ?: ""
    }

    fun epubCover(f: File): BufferedImage? = runCatching {
        ZipFile(f).use { z ->
            val opf = parseOpf(z) ?: return null
            val item = opf.items.values.firstOrNull { it["properties"]?.contains("cover-image") == true }
                ?: Regex("<meta\\b[^>]*name\\s*=\\s*[\"']cover[\"'][^>]*>").find(opf.text)?.let { attrs(it.value)["content"] }?.let { opf.items[it] }
                ?: opf.items.values.firstOrNull { it["media-type"]?.startsWith("image") == true && (it["id"] + it["href"]).contains("cover", true) }
                ?: return null
            val e = z.getEntry(resolve(opf.dir, item["href"] ?: return null)) ?: return null
            z.getInputStream(e).use { ImageIO.read(it) }
        }
    }.getOrNull()

    // ---------- PDF ----------
    /** A page's text (from 1), as the library reads it. */
    fun plainPage(doc: PDDocument, page: Int): String = PDFTextStripper().apply { startPage = page; endPage = page }.getText(doc).replace("\r\n", "\n")

    /** Each letter on a page (from 1) with its box, for finding tables (PdfTables). */
    fun glyphs(doc: PDDocument, page: Int): List<PdfTables.Glyph> {
        val out = ArrayList<PdfTables.Glyph>(); val turned = ArrayList<Float>()
        val st = object : PDFTextStripper() {
            override fun writeString(text: String, pos: MutableList<TextPosition>) {
                pos.forEach { p -> p.unicode.forEach { c -> out += PdfTables.Glyph(c, p.xDirAdj, p.yDirAdj - p.heightDir, p.xDirAdj + p.widthDirAdj, p.yDirAdj); turned += p.dir } }
            }
        }
        st.startPage = page; st.endPage = page
        st.getText(doc)
        // a title printed sideways along the edge isn't part of the page's lines
        val main = turned.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        return out.filterIndexed { i, _ -> turned[i] == main }
    }

    /** Page image with the matched words marked in yellow. */
    fun renderPage(doc: PDDocument, index: Int, scale: Float, terms: List<String>): BufferedImage {
        val img = PDFRenderer(doc).renderImage(index, scale)
        if (terms.isEmpty()) return img
        val rects = ArrayList<IntArray>()
        val st = object : PDFTextStripper() {
            override fun writeString(text: String, pos: MutableList<TextPosition>) {
                var i = 0
                while (i < pos.size) {
                    if (!pos[i].unicode.any { it.isLetterOrDigit() }) { i++; continue }
                    var j = i
                    while (j + 1 < pos.size && pos[j + 1].unicode.any { it.isLetterOrDigit() }) j++
                    val word = pos.subList(i, j + 1).joinToString("") { it.unicode }
                    if (terms.any { TextUtil.matches(word, it) }) {
                        val a = pos[i]; val b = pos[j]
                        rects += intArrayOf((a.xDirAdj * scale).toInt(), ((a.yDirAdj - a.heightDir * 1.2f) * scale).toInt(),
                            ((b.xDirAdj + b.widthDirAdj - a.xDirAdj) * scale).toInt(), (a.heightDir * 1.5f * scale).toInt())
                    }
                    i = j + 1
                }
            }
        }
        st.startPage = index + 1; st.endPage = index + 1
        runCatching { st.getText(doc) }
        if (rects.isNotEmpty()) {
            val g = img.createGraphics()
            g.color = Color(255, 214, 0, 110)
            rects.forEach { g.fillRect(it[0], it[1], it[2], it[3]) }
            g.dispose()
        }
        return img
    }
}
