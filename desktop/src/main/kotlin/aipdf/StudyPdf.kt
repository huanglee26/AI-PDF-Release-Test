package aipdf

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.File

/** A printable PDF of a quiz or flashcards: the questions (or cards), then the answers. */
object StudyPdf {
    /** Windows' own fonts cover symbols like ≥ and µ; the built-in PDF font is the fallback. */
    private fun font(doc: PDDocument, bold: Boolean): PDFont {
        val dir = File(System.getenv("WINDIR") ?: "C:\\Windows", "Fonts")
        listOf(if (bold) "arialbd.ttf" else "arial.ttf", if (bold) "segoeuib.ttf" else "segoeui.ttf").map { File(dir, it) }.firstOrNull { it.isFile }
            ?.let { f -> runCatching { return PDType0Font.load(doc, f) } }
        return PDType1Font(if (bold) Standard14Fonts.FontName.HELVETICA_BOLD else Standard14Fonts.FontName.HELVETICA)
    }

    /** Characters the font can't draw are replaced, so one odd symbol can't stop the export. */
    private fun safe(f: PDFont, s: String) = buildString {
        s.forEach { c -> append(if (runCatching { f.encode(c.toString()) }.isSuccess) c else '?') }
    }

    fun write(out: File, title: String, items: List<StudyItem>) {
        PDDocument().use { doc ->
            val body = font(doc, false); val head = font(doc, true)
            val m = 50f; val w = PDRectangle.A4.width - 2 * m
            var cs: PDPageContentStream? = null; var y = 0f
            fun newPage() {
                cs?.close()
                val pg = PDPage(PDRectangle.A4); doc.addPage(pg)
                cs = PDPageContentStream(doc, pg); y = PDRectangle.A4.height - m
            }
            fun wrap(f: PDFont, size: Float, text: String): List<String> = text.split("\n").flatMap { para ->
                val words = para.split(" ")
                val lines = ArrayList<String>(); var cur = ""
                words.forEach { wd ->
                    val t = if (cur.isEmpty()) wd else "$cur $wd"
                    if (f.getStringWidth(t) / 1000 * size > w && cur.isNotEmpty()) { lines += cur; cur = wd } else cur = t
                }
                lines += cur; lines
            }
            fun draw(text: String, f: PDFont, size: Float, gap: Float = 6f) {
                wrap(f, size, safe(f, text)).forEach { l ->
                    if (cs == null || y - size < m) newPage()
                    cs!!.beginText(); cs!!.setFont(f, size); cs!!.newLineAtOffset(m, y - size); cs!!.showText(l); cs!!.endText()
                    y -= size * 1.35f
                }
                y -= gap
            }
            draw(title, head, 16f, 12f)
            items.forEachIndexed { k, i ->
                draw(when (i.type) {
                    "mcq" -> "${k + 1}. ${i.front}\n" + i.choices.mapIndexed { n, c -> "    ${'A' + n}) $c" }.joinToString("\n")
                    "tf" -> "${k + 1}. True or false: ${i.front}"
                    else -> "${k + 1}. ${i.front}"
                }, body, 11f, 10f)
            }
            draw("Answers", head, 16f, 12f)
            items.forEachIndexed { k, i ->
                draw("${k + 1}. " + when (i.type) { "mcq" -> "${'A' + i.rightIndex}) ${i.answerText}"; else -> i.answer } +
                    (if (i.why.isNotBlank()) " — ${i.why}" else "") + " (p. ${i.page})", body, 11f)
            }
            cs?.close()
            doc.save(out)
        }
    }
}
