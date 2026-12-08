package aipdf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.util.zip.ZipFile
import javax.imageio.ImageIO

/** Pictures decoded from books (kept while they fit in about 48 MB). */
private object Pictures {
    private val cache = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        var bytes = 0L
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ImageBitmap>): Boolean {
            if (bytes <= 48L shl 20) return false
            bytes -= e.value.width.toLong() * e.value.height * 4; return true
        }
    }
    @Synchronized fun get(k: String) = cache[k]
    @Synchronized fun put(k: String, v: ImageBitmap) { cache[k] = v; cache.bytes += v.width.toLong() * v.height * 4 }

    fun load(zip: ZipFile, key: String, maxW: Int): ImageBitmap? = runCatching {
        val bytes = synchronized(zip) { zip.getEntry(key)?.let { e -> zip.getInputStream(e).use { it.readBytes() } } } ?: return null
        var img = ImageIO.read(ByteArrayInputStream(bytes)) ?: return null
        if (img.width > maxW) {
            val h = (img.height * maxW.toDouble() / img.width).toInt().coerceAtLeast(1)
            val small = java.awt.image.BufferedImage(maxW, h, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            small.createGraphics().apply {
                setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                drawImage(img, 0, 0, maxW, h, null); dispose()
            }
            img = small
        }
        img.toComposeImageBitmap()
    }.getOrNull()
}

/** The section's text with the book's formatting (and search marks) as Compose styles. */
fun richText(sec: RichSection, page: Int, terms: List<String>, mark: Color, highlights: List<IntRange> = emptyList()): AnnotatedString = buildAnnotatedString {
    append(sec.text)
    val n = sec.text.length
    fun style(s: SpanStyle, a: Int, b: Int) { val x = a.coerceIn(0, n); val y = b.coerceIn(0, n); if (y > x) addStyle(s, x, y) }
    sec.styles.forEach { st ->
        style(SpanStyle(
            fontWeight = if (st.bold) FontWeight.Bold else null,
            fontStyle = if (st.italic) FontStyle.Italic else null,
            textDecoration = when { st.underline && st.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                st.underline -> TextDecoration.Underline; st.strike -> TextDecoration.LineThrough; else -> null },
            color = st.color?.let { Color(RichColors.readable(it, page)) } ?: Color.Unspecified,
            background = st.back?.let { Color(if (RichColors.lum(page) < 0.4) (it and 0x00FFFFFF) or 0x66000000 else it) } ?: Color.Unspecified,
            baselineShift = when (st.script) { 1 -> BaselineShift.Superscript; -1 -> BaselineShift.Subscript; else -> null },
            fontSize = if (st.script != 0) 0.75.em else if (st.size != 1f) st.size.em else androidx.compose.ui.unit.TextUnit.Unspecified,
            fontFamily = if (st.mono) FontFamily.Monospace else null,
        ), st.start, st.end)
    }
    fun heading(p: RichBlock.Para) {
        if (p.heading > 0 && p.end > p.start) style(SpanStyle(fontWeight = FontWeight.Bold,
            fontSize = when (p.heading) { 1 -> 1.45.em; 2 -> 1.28.em; 3 -> 1.14.em; else -> 1.05.em }), p.start, p.end)
        p.back?.let { if (p.end > p.start) style(SpanStyle(background = Color(RichColors.shade(it, page))), p.start, p.end) }
    }
    sec.blocks.forEach { b ->
        when (b) {
            is RichBlock.Para -> heading(b)
            is RichBlock.Table -> b.rows.forEach { r -> r.cells.forEach { c -> c.paras.forEach(::heading) } }
        }
    }
    // your highlights, then search words
    highlights.forEach { r -> style(SpanStyle(background = Color(0x77FFD600)), r.first, r.last + 1) }
    if (terms.isNotEmpty()) Regex("[A-Za-z0-9]+").findAll(sec.text).forEach { w ->
        if (terms.any { TextUtil.matches(w.value, it) }) style(SpanStyle(background = mark), w.range.first, w.range.last + 1)
    }
}

