package com.makitian.aipdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** A line with the question's words and the numbers in bold. */
fun boldTerms(text: String, terms: List<String>): AnnotatedString = buildAnnotatedString {
    var i = 0
    for (r in ResultKit.boldRanges(text, terms)) {
        append(text.substring(i, r.first))
        pushStyle(SpanStyle(fontWeight = FontWeight.Bold)); append(text.substring(r.first, r.last + 1)); pop()
        i = r.last + 1
    }
    append(text.substring(i))
}

/**
 * Search results without an AI model: one card per book (the best 5 first, then "More books"), its section, the best lines in
 * bullets and table rows as a small table, the full passages on request; filters by folder, book, type and tables; sort; a search
 * within the results; the other words searched (tap one to search it alone); and a calculator shortcut. Shared by both apps.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchResultsView(question: String, terms: List<String>, ins: List<ResultKit.In>, unit: (String) -> String, alsoSearched: List<String>,
                      onOpen: (ResultKit.In) -> Unit, onSearch: (String) -> Unit, onCalc: (() -> Unit)? = null, onSharper: (() -> Unit)? = null,
                      onShare: ((String, List<ResultKit.In>) -> Unit)? = null, picture: (suspend (ResultKit.In) -> androidx.compose.ui.graphics.ImageBitmap?)? = null) {
    val groups = remember(ins, question) { ResultKit.group(question, terms, ins) }
    var inFolders by remember { mutableStateOf<Set<String>>(emptySet()) }
    var bookIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var kind by remember { mutableStateOf<String?>(null) }
    var tablesOnly by remember { mutableStateOf(false) }
    var sort by remember { mutableIntStateOf(0) }
    var within by remember { mutableStateOf("") }
    var showAll by remember { mutableStateOf(false) }
    var pickBooks by remember { mutableStateOf(false) }
    val w = within.trim()
    val shown = groups.filter { g ->
        (inFolders.isEmpty() || g.folder in inFolders) && (bookIds.isEmpty() || g.fileId in bookIds) && (kind == null || g.kind == kind) && (!tablesOnly || g.hasTable) &&
            (w.isEmpty() || g.lines.any { it.text.contains(w, true) } || g.passages.any { it.text.contains(w, true) })
    }.let { l -> when (sort) { 1 -> l.sortedBy { it.book.lowercase() }; 2 -> l.sortedByDescending { it.matches }; else -> l } }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("🔎 Search results", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text("No AI model is loaded, so these are the best lines from your books. Tap a line to open the book at that page.",
            style = MaterialTheme.typography.bodySmall, color = muted)
        // filters (only those that would change something)
        val folders = groups.map { it.folder }.filter { it.isNotBlank() }.distinct()
        val kinds = groups.map { it.kind }.distinct()
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (folders.size > 1) FolderMenu(folders, inFolders) { inFolders = it }
            if (groups.size > 1) FilterChip(bookIds.isNotEmpty(), { pickBooks = true }, { Text(if (bookIds.isEmpty()) "Book" else "${bookIds.size} book${if (bookIds.size > 1) "s" else ""}") })
            if (kinds.size > 1) Menu(kind?.uppercase() ?: "Type", kind != null, listOf("All types") + kinds.map { it.uppercase() }) { kind = if (it == 0) null else kinds[it - 1] }
            if (groups.any { it.hasTable }) FilterChip(tablesOnly, { tablesOnly = !tablesOnly }, { Text("Has a table") })
            Menu(listOf("Best match", "Book title", "Most matches")[sort], sort != 0, listOf("Best match", "Book title", "Most matches")) { sort = it }
        }
        if (ins.size > 3) OutlinedTextField(within, { within = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search within results (e.g. max, mg/kg)") },
            textStyle = MaterialTheme.typography.bodyMedium)
        if (onCalc != null) OutlinedButton(onCalc) { Text("🧮 Work it out with a calculator") }
        if (onSharper != null) {
            var asked by remember { mutableStateOf(false) }
            if (!asked) Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Better order of results: get the sharper-search model (23 MB, no AI needed, works offline).", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton({ asked = true; onSharper() }) { Text("Get it") }
                }
            }
        }
        if (shown.isEmpty()) Text("Nothing matches these filters.", style = MaterialTheme.typography.bodySmall, color = muted)
        // the question and these passages, ready to paste into Claude, ChatGPT or Gemini (what the filters show)
        if (shown.isNotEmpty()) {
            val clip = androidx.compose.ui.platform.LocalClipboardManager.current
            var copied by remember { mutableStateOf(false) }
            val pack = { ResultKit.forAi(question, shown, unit) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("🤖 For an online AI:", style = MaterialTheme.typography.labelLarge)
                TextButton({ clip.setText(AnnotatedString(pack())); copied = true }) { Text(if (copied) "Copied ✓" else "Copy") }
                // Share also sends pictures of the first PDF pages, so the AI can read figures and tables too
                if (onShare != null) TextButton({ onShare(pack(), shown.flatMap { it.passages }.sortedBy { it.rank }) }) { Text("Share with pictures") }
            }
            if (copied) Text("Paste it into Claude, ChatGPT or Gemini: about ${AiText.size(AiText.tokens(pack()))}.", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        // a question about a figure, diagram, table…: each book shows a picture of its best page
        val pic = if (picture != null && PicStore.VISUAL.containsMatchIn(question)) picture else null
        (if (showAll) shown else shown.take(5)).forEach { g -> BookCard(g, terms, unit, w, onOpen, pic) }
        if (!showAll && shown.size > 5) TextButton({ showAll = true }) { Text("More books (${shown.size - 5})") }
        if (alsoSearched.isNotEmpty()) {
            Text("Also searched (tap to search one alone):", style = MaterialTheme.typography.labelMedium, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { alsoSearched.take(12).forEach { s -> SuggestionChip({ onSearch(s) }, { Text(s) }) } }
        }
    }
    if (pickBooks) {
        var find by remember { mutableStateOf("") }
        var picked by remember { mutableStateOf(bookIds) }
        AlertDialog(onDismissRequest = { pickBooks = false }, title = { Text("Show these books") },
            text = {
                Column {
                    OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Find a book") })
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(groups.filter { find.isBlank() || it.book.contains(find, true) }, key = { it.fileId }) { g ->
                            Row(Modifier.fillMaxWidth().clickable { picked = if (g.fileId in picked) picked - g.fileId else picked + g.fileId }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(g.fileId in picked, { picked = if (it) picked + g.fileId else picked - g.fileId })
                                Text(g.book, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${g.matches}", style = MaterialTheme.typography.labelSmall, color = muted)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ bookIds = picked; pickBooks = false }) { Text(if (picked.isEmpty()) "All books" else "Show ${picked.size}") } },
            dismissButton = { TextButton({ picked = emptySet() }) { Text("Clear") } })
    }
}

/** Tick one or more folders (the menu stays open while ticking). */
@Composable
private fun FolderMenu(folders: List<String>, picked: Set<String>, onPick: (Set<String>) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(picked.isNotEmpty(), { open = true }, { Text((if (picked.isEmpty()) "Folder" else picked.singleOrNull() ?: "${picked.size} folders") + " ▾") })
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("All folders") }, { onPick(emptySet()); open = false })
            folders.forEach { f -> DropdownMenuItem({ Text(f) }, { onPick(if (f in picked) picked - f else picked + f) }, leadingIcon = { Checkbox(f in picked, null) }) }
        }
    }
}

