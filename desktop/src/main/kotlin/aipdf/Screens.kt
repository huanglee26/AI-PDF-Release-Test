package aipdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Past chats, beside the answers: click one to open it again. */
@Composable
fun ChatsPanel(s: AppState, onClose: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Column(Modifier.width(280.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Chats", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (s.chats.isNotEmpty()) TextButton({ editing = !editing }) { Text(if (editing) "Done" else "Edit") }
            IconButton(onClose) { Icon(Icons.Outlined.Close, "Hide chats") }
        }
        if (s.chats.isEmpty()) Text("Your past questions will appear here.", Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.fillMaxSize()) {
            items(s.chats, key = { it.id }) { c ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.title, Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(enabled = !s.generating) { s.openChat(c.id) }.padding(8.dp, 8.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (c.id == s.chatId) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (c.id == s.chatId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    if (editing) IconButton({ s.deleteChat(c.id) }, Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Delete, "Delete chat", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

/** Saved answers, and quizzes and flashcards. */
@Composable
fun SavedScreen(s: AppState, open: (Hit, List<String>) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Text("Saved", Modifier.padding(20.dp, 14.dp, 20.dp, 6.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        PrimaryTabRow(tab, Modifier.widthIn(max = 520.dp)) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Answers") })
            Tab(tab == 1, { tab = 1 }, text = { Text("Study") })
            Tab(tab == 2, { tab = 2 }, text = { Text("Notebooks") })
        }
        Box(Modifier.weight(1f).fillMaxWidth().widthIn(max = 980.dp)) {
            if (tab == 2) Notebooks(s) { fid, pg -> s.sourceAt(fid, pg)?.let { open(it, emptyList()) } }
            else if (tab == 1) StudyList(s, Modifier.padding(horizontal = 8.dp))
            else if (s.saved.isEmpty()) EmptyState(Icons.Outlined.BookmarkBorder, "No saved answers yet", "Click Save under an answer to keep it here.")
            else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(s.saved, key = { it.id }) { item ->
                    var openIt by remember { mutableStateOf(false) }
                    var confirm by remember { mutableStateOf(false) }
                    OutlinedCard(colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(item.question.ifBlank { "Answer" }, Modifier.weight(1f).clickable { openIt = !openIt }, fontWeight = FontWeight.SemiBold,
                                    maxLines = if (openIt) 4 else 2, overflow = TextOverflow.Ellipsis)
                                IconButton({ confirm = true }) { Icon(Icons.Outlined.Delete, "Delete") }
                            }
                            Text(java.text.DateFormat.getDateInstance().format(java.util.Date(item.created)), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (openIt) {
                                SelectionContainer { MarkdownText(item.answer, onLine = { n, l -> item.sources.getOrNull(n - 1)?.let { h -> openCited(h, l, n, emptyList(), open) } }) { n -> item.sources.getOrNull(n - 1)?.let { open(it, emptyList()) } } }
                                item.sources.forEachIndexed { i, h -> SourceRow(i + 1, h, true) { open(h, emptyList()) } }
                            } else Text(Markdown.plain(item.answer).take(220), Modifier.clickable { openIt = true }, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Delete this saved answer?") },
                        confirmButton = { TextButton({ confirm = false; s.deleteSaved(item.id) }) { Text("Delete") } },
                        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
                }
            }
        }
    }
}

/** Answer only from the books you tick. */
@Composable
fun BookChooser(s: AppState, onDismiss: () -> Unit) {
    var picked by remember { mutableStateOf(s.chosenBooks) }
    var filter by remember { mutableStateOf("") }
    var naming by remember { mutableStateOf<String?>(null) }
    // picked and recently picked books first, then A–Z
    val order = (s.chosenBooks.toList() + s.recentPicked).distinct().withIndex().associate { it.value to it.index }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Answer from these books") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).widthIn(min = 420.dp)) {
                OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Find a book") })
                // book sets: click to pick, right-click to delete
                if (s.bookSets.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    s.bookSets.forEach { (name, ids) ->
                        androidx.compose.foundation.ContextMenuArea(items = { listOf(androidx.compose.foundation.ContextMenuItem("Delete \"$name\"") { s.deleteSet(name) }) }) {
                            FilterChip(picked == ids, { picked = ids }, { Text("📚 $name (${ids.size})") })
                        }
                    }
                }
                val n = naming
                if (n != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(n, { naming = it }, Modifier.weight(1f), label = { Text("Name of this set") }, singleLine = true)
                    TextButton({ s.saveSet(n, picked); naming = null }, enabled = n.isNotBlank()) { Text("Save") }
                } else if (picked.isNotEmpty()) TextButton({ naming = "" }) { Text("Save these ${picked.size} as a set…") }
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(s.books.filter { filter.isBlank() || it.name.contains(filter, true) || it.file.contains(filter, true) }.sortedBy { order[it.id] ?: Int.MAX_VALUE }, key = { it.id }) { b ->
                        Row(Modifier.fillMaxWidth().clickable { picked = if (b.id in picked) picked - b.id else picked + b.id }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(b.id in picked, { picked = if (it) picked + b.id else picked - b.id })
                            Text(b.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(b.category, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ s.chooseBooks(picked); onDismiss() }) { Text(if (picked.isEmpty()) "Use all books" else "Use ${picked.size}") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/** Settings → Answers: how much the AI may add, how many passages it reads, editions, clearer questions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnswerSettings(s: AppState) {
    Text("Answers", style = MaterialTheme.typography.titleLarge)
    Text("AI freedom", fontWeight = FontWeight.Medium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("strict" to "Strict", "balanced" to "Balanced", "open" to "Open").forEach { (k, l) -> FilterChip(s.freedom == k, { s.changeFreedom(k) }, { Text(l) }) }
    }
    Text(when (s.freedom) {
        "balanced" -> "Mostly from your books; short explanations from general knowledge are marked (general knowledge). Never numbers or doses."
        "open" -> "From your books first, then up to 3 suggestions of the AI's own, in a separate section marked as not from your books."
        else -> "Only from your books. Nothing is added from general knowledge."
    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Passages per answer: ${s.passages}")
            Text("More passages find more, each a little shorter. 6 suits most questions.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton({ s.changePassages(s.passages - 1) }, enabled = s.passages > 3) { Text("−") }
        Spacer(Modifier.width(8.dp))
        OutlinedButton({ s.changePassages(s.passages + 1) }, enabled = s.passages < 10) { Text("+") }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Prefer the newest edition")
            Text("When two editions of a book both match, answer from the newest only.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(s.preferNewest, { s.changePreferNewest(it) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Suggest clearer questions")
            Text("For a one- or two-word question, offer clearer versions first (you can always ask anyway).", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(s.suggestClearer, { s.changeSuggestClearer(it) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Search by meaning")
            Text("Also finds passages that say the same thing in other words (\"heart attack\" finds \"myocardial infarction\"). " +
                "Downloads a small model once (about 23 MB), then works offline." + if (s.meaningInfo.isNotBlank()) "\n${s.meaningInfo}" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(s.meaningOn, { s.changeMeaning(it) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Sharper source picking")
            Text("A second small model reads your question with each of the best passages and picks those that really answer it. " +
                "Downloads about ${Reranker.SIZE_MB} MB once, then works offline." + if (s.rerankInfo.isNotBlank()) "\n${s.rerankInfo}" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(s.rerankOn, { s.changeRerank(it) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Calculators")
            Text("The Calculators tab, and the app's own sums above answers (fluids, doses by weight, eGFR, BMI and more).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(s.calcOn, { s.changeCalc(it) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Book words for doses and numbers")
            Text("Doses, numbers, timing and criteria are answered with the lines of your books, copied word for word (the AI picks them and writes one summary line). No mistyped numbers. Off: the AI writes the whole answer.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(s.bookWords, { s.changeBookWords(it) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Use the AI for answers")
            Text("Off: questions are answered with search results only, the way a PC without an AI model sees them. Use it to test how well your books are indexed. The model stays downloaded.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(s.aiAnswers, { s.changeAiAnswers(it) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Medical tools")
            Text("Medical calculators, dose sums, asking for the weight, and medical examples. Turn off to use the app for any course: " +
                "search, answers, quizzes and the general calculators (percent, units, averages, GWA…) stay.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(s.medical, { s.changeMedical(it) })
    }
    var checkOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Search check")
            Text("Your own questions with the page that answers them: see how often the app finds that page.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton({ checkOpen = true }) { Text(if (s.checkProbes.isEmpty()) "Set up" else "Open (${s.checkProbes.size})") }
    }
    if (checkOpen) SearchCheckDialog(s.checkProbes, { s.saveProbes(it) }, { ps, o -> s.runCheck(ps, o) }) { checkOpen = false }
    Text("Most questions per quiz", fontWeight = FontWeight.Medium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StudyMaker.LIMITS.forEach { n -> FilterChip(s.studyMax == n, { s.changeStudyMax(n) }, { Text("$n") }) }
    }
    Text(if (s.studyMax <= 30) "Up to 30 questions or cards per set. Choose more for longer sets." else
        "⚠️ Sets of up to ${s.studyMax}. A big set takes long (about a minute for every 2–3 questions on most PCs) and needs the app open. " +
        "The AI keeps only what it can check against the pages, so a short chapter may give fewer.",
        style = MaterialTheme.typography.bodySmall, color = if (s.studyMax <= 30) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.tertiary)
}

/** Saved → Notebooks: the list, or one notebook open. */
@Composable
fun Notebooks(s: AppState, onOpen: (Long, Int) -> Unit) {
    var open by remember { mutableStateOf<Notebook?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    val nb = open
    Column(Modifier.fillMaxSize()) {
        msg?.let { Text(it, Modifier.padding(12.dp, 4.dp), style = MaterialTheme.typography.bodySmall) }
        if (nb != null) NotebookView(s.notes, nb, s.pen, true, onOpen, { open = null },
            { n, ps -> pickSave("${n.name}.pdf")?.let { out -> msg = s.exportNotebook(n, ps, out).fold({ "Saved ${out.name}" }, { "Couldn't save: ${it.message}" }) } },
            Modifier.fillMaxSize(), dark = s.night)
        else NotebookList(s.notes, { open = it }, Modifier.fillMaxSize())
    }
}
