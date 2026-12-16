package aipdf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** A small copy of a picture for the grid. */
private fun thumbPc(f: File, width: Int): ImageBitmap? = runCatching {
    val img = ImageIO.read(f) ?: return null
    if (img.width <= width) return img.toComposeImageBitmap()
    val h = (img.height * width.toDouble() / img.width).toInt().coerceAtLeast(1)
    BufferedImage(width, h, BufferedImage.TYPE_INT_RGB).apply {
        createGraphics().apply {
            setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(img, 0, 0, width, h, null); dispose()
        }
    }.toComposeImageBitmap()
}.getOrNull()

/**
 * Pictures: every page picture the app made (figures and tables the AI read, pages shown in answers and results), newest
 * first. Open one to go to its page, keep it (clearing the cache won't remove it), add it to a notebook, save it as a file,
 * or save it to your Pictures folder when that's turned on in Settings.
 */
@Composable
fun PicturesScreen(s: AppState, onOpen: (Book, Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var keptOnly by remember { mutableStateOf(false) }
    val all by produceState<List<PicStore.Pic>?>(null, tick) { value = withContext(Dispatchers.IO) { s.pictures() } }
    val list = all.orEmpty().filter { !keptOnly || it.kept }
    var open by remember { mutableStateOf<PicStore.Pic?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    fun bookOf(p: PicStore.Pic) = s.books.firstOrNull { it.id == p.fileId }
    fun label(p: PicStore.Pic) = (bookOf(p)?.name ?: "A removed book") + ", " + Formats.unit(bookOf(p)?.kind ?: "pdf") + " " + p.page
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Pictures", style = MaterialTheme.typography.titleLarge)
            FilterChip(!keptOnly, { keptOnly = false }, { Text("All (${all?.size ?: 0})") })
            FilterChip(keptOnly, { keptOnly = true }, { Text("⭐ Kept (${all?.count { it.kept } ?: 0})") })
            msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
        if (all != null && list.isEmpty()) Text(if (keptOnly) "Nothing kept yet. Open a picture and click Keep." else
            "No pictures yet. They appear when the AI reads a figure or table page, or when a result shows a page.",
            Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Adaptive(190.dp), Modifier.fillMaxSize().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(list, key = { it.file.path }) { p ->
                val bmp by produceState<ImageBitmap?>(null, p.file.path) { value = withContext(Dispatchers.IO) { thumbPc(p.file, 400) } }
                Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = p }.background(MaterialTheme.colorScheme.surfaceContainer).padding(6.dp)) {
                    Box(Modifier.fillMaxWidth().height(220.dp).background(Color.White, RoundedCornerShape(4.dp)), contentAlignment = Alignment.TopCenter) {
                        bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) }
                    }
                    Text((if (p.kept) "⭐ " else "") + label(p), style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
    open?.let { p0 ->
        var p by remember(p0) { mutableStateOf(p0) }
        var toNote by remember { mutableStateOf(false) }
        val big by produceState<ImageBitmap?>(null, p.file.path) { value = withContext(Dispatchers.IO) { thumbPc(p.file, 1400) } }
        AlertDialog(onDismissRequest = { open = null }, title = { Text(label(p), maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Box(Modifier.widthIn(min = 600.dp, max = 900.dp).heightIn(max = 640.dp).verticalScroll(rememberScrollState()).background(Color.White)) {
                    big?.let { Image(it, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth) }
                }
            },
            confirmButton = {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    bookOf(p)?.let { b -> TextButton({ open = null; onOpen(b, p.page) }) { Text("Open page") } }
                    TextButton({ scope.launch { p = withContext(Dispatchers.IO) { if (p.kept) s.unkeepPicture(p) else s.keepPicture(p) }; tick++ } }) {
                        Text(if (p.kept) "Don't keep" else "⭐ Keep")
                    }
                    if (bookOf(p) != null) TextButton({ toNote = true }) { Text("Add to notebook") }
                    TextButton({ pickSave(TitleKit.safeFile(label(p)) + ".jpg")?.let { f -> runCatching { p.file.copyTo(f, true) }; msg = "Saved ${f.name}" } }) { Text("Save as…") }
                    if (s.galleryOn) TextButton({ msg = s.saveToPictures(p, label(p))?.let { "Saved to Pictures\\AI-PDF" } ?: "Couldn't save" }) { Text("Save to Pictures") }
                    TextButton({ scope.launch { withContext(Dispatchers.IO) { s.deletePicture(p) }; open = null; tick++ } }) { Text("Delete") }
                    TextButton({ open = null }) { Text("Close") }
                }
            })
        // notebooks hold text and drawings: the picture goes in as a link that opens the page
        if (toNote) AddToNoteDialog(s.notes, "📷 " + NoteKit.link(label(p) + " (picture)", p.fileId, p.page), { toNote = false }) { m -> toNote = false; msg = m }
    }
}
