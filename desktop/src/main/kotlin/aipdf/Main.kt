package aipdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.*
import java.awt.Desktop
import java.net.URI
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.Executors
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.UIManager
import javax.swing.filechooser.FileNameExtensionFilter

val APP_DIR = File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "AI-PDF").apply { mkdirs() }
private val coverPool = Executors.newFixedThreadPool(2).asCoroutineDispatcher()

class Msg(val user: Boolean, text: String) {
    var text by mutableStateOf(text)
    var status by mutableStateOf("")
    var sources by mutableStateOf(emptyList<Hit>())
    var followUps by mutableStateOf(emptyList<String>())
    var figure by mutableStateOf(-1)
    var done by mutableStateOf(true)
    var terms = emptyList<String>()
    val cited: Set<Int> get() = Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]").findAll(text)
        .flatMap { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }.toSet()
}

data class ReadReq(val book: Book, val page: Int?, val terms: List<String>, val passage: String?)

/** All app data and actions. */
class AppState(private val scope: CoroutineScope) {
    private val prefs = Preferences.userRoot().node("ai-pdf")
    private val store = Store(File(APP_DIR, "library.db"))
    private val indexer = Indexer(store)
    private val modelDir = File(APP_DIR, "models")
    @Volatile private var ai: Ai? = null

    val msgs = mutableStateListOf<Msg>()
    var books by mutableStateOf(store.books()); private set
    var status by mutableStateOf("")
    var busy by mutableStateOf(false); private set
    var generating by mutableStateOf(false); private set
    var category by mutableStateOf<String?>(null)
    var folder by mutableStateOf(prefs.get("folder", null)); private set
    var modelInfo by mutableStateOf("None — search-only mode"); private set
    var modelPath by mutableStateOf(prefs.get("model", null)); private set
    var useGpu by mutableStateOf(prefs.getBoolean("gpu", true)); private set
    var textScale by mutableStateOf(prefs.getFloat("scale", 1f)); private set
    var night by mutableStateOf(prefs.getBoolean("night", false)); private set
    var theme by mutableStateOf(prefs.get("theme", "dark")); private set
    var style by mutableStateOf(prefs.get("style", "detailed")); private set
    var dlText by mutableStateOf<String?>(null); private set
    var dlFraction by mutableStateOf(0f); private set
    var dlError by mutableStateOf<String?>(null); private set
    var downloaded by mutableStateOf(emptySet<String>()); private set
    var gpus by mutableStateOf(emptyList<Pair<String, Long>>()); private set
    var gpuNote by mutableStateOf<String?>(null); private set

    // ---------- app updates (from the app's GitHub releases) ----------
    var autoUpdate by mutableStateOf(prefs.getBoolean("autoupdate", true)); private set
    var update by mutableStateOf<Updater.Release?>(null)
    var updateStatus by mutableStateOf<String?>(null); private set
    var updating by mutableStateOf(false); private set
    fun changeAutoUpdate(on: Boolean) { autoUpdate = on; prefs.putBoolean("autoupdate", on) }
    fun checkUpdate(manual: Boolean) {
        val now = System.currentTimeMillis()
        if (!manual && (!autoUpdate || now - prefs.getLong("updatecheck", 0) < 20 * 3600_000L)) return
        if (manual) updateStatus = "Checking…"
        scope.launch(Dispatchers.IO) {
            val r = Updater.latest()
            prefs.putLong("updatecheck", now)
            when {
                r == null -> if (manual) updateStatus = "Couldn't check for updates. Are you online?"
                Updater.newer(r.tag) -> {
                    update = r; updateStatus = null
                    // ask once per version; after that it waits quietly in Settings
                    if (!manual && prefs.get("updateasked", null) != r.tag) { updatePopup = true; prefs.put("updateasked", r.tag) }
                }
                else -> if (manual) updateStatus = "You have the newest version ($APP_VERSION)."
            }
        }
    }
    var updatePopup by mutableStateOf(false)
    /** Downloads the new version, then closes the app; a small script swaps the files and starts it again. */
    fun installUpdate(r: Updater.Release, exit: () -> Unit) {
        if (updating) return
        val dest = Updater.installDir()
        if (dest == null || r.zipUrl == null) {
            updateStatus = "This copy of AI-PDF can't update itself here. Opening the download page: unzip the new version over this one."
            runCatching { Desktop.getDesktop().browse(URI(r.page)) }
            return
        }
        updating = true
        scope.launch(Dispatchers.IO) {
            try {
                updateStatus = "Downloading the update… 0%"
                val zip = Updater.download(r) { updateStatus = "Downloading the update… $it%" }
                updateStatus = "Installing: AI-PDF will close and open again in a moment…"
                Updater.startSwap(zip, dest)
                delay(800)
                close(); exit()
            } catch (e: Throwable) {
                updateStatus = "The update didn't finish (${e.message}). Try again later."
            } finally { updating = false }
        }
    }
    @Volatile private var dlCancel = false
    @Volatile private var syncStop = false
    @Volatile private var picker: Process? = null
    private var syncJob: Job? = null
    var picking by mutableStateOf(false); private set
    private var genJob: Job? = null

    init {
        checkUpdate(false)
        refreshDownloaded()
        modelPath?.let { if (File(it).exists()) loadModel(it) }
        scope.launch(Dispatchers.IO) { gpus = LlamaAi.gpus() }
        sync()
    }

    val vramMb get() = gpus.maxOfOrNull { it.second } ?: 0L
    fun categories() = books.map { it.category }.distinct().sorted()
    fun lastPage(id: Long) = prefs.getInt("page_$id", 1)
    fun saveLastPage(id: Long, p: Int) = prefs.putInt("page_$id", p)
    fun findInBook(id: Long, q: String) = runCatching { store.findInBook(id, q) }.getOrDefault(emptyList())
    fun toggleNight() { night = !night; prefs.putBoolean("night", night) }
    fun setThemeMode(t: String) { theme = t; prefs.put("theme", t) }
    fun setAnswerStyle(v: String) { style = v; prefs.put("style", v) }
    fun scaleText(d: Float) { textScale = (textScale + d).coerceIn(0.8f, 1.6f); prefs.putFloat("scale", textScale) }

