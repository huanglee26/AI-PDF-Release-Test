package com.makitian.aipdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AlignmentSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.TextView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** Reads single files (pictures) from a Word or EPUB book without unpacking it. */
class BookZip(private val ctx: Context, private val uri: Uri) : Closeable {
    private var pfd: ParcelFileDescriptor? = null
    private var zip: ZipFile? = null
    private var tried = false

    @Synchronized fun bytes(name: String): ByteArray? {
        if (!tried) {
            tried = true
            runCatching {
                pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
                zip = ZipFile(File("/proc/self/fd/${pfd!!.fd}"))
            }
        }
        zip?.let { z -> return runCatching { z.getEntry(name)?.let { e -> z.getInputStream(e).use { it.readBytes() } } }.getOrNull() }
        // fallback: read through the file until the entry is found
        return runCatching {
            ZipInputStream(ctx.contentResolver.openInputStream(uri)!!.buffered()).use { z ->
                while (true) { val e = z.nextEntry ?: break; if (e.name == name) return z.readBytes() }
                null
            }
        }.getOrNull()
    }

    @Synchronized override fun close() { runCatching { zip?.close() }; runCatching { pfd?.close() }; zip = null; pfd = null }
}

/** A text colour from the book (kept so it can be re-adjusted for a table cell's shading). */
class BookColorSpan(val original: Int, shown: Int) : ForegroundColorSpan(shown)

/** Bullet or number before a list item, with the item's lines indented after it. */
private class MarkerSpan(private val marker: String, private val indent: Int, private val gap: Int) : LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean) = indent + gap
    override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
                                   text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?) {
        if (!first || (text as? Spanned)?.getSpanStart(this) != start) return
        val style = p.style; p.style = Paint.Style.FILL
        c.drawText(marker, (x + dir * indent).toFloat(), baseline.toFloat(), p)
        p.style = style
    }
}

/** Space after a paragraph (and before a heading). */
private class GapSpan(private val before: Int, private val after: Int) : LineHeightSpan {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        val sp = text as? Spanned ?: return
        if (before > 0 && start == sp.getSpanStart(this)) { fm.ascent -= before; fm.top -= before }
        if (after > 0 && end >= sp.getSpanEnd(this)) { fm.descent += after; fm.bottom += after }
    }
}

/** A thin bar to the left of quoted text. */
private class QuoteBar(private val color: Int, private val indent: Int) : LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean) = indent
    override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
                                   text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?) {
        val old = p.color; val st = p.style
        p.color = color; p.style = Paint.Style.FILL
        c.drawRect(x.toFloat() + dir * 2f, top.toFloat(), x.toFloat() + dir * 8f, bottom.toFloat(), p)
        p.color = old; p.style = st
    }
}

