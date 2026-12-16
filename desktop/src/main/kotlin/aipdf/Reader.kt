package aipdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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


@Composable
fun Reader(s: AppState, req: ReadReq, onClose: () -> Unit, onAsk: (String) -> Unit, startPanel: Int? = null, onSource: (Hit) -> Unit = {}) {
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
    ReaderBody(s, req, doc, onClose, onAsk, startPanel, onSource)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderBody(s: AppState, req: ReadReq, doc: Doc, onClose: () -> Unit, onAsk: (String) -> Unit, startPanel: Int?, onSource: (Hit) -> Unit = {}) {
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
    // marking PDF pages: the pen toolbar shows while "Mark up" is on
    var annotate by remember { mutableStateOf(false) }
    val pen = s.pen
    // a notebook beside the book
    var nbOpen by remember { mutableStateOf<Notebook?>(null) }
    var nbPick by remember { mutableStateOf(false) }
    var nbFull by remember { mutableStateOf(false) }
    var toNote by remember { mutableStateOf<String?>(null) }
    val revealed = remember { mutableStateListOf<Long>() }
    var picked by remember { mutableStateOf<Pair<Int, Set<Long>>?>(null) }
    var noteFor by remember { mutableStateOf<Annot?>(null) }
    var studyAsk by remember { mutableStateOf<Triple<Int, Int, String>?>(null) }
    var exportMsg by remember { mutableStateOf<String?>(null) }
    var exportOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var textOpen by remember { mutableStateOf(false) }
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
        picked = null
        scope.launch(Dispatchers.IO) { list.forEach { s.deleteAnnot(it.id) }; reload() }
    }
    /** Moves or resizes the marks picked with Select. */
    fun reshape(f: (Annot) -> String) {
        val ids = picked?.second ?: return
        val changed = annots.map { a -> if (a.id in ids) a.copy(data = f(a)) else a }
        annots = changed
        scope.launch(Dispatchers.IO) { changed.filter { it.id in ids }.forEach { s.moveAnnot(it.id, it.data) } }
    }
    /** A copy of the picked marks, a little down and to the right; the copies are then the ones picked. */
    fun copyPicked() {
        val (pg, ids) = picked ?: return
        val src = annots.filter { it.id in ids }
        scope.launch(Dispatchers.IO) {
            val saved = src.map { a -> a.copy(id = 0, data = Ink.moved(a, Offset(0.02f, 0.02f))).let { c -> c.copy(id = s.addAnnot(c)) } }
            undo += saved; redo.clear(); reload()
            picked = pg to saved.map { it.id }.toSet()
        }
    }
    val current = list.firstVisibleItemIndex + 1
    LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex }.collect { s.saveLastPage(book.id, it + 1) } }
    fun go(n: Int) { if (count > 0) scope.launch { list.scrollToItem((n - 1).coerceIn(0, count - 1)) } }
    val bookmarked = bookmarks.firstOrNull { it.page == current }

    val marking = annotate && doc is PdfDoc
    val penBar: @Composable (Boolean, Boolean) -> Unit = { vertical, floating ->
        PenBar(pen, vertical, canUndo = undo.isNotEmpty(), canRedo = redo.isNotEmpty(),
            onUndo = { undo.removeLastOrNull()?.let { a -> redo += a; remove(listOf(a)) } },
            onRedo = { redo.removeLastOrNull()?.let { a -> add(a.copy(id = 0)) } },
            onClearPage = { remove(annots.filter { it.page == current && it.type in setOf("ink", "mask", "sticky") }) },
            onMasks = { show -> revealed.clear(); if (show) revealed.addAll(annots.filter { it.type == "mask" }.map { it.id }) },
            onDone = { annotate = false; picked = null }, floating = floating)
    }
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
                    IconButton({ if (nbOpen == null) nbPick = true else { nbOpen = null; nbFull = false } }) {
                        Icon(Icons.Outlined.EditNote, if (nbOpen == null) "Open a notebook beside the book" else "Close the notebook")
                    }
                    TextButton({ s.toggleNight() }) { Text(if (night) "Day" else "Night") }
                }
                // marking tools (PDF pages): pen, highlighter, highlight an area, eraser; undo/redo; save a copy with your notes
                if (doc is PdfDoc) FlowRow(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
                    if (annotate) FilledTonalButton({ annotate = false; picked = null }) { Icon(Icons.Outlined.Check, null); Spacer(Modifier.width(6.dp)); Text("Done marking") }
                    else OutlinedButton({ annotate = true }) { Icon(Icons.Outlined.Edit, null); Spacer(Modifier.width(6.dp)); Text("Mark up") }
                    TextButton({
                        pickSave("${book.name} (with notes).pdf")?.let { out ->
                            exportMsg = "Saving…"
                            scope.launch(Dispatchers.IO) {
                                exportMsg = runCatching { PdfNotes.export(doc.file, out, s.annots(book.id)) }
                                    .fold({ n -> "Saved ${out.name} ($n pages with notes)." }, { e -> ErrorLog.add("export with notes", e); "Couldn't save: ${e.message}" })
                            }
                        }
                    }) { Text("Save a copy with my notes") }
                    TextButton({ exportOpen = true }) { Text("Export pages or parts…") }
                    TextButton({ renameOpen = true }) { Text("Rename book…") }
                    TextButton({ textOpen = true }) { Text("Export text for an online AI…") }
                    exportMsg?.let { Text(it, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodySmall) }
                }
                if (marking && pen.place == "top") penBar(false, false)
                if (marking) picked?.let { (_, ids) -> SelectionBar(ids.size, { copyPicked() }, { remove(annots.filter { it.id in ids }) }, { picked = null }) }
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
                    TextButton({ toNote = NoteKit.clip(text, "${book.name.take(60)} ${unit} ${i + 1}", book.id, i + 1); sel = null }) { Text("Notebook") }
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
        Box(Modifier.weight(1f).fillMaxWidth()) { BookAndNotes(true, nbOpen?.let { nb -> { m: Modifier ->
            NotebookView(s.notes, nb, pen, true, { fid, pg -> if (fid == book.id) go(pg) else s.sourceAt(fid, pg)?.let(onSource) },
                { nbOpen = null; nbFull = false }, { n, ps -> pickSave("${n.name}.pdf")?.let { out -> exportMsg = s.exportNotebook(n, ps, out).fold({ "Saved ${out.name}" }, { "Couldn't save: ${it.message}" }) } },
                m, nbFull, { nbFull = !nbFull }, dark = night)
        } }, { bm -> Row(bm) {
            if (marking && pen.place == "left") Surface(tonalElevation = 2.dp) { penBar(true, false) }
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val pageW = 820.dp * zoom
                // PDF pages can be zoomed wider than the window (scroll sideways); text books always fit it
                val colW = if (doc is PdfDoc) maxOf(maxWidth, pageW + 32.dp) else maxWidth
                val textW = minOf(pageW, 820.dp, (maxWidth - 24.dp).coerceAtLeast(320.dp))
                Box(Modifier.fillMaxHeight().horizontalScroll(rememberScrollState())) {
                    LazyColumn(Modifier.width(colW).fillMaxHeight(), state = list, horizontalAlignment = Alignment.CenterHorizontally,
                        contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                        userScrollEnabled = true) {
                        items(count) { i ->
                            val m = mark?.takeIf { it.first == i + 1 }?.second ?: emptyList()
                            val pageAnnots = annots.filter { it.page == i + 1 }
                            when (doc) {
                                is PdfDoc -> PdfPageView(doc, i, pageW, m, night, pageAnnots, marking, pen,
                                    revealed = revealed.toSet(), picked = picked?.takeIf { it.first == i + 1 }?.second ?: emptySet(),
                                    onStroke = { st, c -> add(Annot(0, book.id, i + 1, "ink", Ink.encode(st.tool, st.width, st.pts, st.pr), "", "", c)) },
                                    onMask = { r -> add(Annot(0, book.id, i + 1, "mask", Ink.rectJson(r), "", "", 0xFFB0BEC5.toInt())) },
                                    onToggleMask = { a -> if (a.id in revealed) revealed.remove(a.id) else revealed.add(a.id) },
                                    onSticky = { p -> add(Annot(0, book.id, i + 1, "sticky", Ink.rectJson(Rect(p.x, p.y, p.x + 0.035f, p.y + 0.027f)), "", "", 0xFFFFD54F.toInt()), openNote = true) },
                                    onLasso = { poly -> picked = (i + 1 to pageAnnots.filter { a -> Ink.points(a).let { pts -> pts.isNotEmpty() && pts.all { PenGeometry.inside(poly, it) } } }.map { it.id }.toSet()).takeIf { it.second.isNotEmpty() } },
                                    onMove = { d -> reshape { Ink.moved(it, d) } },
                                    onScale = { o, k -> reshape { Ink.transformed(it, o, k, Offset.Zero) } },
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
                if (marking && pen.place == "float") FloatingPenBar(pen) { penBar(false, true) }
            }
            panel?.let { tab ->
                Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                ReaderPanel(s, book, doc, annots, bookmarks, current, tab, { panel = it }, onGo = { go(it) },
                    onDeleteAnnot = { remove(listOf(it)) }, onNote = { noteFor = it },
                    onDeleteBookmark = { b -> scope.launch(Dispatchers.IO) { s.deleteBookmark(b.id); reload() } },
                    onStudy = { a, b, t -> studyAsk = Triple(a, b, t) })
            }
            if (marking && pen.place == "right") Surface(tonalElevation = 2.dp) { penBar(true, false) }
        } }, nbFull) }
        if (marking && pen.place == "bottom") Surface(tonalElevation = 2.dp) { penBar(false, false) }
    }
    noteFor?.let { a ->
        NoteDialog(a, onNotebook = { toNote = NoteKit.clip(a.text, "${book.name.take(60)} $unit ${a.page}", book.id, a.page); noteFor = null }, onDismiss = { noteFor = null },
            onSave = { t -> scope.launch(Dispatchers.IO) { s.updateNote(a.id, t); reload() }; noteFor = null },
            onDelete = { remove(listOf(a)); noteFor = null })
    }
    studyAsk?.let { (a, b, t) -> MakeStudyDialog(s, book, a, b, t) { studyAsk = null } }
    if (nbPick) PickNotebookDialog(s.notes, { nbPick = false }) { nbPick = false; nbOpen = it }
    if (renameOpen) RenameBookDialog(s, book) { renameOpen = false }
    if (textOpen) AiTextDialog(s, book) { textOpen = false }
    if (exportOpen) ExportPagesDialog(s, book, count, current, { exportOpen = false }) { msg -> exportMsg = msg }
    toNote?.let { clip -> AddToNoteDialog(s.notes, clip, { toNote = null }) { msg -> toNote = null; exportMsg = msg } }
}

/** One PDF page with your marks; draws with the chosen tool while marking. */
@Composable
private fun PdfPageView(doc: PdfDoc, i: Int, pageW: androidx.compose.ui.unit.Dp, terms: List<String>, night: Boolean, pageAnnots: List<Annot>,
                        marking: Boolean, pen: PenState, onStroke: (Ink.Line, Int) -> Unit, onErase: (List<Offset>) -> Unit, onBox: (Rect) -> Unit, onTapNote: (Annot) -> Unit,
                        revealed: Set<Long> = emptySet(), picked: Set<Long> = emptySet(), onMask: (Rect) -> Unit = {}, onToggleMask: (Annot) -> Unit = {},
                        onSticky: (Offset) -> Unit = {}, onLasso: (List<Offset>) -> Unit = {}, onMove: (Offset) -> Unit = {},
                        onScale: (Offset, Float) -> Unit = { _, _ -> }) {
    val px = with(LocalDensity.current) { pageW.toPx() }
    val bmp by produceState<ImageBitmap?>(null, i, terms, pageW) {
        value = withContext(Dispatchers.IO) { doc.render(i, (px / doc.widthPt(i)).coerceIn(0.5f, 6f), terms) }
    }
    var live by remember { mutableStateOf<Ink.Line?>(null) }
    var box by remember { mutableStateOf<Rect?>(null) }
    var lasso by remember { mutableStateOf<List<Offset>?>(null) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    var scaleBy by remember { mutableFloatStateOf(1f) }
    var scaleAt by remember { mutableStateOf(Offset.Zero) }
    val tool = pen.tool
    // read fresh on every gesture (the eraser removes marks mid-stroke)
    val annotsNow by rememberUpdatedState(pageAnnots)
    val pickedNow by rememberUpdatedState(picked)
    Box(Modifier.width(pageW).aspectRatio(1f / doc.aspect(i)).background(if (night) Color.Black else Color.White)) {
        bmp?.let { Image(it, "Page ${i + 1}", Modifier.fillMaxSize(), colorFilter = if (night) INVERT else null) }
        Canvas(Modifier.fillMaxSize()
            .pointerInput(marking, tool) {
                awaitEachGesture {
                    val pageAnnots = annotsNow; val picked = pickedNow
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (size.width == 0 || size.height == 0) return@awaitEachGesture
                    fun norm(o: Offset) = Offset((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
                    val start = norm(down.position)
                    // a plain click shows or hides a cover, or opens a note
                    fun click() { Ink.maskAt(pageAnnots, start)?.let(onToggleMask) ?: Ink.at(pageAnnots, start)?.let(onTapNote) }
                    if (!marking) { waitForUpOrCancellation()?.let { up -> if ((norm(up.position) - start).getDistance() < 0.01f) click() }; return@awaitEachGesture }
                    down.consume()
                    val pts = arrayListOf(start)
                    // a pen tablet's pressure at each point (a mouse has none)
                    val usePr = tool == PenTool.PEN && pen.pressure && down.type == androidx.compose.ui.input.pointer.PointerType.Stylus
                    val prs = arrayListOf(down.pressure)
                    // picked marks: drag the frame's corner to resize them, inside the frame to move them
                    val frame = if (tool == PenTool.LASSO && picked.isNotEmpty()) Ink.selBounds(pageAnnots, picked) else null
                    val resizing = frame != null && (start - frame.bottomRight).getDistance() < 0.03f
                    val moving = frame != null && !resizing && frame.inflate(0.03f).contains(start)
                    var straight = false
                    val width = if (tool == PenTool.ERASER) 0.01f else pen.width
                    while (true) {
                        // the pen: holding still for a moment makes the line straight
                        val ev = if (tool == PenTool.PEN && !straight && pts.size > 3) withTimeoutOrNull(600) { awaitPointerEvent() } else awaitPointerEvent()
                        if (ev == null) { straight = true; live = Ink.Line(pen.inkName, width, PenGeometry.snap(pts)); continue }
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val p = norm(ch.position); ch.consume()
                        if ((p - pts.last()).getDistance() > 0.003f) { pts += p; prs += ch.pressure }
                        when (tool) {
                            PenTool.AREA, PenTool.MASK -> box = Rect(minOf(start.x, p.x), minOf(start.y, p.y), maxOf(start.x, p.x), maxOf(start.y, p.y))
                            PenTool.SHAPE -> live = Ink.Line("pen", width, PenGeometry.shape(pen.shape, start, p))
                            PenTool.LASSO -> when {
                                resizing -> { val f = frame!!; scaleBy = ((p - f.topLeft).getDistance() / (f.bottomRight - f.topLeft).getDistance().coerceAtLeast(1e-4f)).coerceIn(0.2f, 5f); scaleAt = f.topLeft }
                                moving -> shift = p - start
                                else -> lasso = pts.toList()
                            }
                            PenTool.PEN -> if (!straight) live = Ink.Line(pen.inkName, width, pts.toList(), if (usePr) prs.toList() else null)
                            PenTool.HL -> live = Ink.Line(pen.inkName, width, if (pen.straightHl) PenGeometry.straighten(pts) else pts.toList())
                            PenTool.ERASER -> onErase(listOf(p))
                            else -> {}
                        }
                    }
                    val tap = pts.size < 3 && (pts.last() - start).getDistance() < 0.01f
                    val stroke = live; val area = box
                    live = null; box = null; lasso = null
                    when (tool) {
                        PenTool.AREA -> if (tap) click() else area?.takeIf { it.width > 0.01f && it.height > 0.005f }?.let(onBox)
                        PenTool.MASK -> if (tap || area == null || area.width < 0.015f) Ink.maskAt(pageAnnots, start)?.let(onToggleMask) else onMask(area)
                        PenTool.NOTE -> pageAnnots.lastOrNull { it.type == "sticky" && Ink.box(it)?.inflate(0.01f)?.contains(start) == true }?.let(onTapNote) ?: onSticky(start)
                        PenTool.LASSO -> when {
                            resizing -> { val k = scaleBy; val o = scaleAt; scaleBy = 1f; if (kotlin.math.abs(k - 1f) > 0.02f) onScale(o, k) }
                            moving -> { val d = shift; shift = Offset.Zero; if (d.getDistance() > 0.002f) onMove(d) }
                            else -> onLasso(if (pts.size > 4) pts else emptyList())
                        }
                        PenTool.ERASER -> if (tap) onErase(pts)
                        PenTool.SHAPE -> if (tap) click() else stroke?.let { onStroke(it, pen.shapeColor) }
                        else -> if (tap) click() else if (stroke != null && stroke.pts.size > 1) onStroke(stroke, pen.color)
                    }
                }
            }) {
            Ink.draw(this, pageAnnots, live, pen.color, box, revealed, picked, shift, lasso, scaleBy, scaleAt)
        }
    }
}

@Composable
private fun NoteDialog(a: Annot, onDismiss: () -> Unit, onSave: (String) -> Unit, onDelete: () -> Unit, onNotebook: (() -> Unit)? = null) {
    var note by remember { mutableStateOf(a.note) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(when (a.type) { "ink" -> "Drawing"; "sticky" -> "Sticky note"; else -> "Highlight" }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (a.text.isNotBlank()) Text("“${a.text.take(400)}”", Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall)
                if (a.type != "ink") OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth().widthIn(min = 380.dp), label = { Text("Your note (optional)") }, minLines = 2)
            }
        },
        confirmButton = {
            Row {
                if (onNotebook != null && a.text.isNotBlank()) TextButton(onNotebook) { Text("Add to notebook") }
                TextButton({ onSave(note.trim()) }) { Text("Save") }
            }
        },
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
                val notes = annots.filter { it.type == "rect" || it.type == "hl" || it.type == "texthl" || (it.type == "sticky" && it.note.isNotBlank()) }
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


/** Your own name for a book, with a suggested short title (the file keeps its name). */
@Composable
fun RenameBookDialog(s: AppState, b: Book, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(b.name) }
    var folder by remember { mutableStateOf(b.category) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Name and folder") },
        text = {
            Column(Modifier.widthIn(min = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name in AI-PDF") }, maxLines = 3)
                TextButton({ busy = true; scope.launch { name = s.suggestTitle(b, useAi = true); busy = false } }, enabled = !busy) {
                    Text(if (busy) "Suggesting…" else "✨ Suggest a short title")
                }
                Text("File: ${b.file}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("Only the name shown in the app changes; the file isn't renamed. Clear the box to use the file name again.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(folder, { folder = it }, Modifier.fillMaxWidth(), label = { Text("Folder in AI-PDF") }, singleLine = true,
                    supportingText = { Text("Use / for a subfolder, like Medicine/Pediatrics. The file isn't moved. Clear the box to sort it automatically.") })
            }
        },
        confirmButton = { TextButton({ s.renameBook(b, name, folder); onDismiss() }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/** Export pages as a new PDF, or the whole book in equal parts, with a short file name. */
@Composable
fun ExportPagesDialog(s: AppState, book: Book, count: Int, current: Int, onDismiss: () -> Unit, onMsg: (String) -> Unit) {
    var split by remember { mutableStateOf(false) }
    var from by remember { mutableStateOf("$current") }
    var to by remember { mutableStateOf("$current") }
    var per by remember { mutableStateOf("100") }
    var notes by remember { mutableStateOf(true) }
    var title by remember { mutableStateOf(book.name) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(book.id) { if (book.name == book.file.substringBeforeLast('.')) title = s.suggestTitle(book, useAi = false) }
    val parts = TitleKit.parts(count, per.toIntOrNull() ?: 0)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Export to a new PDF") },
        text = {
            Column(Modifier.widthIn(min = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(!split, { split = false }); Text("Pages"); Spacer(Modifier.width(16.dp))
                    RadioButton(split, { split = true }); Text("Split the whole book into equal parts")
                }
                if (!split) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(from, { v -> from = v.filter { it.isDigit() } }, Modifier.width(110.dp), label = { Text("From") }, singleLine = true)
                    OutlinedTextField(to, { v -> to = v.filter { it.isDigit() } }, Modifier.width(110.dp), label = { Text("To") }, singleLine = true)
                    Text("of $count")
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(per, { v -> per = v.filter { it.isDigit() }.take(5) }, Modifier.width(140.dp), label = { Text("Pages each") }, singleLine = true)
                        Text(if (parts.isEmpty()) "" else "${parts.size} PDFs")
                    }
                    if (parts.size > 1) Text("p. ${parts.first().first}–${parts.first().last}, p. ${parts[1].first}–${parts[1].last}, … p. ${parts.last().first}–${parts.last().last}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("File name") }, maxLines = 3)
                TextButton({ busy = true; scope.launch { title = s.suggestTitle(book, useAi = true); busy = false } }, enabled = !busy) {
                    Text(if (busy) "Suggesting…" else if (s.modelReady) "✨ Suggest a short title (AI reads the first pages)" else "✨ Suggest a short title")
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(notes, { notes = it }); Text("Include my drawings, highlights and notes") }
            }
        },
        confirmButton = {
            TextButton({
                val name = TitleKit.safeFile(title.ifBlank { book.name })
                val a = (from.toIntOrNull() ?: 1).coerceIn(1, count); val b = (to.toIntOrNull() ?: a).coerceIn(1, count)
                val dest: File? = if (split) javax.swing.JFileChooser(File(System.getProperty("user.home"))).run {
                        fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Choose a folder for the parts"
                        if (showSaveDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) selectedFile else null
                    } else pickSave(TitleKit.partName(name, minOf(a, b)..maxOf(a, b)) + ".pdf")
                if (dest != null) {
                    onDismiss()
                    // (outlives the dialog)
                    CoroutineScope(Dispatchers.IO).launch {
                        onMsg(runCatching { s.exportPages(book, dest, minOf(a, b), maxOf(a, b), if (split) per.toIntOrNull() else null, name, notes) { onMsg(it) } }
                            .fold({ n -> if (split) "Saved $n PDFs in ${dest.name}." else "Saved ${dest.name}." }, { e -> ErrorLog.add("export pages", e); "Couldn't save: ${e.message}" }))
                    }
                }
            }, enabled = !split || parts.size in 1..500) { Text(if (split) "Choose a folder" else "Choose where to save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}


/** A book's text as Markdown for Claude, ChatGPT or Gemini: much smaller than the PDF, with every page labelled. */
@Composable
fun AiTextDialog(s: AppState, book: Book, onDismiss: () -> Unit) {
    var split by remember { mutableStateOf(false) }
    var per by remember { mutableStateOf("200") }
    var title by remember { mutableStateOf(book.name) }
    var msg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var noRefs by remember { mutableStateOf(false) }
    val size by produceState<Triple<Int, Int, Int>?>(null, book.id) { value = withContext(Dispatchers.IO) { s.textSize(book) } }
    LaunchedEffect(book.id) { if (book.name == book.file.substringBeforeLast('.')) title = s.suggestTitle(book, useAi = false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Export text for an online AI") },
        text = {
            Column(Modifier.widthIn(min = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("A Markdown file (.md) with the text the app read, every page labelled so the AI can cite it. Upload it to Claude, ChatGPT or Gemini " +
                    "instead of the PDF: far smaller. Pictures are not included.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                size?.let { (pages, tokens) -> Text(if (pages == 0) "This book hasn't been read yet." else "$pages pages · ${AiText.size(tokens)}") } ?: Text("Getting the text ready…")
                size?.let { (_, tokens, short) ->
                    if (short < tokens * 0.97) Row(Modifier.fillMaxWidth().clickable { noRefs = !noRefs }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(noRefs, null); Spacer(Modifier.width(8.dp))
                        Text("Leave out the reference lists: ${AiText.size(short)} instead. Tables and figures stay; the citation numbers in the text lose their list.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(!split, { split = false }); Text("One file"); Spacer(Modifier.width(16.dp))
                    RadioButton(split, { split = true }); Text("Split into parts")
                }
                if (split) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(per, { v -> per = v.filter { it.isDigit() }.take(5) }, Modifier.width(140.dp), label = { Text("Pages each") }, singleLine = true)
                    size?.let { (pages, all, short) -> val tokens = if (noRefs) short else all; per.toIntOrNull()?.takeIf { it > 0 && pages > 0 }?.let { n ->
                        val parts = (pages + n - 1) / n
                        Text("$parts files, ${AiText.size(tokens / parts)} each on average", style = MaterialTheme.typography.bodySmall)
                    } }
                }
                Text("A whole textbook is often too long for one chat: split it, upload the parts you need, or add them all to a project.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("File name") }, maxLines = 3)
                msg?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = {
            TextButton({
                val name = TitleKit.safeFile(title.ifBlank { book.name })
                val dest: File? = if (split) javax.swing.JFileChooser(File(System.getProperty("user.home"))).run {
                        fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Choose a folder for the parts"
                        if (showSaveDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) selectedFile else null
                    } else pickSave("$name.md")
                if (dest != null) { msg = "Saving…"; scope.launch(Dispatchers.IO) { msg = s.exportText(book, dest, name, if (split) per.toIntOrNull()?.takeIf { it > 0 } else null, refs = !noRefs) } }
            }, enabled = (size?.first ?: 0) > 0 && msg != "Saving…") { Text(if (split) "Choose a folder" else "Choose where to save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Close") } })
}
