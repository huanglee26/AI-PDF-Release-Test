package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs).
// Notebooks: pages you type and write on, lined, grid or blank, with links back to the book pages you took notes from.

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class Notebook(val id: Long, val name: String, val paper: String, val pages: Int = 0)
data class NPage(val id: Long, val notebook: Long, val idx: Int, val text: String, val ink: String)
/** A line drawn on a notebook page; points are relative to the page (0..1 across and down). */
data class NStroke(val tool: String, val width: Float, val color: Int, val pts: List<Offset>, val pr: List<Float>? = null)

/** Where notebooks are kept (each app has its own database). */
interface NoteStore {
    fun notebooks(): List<Notebook>
    fun addNotebook(name: String, paper: String): Long
    fun renameNotebook(id: Long, name: String)
    fun setPaper(id: Long, paper: String)
    fun deleteNotebook(id: Long)
    fun pages(notebook: Long): List<NPage>
    fun addPage(notebook: Long): NPage
    fun savePage(id: Long, text: String, ink: String)
    fun deletePage(id: Long)
}

object NoteKit {
    /** Page shape: A4. */
    const val ASPECT = 1.414f
    /** Line spacing, relative to the page width (about 7 mm on A4). */
    const val GAP = 0.034f
    const val MARGIN_TOP = 0.08f
    const val MARGIN_LEFT = 0.09f

