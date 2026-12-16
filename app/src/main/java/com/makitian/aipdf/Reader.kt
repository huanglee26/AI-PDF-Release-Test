package com.makitian.aipdf

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import kotlin.math.exp
import kotlin.math.abs
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.outlined.Toc
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable

data class ReadReq(val book: Book, val page: Int?, val terms: List<String>, val passage: String?)

sealed interface Doc : Closeable { val count: Int }

class PdfDoc(ctx: Context, private val uri: Uri) : Doc {
    private val app = ctx.applicationContext
    private val fd = Files.detached(ctx, uri)
    // PDFium, only for the reading view: where each letter is (selecting text) and the page's links
    private var pdfium: Pdfium.Doc? = null
    private var pdfiumTried = false
    private val chars = android.util.LruCache<Int, Pdfium.PageChars>(10)
    private val links = android.util.LruCache<Int, List<Pdfium.Link>>(30)
    private fun pdfium(): Pdfium.Doc? {
        if (!pdfiumTried) { pdfiumTried = true; pdfium = if (Pdfium.ok) runCatching { Pdfium.Doc(app, uri) }.getOrNull() else null }
        return pdfium
    }
    // its own lock: reading letters and links never makes page drawing wait (PDFium has its own lock inside)
    private val textLock = Any()
    fun chars(i: Int): Pdfium.PageChars? = synchronized(textLock) {
        if (closed) null else chars.get(i) ?: runCatching { pdfium()?.chars(i) }.getOrNull()?.also { chars.put(i, it) }
    }
    fun links(i: Int): List<Pdfium.Link> = synchronized(textLock) {
        if (closed) emptyList() else links.get(i) ?: (runCatching { pdfium()?.links(i) }.getOrNull() ?: emptyList()).also { links.put(i, it) }
    }
    private val r = PdfRenderer(fd)
    @Volatile private var closed = false
    private val sizes = HashMap<Int, Float>()
    override val count = r.pageCount

    @Synchronized fun aspect(i: Int): Float =
        if (closed) 1.414f else sizes.getOrPut(i) { r.openPage(i).use { it.height.toFloat() / it.width } }

    /** Recently shown pages stay in memory, so scrolling back is instant. */
    private val cache = object : android.util.LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    fun cached(i: Int, w: Int): Bitmap? = cache.get("$i@$w")

    @Synchronized fun render(i: Int, w: Int): Bitmap? = if (closed) null else cache.get("$i@$w") ?: r.openPage(i).use { p ->
        Bitmap.createBitmap(w, (p.height * w.toFloat() / p.width).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
            it.eraseColor(android.graphics.Color.WHITE)
            p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }.also { cache.put("$i@$w", it) }

    /**
     * Search words marked on the page with Android's own PDF engine (Android 15+).
     * Returns null on older phones (the caller then uses PDFBox), the page itself if nothing matched.
     */
    @Synchronized fun highlight(i: Int, terms: List<String>, src: Bitmap): Bitmap? {
        if (closed || android.os.Build.VERSION.SDK_INT < 35) return null
        return runCatching { NativeText.highlight(r, i, terms, src) }.getOrNull()
    }

    /** Text inside a rectangle (relative 0..1 coordinates): Android's engine (15+), else PDFium's letters. */
    fun textIn(i: Int, rel: android.graphics.RectF): String? {
        if (closed) return null
        if (android.os.Build.VERSION.SDK_INT >= 35) synchronized(this) { runCatching { NativeText.textIn(r, i, rel) }.getOrNull() }?.let { return it }
        val c = chars(i) ?: return null
        val idx = (0 until c.size).filter { k -> c.has(k) && rel.contains((c.left(k) + c.right(k)) / 2, (c.top(k) + c.bottom(k)) / 2) }
        return if (idx.isEmpty()) null else TextSel.text(c, idx.first(), idx.last())
    }

    /** Search words marked with PDFium's letter positions (phones before Android 15). */
    fun highlightPdfium(i: Int, terms: List<String>, src: Bitmap): Bitmap? {
        val c = chars(i) ?: return null
        val out = src.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val cv = android.graphics.Canvas(out)
        val paint = android.graphics.Paint().apply { color = 0x66FFAB40 }
        Regex("[A-Za-z0-9]+").findAll(c.text).forEach { m ->
            if (terms.none { Db.matches(m.value, it) }) return@forEach
            TextSel.lines(c, m.range.first, m.range.last).forEach { r ->
                cv.drawRect(r.left * out.width, r.top * out.height, r.right * out.width, r.bottom * out.height, paint)
            }
        }
        return out
    }

    override fun close() {
        synchronized(this) { if (closed) return; closed = true; r.close(); fd.close() }
        synchronized(textLock) { runCatching { pdfium?.close() } }
    }
}

/** EPUB, Word and TXT books: sections of text; Word and EPUB also keep their layout ([rich]) and pictures ([zip]). */
class TextDoc(val sections: List<CharSequence>, val rich: List<RichSection>? = null, val zip: BookZip? = null) : Doc {
    override val count = sections.size
    override fun close() { zip?.close() }
    fun title(i: Int) = sections[i].toString().lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(80) ?: "Section ${i + 1}"
}

fun openDoc(ctx: Context, b: Book): Doc {
    val uri = Uri.parse(b.uri)
    return when (b.kind) {
        "epub" -> runCatching {
            val rich = Formats.epubChapterFiles(ctx, uri).map { (path, html) ->
                RichDoc.html(html, path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" })
            }
            TextDoc(rich.map { it.text }, rich, BookZip(ctx, uri))
        }.getOrElse { TextDoc(Formats.epubChapters(ctx, uri).map { Html.fromHtml(it, Html.FROM_HTML_MODE_COMPACT) }) }
        "txt" -> TextDoc(Formats.txtParts(ctx, uri))
        "docx" -> runCatching {
            val parts = Formats.zipFiles(ctx, uri) { it.startsWith("word/") && !it.startsWith("word/media/") }
            val rich = RichDoc.docx { parts[it] }
            check(rich.isNotEmpty())
            TextDoc(rich.map { it.text }, rich, BookZip(ctx, uri))
        }.getOrElse { TextDoc(Formats.docxSections(ctx, uri)) }
        else -> PdfDoc(ctx, uri)
    }
}

fun highlightText(text: String, terms: List<String>, mark: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    Regex("[A-Za-z0-9]+").findAll(text).forEach { w ->
        if (terms.any { Db.matches(w.value, it) }) addStyle(SpanStyle(background = mark, fontWeight = FontWeight.Bold), w.range.first, w.range.last + 1)
    }
}

private val INVERT = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))
// softer "gray paper": grayscale with lower contrast
private val GRAY = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    0.2f, 0.4f, 0.07f, 0f, 20f, 0.2f, 0.4f, 0.07f, 0f, 20f, 0.2f, 0.4f, 0.07f, 0f, 20f, 0f, 0f, 0f, 1f, 0f)))

private fun pageBg(mode: String) = when (mode) { "night" -> Color.Black; "gray" -> Color(0xFF3A3D41); else -> Color(0xFFE8E8E8) }

