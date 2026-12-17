package com.makitian.aipdf

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln
import kotlin.math.roundToInt

/** [name]: the title shown (your own name for the book if you renamed it); [file]: the file's own name; [category]: the folder shown; [shelf]: the folder you chose for it. */
data class Book(val id: Long, val uri: String, val name: String, val category: String, val pages: Int, val done: Boolean, val kind: String, val progress: Int = 0, val error: String? = null, val poffset: Int = 0,
                val file: String = name, val shelf: String? = null)
data class Hit(val fileId: Long, val book: String, val uri: String, val page: Int, val text: String, val kind: String, val printed: Int = 0)
data class ChatInfo(val id: Long, val title: String, val updated: Long)
data class StoredMsg(val user: Boolean, val text: String, val sources: List<Hit>, val terms: List<String>, val compare: Boolean, val figure: Int = -1)
data class Annot(val id: Long, val fileId: Long, val page: Int, val type: String, val data: String, val text: String, val note: String, val color: Int)
data class Bookmark(val id: Long, val fileId: Long, val page: Int, val title: String)
data class Chapter(val id: Long, val fileId: Long, val page: Int, val title: String)
data class SavedItem(val id: Long, val question: String, val answer: String, val sources: List<Hit>, val created: Long, val figure: Int = -1)

