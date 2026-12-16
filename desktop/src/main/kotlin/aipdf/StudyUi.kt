package aipdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.vector.ImageVector
import java.io.File
import javax.swing.JFileChooser

/** Where you are in a quiz: question number, your answers, and (when retrying) which questions. */
class QuizState {
    var idx by mutableIntStateOf(0)
    val picks = mutableStateMapOf<Long, String>()
    var round by mutableStateOf<List<Long>?>(null)
}

/** A flashcard session: cards still to go (Again puts one back at the end) and whether the answer is showing. */
class CardSession {
    val queue = mutableStateListOf<Long>()
    var started by mutableStateOf(false)
    var reviewAll by mutableStateOf(false)
    var flipped by mutableStateOf(false)
}

/** "Study" list in the Saved tab: decks with how many are due, plus what's being made right now. */
@Composable
fun StudyList(vm: AppState, modifier: Modifier = Modifier) {
    LaunchedEffect(Unit) { vm.refreshDecks() }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        vm.studyStatus?.let { st ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(st, style = MaterialTheme.typography.bodyMedium)
                        if (vm.studyMaking != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Row {
                            if (vm.studyMaking != null) TextButton({ vm.stop() }) { Text("Stop") }
                            else TextButton({ vm.clearStudyStatus() }) { Text("OK") }
                        }
                    }
                }
            }
        }
        if (vm.decks.isEmpty() && vm.studyStatus == null) item {
            EmptyState(Icons.Outlined.School, "No quizzes or flashcards yet",
                "Open a book and click Study in its Contents, or choose pages to study. " +
                    "You can also type \"quiz me on …\" or \"make flashcards on …\" in Ask.")
        }
        items(vm.decks, key = { it.id }) { d ->
            var menu by remember { mutableStateOf(false) }
            var confirm by remember { mutableStateOf(false) }
            OutlinedCard(onClick = { vm.studyOpen = d.id }, colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (d.isQuiz) Icons.Outlined.Quiz else Icons.Outlined.Style, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val book = vm.books.firstOrNull { it.id == d.fileId }?.name
                        Text(listOfNotNull(
                            "${d.count} ${if (d.isQuiz) "questions" else "cards"}",
                            if (!d.isQuiz && d.due > 0) "${d.due} due" else null,
                            book?.let { b -> b.take(28) + if (d.fromPage > 0) ", p. ${d.fromPage}–${d.toPage}" else "" },
                            if (vm.studyMaking == d.id) "being written…" else null,
                        ).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Export for Anki") }, { menu = false; pickSave("${d.name}.txt")?.let { vm.exportDeck(d, it, false) } },
                                leadingIcon = { Icon(Icons.Outlined.FileDownload, null) })
                            DropdownMenuItem({ Text("Export as PDF (to print)") }, { menu = false; pickSave("${d.name}.pdf")?.let { vm.exportDeck(d, it, true) } },
                                leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, null) })
                            DropdownMenuItem({ Text("Delete") }, { menu = false; confirm = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
                        }
                    }
                }
            }
            if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Delete \"${d.name}\"?") },
                text = { Text("Its ${d.count} ${if (d.isQuiz) "questions" else "cards"} and your review progress are deleted.") },
                confirmButton = { TextButton({ confirm = false; vm.deleteDeck(d.id) }) { Text("Delete") } },
                dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
        }
    }
}