    companion object {
        /** PowerShell for Windows' own folder picker, opened in front of the app. */
        fun pickerScript(from: String): String {
            val start = from.replace("'", "''")
            return "Add-Type -AssemblyName System.Windows.Forms, System.Drawing; " +
            "\$d = New-Object System.Windows.Forms.FolderBrowserDialog; \$d.Description = 'Choose your book folder'; " +
            "\$d.ShowNewFolderButton = \$false; if ('$start') { \$d.SelectedPath = '$start' }; " +
            // a tiny always-on-top window off screen owns the picker, so it opens in front of the app
            "\$w = New-Object System.Windows.Forms.Form; \$w.TopMost = \$true; \$w.ShowInTaskbar = \$false; " +
            "\$w.StartPosition = 'Manual'; \$w.Location = New-Object System.Drawing.Point(-3000,-3000); \$w.Size = New-Object System.Drawing.Size(1,1); " +
            "\$w.Show(); \$w.Activate(); \$r = \$d.ShowDialog(\$w); \$w.Close(); " +
            "if (\$r -eq 'OK') { [Console]::OutputEncoding = [Text.Encoding]::UTF8; \$d.SelectedPath }"
        }
    }

    /**
     * Windows' own folder picker (the Java one can freeze for minutes on OneDrive folders).
     * Works while books are being read: reading stops and starts again on the new folder.
     */
    fun chooseFolder() {
        if (picking) { picker?.destroyForcibly(); return }   // tap "Choosing…" again to give up
        picking = true
        scope.launch(Dispatchers.IO) {
            val win = System.getProperty("os.name").startsWith("Windows", true)
            val picked: String? = if (win) runCatching {
                val ps = pickerScript(folder ?: "")
                val p = ProcessBuilder("powershell", "-NoProfile", "-STA", "-WindowStyle", "Hidden", "-Command", ps).redirectErrorStream(false).start()
                picker = p
                val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
                p.waitFor()
                out.lines().lastOrNull { it.isNotBlank() }?.trim()?.takeIf { File(it).isDirectory } ?: ""
            }.getOrNull() else null
            val chosen = when {
                picked == null -> withContext(Dispatchers.Main) {   // not Windows, or PowerShell missing: Java's picker
                    val fc = JFileChooser(folder).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Choose your book folder" }
                    if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) fc.selectedFile.path else null
                }
                picked == "" -> null
                else -> picked
            }
            picker = null; picking = false
            if (chosen != null) useFolder(chosen)
        }
    }

    /** Also used by the folder box, so a path can be pasted. */
    fun useFolder(path: String) {
        val f = File(path.trim().trim('"'))
        if (!f.isDirectory) { status = "Folder not found: ${f.path}"; return }
        folder = f.path; prefs.put("folder", folder)
        scope.launch { stopSync(); sync() }
    }

    fun stopReading() { scope.launch { stopSync(); busy = false; status = "Stopped. Tap Sync to continue." } }

    private suspend fun stopSync() {
        syncJob?.let { syncStop = true; it.join() }
        syncStop = false
    }

    fun sync() {
        val f = folder ?: return
        if (busy) return
        busy = true; syncStop = false
        syncJob = scope.launch(Dispatchers.IO) {
            try { indexer.sync(File(f), { syncStop }) { status = it; books = store.books() } }
            catch (e: Indexer.Stopped) { status = "Stopped" }
            catch (e: Throwable) { status = "Sync error: ${e.message}" }
            finally { runCatching { books = store.books() }; busy = false }
        }
    }

    // ---------- AI model ----------
    private fun refreshDownloaded() { downloaded = Models.LIST.filter { Models.local(it, modelDir) != null }.map { it.name }.toSet() }
    fun isActive(m: ModelInfo) = modelPath != null && Models.local(m, modelDir)?.path == modelPath

    fun download(m: ModelInfo) {
        if (dlText != null) return
        dlCancel = false; dlError = null; dlText = "Starting ${m.name}…"; dlFraction = 0f
        scope.launch(Dispatchers.IO) {
            try {
                val f = Models.download(m, modelDir, { got, total ->
                    dlFraction = if (total > 0) got.toFloat() / total else 0f
                    dlText = "Downloading ${m.name}: ${got shr 20} / ${if (total > 0) total shr 20 else m.sizeMb} MB"
                }) { dlCancel }
                dlText = null; refreshDownloaded(); use(f.path)
            } catch (e: Throwable) {
                dlText = null
                if (!dlCancel) dlError = "${e.message ?: "Download failed"}. Check your internet and try again; it resumes where it stopped."
            }
        }
    }

    fun cancelDownload() { dlCancel = true }
    fun use(path: String) { modelPath = path; prefs.put("model", path); loadModel(path) }
    fun use(m: ModelInfo) { Models.local(m, modelDir)?.let { use(it.path) } }

    fun delete(m: ModelInfo) {
        val f = Models.local(m, modelDir) ?: return
        if (modelPath == f.path) { ai?.close(); ai = null; modelPath = null; prefs.remove("model"); modelInfo = "None — search-only mode" }
        f.delete(); refreshDownloaded()
    }

    fun pickModelFile() {
        val fc = JFileChooser().apply { fileFilter = FileNameExtensionFilter("AI model (.litertlm, .gguf)", "litertlm", "gguf"); dialogTitle = "Choose a model file" }
        if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) use(fc.selectedFile.path)
    }

    private fun loadModel(path: String) {
        scope.launch(Dispatchers.IO) {
            modelInfo = "Loading…"
            // the app closed while trying the graphics card last time: use the processor from now on
            val crashed = File(APP_DIR, "gpu-trying")
            if (crashed.exists()) {
                crashed.delete()
                if (useGpu) { useGpu = false; prefs.putBoolean("gpu", false); gpuNote = "The graphics card made the app close last time, so the AI now runs on the processor. You can turn the graphics card back on below." }
            }
            runCatching { ai?.close() }; ai = null
            try {
                val a = if (path.endsWith(".gguf", true)) LlamaAi(File(path), useGpu) { modelInfo = it } else LiteAi(path, useGpu, File(APP_DIR, "cache"))
                ai = a; modelInfo = a.label + if (a.vision) " · reads figures" else ""
            } catch (e: Throwable) {
                modelInfo = "Failed to load: ${e.message}"
                runCatching { File(APP_DIR, "model.log").appendText("${java.time.LocalDateTime.now()} $path\n${e.stackTraceToString()}\n") }
            }
        }
    }

    fun toggleGpu() { useGpu = !useGpu; prefs.putBoolean("gpu", useGpu); modelPath?.let { if (File(it).exists()) loadModel(it) } }

    // ---------- Ask ----------
    fun newChat() { if (!generating) msgs.clear() }
    fun stop() { genJob?.cancel() }

    fun ask(q: String) {
        if (q.isBlank() || generating) return
        val question = q.trim(); val st = style
        val prevQ = msgs.lastOrNull { it.user }?.text
        val prevA = msgs.lastOrNull { !it.user }?.text?.takeIf { ai != null && it.isNotBlank() }
        msgs += Msg(true, question)
        val reply = Msg(false, "").also { it.done = false; it.status = "Searching your library…"; msgs += it }
        generating = true
        genJob = scope.launch(Dispatchers.IO) {
            val model = ai
            try {
                val fixes = runCatching { store.spellFix(TextUtil.terms(question)) }.getOrDefault(emptyMap())
                val question = TextUtil.applyFixes(question, fixes)
                val rq = if (prevQ != null && TextUtil.terms(question).size < 4) "$question $prevQ" else question
                if (model != null) reply.status = "Finding related terms…"
                var aiWords = ""
                if (model != null) runCatching { model.generate(Prompts.keywords(rq)) { aiWords = it.take(300) } }
                reply.status = "Searching your library…"
                reply.terms = TextUtil.terms(rq + " " + aiWords)
                var hits = store.search(TextUtil.expand(rq) + " " + aiWords, category, 6, TextUtil.terms(question))
                val own = TextUtil.terms(TextUtil.expand(rq) + " " + aiWords)
                if (own.isNotEmpty() && hits.none { h -> own.any { t -> Regex("\\b${Regex.escape(t.take(maxOf(4, t.length - 2)))}", RegexOption.IGNORE_CASE).containsMatchIn(h.text) } })
                    hits = emptyList()
                // "discuss / explain" questions: also read the next page of the best section
                val discuss = Regex("(?i)^\\s*(discuss|explain|describe|overview|summari[sz]e|tell me about|what (is|are)|approach to|management of|how (do|to) (manage|treat))\\b").containsMatchIn(question)
                if (discuss && hits.isNotEmpty()) {
                    val h = hits[0]; val next = runCatching { store.pageText(h.fileId, h.page + 1) }.getOrDefault("")
                    if (next.isNotBlank()) hits = listOf(h.copy(text = h.text + "\n" + next.take(2400))) + hits.drop(1)
                }
                // different editions of the same book among the sources
                val all = store.books()
                val ed = hits.map { it.fileId }.distinct().mapNotNull { id -> all.firstOrNull { it.id == id } }
                    .groupBy { TextUtil.family(it.name) }.filterKeys { it != null }
                    .filterValues { l -> l.mapNotNull { TextUtil.edition(it.name) }.distinct().size >= 2 }
                val editionNote = if (ed.isEmpty()) "" else "_Sources include different editions (" + ed.values.flatten().joinToString(", ") { it.name.take(40) } +
                    "). Doses and guidelines can differ, so check against the newest._"
                reply.sources = hits
                var fig: File? = null
                if (hits.isNotEmpty()) { val fi = Figures.pick(question, hits); if (fi >= 0) { fig = Figures.file(hits[fi]); reply.figure = if (fig != null) fi else -1 } }
                val see = model?.vision == true && fig != null
                when {
                    hits.isEmpty() -> reply.text = "Not found in your library. Try other words or a key term from the book."
                    model == null -> reply.text = "No AI model loaded, so here are the best matching passages:\n\n" +
                        hits.mapIndexed { i, h -> "**[${i + 1}] ${h.book}, ${Formats.unit(h.kind)} ${h.page}**\n${h.text.take(600)}" }.joinToString("\n\n")
                    else -> {
                        val max = 1600
                        reply.status = if (see) "Reading the figure…" else if (Prompts.plans(st)) "Thinking…" else ""
                        var raw = ""
                        val firstMax = if (discuss) max * 2 else max
                        suspend fun write(withFigure: Boolean) =
                            model.generate(Prompts.answer(question, hits, prevQ, prevA, st, max, if (withFigure) reply.figure else -1, firstMax),
                                if (withFigure) Figures.forAi(fig!!)?.path else null) { t ->
                                raw = t
                                if (Prompts.plans(st)) { val i = t.indexOf("ANSWER:"); if (i >= 0) { reply.status = ""; reply.text = t.substring(i + 7).trimStart() } }
                                else { reply.status = ""; reply.text = t }
                            }
                        try { write(see) } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                            // reading the picture failed on this PC: answer from the text alone (the figure is still shown)
                            if (!see) throw e
                            ErrorLog.add("answer with figure", e)
                            reply.status = "Answering from the text…"; reply.text = ""; raw = ""
                            write(false)
                        }
                        if (reply.text.isBlank()) reply.text = raw.substringAfter("ANSWER:").replace(Regex("(?s)^\\s*NOTES:.*?\\n\\n"), "").trim()
                        if (st != "quick" && !reply.text.trim().startsWith("Not found", true)) {
                            reply.status = "Double-checking against your books…"
                            val draft = reply.text; var checked = ""
                            runCatching { model.generate(Prompts.check(question, hits, draft, max, firstMax)) { checked = it } }
                            if (checked.trim().length >= draft.length * 0.4) reply.text = checked.trim()
                        }
                        reply.text = Prompts.guard(reply.text, hits)
                        if (reply.text.trim().startsWith("Not found", true)) reply.text = reply.text.trim() + "\n\nThe closest passages are listed below. Click one to check it yourself."
                        reply.status = ""
                        if (!reply.text.startsWith("Not found")) runCatching {
                            var f = ""
                            model.generate(Prompts.followUps(question, reply.text)) { f = it }
                            reply.followUps = f.lines().map { it.trim().trimStart('-', '*', '•', ' ').trim() }.filter { it.length in 8..120 && it.endsWith("?") }.take(3)
                        }
                    }
                }
                if (editionNote.isNotEmpty() && hits.isNotEmpty()) reply.text += "\n\n" + editionNote
                val shelf = all.filter { category == null || it.category == category }
                val waiting = shelf.count { !it.done }; val failed = shelf.count { it.done && it.pages < 0 }
                if (waiting + failed > 0) reply.text += "\n\n_⚠️ " + listOfNotNull(
                    if (waiting > 0) "$waiting book${if (waiting > 1) "s are" else " is"} still being read" else null,
                    if (failed > 0) "$failed couldn't be read" else null).joinToString(" and ") + ", so this answer may be incomplete._"
                if (fixes.isNotEmpty()) reply.text = "_Showing results for **${fixes.values.joinToString(", ")}**._\n\n" + reply.text
            } catch (e: CancellationException) {
                reply.text = reply.text.trimEnd() + if (reply.text.isBlank()) "_(stopped)_" else "\n\n_(stopped)_"
            } catch (e: Throwable) {
                ErrorLog.add("answer: $question", e)
                reply.text = (if (reply.text.isNotBlank()) reply.text.trimEnd() + "\n\n" else "") +
                    "⚠️ The AI stopped with an error: ${e.message ?: e.javaClass.simpleName}\n\n" +
                    "_Try again, or ask in fewer words. If it keeps happening, use **Send feedback** in Settings and paste the end of errors.log " +
                    "(Settings → Open app data folder)._"
            } finally {
                reply.status = ""; reply.done = true; generating = false
            }
        }
    }

    fun asText(q: String, m: Msg) = buildString {
        if (q.isNotBlank()) append("Q: $q\n\n")
        append(Markdown.plain(m.text).trim())
        if (m.sources.isNotEmpty()) append("\n\nSources: " + m.sources.mapIndexed { i, h -> "[${i + 1}] ${h.book}, ${Formats.unit(h.kind)} ${h.page}" }.joinToString("; "))
    }

    fun close() { runCatching { ai?.close() } }
}

