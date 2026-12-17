package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs).

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
@Composable
fun CalculatorsDialog(start: String? = null, filled: Map<String, String> = emptyMap(), medical: Boolean = true, onDismiss: () -> Unit) {
    var pick by remember { mutableStateOf(Calc.CALCULATORS.firstOrNull { it.name == start }) }
    val values = remember(pick) { mutableStateMapOf<String, String>().also { if (pick?.name == start) it.putAll(filled) } }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(pick?.name ?: "Calculators") },
        text = { Box(Modifier.widthIn(min = 280.dp, max = 560.dp).verticalScroll(rememberScrollState())) { CalculatorsPanel(pick, values, medical) { pick = it } } },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
        dismissButton = { if (pick != null) TextButton({ pick = null }) { Text("All calculators") } })
}

/** The picker's list, or one calculator's values and result. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalculatorsPanel(pick: Calc.Calculator?, values: MutableMap<String, String>, medical: Boolean = true, check: String = "Standard formula; check it against your books.", onPick: (Calc.Calculator) -> Unit) {
    val clip = LocalClipboardManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (pick == null) {
            Text("Standard formulas. Always check the result against your books.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Calc.CALCULATORS.filter { medical || !Calc.isMedical(it) }.forEach { k ->
                Column(Modifier.fillMaxWidth().clickable { onPick(k) }.padding(vertical = 8.dp)) {
                    Text(k.name, style = MaterialTheme.typography.titleSmall)
                    Text(k.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
            return@Column
        }
        Text(pick.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (pick.name == "Unit converter") { UnitConverter(values); return@Column }
        pick.fields.forEach { f ->
            // many long choices: one menu instead of rows of buttons
            if (f.choices.size >= 5 && f.choices.sumOf { it.length } >= 50) {
                Text(f.label, style = MaterialTheme.typography.labelLarge)
                ChoiceMenu(values[f.key], f.choices, Modifier.fillMaxWidth()) { values[f.key] = it }
            } else if (f.choices.isNotEmpty()) {
                Text(f.label, style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    f.choices.forEach { ch -> FilterChip(values[f.key] == ch, { values[f.key] = ch }, { Text(ch) }) }
                }
            } else OutlinedTextField(values[f.key] ?: "", { v -> values[f.key] = if (f.text) v.take(400) else v.filter { it.isDigit() || it == '.' || it == ',' || it == '-' }.take(12) },
                Modifier.fillMaxWidth(), singleLine = !f.text,
                supportingText = if (f.text) null else Calc.commaHint(values[f.key])?.let { { Text(it) } },
                label = { Text(f.label + (if (f.optional) " (optional)" else "") + (if (f.unit.isNotEmpty()) ", ${f.unit}" else "")) },
                keyboardOptions = KeyboardOptions(keyboardType = if (f.text) KeyboardType.Text else KeyboardType.Decimal))
        }
        val lines = runCatching { pick.run(values.toMap()) }.getOrDefault(emptyList())
        if (lines.isEmpty()) Text("Fill in the values to see the result.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Calc.shown(lines).lines().forEach { l -> Text(boldText(l), style = MaterialTheme.typography.bodyMedium) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(check, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    TextButton({ clip.setText(AnnotatedString(pick.name + "\n" + Calc.shown(lines).replace("**", ""))) }) { Text("Copy") }
                }
            }
        }
    }
}

/**
 * The calculator a question needs, under its answer in the chat: fill it in there, nothing opens on top. Long ones start folded.
 * [q]: the question (with the one before when it goes on from it); [texts]: the pages of the answer, in citation order.
 */
