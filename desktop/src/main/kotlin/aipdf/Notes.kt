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
    fun encode(tool: String, width: Float, pts: List<Offset>, pr: List<Float>? = null) = JSONObject().put("tool", tool).put("w", width.toDouble())
        .put("p", JSONArray().apply { pts.forEach { put(it.x.toDouble()); put(it.y.toDouble()) } })
        .apply { if (pr != null && pr.size == pts.size) put("q", JSONArray().apply { pr.forEach { put(Math.round(it * 100) / 100.0) } }) }.toString()

    /** A pen or highlighter line; [pr] is the pen's pressure at each point (null: an even line). */
    data class Line(val tool: String, val width: Float, val pts: List<Offset>, val pr: List<Float>? = null)

    fun decode(s: String): Line? = runCatching {
        val o = JSONObject(s); val a = o.getJSONArray("p"); val q = o.optJSONArray("q")
        Line(o.getString("tool"), o.getDouble("w").toFloat(), List(a.length() / 2) { Offset(a.getDouble(it * 2).toFloat(), a.getDouble(it * 2 + 1).toFloat()) },
            q?.let { List(it.length()) { i -> it.getDouble(i).toFloat() } })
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

    /** Covers (study masks) and sticky notes: one box each. */
    fun box(a: Annot): Rect? = if (a.type == "mask" || a.type == "sticky") rect(a.data) else null

    /** Where a mark is, for the lasso: a stroke's points, or the middle of each box. */
    fun points(a: Annot): List<Offset> = when (a.type) {
        "ink" -> decode(a.data)?.pts ?: emptyList()
        else -> (boxes(a) + listOfNotNull(box(a))).map { it.center }
    }

    /** The mark's data moved by [d] (relative to the page). */
    fun moved(a: Annot, d: Offset): String = transformed(a, Offset.Zero, 1f, d)

    /** The mark's data resized by [s] around [origin], then moved by [d]. */
    fun transformed(a: Annot, origin: Offset, s: Float, d: Offset): String {
        fun tf(p: Offset) = PenGeometry.transform(p, origin, s, d)
        fun mv(r: Rect) = Rect(tf(r.topLeft), tf(r.bottomRight))
        return when (a.type) {
            "ink" -> decode(a.data)?.let { encode(it.tool, it.width * s, it.pts.map { p -> tf(p) }, it.pr) } ?: a.data
            "hl" -> JSONArray().apply { rects(a.data).forEach { r -> val m = mv(r); put(m.left.toDouble()); put(m.top.toDouble()); put(m.right.toDouble()); put(m.bottom.toDouble()) } }.toString()
            "rect", "mask", "sticky" -> rect(a.data)?.let { rectJson(mv(it)) } ?: a.data
            else -> a.data
        }
    }

    /** The frame around picked marks (relative to the page). */
    fun selBounds(annots: List<Annot>, selected: Set<Long>): Rect? {
        val pts = annots.filter { it.id in selected }.flatMap { a -> if (a.type == "ink") points(a) else (boxes(a) + listOfNotNull(box(a))).flatMap { r -> listOf(r.topLeft, r.bottomRight) } }
        return if (pts.isEmpty()) null else PenGeometry.bounds(pts)
    }

    /** Draws one page's marks (plus a stroke in progress), scaled to the page. */
    fun draw(scope: DrawScope, annots: List<Annot>, live: Line?, liveColor: Int, liveBox: Rect?, revealed: Set<Long> = emptySet(),
             selected: Set<Long> = emptySet(), shift: Offset = Offset.Zero, lasso: List<Offset>? = null, scale: Float = 1f, origin: Offset = Offset.Zero) = with(scope) {
        fun stroke(st: Line, color: Int) {
            if (st.pts.isEmpty()) return
            val hl = st.tool == "hl"
            if (!hl && st.pr != null && st.pr.size == st.pts.size) { drawPressure(this, st.pts, st.pr, st.width * size.width, Color(color)); return }
            val path = Path().apply {
                moveTo(st.pts[0].x * size.width, st.pts[0].y * size.height)
                st.pts.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) }
            }
            drawPath(path, Color(color).copy(alpha = if (hl) 0.35f else 1f),
                style = Stroke(width = st.width * size.width, cap = if (hl) StrokeCap.Square else StrokeCap.Round, join = StrokeJoin.Round))
        }
        annots.forEach { a0 ->
            val a = if (a0.id in selected && (shift != Offset.Zero || scale != 1f)) a0.copy(data = transformed(a0, origin, scale, shift)) else a0
            when (a.type) {
                "ink" -> decode(a.data)?.let { stroke(it, a.color) }
                "mask" -> rect(a.data)?.let { r ->
                    val o = Offset(r.left * size.width, r.top * size.height); val sz = Size(r.width * size.width, r.height * size.height)
                    if (a.id !in revealed) drawRect(Color(0xFFB0BEC5), o, sz)
                    drawRect(Color(0xFF78909C), o, sz, style = Stroke(1.5f * density))
                }
                "sticky" -> rect(a.data)?.let { r ->
                    val s = 22f * density; val o = Offset(r.left * size.width, r.top * size.height)
                    drawRect(Color(0xFFFFD54F), o, Size(s, s))
                    drawRect(Color(0xFFF9A825), o, Size(s, s), style = Stroke(1.5f * density))
                    for (k in 1..3) drawLine(Color(0xFF8D6E63), o + Offset(s * 0.2f, s * k / 4.2f), o + Offset(s * 0.8f, s * k / 4.2f), 1.5f * density)
                }
                "rect", "hl" -> {
                    val bs = boxes(a)
                    bs.forEach { r -> drawRect(Color(a.color).copy(alpha = 0.35f), Offset(r.left * size.width, r.top * size.height), Size(r.width * size.width, r.height * size.height)) }
                    bs.firstOrNull()?.let { r -> if (a.note.isNotBlank()) drawCircle(Color(0xFFFF6D00), 7f * density, Offset(r.right * size.width, r.top * size.height)) }
                }
            }
        }
        live?.let { stroke(it, liveColor) }
        liveBox?.let { r -> drawRect(Color(Ink.HIGHLIGHT).copy(alpha = 0.3f), Offset(r.left * size.width, r.top * size.height), Size(r.width * size.width, r.height * size.height)) }
        val dash = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
        lasso?.takeIf { it.size > 1 }?.let { pts ->
            val path = Path().apply { moveTo(pts[0].x * size.width, pts[0].y * size.height); pts.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) } }
            drawPath(path, Color(0xFF1565C0), style = Stroke(width = 1.5f * density, pathEffect = dash))
        }
        // the selected marks: a dashed frame around them
        if (selected.isNotEmpty()) selBounds(annots, selected)?.let { b0 ->
            val tl = PenGeometry.transform(b0.topLeft, origin, scale, shift); val br = PenGeometry.transform(b0.bottomRight, origin, scale, shift)
            drawRect(Color(0xFF1565C0), Offset(tl.x * size.width - 6f, tl.y * size.height - 6f),
                Size((br.x - tl.x) * size.width + 12f, (br.y - tl.y) * size.height + 12f), style = Stroke(width = 1.5f * density, pathEffect = dash))
            val h = 12f * density
            drawRect(Color(0xFF1565C0), Offset(br.x * size.width + 6f - h / 2, br.y * size.height + 6f - h / 2), Size(h, h))
        }
    }

    /** True if the eraser path touches this mark. */
    fun hit(a: Annot, eraser: List<Offset>, radius: Float): Boolean = when (a.type) {
        "ink" -> decode(a.data)?.pts?.any { p -> eraser.any { e -> (p - e).getDistance() < radius } } == true
        "rect", "hl" -> boxes(a).any { r -> eraser.any { r.contains(it) } }
        "mask", "sticky" -> box(a)?.let { r -> eraser.any { r.contains(it) } } == true
        else -> false
    }

    /** The note or highlight at a point on the page, if any. */
    fun at(annots: List<Annot>, p: Offset): Annot? = annots.lastOrNull { a ->
        boxes(a).any { r -> r.inflate(0.01f).contains(p) } || (a.type == "sticky" && box(a)?.inflate(0.01f)?.contains(p) == true)
    }

    /** The study cover at a point, if any. */
    fun maskAt(annots: List<Annot>, p: Offset): Annot? = annots.lastOrNull { a -> a.type == "mask" && box(a)?.contains(p) == true }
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
                                if (st.tool != "hl" && st.pr != null && st.pr.size == st.pts.size) {
                                    // a pressure line: short pieces, each as thick as the pen was pressed there
                                    cs.saveGraphicsState(); cs.setStrokingColor(c); cs.setLineCapStyle(1)
                                    for (k in 1 until st.pts.size) {
                                        cs.setLineWidth(st.width * box.width * pressureFactor((st.pr[k - 1] + st.pr[k]) / 2f))
                                        cs.moveTo(x(st.pts[k - 1].x), y(st.pts[k - 1].y)); cs.lineTo(x(st.pts[k].x), y(st.pts[k].y)); cs.stroke()
                                    }
                                    cs.restoreGraphicsState(); return@let
                                }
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
                // notes become PDF comments (a sticky note where it sits); study covers stay in the app only
                list.filter { it.note.isNotBlank() && it.type != "mask" }.forEach { a ->
                    val r = Ink.boxes(a).firstOrNull() ?: Ink.box(a)?.let { Rect(it.left, it.top, it.left, it.top) } ?: return@forEach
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