/** The same text with the book's colours re-adjusted for a shaded table cell. */
private fun recolor(t: AnnotatedString, bg: Int): AnnotatedString = buildAnnotatedString {
    append(t.text)
    t.spanStyles.forEach { r ->
        val c = r.item.color
        addStyle(if (c != Color.Unspecified) r.item.copy(color = Color(RichColors.readable(c.toArgb(), bg))) else r.item, r.start, r.end)
    }
}

/**
 * A stretch of text that can be selected and copied. [base] is where it starts in the section
 * (for highlights); [onSelect] gets the selection in section positions.
 */
@Composable
private fun Selectable(text: AnnotatedString, base: Int, color: Color, size: Float, paras: List<Triple<Int, Int, RichBlock.Para>>,
                       onSelect: (Int, Int) -> Unit, modifier: Modifier = Modifier) {
    // paragraph layout (alignment, indent) for each paragraph in this stretch
    val styled = remember(text, paras) {
        buildAnnotatedString {
            append(text)
            text.spanStyles.forEach { addStyle(it.item, it.start, it.end) }
            paras.forEach { (a, b, p) ->
                val x = (a - base).coerceIn(0, text.length); val y = (b - base + 1).coerceIn(0, text.length)
                if (y > x) addStyle(ParagraphStyle(
                    textAlign = when (p.align) { 'c' -> TextAlign.Center; 'r' -> TextAlign.End; 'j' -> TextAlign.Justify; else -> TextAlign.Start },
                    textIndent = if (p.level > 0 && p.marker.isEmpty()) TextIndent((22 * p.level).sp, (22 * p.level).sp) else null), x, y)
            }
        }
    }
    var value by remember(styled) { mutableStateOf(TextFieldValue(styled)) }
    BasicTextField(value, { v ->
        value = v.copy(annotatedString = styled)
        if (!v.selection.collapsed) onSelect(base + v.selection.min, base + v.selection.max)
    }, modifier, readOnly = true, textStyle = TextStyle(color = color, fontSize = size.sp, lineHeight = (size * 1.55f).sp))
}

/** Every cell gets its column's width and the row's full height (for shading and lines). */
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

@Composable
private fun Picture(img: RichImage, zip: ZipFile, maxW: Int) {
    val key = img.key + "@" + maxW
    val bmp by produceState(Pictures.get(key), key) {
        if (value == null) value = withContext(Dispatchers.IO) { Pictures.load(zip, img.key, maxW)?.also { Pictures.put(key, it) } }
    }
    var full by remember { mutableStateOf(false) }
    val ratio = bmp?.let { it.height.toFloat() / it.width } ?: img.ratio.takeIf { it > 0f } ?: 0.6f
    val natural = if (img.widthPt > 0) (img.widthPt * 1.33f).dp else Dp.Unspecified
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.then(if (natural != Dp.Unspecified) Modifier.widthIn(max = natural) else Modifier).fillMaxWidth()
            .aspectRatio(1f / ratio.coerceIn(0.05f, 20f)).clickable(enabled = bmp != null) { full = true }) {
            bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                ?: Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)))
        }
    }
    if (full) Dialog({ full = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        val big by produceState<ImageBitmap?>(null, img.key) { value = withContext(Dispatchers.IO) { Pictures.load(zip, img.key, 2400) } }
        Box(Modifier.fillMaxSize().background(Color.Black).clickable { full = false }) {
            (big ?: bmp)?.let { Image(it, null, Modifier.fillMaxSize().padding(24.dp), contentScale = ContentScale.Fit) }
        }
    }
}

/**
 * A Word or EPUB section laid out like the book: headings, lists, tables and pictures.
 * [onSelect] gets selections as positions in the section's text.
 */