/** Choose what to make from a chapter or page range: quiz or flashcards, kind of question, level and how many. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MakeStudyDialog(vm: AppState, book: Book, from: Int, to: Int, title: String, onDismiss: () -> Unit) {
    var kind by remember { mutableStateOf("quiz") }
    var type by remember { mutableStateOf("mcq") }
    var level by remember { mutableStateOf("medium") }
    var count by remember { mutableIntStateOf(10) }
    var a by remember { mutableStateOf(from.toString()) }
    var b by remember { mutableStateOf(to.toString()) }
    val unit = Formats.unit(book.kind)
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Study: ${title.take(60)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(kind == "quiz", { kind = "quiz" }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Quiz") }
                    SegmentedButton(kind == "cards", { kind = "cards" }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Flashcards") }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (unit == "p.") "Pages" else unit.replaceFirstChar { it.uppercase() })
                    OutlinedTextField(a, { s -> a = s.filter(Char::isDigit) }, Modifier.width(84.dp), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("to")
                    OutlinedTextField(b, { s -> b = s.filter(Char::isDigit) }, Modifier.width(84.dp), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                if (kind == "quiz") {
                    Text("Kind of question", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("mcq" to "Multiple choice", "tf" to "True / false", "case" to "Case-based").forEach { (k, l) ->
                            FilterChip(type == k, { type = k }, { Text(l, maxLines = 1) })
                        }
                    }
                    Text("Level", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("easy" to "Basic", "medium" to "Medium", "hard" to "Board exam").forEach { (k, l) ->
                            FilterChip(level == k, { level = k }, { Text(l, maxLines = 1) })
                        }
                    }
                }
                Text("How many", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StudyMaker.SIZES.filter { it <= vm.studyMax }.forEach { n -> FilterChip(count == n, { count = n }, { Text("$n") }) }
                }
                StudyMaker.bigSetWarning(count, true)?.let { Text("⚠️ " + it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                Text("The AI writes from these pages only and keeps what it can check against them. About ${count / 3}–${count / 2 + 1} minutes on most PCs; " +
                    "you can start while the rest are written.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!vm.aiReady) Text("Load an AI model first: Settings → AI model.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({
                val p1 = (a.toIntOrNull() ?: from).coerceAtLeast(1)
                val p2 = (b.toIntOrNull() ?: to).coerceIn(p1, p1 + 79)
                vm.makeStudy(StudyReq(kind, type, if (type == "case") "hard" else level, count,
                    (if (kind == "quiz") "Quiz: " else "Flashcards: ") + title, book.id, p1, p2))
                onDismiss()
            }, enabled = !vm.generating) { Text("Make") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/** The open deck, full screen: a quiz to answer, or flashcards to review. */
@Composable
fun StudyScreen(vm: AppState, deckId: Long, onPage: (Long, Int, List<String>) -> Unit, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val deck = vm.decks.firstOrNull { it.id == deckId }
            val items by produceState(emptyList<StudyItem>(), deckId, vm.studyTick) { value = withContext(Dispatchers.IO) { vm.studyItems(deckId) } }
            var editing by remember { mutableStateOf<StudyItem?>(null) }
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Text(deck?.name ?: "Study", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (deck != null && !deck.isQuiz) IconButton({
                        editing = StudyItem(0, deckId, "card", "", emptyList(), "", "", deck.fileId, deck.fromPage)
                    }) { Icon(Icons.Outlined.Add, "Add a card") }
                }
                if (vm.studyMaking == deckId) {
                    Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(vm.studyStatus ?: "Writing…", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ vm.stop() }) { Text("Stop") }
                    }
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        deck == null -> Text("This deck was deleted.", Modifier.padding(24.dp))
                        items.isEmpty() -> Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            if (vm.studyMaking == deckId) { CircularProgressIndicator(); Spacer(Modifier.height(12.dp)); Text("The first ones are being written…") }
                            else Text(vm.studyStatus ?: "Nothing here yet.", textAlign = TextAlign.Center)
                        }
                        deck.isQuiz -> QuizView(vm, items, deckId, onPage) { editing = it }
                        else -> CardsView(vm, items, deckId, onPage) { editing = it }
                    }
                }
            }
            editing?.let { e -> ItemEditor(e, onSave = { vm.saveStudyItem(it); editing = null }, onDelete = { vm.deleteStudyItem(e.id); editing = null }) { editing = null } }
        }
    }
}

@Composable
private fun SourceChip(vm: AppState, it: StudyItem, onPage: (Long, Int, List<String>) -> Unit) {
    val book = vm.books.firstOrNull { b -> b.id == it.fileId } ?: return
    AssistChip({ onPage(it.fileId, it.page, TextUtil.terms(it.answerText)) }, { Text("${book.name.take(26)}, ${Formats.unit(book.kind)} ${it.page}", maxLines = 1) },
        leadingIcon = { Icon(Icons.Outlined.MenuBook, null, Modifier.size(16.dp)) })
}

