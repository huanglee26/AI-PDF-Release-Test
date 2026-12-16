package com.makitian.aipdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.combinedClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Cover thumbnails, made once and cached. */
object Covers {
    fun get(ctx: Context, b: Book): Bitmap? = runCatching {
        val f = File(ctx.cacheDir, "covers/${b.id}_${b.uri.hashCode()}.jpg")
        if (f.exists()) return BitmapFactory.decodeFile(f.path)
        File(ctx.cacheDir, "covers/${b.id}_${b.uri.hashCode()}.png").takeIf { it.exists() }?.let { return BitmapFactory.decodeFile(it.path) }
        val bmp = when (b.kind) {
            "pdf" -> ctx.contentResolver.openFileDescriptor(Uri.parse(b.uri), "r")!!.use { fd ->
                PdfRenderer(fd).use { r ->
                    r.openPage(0).use { p ->
                        Bitmap.createBitmap(300, (p.height * 300f / p.width).toInt(), Bitmap.Config.ARGB_8888).also {
                            it.eraseColor(android.graphics.Color.WHITE)
                            p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }
            "epub" -> Formats.epubCover(ctx, Uri.parse(b.uri), 300)
            else -> null
        } ?: return null
        f.parentFile?.mkdirs(); f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bmp
    }.getOrNull()
}

@Composable
fun LibraryScreen(vm: MainVM, modifier: Modifier, open: (Book) -> Unit) {
    var q by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Book?>(null) }
    val shelves = vm.shelves
    val list = vm.books.filter { (shelves.isEmpty() || it.category in shelves) && (it.name.contains(q, true) || it.file.contains(q, true)) }
    Column(modifier.fillMaxSize()) {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(12.dp, 8.dp), placeholder = { Text("Find a book") },
            leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, shape = RoundedCornerShape(24.dp))
        ExportCard(vm)
        if (vm.books.isEmpty())
            Text("No books yet. Open the menu ☰ and tap Add folder or Add files.", Modifier.padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Adaptive(108.dp), contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(list, key = { it.id }) { b -> BookTile(b, onLongClick = { renaming = b }) { open(b) } }
        }
    }
    renaming?.let { b -> RenameBookDialog(vm, b) { renaming = null } }
}

/** Your own name for a book, with a suggested short title (the file keeps its name). */
@Composable
fun RenameBookDialog(vm: MainVM, b: Book, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(b.name) }
    var folder by remember { mutableStateOf(b.category) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Name and folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name in AI-PDF") }, maxLines = 3)
                TextButton({ busy = true; scope.launch { name = vm.suggestTitle(b, useAi = true); busy = false } }, enabled = !busy,
                    contentPadding = PaddingValues(0.dp)) { Text(if (busy) "Suggesting…" else "✨ Suggest a short title") }
                Text("File: ${b.file}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("Only the name shown in the app changes; the file isn't renamed. Clear the box to use the file name again.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(folder, { folder = it }, Modifier.fillMaxWidth(), label = { Text("Folder in AI-PDF") }, singleLine = true,
                    supportingText = { Text("Use / for a subfolder, like Medicine/Pediatrics. The file isn't moved. Clear the box to sort it automatically.") })
            }
        },
        confirmButton = { TextButton({ vm.renameBook(b, name, folder); onDismiss() }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun BookTile(b: Book, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val cover by produceState<Bitmap?>(null, b.id, b.uri) { value = withContext(Dispatchers.IO) { Covers.get(ctx, b) } }
    // press and hold: rename
    Column(Modifier.combinedClickable(onLongClick = onLongClick, onClick = onClick)) {
        Card(Modifier.fillMaxWidth().aspectRatio(0.7f), elevation = CardDefaults.cardElevation(4.dp)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                cover?.let { Image(it.asImageBitmap(), b.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    ?: Text(b.name, Modifier.padding(10.dp), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 6)
                if (b.kind != "pdf") Text(b.kind.uppercase(), Modifier.align(Alignment.TopStart).padding(6.dp),
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(b.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(when { !b.done && b.pages > 0 -> "indexing… ${b.progress} / ${b.pages}"; !b.done -> "waiting to index"; b.pages == -2 -> "duplicate, read once"; b.pages < 0 -> "couldn't read (open it to see why)"
                    else -> "${b.pages} " + Formats.unitPlural(b.kind) },
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