@Composable
fun RichSectionView(sec: RichSection, text: AnnotatedString, page: Int, fg: Int, zip: ZipFile?, width: Dp,
                    onSelect: (Int, Int) -> Unit = { _, _ -> }) {
    val line = Color(RichColors.mix(page, RichColors.ink(page), 0.3f))
    val maxPx = (width.value * 1.5f).toInt().coerceAtLeast(400)
    Column(Modifier.width(width).background(Color(page)).padding(horizontal = 20.dp, vertical = 14.dp)) {
        sec.blocks.forEach { bl ->
            when (bl) {
                is RichBlock.Para -> {
                    if (bl.end > bl.start) ParaView(bl, text, fg, 16f, onSelect)
                    else if (bl.images.isEmpty()) Spacer(Modifier.height(8.dp))
                    if (zip != null) bl.images.forEach { im -> Picture(im, zip, maxPx) }
                }
                is RichBlock.Table -> RichTable(bl, text, page, fg, zip, line, maxPx, onSelect)
            }
        }
    }
}

/** One paragraph: its bullet or number, indent, alignment and spacing. */
@Composable
private fun ParaView(p: RichBlock.Para, text: AnnotatedString, fg: Int, fs: Float, onSelect: (Int, Int) -> Unit) {
    val indent = if (p.marker.isNotEmpty()) 22 * (p.level - 1).coerceAtLeast(0) else 22 * p.level
    Row(Modifier.fillMaxWidth().padding(start = indent.dp, top = if (p.heading > 0) 14.dp else 3.dp, bottom = if (p.heading > 0) 4.dp else 3.dp)
        .then(if (p.quote) Modifier.drawBehind { drawRect(Color(RichColors.mix(fg, 0xFF808080.toInt(), 0.5f)), Offset(0f, 0f), Size(3f, size.height)) }.padding(start = 10.dp) else Modifier)) {
        if (p.marker.isNotEmpty()) androidx.compose.material3.Text(p.marker, Modifier.widthIn(min = 26.dp).padding(end = 6.dp), color = Color(fg),
            fontSize = fs.sp, lineHeight = (fs * 1.55f).sp)
        Selectable(text.subSequence(p.start, p.end), p.start, Color(fg), fs, listOf(Triple(p.start, p.end, p.copyNoIndent())), onSelect, Modifier.weight(1f))
    }
}

/** The paragraph without its indent (the row already indents it). */
private fun RichBlock.Para.copyNoIndent() = RichBlock.Para(start, end, heading, marker, 0, align, back, quote, images)

@Composable
private fun RichTable(t: RichBlock.Table, text: AnnotatedString, page: Int, fg: Int, zip: ZipFile?, line: Color, maxPx: Int,
                      onSelect: (Int, Int) -> Unit) {
    val cols = t.rows.maxOfOrNull { r -> r.cells.sumOf { it.span } } ?: 1
    val weights = if (t.widths.size == cols) t.widths else List(cols) { 1f / cols }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        val minW = (cols * 120).dp
        val wide = minW > maxWidth
        Column(Modifier.then(if (wide) Modifier.horizontalScroll(rememberScrollState()) else Modifier).width(if (wide) minW else maxWidth)
            .drawBehind { drawRect(line, style = Stroke(1.5f)) }) {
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
                        Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                            c.paras.forEach { p ->
                                if (p.end > p.start) {
                                    val sub = text.subSequence(p.start, p.end)
                                    Row(Modifier.padding(vertical = 1.dp)) {
                                        if (p.marker.isNotEmpty()) androidx.compose.material3.Text(p.marker + " ", color = Color(if (shades[i] != null) RichColors.ink(bg) else fg), fontSize = 14.sp)
                                        Selectable(if (shades[i] != null) recolor(sub, bg) else sub, p.start, Color(if (shades[i] != null) RichColors.ink(bg) else fg), 14.5f,
                                            listOf(Triple(p.start, p.end, p.copyNoIndent())), onSelect, Modifier.weight(1f))
                                    }
                                }
                                if (zip != null) p.images.forEach { im -> Picture(im, zip, maxPx / 2) }
                            }
                        }
                    }
                }
            }
        }
    }
}
