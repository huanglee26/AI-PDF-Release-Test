package com.makitian.aipdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calculations from a book's formula: the arithmetic is redone, and the question's own values are accepted. */
class AnswerKitTest {
    private val book = "Holliday-Segar method for maintenance fluids: 100 mL/kg/day for the first 10 kg, 50 mL/kg/day for the next 10 kg, " +
        "and 20 mL/kg/day for each kg over 20 kg. The 4-2-1 rule gives the hourly rate: 4 mL/kg/h for the first 10 kg, 2 mL/kg/h for the next 10 kg, " +
        "and 1 mL/kg/h for each kg above 20 kg."
    private val q = "maintenance fluids for a 36kg child"

    @Test fun rightWorkingIsKept() {
        val a = "### Working\nFirst 10 kg × 100 mL/kg = 1000 mL [1]\nNext 10 kg × 50 mL/kg = 500 mL\nRemaining 36 kg − 20 kg = 16 kg\n" +
            "16 kg × 20 mL/kg = 320 mL\n1000 + 500 + 320 = 1,820 mL/day\n1820 ÷ 24 = 75.8 mL/hour\n\n**Total: 1,820 mL/day (about 76 mL/hour)** [1]"
        val out = AnswerKit.guard(a, listOf(book), q)
        assertFalse(out, out.contains("⚠️"))
        assertFalse(out, out.contains("recalculated"))
    }

    @Test fun wrongSumIsRecalculated() {
        val a = "10 kg × 4 mL/kg/h = 40 mL/h\n10 kg × 2 mL/kg/h = 20 mL/h\n36 kg − 20 kg = 16 kg\n16 kg × 1 mL/kg/h = 16 mL/h\n" +
            "40 + 20 + 16 = 86 mL/hour [1]\n**About 86 mL/hour** [1]"
        val out = AnswerKit.guard(a, listOf(book), q)
        assertTrue(out, out.contains("86⚠️ (working this out gives 76: check this step) mL/hour"))
        assertEquals(1, MathCheck.errors(a).size)
        // the bold total still says 86: it is in no book and no correct calculation, so it is marked
        assertTrue(out, out.contains("About 86⚠️") && !out.contains("⚠️⚠️") && !out.contains("40⚠️") && !out.contains("16⚠️"))
    }

    @Test fun answerForAnotherWeightIsWarned() {
        val a = "For a 6 kg child, give 4 mL/kg/h [1]."
        val out = AnswerKit.guard(a, listOf(book), q)
        assertTrue(out, out.startsWith("_⚠️ This answer doesn't use the value you gave (36kg)"))
    }

    @Test fun questionValuesAreNotFlagged() {
        val out = AnswerKit.guard("A 36 kg child needs 1 mL/kg/h for each kg above 20 kg [1].", listOf(book), q)
        assertFalse(out, out.contains("⚠️"))
    }

    @Test fun mathCheckBasics() {
        assertEquals("10 × 4 = 40", MathCheck.fix("10 × 4 = 40").first)
        assertEquals("10 x 4 = 44⚠️ (working this out gives 40: check this step)", MathCheck.fix("10 x 4 = 44").first)
        // markdown bold around a result is not multiplication
        assertEquals(listOf("1000 + 500 + 20 = 1820 mL/day — but working it out gives 1520"),
            MathCheck.errors("1000 + 500 + 20 = **1820 mL/day**").map { it })
        assertTrue(MathCheck.errors("1000 + 500 + 320 = **1820 mL/day**").isEmpty())
        assertEquals("(36 − 20) × 1 = 16 mL/h", MathCheck.fix("(36 − 20) × 1 = 16 mL/h").first)
        assertEquals("1820 / 24 ≈ 76", MathCheck.fix("1820 / 24 ≈ 76").first)
        // not calculations: left alone
        assertEquals("Day 1 = loading dose", MathCheck.fix("Day 1 = loading dose").first)
        assertEquals("BMI = weight / height²", MathCheck.fix("BMI = weight / height²").first)
        assertEquals("The 4-2-1 rule: 10 kg × 4 mL/kg/h = 40 mL/h", MathCheck.fix("The 4-2-1 rule: 10 kg × 4 mL/kg/h = 40 mL/h").first)
    }

    @Test fun latexAndBracketsAreChecked() {
        val a = "Remaining weight (36 kg - 20 kg = 10 kg): \$20 \\text{ mL/kg/day} \\times 10 \\text{ kg} = 320 \\text{ mL/day}\$ [1]."
        val plain = AnswerKit.delatex(a)
        assertEquals("Remaining weight (36 kg - 20 kg = 10 kg): 20 mL/kg/day × 10 kg = 320 mL/day [1].", plain)
        assertEquals(2, MathCheck.errors(plain).size)
        assertEquals("1000 mL/day + 500 mL/day = **1500 mL/day**", AnswerKit.delatex("\$1000 \\text{ mL/day} + 500 \\text{ mL/day} = \\mathbf{1500 \\text{ mL/day}}\$"))
        assertEquals("costs \$5 and 10% off", AnswerKit.delatex("costs \$5 and 10\\% off"))
    }

    @Test fun promptAsksForWorking() {
        val p = AnswerKit.prompt(q, listOf(Src("Nelson", "p.", 400, book, true)), null, null, "detailed", 800)
        assertTrue(p.contains("### Working") && p.contains("Remaining 7 km − 2 km = 5 km"))
        assertFalse(AnswerKit.prompt("what is dengue", listOf(Src("B", "p.", 1, book)), null, null, "detailed", 800).contains("### Working"))
    }

    /** The phone answer from the report: a list's "- " was read as a minus (giving −24), and checking twice marked it twice. */
    @Test fun bulletIsNotMinusAndMarkedOnce() {
        val a = "### Working\n- 6 kg × 4 mL/kg/hr = 240 mL/hr$\n- 36 kg − 20 kg = 16 kg"
        val once = AnswerKit.guard(a, listOf("4 mL/kg/h for the first 10 kg"), "maintenance fluid for 36kg", true)
        val twice = AnswerKit.guard(once, listOf("4 mL/kg/h for the first 10 kg"), "maintenance fluid for 36kg", true)
        assertTrue(once, once.contains("gives 24:"))
        assertFalse(once, once.contains("-24") || once.contains("−24"))
        assertEquals(1, Regex("working this out gives").findAll(twice).count())
        assertFalse(once, once.contains("$"))
        assertTrue(MathCheck.errors("- 36 kg − 20 kg = 16 kg").isEmpty())
        assertEquals("VALUES FROM THE QUESTION (use exactly these, unchanged): 36 kg", AnswerKit.givenValues("maintenance fluid for 36kg child"))
    }
}
