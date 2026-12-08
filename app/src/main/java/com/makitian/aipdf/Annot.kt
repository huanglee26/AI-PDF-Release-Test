package com.makitian.aipdf

import android.content.Context
import android.graphics.RectF
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.PDFTextStripperByArea
import com.tom_roush.pdfbox.text.TextPosition
import org.json.JSONArray
import org.json.JSONObject

/** Annotation types: "ink" (pen/highlighter stroke), "rect" (highlighted text area on a PDF page), "hl" (highlighted text
 * selected in reading view: one box per line), "texthl" (highlight in EPUB/Word/TXT). */
object Ink {
    val COLORS = listOf(0xFF1E1E1E.toInt(), 0xFFD32F2F.toInt(), 0xFF1565C0.toInt(), 0xFF2E7D32.toInt(), 0xFFFFD600.toInt(), 0xFFFF6D00.toInt())
    const val HIGHLIGHT = 0xFFFFD600.toInt()

    /** Points are stored relative to the page (0..1), so strokes fit any zoom. */
    fun encode(tool: String, width: Float, pts: List<Offset>, pr: List<Float>? = null) = JSONObject().put("tool", tool).put("w", width.toDouble())
        .put("p", JSONArray().apply { pts.forEach { put(it.x.toDouble()); put(it.y.toDouble()) } })
        .apply { if (pr != null && pr.size == pts.size) put("q", JSONArray().apply { pr.forEach { put(Math.round(it * 100) / 100.0) } }) }.toString()

    /** A pen or highlighter line; [pr] is the S Pen's pressure at each point (null: an even line). */
    data class Stroke(val tool: String, val width: Float, val pts: List<Offset>, val pr: List<Float>? = null)

    fun decode(s: String): Stroke? = runCatching {
        val o = JSONObject(s); val a = o.getJSONArray("p")
        val q = o.optJSONArray("q")
        Stroke(o.getString("tool"), o.getDouble("w").toFloat(), List(a.length() / 2) { Offset(a.getDouble(it * 2).toFloat(), a.getDouble(it * 2 + 1).toFloat()) },
            q?.let { List(it.length()) { i -> it.getDouble(i).toFloat() } })
    }.getOrNull()

    fun rect(s: String): RectF? = runCatching { JSONArray(s).let { RectF(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat(), it.getDouble(3).toFloat()) } }.getOrNull()
    fun rectJson(r: RectF) = JSONArray().put(r.left.toDouble()).put(r.top.toDouble()).put(r.right.toDouble()).put(r.bottom.toDouble()).toString()

    fun rects(s: String): List<RectF> = runCatching {
        val a = JSONArray(s); List(a.length() / 4) { k -> RectF(a.getDouble(k * 4).toFloat(), a.getDouble(k * 4 + 1).toFloat(), a.getDouble(k * 4 + 2).toFloat(), a.getDouble(k * 4 + 3).toFloat()) }
    }.getOrDefault(emptyList())
    fun rectsJson(l: List<RectF>) = JSONArray().apply { l.forEach { put(it.left.toDouble()); put(it.top.toDouble()); put(it.right.toDouble()); put(it.bottom.toDouble()) } }.toString()
    /** The boxes of a text highlight ("rect" or "hl"), for tapping and drawing. */
    fun boxes(a: Annot): List<RectF> = when (a.type) { "rect" -> listOfNotNull(rect(a.data)); "hl" -> rects(a.data); else -> emptyList() }

    fun range(s: String): IntRange? = runCatching { JSONArray(s).let { it.getInt(0) until it.getInt(1) } }.getOrNull()
    fun rangeJson(start: Int, end: Int) = JSONArray().put(start).put(end).toString()

    /** Draws one page's annotations (plus a stroke in progress) scaled to the page size. */
    /** Covers (study masks) and sticky notes: one box each. */
    fun box(a: Annot): RectF? = if (a.type == "mask" || a.type == "sticky") rect(a.data) else null

    /** Where a mark is, for the lasso: a stroke's points, or the middle of each box. */
    fun points(a: Annot): List<Offset> = when (a.type) {
        "ink" -> decode(a.data)?.pts ?: emptyList()
        else -> (boxes(a) + listOfNotNull(box(a))).map { Offset(it.centerX(), it.centerY()) }
    }

