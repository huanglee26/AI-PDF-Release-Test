package aipdf

import org.json.JSONArray
import org.json.JSONObject
import java.sql.ResultSet

// Chats, saved answers, study decks, and your notes in books (stored next to the library index).

data class ChatInfo(val id: Long, val title: String, val updated: Long)
data class StoredMsg(val user: Boolean, val text: String, val sources: List<Hit>, val terms: List<String>, val compare: Boolean = false, val figure: Int = -1)
data class SavedItem(val id: Long, val question: String, val answer: String, val sources: List<Hit>, val created: Long, val figure: Int = -1)
data class Annot(val id: Long, val fileId: Long, val page: Int, val type: String, val data: String, val text: String, val note: String, val color: Int)
data class Bookmark(val id: Long, val fileId: Long, val page: Int, val title: String)
data class Chapter(val id: Long, val fileId: Long, val page: Int, val title: String)

object Json {
    fun hits(l: List<Hit>): String = JSONArray().also { a ->
        l.forEach { h -> a.put(JSONObject().put("f", h.fileId).put("b", h.book).put("p", h.path).put("g", h.page).put("t", h.text).put("k", h.kind).put("n", h.printed)) }
    }.toString()
    fun hits(s: String?): List<Hit> = runCatching {
        val a = JSONArray(s ?: "[]")
        List(a.length()) { i -> a.getJSONObject(i).let { o -> Hit(o.getLong("f"), o.getString("b"), o.optString("p"), o.getInt("g"), o.getString("t"), o.optString("k", "pdf"), o.optInt("n")) } }
    }.getOrDefault(emptyList())
    fun strings(l: List<String>): String = JSONArray(l).toString()
    fun strings(s: String?): List<String> = runCatching { val a = JSONArray(s ?: "[]"); List(a.length()) { a.getString(it) } }.getOrDefault(emptyList())
}

/** Makes the extra tables (once). */
fun Store.ensureTables() = synchronized(this) {
    c.createStatement().use { s ->
        listOf(
            "CREATE TABLE IF NOT EXISTS chats(id INTEGER PRIMARY KEY, title TEXT, updated INTEGER)",
            "CREATE TABLE IF NOT EXISTS msgs(id INTEGER PRIMARY KEY, chat_id INTEGER, user INTEGER, text TEXT, sources TEXT, terms TEXT, compare INTEGER DEFAULT 0, figure INTEGER DEFAULT -1)",
            "CREATE TABLE IF NOT EXISTS saved(id INTEGER PRIMARY KEY, question TEXT, answer TEXT, sources TEXT, created INTEGER, figure INTEGER DEFAULT -1)",
            "CREATE TABLE IF NOT EXISTS decks(id INTEGER PRIMARY KEY, name TEXT, kind TEXT, file_id INTEGER, from_page INTEGER, to_page INTEGER, created INTEGER)",
            "CREATE TABLE IF NOT EXISTS study(id INTEGER PRIMARY KEY, deck_id INTEGER, type TEXT, front TEXT, choices TEXT, answer TEXT, why TEXT, " +
                "file_id INTEGER, page INTEGER, due INTEGER DEFAULT 0, ivl REAL DEFAULT 0, ease REAL DEFAULT 2.5, reps INTEGER DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS annots(id INTEGER PRIMARY KEY, file_id INTEGER, page INTEGER, type TEXT, data TEXT, text TEXT, note TEXT, color INTEGER, created INTEGER)",
            "CREATE TABLE IF NOT EXISTS bookmarks(id INTEGER PRIMARY KEY, file_id INTEGER, page INTEGER, title TEXT, created INTEGER)",
            "CREATE TABLE IF NOT EXISTS chapters(id INTEGER PRIMARY KEY, file_id INTEGER, page INTEGER, title TEXT)",
            "CREATE TABLE IF NOT EXISTS vecs(id INTEGER PRIMARY KEY, file_id INTEGER, v BLOB)",
        ).forEach { s.executeUpdate(it) }
    }
}

