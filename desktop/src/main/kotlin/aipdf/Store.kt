package aipdf

import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** [name]: the title shown (your own name for the book if you renamed it); [file]: the file's own name. */
data class Book(val id: Long, val path: String, val name: String, val category: String, val pages: Int, val done: Boolean, val kind: String, val poffset: Int = 0,
                val file: String = name, val shelf: String? = null)
data class Hit(val fileId: Long, val book: String, val path: String, val page: Int, val text: String, val kind: String, val printed: Int = 0)

/** Library index in SQLite: one row per book + a full-text (FTS5, BM25-ranked) table of page chunks. */
class Store(dbFile: File) : NoteStore {
    internal val c: Connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.path}").apply {
        createStatement().use { s ->
            s.executeUpdate("CREATE TABLE IF NOT EXISTS files(id INTEGER PRIMARY KEY, path TEXT UNIQUE, name TEXT, category TEXT, modified INTEGER, size INTEGER, pages INTEGER DEFAULT 0, done INTEGER DEFAULT 0, kind TEXT)")
            s.executeUpdate("CREATE VIRTUAL TABLE IF NOT EXISTS chunks USING fts5(text, file_id UNINDEXED, page UNINDEXED, tokenize='porter')")
            s.executeUpdate("CREATE VIRTUAL TABLE IF NOT EXISTS chunks_terms USING fts5vocab(chunks, 'row')")
            // printed page number = PDF page - poffset (NULL = not worked out yet)
            runCatching { s.executeUpdate("ALTER TABLE files ADD COLUMN poffset INTEGER") }
            // your own name for a book (the file keeps its name)
            runCatching { s.executeUpdate("ALTER TABLE files ADD COLUMN title TEXT") }
            // the subject worked out from the text (NULL: not looked at yet, '': not clear), and the folder you chose yourself
            runCatching { s.executeUpdate("ALTER TABLE files ADD COLUMN subject TEXT") }
            runCatching { s.executeUpdate("ALTER TABLE files ADD COLUMN shelf TEXT") }
            // 1 = words cut at line ends have been joined
            runCatching { s.executeUpdate("ALTER TABLE files ADD COLUMN mended INTEGER DEFAULT 0") }
            // the first and last row of a book's passages (see rowsOf); NULL: not known
            runCatching { s.executeUpdate("ALTER TABLE files ADD COLUMN c0 INTEGER") }
            runCatching { s.executeUpdate("ALTER TABLE files ADD COLUMN c1 INTEGER") }
            // learned while reading: abbreviations spelled out in the books, and the books' own index entries
            s.executeUpdate("CREATE TABLE IF NOT EXISTS abbrevs(abbr TEXT, full TEXT, n INTEGER DEFAULT 0, PRIMARY KEY(abbr, full))")
            s.executeUpdate("CREATE TABLE IF NOT EXISTS bookindex(file_id INTEGER, term TEXT, pages TEXT)")
            s.executeUpdate("CREATE INDEX IF NOT EXISTS bookindex_term ON bookindex(term)")
            // section titles per page ("Dengue › Treatment"), from each book's contents
            s.executeUpdate("CREATE TABLE IF NOT EXISTS plabels(file_id INTEGER, page INTEGER, label TEXT, PRIMARY KEY(file_id, page))")
            s.executeUpdate("CREATE TABLE IF NOT EXISTS labelled(file_id INTEGER PRIMARY KEY)")
            // notebooks: pages you type and write on
            s.executeUpdate("CREATE TABLE IF NOT EXISTS notebooks(id INTEGER PRIMARY KEY, name TEXT, paper TEXT, created INTEGER)")
            s.executeUpdate("CREATE TABLE IF NOT EXISTS npages(id INTEGER PRIMARY KEY, notebook INTEGER, idx INTEGER, text TEXT, ink TEXT)")
            // version 2: Word files are read with their layout (same sections as the reader shows): read them again
            val v = s.executeQuery("PRAGMA user_version").use { it.next(); it.getInt(1) }
            if (v < 2) { s.executeUpdate("UPDATE files SET done=0 WHERE kind='docx'"); s.executeUpdate("PRAGMA user_version=2") }
        }
    }

    // ---------- where a book's passages are ----------
    /** The condition for "passages of this book": with its rows, so SQLite needn't read through the whole library for it. */
    @Synchronized internal fun rowsOf(id: Long): String = c.createStatement().use { s ->
        s.executeQuery("SELECT c0, c1 FROM files WHERE id=$id AND c0 IS NOT NULL").use { r -> if (r.next()) "rowid>=${r.getLong(1)} AND rowid<=${r.getLong(2)} AND file_id=$id" else "file_id=$id" }
    }
    private fun lastRow(): Long = c.createStatement().use { s -> s.executeQuery("SELECT max(id) FROM chunks_docsize").use { if (it.next()) it.getLong(1) else 0L } }
    /** Finds the rows of books read by an earlier version: one look through the library for all of them. */
    @Synchronized fun findRows() {
        val none = c.createStatement().use { s -> s.executeQuery("SELECT 1 FROM files WHERE c0 IS NULL AND done=1 LIMIT 1").use { !it.next() } }
        if (none) return
        val rows = c.createStatement().use { s -> s.executeQuery("SELECT file_id, min(rowid), max(rowid) FROM chunks GROUP BY file_id").use { r ->
            buildList { while (r.next()) add(Triple(r.getLong(1), r.getLong(2), r.getLong(3))) } } }
        rows.forEach { (id, a, b) -> exec("UPDATE files SET c0=?, c1=? WHERE id=? AND c0 IS NULL", a, b, id) }
        // nothing kept for these (couldn't be read)
        exec("UPDATE files SET c0=1, c1=0 WHERE c0 IS NULL AND done=1")
    }

    /** Settings → Sort books by subject: "off", "loose" (only books not in a subfolder) or "all". */
    @Volatile var sortMode = "loose"
    /** The folder you chose for a book; null goes back to its own folder or subject. */
    @Synchronized fun setShelf(id: Long, folder: String?) = c.prepareStatement("UPDATE files SET shelf=? WHERE id=?").use { p -> p.setString(1, folder); p.setLong(2, id); p.executeUpdate() }
    @Synchronized fun needMending(): List<Long> = c.prepareStatement("SELECT id FROM files WHERE done=1 AND pages>0 AND kind='pdf' AND mended=0").use { p ->
        p.executeQuery().use { r -> buildList { while (r.next()) add(r.getLong(1)) } }
    }
    /** Joins words cut at line ends ("can-cer") and removes unreadable dotted lines in a book already read, so a search finds them. Nothing is read again. */
    @Synchronized fun mend(id: Long) {
        fun each(f: (Long, String) -> Unit) = c.prepareStatement("SELECT rowid, text FROM chunks WHERE ${rowsOf(id)}").use { p ->
            p.executeQuery().use { r -> while (r.next()) f(r.getLong(1), r.getString(2) ?: "") }
        }
        runCatching {
            val words = BookText.Words(); each { _, t -> words.add(t) }
            val fixed = ArrayList<Pair<Long, String>>()
            each { row, t -> val n = words.mend(BookText.dots(t)); if (n != t) fixed += row to n }
            c.autoCommit = false
            try { fixed.forEach { (row, t) -> exec("UPDATE chunks SET text=? WHERE rowid=?", t, row) }; c.commit() } catch (e: Exception) { c.rollback(); throw e } finally { c.autoCommit = true }
        }
        exec("UPDATE files SET mended=1 WHERE id=?", id); recent.clear()
    }
    @Synchronized fun needSubject(): List<Pair<Long, String>> = c.prepareStatement("SELECT id, name FROM files WHERE done=1 AND subject IS NULL").use { p ->
        p.executeQuery().use { r -> buildList { while (r.next()) add(r.getLong(1) to (r.getString(2) ?: "")) } }
    }
    @Synchronized fun setSubject(id: Long, subject: String) = exec("UPDATE files SET subject=? WHERE id=?", subject, id)
    /** About 150 passages from all through a book (for working out its subject). */
    @Synchronized fun sample(id: Long): List<String> {
        val n = c.prepareStatement("SELECT count(*) FROM chunks WHERE ${rowsOf(id)}").use { p -> p.executeQuery().use { it.next(); it.getInt(1) } }
        val step = ((n + 149) / 150).coerceAtLeast(1)
        return c.prepareStatement("SELECT text FROM chunks WHERE ${rowsOf(id)} AND rowid % $step = 0 LIMIT 160").use { p ->
            p.executeQuery().use { r -> buildList { while (r.next()) add(r.getString(1) ?: "") } }
        }
    }

    @Synchronized fun books(): List<Book> = c.prepareStatement(
        "SELECT id,path,COALESCE(NULLIF(title,''),name) AS shown,category,pages,done,kind,poffset,name,subject,shelf FROM files ORDER BY shown COLLATE NOCASE").use { p ->
        p.executeQuery().use { r -> buildList { while (r.next()) add(Book(r.getLong(1), r.getString(2), r.getString(3), SubjectKit.shownIn(r.getString(4) ?: SubjectKit.LOOSE, r.getString(10), r.getString(11), sortMode), r.getInt(5), r.getInt(6) == 1, r.getString(7) ?: "pdf", r.getInt(8), r.getString(9) ?: "", r.getString(11))) } }
    }

    /** Your own name for a book; blank goes back to the file's name. */
    @Synchronized fun rename(id: Long, title: String?) = c.prepareStatement("UPDATE files SET title=? WHERE id=?").use { p ->
        p.setString(1, title?.trim()?.ifBlank { null }); p.setLong(2, id); p.executeUpdate()
    }

    /** The text of a book's first pages (for suggesting its title). */
    @Synchronized fun firstText(id: Long, pages: Int = 4): String = c.prepareStatement("SELECT text FROM chunks WHERE ${rowsOf(id)} AND page<=? ORDER BY rowid LIMIT 8").use { p ->
        p.setInt(1, pages)
        p.executeQuery().use { r -> buildString { while (r.next() && length < 2000) append(r.getString(1)).append('\n') } }
    }

    /** Returns the file id if it needs (re)indexing, or null if already up to date. */
    @Synchronized fun upsert(path: String, name: String, cat: String, modified: Long, size: Long, kind: String): Long? {
        c.prepareStatement("SELECT id, modified, size, done FROM files WHERE path=?").use { p ->
            p.setString(1, path)
            p.executeQuery().use { r ->
                if (r.next()) {
                    val id = r.getLong(1)
                    if (r.getLong(2) == modified && r.getLong(3) == size && r.getInt(4) == 1) {
                        exec("UPDATE files SET name=?, category=? WHERE id=?", name, cat, id); return null
                    }
                    clear(id)
                    exec("UPDATE files SET name=?,category=?,modified=?,size=?,done=0,pages=0,kind=?,poffset=NULL,subject=NULL,mended=0 WHERE id=?", name, cat, modified, size, kind, id)
                    return id
                }
            }
        }
        exec("INSERT INTO files(path,name,category,modified,size,kind) VALUES(?,?,?,?,?,?)", path, name, cat, modified, size, kind)
        return c.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
    }

    @Synchronized fun removeMissing(keep: Set<String>) =
        books().filter { it.path !in keep }.forEach { clear(it.id); exec("DELETE FROM files WHERE id=?", it.id) }

    @Synchronized private fun clear(id: Long) {
        exec("DELETE FROM chunks WHERE ${rowsOf(id)}"); exec("UPDATE files SET c0=NULL, c1=NULL WHERE id=?", id)
        exec("DELETE FROM plabels WHERE file_id=?", id); exec("DELETE FROM labelled WHERE file_id=?", id)
        recent.clear()
        runCatching { exec("DELETE FROM vecs WHERE file_id=?", id) }; vecCache = null
    }

    // ---------- meaning vectors (search by meaning) ----------
    @Synchronized fun countMissingVecs(): Int = c.createStatement().use { st ->
        st.executeQuery("SELECT count(*) FROM chunks_docsize WHERE id NOT IN (SELECT id FROM vecs)").use { it.next(); it.getInt(1) }
    }
    @Synchronized fun countVecs(): Int = runCatching { c.createStatement().use { st -> st.executeQuery("SELECT count(*) FROM vecs").use { it.next(); it.getInt(1) } } }.getOrDefault(0)
    /** The next passages without a vector. (The small size list says which rows exist; the texts themselves needn't be gone through.) */
    @Synchronized fun missingVecs(limit: Int): List<Triple<Long, Long, String>> = c.prepareStatement(
        "SELECT rowid, file_id, text FROM chunks WHERE rowid IN (SELECT id FROM chunks_docsize WHERE id NOT IN (SELECT id FROM vecs) ORDER BY id LIMIT ?)").use { p ->
        p.setInt(1, limit); p.executeQuery().use { r -> buildList { while (r.next()) add(Triple(r.getLong(1), r.getLong(2), r.getString(3))) } }
    }
    @Synchronized fun addVecs(rows: List<Triple<Long, Long, FloatArray>>) {
        c.autoCommit = false
        try {
            c.prepareStatement("INSERT OR REPLACE INTO vecs(id, file_id, v) VALUES(?,?,?)").use { p ->
                rows.forEach { (id, fid, v) ->
                    val b = java.nio.ByteBuffer.allocate(v.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(v) }.array()
                    p.setLong(1, id); p.setLong(2, fid); p.setBytes(3, b); p.addBatch()
                }
                p.executeBatch()
            }
            c.commit()
        } catch (e: Exception) { c.rollback(); throw e } finally { c.autoCommit = true }
        vecCache = null
    }

    /** Every passage's meaning vector, in plain arrays (see [VecIndex]): read once, kept until the library changes. */
    @Volatile private var vecCache: VecIndex? = null
    private fun vecs(): VecIndex? {
        vecCache?.let { return it }
        var vi: VecIndex? = null
        runCatching {
            c.createStatement().use { st -> st.executeQuery("SELECT id, file_id, v FROM vecs ORDER BY id").use { r ->
                while (r.next()) {
                    val bytes = r.getBytes(3) ?: continue; if (bytes.isEmpty()) continue
                    val fb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    val v = vi ?: VecIndex(fb.remaining(), 4096).also { vi = it }
                    if (fb.remaining() != v.dim) continue
                    v.add(r.getLong(1), r.getLong(2)) { fb.get(it) }
                }
            } }
        }
        return vi?.takeIf { it.size > 0 }?.trim()?.also { vecCache = it }
    }

    @Synchronized fun addPages(id: Long, pages: List<Pair<Int, List<String>>>) {
        c.autoCommit = false
        try {
            val a = lastRow() + 1
            c.prepareStatement("INSERT INTO chunks(text, file_id, page) VALUES(?,?,?)").use { p ->
                for ((page, chunks) in pages) for (t in chunks) { p.setString(1, t); p.setLong(2, id); p.setInt(3, page); p.addBatch() }
                p.executeBatch()
            }
            val b = lastRow()
            if (b >= a) exec("UPDATE files SET c0=min(ifnull(c0,?),?), c1=max(ifnull(c1,?),?) WHERE id=?", a, a, b, b, id)
            // abbreviations spelled out on the pages, and the book's own index entries
            for ((_, chunks) in pages) runCatching { learn(id, chunks.joinToString("\n")) }
            c.commit()
        } catch (e: Exception) { c.rollback(); throw e } finally { c.autoCommit = true }
    }

    // ---------- learned from the books (no AI) ----------
    private fun learn(fileId: Long, text: String) {
        Learn.abbreviations(text).forEach { (a, f) ->
            exec("INSERT OR IGNORE INTO abbrevs(abbr, full, n) VALUES(?,?,0)", a, f); exec("UPDATE abbrevs SET n=n+1 WHERE abbr=? AND full=?", a, f)
        }
        if (Learn.isIndexPage(text)) Learn.indexEntries(text).forEach { (t, ps) -> exec("INSERT INTO bookindex(file_id, term, pages) VALUES(?,?,?)", fileId, t, ps.joinToString(",")) }
    }

    /** Once, for books read before the app learned: goes through the text already kept (no re-reading). */
    @Synchronized fun learnAll(stop: () -> Boolean = { false }) {
        val any = c.createStatement().use { s -> s.executeQuery("SELECT (SELECT count(*) FROM abbrevs) + (SELECT count(*) FROM bookindex)").use { it.next(); it.getInt(1) } }
        if (any > 0) return
        var last = 0L
        while (!stop()) {
            val batch = c.prepareStatement("SELECT rowid, file_id, page, text FROM chunks WHERE rowid > ? ORDER BY rowid LIMIT 4000").use { p ->
                p.setLong(1, last); p.executeQuery().use { r -> buildList { while (r.next()) add(listOf(r.getLong(1), r.getLong(2), r.getInt(3).toLong()) to (r.getString(4) ?: "")) } }
            }
            if (batch.isEmpty()) break
            c.autoCommit = false
            try {
                // a page at a time (an index page is several passages)
                batch.groupBy { it.first[1] to it.first[2] }.forEach { (k, l) -> learn(k.first, l.joinToString("\n") { it.second }) }
                c.commit()
            } catch (e: Exception) { c.rollback(); throw e } finally { c.autoCommit = true }
            last = batch.last().first[0]
        }
        loadLearned()
    }

    /** Loads the learned abbreviations for [TextUtil.expand]: each one's 1–2 most common spellings-out, seen at least twice. */
    @Synchronized fun loadLearned() = runCatching {
        val m = HashMap<String, MutableList<String>>()
        c.createStatement().use { s -> s.executeQuery("SELECT abbr, full FROM abbrevs WHERE n >= 2 ORDER BY abbr, n DESC").use { r ->
            while (r.next()) m.getOrPut(r.getString(1)) { ArrayList() }.let { l -> if (l.size < 2) l += r.getString(2) }
        } }
        TextUtil.learned = m
    }

    /** Pages a book's own index gives for a question: (file id, PDF page). */
    private fun indexPages(core: List<String>, allowed: Set<Long>?, books: Map<Long, Book>): Set<Pair<Long, Int>> {
        val words = core.map { it.lowercase() }.filter { it.length >= 3 }.toSet()
        val out = HashSet<Pair<Long, Int>>()
        runCatching {
            for (w in words.filter { it.length >= 4 }.take(3)) c.prepareStatement("SELECT file_id, term, pages FROM bookindex WHERE term LIKE ? LIMIT 300").use { p ->
                p.setString(1, w.take(maxOf(4, w.length - 2)) + "%")
                p.executeQuery().use { r -> while (r.next()) {
                    val f = r.getLong(1)
                    if (allowed != null && f !in allowed || !Learn.fits(r.getString(2), words)) continue
                    r.getString(3).split(',').mapNotNull { it.toIntOrNull() }.forEach { pg -> out += f to pg + (books[f]?.poffset ?: 0) }
                } }
            }
        }
        return out
    }

    /** Word and EPUB books are read again (once, after an update that reads them better). */
    @Synchronized fun rereadText() { exec("UPDATE files SET done=0 WHERE kind IN ('docx','epub')") }

    // ---------- notebooks ----------
    @Synchronized override fun notebooks(): List<Notebook> = c.prepareStatement(
        "SELECT n.id, n.name, n.paper, (SELECT count(*) FROM npages p WHERE p.notebook=n.id) FROM notebooks n ORDER BY n.created DESC").use { p ->
        p.executeQuery().use { r -> buildList { while (r.next()) add(Notebook(r.getLong(1), r.getString(2) ?: "", r.getString(3) ?: "lined", r.getInt(4))) } }
    }
    @Synchronized override fun addNotebook(name: String, paper: String): Long =
        c.prepareStatement("INSERT INTO notebooks(name, paper, created) VALUES(?,?,?)", java.sql.Statement.RETURN_GENERATED_KEYS).use { p ->
            p.setString(1, name); p.setString(2, paper); p.setLong(3, System.currentTimeMillis()); p.executeUpdate()
            p.generatedKeys.use { it.next(); it.getLong(1) }
        }
    @Synchronized override fun renameNotebook(id: Long, name: String) { exec("UPDATE notebooks SET name=? WHERE id=?", name, id) }
    @Synchronized override fun setPaper(id: Long, paper: String) { exec("UPDATE notebooks SET paper=? WHERE id=?", paper, id) }
    @Synchronized override fun deleteNotebook(id: Long) { exec("DELETE FROM npages WHERE notebook=?", id); exec("DELETE FROM notebooks WHERE id=?", id) }
    @Synchronized override fun pages(notebook: Long): List<NPage> = c.prepareStatement("SELECT id, idx, text, ink FROM npages WHERE notebook=? ORDER BY idx, id").use { p ->
        p.setLong(1, notebook); p.executeQuery().use { r -> buildList { while (r.next()) add(NPage(r.getLong(1), notebook, r.getInt(2), r.getString(3) ?: "", r.getString(4) ?: "[]")) } }
    }
    @Synchronized override fun addPage(notebook: Long): NPage {
        val idx = c.prepareStatement("SELECT coalesce(max(idx), 0) + 1 FROM npages WHERE notebook=?").use { p -> p.setLong(1, notebook); p.executeQuery().use { it.next(); it.getInt(1) } }
        val id = c.prepareStatement("INSERT INTO npages(notebook, idx, text, ink) VALUES(?,?,?,?)", java.sql.Statement.RETURN_GENERATED_KEYS).use { p ->
            p.setLong(1, notebook); p.setInt(2, idx); p.setString(3, ""); p.setString(4, "[]"); p.executeUpdate(); p.generatedKeys.use { it.next(); it.getLong(1) }
        }
        return NPage(id, notebook, idx, "", "[]")
    }
    @Synchronized override fun savePage(id: Long, text: String, ink: String) { exec("UPDATE npages SET text=?, ink=? WHERE id=?", text, ink, id) }
    @Synchronized override fun deletePage(id: Long) { exec("DELETE FROM npages WHERE id=?", id) }

    // ---------- section titles ----------
    /** Saves the section title of each page (index = page) and marks the book as done. */
    @Synchronized fun setLabels(id: Long, labels: Array<String?>) {
        c.autoCommit = false
        try {
            exec("DELETE FROM plabels WHERE file_id=?", id)
            c.prepareStatement("INSERT OR REPLACE INTO plabels(file_id, page, label) VALUES(?,?,?)").use { p ->
                labels.forEachIndexed { pg, l -> if (pg > 0 && !l.isNullOrBlank()) { p.setLong(1, id); p.setInt(2, pg); p.setString(3, l); p.addBatch() } }
                p.executeBatch()
            }
            exec("INSERT OR REPLACE INTO labelled(file_id) VALUES(?)", id)
            c.commit()
        } catch (e: Exception) { c.rollback(); throw e } finally { c.autoCommit = true }
        recent.clear()
    }
    /** Books read before section titles were kept. */
    @Synchronized fun needLabels(): List<Book> = books().filter { it.done && it.pages > 0 }.let { bs ->
        val have = c.createStatement().use { st -> st.executeQuery("SELECT file_id FROM labelled").use { r -> buildSet { while (r.next()) add(r.getLong(1)) } } }
        bs.filter { it.id !in have }
    }
    private fun labelsOf(keys: Collection<Pair<Long, Int>>): Map<Pair<Long, Int>, String> {
        if (keys.isEmpty()) return emptyMap()
        val out = HashMap<Pair<Long, Int>, String>()
        keys.groupBy { it.first }.forEach { (fid, ks) ->
            c.prepareStatement("SELECT page, label FROM plabels WHERE file_id=? AND page IN (" + ks.joinToString(",") { it.second.toString() } + ")").use { p ->
                p.setLong(1, fid); p.executeQuery().use { r -> while (r.next()) out[fid to r.getInt(1)] = r.getString(2) }
            }
        }
        return out
    }

    @Synchronized fun markDone(id: Long, pages: Int) = exec("UPDATE files SET done=1, pages=? WHERE id=?", pages, id)

    /** Works out printed page numbers from the numbers that start or end each page (see the Android app). */
    @Synchronized fun computeOffset(id: Long) {
        val counts = HashMap<Int, Int>(); var pages = 0
        fun look(page: Int, first: String, last: String) {
            pages++
            listOfNotNull(Regex("^\\s*(\\d{1,4})(?!\\d)").find(first.take(14))?.groupValues?.get(1),
                Regex("(?<!\\d)(\\d{1,4})\\s*$").find(last.takeLast(14))?.groupValues?.get(1))
                .mapNotNull { it.toIntOrNull() }.filter { it > 0 }.map { page - it }.filter { it in -10..400 }.distinct()
                .forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        c.prepareStatement("SELECT page, text FROM chunks WHERE ${rowsOf(id)} ORDER BY rowid").use { p ->
            p.executeQuery().use { r ->
                var page = -1; var first = ""; var last = ""
                while (r.next()) {
                    val pg = r.getInt(1); val t = r.getString(2)
                    if (pg != page) { if (page >= 0) look(page, first, last); page = pg; first = t }
                    last = t
                }
                if (page >= 0) look(page, first, last)
            }
        }
        val best = counts.maxByOrNull { it.value }
        exec("UPDATE files SET poffset=? WHERE id=?", if (best != null && best.value >= maxOf(8, pages / 10)) best.key else 0, id)
    }
    @Synchronized fun needOffset(): List<Long> = c.prepareStatement("SELECT id FROM files WHERE done=1 AND pages>0 AND kind='pdf' AND poffset IS NULL").use { p ->
        p.executeQuery().use { r -> buildList { while (r.next()) add(r.getLong(1)) } }
    }
    /** Every page of a book as the index holds it, with its section name (for "Export text for AI"). */
    @Synchronized fun bookPages(id: Long): List<AiText.Page> {
        val labels = HashMap<Int, String>()
        c.prepareStatement("SELECT page, label FROM plabels WHERE file_id=?").use { p ->
            p.setLong(1, id); p.executeQuery().use { r -> while (r.next()) labels[r.getInt(1)] = r.getString(2) ?: "" }
        }
        val texts = LinkedHashMap<Int, StringBuilder>()
        c.prepareStatement("SELECT page, text FROM chunks WHERE ${rowsOf(id)} ORDER BY CAST(page AS INTEGER), rowid").use { p ->
            p.executeQuery().use { r -> while (r.next()) {
                val sb = texts.getOrPut(r.getInt(1)) { StringBuilder() }
                val t = r.getString(2) ?: ""
                if (sb.isNotEmpty()) sb.append('\n'); sb.append(t)
            } }
        }
        return texts.map { (pg, sb) -> AiText.Page(pg, labels[pg]?.takeIf { it.isNotBlank() }, sb.toString()) }
    }

    @Synchronized fun pageText(id: Long, page: Int): String = c.prepareStatement("SELECT text FROM chunks WHERE ${rowsOf(id)} AND page=?").use { p ->
        p.setInt(1, page)
        p.executeQuery().use { r -> buildList { while (r.next()) add(r.getString(1)) } }.joinToString(" ")
    }

    /** Best passages across the library (BM25 + fit to the question), one per page. */
    /** Best passages for a search; [only] limits it to chosen books. */
    /** Recent searches (a follow-up about the same topic is instant); emptied when the library changes. */
    private val recent = object : LinkedHashMap<String, List<Hit>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<Hit>>?) = size > 24
    }

    /**
     * The passages that best answer a question: word search and search by meaning find candidates, then
     * [SearchKit] weighs section titles, the kind of question and index-like pages, and [rerank] (if given)
     * takes a sharper look at the best ones.
     */
    /** Empties the cache of recent searches (to free memory). */
    @Synchronized fun forgetSearches() = recent.clear()

    @Synchronized fun search(q: String, shelves: Set<String>?, limit: Int = 5, core: List<String> = emptyList(), only: Set<Long>? = null,
                             qv: FloatArray? = null, question: String = "", rerank: ((List<String>) -> FloatArray?)? = null,
                             opts: SearchKit.Opts = SearchKit.Opts()): List<Hit> {
        val t = TextUtil.terms(q); if (t.isEmpty() && qv == null) return emptyList()
        val books = books().associateBy { it.id }
        // chosen books win over the ticked folders
        val allowed = only ?: shelves?.ifEmpty { null }?.let { f -> books.values.filter { it.category in f }.map { it.id }.toSet() }
        val key = listOf(q, allowed?.sorted(), limit, core, qv?.size, question, rerank != null, opts).toString()
        recent[key]?.let { return it }
        val sql = "SELECT file_id, page, text, rowid FROM chunks WHERE chunks MATCH ?" +
            (if (allowed != null) " AND file_id IN (" + allowed.joinToString(",") { it.toString() }.ifEmpty { "-1" } + ")" else "") +
            " ORDER BY bm25(chunks) LIMIT " + (if (limit > 20) 200 else 80)
        class Row(val fid: Long, val page: Int, val text: String)
        val rows = HashMap<Long, Row>()
        val kw = if (t.isEmpty()) emptyList() else c.prepareStatement(sql).use { p ->
            p.setString(1, t.joinToString(" OR "))
            p.executeQuery().use { r -> buildList { while (r.next()) { val id = r.getLong(4); if (books[r.getLong(1)] != null) { rows[id] = Row(r.getLong(1), r.getInt(2), r.getString(3)); add(id) } } } }
        }
        // search by meaning: the passages closest to the question
        val vc = if (qv != null) vecs()?.takeIf { it.dim == qv.size } else null
        val byMeaning = if (vc == null) emptyList() else {
            val ids = vc.top(qv!!, 60, allowed)
            val missing = ids.filter { it !in rows }
            if (missing.isNotEmpty()) c.prepareStatement("SELECT rowid, file_id, page, text FROM chunks WHERE rowid IN (" + missing.joinToString(",") + ")").use { p ->
                p.executeQuery().use { r -> while (r.next()) if (books[r.getLong(2)] != null) rows[r.getLong(1)] = Row(r.getLong(2), r.getInt(3), r.getString(4)) }
            }
            ids.filter { it in rows }
        }
        // reciprocal-rank fusion of the two lists, plus how well the passage covers the question's main words
        val fit = TextUtil.Fit(core)
        // the pages a book's own index lists for these words
        val indexed = indexPages(core.ifEmpty { t }, allowed, books)
        val score = HashMap<Long, Double>()
        kw.forEachIndexed { r, id -> score[id] = (score[id] ?: 0.0) + 1.0 / (60 + r) }
        byMeaning.forEachIndexed { r, id -> score[id] = (score[id] ?: 0.0) + 1.0 / (60 + r) }
        val base = score.entries.map { (id, sc) ->
            val vi = vc?.indexOf(id)?.takeIf { it >= 0 }
            val cos = if (vi != null) vc.cosine(qv!!, vi).toDouble() else 0.0
            // passages of books not yet prepared for meaning search keep their keyword score twice, so they aren't pushed down
            val fair = if (vc != null && vi == null) kw.indexOf(id).takeIf { it >= 0 }?.let { 1.0 / (60 + it) } ?: 0.0 else 0.0
            id to sc + fair + 0.03 * cos + fit.bonus(SearchKit.body(rows[id]!!.text)) + if (rows[id]!!.let { it.fid to it.page } in indexed) 0.012 else 0.0
        }.sortedByDescending { it.second }.take(60)
        val labels = if (opts.labels) labelsOf(base.map { rows[it.first]!!.let { r -> r.fid to r.page } }.toSet()) else emptyMap()
        val cands = base.map { (id, sc) -> val r = rows[id]!!; SearchKit.Cand(id, r.fid, r.page, r.text, labels[r.fid to r.page] ?: "", sc) }
        val picked = SearchKit.pick(SearchKit.rank(cands, question.ifBlank { q }, core.ifEmpty { SearchKit.words(q) }, opts, rerank), limit, opts)
        // the rest of each page, for fuller context
        val more = HashMap<Pair<Long, Int>, MutableList<String>>()
        picked.groupBy { it.fileId }.forEach { (fid, cs) ->
            c.prepareStatement("SELECT page, text FROM chunks WHERE ${rowsOf(fid)} AND page IN (" + cs.joinToString(",") { it.page.toString() } + ")").use { p ->
                p.executeQuery().use { r -> while (r.next()) more.getOrPut(fid to r.getInt(1)) { ArrayList() } += r.getString(2) }
            }
        }
        val out = picked.mapNotNull { cd ->
            val b = books[cd.fileId] ?: return@mapNotNull null
            val rest = (more[cd.fileId to cd.page] ?: emptyList<String>()).filter { it != cd.text }.take(3).joinToString(" ")
            Hit(b.id, b.name, b.path, cd.page, (cd.text + " " + rest).trim().take(2400), b.kind, if (b.poffset != 0 && cd.page - b.poffset > 0) cd.page - b.poffset else 0)
        }
        recent[key] = out
        return out
    }

    /** Fixes misspelled search words using the words that actually appear in your books. */
    @Synchronized fun spellFix(words: List<String>): Map<String, String> {
        val out = HashMap<String, String>()
        for (w in words.distinct()) {
            // a word with a digit is a value ("37kg", "500mg", "4-2-1"): never "corrected" into another value
            if (w.length < 4 || w.any { it.isDigit() }) continue
            val exists = runCatching { c.prepareStatement("SELECT 1 FROM chunks WHERE chunks MATCH ? LIMIT 1").use { p -> p.setString(1, w); p.executeQuery().use { it.next() } } }.getOrDefault(true)
            if (exists) continue
            val pre = w.take(2); val hi = pre.dropLast(1) + (pre.last() + 1)
            var best: String? = null; var bestD = 99; var bestN = 0
            runCatching {
                c.prepareStatement("SELECT term, doc FROM chunks_terms WHERE term >= ? AND term < ?").use { p ->
                    p.setString(1, pre); p.setString(2, hi)
                    p.executeQuery().use { r -> while (r.next()) {
                        val t = r.getString(1); if (kotlin.math.abs(t.length - w.length) > 3) continue
                        val d = TextUtil.lev(w, t); val n = r.getInt(2)
                        if (d < bestD || (d == bestD && n > bestN)) { best = t; bestD = d; bestN = n }
                    } }
                }
            }
            val b = best ?: continue
            if (bestD > (if (w.length < 6) 1 else 2)) continue
            val shown = runCatching {
                c.prepareStatement("SELECT text FROM chunks WHERE chunks MATCH ? LIMIT 1").use { p -> p.setString(1, b)
                    p.executeQuery().use { r -> if (r.next()) Regex("(?i)\\b${Regex.escape(b)}[a-z]*").find(r.getString(1))?.value?.lowercase() else null } }
            }.getOrNull() ?: b
            out[w] = shown
        }
        return out
    }

    @Synchronized fun findInBook(id: Long, q: String): List<Pair<Int, String>> {
        val t = TextUtil.terms(q); if (t.isEmpty()) return emptyList()
        return c.prepareStatement("SELECT page, snippet(chunks, 0, '«', '»', '…', 14) FROM chunks WHERE chunks MATCH ? AND file_id=? LIMIT 400").use { p ->
            p.setString(1, t.joinToString(" ")); p.setLong(2, id)
            p.executeQuery().use { r -> buildList { while (r.next()) add(r.getInt(1) to r.getString(2).replace('\n', ' ')) } }
        }.distinctBy { it.first }.sortedBy { it.first }
    }

    internal fun exec(sql: String, vararg a: Any) = c.prepareStatement(sql).use { p ->
        a.forEachIndexed { i, v -> when (v) { is Long -> p.setLong(i + 1, v); is Int -> p.setInt(i + 1, v); is Double -> p.setDouble(i + 1, v); else -> p.setString(i + 1, v.toString()) } }
        p.executeUpdate()
    }
}

