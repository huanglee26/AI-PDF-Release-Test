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
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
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

class Msg(val user: Boolean, text: String) : AnswerView {
    override var text by mutableStateOf(text)
    override var status by mutableStateOf("")
    var sources by mutableStateOf(emptyList<Hit>())
    override var followUps by mutableStateOf(emptyList<String>())
    override var figure by mutableStateOf(-1)
    override fun showSources(used: List<Src>) { sources = used.mapNotNull { it.ref as? Hit } }
    var done by mutableStateOf(true)
    /** What was filled in in the calculator under this answer. */
    val calc = mutableStateMapOf<String, String>()
    var savedId by mutableStateOf<Long?>(null)
    var compare = false
    var terms = emptyList<String>()
    val cited: Set<Int> get() = Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]").findAll(text)
        .flatMap { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }.toSet()
}

data class ReadReq(val book: Book, val page: Int?, val terms: List<String>, val passage: String?)

/** All app data and actions. */
class AppState(private val scope: CoroutineScope) {
    private val prefs = Preferences.userRoot().node("ai-pdf")
    private val store = Store(File(APP_DIR, "library.db")).also { it.ensureTables(); it.loadLearned(); it.sortMode = prefs.get("sortBooks", "loose") }
    private val indexer = Indexer(store)
    private val modelDir = File(APP_DIR, "models")
    @Volatile private var ai: Ai? = null

