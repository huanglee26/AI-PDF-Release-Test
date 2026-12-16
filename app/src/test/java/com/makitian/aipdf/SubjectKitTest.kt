package com.makitian.aipdf

import org.junit.Assert.assertEquals
import org.junit.Test

/** Sorting books into subject folders, and the folder filter. */
class SubjectKitTest {
    @Test fun byTitle() = listOf("Nelson Textbook of Pediatrics 22nd edition" to "Medicine/Pediatrics", "Williams Obstetrics 26e" to "Medicine/Obstetrics and Gynecology",
        "Swanson's Family Medicine Review" to "Medicine/Family and Community Medicine", "Obligations and Contracts" to "Law", "Stewart Calculus Early Transcendentals" to "Mathematics",
        "Intermediate Accounting Kieso" to "Business/Accounting and Finance", "IMG_2024" to "").forEach { (t, want) -> assertEquals(t, want, SubjectKit.guess(t, emptyList())) }

    /** A file name that says nothing: the text decides. */
    @Test fun byText() = listOf("Pediatric Handbook" to "Medicine/Pediatrics", "Adult Medicine Notes" to "Medicine/Internal Medicine", "Pharmacology Pocket" to "Medicine/Pharmacology",
        "Infectious Diseases" to "Medicine/Infectious Diseases").forEach { (b, want) ->
        assertEquals(b, want, SubjectKit.guess("scan001", SampleLibrary.BOOKS.first { it.name == b }.pages.map { it.text }))
    }

    @Test fun tickingFolders() {
        val f = listOf("Medicine/Surgery", "Law", "Medicine/Pediatrics", "Medicine")
        assertEquals(listOf("Law", "Medicine", "Medicine/Pediatrics", "Medicine/Surgery"), SubjectKit.tree(f))
        val med = SubjectKit.toggle(f, emptySet(), "Medicine")
        assertEquals(setOf("Medicine", "Medicine/Pediatrics", "Medicine/Surgery"), med)
        assertEquals("Medicine", SubjectKit.label(f, med))
        assertEquals("2 folders", SubjectKit.label(f, setOf("Law", "Medicine/Surgery")))
        assertEquals(null, SubjectKit.label(f, SubjectKit.toggle(f, med, "Medicine")))
        assertEquals("Medicine/Pedia", SubjectKit.tidy(" Medicine / Pedia/ ")); assertEquals(null, SubjectKit.tidy(" / "))
    }
}