object RichSpans {
    /** Adds the book's formatting to [sb] (the section's text): character styles, headings, lists, alignment. */
    fun apply(sec: RichSection, sb: SpannableStringBuilder, page: Int, textPx: Float, density: Float) {
        val n = sb.length
        fun span(o: Any, s: Int, e: Int) { val a = s.coerceIn(0, n); val b = e.coerceIn(0, n); if (b > a) sb.setSpan(o, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        sec.styles.forEach { st ->
            when {
                st.bold && st.italic -> span(StyleSpan(Typeface.BOLD_ITALIC), st.start, st.end)
                st.bold -> span(StyleSpan(Typeface.BOLD), st.start, st.end)
                st.italic -> span(StyleSpan(Typeface.ITALIC), st.start, st.end)
            }
            if (st.underline) span(UnderlineSpan(), st.start, st.end)
            if (st.strike) span(StrikethroughSpan(), st.start, st.end)
            st.color?.let { span(BookColorSpan(it, RichColors.readable(it, page)), st.start, st.end) }
            st.back?.let { span(BackgroundColorSpan(if (RichColors.lum(page) < 0.4) (it and 0x00FFFFFF) or 0x66000000 else it), st.start, st.end) }
            if (st.script == 1) { span(SuperscriptSpan(), st.start, st.end); span(RelativeSizeSpan(0.75f), st.start, st.end) }
            if (st.script == -1) { span(SubscriptSpan(), st.start, st.end); span(RelativeSizeSpan(0.75f), st.start, st.end) }
            if (st.size != 1f) span(RelativeSizeSpan(st.size), st.start, st.end)
            if (st.mono) span(TypefaceSpan("monospace"), st.start, st.end)
        }
        val step = (22 * density).toInt()
        val gap = (textPx * 0.45f).toInt()
        fun para(p: RichBlock.Para) {
            if (p.end <= p.start) return
            val e = minOf(n, p.end + 1)   // with its line end, so the paragraph's spans cover whole lines
            if (p.heading > 0) {
                span(RelativeSizeSpan(when (p.heading) { 1 -> 1.45f; 2 -> 1.28f; 3 -> 1.14f; else -> 1.05f }), p.start, p.end)
                span(StyleSpan(Typeface.BOLD), p.start, p.end)
            }
            if (p.marker.isNotEmpty()) {
                val w = (textPx * (0.35f + 0.6f * p.marker.length.coerceAtMost(5))).toInt()
                span(MarkerSpan(p.marker, step * (p.level - 1).coerceAtLeast(0) + (6 * density).toInt(), w), p.start, e)
            } else if (p.quote) span(QuoteBar(RichColors.mix(page, RichColors.ink(page), 0.35f), step * p.level.coerceAtLeast(1)), p.start, e)
            else if (p.level > 0) span(LeadingMarginSpan.Standard(step * p.level), p.start, e)
            when (p.align) {
                'c' -> span(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), p.start, e)
                'r' -> span(AlignmentSpan.Standard(Layout.Alignment.ALIGN_OPPOSITE), p.start, e)
            }
            p.back?.let { span(BackgroundColorSpan(RichColors.shade(it, page)), p.start, p.end) }
            span(GapSpan(if (p.heading > 0) gap else 0, if (p.heading > 0) gap / 2 else gap / 2), p.start, e)
        }
        sec.blocks.forEach { b ->
            when (b) {
                is RichBlock.Para -> para(b)
                is RichBlock.Table -> b.rows.forEach { r -> r.cells.forEach { c -> c.paras.forEach { p -> para(p) } } }
            }
        }
    }

    /** The same text with the book's colours re-adjusted for a different background (a shaded table cell). */
    fun recolor(t: CharSequence, bg: Int): CharSequence {
        val sp = t as? Spanned ?: return t
        val out = SpannableStringBuilder(sp)
        out.getSpans(0, out.length, BookColorSpan::class.java).forEach { s ->
            val a = out.getSpanStart(s); val b = out.getSpanEnd(s)
            out.removeSpan(s); out.setSpan(BookColorSpan(s.original, RichColors.readable(s.original, bg)), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }
}

/** Where a saved text highlight is now: its stored range, or (if the text moved) where its words are found. */
fun highlightRange(a: Annot, text: CharSequence): IntRange? {
    val r = Ink.range(a.data) ?: return null
    val t = a.text
    if (r.last < text.length && (t.isBlank() || text.subSequence(r.first, r.last + 1).toString() == t)) return r
    if (t.isBlank()) return null
    val i = text.indexOf(t)
    return if (i >= 0) i until i + t.length else null
}

private val bitmaps = object : android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }

private fun decode(bytes: ByteArray, maxW: Int): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    if (o.outWidth <= 0) return null
    var sample = 1
    while (o.outWidth / (sample * 2) >= maxW) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** One picture from the book; tap to see it full screen. */
@Composable
fun RichImageView(img: RichImage, zip: BookZip, maxWidthPx: Int) {
    val key = img.key + "@" + maxWidthPx
    val bmp by produceState(bitmaps.get(key), key) {
        if (value == null) value = withContext(Dispatchers.IO) { zip.bytes(img.key)?.let { decode(it, maxWidthPx) }?.also { bitmaps.put(key, it) } }
    }
    var full by remember { mutableStateOf(false) }
    val ratio = bmp?.let { it.height.toFloat() / it.width } ?: img.ratio.takeIf { it > 0f } ?: 0.6f
    val natural = if (img.widthPt > 0) (img.widthPt * 1.4f).dp else Dp.Unspecified
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.then(if (natural != Dp.Unspecified) Modifier.widthIn(max = natural) else Modifier).fillMaxWidth()
            .aspectRatio(1f / ratio.coerceIn(0.05f, 20f)).clickable(enabled = bmp != null) { full = true }) {
            bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                ?: Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)))
        }
    }
    if (full) bmp?.let { b ->
        Dialog({ full = false }, DialogProperties(usePlatformDefaultWidth = false)) {
            var scale by remember { mutableFloatStateOf(1f) }
            var off by remember { mutableStateOf(Offset.Zero) }
            Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 6f); off = if (scale == 1f) Offset.Zero else off + pan }
            }) {
                // full resolution for zooming
                val big by produceState<Bitmap?>(null, img.key) { value = withContext(Dispatchers.IO) { zip.bytes(img.key)?.let { decode(it, 3000) } } }
                Image((big ?: b).asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = off.x, translationY = off.y),
                    contentScale = ContentScale.Fit)
                IconButton({ full = false }, Modifier.align(Alignment.TopEnd).statusBarsPadding()) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
            }
        }
    }
}

