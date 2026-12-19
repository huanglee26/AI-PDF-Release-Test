package com.makitian.aipdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs on an Android phone (an emulator in the GitHub workflow). Android's regex engine (ICU) refuses some patterns a PC
 * accepts, and a pattern kept in an object breaks the whole object: the app can't open. The unit tests run on a PC, so
 * these checks run here.
 */
@RunWith(AndroidJUnit4::class)
class OnAndroidTest {
    private fun syntax(t: Throwable?): Throwable? = generateSequence(t) { it.cause }.firstOrNull { it is java.util.regex.PatternSyntaxException }

    /** Every class of the app starts: objects compile their patterns when they start. */
    @Test fun everyClassStarts() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val names = dalvik.system.DexFile(ctx.packageCodePath).entries().toList().filter { it.startsWith("com.makitian.aipdf.") }
        val bad = ArrayList<String>()
        names.forEach { n ->
            try { Class.forName(n, true, ctx.classLoader) } catch (t: Throwable) {
                syntax(t)?.let { bad += "$n: ${it.message}" } ?: println("ONANDROID note $n: $t")
            }
        }
        println("ONANDROID classes started: ${names.size}")
        assertTrue("Patterns Android refuses:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** Every pattern written in the app's code (listed by .github/regex_literals.py into RegexLiterals.kt) compiles on Android. */
    @Test fun everyPatternCompiles() {
        val bad = RegexLiterals.ALL.mapNotNull { (where, p) -> runCatching { Regex(p) }.exceptionOrNull()?.let { "$where: ${it.message}" } }
        println("ONANDROID patterns checked: ${RegexLiterals.ALL.size}")
        assertTrue("Patterns Android refuses:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** The answer checks work on Android as on a PC. */
    @Test fun answerChecksWork() {
        val page = "Aspirin within 24-48 hours after stroke onset. Anti platelet ° Clopidogrel 75 mg OD therapy ° Cilostazol 100 mg BID 0 Triflusal 300 mg BID"
        val r = AnswerKit.readable(page)
        assertTrue(r, r.contains("within 24 to 48 hours") && r.contains("\n- Cilostazol 100 mg BID"))
        val g = AnswerKit.guard("- Aspirin within 248 to 488 hours; Clopidogral 750 mg OD [1].", listOf(page), "stroke")
        assertTrue(g, g.contains("within 24 to 48 hours") && g.contains("Clopidogrel 75 mg OD"))
        assertTrue(AnswerKit.numberQuestion("What is the dose of aspirin?"))
        val sen = AnswerKit.bookSentence(AnswerKit.citedPart("Give aspirin within 24 to 48 hours [1].", 1), page)
        assertTrue(sen.toString(), sen?.startsWith("Aspirin within 24 to 48 hours") == true)
        Calc.CALCULATORS.forEach { it.run(emptyMap()) }
    }
}