private fun <T> Store.query(sql: String, vararg a: Any, row: (ResultSet) -> T): List<T> = synchronized(this) {
    c.prepareStatement(sql).use { p ->
        a.forEachIndexed { i, v -> when (v) { is Long -> p.setLong(i + 1, v); is Int -> p.setInt(i + 1, v); is Double -> p.setDouble(i + 1, v); else -> p.setString(i + 1, v.toString()) } }
        p.executeQuery().use { r -> buildList { while (r.next()) add(row(r)) } }
    }
}

private fun Store.insert(sql: String, vararg a: Any): Long = synchronized(this) {
    exec(sql, *a)
    c.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
}

// ---------- chats ----------
fun Store.chats(): List<ChatInfo> = query("SELECT id, title, updated FROM chats ORDER BY updated DESC LIMIT 200") { ChatInfo(it.getLong(1), it.getString(2) ?: "", it.getLong(3)) }
fun Store.newChat(title: String): Long = insert("INSERT INTO chats(title, updated) VALUES(?,?)", title, System.currentTimeMillis())
fun Store.addMsg(chat: Long, m: StoredMsg) {
    insert("INSERT INTO msgs(chat_id, user, text, sources, terms, compare, figure) VALUES(?,?,?,?,?,?,?)",
        chat, if (m.user) 1 else 0, m.text, Json.hits(m.sources), Json.strings(m.terms), if (m.compare) 1 else 0, m.figure)
    synchronized(this) { exec("UPDATE chats SET updated=? WHERE id=?", System.currentTimeMillis(), chat) }
}
fun Store.loadMsgs(chat: Long): List<StoredMsg> = query("SELECT user, text, sources, terms, compare, figure FROM msgs WHERE chat_id=? ORDER BY id", chat) {
    StoredMsg(it.getInt(1) == 1, it.getString(2) ?: "", Json.hits(it.getString(3)), Json.strings(it.getString(4)), it.getInt(5) == 1, it.getInt(6))
}
fun Store.deleteChat(id: Long) = synchronized(this) { exec("DELETE FROM msgs WHERE chat_id=?", id); exec("DELETE FROM chats WHERE id=?", id) }

// ---------- saved answers ----------
fun Store.saved(): List<SavedItem> = query("SELECT id, question, answer, sources, created, figure FROM saved ORDER BY created DESC") {
    SavedItem(it.getLong(1), it.getString(2) ?: "", it.getString(3) ?: "", Json.hits(it.getString(4)), it.getLong(5), it.getInt(6))
}
fun Store.addSaved(q: String, a: String, sources: List<Hit>, figure: Int): Long =
    insert("INSERT INTO saved(question, answer, sources, created, figure) VALUES(?,?,?,?,?)", q, a, Json.hits(sources), System.currentTimeMillis(), figure)
fun Store.deleteSaved(id: Long) = synchronized(this) { exec("DELETE FROM saved WHERE id=?", id) }

// ---------- study ----------
fun Store.decks(): List<Deck> {
    val now = System.currentTimeMillis()
    return query("SELECT d.id, d.name, d.kind, d.file_id, d.from_page, d.to_page, d.created, " +
        "(SELECT count(*) FROM study s WHERE s.deck_id=d.id), (SELECT count(*) FROM study s WHERE s.deck_id=d.id AND s.due<=?) FROM decks d ORDER BY d.created DESC", now) {
        Deck(it.getLong(1), it.getString(2) ?: "", it.getString(3) ?: "quiz", it.getLong(4), it.getInt(5), it.getInt(6), it.getLong(7), it.getInt(8), it.getInt(9))
    }
}
fun Store.addDeck(name: String, kind: String, fileId: Long, from: Int, to: Int): Long =
    insert("INSERT INTO decks(name, kind, file_id, from_page, to_page, created) VALUES(?,?,?,?,?,?)", name, kind, fileId, from, to, System.currentTimeMillis())