@Composable
fun AnswerCalculator(q: String, texts: List<String>, values: MutableMap<String, String>, medical: Boolean, onUsed: (String) -> Unit = {}) {
    val p = remember(q, texts, medical) { runCatching { CalcPick.forQuestion(q, texts, medical) }.getOrNull() } ?: return
    LaunchedEffect(p) { p.filled.forEach { (k, v) -> if (k !in values) values[k] = v } }
    val open = (values[FOLD] ?: if (p.calc.fields.size <= 4) "open" else "") == "open"
    val has = open && runCatching { p.calc.run(values.toMap()) }.getOrDefault(emptyList()).isNotEmpty()
    LaunchedEffect(has) { if (has && !p.fromBooks) onUsed(p.calc.name) }
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🧮 " + p.calc.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton({ values[FOLD] = if (open) "folded" else "open" }) { Text(if (open) "Hide" else "Fill in") }
            }
            if (open) CalculatorsPanel(p.calc, values, medical, if (p.fromBooks) "From your books; check it on the source page." else "Standard formula; check it against your books.") {}
        }
    }
}
private const val FOLD = "_fold"

/** The chosen option on a button; tap it to pick another from a menu. */
@Composable
private fun ChoiceMenu(value: String?, options: List<String>, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            Text(value ?: "Choose", Modifier.weight(1f), maxLines = 1)
            Text("▾")
        }
        DropdownMenu(open, { open = false }) { options.forEach { o -> DropdownMenuItem({ Text(o) }, { onPick(o); open = false }) } }
    }
}

/** The unit converter: pick the kind first, so only units that convert into each other are offered. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnitConverter(values: MutableMap<String, String>) {
    val clip = LocalClipboardManager.current
    val kind = Calc.unitKind(values["f"]) ?: "Weight"
    val from = values["f"]?.takeIf { Calc.unitKind(it) == kind } ?: Calc.UNIT_START.getValue(kind).first
    val to = values["t"]?.takeIf { Calc.unitKind(it) == kind } ?: Calc.UNIT_START.getValue(kind).second
    // going back to a kind brings back the units last used for it
    val last = remember { mutableMapOf<String, Pair<String, String>>() }
    val start = { k: String -> val (f, t) = last[k] ?: Calc.UNIT_START.getValue(k); values["f"] = f; values["t"] = t }
    LaunchedEffect(Unit) { values["f"] = from; values["t"] = to }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Calc.UNIT_START.keys.forEach { k ->
            FilterChip(k == kind, { if (k != kind) { last[kind] = Pair(from, to); start(k) } }, { Text(k) })
        }
    }
    val units = Calc.unitsOf(kind)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(values["v"] ?: "", { v -> values["v"] = v.filter { it.isDigit() || it == '.' || it == ',' || it == '-' }.take(12) },
            Modifier.weight(1f), singleLine = true, label = { Text("From") }, supportingText = Calc.commaHint(values["v"])?.let { { Text(it) } }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        ChoiceMenu(from, units, Modifier.width(112.dp)) { values["f"] = it }
    }
    TextButton({ values["f"] = to; values["t"] = from }) { Text("⇅ Swap") }
    val x = Calc.typed(values["v"])
    val line = if (x != null) Calc.convert(x, from, to) else null
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("To", style = MaterialTheme.typography.labelMedium)
                    Text(line?.result?.removeSuffix(" $to") ?: "–", style = MaterialTheme.typography.headlineSmall)
                }
                ChoiceMenu(to, units, Modifier.width(112.dp)) { values["t"] = it }
            }
            if (line != null) Row(verticalAlignment = Alignment.CenterVertically) {
                val one = if (kind == "Temperature") "" else Calc.convert(1.0, from, to)?.let { "1 $from = ${it.result}" } ?: ""
                Text(one, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton({ clip.setText(AnnotatedString("${values["v"]} $from = ${line.result}")) }) { Text("Copy") }
            }
        }
    }
}

/** An answer's algorithm (numbered steps with Yes/No branches), followed one step at a time. */
@Composable
fun FlowDialog(steps: List<FlowKit.Step>, onDismiss: () -> Unit) {
    var at by remember { mutableStateOf(0) }
    var end by remember { mutableStateOf<String?>(null) }
    val back = remember { mutableStateListOf<Pair<Int, String?>>() }
    fun go(g: FlowKit.Go?) {
        back += at to end
        val i = g?.label?.let { l -> steps.indexOfFirst { it.label == l } } ?: -1
        if (i >= 0) { at = i; end = null } else if (g != null) end = g.text else if (at + 1 < steps.size) { at += 1; end = null } else end = "End of the steps."
    }
    val s = steps[at]
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (end != null) "Result" else if (s.kind == "Step") "Step ${at + 1} of ${steps.size}" else "${s.kind} ${s.label} (${at + 1} of ${steps.size})") },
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


