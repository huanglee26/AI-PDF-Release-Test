package com.makitian.aipdf

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The pen toolbar: its choices are kept, shapes and the lasso work, marks move, and it draws (pictures in app/build/shots). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-xhdpi", application = android.app.Application::class)
class PenKitTest {
    @get:Rule val rule = createComposeRule()

    @Test fun choicesAreKept() {
        var saved = ""
        val a = PenState(null) { saved = it }
        assertEquals(PenTool.PEN, a.tool); assertEquals("bottom", a.place)
        a.tool = PenTool.HL; a.hlSize = 2; a.straightHl = true; a.shape = PenShape.OVAL; a.place = "left"
        a.tools = listOf(PenTool.PEN, PenTool.MASK, PenTool.ERASER); a.collapsed = true
        a.store()
        val b = PenState(saved) {}
        assertEquals(PenTool.HL, b.tool); assertEquals(2, b.hlSize); assertTrue(b.straightHl); assertEquals(PenShape.OVAL, b.shape)
        assertEquals("left", b.place); assertEquals(listOf(PenTool.PEN, PenTool.MASK, PenTool.ERASER), b.tools); assertTrue(b.collapsed)
        assertEquals("hl", b.inkName); assertEquals(PenState.HL_WIDTHS[2], b.width)
        // rubbish saved text falls back to the defaults
        val c = PenState("tool=NOPE;ps=x;tl=") {}
        assertEquals(PenTool.PEN, c.tool); assertEquals(1, c.penSize); assertEquals(PenTool.entries.toList(), c.tools)
    }

    @Test fun shapesAndLasso() {
        val a = Offset(0.1f, 0.1f); val b = Offset(0.5f, 0.3f)
        assertEquals(listOf(a, b), PenGeometry.shape(PenShape.LINE, a, b))
        val rect = PenGeometry.shape(PenShape.RECT, a, b)
        assertEquals(5, rect.size); assertEquals(rect.first(), rect.last())
        val arrow = PenGeometry.shape(PenShape.ARROW, a, b)
        assertEquals(5, arrow.size); assertEquals(b, arrow[1]); assertEquals(b, arrow[3])
        // the arrow's head points back toward the start
        assertTrue(arrow[2].x < b.x && arrow[4].x < b.x)
        val oval = PenGeometry.shape(PenShape.OVAL, a, b)
        assertEquals(49, oval.size)
        oval.forEach { p -> assertTrue(p.x in 0.0999f..0.5001f && p.y in 0.0999f..0.3001f) }
        // a wobbly highlighter line becomes level
        val s = PenGeometry.straighten(listOf(Offset(0.1f, 0.40f), Offset(0.2f, 0.42f), Offset(0.3f, 0.38f)))
        assertEquals(2, s.size); assertEquals(s[0].y, s[1].y); assertEquals(0.40f, s[0].y, 0.001f)
        // lasso
        val loop = listOf(Offset(0.2f, 0.2f), Offset(0.6f, 0.2f), Offset(0.6f, 0.6f), Offset(0.2f, 0.6f))
        assertTrue(PenGeometry.inside(loop, Offset(0.4f, 0.4f)))
        assertFalse(PenGeometry.inside(loop, Offset(0.7f, 0.4f)))
        assertFalse(PenGeometry.inside(loop, Offset(0.4f, 0.1f)))
    }

