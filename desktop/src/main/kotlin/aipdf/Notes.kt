package aipdf

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import org.apache.pdfbox.text.PDFTextStripperByArea
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Your marks in books (the same kinds as on the phone): "ink" (pen or highlighter stroke on a PDF page),
 * "rect" (a highlighted area of a PDF page, with the text under it), "texthl" (highlighted text in EPUB, Word or TXT).
 */
object Ink {
    val COLORS = listOf(0xFF1E1E1E.toInt(), 0xFFD32F2F.toInt(), 0xFF1565C0.toInt(), 0xFF2E7D32.toInt(), 0xFFFFD600.toInt(), 0xFFFF6D00.toInt())
    const val HIGHLIGHT = 0xFFFFD600.toInt()

    /** Points are stored relative to the page (0..1), so strokes fit any zoom. */
    fun encode(tool: String, width: Float, pts: List<Offset>) = JSONObject().put("tool", tool).put("w", width.toDouble())
        .put("p", JSONArray().apply { pts.forEach { put(it.x.toDouble()); put(it.y.toDouble()) } }).toString()

    data class Line(val tool: String, val width: Float, val pts: List<Offset>)

    fun decode(s: String): Line? = runCatching {
        val o = JSONObject(s); val a = o.getJSONArray("p")
        Line(o.getString("tool"), o.getDouble("w").toFloat(), List(a.length() / 2) { Offset(a.getDouble(it * 2).toFloat(), a.getDouble(it * 2 + 1).toFloat()) })
    }.getOrNull()

    fun rect(s: String): Rect? = runCatching { JSONArray(s).let { Rect(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat(), it.getDouble(3).toFloat()) } }.getOrNull()
    fun rectJson(r: Rect) = JSONArray().put(r.left.toDouble()).put(r.top.toDouble()).put(r.right.toDouble()).put(r.bottom.toDouble()).toString()
    fun rects(s: String): List<Rect> = runCatching {
        val a = JSONArray(s); List(a.length() / 4) { k -> Rect(a.getDouble(k * 4).toFloat(), a.getDouble(k * 4 + 1).toFloat(), a.getDouble(k * 4 + 2).toFloat(), a.getDouble(k * 4 + 3).toFloat()) }
    }.getOrDefault(emptyList())
    fun boxes(a: Annot): List<Rect> = when (a.type) { "rect" -> listOfNotNull(rect(a.data)); "hl" -> rects(a.data); else -> emptyList() }

    fun range(s: String): IntRange? = runCatching { JSONArray(s).let { it.getInt(0) until it.getInt(1) } }.getOrNull()
    fun rangeJson(start: Int, end: Int) = JSONArray().put(start).put(end).toString()

    /** Where a text highlight is now: its stored range, or (if the text moved) where its words are found. */
    fun textRange(a: Annot, text: String): IntRange? {
        val r = range(a.data) ?: return null
        if (r.last < text.length && (a.text.isBlank() || text.substring(r.first, r.last + 1) == a.text)) return r
        if (a.text.isBlank()) return null
        val i = text.indexOf(a.text)
        return if (i >= 0) i until i + a.text.length else null
    }

    /** Draws one page's marks (plus a stroke in progress), scaled to the page. */
    fun draw(scope: DrawScope, annots: List<Annot>, live: Line?, liveColor: Int, liveBox: Rect?) = with(scope) {
        fun stroke(st: Line, color: Int) {
            if (st.pts.isEmpty()) return
            val hl = st.tool == "hl"
            val path = Path().apply {
                moveTo(st.pts[0].x * size.width, st.pts[0].y * size.height)
                st.pts.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) }
            }
            drawPath(path, Color(color).copy(alpha = if (hl) 0.35f else 1f),
                style = Stroke(width = st.width * size.width, cap = if (hl) StrokeCap.Square else StrokeCap.Round, join = StrokeJoin.Round))
        }
        annots.forEach { a ->
            when (a.type) {
                "ink" -> decode(a.data)?.let { stroke(it, a.color) }
                "rect", "hl" -> {
                    val bs = boxes(a)
                    bs.forEach { r -> drawRect(Color(a.color).copy(alpha = 0.35f), Offset(r.left * size.width, r.top * size.height), Size(r.width * size.width, r.height * size.height)) }
                    bs.firstOrNull()?.let { r -> if (a.note.isNotBlank()) drawCircle(Color(0xFFFF6D00), 7f * density, Offset(r.right * size.width, r.top * size.height)) }
                }
            }
        }
        live?.let { stroke(it, liveColor) }
        liveBox?.let { r -> drawRect(Color(Ink.HIGHLIGHT).copy(alpha = 0.3f), Offset(r.left * size.width, r.top * size.height), Size(r.width * size.width, r.height * size.height)) }
    }

    /** True if the eraser path touches this mark. */
    fun hit(a: Annot, eraser: List<Offset>, radius: Float): Boolean = when (a.type) {
        "ink" -> decode(a.data)?.pts?.any { p -> eraser.any { e -> (p - e).getDistance() < radius } } == true
        "rect", "hl" -> boxes(a).any { r -> eraser.any { r.contains(it) } }
        else -> false
    }

    /** The note or highlight at a point on the page, if any. */
    fun at(annots: List<Annot>, p: Offset): Annot? = annots.lastOrNull { a -> boxes(a).any { r -> r.inflate(0.01f).contains(p) } }
}