@Composable
private fun QuizView(vm: AppState, all: List<StudyItem>, deckId: Long, onPage: (Long, Int, List<String>) -> Unit, onEdit: (StudyItem) -> Unit) {
    // kept in the app (not this screen), so looking at a source page and coming back keeps your place
    val st = remember(deckId) { vm.quizStates.getOrPut(deckId) { QuizState() } }
    var idx by st::idx
    var round by st::round
    val picks = st.picks
    val list = round?.let { r -> all.filter { it.id in r } } ?: all
    if (idx >= list.size) {
        // results
        val right = list.count { picks[it.id] == it.answer }
        val wrong = list.filter { picks[it.id] != null && picks[it.id] != it.answer }.map { it.id }
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text("$right of ${list.size}", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            Text(when { list.isEmpty() -> ""; right == list.size -> "All correct!"; right * 2 >= list.size -> "Good work. Review the ones you missed."; else -> "Keep going: retry the ones you missed." })
            Spacer(Modifier.height(20.dp))
            if (wrong.isNotEmpty()) Button({ wrong.forEach { picks.remove(it) }; round = wrong; idx = 0 }) { Text("Retry wrong ones (${wrong.size})") }
            OutlinedButton({ picks.clear(); round = null; idx = 0 }) { Text("Start again") }
            if (vm.studyMaking == deckId) Text("More questions are still being written.", style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    val q = list[idx]
    val picked = picks[q.id]
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Question ${idx + 1} of ${list.size}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            IconButton({ onEdit(q) }) { Icon(Icons.Outlined.Edit, "Edit or delete this question") }
        }
        LinearProgressIndicator({ (idx + 1f) / list.size }, Modifier.fillMaxWidth())
        Text(q.front, style = MaterialTheme.typography.titleMedium)
        val options = if (q.type == "tf") listOf("True", "False") else q.choices
        options.forEachIndexed { k, c ->
            val value = if (q.type == "tf") c else k.toString()
            val isRight = value == q.answer
            val color = when {
                picked == null -> MaterialTheme.colorScheme.surfaceContainer
                isRight -> Color(0xFF2E7D32).copy(alpha = 0.25f)
                picked == value -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceContainer
            }
            Surface(onClick = { if (picked == null) picks[q.id] = value }, shape = RoundedCornerShape(12.dp), color = color,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (q.type != "tf") Text("${'A' + k}", Modifier.width(24.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(c, Modifier.weight(1f))
                    if (picked != null && isRight) Icon(Icons.Outlined.CheckCircle, "Correct", tint = Color(0xFF2E7D32))
                    else if (picked == value) Icon(Icons.Outlined.Cancel, "Your answer", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (picked != null) {
            Text(if (picked == q.answer) "Correct" else "Not quite", fontWeight = FontWeight.Bold,
                color = if (picked == q.answer) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error)
            if (q.why.isNotBlank()) Text(q.why, style = MaterialTheme.typography.bodyMedium)
            SourceChip(vm, q, onPage)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (idx > 0) OutlinedButton({ idx-- }) { Text("Back") }
            Spacer(Modifier.weight(1f))
            Button({ idx++ }, enabled = picked != null) { Text(if (idx == list.size - 1) "See score" else "Next") }
        }
    }
}

@Composable
private fun CardsView(vm: AppState, all: List<StudyItem>, deckId: Long, onPage: (Long, Int, List<String>) -> Unit, onEdit: (StudyItem) -> Unit) {
    val now = remember { System.currentTimeMillis() }
    // this session's queue: due cards first; "Again" puts a card back at the end (kept while you look at a source page)
    val ss = remember(deckId) { vm.cardSessions.getOrPut(deckId) { CardSession() } }
    var reviewAll by ss::reviewAll
    val queue = ss.queue
    var started by ss::started
    LaunchedEffect(all.size, reviewAll) {
        if (!started || queue.isEmpty()) {
            queue.clear()
            queue += all.filter { reviewAll || it.due <= now }.sortedBy { it.due }.map { it.id }
            started = all.isNotEmpty()
        }
    }
    var flipped by ss::flipped
    val card = queue.firstOrNull()?.let { id -> all.firstOrNull { it.id == id } }
    if (card == null) {
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Outlined.TaskAlt, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text("No cards due now", style = MaterialTheme.typography.titleMedium)
            val next = all.filter { it.due > System.currentTimeMillis() }.minOfOrNull { it.due }
            if (next != null) Text("Next review: " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(next)),
                style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(16.dp))
            OutlinedButton({ reviewAll = !reviewAll; started = false }) { Text("Review all ${all.size} cards anyway") }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${queue.size} to go", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            IconButton({ onEdit(card) }) { Icon(Icons.Outlined.Edit, "Edit or delete this card") }
        }
        OutlinedCard(onClick = { flipped = !flipped }, modifier = Modifier.fillMaxWidth().weight(1f)) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(card.front, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                if (flipped) {
                    HorizontalDivider(Modifier.padding(vertical = 16.dp))
                    Text(card.answerText, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary)
                    if (card.why.isNotBlank() && card.type != "card") Text(card.why, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp)); SourceChip(vm, card, onPage)
                } else Text("Click to show the answer", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (flipped) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Again", "Hard", "Good", "Easy").forEachIndexed { g, l ->
                val tint = if (g == 0) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
                Button({
                    vm.saveStudyItem(StudyMaker.review(card, g))
                    queue.removeAt(0); if (g == 0) queue += card.id
                    flipped = false
                }, Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = tint, contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                    contentPadding = PaddingValues(4.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(l, maxLines = 1); Text(StudyMaker.nextIn(card, g), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        } else Button({ flipped = true }, Modifier.fillMaxWidth()) { Text("Show answer") }
    }
}

/** Fix, delete, or (for decks) add a question or card by hand. */
@Composable
private fun ItemEditor(e: StudyItem, onSave: (StudyItem) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var front by remember { mutableStateOf(e.front) }
    val choices = remember { mutableStateListOf(*(e.choices + List(maxOf(0, 4 - e.choices.size)) { "" }).take(4).toTypedArray()) }
    var answer by remember { mutableStateOf(e.answer) }
    var why by remember { mutableStateOf(e.why) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (e.id == 0L) "New card" else "Edit") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(front, { front = it }, Modifier.fillMaxWidth(), label = { Text(when (e.type) { "card" -> "Front"; "tf" -> "Statement"; else -> "Question" }) })
                when (e.type) {
                    "mcq" -> choices.forEachIndexed { k, c ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(answer == k.toString(), { answer = k.toString() })
                            OutlinedTextField(c, { choices[k] = it }, Modifier.weight(1f), label = { Text("${'A' + k}") }, singleLine = true)
                        }
                    }
                    "tf" -> Row { listOf("True", "False").forEach { v -> FilterChip(answer == v, { answer = v }, { Text(v) }); Spacer(Modifier.width(8.dp)) } }
                    else -> OutlinedTextField(answer, { answer = it }, Modifier.fillMaxWidth(), label = { Text("Back") })
                }
                if (e.type != "card") OutlinedTextField(why, { why = it }, Modifier.fillMaxWidth(), label = { Text("Explanation") })
            }
        },
        confirmButton = {
            TextButton({ onSave(e.copy(front = front.trim(), choices = if (e.type == "mcq") choices.map { it.trim() } else e.choices, answer = answer.trim(), why = why.trim())) },
                enabled = front.isNotBlank() && answer.isNotBlank()) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (e.id != 0L) TextButton(onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onDismiss) { Text("Cancel") }
            }
        })
}

/** How to ask so the answers come out right. */
@Composable
fun TipsDialog(medical: Boolean = true, onDismiss: () -> Unit) {
    val tips = if (!medical) listOf(
        "Name the topic and what you need" to "\"Causes of the French Revolution\" works better than \"revolution\".",
        "One question at a time" to "Ask causes and effects separately; the app also splits two-part questions for you.",
        "Say what you want back" to "\"List the steps\", \"define in one sentence\", \"compare A and B in a table\".",
        "Use the book's words" to "The term your book uses finds more than a nickname for it.",
        "Pick the books" to "\"All books\" at the top → Choose books, to answer from one book or a set.",
        "Ask follow-ups" to "\"Give an example\" keeps the topic of your last question.",
        "Pick the style" to "Quick for one fact, Detailed to understand, Quiz or Flashcards to study.",
        "Check numbers" to "Tap the source to see the page. ⚠️ marks a number that wasn't found on that page.",
    ) else listOf(
        "Name the topic and who it's for" to "\"First-line treatment of human bite in adults\" works better than \"bite treatment\".",
        "One question at a time" to "Ask causes and treatment separately; the app also splits two-part questions for you.",
        "Say what you want back" to "\"Dose in mg/kg\", \"list the criteria\", \"compare A and B in a table\".",
        "Use the book's words" to "\"STEMI\" or \"acute coronary syndrome\" finds more than \"heart attack\".",
        "Pick the books" to "\"All books\" at the top → Choose books, to answer from one trusted guideline.",
        "Ask follow-ups" to "\"What about in children?\" keeps the topic of your last question.",
        "Pick the style" to "Quick for one fact, Detailed to understand, Quiz or Flashcards to study.",
        "Check numbers" to "Tap the source to see the page. ⚠️ marks a number that wasn't found on that page.",
    )
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Tips for better answers") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                tips.forEach { (t, d) -> Column { Text(t, fontWeight = FontWeight.SemiBold); Text(d, style = MaterialTheme.typography.bodySmall) } }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Got it") } })
}

/** Clearer versions of a very short question ("diabetes" → "Treatment of diabetes?" …). */
fun clearerQuestions(q: String): List<String> {
    return SearchKit.clearer(q)
}

/** Asks where to save a file (Documents by default). */
fun pickSave(name: String): File? {
    val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
    val docs = File(System.getProperty("user.home"), "Documents").takeIf { it.isDirectory } ?: File(System.getProperty("user.home"))
    val fc = JFileChooser(docs).apply { selectedFile = File(docs, safe); dialogTitle = "Save as" }
    return if (fc.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) fc.selectedFile else null
}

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
