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
    @Test fun stepByStep() {
        val steps = FlowKit.parse("1. Is the infant younger than 3 months with a fever? [1]\nIf yes → admit, take cultures and give antibiotics.\nIf no → go to step 2.\n" +
            "2. Are there danger signs?\nIf yes → admit.\nIf no → go to step 3.\n3. Treat at home and review in 48 hours.")
        assertTrue("an algorithm", FlowKit.isAlgorithm(steps))
        shot("steps", "Step 1 of 3", "younger than 3 months") { FlowDialog(steps) {} }
    }
}