    // ---------- links to book pages: [Nelson p. 4502](book:12:4502) ----------
    val LINK = Regex("\\[([^\\]\\n]{1,160})\\]\\(book:(\\d+):(\\d+)\\)")
    fun link(label: String, fileId: Long, page: Int) = "[${label.replace("]", ")").replace("[", "(")}](book:$fileId:$page)"
    /** The links on a page: (label, book id, page). */
    fun links(text: String) = LINK.findAll(text).map { Triple(it.groupValues[1], it.groupValues[2].toLong(), it.groupValues[3].toInt()) }.toList()
    /** The text as it reads, with links shown as their labels. */
    fun plain(text: String) = text.replace(LINK) { it.groupValues[1] }

    /** What "Add to note" puts in a notebook: the passage, then where it's from. */
    fun clip(quote: String, source: String?, fileId: Long?, page: Int?): String {
        val q = quote.trim().take(2000)
        val src = if (source != null && fileId != null && page != null) link(source, fileId, page) else source ?: ""
        return listOf(if (q.isEmpty()) "" else "“$q”", src).filter { it.isNotBlank() }.joinToString(" — ")
    }

    // ---------- ink ----------
    fun encode(list: List<NStroke>): String = JSONArray().apply {
        list.forEach { s ->
            put(JSONObject().put("t", s.tool).put("w", s.width.toDouble()).put("c", s.color)
                .put("p", JSONArray().apply { s.pts.forEach { put(Math.round(it.x * 10000) / 10000.0); put(Math.round(it.y * 10000) / 10000.0) } })
                .apply { if (s.pr != null && s.pr.size == s.pts.size) put("q", JSONArray().apply { s.pr.forEach { put(Math.round(it * 100) / 100.0) } }) })
        }
    }.toString()

    fun decode(s: String?): List<NStroke> = runCatching {
        val a = JSONArray(s ?: "[]")
        List(a.length()) { i ->
            val o = a.getJSONObject(i); val p = o.getJSONArray("p"); val q = o.optJSONArray("q")
            NStroke(o.getString("t"), o.getDouble("w").toFloat(), o.getInt("c"),
                List(p.length() / 2) { k -> Offset(p.getDouble(k * 2).toFloat(), p.getDouble(k * 2 + 1).toFloat()) },
                q?.let { List(it.length()) { k -> it.getDouble(k).toFloat() } })
        }
    }.getOrDefault(emptyList())

    fun drawInk(scope: DrawScope, list: List<NStroke>, live: NStroke?) = with(scope) {
        fun one(s: NStroke) {
            if (s.pts.isEmpty()) return
            val hl = s.tool == "hl"
            if (!hl && s.pr != null && s.pr.size == s.pts.size) { drawPressure(this, s.pts, s.pr, s.width * size.width, Color(s.color)); return }
            val path = Path().apply { moveTo(s.pts[0].x * size.width, s.pts[0].y * size.height); s.pts.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) } }
            drawPath(path, Color(s.color).copy(alpha = if (hl) 0.35f else 1f),
                style = Stroke(width = s.width * size.width, cap = if (hl) StrokeCap.Square else StrokeCap.Round, join = StrokeJoin.Round))
        }
        list.forEach(::one); live?.let(::one)
    }

    /** Lines or squares on the page, and the margin line. */
    fun drawPaper(scope: DrawScope, paper: String, dark: Boolean, gapPx: Float? = null) = with(scope) {
        val line = if (dark) Color(0x332F80ED) else Color(0x552F80ED)
        val gap = gapPx ?: (GAP * size.width)
        when (paper) {
            "lined" -> {
                var y = MARGIN_TOP * size.width + gap
                while (y < size.height - gap * 0.5f) { drawLine(line, Offset(0f, y), Offset(size.width, y), 1f); y += gap }
                drawLine(Color(0x55E53935), Offset(MARGIN_LEFT * size.width * 0.85f, 0f), Offset(MARGIN_LEFT * size.width * 0.85f, size.height), 1f)
            }
            "grid" -> {
                val g = gap * 0.75f
                var y = g; while (y < size.height) { drawLine(line, Offset(0f, y), Offset(size.width, y), 0.8f); y += g }
                var x = g; while (x < size.width) { drawLine(line, Offset(x, 0f), Offset(x, size.height), 0.8f); x += g }
            }
        }
    }

    /** Shows links as their labels (in the link colour) while you type; the markup stays in the saved text. */
    class LinkLabels(private val color: Color) : VisualTransformation {
        override fun filter(text: AnnotatedString): TransformedText {
            val raw = text.text
            val ms = LINK.findAll(raw).toList()
            if (ms.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
            val out = buildAnnotatedString {
                var at = 0
                ms.forEach { m ->
                    append(raw.substring(at, m.range.first))
                    pushStyle(SpanStyle(color = color, fontWeight = FontWeight.Medium)); append("↗ " + m.groupValues[1]); pop()
                    at = m.range.last + 1
                }
                append(raw.substring(at))
            }
            // positions in the raw text and in what's shown
            val toShown = IntArray(raw.length + 1); val toRaw = IntArray(out.length + 1)
            var r = 0; var s = 0
            ms.forEach { m ->
                while (r < m.range.first) { toShown[r] = s; toRaw[s] = r; r++; s++ }
                val label = "↗ " + m.groupValues[1]
                for (k in 0 until label.length) { toRaw[s + k] = m.range.first }
                while (r <= m.range.last) { toShown[r] = s + label.length; r++ }
                s += label.length
            }
            while (r < raw.length) { toShown[r] = s; toRaw[s] = r; r++; s++ }
            toShown[raw.length] = out.length; toRaw[out.length] = raw.length
            return TransformedText(out, object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = toShown[offset.coerceIn(0, raw.length)]
                override fun transformedToOriginal(offset: Int) = toRaw[offset.coerceIn(0, out.length)]
            })
        }
    }
}

/** The tools a notebook page offers. */
val NOTE_TOOLS = listOf(PenTool.PEN, PenTool.HL, PenTool.ERASER, PenTool.SHAPE)

