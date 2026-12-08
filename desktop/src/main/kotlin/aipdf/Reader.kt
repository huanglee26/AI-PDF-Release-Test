package aipdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.outlined.Toc
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.apache.pdfbox.pdmodel.PDDocument
import java.io.File

// ======================= Reader =======================
sealed interface Doc : AutoCloseable { val count: Int }

class PdfDoc(val file: File) : Doc {
    private val doc: PDDocument = Formats.openPdf(file)
    private var closed = false
    override val count = doc.numberOfPages
    @Synchronized fun widthPt(i: Int) = if (closed) 612f else doc.getPage(i).cropBox.width
    @Synchronized fun aspect(i: Int) = if (closed) 1.414f else doc.getPage(i).cropBox.let { it.height / it.width }
    @Synchronized fun render(i: Int, scale: Float, terms: List<String>): ImageBitmap? =
        if (closed) null else Formats.renderPage(doc, i, scale, terms).toComposeImageBitmap()
    @Synchronized fun textIn(page: Int, r: Rect): String = if (closed) "" else PdfNotes.textIn(doc, page, r)
    @Synchronized fun outline(): List<Triple<Int, String, Int>> = if (closed) emptyList() else PdfNotes.outline(doc)
    @Synchronized override fun close() { if (!closed) { closed = true; doc.close() } }
}

/** EPUB, Word and TXT books; Word and EPUB also keep their layout ([rich]) and pictures ([zip]). */
class TextDoc(val sections: List<String>, val rich: List<RichSection>? = null, val zip: java.util.zip.ZipFile? = null) : Doc {
    override val count = sections.size
    /** Every section with paragraphs (TXT books get plain paragraphs), so all text books select and highlight the same way. */
    val shown: List<RichSection> = rich ?: sections.map { t ->
        var at = 0
        RichSection(t, emptyList(), t.split('\n').map { line -> RichBlock.Para(at, at + line.length).also { at += line.length + 1 } })
    }
    fun title(i: Int) = sections[i].lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.removePrefix("## ")?.take(80) ?: "Section ${i + 1}"
    override fun close() { runCatching { zip?.close() } }
}

private val INVERT by lazy { ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))) }

/** Tools for marking PDF pages. */
enum class Tool(val label: String) { NONE("Read"), PEN("Pen"), HL("Highlighter"), BOX("Highlight area"), ERASER("Eraser") }