object TextUtil {
    /** How well a passage fits the question itself: its words, as a phrase, as a title; index pages lower. */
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

    fun edition(name: String): Int? =
        (Regex("(?i)(\\d{1,2})\\s*[-_ ]?(?:ed|edn|edition|e)\\b").find(name) ?: Regex("(?i)\\b(\\d{1,2})(?:st|nd|rd|th)\\b").find(name))
            ?.groupValues?.get(1)?.toIntOrNull()

    private val GENERIC = setOf("textbook", "principles", "manual", "handbook", "essentials", "clinical", "guide", "edition",
        "review", "medicine", "oxford", "practice", "fundamentals", "introduction", "basic", "current", "vol", "volume")
    fun family(name: String): String? = Regex("[a-z]{4,}").findAll(name.lowercase()).map { it.value }.firstOrNull { it !in GENERIC }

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

    fun matches(word: String, term: String): Boolean {
        val w = word.lowercase()
        return if (term.length <= 4) w == term else w.startsWith(term.take(maxOf(4, term.length - 2)))
    }

    /** ~1000-character pieces, cut at sentence/line ends. */
    /** Fixes text broken by PDF line ends: re-joins split words and sentences. */
    fun clean(raw: String) = raw
        .replace(Regex("(\\p{L})-\\n(\\p{Ll})"), "$1$2")
        .replace(Regex("([^.!?:;|\\n])\\n(?=\\p{Ll})"), "$1 ")

