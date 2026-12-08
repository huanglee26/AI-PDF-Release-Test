package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs).
// The pen toolbar: tools, their options, toolbar settings, and the geometry for shapes, straight lines and the lasso.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class PenTool(val label: String, val icon: ImageVector, val hint: String) {
    PEN("Pen", Icons.Outlined.Draw, "Hold still at the end to tidy what you drew: a straight line, circle, rectangle, triangle or diamond."),
    HL("Highlighter", Icons.Outlined.BorderColor, "Turn on Straight to follow the lines of text."),
    AREA("Highlight text", Icons.Outlined.HighlightAlt, "Drag over text to highlight it and keep its words (you can add a note)."),
    ERASER("Eraser", Icons.Outlined.CleaningServices, "Rub over a mark to remove it."),
    SHAPE("Shapes", Icons.Outlined.Category, "Drag to draw the shape."),
    LASSO("Select", Icons.Outlined.Gesture, "Draw around marks to select them. Drag inside the frame to move them, drag its corner to resize; Copy and Delete are above the page."),
    MASK("Mask", Icons.Outlined.VisibilityOff, "Drag over text to cover it. Tap a cover to show what's under it; cover it again with another tap."),
    NOTE("Sticky note", Icons.Outlined.StickyNote2, "Tap the page where the note should go."),
}

enum class PenShape(val label: String) { LINE("Line"), ARROW("Arrow"), RECT("Rectangle"), OVAL("Circle"), DIAMOND("Diamond") }

/** The pen toolbar's choices, kept between sessions (one line of text). */
class PenState(saved: String?, private val save: (String) -> Unit) {
    private val m = (saved ?: "").split(';').mapNotNull { it.split('=', limit = 2).takeIf { p -> p.size == 2 }?.let { p -> p[0] to p[1] } }.toMap()
    var tool by mutableStateOf(m["tool"]?.let { t -> PenTool.entries.firstOrNull { it.name == t } } ?: PenTool.PEN)
    var penColor by mutableIntStateOf(m["pc"]?.toIntOrNull() ?: PEN_COLORS[2])
    var penSize by mutableIntStateOf(m["ps"]?.toIntOrNull() ?: 1)
    var hlColor by mutableIntStateOf(m["hc"]?.toIntOrNull() ?: HL_COLORS[0])
    var hlSize by mutableIntStateOf(m["hs"]?.toIntOrNull() ?: 1)
    var straightHl by mutableStateOf(m["sh"] == "1")
    var shape by mutableStateOf(m["sp"]?.let { s -> PenShape.entries.firstOrNull { it.name == s } } ?: PenShape.ARROW)
    var shapeColor by mutableIntStateOf(m["sc"]?.toIntOrNull() ?: PEN_COLORS[1])
    /** Where the toolbar sits: top, bottom, left or right. */
    var place by mutableStateOf(m["pl"] ?: "bottom")
    /** The tools shown, in order. */
    var tools by mutableStateOf(m["tl"]?.split(',')?.mapNotNull { t -> PenTool.entries.firstOrNull { it.name == t } }?.ifEmpty { null } ?: PenTool.entries.toList())
    /** Only the current tool's button shows (tap it to open the rest). */
    var collapsed by mutableStateOf(m["co"] == "1")
    /** The pen gets thicker the harder the S Pen presses. */
    var pressure by mutableStateOf(m["pp"] != "0")
    /** Up to 3 saved pens: colour and thickness. */
    var presets by mutableStateOf(m["pv"]?.split(',')?.mapNotNull { p -> p.split(':').takeIf { it.size == 2 }?.let { (c, z) ->
        c.toIntOrNull()?.let { cc -> z.toIntOrNull()?.let { cc to it } } } } ?: emptyList())
    /** Where a floating toolbar sits (0..1 across and down). */
    var fx by mutableFloatStateOf(m["fx"]?.toFloatOrNull() ?: 0.5f)
    var fy by mutableFloatStateOf(m["fy"]?.toFloatOrNull() ?: 0.9f)

    fun store() = save(listOf("tool" to tool.name, "pc" to penColor, "ps" to penSize, "hc" to hlColor, "hs" to hlSize, "sh" to (if (straightHl) 1 else 0),
        "sp" to shape.name, "sc" to shapeColor, "pl" to place, "tl" to tools.joinToString(",") { it.name }, "co" to (if (collapsed) 1 else 0),
        "pp" to (if (pressure) 1 else 0), "pv" to presets.joinToString(",") { "${it.first}:${it.second}" }, "fx" to fx, "fy" to fy)
        .joinToString(";") { "${it.first}=${it.second}" })

