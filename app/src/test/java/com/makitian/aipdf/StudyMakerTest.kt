package com.makitian.aipdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that the quiz maker reads the model's replies in the forms small models actually write. */
class StudyMakerTest {
    // book text as a PDF gives it: a ligature (ﬁ), a word split across lines, odd dashes
    private val text = """
        Syncope is a transient, self-limited loss of consciousness due to acute global impairment of cerebral blood ﬂow.
        Neurally mediated syncope is the most common cause. Orthostatic hypotension is deﬁned as a reduction in systolic
        blood pressure of at least 20 mm Hg or diastolic blood pressure of at least 10 mm Hg within 3 min of stand-
        ing. Cardiac syncope, from arrhythmias such as ventricular tachycardia or atrial ﬁbrillation, carries a higher
        risk of death. Tilt-table testing at 60° can help confirm vasovagal syncope.
    """.trimIndent()

    private val mcq = StudyReq("quiz", "mcq", "medium", 5, "Syncope")
    private val case = StudyReq("quiz", "case", "hard", 5, "Syncope")
    private val tf = StudyReq("quiz", "tf", "medium", 5, "Syncope")
    private val cards = StudyReq("cards", "mcq", "medium", 5, "Syncope")

    @Test fun plainFormat() {
        val out = """
            Q: What is the most common cause of syncope?
            A) Cardiac arrhythmia
            B) Neurally mediated syncope
            C) Orthostatic hypotension
            D) Seizure
            ANSWER: B
            WHY: Neurally mediated syncope is the most common cause.
        """.trimIndent()
        val items = StudyMaker.parse(mcq, out)
        assertEquals(1, items.size)
        assertEquals(1, items[0].rightIndex)
        assertTrue(StudyMaker.supported(items[0], text))
    }

    @Test fun boldNumberedAndAnswerAsText() {
        val out = """
            Here are the questions:

            **Question 1:** Orthostatic hypotension is defined as a fall in systolic pressure of at least how much?
            **A.** 10 mm Hg
            **B.** 20 mm Hg
            **C.** 30 mm Hg
            **D.** 40 mm Hg
            **Correct answer:** B. 20 mm Hg
            **Explanation:** A reduction in systolic blood pressure of at least 20 mm Hg within 3 min of standing.

            **Question 2:**
            Which arrhythmia is named as a cause of cardiac syncope?
            (A) Sinus arrhythmia
            (B) Atrial fibrillation
            (C) First-degree block
            (D) Premature atrial beats
            Answer: Atrial fibrillation
            Rationale: Cardiac syncope comes from arrhythmias such as ventricular tachycardia or atrial fibrillation.
        """.trimIndent()
        val items = StudyMaker.parse(mcq, out)
        assertEquals(2, items.size)
        assertEquals(1, items[0].rightIndex)
        assertEquals(1, items[1].rightIndex)
        assertTrue("ligature/split words: " + StudyMaker.lastReject, items.all { StudyMaker.supported(it, text) })
    }

    @Test fun caseAgeIsNotCheckedButAnswerNumbersAre() {
        val out = """
            1. Q: A 67-year-old man faints after standing up quickly. His systolic pressure falls by 25 mm Hg within 2 minutes. What is the diagnosis?
            A) Vasovagal syncope
            B) Orthostatic hypotension
            C) Ventricular tachycardia
            D) Seizure
            ANSWER: B
            WHY: Orthostatic hypotension is a fall in systolic blood pressure of at least 20 mm Hg within 3 min of standing.
        """.trimIndent()
        val items = StudyMaker.parse(case, out)
        assertEquals(1, items.size)
        assertTrue(StudyMaker.lastReject, StudyMaker.supported(items[0], text))
        // a made-up number in the explanation is still caught
        assertFalse(StudyMaker.supported(items[0].copy(why = "A fall of at least 35 mm Hg within 3 min of standing."), text))
    }

    @Test fun falseStatementMayChangeANumber() {
        val out = """
            S: Orthostatic hypotension requires a systolic fall of at least 40 mm Hg.
            ANSWER: False
            WHY: The fall is at least 20 mm Hg systolic or 10 mm Hg diastolic within 3 min of standing.
        """.trimIndent()
        val items = StudyMaker.parse(tf, out)
        assertEquals(1, items.size)
        assertEquals("False", items[0].answer)
        assertTrue(StudyMaker.lastReject, StudyMaker.supported(items[0], text))
    }

    @Test fun cards() {
        val out = """
            FRONT: Most common cause of syncope
            BACK: Neurally mediated syncope
            ---
            Front: Tilt-table angle used to confirm vasovagal syncope
            Back: 60°
        """.trimIndent()
        val items = StudyMaker.parse(cards, out)
        assertEquals(2, items.size)
        assertTrue(StudyMaker.lastReject, items.all { StudyMaker.supported(it, text) })
    }

    @Test fun inventedAnswerIsRejected() {
        val out = """
            Q: Which drug is first-line for vasovagal syncope?
            A) Midodrine
            B) Fludrocortisone
            C) Metoprolol
            D) Paroxetine
            ANSWER: A
            WHY: Midodrine is the first-line drug treatment for recurrent vasovagal episodes.
        """.trimIndent()
        val items = StudyMaker.parse(mcq, out)
        assertEquals(1, items.size)
        assertFalse(StudyMaker.supported(items[0], text))
    }
}