    /** Removes lines that repeat on many pages of a batch (running headers, footers). */
    fun stripRepeats(pages: List<String>): List<String> {
        fun key(l: String) = l.trim().lowercase().replace(Regex("\\d+"), "#")
        val counts = HashMap<String, Int>()
        pages.forEach { p -> p.lines().map(::key).filter { it.length in 2..120 }.toSet().forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        val limit = maxOf(3, pages.size / 3)
        return pages.map { p -> p.lines().filterNot { (counts[key(it)] ?: 0) >= limit }.joinToString("\n") }
    }

    fun chunk(raw: String): List<String> {
        val t = clean(raw).replace(Regex("[ \\t\\x0B\\f\\r]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n").trim()
        val out = ArrayList<String>(); var s = 0
        while (s < t.length) {
            var e = minOf(t.length, s + 1000)
            if (e < t.length) { val cut = t.lastIndexOfAny(charArrayOf('.', '\n'), e); if (cut > s + 500) e = cut + 1 }
            // a table row stays whole: cut before it
            if (e < t.length) { val row = t.lastIndexOf('\n', e - 1) + 1; if (row > s + 200 && t.startsWith("| ", row) && t[e - 1] != '\n') e = row }
            val piece = t.substring(s, e).trim(); if (piece.length >= 30) out += piece
            s = e
        }
        return out
    }
}
