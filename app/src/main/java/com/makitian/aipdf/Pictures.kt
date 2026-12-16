package com.makitian.aipdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A small copy of a picture for the grid (a fraction of the memory of the full one). */
private fun thumb(f: File, width: Int): Bitmap? = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(f.path, o)
    var s = 1; while (o.outWidth / (s * 2) >= width) s *= 2
    BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
}.getOrNull()

/**
 * Pictures: every page picture the app made (figures and tables the AI read, pages shown in answers and results), newest
 * first. Open one to go to its page, keep it (clearing the cache won't remove it), add it to a notebook, share it, or save
 * it to the Gallery when that's turned on in Settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PicturesScreen(vm: MainVM, onOpen: (Book, Int) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var keptOnly by remember { mutableStateOf(false) }
    val all by produceState<List<PicStore.Pic>?>(null, tick) { value = withContext(Dispatchers.IO) { vm.pictures() } }
    val list = all.orEmpty().filter { !keptOnly || it.kept }
    var open by remember { mutableStateOf<PicStore.Pic?>(null) }
    fun bookOf(p: PicStore.Pic) = vm.books.firstOrNull { it.id == p.fileId }
    fun label(p: PicStore.Pic) = (bookOf(p)?.name ?: "A removed book") + ", " + Formats.unit(bookOf(p)?.kind ?: "pdf") + " " + p.page
    Scaffold(topBar = {
        TopAppBar(title = { Text("Pictures") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 12.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(!keptOnly, { keptOnly = false }, { Text("All (${all?.size ?: 0})") })
                FilterChip(keptOnly, { keptOnly = true }, { Text("⭐ Kept (${all?.count { it.kept } ?: 0})") })
            }
            if (all != null && list.isEmpty()) Text(if (keptOnly) "Nothing kept yet. Open a picture and tap Keep." else
                "No pictures yet. They appear when the AI reads a figure or table page, or when a result shows a page.",
                Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(list, key = { it.file.path }) { p ->
                    val bmp by produceState<Bitmap?>(null, p.file.path) { value = withContext(Dispatchers.IO) { thumb(p.file, 360) } }
                    Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = p }.background(MaterialTheme.colorScheme.surfaceContainer).padding(6.dp)) {
                        Box(Modifier.fillMaxWidth().height(180.dp).background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(4.dp)), contentAlignment = Alignment.TopCenter) {
                            bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) }
                        }
                        Text((if (p.kept) "⭐ " else "") + label(p), style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
    open?.let { p0 ->
        var p by remember(p0) { mutableStateOf(p0) }
        var toNote by remember { mutableStateOf(false) }
        val big by produceState<Bitmap?>(null, p.file.path) { value = withContext(Dispatchers.IO) { thumb(p.file, 1400) } }
        Dialog({ open = null }, DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize().padding(8.dp), shape = RoundedCornerShape(12.dp)) {
                Column {
                    Text(label(p), Modifier.padding(12.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).background(androidx.compose.ui.graphics.Color.White)) {
                        big?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth) }
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        bookOf(p)?.let { b -> TextButton({ open = null; onOpen(b, p.page) }) { Text("Open page") } }
                        TextButton({ scope.launch { p = withContext(Dispatchers.IO) { if (p.kept) vm.unkeepPicture(p) else vm.keepPicture(p) }; tick++ } }) {
                            Text(if (p.kept) "Don't keep" else "⭐ Keep")
                        }
                        if (bookOf(p) != null) TextButton({ toNote = true }) { Text("Add to notebook") }
                        TextButton({ Figures.share(ctx, label(p), p.file) }) { Text("Share") }
                        if (vm.galleryOn) TextButton({
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { vm.saveToGallery(p, label(p)) }
                                Toast.makeText(ctx, if (ok) "Saved to Gallery (Pictures/AI-PDF)" else "Couldn't save (needs Android 10 or later)", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("Save to Gallery") }
                        TextButton({ scope.launch { withContext(Dispatchers.IO) { vm.deletePicture(p) }; open = null; tick++ } }) { Text("Delete") }
                        TextButton({ open = null }) { Text("Close") }
                    }
                }
            }
        }
        // notebooks hold text and drawings: the picture goes in as a link that opens the page
        if (toNote) AddToNoteDialog(vm.notes, "📷 " + NoteKit.link(label(p) + " (picture)", p.fileId, p.page), { toNote = false }) { msg ->
            toNote = false; Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }
}
