package com.makitian.aipdf

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.LocalLibrary
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private var vm: MainVM? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        enableEdgeToEdge()
        setContent { App(viewModel<MainVM>().also { vm = it }) }
    }
    // the AI model is released after a while in the background (frees memory) and ready again on return
    override fun onStart() { super.onStart(); vm?.onAppShown() }
    override fun onStop() { vm?.onAppHidden(); super.onStop() }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun App(vm: MainVM) {
    val sysDark = isSystemInDarkTheme()
    val dark = when (vm.theme) { "light" -> false; "dark", "gray" -> true; else -> sysDark }
    val scheme = when { vm.theme == "gray" -> AppTheme.Gray; dark -> AppTheme.Dark; else -> AppTheme.Light }
    val activity = LocalContext.current as? ComponentActivity
    LaunchedEffect(dark) {
        val t = android.graphics.Color.TRANSPARENT
        activity?.enableEdgeToEdge(
            statusBarStyle = if (dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t),
            navigationBarStyle = if (dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t))
    }
    MaterialTheme(colorScheme = scheme, typography = AppTheme.Type) {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * vm.textScale)) {
            val drawer = rememberDrawerState(DrawerValue.Closed)
            val scope = rememberCoroutineScope()
            var reading by remember { mutableStateOf<ReadReq?>(null) }
            var settings by remember { mutableStateOf(false) }
            var help by remember { mutableStateOf(false) }
            var tab by remember { mutableIntStateOf(0) }
            val view = LocalView.current
            DisposableEffect(vm.busy) { view.keepScreenOn = vm.busy; onDispose { view.keepScreenOn = false } }
            val open: (Hit, List<String>) -> Unit = { h, t -> vm.books.find { it.id == h.fileId }?.let { reading = ReadReq(it, h.page, t, h.text) } }

            // ask once for notifications, so background indexing can show its progress
            val notifAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
            LaunchedEffect(Unit) {
                if (android.os.Build.VERSION.SDK_INT >= 33 && activity != null &&
                    activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    runCatching { notifAsk.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
            }
            // a newer version on the releases page: offer it (checked at most once a day; can be turned off in Settings)
            LaunchedEffect(Unit) { vm.checkUpdate(false) }
            vm.update?.let { up ->
                if (vm.updatePopup && !settings) AlertDialog(onDismissRequest = { vm.updatePopup = false },
                    title = { Text("New version: AI-PDF ${up.tag}") },
                    text = {
                        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            Text("You have ${Updater.current(LocalContext.current)}. Updating keeps your books, notes and AI model. " +
                                "If you choose Not now, you can update later in Settings → Updates.", style = MaterialTheme.typography.bodyMedium)
                            if (up.notes.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text("What's new", style = MaterialTheme.typography.titleSmall)
                                Text(up.notes.replace(Regex("[*#`]"), "").take(1500), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    },
                    confirmButton = { TextButton({ vm.updatePopup = false; vm.installUpdate(up) }) { Text("Download") } },
                    dismissButton = { TextButton({ vm.updatePopup = false }) { Text("Not now") } })
            }
            // after a crash: offer to share what happened
            var report by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) { report = withContext(Dispatchers.IO) { CrashLog.takeReport() } }
            report?.let { rep ->
                val ctx = LocalContext.current
                // background reading restarts by itself: a short note instead of an alarming dialog
                if (CrashLog.backgroundOnly) AlertDialog(onDismissRequest = { report = null },
                    title = { Text("Reading restarted") },
                    text = { Text("Background reading stopped on a difficult page and restarted. It continues where it stopped; " +
                        "a page that keeps failing is read from its image, or skipped.", style = MaterialTheme.typography.bodySmall) },
                    confirmButton = { TextButton({ report = null }) { Text("OK") } },
                    dismissButton = { TextButton({ shareText(ctx, rep); report = null }) { Text("Share details") } })
                else AlertDialog(onDismissRequest = { report = null }, title = { Text("AI-PDF closed unexpectedly") },
                    text = { Text("Sorry about that. If it happened while reading a book, the app will read that book more carefully next time, and skip it if it happens again.\n\nShare the report so it can be fixed:\n\n" + rep.take(300) + "…",
                        style = MaterialTheme.typography.bodySmall) },
                    confirmButton = { TextButton({ shareText(ctx, rep); report = null }) { Text("Share report") } },
                    dismissButton = { TextButton({ report = null }) { Text("Close") } })
            }

            val r = reading
            vm.studyOpen?.let { id ->
                StudyScreen(vm, id, onPage = { f, p, t ->
                    vm.books.find { it.id == f }?.let { b -> vm.studyReturn = id; vm.studyOpen = null; reading = ReadReq(b, p, t, null) }
                }) { vm.closeStudy(id) }
            }
            // back from a page opened from a quiz returns to the quiz, at the same question
            if (r != null) Reader(vm, r, onAsk = { q -> reading = null; vm.studyReturn = null; tab = 0; vm.ask(q) },
                onSource = { h -> vm.books.find { it.id == h.fileId }?.let { reading = ReadReq(it, h.page, emptyList(), null) } }) {
                reading = null
                vm.studyReturn?.let { vm.studyReturn = null; vm.studyOpen = it }
            }
            else if (vm.picturesOpen) PicturesScreen(vm, onOpen = { b, p -> vm.picturesOpen = false; reading = ReadReq(b, p, emptyList(), null) }) { vm.picturesOpen = false }
            else if (help) HelpScreen { help = false }
            else if (settings) SettingsScreen(vm) { settings = false }
            else {
                // back: close the menu first, then return to Ask, then leave the app
                BackHandler(enabled = drawer.isOpen || tab != 0) { if (drawer.isOpen) scope.launch { drawer.close() } else tab = 0 }
                ModalNavigationDrawer(drawerState = drawer, drawerContent = {
                    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        DrawerContent(vm, { tab = 0; scope.launch { drawer.close() } }, { settings = true; scope.launch { drawer.close() } },
                            onHelp = { help = true; scope.launch { drawer.close() } })
                    }
                }) {
                    Scaffold(
                        containerColor = MaterialTheme.colorScheme.background,
                        topBar = {
                            // landscape with the keyboard open: hide the top bar so the question box has room
                            if (!(LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && WindowInsets.isImeVisible))
                            TopAppBar(
                                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                                title = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (tab == 0) Image(painterResource(R.drawable.logo_mark), null, Modifier.size(26.dp))
                                        if (tab == 0) Spacer(Modifier.width(8.dp))
                                        Text(listOf("AI-PDF", "Library", "Saved", "Calculators")[tab], fontWeight = FontWeight.SemiBold)
                                    }
                                },
                                navigationIcon = { IconButton({ scope.launch { drawer.open() } }) { Icon(Icons.Default.Menu, "Menu") } },
                                actions = {
                                    if (tab < 2) FilterPill(vm)
                                    if (tab == 0) IconButton({ vm.newChat() }) { Icon(Icons.Outlined.AddComment, "New chat") }
                                })
                        },
                        bottomBar = { if (!WindowInsets.isImeVisible) BottomBar(tab, vm.calcOn) { tab = it } }
                    ) { pad ->
                        val bar: @Composable () -> Unit = {
                            if (!WindowInsets.isImeVisible) ReadingBar(vm.busy, vm.status, vm.books.count { it.done }, vm.books.size, vm.readPart,
                                onOpen = { scope.launch { drawer.open() } }) { vm.sync() }
                        }
                        when (tab) {
                            0 -> Column(Modifier.padding(pad).consumeWindowInsets(pad)) {
                                bar()
                                Messages(vm, Modifier.weight(1f), open)
                                Composer(vm)
                            }
                            1 -> Column(Modifier.padding(pad)) { bar(); LibraryScreen(vm, Modifier.weight(1f)) { reading = ReadReq(it, null, emptyList(), null) } }
                            3 -> if (vm.calcOn) CalculatorsScreen(vm.medical, vm.calcFavs, vm.calcRecent, vm::toggleCalcFav, vm::usedCalc, Modifier.padding(pad)) else LaunchedEffect(Unit) { tab = 0 }
                            else -> SavedScreen(vm, Modifier.padding(pad), open)
                        }
                    }
                }
            }
        }
    }
}

