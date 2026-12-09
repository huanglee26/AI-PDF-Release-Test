package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs).

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** "**bold**" in a line of working shown in bold. */
fun boldText(s: String): AnnotatedString = buildAnnotatedString {
    var bold = false
    s.split("**").forEach { part -> if (bold) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part) } else append(part); bold = !bold }
}

/**
 * The calculator picker (Ask → 🧮 Calculators): pick one, fill in the values, and see the working and what the result
 * means. The same formulas the app uses for the "Calculated by the app" box (Calc.CALCULATORS).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalculatorsDialog(start: String? = null, filled: Map<String, String> = emptyMap(), onDismiss: () -> Unit) {
    var pick by remember { mutableStateOf(Calc.CALCULATORS.firstOrNull { it.name == start }) }
    val values = remember(pick) { mutableStateMapOf<String, String>().also { if (pick?.name == start) it.putAll(filled) } }
    val clip = LocalClipboardManager.current
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(pick?.name ?: "Calculators") },
        text = {
            Column(Modifier.widthIn(min = 280.dp, max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val c = pick
                if (c == null) {
                    Text("Standard formulas. Always check the result against your books.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Calc.CALCULATORS.forEach { k ->
                        Column(Modifier.fillMaxWidth().clickable { pick = k }.padding(vertical = 8.dp)) {
                            Text(k.name, style = MaterialTheme.typography.titleSmall)
                            Text(k.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                } else {
                    Text(c.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    c.fields.forEach { f ->
                        if (f.choices.isNotEmpty()) {
                            Text(f.label, style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                f.choices.forEach { ch -> FilterChip(values[f.key] == ch, { values[f.key] = ch }, { Text(ch) }) }
                            }
                        } else OutlinedTextField(values[f.key] ?: "", { v -> values[f.key] = v.filter { it.isDigit() || it == '.' || it == ',' }.take(8) },
                            Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text(f.label + if (f.optional) " (optional)" else "") },
                            suffix = if (f.unit.isNotEmpty()) ({ Text(f.unit) }) else null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    }
                    val lines = remember(values.toMap(), c) { runCatching { c.run(values.toMap()) }.getOrDefault(emptyList()) }
                    if (lines.isEmpty()) Text("Fill in the values to see the result.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Calc.shown(lines).lines().forEach { l -> Text(boldText(l), style = MaterialTheme.typography.bodyMedium) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Standard formula; check it against your books.", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                                TextButton({ clip.setText(AnnotatedString(c.name + "\n" + Calc.shown(lines).replace("**", ""))) }) { Text("Copy") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
        dismissButton = { if (pick != null) TextButton({ pick = null }) { Text("All calculators") } })
}

/** An answer's algorithm (numbered steps with Yes/No branches), followed one step at a time. */
@Composable
fun FlowDialog(steps: List<FlowKit.Step>, onDismiss: () -> Unit) {
    var at by remember { mutableStateOf(0) }
    var end by remember { mutableStateOf<String?>(null) }
    val back = remember { mutableStateListOf<Pair<Int, String?>>() }
    fun go(g: FlowKit.Go?) {
        back += at to end
        val i = g?.step?.let { s -> steps.indexOfFirst { it.n == s } } ?: -1
        if (i >= 0) { at = i; end = null } else if (g != null) end = g.text else if (at + 1 < steps.size) { at += 1; end = null } else end = "End of the steps."
    }
    val s = steps[at]
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (end != null) "Result" else "Step ${s.n} of ${steps.last().n}") },
        text = {
            Column(Modifier.widthIn(min = 280.dp, max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (end != null) Text(boldText(end!!), style = MaterialTheme.typography.bodyLarge)
                else {
                    Text(boldText(s.text), style = MaterialTheme.typography.bodyLarge)
                    if (s.yes != null || s.no != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ go(s.yes) }, Modifier.weight(1f), enabled = s.yes != null) { Text("Yes") }
                        OutlinedButton({ go(s.no) }, Modifier.weight(1f), enabled = s.no != null) { Text("No") }
                    } else Button({ go(null) }, Modifier.fillMaxWidth()) { Text(if (at + 1 < steps.size) "Next" else "Finish") }
                }
                Text("From the answer's steps. Check them against the source page.", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
        dismissButton = {
            Row {
                if (back.isNotEmpty()) TextButton({ val (a, e) = back.removeAt(back.lastIndex); at = a; end = e }) { Text("Back") }
                if (at != 0 || end != null) TextButton({ back.clear(); at = 0; end = null }) { Text("Start over") }
            }
        })
}