    /** The frame around picked marks (relative to the page). */
    fun selBounds(annots: List<Annot>, selected: Set<Long>): androidx.compose.ui.geometry.Rect? {
        val pts = annots.filter { it.id in selected }.flatMap { a -> if (a.type == "ink") points(a) else (boxes(a) + listOfNotNull(box(a))).flatMap { r -> listOf(Offset(r.left, r.top), Offset(r.right, r.bottom)) } }
        return if (pts.isEmpty()) null else PenGeometry.bounds(pts)
    }

    /** The mark's data moved by [d] (relative to the page). */
    fun moved(a: Annot, d: Offset): String = transformed(a, Offset.Zero, 1f, d)

    /** The mark's data resized by [s] around [origin], then moved by [d]. */
    fun transformed(a: Annot, origin: Offset, s: Float, d: Offset): String {
        fun tf(p: Offset) = PenGeometry.transform(p, origin, s, d)
        fun mv(r: RectF): RectF { val a1 = tf(Offset(r.left, r.top)); val b1 = tf(Offset(r.right, r.bottom)); return RectF(a1.x, a1.y, b1.x, b1.y) }
        return when (a.type) {
            "ink" -> decode(a.data)?.let { encode(it.tool, it.width * s, it.pts.map { p -> tf(p) }, it.pr) } ?: a.data
            "hl" -> rectsJson(rects(a.data).map(::mv))
            "rect", "mask", "sticky" -> rect(a.data)?.let { rectJson(mv(it)) } ?: a.data
            else -> a.data
        }
    }

