package com.makitian.aipdf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The phone's search on the sample library (words only here; the PC self-test also uses meaning and the sharper look). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class SearchCheckTest {
    @Test fun sampleLibraryAnswers() {
        val db = Db(ApplicationProvider.getApplicationContext<Context>())
        SampleLibrary.BOOKS.forEachIndexed { i, b ->
            val id = db.upsert("content://test/$i", b.name, "General", 1L, 1L, "pdf")!!.first
            val w = db.writableDatabase
            b.pages.forEachIndexed { k, pg -> val l = SampleLibrary.label(pg); db.addChunk(w, id, k + 1, if (l.isNotBlank()) "[$l] ${pg.text}" else pg.text) }
            db.markDone(id, b.pages.size)
        }
        fun find(q: String, o: SearchKit.Opts) = db.search(Db.expand(q), null, null, 5, core = Db.terms(q), question = q, opts = o).map { Triple(it.book, it.page, it.printed) }
        val before = SearchKit.check(SampleLibrary.PROBES) { find(it, SearchKit.Opts.OFF) }
        val after = SearchKit.check(SampleLibrary.PROBES) { find(it, SearchKit.Opts(rerank = false)) }
        println("PHONE SEARCH CHECK before: " + SearchKit.summary(before))
        println("PHONE SEARCH CHECK after: " + SearchKit.summary(after))
        after.filter { it.rank != 1 }.forEach { println("  PHONE MISS ${it.rank} ${it.probe.question} -> ${it.got.take(3)}") }
        assertTrue(SearchKit.summary(after), after.count { it.rank in 1..3 } >= 24)
        assertTrue("before ${SearchKit.summary(before)} after ${SearchKit.summary(after)}", after.count { it.rank == 1 } >= before.count { it.rank == 1 })
        // a repeated question comes from memory
        val t = System.nanoTime(); find(SampleLibrary.PROBES[0].question, SearchKit.Opts(rerank = false))
        assertTrue((System.nanoTime() - t) < 20_000_000)
    }

    /** The filter: one folder, several folders, or all of them. */
    @Test fun severalFolders() {
        val db = Db(ApplicationProvider.getApplicationContext<Context>())
        listOf("Pedia" to "Dengue in children needs careful fluid therapy.", "Medicine" to "Dengue in adults may cause plasma leakage.",
            "Surgery" to "Dengue patients should avoid elective operations.").forEachIndexed { i, (folder, text) ->
            val id = db.upsert("content://test/f$i", "$folder book", folder, 1L, 1L, "pdf")!!.first
            db.addChunk(db.writableDatabase, id, 1, text); db.markDone(id, 1)
        }
        fun books(vararg f: String) = db.search("dengue", null, f.toSet(), 10, opts = SearchKit.Opts(focus = false)).map { it.book }.toSet()
        assertTrue(books("Pedia").toString(), books("Pedia") == setOf("Pedia book"))
        assertTrue(books("Pedia", "Medicine").toString(), books("Pedia", "Medicine") == setOf("Pedia book", "Medicine book"))
        assertTrue(books().toString(), books().size == 3)
        assertTrue(books("Gone").toString(), books("Gone").isEmpty())
    }

    /** A book's subject folder: only for loose books, for all, or off; your own choice always wins. */
    @Test fun subjectFolders() {
        val db = Db(ApplicationProvider.getApplicationContext<Context>())
        val ids = listOf("scan001" to "General", "Mine" to "Duty/Ward").mapIndexed { i, (name, folder) ->
            val id = db.upsert("content://test/s$i", name, folder, 1L, 1L, "pdf")!!.first
            SampleLibrary.BOOKS[2].pages.forEachIndexed { k, p -> db.addChunk(db.writableDatabase, id, k + 1, p.text) }   // the pharmacology book
            db.markDone(id, 1); id
        }
        assertTrue(db.needSubject().size == 2)
        db.needSubject().forEach { (id, name) -> db.setSubject(id, SubjectKit.guess(name, db.sample(id))) }
        assertTrue(db.needSubject().isEmpty())
        fun shown(mode: String): List<String> { db.sortMode = mode; return ids.map { id -> db.books().first { it.id == id }.category } }
        assertTrue(shown("loose").toString(), shown("loose") == listOf("Medicine/Pharmacology", "Duty/Ward"))
        assertTrue(shown("all").toString(), shown("all") == listOf("Medicine/Pharmacology", "Medicine/Pharmacology"))
        assertTrue(shown("off").toString(), shown("off") == listOf("General", "Duty/Ward"))
        db.setShelf(ids[0], "Boards"); assertTrue(shown("all")[0] == "Boards")
        db.setShelf(ids[0], null); assertTrue(shown("all")[0] == "Medicine/Pharmacology")
    }

    /** From a report: "37kg" was "corrected" to "375g" (a word in the library), and the answer was worked out for 375 g. */
    @Test fun valuesAreNeverSpellFixed() {
        val db = Db(ApplicationProvider.getApplicationContext<Context>())
        val id = db.upsert("content://test/fix", "Neonates", "General", 1L, 1L, "pdf")!!.first
        db.addChunk(db.writableDatabase, id, 1, "A preterm baby of 375g needs 150 mL/kg/day; the 500mg dose and 4-2-1 rule; pneumonia treatment.")
        db.markDone(id, 1)
        val fixes = db.spellFix(Db.terms("compute IVF maintenance for 37kg and 50mg of pnuemonia"))
        assertTrue(fixes.toString(), fixes.keys.none { k -> k.any { it.isDigit() } })
        assertTrue(fixes.toString(), fixes.values.none { v -> v.any { it.isDigit() } })
        assertTrue(Calc.weight(Db.applyFixes("compute IVF maintenance for 37kg", fixes)) == 37.0)
    }
}