@Composable
private fun Menu(label: String, on: Boolean, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(on, { open = true }, { Text("$label ▾") })
        DropdownMenu(open, { open = false }) { options.forEachIndexed { i, o -> DropdownMenuItem({ Text(o) }, { onPick(i); open = false }) } }
    }
}

@Composable
private fun BookCard(g: ResultKit.Group, terms: List<String>, unit: (String) -> String, within: String, onOpen: (ResultKit.In) -> Unit,
                     picture: (suspend (ResultKit.In) -> androidx.compose.ui.graphics.ImageBitmap?)? = null) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var full by remember(g) { mutableStateOf(false) }
    val highlight = if (within.isNotEmpty()) terms + within else terms
    OutlinedCard(Modifier.fillMaxWidth(), colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("📘 " + g.book, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${g.matches} ${if (g.matches == 1) "match" else "matches"}", style = MaterialTheme.typography.labelSmall, color = muted)
            }
            g.section?.let { Text(it, style = MaterialTheme.typography.labelMedium, fontStyle = FontStyle.Italic, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (picture != null) {
                val best = g.passages.first()
                val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, best.fileId, best.page) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { picture(best) }.getOrNull() }
                }
                img?.let { b ->
                    Surface(Modifier.fillMaxWidth().heightIn(max = 220.dp).clickable { onOpen(best) }, shape = RoundedCornerShape(8.dp), color = androidx.compose.ui.graphics.Color.White) {
                        androidx.compose.foundation.Image(b, "${unit(g.kind)} ${best.page}", Modifier.fillMaxWidth(),
                            contentScale = androidx.compose.ui.layout.ContentScale.FillWidth, alignment = Alignment.TopCenter)
                    }
                }
            }
            val rows = g.lines.filter { it.table }
            g.lines.filterNot { it.table }.forEach { l ->
                Row(Modifier.fillMaxWidth().clickable { g.passages.firstOrNull { it.page == l.page }?.let(onOpen) }.padding(vertical = 3.dp)) {
                    Text(if (l.definition) "▸ " else "• ", color = MaterialTheme.colorScheme.primary)
                    Text(buildAnnotatedString { append(boldTerms(l.text, highlight)); pushStyle(SpanStyle(color = muted)); append("  ${unit(g.kind)} ${l.page}"); pop() },
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            // table rows as a small table
            if (rows.isNotEmpty()) Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp)) {
                    var lastHeader: String? = null
                    rows.forEach { l ->
                        // the table's column names above its rows
                        if (l.header != null && l.header != lastHeader) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            l.header.split(" | ").forEach { cell -> Text(cell, Modifier.widthIn(min = 60.dp, max = 180.dp), style = MaterialTheme.typography.labelMedium, color = muted) }
                        }
                        lastHeader = l.header
                        Row(Modifier.clickable { g.passages.firstOrNull { it.page == l.page }?.let(onOpen) }.padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            l.text.split(" | ").forEach { cell -> Text(boldTerms(cell, highlight), Modifier.widthIn(min = 60.dp, max = 180.dp), style = MaterialTheme.typography.bodySmall) }
                            Text("${unit(g.kind)} ${l.page}", style = MaterialTheme.typography.labelSmall, color = muted)
                        }
                    }
                }
            }
            if (g.lines.isEmpty()) Text("Words found, but no clear sentence: open the passage below.", style = MaterialTheme.typography.bodySmall, color = muted)
            TextButton({ full = !full }, contentPadding = PaddingValues(0.dp)) {
                Text(if (full) "Hide full passages ▴" else "Show full passage${if (g.passages.size > 1) "s (${g.passages.size})" else ""} ▾", style = MaterialTheme.typography.labelLarge)
            }
            if (full) g.passages.forEach { p ->
                Column(Modifier.fillMaxWidth().clickable { onOpen(p) }.padding(vertical = 4.dp)) {
                    Text("${unit(g.kind)} ${p.page}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(boldTerms(AiText.splitLabel(p.text).second.take(1200), highlight), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/**
 * What the app is doing with your books, above the Ask and Library screens: reading (with progress), paused and why, or
 * books that are left to read, with a button to go on. Nothing when every book is read. Shared by both apps.
 */
@Composable
fun ReadingBar(busy: Boolean, status: String, done: Int, total: Int, part: Float = 0f, onOpen: (() -> Unit)? = null, onContinue: () -> Unit) {
    val left = total - done
    if (!busy && left <= 0) return
    Surface(Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(when {
                        !busy -> "$left book${if (left > 1) "s" else ""} not read yet"
                        status.startsWith("Paused") -> "Reading paused: $done of $total books done"
                        left > 0 -> "Reading your books: $done of $total done"
                        else -> "Working…"
                    }, style = MaterialTheme.typography.labelLarge)
                    // a step that was cut off isn't running any more: say so instead of showing it as if it were
                    val line = if (!busy && (status.startsWith("Indexing") || status.startsWith("Preparing") || status.startsWith("Getting ready"))) "Reading stopped before it finished."
                        else if (!busy && status == "Library up to date") "" else status
                    if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (!busy) TextButton(onContinue) { Text("Continue") }
            }
            if (busy && left > 0) LinearProgressIndicator({ ((done + part) / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
            else if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