    /** Colour and width (relative to the page width) for the current tool. */
    val color get() = when (tool) { PenTool.HL -> hlColor; PenTool.SHAPE -> shapeColor; else -> penColor }
    val width get() = when (tool) { PenTool.HL -> HL_WIDTHS[hlSize.coerceIn(0, 2)]; else -> PEN_WIDTHS[penSize.coerceIn(0, 2)] }
    /** The stroke's kind as stored ("pen" draws solid, "hl" see-through). */
    val inkName get() = if (tool == PenTool.HL) "hl" else "pen"

    companion object {
        val PEN_COLORS = listOf(0xFF1E1E1E.toInt(), 0xFFD32F2F.toInt(), 0xFF1565C0.toInt(), 0xFF2E7D32.toInt(), 0xFF6A1B9A.toInt(), 0xFFFF6D00.toInt())
        val HL_COLORS = listOf(0xFFFFD600.toInt(), 0xFF76FF03.toInt(), 0xFFFF4081.toInt(), 0xFF40C4FF.toInt(), 0xFFFFAB40.toInt())
        val PEN_WIDTHS = listOf(0.0022f, 0.0035f, 0.0065f)
        val HL_WIDTHS = listOf(0.014f, 0.022f, 0.034f)
    }
}

/** Geometry for marks: points are relative to the page (0..1 across, 0..1 down). */
object PenGeometry {
    /** A shape from corner [a] to corner [b] as lines to draw (each a list of points). */
    fun shape(s: PenShape, a: Offset, b: Offset): List<Offset> = when (s) {
        PenShape.LINE -> listOf(a, b)
        PenShape.ARROW -> {
            val ang = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
            val len = (hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) * 0.25).coerceIn(0.012, 0.05)
            fun head(d: Double) = Offset((b.x - len * cos(ang + d)).toFloat(), (b.y - len * sin(ang + d)).toFloat())
            listOf(a, b, head(0.45), b, head(-0.45))
        }
        PenShape.RECT -> listOf(a, Offset(b.x, a.y), b, Offset(a.x, b.y), a)
        PenShape.DIAMOND -> {
            val cx = (a.x + b.x) / 2; val cy = (a.y + b.y) / 2
            listOf(Offset(cx, a.y), Offset(b.x, cy), Offset(cx, b.y), Offset(a.x, cy), Offset(cx, a.y))
        }
        PenShape.OVAL -> {
            val cx = (a.x + b.x) / 2; val cy = (a.y + b.y) / 2; val rx = kotlin.math.abs(b.x - a.x) / 2; val ry = kotlin.math.abs(b.y - a.y) / 2
            List(49) { i -> val t = i * Math.PI * 2 / 48; Offset((cx + rx * cos(t)).toFloat(), (cy + ry * sin(t)).toFloat()) }
        }
    }

    /** A highlighter stroke made level (it follows a line of text). */
    fun straighten(pts: List<Offset>): List<Offset> {
        if (pts.size < 2) return pts
        val y = pts.map { it.y }.average().toFloat()
        return listOf(Offset(pts.minOf { it.x }, y), Offset(pts.maxOf { it.x }, y))
    }

    /** True if [p] is inside the lasso (a closed path). */
    fun inside(poly: List<Offset>, p: Offset): Boolean {
        var c = false; var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[i]; val b = poly[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y + 1e-9f) + a.x) c = !c
            j = i
        }
        return c
    }

    /** A point moved and resized: scaled by [s] around [origin], then shifted by [d]. */
    fun transform(p: Offset, origin: Offset, s: Float, d: Offset) = Offset(origin.x + (p.x - origin.x) * s + d.x, origin.y + (p.y - origin.y) * s + d.y)

    /** Douglas–Peucker: the few points that keep a line's shape. */
    private fun simplify(pts: List<Offset>, eps: Float): List<Offset> {
        if (pts.size < 3) return pts
        val a = pts.first(); val b = pts.last()
        var far = -1f; var at = 0
        for (i in 1 until pts.lastIndex) {
            val p = pts[i]
            val d = if (a == b) (p - a).getDistance() else kotlin.math.abs((b.x - a.x) * (a.y - p.y) - (a.x - p.x) * (b.y - a.y)) / (b - a).getDistance()
            if (d > far) { far = d; at = i }
        }
        return if (far > eps) simplify(pts.subList(0, at + 1), eps).dropLast(1) + simplify(pts.subList(at, pts.size), eps) else listOf(a, b)
    }

    /**
     * A rough drawing made neat (the pen held still at the end): an open stroke becomes a straight line; a closed one
     * becomes a triangle, rectangle, diamond or circle, whichever it is closest to.
     */
    fun snap(pts: List<Offset>): List<Offset> {
        if (pts.size < 3) return pts
        val b = bounds(pts)
        val diag = kotlin.math.hypot(b.width.toDouble(), b.height.toDouble()).toFloat().coerceAtLeast(1e-4f)
        val closed = (pts.last() - pts.first()).getDistance() < diag * 0.25f && pts.size >= 8
        if (!closed) return listOf(pts.first(), pts.last())
        // corners: simplify the closed loop (from its farthest point, so no corner is lost at the seam)
        val start = pts.indices.maxByOrNull { (pts[it] - pts[0]).getDistance() } ?: 0
        val loop = pts.subList(start, pts.size) + pts.subList(0, start + 1)
        var corners = simplify(loop, diag * 0.07f).dropLast(1)
        // merge corners that are almost on the same spot
        corners = corners.fold(ArrayList<Offset>()) { acc, p -> if (acc.isEmpty() || (p - acc.last()).getDistance() > diag * 0.12f) acc += p; acc }
        if (corners.size > 2 && (corners.first() - corners.last()).getDistance() < diag * 0.12f) corners = corners.dropLast(1)
        // how round is it: distance from the middle, compared with an ellipse that fills the bounds
        val cx = b.center.x; val cy = b.center.y; val rx = (b.width / 2).coerceAtLeast(1e-4f); val ry = (b.height / 2).coerceAtLeast(1e-4f)
        val dev = pts.map { p -> val dx = (p.x - cx) / rx; val dy = (p.y - cy) / ry; kotlin.math.abs(kotlin.math.sqrt(dx * dx + dy * dy) - 1f) }.average()
        return when {
            corners.size == 3 -> corners + corners.first()
            corners.size == 4 && dev > 0.12 -> {
                // corners near the middles of the sides: a diamond; otherwise a rectangle
                val mids = listOf(Offset(cx, b.top), Offset(b.right, cy), Offset(cx, b.bottom), Offset(b.left, cy))
                val diamond = corners.all { c -> mids.any { (it - c).getDistance() < diag * 0.15f } }
                if (diamond) PenShape.DIAMOND.let { shape(it, b.topLeft, b.bottomRight) } else shape(PenShape.RECT, b.topLeft, b.bottomRight)
            }
            else -> shape(PenShape.OVAL, b.topLeft, b.bottomRight)
        }
    }

    fun bounds(pts: List<Offset>): Rect = Rect(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
}