/**
 * A notebook: its pages one under the other. Type or Draw; links to book pages open the book.
 * [fingerDraws]: a finger draws too (the PC's mouse always does; on the phone only if Draw with finger is on).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotebookView(store: NoteStore, nb0: Notebook, pen: PenState, fingerDraws: Boolean, onOpen: (Long, Int) -> Unit, onClose: () -> Unit,
                 onExport: (Notebook, List<NPage>) -> Unit, modifier: Modifier = Modifier, full: Boolean? = null, onFull: (() -> Unit)? = null,
                 dark: Boolean = false) {
    val scope = rememberCoroutineScope()
    var nb by remember(nb0.id) { mutableStateOf(nb0) }
    var pages by remember(nb0.id) { mutableStateOf<List<NPage>>(emptyList()) }
    LaunchedEffect(nb0.id) { pages = withContext(Dispatchers.IO) { store.pages(nb0.id).ifEmpty { listOf(store.addPage(nb0.id)) } } }
    var draw by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var paperMenu by remember { mutableStateOf(false) }
    // undo for drawing: (page, its ink before)
    val undo = remember(nb0.id) { mutableStateListOf<Pair<Long, String>>() }
    val redo = remember(nb0.id) { mutableStateListOf<Pair<Long, String>>() }
    val list = rememberLazyListState()
    fun setInk(id: Long, ink: String, record: Boolean = true) {
        val p = pages.firstOrNull { it.id == id } ?: return
        if (record) { undo += id to p.ink; redo.clear() }
        pages = pages.map { if (it.id == id) it.copy(ink = ink) else it }
        scope.launch(Dispatchers.IO) { store.savePage(id, p.text, ink) }
    }
    fun setText(id: Long, text: String) {
        val p = pages.firstOrNull { it.id == id } ?: return
        pages = pages.map { if (it.id == id) it.copy(text = text) else it }
        scope.launch(Dispatchers.IO) { store.savePage(id, text, p.ink) }
    }
    val current = list.firstVisibleItemIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    Column(modifier.background(MaterialTheme.colorScheme.surface)) {
        Surface(tonalElevation = 2.dp) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close the notebook") }
                Text(nb.name, Modifier.widthIn(max = 220.dp).clickable { renaming = true }.padding(4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
                Text("p. ${current + 1}/${pages.size}", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                SingleChoiceSegmentedButtonRow(Modifier.padding(horizontal = 4.dp)) {
                    SegmentedButton(!draw, { draw = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Type") }
                    SegmentedButton(draw, { draw = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Draw") }
                }
                Box {
                    IconButton({ paperMenu = true }) { Icon(Icons.Outlined.GridOn, "Paper") }
                    DropdownMenu(paperMenu, { paperMenu = false }) {
                        listOf("lined" to "Lined", "grid" to "Grid", "blank" to "Blank").forEach { (k, l) ->
                            DropdownMenuItem({ Text(l) }, {
                                paperMenu = false; nb = nb.copy(paper = k); scope.launch(Dispatchers.IO) { store.setPaper(nb.id, k) }
                            }, leadingIcon = { if (nb.paper == k) Icon(Icons.Outlined.Check, null) })
                        }
                    }
                }
                IconButton({ scope.launch { val p = withContext(Dispatchers.IO) { store.addPage(nb.id) }; pages = pages + p; list.animateScrollToItem(pages.size - 1) } }) {
                    Icon(Icons.Outlined.NoteAdd, "Add a page")
                }
                IconButton({ onExport(nb, pages) }) { Icon(Icons.Outlined.PictureAsPdf, "Save as PDF") }
                if (onFull != null) IconButton(onFull) { Icon(if (full == true) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen, if (full == true) "Back beside the book" else "Full screen") }
            }
        }
        if (draw) PenBar(pen, false, canUndo = undo.isNotEmpty(), canRedo = redo.isNotEmpty(),
            onUndo = { undo.removeLastOrNull()?.let { (id, ink) -> pages.firstOrNull { it.id == id }?.let { redo += id to it.ink }; setInk(id, ink, record = false) } },
            onRedo = { redo.removeLastOrNull()?.let { (id, ink) -> pages.firstOrNull { it.id == id }?.let { undo += id to it.ink }; setInk(id, ink, record = false) } },
            onClearPage = { pages.getOrNull(current)?.let { setInk(it.id, "[]") } }, onMasks = {}, onDone = { draw = false }, only = NOTE_TOOLS)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().background(if (dark) Color(0xFF121212) else Color(0xFFE9E9EC)), state = list,
            contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            itemsIndexed(pages, key = { _, p -> p.id }) { i, p ->
                NotePageView(p, nb.paper, draw, pen, fingerDraws, dark, onText = { setText(p.id, it) }, onInk = { setInk(p.id, it) }, onOpen = onOpen,
                    onDelete = if (pages.size > 1) ({ scope.launch(Dispatchers.IO) { store.deletePage(p.id) }; pages = pages.filter { it.id != p.id } }) else null)
                if (i == pages.lastIndex) TextButton({ scope.launch { val np = withContext(Dispatchers.IO) { store.addPage(nb.id) }; pages = pages + np } }) {
                    Icon(Icons.Outlined.NoteAdd, null); Spacer(Modifier.width(6.dp)); Text("Add a page")
                }
            }
        }
    }
    if (renaming) {
        var name by remember { mutableStateOf(nb.name) }
        AlertDialog(onDismissRequest = { renaming = false }, title = { Text("Notebook name") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton({ val n = name.trim().ifBlank { nb.name }; nb = nb.copy(name = n); scope.launch(Dispatchers.IO) { store.renameNotebook(nb.id, n) }; renaming = false }) { Text("Save") } },
            dismissButton = { TextButton({ renaming = false }) { Text("Cancel") } })
    }
}

/** One page: paper, your typing, your drawing, and the book pages it links to. */
@Composable
private fun NotePageView(p: NPage, paper: String, draw: Boolean, pen: PenState, fingerDraws: Boolean, dark: Boolean,
                         onText: (String) -> Unit, onInk: (String) -> Unit, onOpen: (Long, Int) -> Unit, onDelete: (() -> Unit)?) {
    val density = LocalDensity.current
    var tf by remember(p.id) { mutableStateOf(TextFieldValue(p.text, TextRange(p.text.length))) }
    LaunchedEffect(p.text) { if (p.text != tf.text) tf = TextFieldValue(p.text, TextRange(p.text.length)) }
    val strokes = remember(p.ink) { NoteKit.decode(p.ink) }
    var live by remember { mutableStateOf<NStroke?>(null) }
    val strokesNow by rememberUpdatedState(strokes)
    val linkColor = MaterialTheme.colorScheme.primary
    val ink = if (dark) Color(0xFFE6E6E6) else Color(0xFF1E1E1E)
    BoxWithConstraints(Modifier.widthIn(max = 820.dp).fillMaxWidth().aspectRatio(1f / NoteKit.ASPECT)
        .background(if (dark) Color(0xFF1E1E1E) else Color.White, RoundedCornerShape(4.dp))
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))) {
        val wPx = with(density) { maxWidth.toPx() }
        // on a phone the page is small: keep lines (and typing) at least a comfortable size
        val gapPx = maxOf(NoteKit.GAP * wPx, with(density) { 26.dp.toPx() })
        val gapSp = with(density) { gapPx.toSp() }
        val gapDp = with(density) { gapPx.toDp() }
        Canvas(Modifier.matchParentSize()) { NoteKit.drawPaper(this, paper, dark, gapPx) }
        BasicTextField(tf, { v -> tf = v; if (v.text != p.text) onText(v.text) },
            Modifier.fillMaxSize().padding(start = maxWidth * NoteKit.MARGIN_LEFT, end = maxWidth * 0.05f,
                top = maxWidth * NoteKit.MARGIN_TOP + gapDp * 0.3f, bottom = maxWidth * 0.06f),
            readOnly = draw, textStyle = TextStyle(color = ink, fontSize = gapSp * 0.62f, lineHeight = gapSp),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), visualTransformation = NoteKit.LinkLabels(linkColor))
        // drawing on top while Draw is on
        if (draw) Canvas(Modifier.matchParentSize().pointerInput(pen.tool, fingerDraws) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val stylus = down.type == PointerType.Stylus || down.type == PointerType.Eraser
                if (!stylus && !fingerDraws && down.type != PointerType.Mouse) return@awaitEachGesture
                down.consume()
                val t = if (down.type == PointerType.Eraser) PenTool.ERASER else pen.tool
                fun norm(o: Offset) = Offset((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
                val start = norm(down.position)
                val pts = arrayListOf(start); val prs = arrayListOf(down.pressure)
                val usePr = t == PenTool.PEN && pen.pressure && stylus
                val color = if (t == PenTool.SHAPE) pen.shapeColor else if (t == PenTool.HL) pen.hlColor else pen.penColor
                val name = if (t == PenTool.HL) "hl" else "pen"
                var snapped = false
                // the page's width in a notebook is the reference, like on book pages
                val width = pen.width
                var erased = strokesNow
                while (true) {
                    val ev = if (t == PenTool.PEN && !snapped && pts.size > 3) withTimeoutOrNull(600) { awaitPointerEvent() } else awaitPointerEvent()
                    if (ev == null) { snapped = true; live = NStroke(name, width, color, PenGeometry.snap(pts)); continue }
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    val q = norm(ch.position); ch.consume()
                    if ((q - pts.last()).getDistance() > 0.003f) { pts += q; prs += ch.pressure }
                    when (t) {
                        PenTool.PEN -> if (!snapped) live = NStroke(name, width, color, pts.toList(), if (usePr) prs.toList() else null)
                        PenTool.HL -> live = NStroke(name, width, color, if (pen.straightHl) PenGeometry.straighten(pts) else pts.toList())
                        PenTool.SHAPE -> live = NStroke("pen", width, color, PenGeometry.shape(pen.shape, start, q))
                        PenTool.ERASER -> erased = erased.filter { s -> s.pts.none { a -> (a - q).getDistance() < 0.015f } }
                        else -> {}
                    }
                }
                val done = live; live = null
                when {
                    t == PenTool.ERASER -> if (erased.size != strokesNow.size) onInk(NoteKit.encode(erased))
                    done != null && done.pts.size > 1 -> onInk(NoteKit.encode(strokesNow + done))
                }
            }
        }) { NoteKit.drawInk(this, strokes, live) }
        else Canvas(Modifier.matchParentSize()) { NoteKit.drawInk(this, strokes, null) }
        // the book pages this page links to, and deleting the page
        val links = remember(p.text) { NoteKit.links(p.text) }
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(6.dp).then(if (links.isEmpty()) Modifier else Modifier.horizontalScroll(rememberScrollState())),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            links.distinctBy { it.second to it.third }.forEach { (label, fid, pg) ->
                // the page is paper-coloured whatever the app's theme, so the chips use the page's colours
                AssistChip({ onOpen(fid, pg) }, { Text(label, maxLines = 1) }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(16.dp)) },
                    colors = AssistChipDefaults.assistChipColors(containerColor = if (dark) Color(0xFF2A2A2A) else Color(0xFFEEF3FB),
                        labelColor = ink, leadingIconContentColor = linkColor))
            }
            Spacer(Modifier.weight(1f))
            if (onDelete != null) {
                var ask by remember { mutableStateOf(false) }
                IconButton({ ask = true }) { Icon(Icons.Outlined.Delete, "Delete this page", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (ask) AlertDialog(onDismissRequest = { ask = false }, title = { Text("Delete this page?") },
                    text = { Text("Its typing and drawing are removed.") },
                    confirmButton = { TextButton({ ask = false; onDelete() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
                    dismissButton = { TextButton({ ask = false }) { Text("Cancel") } })
            }
        }
    }
}

/** Your notebooks: make one, open one, rename or delete it. */
@Composable
fun NotebookList(store: NoteStore, onOpen: (Notebook) -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var books by remember { mutableStateOf<List<Notebook>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick) { books = withContext(Dispatchers.IO) { store.notebooks() } }
    var making by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Notebook?>(null) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Notebooks for each topic: type and write, and link back to the book pages your notes came from.", Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton({ making = true }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(4.dp)); Text("New") }
        }
        if (books.isEmpty()) Text("No notebooks yet. Make one with New, or use Add to note on an answer or a highlight.",
            Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(books, key = { _, b -> b.id }) { _, b ->
                OutlinedCard(onClick = { onOpen(b) }, Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Book, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(b.name, style = MaterialTheme.typography.titleSmall)
                            Text("${b.pages} page${if (b.pages == 1) "" else "s"} · ${b.paper}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton({ deleting = b }) { Icon(Icons.Outlined.Delete, "Delete") }
                    }
                }
            }
        }
    }
    if (making) NewNotebookDialog({ making = false }) { name, paper ->
        making = false
        scope.launch { val id = withContext(Dispatchers.IO) { store.addNotebook(name, paper) }; tick++; onOpen(Notebook(id, name, paper)) }
    }
    deleting?.let { b ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete \"${b.name}\"?") }, text = { Text("All its pages are removed. This can't be undone.") },
            confirmButton = { TextButton({ deleting = null; scope.launch { withContext(Dispatchers.IO) { store.deleteNotebook(b.id) }; tick++ } }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
}

@Composable
fun NewNotebookDialog(onDismiss: () -> Unit, onMake: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var paper by remember { mutableStateOf("lined") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("New notebook") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Topic, e.g. Dengue") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("lined" to "Lined", "grid" to "Grid", "blank" to "Blank").forEach { (k, l) -> FilterChip(paper == k, { paper = k }, { Text(l) }) }
                }
            }
        },
        confirmButton = { TextButton({ onMake(name.trim().ifBlank { "Notebook" }, paper) }) { Text("Make") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/**
 * "Add to note": pick a notebook (or make one); the passage and its source go at the end of its last page.
 * [onDone] gets a short message ("Added to Dengue").
 */
@Composable
fun AddToNoteDialog(store: NoteStore, clip: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var books by remember { mutableStateOf<List<Notebook>?>(null) }
    LaunchedEffect(Unit) { books = withContext(Dispatchers.IO) { store.notebooks() } }
    var making by remember { mutableStateOf(false) }
    fun addTo(id: Long, name: String) = scope.launch {
        withContext(Dispatchers.IO) {
            val last = store.pages(id).lastOrNull() ?: store.addPage(id)
            val text = if (last.text.isBlank()) clip else last.text.trimEnd() + "\n\n" + clip
            store.savePage(last.id, text, last.ink)
        }
        onDone("Added to $name")
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Add to note") },
        text = {
            Column(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(NoteKit.plain(clip).take(220) + if (clip.length > 220) "…" else "", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    itemsIndexed(books ?: emptyList()) { _, b ->
                        ListItem({ Text(b.name) }, Modifier.clickable { addTo(b.id, b.name) }, leadingContent = { Icon(Icons.Outlined.Book, null) })
                    }
                }
                TextButton({ making = true }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(4.dp)); Text("New notebook") }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Cancel") } })
    if (making) NewNotebookDialog({ making = false }) { name, paper ->
        making = false
        scope.launch { val id = withContext(Dispatchers.IO) { store.addNotebook(name, paper) }; addTo(id, name) }
    }
}

/** A notebook beside the book (or under it on a phone held upright), with a bar to drag to resize. */
@Composable
fun BookAndNotes(beside: Boolean, notes: (@Composable (Modifier) -> Unit)?, book: @Composable (Modifier) -> Unit, full: Boolean) {
    var part by remember { mutableFloatStateOf(0.45f) }
    if (notes == null) { book(Modifier.fillMaxSize()); return }
    if (full) { notes(Modifier.fillMaxSize()); return }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val total = with(LocalDensity.current) { (if (beside) maxWidth else maxHeight).toPx() }
        val handle: @Composable () -> Unit = {
            Box((if (beside) Modifier.fillMaxHeight().width(10.dp) else Modifier.fillMaxWidth().height(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .pointerInput(beside) {
                    detectDragGestures { ch, d ->
                        ch.consume(); part = (part - (if (beside) d.x else d.y) / total).coerceIn(0.2f, 0.8f)
                    }
                }, contentAlignment = Alignment.Center) {
                Box((if (beside) Modifier.size(3.dp, 36.dp) else Modifier.size(36.dp, 3.dp)).background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp)))
            }
        }
        if (beside) Row(Modifier.fillMaxSize()) { book(Modifier.weight(1f - part).fillMaxHeight()); handle(); notes(Modifier.weight(part).fillMaxHeight()) }
        else Column(Modifier.fillMaxSize()) { book(Modifier.weight(1f - part).fillMaxWidth()); handle(); notes(Modifier.weight(part).fillMaxWidth()) }
    }
}

/** Choose the notebook to open beside a book (or make one). */
@Composable
fun PickNotebookDialog(store: NoteStore, onDismiss: () -> Unit, onPick: (Notebook) -> Unit) {
    val scope = rememberCoroutineScope()
    var books by remember { mutableStateOf<List<Notebook>?>(null) }
    LaunchedEffect(Unit) { books = withContext(Dispatchers.IO) { store.notebooks() } }
    var making by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Open a notebook") },
        text = {
            Column(Modifier.heightIn(max = 420.dp)) {
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    itemsIndexed(books ?: emptyList()) { _, b ->
                        ListItem({ Text(b.name) }, Modifier.clickable { onPick(b) }, supportingContent = { Text("${b.pages} page${if (b.pages == 1) "" else "s"}") },
                            leadingContent = { Icon(Icons.Outlined.Book, null) })
                    }
                }
                TextButton({ making = true }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(4.dp)); Text("New notebook") }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Cancel") } })
    if (making) NewNotebookDialog({ making = false }) { name, paper ->
        making = false
        scope.launch { val id = withContext(Dispatchers.IO) { store.addNotebook(name, paper) }; onPick(Notebook(id, name, paper)) }
    }
}