object PdfNotes {
    /** The text inside a highlighted area of a page (relative 0..1 coordinates). */
    fun textIn(doc: PDDocument, page: Int, r: Rect): String = runCatching {
        val pg = doc.getPage(page - 1); val box = pg.cropBox
        PDFTextStripperByArea().run {
            addRegion("r", java.awt.geom.Rectangle2D.Float(r.left * box.width, r.top * box.height, r.width * box.width, r.height * box.height))
            extractRegions(pg)
            getTextForRegion("r").replace(Regex("\\s+"), " ").trim()
        }
    }.getOrDefault("")

    /** The PDF's own contents list: (page, title, depth). */
    fun outline(doc: PDDocument): List<Triple<Int, String, Int>> = runCatching {
        val out = ArrayList<Triple<Int, String, Int>>()
        fun walk(node: org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode, depth: Int) {
            var item = node.firstChild
            while (item != null && out.size < 2000) {
                val pg = runCatching { item.findDestinationPage(doc)?.let { doc.pages.indexOf(it) + 1 } }.getOrNull() ?: 0
                if (pg > 0 && !item.title.isNullOrBlank()) out += Triple(pg, item.title.trim(), depth)
                if (depth < 3) walk(item, depth + 1)
                item = item.nextSibling
            }
        }
        doc.documentCatalog.documentOutline?.let { walk(it, 0) }
        out
    }.getOrDefault(emptyList())

    /**
     * A copy of the book with your pen strokes, highlights and notes drawn in (notes become PDF comments).
     * Returns the number of pages that had marks.
     */
    fun export(src: File, dest: File, annots: List<Annot>): Int {
        Formats.openPdf(src).use { doc ->
            val byPage = annots.filter { it.type != "texthl" }.groupBy { it.page }
            for ((page, list) in byPage) {
                if (page < 1 || page > doc.numberOfPages) continue
                val pg = doc.getPage(page - 1); val box = pg.cropBox
                fun x(v: Float) = box.lowerLeftX + v * box.width
                fun y(v: Float) = box.upperRightY - v * box.height
                PDPageContentStream(doc, pg, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    list.forEach { a ->
                        val c = java.awt.Color(a.color, false)
                        when (a.type) {
                            "ink" -> Ink.decode(a.data)?.takeIf { it.pts.size >= 2 }?.let { st ->
                                cs.saveGraphicsState()
                                if (st.tool == "hl") cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { strokingAlphaConstant = 0.35f })
                                cs.setStrokingColor(c); cs.setLineWidth(st.width * box.width)
                                cs.setLineCapStyle(if (st.tool == "hl") 2 else 1); cs.setLineJoinStyle(1)
                                cs.moveTo(x(st.pts[0].x), y(st.pts[0].y))
                                st.pts.drop(1).forEach { p -> cs.lineTo(x(p.x), y(p.y)) }
                                cs.stroke(); cs.restoreGraphicsState()
                            }
                            "rect", "hl" -> Ink.boxes(a).forEach { r ->
                                cs.saveGraphicsState()
                                cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.35f })
                                cs.setNonStrokingColor(c)
                                cs.addRect(x(r.left), y(r.bottom), r.width * box.width, r.height * box.height); cs.fill()
                                cs.restoreGraphicsState()
                            }
                        }
                    }
                }
                list.filter { it.note.isNotBlank() }.forEach { a ->
                    val r = Ink.boxes(a).firstOrNull() ?: return@forEach
                    pg.annotations.add(PDAnnotationText().apply {
                        contents = a.note
                        rectangle = PDRectangle(x(r.right), y(r.top) - 20f, 20f, 20f)
                        color = org.apache.pdfbox.pdmodel.graphics.color.PDColor(floatArrayOf(1f, 0.43f, 0f), org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
                    })
                }
            }
            doc.save(dest)
            return byPage.size
        }
    }
}
