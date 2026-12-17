package com.makitian.aipdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Scans the library folder (and subfolders) and indexes new/changed books. */
class Indexer(private val ctx: Context, private val db: Db, private val emb: Embedder) {

    /** Set to stop reading at the next page batch (Stop button / a fresh Sync). */
    @Volatile var stop = false
    private fun checkStop() { if (stop) throw CancellationException("Stopped") }

    class Entry(val uri: Uri, val name: String, val cat: String, val kind: String, val size: Long, val modified: Long)

    /** Fast folder scan: one query per folder (DocumentFile asks again for every file's size and date). */
    private fun scanFolder(tree: Uri, progress: (String) -> Unit): List<Entry> {
        val found = ArrayList<Entry>()
        val cr = ctx.contentResolver
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        fun walk(docId: String, path: String, depth: Int) {
            if (depth > 12) return
            progress("Scanning ${path.ifEmpty { "library" }}…")
            cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) walk(id, if (path.isEmpty()) name else "$path/$name", depth + 1)
                    else Formats.kindOf(name)?.let { k ->
                        found += Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, path.ifEmpty { "General" }, k,
                            if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
                    }
                }
            }
        }
        val ok = runCatching { walk(DocumentsContract.getTreeDocumentId(tree), "", 0) }.isSuccess
        if (ok) return found
        // older way, if the folder's app doesn't answer the fast query
        found.clear()
        fun walkSlow(dir: DocumentFile, path: String) {
            for (f in dir.listFiles()) {
                val name = f.name ?: continue
                if (f.isDirectory) walkSlow(f, if (path.isEmpty()) name else "$path/$name")
                else Formats.kindOf(name)?.let { k -> found += Entry(f.uri, name, path.ifEmpty { "General" }, k, f.length(), f.lastModified()) }
            }
        }
        DocumentFile.fromTreeUri(ctx, tree)?.let { walkSlow(it, "") }
        return found
    }

    /** One book added on its own (Add files): loose, unless you or its subject put it in a folder. */
    private fun scanFile(uri: Uri): List<Entry> {
        val f = DocumentFile.fromSingleUri(ctx, uri) ?: return emptyList()
        val name = f.name ?: return emptyList()
        return Formats.kindOf(name)?.let { k -> listOf(Entry(uri, name, SubjectKit.LOOSE, k, f.length(), f.lastModified())) } ?: emptyList()
    }

    /** [entries]: the books in all your places, each once. [closed]: places that can't be opened now (card taken out, access removed). */
    class Scan(val entries: List<Entry>, val closed: List<Uri>) {
        /** A book from a place that can't be opened is kept: it isn't gone. */
        fun keeps(uri: String) = closed.any { uri == it.toString() || uri.startsWith("$it/document/") }
        val note get() = if (closed.isEmpty()) "" else ". Couldn't open " + closed.joinToString(", ") { placeName(it.toString()) } + " (its books are kept)"
    }

    /** The books in every place: folders with their subfolders, and single files. A book in two overlapping folders counts once. */
    fun scan(places: List<Uri>, progress: (String) -> Unit): Scan {
        val seen = HashSet<String>(); val closed = ArrayList<Uri>()
        val entries = places.flatMap { p ->
            val folder = DocumentsContract.isTreeUri(p)
            val open = runCatching { (if (folder) DocumentFile.fromTreeUri(ctx, p) else DocumentFile.fromSingleUri(ctx, p))?.exists() == true }.getOrDefault(false)
            val list = if (open) runCatching { if (folder) scanFolder(p, progress) else scanFile(p) }.getOrNull() else null
            if (list == null) closed += p
            list.orEmpty().filter { e -> seen.add(e.uri.authority + "/" + runCatching { DocumentsContract.getDocumentId(e.uri) }.getOrDefault(e.uri.toString())) }
        }
        return Scan(entries, closed)
    }

    // ---- where the time goes ----
    private val spent = LinkedHashMap<String, Long>()
    private var pagesRead = 0
    private inline fun <T> timed(what: String, f: () -> T): T {
        val t = System.nanoTime()
        try { return f() } finally { spent[what] = (spent[what] ?: 0L) + System.nanoTime() - t }
    }
    private fun keepTimes(start: Long) { if (pagesRead > 0) runCatching { Lib.timesFile(ctx).writeText(times(pagesRead, System.nanoTime() - start, spent)) } }

    /**
     * Books already read that are now found at another address keep their text, notes and highlights: a folder added again
     * from one level higher, or a file moved to another of your folders, isn't read again.
     */
    private fun follow(all: Scan) {
        val here = all.entries.associateBy { it.uri.toString() }
        val states = db.fileStates()
        val gone = db.books().filter { it.uri !in here && !all.keeps(it.uri) }
        if (gone.isEmpty()) return
        fun place(u: Uri) = u.authority + "/" + runCatching { DocumentsContract.getDocumentId(u) }.getOrDefault(u.toString())
        val fresh = all.entries.filter { it.uri.toString() !in states }.toMutableList()
        for (b in gone) {
            val size = states[b.uri]?.second ?: continue
            val old = place(Uri.parse(b.uri))
            val e = fresh.firstOrNull { it.size == size && place(it.uri) == old }
                ?: fresh.firstOrNull { it.size == size && size >= 100_000 && it.name.substringBeforeLast('.') == b.file } ?: continue
            fresh -= e
            db.moved(b.id, e.uri.toString(), e.modified)
        }
    }

    /** Joins words cut at line ends in books read by an earlier version. Last of all: new books don't wait for it. */
    private fun mendOld(progress: (String) -> Unit) {
        val cut = db.needMending()
        cut.forEachIndexed { i, id -> checkStop(); progress("Repairing words split by the PDF: book ${i + 1} of ${cut.size}"); db.mend(id) }
    }

    /** Works out the subject of books that have been read but not sorted yet (from the text already kept; nothing is read again). */
    private fun sortNew(progress: ((String) -> Unit)? = null) {
        val todo = db.needSubject()
        todo.forEachIndexed { i, (id, name) ->
            checkStop(); progress?.invoke("Sorting your books by subject: ${i + 1} of ${todo.size}")
            db.setSubject(id, runCatching { SubjectKit.guess(name, db.sample(id)) }.getOrDefault(""))
        }
    }

    /**
     * True when nothing needs reading: the folder holds exactly the books already read, unchanged, and every passage
     * can already be searched by meaning. Checked when the app opens, so it doesn't start the reader for nothing.
     */
    fun upToDate(places: List<Uri>): Boolean = runCatching {
        val all = scan(places) {}; val found = all.entries
        val known = db.fileStates().filterKeys { !all.keeps(it) }
        found.size == known.size && found.all { e -> known[e.uri.toString()]?.let { (mod, size, done) -> done && mod == e.modified && size == e.size } == true } &&
            db.countMissingVecs() == 0 && db.needLabels().isEmpty() && db.needOffset().isEmpty() && db.needSubject().isEmpty() && db.needMending().isEmpty()
    }.getOrDefault(false)

    /** Reads new and changed books from all your [places]. Returns what to show at the end. */
    suspend fun sync(places: List<Uri>, progress: (String) -> Unit): String = one.withLock { read(places, progress) }
    /** One reading at a time: a new one waits until the one that was told to stop has finished its pages. */
    private val one = Mutex()
    private suspend fun read(places: List<Uri>, progress: (String) -> Unit): String = withContext(Lib.background) {
        stop = false
        val start = System.nanoTime(); spent.clear(); pagesRead = 0
        try { readAll(places, progress) } finally { keepTimes(start); emb.rest() }
    }
    private fun readAll(places: List<Uri>, progress: (String) -> Unit): String {
        val all = timed("looking for books") { scan(places, progress) }; val found = all.entries
        db.findRows()
        follow(all)
        val removed = db.removeMissing(found.map { it.uri.toString() }.toSet() + db.fileStates().keys.filter { all.keeps(it) })
        db.dedupe()
        // once: learn abbreviations and index entries from books read before (from the text already kept)
        runCatching { progress("Learning abbreviations from your books…"); db.learnAll { stop } }
        // books read by an earlier version get their subject now
        sortNew(progress)
        // small books first, so new books are ready quickly instead of waiting behind a 4,000-page textbook
        val queue = found.sortedBy { it.size }
        queue.forEachIndexed { i, e ->
            checkStop()
            val name = e.name.substringBeforeLast('.')
            val (id, from) = db.upsert(e.uri.toString(), name, e.cat, e.modified, e.size, e.kind) ?: return@forEachIndexed
            // removed from the folder while reading the list: forget it
            if (DocumentFile.fromSingleUri(ctx, e.uri)?.exists() != true) { db.removeMissing(setOf(), only = e.uri.toString()); return@forEachIndexed }
            // the same file twice (e.g. "Guidelines (1).pdf"): read it once
            db.sameFileAs(id, e.size)?.let { orig -> db.markDuplicate(id, orig); return@forEachIndexed }
            val label = "Indexing ${i + 1}/${queue.size}: $name"
            val key = e.uri.toString()
            // a book that crashed twice is skipped (big PDFs skip only the bad pages, see indexFile)
            val tries = if (e.kind == "pdf") 0 else CrashLog.attempts(key)
            if (tries >= 2) { progress("Skipped $name: it closed the app while reading"); db.markFailed(id, "The app closed twice while reading it (stopped at page ${maxOf(from - 1, 0)})."); return@forEachIndexed }
            if (e.kind != "pdf") CrashLog.startAttempt(key)
            CrashLog.crumb("reading \"$name\"")
            try { if (e.kind == "pdf") indexFile(id, e.uri, label, progress, from = from) else indexText(id, e.uri, e.kind, label, progress) }
            catch (c: CancellationException) { closeOcr(); CrashLog.crumb(null); throw c }
            catch (x: Throwable) {
                val why = if (x is OutOfMemoryError) "The phone ran out of memory while reading it." else "${x.javaClass.simpleName}: ${x.message}"
                progress("Couldn't read $name: $why"); db.markFailed(id, why)
            }
            CrashLog.clearAttempts(key); CrashLog.crumb(null)
            timed("repairing words and sorting") { if (e.kind == "pdf") db.mend(id); sortNew() }
            // this book is searchable by meaning right away, not only after the whole library is read
            runCatching { embedMissing(progress) }
        }
        // section labels for books read before labels existed (quick: no re-reading)
        db.needLabels().forEach { (id, uri) ->
            checkStop()
            // if reading the bookmarks ever closed the app, don't try that book again
            val k = "$uri@label"
            if (CrashLog.attempts(k) == 0) { CrashLog.startAttempt(k); runCatching { relabel(id, Uri.parse(uri), progress) } }
            CrashLog.clearAttempts(k)
            db.setLabeled(id)
        }
        // meaning vectors for anything still missing one (also upgrades older libraries)
        embedMissing(progress)
        mendOld(progress)
        // printed page numbers for books read by earlier versions
        db.needOffset().forEach { runCatching { db.computeOffset(it) } }
        // give back space after books were removed
        if (removed > 0) runCatching { progress("Tidying the search index…"); db.compact() }
        sortNew()
        return "Library up to date" + all.note
    }

    /** Prepares search by meaning for passages that don't have it yet. */
    private fun embedMissing(progress: (String) -> Unit): Unit = timed<Unit>("search by meaning") {
        val total = db.countMissingVecs()
        if (total == 0) return@timed
        var done = 0; var last = 0L
        val start = System.currentTimeMillis()
        progress("Preparing search by meaning: ${"%,d".format(total)} passages left")
        while (true) {
            checkStop()
            val batch = db.missingVecs(256, last)
            if (batch.isEmpty()) break
            last = batch.last().first
            // failed ones are stored empty so they aren't retried forever
            val v = emb.embedAll(batch.map { it.third })
            db.addVecs(batch.mapIndexed { i, (id, fid, _) -> Triple(id, fid, v[i] ?: FloatArray(0)) })
            done += batch.size
            // counts down, with a time estimate, and picks up where it stopped next time
            val left = (total - done).coerceAtLeast(0)
            val mins = ((System.currentTimeMillis() - start) / done.toDouble() * left / 60_000).toInt()
            progress("Preparing search by meaning: ${"%,d".format(left)} left" + if (mins >= 1) " (about $mins min)" else " (under a minute)")
        }
    }

    /** Adds chapter/section labels from the bookmarks to a book read by an older version. */
    private fun relabel(id: Long, uri: Uri, progress: (String) -> Unit) {
        if (!Pdfium.ok) return
        val labels = Pdfium.Doc(ctx, uri).use { d -> Pdfium.labels(d.outline(), d.pages) }
        if (labels.all { it == null }) return
        progress("Adding chapter labels…")
        db.applyLabels(id, labels)
    }

    // ---------- PDF text ----------

    /** Text of a PDF, page range by page range. */
    private interface Pages : AutoCloseable {
        val n: Int
        val engine: String
        fun text(from: Int, to: Int): List<String>
        fun reset() {}
    }

    /** PDFium bundled with the app: native, reads two-column pages column by column. */
    private class PdfiumPages(ctx: Context, uri: Uri) : Pages {
        val doc = Pdfium.Doc(ctx, uri)
        override val n = doc.pages
        override val engine = "PDFium"
        override fun text(from: Int, to: Int) = (from..to).map { doc.text(it - 1) }
        override fun close() = doc.close()
    }

    /**
     * Android's own PDF engine (Android 15+). It returns lines across the whole page width,
     * so two-column pages are put back into column order using each line's position.
     */
    @androidx.annotation.RequiresApi(35)
    private class NativePages(ctx: Context, uri: Uri) : Pages {
        private val fd = Files.detached(ctx, uri)
        private val r = try { PdfRenderer(fd) } catch (e: Throwable) { fd.close(); throw e }
        override val n = r.pageCount
        override val engine = "Android"
        override fun text(from: Int, to: Int) = (from..to).map { p ->
            r.openPage(p - 1).use { pg -> columns(pg.textContents.map { it.text to it.bounds }, pg.width.toFloat()) }
        }
        override fun close() { runCatching { r.close() }; runCatching { fd.close() } }
    }

    /** PDFBox, the last fallback. Big books are read in slices: it keeps every page it has read in memory. */
    private class BoxPages(private val ctx: Context, private val uri: Uri) : Pages {
        private var opened: PdfBox.Opened? = null
        private var stripper = PDFTextStripper()
        private var sinceOpen = 0
        init { reset() }
        override val n = opened!!.doc.numberOfPages
        override val engine = "PDFBox"
        override fun reset() {
            opened?.close(); opened = null
            System.gc()
            opened = PdfBox.open(ctx, uri)
            stripper = PDFTextStripper().apply { pageEnd = PAGE_MARK }
            sinceOpen = 0
        }
        override fun text(from: Int, to: Int): List<String> {
            if (sinceOpen >= 150) reset()
            stripper.startPage = from; stripper.endPage = to
            sinceOpen += to - from + 1
            return stripper.getText(opened!!.doc).split(PAGE_MARK)
        }
        override fun close() { opened?.close() }
    }

    private fun openPages(uri: Uri, avoidPdfium: Boolean = false): Pages {
        if (Pdfium.ok && !avoidPdfium) runCatching { return PdfiumPages(ctx, uri) }
        if (android.os.Build.VERSION.SDK_INT >= 35) runCatching { return NativePages(ctx, uri) }
        return BoxPages(ctx, uri)
    }

    // ---- reading rules from Settings: big books only while charging, pause on low battery or heat ----
    private fun allowed(big: Boolean): String? {
        val rules = runCatching { Lib.rulesFile(ctx).readText() }.getOrDefault("")
        val bi = ctx.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val plugged = (bi?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = bi?.let { it.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 100) * 100 / it.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 100
        val hot = android.os.Build.VERSION.SDK_INT >= 29 &&
            (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE
        return when {
            hot -> "the phone is hot, waiting for it to cool down"
            "charging=1" in rules && big && !plugged -> "waiting for the charger (big book)"
            "lowbat=1" in rules && !plugged && level < 20 -> "battery low, waiting for the charger"
            else -> null
        }
    }
    private fun waitForRules(big: Boolean, label: String, progress: (String) -> Unit) {
        while (true) {
            checkStop()
            val why = allowed(big) ?: return
            progress("Paused: $why — $label")
            Thread.sleep(30_000)
        }
    }

    private fun indexFile(id: Long, uri: Uri, label: String, progress: (String) -> Unit, from: Int = 1) {
        progress(label)
        val key = uri.toString()
        // opening the file itself crashed twice: give up on this book
        if (CrashLog.attempts("$key@open") >= 2) { CrashLog.clearAttempts("$key@open"); throw IllegalStateException("The PDF couldn't be opened on this phone.") }
        // opening closed the app once: try Android's own engine instead of PDFium
        val retry = CrashLog.attempts("$key@open") >= 1
        CrashLog.startAttempt("$key@open")
        openPages(uri, retry).use { src ->
            CrashLog.clearAttempts("$key@open")
            val n = src.n
            db.setTotal(id, n)
            // chapter/section of every page, from the book's bookmarks when it has them
            // (skipped if reading the bookmarks once closed the app)
            val ok = CrashLog.attempts("$key@outline") == 0
            CrashLog.startAttempt("$key@outline")
            val marks: Array<String?> = if (!ok) arrayOfNulls(n + 1)
                else if (src is PdfiumPages) runCatching { Pdfium.labels(src.doc.outline(), n) }.getOrDefault(arrayOfNulls(n + 1))
                else (if (Pdfium.ok) runCatching { Pdfium.Doc(ctx, uri).use { Pdfium.labels(it.outline(), n) } }.getOrNull() else null) ?: arrayOfNulls(n + 1)
            if (ok) CrashLog.clearAttempts("$key@outline")
            val hasMarks = marks.any { it != null }
            var headerLabel: String? = null
            // the heading in force where the last page ended: a section continues onto the next page
            val chapters = BookText.Chapters()
            var lastBase: String? = null; var section: String? = null; var sub: String? = null
            val big = n > 1000
            val w = db.writableDatabase
            var p = from.coerceAtLeast(1)
            var skipped = 0
            var carefulUntil = 0
            fun skip(page: Int) {
                skipped++
                w.beginTransaction(); try { db.setProgress(w, id, page); w.setTransactionSuccessful() } finally { w.endTransaction() }
            }
            var started: String? = null
            try { while (p <= n) {
                waitForRules(big, label, progress)
                checkStop()
                // a page that closed the reader: next time it's read page by page; a single page that
                // crashed it again is read from its image (OCR); if even that fails, it's skipped
                val spot = "$key@$p"
                val single = "$key@$p#1"
                val viaImage = "$key@$p#ocr"
                if (CrashLog.attempts(viaImage) >= 1) { CrashLog.clearAttempts(viaImage); CrashLog.clearAttempts(single); skip(p); p++; continue }
                val tries = CrashLog.attempts(spot)
                if (tries >= 1 || CrashLog.attempts(single) >= 1) carefulUntil = maxOf(carefulUntil, p + BATCH - 1)
                val careful = p <= carefulUntil
                val end = if (careful) p else minOf(n, p + BATCH - 1)
                val useImage = careful && CrashLog.attempts(single) >= 1
                started = if (useImage) viaImage else if (careful) single else spot
                started?.let { CrashLog.startAttempt(it) }
                CrashLog.crumb("reading \"$label\" pages $p–$end (${if (useImage) "page image" else src.engine + " engine"})")
                val texts = try {
                    if (useImage) timed("page images") { listOf(ocr(uri, p - 1)) } else timed("page text") { (p..end).chunked(HEADERS).flatMap { g -> src.text(g.first(), g.last()).let { t -> List(g.size) { t.getOrElse(it) { "" } } }.also { if (g.last() < end) { checkStop(); progress("$label — page ${g.last()}/$n") } } } }
                } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                    // out of memory or a damaged page: free memory, then go page by page
                    CrashLog.clearAttempts(spot); CrashLog.clearAttempts(single)
                    runCatching { src.reset() }
                    if (careful) { if (!useImage) CrashLog.startAttempt(single) else { CrashLog.clearAttempts(viaImage); skip(p); p++ } } else carefulUntil = p + BATCH - 1
                    started = null
                    continue
                }
                val (pages0, headers) = texts.map { dropJunk(it) }.chunked(HEADERS).map { stripRepeats(it) }.let { g -> g.flatMap { it.first } to g.flatMap { it.second } }
                val pages = pages0.toMutableList()
                // no text, or text that comes out garbled: read the page image instead
                for (k in 0..(end - p)) if (!useImage && unreadable(pages.getOrElse(k) { "" })) {
                    progress("$label — reading page image ${p + k}/$n")
                    val t = dropJunk(timed("page images") { ocr(uri, p + k - 1) })
                    if (t.isNotBlank()) { if (k < pages.size) pages[k] = t else pages += t }
                }
                // tables written row by row ("Amoxicillin | 40 mg/kg/dose | 2 g per dose"), so a search lands on the exact row
                if (src is PdfiumPages) timed("tables") { for (k in pages.indices) {
                    val t = pages[k]
                    if (!PdfTables.likely(t)) continue
                    runCatching {
                        val pc = src.doc.chars(p + k - 1)
                        PdfTables.rebuild(t, (0 until pc.size).filter { pc.has(it) }.map { i -> PdfTables.Glyph(pc.text[i], pc.left(i), pc.top(i), pc.right(i), pc.bottom(i)) })
                    }.getOrNull()?.let { pages[k] = it }
                } }
                timed("saving") {
                w.beginTransaction()
                try {
                    db.adding(w, id) { for (k in 0..(end - p)) {
                        val page = p + k
                        // label: bookmarks first, else the running header (kept from the last page that had one)
                        headers.getOrNull(k)?.let { headerLabel = it }
                        val base = chapters.title(page, (if (hasMarks) marks.getOrNull(page) else null) ?: headerLabel, texts.getOrElse(k) { "" })
                        if (base != lastBase) { lastBase = base; section = null; sub = null }
                        // split the page at its own headings ("C. Human bite", "TREATMENT") so every passage carries them
                        for ((seg, sec, sb) in sections(pages.getOrElse(k) { "" }, section, sub)) {
                            section = sec; sub = sb
                            val tag = Db.labelParts(listOfNotNull(base, sec, sb).distinct().joinToString(" › ")).split(" › ").takeLast(2).joinToString(" › ").ifBlank { null }
                            chunk(seg).forEach { db.addChunk(w, id, page, if (tag != null) "[$tag] $it" else it) }
                        }
                        // abbreviations spelled out on the page, and the book's own index entries
                        runCatching { db.learn(w, id, pages.getOrElse(k) { "" }) }
                    } }
                    db.setProgress(w, id, end)
                    w.setTransactionSuccessful()
                } finally { w.endTransaction() }
                }
                pagesRead += end - p + 1
                CrashLog.clearAttempts(spot); CrashLog.clearAttempts(single); CrashLog.clearAttempts(viaImage); started = null
                progress("$label — page $end/$n")
                p = end + 1
            } } catch (e: CancellationException) {
                // you stopped the reading (or it started over): not a page that closed the app
                started?.let { CrashLog.clearAttempts(it) }; throw e
            }
            db.markDone(id, n)
            db.setLabeled(id)
            runCatching { db.computeOffset(id) }
            if (skipped > 0) progress("$label: $skipped page(s) couldn't be read and were skipped")
        }
        closeOcr()
    }

    // ---------- text recognition for scanned pages (fully on-device) ----------
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var ocrUri: Uri? = null
    private var ocrFd: android.os.ParcelFileDescriptor? = null
    private var ocrRenderer: PdfRenderer? = null

    private fun ocr(uri: Uri, index: Int): String = runCatching {
        if (ocrUri != uri) {
            closeOcr()
            ocrFd = Files.detached(ctx, uri)
            ocrRenderer = PdfRenderer(ocrFd!!); ocrUri = uri
        }
        val bmp = ocrRenderer!!.openPage(index).use { pg ->
            Bitmap.createBitmap(1600, (pg.height * 1600f / pg.width).toInt().coerceIn(1, 4800), Bitmap.Config.ARGB_8888).also {
                it.eraseColor(android.graphics.Color.WHITE)
                pg.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
        try { Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0))).text } finally { bmp.recycle() }
    }.getOrDefault("")

    private fun closeOcr() {
        runCatching { ocrRenderer?.close() }; runCatching { ocrFd?.close() }
        ocrRenderer = null; ocrFd = null; ocrUri = null
    }

    /** EPUB chapters / TXT parts: each one is a "page" in the index. */
    private fun indexText(id: Long, uri: Uri, kind: String, label: String, progress: (String) -> Unit) {
        progress(label)
        // Word and EPUB: the same sections the reader shows, with each table row kept on one line with its column names
        val sections = when (kind) {
            "epub" -> runCatching { Formats.epubChapterFiles(ctx, uri).map { (_, html) -> RichDoc.html(html, "").indexText() }.takeIf { it.isNotEmpty() }!! }
                .getOrElse { Formats.epubChapters(ctx, uri).map { Formats.htmlToText(it) } }
            "docx" -> runCatching {
                val parts = Formats.zipFiles(ctx, uri) { it.startsWith("word/") && !it.startsWith("word/media/") }
                RichDoc.docx { parts[it] }.map { it.indexText() }.takeIf { it.isNotEmpty() }!!
            }.getOrElse { Formats.docxSections(ctx, uri).map { it.toString() } }
            else -> Formats.txtParts(ctx, uri)
        }
        val w = db.writableDatabase
        sections.chunked(20).forEachIndexed { b, group ->
            checkStop()
            w.beginTransaction()
            try {
                db.adding(w, id) { group.forEachIndexed { k, text -> chunk(dropJunk(text)).forEach { db.addChunk(w, id, b * 20 + k + 1, it) } } }
                pagesRead += group.size
                w.setTransactionSuccessful()
            } finally { w.endTransaction() }
            progress("$label — ${minOf(sections.size, (b + 1) * 20)}/${sections.size}")
        }
        db.markDone(id, sections.size)
        db.setLabeled(id)
    }

    /** True for pages with (almost) no text, or text whose letters don't form real words (a broken text layer). */
    private fun unreadable(t: String): Boolean {
        val s = t.trim()
        if (s.length < 20) return true
        val odd = s.count { !(it.isLetterOrDigit() || it.isWhitespace() || it in ".,;:!?()[]{}'\"-–—/%+*=<>°±×·•…&#@’‘“”") }
        if (odd > s.length * 0.15) return true
        val words = LONG_WORD.findAll(s).map { it.value }.toList()
        if (words.size < 5) return s.length > 300
        val real = words.count { w -> w.any { it.lowercaseChar() in "aeiouy" } && (2 until w.length).none { i -> w[i] == w[i - 1] && w[i] == w[i - 2] } }
        return real < words.size * 0.6
    }

    /**
     * Removes lines that repeat on many pages of the batch (running headers, footers, page labels).
     * Returns the cleaned pages and, per page, the running header that names its chapter (used as a label).
     */
    private fun stripRepeats(pages: List<String>): Pair<List<String>, List<String?>> {
        fun key(l: String) = l.trim().lowercase().let { if (it.any(Char::isDigit)) it.replace(DIGITS, "#") else it }
        val counts = HashMap<String, Int>()
        pages.forEach { p -> p.lines().map(::key).filter { it.length in 2..120 }.toSet().forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        val limit = maxOf(3, pages.size / 3)
        val heads = ArrayList<String?>()
        val kept = pages.map { p ->
            val (gone, stay) = p.lines().partition { (counts[key(it)] ?: 0) >= limit }
            heads += headerLabel(gone)
            stay.joinToString("\n")
        }
        return kept to heads
    }

    /** The most informative running header: a chapter/section name, without page numbers or copyright lines. */
    private fun headerLabel(lines: List<String>): String? = lines.asSequence()
        .map { it.replace(PAGE_NUMBER, "").replace(SPACES, " ").trim() }
        .filter { l -> l.count { it.isLetter() } >= 4 && !Db.junkLabel(l) && !LEGAL.containsMatchIn(l) }
        .sortedWith(compareByDescending<String> { PART.containsMatchIn(it) }.thenByDescending { it.length })
        .firstOrNull()?.take(100)

    /**
     * Splits a page at its headings. Returns (text, section, subsection) pieces; a section is an ALL-CAPS title
     * ("SKIN AND SOFT TISSUE INFECTIONS"), a subsection a lettered/numbered one ("C. Human bite", "III. Hypoglycemic agents").
     */
    private fun sections(page: String, section0: String?, sub0: String?): List<Triple<String, String?, String?>> {
        val out = ArrayList<Triple<String, String?, String?>>()
        var section = section0; var sub = sub0
        val buf = StringBuilder()
        fun flush() { if (buf.isNotBlank()) out += Triple(buf.toString(), section, sub); buf.setLength(0) }
        val ls = page.lines(); var sinceTable = 99
        for ((i, line) in ls.withIndex()) {
            sinceTable = if (TABLE_LINE.containsMatchIn(line)) 0 else sinceTable + 1
            // column names in capitals just under a table's caption ("FINDINGS (BRAIN)") aren't a section
            val column = sinceTable <= 15 && ls.drop(i + 1).firstOrNull { it.isNotBlank() }.let { it == null || it.length < 60 || it.startsWith("| ") }
            when (headingKind(line).let { if (it == 1 && column) 0 else it }) {
                1 -> { flush(); section = line.trim().take(70); sub = null; buf.append(line).append('\n') }
                2 -> { flush(); sub = line.trim().take(70); buf.append(line).append('\n') }
                else -> buf.append(line).append('\n')
            }
        }
        flush()
        return out.ifEmpty { listOf(Triple(page, section, sub)) }
    }

    /** 1 = section (ALL CAPS title), 2 = subsection ("C. Human bite"), 0 = ordinary line. */
    private fun headingKind(raw: String): Int {
        val l = raw.trim()
        if (l.length !in 4..70 || l.endsWith(".") || l.endsWith(",") || l.endsWith(":") || l.endsWith(";")) return 0
        if (BookText.isReference(l)) return 0
        val words = l.split(SPACES)
        if (words.size > 9) return 0
        val letters = l.filter { it.isLetter() }
        if (letters.length < 4) return 0
        if (NUMBERED.containsMatchIn(l) && !AMOUNT.containsMatchIn(l)) return 2
        if (words.size >= 2 && letters.count { it.isUpperCase() } >= letters.length * 0.85 && l.none { it in '0'..'9' }) return 1
        return 0
    }

    /** Lines from download sites and watermarks ("pdfcoffee.com", "z-library", "on Telegram"…). */
    private fun dropJunk(t: String): String = t.lines().filterNot { l ->
        l.length < 160 && JUNK.containsMatchIn(l)
    }.joinToString("\n")

    /** Fixes text broken by PDF line ends: re-joins split words and sentences. */
    private fun clean(raw: String) = raw
        .replace(CUT_WORD, "$1$2")
        .replace(CUT_LINE, "$1 ")

    /**
     * Splits a page into ~1000-character passages, cut at sentence/line ends.
     * Each passage repeats the last sentence of the one before, so no sentence is lost at a cut.
     */
    private fun chunk(raw: String): List<String> {
        val t = clean(raw).replace(BLANKS, " ").replace(EMPTY_LINES, "\n").trim()
        val out = ArrayList<String>()
        var s = 0
        while (s < t.length) {
            var e = minOf(t.length, s + 1000)
            if (e < t.length) { val cut = t.lastIndexOfAny(charArrayOf('.', '\n'), e); if (cut > s + 500) e = cut + 1 }
            // a table row stays whole: cut before it
            if (e < t.length) { val row = t.lastIndexOf('\n', e - 1) + 1; if (row > s + 200 && t.startsWith("| ", row) && t[e - 1] != '\n') e = row }
            val piece = t.substring(s, e).trim()
            if (piece.length >= 30) out += piece
            if (e >= t.length) break
            // step back to the start of the last sentence (at most 250 characters) for the overlap
            val back = maxOf(t.lastIndexOf(". ", e - 2), t.lastIndexOf('\n', e - 2))
            s = if (back > s + 300 && back > e - 250) back + 1 else e
        }
        return out
    }

    companion object {
        /** The saved list of places (one per line) as addresses. */
        fun places(s: String): List<Uri> = s.lines().filter { it.isNotBlank() }.map(Uri::parse)
        /** "primary:Documents/Books" → "Documents/Books". */
        fun placeName(uri: String): String = Uri.decode(uri).substringAfterLast(':').trim('/').ifEmpty { "Phone storage" }
        /** "1,240 pages in 12 min: search by meaning 6 min, page text 3 min…" (the longest first). */
        fun times(pages: Int, total: Long, spent: Map<String, Long>): String {
            fun say(ns: Long): String { val s = ns / 1_000_000_000; return if (s < 60) "$s s" else "${(s + 30) / 60} min" }
            return "%,d".format(pages) + (if (pages == 1) " page in " else " pages in ") + say(total) +
                spent.entries.filter { it.value >= 1_000_000_000 }.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${say(it.value)}" }.let { if (it.isEmpty()) "" else ": $it" }
        }
        // patterns used on every line of every page: made once (making one takes longer than using it)
        private val LONG_WORD = Regex("\\p{L}{3,}")
        private val TABLE_LINE = Regex("^\\s*(?:TABLE|Table)\\s+[A-Z]?\\d")
        private val DIGITS = Regex("\\d+")
        private val SPACES = Regex("\\s+")
        private val PAGE_NUMBER = Regex("^\\s*\\d+\\s*|\\s*\\d+\\s*$")
        private val LEGAL = Regex("(?i)©|copyright|all rights|downloaded|licen[sc]e|www\\.|https?://")
        private val PART = Regex("(?i)\\b(chapter|section|part)\\b")
        private val NUMBERED = Regex("^(?:[A-H]|[IVX]{1,4}|\\d{1,2})[.)]\\s+\\p{Lu}")
        private val AMOUNT = Regex("\\d\\s*(mg|g|ml|%)", RegexOption.IGNORE_CASE)
        private val CUT_WORD = Regex("(\\p{L})-\\n(\\p{Ll})")
        private val CUT_LINE = Regex("([^.!?:;|\\n])\\n(?=\\p{Ll})")
        private val BLANKS = Regex("[ \\t\\x0B\\f\\r]+")
        private val EMPTY_LINES = Regex("\\n\\s*\\n+")
        /** Pages read and saved at a time. */
        const val BATCH = 50
        /** Running headers are found by comparing this many pages (over more, one chapter's header would no longer stand out). */
        const val HEADERS = 25
        const val PAGE_MARK = "\n\u0000PG\u0000\n"
        private val JUNK = Regex("(?i)pdfcoffee|z-?library|\\bz-lib\\b|libgen|ebook3000|dokumen\\.pub|epdf\\.pub|vdoc\\.pub|ebooksclub|" +
            "downloaded from|on telegram|telegram\\b|this page intentionally left blank|www\\.[a-z0-9-]+\\.[a-z]{2,}|https?://")

        /**
         * Android's text engine returns lines across the whole page; on two-column pages, put them back
         * in reading order: full-width lines stay in place, columns are read left then right.
         */
        fun columns(items: List<Pair<String, List<android.graphics.RectF>>>, w: Float): String {
            val plain = items.joinToString("\n") { it.first }
            val lines = ArrayList<Pair<String, android.graphics.RectF>>()
            for ((t, b) in items) {
                val ls = t.split('\n')
                when {
                    b.isEmpty() -> return plain
                    ls.size == b.size -> ls.zip(b).forEach { lines += it }
                    else -> lines += t to b.first()
                }
            }
            if (lines.size < 12 || lines.map { it.first.length }.average() < 12) return plain
            val left = lines.count { it.second.right <= w * 0.55f }
            val right = lines.count { it.second.left >= w * 0.45f }
            if (left < 5 || right < 5) return plain
            val out = StringBuilder()
            val l = ArrayList<String>(); val r = ArrayList<String>()
            fun flush() { l.forEach { out.append(it).append('\n') }; r.forEach { out.append(it).append('\n') }; l.clear(); r.clear() }
            for ((t, b) in lines.sortedBy { it.second.top }) when {
                b.right <= w * 0.55f -> l += t
                b.left >= w * 0.45f -> r += t
                else -> { flush(); out.append(t).append('\n') }
            }
            flush()
            return out.toString()
        }
    }
}
