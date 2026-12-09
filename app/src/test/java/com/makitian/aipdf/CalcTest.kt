package com.makitian.aipdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app's own sums, tables read as rows, and numbers that are flagged but never swapped. */
class CalcTest {
    private val book = """
        Dengue with warning signs: start isotonic crystalloid at 5-7 mL/kg/hr for 1-2 hours, then reduce to 3-5 mL/kg/hr for 2-4 hours.
        Compensated shock: give a bolus of 20 mL/kg isotonic crystalloid over 15 minutes. If bleeding, transfuse packed red cells 10 mL/kg or fresh whole blood 20 mL/kg.
        | Degree: Moderate | Oral rehydration solution: 75 mL/kg over 4 hours |
        | Drug: Paracetamol | Dose: 15 mg/kg/dose | How often: every 6 hours | Maximum: 60 mg/kg/day |
        | Drug: Salbutamol (nebulised) | Dose: 0.15 mg/kg/dose | How often: every 20 minutes | Maximum: 5 mg per dose |
    """.trimIndent()

    private fun result(q: String) = Calc.work(q, listOf(book)).joinToString(" ; ") { it.result }

    @Test fun maintenanceFluids() {
        assertEquals("1,820 mL/day ; 76 mL/hr", result("maintenance fluid for a 36kg child"))
        assertEquals("600 mL/day ; 24 mL/hr", result("maintenance fluid for a 6 kg baby"))
        assertEquals("1,250 mL/day ; 50 mL/hr", result("maintenance fluids for 15kg"))
        assertEquals("1,600 mL/day ; 65 mL/hr ; 1,680 mL/day", result("maintenance plus 5% for a 25 kg child"))
        assertTrue(Calc.work("what is maintenance fluid", listOf(book)).isEmpty())
    }

    @Test fun perKgFromTheBook() {
        assertEquals("300 mg per dose", result("paracetamol dose for a 20 kg child"))
        assertEquals("1,200 mg per day", result("maximum daily paracetamol for a 20 kg child"))
        assertEquals("1.8 mg per dose", result("salbutamol nebulisation dose for a 12 kg child"))
        assertEquals("100–140 mL per hr", result("starting IV fluid rate for a 20 kg child with dengue warning signs"))
        assertEquals("160 mL", result("packed red cell transfusion volume for a 16 kg child"))
        assertEquals("300 mL", result("fluid bolus for a 15 kg child in shock"))
        assertEquals("750 mL", result("ORS for moderate dehydration in a 10 kg child"))
        assertEquals("", result("amoxicillin dose for an 18 kg child"))   // not in this book: nothing made up
    }

    @Test fun spacing() {
        assertEquals("maintenance fluid for a 36 kg child", Calc.spaced("maintenance fluid for a 36kg child"))
        assertEquals(36.0, Calc.weight("36kg")!!, 0.0)
    }

    @Test fun tableRowsKeepTheirNumbers() {
        val xml = "<w:document><w:body><w:p><w:r><w:t>Holliday-Segar</w:t></w:r></w:p><w:tbl>" +
            listOf(listOf("Weight (kg)", "Hourly", "Daily"), listOf("&lt;10 kg", "4 mL/kg/hr", "100 mL/kg/day"),
                listOf("&gt;20 kg", "60 mL + 1 mL/kg for every kg &gt;20 kg", "1500 mL + 20 mL/kg/day for every kg &gt;20"))
                .joinToString("") { r -> "<w:tr>" + r.joinToString("") { "<w:tc><w:p><w:r><w:t>$it</w:t></w:r></w:p></w:tc>" } + "</w:tr>" } +
            "</w:tbl></w:body></w:document>"
        val t = RichDoc.docx { if (it == "word/document.xml") xml.toByteArray() else null }.joinToString("\n") { it.indexText() }
        assertTrue(t, t.contains("| Weight (kg): <10 kg | Hourly: 4 mL/kg/hr | Daily: 100 mL/kg/day |"))
        assertTrue(t, t.contains("| Weight (kg): >20 kg | Hourly: 60 mL + 1 mL/kg for every kg >20 kg | Daily: 1500 mL + 20 mL/kg/day for every kg >20 |"))
        // a table is never cut short for the AI
        assertEquals(t, SearchKit.trim(t, listOf("maintenance"), 60))
    }

