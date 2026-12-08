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
}