/** Compact 56dp bottom navigation. */
@Composable
fun BottomBar(tab: Int, calculators: Boolean = true, onTab: (Int) -> Unit) {
    val items = listOfNotNull(
        Triple("Ask", Icons.Outlined.QuestionAnswer, Icons.Filled.QuestionAnswer),
        Triple("Library", Icons.Outlined.LocalLibrary, Icons.Filled.LocalLibrary),
        Triple("Saved", Icons.Outlined.BookmarkBorder, Icons.Filled.Bookmark),
        if (calculators) Triple("Calculators", Icons.Outlined.Calculate, Icons.Filled.Calculate) else null)
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().navigationBarsPadding().height(56.dp)) {
                items.forEachIndexed { i, (label, off, on) ->
                    val sel = tab == i
                    val c = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    Column(Modifier.weight(1f).fillMaxHeight().clickable { onTab(i) }, horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Icon(if (sel) on else off, label, tint = c, modifier = Modifier.size(22.dp))
                        Text(label, style = MaterialTheme.typography.labelSmall, color = c, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

/** "All books ▾" filter as a pill with a book icon. */
@Composable
fun FilterPill(vm: MainVM) {
    var open by remember { mutableStateOf(false) }
    var choose by remember { mutableStateOf(false) }
    if (choose) BookChooser(vm) { choose = false }
    Box {
        Surface(onClick = { open = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.MenuBook, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                val chosen = vm.chosenBooks
                Text(when {
                    chosen.size == 1 -> vm.books.firstOrNull { it.id in chosen }?.name ?: "1 book"
                    chosen.size > 1 -> "${chosen.size} books"
                    else -> SubjectKit.label(vm.categories(), vm.shelves) ?: "All books"
                }, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 120.dp))
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(20.dp))
            }
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("All books") }, { vm.allBooks(); open = false })
            // tick one or more folders (a folder ticks everything in it): the menu stays open until you tap outside it
            val cats = vm.categories()
            SubjectKit.tree(cats).forEach { c ->
                DropdownMenuItem({ Text(c.substringAfterLast('/'), Modifier.padding(start = (16 * c.count { it == '/' }).dp)) }, { vm.toggleShelf(c) },
                    leadingIcon = { Checkbox(vm.shelves.isNotEmpty() && vm.shelves.containsAll(SubjectKit.under(cats, c)), null) })
            }
            HorizontalDivider()
            vm.bookSets.forEach { (name, ids) -> DropdownMenuItem({ Text("📚 $name (${ids.size})") }, { vm.chooseBooks(ids); open = false }) }
            DropdownMenuItem({ Text("Choose books…") }, { open = false; choose = true },
                leadingIcon = { Icon(Icons.Outlined.Checklist, null) })
        }
    }
}