fun Store.deleteDeck(id: Long) = synchronized(this) { exec("DELETE FROM study WHERE deck_id=?", id); exec("DELETE FROM decks WHERE id=?", id) }
fun Store.studyItems(deck: Long): List<StudyItem> = query("SELECT id, deck_id, type, front, choices, answer, why, file_id, page, due, ivl, ease, reps FROM study WHERE deck_id=? ORDER BY id", deck) {
    StudyItem(it.getLong(1), it.getLong(2), it.getString(3) ?: "mcq", it.getString(4) ?: "", Json.strings(it.getString(5)), it.getString(6) ?: "",
        it.getString(7) ?: "", it.getLong(8), it.getInt(9), it.getLong(10), it.getDouble(11), it.getDouble(12), it.getInt(13))
}
fun Store.saveItem(i: StudyItem): Long = if (i.id == 0L)
    insert("INSERT INTO study(deck_id, type, front, choices, answer, why, file_id, page, due, ivl, ease, reps) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
        i.deckId, i.type, i.front, Json.strings(i.choices), i.answer, i.why, i.fileId, i.page, i.due, i.ivl, i.ease, i.reps)
else synchronized(this) {
    exec("UPDATE study SET type=?, front=?, choices=?, answer=?, why=?, due=?, ivl=?, ease=?, reps=? WHERE id=?",
        i.type, i.front, Json.strings(i.choices), i.answer, i.why, i.due, i.ivl, i.ease, i.reps, i.id); i.id
}
fun Store.deleteItem(id: Long) = synchronized(this) { exec("DELETE FROM study WHERE id=?", id) }

// ---------- notes in books ----------
fun Store.annots(file: Long): List<Annot> = query("SELECT id, file_id, page, type, data, text, note, color FROM annots WHERE file_id=? ORDER BY page, id", file) {
    Annot(it.getLong(1), it.getLong(2), it.getInt(3), it.getString(4) ?: "", it.getString(5) ?: "", it.getString(6) ?: "", it.getString(7) ?: "", it.getInt(8))
}
fun Store.addAnnot(a: Annot): Long = insert("INSERT INTO annots(file_id, page, type, data, text, note, color, created) VALUES(?,?,?,?,?,?,?,?)",
    a.fileId, a.page, a.type, a.data, a.text, a.note, a.color, System.currentTimeMillis())
fun Store.updateNote(id: Long, note: String) = synchronized(this) { exec("UPDATE annots SET note=? WHERE id=?", note, id) }
fun Store.updateAnnotData(id: Long, data: String) = synchronized(this) { exec("UPDATE annots SET data=? WHERE id=?", data, id) }
fun Store.deleteAnnot(id: Long) = synchronized(this) { exec("DELETE FROM annots WHERE id=?", id) }
fun Store.bookmarks(file: Long): List<Bookmark> = query("SELECT id, file_id, page, title FROM bookmarks WHERE file_id=? ORDER BY page", file) {
    Bookmark(it.getLong(1), it.getLong(2), it.getInt(3), it.getString(4) ?: "")
}
fun Store.addBookmark(file: Long, page: Int, title: String): Long = insert("INSERT INTO bookmarks(file_id, page, title, created) VALUES(?,?,?,?)", file, page, title, System.currentTimeMillis())
fun Store.deleteBookmark(id: Long) = synchronized(this) { exec("DELETE FROM bookmarks WHERE id=?", id) }
fun Store.chapters(file: Long): List<Chapter> = query("SELECT id, file_id, page, title FROM chapters WHERE file_id=? ORDER BY page", file) {
    Chapter(it.getLong(1), it.getLong(2), it.getInt(3), it.getString(4) ?: "")
}
fun Store.addChapter(file: Long, page: Int, title: String): Long = insert("INSERT INTO chapters(file_id, page, title) VALUES(?,?,?)", file, page, title)
fun Store.deleteChapter(id: Long) = synchronized(this) { exec("DELETE FROM chapters WHERE id=?", id) }