@Composable
private fun Swatch(c: Int, on: Boolean, pick: () -> Unit) {
    Box(Modifier.size(26.dp).clip(CircleShape).background(Color(c))
        .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape).clickable(onClick = pick))
}

@Composable
private fun Sizes(sel: Int, color: Int, pick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(6, 10, 16).forEachIndexed { i, d ->
            Box(Modifier.size(32.dp).clip(CircleShape).border(if (sel == i) 2.dp else 0.dp, MaterialTheme.colorScheme.primary, CircleShape)
                .clickable { pick(i) }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(d.dp).clip(CircleShape).background(Color(color)))
            }
        }
    }
}

/** The options of one tool (opened by tapping the tool again). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolOptions(st: PenState, t: PenTool, onClearPage: () -> Unit, onMasks: (Boolean) -> Unit, close: () -> Unit) {
    Column(Modifier.padding(14.dp).widthIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t.label, fontWeight = FontWeight.SemiBold)
        when (t) {
            PenTool.PEN -> {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { PenState.PEN_COLORS.forEach { c -> Swatch(c, st.penColor == c) { st.penColor = c; st.store() } } }
                Sizes(st.penSize, st.penColor) { st.penSize = it; st.store() }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Pressure (S Pen)", Modifier.weight(1f)); Switch(st.pressure, { st.pressure = it; st.store() })
                }
                Text("Saved pens", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    st.presets.forEachIndexed { i, (c, z) ->
                        val on = st.penColor == c && st.penSize == z
                        Box(Modifier.size(36.dp).clip(CircleShape).border(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                            .clickable { st.penColor = c; st.penSize = z; st.store() }, contentAlignment = Alignment.Center) {
                            Box(Modifier.size(listOf(8, 12, 18)[z.coerceIn(0, 2)].dp).clip(CircleShape).background(Color(c)))
                        }
                    }
                    TextButton({
                        val cur = st.penColor to st.penSize
                        st.presets = (st.presets.filter { it != cur } + cur).takeLast(3); st.store()
                    }) { Text("Save this pen") }
                }
            }
            PenTool.HL -> {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { PenState.HL_COLORS.forEach { c -> Swatch(c, st.hlColor == c) { st.hlColor = c; st.store() } } }
                Sizes(st.hlSize, st.hlColor) { st.hlSize = it; st.store() }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Straight", Modifier.weight(1f)); Switch(st.straightHl, { st.straightHl = it; st.store() })
                }
            }
            PenTool.SHAPE -> {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { PenShape.entries.forEach { s -> FilterChip(st.shape == s, { st.shape = s; st.store() }, { Text(s.label) }) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { PenState.PEN_COLORS.forEach { c -> Swatch(c, st.shapeColor == c) { st.shapeColor = c; st.store() } } }
                Sizes(st.penSize, st.shapeColor) { st.penSize = it; st.store() }
            }
            PenTool.ERASER -> OutlinedButton({ onClearPage(); close() }) { Text("Clear this page") }
            PenTool.MASK -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ onMasks(true); close() }) { Text("Show all") }
                OutlinedButton({ onMasks(false); close() }) { Text("Hide all") }
            }
            else -> {}
        }
        Text(t.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The pen toolbar. Tap a tool to use it; tap it again for its options. [vertical] for a toolbar on the left or right.
 * Undo, Redo, toolbar settings and Done are at the end.
 */
