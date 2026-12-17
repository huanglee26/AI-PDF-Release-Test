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
        assertEquals("300 mL over 15 minutes", result("fluid bolus for a 15 kg child in shock"))
        assertEquals("750 mL over 4 hours", result("ORS for moderate dehydration in a 10 kg child"))
        listOf("Urine output in a child with diarrhea on ORS should reach 1 mL/kg/hr.", "ORS is enough when urinary flow is over 0.5 mL/kg / hour.").forEach { assertTrue(it, Calc.work("how much ORS for a 24 kg child with diarrhea", listOf(it)).isEmpty()) }
        assertEquals("", result("amoxicillin dose for an 18 kg child"))   // not in this book: nothing made up
    }

    /** "10,000" typed in a calculator was read as 10. */
    @Test fun commas() {
        listOf("10,000" to 10000.0, "1,234,567.5" to 1234567.5, "1,5" to 1.5, "0,125" to 0.125, "12.5" to 12.5, "-1,200" to -1200.0, "10,0000" to null, "10," to null, "" to null)
            .forEach { (s, want) -> assertEquals(s, want, Calc.typed(s)) }
        assertEquals("Read as 10,000", Calc.commaHint("10,000")); assertEquals(null, Calc.commaHint("10000"))
        assertEquals(listOf(90.0, 100.0, 85.0), Calc.numbers("90,100,85")); assertEquals(listOf(1200.0, 1350.0), Calc.numbers("1,200 1,350"))
        val anc = Calc.CALCULATORS.first { it.name == "Absolute neutrophil count" }
        val plain = anc.run(mapOf("w" to "10000", "s" to "60")); val comma = anc.run(mapOf("w" to "10,000", "s" to "60"))
        assertTrue(plain.isNotEmpty()); assertEquals(plain.map { it.result }, comma.map { it.result })
    }

    /** The converter offers only units of one kind, and small results aren't rounded to 0. */
    @Test fun units() {
        assertEquals("0.00002 kg", Calc.convert(20.0, "mg", "kg")!!.result)
        assertEquals("0.02 g", Calc.convert(20.0, "mg", "g")!!.result)
        assertEquals("500 mcg", Calc.convert(0.5, "mg", "mcg")!!.result)
        assertEquals("29.5735 mL", Calc.convert(2.0, "tbsp", "mL")!!.result)
        assertEquals("98.6 °F", Calc.convert(37.0, "°C", "°F")!!.result)
        assertEquals(Calc.UNIT_NAMES.toSet(), Calc.UNIT_START.keys.flatMap { Calc.unitsOf(it) }.toSet())
        Calc.UNIT_START.forEach { (kind, pair) -> Calc.unitsOf(kind).forEach { a -> Calc.unitsOf(kind).forEach { b ->
            assertFalse("$a to $b", Calc.convert(1.0, a, b)!!.result.let { it.contains("can't") || it.startsWith("0 ") && kind != "Temperature" })
        } }; assertEquals(kind, Calc.unitKind(pair.first)); assertEquals(kind, Calc.unitKind(pair.second)) }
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

    private fun calc(name: String, vararg v: Pair<String, String>) = Calc.shown(Calc.CALCULATORS.first { it.name == name }.run(mapOf(*v)))
    private fun has(text: String, vararg want: String) = want.forEach { assertTrue("$it not in:\n$text", text.contains(it)) }

    /** The research formulas give what SciPy gives. */
    @Test fun researchFormulas() {
        has(calc("Sample size: one proportion", "cl" to "95%", "p" to "50", "d" to "5"), "**385**")
        has(calc("Sample size: one proportion", "cl" to "95%", "p" to "50", "d" to "5", "N" to "1,000", "de" to "1.5", "nr" to "10"), "**385**", "**278**", "**417**", "**464**")
        has(calc("Sample size: Slovin's formula", "N" to "1000", "e" to "5"), "**286**")
        has(calc("Sample size: one mean", "cl" to "95%", "s" to "15", "d" to "3"), "**97**")
        has(calc("Sample size: compare two proportions", "cl" to "95%", "pw" to "80%", "p1" to "50", "p2" to "30"), "**91 in each group**")
        has(calc("Sample size: compare two means", "cl" to "95%", "pw" to "80%", "s" to "10", "d" to "5"), "**63 in each group**")
        has(calc("Sample size: compare two means", "cl" to "95%", "pw" to "90%", "s" to "10", "d" to "5"), "**85 in each group**")
        val t = calc("Odds ratio and relative risk (2×2 table)", "a" to "20", "b" to "80", "c" to "10", "d" to "90")
        has(t, "**2.25 (95% CI 0.99–5.09)**", "**2 (95% CI 0.99–4.05)**", "**10 points (95% CI 0.2 to 19.8)**", "every 10 people", "**3.92, p = 0.0477**", "includes 1"); assertFalse(t.contains("Fisher"))
        has(calc("Odds ratio and relative risk (2×2 table)", "a" to "3", "b" to "7", "c" to "0", "d" to "10"), "**9.8 (95% CI 0.44–219.25)**", "0.5 added", "Fisher's exact test", "**p = 0.211**")
        has(calc("Diagnostic test accuracy", "tp" to "90", "fp" to "30", "fn" to "10", "tn" to "170", "pr" to "5"), "**90% (95% CI 82.6%–94.5%)**", "**85% (95% CI 79.4%–89.3%)**", "**75% (", "**94.4% (",
            "= **6**", "**0.118**", "**86.7%**", "**PPV 24%, NPV 99.4%**")
        has(calc("Confidence interval: proportion", "cl" to "95%", "x" to "45", "n" to "150"), "**30% (95% CI 23.2%–37.8%)**")
        has(calc("Confidence interval: mean", "cl" to "95%", "m" to "50", "s" to "10", "n" to "25"), "2.064", "**50 (95% CI 45.872 to 54.128)**")
        has(calc("Compare two means (t-test)", "m1" to "52", "s1" to "10", "n1" to "30", "m2" to "46", "s2" to "12", "n2" to "35"), "**6 (95% CI 0.546 to 11.454)**", "**t = 2.2, df = 63, p = 0.0316**", "**0.54**")
        has(calc("Correlation and regression", "x" to "1 2 3 4 5 6", "y" to "2, 4, 5, 4, 6, 8"), "**r = 0.917, p = 0.0102**", "**Y = 1.333 + 1 × X**", "**0.84**")
        has(calc("Correlation and regression", "x" to "1 2 3 4", "y" to "2 4 5"), "each X needs its Y")
        has(calc("Cronbach's alpha", "k" to "10", "si" to "8.5", "st" to "30.2"), "**0.798**", "acceptable")
        has(calc("Cohen's kappa", "a" to "40", "b" to "9", "c" to "6", "d" to "45"), "**0.7**", "substantial")
        has(calc("Weighted mean (Likert scale)", "5" to "12", "4" to "20", "3" to "8", "2" to "6", "1" to "4"), "**3.6**", "3.41–4.20: agree", "**1.21**")
        listOf(Triple(2.0, 10.0, 0.073388035), Triple(0.5, 3.0, 0.651447965), Triple(12.0, 5.0, 7.08949e-5), Triple(1.96, 1e6, 0.0499961)).forEach { (x, df, p) -> assertEquals(p, ResearchCalc.tP(x, df), p * 1e-4) }
        listOf(10.0 to 2.228139, 3.0 to 3.182446, 24.0 to 2.063899).forEach { (df, q) -> assertEquals(q, ResearchCalc.tFor("95%", df), 1e-5) }
        listOf(3.841459 to 0.05, 10.0 to 0.0015654, 0.1 to 0.75183).forEach { (x, p) -> assertEquals(p, ResearchCalc.chiP(x), p * 1e-4) }
        // rare outcomes in very large groups
        assertEquals(0.0390604, ResearchCalc.fisher(8, 199_992, 1, 199_999), 1e-5); assertEquals(0.0214843, ResearchCalc.fisher(9, 4_999_991, 1, 4_999_999), 1e-5)
        has(calc("Odds ratio and relative risk (2×2 table)", "a" to "8", "b" to "199992", "c" to "1", "d" to "199999"), "Fisher's exact test", "**p = 0.0391**", "below instead")
        assertEquals(0.0734276, ResearchCalc.fisher(20, 80, 10, 90), 1e-5); assertEquals(0.2105263, ResearchCalc.fisher(3, 7, 0, 10), 1e-5)
        // nonsense gives no result rather than a wrong one
        assertEquals("", calc("Odds ratio and relative risk (2×2 table)", "a" to "2.5", "b" to "7", "c" to "1", "d" to "10")); assertEquals("", calc("Confidence interval: proportion", "cl" to "95%", "x" to "20", "n" to "10"))
        assertEquals(14, ResearchCalc.ALL.size)
    }

    @Test fun sofaAndSchwartz() {
        has(calc("SOFA", "r" to "100–199 with breathing support", "p" to "50–99", "l" to "Under 1.2", "h" to "MAP under 70", "g" to "13–14", "k" to "2.0–3.4"), "**9 out of 24**")
        has(calc("eGFR in children (Schwartz)", "h" to "110", "cr" to "0.5", "cu" to "mg/dL"), "**90.9 mL/min/1.73 m²**")
        has(calc("eGFR in children (Schwartz)", "h" to "110", "cr" to "44.2", "cu" to "µmol/L"), "**90.9 mL/min/1.73 m²**")
    }
}
