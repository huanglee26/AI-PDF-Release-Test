package com.makitian.aipdf

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp

/** The calculator picker and the step-by-step view, drawn on a phone-sized screen (pictures in app/build/shots). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xhdpi", application = android.app.Application::class)
@OptIn(ExperimentalRoborazziApi::class)
class ToolShots {
    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, vararg mustShow: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        // the clock moves by hand: a focused text box blinks its cursor forever, so the screen is never "idle"
        rule.mainClock.autoAdvance = false
        rule.setContent { MaterialTheme(colorScheme = darkColorScheme()) { content() } }
        rule.mainClock.advanceTimeBy(1500)
        mustShow.forEach { t -> assertTrue("$name shows \"$t\"", rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) }
        val out = File("build/shots/$name.png"); out.parentFile.mkdirs()
        captureScreenRoboImage(out.path)
        assertTrue("picture of $name", out.length() > 1000)
    }

    @Test fun calculatorList() = shot("calc-list", "BMI", "eGFR and creatinine clearance", "CURB-65") { CalculatorsDialog {} }
    // the panel on its own (in a dialog, Robolectric's focused text box never goes idle)
    private fun panel(name: String, values: Map<String, String>): @androidx.compose.runtime.Composable () -> Unit = {
        androidx.compose.material3.Surface(androidx.compose.ui.Modifier.fillMaxSize()) {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(16.dp)) {
                CalculatorsPanel(Calc.CALCULATORS.first { it.name == name }, androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateMapOf<String, String>().also { it.putAll(values) } }) {}
            }
        }
    }
    @Test fun calculatorBmi() = shot("calc-bmi", "31.5 kg/m²", "obese class I", content = panel("BMI", mapOf("w" to "70", "h" to "149")))
    @Test fun calculatorKidney() = shot("calc-egfr", "68 mL/min/1.73 m²", "61.4 mL/min",
        content = panel("eGFR and creatinine clearance", mapOf("a" to "65", "sex" to "Male", "cr" to "105", "cu" to "µmol/L", "w" to "70")))
    @Test fun unitConverter() {
        shot("calc-units", "Weight", "Temperature", "Swap", "0.02", "1 mg = 0.001 g", content = panel("Unit converter", mapOf("v" to "20")))
        // nothing of another kind is on the screen
        listOf("tbsp", "mL", "can't convert").forEach { t -> assertTrue(t, rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) }
    }
    @Test fun researchTable() = shot("calc-2x2", "Odds ratio", "2.25 (95% CI 0.99–5.09)", "Relative risk", "p = 0.0477",
        content = panel("Odds ratio and relative risk (2×2 table)", mapOf("a" to "20", "b" to "80", "c" to "10", "d" to "90")))
    @Test fun researchSample() = shot("calc-sample", "Expected proportion", "385", "464",
        content = panel("Sample size: one proportion", mapOf("cl" to "95%", "p" to "50", "d" to "5", "N" to "1,000", "de" to "1.5", "nr" to "10")))
    @Test fun steroidMenu() = shot("calc-steroid", "Prednisone", "Dexamethasone", content = panel("Steroid equivalents", mapOf("d" to "Prednisone", "mg" to "20")))
    @Test fun calculatorInChat() = shot("calc-in-chat", "Amount for your patient", "1,800 mL over 3-4 hr", "Severe dehydration", "check it on the source page", "Glasgow Coma Scale", "Hide") {
        androidx.compose.material3.Surface(androidx.compose.ui.Modifier.fillMaxSize()) {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                val page = "| Degree: Some dehydration | Rehydration: Children: ORS 75 mL/kg over 3-4 hr |\n| Degree: Severe dehydration | Rehydration: Children: Ringer lactate 20 mL/kg over 30 min, then ORS 100 mL/kg over 4 hr |"
                AnswerCalculator("how many ml of ORS should be given to children for watery diarrhea?", listOf(page), androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateMapOf("w" to "24") }, true)
                AnswerCalculator("What is the Glasgow coma scale?", emptyList(), androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateMapOf() }, true)
            }
        }
    }
    @Test fun readingBar() = shot("reading-bar", "Reading your books: 3 of 9 done", "page 400/4000", "6 books not read yet", "Reading stopped before it finished.", "Continue") {
        androidx.compose.material3.Surface(androidx.compose.ui.Modifier.fillMaxSize()) {
            androidx.compose.foundation.layout.Column {
                ReadingBar(true, "Indexing 4/9: Nelson Pediatrics — page 400/4000", 3, 9, 0.1f) {}
                ReadingBar(false, "Indexing 4/9: Nelson Pediatrics — page 400/4000", 3, 9) {}
                ReadingBar(false, "Library up to date", 9, 9) {}
            }
        }
    }
    @Test fun stepByStep() {
        val steps = FlowKit.parse("1. Is the infant younger than 3 months with a fever? [1]\nIf yes → admit, take cultures and give antibiotics.\nIf no → go to step 2.\n" +
            "2. Are there danger signs?\nIf yes → admit.\nIf no → go to step 3.\n3. Treat at home and review in 48 hours.")
        assertTrue("an algorithm", FlowKit.isAlgorithm(steps))
        shot("steps", "Step 1 of 3", "younger than 3 months") { FlowDialog(steps) {} }
    }

    @Test fun searchResults() {
        val ins = listOf(
            ResultKit.In(1, "WHO Pocket Book of Hospital Care", "Pedia", "pdf", 45, "[Dengue › Management] Dengue is a viral infection spread by mosquitoes. " +
                "Give Ringer's lactate 10 mL/kg over 1 hour for warning signs. Recheck the haematocrit.", 0),
            ResultKit.In(2, "Pharmacology Pocket", "Pharma", "pdf", 2, "Drug | Dose | Maximum\nParacetamol | 15 mg/kg/dose | 60 mg/kg/day\nAmoxicillin | 40 mg/kg/dose | 2 g per dose", 1),
            ResultKit.In(1, "WHO Pocket Book of Hospital Care", "Pedia", "pdf", 44, "Warning signs of dengue: abdominal pain, persistent vomiting, mucosal bleeding.", 2),
            ResultKit.In(3, "Dengue Reviewer", "Pedia", "docx", 3, "Fluids for dengue with warning signs: start isotonic crystalloid at 5–7 mL/kg/hour for 1–2 hours.", 3),
        )
        shot("search-results", "WHO Pocket Book of Hospital Care", "For an online AI", "Has a table", "Dengue › Management") {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(12.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                SearchResultsView("dengue fluids with warning signs", listOf("dengue", "fluid", "warning", "signs", "paracetamol"), ins, { if (it == "pdf") "p." else "sec." },
                    listOf("dhf", "crystalloid"), onOpen = {}, onSearch = {}, onCalc = {}, onSharper = {}, onShare = { _, _ -> })
            }
        }
    }

    @Test fun calculatorsTab() = shot("calc-tab", "Search calculators", "⭐ Favourites", "Percentage", "Body and doses") {
        CalculatorsScreen(true, setOf("BMI", "Percentage"), listOf("eGFR and creatinine clearance"), {}, {})
    }
    @Test fun calculatorsTabGeneral() {
        shot("calc-tab-general", "Unit converter", "Medical calculators are hidden") { CalculatorsScreen(false, emptySet(), emptyList(), {}, {}) }
        assertTrue("no medical ones", rule.onAllNodesWithText("BMI", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }
}