    fun draw(scope: DrawScope, annots: List<Annot>, live: Stroke?, liveColor: Int, revealed: Set<Long> = emptySet(),
             selected: Set<Long> = emptySet(), shift: Offset = Offset.Zero, liveBox: RectF? = null, liveBoxColor: Int = HIGHLIGHT, lasso: List<Offset>? = null,
             scale: Float = 1f, origin: Offset = Offset.Zero) = with(scope) {
        fun stroke(st: Stroke, color: Int) {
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
                    val o = Offset(r.left * size.width, r.top * size.height); val sz = Size(r.width() * size.width, r.height() * size.height)
                    if (a.id in revealed) drawRect(Color(0xFF78909C), o, sz, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * density))
                    else { drawRect(Color(0xFFB0BEC5), o, sz); drawRect(Color(0xFF78909C), o, sz, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * density)) }
                }
                "sticky" -> rect(a.data)?.let { r ->
                    val s = 24f * density; val o = Offset(r.left * size.width, r.top * size.height)
                    drawRect(Color(0xFFFFD54F), o, Size(s, s))
                    drawRect(Color(0xFFF9A825), o, Size(s, s), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * density))
                    for (k in 1..3) drawLine(Color(0xFF8D6E63), o + Offset(s * 0.2f, s * k / 4.2f), o + Offset(s * 0.8f, s * k / 4.2f), 1.5f * density)
                }
                "rect", "hl" -> {
                    val bs = boxes(a)
                    bs.forEach { r ->
                        drawRect(Color(a.color).copy(alpha = 0.35f), Offset(r.left * size.width, r.top * size.height),
                            Size(r.width() * size.width, r.height() * size.height))
                    }
                    bs.firstOrNull()?.let { r -> if (a.note.isNotBlank()) drawCircle(Color(0xFFFF6D00), 9f * density, Offset(r.right * size.width, r.top * size.height)) }
                }
            }
        }
        live?.let { stroke(it, liveColor) }
        liveBox?.let { r -> drawRect(Color(liveBoxColor).copy(alpha = 0.35f), Offset(r.left * size.width, r.top * size.height), Size(r.width() * size.width, r.height() * size.height)) }
        lasso?.takeIf { it.size > 1 }?.let { pts ->
            val path = Path().apply { moveTo(pts[0].x * size.width, pts[0].y * size.height); pts.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) } }
            drawPath(path, Color(0xFF1565C0), style = Stroke(width = 1.5f * density, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
        }
        // the selected marks: a dashed frame around them
        if (selected.isNotEmpty()) selBounds(annots, selected)?.let { b0 ->
            val tl = PenGeometry.transform(b0.topLeft, origin, scale, shift); val br = PenGeometry.transform(b0.bottomRight, origin, scale, shift)
            drawRect(Color(0xFF1565C0), Offset(tl.x * size.width - 6f, tl.y * size.height - 6f),
                Size((br.x - tl.x) * size.width + 12f, (br.y - tl.y) * size.height + 12f),
                style = Stroke(width = 1.5f * density, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
            // the corner to drag to resize
            val h = 14f * density
            drawRect(Color(0xFF1565C0), Offset(br.x * size.width + 6f - h / 2, br.y * size.height + 6f - h / 2), Size(h, h))
        }
    }

    /** True if the eraser path touches this annotation. */
    fun hit(a: Annot, eraser: List<Offset>, radius: Float): Boolean = when (a.type) {
        "ink" -> decode(a.data)?.pts?.any { p -> eraser.any { e -> (p - e).getDistance() < radius } } == true
        "rect", "hl" -> boxes(a).any { r -> eraser.any { r.contains(it.x, it.y) } }
        "mask", "sticky" -> box(a)?.let { r -> eraser.any { r.contains(it.x, it.y) } } == true
        else -> false
    }
}

/** PDF helpers built on PDFBox: text under a highlight, the book's contents, heading detection, export. */
object PdfTools {
    private fun load(ctx: Context, uri: Uri) = PDDocument.load(ctx.contentResolver.openInputStream(uri)!!, MemoryUsageSetting.setupTempFileOnly())
        .also { it.resourceCache = null }

    /** Text inside a rectangle (relative 0..1 coordinates) on one page. */
    fun textIn(ctx: Context, uri: Uri, page: Int, r: RectF): String = runCatching {
        PdfBox.shared(ctx, uri) { doc ->
            val box = doc.getPage(page - 1).cropBox
            PDFTextStripperByArea().run {
                addRegion("r", RectF(r.left * box.width, r.top * box.height, r.right * box.width, r.bottom * box.height))
                extractRegions(doc.getPage(page - 1))
                getTextForRegion("r").replace(Regex("\\s+"), " ").trim()
            }
        }
    }.getOrDefault("")

    /** The PDF's own table of contents (bookmarks inside the file), if it has one. */
    fun outline(ctx: Context, uri: Uri): List<Triple<Int, String, Int>> =
        // PDFium first: it reads the contents in its own memory (PDFBox ran big books like Harrison's out of memory)
        (if (Pdfium.ok) runCatching { Pdfium.Doc(ctx, uri).use { it.outline() } }.getOrNull() else null) ?: outlineBox(ctx, uri)

    private fun outlineBox(ctx: Context, uri: Uri): List<Triple<Int, String, Int>> = runCatching {
        PdfBox.shared(ctx, uri) { doc ->
            val out = ArrayList<Triple<Int, String, Int>>()
            fun walk(node: PDOutlineNode, depth: Int) {
                node.children().forEach { item ->
                    val pg = runCatching { item.findDestinationPage(doc)?.let { doc.pages.indexOf(it) + 1 } }.getOrNull()
                    if (pg != null && pg > 0) out += Triple(pg, (item.title ?: "").trim(), depth)
                    if (depth < 2) walk(item, depth + 1)
                }
            }
            doc.documentCatalog.documentOutline?.let { walk(it, 0) }
            out
        }
    }.getOrDefault(emptyList())

    /** Lines printed noticeably larger than the body text: likely chapter / section titles. */
    fun headingCandidates(ctx: Context, uri: Uri, progress: (String) -> Unit): List<Triple<Int, String, Float>> =
        (if (Pdfium.ok) runCatching { headingsPdfium(ctx, uri, progress) }.getOrNull() else null) ?: headingsBox(ctx, uri, progress)

    /** Same as below with PDFium: works on books of any size. */
    private fun headingsPdfium(ctx: Context, uri: Uri, progress: (String) -> Unit): List<Triple<Int, String, Float>> = Pdfium.Doc(ctx, uri).use { d ->
        val lines = ArrayList<Triple<Int, String, Float>>()
        for (i in 0 until d.pages) {
            d.lines(i).forEach { (size, t) -> if (t.length in 3..90 && t.any { it.isLetter() }) lines += Triple(i + 1, t, size) }
            if (i % 50 == 0) progress("Looking for headings… page ${i + 1} of ${d.pages}")
        }
        if (lines.isEmpty()) return@use emptyList()
        val body = lines.map { it.third }.sorted()[lines.size / 2]
        lines.filter { it.third >= body * 1.3f }.groupBy { it.first }
            .flatMap { (_, l) -> l.sortedByDescending { it.third }.take(2) }.sortedBy { it.first }
    }

    private fun headingsBox(ctx: Context, uri: Uri, progress: (String) -> Unit): List<Triple<Int, String, Float>> = PdfBox.shared(ctx, uri) { doc ->
        val lines = ArrayList<Triple<Int, String, Float>>()
        val st = object : PDFTextStripper() {
            override fun writeString(text: String, pos: MutableList<TextPosition>) {
                if (pos.isEmpty()) return
                val t = text.trim()
                if (t.length in 3..90 && t.any { it.isLetter() }) lines += Triple(currentPageNo, t, pos.maxOf { it.fontSizeInPt })
            }
        }
        val n = doc.numberOfPages
        var p = 1
        while (p <= n) {
            st.startPage = p; st.endPage = minOf(n, p + 49); st.getText(doc)
            progress("Looking for headings… page ${minOf(n, p + 49)} of $n")
            p += 50
        }
        if (lines.isEmpty()) return@shared emptyList()
        val body = lines.map { it.third }.sorted()[lines.size / 2]
        lines.filter { it.third >= body * 1.3f }.groupBy { it.first }
            .flatMap { (_, l) -> l.sortedByDescending { it.third }.take(2) }.sortedBy { it.first }
    }

    /**
     * Writes a PDF: the whole book or only [pages] (1-based, in order), optionally with your drawings,
     * highlights and notes built in.
     */
    fun export(ctx: Context, src: Uri, out: Uri, pages: List<Int>?, annots: List<Annot>, phase: (String) -> Unit = {}) {
        phase("Opening the book…")
        PdfBox.open(ctx, src).use { opened -> val doc = opened.doc
            val keep = pages ?: (1..doc.numberOfPages).toList()
            // new pages are kept in a temporary file, not in memory
            val target = if (pages == null) doc else PDDocument(MemoryUsageSetting.setupTempFileOnly()).also { t ->
                keep.forEachIndexed { i, p -> t.importPage(doc.getPage(p - 1)); if (i % 50 == 0) phase("Copying pages… ${i + 1}/${keep.size}") }
            }
            phase("Adding your notes…")
            try {
                keep.forEachIndexed { idx, pageNo ->
                    val list = annots.filter { it.page == pageNo && it.type != "texthl" }
                    if (list.isEmpty()) return@forEachIndexed
                    val pg = target.getPage(idx)
                    val box = pg.cropBox
                    fun x(f: Float) = box.lowerLeftX + f * box.width
                    fun y(f: Float) = box.upperRightY - f * box.height
                    PDPageContentStream(target, pg, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        list.forEach { a ->
                            val c = a.color
                            val rgb = floatArrayOf(((c shr 16) and 255) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f)
                            when (a.type) {
                                "ink" -> Ink.decode(a.data)?.let { st ->
                                    if (st.pts.size < 2) return@let
                                    cs.saveGraphicsState()
                                    if (st.tool == "hl") cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { strokingAlphaConstant = 0.35f })
                                    cs.setStrokingColor(rgb[0], rgb[1], rgb[2])
                                    cs.setLineWidth(st.width * box.width)
                                    cs.setLineCapStyle(1); cs.setLineJoinStyle(1)
                                    cs.moveTo(x(st.pts[0].x), y(st.pts[0].y))
                                    st.pts.drop(1).forEach { cs.lineTo(x(it.x), y(it.y)) }
                                    cs.stroke()
                                    cs.restoreGraphicsState()
                                }
                                "rect", "hl" -> Ink.boxes(a).takeIf { it.isNotEmpty() }?.let { bs ->
                                    cs.saveGraphicsState()
                                    cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.35f })
                                    cs.setNonStrokingColor(rgb[0], rgb[1], rgb[2])
                                    bs.forEach { r -> cs.addRect(x(r.left), y(r.bottom), r.width() * box.width, r.height() * box.height) }
                                    cs.fill()
                                    cs.restoreGraphicsState()
                                    val r = bs.first()
                                    if (a.note.isNotBlank()) pg.annotations.add(PDAnnotationText().apply {
                                        contents = a.note
                                        rectangle = PDRectangle(x(r.right), y(r.top) - 20f, 20f, 20f)
                                    })
                                }
                            }
                        }
                    }
                }
                phase("Saving ${keep.size} pages… (the longest step)")
                ctx.contentResolver.openOutputStream(out)!!.use { target.save(it) }
            } finally { if (target !== doc) target.close() }
        }
    }
}