/** Chart/table/flowchart pages shown in the chat. */
object Figures {
    private val VISUAL_Q = Regex("(?i)\\b(algorithm|flow ?chart|figure|fig\\.?|chart|table|diagram|picture|image|illustration|graph|steps|protocol|pathway|box)")
    private val VISUAL_TEXT = Regex("(?i)\\b(figure \\d|fig\\. ?\\d|table \\d|box [a-e]\\b|algorithm|flow ?chart|appendix [a-z]\\b|diagram)")

    fun pick(question: String, hits: List<Hit>): Int {
        val pdf = hits.withIndex().filter { it.value.kind == "pdf" }
        if (pdf.isEmpty()) return -1
        val visual = pdf.firstOrNull { VISUAL_TEXT.containsMatchIn(it.value.text) }
        return when {
            VISUAL_Q.containsMatchIn(question) -> (visual ?: pdf.first()).index
            visual != null && visual.index == 0 -> 0
            else -> -1
        }
    }

    /** A smaller copy of the figure for the AI to look at (big page pictures can fail or be very slow). */
    fun forAi(f: File): File? = runCatching {
        val out = File(f.parentFile, f.nameWithoutExtension + "_ai.jpg")
        if (out.exists()) return out
        val img = ImageIO.read(f)
        val k = minOf(1.0, 1024.0 / maxOf(img.width, img.height))
        val w = (img.width * k).toInt().coerceAtLeast(1); val h = (img.height * k).toInt().coerceAtLeast(1)
        val small = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        small.createGraphics().apply {
            setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            color = java.awt.Color.WHITE; fillRect(0, 0, w, h); drawImage(img, 0, 0, w, h, null); dispose()
        }
        ImageIO.write(small, "jpg", out); out
    }.getOrNull()

