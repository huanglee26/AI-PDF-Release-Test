package aipdf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.*
import org.apache.pdfbox.pdmodel.PDDocument
import java.awt.Desktop
import java.io.File
import java.util.concurrent.Executors
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.UIManager
import javax.swing.filechooser.FileNameExtensionFilter


// ======================= Reader =======================
sealed interface Doc : AutoCloseable { val count: Int }

class PdfDoc(f: File) : Doc {
    private val doc: PDDocument = Formats.openPdf(f)
    private var closed = false
    override val count = doc.numberOfPages
    @Synchronized fun widthPt(i: Int) = if (closed) 612f else doc.getPage(i).cropBox.width
    @Synchronized fun aspect(i: Int) = if (closed) 1.414f else doc.getPage(i).cropBox.let { it.height / it.width }
    @Synchronized fun render(i: Int, scale: Float, terms: List<String>): ImageBitmap? =
        if (closed) null else Formats.renderPage(doc, i, scale, terms).toComposeImageBitmap()
    @Synchronized override fun close() { if (!closed) { closed = true; doc.close() } }
}

/** EPUB, Word and TXT books; Word and EPUB also keep their layout ([rich]) and pictures ([zip]). */
class TextDoc(val sections: List<String>, val rich: List<RichSection>? = null, val zip: java.util.zip.ZipFile? = null) : Doc {
    override val count = sections.size
    override fun close() { runCatching { zip?.close() } }
}

fun openText(f: File, kind: String): TextDoc = when (kind) {
    "docx" -> runCatching { Formats.docxRich(f).takeIf { it.isNotEmpty() }!!.let { r -> TextDoc(r.map { it.text }, r, java.util.zip.ZipFile(f)) } }
        .getOrElse { TextDoc(Formats.docxSections(f)) }
    "epub" -> runCatching {
        val r = Formats.epubChapterFiles(f).map { (dir, html) -> RichDoc.html(html, dir) }
        TextDoc(r.map { it.text }, r, java.util.zip.ZipFile(f))
    }.getOrElse { TextDoc(Formats.epubChapters(f)) }
    else -> TextDoc(Formats.txtParts(f))
}

private val INVERT = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))

@Composable
fun Reader(s: AppState, req: ReadReq, onClose: () -> Unit) {
    val res by produceState<Result<Doc>?>(null, req.book.id) {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(req.book.path)
                when (req.book.kind) { "epub", "txt", "docx" -> openText(f, req.book.kind); else -> PdfDoc(f) }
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
    ReaderBody(s, req, doc, onClose)
}

@Composable
private fun ReaderBody(s: AppState, req: ReadReq, doc: Doc, onClose: () -> Unit) {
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
    val scope = rememberCoroutineScope()
    val night = s.night
    LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex }.collect { s.saveLastPage(book.id, it + 1) } }
    fun go(n: Int) { if (count > 0) scope.launch { list.scrollToItem((n - 1).coerceIn(0, count - 1)) } }

    Column(Modifier.fillMaxSize().background(if (night) Color.Black else MaterialTheme.colorScheme.surface)) {
        Surface(tonalElevation = 2.dp) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(book.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text("${list.firstVisibleItemIndex + 1} / $count")
                OutlinedTextField(jump, { v -> jump = v.filter { it.isDigit() } }, Modifier.width(110.dp).onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { jump.toIntOrNull()?.let { go(it) }; true } else false
                }, placeholder = { Text("Go to") }, singleLine = true)
                OutlinedTextField(query, { query = it }, Modifier.width(240.dp).onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { results = s.findInBook(book.id, query); true } else false
                }, placeholder = { Text("Search this book") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
                if (doc is PdfDoc) {
                    OutlinedButton({ zoom = (zoom - 0.25f).coerceAtLeast(0.5f) }) { Text("−") }
                    Text("${(zoom * 100).toInt()}%")
                    OutlinedButton({ zoom = (zoom + 0.25f).coerceAtMost(3f) }) { Text("+") }
                }
                TextButton({ s.toggleNight() }) { Text(if (night) "Day" else "Night") }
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
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val pageW = 820.dp * zoom
            val colW = maxOf(maxWidth, pageW + 32.dp)
            Box(Modifier.fillMaxHeight().horizontalScroll(rememberScrollState())) {
                LazyColumn(Modifier.width(colW).fillMaxHeight(), state = list, horizontalAlignment = Alignment.CenterHorizontally,
                    contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(count) { i ->
                        val m = mark?.takeIf { it.first == i + 1 }?.second ?: emptyList()
                        when (doc) {
                            is PdfDoc -> {
                                val px = with(LocalDensity.current) { pageW.toPx() }
                                val bmp by produceState<ImageBitmap?>(null, i, m, zoom) {
                                    value = withContext(Dispatchers.IO) { doc.render(i, (px / doc.widthPt(i)).coerceIn(0.5f, 6f), m) }
                                }
                                Box(Modifier.width(pageW).aspectRatio(1f / doc.aspect(i)).background(if (night) Color.Black else Color.White)) {
                                    bmp?.let { Image(it, "Page ${i + 1}", Modifier.fillMaxSize(), colorFilter = if (night) INVERT else null) }
                                }
                            }
                            is TextDoc -> {
                                val sec = doc.rich?.getOrNull(i)
                                val page = if (night) 0xFF000000.toInt() else MaterialTheme.colorScheme.surface.toArgb()
                                val fg = if (night) 0xFFDDDDDD.toInt() else MaterialTheme.colorScheme.onSurface.toArgb()
                                if (sec != null && doc.zip != null) {
                                    val styled = remember(sec, m, page) { richText(sec, page, m, Color(0x99FFD600)) }
                                    RichSectionView(sec, styled, page, fg, doc.zip, minOf(pageW, 820.dp))
                                } else SelectionContainer {
                                    Text(highlightText(doc.sections[i], m, Color(0x99FFD600)), Modifier.width(minOf(pageW, 820.dp)).padding(16.dp),
                                        fontSize = 17.sp, lineHeight = 26.sp, color = Color(fg))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