@Composable
fun Reader(s: AppState, req: ReadReq, onClose: () -> Unit, onAsk: (String) -> Unit, startPanel: Int? = null) {
    val res by produceState<Result<Doc>?>(null, req.book.id) {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(req.book.path)
                when (req.book.kind) { "epub", "txt", "docx" -> Formats.openText(f, req.book.kind); else -> PdfDoc(f) }
            }
        }
        value = r
        awaitDispose { r.getOrNull()?.close() }
    }
    val doc = res?.getOrNull()
    if (doc == null) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            TextButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null); Text(" Back") }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (res == null) CircularProgressIndicator() else Text("Couldn't open this file.\n${res?.exceptionOrNull()?.message ?: ""}")
            }
        }
        return
    }
    ReaderBody(s, req, doc, onClose, onAsk, startPanel)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderBody(s: AppState, req: ReadReq, doc: Doc, onClose: () -> Unit, onAsk: (String) -> Unit, startPanel: Int?) {
    val book = req.book
    val count = doc.count
    val unit = Formats.unit(book.kind)
    val list = rememberLazyListState(((req.page ?: s.lastPage(book.id)) - 1).coerceIn(0, maxOf(0, count - 1)))
    var mark by remember { mutableStateOf(if (req.page != null && req.terms.isNotEmpty()) req.page to req.terms else null) }
    var passage by remember { mutableStateOf(req.passage) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Pair<Int, String>>?>(null) }
    var jump by remember { mutableStateOf("") }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panel by remember { mutableStateOf(startPanel) }
    var tool by remember { mutableStateOf(Tool.NONE) }
    var color by remember { mutableIntStateOf(Ink.COLORS[2]) }
    var noteFor by remember { mutableStateOf<Annot?>(null) }
    var studyAsk by remember { mutableStateOf<Triple<Int, Int, String>?>(null) }
    var exportMsg by remember { mutableStateOf<String?>(null) }
    // a selection in a text book: (section, start, end) in that section's text
    var sel by remember { mutableStateOf<Triple<Int, Int, Int>?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val night = s.night
    var annots by remember { mutableStateOf(emptyList<Annot>()) }
    var bookmarks by remember { mutableStateOf(emptyList<Bookmark>()) }
    val undo = remember { mutableStateListOf<Annot>() }
    val redo = remember { mutableStateListOf<Annot>() }
    fun reload() { scope.launch(Dispatchers.IO) { annots = s.annots(book.id); bookmarks = s.bookmarks(book.id) } }
    LaunchedEffect(book.id) { reload() }
    fun add(a: Annot, openNote: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            val id = s.addAnnot(a); val saved = a.copy(id = id)
            undo += saved; redo.clear(); reload()
            if (openNote) noteFor = saved
        }
    }
    fun remove(list: List<Annot>) {
        if (list.isEmpty()) return
        scope.launch(Dispatchers.IO) { list.forEach { s.deleteAnnot(it.id) }; reload() }
    }
    val current = list.firstVisibleItemIndex + 1
    LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex }.collect { s.saveLastPage(book.id, it + 1) } }
    fun go(n: Int) { if (count > 0) scope.launch { list.scrollToItem((n - 1).coerceIn(0, count - 1)) } }
    val bookmarked = bookmarks.firstOrNull { it.page == current }

    Column(Modifier.fillMaxSize().background(if (night) Color.Black else MaterialTheme.colorScheme.surface)) {
        Surface(tonalElevation = 2.dp) {
            Column {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Text(book.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    Text("$unit $current / $count")
                    OutlinedTextField(jump, { v -> jump = v.filter { it.isDigit() } }, Modifier.width(100.dp).onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { jump.toIntOrNull()?.let { go(it) }; true } else false
                    }, placeholder = { Text("Go to") }, singleLine = true)
                    OutlinedTextField(query, { query = it }, Modifier.width(220.dp).onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { results = s.findInBook(book.id, query); true } else false
                    }, placeholder = { Text("Search this book") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
                    if (doc is PdfDoc) {
                        OutlinedButton({ zoom = (zoom - 0.25f).coerceAtLeast(0.5f) }) { Text("−") }
                        Text("${(zoom * 100).toInt()}%")
                        OutlinedButton({ zoom = (zoom + 0.25f).coerceAtMost(3f) }) { Text("+") }
                    }
                    IconButton({
                        if (bookmarked != null) scope.launch(Dispatchers.IO) { s.deleteBookmark(bookmarked.id); reload() }
                        else scope.launch(Dispatchers.IO) {
                            s.addBookmark(book.id, current, if (doc is TextDoc) doc.title(current - 1) else "$unit $current"); reload()
                        }
                    }) { Icon(if (bookmarked != null) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder, if (bookmarked != null) "Remove bookmark" else "Bookmark this page") }
                    IconButton({ panel = if (panel == null) 0 else null }) { Icon(Icons.AutoMirrored.Outlined.Toc, "Contents, bookmarks and notes") }
                    TextButton({ s.toggleNight() }) { Text(if (night) "Day" else "Night") }
                }
                // marking tools (PDF pages): pen, highlighter, highlight an area, eraser; undo/redo; save a copy with your notes
                if (doc is PdfDoc) FlowRow(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
                    Tool.entries.forEach { t -> FilterChip(tool == t, { tool = t }, { Text(t.label) }) }
                    if (tool == Tool.PEN || tool == Tool.HL) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Ink.COLORS.forEach { c ->
                            Box(Modifier.size(22.dp).clip(CircleShape).background(Color(c))
                                .border(if (c == color) 3.dp else 1.dp, if (c == color) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                                .clickable { color = c })
                        }
                    }
                    IconButton({ undo.removeLastOrNull()?.let { a -> redo += a; remove(listOf(a)) } }, enabled = undo.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                    IconButton({ redo.removeLastOrNull()?.let { a -> add(a.copy(id = 0)) } }, enabled = redo.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
                    TextButton({
                        pickSave("${book.name} (with notes).pdf")?.let { out ->
                            exportMsg = "Saving…"
                            scope.launch(Dispatchers.IO) {
                                exportMsg = runCatching { PdfNotes.export(doc.file, out, s.annots(book.id)) }
                                    .fold({ n -> "Saved ${out.name} ($n pages with notes)." }, { e -> ErrorLog.add("export with notes", e); "Couldn't save: ${e.message}" })
                            }
                        }
                    }) { Text("Save a copy with my notes") }
                    exportMsg?.let { Text(it, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        // what to do with selected text
        sel?.let { (i, a, b) ->
            val text = (doc as? TextDoc)?.shown?.getOrNull(i)?.text?.let { t -> t.substring(a.coerceIn(0, t.length), b.coerceIn(0, t.length)) } ?: ""
            if (text.isNotBlank()) Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("\"${text.take(60).replace('\n', ' ')}${if (text.length > 60) "…" else ""}\"", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    TextButton({ add(Annot(0, book.id, i + 1, "texthl", Ink.rangeJson(a, b), text, "", Ink.HIGHLIGHT)); sel = null }) { Text("Highlight") }
                    TextButton({ add(Annot(0, book.id, i + 1, "texthl", Ink.rangeJson(a, b), text, "", Ink.HIGHLIGHT), openNote = true); sel = null }) { Text("Add note") }
                    TextButton({ clipboard.setText(AnnotatedString(text)); sel = null }) { Text("Copy") }
                    TextButton({ onAsk("Explain this passage from \"${book.name}\" ($unit ${i + 1}): \"${text.take(600)}\"") }) { Text("Ask AI") }
                    IconButton({ sel = null }) { Icon(Icons.Default.Close, "Clear selection") }
                }
            }
        }
        results?.let { rs ->
            Surface(tonalElevation = 1.dp) {
                Column(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (rs.isEmpty()) "  No matches." else "  ${rs.size} matches", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        IconButton({ results = null }) { Icon(Icons.Default.Close, "Close results") }
                    }
                    LazyColumn {
                        items(rs) { (pg, snip) ->
                            Text("$unit $pg — $snip", Modifier.fillMaxWidth().clickable { mark = pg to TextUtil.terms(query); go(pg) }.padding(12.dp, 6.dp),
                                style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        }
                    }
                }
            }
        }
        passage?.let { p ->
            Card(Modifier.padding(8.dp).fillMaxWidth().heightIn(max = 140.dp)) {
                Row {
                    Text(highlightText(p, req.terms, MaterialTheme.colorScheme.tertiaryContainer),
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    IconButton({ passage = null }) { Icon(Icons.Default.Close, "Hide passage") }
                }
            }
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val pageW = 820.dp * zoom
                // PDF pages can be zoomed wider than the window (scroll sideways); text books always fit it
                val colW = if (doc is PdfDoc) maxOf(maxWidth, pageW + 32.dp) else maxWidth
                val textW = minOf(pageW, 820.dp, (maxWidth - 24.dp).coerceAtLeast(320.dp))
                Box(Modifier.fillMaxHeight().horizontalScroll(rememberScrollState())) {
                    LazyColumn(Modifier.width(colW).fillMaxHeight(), state = list, horizontalAlignment = Alignment.CenterHorizontally,
                        contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                        userScrollEnabled = tool == Tool.NONE) {
                        items(count) { i ->
                            val m = mark?.takeIf { it.first == i + 1 }?.second ?: emptyList()
                            val pageAnnots = annots.filter { it.page == i + 1 }
                            when (doc) {
                                is PdfDoc -> PdfPageView(doc, i, pageW, m, night, pageAnnots, tool, color,
                                    onStroke = { st -> add(Annot(0, book.id, i + 1, "ink", Ink.encode(st.tool, st.width, st.pts), "", "", color)) },
                                    onErase = { pts -> remove(pageAnnots.filter { Ink.hit(it, pts, 0.02f) }) },
                                    onBox = { r ->
                                        scope.launch(Dispatchers.IO) {
                                            val t = doc.textIn(i + 1, r)
                                            add(Annot(0, book.id, i + 1, "rect", Ink.rectJson(r), t, "", Ink.HIGHLIGHT), openNote = true)
                                        }
                                    },
                                    onTapNote = { noteFor = it })
                                is TextDoc -> {
                                    val sec = doc.shown[i]
                                    val page = if (night) 0xFF000000.toInt() else MaterialTheme.colorScheme.surface.toArgb()
                                    val fg = if (night) 0xFFDDDDDD.toInt() else MaterialTheme.colorScheme.onSurface.toArgb()
                                    val marks = pageAnnots.filter { it.type == "texthl" }.mapNotNull { a -> Ink.textRange(a, sec.text) }
                                    val styled = remember(sec, m, page, marks) { richText(sec, page, m, Color(0x99FFD600), marks) }
                                    RichSectionView(sec, styled, page, fg, doc.zip, textW) { a, b -> sel = Triple(i, a, b) }
                                }
                            }
                        }
                    }
                }
            }
            panel?.let { tab ->
                Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                ReaderPanel(s, book, doc, annots, bookmarks, current, tab, { panel = it }, onGo = { go(it) },
                    onDeleteAnnot = { remove(listOf(it)) }, onNote = { noteFor = it },
                    onDeleteBookmark = { b -> scope.launch(Dispatchers.IO) { s.deleteBookmark(b.id); reload() } },
                    onStudy = { a, b, t -> studyAsk = Triple(a, b, t) })
            }
        }
    }
    noteFor?.let { a ->
        NoteDialog(a, onDismiss = { noteFor = null },
            onSave = { t -> scope.launch(Dispatchers.IO) { s.updateNote(a.id, t); reload() }; noteFor = null },
            onDelete = { remove(listOf(a)); noteFor = null })
    }
    studyAsk?.let { (a, b, t) -> MakeStudyDialog(s, book, a, b, t) { studyAsk = null } }
}

/** One PDF page with your marks; draws with the chosen tool. */
@Composable
private fun PdfPageView(doc: PdfDoc, i: Int, pageW: androidx.compose.ui.unit.Dp, terms: List<String>, night: Boolean, pageAnnots: List<Annot>,
                        tool: Tool, color: Int, onStroke: (Ink.Line) -> Unit, onErase: (List<Offset>) -> Unit, onBox: (Rect) -> Unit, onTapNote: (Annot) -> Unit) {
    val px = with(LocalDensity.current) { pageW.toPx() }
    val bmp by produceState<ImageBitmap?>(null, i, terms, pageW) {
        value = withContext(Dispatchers.IO) { doc.render(i, (px / doc.widthPt(i)).coerceIn(0.5f, 6f), terms) }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var live by remember { mutableStateOf<Ink.Line?>(null) }
    var box by remember { mutableStateOf<Rect?>(null) }
    val toolNow by rememberUpdatedState(tool)
    val colorNow by rememberUpdatedState(color)
    val annotsNow by rememberUpdatedState(pageAnnots)
    Box(Modifier.width(pageW).aspectRatio(1f / doc.aspect(i)).background(if (night) Color.Black else Color.White).onSizeChanged { size = it }) {
        bmp?.let { Image(it, "Page ${i + 1}", Modifier.fillMaxSize(), colorFilter = if (night) INVERT else null) }
        Canvas(Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures { p ->
                    if (size.width == 0) return@detectTapGestures
                    Ink.at(annotsNow, Offset(p.x / size.width, p.y / size.height))?.let(onTapNote)
                }
            }
            .pointerInput(tool) {
                if (tool == Tool.NONE) return@pointerInput
                var pts = ArrayList<Offset>()
                var start = Offset.Zero
                detectDragGestures(
                    onDragStart = { p ->
                        val r = Offset(p.x / size.width, p.y / size.height)
                        pts = arrayListOf(r); start = r
                        if (toolNow == Tool.PEN || toolNow == Tool.HL) live = Ink.Line(if (toolNow == Tool.HL) "hl" else "pen", if (toolNow == Tool.HL) 0.018f else 0.0035f, pts.toList())
                    },
                    onDrag = { ch, _ ->
                        val r = Offset(ch.position.x / size.width, ch.position.y / size.height)
                        pts.add(r)
                        when (toolNow) {
                            Tool.PEN, Tool.HL -> live = live?.copy(pts = pts.toList())
                            Tool.BOX -> box = Rect(minOf(start.x, r.x), minOf(start.y, r.y), maxOf(start.x, r.x), maxOf(start.y, r.y))
                            Tool.ERASER -> onErase(listOf(r))
                            else -> {}
                        }
                    },
                    onDragEnd = {
                        when (toolNow) {
                            Tool.PEN, Tool.HL -> live?.takeIf { it.pts.size >= 2 }?.let(onStroke)
                            Tool.BOX -> box?.takeIf { it.width > 0.01f && it.height > 0.005f }?.let(onBox)
                            else -> {}
                        }
                        live = null; box = null
                    },
                    onDragCancel = { live = null; box = null })
            }) {
            Ink.draw(this, pageAnnots, live, colorNow, box)
        }
    }
}

@Composable
private fun NoteDialog(a: Annot, onDismiss: () -> Unit, onSave: (String) -> Unit, onDelete: () -> Unit) {
    var note by remember { mutableStateOf(a.note) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (a.type == "ink") "Drawing" else "Highlight") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (a.text.isNotBlank()) Text("“${a.text.take(400)}”", Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall)
                if (a.type != "ink") OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth().widthIn(min = 380.dp), label = { Text("Your note (optional)") }, minLines = 2)
            }
        },
        confirmButton = { TextButton({ onSave(note.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } })
}

/** Contents · Bookmarks · Notes, beside the pages. */
@Composable
private fun ReaderPanel(s: AppState, book: Book, doc: Doc, annots: List<Annot>, bookmarks: List<Bookmark>, current: Int, tab: Int, onTab: (Int?) -> Unit,
                        onGo: (Int) -> Unit, onDeleteAnnot: (Annot) -> Unit, onNote: (Annot) -> Unit, onDeleteBookmark: (Bookmark) -> Unit,
                        onStudy: (Int, Int, String) -> Unit) {
    val unit = Formats.unit(book.kind)
    val scope = rememberCoroutineScope()
    var chapters by remember { mutableStateOf(emptyList<Chapter>()) }
    var outline by remember { mutableStateOf<List<Triple<Int, String, Int>>?>(null) }
    var adding by remember { mutableStateOf(false) }
    fun reload() { scope.launch(Dispatchers.IO) {
        chapters = s.chapters(book.id)
        outline = when (doc) { is PdfDoc -> doc.outline(); is TextDoc -> List(doc.count) { Triple(it + 1, doc.title(it), 0) } }
    } }
    LaunchedEffect(book.id) { reload() }
    Column(Modifier.width(380.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PrimaryTabRow(tab, Modifier.weight(1f)) {
                Tab(tab == 0, { onTab(0) }, text = { Text("Contents", maxLines = 1, softWrap = false) })
                Tab(tab == 1, { onTab(1) }, text = { Text("Bookmarks", maxLines = 1, softWrap = false) })
                Tab(tab == 2, { onTab(2) }, text = { Text("Notes", maxLines = 1, softWrap = false) })
            }
            IconButton({ onTab(null) }) { Icon(Icons.Default.Close, "Close") }
        }
        when (tab) {
            0 -> {
                // the book's own contents, plus chapters you add; each can become a quiz or flashcards
                val entries = (chapters.map { Triple(it.page, it.title, 0) to it } + (outline ?: emptyList()).map { it to null }).sortedBy { it.first.first }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton({ adding = true }) { Text("Add chapter here") }
                    OutlinedButton({ onStudy(current, minOf(doc.count, current + 9), "${book.name.take(40)}, $unit $current–${minOf(doc.count, current + 9)}") }) { Text("Study pages…") }
                }
                if (outline == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (entries.isEmpty()) Text("No contents list in this book. Click Add chapter here to make your own.", Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.fillMaxSize()) {
                    items(entries.size) { k ->
                        val (e, mine) = entries[k]
                        val (p, t, depth) = e
                        val next = entries.drop(k + 1).firstOrNull { it.first.third <= depth && it.first.first > p }?.first?.first
                        Row(Modifier.fillMaxWidth().clickable { onGo(p) }.padding(start = (12 + depth * 14).dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(t, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                fontWeight = if (mine != null) FontWeight.SemiBold else FontWeight.Normal, style = MaterialTheme.typography.bodyMedium)
                            Text("$p", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            IconButton({ onStudy(p, ((next ?: (p + 10)) - 1).coerceIn(p, minOf(p + 59, doc.count)), t) }, Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.School, "Quiz or flashcards from this chapter", Modifier.size(18.dp))
                            }
                            if (mine != null) IconButton({ scope.launch(Dispatchers.IO) { s.deleteChapter(mine.id); reload() } }, Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.Delete, "Delete chapter", Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
            1 -> if (bookmarks.isEmpty()) EmptyState(Icons.Outlined.BookmarkBorder, "No bookmarks yet", "Click the bookmark at the top to save your place.")
                else LazyColumn(Modifier.fillMaxSize()) {
                    items(bookmarks) { b ->
                        Row(Modifier.fillMaxWidth().clickable { onGo(b.page) }.padding(12.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(b.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("$unit ${b.page}", style = MaterialTheme.typography.labelSmall)
                            IconButton({ onDeleteBookmark(b) }) { Icon(Icons.Outlined.BookmarkRemove, "Remove bookmark") }
                        }
                    }
                }
            else -> {
                val notes = annots.filter { it.type == "rect" || it.type == "hl" || it.type == "texthl" }
                val drawings = annots.count { it.type == "ink" }
                if (notes.isEmpty()) EmptyState(Icons.Outlined.StickyNote2, "No notes or highlights yet",
                    if (doc is PdfDoc) "Choose Highlight area above the page and drag over the text, or draw with the pen."
                    else "Select text, then click Highlight or Add note." + if (drawings > 0) "\n$drawings drawings on pages." else "")
                else LazyColumn(Modifier.fillMaxSize()) {
                    items(notes) { a ->
                        Column(Modifier.fillMaxWidth().clickable { onGo(a.page) }.padding(12.dp, 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("$unit ${a.page}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                IconButton({ onNote(a) }, Modifier.size(30.dp)) { Icon(Icons.Outlined.Edit, "Edit note", Modifier.size(16.dp)) }
                                IconButton({ onDeleteAnnot(a) }, Modifier.size(30.dp)) { Icon(Icons.Outlined.Delete, "Delete", Modifier.size(16.dp)) }
                            }
                            if (a.text.isNotBlank()) Text("“${a.text.take(200)}”", style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            if (a.note.isNotBlank()) Text(a.note, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
    if (adding) {
        var title by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { adding = false }, title = { Text("New chapter at $unit $current") },
            text = { OutlinedTextField(title, { title = it }, singleLine = true, label = { Text("Chapter name") }) },
            confirmButton = { TextButton({ val t = title.trim(); adding = false; if (t.isNotEmpty()) scope.launch(Dispatchers.IO) { s.addChapter(book.id, current, t); reload() } }) { Text("Add") } },
            dismissButton = { TextButton({ adding = false }) { Text("Cancel") } })
    }
}
