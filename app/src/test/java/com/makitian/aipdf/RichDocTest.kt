package com.makitian.aipdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Word and EPUB layout: headings, lists, tables and pictures, with the same text the app indexes. */
class RichDocTest {
    private fun p(text: String, pPr: String = "") = "<w:p><w:pPr>$pPr</w:pPr><w:r><w:t xml:space=\"preserve\">$text</w:t></w:r></w:p>"
    private fun num(id: Int, lvl: Int = 0) = "<w:numPr><w:ilvl w:val=\"$lvl\"/><w:numId w:val=\"$id\"/></w:numPr>"

    private val files = mapOf(
        "word/_rels/document.xml.rels" to "<Relationships><Relationship Id=\"rId5\" Target=\"media/pic.png\"/></Relationships>",
        "word/numbering.xml" to "<w:numbering>" +
            "<w:abstractNum w:abstractNumId=\"0\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1.\"/></w:lvl>" +
            "<w:lvl w:ilvl=\"1\"><w:start w:val=\"1\"/><w:numFmt w:val=\"lowerLetter\"/><w:lvlText w:val=\"%2)\"/></w:lvl></w:abstractNum>" +
            "<w:abstractNum w:abstractNumId=\"1\"><w:lvl w:ilvl=\"0\"><w:numFmt w:val=\"bullet\"/><w:lvlText w:val=\"\"/></w:lvl></w:abstractNum>" +
            "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num><w:num w:numId=\"2\"><w:abstractNumId w:val=\"1\"/></w:num></w:numbering>",
        "word/document.xml" to "<w:document><w:body>" +
            p("Dengue", "<w:pStyle w:val=\"Heading1\"/>") +
            "<w:p><w:r><w:t xml:space=\"preserve\">Give oral </w:t></w:r><w:r><w:rPr><w:b/><w:color w:val=\"1F4E79\"/></w:rPr><w:t>fluids</w:t></w:r>" +
            "<w:r><w:t xml:space=\"preserve\"> &amp; rest.</w:t></w:r></w:p>" +
            p("Check hydration", num(1)) + p("Mental state", num(1, 1)) + p("Check platelets", num(1)) + p("Paracetamol", num(2)) +
            "<w:tbl><w:tblPr/><w:tblGrid><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"6000\"/></w:tblGrid>" +
            "<w:tr><w:trPr><w:tblHeader/></w:trPr><w:tc><w:tcPr><w:shd w:val=\"clear\" w:fill=\"D9E6F2\"/></w:tcPr>${p("Phase")}</w:tc><w:tc>${p("Days")}</w:tc></w:tr>" +
            "<w:tr><w:tc>${p("Febrile")}</w:tc><w:tc>${p("1 to 3")}${p("")}</w:tc></w:tr></w:tbl>" +
            "<w:p><w:r><w:drawing><wp:inline><wp:extent cx=\"1905000\" cy=\"952500\"/><a:blip r:embed=\"rId5\"/></wp:inline></w:drawing></w:r></w:p>" +
            p("Next part", "<w:pStyle w:val=\"Heading1\"/>") + p("The end.") + "</w:body></w:document>",
    ).mapValues { it.value.toByteArray() }