@Composable
fun PenBar(st: PenState, vertical: Boolean, canUndo: Boolean, canRedo: Boolean, onUndo: () -> Unit, onRedo: () -> Unit,
           onClearPage: () -> Unit, onMasks: (Boolean) -> Unit, onDone: () -> Unit, floating: Boolean = false, only: List<PenTool>? = null) {
    var options by remember { mutableStateOf<PenTool?>(null) }
    var settings by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(!st.collapsed) }
    // a notebook offers only some tools; if the current one isn't among them, the pen is used
    LaunchedEffect(only) { if (only != null && st.tool !in only) st.tool = PenTool.PEN }
    val all = only ?: st.tools.ifEmpty { listOf(PenTool.PEN) }
    val shown = if (st.collapsed && !open) listOf(st.tool) else all
    val items: @Composable () -> Unit = {
        shown.forEach { t ->
            Box {
                val on = st.tool == t
                Surface(onClick = {
                    if (st.collapsed && !open) open = true
                    else if (on) options = t else { st.tool = t; st.store() }
                }, shape = RoundedCornerShape(12.dp), color = if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent) {
                    Box(Modifier.padding(8.dp), contentAlignment = Alignment.Center) {
                        Icon(t.icon, t.label, Modifier.size(24.dp), tint = if (on) when (t) {
                            PenTool.PEN, PenTool.HL, PenTool.SHAPE -> Color(st.color).takeIf { it != Color(0xFF1E1E1E) } ?: MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.primary
                        } else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                DropdownMenu(options == t, { options = null }) { ToolOptions(st, t, onClearPage, onMasks) { options = null } }
            }
        }
        if (st.collapsed && open) IconButton({ open = false }) { Icon(Icons.Outlined.UnfoldLess, "Fold the toolbar") }
        IconButton({ settings = true }) { Icon(Icons.Outlined.Tune, "Toolbar settings") }
    }
    // undo, redo and Done stay in view; the tools scroll if they don't fit
    val actions: @Composable () -> Unit = {
        IconButton(onUndo, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
        IconButton(onRedo, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
        if (vertical) IconButton(onDone) { Icon(Icons.Outlined.Check, "Done") }
        else FilledTonalButton(onDone, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Done", maxLines = 1) }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        if (vertical) Column(Modifier.fillMaxHeight().padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)) { items() }
            HorizontalDivider(Modifier.width(36.dp).padding(vertical = 4.dp))
            actions()
        }
        else Row((if (floating) Modifier.widthIn(max = 620.dp) else Modifier.fillMaxWidth()).padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f, fill = !floating).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)) { items() }
            VerticalDivider(Modifier.height(28.dp).padding(horizontal = 4.dp))
            actions()
        }
    }
    if (settings) PenSettings(st) { settings = false }
}

/** Toolbar settings: where it sits, which tools show and in what order, folded to one button. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PenSettings(st: PenState, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Toolbar") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Place", fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("top" to "Top", "bottom" to "Bottom", "left" to "Left", "right" to "Right", "float" to "Floating").forEach { (k, l) ->
                        FilterChip(st.place == k, { st.place = k; st.store() }, { Text(l) })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Fold to one button")
                        Text("Shows only the tool in use; tap it for the rest.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(st.collapsed, { st.collapsed = it; st.store() })
                }
                Text("Tools (tick to show, arrows to reorder)", fontWeight = FontWeight.Medium)
                val order = st.tools + PenTool.entries.filter { it !in st.tools }
                order.forEach { t ->
                    val on = t in st.tools
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(on, { v -> st.tools = if (v) st.tools + t else (st.tools - t).ifEmpty { listOf(t) }; st.store() })
                        Icon(t.icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                        Text(t.label, Modifier.weight(1f))
                        val i = st.tools.indexOf(t)
                        IconButton({ if (i > 0) { st.tools = st.tools.toMutableList().apply { add(i - 1, removeAt(i)) }; st.store() } }, enabled = on && i > 0) {
                            Icon(Icons.Default.KeyboardArrowUp, "Move up")
                        }
                        IconButton({ if (i >= 0 && i < st.tools.size - 1) { st.tools = st.tools.toMutableList().apply { add(i + 1, removeAt(i)) }; st.store() } },
                            enabled = on && i < st.tools.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Move down") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Done") } })
}


/**
 * The toolbar floating over the page: drag it by its handle to anywhere; it stays where you leave it.
 * Put it inside the Box that holds the pages.
 */
@Composable
fun BoxScope.FloatingPenBar(st: PenState, bar: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.matchParentSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }; val hPx = with(density) { maxHeight.toPx() }
        var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        val x = ((wPx - size.width) * st.fx).coerceIn(0f, (wPx - size.width).coerceAtLeast(0f))
        val y = ((hPx - size.height) * st.fy).coerceIn(0f, (hPx - size.height).coerceAtLeast(0f))
        Surface(Modifier.offset { androidx.compose.ui.unit.IntOffset(x.toInt(), y.toInt()) }.onSizeChanged { size = it }.widthIn(max = maxWidth),
            shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 6.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.DragIndicator, "Move the toolbar", Modifier.padding(start = 6.dp).size(24.dp)
                    .pointerInput(Unit) {
                        detectDragGestures(onDragEnd = { st.store() }) { ch, d ->
                            ch.consume()
                            val spanX = (wPx - size.width).coerceAtLeast(1f); val spanY = (hPx - size.height).coerceAtLeast(1f)
                            st.fx = (st.fx + d.x / spanX).coerceIn(0f, 1f); st.fy = (st.fy + d.y / spanY).coerceIn(0f, 1f)
                        }
                    }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                bar()
            }
        }
    }
}