@Composable
fun DrawerContent(vm: MainVM, onChat: () -> Unit, onSettings: () -> Unit, onHelp: () -> Unit = {}) {
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) vm.addPlaces(listOf(it)) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) vm.addPlaces(it) }
    var removing by remember { mutableStateOf<List<String>?>(null) }
    var editing by remember { mutableStateOf(false) }
    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.logo_mark), null, Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
            Text("AI-PDF", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        }
        FilledTonalButton({ vm.newChat(); onChat() }, Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.AddComment, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("New chat")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Chats", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (vm.chats.isNotEmpty()) TextButton({ editing = !editing }) { Text(if (editing) "Done" else "Edit") }
        }
        if (vm.chats.isEmpty()) Text("Your past questions will appear here.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        vm.chats.take(30).forEach { c ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.title, Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { vm.openChat(c.id); onChat() }.padding(8.dp, 8.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (c.id == vm.chatId) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (c.id == vm.chatId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                if (editing) IconButton({ vm.deleteChat(c.id) }, Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Delete, "Delete chat", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Library", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // every place your books come from: folders, and single files as one line
        val (dirs, files) = vm.places.partition { vm.isFolder(it) }
        if (vm.places.isEmpty()) Text("No books added yet", style = MaterialTheme.typography.bodyMedium)
        (dirs.map { Indexer.placeName(it) to listOf(it) } + listOfNotNull(if (files.isEmpty()) null else Pair("${files.size} single file${if (files.size > 1) "s" else ""}", files))).forEach { (label, group) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconButton({ removing = group }, Modifier.size(32.dp), enabled = !vm.busy) { Icon(Icons.Default.Close, "Remove $label", Modifier.size(18.dp)) }
            }
        }
        removing?.let { group ->
            AlertDialog(onDismissRequest = { removing = null }, title = { Text("Remove from the library?") },
                text = { Text("The books in ${if (vm.isFolder(group[0])) "\"${Indexer.placeName(group[0])}\"" else "your ${group.size} single file${if (group.size > 1) "s" else ""}"} leave the app. " +
                    "The files stay on your phone, but highlights and notes you made in these books won't come back if you add them again.") },
                confirmButton = { TextButton({ vm.removePlaces(group); removing = null }) { Text("Remove") } },
                dismissButton = { TextButton({ removing = null }) { Text("Cancel") } })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ pickFolder.launch(null) }) { Text("Add folder") }
            OutlinedButton({ pickFiles.launch(arrayOf("application/pdf", "application/epub+zip", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain")) }) { Text("Add files") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // while reading: Sync starts over with a fresh folder scan; Stop pauses (progress is kept)
            OutlinedButton({ vm.sync(fresh = true) }, enabled = vm.places.isNotEmpty()) { Text("Sync") }
            if (vm.busy) OutlinedButton({ vm.stopReading() }) { Text("Stop") }
        }
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (vm.status.isNotEmpty()) Text(vm.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("${vm.books.size} books · PDF, EPUB, Word, TXT", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (vm.dlText != null) Text(vm.dlText ?: "", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onHelp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Outlined.HelpOutline, null)
            Spacer(Modifier.width(12.dp))
            Text("How to use", style = MaterialTheme.typography.titleSmall)
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.picturesOpen = true }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Image, null)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Pictures", style = MaterialTheme.typography.titleSmall)
                Text("Pages and figures the app has shown", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val fctx = LocalContext.current
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { Updater.openFeedback(fctx) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Feedback, null)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Send feedback", style = MaterialTheme.typography.titleSmall)
                Text("Report a problem or suggest an idea", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onSettings).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Settings, null)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Settings", style = MaterialTheme.typography.titleSmall)
                Text("AI model: ${vm.modelInfo}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun KindBadge(kind: String) {
    Box(Modifier.clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 5.dp, vertical = 2.dp)) {
        Text(kind.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun PagePill(text: String) {
    Box(Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp, vertical = 3.dp)) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

/** One source: number, book (2 lines), type badge and page pill. */
@Composable
fun SourceRow(n: Int, h: Hit, used: Boolean, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, Modifier.fillMaxWidth().alpha(if (used) 1f else 0.6f),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("$n", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            KindBadge(h.kind)
            Text(h.book, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // printed page number when the book has one, PDF page after it
            PagePill(if (h.printed > 0) "${Formats.unit(h.kind)} ${h.printed} · PDF ${h.page}" else "${Formats.unit(h.kind)} ${h.page}")
        }
    }
}

/** A chart/table/flowchart page shown in the chat; tap to zoom. */
@Composable
fun FigureCard(h: Hit, onOpenPage: () -> Unit) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, h.fileId, h.page) { value = withContext(Dispatchers.IO) { Figures.file(ctx, h)?.let { Figures.bitmap(it) } } }
    var zoom by remember { mutableStateOf(false) }
    var shown by rememberSaveable(h.fileId, h.page) { mutableStateOf(false) }
    val b = bmp ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // folded by default (one line); tap to show the page picture
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { shown = !shown }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Image, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Figure", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${h.book} · ${Formats.unit(h.kind)} ${h.page}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(if (shown) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (shown) "Hide figure" else "Show figure",
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (shown) {
            Image(b.asImageBitmap(), "Figure from ${h.book}, page ${h.page}",
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .background(Color.White).clickable { zoom = true }, contentScale = ContentScale.FillWidth)
            Text("Tap the picture to zoom", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (zoom) Dialog({ zoom = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var off by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        val tf = rememberTransformableState { _, z, pan, _ -> scale = (scale * z).coerceIn(1f, 6f); off = if (scale <= 1f) androidx.compose.ui.geometry.Offset.Zero else off + pan }
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            Box(Modifier.fillMaxSize().transformable(tf, canPan = { scale > 1f })
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { p ->
                    if (scale > 1.1f) { scale = 1f; off = androidx.compose.ui.geometry.Offset.Zero }
                    else { scale = 2.5f; off = (androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f) - p) * 1.5f }
                }) }, contentAlignment = Alignment.Center) {
                Image(b.asImageBitmap(), null, Modifier.fillMaxWidth().graphicsLayer(scaleX = scale, scaleY = scale, translationX = off.x, translationY = off.y),
                    contentScale = ContentScale.FillWidth)
                Row(Modifier.align(Alignment.TopEnd).systemBarsPadding().padding(8.dp)) {
                    FilledTonalButton({ zoom = false; onOpenPage() }) { Text("Open page") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalIconButton({ zoom = false }) { Icon(Icons.Default.Close, "Close") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Messages(vm: MainVM, modifier: Modifier, onSource: (Hit, List<String>) -> Unit) {
    val ctx = LocalContext.current
    val list = rememberLazyListState()
    val last = vm.msgs.lastOrNull()
    // follow the answer as it's written, unless you scroll up to read earlier messages
    var follow by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) follow = false }
    }
    LaunchedEffect(list) { snapshotFlow { list.canScrollForward }.collect { if (!it) follow = true } }
    LaunchedEffect(vm.msgs.size) { follow = true; if (vm.msgs.isNotEmpty()) list.scrollToItem(vm.msgs.lastIndex, Int.MAX_VALUE) }
    LaunchedEffect(last?.text?.length, last?.status) { if (follow && vm.msgs.isNotEmpty()) list.scrollToItem(vm.msgs.lastIndex, Int.MAX_VALUE) }
    if (vm.msgs.isEmpty()) {
        Column(modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Image(painterResource(R.drawable.logo_mark), null, Modifier.size(72.dp))
            Spacer(Modifier.height(16.dp))
            Text("Ask your books anything", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text("Textbooks, readings, manuals or notes. Answers come only from your own files, with the page they came from.\n\n" +
                "First time? Open the menu ☰ to add your books, then download an AI model in Settings.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        return
    }
    Box(modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        items(vm.msgs) { m ->
            if (m.user) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    Text(m.text, Modifier.widthIn(max = 300.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).padding(14.dp, 10.dp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (m.status.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                    Text(m.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val notFound = m.text.trimStart().startsWith("Not found")
                val results = ResultKit.isResults(m.text) && m.sources.isNotEmpty()
                if (results) {
                    // no AI model: the results themselves, grouped by book, with filters
                    val q = vm.msgs.getOrNull(vm.msgs.indexOf(m) - 1)?.text ?: ""
                    val ins = remember(m.sources) { vm.resultsIn(m.sources) }
                    val also = remember(q) { (Db.terms(Db.expand(q)) - Db.terms(q).toSet()).filter { it.length >= 3 } }
                    var calcOpen by remember { mutableStateOf(false) }
                    val shareScope = rememberCoroutineScope()
                    SearchResultsView(q, m.terms, ins, Formats::unit, also, onOpen = { r -> m.sources.getOrNull(r.rank)?.let { onSource(it, m.terms) } },
                        onSearch = { w -> vm.ask(w) }, onCalc = if (vm.calcOn && vm.medical && Calc.weight(q) != null) ({ calcOpen = true }) else null,
                        onSharper = if (!vm.sharperReady) ({ vm.changeRerank(true) }) else null,
                        onShare = { t, ps -> shareScope.launch {
                            // pictures of the first few PDF pages go with the text
                            val pics = withContext(Dispatchers.IO) { ps.distinctBy { it.fileId to it.page }.mapNotNull { vm.pagePicture(it.fileId, it.page)?.let { f -> it to f } }.take(4) }
                            val note = if (pics.isEmpty()) "" else "\n\nPictures of these pages are attached: " + pics.joinToString(", ") { (p, _) -> "${p.book}, p. ${p.page}" } + "."
                            Figures.shareMany(ctx, t + note, pics.map { it.second })
                        } },
                        picture = { r -> vm.pagePicture(r.fileId, r.page)?.let { f -> android.graphics.BitmapFactory.decodeFile(f.path)?.asImageBitmap() } })
                    if (calcOpen) CalculatorsDialog(medical = vm.medical, onDismiss = { calcOpen = false })
                } else if (m.text.isNotEmpty()) {
                    if (notFound) OutlinedCard(colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.padding(12.dp)) {
                            Icon(Icons.Outlined.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            SelectionContainer { MarkdownText(m.text) { n -> m.sources.getOrNull(n - 1)?.let { onSource(it, m.terms) } } }
                        }
                    } else SelectionContainer { MarkdownText(m.text) { n -> m.sources.getOrNull(n - 1)?.let { onSource(it, m.terms) } } }
                }
                m.sources.getOrNull(m.figure)?.let { h -> if (m.done || m.text.isNotEmpty()) FigureCard(h) { onSource(h, m.terms) } }
                if (m.compare && m.sources.isNotEmpty()) {
                    // side-by-side: one card per book
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(m.sources) { h ->
                            OutlinedCard(onClick = { onSource(h, m.terms) }, Modifier.width(260.dp).heightIn(max = 320.dp),
                                colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(h.book, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Row(verticalAlignment = Alignment.CenterVertically) { KindBadge(h.kind); Spacer(Modifier.width(6.dp)); PagePill("${Formats.unit(h.kind)} ${h.page}") }
                                    Spacer(Modifier.height(6.dp))
                                    Text(highlightText(h.text.take(700), m.terms, MaterialTheme.colorScheme.tertiaryContainer),
                                        Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                } else if (m.sources.isNotEmpty() && !results) {
                    // sources the answer used first; the rest are folded away
                    val used = m.cited
                    val all = used.isEmpty() || notFound
                    val (shown, others) = m.sources.withIndex().partition { all || (it.index + 1) in used }
                    // folded by default: one line with the books; tap to see each source
                    var open by remember(m) { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text((if (notFound) "Closest passages" else "Sources") + " (${shown.size})", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(shown.map { it.value.book }.distinct().joinToString(" · "), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Hide sources" else "Show sources",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (open) shown.forEach { (i, h) -> SourceRow(i + 1, h, true) { onSource(h, m.terms) } }
                    if (open && others.isNotEmpty()) {
                        var expand by remember(m) { mutableStateOf(false) }
                        TextButton({ expand = !expand }, contentPadding = PaddingValues(0.dp)) {
                            Text((if (expand) "Hide" else "Also searched") + " (${others.size}) " + (if (expand) "▴" else "▾"),
                                style = MaterialTheme.typography.labelLarge)
                        }
                        if (expand) others.forEach { (i, h) -> SourceRow(i + 1, h, false) { onSource(h, m.terms) } }
                    }
                }
                if (m.done && m.sources.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val q = vm.msgs.getOrNull(vm.msgs.indexOf(m) - 1)?.text ?: ""
                    val fig = m.sources.getOrNull(m.figure)
                    ActionButton(if (m.savedId != null) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (m.savedId != null) "Saved" else "Save") { vm.toggleSave(m) }
                    ShareButton(vm.asText(q, m.text, m.sources), chat = if (vm.msgs.count { it.user } > 1) ({ vm.chatAsText() }) else null,
                        figure = if (fig != null) ({ Figures.file(ctx, fig) }) else null)
                    // an algorithm in the answer: follow it one step at a time
                    val steps = remember(m.text) { FlowKit.parse(m.text).takeIf { FlowKit.isAlgorithm(it) } }
                    if (steps != null) {
                        var follow by remember { mutableStateOf(false) }
                        ActionButton(Icons.Outlined.AccountTree, "Steps") { follow = true }
                        if (follow) FlowDialog(steps) { follow = false }
                    }
                    var toNote by remember { mutableStateOf(false) }
                    ActionButton(Icons.Outlined.EditNote, "Add to note") { toNote = true }
                    if (toNote) AddToNoteDialog(vm.notes, answerClip(vm, q, m.text, m.sources), { toNote = false }) { msg ->
                        toNote = false; android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    ActionButton(Icons.Outlined.ContentCopy, "Copy") {
                        ctx.getSystemService(android.content.ClipboardManager::class.java)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("AI-PDF answer", vm.asText(q, m.text, m.sources)))
                        Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
                    }
                }
                // the calculator this question needs, to fill in right here
                if (m.done && vm.calcOn && !m.compare && m.sources.isNotEmpty() && !m.text.startsWith("Not found") && "Calculated by the app" !in m.text) {
                    val case = remember(m) { AnswerKit.case(vm.msgs.take(vm.msgs.indexOf(m)).map { it.user to it.text }) }
                    AnswerCalculator(case, remember(m.sources) { m.sources.map { it.text } }, m.calc, vm.medical, vm::usedCalc)
                }
                // Qwen light mode writes no "Ask next" by itself: on request
                if (m.done && m.followUps.isEmpty() && m.sources.isNotEmpty() && vm.light && !m.text.startsWith("Not found"))
                    TextButton({ vm.suggestNext(m) }, enabled = !vm.generating) { Text("Suggest next questions") }
                if (m.done && m.followUps.isNotEmpty()) {
                    Text("Ask next", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        m.followUps.forEach { f -> SuggestionChip({ vm.ask(f) }, { Text(f) }, enabled = !vm.generating) }
                    }
                }
            }
        }
    }
        // scrolled up while an answer is written: a button back to the newest text
        if (!follow && list.canScrollForward) SmallFloatingActionButton(
            { follow = true; scope.launch { list.scrollToItem(vm.msgs.lastIndex, Int.MAX_VALUE) } },
            Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
            containerColor = MaterialTheme.colorScheme.secondaryContainer) { Icon(Icons.Outlined.ArrowDownward, "Jump to the latest") }
    }
}

@Composable
fun ActionButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
        Icon(icon, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

private val STYLES = listOf("quick" to "Quick", "detailed" to "Detailed", "careful" to "Careful", "notes" to "Study notes", "simple" to "Explain simply",
    "quiz" to "Quiz", "cards" to "Flashcards")

/** One card: answer-style pill on top, then the input with a mic inside and the send/stop button. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Composer(vm: MainVM) {
    var q by remember { mutableStateOf("") }
    var modeMenu by remember { mutableStateOf(false) }
    var tips by remember { mutableStateOf(false) }
    var nudge by remember { mutableStateOf<List<String>?>(null) }
    if (tips) TipsDialog(vm.medical) { tips = false }
    // a very short, broad question: offer clearer versions first (never blocks: "Ask anyway")
    fun send() {
        val t = q.trim()
        val short = Db.terms(t).size <= 2 && t.length < 30 && vm.msgs.isEmpty() && !vm.compareMode &&
            vm.style != "quiz" && vm.style != "cards" && !StudyMaker.isRequest(t)
        if (vm.suggestClearer && short && nudge == null) { nudge = SearchKit.clearer(t, vm.medical); return }
        nudge = null; vm.ask(t); q = ""
    }
    val ctx = LocalContext.current
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { q = it }
    }
    val label = if (vm.compareMode) "Compare books" else STYLES.first { it.first == vm.style }.second
    val compact = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && WindowInsets.isImeVisible
    OutlinedCard(Modifier.fillMaxWidth().imePadding().padding(12.dp, 6.dp, 12.dp, 8.dp), shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(start = 10.dp, end = 6.dp, top = if (compact) 2.dp else 6.dp, bottom = if (compact) 2.dp else 4.dp)) {
            nudge?.let { opts ->
                Text("A clearer question gets a better answer:", Modifier.padding(start = 6.dp, top = 4.dp), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    opts.forEach { o -> SuggestionChip({ nudge = null; vm.ask(o); q = "" }, { Text(o, maxLines = 1) }) }
                    AssistChip({ nudge = null; vm.ask(q.trim()); q = "" }, { Text("Ask anyway") })
                }
            }
            if (!compact) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) { Box {
                Surface(onClick = { modeMenu = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (vm.compareMode) Icons.AutoMirrored.Outlined.CompareArrows else Icons.Outlined.AutoAwesome, null, Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(6.dp))
                        Text(label, style = MaterialTheme.typography.labelMedium)
                        Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
                    }
                }
                DropdownMenu(modeMenu, { modeMenu = false }) {
                    STYLES.forEach { (k, l) ->
                        DropdownMenuItem({ Text(l) }, { vm.compareMode = false; vm.setAnswerStyle(k); modeMenu = false },
                            trailingIcon = { if (!vm.compareMode && vm.style == k) Icon(Icons.Outlined.Check, null) })
                    }
                    HorizontalDivider()
                    DropdownMenuItem({ Text("Compare books") }, { vm.compareMode = !vm.compareMode; modeMenu = false },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.CompareArrows, null) },
                        trailingIcon = { if (vm.compareMode) Icon(Icons.Outlined.Check, null) })
                }
            }
                Spacer(Modifier.width(6.dp))
                Surface(onClick = { tips = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Text("💡 Tips", Modifier.padding(10.dp, 4.dp), style = MaterialTheme.typography.labelMedium)
                }

            }
            Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                if (compact) IconButton({ modeMenu = true }, Modifier.size(40.dp)) {
                    Icon(if (vm.compareMode) Icons.AutoMirrored.Outlined.CompareArrows else Icons.Outlined.AutoAwesome, "Answer style: $label", tint = MaterialTheme.colorScheme.primary)
                    DropdownMenu(modeMenu, { modeMenu = false }) {
                        STYLES.forEach { (k, l) -> DropdownMenuItem({ Text(l) }, { vm.compareMode = false; vm.setAnswerStyle(k); modeMenu = false }) }
                        DropdownMenuItem({ Text("Compare books") }, { vm.compareMode = !vm.compareMode; modeMenu = false })
                    }
                }
                TextField(q, { q = it }, Modifier.weight(1f),
                    placeholder = { Text(if (vm.compareMode) "What do my books say about…" else "Ask your library…") },
                    maxLines = if (compact) 2 else 5,
                    colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                    trailingIcon = {
                        IconButton({
                            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask your library")
                            runCatching { speech.launch(i) }.onFailure { Toast.makeText(ctx, "Voice input isn't available on this phone", Toast.LENGTH_SHORT).show() }
                        }) { Icon(Icons.Outlined.Mic, "Speak your question", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    })
                if (vm.generating) FilledTonalIconButton({ vm.stop() }, Modifier.size(48.dp)) { Icon(Icons.Outlined.StopCircle, "Stop") }
                else FilledIconButton({ send() }, Modifier.size(48.dp), enabled = q.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SavedScreen(vm: MainVM, modifier: Modifier, onSource: (Hit, List<String>) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier.fillMaxSize()) {
        TabRow(tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Answers") })
            Tab(tab == 1, { tab = 1 }, text = { Text(if (vm.decks.any { !it.isQuiz && it.due > 0 }) "Study · ${vm.decks.filter { !it.isQuiz }.sumOf { it.due }} due" else "Study") })
            Tab(tab == 2, { tab = 2 }, text = { Text("Notebooks") })
        }
        when (tab) {
            0 -> SavedAnswers(vm, Modifier.weight(1f), onSource)
            1 -> StudyList(vm, Modifier.weight(1f))
            else -> Notebooks(vm, Modifier.weight(1f)) { fid, pg -> vm.sourceAt(fid, pg)?.let { onSource(it, emptyList()) } }
        }
    }
}

/** An answer for a notebook: the question, the answer (citations as book pages) and links to its sources. */
fun answerClip(vm: MainVM, q: String, answer: String, sources: List<Hit>): String {
    val body = answer.replace(Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]")) { m ->
        m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull()?.let { n -> sources.getOrNull(n - 1) } }
            .joinToString(", ", "(", ")") { h -> NoteKit.link(vm.pageLabel(h), h.fileId, h.page) }
    }.replace(Regex("(?m)^_⚠️.*_$\\n?"), "").trim()
    return (if (q.isNotBlank()) "Q: ${q.trim()}\n" else "") + body
}

/** Saved → Notebooks: the list, or one notebook open. */
@Composable
fun Notebooks(vm: MainVM, modifier: Modifier, onOpen: (Long, Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    var nb by remember { mutableStateOf<Notebook?>(null) }
    LaunchedEffect(open) { nb = open?.let { id -> withContext(Dispatchers.IO) { vm.notes.notebooks().firstOrNull { it.id == id } } } }
    val save = rememberNotebookSaver(vm)
    val b = nb
    if (open != null && b != null) {
        BackHandler { open = null }
        NotebookView(vm.notes, b, vm.pen, vm.fingerDraw, onOpen, { open = null }, save, modifier.fillMaxSize(), dark = isSystemInDarkTheme())
    } else NotebookList(vm.notes, { open = it.id; nb = it }, modifier.fillMaxSize())
}

/** "Save as PDF" for a notebook: asks where, then saves. */
@Composable
fun rememberNotebookSaver(vm: MainVM): (Notebook, List<NPage>) -> Unit {
    var job by remember { mutableStateOf<Pair<Notebook, List<NPage>>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val j = job; if (uri != null && j != null) vm.exportNotebook(j.first, j.second, uri)
    }
    return { n, ps -> job = n to ps; launcher.launch("${n.name}.pdf") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedAnswers(vm: MainVM, modifier: Modifier, onSource: (Hit, List<String>) -> Unit) {
    val ctx = LocalContext.current
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { it?.let(vm::exportSaved) }
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${vm.saved.size} saved answers", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton({ export.launch("AI-PDF notes.md") }, enabled = vm.saved.isNotEmpty()) {
                Icon(Icons.Outlined.FileDownload, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Export all")
            }
        }
        if (vm.saved.isEmpty()) EmptyState(Icons.Outlined.BookmarkBorder, "No saved answers yet",
            "Tap Save under any answer to keep it here. You can share answers or export them all as a notes file.")
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(vm.saved, key = { it.id }) { s ->
                OutlinedCard(colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (s.question.isNotBlank()) Text(s.question, fontWeight = FontWeight.SemiBold)
                        SelectionContainer { MarkdownText(s.answer) { n -> s.sources.getOrNull(n - 1)?.let { onSource(it, Db.terms(s.question)) } } }
                        s.sources.getOrNull(s.figure)?.let { h -> FigureCard(h) { onSource(h, Db.terms(s.question)) } }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            s.sources.forEachIndexed { i, h ->
                                Surface(onClick = { onSource(h, Db.terms(s.question)) }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Text("${i + 1} · ${h.book.take(22)}, ${Formats.unit(h.kind)} ${h.page}", Modifier.padding(10.dp, 4.dp),
                                        style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                }
                            }
                        }
                        Row {
                            val fig = s.sources.getOrNull(s.figure)
                            ShareButton(vm.asText(s.question, s.answer, s.sources), figure = if (fig != null) ({ Figures.file(ctx, fig) }) else null)
                            ActionButton(Icons.Outlined.Delete, "Delete") { vm.deleteSaved(s.id) }
                        }
                    }
                }
            }
        }
    }
}

/** Centered empty state: icon, title, one line of help. */
@Composable
fun EmptyState(icon: ImageVector, title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

fun shareText(ctx: Context, text: String) = Figures.share(ctx, text, null)

/** Share: the answer as text, the whole conversation, or the answer with its page picture. With one choice it shares straight away. */
@Composable
fun ShareButton(answer: String, chat: (() -> String)? = null, figure: (() -> File?)? = null) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        ActionButton(Icons.Outlined.Share, "Share") { if (chat == null && figure == null) shareText(ctx, answer) else open = true }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("This answer (text)") }, { open = false; shareText(ctx, answer) })
            if (chat != null) DropdownMenuItem({ Text("Whole conversation (text)") }, { open = false; shareText(ctx, chat()) })
            if (figure != null) DropdownMenuItem({ Text("Answer with page picture") }, { open = false; Figures.share(ctx, answer, figure(), copy = true) })
        }
    }
}

fun highlightPage(ctx: Context, uri: Uri, page: Int, terms: List<String>, src: Bitmap): Bitmap? = runCatching {
    val rects = ArrayList<android.graphics.RectF>()
    PdfBox.shared(ctx, uri) { doc ->
        run {
            val box = doc.getPage(page - 1).cropBox
            val sx = src.width / box.width; val sy = src.height / box.height
            val st = object : PDFTextStripper() {
                override fun writeString(text: String, pos: MutableList<TextPosition>) {
                    var i = 0
                    while (i < pos.size) {
                        if (!pos[i].unicode.any { it.isLetterOrDigit() }) { i++; continue }
                        var j = i
                        while (j + 1 < pos.size && pos[j + 1].unicode.any { it.isLetterOrDigit() }) j++
                        val word = pos.subList(i, j + 1).joinToString("") { it.unicode }
                        if (terms.any { Db.matches(word, it) }) {
                            val a = pos[i]; val b = pos[j]
                            rects += android.graphics.RectF(a.xDirAdj * sx, (a.yDirAdj - a.heightDir * 1.2f) * sy,
                                (b.xDirAdj + b.widthDirAdj) * sx, (a.yDirAdj + a.heightDir * 0.3f) * sy)
                        }
                        i = j + 1
                    }
                }
            }
            st.startPage = page; st.endPage = page; st.getText(doc)
        }
    }
    if (rects.isEmpty()) null else src.copy(Bitmap.Config.ARGB_8888, true).also { out ->
        val c = android.graphics.Canvas(out)
        val p = android.graphics.Paint().apply { color = 0x66FFD600; xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY) }
        rects.forEach { c.drawRect(it, p) }
    }
}.getOrNull()


/** Export progress (the export runs in the background), with Cancel, then Open / Share when done. */
@Composable
fun ExportCard(vm: MainVM) {
    val e = vm.export ?: return
    val running = e.state == "running" || e.state == "starting"
    Surface(Modifier.fillMaxWidth().padding(12.dp, 6.dp), shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(14.dp, 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(when (e.state) { "done" -> Icons.Outlined.CheckCircle; "failed", "cancelled" -> Icons.Outlined.ErrorOutline; else -> Icons.Outlined.FileDownload },
                    null, Modifier.size(18.dp), tint = if (e.state == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(e.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(e.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (running) TextButton({ vm.cancelExport() }) { Text("Cancel") }
                if (e.state == "done" && e.out != null) {
                    TextButton({ vm.openExport(false) }) { Text("Open") }
                    TextButton({ vm.openExport(true) }) { Text("Share") }
                }
                if (!running) TextButton({ vm.dismissExport() }) { Text("Close") }
            }
        }
    }
}


/** Pick exactly which books answers come from (search, tick, Done). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun BookChooser(vm: MainVM, onDone: () -> Unit) {
    var picked by remember { mutableStateOf(vm.chosenBooks) }
    var find by remember { mutableStateOf("") }
    var naming by remember { mutableStateOf<String?>(null) }
    // picked and recently picked books first, then A–Z
    val order = (vm.chosenBooks.toList() + vm.recentPicked).distinct().withIndex().associate { it.value to it.index }
    val list = vm.books.filter { it.done && it.pages > 0 && (find.isBlank() || it.name.contains(find, true) || it.file.contains(find, true) || it.category.contains(find, true)) }
        .sortedBy { order[it.id] ?: Int.MAX_VALUE }
    AlertDialog(onDismissRequest = onDone,
        title = { Text("Search only these books") },
        text = {
            Column {
                OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), placeholder = { Text("Find a book") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) })
                // book sets: tap to pick, press and hold to delete
                if (vm.bookSets.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    vm.bookSets.forEach { (name, ids) ->
                        var askDelete by remember { mutableStateOf(false) }
                        Box {
                            Surface(Modifier.combinedClickable(onClick = { picked = ids }, onLongClick = { askDelete = true }), shape = RoundedCornerShape(50),
                                color = if (picked == ids) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest) {
                                Text("📚 $name (${ids.size})", Modifier.padding(10.dp, 6.dp), style = MaterialTheme.typography.labelMedium)
                            }
                            DropdownMenu(askDelete, { askDelete = false }) { DropdownMenuItem({ Text("Delete \"$name\"") }, { vm.deleteSet(name); askDelete = false }) }
                        }
                    }
                }
                val n = naming
                if (n != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(n, { naming = it }, Modifier.weight(1f), label = { Text("Name of this set") }, singleLine = true)
                    TextButton({ vm.saveSet(n, picked); naming = null }, enabled = n.isNotBlank()) { Text("Save") }
                } else if (picked.isNotEmpty()) TextButton({ naming = "" }, contentPadding = PaddingValues(0.dp)) { Text("Save these ${picked.size} as a set…") }
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(list, key = { it.id }) { b ->
                        Row(Modifier.fillMaxWidth().clickable { picked = if (b.id in picked) picked - b.id else picked + b.id }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(b.id in picked, { picked = if (it) picked + b.id else picked - b.id })
                            Column(Modifier.weight(1f)) {
                                Text(b.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(b.category, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ vm.chooseBooks(picked); onDone() }) { Text(if (picked.isEmpty()) "All books" else "Search ${picked.size}") } },
        dismissButton = { TextButton({ picked = emptySet() }) { Text("Clear") } })
}