/** Library index: one row per PDF, a full-text (FTS4) table of page chunks, and meaning vectors per chunk. */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "library.db", null, 17), NoteStore {
    // the background reader writes from its own process while the app reads
    init { setWriteAheadLoggingEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE files(id INTEGER PRIMARY KEY, uri TEXT UNIQUE, name TEXT, category TEXT, modified INTEGER, size INTEGER, pages INTEGER DEFAULT 0, done INTEGER DEFAULT 0)")
        db.execSQL("CREATE VIRTUAL TABLE chunks USING fts4(text, file_id, page, notindexed=file_id, notindexed=page, tokenize=porter)")
        onUpgrade(db, 1, 17)
    }
    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) db.execSQL("CREATE TABLE IF NOT EXISTS vecs(id INTEGER PRIMARY KEY, file_id INTEGER, v BLOB)")
        if (o < 3) db.execSQL("ALTER TABLE files ADD COLUMN kind TEXT DEFAULT 'pdf'")
        if (o < 4) {
            db.execSQL("CREATE TABLE IF NOT EXISTS chats(id INTEGER PRIMARY KEY, title TEXT, updated INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS msgs(id INTEGER PRIMARY KEY, chat_id INTEGER, user INTEGER, text TEXT, sources TEXT, terms TEXT, compare INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS saved(id INTEGER PRIMARY KEY, question TEXT, answer TEXT, sources TEXT, created INTEGER)")
            // re-read PDFs that look scanned (few text chunks for their pages) so the new text recognition can pick them up
            if (o > 1) db.execSQL("UPDATE files SET done=0 WHERE kind='pdf' AND pages > 0 AND " +
                "(SELECT count(*) FROM chunks WHERE chunks.file_id = files.id) < pages / 2")
        }
        if (o < 5) {
            db.execSQL("CREATE TABLE IF NOT EXISTS annots(id INTEGER PRIMARY KEY, file_id INTEGER, page INTEGER, type TEXT, data TEXT, text TEXT, note TEXT, color INTEGER, created INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks(id INTEGER PRIMARY KEY, file_id INTEGER, page INTEGER, title TEXT, created INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS chapters(id INTEGER PRIMARY KEY, file_id INTEGER, page INTEGER, title TEXT)")
            db.execSQL("CREATE INDEX IF NOT EXISTS annots_file ON annots(file_id, page)")
        }
        // cleaner text extraction (joined lines, no repeated headers/footers): re-read every book once
        if (o in 2..5) db.execSQL("UPDATE files SET done=0")
        if (o < 7) {
            db.execSQL("ALTER TABLE msgs ADD COLUMN figure INTEGER DEFAULT -1")
            db.execSQL("ALTER TABLE saved ADD COLUMN figure INTEGER DEFAULT -1")
        }
        // list of every word in your books (used to fix typos in questions)
        if (o < 8) db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS chunks_terms USING fts4aux(chunks)")
        // how far a big book got, so indexing can continue instead of starting over
        if (o < 9) db.execSQL("ALTER TABLE files ADD COLUMN progress INTEGER DEFAULT 0")
        // why a book couldn't be read, shown in the reader
        if (o < 10) db.execSQL("ALTER TABLE files ADD COLUMN error TEXT")
        if (o < 11) {
            // printed page number = PDF page - poffset (0 = unknown)
            db.execSQL("ALTER TABLE files ADD COLUMN poffset INTEGER")
            // books that failed with the old PDF reader get another try with Android's own engine
            db.execSQL("DELETE FROM chunks WHERE file_id IN (SELECT id FROM files WHERE pages<0)")
            db.execSQL("DELETE FROM vecs WHERE file_id IN (SELECT id FROM files WHERE pages<0)")
            db.execSQL("UPDATE files SET done=0, pages=0, progress=0, modified=0, error=NULL WHERE pages<0")
        }
        if (o < 12) {
            // 1 = passages carry their chapter/section label
            db.execSQL("ALTER TABLE files ADD COLUMN labeled INTEGER DEFAULT 0")
            // books that failed get another try with PDFium (the engine now bundled with the app)
            db.execSQL("DELETE FROM chunks WHERE file_id IN (SELECT id FROM files WHERE pages=-1)")
            db.execSQL("DELETE FROM vecs WHERE file_id IN (SELECT id FROM files WHERE pages=-1)")
            db.execSQL("UPDATE files SET done=0, pages=0, progress=0, modified=0, error=NULL WHERE pages=-1")
        }
        if (o < 13) {
            // Study: quizzes and flashcard decks made from your books, with spaced-review timing
            db.execSQL("CREATE TABLE IF NOT EXISTS decks(id INTEGER PRIMARY KEY, name TEXT, kind TEXT, file_id INTEGER, from_page INTEGER, to_page INTEGER, created INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS study(id INTEGER PRIMARY KEY, deck_id INTEGER, type TEXT, front TEXT, choices TEXT, answer TEXT, why TEXT, " +
                "file_id INTEGER, page INTEGER, due INTEGER DEFAULT 0, ivl REAL DEFAULT 0, ease REAL DEFAULT 2.5, reps INTEGER DEFAULT 0)")
            db.execSQL("CREATE INDEX IF NOT EXISTS study_deck ON study(deck_id)")
        }
        if (o < 14) {
            // Notebooks: pages you type and write on
            db.execSQL("CREATE TABLE IF NOT EXISTS notebooks(id INTEGER PRIMARY KEY, name TEXT, paper TEXT, created INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS npages(id INTEGER PRIMARY KEY, notebook INTEGER, idx INTEGER, text TEXT, ink TEXT)")
            db.execSQL("CREATE INDEX IF NOT EXISTS npages_nb ON npages(notebook)")
        }
        // your own name for a book (the file keeps its name)
        if (o < 15) {
            db.execSQL("ALTER TABLE files ADD COLUMN title TEXT")
            // learned while reading: abbreviations spelled out in the books, and the books' own index entries
            db.execSQL("CREATE TABLE IF NOT EXISTS abbrevs(abbr TEXT, full TEXT, n INTEGER DEFAULT 0, PRIMARY KEY(abbr, full))")
            db.execSQL("CREATE TABLE IF NOT EXISTS bookindex(file_id INTEGER, term TEXT, pages TEXT)")
            db.execSQL("CREATE INDEX IF NOT EXISTS bookindex_term ON bookindex(term)")
        }
        if (o < 16) {
            // the subject worked out from the text (NULL: not looked at yet, '': not clear), and the folder you chose yourself
            db.execSQL("ALTER TABLE files ADD COLUMN subject TEXT")
            db.execSQL("ALTER TABLE files ADD COLUMN shelf TEXT")
            // 1 = words cut at line ends have been joined
            db.execSQL("ALTER TABLE files ADD COLUMN mended INTEGER DEFAULT 0")
        }
        if (o < 17) {
            // the first and last row of a book's passages (see rowsOf); NULL: not known
            db.execSQL("ALTER TABLE files ADD COLUMN c0 INTEGER")
            db.execSQL("ALTER TABLE files ADD COLUMN c1 INTEGER")
        }
    }

    // ---------- Notebooks ----------
    override fun notebooks(): List<Notebook> = readableDatabase.rawQuery(
        "SELECT n.id, n.name, n.paper, (SELECT count(*) FROM npages p WHERE p.notebook=n.id) FROM notebooks n ORDER BY n.created DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(Notebook(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "lined", c.getInt(3))) }
    }
    override fun addNotebook(name: String, paper: String): Long = writableDatabase.insert("notebooks", null,
        android.content.ContentValues().apply { put("name", name); put("paper", paper); put("created", System.currentTimeMillis()) })
    override fun renameNotebook(id: Long, name: String) = writableDatabase.execSQL("UPDATE notebooks SET name=? WHERE id=?", arrayOf<Any>(name, id))
    override fun setPaper(id: Long, paper: String) = writableDatabase.execSQL("UPDATE notebooks SET paper=? WHERE id=?", arrayOf<Any>(paper, id))
    override fun deleteNotebook(id: Long) {
        writableDatabase.execSQL("DELETE FROM npages WHERE notebook=?", arrayOf<Any>(id))
        writableDatabase.execSQL("DELETE FROM notebooks WHERE id=?", arrayOf<Any>(id))
    }
    override fun pages(notebook: Long): List<NPage> = readableDatabase.rawQuery(
        "SELECT id, idx, text, ink FROM npages WHERE notebook=? ORDER BY idx, id", arrayOf(notebook.toString())).use { c ->
        buildList { while (c.moveToNext()) add(NPage(c.getLong(0), notebook, c.getInt(1), c.getString(2) ?: "", c.getString(3) ?: "[]")) }
    }
    override fun addPage(notebook: Long): NPage {
        val idx = readableDatabase.rawQuery("SELECT coalesce(max(idx), 0) + 1 FROM npages WHERE notebook=?", arrayOf(notebook.toString())).use { it.moveToFirst(); it.getInt(0) }
        val id = writableDatabase.insert("npages", null, android.content.ContentValues().apply { put("notebook", notebook); put("idx", idx); put("text", ""); put("ink", "[]") })
        return NPage(id, notebook, idx, "", "[]")
    }
    override fun savePage(id: Long, text: String, ink: String) = writableDatabase.execSQL("UPDATE npages SET text=?, ink=? WHERE id=?", arrayOf<Any>(text, ink, id))
    override fun deletePage(id: Long) = writableDatabase.execSQL("DELETE FROM npages WHERE id=?", arrayOf<Any>(id))

    // ---------- Study (quizzes and flashcards) ----------
    fun decks(now: Long = System.currentTimeMillis()): List<Deck> = readableDatabase.rawQuery(
        "SELECT d.id, d.name, d.kind, d.file_id, d.from_page, d.to_page, d.created, " +
            "(SELECT count(*) FROM study s WHERE s.deck_id=d.id), (SELECT count(*) FROM study s WHERE s.deck_id=d.id AND s.due<=?) " +
            "FROM decks d ORDER BY d.created DESC", arrayOf(now.toString())).use { c ->
        buildList { while (c.moveToNext()) add(Deck(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "quiz", c.getLong(3), c.getInt(4), c.getInt(5), c.getLong(6), c.getInt(7), c.getInt(8))) }
    }
    fun addDeck(name: String, kind: String, fileId: Long, from: Int, to: Int): Long = writableDatabase.insert("decks", null, ContentValues().apply {
        put("name", name); put("kind", kind); put("file_id", fileId); put("from_page", from); put("to_page", to); put("created", System.currentTimeMillis())
    })
    fun deleteDeck(id: Long) {
        writableDatabase.delete("study", "deck_id=?", arrayOf(id.toString()))
        writableDatabase.delete("decks", "id=?", arrayOf(id.toString()))
    }
    fun studyItems(deckId: Long): List<StudyItem> = readableDatabase.rawQuery(
        "SELECT id, deck_id, type, front, choices, answer, why, file_id, page, due, ivl, ease, reps FROM study WHERE deck_id=? ORDER BY id", arrayOf(deckId.toString())).use { c ->
        buildList {
            while (c.moveToNext()) add(StudyItem(c.getLong(0), c.getLong(1), c.getString(2) ?: "card", c.getString(3) ?: "",
                (c.getString(4) ?: "").split('\n').filter { it.isNotBlank() }, c.getString(5) ?: "", c.getString(6) ?: "",
                c.getLong(7), c.getInt(8), c.getLong(9), c.getDouble(10), c.getDouble(11), c.getInt(12)))
        }
    }
    fun saveItem(it: StudyItem): Long {
        val v = ContentValues().apply {
            put("deck_id", it.deckId); put("type", it.type); put("front", it.front); put("choices", it.choices.joinToString("\n"))
            put("answer", it.answer); put("why", it.why); put("file_id", it.fileId); put("page", it.page)
            put("due", it.due); put("ivl", it.ivl); put("ease", it.ease); put("reps", it.reps)
        }
        return if (it.id == 0L) writableDatabase.insert("study", null, v)
        else { writableDatabase.update("study", v, "id=?", arrayOf(it.id.toString())); it.id }
    }
    fun deleteItem(id: Long) = writableDatabase.delete("study", "id=?", arrayOf(id.toString()))

    // ---------- where a book's passages are ----------
    /**
     * The condition for "passages of this book". The search table can't look a book up, so without the rows SQLite reads
     * through the whole library for it, every time (and again for every 2 MB of text it returns).
     */
    internal fun rowsOf(id: Long): String = readableDatabase.rawQuery("SELECT c0, c1 FROM files WHERE id=$id AND c0 IS NOT NULL", null).use { c ->
        if (c.moveToFirst()) "rowid>=${c.getLong(0)} AND rowid<=${c.getLong(1)} AND file_id=$id" else "file_id=$id"
    }
    private fun lastRow(w: SQLiteDatabase): Long = w.rawQuery("SELECT max(docid) FROM chunks_docsize", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
    /** Adds passages with [f] (inside a transaction) and keeps which rows they got. */
    fun adding(w: SQLiteDatabase, id: Long, f: () -> Unit) {
        val a = lastRow(w) + 1; f(); val b = lastRow(w)
        if (b >= a) w.execSQL("UPDATE files SET c0=min(ifnull(c0,$a),$a), c1=max(ifnull(c1,$b),$b) WHERE id=$id")
    }
    /** Finds the rows of books read by an earlier version: one look through the library for all of them. */
    fun findRows() {
        val w = writableDatabase
        if (w.rawQuery("SELECT 1 FROM files WHERE c0 IS NULL AND (done=1 OR progress>0) LIMIT 1", null).use { !it.moveToFirst() }) return
        val rows = w.rawQuery("SELECT file_id, min(rowid), max(rowid) FROM chunks GROUP BY file_id", null).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getLong(1), c.getLong(2))) }
        }
        w.beginTransaction()
        try {
            rows.forEach { (id, a, b) -> w.execSQL("UPDATE files SET c0=$a, c1=$b WHERE id=$id AND c0 IS NULL") }
            // nothing kept for these (couldn't be read, or the same file twice)
            w.execSQL("UPDATE files SET c0=1, c1=0 WHERE c0 IS NULL AND done=1")
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
    }

    /** Settings → Sort books by subject: "off", "loose" (only books not in a subfolder) or "all". */
    @Volatile var sortMode = "loose"
    /** The folder you chose for a book; null goes back to its own folder or subject. */
    fun setShelf(id: Long, folder: String?) = writableDatabase.execSQL("UPDATE files SET shelf=? WHERE id=?", arrayOf<Any?>(folder, id))
    fun needMending(): List<Long> = readableDatabase.rawQuery("SELECT id FROM files WHERE done=1 AND pages>0 AND kind='pdf' AND mended<2", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getLong(0)) }
    }
    /** Joins words cut at line ends ("can-cer") and removes unreadable dotted lines in a book already read, so a search finds them. Nothing is read again. */
    fun mend(id: Long) {
        fun each(f: (Long, String, Int) -> Unit) = readableDatabase.rawQuery("SELECT rowid, text, page FROM chunks WHERE ${rowsOf(id)}", null).use { c ->
            while (c.moveToNext()) f(c.getLong(0), c.getString(1) ?: "", c.getInt(2))
        }
        val w = writableDatabase
        runCatching {
            val words = BookText.Words()
            // which chapter each page is in, as its passages say and as the page itself prints it
            val listed = java.util.TreeMap<Int, String>(); val printed = HashMap<Int, String>()
            each { _, t, page ->
                words.add(t)
                LABEL.find(t)?.value?.trim()?.removePrefix("[")?.removeSuffix("]")?.let(BookText::listed)?.let { listed.putIfAbsent(page, it) }
                if ("hapter" in t || "HAPTER" in t) t.replace(LABEL, "").lines().filter { BookText.chapterLine(it) != null }.forEach { printed[page] = printed[page].orEmpty() + it + "\n" }
            }
            val ch = BookText.Chapters(); val right = HashMap<Int, String>()
            if (printed.isNotEmpty()) listed.forEach { (page, l) -> ch.title(page, l, printed[page].orEmpty())?.let { if (it != l) right[page] = it } }
            fun label(t: String, page: Int): String {
                val to = right[page] ?: return t; val m = LABEL.find(t) ?: return t
                return "[" + m.value.trim().removePrefix("[").removeSuffix("]").replace(listed.getValue(page), to) + "] " + t.substring(m.range.last + 1)
            }
            val fixed = ArrayList<Pair<Long, String>>()
            each { row, t, page -> val n = label(words.mend(BookText.dots(t)), page); if (n != t) fixed += row to n }
            fixed.chunked(200).forEach { part ->
                w.beginTransaction()
                try { part.forEach { (row, t) -> w.execSQL("UPDATE chunks SET text=? WHERE rowid=?", arrayOf<Any>(t, row)) }; w.setTransactionSuccessful() } finally { w.endTransaction() }
            }
        }
        w.execSQL("UPDATE files SET mended=2 WHERE id=?", arrayOf<Any>(id))
        forgetSearches()
    }
    fun needSubject(): List<Pair<Long, String>> = readableDatabase.rawQuery("SELECT id, name FROM files WHERE done=1 AND subject IS NULL", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getLong(0) to (c.getString(1) ?: "")) }
    }
    fun setSubject(id: Long, subject: String) = writableDatabase.execSQL("UPDATE files SET subject=? WHERE id=?", arrayOf<Any>(subject, id))
    /** About 150 passages from all through a book, with their section titles (for working out its subject). */
    fun sample(id: Long): List<String> {
        val step = ((chunkCount(id) + 149) / 150).coerceAtLeast(1)
        return readableDatabase.rawQuery("SELECT text FROM chunks WHERE ${rowsOf(id)} AND rowid % $step = 0 LIMIT 160", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) ?: "") }
        }
    }

    fun books(): List<Book> =
        readableDatabase.rawQuery("SELECT id,uri,COALESCE(NULLIF(title,''),name) AS shown,category,pages,done,kind,progress,error,poffset,name,subject,shelf FROM files ORDER BY shown COLLATE NOCASE", null).use { c ->
            buildList { while (c.moveToNext()) add(Book(c.getLong(0), c.getString(1), c.getString(2), SubjectKit.shownIn(c.getString(3) ?: SubjectKit.LOOSE, c.getString(11), c.getString(12), sortMode), c.getInt(4), c.getInt(5) == 1, c.getString(6) ?: "pdf", c.getInt(7), c.getString(8), c.getInt(9), c.getString(10) ?: "", c.getString(12))) }
        }

    /** Your own name for a book; blank goes back to the file's name. */
    fun rename(id: Long, title: String?) = writableDatabase.execSQL("UPDATE files SET title=? WHERE id=?", arrayOf<Any?>(title?.trim()?.ifBlank { null }, id))

    /** The text of a book's first pages (for suggesting its title). */
    fun firstText(id: Long, pages: Int = 4): String = readableDatabase.rawQuery(
        "SELECT text FROM chunks WHERE ${rowsOf(id)} AND CAST(page AS INTEGER)<=$pages ORDER BY rowid LIMIT 8", null).use { c ->
        buildString { while (c.moveToNext() && length < 2000) append(c.getString(0)).append('\n') }
    }

    /**
     * Returns (file id, page to start from) if the file needs indexing, or null if it's up to date.
     * An unchanged PDF that was interrupted continues where it stopped.
     */
    fun upsert(uri: String, name: String, cat: String, modified: Long, size: Long, kind: String): Pair<Long, Int>? {
        val db = writableDatabase
        db.rawQuery("SELECT id, modified, size, done, progress FROM files WHERE uri=?", arrayOf(uri)).use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(0)
                val same = c.getLong(1) == modified && c.getLong(2) == size
                db.execSQL("UPDATE files SET name=?, category=? WHERE id=?", arrayOf<Any>(name, cat, id))
                if (same && c.getInt(3) == 1) return null
                if (same && kind == "pdf" && c.getInt(4) > 0) return id to c.getInt(4) + 1
                clearChunks(id)
                db.execSQL("UPDATE files SET modified=?,size=?,done=0,pages=0,progress=0,subject=NULL,mended=0 WHERE id=?", arrayOf<Any>(modified, size, id))
                return id to 1
            }
        }
        return db.insert("files", null, ContentValues().apply {
            put("uri", uri); put("name", name); put("category", cat); put("modified", modified); put("size", size); put("kind", kind)
        }) to 1
    }

    /** Word and EPUB books are read again (once, after an update that reads them better). */
    fun rereadText() = writableDatabase.execSQL("UPDATE files SET done=0 WHERE kind IN ('docx','epub')")

    /** uri → (modified, size, finished) for every book (finished includes books that couldn't be read). */
    fun fileStates(): Map<String, Triple<Long, Long, Boolean>> = readableDatabase.rawQuery("SELECT uri, modified, size, done FROM files", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), Triple(c.getLong(1), c.getLong(2), c.getInt(3) == 1)) }
    }

    /** A book already read that is now found at another address (its folder was added in another way, or the file was moved): it isn't read again. */
    fun moved(id: Long, uri: String, modified: Long) = writableDatabase.execSQL("UPDATE files SET uri=?, modified=? WHERE id=?", arrayOf<Any>(uri, modified, id))

    /** Where a book is now (sources in older chats remember where it was). */
    fun uriOf(id: Long): String? = readableDatabase.rawQuery("SELECT uri FROM files WHERE id=$id", null).use { if (it.moveToFirst()) it.getString(0) else null }

    fun setTotal(id: Long, pages: Int) = writableDatabase.execSQL("UPDATE files SET pages=? WHERE id=?", arrayOf<Any>(pages, id))
    fun setProgress(w: SQLiteDatabase, id: Long, page: Int) = w.execSQL("UPDATE files SET progress=? WHERE id=?", arrayOf<Any>(page, id))

    /**
     * Works out the printed page numbers: most pages start or end with their printed number,
     * so the most common difference between PDF page and that number is the book's offset.
     */
    fun computeOffset(id: Long) {
        val counts = HashMap<Int, Int>()
        var pages = 0
        fun look(page: Int, first: String, last: String) {
            pages++
            val nums = listOfNotNull(FIRST_NUMBER.find(first.replace(LABEL, "").take(14))?.groupValues?.get(1),
                LAST_NUMBER.find(last.takeLast(14))?.groupValues?.get(1))
            nums.mapNotNull { it.toIntOrNull() }.filter { it > 0 }.map { page - it }.filter { it in -10..400 }.distinct()
                .forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        readableDatabase.rawQuery("SELECT page, text FROM chunks WHERE ${rowsOf(id)} ORDER BY rowid", null).use { c ->
            var page = -1; var first = ""; var last = ""
            while (c.moveToNext()) {
                val p = c.getInt(0); val t = c.getString(1)
                if (p != page) { if (page >= 0) look(page, first, last); page = p; first = t }
                last = t
            }
            if (page >= 0) look(page, first, last)
        }
        val best = counts.maxByOrNull { it.value }
        val off = if (best != null && best.value >= maxOf(8, pages / 10)) best.key else 0
        writableDatabase.execSQL("UPDATE files SET poffset=? WHERE id=?", arrayOf<Any>(off, id))
    }
    fun needOffset(): List<Long> = readableDatabase.rawQuery("SELECT id FROM files WHERE done=1 AND pages>0 AND kind='pdf' AND poffset IS NULL", null)
        .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }

    // ---------- backup / restore of your own work (notes, highlights, bookmarks, chapters, chats, saved) ----------
    private val BACKUP_TABLES = listOf("annots", "bookmarks", "chapters", "chats", "msgs", "saved", "decks", "study")

    private fun dump(sql: String): org.json.JSONArray = org.json.JSONArray().also { arr ->
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) arr.put(org.json.JSONObject().also { o ->
                for (i in 0 until c.columnCount) when (c.getType(i)) {
                    android.database.Cursor.FIELD_TYPE_INTEGER -> o.put(c.getColumnName(i), c.getLong(i))
                    android.database.Cursor.FIELD_TYPE_FLOAT -> o.put(c.getColumnName(i), c.getDouble(i))
                    android.database.Cursor.FIELD_TYPE_STRING -> o.put(c.getColumnName(i), c.getString(i))
                    else -> {}
                }
            })
        }
    }

    fun backup(): String = org.json.JSONObject().apply {
        put("app", "AI-PDF"); put("version", 1); put("created", System.currentTimeMillis())
        put("files", dump("SELECT id, uri, name FROM files"))
        BACKUP_TABLES.forEach { put(it, dump("SELECT * FROM $it")) }
    }.toString()

    /** Adds a backup's items to this library (books matched by file, then by name). Returns a short summary. */
    fun restore(json: String): String {
        val o = org.json.JSONObject(json)
        require(o.optString("app") == "AI-PDF") { "This isn't an AI-PDF backup file." }
        val now = books(); val byUri = now.associateBy { it.uri }; val byName = now.associateBy { it.name }
        val fileMap = HashMap<Long, Long>()
        o.optJSONArray("files")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { f ->
            (byUri[f.optString("uri")] ?: byName[f.optString("name")])?.let { fileMap[f.getLong("id")] = it.id }
        } }
        fun remapHits(s: String?) = hitsToJson(hitsFromJson(s).map { h -> fileMap[h.fileId]?.let { h.copy(fileId = it) } ?: h })
        val w = writableDatabase
        var added = 0; var skipped = 0
        fun insert(table: String, row: org.json.JSONObject, change: (android.content.ContentValues) -> Unit = {}): Long? {
            val cv = android.content.ContentValues()
            row.keys().forEach { k -> if (k != "id") when (val v = row.get(k)) {
                is Int -> cv.put(k, v.toLong()); is Long -> cv.put(k, v); is Double -> cv.put(k, v); is String -> cv.put(k, v); else -> {}
            } }
            change(cv)
            // already there (restoring twice): skip
            val keys = cv.keySet().filter { cv.get(it) != null }
            val exists = w.rawQuery("SELECT id FROM $table WHERE " + keys.joinToString(" AND ") { "$it=?" },
                keys.map { cv.get(it).toString() }.toTypedArray()).use { if (it.moveToFirst()) it.getLong(0) else null }
            if (exists != null) return -exists
            return w.insert(table, null, cv).also { if (it >= 0) added++ }
        }
        w.beginTransaction()
        try {
            for (t in listOf("annots", "bookmarks", "chapters")) o.optJSONArray(t)?.let { a ->
                for (i in 0 until a.length()) { val r = a.getJSONObject(i)
                    val nf = fileMap[r.optLong("file_id")] ?: run { skipped++; null } ?: continue
                    insert(t, r) { it.put("file_id", nf) }
                }
            }
            val chatMap = HashMap<Long, Long>()
            val fresh = HashSet<Long>()
            o.optJSONArray("chats")?.let { a -> for (i in 0 until a.length()) { val r = a.getJSONObject(i)
                val id = insert("chats", r) ?: continue
                if (id > 0) { chatMap[r.getLong("id")] = id; fresh += id }
            } }
            o.optJSONArray("msgs")?.let { a -> for (i in 0 until a.length()) { val r = a.getJSONObject(i)
                val cid = chatMap[r.optLong("chat_id")] ?: continue
                if (cid in fresh) insert("msgs", r) { it.put("chat_id", cid); it.put("sources", remapHits(r.optString("sources"))) }
            } }
            o.optJSONArray("saved")?.let { a -> for (i in 0 until a.length()) { val r = a.getJSONObject(i)
                insert("saved", r) { it.put("sources", remapHits(r.optString("sources"))) }
            } }
            // quizzes and flashcards, with their review progress (books matched like above)
            val deckMap = HashMap<Long, Long>(); val freshDecks = HashSet<Long>()
            o.optJSONArray("decks")?.let { a -> for (i in 0 until a.length()) { val r = a.getJSONObject(i)
                val id = insert("decks", r) { cv -> fileMap[r.optLong("file_id")]?.let { cv.put("file_id", it) } } ?: continue
                if (id > 0) { deckMap[r.getLong("id")] = id; freshDecks += id }
            } }
            o.optJSONArray("study")?.let { a -> for (i in 0 until a.length()) { val r = a.getJSONObject(i)
                val did = deckMap[r.optLong("deck_id")] ?: continue
                if (did in freshDecks) insert("study", r) { cv -> cv.put("deck_id", did); fileMap[r.optLong("file_id")]?.let { cv.put("file_id", it) } }
            } }
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
        return "Restored $added item${if (added == 1) "" else "s"}" +
            if (skipped > 0) ". $skipped note${if (skipped == 1) "" else "s"} belong to books that aren't in this library." else "."
    }

    /** Forget the whole library's index so every book is read again. */
    fun resetAll() {
        forgetSearches()
        writableDatabase.execSQL("DELETE FROM chunks")
        writableDatabase.execSQL("DELETE FROM vecs")
        writableDatabase.execSQL("UPDATE files SET done=0, pages=0, progress=0, modified=0, error=NULL, poffset=NULL, labeled=0, c0=NULL, c1=NULL")
        vecCache = null
    }

    /** Forget a book's index so it's read again from the start. */
    fun reset(id: Long) {
        clearChunks(id)
        writableDatabase.execSQL("UPDATE files SET done=0, pages=0, progress=0, modified=0, error=NULL, poffset=NULL, labeled=0 WHERE id=?", arrayOf<Any>(id))
    }

    /** What the index holds for one page (to check that a book was read correctly). */
    fun pageText(id: Long, page: Int): String = readableDatabase.rawQuery(
        "SELECT text FROM chunks WHERE ${rowsOf(id)} AND page=$page ORDER BY rowid", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }.fold("") { acc, t -> if (acc.isEmpty()) t else joinOverlap(acc, t.replace(LABEL, "")) }
    }

    /** Every page of a book as the index holds it, with its section name (for "Export text for AI"). */
    fun bookPages(id: Long): List<AiText.Page> = readableDatabase.rawQuery(
        "SELECT CAST(page AS INTEGER), text FROM chunks WHERE ${rowsOf(id)} ORDER BY CAST(page AS INTEGER), rowid", null).use { c ->
        val out = ArrayList<AiText.Page>()
        var page = -1; var label: String? = null; val sb = StringBuilder()
        fun flush() { if (page >= 0) out += AiText.Page(page, label?.let { labelParts(it) }?.takeUnless { junkLabel(it) }, sb.toString()) }
        while (c.moveToNext()) {
            val p = c.getInt(0); val t = c.getString(1) ?: ""
            if (p != page) { flush(); page = p; sb.setLength(0); val (l, body) = AiText.splitLabel(t); label = l; sb.append(body.trim()) }
            else { val joined = joinOverlap(sb.toString(), t); sb.setLength(0); sb.append(joined) }
        }
        flush(); out
    }

    fun chunkCount(id: Long): Int = readableDatabase.rawQuery(
        "SELECT count(*) FROM chunks WHERE ${rowsOf(id)}", null).use { it.moveToFirst(); it.getInt(0) }

    /** Forgets books no longer in the folder (or just [only]). Returns how many were removed. */
    fun removeMissing(keep: Set<String>, only: String? = null): Int {
        val gone = books().filter { if (only != null) it.uri == only else it.uri !in keep }
        gone.forEach { clearChunks(it.id); writableDatabase.delete("files", "id=?", arrayOf(it.id.toString())) }
        return gone.size
    }

    // ---------- duplicates: the same file twice is read once ----------
    /** Name of an already-read book with exactly the same file size (another copy of the same file), if any. */
    fun sameFileAs(id: Long, size: Long): String? = if (size < 100_000) null else readableDatabase.rawQuery(
        "SELECT name FROM files WHERE id<>? AND size=? AND done=1 AND pages>0 LIMIT 1", arrayOf(id.toString(), size.toString())
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun markDuplicate(id: Long, original: String) {
        clearChunks(id)
        writableDatabase.execSQL("UPDATE files SET done=1, pages=-2, error=? WHERE id=?",
            arrayOf<Any>("Same file as \u201c$original\u201d, so it's read only once.", id))
    }

    /** Turns extra copies already in the library into duplicates; frees copies whose original was removed. */
    fun dedupe() {
        val w = writableDatabase
        w.execSQL("UPDATE files SET done=0, pages=0, progress=0, modified=0, error=NULL WHERE pages=-2 AND size NOT IN (SELECT size FROM files WHERE pages>0)")
        val seen = HashMap<Long, String>()
        readableDatabase.rawQuery("SELECT id, size, name FROM files WHERE done=1 AND pages>0 AND size>=100000 ORDER BY id", null).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getLong(1), c.getString(2))) }
        }.forEach { (id, size, name) -> val orig = seen[size]; if (orig == null) seen[size] = name else markDuplicate(id, orig) }
    }

    // ---------- chapter/section labels ----------
    fun setLabeled(id: Long) = writableDatabase.execSQL("UPDATE files SET labeled=1 WHERE id=?", arrayOf<Any>(id))
    fun needLabels(): List<Pair<Long, String>> = readableDatabase.rawQuery(
        "SELECT id, uri FROM files WHERE done=1 AND pages>0 AND kind='pdf' AND labeled=0", null
    ).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0) to c.getString(1)) } }

    /** Puts "[Chapter › Section]" in front of each passage of a book read before labels existed. */
    fun applyLabels(id: Long, labels: Array<String?>) {
        forgetSearches()
        val rows = readableDatabase.rawQuery("SELECT rowid, page, text FROM chunks WHERE ${rowsOf(id)}", null).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getInt(1), c.getString(2))) }
        }
        val w = writableDatabase
        w.beginTransaction()
        try {
            rows.forEach { (rowid, page, text) ->
                val l = labels.getOrNull(page) ?: return@forEach
                if (!text.startsWith("[")) w.execSQL("UPDATE chunks SET text=? WHERE rowid=?", arrayOf<Any>("[$l] $text", rowid))
            }
            // the passages changed, so their meaning vectors are made again
            w.execSQL("DELETE FROM vecs WHERE file_id=?", arrayOf<Any>(id))
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
        vecCache = null
    }

    /** Gives back space after books were removed or read again. */
    fun compact() {
        writableDatabase.execSQL("INSERT INTO chunks(chunks) VALUES('optimize')")
        writableDatabase.execSQL("VACUUM")
    }

    private fun clearChunks(id: Long) {
        forgetSearches()
        writableDatabase.execSQL("DELETE FROM bookindex WHERE file_id=?", arrayOf<Any>(id))
        writableDatabase.execSQL("DELETE FROM chunks WHERE ${rowsOf(id)}")
        writableDatabase.execSQL("UPDATE files SET c0=NULL, c1=NULL WHERE id=$id")
        writableDatabase.execSQL("DELETE FROM vecs WHERE file_id=?", arrayOf<Any>(id))
        vecCache = null
    }

    fun addChunk(db: SQLiteDatabase, fileId: Long, page: Int, text: String) =
        db.execSQL("INSERT INTO chunks(text, file_id, page) VALUES(?,?,?)", arrayOf<Any>(text, fileId, page))

    // ---------- learned from the books (no AI) ----------
    /** Abbreviations spelled out in [text], and index entries when it's a page of the book's own index. */
    fun learn(db: SQLiteDatabase, fileId: Long, text: String) {
        Learn.abbreviations(text).forEach { (a, f) ->
            db.execSQL("INSERT OR IGNORE INTO abbrevs(abbr, full, n) VALUES(?,?,0)", arrayOf<Any>(a, f))
            db.execSQL("UPDATE abbrevs SET n=n+1 WHERE abbr=? AND full=?", arrayOf<Any>(a, f))
        }
        if (Learn.isIndexPage(text)) Learn.indexEntries(text).forEach { (t, ps) ->
            db.execSQL("INSERT INTO bookindex(file_id, term, pages) VALUES(?,?,?)", arrayOf<Any>(fileId, t, ps.joinToString(",")))
        }
    }

    /** Once, for books read before the app learned: goes through the text already kept (no re-reading). */
    fun learnAll(stop: () -> Boolean = { false }) {
        val w = writableDatabase
        if (w.rawQuery("SELECT 1 FROM abbrevs LIMIT 1", null).use { it.moveToFirst() } || w.rawQuery("SELECT 1 FROM bookindex LIMIT 1", null).use { it.moveToFirst() }) return
        var last = 0L
        while (!stop()) {
            val batch = w.rawQuery("SELECT rowid, file_id, text FROM chunks WHERE rowid > ? ORDER BY rowid LIMIT 2000", arrayOf(last.toString())).use { c ->
                buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getLong(1), c.getString(2) ?: "")) }
            }
            if (batch.isEmpty()) break
            w.beginTransaction()
            try { batch.forEach { (_, f, t) -> learn(w, f, t.replace(LABEL, "")) }; w.setTransactionSuccessful() } finally { w.endTransaction() }
            last = batch.last().first
        }
    }

    /** Loads the learned abbreviations for [expand]: each one's 1–2 most common spellings-out, seen at least twice. */
    fun loadLearned() = runCatching {
        val m = HashMap<String, MutableList<String>>()
        readableDatabase.rawQuery("SELECT abbr, full FROM abbrevs WHERE n >= 2 ORDER BY abbr, n DESC", null).use { c ->
            while (c.moveToNext()) m.getOrPut(c.getString(0)) { ArrayList() }.let { l -> if (l.size < 2) l += c.getString(1) }
        }
        learned = m
    }

    /** Pages a book's own index gives for a question: (file id, PDF page). */
    private fun indexPages(core: List<String>, allowed: Set<Long>?): Set<Pair<Long, Int>> {
        val words = core.map { it.lowercase() }.filter { it.length >= 3 }.toSet()
        if (words.isEmpty()) return emptySet()
        val out = HashSet<Pair<Long, Int>>()
        val offs = books().associate { it.id to it.poffset }
        runCatching {
            for (w in words.filter { it.length >= 4 }.take(3)) readableDatabase.rawQuery("SELECT file_id, term, pages FROM bookindex WHERE term LIKE ? LIMIT 300",
                arrayOf(w.take(maxOf(4, w.length - 2)) + "%")).use { c ->
                while (c.moveToNext()) {
                    val f = c.getLong(0)
                    if (allowed != null && f !in allowed || !Learn.fits(c.getString(1), words)) continue
                    c.getString(2).split(',').mapNotNull { it.toIntOrNull() }.forEach { p -> out += f to p + (offs[f] ?: 0) }
                }
            }
        }
        return out
    }

    fun markDone(id: Long, pages: Int) = forgetSearches().let {
        writableDatabase.execSQL("UPDATE files SET done=1, pages=?, error=NULL WHERE id=?", arrayOf<Any>(pages, id)) }

    /** Stops trying this book (until "Read this book again") and keeps the reason and how far it got. */
    fun markFailed(id: Long, why: String) =
        writableDatabase.execSQL("UPDATE files SET done=1, pages=-1, error=? WHERE id=?", arrayOf<Any>(why.take(300), id))

    // ---------- meaning vectors ----------
    fun countMissingVecs(): Int = readableDatabase.rawQuery(
        "SELECT count(*) FROM chunks_docsize WHERE docid NOT IN (SELECT id FROM vecs)", null).use { it.moveToFirst(); it.getInt(0) }

    /** The next passages without a vector, after row [after]. (The small size list says which rows exist; the texts themselves needn't be gone through.) */
    fun missingVecs(limit: Int, after: Long = 0): List<Triple<Long, Long, String>> {
        val rows = readableDatabase.rawQuery("SELECT docid FROM chunks_docsize WHERE docid>$after AND docid NOT IN (SELECT id FROM vecs) ORDER BY docid LIMIT $limit", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }
        if (rows.isEmpty()) return emptyList()
        return readableDatabase.rawQuery("SELECT rowid, file_id, text FROM chunks WHERE rowid IN (${rows.joinToString(",")})", null).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getLong(1), c.getString(2) ?: "")) }
        }.sortedBy { it.first }
    }

    fun addVecs(rows: List<Triple<Long, Long, FloatArray>>) {
        val w = writableDatabase
        w.beginTransaction()
        try {
            rows.forEach { (id, fid, v) ->
                val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(v) }.array()
                w.execSQL("INSERT OR REPLACE INTO vecs(id, file_id, v) VALUES(?,?,?)", arrayOf<Any>(id, fid, b))
            }
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
        vecCache = null
    }

    /** Meaning vectors kept in memory as small whole numbers (-127..127): 4x less memory, same ranking. */
    @Volatile private var vecCache: VecIndex? = null

    /** Every passage's meaning vector, in plain arrays (see [VecIndex]): read once, kept until the library changes. */
    private fun vecs(): VecIndex? {
        vecCache?.let { return it }
        var vi: VecIndex? = null
        readableDatabase.rawQuery("SELECT id, file_id, v FROM vecs ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                val bytes = c.getBlob(2); if (bytes.isEmpty()) continue
                val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                val v = vi ?: VecIndex(fb.remaining(), 4096).also { vi = it }
                if (fb.remaining() != v.dim) continue
                v.add(c.getLong(0), c.getLong(1)) { fb.get(it) }
            }
        }
        return vi?.takeIf { it.size > 0 }?.trim()?.also { vecCache = it }
    }

    private fun vecRank(qv: FloatArray, allowed: Set<Long>?, k: Int): List<Long> = vecs()?.top(qv, k, allowed) ?: emptyList()

    // ---------- keyword ranking (BM25 from FTS4 matchinfo) ----------
    private fun bm25Rank(terms: List<String>, k: Int, only: Set<Long>? = null): List<Long> {
        if (terms.isEmpty()) return emptyList()
        val sql = "SELECT rowid, matchinfo(chunks,'pcnalx') FROM chunks WHERE chunks MATCH ?" +
            (if (only != null) " AND file_id IN (${only.joinToString(",").ifEmpty { "-1" }})" else "")
        val args = arrayOf(terms.joinToString(" OR "))
        val out = ArrayList<Pair<Long, Double>>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val b = ByteBuffer.wrap(c.getBlob(1)).order(ByteOrder.nativeOrder()).asIntBuffer()
                val p = b[0]; val cols = b[1]; val n = b[2].toDouble()
                val avg = b[3].toDouble().coerceAtLeast(1.0); val len = b[3 + cols].toDouble()
                var s = 0.0
                for (i in 0 until p) {
                    val x = 3 + 2 * cols + 3 * (i * cols) // phrase i, column 0 (text)
                    val tf = b[x].toDouble(); val df = b[x + 2].toDouble()
                    if (tf > 0) s += ln((n - df + 0.5) / (df + 0.5) + 1) * tf * 2.2 / (tf + 1.2 * (0.25 + 0.75 * len / avg))
                }
                out += c.getLong(0) to s
            }
        }
        return out.sortedByDescending { it.second }.take(k).map { it.first }
    }

    /**
     * Hybrid search: keyword (BM25) + meaning (vectors), merged with reciprocal-rank fusion,
     * then re-ranked by how close each passage's meaning is to the question.
     * Each hit also carries the passage right after it on the same page, for fuller context.
     */
    /** Recent searches (a follow-up about the same topic is instant); forgotten when the library changes. */
    private val recent = object : LinkedHashMap<String, List<Hit>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<Hit>>?) = size > 24
    }
    fun forgetSearches() = synchronized(recent) { recent.clear() }

    /**
     * The passages that best answer a question: word search and search by meaning find candidates, then [SearchKit]
     * weighs section titles, the kind of question and index-like pages, and [rerank] (if given) takes a sharper look.
     */
    fun search(q: String, qv: FloatArray?, shelves: Set<String>?, limit: Int = 5, core: List<String> = emptyList(), only: Set<Long>? = null,
               question: String = "", rerank: ((List<String>) -> FloatArray?)? = null, opts: SearchKit.Opts = SearchKit.Opts()): List<Hit> {
        val books = books().associateBy { it.id }
        // chosen books (filter → Choose books) win over the ticked folders
        val allowed = only ?: shelves?.ifEmpty { null }?.let { f -> books.values.filter { it.category in f }.map { it.id }.toSet() }
        val key = listOf(q, qv?.size, allowed?.sorted(), limit, core, question, rerank != null, opts).toString()
        synchronized(recent) { recent[key] }?.let { return it }
        val score = HashMap<Long, Double>()
        val kw = HashMap<Long, Double>()
        bm25Rank(terms(q), 80, allowed).forEachIndexed { r, id -> (1.0 / (60 + r)).let { score[id] = (score[id] ?: 0.0) + it; kw[id] = it } }
        if (qv != null) vecRank(qv, allowed, 60).forEachIndexed { r, id -> score[id] = (score[id] ?: 0.0) + 1.0 / (60 + r) }
        // the pages a book's own index lists for these words
        val indexed = indexPages(core.ifEmpty { terms(q) }, allowed)
        val vc = if (qv != null) vecs() else null
        val fit = Fit(core)
        val top = score.entries.sortedByDescending { it.value }.take(120)
        // every candidate's text in one go
        class Row(val fid: Long, val page: Int, val text: String)
        val rows = HashMap<Long, Row>()
        top.map { it.key }.chunked(400).forEach { ids ->
            readableDatabase.rawQuery("SELECT rowid, file_id, page, text FROM chunks WHERE rowid IN (" + ids.joinToString(",") + ")", null).use { c ->
                while (c.moveToNext()) rows[c.getLong(0)] = Row(c.getLong(1), c.getInt(2), c.getString(3))
            }
        }
        val base = top.mapNotNull { (id, s) ->
            val r = rows[id] ?: return@mapNotNull null
            if (books[r.fid] == null) return@mapNotNull null
            val vi = vc?.indexOf(id)?.takeIf { it >= 0 }
            val cos = vi?.let { i -> if (qv!!.size == vc.dim) vc.cosine(qv, i).toDouble() else 0.0 } ?: 0.0
            // books still being read have no meaning vectors yet: don't let that push them down
            val fair = if (qv != null && vi == null) kw[id] ?: 0.0 else 0.0
            id to s + fair + 0.03 * cos + fit.bonus(SearchKit.body(r.text)) + if (r.fid to r.page in indexed) 0.012 else 0.0
        }.sortedByDescending { it.second }.take(60)
        val cands = base.map { (id, sc) ->
            val r = rows[id]!!
            val m = LABEL.find(r.text)
            val label = m?.value?.trim()?.removePrefix("[")?.removeSuffix("]")?.let { if (junkLabel(it)) "" else labelParts(it) } ?: ""
            SearchKit.Cand(id, r.fid, r.page, if (m != null) r.text.substring(m.range.last + 1) else r.text, if (opts.labels) label else "", sc)
        }
        val picked = SearchKit.pick(SearchKit.rank(cands, question.ifBlank { q }, core.ifEmpty { SearchKit.words(q) }, opts, rerank), limit, opts)
        // the next passage of the same page, for fuller context
        val next = HashMap<Long, Row>()
        if (picked.isNotEmpty()) readableDatabase.rawQuery("SELECT rowid, file_id, page, text FROM chunks WHERE rowid IN (" +
            picked.joinToString(",") { (it.key + 1).toString() } + ")", null).use { c -> while (c.moveToNext()) next[c.getLong(0)] = Row(c.getLong(1), c.getInt(2), c.getString(3)) }
        val out = picked.mapNotNull { cd ->
            val r = rows[cd.key] ?: return@mapNotNull null; val bk = books[cd.fileId] ?: return@mapNotNull null
            val n = next[cd.key + 1]?.takeIf { it.fid == r.fid && it.page == r.page }?.text?.replace(LABEL, "") ?: ""
            Hit(r.fid, bk.name, bk.uri, r.page, cleanLabel(joinOverlap(r.text, n)), bk.kind, if (bk.poffset != 0 && r.page - bk.poffset > 0) r.page - bk.poffset else 0)
        }
        synchronized(recent) { recent[key] = out }
        return out
    }

    /** Fixes misspelled search words using the words that actually appear in your books. */
    fun spellFix(words: List<String>): Map<String, String> {
        val out = HashMap<String, String>()
        for (w in words.distinct()) {
            // a word with a digit is a value ("37kg", "500mg", "4-2-1"): never "corrected" into another value
            if (w.length < 4 || w.any { it.isDigit() }) continue
            val exists = runCatching {
                readableDatabase.rawQuery("SELECT 1 FROM chunks WHERE chunks MATCH ? LIMIT 1", arrayOf(w)).use { it.moveToFirst() }
            }.getOrDefault(true)
            if (exists) continue
            val p = w.take(2); val hi = p.dropLast(1) + (p.last() + 1)
            var best: String? = null; var bestD = 99; var bestN = 0
            runCatching {
                readableDatabase.rawQuery("SELECT term, documents FROM chunks_terms WHERE col='*' AND term >= ? AND term < ?", arrayOf(p, hi)).use { c ->
                    while (c.moveToNext()) {
                        val t = c.getString(0)
                        if (kotlin.math.abs(t.length - w.length) > 3) continue
                        val d = lev(w, t); val n = c.getInt(1)
                        if (d < bestD || (d == bestD && n > bestN)) { best = t; bestD = d; bestN = n }
                    }
                }
            }
            val b = best ?: continue
            if (bestD > (if (w.length < 6) 1 else 2)) continue
            // the index stores word stems ("diseas"); show the word as it appears in the book
            val shown = runCatching {
                readableDatabase.rawQuery("SELECT text FROM chunks WHERE chunks MATCH ? LIMIT 1", arrayOf(b)).use { c ->
                    if (c.moveToFirst()) Regex("(?i)\\b${Regex.escape(b)}[a-z]*").find(c.getString(0))?.value?.lowercase() else null
                }
            }.getOrNull() ?: b
            out[w] = shown
        }
        return out
    }

    /** Matches inside one book, by page/chapter, with a short snippet. */
    /** A match inside one book: page, its chapter/section label, snippet with the words between \u0001 and \u0002. */
    class Match(val page: Int, val label: String?, val snippet: String)

    /** Search inside one book. [phrase]: the words together, in order. [whole]: "diabetes" doesn't also find "diabetic". */
    fun findInBook(fileId: Long, q: String, phrase: Boolean = false, whole: Boolean = false): List<Match> {
        val t = terms(q); if (t.isEmpty()) return emptyList()
        val match = if (phrase) "\"" + t.joinToString(" ") + "\"" else t.joinToString(" ")
        val exact = if (whole) t.map { Regex("(?i)\\b${Regex.escape(it)}\\b") } else emptyList()
        return readableDatabase.rawQuery(
            "SELECT page, snippet(chunks, char(1), char(2), '…', 0, 16), text FROM chunks WHERE chunks MATCH ? AND file_id=CAST(? AS INTEGER) LIMIT 600",
            arrayOf(match, fileId.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val text = c.getString(2)
                    if (exact.isNotEmpty() && exact.any { !it.containsMatchIn(text) }) continue
                    val label = LABEL.find(text)?.value?.trim()?.removePrefix("[")?.removeSuffix("]")?.let { labelParts(it) }
                    add(Match(c.getInt(0), label, c.getString(1).replace(LABEL, "").replace('\n', ' ')))
                }
            }
        }.distinctBy { it.page }.sortedBy { it.page }
    }

    // ---------- reading: annotations, bookmarks, chapters ----------
    fun annots(fileId: Long): List<Annot> = readableDatabase.rawQuery(
        "SELECT id, file_id, page, type, data, text, note, color FROM annots WHERE file_id=? ORDER BY page, id", arrayOf(fileId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(Annot(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3), c.getString(4) ?: "", c.getString(5) ?: "", c.getString(6) ?: "", c.getInt(7))) }
    }

    fun addAnnot(a: Annot): Annot = a.copy(id = writableDatabase.insert("annots", null, ContentValues().apply {
        put("file_id", a.fileId); put("page", a.page); put("type", a.type); put("data", a.data); put("text", a.text)
        put("note", a.note); put("color", a.color); put("created", System.currentTimeMillis())
    }))

    fun setNote(id: Long, note: String) = writableDatabase.execSQL("UPDATE annots SET note=? WHERE id=?", arrayOf<Any>(note, id))
    fun updateAnnotData(id: Long, data: String) = writableDatabase.execSQL("UPDATE annots SET data=? WHERE id=?", arrayOf<Any>(data, id))
    fun deleteAnnot(id: Long) = writableDatabase.delete("annots", "id=?", arrayOf(id.toString()))

    fun bookmarks(fileId: Long): List<Bookmark> = readableDatabase.rawQuery(
        "SELECT id, file_id, page, title FROM bookmarks WHERE file_id=? ORDER BY page", arrayOf(fileId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(Bookmark(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3) ?: "")) }
    }

    fun addBookmark(fileId: Long, page: Int, title: String) = writableDatabase.insert("bookmarks", null, ContentValues().apply {
        put("file_id", fileId); put("page", page); put("title", title); put("created", System.currentTimeMillis())
    })

    fun deleteBookmark(id: Long) = writableDatabase.delete("bookmarks", "id=?", arrayOf(id.toString()))

    fun chapters(fileId: Long): List<Chapter> = readableDatabase.rawQuery(
        "SELECT id, file_id, page, title FROM chapters WHERE file_id=? ORDER BY page, id", arrayOf(fileId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(Chapter(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3) ?: "")) }
    }

    fun addChapter(fileId: Long, page: Int, title: String) = writableDatabase.insert("chapters", null, ContentValues().apply {
        put("file_id", fileId); put("page", page); put("title", title)
    })

    fun replaceChapters(fileId: Long, list: List<Pair<Int, String>>) {
        val w = writableDatabase
        w.beginTransaction()
        try {
            w.delete("chapters", "file_id=?", arrayOf(fileId.toString()))
            list.forEach { (p, t) -> addChapter(fileId, p, t) }
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
    }

    fun deleteChapter(id: Long) = writableDatabase.delete("chapters", "id=?", arrayOf(id.toString()))

    // ---------- chat history ----------
    fun chats(): List<ChatInfo> = readableDatabase.rawQuery("SELECT id, title, updated FROM chats ORDER BY updated DESC LIMIT 100", null).use { c ->
        buildList { while (c.moveToNext()) add(ChatInfo(c.getLong(0), c.getString(1), c.getLong(2))) }
    }

    fun newChat(title: String): Long = writableDatabase.insert("chats", null, ContentValues().apply {
        put("title", title); put("updated", System.currentTimeMillis())
    })

    fun addMsg(chat: Long, m: StoredMsg) {
        writableDatabase.insert("msgs", null, ContentValues().apply {
            put("chat_id", chat); put("user", if (m.user) 1 else 0); put("text", m.text)
            put("sources", hitsToJson(m.sources)); put("terms", JSONArray(m.terms).toString()); put("compare", if (m.compare) 1 else 0); put("figure", m.figure)
        })
        writableDatabase.execSQL("UPDATE chats SET updated=? WHERE id=?", arrayOf<Any>(System.currentTimeMillis(), chat))
    }

    fun loadMsgs(chat: Long): List<StoredMsg> = readableDatabase.rawQuery(
        "SELECT user, text, sources, terms, compare, figure FROM msgs WHERE chat_id=? ORDER BY id", arrayOf(chat.toString())).use { c ->
        buildList {
            while (c.moveToNext()) add(StoredMsg(c.getInt(0) == 1, c.getString(1), hitsFromJson(c.getString(2)),
                runCatching { JSONArray(c.getString(3)).let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList()),
                c.getInt(4) == 1, if (c.isNull(5)) -1 else c.getInt(5)))
        }
    }

    fun deleteChat(id: Long) {
        writableDatabase.delete("msgs", "chat_id=?", arrayOf(id.toString()))
        writableDatabase.delete("chats", "id=?", arrayOf(id.toString()))
    }

    // ---------- saved answers ----------
    fun saved(): List<SavedItem> = readableDatabase.rawQuery("SELECT id, question, answer, sources, created, figure FROM saved ORDER BY created DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(SavedItem(c.getLong(0), c.getString(1), c.getString(2), hitsFromJson(c.getString(3)), c.getLong(4), if (c.isNull(5)) -1 else c.getInt(5))) }
    }

    fun addSaved(q: String, a: String, sources: List<Hit>, figure: Int = -1): Long = writableDatabase.insert("saved", null, ContentValues().apply {
        put("question", q); put("answer", a); put("sources", hitsToJson(sources)); put("created", System.currentTimeMillis()); put("figure", figure)
    })

    fun deleteSaved(id: Long) = writableDatabase.delete("saved", "id=?", arrayOf(id.toString()))

    companion object {
        /** The "[Chapter › Section] " put in front of passages. */
        val LABEL = Regex("^\\[[^\\]]{0,200}\\]\\s*")
        private val FIRST_NUMBER = Regex("^\\s*(\\d{1,4})(?!\\d)")
        private val LAST_NUMBER = Regex("(?<!\\d)(\\d{1,4})\\s*$")
        private val PART_WORD = Regex("^\\s*(chapter|chap\\.?|section|part)\\b")
        private val NOT_PLAIN = Regex("[^a-z0-9]+")
        private val JUNK_LABEL = Regex("(?i)\\.(indd|pdf|docx?|qxd|xml)\\b|_v\\d|\\d{6,}|[a-z0-9]+_[a-z0-9]+_")
        fun hitsToJson(h: List<Hit>) = JSONArray().apply {
            h.forEach { put(JSONObject().put("f", it.fileId).put("b", it.book).put("u", it.uri).put("p", it.page).put("t", it.text).put("k", it.kind).put("pp", it.printed)) }
        }.toString()

        fun hitsFromJson(s: String?): List<Hit> = runCatching {
            val a = JSONArray(s ?: "[]")
            List(a.length()) { i -> a.getJSONObject(i).let { o -> Hit(o.getLong("f"), o.getString("b"), o.getString("u"), o.getInt("p"), o.getString("t"), o.optString("k", "pdf"), o.optInt("pp", 0)) } }
        }.getOrDefault(emptyList())

        val STOP = setOf("the", "of", "and", "or", "to", "in", "is", "are", "was", "be", "for", "on", "by", "with", "an",
            "what", "which", "how", "does", "do", "can", "should", "when", "why", "who", "where", "it", "its", "as", "at",
            "me", "my", "give", "tell", "about", "this", "that", "from", "there", "any", "much", "many", "please", "use", "used",
            "them", "they", "those", "these", "also", "then", "than", "if", "so", "you", "your",
            // request words: they say what you want done, not what to find
            "show", "explain", "describe", "list", "summarize", "discuss", "provide", "help", "know", "want", "need",
            "would", "could", "let", "see", "look", "find", "regarding", "kindly")

        fun terms(q: String) = Regex("[a-z0-9]+").findAll(q.lowercase()).map { it.value }
            .filter { it.length > 1 && it !in STOP }.distinct().take(24).toList()

        /** Common study-question words and the other ways books phrase them (any subject). */
        private val SYN = mapOf(
            "symptom" to "signs manifestations presentation features clinical",
            "sign" to "symptoms manifestations features",
            "treatment" to "management therapy treat intervention", "treat" to "management therapy treatment",
            "manage" to "management treatment therapy", "management" to "treatment therapy",
            "cause" to "etiology causes factors origin", "etiology" to "causes",
            "diagnosis" to "diagnostic criteria diagnose test", "diagnose" to "diagnosis diagnostic criteria",
            "dose" to "dosage mg dosing", "dosage" to "dose dosing",
            "definition" to "defined define refers meaning", "define" to "definition defined", "meaning" to "definition defined",
            "complication" to "complications sequelae adverse", "prevent" to "prevention preventive prophylaxis",
            "prevention" to "preventive prophylaxis", "risk" to "factors predictors", "effect" to "effects adverse reactions",
            "difference" to "versus compared differ", "advantage" to "benefits advantages", "disadvantage" to "limitations drawbacks",
            "example" to "examples instance", "step" to "steps procedure process", "process" to "steps procedure",
            "type" to "types classification kinds", "classification" to "types classified", "function" to "role functions",
            "importance" to "significance role", "summary" to "overview key", "test" to "laboratory investigation diagnostic",
            "algorithm" to "flowchart steps approach protocol recommendations recommended management box appendix pathway",
            "flowchart" to "algorithm steps box figure", "protocol" to "algorithm recommendations steps",
            "chart" to "figure table", "table" to "figure chart", "figure" to "diagram chart illustration",
            "picture" to "figure diagram image illustration", "image" to "figure diagram", "diagram" to "figure illustration",
            "guideline" to "recommendations recommended", "recommendation" to "recommended guidelines",
            // medical words and abbreviations books use instead of the question's words
            "diabetes" to "dm diabetic hyperglycemia glycemic hypoglycemic antidiabetic", "dm" to "diabetes diabetic", "diabetic" to "diabetes dm",
            "hypertension" to "htn hpn blood pressure antihypertensive", "htn" to "hypertension", "hpn" to "hypertension",
            "drug" to "drugs medication medications agents", "medication" to "drug drugs agents", "medicine" to "drug medication",
            "regimen" to "dose dosing", "modality" to "management therapy treatment options",
            "heart" to "cardiac", "cardiac" to "heart", "kidney" to "renal", "renal" to "kidney", "liver" to "hepatic", "hepatic" to "liver",
            "lung" to "pulmonary", "pulmonary" to "lung", "stroke" to "cva cerebrovascular", "mi" to "myocardial infarction",
            "hf" to "heart failure", "chf" to "heart failure", "ckd" to "chronic kidney disease", "aki" to "acute kidney injury",
            "copd" to "chronic obstructive pulmonary", "uti" to "urinary tract infection", "tb" to "tuberculosis", "tuberculosis" to "tb ptb",
            "fever" to "febrile pyrexia", "febrile" to "fever", "child" to "children childn pediatric infant", "children" to "child childn pediatric",
            "pediatric" to "children child infant", "pregnancy" to "pregnant gestational obstetric", "antibiotic" to "antibiotics antimicrobial antibacterial",
            "adverse" to "side effects toxicity", "side" to "adverse", "edema" to "oedema", "oedema" to "edema", "anemia" to "anaemia",
            "hemorrhage" to "haemorrhage bleeding", "bleeding" to "hemorrhage haemorrhage",
            "overweight" to "overwt obese obesity", "obese" to "overwt obesity overweight", "patient" to "pt pts", "patients" to "pt pts",
            "weeks" to "wk wks", "week" to "wk", "years" to "yr yrs", "injection" to "inj", "tablet" to "tab", "elderly" to "geriatric older",
        )

        /** The question plus other words the books may use for the same idea. */
        /** Abbreviations learned from the books (abbreviation → its spellings-out). */
        @Volatile var learned: Map<String, List<String>> = emptyMap()

        fun expand(q: String): String {
            val ts = terms(q)
            val extra = ts.flatMap { t -> (SYN[t] ?: SYN[t.removeSuffix("s")] ?: SYN[t.removeSuffix("es")] ?: "").split(' ') }
            // "DHF" → "dengue haemorrhagic fever", and the other way round when the full name is asked
            val lq = " " + q.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ") + " "
            val ab = ts.flatMap { learned[it].orEmpty() } + learned.entries.filter { (_, fs) -> fs.any { lq.contains(" $it ") } }.map { it.key }
            return (q + " " + extra.joinToString(" ") + " " + ab.joinToString(" ")).trim().replace(Regex("\\s+"), " ")
        }

        /** Edit distance (how many letters differ). */
        fun lev(a: String, b: String): Int {
            var prev = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val cur = IntArray(b.length + 1); cur[0] = i
                for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = cur
            }
            return prev[b.length]
        }

        fun applyFixes(s: String, fixes: Map<String, String>) =
            fixes.entries.fold(s) { acc, (bad, good) -> acc.replace(Regex("(?i)\\b${Regex.escape(bad)}\\b"), good) }

        /**
         * How well a passage fits the question itself (not the widened search words):
         * covers most of its words, has them as a phrase, has them as a title; index and contents pages score lower.
         */
        class Fit(core: List<String>) {
            private val groups = core.distinct().take(8).map { t ->
                (listOf(t) + terms(expand(t))).distinct().map { Regex.escape(it.take(maxOf(4, it.length - 2))) }.joinToString("|")
            }
            private val each = groups.map { Regex("(?i)\\b(?:$it)") }
            private val phrase = if (groups.size >= 2) Regex("(?i)\\b" + groups.joinToString("\\w*\\W+(?:\\w+\\W+)?") { "(?:$it)" }) else null
            fun bonus(text: String): Double {
                if (groups.isEmpty() || text.isEmpty()) return 0.0
                val cover = each.count { it.containsMatchIn(text) }.toDouble() / each.size
                val ph = phrase?.find(text)
                val title = ph != null && ph.range.first < 160
                return 0.025 * cover + (if (ph != null) 0.02 else 0.0) + (if (title) 0.012 else 0.0) - (if (indexLike(text)) 0.03 else 0.0)
            }
        }

        /** Index, contents and reference-list pages: lots of page numbers, few sentences. */
        fun indexLike(t: String): Boolean {
            val nums = Regex("\\b\\d{1,4}\\b").findAll(t).count()
            val words = Regex("\\p{L}{3,}").findAll(t).count().coerceAtLeast(1)
            val lists = Regex("\\d+\\s*[,\u2013-]\\s*\\d+").findAll(t).count()
            val sentences = Regex("[a-z]{3,}[.;:]\\s").findAll(t).count()
            // a dosing paragraph is full of numbers too, but they come with units: that's an answer, not an index
        val doses = Regex("(?i)\\b\\d+(?:\\.\\d+)?\\s*(?:mg|ml|g|mcg|units?|mmol|meq|%|kg|hours?|days?)\\b").findAll(t).count()
        if (doses >= 3) return SearchKit.junk(t) >= 0.6
        return (nums.toDouble() / words > 0.3 && sentences < 3) || lists >= 8 ||
                (Regex("(?i)\\b(index|contents)\\b").containsMatchIn(t.take(80)) && nums > 10)
        }

        /**
         * Joins two neighbouring passages. Each passage repeats the last sentence of the one before
         * (so nothing is lost at a cut); that shared sentence is kept once.
         */
        fun joinOverlap(a: String, b0: String): String {
            val b = b0.replace(LABEL, "").trim()
            if (b.isEmpty()) return a.trim()
            for (k in minOf(320, b.length, a.length) downTo 15) if (a.endsWith(b.substring(0, k))) return (a + b.substring(k)).trim()
            // a very short shared line ("Introduction") counts only when it is a whole line or sentence
            for (k in minOf(14, b.length, a.length) downTo 4) if (a.endsWith(b.substring(0, k)) && (k == b.length || b[k].isWhitespace()) &&
                a.substring(0, a.length - k).trimEnd(' ').lastOrNull().let { it == null || it == '\n' || it == '.' }) return (a + b.substring(k)).trim()
            return (a.trimEnd() + " " + b).trim()
        }

        /** Labels that are really file names from the publisher's layout ("07_MPG-PH_HowToUse_20230815_v6"). */
        fun junkLabel(l: String) = JUNK_LABEL.containsMatchIn(l) ||
            l.none { it.isLetter() }

        /** Removes a junk "[label] " from the start of a passage. */
        fun cleanLabel(t: String): String {
            val m = LABEL.find(t) ?: return t
            val inner = m.value.trim().removePrefix("[").removeSuffix("]")
            if (junkLabel(inner)) return t.substring(m.range.last + 1)
            val tidy = labelParts(inner)
            return if (tidy == inner) t else "[" + tidy + "] " + t.substring(m.range.last + 1)
        }

        /** Drops a label part that only repeats the one before it ("Chapter 765 – Bites › 765 - Bites" → "Chapter 765 – Bites"). */
        private val NO_NAME = setOf("cover", "front cover", "back cover", "title page", "half title", "copyright", "copyright page")
        fun labelParts(label: String): String {
            fun key(p: String) = p.lowercase().replace(PART_WORD, "").replace(NOT_PLAIN, " ").trim()
            val out = ArrayList<String>()
            for (p in label.split(" › ")) {
                val k = key(p)
                if (k.isEmpty() || k in NO_NAME || out.any { key(it) == k }) continue
                out += p.trim()
            }
            return out.joinToString(" › ")
        }

        /** Edition number from a book's name: "22nd Ed", "3E", "3-Ed", "20th". */
        fun edition(name: String): Int? =
            (Regex("(?i)(\\d{1,2})\\s*[-_ ]?(?:ed|edn|edition|e)\\b").find(name) ?: Regex("(?i)\\b(\\d{1,2})(?:st|nd|rd|th)\\b").find(name))
                ?.groupValues?.get(1)?.toIntOrNull()

        private val GENERIC = setOf("textbook", "principles", "manual", "handbook", "essentials", "clinical", "guide", "edition",
            "review", "medicine", "oxford", "practice", "fundamentals", "introduction", "basic", "current", "vol", "volume")
        /** The book "family", so different editions of the same title can be spotted ("harrison"). */
        fun family(name: String): String? =
            Regex("[a-z]{4,}").findAll(name.lowercase()).map { it.value }.firstOrNull { it !in GENERIC }

        /** Loose match so "dose" also highlights "doses"/"dosing". */
        fun matches(word: String, term: String): Boolean {
            val w = word.lowercase()
            return if (term.length <= 4) w == term else w.startsWith(term.take(maxOf(4, term.length - 2)))
        }
    }
}
