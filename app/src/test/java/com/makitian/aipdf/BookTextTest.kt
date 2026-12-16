package com.makitian.aipdf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** From a real export: cut words, unreadable dotted lines, page headers as chapter names, and leaving out reference lists. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class BookTextTest {
    private val plain = "Pain in cancer is common. Cancer care and palliative care matter; cancer again, palliative again, palliative help. "

    @Test fun cutWords() {
        val w = BookText.Words().also { it.add(plain + "can-cer and pal-liative care; long-term use, long-term care, double-blind trials.") }
        assertEquals("cancer and palliative care", w.mend("can-cer and pal-liative care"))
        assertEquals("long-term double-blind Al-Shahri", w.mend("long-term double-blind Al-Shahri"))
    }

    private val ref = (1..9).joinToString(" ") { "$it. Reyes M, Cruz A, et al. Pain and its care. J Pain Symptom Manage 201$it;3:1-9." }
    /** PDF page = printed page + 10; chapters "Bone Pain" (20-23) and "Nausea" (24-27). */
    private fun book(): List<AiText.Page> {
        val t = linkedMapOf(
            20 to "BONE PAIN\nContents\nIntroduction" + "\uFFFD".repeat(80) + "11\nReferences" + "\uFFFD".repeat(80) + "13\nIntroduction\nBone pain is common.",
            21 to "Bone Pain 11\nIt is worse at night and when moving about in bed.\n12\nIt is treated with can-cer drugs. $plain",
            22 to "12 A Textbook of Care\nRadiotherapy helps. It is given once.\nReferences\n$ref",
            23 to "Bone Pain 13\n$ref\nTABLE 1.2 Doses by weight\nMorphine 5 mg",
            24 to "NAUSEA\nIntroduction\nNausea has many causes.", 25 to "Nausea 15\nGive an antiemetic.", 26 to "16 A Textbook of Care\nTry again.", 27 to "Nausea 17\nReview daily.",
            28 to "18 A Textbook of Care\nThe end.")
        return t.map { (n, s) -> AiText.Page(n, "Cover › 13. Kuulasma A, Wahlberg", s) }
    }

    @Test fun pagesReadyForAnAi() {
        val p = AiText.ready(book(), 10).associateBy { it.n }
        assertEquals("Bone Pain", p.getValue(20).section); assertEquals("Bone Pain", p.getValue(22).section); assertEquals("Nausea", p.getValue(24).section); assertEquals("Nausea", p.getValue(28).section)
        assertTrue(p.getValue(20).text, p.getValue(20).text.contains("Introduction … 11"))
        assertTrue(p.getValue(21).text, p.getValue(21).text.startsWith("It is worse at night and when moving about in bed. [12]") && p.getValue(21).text.contains("cancer drugs"))
        assertTrue(p.getValue(22).text, p.getValue(22).text.startsWith("Radiotherapy"))
        val md = AiText.file("Care", "p.", p.values.toList())
        assertTrue(md, md.contains("## Care, p. 11 (PDF 21)") && !md.contains('\uFFFD'))
    }

    @Test fun withoutReferenceLists() {
        val p = AiText.ready(book(), 10, refs = false).associateBy { it.n }
        assertTrue(p.getValue(20).text, p.getValue(20).text.contains("Bone pain is common."))      // "References" in a contents list isn't the list itself
        assertEquals("Radiotherapy helps. It is given once.", p.getValue(22).text.trim())
        assertTrue(p.getValue(23).text, p.getValue(23).text.contains("TABLE 1.2 Doses by weight") && !p.getValue(23).text.contains("Reyes"))
        assertTrue(p.getValue(24).text.contains("Nausea has many causes."))
    }

    /** A book without printed page numbers keeps its own section names, without "Cover" and reference entries. */
    @Test fun sectionsWithoutHeaders() {
        val p = AiText.ready(listOf(AiText.Page(1, "Cover › FEVER", "Text one."), AiText.Page(2, "Cover › 13. Kuulasma A, Wahlberg", "Text two.")), 0)
        assertEquals("FEVER", p[0].section); assertEquals(null, p[1].section); assertEquals(0, p[0].printed)
    }

    /** Books already read are repaired in the index, so searching "palliative" finds "pal-liative". */
    @Test fun repairsTheIndex() {
        val db = Db(ApplicationProvider.getApplicationContext<Context>())
        val id = db.upsert("content://test/mend", "Care", "General", 1L, 1L, "pdf")!!.first
        db.addChunk(db.writableDatabase, id, 1, plain); db.addChunk(db.writableDatabase, id, 2, "Hospices give pal-liative support" + "\uFFFD".repeat(50) + "12 at home.")
        db.markDone(id, 2)
        assertEquals(listOf(id), db.needMending())
        db.mend(id)
        assertTrue(db.needMending().isEmpty())
        assertEquals("Hospices give palliative support – 12 at home.", db.pageText(id, 2).trim())
        assertTrue(db.search("palliative hospices", null, null, 5, opts = SearchKit.Opts(focus = false)).any { it.page == 2 })
        assertFalse(Db.labelParts("Cover › FEVER").contains("Cover"))
        assertEquals("Pain.\nIntroduction to pain", Db.joinOverlap("Pain.\nIntroduction", "Introduction to pain"))
    }
}