/** Tools that a finger uses even when only the S Pen draws (they select, cover or place, rather than write). */
val FINGER_TOOLS = setOf(PenTool.AREA, PenTool.LASSO, PenTool.MASK, PenTool.NOTE)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Reader(vm: MainVM, req: ReadReq, onAsk: (String) -> Unit = {}, onSource: (Hit) -> Unit = {}, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    DisposableEffect(req.book.id) { CrashLog.crumb("reading \"${req.book.name}\""); onDispose { CrashLog.crumb(null); PdfBox.release() } }
    val ctx = LocalContext.current
    val res by produceState<Result<Doc>?>(null, req.book.id) {
        val r = withContext(Dispatchers.IO) { runCatching { openDoc(ctx, req.book) } }
        value = r
        awaitDispose { r.getOrNull()?.let { d -> Thread { runCatching { d.close() } }.start() } }
    }
    val doc = res?.getOrNull()
    if (doc == null) {
        Scaffold(topBar = { TopAppBar(title = { Text(req.book.name, maxLines = 1) },
            navigationIcon = { IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) }) { pad ->
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                if (res == null) CircularProgressIndicator() else Text("Couldn't open this file.\n${res?.exceptionOrNull()?.message ?: ""}")
            }
        }
        return
    }
    ReaderBody(vm, req, doc, onAsk, onClose, onSource)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderBody(vm: MainVM, req: ReadReq, doc: Doc, onAsk: (String) -> Unit, onClose: () -> Unit, onSource: (Hit) -> Unit = {}) {
    val ctx = LocalContext.current
    val book = req.book
    val count = doc.count
    val unit = Formats.unit(book.kind)
    val isPdf = doc is PdfDoc
    val scope = rememberCoroutineScope()
    // View settings (remembered for all books), and Read / Edit (remembered per book)
    val prefs = remember { ctx.getSharedPreferences("reader", 0) }
    var flip by remember { mutableStateOf(prefs.getBoolean("flip", false)) }
    var spreadOn by remember { mutableStateOf(prefs.getBoolean("spread", false)) }
    var firstAlone by remember { mutableStateOf(prefs.getBoolean("firstalone", true)) }
    var keepAwake by remember { mutableStateOf(prefs.getBoolean("awake", false)) }
    var full by remember { mutableStateOf(false) }
    var viewOpen by remember { mutableStateOf(false) }
    var sel by remember { mutableStateOf<Sel?>(null) }
    var backTo by remember { mutableStateOf<Int?>(null) }
    // Study: make a quiz or flashcards from (from page, to page, title)
    var studyAsk by remember { mutableStateOf<Triple<Int, Int, String>?>(null) }
    val cfg = LocalConfiguration.current
    val wide = cfg.screenWidthDp >= 600 || cfg.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val spread = isPdf && spreadOn && wide
    // one item on screen: a page, or two pages side by side
    val slots = remember(count, spread, firstAlone) {
        if (!spread) List(count) { listOf(it) } else buildList {
            var k = 0
            if (firstAlone && count > 0) { add(listOf(0)); k = 1 }
            while (k < count) { add(listOf(k, k + 1).filter { it < count }); k += 2 }
        }
    }
    fun slotOf(p0: Int) = slots.indexOfFirst { p0 in it }.coerceAtLeast(0)
    val anchor = remember { intArrayOf(((req.page ?: vm.lastPage(book.id)) - 1).coerceIn(0, maxOf(0, count - 1))) }
    val list = remember(spread, firstAlone, flip) { LazyListState(slotOf(anchor[0])) }
    val pager = remember(spread, firstAlone, flip) { PagerState(slotOf(anchor[0])) { slots.size } }
    var mark by remember { mutableStateOf(if (req.page != null && req.terms.isNotEmpty()) req.page to req.terms else null) }
    var passage by remember { mutableStateOf(req.passage) }
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Db.Match>?>(null) }
    var matchIdx by remember { mutableIntStateOf(0) }
    var listOpen by remember { mutableStateOf(true) }
    var phrase by remember { mutableStateOf(false) }
    var whole by remember { mutableStateOf(false) }
    var jumpOpen by remember { mutableStateOf(false) }
    var panelOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var exportOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var textOpen by remember { mutableStateOf(false) }
    var noteFor by remember { mutableStateOf<Annot?>(null) }
    var readText by remember { mutableStateOf<String?>(null) }
    // opened at a place (a source, a link, a quiz): always in Read mode, so swiping moves through the book instead of drawing
    var annotate by remember { mutableStateOf(isPdf && req.page == null && prefs.getBoolean("edit_${book.id}", false)) }
    val firstMode = remember { booleanArrayOf(true) }
    LaunchedEffect(annotate) {
        if (!firstMode[0] || req.page == null) prefs.edit().putBoolean("edit_${book.id}", annotate).apply()
        firstMode[0] = false; sel = null
    }
    val pen = vm.pen
    // a notebook beside the book (under it when the phone is upright)
    var nbOpen by remember { mutableStateOf<Notebook?>(null) }
    var nbPick by remember { mutableStateOf(false) }
    var nbFull by remember { mutableStateOf(false) }
    var toNote by remember { mutableStateOf<String?>(null) }
    val saveNb = rememberNotebookSaver(vm)
    // study masks shown for now; marks picked with the lasso (and the page they're on)
    val revealed = remember { mutableStateListOf<Long>() }
    var picked by remember { mutableStateOf<Pair<Int, Set<Long>>?>(null) }
    var scale by remember { mutableFloatStateOf(1f) }
    var ox by remember { mutableFloatStateOf(0f) }
    val annots = remember { mutableStateListOf<Annot>() }
    val bookmarks = remember { mutableStateListOf<Bookmark>() }
    val undo = remember { mutableStateListOf<Long>() }
    val redo = remember { mutableStateListOf<Annot>() }
    val mode = vm.pageMode
    val current = (slots.getOrNull(if (flip) pager.currentPage else list.firstVisibleItemIndex)?.firstOrNull() ?: 0) + 1

    LaunchedEffect(book.id) {
        val (a, b) = withContext(Dispatchers.IO) { vm.annots(book.id) to vm.bookmarks(book.id) }
        annots.clear(); annots.addAll(a); bookmarks.clear(); bookmarks.addAll(b)
    }
    LaunchedEffect(list, pager) {
        snapshotFlow { (slots.getOrNull(if (flip) pager.currentPage else list.firstVisibleItemIndex)?.firstOrNull() ?: 0) + 1 }
            .collect { anchor[0] = it - 1; vm.saveLastPage(book.id, it) }
    }
    fun go(p: Int) {
        if (count == 0) return
        val s = slotOf((p - 1).coerceIn(0, count - 1))
        scope.launch { if (flip) pager.scrollToPage(s) else list.scrollToItem(s) }
    }
    // screen stays on / full screen
    val hostView = LocalView.current
    DisposableEffect(keepAwake) { hostView.keepScreenOn = keepAwake; onDispose { hostView.keepScreenOn = false } }
    DisposableEffect(full) {
        val act = generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.firstOrNull { it is android.app.Activity } as? android.app.Activity
        val ctl = act?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (full) { ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; ctl?.hide(WindowInsetsCompat.Type.systemBars()) }
        else ctl?.show(WindowInsetsCompat.Type.systemBars())
        onDispose { ctl?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    BackHandler(enabled = full || sel != null) { if (sel != null) sel = null else full = false }
    fun saveView() = prefs.edit().putBoolean("flip", flip).putBoolean("spread", spreadOn).putBoolean("firstalone", firstAlone).putBoolean("awake", keepAwake).apply()
    // a tapped reference ("Table 765.3"): the nearest other page where it's printed
    fun followRef(ref: Pair<String, List<String>>) = scope.launch {
        val here = current
        val target = withContext(Dispatchers.IO) {
            ref.second.firstNotNullOfOrNull { q ->
                vm.findInBook(book.id, q, phrase = true, record = false).map { it.page }.distinct().filter { it != here }.minByOrNull { abs(it - here) }
            }
        }
        if (target != null) { backTo = here; go(target) }
        else android.widget.Toast.makeText(ctx, "Couldn't find ${ref.first} elsewhere in this book", android.widget.Toast.LENGTH_SHORT).show()
    }
    /** The chapter or section around the current page, from the book's contents (or your own chapters). */
    fun studyHere() = scope.launch {
        val here = current
        val marks = withContext(Dispatchers.IO) {
            val mine = vm.chapters(book.id).map { it.page to it.title }
            val toc = when (doc) {
                is PdfDoc -> PdfTools.outline(ctx, Uri.parse(book.uri)).map { it.first to it.second }
                is TextDoc -> List(doc.count) { (it + 1) to doc.title(it) }
            }
            (mine + toc).sortedBy { it.first }
        }
        val start = marks.lastOrNull { it.first <= here }
        val a = start?.first ?: here
        val next = marks.firstOrNull { it.first > a }?.first
        val b = ((next ?: (a + 10)) - 1).coerceAtLeast(a).coerceAtMost(minOf(a + 59, count))
        studyAsk = Triple(a, b, start?.second?.take(80) ?: "${book.name.take(40)}, ${if (isPdf) "p." else unit} $a–$b")
    }
    fun followLink(l: Pdfium.Link) {
        val p = l.page
        if (p != null) { backTo = current; go(p + 1); return }
        val u = l.uri ?: return
        if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("mailto:"))
            runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u))) }
    }
    fun add(a: Annot, openNote: Boolean = false, keepRedo: Boolean = false) = scope.launch {
        if (!keepRedo) redo.clear()
        val saved = withContext(Dispatchers.IO) { vm.addAnnot(a) }
        annots += saved; undo += saved.id
        if (openNote) noteFor = saved
    }
    fun remove(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        picked = null
        annots.removeAll { it.id in ids }; undo.removeAll { it in ids }
        scope.launch(Dispatchers.IO) { ids.forEach { vm.deleteAnnot(it) } }
    }
    /** Moves or resizes the marks picked with Select. */
    fun reshape(f: (Annot) -> String) {
        val ids = picked?.second ?: return
        ids.forEach { id -> val k = annots.indexOfFirst { it.id == id }; if (k >= 0) { val nd = f(annots[k]); annots[k] = annots[k].copy(data = nd); scope.launch(Dispatchers.IO) { vm.moveAnnot(id, nd) } } }
    }
    /** A copy of the picked marks, a little down and to the right; the copies are then the ones picked. */
    fun copyPicked() {
        val (pg, ids) = picked ?: return
        val src = annots.filter { it.id in ids }
        scope.launch {
            val saved = withContext(Dispatchers.IO) { src.map { a -> vm.addAnnot(a.copy(id = 0, data = Ink.moved(a, Offset(0.02f, 0.02f)))) } }
            annots += saved; undo += saved.map { it.id }; redo.clear()
            picked = pg to saved.map { it.id }.toSet()
        }
    }
    val bookmarked = bookmarks.firstOrNull { it.page == current }
    val saveJob = remember { mutableStateOf<ExportJob?>(null) }
    val createPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val job = saveJob.value
        if (uri != null && job != null) vm.exportPdf(book, uri, job.pages, job.notes, job.title)
    }
    // parts go into a folder you pick once
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val job = saveJob.value
        if (uri != null && job?.parts != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            vm.exportPdf(book, uri, null, job.notes, job.title, job.parts)
        }
    }

    if (panelOpen) {
        ReaderPanel(vm, book, doc, annots, bookmarks, current, onGo = { go(it); panelOpen = false }, onClose = { panelOpen = false },
            onStudy = { a, b, t -> panelOpen = false; studyAsk = Triple(a, b, t) },
            onDeleteAnnot = { remove(listOf(it.id)) },
            onDeleteBookmark = { b -> bookmarks.remove(b); scope.launch(Dispatchers.IO) { vm.deleteBookmark(b.id) } },
            onNote = { noteFor = it })
    }
    val penBar: @Composable (Boolean, Boolean) -> Unit = { vertical, floating ->
        if (vm.drawTip && !vertical && !floating) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (vm.fingerDraw) "Tip: your finger draws now. Tap Done to scroll again." else "Tip: the S Pen draws, your finger still scrolls. Tap a tool twice for its options.",
                Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ vm.dismissDrawTip() }) { Text("Got it") }
        }
        PenBar(pen, vertical, canUndo = undo.isNotEmpty(), canRedo = redo.isNotEmpty(),
            onUndo = { undo.lastOrNull()?.let { id -> annots.firstOrNull { it.id == id }?.let { redo += it }; remove(listOf(id)) } },
            onRedo = { redo.removeLastOrNull()?.let { a -> add(a.copy(id = 0), keepRedo = true) } },
            onClearPage = { remove(annots.filter { it.page == current && it.type in setOf("ink", "mask", "sticky") }.map { it.id }) },
            onMasks = { show -> revealed.clear(); if (show) revealed.addAll(annots.filter { it.type == "mask" }.map { it.id }) },
            onDone = { annotate = false; picked = null }, floating = floating)
    }
    val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    if (!panelOpen) BookAndNotes(landscape, nbOpen?.let { nb -> { m: Modifier ->
        NotebookView(vm.notes, nb, pen, vm.fingerDraw, { fid, pg -> if (fid == book.id) go(pg) else vm.sourceAt(fid, pg)?.let(onSource) },
            { nbOpen = null; nbFull = false }, saveNb, m, nbFull, { nbFull = !nbFull }, dark = mode == "night")
    } }, { bm -> Scaffold(modifier = bm,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            // landscape: one slim bar (the page needs the height); portrait: title row + page row
            val land = cfg.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val pill: @Composable () -> Unit = {
                    Surface(onClick = { if (count > 0) jumpOpen = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text("${if (isPdf) "p." else unit} $current / $count", Modifier.padding(12.dp, 6.dp), style = MaterialTheme.typography.labelLarge)
                    }
            }
            val quick: @Composable () -> Unit = {
                    IconButton({ searchOpen = !searchOpen }) { Icon(Icons.Outlined.Search, "Search this book") }
                    IconButton({
                        if (bookmarked != null) { bookmarks.remove(bookmarked); scope.launch(Dispatchers.IO) { vm.deleteBookmark(bookmarked.id) } }
                        else scope.launch {
                            val title = if (doc is TextDoc) doc.title(current - 1) else "$unit $current"
                            val id = withContext(Dispatchers.IO) { vm.addBookmark(book.id, current, title) }
                            bookmarks += Bookmark(id, book.id, current, title)
                        }
                    }) {
                        if (bookmarked != null) Icon(Icons.Filled.Bookmark, "Remove bookmark", tint = MaterialTheme.colorScheme.primary)
                        else Icon(Icons.Outlined.BookmarkBorder, "Bookmark this page")
                    }
                    // Read: select and copy text, tap links. Edit: pens and highlighters.
                    if (isPdf) SingleChoiceSegmentedButtonRow(Modifier.padding(horizontal = 2.dp)) {
                        SegmentedButton(!annotate, { annotate = false }, SegmentedButtonDefaults.itemShape(0, 2),
                            icon = {}, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Read", maxLines = 1, style = MaterialTheme.typography.labelLarge) }
                        SegmentedButton(annotate, { annotate = true }, SegmentedButtonDefaults.itemShape(1, 2),
                            icon = {}, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Edit", maxLines = 1, style = MaterialTheme.typography.labelLarge) }
                    }
            }
            val toc: @Composable () -> Unit = {
                IconButton({ panelOpen = true }) { Icon(Icons.AutoMirrored.Outlined.Toc, "Contents, pages, bookmarks and notes") }
            }
            val menus: @Composable () -> Unit = {
                        Box {
                            IconButton({ viewOpen = true }) { Icon(Icons.Outlined.Tune, "View") }
                            DropdownMenu(viewOpen, { viewOpen = false }) {
                                Text("Page color", Modifier.padding(16.dp, 8.dp, 16.dp, 2.dp), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                listOf("day" to "Day", "gray" to "Gray paper", "night" to "Night").forEach { (m, label) ->
                                    DropdownMenuItem({ Text(label) }, { vm.setPage(m) },
                                        trailingIcon = { if (mode == m) Icon(Icons.Outlined.Check, null) })
                                }
                                HorizontalDivider()
                                if (isPdf) {
                                    DropdownMenuItem({ Text("Page by page (swipe sideways)") }, { flip = !flip; saveView(); viewOpen = false },
                                        leadingIcon = { Icon(Icons.Outlined.AutoStories, null) },
                                        trailingIcon = { if (flip) Icon(Icons.Outlined.Check, null) })
                                    DropdownMenuItem({ Text(if (wide) "Two pages side by side" else "Two pages side by side (turn the phone sideways)") },
                                        { spreadOn = !spreadOn; saveView(); viewOpen = false },
                                        leadingIcon = { Icon(Icons.Outlined.ImportContacts, null) },
                                        trailingIcon = { if (spreadOn) Icon(Icons.Outlined.Check, null) })
                                    if (spreadOn) DropdownMenuItem({ Text("First page alone (book covers)") }, { firstAlone = !firstAlone; saveView(); viewOpen = false },
                                        trailingIcon = { if (firstAlone) Icon(Icons.Outlined.Check, null) })
                                }
                                DropdownMenuItem({ Text("Full screen") }, { full = true; viewOpen = false },
                                    leadingIcon = { Icon(Icons.Outlined.Fullscreen, null) })
                                DropdownMenuItem({ Text("Keep the screen on") }, { keepAwake = !keepAwake; saveView() },
                                    leadingIcon = { Icon(Icons.Outlined.LightMode, null) },
                                    trailingIcon = { if (keepAwake) Icon(Icons.Outlined.Check, null) })
                            }
                        }
                        Box {
                            IconButton({ menuOpen = true }) { Icon(Icons.Default.MoreVert, "More") }
                            DropdownMenu(menuOpen, { menuOpen = false }) {
                                DropdownMenuItem({ Text("Study this chapter (quiz or flashcards)") }, { menuOpen = false; studyHere() },
                                    leadingIcon = { Icon(Icons.Outlined.School, null) })
                                DropdownMenuItem({ Text(if (nbOpen == null) "Open a notebook beside the book" else "Close the notebook") }, {
                                    menuOpen = false; if (nbOpen == null) nbPick = true else { nbOpen = null; nbFull = false }
                                }, leadingIcon = { Icon(Icons.Outlined.EditNote, null) })
                                DropdownMenuItem({ Text("What the app read on this page") }, {
                                    menuOpen = false; scope.launch { readText = withContext(Dispatchers.IO) { vm.pageText(book, current) } }
                                }, leadingIcon = { Icon(Icons.Outlined.FindInPage, null) })
                                DropdownMenuItem({ Text("Read this book again") }, { menuOpen = false; vm.reindex(book) },
                                    leadingIcon = { Icon(Icons.Outlined.Refresh, null) })
                                DropdownMenuItem({ Text("Export text for an online AI…") }, { menuOpen = false; textOpen = true },
                                    leadingIcon = { Icon(Icons.Outlined.Description, null) })
                                if (isPdf) {
                                    HorizontalDivider()
                                    DropdownMenuItem({ Text("Save a copy with my notes") }, {
                                        menuOpen = false; saveJob.value = ExportJob(null, true, book.name); createPdf.launch(TitleKit.safeFile("${book.name} (notes)") + ".pdf")
                                    }, leadingIcon = { Icon(Icons.Outlined.SaveAlt, null) })
                                    DropdownMenuItem({ Text("Export pages, a chapter or parts…") }, { menuOpen = false; exportOpen = true },
                                        leadingIcon = { Icon(Icons.Outlined.IosShare, null) })
                                    DropdownMenuItem({ Text("Rename book…") }, { menuOpen = false; renameOpen = true },
                                        leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                                    DropdownMenuItem({ Text("Draw with finger") }, { vm.toggleFingerDraw(); menuOpen = false },
                                        leadingIcon = { Icon(Icons.Outlined.TouchApp, null) },
                                        trailingIcon = { if (vm.fingerDraw) Icon(Icons.Outlined.Check, null) })
                                }
                            }
                        }
            }
            if (!full) Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    expandedHeight = if (land) 52.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
                    title = { Text(book.name, maxLines = if (land) 1 else 2, overflow = TextOverflow.Ellipsis,
                        style = if (land) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium) },
                    navigationIcon = { IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    actions = { if (land) { pill(); Spacer(Modifier.width(4.dp)); quick() }; toc(); menus() })
                if (!land) Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    pill()
                    Spacer(Modifier.weight(1f))
                    quick()
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        bottomBar = {
            if (annotate && isPdf && pen.place == "bottom") Column(Modifier.navigationBarsPadding()) { penBar(false, false) }
        }
    ) { pad ->
        Row(Modifier.padding(pad).fillMaxSize()) {
        if (annotate && isPdf && pen.place == "left") penBar(true, false)
        Column(Modifier.weight(1f).fillMaxHeight().background(pageBg(mode))) {
            if (annotate && isPdf && pen.place == "top") penBar(false, false)
            if (annotate && isPdf) picked?.let { (_, ids) -> SelectionBar(ids.size, { copyPicked() }, { remove(ids) }, { picked = null }) }
            ExportCard(vm)
            // is this book fully searchable yet?
            val live = vm.books.firstOrNull { it.id == book.id }
            if (live != null && (!live.done || live.pages < 0)) Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(Modifier.fillMaxWidth().padding(12.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(when {
                        live.pages == -2 -> live.error ?: "This is a copy of another book in your library, so it's searched only once."
                        live.pages < 0 -> "AI search couldn't read this book. ${live.error ?: ""}"
                        live.pages > 0 -> "Still reading this book for search: ${unit} ${live.progress} of ${live.pages} (${live.progress * 100 / live.pages}%). Pages after that can't be searched yet."
                        else -> "This book hasn't been read for search yet. Sync your library to start."
                    }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (live.pages == -1) TextButton({ vm.reindex(live) }) { Text("Read again") }
                }
            }
            if (searchOpen) Surface(tonalElevation = 2.dp) {
                // find bar: ▲ ▼ step through the matches on the page; the list groups them by chapter
                fun runSearch() {
                    if (query.isBlank()) { results = null; return }
                    scope.launch {
                        results = withContext(Dispatchers.IO) { vm.findInBook(book.id, query, phrase, whole) }
                        matchIdx = 0; listOpen = true
                    }
                }
                fun jump(i: Int) {
                    val rs = results ?: return
                    if (rs.isEmpty()) return
                    matchIdx = (i + rs.size) % rs.size
                    mark = rs[matchIdx].page to Db.terms(query); go(rs[matchIdx].page)
                }
                Column {
                    Row(Modifier.padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(query, { query = it }, Modifier.weight(1f).padding(vertical = 6.dp), placeholder = { Text("Search this book") },
                            singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = ""; results = null }) { Icon(Icons.Default.Close, "Clear") } })
                        val rs = results
                        if (!rs.isNullOrEmpty()) {
                            Text("${matchIdx + 1} of ${rs.size}", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelMedium)
                            IconButton({ jump(matchIdx - 1) }, Modifier.size(40.dp)) { Icon(Icons.Outlined.KeyboardArrowUp, "Previous match") }
                            IconButton({ jump(matchIdx + 1) }, Modifier.size(40.dp)) { Icon(Icons.Outlined.KeyboardArrowDown, "Next match") }
                            IconButton({ listOpen = !listOpen }, Modifier.size(40.dp)) {
                                Icon(Icons.AutoMirrored.Filled.List, if (listOpen) "Hide the list" else "Show all matches",
                                    tint = if (listOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(phrase, { phrase = !phrase; runSearch() }, { Text("Exact phrase") })
                        FilterChip(whole, { whole = !whole; runSearch() }, { Text("Whole word") })
                    }
                    if (query.isBlank() && vm.recentSearches.isNotEmpty()) LazyRow(contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(vm.recentSearches) { r -> AssistChip({ query = r; runSearch() }, { Text(r, maxLines = 1) }) }
                    }
                    results?.let { rs ->
                        val hl = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                        if (rs.isEmpty()) Text(
                            if (live != null && !live.done && live.pages > 0) "No matches in ${unit} 1–${live.progress} (the part read so far)." else "No matches.",
                            Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                        else if (listOpen) LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            if (live != null && !live.done && live.pages > 0) item {
                                Text("Pages 1–${live.progress} searched; the rest are still being read.", Modifier.padding(12.dp, 4.dp),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            // grouped by chapter/section
                            rs.withIndex().groupBy { it.value.label ?: "" }.forEach { (label, group) ->
                                if (label.isNotEmpty()) item {
                                    Text("$label · ${group.size}", Modifier.padding(12.dp, 8.dp, 12.dp, 2.dp), style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                items(group) { (i, m) ->
                                    Row(Modifier.fillMaxWidth().clickable { jump(i) }.background(if (i == matchIdx) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                                        .padding(12.dp, 8.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant) {
                                            Text("$unit ${m.page}", Modifier.padding(8.dp, 2.dp), style = MaterialTheme.typography.labelSmall)
                                        }
                                        Text(buildAnnotatedString {
                                            var on = false
                                            m.snippet.forEach { ch ->
                                                when (ch) {
                                                    '\u0001' -> on = true
                                                    '\u0002' -> on = false
                                                    else -> if (on) withStyle(SpanStyle(background = hl, fontWeight = FontWeight.SemiBold)) { append(ch) } else append(ch)
                                                }
                                            }
                                        }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            passage?.let { p ->
                Card(Modifier.padding(8.dp).heightIn(max = 140.dp)) {
                    Row {
                        Text(highlightText(p, req.terms, MaterialTheme.colorScheme.tertiaryContainer),
                            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), style = MaterialTheme.typography.bodySmall)
                        IconButton({ passage = null }) { Icon(Icons.Default.Close, "Hide passage") }
                    }
                }
            }
            val drawing = annotate && isPdf
            // while drawing or selecting with a finger, one finger belongs to the pen, not to zoom/pan
            val penFinger by rememberUpdatedState(drawing && (vm.fingerDraw || pen.tool in FINGER_TOOLS))
            val drawingNow by rememberUpdatedState(drawing)
            val selecting by rememberUpdatedState(sel != null)
            val flipNow by rememberUpdatedState(flip)
            var lastTap by remember { mutableStateOf(0L to Offset.Zero) }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(Unit) {
                // two fingers: zoom and pan. One hand: double-tap to zoom in/out, double-tap and slide up/down
                // to zoom gradually, and one finger slides a zoomed page sideways (up/down still scrolls)
                fun maxX() = (scale - 1f) * size.width / 2f
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    // while marking, the S Pen only draws: it never moves or zooms the page
                    val stylus = drawingNow && (down.type == PointerType.Stylus || down.type == PointerType.Eraser)
                    val second = !stylus && down.uptimeMillis - lastTap.first < viewConfiguration.doubleTapTimeoutMillis &&
                        (down.position - lastTap.second).getDistance() < 60.dp.toPx() && !penFinger
                    var moved = false; var multi = false; var quick = false; var upAt = down.uptimeMillis
                    do {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = ev.changes.count { it.pressed }
                        if (pressed >= 2 && !stylus) {
                            multi = true
                            scale = (scale * ev.calculateZoom()).coerceIn(1f, 4f)
                            ox = (ox + ev.calculatePan().x).coerceIn(-maxX(), maxX())
                            ev.changes.forEach { it.consume() }
                        } else if (pressed == 1 && !multi && !penFinger && !stylus) {
                            val c = ev.changes.first { it.pressed }
                            val d = c.position - down.position
                            if (d.getDistance() > viewConfiguration.touchSlop) moved = true
                            if (second && (quick || (moved && abs(d.y) > abs(d.x)))) {
                                quick = true
                                scale = (scale * exp((c.position.y - c.previousPosition.y) / 250f)).coerceIn(1f, 4f)
                                ox = ox.coerceIn(-maxX(), maxX())
                                ev.changes.forEach { it.consume() }
                            } else if (scale > 1f && !selecting) {
                                // sideways only; not consumed, so the list still scrolls up and down
                                ox = (ox + c.position.x - c.previousPosition.x).coerceIn(-maxX(), maxX())
                            }
                        }
                        ev.changes.firstOrNull()?.let { upAt = it.uptimeMillis }
                    } while (ev.changes.any { it.pressed })
                    when {
                        moved || multi || quick -> lastTap = 0L to Offset.Zero
                        second -> {
                            lastTap = 0L to Offset.Zero
                            if (scale > 1.1f) { scale = 1f; ox = 0f }
                            else {
                                // zoom in around the tapped spot
                                val s = 2.5f; scale = s
                                ox = ((size.width / 2f - down.position.x) * (s - 1f)).coerceIn(-maxX(), maxX())
                                val dy = (down.position.y - size.height / 2f) * (s - 1f) / s
                                if (!flipNow) scope.launch { list.scrollBy(dy) }
                            }
                        }
                        else -> lastTap = upAt to down.position
                    }
                    if (scale < 1.05f) { scale = 1f; ox = 0f }
                }
            }) {
                val pageItem: @Composable (Int, Boolean) -> Unit = { i, fit ->
                    val page = i + 1
                    val m = mark?.takeIf { it.first == page }?.second
                    val pageAnnots = annots.filter { it.page == page }
                    when (doc) {
                        is PdfDoc -> PdfPage(doc, i, m, mode, book, pageAnnots, drawing, pen, vm.fingerDraw,
                            read = !annotate, fit = fit, part = if (spread) 0.5f else 1f, zoom = scale, sel = sel, onSel = { sel = it }, onLink = { followLink(it) }, onRef = { followRef(it) },
                            onStroke = { st, c -> add(Annot(0, book.id, page, "ink", Ink.encode(st.tool, st.width, st.pts, st.pr), "", "", c)) },
                            revealed = revealed.toSet(), picked = picked?.takeIf { it.first == page }?.second ?: emptySet(),
                            onMask = { r -> add(Annot(0, book.id, page, "mask", Ink.rectJson(r), "", "", 0xFFB0BEC5.toInt())) },
                            onToggleMask = { a -> if (a.id in revealed) revealed.remove(a.id) else revealed.add(a.id) },
                            onSticky = { p -> add(Annot(0, book.id, page, "sticky", Ink.rectJson(RectF(p.x, p.y, p.x + 0.04f, p.y + 0.03f)), "", "", 0xFFFFD54F.toInt()), openNote = true) },
                            onLasso = { poly -> picked = (page to pageAnnots.filter { a -> Ink.points(a).let { pts -> pts.isNotEmpty() && pts.all { PenGeometry.inside(poly, it) } } }.map { it.id }.toSet()).takeIf { it.second.isNotEmpty() } },
                            onMove = { d -> reshape { Ink.moved(it, d) } },
                            onScale = { o, k -> reshape { Ink.transformed(it, o, k, Offset.Zero) } },
                            onErase = { pts -> remove(pageAnnots.filter { Ink.hit(it, pts, 0.025f) }.map { it.id }) },
                            onSelect = { r ->
                                scope.launch {
                                    val text = withContext(Dispatchers.IO) { doc.textIn(page - 1, r) ?: PdfTools.textIn(ctx, Uri.parse(book.uri), page, r) }
                                    add(Annot(0, book.id, page, "rect", Ink.rectJson(r), text, "", Ink.HIGHLIGHT), openNote = true)
                                }
                            },
                            onTapNote = { noteFor = it })
                        is TextDoc -> TextSection(doc.sections[i], m, mode, vm.textScale, pageAnnots, doc.rich?.getOrNull(i), doc.zip,
                            onHighlight = { s, e, note ->
                                add(Annot(0, book.id, page, "texthl", Ink.rangeJson(s, e), doc.sections[i].substring(s, e), "", Ink.HIGHLIGHT), note)
                            },
                            onAsk = { t -> onAsk("Explain this passage from \"${book.name}\" ($unit $page): \"$t\"") })
                    }
                }
                val slotView: @Composable (Int, Boolean) -> Unit = { k, fit ->
                    val ps = slots.getOrElse(k) { emptyList() }
                    if (!spread) ps.firstOrNull()?.let { pageItem(it, fit) }
                    else Row(Modifier.fillMaxWidth().then(if (fit) Modifier.fillMaxHeight() else Modifier),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (ps.size == 1) Spacer(Modifier.weight(0.5f))
                        ps.forEach { p -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { pageItem(p, fit) } }
                        if (ps.size == 1) Spacer(Modifier.weight(0.5f))
                    }
                }
                val zoomed = Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = ox)
                if (flip) HorizontalPager(pager, zoomed, beyondViewportPageCount = if (spread) 0 else 1,
                    userScrollEnabled = scale <= 1f && !(drawing && (vm.fingerDraw || pen.tool in FINGER_TOOLS))) { k ->
                    // a whole page fits the screen; text books scroll within their section
                    if (isPdf) Box(Modifier.fillMaxSize().padding(4.dp), contentAlignment = Alignment.Center) { slotView(k, true) }
                    else Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { slotView(k, false) }
                } else LazyColumn(zoomed, state = list,
                    userScrollEnabled = !(drawing && (vm.fingerDraw || pen.tool in FINGER_TOOLS)),
                    verticalArrangement = Arrangement.spacedBy(if (isPdf) 6.dp else 0.dp)) {
                    items(slots.size) { k -> slotView(k, false) }
                }
                // after following a link or reference: one tap back
                backTo?.let { b ->
                    Surface(Modifier.align(Alignment.BottomStart).padding(12.dp), shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.secondaryContainer, shadowElevation = 4.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ go(b); backTo = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Back to ${if (isPdf) "p." else unit} $b")
                            }
                            IconButton({ backTo = null }, Modifier.size(36.dp)) { Icon(Icons.Default.Close, "Dismiss", Modifier.size(16.dp)) }
                        }
                    }
                }
                // selected text in reading view
                val selNow = sel
                if (selNow != null && doc is PdfDoc) SelectionBar(Modifier.align(Alignment.TopCenter).padding(top = if (full) 48.dp else 0.dp),
                    onNotebook = {
                        scope.launch {
                            val t = withContext(Dispatchers.IO) { doc.chars(selNow.page)?.let { TextSel.text(it, selNow.start, selNow.end) } ?: "" }
                            val pg = selNow.page + 1
                            toNote = NoteKit.clip(t, vm.pageLabel(Hit(book.id, book.name, book.uri, pg, "", book.kind, if (book.poffset != 0 && pg - book.poffset > 0) pg - book.poffset else 0)), book.id, pg)
                            sel = null
                        }
                    },
                    onCopy = {
                        scope.launch {
                            val t = withContext(Dispatchers.IO) { doc.chars(selNow.page)?.let { TextSel.text(it, selNow.start, selNow.end) } ?: "" }
                            ctx.getSystemService(android.content.ClipboardManager::class.java)
                                ?.setPrimaryClip(android.content.ClipData.newPlainText(book.name, t))
                            android.widget.Toast.makeText(ctx, "Copied", android.widget.Toast.LENGTH_SHORT).show()
                            sel = null
                        }
                    },
                    onHighlight = { note ->
                        scope.launch {
                            val c = withContext(Dispatchers.IO) { doc.chars(selNow.page) } ?: return@launch
                            val rects = TextSel.lines(c, selNow.start, selNow.end)
                            if (rects.isNotEmpty()) add(Annot(0, book.id, selNow.page + 1, "hl", Ink.rectsJson(rects),
                                TextSel.text(c, selNow.start, selNow.end), "", Ink.HIGHLIGHT), openNote = note)
                            sel = null
                        }
                    },
                    onAsk = {
                        scope.launch {
                            val t = withContext(Dispatchers.IO) { doc.chars(selNow.page)?.let { TextSel.text(it, selNow.start, selNow.end) } ?: "" }
                            sel = null
                            if (t.isNotBlank()) onAsk("Explain this passage from \"${book.name}\" (p. ${selNow.page + 1}): \"${t.take(600)}\"")
                        }
                    },
                    onFind = {
                        scope.launch {
                            val t = withContext(Dispatchers.IO) { doc.chars(selNow.page)?.let { TextSel.text(it, selNow.start, selNow.end) } ?: "" }
                            sel = null
                            if (t.isNotBlank()) {
                                query = t.take(80); phrase = true; searchOpen = true
                                results = withContext(Dispatchers.IO) { vm.findInBook(book.id, query, true, whole) }
                                matchIdx = 0; listOpen = true
                            }
                        }
                    },
                    onClose = { sel = null })
                if (full) FilledTonalIconButton({ full = false }, Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Icon(Icons.Outlined.FullscreenExit, "Exit full screen")
                }
                if (scale > 1f && sel == null) FilledTonalButton({ scale = 1f; ox = 0f }, Modifier.align(Alignment.BottomEnd).padding(12.dp)) { Text(if (flip) "Fit page" else "Fit width") }
                if (annotate && isPdf && pen.place == "float") FloatingPenBar(pen) { penBar(false, true) }
            }
        }
        if (annotate && isPdf && pen.place == "right") penBar(true, false)
        }
    } }, nbFull)

    if (nbPick) PickNotebookDialog(vm.notes, { nbPick = false }) { nbPick = false; nbOpen = it }
    toNote?.let { clip -> AddToNoteDialog(vm.notes, clip, { toNote = null }) { msg -> toNote = null; android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show() } }

    readText?.let { t ->
        AlertDialog(onDismissRequest = { readText = null }, title = { Text("What the app read on ${unit} $current") },
            text = {
                Column {
                    Text("This is the text the AI searches. If it looks like gibberish, the PDF's text layer is broken: tap \"Read this book again\" and the app will read the page images instead.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Text(t, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton({ readText = null }) { Text("Close") } })
    }
    if (jumpOpen && count > 0) JumpDialog(count, unit, current, { jumpOpen = false }) { go(it) }
    studyAsk?.let { (a, b, t) -> MakeStudyDialog(vm, book, a, b, t) { studyAsk = null } }
    if (renameOpen) RenameBookDialog(vm, book) { renameOpen = false }
    if (textOpen) AiTextDialog(vm, book) { textOpen = false }
    if (exportOpen) ExportDialog(vm, book, count, current, { exportOpen = false }) { job ->
        exportOpen = false
        saveJob.value = job
        if (job.parts != null) pickFolder.launch(null)
        else createPdf.launch((if (job.pages == null) TitleKit.safeFile(job.title) else TitleKit.partName(job.title, job.pages.first()..job.pages.last())) + ".pdf")
    }
    noteFor?.let { a ->
        NoteDialog(a, onDismiss = { noteFor = null },
            onSave = { note ->
                val i = annots.indexOfFirst { it.id == a.id }
                if (i >= 0) annots[i] = annots[i].copy(note = note)
                scope.launch(Dispatchers.IO) { vm.setNote(a.id, note) }
                noteFor = null
            },
            onDelete = { remove(listOf(a.id)); noteFor = null })
    }
}

@Composable
private fun PdfPage(
    doc: PdfDoc, i: Int, terms: List<String>?, mode: String, book: Book, pageAnnots: List<Annot>,
    drawing: Boolean, pen: PenState, finger: Boolean,
    read: Boolean, fit: Boolean, part: Float = 1f, zoom: Float = 1f, sel: Sel?, onSel: (Sel?) -> Unit, onLink: (Pdfium.Link) -> Unit, onRef: (Pair<String, List<String>>) -> Unit,
    onStroke: (Ink.Stroke, Int) -> Unit, onErase: (List<Offset>) -> Unit, onSelect: (RectF) -> Unit, onTapNote: (Annot) -> Unit,
    revealed: Set<Long> = emptySet(), picked: Set<Long> = emptySet(), onMask: (RectF) -> Unit = {}, onToggleMask: (Annot) -> Unit = {},
    onSticky: (Offset) -> Unit = {}, onLasso: (List<Offset>) -> Unit = {}, onMove: (Offset) -> Unit = {}, onScale: (Offset, Float) -> Unit = { _, _ -> },
) {
    val tool = pen.tool
    val ctx = LocalContext.current
    // drawn a little sharper than the screen; half as wide when two pages share the screen
    val w = with(LocalDensity.current) { (LocalConfiguration.current.screenWidthDp.dp.toPx() * 1.3f * part).toInt().coerceIn(500, 1800) }
    val aspect by produceState(1.414f, i) { value = withContext(Dispatchers.IO) { doc.aspect(i) } }
    val bmp by produceState<Bitmap?>(doc.cached(i, w), i, terms) {
        // a quick low-detail page first while scrolling fast, then the sharp one
        if (value == null) withContext(Dispatchers.IO) { doc.render(i, w / 3) }?.let { if (value == null) value = it }
        val plain = withContext(Dispatchers.IO) { doc.render(i, w) }
        value = plain
        if (plain != null && !terms.isNullOrEmpty())
            withContext(Dispatchers.IO) { doc.highlight(i, terms, plain) ?: doc.highlightPdfium(i, terms, plain) ?: highlightPage(ctx, Uri.parse(book.uri), i + 1, terms, plain) }?.let { value = it }
    }
    val annotsNow by rememberUpdatedState(pageAnnots)
    val pickedNow by rememberUpdatedState(picked)
    var live by remember { mutableStateOf<Ink.Stroke?>(null) }
    var area by remember { mutableStateOf<RectF?>(null) }
    var lasso by remember { mutableStateOf<List<Offset>?>(null) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    var scaleBy by remember { mutableFloatStateOf(1f) }
    var scaleAt by remember { mutableStateOf(Offset.Zero) }
    // reading view: where each letter is, and the page's links (loaded only when needed)
    val chars by produceState<Pdfium.PageChars?>(null, i, read) { value = if (read) withContext(Dispatchers.IO) { doc.chars(i) } else null }
    val links by produceState(emptyList<Pdfium.Link>(), i, read) { value = if (read) withContext(Dispatchers.IO) { doc.links(i) } else emptyList() }
    var box by remember { mutableStateOf(IntSize.Zero) }
    // gestures outlive a recomposition: they read the latest selection and actions through these
    val selNow by rememberUpdatedState(sel)
    val onSelNow by rememberUpdatedState(onSel)
    val onLinkNow by rememberUpdatedState(onLink)
    val onRefNow by rememberUpdatedState(onRef)
    val onNoteNow by rememberUpdatedState(onTapNote)
    val gestures = when {
        drawing -> Modifier.pointerInput(tool, finger) {
            awaitEachGesture {
                val pageAnnots = annotsNow; val picked = pickedNow
                val down = awaitFirstDown(requireUnconsumed = false)
                val stylus = down.type == PointerType.Stylus || down.type == PointerType.Eraser
                if (tool !in FINGER_TOOLS && !stylus && !finger) return@awaitEachGesture
                down.consume()
                fun norm(o: Offset) = Offset((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
                val t = if (down.type == PointerType.Eraser) PenTool.ERASER else tool
                val start = norm(down.position)
                val pts = arrayListOf(start)
                // the S Pen's pressure at each point (the pen gets thicker the harder you press)
                val usePr = t == PenTool.PEN && pen.pressure && stylus
                val prs = arrayListOf(down.pressure)
                // picked marks: drag the frame's corner to resize them, inside the frame to move them
                val frame = if (t == PenTool.LASSO && picked.isNotEmpty()) Ink.selBounds(pageAnnots, picked) else null
                val resizing = frame != null && (start - frame.bottomRight).getDistance() < 0.04f
                val moving = frame != null && !resizing && frame.inflate(0.03f).contains(start)
                var snapped = false
                val width = if (t == PenTool.ERASER) 0.01f else pen.width
                val name = if (t == PenTool.ERASER) "er" else pen.inkName
                while (true) {
                    // pen: holding still for a moment tidies the drawing into a line or shape
                    val ev = if (t == PenTool.PEN && !snapped && pts.size > 3) withTimeoutOrNull(600) { awaitPointerEvent() } else awaitPointerEvent()
                    if (ev == null) { snapped = true; live = Ink.Stroke(name, width, PenGeometry.snap(pts)); continue }
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    val p = norm(ch.position); ch.consume()
                    if ((p - pts.last()).getDistance() > 0.004f) { pts += p; prs += ch.pressure }
                    when (t) {
                        PenTool.AREA, PenTool.MASK -> area = RectF(minOf(start.x, p.x), minOf(start.y, p.y), maxOf(start.x, p.x), maxOf(start.y, p.y))
                        PenTool.SHAPE -> live = Ink.Stroke("pen", width, PenGeometry.shape(pen.shape, start, p))
                        PenTool.LASSO -> when {
                            resizing -> { val f = frame!!; scaleBy = ((p - f.topLeft).getDistance() / (f.bottomRight - f.topLeft).getDistance().coerceAtLeast(1e-4f)).coerceIn(0.2f, 5f); scaleAt = f.topLeft }
                            moving -> shift = p - start
                            else -> lasso = pts.toList()
                        }
                        PenTool.PEN -> if (!snapped) live = Ink.Stroke(name, width, pts.toList(), if (usePr) prs.toList() else null)
                        PenTool.HL -> live = Ink.Stroke(name, width, if (pen.straightHl) PenGeometry.straighten(pts) else pts.toList())
                        PenTool.ERASER -> live = Ink.Stroke(name, width, pts.toList())
                        else -> {}
                    }
                }
                val tap = pts.size < 3 && (pts.last() - start).getDistance() < 0.01f
                val stroke = live
                live = null; lasso = null
                when (t) {
                    PenTool.AREA -> { area?.takeIf { it.width() > 0.02f && it.height() > 0.005f }?.let(onSelect); area = null }
                    PenTool.MASK -> {
                        val r = area; area = null
                        if (tap || r == null || r.width() < 0.02f) pageAnnots.lastOrNull { it.type == "mask" && Ink.box(it)?.contains(start.x, start.y) == true }?.let(onToggleMask)
                        else onMask(r)
                    }
                    PenTool.NOTE -> if (tap) pageAnnots.lastOrNull { it.type == "sticky" && Ink.box(it)?.let { r -> RectF(r).apply { inset(-0.01f, -0.01f) }.contains(start.x, start.y) } == true }
                        ?.let(onTapNote) ?: onSticky(start)
                    PenTool.LASSO -> when {
                        resizing -> { val k = scaleBy; val o = scaleAt; scaleBy = 1f; if (kotlin.math.abs(k - 1f) > 0.02f) onScale(o, k) }
                        moving -> { val d = shift; shift = Offset.Zero; if (d.getDistance() > 0.002f) onMove(d) }
                        else -> onLasso(if (pts.size > 4) pts else emptyList())
                    }
                    PenTool.ERASER -> onErase(pts)
                    PenTool.SHAPE -> stroke?.let { onStroke(it, pen.shapeColor) }
                    else -> if (stroke != null && stroke.pts.size > 1) onStroke(stroke, pen.color)
                }
            }
        }
        // reading view: hold a word to select it; tap a link, a highlight or a "Table 765.3" reference
        read -> Modifier.pointerInput(i, chars, links, pageAnnots) {
            detectTapGestures(
                onDoubleTap = { },  // zooming is done by the reader around the pages
                onLongPress = { o ->
                    chars?.let { c -> TextSel.hit(c, o.x / size.width, o.y / size.height)?.let { k -> TextSel.word(c, k).let { w -> onSelNow(Sel(i, w.first, w.last)) } } }
                },
                onTap = { o ->
                    val x = o.x / size.width; val y = o.y / size.height
                    val link = links.firstOrNull { it.rect.contains(x, y) }
                    val note = pageAnnots.firstOrNull { a -> Ink.boxes(a).any { it.contains(x, y) } || (a.type == "sticky" && Ink.box(a)?.contains(x, y) == true) }
                    val mask = pageAnnots.lastOrNull { a -> a.type == "mask" && Ink.box(a)?.contains(x, y) == true }
                    val ref = chars?.let { c -> TextSel.hit(c, x, y, strict = true)?.let { TextSel.reference(c, it) } }
                    when {
                        selNow != null -> onSelNow(null)
                        mask != null -> onToggleMask(mask)
                        link != null -> onLinkNow(link)
                        note != null -> onNoteNow(note)
                        ref != null -> onRefNow(ref)
                    }
                })
        }
        pageAnnots.any { it.type in setOf("rect", "hl", "mask", "sticky") } -> Modifier.pointerInput(pageAnnots) {
            detectTapGestures { o ->
                val x = o.x / size.width; val y = o.y / size.height
                val mask = pageAnnots.lastOrNull { a -> a.type == "mask" && Ink.box(a)?.contains(x, y) == true }
                if (mask != null) onToggleMask(mask)
                else pageAnnots.firstOrNull { a -> Ink.boxes(a).any { it.contains(x, y) } || (a.type == "sticky" && Ink.box(a)?.contains(x, y) == true) }?.let(onTapNote)
            }
        }
        else -> Modifier
    }
    val shape = if (fit) Modifier.aspectRatio(1f / aspect, matchHeightConstraintsFirst = true) else Modifier.fillMaxWidth().aspectRatio(1f / aspect)
    val selRects = remember(sel, chars) { val c = chars; if (sel != null && sel.page == i && c != null) TextSel.lines(c, sel.start, sel.end) else emptyList() }
    val selColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
    Box(shape.onSizeChanged { box = it }.background(if (mode == "day") Color.White else pageBg(mode)).then(gestures)) {
        bmp?.let {
            Image(it.asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxSize(),
                colorFilter = when (mode) { "night" -> INVERT; "gray" -> GRAY; else -> null })
        }
        Canvas(Modifier.matchParentSize()) {
            Ink.draw(this, pageAnnots, live, if (live?.tool == "er") 0xFF9E9E9E.toInt() else if (tool == PenTool.SHAPE) pen.shapeColor else pen.color,
                revealed, picked, shift, lasso = lasso, scale = scaleBy, origin = scaleAt)
            area?.let { r -> drawRect(Color(0x55FFD600), Offset(r.left * size.width, r.top * size.height), Size(r.width() * size.width, r.height() * size.height)) }
            selRects.forEach { r -> drawRect(selColor, Offset(r.left * size.width, r.top * size.height), Size(r.width() * size.width, r.height() * size.height)) }
        }
        // drag handles at both ends of the selection
        val c = chars
        if (sel != null && sel.page == i && c != null && selRects.isNotEmpty()) {
            val cc: Pdfium.PageChars = c
            fun at(k: Int, first: Boolean) = if (!cc.has(k)) null else Offset(if (first) cc.left(k) else cc.right(k), cc.bottom(k))
            val forward = sel.a <= sel.b
            val s0: Sel = sel
            at(s0.a, forward)?.let { p -> SelHandle(p, box, zoom) { x, y -> TextSel.hit(cc, x, y)?.let { onSel(s0.copy(a = it)) } } }
            at(s0.b, !forward)?.let { p -> SelHandle(p, box, zoom) { x, y -> TextSel.hit(cc, x, y)?.let { onSel(s0.copy(b = it)) } } }
        }
    }
}

/**
 * A small round handle under one end of a text selection; drag it to change the selection.
 * The pages are zoomed as a whole, so the handle is shrunk by the zoom to stay the same size on screen.
 */
@Composable
private fun SelHandle(at: Offset, box: IntSize, zoom: Float, onMove: (Float, Float) -> Unit) {
    val z = zoom.coerceAtLeast(1f)
    val touch = 36.dp / z           // the area that catches the finger
    val dot = 14.dp / z             // what you see
    val half = with(LocalDensity.current) { touch.toPx() / 2f }
    val lift = with(LocalDensity.current) { 10.dp.toPx() / z }
    val pos = remember { mutableStateOf(Offset.Zero) }
    val start by rememberUpdatedState(Offset(at.x * box.width, at.y * box.height))
    val size by rememberUpdatedState(box)
    val move by rememberUpdatedState(onMove)
    val liftNow by rememberUpdatedState(lift)
    Box(Modifier.offset { IntOffset((at.x * box.width - half).roundToInt(), (at.y * box.height).roundToInt()) }
        .size(touch)
        .pointerInput(Unit) {
            detectDragGestures(onDragStart = { pos.value = start }) { ch, d ->
                ch.consume()
                pos.value += d
                val sz = size
                if (sz.width > 0 && sz.height > 0) move(pos.value.x / sz.width, (pos.value.y - liftNow) / sz.height)
            }
        }) {
        // a thin stem up to the text, then the dot
        Box(Modifier.align(Alignment.TopCenter).width(2.dp / z).height(dot / 2).background(MaterialTheme.colorScheme.primary))
        Box(Modifier.align(Alignment.TopCenter).padding(top = dot / 3).size(dot).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
    }
}

/** What to do with selected text: copy, highlight, add a note, ask the AI, or find it in the book. */
@Composable
private fun SelectionBar(modifier: Modifier, onCopy: () -> Unit, onHighlight: (Boolean) -> Unit, onAsk: () -> Unit, onFind: () -> Unit, onClose: () -> Unit,
                         onNotebook: (() -> Unit)? = null) {
    Surface(modifier.padding(12.dp), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable fun action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
                Column(Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icon, null, Modifier.size(20.dp)); Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
            action(Icons.Outlined.ContentCopy, "Copy", onCopy)
            action(Icons.Outlined.BorderColor, "Highlight") { onHighlight(false) }
            action(Icons.Outlined.EditNote, "Note") { onHighlight(true) }
            action(Icons.Outlined.AutoAwesome, "Ask AI", onAsk)
            action(Icons.Outlined.Search, "Find", onFind)
            onNotebook?.let { action(Icons.Outlined.Book, "Notebook", it) }
            IconButton(onClose, Modifier.size(36.dp)) { Icon(Icons.Default.Close, "Clear selection", Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun TextSection(text: CharSequence, terms: List<String>?, mode: String, scale: Float, pageAnnots: List<Annot>,
                        rich: RichSection?, zip: BookZip?,
                        onHighlight: (Int, Int, Boolean) -> Unit, onAsk: (String) -> Unit = {}) {
    val fg = when (mode) { "night" -> 0xFFDDDDDD.toInt(); "gray" -> 0xFFD6D6D6.toInt(); else -> MaterialTheme.colorScheme.onSurface.toArgb() }
    val bg = when (mode) { "night" -> 0xFF000000.toInt(); "gray" -> 0xFF3A3D41.toInt(); else -> MaterialTheme.colorScheme.surface.toArgb() }
    val density = LocalDensity.current
    val textPx = with(density) { (17f * scale).sp.toPx() }
    val shown = remember(text, terms, pageAnnots, rich, bg, textPx) {
        SpannableStringBuilder(text).also { sb ->
            if (rich != null) runCatching { RichSpans.apply(rich, sb, bg, textPx, density.density) }
            pageAnnots.filter { it.type == "texthl" }.forEach { a ->
                highlightRange(a, sb)?.let { r -> sb.setSpan(BackgroundColorSpan(0x77FFD600), r.first, r.last + 1, 0) }
            }
            if (!terms.isNullOrEmpty()) Regex("[A-Za-z0-9]+").findAll(sb).forEach { m ->
                if (terms.any { Db.matches(m.value, it) }) sb.setSpan(BackgroundColorSpan(0x99FFAB40.toInt()), m.range.first, m.range.last + 1, 0)
            }
        }
    }
    if (rich != null && zip != null) {
        RichSectionView(rich, shown, bg, fg, 17f * scale, zip, onHighlight, onAsk)
        HorizontalDivider()
        return
    }
    val callback = rememberUpdatedState(onHighlight)
    val ask = rememberUpdatedState(onAsk)
    AndroidView(factory = { c ->
        TextView(c).apply {
            setTextIsSelectable(true); setPadding(48, 32, 48, 32); setLineSpacing(0f, 1.25f)
            customSelectionActionModeCallback = object : ActionMode.Callback {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    menu.add(0, 1, 0, "Highlight"); menu.add(0, 2, 0, "Add note"); menu.add(0, 3, 0, "Ask AI"); return true
                }
                override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    if (item.itemId !in 1..3) return false
                    val s = minOf(selectionStart, selectionEnd); val e = maxOf(selectionStart, selectionEnd)
                    if (e > s) { if (item.itemId == 3) ask.value(text.substring(s, e).take(600)) else callback.value(s, e, item.itemId == 2) }
                    mode.finish(); return true
                }
                override fun onDestroyActionMode(mode: ActionMode) {}
            }
        }
    }, update = { it.text = shown; it.setTextColor(fg); it.setBackgroundColor(bg); it.textSize = 17f * scale }, modifier = Modifier.fillMaxWidth())
    HorizontalDivider()
}

@Composable
private fun NoteDialog(a: Annot, onDismiss: () -> Unit, onSave: (String) -> Unit, onDelete: () -> Unit) {
    var note by remember { mutableStateOf(a.note) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Highlight") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (a.text.isNotBlank()) Text("“${a.text.take(400)}”", Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Your note (optional)") }, minLines = 2)
            }
        },
        confirmButton = { TextButton({ onSave(note.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onDelete) { Text("Delete highlight") } })
}

@Composable
private fun JumpDialog(count: Int, unit: String, current: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var t by remember { mutableStateOf("") }
    var slide by remember { mutableFloatStateOf(current.toFloat()) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Go to $unit") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(t, { s -> t = s.filter { it.isDigit() }; t.toIntOrNull()?.let { slide = it.coerceIn(1, count).toFloat() } }, singleLine = true,
                    label = { Text("1 – $count") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                // or slide through the whole book
                if (count > 1) {
                    Slider(slide, { slide = it; t = it.toInt().toString() }, valueRange = 1f..count.toFloat())
                    Text("$unit ${slide.toInt()} of $count", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton({ t.toIntOrNull()?.let { onGo(it.coerceIn(1, count)) }; onDismiss() }) { Text("Go") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/** Contents · Pages · Bookmarks · Notes, as a full screen (scrolls normally). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderPanel(vm: MainVM, book: Book, doc: Doc, annots: List<Annot>, bookmarks: List<Bookmark>, current: Int,
                        onGo: (Int) -> Unit, onClose: () -> Unit, onDeleteAnnot: (Annot) -> Unit,
                        onDeleteBookmark: (Bookmark) -> Unit, onNote: (Annot) -> Unit, onStudy: (Int, Int, String) -> Unit = { _, _, _ -> }) {
    BackHandler(onBack = onClose)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val unit = Formats.unit(book.kind)
    var tab by remember { mutableIntStateOf(0) }
    val chapters = remember { mutableStateListOf<Chapter>() }
    var outline by remember { mutableStateOf<List<Triple<Int, String, Int>>?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    var addOpen by remember { mutableStateOf(false) }
    var confirmAuto by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    suspend fun reload() {
        val (c, o) = withContext(Dispatchers.IO) {
            vm.chapters(book.id) to when (doc) {
                is PdfDoc -> PdfTools.outline(ctx, Uri.parse(book.uri))
                is TextDoc -> List(doc.count) { Triple(it + 1, doc.title(it), 0) }
            }
        }
        chapters.clear(); chapters.addAll(c); outline = o
    }
    LaunchedEffect(Unit) { reload() }

    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            title = { Text(book.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
            navigationIcon = { IconButton(onClose) { Icon(Icons.Default.Close, "Close") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val tabs = listOf("Contents", "Pages", "Bookmarks", "Notes")
            TabRow(tab, containerColor = MaterialTheme.colorScheme.background) {
                tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t, maxLines = 1) }) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        if (doc is PdfDoc) item {
                            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton({ addOpen = true }, enabled = working == null) { Text("Add chapter at p. $current") }
                                FilledTonalButton({ confirmAuto = true }, enabled = working == null) {
                                    Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Auto-create")
                                }
                            }
                        }
                        working?.let { w -> item {
                            Column(Modifier.padding(16.dp, 0.dp)) {
                                Text(w, style = MaterialTheme.typography.bodySmall); LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                            }
                        } }
                        if (chapters.isNotEmpty()) {
                            item {
                                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Your chapters", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    TextButton({ editing = !editing }) { Text(if (editing) "Done" else "Edit") }
                                }
                            }
                            itemsIndexed(chapters) { k, c ->
                                ContentRow(c.title, c.page, 0, unit, { onGo(c.page) },
                                    onLong = { onStudy(c.page, ((chapters.getOrNull(k + 1)?.page ?: (c.page + 10)) - 1).coerceIn(c.page, minOf(c.page + 59, doc.count)), c.title) },
                                    trailing = if (editing) ({
                                        IconButton({ chapters.remove(c); scope.launch(Dispatchers.IO) { vm.deleteChapter(c.id) } }) {
                                            Icon(Icons.Outlined.Delete, "Delete chapter", tint = MaterialTheme.colorScheme.error)
                                        }
                                    }) else null)
                            }
                        }
                        val o = outline
                        if (o == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                        else if (o.isNotEmpty()) {
                            item {
                                Text(if (doc is PdfDoc) "Book's contents" else "Sections", Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp),
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            item {
                                Text("Tip: press and hold a chapter to make a quiz or flashcards from it.", Modifier.padding(16.dp, 0.dp, 16.dp, 6.dp),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            itemsIndexed(o) { k, (p, t, depth) ->
                                ContentRow(t, p, depth, unit, { onGo(p) }, onLong = {
                                    val next = o.drop(k + 1).firstOrNull { it.third <= depth && it.first > p }?.first
                                    onStudy(p, ((next ?: (p + 10)) - 1).coerceIn(p, minOf(p + 59, doc.count)), t)
                                })
                            }
                        } else if (chapters.isEmpty()) item {
                            EmptyState(Icons.AutoMirrored.Outlined.Toc, "No contents list in this PDF",
                                "Tap Auto-create to build chapters (the AI model makes them more accurate), or add your own with Add chapter.")
                        }
                    }
                    1 -> when (doc) {
                        is PdfDoc -> PageGrid(doc, current, onGo)
                        is TextDoc -> LazyColumn(Modifier.fillMaxSize()) {
                            items(doc.count) { i -> ContentRow(doc.title(i), i + 1, 0, unit, { onGo(i + 1) }) }
                        }
                    }
                    2 -> if (bookmarks.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyState(Icons.Outlined.BookmarkBorder, "No bookmarks yet", "Tap the bookmark icon at the top of a page to save your place.")
                    } else LazyColumn(Modifier.fillMaxSize()) {
                        items(bookmarks.sortedBy { it.page }) { b ->
                            ContentRow(b.title, b.page, 0, unit, { onGo(b.page) }, trailing = {
                                IconButton({ onDeleteBookmark(b) }) { Icon(Icons.Outlined.BookmarkRemove, "Remove bookmark") }
                            })
                        }
                    }
                    else -> {
                        val notes = annots.filter { it.type == "rect" || it.type == "hl" || it.type == "texthl" || (it.type == "sticky" && it.note.isNotBlank()) }
                        val drawings = annots.count { it.type == "ink" }
                        if (notes.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            EmptyState(Icons.AutoMirrored.Outlined.StickyNote2, "No notes or highlights yet",
                                if (doc is PdfDoc) "In Read, press and hold a word, drag the handles, then tap Highlight or Note."
                                else "Long-press text, then choose Highlight or Add note." +
                                    if (drawings > 0) "\n\n$drawings pen marks in this book." else "")
                        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (drawings > 0) item { Text("$drawings pen and highlighter marks in this book.", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            items(notes) { a ->
                                OutlinedCard(onClick = { onGo(a.page) }, colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            PagePill("$unit ${a.page}")
                                            Text("“${a.text.ifBlank { "(highlighted area)" }.take(200)}”", maxLines = 3, overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.bodyMedium)
                                            if (a.note.isNotBlank()) Text(a.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                        }
                                        IconButton({ onNote(a) }) { Icon(Icons.Outlined.EditNote, "Edit note") }
                                        IconButton({ onDeleteAnnot(a) }) { Icon(Icons.Outlined.Delete, "Delete highlight") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (addOpen) {
        var title by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { addOpen = false }, title = { Text("New chapter at p. $current") },
            text = { OutlinedTextField(title, { title = it }, label = { Text("Chapter title") }, singleLine = true) },
            confirmButton = {
                TextButton({
                    addOpen = false
                    scope.launch { withContext(Dispatchers.IO) { vm.addChapter(book.id, current, title.ifBlank { "Chapter at p. $current" }) }; reload() }
                }) { Text("Add") }
            },
            dismissButton = { TextButton({ addOpen = false }) { Text("Cancel") } })
    }
    if (confirmAuto) AlertDialog(onDismissRequest = { confirmAuto = false }, title = { Text("Create chapters automatically?") },
        text = {
            Text("The app looks for titles printed in large type" + (if (vm.aiReady) ", then the AI model picks the real chapter titles." else ". Load an AI model in Settings for better results.") +
                " This replaces your current chapters and can take a few minutes for big books.")
        },
        confirmButton = {
            TextButton({
                confirmAuto = false; working = "Starting…"
                scope.launch {
                    val n = withContext(Dispatchers.IO) { runCatching { vm.autoChapters(book) { working = it } }.getOrDefault(-1) }
                    working = null; reload()
                    android.widget.Toast.makeText(ctx, if (n >= 0) "$n chapters created" else "Couldn't create chapters", android.widget.Toast.LENGTH_SHORT).show()
                }
            }) { Text("Create") }
        },
        dismissButton = { TextButton({ confirmAuto = false }) { Text("Cancel") } })
}

/** A contents line: indented by level, page pill on the right. */
@Composable
private fun ContentRow(title: String, page: Int, depth: Int, unit: String, onClick: () -> Unit, trailing: (@Composable () -> Unit)? = null,
                       onLong: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLong).padding(start = (16 + depth * 18).dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = if (depth == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
            fontWeight = if (depth == 0) FontWeight.Medium else FontWeight.Normal,
            color = if (depth == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        PagePill("$unit $page")
        trailing?.invoke()
    }
}

/** Page thumbnails with a fast-scroll bar on the right. */
@Composable
private fun PageGrid(doc: PdfDoc, current: Int, onGo: (Int) -> Unit) {
    val grid = rememberLazyGridState((current - 1).coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    var drag by remember { mutableStateOf<Int?>(null) }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize().padding(end = 20.dp), state = grid, contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(doc.count) { i ->
                val here = i + 1 == current
                val thumb by produceState<Bitmap?>(null, i) { value = withContext(Dispatchers.IO) { doc.render(i, 220) } }
                Column(Modifier.clickable { onGo(i + 1) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().aspectRatio(0.72f).clip(RoundedCornerShape(8.dp)).background(Color.White)
                        .border(if (here) 2.dp else 1.dp, if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))) {
                        thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                    }
                    Spacer(Modifier.height(4.dp))
                    if (here) PagePill("${i + 1}") else Text("${i + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        // fast-scroll bar: drag to move through the pages
        BoxWithConstraints(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(24.dp)
            .pointerInput(doc.count) {
                fun page(y: Float) = ((y / size.height) * doc.count).toInt().coerceIn(0, doc.count - 1)
                detectVerticalDragGestures(onDragStart = { drag = page(it.y) }, onDragEnd = { drag = null }, onDragCancel = { drag = null }) { ch, _ ->
                    val p = page(ch.position.y); drag = p; scope.launch { grid.scrollToItem(p) }
                }
            }) {
            val frac = (grid.firstVisibleItemIndex.toFloat() / maxOf(1, doc.count - 1)).coerceIn(0f, 1f)
            Box(Modifier.align(Alignment.TopCenter).offset(y = (maxHeight - 40.dp) * frac).width(6.dp).height(40.dp)
                .clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = if (drag != null) 1f else 0.5f)))
        }
        drag?.let { p ->
            Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp) {
                Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val pv by produceState<Bitmap?>(null, p) { value = withContext(Dispatchers.IO) { doc.render(p, 160) } }
                    Box(Modifier.width(96.dp).aspectRatio(0.72f).clip(RoundedCornerShape(6.dp)).background(Color.White)) {
                        pv?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Page ${p + 1}", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** What to export: [pages] (null: all), or the book split into [parts]; [title] names the file(s). */
class ExportJob(val pages: List<Int>?, val notes: Boolean, val title: String, val parts: List<IntRange>? = null)

/** Choose what to export: whole book, a page range, one chapter, or the book in equal parts; and the file name. */
@Composable
private fun ExportDialog(vm: MainVM, book: Book, count: Int, current: Int, onDismiss: () -> Unit, onExport: (ExportJob) -> Unit) {
    var choice by remember { mutableIntStateOf(1) }
    var per by remember { mutableStateOf("100") }
    var title by remember { mutableStateOf(book.name) }
    var suggesting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // a long file name gets a short title to start with (you can change it)
    LaunchedEffect(book.id) { if (book.name == book.file.substringBeforeLast('.')) title = vm.suggestTitle(book, useAi = false) }
    val parts = TitleKit.parts(count, per.toIntOrNull() ?: 0)
    var from by remember { mutableStateOf("$current") }
    var to by remember { mutableStateOf("$current") }
    var withNotes by remember { mutableStateOf(true) }
    val chapters by produceState(emptyList<Chapter>(), book.id) { value = withContext(Dispatchers.IO) { vm.chapters(book.id) } }
    var chapterIdx by remember { mutableIntStateOf(0) }
    var chapterMenu by remember { mutableStateOf(false) }
    fun chapterPages(i: Int): List<Int> {
        val start = chapters[i].page
        val end = (chapters.getOrNull(i + 1)?.page?.minus(1) ?: count).coerceAtLeast(start)
        return (start..end).toList()
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Export to a new PDF") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Whole book", "Pages", "Chapter", "Split into equal parts").forEachIndexed { i, label ->
                    Row(Modifier.fillMaxWidth().selectable(choice == i, enabled = i != 2 || chapters.isNotEmpty()) { choice = i },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(choice == i, null, enabled = i != 2 || chapters.isNotEmpty())
                        Text(if (i == 2 && chapters.isEmpty()) "Chapter (make chapters in Contents first)" else label)
                    }
                }
                if (choice == 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(from, { s -> from = s.filter { it.isDigit() } }, Modifier.width(96.dp), label = { Text("From") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(to, { s -> to = s.filter { it.isDigit() } }, Modifier.width(96.dp), label = { Text("To") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("of $count")
                }
                if (choice == 3) Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(per, { s -> per = s.filter { it.isDigit() }.take(5) }, Modifier.width(120.dp), label = { Text("Pages each") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Text(if (parts.isEmpty()) "" else "${parts.size} PDFs", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (parts.size > 1) Text("p. ${parts.first().first}–${parts.first().last}, p. ${parts[1].first}–${parts[1].last}, … p. ${parts.last().first}–${parts.last().last}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (choice == 2 && chapters.isNotEmpty()) Box {
                    OutlinedButton({ chapterMenu = true }) {
                        Text(chapters[chapterIdx].title.trim().take(40) + " (p. ${chapterPages(chapterIdx).first()}–${chapterPages(chapterIdx).last()})", maxLines = 1)
                    }
                    DropdownMenu(chapterMenu, { chapterMenu = false }) {
                        chapters.forEachIndexed { i, c -> DropdownMenuItem({ Text("${c.title.trim().take(50)} · p. ${c.page}") }, { chapterIdx = i; chapterMenu = false }) }
                    }
                }
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("File name") }, maxLines = 3,
                    supportingText = { Text(if (choice == 3) "Each part ends with its pages, e.g. \"p1-100\"" else if (choice == 0) "" else "Ends with the pages, e.g. \"p${current}-${current}\"") })
                TextButton({
                    suggesting = true
                    scope.launch { title = vm.suggestTitle(book, useAi = true); suggesting = false }
                }, enabled = !suggesting, contentPadding = PaddingValues(0.dp)) {
                    Text(if (suggesting) "Suggesting…" else if (vm.modelReady) "✨ Suggest a short title (AI reads the first pages)" else "✨ Suggest a short title")
                }
                Row(Modifier.fillMaxWidth().clickable { withNotes = !withNotes }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(withNotes, { withNotes = it }); Text("Include my drawings, highlights and notes")
                }
                // rough time on a phone: about 1.5 MB of PDF per second
                val ctx = LocalContext.current
                val bytes by produceState(0L, book.uri) {
                    value = withContext(Dispatchers.IO) { runCatching { androidx.documentfile.provider.DocumentFile.fromSingleUri(ctx, Uri.parse(book.uri))?.length() ?: 0L }.getOrDefault(0L) }
                }
                val n = when (choice) {
                    0, 3 -> count
                    1 -> ((to.toIntOrNull() ?: 0) - (from.toIntOrNull() ?: 0) + 1).coerceIn(0, count)
                    else -> if (chapters.isNotEmpty()) chapterPages(chapterIdx).size else 0
                }
                if (bytes > 0 && count > 0 && n > 0) {
                    val secs = (bytes.toDouble() * n / count / 1_500_000 + 5).toInt()
                    Text("$n pages · about ${if (secs < 60) "under a minute" else "${(secs + 59) / 60} min"}. It runs in the background; progress shows in your notifications.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton({
                val name = TitleKit.safeFile(title.ifBlank { book.name })
                if (choice == 3) { onExport(ExportJob(null, withNotes, name, parts)); return@TextButton }
                val pages = when (choice) {
                    0 -> null
                    1 -> {
                        val a = (from.toIntOrNull() ?: 1).coerceIn(1, count); val b = (to.toIntOrNull() ?: a).coerceIn(1, count)
                        (minOf(a, b)..maxOf(a, b)).toList()
                    }
                    else -> chapterPages(chapterIdx)
                }
                onExport(ExportJob(pages, withNotes, name))
            }, enabled = choice != 3 || parts.size in 1..200) { Text(if (choice == 3) "Choose a folder" else "Choose where to save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}


/** A book's text as Markdown for Claude, ChatGPT or Gemini: much smaller than the PDF, with every page labelled. */
@Composable
fun AiTextDialog(vm: MainVM, book: Book, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var split by remember { mutableStateOf(false) }
    var per by remember { mutableStateOf("200") }
    var title by remember { mutableStateOf(book.name) }
    var msg by remember { mutableStateOf<String?>(null) }
    var noRefs by remember { mutableStateOf(false) }
    val size by produceState<Triple<Int, Int, Int>?>(null, book.id) { value = vm.textSize(book) }
    LaunchedEffect(book.id) { if (book.name == book.file.substringBeforeLast('.')) title = vm.suggestTitle(book, useAi = false) }
    fun go(uri: Uri?, parts: Int?) { if (uri != null) { msg = "Saving…"; scope.launch { msg = vm.exportText(book, uri, TitleKit.safeFile(title.ifBlank { book.name }), parts, refs = !noRefs) } } }
    val one = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { go(it, null) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { runCatching { ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        go(uri, per.toIntOrNull()?.takeIf { it > 0 })
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Export text for an online AI") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("A Markdown file (.md) with the text the app read, every page labelled so the AI can cite it. Upload it to Claude, ChatGPT or Gemini " +
                    "instead of the PDF: far smaller. Pictures are not included.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (size == null) Text("Getting the text ready…", style = MaterialTheme.typography.bodyMedium)
                size?.let { (pages, tokens) ->
                    Text(if (pages == 0) "This book hasn't been read yet." else "$pages pages · ${AiText.size(tokens)}", style = MaterialTheme.typography.bodyMedium)
                }
                size?.let { (_, tokens, short) ->
                    if (short < tokens * 0.97) Row(Modifier.fillMaxWidth().clickable { noRefs = !noRefs }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(noRefs, null); Spacer(Modifier.width(8.dp))
                        Text("Leave out the reference lists: ${AiText.size(short)} instead. Tables and figures stay; the citation numbers in the text lose their list.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(Modifier.fillMaxWidth().selectable(!split) { split = false }, verticalAlignment = Alignment.CenterVertically) { RadioButton(!split, null); Text("One file") }
                Row(Modifier.fillMaxWidth().selectable(split) { split = true }, verticalAlignment = Alignment.CenterVertically) { RadioButton(split, null); Text("Split into parts") }
                if (split) {
                    OutlinedTextField(per, { v -> per = v.filter { it.isDigit() }.take(5) }, Modifier.width(140.dp), label = { Text("Pages each") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    size?.let { (pages, all, short) -> val tokens = if (noRefs) short else all; per.toIntOrNull()?.takeIf { it > 0 && pages > 0 }?.let { n ->
                        val parts = (pages + n - 1) / n
                        Text("$parts files, ${AiText.size(tokens / parts)} each on average", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } }
                }
                Text("A whole textbook is often too long for one chat: split it, upload the parts you need, or add them all to a project.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("File name") }, maxLines = 3)
                msg?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = {
            TextButton({ if (split) folder.launch(null) else one.launch(TitleKit.safeFile(title.ifBlank { book.name }) + ".md") },
                enabled = (size?.first ?: 0) > 0 && msg != "Saving…") { Text(if (split) "Choose a folder" else "Choose where to save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Close") } })
}