    fun file(h: Hit): File? = runCatching {
        val f = File(APP_DIR, "figs/${h.fileId}_${h.page}.png")
        if (f.exists()) return f
        val img = Formats.openPdf(File(h.path)).use { org.apache.pdfbox.rendering.PDFRenderer(it).renderImage(h.page - 1, 2.2f) }
        f.parentFile.mkdirs(); ImageIO.write(trim(img), "png", f); f
    }.getOrNull()

    private fun trim(b: BufferedImage): BufferedImage {
        fun ink(x: Int, y: Int) = (b.getRGB(x, y) and 0xFF) < 235 || ((b.getRGB(x, y) shr 8) and 0xFF) < 235
        var top = 0; while (top < b.height - 1 && (0 until b.width step 2).none { ink(it, top) }) top++
        var bottom = b.height - 1; while (bottom > top && (0 until b.width step 2).none { ink(it, bottom) }) bottom--
        var left = 0; while (left < b.width - 1 && (top..bottom step 3).none { ink(left, it) }) left++
        var right = b.width - 1; while (right > left && (top..bottom step 3).none { ink(right, it) }) right--
        val l = (left - 16).coerceAtLeast(0); val t = (top - 16).coerceAtLeast(0)
        val r = (right + 16).coerceAtMost(b.width - 1); val btm = (bottom + 16).coerceAtMost(b.height - 1)
        return if (r - l < 50 || btm - t < 50) b else b.getSubimage(l, t, r - l + 1, btm - t + 1)
    }
}

object Markdown {
    private val LATEX = listOf("\\rightarrow" to "→", "\\Rightarrow" to "⇒", "\\to" to "→", "\\leftarrow" to "←", "\\geq" to "≥", "\\ge" to "≥",
        "\\leq" to "≤", "\\le" to "≤", "\\times" to "×", "\\pm" to "±", "\\approx" to "≈", "\\neq" to "≠", "\\degree" to "°",
        "^\\circ" to "°", "\\%" to "%", "\\uparrow" to "↑", "\\downarrow" to "↓", "\\cdot" to "·", "\\mu" to "µ")