    @Test fun marksMoveAndAreFound() {
        val ink = Annot(1, 1, 1, "ink", Ink.encode("pen", 0.003f, listOf(Offset(0.1f, 0.1f), Offset(0.2f, 0.2f))), "", "", 0)
        val mask = Annot(2, 1, 1, "mask", Ink.rectJson(RectF(0.3f, 0.3f, 0.5f, 0.35f)), "", "", 0)
        val sticky = Annot(3, 1, 1, "sticky", Ink.rectJson(RectF(0.7f, 0.1f, 0.74f, 0.13f)), "", "hello", 0)
        val d = Offset(0.05f, 0.1f)
        val inkPts = Ink.decode(Ink.moved(ink, d))!!.pts
        assertEquals(0.15f, inkPts[0].x, 1e-4f); assertEquals(0.30f, inkPts[1].y, 1e-4f)
        val m = Ink.rect(Ink.moved(mask, d))!!
        assertEquals(0.35f, m.left, 1e-4f); assertEquals(0.45f, m.bottom, 1e-4f)
        assertNotNull(Ink.box(sticky)); assertEquals(null, Ink.box(ink))
        // lasso around the ink and the mask, not the sticky note
        val loop = listOf(Offset(0.05f, 0.05f), Offset(0.6f, 0.05f), Offset(0.6f, 0.5f), Offset(0.05f, 0.5f))
        val picked = listOf(ink, mask, sticky).filter { a -> Ink.points(a).let { it.isNotEmpty() && it.all { p -> PenGeometry.inside(loop, p) } } }.map { it.id }
        assertEquals(listOf(1L, 2L), picked)
        // the eraser removes a cover it rubs over
        assertTrue(Ink.hit(mask, listOf(Offset(0.4f, 0.32f)), 0.01f))
    }

    private fun shot(name: String) {
        val out = File("build/shots/$name.png"); out.parentFile?.mkdirs()
        rule.onRoot().captureRoboImage(out.path)
        assertTrue("$name drew", out.length() > 1000)
    }

    @Test fun toolbarDraws() {
        val st = PenState(null) {}
        rule.setContent {
            MaterialTheme(lightColorScheme()) {
                Column(Modifier.fillMaxWidth().background(Color.White)) {
                    PenBar(st, false, canUndo = true, canRedo = false, onUndo = {}, onRedo = {}, onClearPage = {}, onMasks = {}, onDone = {})
                    Spacer(Modifier.height(260.dp))
                    Row { PenBar(st, true, canUndo = false, canRedo = false, onUndo = {}, onRedo = {}, onClearPage = {}, onMasks = {}, onDone = {}) }
                }
            }
        }
        shot("pen-toolbar")
        // second tap on the current tool opens its options
        rule.onAllNodesWithContentDescription(PenTool.PEN.label)[0].performClick()
        rule.waitForIdle()
        shot("pen-options")
    }

    @Test fun marksDraw() {
        val annots = listOf(
            Annot(1, 1, 1, "ink", Ink.encode("pen", 0.004f, PenGeometry.shape(PenShape.ARROW, Offset(0.1f, 0.1f), Offset(0.6f, 0.25f))), "", "", 0xFFD32F2F.toInt()),
            Annot(2, 1, 1, "ink", Ink.encode("pen", 0.004f, PenGeometry.shape(PenShape.OVAL, Offset(0.1f, 0.35f), Offset(0.5f, 0.55f))), "", "", 0xFF1565C0.toInt()),
            Annot(3, 1, 1, "mask", Ink.rectJson(RectF(0.55f, 0.4f, 0.9f, 0.46f)), "", "", 0),
            Annot(4, 1, 1, "mask", Ink.rectJson(RectF(0.55f, 0.5f, 0.9f, 0.56f)), "", "", 0),
            Annot(5, 1, 1, "sticky", Ink.rectJson(RectF(0.8f, 0.05f, 0.84f, 0.08f)), "", "Remember", 0),
            Annot(6, 1, 1, "ink", Ink.encode("hl", 0.022f, listOf(Offset(0.1f, 0.75f), Offset(0.7f, 0.75f))), "", "", 0xFFFFD600.toInt()),
        )
        rule.setContent {
            Box(Modifier.size(360.dp, 480.dp).background(Color.White)) {
                Canvas(Modifier.size(360.dp, 480.dp)) { Ink.draw(this, annots, null, 0, revealed = setOf(4L), selected = setOf(2L)) }
            }
        }
        shot("pen-marks")
    }
}
