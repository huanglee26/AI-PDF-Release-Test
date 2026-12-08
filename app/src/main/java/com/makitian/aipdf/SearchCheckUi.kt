package com.makitian.aipdf

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Search check: your own questions, each with the book and page that answers it. "Run" shows how often the
 * right page comes first or in the top 3, with and without the newer ways of picking sources.
 */
@Composable
fun SearchCheckDialog(probes: List<SearchKit.Probe>, onSave: (List<SearchKit.Probe>) -> Unit,
                      run: (List<SearchKit.Probe>, SearchKit.Opts) -> List<SearchKit.ProbeResult>, onDismiss: () -> Unit) {
    var list by remember { mutableStateOf(probes) }
    var q by remember { mutableStateOf("") }
    var book by remember { mutableStateOf("") }
    var page by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SearchKit.ProbeResult>?>(null) }
    var before by remember { mutableStateOf<List<SearchKit.ProbeResult>?>(null) }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save(l: List<SearchKit.Probe>) { list = l; results = null; before = null; onSave(l) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Search check") },
        text = {
            Column(Modifier.widthIn(min = 300.dp, max = 640.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add questions you know the answer page for. Run shows how often the app finds that page.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), label = { Text("Question") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(book, { book = it }, Modifier.weight(1f), label = { Text("Book (part of its name)") }, singleLine = true)
                    OutlinedTextField(page, { v -> page = v.filter { it.isDigit() }.take(5) }, Modifier.width(96.dp), label = { Text("Page") }, singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({
                        page.toIntOrNull()?.let { pg -> save(list + SearchKit.Probe(q.trim(), listOf(book.trim() to pg))); q = ""; page = "" }
                    }, enabled = q.isNotBlank() && book.isNotBlank() && page.toIntOrNull() != null) { Text("Add") }
                    Button({
                        running = true
                        scope.launch {
                            val l = list
                            results = withContext(Dispatchers.IO) { run(l, SearchKit.Opts()) }
                            before = withContext(Dispatchers.IO) { run(l, SearchKit.Opts.OFF) }
                            running = false
                        }
                    }, enabled = list.isNotEmpty() && !running) { Text(if (running) "Checking…" else "Run") }
                }
                results?.let { rs ->
                    Text(SearchKit.summary(rs), fontWeight = FontWeight.Medium)
                    before?.let { b -> Text("Without the newer source picking: " + SearchKit.summary(b).substringAfter("· ").replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                HorizontalDivider()
                if (list.isEmpty()) Text("No questions yet.", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    itemsIndexed(list) { i, p ->
                        val r = results?.getOrNull(i)
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text((when { r == null -> ""; r.rank == 1 -> "✓ "; r.rank in 2..3 -> "✓ (${r.rank}) "; else -> "✗ " }) + p.question,
                                    style = MaterialTheme.typography.bodyMedium)
                                Text("${p.answers.first().first} p. ${p.answers.first().second}" +
                                    (if (r != null && r.rank != 1) "  ·  found first: " + (r.got.firstOrNull()?.let { "${it.first} p. ${it.second}" } ?: "nothing") else ""),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton({ save(list.filterIndexed { k, _ -> k != i }) }) { Icon(Icons.Outlined.Delete, "Remove") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } })
}
