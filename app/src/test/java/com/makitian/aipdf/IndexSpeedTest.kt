package com.makitian.aipdf

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.random.Random

/** Reading books quickly: every shortcut must give exactly what the slow way gave. Times are printed, to compare. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class IndexSpeedTest {
    private val rnd = Random(7)
    private val words = List(6000) { String(CharArray(rnd.nextInt(2, 11)) { 'a' + rnd.nextInt(26) }) }
    private fun passage() = buildString {
        append("[Chapter › Part] ")
        while (length < 1000) {
            val w = words[minOf(rnd.nextInt(words.size), rnd.nextInt(words.size), rnd.nextInt(words.size))]
            append(if (w.length > 5 && rnd.nextInt(25) == 0) w.take(3) + "-" + w.drop(3) else if (rnd.nextInt(60) == 0) "long-$w" else w)
            append(when (rnd.nextInt(14)) { 0 -> ". "; 1 -> ", "; 2 -> "\n"; 3 -> " 12 "; else -> " " })
        }
    }
    private fun ms(f: () -> Unit): Double { val t = System.nanoTime(); f(); return (System.nanoTime() - t) / 1e6 }
    private fun say(what: String, before: Double, now: Double) = println("SPEED %-34s before %8.1f ms   now %8.1f ms".format(what, before, now))

    /** Word repair as it was first written, with patterns. */
    private class OldWords {
        val word = Regex("\\p{L}+(?:-\\p{L}+)*"); val whole = HashMap<String, Int>(); val cut = HashMap<String, Int>()
        fun add(text: String) = word.findAll(text).forEach { m ->
            val w = m.value.lowercase()
            when (w.count { it == '-' }) { 0 -> whole[w] = (whole[w] ?: 0) + 1; 1 -> cut[w] = (cut[w] ?: 0) + 1 }
        }
        fun mend(text: String): String = word.replace(text) { m ->
            val w = m.value; val p = w.lowercase().split('-')
            if (p.size != 2 || p[0].length < 2 || p[1].length < 2 || w.substringAfter('-').any { it.isUpperCase() }) return@replace w
            val one = whole[p[0] + p[1]] ?: 0; val two = cut[w.lowercase()] ?: 0
            val half = (whole[p[0]] ?: 0) <= 2 || (whole[p[1]] ?: 0) <= 2
            if (if (half) one > two else one >= 4 && one >= 3 * two) w.replace("-", "") else w
        }
    }

    @Test fun wordRepairIsTheSame() {
        val texts = List(3000) { passage() } + listOf("pal-liative palliative palliative", "a--b -x- y-", "T-cell long-term ex-Wife", "can-\ncer cancer", "é-té été été", "re-in-state", "", "-", "x-y")
        val old = OldWords(); val new = BookText.Words()
        texts.forEach(old::add); texts.forEach(new::add)
        var changed = 0
        texts.forEach { t -> val o = old.mend(t); if (o != t) changed++; assertEquals(o, new.mend(t)) }
        assertTrue("some words were joined", changed > 100)
        say("repair words, 3,000 passages", ms { val w = OldWords(); texts.forEach(w::add); texts.forEach { w.mend(it) } }, ms { val w = BookText.Words(); texts.forEach(w::add); texts.forEach { w.mend(it) } })
    }

    @Test fun oneBooksPassages() {
        val db = Db(ApplicationProvider.getApplicationContext<android.app.Application>())
        val w = db.writableDatabase
        val ids = (1..20).map { db.upsert("content://x/document/$it", "Book $it", "General", 5, 900_000L + it, "pdf")!!.first }
        fun add(id: Long, from: Int, pages: Int) = (from until from + pages).chunked(25).forEach { part ->
            w.beginTransaction()
            try { db.adding(w, id) { part.forEach { p -> repeat(3) { db.addChunk(w, id, p, passage()) } } }; db.setProgress(w, id, part.last()); w.setTransactionSuccessful() } finally { w.endTransaction() }
        }
        // two books read by turns (one was stopped and went on later), the others one after the other
        add(ids[0], 1, 200); add(ids[1], 1, 200); add(ids[0], 201, 200); add(ids[1], 201, 200)
        ids.drop(2).forEach { add(it, 1, 400) }
        ids.forEach { db.markDone(it, 400) }
        fun rows(where: String) = db.readableDatabase.rawQuery("SELECT rowid, page, text FROM chunks WHERE $where ORDER BY rowid", null).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getInt(1), c.getString(2))) } }
        fun same() = ids.forEach { id -> val all = rows("file_id=$id"); assertTrue(db.rowsOf(id).startsWith("rowid>=")); assertEquals(all, rows(db.rowsOf(id))); assertEquals(all.size, db.chunkCount(id)) }
        same()
        // a library from an earlier version: the rows are found again, also for a book that was only half read
        w.execSQL("UPDATE files SET c0=NULL, c1=NULL"); w.execSQL("UPDATE files SET done=0 WHERE id=${ids[5]}")
        assertEquals("file_id=${ids[3]}", db.rowsOf(ids[3])); assertEquals(1200, db.chunkCount(ids[3]))
        db.findRows(); same()
        // the last book and one in the middle are read again: their rows may be used again
        for (k in listOf(19, 4)) { db.reset(ids[k]); assertEquals(0, db.chunkCount(ids[k])); add(ids[k], 1, 400); db.markDone(ids[k], 400) }
        same()
        assertEquals(400, db.bookPages(ids[4]).size); assertTrue(db.pageText(ids[0], 300).length > 2000)
        // word repair, then the same passages as before but for the joined words
        val id = ids[9]; val before = rows("file_id=$id")
        val o = OldWords(); before.forEach { o.add(it.third) }
        val mend = ms { db.mend(id) }
        assertEquals(before.map { Triple(it.first, it.second, o.mend(it.third)) }, rows("file_id=$id"))
        same()
        // a contents list that points to the wrong page: the chapter the page itself prints is used, words stay
        val lab = db.upsert("content://x/document/77", "Labels", "General", 5, 77_000L, "pdf")!!.first
        w.beginTransaction(); db.adding(w, lab) { db.addChunk(w, lab, 1, "[Chapter 637 – Movement › Tics] Tics are short movements."); db.addChunk(w, lab, 2, "[Chapter 637 – Movement › Care] Chapter 638 ◆ Encephalopathies 3693\nFirst part."); db.addChunk(w, lab, 2, "[Chapter 637 – Movement › Care] Second part.") }; w.setTransactionSuccessful(); w.endTransaction()
        db.markDone(lab, 2); db.mend(lab)
        assertEquals(listOf("[Chapter 637 – Movement › Tics] Tics are short movements.", "[Chapter 638 – Encephalopathies › Care] Chapter 638 ◆ Encephalopathies 3693\nFirst part.", "[Chapter 638 – Encephalopathies › Care] Second part."), rows("file_id=$lab").map { it.third })
        assertTrue(lab !in db.needMending()); db.reset(lab)
        // passages waiting for their meaning: each exactly once, in order
        assertEquals(20 * 1200, db.countMissingVecs())
        var last = 0L; val seen = ArrayList<Long>()
        while (true) { val b = db.missingVecs(256, last); if (b.isEmpty()) break; last = b.last().first; seen += b.map { it.first }; db.addVecs(b.map { Triple(it.first, it.second, FloatArray(4) { 0.5f }) }) }
        assertEquals(rows("1").map { it.first }, seen); assertEquals(0, db.countMissingVecs())
        // found at another address: kept, not read again
        db.moved(id, "content://x/tree/y/document/10", 6)
        assertEquals(null, db.upsert("content://x/tree/y/document/10", "Book 10", "General", 6, 900_010L, "pdf"))
        // an older chat that remembers the old address still finds the book
        assertEquals("content://x/tree/y/document/10", db.uriOf(id)); assertEquals(null, db.uriOf(99_999))

        fun scan(where: String) = ms { repeat(5) { rows(where) } } / 5
        say("one book's passages (of 20 books)", scan("file_id=$id"), scan(db.rowsOf(id)))
        say("count what is left to prepare", ms { db.readableDatabase.rawQuery("SELECT count(*) FROM chunks WHERE rowid NOT IN (SELECT id FROM vecs)", null).use { it.moveToFirst() } }, ms { db.countMissingVecs() })
        println("SPEED repairing one book of 1,200 passages: %.0f ms".format(mend))
        db.close()
    }

    @Test fun tablesOnAPage() {
        // a dense page: 60 lines of text with a caption and a table; how long one page takes
        val gs = ArrayList<PdfTables.Glyph>(); val text = StringBuilder()
        fun line(y: Float, cells: List<Pair<Float, String>>) { cells.forEach { (x0, s) -> s.forEachIndexed { i, ch -> gs += PdfTables.Glyph(ch, x0 + i * 0.008f, y, x0 + i * 0.008f + 0.007f, y + 0.011f) } }; text.append(cells.joinToString(" ") { it.second }).append('\n') }
        for (i in 0 until 40) line(0.02f + i * 0.015f, listOf(0.05f to (passage().replace('\n', ' ').drop(17).take(105))))
        line(0.64f, listOf(0.05f to "TABLE 12.1 Doses of some drugs")); line(0.66f, listOf(0.05f to "Drug", 0.3f to "Children", 0.6f to "Adults"))
        for (i in 0 until 12) line(0.68f + i * 0.015f, listOf(0.05f to "Drug$i", 0.3f to "${i + 2} mg/kg", 0.6f to "${i * 50 + 100} mg"))
        val t = text.toString(); var out: String? = null
        repeat(20) { out = PdfTables.rebuild(t, gs) }
        assertTrue(out.orEmpty(), out.orEmpty().contains("| Drug: Drug3 | Children: 5 mg/kg | Adults: 250 mg |"))
        println("SPEED table page of ${gs.size} letters: %.1f ms".format(ms { repeat(20) { PdfTables.rebuild(t, gs) } } / 20))
    }

    @Test fun whereTheTimeWent() {
        val s = 1_000_000_000L
        assertEquals("1,240 pages in 12 min: search by meaning 6 min, page text 45 s", Indexer.times(1240, 720 * s, linkedMapOf("page text" to 45 * s, "tables" to s / 2, "search by meaning" to 350 * s)))
        assertEquals("1 page in 0 s", Indexer.times(1, 1, emptyMap()))
    }
}