/**
 * The Calculators tab: search, ⭐ favourites and recently used first, then by group. With [medical] off only the general ones
 * (percent, units, averages…) are listed. [onUsed] is called when a calculator gives a result (for "Recent").
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalculatorsScreen(medical: Boolean, favorites: Set<String>, recent: List<String>, onFavorite: (String) -> Unit, onUsed: (String) -> Unit,
                      modifier: Modifier = Modifier) {
    var q by remember { mutableStateOf("") }
    var group by remember { mutableStateOf<String?>(null) }
    var pick by remember { mutableStateOf<Calc.Calculator?>(null) }
    val all = Calc.CALCULATORS.filter { medical || !Calc.isMedical(it) }
    val p = pick
    if (p != null) {
        val values = remember(p) { mutableStateMapOf<String, String>() }
        LaunchedEffect(p) { snapshotFlow { values.toMap() }.collect { v -> if (runCatching { p.run(v) }.getOrDefault(emptyList()).isNotEmpty()) onUsed(p.name) } }
        Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ pick = null }) { Text("← All calculators") }
                Spacer(Modifier.weight(1f))
                TextButton({ onFavorite(p.name) }) { Text(if (p.name in favorites) "★ Favourite" else "☆ Add to favourites") }
            }
            Text(p.name, style = MaterialTheme.typography.titleLarge)
            CalculatorsPanel(p, values) { pick = it }
        }
        return
    }
    val found = all.filter { c -> q.isBlank() || c.name.contains(q.trim(), true) || c.about.contains(q.trim(), true) || Calc.group(c).contains(q.trim(), true) }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, placeholder = { Text("Search calculators") })
        val groups = Calc.GROUPS.filter { g -> all.any { Calc.group(it) == g } }
        if (groups.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(group == null, { group = null }, { Text("All") })
            groups.forEach { g -> FilterChip(group == g, { group = if (group == g) null else g }, { Text(g) }) }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            @Composable fun row(c: Calc.Calculator) {
                Row(Modifier.fillMaxWidth().clickable { pick = c }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.titleSmall)
                        Text(c.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton({ onFavorite(c.name) }) { Text(if (c.name in favorites) "★" else "☆", style = MaterialTheme.typography.titleMedium) }
                }
                HorizontalDivider()
            }
            @Composable fun section(title: String, list: List<Calc.Calculator>) {
                if (list.isEmpty()) return
                Text(title, Modifier.padding(top = 10.dp, bottom = 2.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                list.forEach { row(it) }
            }
            val shown = found.filter { group == null || Calc.group(it) == group }
            if (q.isBlank() && group == null) {
                section("⭐ Favourites", shown.filter { it.name in favorites })
                section("Recent", recent.mapNotNull { n -> shown.firstOrNull { it.name == n && it.name !in favorites } }.take(5))
                Calc.GROUPS.forEach { g -> section(g, shown.filter { Calc.group(it) == g }) }
            } else {
                if (shown.isEmpty()) Text("No calculator matches.", Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                shown.sortedByDescending { it.name in favorites }.forEach { row(it) }
            }
            Text(if (medical) "Standard formulas. Always check the result against your books." else
                "Medical calculators are hidden (Settings → Medical tools).", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