/**
 * A stretch of the section's text in a selectable TextView. [base] is where it starts in the section,
 * so highlights and notes are saved at the right place.
 */
@Composable
private fun TextRun(text: CharSequence, base: Int, fg: Int, textSp: Float, onHighlight: (Int, Int, Boolean) -> Unit, onAsk: (String) -> Unit,
                    padH: Int = 48, padV: Int = 6) {
    val callback = rememberUpdatedState(onHighlight)
    val ask = rememberUpdatedState(onAsk)
    val baseNow = rememberUpdatedState(base)
    AndroidView(factory = { c ->
        TextView(c).apply {
            setTextIsSelectable(true); setLineSpacing(0f, 1.25f)
            customSelectionActionModeCallback = object : ActionMode.Callback {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    menu.add(0, 1, 0, "Highlight"); menu.add(0, 2, 0, "Add note"); menu.add(0, 3, 0, "Ask AI"); return true
                }
                override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    if (item.itemId !in 1..3) return false
                    val s = minOf(selectionStart, selectionEnd); val e = maxOf(selectionStart, selectionEnd)
                    if (e > s) {
                        if (item.itemId == 3) ask.value(this@apply.text.subSequence(s, e).toString().take(600))
                        else callback.value(baseNow.value + s, baseNow.value + e, item.itemId == 2)
                    }
                    mode.finish(); return true
                }
                override fun onDestroyActionMode(mode: ActionMode) {}
            }
        }
    }, update = { it.text = text; it.setTextColor(fg); it.textSize = textSp; it.setPadding(padH, padV, padH, padV) }, modifier = Modifier.fillMaxWidth())
}

/** A row of table cells: every cell gets its column's width and the row's full height (for shading and lines). */
@Composable
private fun TableRow(fractions: List<Float>, shades: List<Int?>, line: Color, content: @Composable () -> Unit) {
    Layout(content, Modifier.fillMaxWidth().drawBehind {
        var x = 0f
        fractions.forEachIndexed { i, f ->
            val w = f * size.width
            shades.getOrNull(i)?.let { drawRect(Color(it), Offset(x, 0f), Size(w, size.height)) }
            if (i > 0) drawLine(line, Offset(x, 0f), Offset(x, size.height), 1f)
            x += w
        }
        drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1f)
    }) { ms, cs ->
        val total = cs.maxWidth
        val widths = fractions.map { (it * total).toInt() }
        val placeables = ms.mapIndexed { i, m -> val w = widths.getOrElse(i) { 0 }; m.measure(Constraints(minWidth = w, maxWidth = w)) }
        val h = placeables.maxOfOrNull { it.height } ?: 0
        layout(total, h) { var x = 0; placeables.forEachIndexed { i, p -> p.place(x, 0); x += widths.getOrElse(i) { 0 } } }
    }
}