    /** Turns LaTeX the model sometimes writes ($\\rightarrow$) into normal symbols. */
    fun clean(s: String): String {
        if (!s.contains('\\')) return s
        var t = s
        LATEX.forEach { (k, v) -> t = t.replace(Regex(Regex.escape(k) + "(?![A-Za-z])"), v) }
        return t.replace(Regex("\\$\\s*([→⇒←≥≤×±≈≠°%↑↓·µ])\\s*\\$"), " $1 ").replace(Regex("\\$([^$\\n]{1,12})\\$"), "$1")
    }

    private val INLINE = Regex("""\*\*(.+?)\*\*|(?<![\w*])[*_](?![\s*_])(.+?)(?<![\s*_])[*_](?![\w*])|`([^`]+)`|\[(\d+(?:\s*,\s*\d+)*)\]""")

    fun inline(s: String, cite: Color, citeBg: Color, onCite: (Int) -> Unit): AnnotatedString = buildAnnotatedString {
        var last = 0
        INLINE.findAll(s).forEach { m ->
            append(s.substring(last, m.range.first))
            val g = m.groupValues
            when {
                g[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[1]) }
                g[2].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[2]) }
                g[3].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(g[3]) }
                else -> g[4].split(',').mapNotNull { it.trim().toIntOrNull() }.forEach { n ->
                    append(" ")
                    withLink(LinkAnnotation.Clickable("cite$n", TextLinkStyles(SpanStyle(color = cite, background = citeBg, fontSize = 0.8.em, fontWeight = FontWeight.Bold))) { onCite(n) }) { append(" $n ") }
                }
            }
            last = m.range.last + 1
        }
        append(s.substring(last))
    }

    fun plain(md: String) = clean(md).lines().joinToString("\n") { line ->
        val t = line.trimStart()
        val body = when { t.startsWith("#") -> t.trimStart('#').trim().uppercase(); Regex("^[-*•+]\\s+").containsMatchIn(t) -> "• " + t.replaceFirst(Regex("^[-*•+]\\s+"), ""); else -> t }
        body.replace("**", "")
    }
}

@Composable
fun MarkdownText(md: String, onCite: (Int) -> Unit) {
    val cite = MaterialTheme.colorScheme.onPrimaryContainer; val citeBg = MaterialTheme.colorScheme.primaryContainer
    fun inl(s: String) = Markdown.inline(s, cite, citeBg, onCite)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Markdown.clean(md).lines().forEach { line ->
            val t = line.trimStart(); val indent = ((line.length - t.length) / 2).coerceIn(0, 3)
            if (t.isBlank()) { Spacer(Modifier.height(4.dp)); return@forEach }
            val bullet = Regex("^[-*•+]\\s+(.*)").find(t); val number = Regex("^(\\d+)[.)]\\s+(.*)").find(t)
            when {
                t.startsWith("#") -> Text(inl(t.trimStart('#').trim()), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                bullet != null -> Row(Modifier.padding(start = (8 + indent * 16).dp)) {
                    Text(if (indent == 0) "•" else "◦", Modifier.width(16.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold); Text(inl(bullet.groupValues[1]))
                }
                number != null -> Row(Modifier.padding(start = (indent * 16).dp)) {
                    Text("${number.groupValues[1]}.", Modifier.width(26.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold); Text(inl(number.groupValues[2]))
                }
                else -> Text(inl(t))
            }
        }
    }
}

fun highlightText(text: String, terms: List<String>, mark: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    Regex("[A-Za-z0-9]+").findAll(text).forEach { w ->
        if (terms.any { TextUtil.matches(w.value, it) }) addStyle(SpanStyle(background = mark, fontWeight = FontWeight.Bold), w.range.first, w.range.last + 1)
    }
}

object AppTheme {
    val Dark = darkColorScheme(
        primary = Color(0xFF4FD1C5), onPrimary = Color(0xFF0F1115), primaryContainer = Color(0xFF173A37), onPrimaryContainer = Color(0xFFCFF5F0),
        secondaryContainer = Color(0xFF232830), onSecondaryContainer = Color(0xFFF1F5F9), tertiaryContainer = Color(0xFF3A3320),
        background = Color(0xFF0F1115), onBackground = Color(0xFFF1F5F9), surface = Color(0xFF0F1115), onSurface = Color(0xFFF1F5F9),
        surfaceVariant = Color(0xFF181B20), onSurfaceVariant = Color(0xFF94A3B8),
        surfaceContainerLow = Color(0xFF14171B), surfaceContainer = Color(0xFF181B20), surfaceContainerHigh = Color(0xFF1E2228), surfaceContainerHighest = Color(0xFF252A31),
        outline = Color(0x29FFFFFF), outlineVariant = Color(0x14FFFFFF), error = Color(0xFFF87171))
    val Light = lightColorScheme(
        primary = Color(0xFF0F766E), primaryContainer = Color(0xFFD5F3EF), onPrimaryContainer = Color(0xFF053B37),
        secondaryContainer = Color(0xFFE7ECF1), background = Color(0xFFF8FAFC), surface = Color(0xFFF8FAFC), onSurfaceVariant = Color(0xFF64748B),
        surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFF1F5F9), outline = Color(0x290F172A), outlineVariant = Color(0x140F172A))
    val Type: Typography = Typography().let { t ->
        fun TextStyle.n() = copy(fontFeatureSettings = "tnum")
        t.copy(titleLarge = t.titleLarge.n(), titleMedium = t.titleMedium.n(), titleSmall = t.titleSmall.n(), bodyLarge = t.bodyLarge.n(),
            bodyMedium = t.bodyMedium.n(), bodySmall = t.bodySmall.n(), labelLarge = t.labelLarge.n(), labelMedium = t.labelMedium.n(), labelSmall = t.labelSmall.n())
    }
}

private val LOGO: BitmapPainter? by lazy {
    runCatching { AppState::class.java.getResourceAsStream("/logo.png")!!.use { BitmapPainter(ImageIO.read(it).toComposeImageBitmap()) } }.getOrNull()
}

fun main(args: Array<String>) {
    // AI-PDF.exe --self-test <work folder> [model]: used by the Windows build to check the installed app works
    if (args.firstOrNull() == "--self-test") {
        try { selfTest(args.drop(1)) } catch (e: Throwable) { e.printStackTrace(); System.out.flush(); kotlin.system.exitProcess(2) }
        return
    }
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    // made before the window: state changed while the window is first drawn could otherwise be lost (Stop stuck on)
    val state = AppState(CoroutineScope(SupervisorJob() + Dispatchers.Default))
    application {
        Window(onCloseRequest = { state.close(); exitApplication() }, title = "AI-PDF", icon = LOGO,
            state = rememberWindowState(width = 1240.dp, height = 840.dp)) { App(state) }
    }
}

@Composable
fun App(s: AppState) {
    val dark = when (s.theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    MaterialTheme(colorScheme = if (dark) AppTheme.Dark else AppTheme.Light, typography = AppTheme.Type) {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * s.textScale)) {
            var tab by remember { mutableIntStateOf(0) }
            var reading by remember { mutableStateOf<ReadReq?>(null) }
            // a newer version on the releases page (checked at most once a day; can be turned off in Settings)
            s.update?.let { up ->
                if (s.updatePopup && !s.updating) AlertDialog(onDismissRequest = { s.updatePopup = false },
                    title = { Text("New version: AI-PDF ${up.tag}") },
                    text = {
                        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            Text("You have $APP_VERSION. AI-PDF downloads the update, closes, and opens again. Your books, notes and AI model stay. " +
                                "If you choose Not now, you can update later in Settings.")
                            if (up.notes.isNotBlank()) {
                                Spacer(Modifier.height(8.dp)); Text("What's new", style = MaterialTheme.typography.titleSmall)
                                Text(up.notes.replace(Regex("[*#`]"), "").take(1500), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    },
                    confirmButton = { TextButton({ s.updatePopup = false; s.installUpdate(up) { kotlin.system.exitProcess(0) } }) { Text("Download and update") } },
                    dismissButton = { TextButton({ s.updatePopup = false }) { Text("Not now") } })
            }
            if (s.updating) s.updateStatus?.let { st ->
                AlertDialog(onDismissRequest = {}, title = { Text("Updating AI-PDF") }, text = { Text(st) }, confirmButton = {})
            }
            val open: (Hit, List<String>) -> Unit = { h, t -> s.books.find { it.id == h.fileId }?.let { reading = ReadReq(it, h.page, t, h.text) } }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Row {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        Spacer(Modifier.height(12.dp))
                        LOGO?.let { Image(it, null, Modifier.size(36.dp)) }
                        Spacer(Modifier.height(16.dp))
                        NavigationRailItem(tab == 0 && reading == null, { tab = 0; reading = null }, { Icon(Icons.Outlined.QuestionAnswer, null) }, label = { Text("Ask") })
                        NavigationRailItem(tab == 1 && reading == null, { tab = 1; reading = null }, { Icon(Icons.Outlined.LocalLibrary, null) }, label = { Text("Library") })
                        NavigationRailItem(tab == 2 && reading == null, { tab = 2; reading = null }, { Icon(Icons.Outlined.Settings, null) }, label = { Text("Settings") })
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        val r = reading
                        when {
                            r != null -> Reader(s, r) { reading = null }
                            tab == 0 -> AskScreen(s, open)
                            tab == 1 -> LibraryScreen(s) { reading = ReadReq(it, null, emptyList(), null) }
                            else -> SettingsScreen(s)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FilterMenu(s: AppState) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(onClick = { open = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.MenuBook, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp)); Text(s.category ?: "All books", style = MaterialTheme.typography.labelLarge)
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(20.dp))
            }
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("All books") }, { s.category = null; open = false })
            s.categories().forEach { c -> DropdownMenuItem({ Text(c) }, { s.category = c; open = false }) }
        }
    }
}

