package com.makitian.aipdf

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: MainVM, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val ctx = LocalContext.current
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::pickModel) }
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
    var advanced by remember { mutableStateOf(false) }

    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background), title = { Text("Settings") },
            navigationIcon = { IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {

            Text("AI model", style = MaterialTheme.typography.titleLarge)
            Text("The AI model writes answers from your books. Without one, the app still finds the right pages for you.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Text("Now using: ${vm.modelInfo}", Modifier.padding(12.dp).fillMaxWidth())
            }
            vm.dlText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator({ vm.dlFraction }, Modifier.fillMaxWidth())
                TextButton({ vm.cancelDownload() }) { Text("Cancel download") }
            }
            vm.dlError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Models.LIST.forEach { m ->
                val have = m.file in vm.downloaded
                val active = vm.modelPath?.endsWith("/" + m.file) == true
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(m.name, fontWeight = FontWeight.Bold)
                            Text("${m.note} · ${if (m.sizeMb >= 1000) "%.1f GB".format(m.sizeMb / 1000f) else "${m.sizeMb} MB"}" +
                                if (m.gated && !have) " · needs a token (see Advanced)" else "",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val off = !have && m.file in vm.offloaded
                            if (off) Text("Offloaded: brings it back with one tap (downloads again)", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                            if (have && !active) Row {
                                TextButton({ vm.offloadModel(m) }, contentPadding = PaddingValues(0.dp)) { Text("Offload") }
                                Spacer(Modifier.width(12.dp))
                                TextButton({ vm.deleteModel(m) }, contentPadding = PaddingValues(0.dp)) { Text("Delete") }
                            }
                        }
                        when {
                            active -> Text("In use", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            have -> Button({ vm.useModel(m) }) { Text("Use") }
                            m.file in vm.offloaded -> Button({ vm.bringBack(m) }, enabled = vm.dlText == null) { Text("Bring back") }
                            else -> Button({ vm.download(m) }, enabled = vm.dlText == null && (!m.gated || vm.hfToken.isNotBlank())) { Text("Download") }
                        }
                    }
                }
            }
            Text("Tip: download on Wi-Fi. Downloads continue in the background. Offload frees a model's space but keeps it in this list; " +
                "Delete removes it completely.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Offload models not used in 30 days")
                    Text("Never the one in use. Bringing one back downloads it again (Wi-Fi is best).", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.autoOffload, { vm.changeAutoOffload(it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use graphics chip (GPU)")
                    Text("Faster answers. Turn off if the model fails to load.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.useGpu, { vm.toggleGpu() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Qwen light mode")
                    Text("With Qwen: one AI pass per answer, less memory, 3–4 pages, \"Ask next\" only when you tap for it, and shorter answers " +
                        "when the phone is warm (40 °C or more). Turn off for the most thorough answers (use a cooler).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.qwenLight, { vm.changeQwenLight(it) })
            }
            // memory: what's free now, and letting the AI model go
            var memTick by remember { mutableIntStateOf(0) }
            val mem = remember(memTick, vm.modelInfo) { runCatching { vm.memoryText() }.getOrDefault("") }
            Text(mem, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Free up memory: lets go of the AI model and the app's caches (the model loads again with your next question).",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton({ vm.freeMemory(); memTick++ }, enabled = !vm.generating) { Text("Free up") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Book words for doses and numbers")
                    Text("Doses, numbers, timing and criteria are answered with the lines of your books, copied word for word (the AI picks them and writes one summary line). No mistyped numbers. Off: the AI writes the whole answer.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.bookWords, { vm.changeBookWords(it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use the AI for answers")
                    Text("Off: questions are answered with search results only, the way a phone without an AI model sees them. Use it to test how well your books are indexed. The model stays downloaded.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.aiAnswers, { vm.changeAiAnswers(it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Release the AI model when not in use")
                    Text("After 3 minutes without a question, so other apps get the memory back. The next answer starts a few seconds later.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.autoRelease, { vm.changeAutoRelease(it) })
            }
            if (vm.timings.isNotEmpty()) {
                Text("Recent answers", style = MaterialTheme.typography.labelLarge)
                vm.timings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                val ctxT = LocalContext.current
                TextButton({
                    ctxT.getSystemService(android.content.ClipboardManager::class.java)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText("AI-PDF answer times", vm.timings.joinToString("\n")))
                }, contentPadding = PaddingValues(0.dp)) { Text("Copy") }
            }

            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Suggest clearer questions")
                    Text("When a question is only a word or two, offer clearer versions first (you can still ask as typed).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.suggestClearer, { vm.changeSuggestClearer(it) })
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Sharper source picking")
                    Text("A second small model reads your question with each of the best passages and picks those that really answer it. " +
                        "Downloads about ${Reranker.SIZE_MB} MB once (on Wi-Fi), then works offline." + if (vm.rerankInfo.isNotBlank()) "\n${vm.rerankInfo}" else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.rerankOn, { vm.changeRerank(it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Calculators")
                    Text("The Calculators tab, and the app's own sums above answers (fluids, doses by weight, eGFR, BMI and more).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.calcOn, { vm.changeCalc(it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Medical tools")
                    Text("Medical calculators, dose sums, asking for the weight, and medical examples. Turn off to use the app for any course: " +
                        "search, answers, quizzes and the general calculators (percent, units, averages, GWA…) stay.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.medical, { vm.changeMedical(it) })
            }
            var checkOpen by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Search check")
                    Text("Your own questions with the page that answers them: see how often the app finds that page.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton({ checkOpen = true }) { Text(if (vm.checkProbes.isEmpty()) "Set up" else "Open (${vm.checkProbes.size})") }
            }
            if (checkOpen) SearchCheckDialog(vm.checkProbes, { vm.saveProbes(it) }, { ps, o -> vm.runCheck(ps, o) }) { checkOpen = false }
            HorizontalDivider()
            Text("Most questions per quiz")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StudyMaker.LIMITS.forEach { n -> FilterChip(vm.studyMax == n, { vm.changeStudyMax(n) }, { Text("$n") }) }
            }
            Text(if (vm.studyMax <= 30) "Up to 30 questions or cards per set. Choose more for longer sets." else
                "⚠️ Sets of up to ${vm.studyMax}. A big set takes long (about a minute for every 1–2 questions), keeps the phone busy and warm, and needs the app open. " +
                "The AI keeps only what it can check against the pages, so a short chapter may give fewer.",
                style = MaterialTheme.typography.bodySmall, color = if (vm.studyMax <= 30) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.tertiary)
            Text("Reading", style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Text size: ${(vm.textScale * 100).toInt()}%", Modifier.weight(1f))
                OutlinedButton({ vm.scaleText(-0.1f) }) { Text("A−") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton({ vm.scaleText(0.1f) }) { Text("A+") }
            }
            Text("App look")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("system" to "Match phone", "light" to "Light", "dark" to "Dark", "gray" to "Gray").forEach { (k, label) ->
                    FilterChip(vm.theme == k, { vm.setThemeMode(k) }, { Text(label) })
                }
            }
            Text("Book pages")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("day" to "Day", "gray" to "Gray", "night" to "Night").forEach { (k, label) ->
                    FilterChip(vm.pageMode == k, { vm.setPage(k) }, { Text(label) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Draw with finger")
                    Text("Off: only the S Pen / stylus draws, so your finger can still scroll.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.fingerDraw, { vm.toggleFingerDraw() })
            }

            HorizontalDivider()
            Text("AI freedom", style = MaterialTheme.typography.titleLarge)
            Text("How much the AI may add beyond your books. Anything not from your books is always labeled, and numbers or doses that aren't in your books are marked ⚠️.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            listOf(
                Triple("strict", "Strict", "Only what your books say. Best for doses, exams and guidelines."),
                Triple("balanced", "Balanced", "Your books first; may briefly explain or connect ideas, marked (general knowledge)."),
                Triple("open", "Open", "Your books first, plus up to 3 ideas of its own under \"💡 Suggestions (not from your books)\"."),
            ).forEach { (k, label, info) ->
                Row(Modifier.fillMaxWidth().clickable { vm.updateFreedom(k) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(vm.freedom == k, { vm.updateFreedom(k) })
                    Column(Modifier.weight(1f)) {
                        Text(label)
                        Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            Text("Passages per answer", fontWeight = FontWeight.Bold)
            Text("How many book passages the AI reads for each answer. More covers more books but each is shorter, and answers take a little longer.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(4 to "Fewer · 4", 6 to "Standard · 6", 8 to "More · 8", 10 to "Most · 10").forEach { (k, label) ->
                    FilterChip(vm.passages == k, { vm.updatePassages(k) }, { Text(label) })
                }
            }

            HorizontalDivider()
            Text("Library", style = MaterialTheme.typography.titleLarge)
            val bs = vm.books
            val ready = bs.count { it.done && it.pages >= 0 }; val reading = bs.count { !it.done && it.pages > 0 }
            val waiting = bs.count { !it.done && it.pages <= 0 }; val failed = bs.filter { it.done && it.pages == -1 }
            val dups = bs.count { it.pages == -2 }
            Text("$ready ready · $reading being read · $waiting waiting · ${failed.size} couldn't be read" + if (dups > 0) " · $dups duplicate${if (dups > 1) "s" else ""}" else "",
                style = MaterialTheme.typography.bodyMedium)
            failed.forEach { b ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(b.name, maxLines = 1, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                        Text(b.error ?: "", maxLines = 2, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton({ vm.reindex(b) }) { Text("Read again") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Read big books only while charging")
                    Text("Books over 1,000 pages wait for the charger. Reading them takes a while and uses battery.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.onlyCharging, { vm.toggleCharging() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Pause on low battery")
                    Text("Stops reading below 20% until you plug in.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.lowBattery, { vm.toggleLowBattery() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Prefer the newest edition")
                    Text("When two editions of a book match (e.g. 20th and 22nd), answer only from the newest.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.preferNewest, { vm.togglePreferNewest() })
            }
            var confirmAll by remember { mutableStateOf(false) }
            OutlinedButton({ confirmAll = true }, enabled = !vm.busy) { Text("Re-read whole library") }
            if (confirmAll) AlertDialog(onDismissRequest = { confirmAll = false },
                title = { Text("Re-read whole library?") },
                text = { Text("Every book is read again with the newest reader, so search works the same for all of them. " +
                    "Your notes, highlights, chats and saved answers stay. Big libraries can take hours; keep the phone charging.") },
                confirmButton = { TextButton({ confirmAll = false; vm.reindexAll() }) { Text("Re-read") } },
                dismissButton = { TextButton({ confirmAll = false }) { Text("Cancel") } })

            // storage
            var tick by remember { mutableIntStateOf(0) }
            val space by produceState(Triple(0L, 0L, 0L), tick) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.storage() } }
            fun mb(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "${b / 1_000_000} MB"
            Text("Storage", fontWeight = FontWeight.Bold)
            Text("Search index ${mb(space.first)} · AI models ${mb(space.third)}", style = MaterialTheme.typography.bodySmall)

            // pictures: page pictures (under a size limit), covers, the ones you kept
            val pics by produceState(Triple(0L, 0L, 0L), tick) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.pictureSpace() } }
            Text("Pictures", fontWeight = FontWeight.Bold)
            Text("Page pictures ${mb(pics.first)} · Covers ${mb(pics.second)} · Kept ${mb(pics.third)}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ vm.picturesOpen = true }) { Text("Open pictures") }
                TextButton({ vm.clearPictures(); tick++ }) { Text("Clear page pictures") }
                TextButton({ vm.clearCovers(); tick++ }) { Text("Clear covers") }
            }
            Text("Size limit for page pictures (the oldest go first; kept pictures don't count):", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PicStore.LIMITS.forEach { l -> FilterChip(vm.picCap == l, { vm.changePicCap(l); tick++ }, { Text(PicStore.limitLabel(l)) }) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Offer \"Save to Gallery\"")
                    Text("Adds a button in Pictures that saves a copy to your phone's Gallery (Pictures/AI-PDF).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.galleryOn, { vm.changeGallery(it) })
            }

            // backup
            val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(vm::backup) }
            val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::restore) }
            Text("Backup", fontWeight = FontWeight.Bold)
            Text("Saves your notes, highlights, bookmarks, chapters, chats and saved answers to one file. Keep it somewhere safe (e.g. Google Drive).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ saveBackup.launch("AI-PDF backup ${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.json") }) { Text("Back up") }
                OutlinedButton({ openBackup.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("Restore") }
            }

            HorizontalDivider()
            TextButton({ advanced = !advanced }, contentPadding = PaddingValues(0.dp)) {
                Text(if (advanced) "Advanced ▴" else "Advanced ▾", style = MaterialTheme.typography.titleMedium)
            }
            if (advanced) {
                Text("Have a model file already? (.litertlm)", fontWeight = FontWeight.Bold)
                OutlinedButton({ pickModel.launch(arrayOf("*/*")) }, enabled = !vm.busy) { Text("Pick a model file") }
            }

            HorizontalDivider()
            // easter egg: tap the logo 7 times
            var taps by remember { mutableIntStateOf(0) }
            var egg by remember { mutableStateOf(false) }
            if (egg) androidx.compose.ui.window.Dialog({ egg = false; taps = 0 }) {
                Card(shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // pixel art: drawn without smoothing so it stays crisp
                        androidx.compose.foundation.Image(bitmap = ImageBitmap.imageResource(R.drawable.easter_makitian), contentDescription = "MakiTiAn",
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f), contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
                        Text("Made with ♥ by MakiTiAn", Modifier.padding(16.dp, 14.dp, 16.dp, 2.dp), style = MaterialTheme.typography.titleMedium)
                        Text("You found the secret. Happy studying!", Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton({ egg = false; taps = 0 }, Modifier.padding(bottom = 6.dp)) { Text("Close") }
                    }
                }
            }
            HorizontalDivider()
            Text("Updates", style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Check for updates automatically")
                    Text("Once a day, from the app's GitHub releases page. Nothing about you or your books is sent.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(vm.autoUpdate, { vm.changeAutoUpdate(it) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ vm.checkUpdate(true) }) { Text("Check now") }
                TextButton({ Updater.openFeedback(ctx) }) { Text("Send feedback") }
                vm.update?.let { up -> Button({ vm.installUpdate(up) }) { Text("Install update ${up.tag}") } }
            }
            vm.updateStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.logo_mark), null,
                    Modifier.size(36.dp).clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null) {
                        taps++
                        if (taps == 4) android.widget.Toast.makeText(ctx, "3 more…", android.widget.Toast.LENGTH_SHORT).show()
                        if (taps >= 7) egg = true
                    })
                Spacer(Modifier.width(12.dp))
                Text("AI-PDF", style = MaterialTheme.typography.titleMedium)
            }
            Text("AI-PDF $version · works offline · your files never leave your phone",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