/** What to do with marks picked with Select. */
@Composable
fun SelectionBar(count: Int, onCopy: () -> Unit, onDelete: () -> Unit, onDone: () -> Unit) {
    Surface(tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$count selected · drag to move, corner to resize", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            TextButton(onCopy) { Text("Copy") }
            TextButton(onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            IconButton(onDone) { Icon(Icons.Default.Close, "Clear selection") }
        }
    }
}

/** Draws a stroke whose width follows the pen's pressure (points relative to the page; [width] in pixels). */
fun drawPressure(scope: androidx.compose.ui.graphics.drawscope.DrawScope, pts: List<Offset>, pr: List<Float>, width: Float, color: Color) = with(scope) {
    if (pts.size < 2) return@with
    for (i in 1 until pts.size) {
        val p = ((pr.getOrElse(i - 1) { 0.5f } + pr.getOrElse(i) { 0.5f }) / 2f).coerceIn(0f, 1f)
        drawLine(color, Offset(pts[i - 1].x * size.width, pts[i - 1].y * size.height), Offset(pts[i].x * size.width, pts[i].y * size.height),
            width * pressureFactor(p), cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

/** Light touch: a thin line; firm: a little thicker than the chosen size. */
fun pressureFactor(p: Float) = (0.3f + 1.2f * p).coerceIn(0.3f, 1.5f)
