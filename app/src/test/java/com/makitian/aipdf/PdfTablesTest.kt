package com.makitian.aipdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Captioned tables whose cells run over several lines, laid out like those in real textbooks. */
class PdfTablesTest {
    private val gs = ArrayList<PdfTables.Glyph>(); private val flat = StringBuilder()
    /** One printed line: texts at their places from the left (letters 5 wide, lines 12 apart). */
    private fun line(y: Int, vararg at: Pair<Int, String>) {
        at.forEach { (x, t) -> t.forEachIndexed { i, c -> if (c != ' ') gs += PdfTables.Glyph(c, x + i * 5f, y.toFloat(), x + i * 5f + 4.5f, y + 8f) } }
        flat.append(at.joinToString(" ") { it.second }).append('\n')
    }
    private fun prose(y: Int) { line(y, 50 to "Opioids relieve pain in most people when the dose is changed with care each day."); line(y + 12, 50 to "Ask about sleep, mood and bowel habit at every visit and write the answers down.") }
    private fun rows(t: String?) = t.orEmpty().lines().filter { it.startsWith("|") }

    @Test fun wrappedCells() {
        line(40, 50 to "TABLE 5.1 Medicines for nerve pain")
        line(60, 50 to "Drug", 170 to "Starting dose", 330 to "Recovery")
        line(80, 50 to "Gabapentin (oral", 170 to "300 mg at night", 330 to "Better in about 15% of")
        line(92, 56 to "capsules)", 176 to "for 3 days", 336 to "people by 2 weeks")
        line(104, 50 to "Duloxetine", 170 to "30 mg once daily", 330 to "Pain falls within 1.5")
        line(116, 176 to "with food", 336 to "months")
        prose(150)
        val out = PdfTables.rebuild(flat.toString(), gs)
        assertEquals(out, listOf("| Drug: Gabapentin (oral capsules) | Starting dose: 300 mg at night for 3 days | Recovery: Better in about 15% of people by 2 weeks |",
            "| Drug: Duloxetine | Starting dose: 30 mg once daily with food | Recovery: Pain falls within 1.5 months |"), rows(out))
        assertTrue(out!!.contains("TABLE 5.1 Medicines for nerve pain\n|") && out.contains("Opioids relieve pain"))
        // a book read before: the passage holds the table's loose lines, the answer gets the rows
        val p = PdfTables.forPassage("[Pain] Gabapentin (oral 300 mg at night Better in about 15% of capsules) for 3 days people by 2 weeks Duloxetine", flat.toString(), gs)
        assertTrue(p, p!!.startsWith("[Pain] TABLE 5.1") && rows(p).size == 2)
        assertNull(PdfTables.forPassage("Ask about sleep, mood and bowel habit at every visit and write the answers down.", flat.toString(), gs))
    }

    /** Nothing shows where one row ends and the next begins: the text is left alone, not guessed. */
    @Test fun unclearRowsAreLeftAlone() {
        line(40, 50 to "TABLE 5.2 Medicines for nausea")
        line(60, 50 to "Drug", 170 to "Dose", 330 to "Notes")
        line(80, 50 to "Haloperidol", 170 to "0.5 mg at night", 330 to "Watch for stiffness")
        line(92, 330 to "and restlessness")
        line(104, 50 to "Metoclopramide", 170 to "10 mg three times", 330 to "Not in bowel")
        line(116, 50 to "tablets", 170 to "a day", 330 to "obstruction")
        prose(150)
        assertNull(PdfTables.rebuild(flat.toString(), gs))
    }

    /** Rows set in under a group name keep their own numbers. */
    @Test fun groupsOfRows() {
        line(40, 50 to "Table 6 Results of the trial")
        line(60, 50 to "Characteristic", 200 to "Drug", 300 to "Placebo")
        line(80, 50 to "All patients", 200 to "100", 300 to "98")
        line(92, 60 to "Under 65", 200 to "40", 300 to "44"); line(104, 60 to "65 and over", 200 to "60", 300 to "54")
        line(116, 50 to "Deaths", 200 to "12", 300 to "25")
        prose(150)
        assertEquals(listOf("| Characteristic: All patients | Drug: 100 | Placebo: 98 |", "| Characteristic: All patients – Under 65 | Drug: 40 | Placebo: 44 |",
            "| Characteristic: All patients – 65 and over | Drug: 60 | Placebo: 54 |", "| Characteristic: Deaths | Drug: 12 | Placebo: 25 |"), rows(PdfTables.rebuild(flat.toString(), gs)))
    }

    /** A page laid out like one from a phone test: stacked column names, thin letters with wide spaces after them, footnotes, two tables. */
    @Test fun stackedNamesAndThinLetters() {
        val all = javaClass.getResource("/table-page.txt")!!.readText().split("\n"); val n = all[0].toInt()
        val g = all.subList(1, n + 1).map { l -> l.split(" ").map { it.toInt() }.let { PdfTables.Glyph(it[0].toChar(), it[1] / 1e4f, it[2] / 1e4f, it[3] / 1e4f, it[4] / 1e4f) } }
        val out = PdfTables.rebuild(all.drop(n + 1).joinToString("\n"), g); val r = rows(out)
        assertEquals(out, 12 + 4, r.size)
        assertEquals("| IDB FORM: Pure | IDB TYPE: IDB3A | INHERITED: AD | GENE: KTA1 | SEEDLING ONSET: +++ | PLANT CHARACTERISTICS †: None | MICROSCOPE FINDINGS (ROOT): Normal |", r[0])
        assertEquals("| IDB FORM: Complicated | IDB TYPE: IDB11 | INHERITED: AR | GENE: KOAA1740 | SEEDLING ONSET: +++ | PLANT CHARACTERISTICS †: Incomplete flowering, stunting | MICROSCOPE FINDINGS (ROOT): Uneven root thickness, thin outer layer |", r[9])
        assertEquals("| MINERAL DEFICIENCY: FE-D | AGE AT PRESENTATION: Infancy to early childhood | COGNITIVE DELAY: In most | OVERGROWN FEATURES: Yes | STUNTED FEATURES: Yes | STEM FEATURES: Yes | SPOTS: Yes | ROOT FEATURES: Yes | COLOUR FEATURES: No |", r[14])
        assertTrue(out!!.contains("\n*Onset before the 18th day."))
    }
}