@Composable fun PagePill(text: String) {
    Box(Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp, vertical = 3.dp)) {
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable fun KindBadge(kind: String) {
    Box(Modifier.clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 5.dp, vertical = 2.dp)) {
        Text(kind.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
    }
}

@Composable fun ActionButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
        Icon(icon, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

private val STYLES = listOf("quick" to "Quick", "detailed" to "Detailed", "notes" to "Study notes", "simple" to "Explain simply")

// ======================= Ask =======================
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskScreen(s: AppState, open: (Hit, List<String>) -> Unit) {
    var q by remember { mutableStateOf("") }
    var modeMenu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val list = rememberLazyListState()
    LaunchedEffect(s.msgs.size, s.msgs.lastOrNull()?.text?.length) { if (s.msgs.isNotEmpty()) list.scrollToItem(s.msgs.lastIndex, Int.MAX_VALUE) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(20.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ask your library", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            FilterMenu(s); Spacer(Modifier.width(8.dp))
            OutlinedButton({ s.newChat() }) { Icon(Icons.Outlined.AddComment, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("New chat") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (s.msgs.isEmpty()) Column(Modifier.align(Alignment.Center).widthIn(max = 560.dp).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                LOGO?.let { Image(it, null, Modifier.size(80.dp)) }
                Spacer(Modifier.height(16.dp))
                Text("Ask your books anything", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text("Answers come only from your own files, with the page they came from.\nFirst time? Open Settings to choose your book folder and download an AI model.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            } else LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(28.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                items(s.msgs) { m ->
                    if (m.user) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                        Text(m.text, Modifier.widthIn(max = 640.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).padding(14.dp, 10.dp),
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    } else Column(Modifier.widthIn(max = 880.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (m.status.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                            Text(m.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val notFound = m.text.trimStart().startsWith("Not found")
                        if (m.text.isNotEmpty()) {
                            if (notFound) OutlinedCard(colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                Row(Modifier.padding(12.dp)) {
                                    Icon(Icons.Outlined.Info, null, Modifier.size(18.dp)); Spacer(Modifier.width(10.dp))
                                    SelectionContainer { MarkdownText(m.text) { n -> m.sources.getOrNull(n - 1)?.let { open(it, m.terms) } } }
                                }
                            } else SelectionContainer { MarkdownText(m.text) { n -> m.sources.getOrNull(n - 1)?.let { open(it, m.terms) } } }
                        }
                        m.sources.getOrNull(m.figure)?.let { h ->
                            val img by produceState<ImageBitmap?>(null, h.fileId, h.page) { value = withContext(Dispatchers.IO) { Figures.file(h)?.let { ImageIO.read(it)?.toComposeImageBitmap() } } }
                            img?.let {
                                Image(it, "Figure", Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).background(Color.White).clickable { open(h, m.terms) },
                                    contentScale = ContentScale.FillWidth)
                                Text("From ${h.book}, ${Formats.unit(h.kind)} ${h.page} · click to open the page", style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (m.sources.isNotEmpty() && m.done) {
                            val used = m.cited; val all = used.isEmpty() || notFound
                            val (shown, others) = m.sources.withIndex().partition { all || (it.index + 1) in used }
                            var openSrc by remember(m) { mutableStateOf(false) }
                            Row(Modifier.widthIn(max = 760.dp).fillMaxWidth().clickable { openSrc = !openSrc }.padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text((if (notFound) "Closest passages" else "Sources") + " (${shown.size})", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(shown.map { it.value.book }.distinct().joinToString(" · "), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Icon(if (openSrc) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (openSrc) shown.forEach { (i, h) -> SourceRow(i + 1, h, true) { open(h, m.terms) } }
                            if (openSrc && others.isNotEmpty()) {
                                var expand by remember(m) { mutableStateOf(false) }
                                TextButton({ expand = !expand }) { Text((if (expand) "Hide" else "Also searched") + " (${others.size})") }
                                if (expand) others.forEach { (i, h) -> SourceRow(i + 1, h, false) { open(h, m.terms) } }
                            }
                            Row {
                                ActionButton(Icons.Outlined.ContentCopy, "Copy") {
                                    clipboard.setText(AnnotatedString(s.asText(s.msgs.getOrNull(s.msgs.indexOf(m) - 1)?.text ?: "", m)))
                                }
                            }
                        }
                        if (m.done && m.followUps.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            m.followUps.forEach { f -> SuggestionChip({ s.ask(f) }, { Text(f) }, enabled = !s.generating) }
                        }
                    }
                }
            }
        }
        OutlinedCard(Modifier.fillMaxWidth().padding(20.dp, 6.dp, 20.dp, 14.dp), shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 6.dp)) {
                Box {
                    Surface(onClick = { modeMenu = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(6.dp))
                            Text(STYLES.first { it.first == s.style }.second, style = MaterialTheme.typography.labelMedium); Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
                        }
                    }
                    DropdownMenu(modeMenu, { modeMenu = false }) {
                        STYLES.forEach { (k, l) -> DropdownMenuItem({ Text(l) }, { s.setAnswerStyle(k); modeMenu = false }, trailingIcon = { if (s.style == k) Icon(Icons.Outlined.Check, null) }) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextField(q, { q = it }, Modifier.weight(1f).onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) { s.ask(q); q = ""; true } else false
                    }, placeholder = { Text("Ask your library…  (Enter to send, Shift+Enter for a new line)") }, maxLines = 6,
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                    if (s.generating) FilledTonalIconButton({ s.stop() }) { Icon(Icons.Outlined.StopCircle, "Stop") }
                    else FilledIconButton({ s.ask(q); q = "" }, enabled = q.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
                }
            }
        }
    }
}

@Composable
fun SourceRow(n: Int, h: Hit, used: Boolean, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, Modifier.widthIn(max = 760.dp).fillMaxWidth().alpha(if (used) 1f else 0.6f),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("$n", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            KindBadge(h.kind)
            Text(h.book, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            PagePill(if (h.printed > 0) "${Formats.unit(h.kind)} ${h.printed} · PDF ${h.page}" else "${Formats.unit(h.kind)} ${h.page}")
        }
    }
}

// ======================= Library =======================
object Covers {
    fun get(b: Book): ImageBitmap? = runCatching {
        val f = File(APP_DIR, "covers/${b.id}_${b.path.hashCode()}.png")
        if (f.exists()) return ImageIO.read(f)?.toComposeImageBitmap()
        val img = when (b.kind) {
            "pdf" -> Formats.openPdf(File(b.path)).use { org.apache.pdfbox.rendering.PDFRenderer(it).renderImage(0, 0.6f) }
            "epub" -> Formats.epubCover(File(b.path))
            else -> null
        } ?: return null
        f.parentFile.mkdirs(); ImageIO.write(img, "png", f)
        img.toComposeImageBitmap()
    }.getOrNull()
}

@Composable
fun LibraryScreen(s: AppState, open: (Book) -> Unit) {
    var q by remember { mutableStateOf("") }
    val list = s.books.filter { (s.category == null || it.category == s.category) && it.name.contains(q, true) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(20.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Library", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            OutlinedTextField(q, { q = it }, Modifier.width(320.dp), placeholder = { Text("Find a book") },
                leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, shape = RoundedCornerShape(24.dp))
            Spacer(Modifier.width(8.dp)); FilterMenu(s)
        }
        if (s.busy) Text(s.status, Modifier.padding(20.dp, 0.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (s.books.isEmpty()) Text("No books yet. Go to Settings and choose your book folder.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            items(list, key = { it.id }) { b ->
                val cover by produceState<ImageBitmap?>(null, b.id, b.path) { value = withContext(coverPool) { Covers.get(b) } }
                Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { open(b) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(0.7f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                        cover?.let { Image(it, b.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            ?: Text(b.name, Modifier.padding(10.dp), textAlign = TextAlign.Center, maxLines = 6)
                        if (b.kind != "pdf") Box(Modifier.align(Alignment.TopStart).padding(6.dp)) { KindBadge(b.kind) }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(b.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(when { !b.done -> "indexing…"; b.pages < 0 -> "couldn't read"; else -> "${b.pages} " + Formats.unitPlural(b.kind) },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ======================= Settings =======================
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(s: AppState) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp).widthIn(max = 820.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        // plain step-by-step guide, open until the first book folder is chosen
        var guide by remember { mutableStateOf(s.folder == null) }
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("How to use AI-PDF", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    TextButton({ guide = !guide }) { Text(if (guide) "Hide" else "Show") }
                }
                if (guide) listOf(
                    "Put your books (PDF, EPUB, Word, TXT) in one folder. Folders inside it become shelves.",
                    "Below, click Choose folder and pick that folder (or paste its location and click Use). Wait while it reads your books.",
                    "Under AI model, click Download on a model marked \"Fits this PC\". Gemma 4 E2B suits office laptops.",
                    "Click Ask on the left, type your question and press Enter. Click a source to open its page.",
                    "Always check important facts and numbers on the source page. ⚠️ means a number wasn't found on that page.",
                    "Something wrong, or an idea? Click Send feedback below. New versions are offered automatically.",
                ).forEachIndexed { n, t -> Text("${n + 1}. $t", style = MaterialTheme.typography.bodyMedium) }
            }
        }

        Text("Your books", style = MaterialTheme.typography.titleLarge)
        Text(s.folder ?: "No folder chosen yet. Pick the folder with your PDF, EPUB, Word and TXT files; subfolders become categories.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ s.chooseFolder() }) { Text(if (s.picking) "Choosing… (tap to cancel)" else "Choose folder") }
            if (s.busy) OutlinedButton({ s.stopReading() }) { Text("Stop") }
            else OutlinedButton({ s.sync() }, enabled = s.folder != null) { Text("Sync") }
        }
        var typed by remember(s.folder) { mutableStateOf(s.folder ?: "") }
        OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Or paste the folder path") },
            trailingIcon = { if (typed.isNotBlank() && typed != s.folder) TextButton({ s.useFolder(typed) }) { Text("Use") } })
        if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (s.status.isNotEmpty()) Text(s.status, style = MaterialTheme.typography.bodySmall)
        Text("${s.books.size} books", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("AI model", style = MaterialTheme.typography.titleLarge)
        val vram = s.vramMb
        Text((if (Models.ramGb > 0) "Memory (RAM): ${Models.ramGb} GB · " else "") +
            (if (s.gpus.isEmpty()) "Graphics card: none found (the AI runs on the processor; fine for Gemma 4 E2B)."
             else "Graphics card: " + s.gpus.joinToString { "${it.first} (${"%.0f".format(it.second / 1024.0)} GB)" }),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        s.gpuNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Text("Now using: ${s.modelInfo}", Modifier.padding(12.dp).fillMaxWidth())
        }
        s.dlText?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator({ s.dlFraction }, Modifier.fillMaxWidth())
            TextButton({ s.cancelDownload() }) { Text("Cancel download") }
        }
        s.dlError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        listOf(false to "Standard models (most PCs, no graphics card needed)", true to "Bigger models (need a strong graphics card and lots of memory)").forEach { (big, title) ->
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
            Models.LIST.filter { it.big == big }.forEach { m ->
                val have = m.name in s.downloaded; val active = s.isActive(m)
                val fit = Models.fit(m, vram)
                OutlinedCard(Modifier.fillMaxWidth(), colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(m.name, fontWeight = FontWeight.Bold)
                            Text("${m.note} · %.1f GB download".format(m.sizeMb / 1000f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text((if (fit == Fit.GOOD) "✓ " else if (fit == Fit.NO) "✕ " else "") + fit.label +
                                " · needs ${m.minRamGb} GB memory" + (if (m.big) ", ${m.vramGb} GB graphics memory for full speed" else ""),
                                style = MaterialTheme.typography.labelMedium,
                                color = when (fit) { Fit.GOOD -> MaterialTheme.colorScheme.primary; Fit.NO -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurfaceVariant })
                            if (have && !active) TextButton({ s.delete(m) }, contentPadding = PaddingValues(0.dp)) { Text("Delete") }
                        }
                        when {
                            active -> Text("In use", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            have -> Button({ s.use(m) }) { Text("Use") }
                            fit == Fit.NO -> OutlinedButton({ s.download(m) }, enabled = s.dlText == null) { Text("Download anyway") }
                            else -> Button({ s.download(m) }, enabled = s.dlText == null) { Text("Download") }
                        }
                    }
                }
            }
        }
        Text("Gemma 4 E2B/E4B can also read figures (charts, flowcharts). The bigger models answer better but read only the text.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use graphics card (GPU)")
                Text("Much faster answers. Turn off only if the model fails to load.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.useGpu, { s.toggleGpu() })
        }
        OutlinedButton({ s.pickModelFile() }) { Text("Use a model file I already have (.litertlm or .gguf)") }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Updates and feedback", style = MaterialTheme.typography.titleLarge)
        Text("AI-PDF $APP_VERSION", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Check for updates automatically")
                Text("Once a day, from the app's GitHub releases page. Nothing about you or your books is sent.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.autoUpdate, { s.changeAutoUpdate(it) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ s.checkUpdate(true) }, enabled = !s.updating) { Text("Check now") }
            s.update?.let { up -> Button({ s.installUpdate(up) { kotlin.system.exitProcess(0) } }, enabled = !s.updating) { Text("Install update ${up.tag}") } }
            TextButton({ runCatching { Desktop.getDesktop().browse(URI(Updater.feedbackUrl)) } }) { Text("Send feedback") }
        }
        s.updateStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Look", style = MaterialTheme.typography.titleLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("system" to "Match Windows", "light" to "Light", "dark" to "Dark").forEach { (k, l) -> FilterChip(s.theme == k, { s.setThemeMode(k) }, { Text(l) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Text size: ${(s.textScale * 100).toInt()}%", Modifier.weight(1f))
            OutlinedButton({ s.scaleText(-0.1f) }) { Text("A−") }; Spacer(Modifier.width(8.dp)); OutlinedButton({ s.scaleText(0.1f) }) { Text("A+") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) { Text("Night mode in the reader", Modifier.weight(1f)); Switch(s.night, { s.toggleNight() }) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("AI-PDF for Windows · works offline · your files never leave your computer", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton({ runCatching { Desktop.getDesktop().open(APP_DIR) } }) { Text("Open app data folder") }
    }
}


/** Errors kept in errors.log in the app data folder (the newest at the end), so problems can be reported. */
object ErrorLog {
    private val f get() = File(APP_DIR, "errors.log")
    @Synchronized fun add(what: String, e: Throwable) = runCatching {
        if (f.length() > 512 * 1024) f.writeText(f.readText().takeLast(256 * 1024))
        f.appendText("${java.time.LocalDateTime.now()} · AI-PDF $APP_VERSION · $what\n${e.stackTraceToString().take(4000)}\n\n")
    }
}