/**
 * A Word or EPUB section shown as the book lays it out: headings, lists, tables and pictures.
 * [shown] is the section's text with its formatting, highlights and search marks already added.
 */
@Composable
fun RichSectionView(sec: RichSection, shown: Spanned, page: Int, fg: Int, textSp: Float, zip: BookZip,
                    onHighlight: (Int, Int, Boolean) -> Unit, onAsk: (String) -> Unit) {
    val density = LocalDensity.current
    val line = Color(RichColors.mix(page, RichColors.ink(page), 0.3f))
    BoxWithConstraints(Modifier.fillMaxWidth().background(Color(page)).padding(vertical = 10.dp)) {
        val maxPx = with(density) { maxWidth.roundToPx() }
        Column(Modifier.fillMaxWidth()) {
            // consecutive paragraphs without pictures share one text view (so a selection can span them)
            var runStart = -1; var runEnd = -1
            val items = ArrayList<@Composable () -> Unit>()
            fun flushRun() {
                if (runStart >= 0 && runEnd > runStart) {
                    val a = runStart; val b = runEnd
                    items += { TextRun(shown.subSequence(a, b), a, fg, textSp, onHighlight, onAsk) }
                }
                runStart = -1
            }
            sec.blocks.forEach { bl ->
                when (bl) {
                    is RichBlock.Para -> {
                        if (bl.end > bl.start) { if (runStart < 0) runStart = bl.start; runEnd = bl.end }
                        if (bl.images.isNotEmpty()) {
                            flushRun()
                            bl.images.forEach { im -> items += { Box(Modifier.padding(horizontal = 16.dp)) { RichImageView(im, zip, maxPx) } } }
                        }
                    }
                    is RichBlock.Table -> {
                        flushRun()
                        items += { RichTableView(bl, shown, page, fg, textSp, zip, line, maxPx, onHighlight, onAsk) }
                    }
                }
            }
            flushRun()
            items.forEach { it() }
        }
    }
}

@Composable
private fun RichTableView(t: RichBlock.Table, shown: Spanned, page: Int, fg: Int, textSp: Float, zip: BookZip, line: Color, maxPx: Int,
                          onHighlight: (Int, Int, Boolean) -> Unit, onAsk: (String) -> Unit) {
    val cols = t.rows.maxOfOrNull { r -> r.cells.sumOf { it.span } } ?: 1
    val weights = if (t.widths.size == cols) t.widths else List(cols) { 1f / cols }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        val minW = (cols * 104).dp
        val wide = minW > maxWidth
        val scroll = rememberScrollState()
        Column(Modifier.then(if (wide) Modifier.horizontalScroll(scroll) else Modifier).width(if (wide) minW else maxWidth)
            .drawBehind { drawRect(line, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f)) }) {
            t.rows.forEach { r ->
                var col = 0
                val fr = ArrayList<Float>(); val shades = ArrayList<Int?>()
                r.cells.forEach { c ->
                    fr += weights.subList(col.coerceAtMost(cols), (col + c.span).coerceAtMost(cols)).sum().takeIf { it > 0f } ?: (1f / cols)
                    shades += c.back?.let { RichColors.shade(it, page) }
                    col += c.span
                }
                val sum = fr.sum().takeIf { it > 0f } ?: 1f
                TableRow(fr.map { it / sum }, shades, line) {
                    r.cells.forEachIndexed { i, c ->
                        val bg = shades[i] ?: page
                        Column(Modifier.padding(vertical = 4.dp)) {
                            c.paras.forEach { p ->
                                if (p.end > p.start) {
                                    val txt = if (shades[i] != null) RichSpans.recolor(shown.subSequence(p.start, p.end), bg) else shown.subSequence(p.start, p.end)
                                    TextRun(txt, p.start, if (shades[i] != null) RichColors.ink(bg) else fg, textSp * 0.92f, onHighlight, onAsk, padH = 18, padV = 2)
                                }
                                p.images.forEach { im -> RichImageView(im, zip, maxPx / 2) }
                            }
                        }
                    }
                }
            }
        }
    }
}