    @Test fun numbersAreFlaggedNeverSwapped() {
        val src = "Dengue warning signs: 10 mL/kg/hr then 5 mL/kg/hr."
        val out = AnswerKit.guard("Give 100 mL/kg/day for the first 10 kg and 50 mL/kg/day after [1].", listOf(src), "maintenance fluid for 36kg")
        assertTrue(out, out.contains("Give 100 mL/kg/day") && out.contains("50⚠️"))
        assertFalse(out, out.contains("Give 10 mL/kg/day"))
        // the app's own result counts as checked
        val ok = AnswerKit.guard("It is 1,820 mL/day [1].", listOf(src), "maintenance fluid for 36 kg", extra = "= **1,820 mL/day**")
        assertFalse(ok, ok.contains("⚠️ marks"))
    }

    @Test fun aiResultThatDiffersIsNoted() {
        val lines = Calc.work("maintenance fluid for a 12 kg child", emptyList())
        assertTrue(Calc.disagrees(lines, "### Working\n12 kg × 100 mL/kg/day = 1200 mL/day\n\n**Daily maintenance fluid requirement: 1200 mL/day** [1]"))
        assertFalse(Calc.disagrees(lines, "**Total: 1,100 mL/day** [1] and **44 mL/hr**"))
        assertFalse(Calc.disagrees(lines, "Use **100 mL/kg/day** for the first 10 kg [1]."))   // a rate, not an amount
        val dose = Calc.work("paracetamol dose for a 20 kg child", listOf(book))
        assertTrue(Calc.disagrees(dose, "**Dose: 200 mg per dose**"))
        assertFalse(Calc.disagrees(dose, "**Dose: 300 mg**, at most **1,200 mg/day**"))
    }

    @Test fun clearerQuestionsAreFullSentences() {
        assertEquals(listOf("What is the management of stye?", "What is stye?", "What causes stye?", "How is stye diagnosed?"), SearchKit.clearer("management for stye"))
        assertEquals("How are kidney stones diagnosed?", SearchKit.clearer("kidney stones")[2])
        assertEquals("What is the management of dengue?", SearchKit.clearer("dengue treatment")[0])
        assertEquals(listOf("What is the dose of paracetamol?", "What is paracetamol used for?", "What are the side effects of paracetamol?",
            "What are the contraindications to paracetamol?"), SearchKit.clearer("paracetamol dose"))
        assertEquals("What are the side effects of losartan?", SearchKit.clearer("losartan side effects")[0])
        assertTrue(SearchKit.clearer("diabetes").none { it.contains(" are diabetes") })
    }

    @Test fun searchWordsWithoutEverydayWords() {
        assertEquals("superficial skin infection child child antibiotic", SearchKit.ageless("superficial skin infection 5 years old child antibiotic"))
        assertEquals("infant with fever", SearchKit.ageless("8-month-old with fever"))
        assertEquals("fever for 5 days", SearchKit.ageless("fever for 5 days"))
        assertEquals("maintenance fluid 36 kg", SearchKit.ageless("maintenance fluid 36 kg"))
        assertEquals("impetigo, mupirocin, Staphylococcus aureus", SearchKit.keepKeywords("impetigo, household contacts, 2-5 years old, mupirocin, Staphylococcus aureus", "skin infection child"))
        assertEquals("MDR-TB, household contacts", SearchKit.keepKeywords("MDR-TB, household contacts", "household contacts of MDR-TB"))
    }
}
