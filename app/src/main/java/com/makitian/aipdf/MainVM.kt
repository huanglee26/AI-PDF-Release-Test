package com.makitian.aipdf

import android.app.Application
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class Msg(val user: Boolean, text: String, val compare: Boolean = false) : AnswerView {
    override var text by mutableStateOf(text)
    var sources by mutableStateOf(emptyList<Hit>())
    var terms = emptyList<String>()
    var done by mutableStateOf(true)
    /** What was filled in in the calculator under this answer. */
    val calc = mutableStateMapOf<String, String>()
    var savedId by mutableStateOf<Long?>(null)
    override var status by mutableStateOf("")
    override var followUps by mutableStateOf(emptyList<String>())
    /** Index of the source shown as a picture in the chat, or -1. */
    override var figure by mutableStateOf(-1)
    override fun showSources(used: List<Src>) { sources = used.mapNotNull { it.ref as? Hit } }
    /** Source numbers the answer actually cites. */
    val cited: Set<Int> get() = Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]").findAll(text)
        .flatMap { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }.toSet()
}

class MainVM(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", 0)

    // ---------- app updates (from the app's GitHub releases) ----------
    var autoUpdate by mutableStateOf(prefs.getBoolean("autoupdate", true)); private set
    var update by mutableStateOf<Updater.Release?>(null)
    var updateStatus by mutableStateOf<String?>(null); private set
    private var updateFile: File? = null
    fun changeAutoUpdate(on: Boolean) { autoUpdate = on; prefs.edit().putBoolean("autoupdate", on).apply() }
    /** On start (at most once a day, if allowed) or when "Check now" is tapped. */
    fun checkUpdate(manual: Boolean) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        if (!manual && (!autoUpdate || now - prefs.getLong("updatecheck", 0) < 20 * 3600_000L)) return@launch
        if (manual) updateStatus = "Checking…"
        val r = withContext(Dispatchers.IO) { Updater.latest() }
        prefs.edit().putLong("updatecheck", now).apply()
        val cur = Updater.current(app)
        when {
            r == null -> if (manual) updateStatus = "Couldn't check for updates. Are you online?"
            Updater.newer(r.tag, cur) -> {
                update = r; updateStatus = null
                // ask once per version; after that it waits quietly in Settings → Updates
                if (!manual && prefs.getString("updateasked", null) != r.tag) { updatePopup = true; prefs.edit().putString("updateasked", r.tag).apply() }
            }
            else -> if (manual) updateStatus = "You have the newest version ($cur)."
        }
    }
    var updatePopup by mutableStateOf(false)
    fun installUpdate(r: Updater.Release) = viewModelScope.launch {
        if (r.apkUrl == null) {
            runCatching { app.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(r.page)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return@launch
        }
        val have = updateFile?.takeIf { it.exists() && it.name.contains(r.tag) }
        val f = have ?: run {
            updateStatus = "Downloading the update… 0%"
            Updater.download(app, r) { updateStatus = "Downloading the update… $it%" }
        }
        if (f == null) { updateStatus = "The download didn't finish. Check your internet and try again."; return@launch }
        updateFile = f
        updateStatus = if (Updater.install(app, f)) "Follow Android's steps to finish the update. Your books and notes stay."
            else "Allow AI-PDF to install apps on the screen that opened, then tap Install update again."
    }
    // declared before init {}: init already loads the model
    private var loadJob: Job? = null
    private var idleJob: Job? = null
    private var asleep = false
    private val lib = Lib.get(app)
    private val db = lib.db
    private val emb = lib.emb
    private val llm = Llm(app)

    val msgs = mutableStateListOf<Msg>()
    // shared with the background indexing service
    var books: List<Book> get() = Lib.books; private set(v) { Lib.books = v }
    var status: String get() = Lib.status; set(v) { Lib.status = v }
    var busy: Boolean get() = Lib.busy; private set(v) { Lib.busy = v }
    var generating by mutableStateOf(false); private set
    /** Folders ticked in the filter (empty: all books). A folder that is gone from the library no longer counts. */
    private var tickedShelves by mutableStateOf<Set<String>>(emptySet())
    val shelves: Set<String> get() = tickedShelves.filter { c -> books.any { it.category == c } }.toSet()
    fun toggleShelf(c: String) { tickedShelves = SubjectKit.toggle(categories(), shelves, c); chosenBooks = emptySet() }
    fun allBooks() { tickedShelves = emptySet(); chosenBooks = emptySet() }
    /** Books chosen in the filter (Choose books…); empty = the whole shelf. */
    var chosenBooks by mutableStateOf<Set<Long>>(emptySet())
    /** Saved groups of books ("Pedia books"), picked with one tap; and the books picked most recently, newest first. */
    var bookSets by mutableStateOf(loadSets()); private set
    var recentPicked by mutableStateOf(prefs.getString("recentPicked", "")!!.split(',').mapNotNull { it.toLongOrNull() }); private set
    private fun loadSets(): Map<String, Set<Long>> = runCatching {
        val o = org.json.JSONObject(prefs.getString("bookSets", "{}")!!)
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getLong(it) }.toSet() } }
    }.getOrDefault(emptyMap())
    private fun storeSets() = prefs.edit().putString("bookSets", org.json.JSONObject(bookSets.mapValues { org.json.JSONArray(it.value.toList()) }).toString()).apply()
    fun saveSet(name: String, ids: Set<Long>) { if (name.isNotBlank() && ids.isNotEmpty()) { bookSets = bookSets + (name.trim() to ids); storeSets() } }
    fun deleteSet(name: String) { bookSets = bookSets - name; storeSets() }
    /** Search only these books (empty: all), and remember them as recently picked. */
    fun chooseBooks(ids: Set<Long>) {
        chosenBooks = ids; if (ids.isNotEmpty()) tickedShelves = emptySet()
        recentPicked = (ids.toList() + recentPicked).distinct().take(12)
        prefs.edit().putString("recentPicked", recentPicked.joinToString(",")).apply()
    }
    /** Where your books are: folders and single files, as many as you like (one folder in earlier versions). */
    var places by mutableStateOf((prefs.getString("places", null) ?: prefs.getString("tree", null) ?: "").lines().filter { it.isNotBlank() }); private set
    private fun storePlaces(l: List<String>) { places = l; prefs.edit().putString("places", l.joinToString("\n")).apply() }
    fun isFolder(place: String) = android.provider.DocumentsContract.isTreeUri(Uri.parse(place))
    /** Settings → Sort books by subject: "off", "loose" or "all". Files are never moved. */
    var sortMode by mutableStateOf(prefs.getString("sortBooks", "loose") ?: "loose"); private set
    fun changeSortMode(m: String) {
        sortMode = m; prefs.edit().putString("sortBooks", m).apply(); db.sortMode = m
        viewModelScope.launch(Dispatchers.IO) { books = db.books() }
    }
    var modelInfo by mutableStateOf("None — search-only mode"); private set
    var useGpu by mutableStateOf(prefs.getBoolean("gpu", true)); private set
    /** Qwen light mode (Settings): one AI pass per answer, less memory, fewer passages, a heat guard. */
    var qwenLight by mutableStateOf(prefs.getBoolean("qwenLight", true)); private set
    /** Settings → Release the AI model when not in use (3 minutes without a question). */
    var autoRelease by mutableStateOf(prefs.getBoolean("autoRelease", false)); private set
    /** The last answers' times, model and memory, newest first (Settings → Recent answers). */
    var timings by mutableStateOf(prefs.getString("timings", "")!!.lines().filter { it.isNotBlank() }); private set
    var textScale by mutableStateOf(prefs.getFloat("scale", 1f)); private set
    var modelPath by mutableStateOf(prefs.getString("model", null)); private set
    var hfToken by mutableStateOf(prefs.getString("hf", "") ?: ""); private set
    var downloaded by mutableStateOf(emptySet<String>()); private set
    var dlText by mutableStateOf<String?>(null); private set
    var dlFraction by mutableStateOf(0f); private set
    var dlError by mutableStateOf<String?>(null); private set
    var theme by mutableStateOf(prefs.getString("theme", "system") ?: "system"); private set
    var pageMode by mutableStateOf(prefs.getString("pagemode", null) ?: if (prefs.getBoolean("night", false)) "night" else "day"); private set
    var fingerDraw by mutableStateOf(prefs.getBoolean("fingerdraw", false)); private set
    var chats by mutableStateOf(emptyList<ChatInfo>()); private set
    var saved by mutableStateOf(emptyList<SavedItem>()); private set
    var compareMode by mutableStateOf(false)
    var chatId by mutableStateOf<Long?>(null); private set
    private val dm = app.getSystemService(DownloadManager::class.java)

    init {
        PDFBoxResourceLoader.init(app)
        db.sortMode = sortMode
        viewModelScope.launch(Dispatchers.IO) { books = db.books(); db.loadLearned() }
        // the AI model loads a moment after the app opens, so the first screen appears smoothly
        modelPath?.let { if (File(it).exists()) loadModel(it, delayMs = 1500) }
        refreshDownloaded()
        // resume watching a download that was running when the app closed
        val id = prefs.getLong("dl", -1)
        Models.LIST.firstOrNull { it.file == prefs.getString("dlFile", null) }?.let { m ->
            if (id >= 0) { dlText = "Downloading ${m.name}…"; viewModelScope.launch(Dispatchers.IO) { watch(id, m) } }
        }
        viewModelScope.launch(Dispatchers.IO) { refreshLists() }
        // picks up new / changed / deleted books on every start, but only starts the reader if something changed
        startupSync()
        // follow the background reader (it runs in its own process)
        viewModelScope.launch(Dispatchers.IO) {
            var wasBusy = false
            while (true) {
                kotlinx.coroutines.delay(1500)
                readExport()
                if (localRun || System.currentTimeMillis() - startedAt < 12_000) continue
                val (b, s) = Lib.readStatus(app) ?: (false to "")
                // also when the reader finished before the app looked (quick syncs): don't leave "Getting ready…" showing
                if (b || wasBusy || (busy && !b)) { books = db.books(); if (!b) db.loadLearned(); status = s.ifBlank { "Library up to date" }.let { if (!b && it == "Getting ready…") "Library up to date" else it } }
                busy = b; wasBusy = b
                if (!b) resumeIfStopped(s)
            }
        }
    }
    /** How much of the unread books has been read, in books (for the progress bar). */
    val readPart: Float get() = books.filter { !it.done && it.pages > 0 }.sumOf { it.progress.toDouble() / it.pages }.toFloat()
    @Volatile private var appShown = true
    @Volatile private var resumes = 0
    // (not in the first half minute: opening the app already checks the library)
    @Volatile private var resumedAt = System.currentTimeMillis()
    private var resumeMark = 0 to 0
    /**
     * Reading that ended early (Android closed the reader, or its time in the background ran out) goes on by itself while the
     * app is open. Not if you stopped it; and after 3 tries without a single new page it waits for you to tap Continue.
     */
    private suspend fun resumeIfStopped(last: String) {
        if (!appShown || places.isEmpty() || last.startsWith("Reading stopped") || last.startsWith("Library up to date")) return
        val left = books.filter { !it.done }
        if (left.isEmpty()) return
        val mark = left.size to left.sumOf { it.progress }
        if (mark != resumeMark) { resumeMark = mark; resumes = 0 }
        val now = System.currentTimeMillis()
        if (resumes >= 3 || now - resumedAt < 30_000) return
        resumes++; resumedAt = now
        withContext(Dispatchers.Main) { sync() }
    }
    @Volatile private var localRun = false
    @Volatile private var startedAt = 0L

    var drawTip by mutableStateOf(!prefs.getBoolean("drawtip_seen", false)); private set
    fun dismissDrawTip() { drawTip = false; prefs.edit().putBoolean("drawtip_seen", true).apply() }
    fun setThemeMode(t: String) { theme = t; prefs.edit().putString("theme", t).apply() }
    fun setPage(m: String) { pageMode = m; prefs.edit().putString("pagemode", m).apply() }
    // ---- reading rules, editions, whole-library tools ----
    private fun rules() = runCatching { Lib.rulesFile(app).readText() }.getOrDefault("")
    var onlyCharging by mutableStateOf("charging=1" in rules()); private set
    var lowBattery by mutableStateOf("lowbat=1" in rules()); private set
    private fun saveRules() = runCatching { Lib.rulesFile(app).writeText("charging=${if (onlyCharging) 1 else 0}\nlowbat=${if (lowBattery) 1 else 0}\n") }
    fun toggleCharging() { onlyCharging = !onlyCharging; saveRules() }
    fun toggleLowBattery() { lowBattery = !lowBattery; saveRules() }
    var preferNewest by mutableStateOf(prefs.getBoolean("newest", false)); private set
    /** Settings → Passages per answer: 4, 6 (standard), 8 or 10. */
    var passages by mutableIntStateOf(prefs.getInt("passages", 6)); private set
    fun updatePassages(n: Int) { passages = n; prefs.edit().putInt("passages", n).apply() }

    fun togglePreferNewest() { preferNewest = !preferNewest; prefs.edit().putBoolean("newest", preferNewest).apply() }
    /** Settings → AI freedom: "strict" (only your books), "balanced" (may explain, marked), "open" (may add its own suggestions, marked). */
    var freedom by mutableStateOf(prefs.getString("freedom", "strict") ?: "strict"); private set
    fun updateFreedom(f: String) { freedom = f; prefs.edit().putString("freedom", f).apply() }

    /** Read every book again (e.g. after the PDF reader changed). Notes, chats and saved answers stay. */
    fun reindexAll() {
        if (busy) { status = "Stop the current reading first (menu → Stop)"; return }
        viewModelScope.launch(Dispatchers.IO) {
            db.resetAll(); CrashLog.clearAllAttempts("")
            withContext(Dispatchers.Main) { books = db.books(); sync() }
        }
    }

    /** Settings → Pictures: the cache's size limit (MB, 0: none), and whether "Save to Gallery" is offered. */
    var picCap by mutableIntStateOf(prefs.getInt("picCap", 300).also { Figures.capMb = it }); private set
    var galleryOn by mutableStateOf(prefs.getBoolean("galleryOn", false)); private set
    /** The Pictures screen is open. */
    var picturesOpen by mutableStateOf(false)
    fun changePicCap(mb: Int) {
        picCap = mb; Figures.capMb = mb; prefs.edit().putInt("picCap", mb).apply()
        viewModelScope.launch(Dispatchers.IO) { PicStore.trim(Figures.cacheDir(app), mb * 1_000_000L) }
    }
    fun changeGallery(on: Boolean) { galleryOn = on; prefs.edit().putBoolean("galleryOn", on).apply() }

    /** Page pictures (cached and kept), cover pictures, kept pictures: bytes. */
    fun pictureSpace(): Triple<Long, Long, Long> = Triple(PicStore.size(Figures.cacheDir(app)), PicStore.size(File(app.cacheDir, "covers")), PicStore.size(Figures.keptDir(app)))
    fun clearPictures() = PicStore.clear(Figures.cacheDir(app))
    fun clearCovers() = PicStore.clear(File(app.cacheDir, "covers"))

    fun pictures(): List<PicStore.Pic> = PicStore.list(Figures.cacheDir(app), Figures.keptDir(app))
    fun keepPicture(p: PicStore.Pic) = PicStore.keep(Figures.cacheDir(app), Figures.keptDir(app), p)
    fun unkeepPicture(p: PicStore.Pic) = PicStore.unkeep(Figures.cacheDir(app), p)
    fun deletePicture(p: PicStore.Pic) { p.file.delete() }

    /** Settings → Save to Gallery: a copy in the phone's Pictures/AI-PDF folder (Android 10 and later). */
    fun saveToGallery(p: PicStore.Pic, title: String): Boolean = runCatching {
        if (android.os.Build.VERSION.SDK_INT < 29) return false
        val v = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, TitleKit.safeFile(title) + ".jpg")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AI-PDF")
        }
        val uri = app.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!
        app.contentResolver.openOutputStream(uri)!!.use { o -> p.file.inputStream().use { it.copyTo(o) } }
        true
    }.getOrDefault(false)

    /** A picture of a page (made if needed), for search results and "For an online AI". */
    fun pagePicture(fileId: Long, page: Int): File? {
        val b = books.firstOrNull { it.id == fileId } ?: return null
        return if (b.kind == "pdf") Figures.page(app, fileId, b.uri, page) else null
    }

    /** Space used: search index, cached pictures, AI models (bytes). */
    fun storage(): Triple<Long, Long, Long> {
        fun size(f: File?): Long = if (f == null || !f.exists()) 0 else if (f.isFile) f.length() else f.listFiles()?.sumOf { size(it) } ?: 0
        val dbf = app.getDatabasePath("library.db")
        val index = listOf("", "-wal", "-shm", "-journal").sumOf { size(File(dbf.path + it)) }
        return Triple(index, size(app.cacheDir), size(app.getExternalFilesDir("models")))
    }
    fun clearCache() { runCatching { clearPictures(); clearCovers() } }

    fun backup(out: Uri) = viewModelScope.launch(Dispatchers.IO) {
        val r = runCatching { app.contentResolver.openOutputStream(out)!!.use { it.write(db.backup().toByteArray()) } }
        withContext(Dispatchers.Main) { Toast.makeText(app, if (r.isSuccess) "Backup saved" else "Backup failed: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show() }
    }
    fun restore(src: Uri) = viewModelScope.launch(Dispatchers.IO) {
        val r = runCatching { db.restore(app.contentResolver.openInputStream(src)!!.use { String(it.readBytes()) }) }
        refreshLists()
        withContext(Dispatchers.Main) { Toast.makeText(app, r.getOrElse { "Couldn't restore: ${it.message}" }, Toast.LENGTH_LONG).show() }
    }

    fun toggleFingerDraw() { fingerDraw = !fingerDraw; prefs.edit().putBoolean("fingerdraw", fingerDraw).apply() }

    // ---------- reader data (call from a background thread) ----------
    fun annots(id: Long) = db.annots(id)
    fun addAnnot(a: Annot) = db.addAnnot(a)
    fun deleteAnnot(id: Long) = db.deleteAnnot(id)
    fun moveAnnot(id: Long, data: String) = db.updateAnnotData(id, data)
    fun setNote(id: Long, note: String) = db.setNote(id, note)
    fun bookmarks(id: Long) = db.bookmarks(id)
    fun addBookmark(id: Long, page: Int, title: String) = db.addBookmark(id, page, title)
    fun deleteBookmark(id: Long) = db.deleteBookmark(id)
    fun chapters(id: Long) = db.chapters(id)
    fun addChapter(id: Long, page: Int, title: String) = db.addChapter(id, page, title)
    fun deleteChapter(id: Long) = db.deleteChapter(id)
    val aiReady get() = llm.ready

    /** Builds chapters for a PDF without contents: finds large-type lines, then (if a model is loaded) lets the AI pick real titles. */
    suspend fun autoChapters(b: Book, progress: (String) -> Unit): Int {
        var cands = PdfTools.headingCandidates(app, Uri.parse(b.uri), progress)
        // drop running headers/footers that repeat on many pages
        val repeats = cands.groupingBy { it.second.lowercase() }.eachCount()
        cands = cands.filter { (repeats[it.second.lowercase()] ?: 0) <= 3 }
        if (cands.isEmpty()) { db.replaceChapters(b.id, emptyList()); return 0 }
        val sizes = cands.map { it.third }.sorted()
        val big = sizes[(sizes.size * 0.6).toInt().coerceAtMost(sizes.lastIndex)]
        val result = ArrayList<Pair<Int, String>>()
        if (llm.ready) {
            cands.chunked(60).forEachIndexed { i, batch ->
                progress("AI is picking chapter titles… ${i * 60 + batch.size} of ${cands.size}")
                var out = ""
                runCatching {
                    llm.generate("Below are lines printed in large type in a book, as page|size|text. Keep only real chapter and main " +
                        "section titles (skip running headers, figure or table labels and repeated lines). Fix capitalization. " +
                        "Reply only with lines in the form page|title.\n\n" +
                        batch.joinToString("\n") { "${it.first}|${String.format(java.util.Locale.US, "%.0f", it.third)}|${it.second}" }) { out = it }
                }
                val picked = Regex("(?m)^\\s*(\\d+)\\s*\\|\\s*(.+)$").findAll(out).mapNotNull { m ->
                    m.groupValues[1].toIntOrNull()?.let { it to m.groupValues[2].trim() }
                }.filter { (p, t) -> t.isNotBlank() && batch.any { it.first == p } }.toList()
                result += picked.ifEmpty { batch.filter { it.third >= big }.map { it.first to it.second } }
            }
        } else result += cands.filter { it.third >= big }.map { it.first to it.second }
        val clean = result.distinctBy { it.first to it.second.lowercase() }.sortedBy { it.first }.take(400)
        db.replaceChapters(b.id, clean)
        return clean.size
    }

    // ---- export progress (from the export process) ----
    class ExportState(val state: String, val title: String, val detail: String, val out: Uri?)
    var export by mutableStateOf<ExportState?>(null); private set
    private fun readExport() {
        val l = runCatching { Lib.exportFile(app).readText().split("\n", limit = 5) }.getOrNull()
        if (l == null || l.size < 5) { if (export?.state != "starting") export = null; return }
        val age = System.currentTimeMillis() - (l[0].toLongOrNull() ?: 0)
        // a running export that went quiet was ended by the system
        val state = if (l[1] == "running" && age > 20_000) "failed" else l[1]
        export = ExportState(state, if (state != l[1]) "Export stopped" else l[2],
            if (state != l[1]) "The export was ended by the phone. Try fewer pages." else l[3], l[4].takeIf { it.isNotBlank() }?.let(Uri::parse))
    }
    fun cancelExport() { runCatching { app.startService(Intent(app, ExportService::class.java).setAction(ExportService.ACTION_CANCEL)) } }
    fun dismissExport() { runCatching { Lib.exportFile(app).delete() }; export = null }
    fun openExport(share: Boolean) {
        val u = export?.out ?: return
        val i = if (share) Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, u)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share PDF")
            else Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Toast.makeText(app, "No app found to open PDFs", Toast.LENGTH_LONG).show() }
    }

    /** [parts]: split the book into these page ranges, each saved as its own PDF named "[title] p1-100" in the folder [out]. */
    fun exportPdf(b: Book, out: Uri, pages: List<Int>?, withNotes: Boolean, title: String = b.name, parts: List<IntRange>? = null) {
        runCatching { Lib.exportFile(app).delete() }
        export = ExportState("starting", "Exporting $title", "Getting ready…", null)
        // runs in its own process with a progress notification
        val i = Intent(app, ExportService::class.java).setData(out)
            .putExtra("src", b.uri).putExtra("book", b.id).putExtra("name", title).putExtra("notes", withNotes)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        pages?.let { i.putExtra("pages", it.toIntArray()) }
        parts?.let { ps -> i.putExtra("parts", ps.flatMap { listOf(it.first, it.last) }.toIntArray()) }
        val started = runCatching { androidx.core.content.ContextCompat.startForegroundService(app, i) }.isSuccess
        Toast.makeText(app, if (started) "Exporting in the background. Progress is in your notifications." else "Couldn't start the export", Toast.LENGTH_LONG).show()
    }
    /** A book's text as Markdown files for an online AI: one file [out], or parts of [per] pages into the folder [out]. Returns a short report. */
    suspend fun exportText(b: Book, out: Uri, title: String, per: Int?, refs: Boolean = true): String = withContext(Dispatchers.IO) {
        runCatching {
            val pages = AiText.ready(db.bookPages(b.id), b.poffset, refs)
            if (pages.isEmpty()) return@runCatching "Nothing to export: this book hasn't been read yet."
            val unit = Formats.unit(b.kind)
            val groups = if (per == null) listOf(pages) else pages.chunked(per)
            fun write(dest: Uri, text: String) = app.contentResolver.openOutputStream(dest, "wt")!!.use { it.write(text.toByteArray()) }
            if (per == null) { write(out, AiText.file(title, unit, pages)); "Saved: ${AiText.size(AiText.tokens(pages))}." }
            else {
                val folder = android.provider.DocumentsContract.buildDocumentUriUsingTree(out, android.provider.DocumentsContract.getTreeDocumentId(out))
                groups.forEach { g ->
                    val r = g.first().n..g.last().n
                    val f = android.provider.DocumentsContract.createDocument(app.contentResolver, folder, "text/markdown", TitleKit.partName(title, r) + ".md")
                        ?: error("Couldn't make a file in that folder")
                    write(f, AiText.file(title, unit, g, "$unit ${r.first}–${r.last}"))
                }
                "Saved ${groups.size} files, ${AiText.size(groups.maxOf { AiText.tokens(it) })} or less each."
            }
        }.getOrElse { "Couldn't save: ${it.message}" }
    }

    /** How much text a book has, for the export dialog: pages, tokens, and tokens without the reference lists. */
    suspend fun textSize(b: Book): Triple<Int, Int, Int> = withContext(Dispatchers.IO) {
        val all = AiText.ready(db.bookPages(b.id), b.poffset)
        Triple(all.size, AiText.tokens(all), AiText.tokens(BookText.withoutReferences(all).filter { it.text.isNotBlank() }))
    }

    /** An AI model is loaded and ready. */
    val modelReady get() = llm.ready

    /** Your own name for a book (blank: the file's name again). */
    fun renameBook(b: Book, title: String, folder: String = b.category) {
        viewModelScope.launch(Dispatchers.IO) {
            db.rename(b.id, title.takeIf { it.trim() != b.file.substringBeforeLast('.') })
            // the folder only changes in the app; an empty box goes back to sorting it automatically
            if (SubjectKit.tidy(folder) != b.category) db.setShelf(b.id, SubjectKit.tidy(folder))
            books = db.books()
        }
    }

    /** A short title for a book: the file's own stored title or its cleaned-up file name; with an AI model, the AI reads the first pages. */
    suspend fun suggestTitle(b: Book, useAi: Boolean): String = withContext(Dispatchers.IO) {
        val meta = if (b.kind == "pdf") runCatching { Pdfium.Doc(app, Uri.parse(b.uri)).use { it.title() } }.getOrNull() else null
        val plain = TitleKit.suggest(b.file, meta)
        if (!useAi || !llm.ready || generating) return@withContext plain
        val first = runCatching { db.firstText(b.id) }.getOrDefault("")
        if (first.isBlank()) return@withContext plain
        var out = ""
        runCatching { llm.generate(TitleKit.aiPrompt(b.file, first), null, 0.2, 120) { out = it } }
        TitleKit.parseAi(out) ?: plain
    }

    // ---------- notebooks ----------
    val notes: NoteStore get() = db
    /** The pen toolbar's choices, shared by books and notebooks. */
    val pen by lazy { PenState(prefs.getString("pen", null)) { prefs.edit().putString("pen", it).apply() } }
    /** A link in a notebook as a place to open. */
    fun sourceAt(fileId: Long, page: Int): Hit? = books.find { it.id == fileId }?.let { Hit(it.id, it.name, it.uri, page, "", it.kind) }
    /** "Book p. 12": the printed page number when the book has one. */
    fun pageLabel(h: Hit) = "${h.book.take(60)} p. ${if (h.printed > 0) h.printed else h.page}"

    /** Saves a notebook as a PDF: its paper, typing (links as their labels) and drawing. */
    fun exportNotebook(nb: Notebook, pages: List<NPage>, out: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val doc = android.graphics.pdf.PdfDocument()
                val w = 595; val h = 842
                pages.forEachIndexed { i, p ->
                    val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(w, h, i + 1).create())
                    val c = page.canvas
                    val gap = NoteKit.GAP * w
                    val line = android.graphics.Paint().apply { color = 0x552F80ED; strokeWidth = 0.6f }
                    when (nb.paper) {
                        "lined" -> { var y = NoteKit.MARGIN_TOP * w + gap; while (y < h - gap / 2) { c.drawLine(0f, y, w.toFloat(), y, line); y += gap } }
                        "grid" -> { val g = gap * 0.75f; var y = g; while (y < h) { c.drawLine(0f, y, w.toFloat(), y, line); y += g }; var x = g; while (x < w) { c.drawLine(x, 0f, x, h.toFloat(), line); x += g } }
                    }
                    val tp = android.text.TextPaint().apply { isAntiAlias = true; textSize = gap * 0.62f; color = 0xFF1E1E1E.toInt() }
                    val left = NoteKit.MARGIN_LEFT * w; val tw = (w - left - w * 0.05f).toInt()
                    val text = NoteKit.plain(p.text)
                    val layout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, tp, tw).setLineSpacing(gap - tp.fontSpacing, 1f).build()
                    c.save(); c.translate(left, NoteKit.MARGIN_TOP * w + gap * 0.3f); layout.draw(c); c.restore()
                    NoteKit.decode(p.ink).forEach { st ->
                        val paint = android.graphics.Paint().apply {
                            isAntiAlias = true; style = android.graphics.Paint.Style.STROKE; strokeJoin = android.graphics.Paint.Join.ROUND
                            strokeCap = if (st.tool == "hl") android.graphics.Paint.Cap.SQUARE else android.graphics.Paint.Cap.ROUND
                            color = if (st.tool == "hl") (st.color and 0x00FFFFFF) or 0x59000000 else st.color; strokeWidth = st.width * w
                        }
                        if (st.tool != "hl" && st.pr != null && st.pr.size == st.pts.size) {
                            for (k in 1 until st.pts.size) {
                                paint.strokeWidth = st.width * w * pressureFactor((st.pr[k - 1] + st.pr[k]) / 2f)
                                c.drawLine(st.pts[k - 1].x * w, st.pts[k - 1].y * h, st.pts[k].x * w, st.pts[k].y * h, paint)
                            }
                        } else if (st.pts.size > 1) {
                            val path = android.graphics.Path(); path.moveTo(st.pts[0].x * w, st.pts[0].y * h)
                            st.pts.drop(1).forEach { path.lineTo(it.x * w, it.y * h) }; c.drawPath(path, paint)
                        }
                    }
                    doc.finishPage(page)
                }
                app.contentResolver.openOutputStream(out)!!.use { doc.writeTo(it) }
                doc.close()
            }.isSuccess
            withContext(Dispatchers.Main) { Toast.makeText(app, if (ok) "Saved ${nb.name} as a PDF" else "Couldn't save the PDF", Toast.LENGTH_LONG).show() }
        }
    }

    fun lastPage(id: Long) = prefs.getInt("page_$id", 1)
    fun saveLastPage(id: Long, p: Int) = prefs.edit().putInt("page_$id", p).apply()
    fun findInBook(id: Long, q: String, phrase: Boolean = false, whole: Boolean = false, record: Boolean = true) =
        runCatching { db.findInBook(id, q, phrase, whole) }.getOrDefault(emptyList()).also { if (record && q.isNotBlank()) rememberSearch(q) }

    /** Recent searches inside books (this session and the last few). */
    var recentSearches by mutableStateOf(prefs.getString("recent_find", "")!!.split("\n").filter { it.isNotBlank() }); private set
    private fun rememberSearch(q: String) {
        recentSearches = (listOf(q.trim()) + recentSearches.filter { !it.equals(q.trim(), true) }).take(6)
        prefs.edit().putString("recent_find", recentSearches.joinToString("\n")).apply()
    }


    private fun modelFile(m: ModelInfo) = File(app.getExternalFilesDir("models"), m.file)

    private fun refreshDownloaded() {
        downloaded = Models.LIST.filter { m -> modelFile(m).let { it.exists() && it.length() > 0 } && prefs.getString("dlFile", null) != m.file }
            .map { it.file }.toSet()
    }

    fun download(m: ModelInfo) {
        if (dlText != null) return
        dlText = "Starting ${m.name}…"; dlFraction = 0f; dlError = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (url, needsToken) = Models.resolve(m, hfToken)
                modelFile(m).delete()
                val req = DownloadManager.Request(Uri.parse(url))
                    .setTitle("AI-PDF: ${m.name}")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalFilesDir(app, "models", m.file)
                if (needsToken) req.addRequestHeader("Authorization", "Bearer $hfToken")
                val id = dm.enqueue(req)
                prefs.edit().putLong("dl", id).putString("dlFile", m.file).apply()
                watch(id, m)
            } catch (e: Throwable) { dlText = null; dlError = e.message ?: "Download failed. Check your internet and try again." }
        }
    }

    fun cancelDownload() {
        val id = prefs.getLong("dl", -1)
        if (id >= 0) dm.remove(id)
        prefs.edit().remove("dl").remove("dlFile").apply()
        dlText = null; refreshDownloaded()
    }

    private suspend fun watch(id: Long, m: ModelInfo) {
        while (true) {
            val row = dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (!c.moveToFirst()) null else listOf(
                    c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                    c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                    c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
            }
            if (row == null) { dlText = null; prefs.edit().remove("dl").remove("dlFile").apply(); refreshDownloaded(); return }
            val (st, got, total, reason) = row
            when (st.toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    prefs.edit().remove("dl").remove("dlFile").apply()
                    dlText = null; refreshDownloaded(); useModel(m); return
                }
                DownloadManager.STATUS_FAILED -> {
                    prefs.edit().remove("dl").remove("dlFile").apply()
                    dlText = null; dlError = "Download failed (code $reason). Check your internet and try again."; refreshDownloaded(); return
                }
                else -> {
                    dlFraction = if (total > 0) got.toFloat() / total else 0f
                    dlText = "Downloading ${m.name}: ${got shr 20} / ${if (total > 0) total shr 20 else m.sizeMb} MB" +
                        if (st.toInt() == DownloadManager.STATUS_PAUSED) " (paused, waiting for connection)" else ""
                }
            }
            delay(1000)
        }
    }

    fun useModel(m: ModelInfo) {
        val path = modelFile(m).path
        markUsed(m.file); if (m.file in offloaded) storeOffloaded(offloaded - m.file)
        prefs.edit().putString("model", path).apply(); modelPath = path
        loadModel(path)
    }

    // ---------- offload: the file goes, the model stays in the list and comes back with one tap ----------
    var offloaded by mutableStateOf(prefs.getStringSet("offloaded", emptySet())!!.toSet()); private set
    var autoOffload by mutableStateOf(prefs.getBoolean("autoOffload", false)); private set
    private fun storeOffloaded(s: Set<String>) { offloaded = s; prefs.edit().putStringSet("offloaded", s).apply() }
    private fun markUsed(file: String) = prefs.edit().putLong("used_$file", System.currentTimeMillis()).apply()
    fun changeAutoOffload(on: Boolean) { autoOffload = on; prefs.edit().putBoolean("autoOffload", on).apply(); if (on) offloadUnused() }

    /** The file is deleted to free space; the model stays listed and downloads again when you bring it back. */
    fun offloadModel(m: ModelInfo) {
        if (modelPath == modelFile(m).path) return
        modelFile(m).delete(); storeOffloaded(offloaded + m.file); refreshDownloaded()
    }
    // (after the fields above exist) models not used in 30 days are offloaded a little after the app opens
    init { viewModelScope.launch(Dispatchers.IO) { delay(5000); if (autoOffload) offloadUnused() } }

    /** Bring an offloaded model back: download it again, then use it. */
    fun bringBack(m: ModelInfo) { download(m) }

    /** Settings → Offload models not used in 30 days (never the one in use). */
    private fun offloadUnused() = runCatching {
        val month = 30L * 24 * 3600 * 1000
        Models.LIST.filter { it.file in downloaded && modelPath != modelFile(it).path }.forEach { m ->
            val used = prefs.getLong("used_${m.file}", modelFile(m).lastModified())
            if (System.currentTimeMillis() - used > month) offloadModel(m)
        }
    }

    fun deleteModel(m: ModelInfo) {
        storeOffloaded(offloaded - m.file)
        val f = modelFile(m)
        if (modelPath == f.path) {
            llm.close(); modelInfo = "None — search-only mode"; modelPath = null
            prefs.edit().remove("model").apply()
        }
        f.delete(); refreshDownloaded()
    }

    /** Adds folders or single files to the library (the books already there stay). */
    fun addPlaces(uris: List<Uri>) {
        val ok = uris.filter { runCatching { app.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess }
        if (ok.size < uris.size) android.widget.Toast.makeText(app, "${uris.size - ok.size} couldn't be added: that app doesn't let AI-PDF keep access.", android.widget.Toast.LENGTH_LONG).show()
        if (ok.isEmpty()) return
        storePlaces((places + ok.map { it.toString() }).distinct()); sync(fresh = true)
    }

    /** Takes places out of the library: their books leave the app; the files stay on the phone. */
    fun removePlaces(l: List<String>) {
        if (busy) { status = "Stop the current reading first (menu → Stop)"; return }
        storePlaces(places - l.toSet())
        l.forEach { runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(it), Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        if (places.isNotEmpty()) sync()
        else viewModelScope.launch(Dispatchers.IO) { db.removeMissing(emptySet()); books = db.books(); status = "" }
    }

    /**
     * Reads new/changed books. [fresh] (the Sync button) also restarts a reading that's already running,
     * with a new scan of the folder, so removed or added books are picked up straight away.
     */
    /** On opening: a quick look at the folder; the reader only starts if books were added, changed or removed. */
    private fun startupSync() {
        if (places.isEmpty()) return
        val f = places.joinToString("\n")
        viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(2500)
            if (busy) return@launch
            if (Lib.readStatus(app)?.first == true) return@launch   // already reading in the background
            // v1.5.1 reads tables in Word and EPUB books row by row: read those books again, once
            if (prefs.getInt("textv", 1) < 2) { db.rereadText(); prefs.edit().putInt("textv", 2).apply() }
            if (lib.indexer.upToDate(Indexer.places(f))) { status = "Library up to date"; books = db.books() }
            else kotlinx.coroutines.withContext(Dispatchers.Main) { sync() }
            prepareRerank()
        }
    }

    fun sync(fresh: Boolean = false) {
        if (places.isEmpty()) return
        val f = places.joinToString("\n")
        if (busy && !fresh) return
        if (busy && localRun) return
        busy = true; status = if (fresh) "Starting over with a fresh scan…" else "Getting ready…"; startedAt = System.currentTimeMillis()
        // runs as a background service so big books keep indexing outside the app
        runCatching { androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, IndexService::class.java).putExtra("tree", f).putExtra("fresh", fresh)) }
            .onFailure {
                localRun = true
                viewModelScope.launch {
                    try { status = lib.indexer.sync(Indexer.places(f)) { status = it } }
                    catch (e: Throwable) { status = "Sync error: ${e.message}" }
                    books = db.books(); busy = false; localRun = false
                }
            }
    }

    /** Stops background reading after the current page batch; progress is kept and Sync continues it. */
    fun stopReading() {
        runCatching { app.startService(Intent(app, IndexService::class.java).setAction(IndexService.ACTION_STOP)) }
        status = "Stopping…"
    }

    /** Read a book again from the start (also gives a skipped book another chance). */
    fun reindex(b: Book) {
        if (busy) { status = "Stop the current reading first (menu → Stop)"; return }
        viewModelScope.launch(Dispatchers.IO) {
            db.reset(b.id); CrashLog.clearAllAttempts(b.uri)
            withContext(Dispatchers.Main) { books = db.books(); sync() }
        }
    }

    /** What the app read on a page, to check a book's text came out right. */
    fun pageText(b: Book, page: Int) = db.pageText(b.id, page).ifBlank { "(nothing was read on this page)" } +
        "\n\n— ${db.chunkCount(b.id)} passages indexed for this book —"

    fun pickModel(uri: Uri) {
        if (busy) return
        busy = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val name = DocumentFile.fromSingleUri(app, uri)?.name ?: "model.litertlm"
                if (!name.endsWith(".litertlm", true)) { status = "Only .litertlm model files work (e.g. Gemma 4 E2B or E4B)."; busy = false; return@launch }
                // only remove an old *copied* model; downloaded ones stay until deleted
                modelPath?.let { if (it.startsWith(app.filesDir.path)) File(it).delete() }
                val out = File(app.filesDir, name)
                val total = DocumentFile.fromSingleUri(app, uri)?.length() ?: 0L
                app.contentResolver.openInputStream(uri)!!.use { inp ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(1 shl 20); var copied = 0L; var r: Int
                        while (inp.read(buf).also { r = it } > 0) {
                            o.write(buf, 0, r); copied += r
                            if (total > 0) status = "Copying model… ${copied * 100 / total}%"
                        }
                    }
                }
                prefs.edit().putString("model", out.path).apply()
                modelPath = out.path
                busy = false
                loadModel(out.path)
            } catch (e: Throwable) { status = "Model copy failed: ${e.message}"; busy = false }
        }
    }

    /** App left: after 5 minutes in the background the model is released, so the phone stays quick. */
    fun onAppHidden() {
        appShown = false
        idleJob?.cancel()
        idleJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(5 * 60_000L)
            if (!generating && llm.ready) { llm.close(); asleep = true; modelInfo = "Resting (loads again when you open the app)" }
        }
    }
    /** App back: load the model again in the background, so it's ready before the next question. */
    fun onAppShown() {
        appShown = true; resumes = 0; resumedAt = 0
        idleJob?.cancel()
        if (asleep) { asleep = false; modelPath?.let { if (File(it).exists()) loadModel(it) } }
    }

    private fun loadModel(path: String, delayMs: Long = 0) {
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
            modelInfo = "Loading…"
            try {
                // Qwen light mode: room for the longest answer the app asks for, not the model's full limit (much less memory)
                llm.load(path, useGpu, if (isQwen(path) && qwenLight) 4096 else null)
                modelInfo = "${File(path).name} (${llm.backend})"
            }
            catch (e: Throwable) { modelInfo = "Failed to load: ${e.message}" }
        }
    }

    private fun isQwen(path: String?) = path?.let { File(it).name.contains("qwen", true) } == true
    /** Light mode is on for this answer: Qwen is the model and the switch is on. */
    val light get() = isQwen(modelPath) && qwenLight

    fun changeQwenLight(on: Boolean) {
        qwenLight = on; prefs.edit().putBoolean("qwenLight", on).apply()
        if (isQwen(modelPath) && !generating) modelPath?.let { if (File(it).exists()) loadModel(it) }
    }
    fun changeAutoRelease(on: Boolean) { autoRelease = on; prefs.edit().putBoolean("autoRelease", on).apply() }

    /** Free memory now, and what the model needs while it answers (Settings). */
    fun memoryText(): String {
        val mi = android.app.ActivityManager.MemoryInfo().also { (app.getSystemService(android.app.ActivityManager::class.java)).getMemoryInfo(it) }
        val need = when { isQwen(modelPath) -> "Qwen needs about 4.4 GB while answering"; modelPath?.contains("E4B") == true -> "Gemma E4B needs about 3.5 GB"
            modelPath != null -> "Gemma E2B needs about 2.5 GB"; else -> "" }
        return "Free memory: %.1f of %.0f GB".format(mi.availMem / 1e9, mi.totalMem / 1e9) + if (need.isNotEmpty()) " · $need" else ""
    }
    private fun freeGb(): Double = android.app.ActivityManager.MemoryInfo().also { (app.getSystemService(android.app.ActivityManager::class.java)).getMemoryInfo(it) }.availMem / 1e9

    /** The phone's battery temperature in °C (null if unknown): the heat guard of light mode. */
    private fun batteryC(): Double? = app.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1)?.takeIf { it > 0 }?.let { it / 10.0 }

    /** The app's own caches: searches, the sharper-search model. */
    private fun dropCaches() { db.forgetSearches(); Reranker.release(); System.gc() }

    /** Settings → Free up memory: the AI model and the app's caches let go; the model loads again with the next question. */
    fun freeMemory() {
        if (generating) return
        viewModelScope.launch(Dispatchers.IO) {
            loadJob?.join()
            if (llm.ready) { llm.close(); asleep = true; modelInfo = "Resting (loads again with your next question)" }
            dropCaches()
        }
    }

    /** The model let go to save memory: load it again before answering. */
    private suspend fun wake() {
        if (asleep && !llm.ready) { asleep = false; modelPath?.let { if (File(it).exists()) loadModel(it) } }
        loadJob?.join()
    }

    private fun logTiming(line: String) {
        modelPath?.let { markUsed(File(it).name) }
        timings = (listOf(line) + timings).take(10)
        prefs.edit().putString("timings", timings.joinToString("\n")).apply()
    }

    /** "Ask next" questions for an answer, on request (Qwen light mode writes none by itself). */
    fun suggestNext(m: Msg) {
        if (generating || !llm.ready) return
        val q = msgs.getOrNull(msgs.indexOf(m) - 1)?.text ?: return
        generating = true
        viewModelScope.launch(Dispatchers.IO) {
            try { m.followUps = AnswerFlow({ p, img, t, mx, on -> llm.generate(p, img, t, mx, on) }).suggest(q, m.text) } finally { generating = false }
        }
    }

    fun toggleGpu() {
        useGpu = !useGpu; prefs.edit().putBoolean("gpu", useGpu).apply()
        modelPath?.let { if (File(it).exists()) loadModel(it) }
    }

    fun scaleText(d: Float) {
        textScale = (textScale + d).coerceIn(0.8f, 1.6f); prefs.edit().putFloat("scale", textScale).apply()
    }

    fun categories() = books.map { it.category }.distinct()

    // ---------- chat history ----------

    private fun refreshLists() { chats = db.chats(); saved = db.saved(); decks = db.decks() }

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
    /** Where you are in each open quiz or flashcard session (kept while you look at a source page). */
    val quizStates = HashMap<Long, QuizState>()
    val cardSessions = HashMap<Long, CardSession>()
    fun closeStudy(id: Long) { studyOpen = null; quizStates.remove(id); cardSessions.remove(id) }
    var suggestClearer by mutableStateOf(prefs.getBoolean("suggestclearer", true)); private set
    /** Settings → Most questions per quiz (30 unless you choose more). */
    var studyMax by mutableIntStateOf(prefs.getInt("studymax", 30)); private set
    fun changeStudyMax(n: Int) { studyMax = n; prefs.edit().putInt("studymax", n).apply() }
    /** Sums the app works out itself (maintenance fluids, mg/kg and mL/kg amounts), shown above the AI's answer. */
    var calcOn by mutableStateOf(prefs.getBoolean("calc", true)); private set
    fun changeCalc(on: Boolean) { calcOn = on; prefs.edit().putBoolean("calc", on).apply() }
    /** Settings → Medical tools: off hides the medical calculators, dose sums and medical shortcuts (the app suits any course). */
    var medical by mutableStateOf(prefs.getBoolean("medical", true)); private set
    fun changeMedical(on: Boolean) { medical = on; prefs.edit().putBoolean("medical", on).apply() }
    /** Calculators tab: ⭐ favourites and recently used. */
    var calcFavs by mutableStateOf(prefs.getStringSet("calcFavs", emptySet())!!.toSet()); private set
    var calcRecent by mutableStateOf(prefs.getString("calcRecent", "")!!.split('\n').filter { it.isNotBlank() }); private set
    fun toggleCalcFav(name: String) { calcFavs = if (name in calcFavs) calcFavs - name else calcFavs + name; prefs.edit().putStringSet("calcFavs", calcFavs).apply() }
    fun usedCalc(name: String) {
        if (calcRecent.firstOrNull() == name) return
        calcRecent = (listOf(name) + calcRecent).distinct().take(8); prefs.edit().putString("calcRecent", calcRecent.joinToString("\n")).apply()
    }

    // ---------- sharper source picking (a small model reads the question with each of the best passages) ----------
    var rerankOn by mutableStateOf(prefs.getBoolean("rerank", true)); private set
    var rerankInfo by mutableStateOf(""); private set
    private val rerankDir get() = File(app.filesDir, "rerank")
    /** The sharper-search model is downloaded (offered in search results without an AI model). */
    val sharperReady get() = Reranker.present(rerankDir)
    fun changeRerank(on: Boolean) {
        rerankOn = on; prefs.edit().putBoolean("rerank", on).apply()
        if (on) prepareRerank(force = true) else rerankInfo = "Off: sources are picked by words and meaning only."
    }
    private var rerankJob: Job? = null
    /** Downloads the model once (on Wi-Fi, unless [force]: the switch was just turned on), then loads it. */
    fun prepareRerank(force: Boolean = false) {
        if (!rerankOn || rerankJob?.isActive == true) return
        rerankJob = viewModelScope.launch(Lib.background) {
            if (!Reranker.present(rerankDir)) {
                val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
                if (!force && cm?.isActiveNetworkMetered != false) { rerankInfo = "Waiting for Wi-Fi to download (about ${Reranker.SIZE_MB} MB). Or turn the switch off and on to download now."; return@launch }
                rerankInfo = "Downloading (about ${Reranker.SIZE_MB} MB)…"
                if (!Reranker.download(rerankDir, { rerankInfo = it }, { android.util.Log.w("aipdf", "rerank download", it) })) {
                    rerankInfo = "Couldn't download it (no internet?). It will try again next time."; return@launch
                }
            }
            rerankInfo = if (Reranker.get(rerankDir, 2) { android.util.Log.w("aipdf", "rerank model", it) } != null) "Ready" else "Couldn't start on this phone: sources are picked by words and meaning only."
        }
    }
    /** The sharper look for one question; null when it's off or not ready. */
    private fun rerankFor(question: String): ((List<String>) -> FloatArray?)? =
        if (!rerankOn) null else Reranker.get(rerankDir, 2)?.let { r -> { ps: List<String> -> runCatching { r.score(question, ps) }.getOrNull() } }

    // ---------- the search check: questions whose right page is known ----------
    private val checkFile get() = File(app.filesDir, "search-check.txt")
    var checkProbes by mutableStateOf(SearchKit.decode(runCatching { checkFile.readText() }.getOrNull())); private set
    fun saveProbes(ps: List<SearchKit.Probe>) { checkProbes = ps; runCatching { checkFile.writeText(SearchKit.encode(ps)) } }
    /** The sources the AI would get for a question (without the AI's extra keywords). */
    fun findSources(question: String, limit: Int = 5, opts: SearchKit.Opts = SearchKit.Opts()): List<Hit> =
        db.search(Db.expand(SearchKit.ageless(question)), emb.embed(question), null, limit, core = Db.terms(SearchKit.ageless(question)), question = question,
            rerank = if (opts.rerank) rerankFor(question) else null, opts = opts)
    fun runCheck(probes: List<SearchKit.Probe>, opts: SearchKit.Opts = SearchKit.Opts()): List<SearchKit.ProbeResult> =
        SearchKit.check(probes) { q -> findSources(q, 5, opts).map { Triple(it.book, it.page, it.printed) } }
    fun changeSuggestClearer(on: Boolean) { suggestClearer = on; prefs.edit().putBoolean("suggestclearer", on).apply() }
    fun refreshDecks() = viewModelScope.launch(Dispatchers.IO) { decks = db.decks() }
    fun studyItems(deckId: Long) = db.studyItems(deckId)
    fun saveStudyItem(it: StudyItem) = viewModelScope.launch(Dispatchers.IO) { db.saveItem(it); decks = db.decks(); studyTick++ }
    fun deleteStudyItem(id: Long) = viewModelScope.launch(Dispatchers.IO) { db.deleteItem(id); decks = db.decks(); studyTick++ }
    fun deleteDeck(id: Long) = viewModelScope.launch(Dispatchers.IO) { db.deleteDeck(id); decks = db.decks() }
    fun clearStudyStatus() { studyStatus = null }
    fun exportDeck(d: Deck, out: Uri, pdf: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        val ok = runCatching {
            val items = db.studyItems(d.id)
            if (pdf) StudyMaker.pdf(app, out, d.name, items)
            else app.contentResolver.openOutputStream(out)!!.use { it.write(StudyMaker.anki(items).toByteArray()) }
        }.isSuccess
        withContext(Dispatchers.Main) { Toast.makeText(app, if (ok) "Saved" else "Couldn't save the file", Toast.LENGTH_SHORT).show() }
    }

    /**
     * The AI writes questions or cards part by part (a chapter is spread over the requested number), and only the
     * ones whose answer is found in that part's text are kept. The deck opens as soon as it starts.
     */
    fun makeStudy(r: StudyReq, onReply: ((String) -> Unit)? = null) {
        if (generating) return
        generating = true
        CrashLog.crumb("making ${r.kind}: ${r.title}")
        genJob = viewModelScope.launch(Dispatchers.IO) {
            var deckId = 0L; var made = 0; var written = 0
            // a big set takes long: keep the phone from sleeping until it's done (screen may turn off)
            val wake = if (r.count > 30) runCatching {
                (app.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "aipdf:study").apply { acquire(3 * 60 * 60 * 1000L) }
            }.getOrNull() else null
            val noun = if (r.kind == "cards") "cards" else "questions"
            try {
                loadJob?.let { if (it.isActive) { studyStatus = "Getting the AI model ready…"; it.join() } }
                if (!llm.ready) { studyStatus = "Load an AI model first: Settings → AI model."; onReply?.invoke(studyStatus!!); return@launch }
                studyStatus = "Reading the pages…"
                val pages: List<Triple<Long, Int, String>> = if (r.topic != null) {
                    db.search(Db.expand(r.topic), emb.embed(r.topic), shelves, 12, core = Db.terms(r.topic), only = chosenBooks.ifEmpty { null },
                        question = r.topic, rerank = rerankFor(r.topic))
                        .map { Triple(it.fileId, it.page, it.text) }
                } else (r.from..r.to).map { p -> Triple(r.fileId, p, db.pageText(r.fileId, p)) }
                val parts = StudyMaker.parts(pages) { it.replace(Db.LABEL, "") }
                if (parts.isEmpty()) {
                    studyStatus = if (r.topic != null) "Nothing about \"${r.topic}\" was found in your books." else "These pages haven't been read into the app yet."
                    onReply?.invoke(studyStatus!!); return@launch
                }
                val use = StudyMaker.spread(parts, r.count)
                val per = kotlin.math.ceil(r.count / use.size.toDouble()).toInt().coerceIn(1, if (r.count > 30) 8 else 5)
                deckId = db.addDeck(r.title, r.kind, pages.first().first, r.from, r.to)
                studyMaking = deckId; decks = db.decks()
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
                        llm.generate(StudyMaker.prompt(r, want - got, part.text, fronts), temp = if (attempt == 0) 0.35 else 0.55,
                            maxChars = (want - got) * 700 + 300) { out = it }
                        StudyMaker.parse(r, out).also { written += it.size }.filter { StudyMaker.supported(it, part.text) }
                            .filter { c -> fronts.none { f -> StudyMaker.similar(f, c.front) } }.take(want - got).forEach { c ->
                                val (f, p) = StudyMaker.pageOf(c, part)
                                db.saveItem(c.copy(deckId = deckId, fileId = f, page = p))
                                fronts += c.front; got++; made++
                                studyTick++
                            }
                    }
                }
                if (made == 0) {
                    db.deleteDeck(deckId); studyOpen = null
                    studyStatus = if (written == 0) "The AI's replies weren't in the form the app reads, so no $noun were made. Try again, or the E4B model."
                        else "The AI wrote $written $noun, but none could be matched to the words on these pages, so none were kept. Try other pages, or the E4B model."
                } else studyStatus = if (made < r.count) "Made $made of ${r.count} $noun (the rest couldn't be checked against the book)." else null
            } catch (e: CancellationException) {
                studyStatus = if (made > 0) "Stopped: $made $noun kept." else null
                if (made == 0 && deckId != 0L) { db.deleteDeck(deckId); studyOpen = null }
            } catch (e: Throwable) {
                studyStatus = "Stopped: ${e.message}"
            } finally {
                runCatching { wake?.release() }
                decks = runCatching { db.decks() }.getOrDefault(decks)
                studyMaking = null; generating = false; studyTick++
                CrashLog.crumb(null)
            }
        }
    }

    fun newChat() { if (!generating) { msgs.clear(); chatId = null } }

    fun openChat(id: Long) {
        if (generating) return
        viewModelScope.launch(Dispatchers.IO) {
            val sv = db.saved()
            val list = db.loadMsgs(id).map { m ->
                Msg(m.user, m.text, m.compare).also { x ->
                    x.sources = m.sources; x.terms = m.terms; x.figure = m.figure
                    if (!m.user) x.savedId = sv.firstOrNull { it.answer == m.text }?.id
                }
            }
            withContext(Dispatchers.Main) { msgs.clear(); msgs.addAll(list); chatId = id }
        }
    }

    fun deleteChat(id: Long) {
        if (generating && chatId == id) return
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteChat(id)
            if (chatId == id) withContext(Dispatchers.Main) { msgs.clear(); chatId = null }
            refreshLists()
        }
    }

    // ---------- saved answers ----------
    fun toggleSave(m: Msg) {
        val q = msgs.getOrNull(msgs.indexOf(m) - 1)?.takeIf { it.user }?.text ?: ""
        viewModelScope.launch(Dispatchers.IO) {
            val id = m.savedId
            if (id != null) { db.deleteSaved(id); m.savedId = null }
            else m.savedId = db.addSaved(q, m.text, m.sources, m.figure)
            refreshLists()
        }
    }

    fun deleteSaved(id: Long) {
        msgs.filter { it.savedId == id }.forEach { it.savedId = null }
        viewModelScope.launch(Dispatchers.IO) { db.deleteSaved(id); refreshLists() }
    }

    fun asText(q: String, a: String, sources: List<Hit>) = buildString {
        if (q.isNotBlank()) append("Q: $q\n\n")
        append(Markdown.plain(a).trim())
        if (sources.isNotEmpty()) append("\n\nSources: " + sources.mapIndexed { i, h -> "[${i + 1}] ${h.book}, ${Formats.unit(h.kind)} ${h.page}" }.joinToString("; "))
    }

    /** The whole chat as text: every question with its answer and sources. */
    fun chatAsText(): String {
        val l = msgs.toList()
        return l.mapIndexedNotNull { i, m -> if (m.user || m.text.isBlank()) null else asText(l.getOrNull(i - 1)?.takeIf { it.user }?.text ?: "", m.text, m.sources) }
            .joinToString("\n\n----------\n\n")
    }

    fun exportSaved(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val md = "# AI-PDF notes\n\n" + saved.joinToString("\n\n---\n\n") { s ->
                "## ${s.question.ifBlank { "Answer" }}\n\n${s.answer.trim()}\n\n" +
                    s.sources.mapIndexed { i, h -> "- [${i + 1}] ${h.book}, ${Formats.unit(h.kind)} ${h.page}" }.joinToString("\n")
            }
            val ok = runCatching { app.contentResolver.openOutputStream(uri)!!.use { it.write(md.toByteArray()) } }.isSuccess
            withContext(Dispatchers.Main) { Toast.makeText(app, if (ok) "Notes exported" else "Couldn't save the file", Toast.LENGTH_SHORT).show() }
        }
    }


    var style by mutableStateOf(prefs.getString("style", "detailed") ?: "detailed"); private set
    fun setAnswerStyle(v: String) { style = v; prefs.edit().putString("style", v).apply() }
    private var genJob: Job? = null

    fun stop() { genJob?.cancel() }

    fun ask(q: String) {
        if (q.isBlank() || generating) return
        val question = q.trim()
        val compare = compareMode
        val st = style
        // previous exchange, for follow-up questions like "what about in children?"
        val prevQ = msgs.lastOrNull { it.user }?.text
        // the question before, itself joined to the one before it when it was a short follow-up (for "the weight is 70kg")
        val prevCase = AnswerKit.before(question, msgs.filter { it.user }.map { it.text }, wanted = msgs.lastOrNull { !it.user }?.text?.contains(AnswerKit.ASKED) == true)
        // (search results without an AI model aren't an answer to build on)
        val prevA = msgs.lastOrNull { !it.user }?.text?.takeIf { llm.ready && it.isNotBlank() && !ResultKit.isResults(it) }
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
        val reply = Msg(false, "", compare).also { it.done = false; it.status = "Searching your library…"; msgs += it }
        generating = true
        CrashLog.crumb(if (compare) "comparing books for: $question" else "answering ($st): $question")
        genJob = viewModelScope.launch(Dispatchers.IO) {
            // the model may still be loading (app just opened), or was let go to save memory: wait for it
            idleJob?.cancel()
            if ((loadJob?.isActive == true) || (asleep && !llm.ready)) { reply.status = "Getting the AI model ready…"; wake() }
            val t0 = System.currentTimeMillis()
            val lite = light
            // light mode: a hot phone gets a shorter answer from fewer passages; low memory frees the app's caches first
            val hot = if (lite) batteryC()?.takeIf { it >= 40.0 } else null
            if (lite && freeGb() < 1.0) dropCaches()
            try {
                // fix typos ("hyponatr3mia" → "hyponatremia") using the words in your books
                val fixes = runCatching { db.spellFix(Db.terms(question)) }.getOrDefault(emptyMap())
                // what was typed, for weights and doses (spelling fixes never touch numbers, but sums use the original anyway)
                val typed = question
                val question = Db.applyFixes(question, fixes)
                val rq = AnswerKit.search(question, prevCase, prevQ, few = Db.terms(question).size < 4)
                // widen the search: built-in synonyms, plus the AI's own keywords when a model is loaded
                if (llm.ready) reply.status = "Finding related terms…"
                // the AI's extra words, minus everyday ones ("household", "years old") it may add
                // (light mode skips this AI pass: the built-in synonyms still widen the search)
                val aiWords = if (llm.ready && !lite) runCatching { SearchKit.keepKeywords(llm.keywords(rq), rq) }.getOrDefault("") else ""
                reply.status = "Searching your library…"
                // ages become age groups ("5 years old" → child): "years" and "old" are on almost every page
                val srq = SearchKit.ageless(rq)
                val sq = Db.expand(srq) + " " + aiWords
                reply.terms = Db.terms(srq + " " + aiWords)
                val qv = emb.embed(rq)
                // keep the whole request well inside the model's memory (too long can crash the AI engine)
                // the last answer closed the app (AI engine crash): answer this one in safe mode (less text, no picture)
                val safe = prefs.getBoolean("answer_crash", false)
                prefs.edit().putBoolean("answer_crash", true).commit()
                // Settings → Passages per answer; the total text stays about the same, so more passages are shorter
                val n = if (safe || hot != null) 3 else if (lite) minOf(passages, 4) else passages
                val picked = chosenBooks.ifEmpty { null }
                val inShelves = shelves
                val max = if (compare) 800 else if (lite) 700 else (5400 / n).coerceIn(450, 900)
                // two-part questions ("treatment ... and its dose") are searched part by part, then merged
                val parts = question.split(Regex("(?i)\\s+(?:and|&|as well as|plus)\\s+(?:its |their |the |what |how )?"), limit = 2)
                    .map { it.trim() }.filter { Db.terms(it).isNotEmpty() }
                val split = !compare && rq.startsWith(question) && parts.size == 2 && (Db.terms(parts[1]) - Db.terms(parts[0]).toSet()).isNotEmpty()
                // the passages for the AI, and the next best ones in reserve (used when one of them doesn't help)
                val spare = if (compare) 0 else 4
                val found = try {
                    if (compare) db.search(sq, qv, inShelves, 40, only = picked, question = rq, opts = SearchKit.Opts(focus = false)).distinctBy { it.fileId }.take(4)
                    else if (split) {
                        // "What are the symptoms and treatment?" after another question: both parts are about its subject
                        val lead = prevCase?.takeIf { AnswerKit.open(question) }?.let { " $it" } ?: ""
                        val q1 = parts[0] + lead; val q2 = parts[1] + " " + parts[0] + lead
                        val a = db.search(Db.expand(q1) + " " + aiWords, emb.embed(q1), inShelves, n + spare / 2, core = Db.terms(SearchKit.focus(parts[0], q1)), only = picked,
                            question = q1, rerank = rerankFor(q1))
                        val b = db.search(Db.expand(q2) + " " + aiWords, emb.embed(q2), inShelves, n + spare / 2, core = Db.terms(SearchKit.focus(parts[1] + " " + parts[0], q2)), only = picked,
                            question = parts[1] + lead, rerank = rerankFor(parts[1] + lead))
                        (0 until n + spare).flatMap { listOfNotNull(a.getOrNull(it), b.getOrNull(it)) }.distinctBy { it.fileId to it.page }.take(n + spare)
                    }
                    else db.search(sq, qv, inShelves, n + spare, core = Db.terms(SearchKit.ageless(SearchKit.focus(question, rq))), only = picked, question = rq, rerank = rerankFor(rq))
                } catch (e: Exception) { reply.text = "Search error: ${e.message}"; return@launch }
                var hits = found.take(n)
                var reserve = found.drop(n)
                // relevance gate: if no passage contains any search word (question + synonyms), don't let the AI guess
                val own = Db.terms(Db.expand(srq) + " " + aiWords)
                if (own.isNotEmpty() && hits.none { h -> own.any { t -> Regex("\\b${Regex.escape(t.take(maxOf(4, t.length - 2)))}", RegexOption.IGNORE_CASE).containsMatchIn(h.text) } })
                    hits = emptyList()
                // no AI model: the results are the answer, so look wider (up to 30 passages across books; filters narrow them later)
                if (!llm.ready && !compare && hits.isNotEmpty()) {
                    reply.status = "Reading the pages…"
                    val wide = runCatching { db.search(sq, qv, inShelves, 30, core = Db.terms(SearchKit.ageless(SearchKit.focus(question, rq))), only = picked, question = rq,
                        rerank = rerankFor(rq), opts = SearchKit.Opts(focus = false)) }.getOrDefault(hits)
                    hits = withTables(wide.take(8)) + wide.drop(8)
                }
                // "discuss / explain / overview" questions: also read the rest of the best section (next page)
                val discuss = Regex("(?i)^\\s*(discuss|explain|describe|overview|summari[sz]e|tell me about|what (is|are)|approach to|management of|how (do|to) (manage|treat))\\b").containsMatchIn(question)
                // tables on PDF pages, row by row; the best passages with the rest of their section from the pages around them
                if (!compare && hits.isNotEmpty() && llm.ready) {
                    reply.status = "Reading the pages…"
                    hits = withTables(hits).mapIndexed { i, h ->
                        if (i >= 3) h
                        else if (i == 0 && discuss) runCatching { db.pageText(h.fileId, h.page + 1) }.getOrDefault("").let { next -> if (next.isBlank()) h else h.copy(text = h.text + "\n" + next.take(1500)) }
                        else runCatching { h.copy(text = SearchKit.widen(h.text, if (h.page > 1) db.pageText(h.fileId, h.page - 1) else null, db.pageText(h.fileId, h.page + 1))) }.getOrDefault(h)
                    }
                    reserve = withTables(reserve)
                }
                // different editions of the same book: keep only the newest if that's the setting
                val ed = hits.map { it.fileId }.distinct().mapNotNull { id -> books.firstOrNull { it.id == id } }
                    .groupBy { Db.family(it.file) }.filterKeys { it != null }
                    .filterValues { l -> l.mapNotNull { Db.edition(it.file) }.distinct().size >= 2 }
                var editionNote = ""
                if (ed.isNotEmpty()) {
                    if (preferNewest) {
                        val older = ed.values.flatMap { l -> val top = l.maxOf { Db.edition(it.file) ?: 0 }; l.filter { (Db.edition(it.file) ?: 0) < top } }.map { it.id }.toSet()
                        hits = hits.filter { it.fileId !in older }
                        reserve = reserve.filter { it.fileId !in older }
                        editionNote = "_Older editions were left out (Settings → Prefer the newest edition)._"
                    } else editionNote = "_Sources include different editions (" + ed.values.flatten().joinToString(", ") { it.name.take(40) } +
                        "). Doses and guidelines can differ, so check against the newest._"
                }
                reply.sources = hits
                // figures in chat: show the chart/table/flowchart page; Gemma 4 also reads the picture
                var figFile: java.io.File? = null
                if (!compare && hits.isNotEmpty()) {
                    // a chart, table or flowchart page; else a badly read scanned page with numbers, so the AI reads its picture
                    val fi = if (safe) -1 else Figures.pick(question, hits).takeIf { it >= 0 }
                        ?: if (llm.vision) hits.indexOfFirst { it.kind == "pdf" && it.text.any(Char::isDigit) && AnswerKit.damaged(it.text) } else -1
                    if (fi >= 0) { figFile = Figures.file(app, hits[fi]); reply.figure = if (figFile != null) fi else -1 }
                }
                val seeFig = llm.vision && figFile != null
                when {
                    hits.isEmpty() -> reply.text = "Not found in your library. Try other words or a key term from the book."
                    !llm.ready -> reply.text = if (compare) "No AI model loaded. Here is what each book says:"
                        else ResultKit.markdown(ResultKit.group(question, reply.terms, resultsIn(hits)), reply.terms, Formats::unit)
                    else -> {
                        // keep the whole request inside the model's memory: a page picture takes room too
                        val cap = if (safe) 2600 else if (lite) 3200 else if (seeFig) 3800 else 5400
                        val flow = AnswerFlow(
                            gen = { p, img, t, mx, on -> llm.generate(p, img, t, mx, on) },
                            score = rerankFor(rq)?.let { r -> { _: String, ps: List<String> -> r(ps) } },
                            more = { s -> db.search(Db.expand(s), emb.embed(s), inShelves, 3, core = Db.terms(s), only = picked, question = s).let(::withTables).map(::src) },
                        )
                        val used = flow.write(Ask(AnswerKit.followUp(question, prevCase), AnswerKit.followUp(typed, prevCase), prevQ, prevA,
                            if (hot != null && st != "careful") "quick" else st, freedom, compare, max, if (discuss && !safe && !lite) max * 2 else max, cap,
                            if (seeFig) figFile?.path else null, calcOn && medical, light = lite, medical = medical), hits.map(::src), reserve.map(::src), reply)
                        if (hot != null) reply.text += "\n\n_The phone is warm (${hot.toInt()} °C), so this answer is shorter and uses fewer pages (Qwen light mode)._"
                        hits = used.mapNotNull { it.ref as? Hit }
                    }
                }
                if (compare && hits.map { it.fileId }.distinct().size == 1) reply.text += "\n\n_(Only one book in your library covers this.)_"
                if (editionNote.isNotEmpty() && hits.isNotEmpty()) reply.text += "\n\n" + editionNote
                // books that can't be searched yet: say so, so a thin answer isn't mistaken for "not in my books"
                runCatching {
                    val shelf = db.books().filter { if (picked != null) it.id in picked else inShelves.isEmpty() || it.category in inShelves }
                    val waiting = shelf.count { !it.done }; val failed = shelf.count { it.done && it.pages == -1 }
                    if (waiting + failed > 0) reply.text += "\n\n_⚠️ " + listOfNotNull(
                        if (waiting > 0) "$waiting book${if (waiting > 1) "s are" else " is"} " + (if (busy) "still being read (progress is at the top)" else "not read yet (tap Continue at the top)") else null,
                        if (failed > 0) "$failed couldn't be read" else null).joinToString(" and ") +
                        ", so this answer may be incomplete._"
                }
                if (safe && reply.text.isNotBlank()) reply.text += "\n\n_Answered in safe mode (fewer passages, no page picture) because the last answer closed the app" +
                    (if (isQwen(modelPath)) ": Qwen most likely ran out of memory. Qwen light mode, fewer passages or Gemma use less._" else "._")
                if (fixes.isNotEmpty()) reply.text = "_Showing results for “${fixes.values.joinToString("”, “")}”._\n\n" + reply.text
            } catch (e: CancellationException) {
                reply.text = reply.text.trimEnd() + if (reply.text.isBlank()) "_(stopped)_" else "\n\n_(stopped)_"
            } catch (e: Throwable) {
                reply.text = "Model error: ${e.message}"
            } finally {
                withContext(NonCancellable) {
                    // reached the end without the app closing: next answer runs normally
                    prefs.edit().putBoolean("answer_crash", false).apply()
                    reply.status = ""
                    // keep the chat in history
                    runCatching {
                        val cid = chatId ?: db.newChat(question.take(80)).also { chatId = it }
                        db.addMsg(cid, StoredMsg(true, question, emptyList(), emptyList(), false))
                        db.addMsg(cid, StoredMsg(false, reply.text, reply.sources, reply.terms, compare, reply.figure))
                        chats = db.chats()
                    }
                    reply.done = true
                    generating = false
                    CrashLog.crumb(null)
                    // Settings → Recent answers: how long it took, with which model, and the memory and heat at the end
                    if (llm.ready && reply.text.isNotBlank()) runCatching {
                        val secs = (System.currentTimeMillis() - t0) / 1000
                        logTiming("${secs}s · ${modelPath?.let { File(it).name.substringBefore('.').replace("-it", "") } ?: "-"}${if (lite) " (light)" else ""} · " +
                            "%.1f GB free".format(freeGb()) + (batteryC()?.let { " · ${it.toInt()} °C" } ?: "") + " · " + question.take(40))
                    }
                    // Settings → Release the AI model when not in use
                    if (autoRelease) {
                        idleJob?.cancel()
                        idleJob = viewModelScope.launch(Dispatchers.IO) {
                            kotlinx.coroutines.delay(3 * 60_000L)
                            if (!generating && llm.ready) { llm.close(); asleep = true; modelInfo = "Resting (loads again with your next question)"; dropCaches() }
                        }
                    }
                }
            }
        }
    }

    /** A passage for the AI (the shared answer code keeps the Hit to hand back). */
    /** Passages for the search results view (with each book's folder). */
    fun resultsIn(hits: List<Hit>) = hits.mapIndexed { i, h -> ResultKit.In(h.fileId, h.book, books.firstOrNull { it.id == h.fileId }?.category ?: "", h.kind, h.page, h.text, i) }

    private fun src(h: Hit) = Src(h.book, Formats.unit(h.kind), h.page, h.text, AnswerKit.pediatric(h.book), h)

    /** PDF pages' tables written row by row (PdfTables), each book opened once; a page stays as it is if that fails. */
    private fun withTables(hs: List<Hit>): List<Hit> {
        if (!Pdfium.ok || hs.none { it.kind == "pdf" }) return hs
        val done = HashMap<Pair<Long, Int>, String?>()
        hs.filter { it.kind == "pdf" }.groupBy { it.fileId }.forEach { (_, l) ->
            runCatching {
                Pdfium.Doc(app, android.net.Uri.parse(l[0].uri)).use { d ->
                    l.forEach { h ->
                        done[h.fileId to h.page] = runCatching {
                            val pc = d.chars(h.page - 1)
                            PdfTables.forPassage(h.text, d.text(h.page - 1), (0 until pc.size).filter { pc.has(it) }.map { i -> PdfTables.Glyph(pc.text[i], pc.left(i), pc.top(i), pc.right(i), pc.bottom(i)) })
                        }.getOrNull()
                    }
                }
            }
        }
        return hs.map { h -> done[h.fileId to h.page]?.let { h.copy(text = it) } ?: h }
    }

    override fun onCleared() { llm.close() }
}