    /** The app's index text for Word files (Formats.docxSections without its Android styling). */
    private fun indexText(xml: String): List<String> {
        fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
        val out = ArrayList<String>(); var cur = StringBuilder()
        Regex("<w:p[ >].*?</w:p>|<w:p/>", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { m ->
            val p = m.value
            val text = unescape(Regex("<w:t(?: [^>]*)?>(.*?)</w:t>|<w:tab/>|<w:br/>", RegexOption.DOT_MATCHES_ALL).findAll(p)
                .joinToString("") { t -> when { t.value.startsWith("<w:tab") -> "\t"; t.value.startsWith("<w:br") -> "\n"; else -> t.groupValues[1] } })
            val style = Regex("<w:pStyle w:val=\"([^\"]+)\"").find(p)?.groupValues?.get(1)?.lowercase() ?: ""
            val major = style == "title" || style == "heading1" || style == "heading 1"
            if (cur.isNotEmpty() && (major || cur.length > 4000)) { out += cur.toString(); cur = StringBuilder() }
            if (text.isBlank()) { if (cur.isNotEmpty()) cur.append("\n"); return@forEach }
            cur.append(text).append("\n")
        }
        if (cur.isNotBlank()) out += cur.toString()
        return out
    }

    @Test fun wordLayoutAndSameText() {
        val secs = RichDoc.docx { files[it] }
        assertEquals(indexText(String(files["word/document.xml"]!!)), secs.map { it.text })
        assertEquals(2, secs.size)
        val s = secs[0]
        val paras = s.blocks.filterIsInstance<RichBlock.Para>()
        fun t(p: RichBlock.Para) = s.text.substring(p.start, p.end)
        assertEquals(1, paras.first { t(it) == "Dengue" }.heading)
        assertEquals(listOf("1.", "a)", "2.", "•"), paras.filter { it.marker.isNotEmpty() }.map { it.marker })
        val bold = s.styles.first { it.bold }
        assertEquals("fluids", s.text.substring(bold.start, bold.end))
        assertEquals(0xFF1F4E79.toInt(), bold.color)
        assertTrue(s.text.contains("& rest."))
        val table = s.blocks.filterIsInstance<RichBlock.Table>().single()
        assertEquals(2, table.rows.size)
        assertEquals(listOf("Phase", "Days"), table.rows[0].cells.map { c -> s.text.substring(c.paras[0].start, c.paras[0].end) })
        assertEquals(0xFFD9E6F2.toInt(), table.rows[0].cells[0].back)
        assertEquals(1f / 3, table.widths[0], 0.01f)
        val img = paras.flatMap { it.images }.single()
        assertEquals("word/media/pic.png", img.key)
        assertEquals(0.5f, img.ratio, 0.01f)
        // every range is inside the text
        secs.forEach { sec -> sec.styles.forEach { assertTrue(it.start >= 0 && it.end <= sec.text.length) } }
    }

    @Test fun epubChapter() {
        val html = """<?xml version="1.0"?><html><head><title>t</title><style>p{}</style></head><body>
            <h2>Chapter&#160;1 &mdash; Tides</h2><p>The <b>Moon</b> pulls <i>twice</i> a day, 10<sup>3</sup> times.</p>
            <p><img src="../img/a%20b.png" width="200" height="100"/></p>
            <ul><li>Spring</li><li>Neap<ol><li>First</li><li>Second</li></ol></li></ul>
            <table><tr><th>Tide</th><th>When</th></tr><tr><td style="background-color:#ffeeee"><p>Spring</p><p>Big</p></td><td></td></tr></table>
            </body></html>"""
        val s = RichDoc.html(html, "OEBPS/text/")
        val paras = s.blocks.filterIsInstance<RichBlock.Para>()
        fun t(p: RichBlock.Para) = s.text.substring(p.start, p.end)
        assertEquals(2, paras.first { t(it).startsWith("Chapter") }.heading)
        assertEquals("Chapter 1 — Tides", t(paras.first()))
        assertTrue(s.styles.any { it.bold && s.text.substring(it.start, it.end) == "Moon" })
        assertTrue(s.styles.any { it.script == 1 && s.text.substring(it.start, it.end) == "3" })
        assertEquals("OEBPS/img/a b.png", paras.flatMap { it.images }.single().key)
        assertEquals(listOf("•", "•", "1.", "2."), paras.filter { it.marker.isNotEmpty() }.map { it.marker })
        val table = s.blocks.filterIsInstance<RichBlock.Table>().single()
        assertEquals(2, table.rows.size)
        assertEquals(2, table.rows[1].cells.size)
        assertEquals(listOf("Spring", "Big"), table.rows[1].cells[0].paras.map { t(it) })
        assertNotNull(table.rows[1].cells[0].back)
        assertTrue(s.text.contains("Tide") && !s.text.contains("p{}") && !s.text.contains("<"))
    }

    @Test fun readableColours() {
        // dark blue headings on a black page get lighter; on white they stay
        assertTrue(RichColors.contrast(RichColors.readable(0xFF1F4E79.toInt(), 0xFF000000.toInt()), 0xFF000000.toInt()) >= 4.0)
        assertEquals(0xFF1F4E79.toInt(), RichColors.readable(0xFF1F4E79.toInt(), 0xFFFFFFFF.toInt()))
    }
}
