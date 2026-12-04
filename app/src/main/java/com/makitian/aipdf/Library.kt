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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Cover thumbnails, made once and cached. */
object Covers {
    fun get(ctx: Context, b: Book): Bitmap? = runCatching {
        val f = File(ctx.cacheDir, "covers/${b.id}_${b.uri.hashCode()}.png")
        if (f.exists()) return BitmapFactory.decodeFile(f.path)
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
        f.parentFile?.mkdirs(); f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        bmp
    }.getOrNull()
}

@Composable
fun LibraryScreen(vm: MainVM, modifier: Modifier, open: (Book) -> Unit) {
    var q by remember { mutableStateOf("") }
    val list = vm.books.filter { (vm.category == null || it.category == vm.category) && it.name.contains(q, true) }
    Column(modifier.fillMaxSize()) {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(12.dp, 8.dp), placeholder = { Text("Find a book") },
            leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, shape = RoundedCornerShape(24.dp))
        ExportCard(vm)
        if (vm.books.isEmpty())
            Text("No books yet. Open the menu ☰ and choose your book folder.", Modifier.padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Adaptive(108.dp), contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(list, key = { it.id }) { b -> BookTile(b) { open(b) } }
        }
    }
}

@Composable
fun BookTile(b: Book, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val cover by produceState<Bitmap?>(null, b.id, b.uri) { value = withContext(Dispatchers.IO) { Covers.get(ctx, b) } }
    Column(Modifier.clickable(onClick = onClick)) {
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