    val msgs = mutableStateListOf<Msg>()
    var books by mutableStateOf(store.books()); private set
    var status by mutableStateOf("")
    var busy by mutableStateOf(false); private set
    var generating by mutableStateOf(false); private set
    /** Folders ticked in the filter (empty: all books). A folder that is gone from the library no longer counts. */
    private var tickedShelves by mutableStateOf<Set<String>>(emptySet())
    val shelves: Set<String> get() = tickedShelves.filter { c -> books.any { it.category == c } }.toSet()
    fun toggleShelf(c: String) { tickedShelves = SubjectKit.toggle(categories(), shelves, c); chosenBooks = emptySet() }
    fun allBooks() { tickedShelves = emptySet(); chosenBooks = emptySet() }
    /** Your book folders, as many as you like (one in earlier versions). */
    var folders by mutableStateOf((prefs.get("folders", null) ?: prefs.get("folder", null) ?: "").lines().filter { it.isNotBlank() }); private set
    private fun storeFolders(l: List<String>) { folders = l.distinct(); prefs.put("folders", folders.joinToString("\n")) }
    /** Settings → Sort books by subject: "off", "loose" or "all". Files are never moved. */
    var sortMode by mutableStateOf(prefs.get("sortBooks", "loose")); private set
    fun changeSortMode(m: String) { sortMode = m; prefs.put("sortBooks", m); store.sortMode = m; runCatching { books = store.books() } }
    var modelInfo by mutableStateOf("None — search-only mode"); private set
    var modelPath by mutableStateOf(prefs.get("model", null)); private set
    var useGpu by mutableStateOf(prefs.getBoolean("gpu", true)); private set
    /** Qwen light mode (Settings): one AI pass per answer, less memory, fewer passages. */
    var qwenLight by mutableStateOf(prefs.getBoolean("qwenLight", true)); private set
    /** The last answers' times, model and memory, newest first (Settings → Recent answers). */
    var timings by mutableStateOf(prefs.get("timings", "").lines().filter { it.isNotBlank() }); private set
    /** The AI model was let go to free memory: it loads again with the next question. */
    @Volatile private var resting = false
    private var loadJob: kotlinx.coroutines.Job? = null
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
        // reading starts a moment after the window opens, on low-priority threads, so the app stays smooth
        scope.launch { delay(2500); sync() }
    }

    val vramMb get() = gpus.maxOfOrNull { it.second } ?: 0L
    fun categories() = books.map { it.category }.distinct().sorted()
    fun lastPage(id: Long) = prefs.getInt("page_$id", 1)
    fun saveLastPage(id: Long, p: Int) = prefs.putInt("page_$id", p)
    fun findInBook(id: Long, q: String) = runCatching { store.findInBook(id, q) }.getOrDefault(emptyList())
    // your notes in books
    fun annots(id: Long) = runCatching { store.annots(id) }.getOrDefault(emptyList())
    fun addAnnot(a: Annot) = store.addAnnot(a)
    fun deleteAnnot(id: Long) = store.deleteAnnot(id)
    fun moveAnnot(id: Long, data: String) = store.updateAnnotData(id, data)
    /** The pen toolbar's choices (one line of text). */
    val penSaved: String? get() = prefs.get("pen", null)
    fun savePen(v: String) = prefs.put("pen", v)
    fun updateNote(id: Long, note: String) = store.updateNote(id, note)
    fun bookmarks(id: Long) = runCatching { store.bookmarks(id) }.getOrDefault(emptyList())
    fun addBookmark(id: Long, page: Int, title: String) = store.addBookmark(id, page, title)
    fun deleteBookmark(id: Long) = store.deleteBookmark(id)
    fun chapters(id: Long) = runCatching { store.chapters(id) }.getOrDefault(emptyList())
    fun addChapter(id: Long, page: Int, title: String) = store.addChapter(id, page, title)
    fun deleteChapter(id: Long) = store.deleteChapter(id)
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
                val ps = pickerScript(folders.lastOrNull() ?: "")
                val p = ProcessBuilder("powershell", "-NoProfile", "-STA", "-WindowStyle", "Hidden", "-Command", ps).redirectErrorStream(false).start()
                picker = p
                val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
                p.waitFor()
                out.lines().lastOrNull { it.isNotBlank() }?.trim()?.takeIf { File(it).isDirectory } ?: ""
            }.getOrNull() else null
            val chosen = when {
                picked == null -> withContext(Dispatchers.Main) {   // not Windows, or PowerShell missing: Java's picker
                    val fc = JFileChooser(folders.lastOrNull()).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Choose your book folder" }
                    if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) fc.selectedFile.path else null
                }
                picked == "" -> null
                else -> picked
            }
            picker = null; picking = false
            if (chosen != null) addFolder(chosen)
        }
    }

    /** Adds a folder to the library (the books already there stay). Also used by the folder box, so a path can be pasted. */
    fun addFolder(path: String) = setFolders(path) { folders + it }
    /** Only this folder (used by the self-test). */
    fun useFolder(path: String) = setFolders(path) { listOf(it) }
    private fun setFolders(path: String, change: (String) -> List<String>) {
        val f = File(path.trim().trim('"')).absoluteFile
        if (!f.isDirectory) { status = "Folder not found: ${f.path}"; return }
        storeFolders(change(f.path))
        scope.launch { stopSync(); sync() }
    }
    /** Takes a folder out of the library: its books leave the app; the files stay on the PC. */
    fun removeFolder(path: String) {
        storeFolders(folders - path)
        scope.launch { stopSync(); if (folders.isNotEmpty()) sync() else withContext(Dispatchers.IO) { store.removeMissing(emptySet()); books = store.books(); status = "" } }
    }

    fun stopReading() { scope.launch { stopSync(); busy = false; status = "Reading stopped. Click Continue or Sync to go on." } }

    private suspend fun stopSync() {
        syncJob?.let { syncStop = true; it.join() }
        syncStop = false
    }

    /** Reading books and preparing search by meaning run on low-priority threads. */
    private val background = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
        Thread(r, "reader").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }
    }.asCoroutineDispatcher()

    // ---------- search by meaning ----------
    var meaningOn by mutableStateOf(prefs.getBoolean("meaning", true)); private set
    var meaningInfo by mutableStateOf(""); private set
    fun changeMeaning(on: Boolean) { meaningOn = on; prefs.putBoolean("meaning", on); if (on) sync() else meaningInfo = "Off: search matches words only." }

    /** Downloads the small meaning model if needed, then prepares every passage that isn't ready yet. */
    private fun prepareMeaning(stop: () -> Boolean) {
        if (!meaningOn) return
        if (!Meaning.present()) {
            meaningInfo = "Downloading (about 23 MB)…"
            if (!Meaning.download { meaningInfo = it }) { meaningInfo = "Couldn't download it (no internet?). It will try again next time."; return }
        }
        val enc = Meaning.encoder() ?: run { meaningInfo = "Couldn't start on this PC: search matches words only."; return }
        var left = store.countMissingVecs()
        while (left > 0 && !stop()) {
            val batch = store.missingVecs(32)
            if (batch.isEmpty()) break
            val v = runCatching { enc.embed(batch.map { it.third }) }.getOrNull()
            // a batch that fails is stored empty so it isn't retried forever
            store.addVecs(batch.mapIndexed { i, (id, fid, _) -> Triple(id, fid, v?.getOrNull(i) ?: FloatArray(0)) })
            left = (left - batch.size).coerceAtLeast(0)
            if (left == 0) left = store.countMissingVecs()
            status = "Preparing search by meaning: ${"%,d".format(left)} passages left"
            meaningInfo = "Preparing: ${"%,d".format(left)} passages left"
        }
        if (left == 0) meaningInfo = "Ready: ${"%,d".format(store.countVecs())} passages"
    }

    // ---------- sharper source picking (a small model reads the question with each of the best passages) ----------
    var rerankOn by mutableStateOf(prefs.getBoolean("rerank", true)); private set
    var rerankInfo by mutableStateOf(""); private set
    private val rerankDir get() = File(APP_DIR, "rerank")
    /** The sharper-search model is downloaded (offered in search results without an AI model). */
    val sharperReady get() = Reranker.present(rerankDir)
    fun changeRerank(on: Boolean) {
        rerankOn = on; prefs.putBoolean("rerank", on)
        if (on) scope.launch(background) { prepareRerank() } else rerankInfo = "Off: sources are picked by words and meaning only."
    }
    private fun prepareRerank() {
        if (!rerankOn) return
        if (!Reranker.present(rerankDir)) {
            rerankInfo = "Downloading (about ${Reranker.SIZE_MB} MB)…"
            if (!Reranker.download(rerankDir, { rerankInfo = it }, { ErrorLog.add("rerank download", it) })) {
                rerankInfo = "Couldn't download it (no internet?). It will try again next time."; return
            }
        }
        rerankInfo = if (Reranker.get(rerankDir, 2) { ErrorLog.add("rerank model", it) } != null) "Ready" else "Couldn't start on this PC: sources are picked by words and meaning only."
    }
    /** The sharper look for one question; null when it's off or not ready. */
    private fun rerankFor(question: String): ((List<String>) -> FloatArray?)? =
        if (!rerankOn) null else Reranker.get(rerankDir, 2)?.let { r -> { ps: List<String> -> runCatching { r.score(question, ps) }.onFailure { ErrorLog.add("rerank", it) }.getOrNull() } }

    /** Sums the app works out itself (maintenance fluids, mg/kg and mL/kg amounts), shown above the AI's answer. */
    var calcOn by mutableStateOf(prefs.getBoolean("calc", true)); private set
    fun changeCalc(on: Boolean) { calcOn = on; prefs.putBoolean("calc", on) }
    /** Settings → Medical tools: off hides the medical calculators, dose sums and medical shortcuts (the app suits any course). */
    var medical by mutableStateOf(prefs.getBoolean("medical", true)); private set
    fun changeMedical(on: Boolean) { medical = on; prefs.putBoolean("medical", on) }
    /** Calculators tab: ⭐ favourites and recently used. */
    var calcFavs by mutableStateOf(prefs.get("calcFavs", "").split('\n').filter { it.isNotBlank() }.toSet()); private set
    var calcRecent by mutableStateOf(prefs.get("calcRecent", "").split('\n').filter { it.isNotBlank() }); private set
    fun toggleCalcFav(name: String) { calcFavs = if (name in calcFavs) calcFavs - name else calcFavs + name; prefs.put("calcFavs", calcFavs.joinToString("\n")) }
    fun usedCalc(name: String) {
        if (calcRecent.firstOrNull() == name) return
        calcRecent = (listOf(name) + calcRecent).distinct().take(8); prefs.put("calcRecent", calcRecent.joinToString("\n"))
    }

    // ---------- notebooks ----------
    val notes: NoteStore get() = store
    /** The pen toolbar's choices, shared by books and notebooks. */
    val pen by lazy { PenState(penSaved) { savePen(it) } }
    /** A link in a notebook as a place to open. */
    fun sourceAt(fileId: Long, page: Int): Hit? = books.find { it.id == fileId }?.let { Hit(it.id, it.name, it.path, page, "", it.kind) }
    /** "Book p. 12": the printed page number when the book has one. */
    fun pageLabel(h: Hit) = "${h.book.take(60)} p. ${if (h.printed > 0) h.printed else h.page}"

    /** Saves a notebook as a PDF: its paper, typing (links as their labels) and drawing. */
    /** Your own name for a book (blank or the file's name: the file's name again). */
    fun renameBook(b: Book, title: String, folder: String = b.category) {
        runCatching {
            store.rename(b.id, title.takeIf { it.trim() != b.file.substringBeforeLast('.') })
            // the folder only changes in the app; an empty box goes back to sorting it automatically
            if (SubjectKit.tidy(folder) != b.category) store.setShelf(b.id, SubjectKit.tidy(folder))
            books = store.books()
        }
    }

    /** A short title for a book: the file's own stored title or its cleaned-up file name; with an AI model, the AI reads the first pages. */
    suspend fun suggestTitle(b: Book, useAi: Boolean): String = withContext(Dispatchers.IO) {
        val meta = if (b.kind == "pdf") runCatching { Formats.openPdf(File(b.path)).use { it.documentInformation?.title } }.getOrNull() else null
        val plain = TitleKit.suggest(b.file, meta)
        val model = ai
        if (!useAi || model == null || generating) return@withContext plain
        val first = runCatching { store.firstText(b.id) }.getOrDefault("")
        if (first.isBlank()) return@withContext plain
        var out = ""
        runCatching { model.generate(TitleKit.aiPrompt(b.file, first), null, 0.2, 120) { out = it } }
        TitleKit.parseAi(out) ?: plain
    }
    val modelReady get() = ai != null

    /**
     * Saves pages of a book as new PDFs: one file [to] for pages [from]–[last], or, with [per], the whole book in parts of [per] pages
     * as "[title] p1-100.pdf"… in the folder [to]. Your drawings and notes are drawn in when [notes]. Returns how many files were saved.
     */
    fun exportPages(b: Book, to: File, from: Int, last: Int, per: Int?, title: String, notes: Boolean, progress: (String) -> Unit): Int {
        val src = File(b.path)
        val annots = if (notes) runCatching { store.annots(b.id) }.getOrDefault(emptyList()).filter { it.type != "texthl" } else emptyList()
        val base = if (annots.isEmpty()) src else File.createTempFile("aipdf-notes", ".pdf").also { tmp ->
            progress("Drawing your notes in…"); PdfNotes.export(src, tmp, annots)
        }
        try {
            Formats.openPdf(base).use { doc ->
                val n = doc.numberOfPages
                val ranges = if (per != null) TitleKit.parts(n, per) else listOf(from.coerceIn(1, n)..last.coerceIn(from.coerceIn(1, n), n))
                ranges.forEachIndexed { k, r ->
                    progress(if (ranges.size > 1) "Saving part ${k + 1} of ${ranges.size}…" else "Saving ${r.count()} pages…")
                    org.apache.pdfbox.pdmodel.PDDocument().use { out ->
                        for (p in r) out.importPage(doc.getPage(p - 1))
                        out.save(if (per != null) File(to, TitleKit.partName(title, r) + ".pdf") else to)
                    }
                }
                return ranges.size
            }
        } finally { if (base != src) base.delete() }
    }

    /** A book's text as Markdown for an online AI: one file [to], or parts of [per] pages into the folder [to]. Returns a short report. */
    fun exportText(b: Book, to: File, title: String, per: Int?, refs: Boolean = true): String = runCatching {
        val pages = AiText.ready(store.bookPages(b.id), b.poffset, refs)
        if (pages.isEmpty()) return@runCatching "Nothing to export: this book hasn't been read yet."
        val unit = Formats.unit(b.kind)
        if (per == null) { to.writeText(AiText.file(title, unit, pages)); "Saved ${to.name}: ${AiText.size(AiText.tokens(pages))}." }
        else {
            val groups = pages.chunked(per)
            groups.forEach { g -> val r = g.first().n..g.last().n; File(to, TitleKit.partName(title, r) + ".md").writeText(AiText.file(title, unit, g, "$unit ${r.first}–${r.last}")) }
            "Saved ${groups.size} files in ${to.name}, ${AiText.size(groups.maxOf { AiText.tokens(it) })} or less each."
        }
    }.getOrElse { "Couldn't save: ${it.message}" }
    /** Pages, tokens, and tokens without the reference lists. */
    fun textSize(b: Book): Triple<Int, Int, Int> = runCatching {
        val all = AiText.ready(store.bookPages(b.id), b.poffset)
        Triple(all.size, AiText.tokens(all), AiText.tokens(BookText.withoutReferences(all).filter { it.text.isNotBlank() }))
    }.getOrDefault(Triple(0, 0, 0))

    // ---------- pictures ----------
    /** Settings → Pictures: the cache's size limit (MB, 0: none), and whether "Save to Pictures folder" is offered. */
    var picCap by mutableStateOf(prefs.getInt("picCap", 300).also { Figures.capMb = it }); private set
    var galleryOn by mutableStateOf(prefs.getBoolean("galleryOn", false)); private set
    fun changePicCap(mb: Int) { picCap = mb; Figures.capMb = mb; prefs.putInt("picCap", mb); scope.launch(Dispatchers.IO) { PicStore.trim(Figures.cacheDir, mb * 1_000_000L) } }
    fun changeGallery(on: Boolean) { galleryOn = on; prefs.putBoolean("galleryOn", on) }
    fun pictureSpace() = Triple(PicStore.size(Figures.cacheDir), PicStore.size(File(APP_DIR, "covers")), PicStore.size(Figures.keptDir))
    fun clearPictures() = PicStore.clear(Figures.cacheDir)
    fun clearCovers() = PicStore.clear(File(APP_DIR, "covers"))
    fun pictures() = PicStore.list(Figures.cacheDir, Figures.keptDir)
    fun keepPicture(p: PicStore.Pic) = PicStore.keep(Figures.cacheDir, Figures.keptDir, p)
    fun unkeepPicture(p: PicStore.Pic) = PicStore.unkeep(Figures.cacheDir, p)
    fun deletePicture(p: PicStore.Pic) { p.file.delete() }
    /** Settings → Save to Pictures folder: a copy in your Pictures\AI-PDF folder. */
    fun saveToPictures(p: PicStore.Pic, title: String): File? = runCatching {
        val dir = File(System.getProperty("user.home"), "Pictures${File.separator}AI-PDF").apply { mkdirs() }
        File(dir, TitleKit.safeFile(title) + ".jpg").also { p.file.copyTo(it, overwrite = true) }
    }.getOrNull()
    /** A picture of a page (made if needed), for search results and "For an online AI". */
    fun pagePicture(fileId: Long, page: Int): File? {
        val b = books.firstOrNull { it.id == fileId } ?: return null
        return if (b.kind == "pdf") Figures.page(fileId, b.path, page) else null
    }

    /** Passages for the search results view (with each book's folder). */
    fun resultsIn(hits: List<Hit>) = hits.mapIndexed { i, h -> ResultKit.In(h.fileId, h.book, books.firstOrNull { it.id == h.fileId }?.category ?: "", h.kind, h.page, h.text, i) }

    fun exportNotebook(nb: Notebook, pages: List<NPage>, out: File): Result<Unit> = runCatching {
        org.apache.pdfbox.pdmodel.PDDocument().use { doc ->
            val font = org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA)
            fun safe(t: String) = t.map { ch -> if (runCatching { font.encode(ch.toString()) }.isSuccess) ch else '?' }.joinToString("")
            pages.forEach { p ->
                val box = org.apache.pdfbox.pdmodel.common.PDRectangle.A4
                val pg = org.apache.pdfbox.pdmodel.PDPage(box); doc.addPage(pg)
                val w = box.width; val h = box.height
                fun x(v: Float) = v * w
                fun y(v: Float) = h - v * h
                org.apache.pdfbox.pdmodel.PDPageContentStream(doc, pg).use { cs ->
                    val gap = NoteKit.GAP * w
                    cs.setStrokingColor(java.awt.Color(0x2F, 0x80, 0xED, 0x55)); cs.setLineWidth(0.5f)
                    when (nb.paper) {
                        "lined" -> { var yy = NoteKit.MARGIN_TOP * w + gap; while (yy < h - gap / 2) { cs.moveTo(0f, h - yy); cs.lineTo(w, h - yy); yy += gap }; cs.stroke() }
                        "grid" -> { val g = gap * 0.75f; var yy = g; while (yy < h) { cs.moveTo(0f, h - yy); cs.lineTo(w, h - yy); yy += g }; var xx = g; while (xx < w) { cs.moveTo(xx, 0f); cs.lineTo(xx, h); xx += g }; cs.stroke() }
                    }
                    // typing, wrapped to the page
                    val size = gap * 0.62f; val left = NoteKit.MARGIN_LEFT * w; val maxW = w - left - w * 0.05f
                    var line = 0
                    NoteKit.plain(p.text).split('\n').forEach { para ->
                        var cur = ""
                        fun flush() { val yy = h - (NoteKit.MARGIN_TOP * w + gap * (line + 1) - gap * 0.15f); if (yy > 20) { cs.beginText(); cs.setFont(font, size); cs.newLineAtOffset(left, yy); cs.showText(safe(cur)); cs.endText() }; line++; cur = "" }
                        para.split(' ').forEach { word ->
                            val next = if (cur.isEmpty()) word else "$cur $word"
                            if (font.getStringWidth(safe(next)) / 1000 * size > maxW && cur.isNotEmpty()) { flush(); cur = word } else cur = next
                        }
                        flush()
                    }
                    // drawing
                    NoteKit.decode(p.ink).forEach { st ->
                        if (st.pts.size < 2) return@forEach
                        val c = java.awt.Color(st.color, false)
                        cs.saveGraphicsState()
                        if (st.tool == "hl") cs.setGraphicsStateParameters(org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState().apply { strokingAlphaConstant = 0.35f })
                        cs.setStrokingColor(c); cs.setLineCapStyle(if (st.tool == "hl") 2 else 1); cs.setLineJoinStyle(1)
                        if (st.tool != "hl" && st.pr != null && st.pr.size == st.pts.size) {
                            for (k in 1 until st.pts.size) {
                                cs.setLineWidth(st.width * w * pressureFactor((st.pr[k - 1] + st.pr[k]) / 2f))
                                cs.moveTo(x(st.pts[k - 1].x), y(st.pts[k - 1].y)); cs.lineTo(x(st.pts[k].x), y(st.pts[k].y)); cs.stroke()
                            }
                        } else {
                            cs.setLineWidth(st.width * w); cs.moveTo(x(st.pts[0].x), y(st.pts[0].y)); st.pts.drop(1).forEach { q -> cs.lineTo(x(q.x), y(q.y)) }; cs.stroke()
                        }
                        cs.restoreGraphicsState()
                    }
                }
            }
            doc.save(out)
        }
    }.onFailure { ErrorLog.add("notebook PDF", it) }

    // ---------- the search check: questions whose right page is known ----------
    private val checkFile get() = File(APP_DIR, "search-check.txt")
    var checkProbes by mutableStateOf(SearchKit.decode(runCatching { checkFile.readText() }.getOrNull())); private set
    fun saveProbes(ps: List<SearchKit.Probe>) { checkProbes = ps; runCatching { checkFile.writeText(SearchKit.encode(ps)) } }

    /** The sources the AI would get for a question (without the AI's extra keywords). */
    fun findSources(question: String, limit: Int = 5, opts: SearchKit.Opts = SearchKit.Opts()): List<Hit> =
        store.search(TextUtil.expand(SearchKit.ageless(question)), null, limit, TextUtil.terms(SearchKit.ageless(question)), null, meaningOf(question),
            question = question, rerank = if (opts.rerank) rerankFor(question) else null, opts = opts)

    fun runCheck(probes: List<SearchKit.Probe>, opts: SearchKit.Opts = SearchKit.Opts()): List<SearchKit.ProbeResult> =
        SearchKit.check(probes) { q -> findSources(q, 5, opts).map { Triple(it.book, it.page, it.printed) } }

    /** The question's meaning vector, if search by meaning is ready. */
    private fun meaningOf(text: String): FloatArray? =
        if (!meaningOn) null else runCatching { Meaning.encoder()?.embed(listOf(text), 64)?.firstOrNull() }.getOrNull()

    fun sync() {
        val f = folders.map { File(it) }.ifEmpty { return }
        if (busy) return
        busy = true; syncStop = false
        syncJob = scope.launch(background) {
            try {
                // v1.5.1 reads tables in Word and EPUB books row by row: read those books again, once
                if (prefs.getInt("textv", 1) < 2) { store.rereadText(); prefs.putInt("textv", 2) }
                val closed = indexer.sync(f, { syncStop }) { status = it; books = store.books() }
                prepareMeaning { syncStop }
                if (!syncStop) prepareRerank()
                if (!syncStop) status = "Library up to date" + if (closed.isEmpty()) "" else ". Couldn't find ${closed.joinToString(", ") { it.path }} (its books are kept)"
            }
            catch (e: Indexer.Stopped) { status = "Stopped" }
            catch (e: Throwable) { status = "Sync error: ${e.message}" }
            finally { runCatching { books = store.books(); store.loadLearned() }; busy = false }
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
                dlText = null; refreshDownloaded(); storeOffloaded(offloaded - m.name); markUsed(m.name); use(f.path)
            } catch (e: Throwable) {
                dlText = null
                if (!dlCancel) dlError = "${e.message ?: "Download failed"}. Check your internet and try again; it resumes where it stopped."
            }
        }
    }

    fun cancelDownload() { dlCancel = true }
    fun use(path: String) { modelPath = path; prefs.put("model", path); loadModel(path) }
    fun use(m: ModelInfo) { Models.local(m, modelDir)?.let { markUsed(m.name); if (m.name in offloaded) storeOffloaded(offloaded - m.name); use(it.path) } }

    // ---------- offload: the file goes, the model stays in the list and comes back with one click ----------
    var offloaded by mutableStateOf(prefs.get("offloaded", "").split('\n').filter { it.isNotBlank() }.toSet()); private set
    var autoOffload by mutableStateOf(prefs.getBoolean("autoOffload", false)); private set
    private fun storeOffloaded(s: Set<String>) { offloaded = s; prefs.put("offloaded", s.joinToString("\n")) }
    private fun markUsed(name: String) = prefs.putLong("used_$name", System.currentTimeMillis())
    fun changeAutoOffload(on: Boolean) { autoOffload = on; prefs.putBoolean("autoOffload", on); if (on) offloadUnused() }
    /** The file is deleted to free space; the model stays listed and downloads again when you bring it back. */
    fun offload(m: ModelInfo) {
        val f = Models.local(m, modelDir) ?: return
        if (modelPath == f.path) return
        f.delete(); storeOffloaded(offloaded + m.name); refreshDownloaded()
    }
    private fun offloadUnused() = runCatching {
        val month = 30L * 24 * 3600 * 1000
        Models.LIST.filter { it.name in downloaded && !isActive(it) }.forEach { m ->
            val used = prefs.getLong("used_${m.name}", Models.local(m, modelDir)?.lastModified() ?: System.currentTimeMillis())
            if (System.currentTimeMillis() - used > month) offload(m)
        }
    }
    init { scope.launch(Dispatchers.IO) { delay(5000); if (autoOffload) offloadUnused() } }

    fun delete(m: ModelInfo) {
        storeOffloaded(offloaded - m.name)
        val f = Models.local(m, modelDir) ?: return
        if (modelPath == f.path) { ai?.close(); ai = null; modelPath = null; prefs.remove("model"); modelInfo = "None — search-only mode" }
        f.delete(); refreshDownloaded()
    }

    fun pickModelFile() {
        val fc = JFileChooser().apply { fileFilter = FileNameExtensionFilter("AI model (.litertlm, .gguf)", "litertlm", "gguf"); dialogTitle = "Choose a model file" }
        if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) use(fc.selectedFile.path)
    }

    private fun isQwen(path: String?) = path?.let { File(it).name.contains("qwen", true) } == true
    /** Light mode is on for this answer: Qwen is the model and the switch is on. */
    val light get() = isQwen(modelPath) && qwenLight
    fun changeQwenLight(on: Boolean) {
        qwenLight = on; prefs.putBoolean("qwenLight", on)
        if (isQwen(modelPath) && !generating) modelPath?.let { if (File(it).exists()) loadModel(it) }
    }

    /** Free memory now, and what the model needs while it answers (Settings). */
    fun memoryText(): String = runCatching {
        val os = java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
        val need = when { isQwen(modelPath) -> " · Qwen needs about 4.4 GB while answering"; modelPath?.contains("E4B") == true -> " · Gemma E4B needs about 3.5 GB"
            modelPath?.contains("E2B") == true -> " · Gemma E2B needs about 2.5 GB"; else -> "" }
        "Free memory: %.1f of %.0f GB".format(os.freeMemorySize / 1e9, os.totalMemorySize / 1e9) + need
    }.getOrDefault("")

    /** Settings → Free up memory: the AI model and the app's caches let go; the model loads again with the next question. */
    fun freeMemory() {
        if (generating) return
        scope.launch(Dispatchers.IO) {
            loadJob?.join()
            if (ai != null) { runCatching { ai?.close() }; ai = null; resting = true; modelInfo = "Resting (loads again with your next question)" }
            store.forgetSearches(); Reranker.release(); System.gc()
        }
    }

    private fun logTiming(line: String) {
        Models.LIST.firstOrNull { isActive(it) }?.let { markUsed(it.name) }
        timings = (listOf(line) + timings).take(10); prefs.put("timings", timings.joinToString("\n"))
    }

    /** "Ask next" questions for an answer, on request (Qwen light mode writes none by itself). */
    fun suggestNext(m: Msg) {
        val model = ai ?: return
        if (generating) return
        val q = msgs.getOrNull(msgs.indexOf(m) - 1)?.text ?: return
        generating = true
        scope.launch(Dispatchers.IO) {
            try { m.followUps = AnswerFlow({ p, img, t, mx, on -> model.generate(p, img, t, mx, on) }).suggest(q, m.text) } finally { generating = false }
        }
    }

    private fun loadModel(path: String): kotlinx.coroutines.Job = scope.launch(Dispatchers.IO) {
            modelInfo = "Loading…"
            // the app closed while trying the graphics card last time: use the processor from now on
            val crashed = File(APP_DIR, "gpu-trying")
            if (crashed.exists()) {
                crashed.delete()
                if (useGpu) { useGpu = false; prefs.putBoolean("gpu", false); gpuNote = "The graphics card made the app close last time, so the AI now runs on the processor. You can turn the graphics card back on below." }
            }
            runCatching { ai?.close() }; ai = null
            try {
                // Qwen light mode: room for the longest answer the app asks for, not the model's full limit (much less memory)
                val a = if (path.endsWith(".gguf", true)) LlamaAi(File(path), useGpu) { modelInfo = it }
                    else LiteAi(path, useGpu, File(APP_DIR, "cache"), if (isQwen(path) && qwenLight) 4096 else null)
                ai = a; modelInfo = a.label + if (a.vision) " · reads figures" else ""
            } catch (e: Throwable) {
                modelInfo = "Failed to load: ${e.message}"
                runCatching { File(APP_DIR, "model.log").appendText("${java.time.LocalDateTime.now()} $path\n${e.stackTraceToString()}\n") }
            }
            resting = false
        }.also { loadJob = it }

    fun toggleGpu() { useGpu = !useGpu; prefs.putBoolean("gpu", useGpu); modelPath?.let { if (File(it).exists()) loadModel(it) } }

    // ---------- Ask ----------
    var chatId by mutableStateOf<Long?>(null); private set
    var chats by mutableStateOf(emptyList<ChatInfo>()); private set
    var saved by mutableStateOf(emptyList<SavedItem>()); private set
    var freedom by mutableStateOf(prefs.get("freedom", "strict")); private set
    var passages by mutableStateOf(prefs.getInt("passages", 6)); private set
    var preferNewest by mutableStateOf(prefs.getBoolean("newest", false)); private set
    var suggestClearer by mutableStateOf(prefs.getBoolean("suggestclearer", true)); private set
    var compareMode by mutableStateOf(false)
    var chosenBooks by mutableStateOf<Set<Long>>(emptySet())
    /** Saved groups of books ("Pedia books"), picked with one tap; and the books picked most recently, newest first. */
    var bookSets by mutableStateOf(loadSets()); private set
    var recentPicked by mutableStateOf(prefs.get("recentPicked", "").split(',').mapNotNull { it.toLongOrNull() }); private set
    private fun loadSets(): Map<String, Set<Long>> = prefs.get("bookSets", "").lines().mapNotNull { l ->
        l.split('\t').takeIf { it.size == 2 }?.let { (n, ids) -> n to ids.split(',').mapNotNull { it.toLongOrNull() }.toSet() } }.toMap()
    private fun storeSets() = prefs.put("bookSets", bookSets.entries.joinToString("\n") { (n, ids) -> n.replace('\t', ' ').replace('\n', ' ') + "\t" + ids.joinToString(",") })
    fun saveSet(name: String, ids: Set<Long>) { if (name.isNotBlank() && ids.isNotEmpty()) { bookSets = bookSets + (name.trim() to ids); storeSets() } }
    fun deleteSet(name: String) { bookSets = bookSets - name; storeSets() }
    /** Search only these books (empty: all), and remember them as recently picked. */
    fun chooseBooks(ids: Set<Long>) {
        chosenBooks = ids; if (ids.isNotEmpty()) tickedShelves = emptySet()
        recentPicked = (ids.toList() + recentPicked).distinct().take(12); prefs.put("recentPicked", recentPicked.joinToString(","))
    }
    val aiReady get() = ai != null
    fun changeFreedom(v: String) { freedom = v; prefs.put("freedom", v) }
    fun changePassages(n: Int) { passages = n.coerceIn(3, 10); prefs.putInt("passages", passages) }
    fun changePreferNewest(on: Boolean) { preferNewest = on; prefs.putBoolean("newest", on) }
    fun changeSuggestClearer(on: Boolean) { suggestClearer = on; prefs.putBoolean("suggestclearer", on) }
    /** Settings → Most questions per quiz (30 unless you choose more). */
    var studyMax by mutableIntStateOf(prefs.getInt("studymax", 30)); private set
    fun changeStudyMax(n: Int) { studyMax = n; prefs.putInt("studymax", n) }
    fun refreshLists() {
        chats = runCatching { store.chats() }.getOrDefault(chats); saved = runCatching { store.saved() }.getOrDefault(saved)
        decks = runCatching { store.decks() }.getOrDefault(decks)
    }

    fun newChat() { if (!generating) { msgs.clear(); chatId = null } }
    fun stop() { genJob?.cancel() }

    fun openChat(id: Long) {
        if (generating) return
        scope.launch(Dispatchers.IO) {
            val sv = store.saved()
            val list = store.loadMsgs(id).map { m ->
                Msg(m.user, m.text).also { x ->
                    x.sources = m.sources; x.terms = m.terms; x.figure = m.figure; x.compare = m.compare
                    if (!m.user) x.savedId = sv.firstOrNull { it.answer == m.text }?.id
                }
            }
            withContext(Dispatchers.Main) { msgs.clear(); msgs.addAll(list); chatId = id }
        }
    }

    fun deleteChat(id: Long) {
        if (generating && chatId == id) return
        scope.launch(Dispatchers.IO) {
            store.deleteChat(id)
            if (chatId == id) withContext(Dispatchers.Main) { msgs.clear(); chatId = null }
            refreshLists()
        }
    }

    fun toggleSave(m: Msg) {
        val q = msgs.getOrNull(msgs.indexOf(m) - 1)?.takeIf { it.user }?.text ?: ""
        scope.launch(Dispatchers.IO) {
            val id = m.savedId
            if (id != null) { store.deleteSaved(id); m.savedId = null } else m.savedId = store.addSaved(q, m.text, m.sources, m.figure)
            refreshLists()
        }
    }

    fun deleteSaved(id: Long) {
        msgs.filter { it.savedId == id }.forEach { it.savedId = null }
        scope.launch(Dispatchers.IO) { store.deleteSaved(id); refreshLists() }
    }

    fun ask(q: String) {
        if (q.isBlank() || generating) return
        val question = q.trim(); val st = style; val compare = compareMode
        val prevQ = msgs.lastOrNull { it.user }?.text
        // the question before, itself joined to the one before it when it was a short follow-up (for "the weight is 70kg")
        val prevCase = AnswerKit.before(question, msgs.filter { it.user }.map { it.text }, wanted = msgs.lastOrNull { !it.user }?.text?.contains(AnswerKit.ASKED) == true)
        // (search results without an AI model aren't an answer to build on)
        val prevA = msgs.lastOrNull { !it.user }?.text?.takeIf { ai != null && it.isNotBlank() && !ResultKit.isResults(it) }
        // "quiz me on …", "make flashcards on …", or the Quiz / Flashcards answer styles: make a study deck
        if (!compare && (st == "quiz" || st == "cards" || StudyMaker.isRequest(question))) {
            val base = StudyMaker.fromQuestion(question, studyMax)
            val r = when (st) {
                "cards" -> base.copy(kind = "cards", title = base.title.replaceFirst("Quiz: ", "Flashcards: "))
                "quiz" -> base.copy(kind = "quiz", title = base.title.replaceFirst("Flashcards: ", "Quiz: "))
                else -> base
            }
            msgs += Msg(true, question)
            val reply = Msg(false, "").also { it.status = "Finding pages about ${r.topic}…"; msgs += it }
            makeStudy(r) { t -> reply.status = ""; reply.text = t }
            return
        }
        msgs += Msg(true, question)
        val reply = Msg(false, "").also { it.done = false; it.compare = compare; it.status = "Searching your library…"; msgs += it }
        generating = true
        genJob = scope.launch(Dispatchers.IO) {
            // the model was let go to free memory (or is still loading): load it and wait
            if (resting && ai == null) { reply.status = "Getting the AI model ready…"; modelPath?.let { if (File(it).exists()) loadModel(it) } }
            loadJob?.let { if (it.isActive) { reply.status = "Getting the AI model ready…"; it.join() } }
            val model = ai
            val t0 = System.currentTimeMillis()
            val lite = light && model != null
            try {
                // fix typos using the words in your books
                val fixes = runCatching { store.spellFix(TextUtil.terms(question)) }.getOrDefault(emptyMap())
                // what was typed, for weights and doses (spelling fixes never touch numbers, but sums use the original anyway)
                val typed = question
                val question = TextUtil.applyFixes(question, fixes)
                val rq = AnswerKit.search(question, prevCase, prevQ, few = TextUtil.terms(question).size < 4)
                // widen the search: built-in synonyms, plus the AI's own keywords when a model is loaded
                if (model != null) reply.status = "Finding related terms…"
                var aiWords = ""
                // (light mode skips this AI pass: the built-in synonyms still widen the search)
                if (model != null && !lite) runCatching { model.generate(AnswerKit.keywordsPrompt(rq), temp = 0.2) { aiWords = it.take(300) } }
                // minus everyday words ("household", "years old") a small AI may add
                aiWords = SearchKit.keepKeywords(aiWords, rq)
                // ages become age groups ("5 years old" → child): "years" and "old" are on almost every page
                val srq = SearchKit.ageless(rq)
                reply.status = "Searching your library…"
                reply.terms = TextUtil.terms(srq + " " + aiWords)
                val picked = chosenBooks.ifEmpty { null }
                val inShelves = shelves
                val qv = meaningOf(rq)
                val n = if (lite) minOf(passages, 4) else passages
                val max = if (compare) 800 else if (lite) 700 else (5400 / n).coerceIn(450, 1600)
                val sq = TextUtil.expand(srq) + " " + aiWords
                // two-part questions ("treatment ... and its dose") are searched part by part, then merged
                val parts = question.split(Regex("(?i)\\s+(?:and|&|as well as|plus)\\s+(?:its |their |the |what |how )?"), limit = 2)
                    .map { it.trim() }.filter { TextUtil.terms(it).isNotEmpty() }
                val split = !compare && rq.startsWith(question) && parts.size == 2 && (TextUtil.terms(parts[1]) - TextUtil.terms(parts[0]).toSet()).isNotEmpty()
                // the passages for the AI, and the next best ones in reserve (used when one of them doesn't help)
                val spare = if (compare) 0 else 4
                val found = when {
                    compare -> store.search(sq, inShelves, 40, TextUtil.terms(SearchKit.ageless(SearchKit.focus(question, rq))), picked, qv, question = rq, opts = SearchKit.Opts(focus = false)).distinctBy { it.fileId }.take(4)
                    split -> {
                        // "What are the symptoms and treatment?" after another question: both parts are about its subject
                        val lead = prevCase?.takeIf { AnswerKit.open(question) }?.let { " $it" } ?: ""
                        val q1 = parts[0] + lead; val q2 = parts[1] + " " + parts[0] + lead
                        val a = store.search(TextUtil.expand(q1) + " " + aiWords, inShelves, n + spare / 2, TextUtil.terms(SearchKit.focus(parts[0], q1)), picked, meaningOf(q1),
                            question = q1, rerank = rerankFor(q1))
                        val b = store.search(TextUtil.expand(q2) + " " + aiWords, inShelves, n + spare / 2, TextUtil.terms(SearchKit.focus(parts[1] + " " + parts[0], q2)), picked, meaningOf(q2),
                            question = parts[1] + lead, rerank = rerankFor(parts[1] + lead))
                        (0 until n + spare).flatMap { listOfNotNull(a.getOrNull(it), b.getOrNull(it)) }.distinctBy { it.fileId to it.page }.take(n + spare)
                    }
                    else -> store.search(sq, inShelves, n + spare, TextUtil.terms(SearchKit.ageless(SearchKit.focus(question, rq))), picked, qv, question = rq, rerank = rerankFor(rq))
                }
                var hits = found.take(n)
                var reserve = found.drop(n)
                // relevance gate: if no passage contains any search word, don't let the AI guess
                val own = TextUtil.terms(TextUtil.expand(srq) + " " + aiWords)
                if (own.isNotEmpty() && hits.none { h -> own.any { t -> Regex("\\b${Regex.escape(t.take(maxOf(4, t.length - 2)))}", RegexOption.IGNORE_CASE).containsMatchIn(h.text) } })
                    hits = emptyList()
                // no AI model: the results are the answer, so look wider (up to 30 passages across books; filters narrow them later)
                if (model == null && !compare && hits.isNotEmpty()) {
                    reply.status = "Reading the pages…"
                    val wide = runCatching { store.search(sq, inShelves, 30, TextUtil.terms(SearchKit.ageless(SearchKit.focus(question, rq))), picked, qv, question = rq, rerank = rerankFor(rq),
                        opts = SearchKit.Opts(focus = false)) }.getOrDefault(hits)
                    hits = withTables(wide.take(8)) + wide.drop(8)
                }
                // "discuss / explain" questions: also read the next page of the best section
                val discuss = Regex("(?i)^\\s*(discuss|explain|describe|overview|summari[sz]e|tell me about|what (is|are)|approach to|management of|how (do|to) (manage|treat))\\b").containsMatchIn(question)
                // tables on PDF pages, row by row; the best passages with the rest of their section from the pages around them
                if (!compare && hits.isNotEmpty() && model != null) {
                    reply.status = "Reading the pages…"
                    hits = withTables(hits).mapIndexed { i, h ->
                        if (i >= 3) h
                        else if (i == 0 && discuss) runCatching { store.pageText(h.fileId, h.page + 1) }.getOrDefault("").let { next -> if (next.isBlank()) h else h.copy(text = h.text + "\n" + next.take(1500)) }
                        else runCatching { h.copy(text = SearchKit.widen(h.text, if (h.page > 1) store.pageText(h.fileId, h.page - 1) else null, store.pageText(h.fileId, h.page + 1))) }.getOrDefault(h)
                    }
                    reserve = withTables(reserve)
                }
                // different editions of the same book: keep only the newest if that's the setting
                val all = store.books()
                val ed = hits.map { it.fileId }.distinct().mapNotNull { id -> all.firstOrNull { it.id == id } }
                    .groupBy { TextUtil.family(it.file) }.filterKeys { it != null }
                    .filterValues { l -> l.mapNotNull { TextUtil.edition(it.file) }.distinct().size >= 2 }
                var editionNote = ""
                if (ed.isNotEmpty()) {
                    if (preferNewest) {
                        val older = ed.values.flatMap { l -> val top = l.maxOf { TextUtil.edition(it.file) ?: 0 }; l.filter { (TextUtil.edition(it.file) ?: 0) < top } }.map { it.id }.toSet()
                        hits = hits.filter { it.fileId !in older }
                        reserve = reserve.filter { it.fileId !in older }
                        editionNote = "_Older editions were left out (Settings → Prefer the newest edition)._"
                    } else editionNote = "_Sources include different editions (" + ed.values.flatten().joinToString(", ") { it.name.take(40) } +
                        "). Doses and guidelines can differ, so check against the newest._"
                }
                reply.sources = hits
                var fig: File? = null
                if (!compare && hits.isNotEmpty()) {
                    // a chart, table or flowchart page; else a badly read scanned page with numbers, so the AI reads its picture
                    val fi = Figures.pick(question, hits).takeIf { it >= 0 }
                        ?: if (model?.vision == true) hits.indexOfFirst { it.kind == "pdf" && it.text.any(Char::isDigit) && AnswerKit.damaged(it.text) } else -1
                    if (fi >= 0) { fig = Figures.file(hits[fi]); reply.figure = if (fig != null) fi else -1 }
                }
                val see = model?.vision == true && fig != null
                when {
                    hits.isEmpty() -> reply.text = "Not found in your library. Try other words or a key term from the book."
                    model == null -> reply.text = if (compare) "No AI model loaded. Here is what each book says:\n\n" +
                            hits.mapIndexed { i, h -> "**[${i + 1}] ${h.book}, ${Formats.unit(h.kind)} ${h.page}**\n${h.text.take(600)}" }.joinToString("\n\n")
                        else ResultKit.markdown(ResultKit.group(question, reply.terms, resultsIn(hits)), reply.terms, Formats::unit)
                    else -> {
                        val image = if (see) runCatching { Figures.forAi(fig!!)?.path }.getOrNull() else null
                        val flow = AnswerFlow(
                            gen = { p, img, t, mx, on -> model.generate(p, img, t, mx, on) },
                            score = rerankFor(rq)?.let { r -> { _: String, ps: List<String> -> r(ps) } },
                            more = { s -> withTables(store.search(TextUtil.expand(s), inShelves, 3, TextUtil.terms(s), picked, meaningOf(s), question = s)).let(::srcs) },
                        )
                        val used = flow.write(Ask(AnswerKit.followUp(question, prevCase), AnswerKit.followUp(typed, prevCase), prevQ, prevA, st, freedom, compare, max,
                            if (discuss && !lite) max * 2 else max, if (lite) 3200 else if (image != null) 3800 else 5400, image, calcOn && medical, light = lite, medical = medical), srcs(hits), srcs(reserve), reply)
                        hits = used.mapNotNull { it.ref as? Hit }
                    }
                }
                if (compare && hits.map { it.fileId }.distinct().size == 1) reply.text += "\n\n_(Only one book in your library covers this.)_"
                if (editionNote.isNotEmpty() && hits.isNotEmpty()) reply.text += "\n\n" + editionNote
                val shelf = all.filter { if (picked != null) it.id in picked else inShelves.isEmpty() || it.category in inShelves }
                val waiting = shelf.count { !it.done }; val failed = shelf.count { it.done && it.pages < 0 }
                if (waiting + failed > 0) reply.text += "\n\n_⚠️ " + listOfNotNull(
                    if (waiting > 0) "$waiting book${if (waiting > 1) "s are" else " is"} " + (if (busy) "still being read (progress is at the top)" else "not read yet (click Continue at the top)") else null,
                    if (failed > 0) "$failed couldn't be read" else null).joinToString(" and ") + ", so this answer may be incomplete._"
                if (fixes.isNotEmpty()) reply.text = "_Showing results for “${fixes.values.joinToString("”, “")}”._\n\n" + reply.text
            } catch (e: CancellationException) {
                reply.text = reply.text.trimEnd() + if (reply.text.isBlank()) "_(stopped)_" else "\n\n_(stopped)_"
            } catch (e: Throwable) {
                ErrorLog.add("answer: $question", e)
                reply.text = (if (reply.text.isNotBlank()) reply.text.trimEnd() + "\n\n" else "") +
                    "⚠️ The AI stopped with an error: ${e.message ?: e.javaClass.simpleName}\n\n" +
                    "_Try again, or ask in fewer words. If it keeps happening, use **Send feedback** in Settings and paste the end of errors.log " +
                    "(Settings → Open app data folder)._"
            } finally {
                withContext(NonCancellable) {
                    reply.status = ""
                    // keep the chat in history
                    runCatching {
                        val cid = chatId ?: store.newChat(question.take(80)).also { chatId = it }
                        store.addMsg(cid, StoredMsg(true, question, emptyList(), emptyList(), false))
                        store.addMsg(cid, StoredMsg(false, reply.text, reply.sources, reply.terms, compare, reply.figure))
                    }
                    refreshLists()
                    reply.done = true; generating = false
                    // Settings → Recent answers: how long it took, with which model, and the memory left
                    if (model != null && reply.text.isNotBlank()) runCatching {
                        logTiming("${(System.currentTimeMillis() - t0) / 1000}s · ${modelPath?.let { File(it).name.substringBefore('.').replace("-it", "") } ?: "-"}" +
                            (if (lite) " (light)" else "") + " · " + memoryText().substringBefore(" ·").removePrefix("Free memory: ") + " free · " + question.take(40))
                    }
                }
            }
        }
    }

    // ---------- Study: quizzes and flashcards made by the AI from your books ----------
    var decks by mutableStateOf(emptyList<Deck>()); private set
    var studyStatus by mutableStateOf<String?>(null); private set
    /** The deck being made right now (its questions appear while it's written). */
    var studyMaking by mutableStateOf<Long?>(null); private set
    /** Bumped whenever questions or cards are added or changed, so open screens reload. */
    var studyTick by mutableIntStateOf(0); private set
    /** The deck shown full screen (quiz or flashcards), or null. */
    var studyOpen by mutableStateOf<Long?>(null)
    /** A source page opened from a quiz: going back returns to that quiz, at the same question. */
    var studyReturn: Long? = null
    val quizStates = HashMap<Long, QuizState>()
    val cardSessions = HashMap<Long, CardSession>()
    fun closeStudy(id: Long) { studyOpen = null; quizStates.remove(id); cardSessions.remove(id) }
    fun refreshDecks() { scope.launch(Dispatchers.IO) { decks = store.decks() } }
    fun studyItems(deckId: Long) = store.studyItems(deckId)
    fun saveStudyItem(it: StudyItem) { scope.launch(Dispatchers.IO) { store.saveItem(it); decks = store.decks(); studyTick++ } }
    fun deleteStudyItem(id: Long) { scope.launch(Dispatchers.IO) { store.deleteItem(id); decks = store.decks(); studyTick++ } }
    fun deleteDeck(id: Long) { scope.launch(Dispatchers.IO) { store.deleteDeck(id); decks = store.decks() } }
    fun clearStudyStatus() { studyStatus = null }
    fun exportDeck(d: Deck, out: File, pdf: Boolean) {
        scope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val items = store.studyItems(d.id)
                if (pdf) StudyPdf.write(out, d.name, items) else out.writeText(StudyMaker.anki(items))
            }.onFailure { ErrorLog.add("export ${d.name}", it) }.isSuccess
            studyStatus = if (ok) "Saved ${out.name}" else "Couldn't save the file"
        }
    }

    /**
     * The AI writes questions or cards part by part (a chapter is spread over the requested number), and only the
     * ones whose answer is found in that part's text are kept. The deck opens as soon as it starts.
     */
    fun makeStudy(r: StudyReq, onReply: ((String) -> Unit)? = null) {
        if (generating) return
        generating = true
        genJob = scope.launch(Dispatchers.IO) {
            var deckId = 0L; var made = 0; var written = 0
            val noun = if (r.kind == "cards") "cards" else "questions"
            try {
                val model = ai
                if (model == null) { studyStatus = "Load an AI model first: Settings → AI model."; onReply?.invoke(studyStatus!!); return@launch }
                studyStatus = "Reading the pages…"
                val pages: List<Triple<Long, Int, String>> = if (r.topic != null) {
                    store.search(TextUtil.expand(r.topic), shelves, 12, TextUtil.terms(r.topic), chosenBooks.ifEmpty { null }, meaningOf(r.topic),
                        question = r.topic, rerank = rerankFor(r.topic))
                        .map { Triple(it.fileId, it.page, it.text) }
                } else (r.from..r.to).map { p -> Triple(r.fileId, p, store.pageText(r.fileId, p)) }
                val parts = StudyMaker.parts(pages)
                if (parts.isEmpty()) {
                    studyStatus = if (r.topic != null) "Nothing about \"${r.topic}\" was found in your books." else "These pages haven't been read into the app yet."
                    onReply?.invoke(studyStatus!!); return@launch
                }
                val use = StudyMaker.spread(parts, r.count)
                val per = kotlin.math.ceil(r.count / use.size.toDouble()).toInt().coerceIn(1, if (r.count > 30) 8 else 5)
                deckId = store.addDeck(r.title, r.kind, pages.first().first, r.from, r.to)
                studyMaking = deckId; decks = store.decks()
                onReply?.invoke("Making ${r.count} $noun on **${r.topic ?: r.title}** from your books. They open as they're written; you'll also find them in **Saved → Study**.")
                studyOpen = deckId
                val fronts = ArrayList<String>()
                for ((k, part) in use.withIndex()) {
                    if (made >= r.count) break
                    val want = minOf(per, r.count - made)
                    var got = 0
                    for (attempt in 0..1) {
                        if (got >= want) break
                        studyStatus = "Writing $noun… $made of ${r.count} (part ${k + 1} of ${use.size})"
                        var out = ""
                        model.generate(StudyMaker.prompt(r, want - got, part.text, fronts), temp = if (attempt == 0) 0.35 else 0.55,
                            maxChars = (want - got) * 700 + 300) { out = it }
                        StudyMaker.parse(r, out).also { written += it.size }.filter { StudyMaker.supported(it, part.text) }
                            .filter { c -> fronts.none { f -> StudyMaker.similar(f, c.front) } }.take(want - got).forEach { c ->
                                val (f, p) = StudyMaker.pageOf(c, part)
                                store.saveItem(c.copy(deckId = deckId, fileId = f, page = p))
                                fronts += c.front; got++; made++
                                studyTick++
                            }
                    }
                }
                if (made == 0) {
                    store.deleteDeck(deckId); studyOpen = null
                    studyStatus = if (written == 0) "The AI's replies weren't in the form the app reads, so no $noun were made. Try again, or the E4B model."
                        else "The AI wrote $written $noun, but none could be matched to the words on these pages, so none were kept. Try other pages, or the E4B model."
                } else studyStatus = if (made < r.count) "Made $made of ${r.count} $noun (the rest couldn't be checked against the book)." else null
            } catch (e: CancellationException) {
                studyStatus = if (made > 0) "Stopped: $made $noun kept." else null
                if (made == 0 && deckId != 0L) { store.deleteDeck(deckId); studyOpen = null }
            } catch (e: Throwable) {
                ErrorLog.add("making ${r.title}", e)
                studyStatus = "Stopped: ${e.message}"
            } finally {
                decks = runCatching { store.decks() }.getOrDefault(decks)
                studyMaking = null; generating = false; studyTick++
            }
        }
    }

    // after all the lists above exist
    init { refreshLists() }

    fun asText(q: String, m: Msg) = buildString {
        if (q.isNotBlank()) append("Q: $q\n\n")
        append(Markdown.plain(m.text).trim())
        if (m.sources.isNotEmpty()) append("\n\nSources: " + m.sources.mapIndexed { i, h -> "[${i + 1}] ${h.book}, ${Formats.unit(h.kind)} ${h.page}" }.joinToString("; "))
    }

    /** The whole chat as text: every question with its answer and sources. */
    fun chatAsText(): String {
        val l = msgs.toList()
        return l.mapIndexedNotNull { i, m -> if (m.user || m.text.isBlank()) null else asText(l.getOrNull(i - 1)?.takeIf { it.user }?.text ?: "", m) }.joinToString("\n\n----------\n\n")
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

    /** The picture cache (under its size limit) and the pictures you kept. */
    val cacheDir get() = File(APP_DIR, "figs")
    val keptDir get() = File(APP_DIR, "pictures")
    /** Size limit of the picture cache (Settings), in MB; 0: none. */
    @Volatile var capMb = 300

    fun file(h: Hit): File? = page(h.fileId, h.path, h.page)

    /** The page as a picture with the empty margins trimmed away; kept in the picture cache (JPEG, about 4× smaller than PNG). */
    fun page(fileId: Long, path: String, page: Int): File? = runCatching {
        PicStore.find(cacheDir, keptDir, fileId, page)?.let { return it }
        val f = PicStore.target(cacheDir, fileId, page)
        val img = Formats.openPdf(File(path)).use { org.apache.pdfbox.rendering.PDFRenderer(it).renderImage(page - 1, 2.2f) }
        ImageIO.write(trim(img), "jpg", f)
        PicStore.trim(cacheDir, capMb * 1_000_000L)
        f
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
            // a quiz or flashcards, full screen; a source page opens the book and Back returns to the quiz
            s.studyOpen?.let { id ->
                StudyScreen(s, id, onPage = { fileId, page, terms ->
                    s.books.find { it.id == fileId }?.let { b -> s.studyReturn = id; s.studyOpen = null; reading = ReadReq(b, page, terms, null) }
                }) { s.closeStudy(id) }
            }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Row {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        Spacer(Modifier.height(12.dp))
                        LOGO?.let { Image(it, null, Modifier.size(36.dp)) }
                        Spacer(Modifier.height(16.dp))
                        NavigationRailItem(tab == 0 && reading == null, { tab = 0; reading = null }, { Icon(Icons.Outlined.QuestionAnswer, null) }, label = { Text("Ask") })
                        NavigationRailItem(tab == 1 && reading == null, { tab = 1; reading = null }, { Icon(Icons.Outlined.LocalLibrary, null) }, label = { Text("Library") })
                        NavigationRailItem(tab == 2 && reading == null, { tab = 2; reading = null }, { Icon(Icons.Outlined.BookmarkBorder, null) }, label = { Text("Saved") })
                        if (s.calcOn) NavigationRailItem(tab == 5 && reading == null, { tab = 5; reading = null }, { Icon(Icons.Outlined.Calculate, null) }, label = { Text("Calculators") })
                        NavigationRailItem(tab == 4 && reading == null, { tab = 4; reading = null }, { Icon(Icons.Outlined.Image, null) }, label = { Text("Pictures") })
                        NavigationRailItem(tab == 3 && reading == null, { tab = 3; reading = null }, { Icon(Icons.Outlined.Settings, null) }, label = { Text("Settings") })
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        val r = reading
                        when {
                            r != null -> Reader(s, r, onClose = {
                                reading = null
                                // came from a quiz's source page: back to that quiz
                                s.studyReturn?.let { id -> s.studyReturn = null; if (s.decks.any { it.id == id }) s.studyOpen = id }
                            }, onAsk = { q -> reading = null; tab = 0; s.newChat(); s.ask(q) },
                                onSource = { h -> s.books.find { it.id == h.fileId }?.let { reading = ReadReq(it, h.page, emptyList(), null) } })
                            tab == 0 -> AskScreen(s, open)
                            tab == 1 -> LibraryScreen(s) { reading = ReadReq(it, null, emptyList(), null) }
                            tab == 2 -> SavedScreen(s, open)
                            tab == 4 -> PicturesScreen(s) { b, p -> reading = ReadReq(b, p, emptyList(), null) }
                            tab == 5 && s.calcOn -> Box(Modifier.widthIn(max = 900.dp)) { CalculatorsScreen(s.medical, s.calcFavs, s.calcRecent, s::toggleCalcFav, s::usedCalc) }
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
    var choose by remember { mutableStateOf(false) }
    Box {
        Surface(onClick = { open = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.MenuBook, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(when {
                    s.chosenBooks.size == 1 -> s.books.firstOrNull { it.id in s.chosenBooks }?.name?.take(30) ?: "1 book"
                    s.chosenBooks.size > 1 -> "${s.chosenBooks.size} books"
                    else -> SubjectKit.label(s.categories(), s.shelves) ?: "All books"
                }, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(20.dp))
            }
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("All books") }, { s.allBooks(); open = false })
            // tick one or more folders (a folder ticks everything in it): the menu stays open until you click outside it
            val cats = s.categories()
            SubjectKit.tree(cats).forEach { c ->
                DropdownMenuItem({ Text(c.substringAfterLast('/'), Modifier.padding(start = (16 * c.count { it == '/' }).dp)) }, { s.toggleShelf(c) },
                    leadingIcon = { Checkbox(s.shelves.isNotEmpty() && s.shelves.containsAll(SubjectKit.under(cats, c)), null) })
            }
            HorizontalDivider()
            s.bookSets.forEach { (name, ids) -> DropdownMenuItem({ Text("📚 $name (${ids.size})") }, { s.chooseBooks(ids); open = false }) }
            DropdownMenuItem({ Text("Choose books…") }, { open = false; choose = true }, leadingIcon = { Icon(Icons.Outlined.Checklist, null) })
        }
        if (choose) BookChooser(s) { choose = false }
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

private val STYLES = listOf("quick" to "Quick", "detailed" to "Detailed", "careful" to "Careful", "notes" to "Study notes", "simple" to "Explain simply",
    "quiz" to "Quiz", "cards" to "Flashcards")

// ======================= Ask =======================
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskScreen(s: AppState, open: (Hit, List<String>) -> Unit) {
    var q by remember { mutableStateOf("") }
    var modeMenu by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var tips by remember { mutableStateOf(false) }

    var nudge by remember { mutableStateOf<List<String>?>(null) }
    if (tips) TipsDialog(s.medical) { tips = false }
    // a very short, broad question: offer clearer versions first (never blocks: "Ask anyway")
    fun send() {
        val t = q.trim()
        if (t.isEmpty()) return
        val short = TextUtil.terms(t).size <= 2 && t.length < 30 && s.msgs.isEmpty() && !s.compareMode &&
            s.style != "quiz" && s.style != "cards" && !StudyMaker.isRequest(t)
        if (s.suggestClearer && short && nudge == null) { nudge = SearchKit.clearer(t, s.medical); return }
        nudge = null; s.ask(t); q = ""
    }
    val clipboard = LocalClipboardManager.current
    val list = rememberLazyListState()
    LaunchedEffect(s.msgs.size, s.msgs.lastOrNull()?.text?.length) { if (s.msgs.isNotEmpty()) list.scrollToItem(s.msgs.lastIndex, Int.MAX_VALUE) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(20.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ask your library", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            FilterMenu(s); Spacer(Modifier.width(8.dp))
            OutlinedButton({ history = !history }) { Icon(Icons.Outlined.History, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Chats") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton({ s.newChat() }) { Icon(Icons.Outlined.AddComment, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("New chat") }
        }
        ReadingBar(s.busy, s.status, s.books.count { it.done }, s.books.size) { s.sync() }
        Row(Modifier.weight(1f).fillMaxWidth()) {
        if (history) ChatsPanel(s) { history = false }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            if (s.msgs.isEmpty()) Column(Modifier.align(Alignment.Center).widthIn(max = 560.dp).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                LOGO?.let { Image(it, null, Modifier.size(80.dp)) }
                Spacer(Modifier.height(16.dp))
                Text("Ask your books anything", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text("Answers come only from your own files, with the page they came from.\nFirst time? Open Settings to add your book folders and download an AI model.",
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
                        val results = ResultKit.isResults(m.text) && m.sources.isNotEmpty()
                        if (results) Box(Modifier.widthIn(max = 880.dp)) {
                            // no AI model: the results themselves, grouped by book, with filters
                            val q = s.msgs.getOrNull(s.msgs.indexOf(m) - 1)?.text ?: ""
                            val ins = remember(m.sources) { s.resultsIn(m.sources) }
                            val also = remember(q) { (TextUtil.terms(TextUtil.expand(q)) - TextUtil.terms(q).toSet()).filter { it.length >= 3 } }
                            var calcOpen by remember { mutableStateOf(false) }
                            SearchResultsView(q, m.terms, ins, Formats::unit, also, onOpen = { r -> m.sources.getOrNull(r.rank)?.let { open(it, m.terms) } },
                                onSearch = { w -> s.ask(w) }, onCalc = if (s.calcOn && s.medical && Calc.weight(q) != null) ({ calcOpen = true }) else null,
                                onSharper = if (!s.sharperReady) ({ s.changeRerank(true) }) else null,
                                onShare = { t, ps -> pickSave("Search results for an AI.md")?.let { f ->
                                    // pictures of the first few PDF pages are saved next to it, to attach with the text
                                    CoroutineScope(Dispatchers.IO).launch { runCatching {
                                        val pics = ps.distinctBy { it.fileId to it.page }.mapNotNull { r -> s.pagePicture(r.fileId, r.page)?.let { r to it } }.take(4)
                                        pics.forEachIndexed { i, (r, pf) -> pf.copyTo(File(f.parentFile, f.nameWithoutExtension + " - picture ${i + 1} (${TitleKit.safeFile(r.book)} p${r.page}).jpg"), true) }
                                        f.writeText(t + if (pics.isEmpty()) "" else "\n\nPictures of these pages are attached: " + pics.joinToString(", ") { (r, _) -> "${r.book}, p. ${r.page}" } + ".")
                                    } }
                                } },
                                picture = { r -> s.pagePicture(r.fileId, r.page)?.let { pf -> org.jetbrains.skia.Image.makeFromEncoded(pf.readBytes()).toComposeImageBitmap() } })
                            if (calcOpen) CalculatorsDialog(medical = s.medical) { calcOpen = false }
                        } else if (m.text.isNotEmpty()) {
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
                        if (m.sources.isNotEmpty() && m.done && !results) {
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
                                if (s.msgs.count { it.user } > 1) ActionButton(Icons.Outlined.ContentCopy, "Copy conversation") { clipboard.setText(AnnotatedString(s.chatAsText())) }
                                if (!notFound) ActionButton(if (m.savedId != null) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                                    if (m.savedId != null) "Saved" else "Save") { s.toggleSave(m) }
                                // an algorithm in the answer: follow it one step at a time
                                val steps = remember(m.text, m.done) { if (m.done) FlowKit.parse(m.text).takeIf { FlowKit.isAlgorithm(it) } else null }
                                if (steps != null) {
                                    var follow by remember { mutableStateOf(false) }
                                    ActionButton(Icons.Outlined.AccountTree, "Step by step") { follow = true }
                                    if (follow) FlowDialog(steps) { follow = false }
                                }
                                if (!notFound) {
                                    var toNote by remember { mutableStateOf(false) }
                                    var added by remember { mutableStateOf<String?>(null) }
                                    ActionButton(Icons.Outlined.EditNote, added ?: "Add to note") { toNote = true }
                                    if (toNote) AddToNoteDialog(s.notes, answerClip(s, s.msgs.getOrNull(s.msgs.indexOf(m) - 1)?.text ?: "", m.text, m.sources),
                                        { toNote = false }) { msg -> toNote = false; added = msg }
                                }
                            }
                        }
                        // the calculator this question needs, to fill in right here
                        if (m.done && s.calcOn && !m.compare && m.sources.isNotEmpty() && !m.text.startsWith("Not found") && "Calculated by the app" !in m.text) {
                    val case = remember(m) { AnswerKit.case(s.msgs.take(s.msgs.indexOf(m)).map { it.user to it.text }) }
                    AnswerCalculator(case, remember(m.sources) { m.sources.map { it.text } }, m.calc, s.medical, s::usedCalc)
                }
                        // Qwen light mode writes no "Ask next" by itself: on request
                        if (m.done && m.followUps.isEmpty() && m.sources.isNotEmpty() && s.light && !m.text.startsWith("Not found"))
                            TextButton({ s.suggestNext(m) }, enabled = !s.generating) { Text("Suggest next questions") }
                        if (m.done && m.followUps.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            m.followUps.forEach { f -> SuggestionChip({ s.ask(f) }, { Text(f) }, enabled = !s.generating) }
                        }
                    }
                }
            }
        }
        }
        OutlinedCard(Modifier.fillMaxWidth().padding(20.dp, 6.dp, 20.dp, 14.dp), shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 6.dp)) {
                nudge?.let { opts ->
                    Text("A clearer question gets a better answer:", Modifier.padding(start = 6.dp, top = 4.dp), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        opts.forEach { o -> SuggestionChip({ nudge = null; s.ask(o); q = "" }, { Text(o, maxLines = 1) }) }
                        AssistChip({ nudge = null; s.ask(q.trim()); q = "" }, { Text("Ask anyway") })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box {
                    Surface(onClick = { modeMenu = true }, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(6.dp))
                            Text(if (s.compareMode) "Compare books" else STYLES.first { it.first == s.style }.second, style = MaterialTheme.typography.labelMedium)
                            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
                        }
                    }
                    DropdownMenu(modeMenu, { modeMenu = false }) {
                        STYLES.forEach { (k, l) -> DropdownMenuItem({ Text(l) }, { s.compareMode = false; s.setAnswerStyle(k); modeMenu = false },
                            trailingIcon = { if (!s.compareMode && s.style == k) Icon(Icons.Outlined.Check, null) }) }
                        HorizontalDivider()
                        DropdownMenuItem({ Text("Compare books") }, { s.compareMode = !s.compareMode; modeMenu = false },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.CompareArrows, null) }, trailingIcon = { if (s.compareMode) Icon(Icons.Outlined.Check, null) })
                    }
                }
                AssistChip({ tips = true }, { Text("💡 Tips") })
                Spacer(Modifier.width(6.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextField(q, { q = it }, Modifier.weight(1f).onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) { send(); true } else false
                    }, placeholder = { Text("Ask your library…  (Enter to send, Shift+Enter for a new line)") }, maxLines = 6,
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                    if (s.generating) FilledTonalIconButton({ s.stop() }) { Icon(Icons.Outlined.StopCircle, "Stop") }
                    else FilledIconButton({ send() }, enabled = q.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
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
        val f = File(APP_DIR, "covers/${b.id}_${b.path.hashCode()}.jpg")
        if (f.exists()) return ImageIO.read(f)?.toComposeImageBitmap()
        File(APP_DIR, "covers/${b.id}_${b.path.hashCode()}.png").takeIf { it.exists() }?.let { return ImageIO.read(it)?.toComposeImageBitmap() }
        val img = when (b.kind) {
            "pdf" -> Formats.openPdf(File(b.path)).use { org.apache.pdfbox.rendering.PDFRenderer(it).renderImage(0, 0.6f) }
            "epub" -> Formats.epubCover(File(b.path))
            else -> null
        } ?: return null
        f.parentFile.mkdirs()
        // JPEG has no transparency: drawn on white first
        val rgb = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB).apply { createGraphics().apply { color = java.awt.Color.WHITE; fillRect(0, 0, width, height); drawImage(img, 0, 0, null); dispose() } }
        ImageIO.write(rgb, "jpg", f)
        img.toComposeImageBitmap()
    }.getOrNull()
}

@Composable
fun LibraryScreen(s: AppState, open: (Book) -> Unit) {
    var q by remember { mutableStateOf("") }
    val shelves = s.shelves
    val list = s.books.filter { (shelves.isEmpty() || it.category in shelves) && (it.name.contains(q, true) || it.file.contains(q, true)) }
    var renaming by remember { mutableStateOf<Book?>(null) }
    renaming?.let { b -> RenameBookDialog(s, b) { renaming = null } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(20.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Library", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            OutlinedTextField(q, { q = it }, Modifier.width(320.dp), placeholder = { Text("Find a book") },
                leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, shape = RoundedCornerShape(24.dp))
            Spacer(Modifier.width(8.dp)); FilterMenu(s)
        }
        ReadingBar(s.busy, s.status, s.books.count { it.done }, s.books.size) { s.sync() }
        if (s.books.isEmpty()) Text("No books yet. Go to Settings and add your book folders.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            items(list, key = { it.id }) { b ->
                val cover by produceState<ImageBitmap?>(null, b.id, b.path) { value = withContext(coverPool) { Covers.get(b) } }
                // right-click: rename
                androidx.compose.foundation.ContextMenuArea(items = { listOf(androidx.compose.foundation.ContextMenuItem("Rename…") { renaming = b }) }) {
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
}

// ======================= Settings =======================
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(s: AppState) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp).widthIn(max = 820.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        // plain step-by-step guide, open until the first book folder is chosen
        var guide by remember { mutableStateOf(s.folders.isEmpty()) }
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("How to use AI-PDF", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    TextButton({ guide = !guide }) { Text(if (guide) "Hide" else "Show") }
                }
                if (guide) listOf(
                    "Your books (PDF, EPUB, Word, TXT) can be in one folder or several. The app shows them in folders by subject.",
                    "Below, click Add folder and pick a folder (or paste its location and click Add). Repeat for each place. Wait while it reads your books.",
                    "Under AI model, click Download on a model marked \"Fits this PC\". Gemma 4 E2B suits office laptops.",
                    "Click Ask on the left, type your question and press Enter. Click a source to open its page.",
                    "Always check important facts and numbers on the source page. ⚠️ means a number wasn't found on that page.",
                    "Something wrong, or an idea? Click Send feedback below. New versions are offered automatically.",
                ).forEachIndexed { n, t -> Text("${n + 1}. $t", style = MaterialTheme.typography.bodyMedium) }
            }
        }

        Text("Your books", style = MaterialTheme.typography.titleLarge)
        if (s.folders.isEmpty()) Text("No folder added yet. Add the folders with your PDF, EPUB, Word and TXT files.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        var removing by remember { mutableStateOf<String?>(null) }
        s.folders.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton({ removing = f }) { Text("Remove") }
            }
        }
        removing?.let { f ->
            AlertDialog(onDismissRequest = { removing = null }, title = { Text("Remove from the library?") },
                text = { Text("The books in $f leave the app. The files stay on your PC, but highlights and notes you made in these books won't come back if you add them again.") },
                confirmButton = { TextButton({ s.removeFolder(f); removing = null }) { Text("Remove") } },
                dismissButton = { TextButton({ removing = null }) { Text("Cancel") } })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ s.chooseFolder() }) { Text(if (s.picking) "Choosing… (tap to cancel)" else "Add folder") }
            if (s.busy) OutlinedButton({ s.stopReading() }) { Text("Stop") }
            else OutlinedButton({ s.sync() }, enabled = s.folders.isNotEmpty()) { Text("Sync") }
        }
        var typed by remember(s.folders) { mutableStateOf("") }
        OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Or paste the folder path") },
            trailingIcon = { if (typed.isNotBlank()) TextButton({ s.addFolder(typed) }) { Text("Add") } })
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
                            if (!have && m.name in s.offloaded) Text("Offloaded: brings it back with one click (downloads again)",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            if (have && !active) Row {
                                TextButton({ s.offload(m) }, contentPadding = PaddingValues(0.dp)) { Text("Offload") }
                                Spacer(Modifier.width(12.dp))
                                TextButton({ s.delete(m) }, contentPadding = PaddingValues(0.dp)) { Text("Delete") }
                            }
                        }
                        when {
                            active -> Text("In use", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            have -> Button({ s.use(m) }) { Text("Use") }
                            m.name in s.offloaded -> Button({ s.download(m) }, enabled = s.dlText == null) { Text("Bring back") }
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
                Text("Offload models not used in 30 days")
                Text("Offload frees a model's space but keeps it in the list (it downloads again when you bring it back); Delete removes it completely. " +
                    "Never the one in use.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.autoOffload, { s.changeAutoOffload(it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use graphics card (GPU)")
                Text("Much faster answers. Turn off only if the model fails to load.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.useGpu, { s.toggleGpu() })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Qwen light mode")
                Text("With Qwen: one AI pass per answer, less memory, 3–4 pages, and \"Ask next\" only when you click for it. " +
                    "Turn off for the most thorough answers.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.qwenLight, { s.changeQwenLight(it) })
        }
        var memTick by remember { mutableStateOf(0) }
        val mem = remember(memTick, s.modelInfo) { s.memoryText() }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(mem, style = MaterialTheme.typography.bodySmall)
                Text("Free up memory lets go of the AI model and the app's caches; the model loads again with your next question.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton({ s.freeMemory(); memTick++ }, enabled = !s.generating) { Text("Free up memory") }
        }
        // pictures: page pictures (under a size limit), covers, the ones you kept
        var picTick by remember { mutableStateOf(0) }
        val pics by produceState(Triple(0L, 0L, 0L), picTick) { value = withContext(Dispatchers.IO) { s.pictureSpace() } }
        fun mb(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "${b / 1_000_000} MB"
        Text("Pictures", style = MaterialTheme.typography.labelLarge)
        Text("Page pictures ${mb(pics.first)} · Covers ${mb(pics.second)} · Kept ${mb(pics.third)}", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ s.clearPictures(); picTick++ }) { Text("Clear page pictures") }
            TextButton({ s.clearCovers(); picTick++ }) { Text("Clear covers") }
            Text("Size limit:", style = MaterialTheme.typography.bodySmall)
            PicStore.LIMITS.forEach { l -> FilterChip(s.picCap == l, { s.changePicCap(l); picTick++ }, { Text(PicStore.limitLabel(l)) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Offer \"Save to Pictures folder\"")
                Text("Adds a button in Pictures that saves a copy to your Pictures\\AI-PDF folder.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.galleryOn, { s.changeGallery(it) })
        }
        if (s.timings.isNotEmpty()) {
            Text("Recent answers", style = MaterialTheme.typography.labelLarge)
            s.timings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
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
        AnswerSettings(s)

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

/** An answer for a notebook: the question, the answer (citations as book pages) and links to its sources. */
fun answerClip(s: AppState, q: String, answer: String, sources: List<Hit>): String {
    val body = answer.replace(Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]")) { m ->
        m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull()?.let { n -> sources.getOrNull(n - 1) } }
            .joinToString(", ", "(", ")") { h -> NoteKit.link(s.pageLabel(h), h.fileId, h.page) }
    }.replace(Regex("(?m)^_⚠️.*_$\\n?"), "").trim()
    return (if (q.isNotBlank()) "Q: ${q.trim()}\n" else "") + body
}
