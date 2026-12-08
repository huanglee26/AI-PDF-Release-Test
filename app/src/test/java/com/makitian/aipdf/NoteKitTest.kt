package com.makitian.aipdf

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Notebooks: links, ink, and a page drawn (picture in app/build/shots). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-xhdpi", application = android.app.Application::class)
class NoteKitTest {
    @get:Rule val rule = createComposeRule()

    private class Mem : NoteStore {
        val books = ArrayList<Notebook>(); val ps = ArrayList<NPage>(); var n = 0L
        override fun notebooks() = books.map { b -> b.copy(pages = ps.count { it.notebook == b.id }) }
        override fun addNotebook(name: String, paper: String): Long { val id = ++n; books += Notebook(id, name, paper); return id }
        override fun renameNotebook(id: Long, name: String) { books.replaceAll { if (it.id == id) it.copy(name = name) else it } }
        override fun setPaper(id: Long, paper: String) { books.replaceAll { if (it.id == id) it.copy(paper = paper) else it } }
        override fun deleteNotebook(id: Long) { books.removeAll { it.id == id }; ps.removeAll { it.notebook == id } }
        override fun pages(notebook: Long) = ps.filter { it.notebook == notebook }
        override fun addPage(notebook: Long): NPage { val p = NPage(++n, notebook, ps.size + 1, "", "[]"); ps += p; return p }
        override fun savePage(id: Long, text: String, ink: String) { ps.replaceAll { if (it.id == id) it.copy(text = text, ink = ink) else it } }
        override fun deletePage(id: Long) { ps.removeAll { it.id == id } }
    }

    @Test fun linksAndInk() {
        val clip = NoteKit.clip("Give 20 mL/kg", "Nelson p. 4502", 12, 4510)
        assertEquals("“Give 20 mL/kg” — [Nelson p. 4502](book:12:4510)", clip)
        assertEquals(listOf(Triple("Nelson p. 4502", 12L, 4510)), NoteKit.links("Notes\n$clip"))
        assertEquals("Notes “Give 20 mL/kg” — Nelson p. 4502", NoteKit.plain("Notes $clip"))
        val ink = listOf(NStroke("pen", 0.004f, 1, listOf(Offset(0.1f, 0.2f), Offset(0.3f, 0.4f)), listOf(0.2f, 0.8f)), NStroke("hl", 0.02f, 2, listOf(Offset(0.5f, 0.5f))))
        val back = NoteKit.decode(NoteKit.encode(ink))
        assertEquals(2, back.size); assertEquals(listOf(0.2f, 0.8f), back[0].pr); assertEquals("hl", back[1].tool); assertEquals(null, back[1].pr)
        assertTrue(NoteKit.decode("rubbish").isEmpty())
        // shown text: the link appears as its label
        val shown = NoteKit.LinkLabels(androidx.compose.ui.graphics.Color.Blue).filter(androidx.compose.ui.text.AnnotatedString("See $clip!"))
        assertEquals("See “Give 20 mL/kg” — ↗ Nelson p. 4502!", shown.text.text)
        assertEquals(shown.text.text.length, shown.offsetMapping.originalToTransformed(("See $clip!").length))
    }

    @Test fun notebookDraws() {
        val m = Mem(); val id = m.addNotebook("Dengue", "lined"); val p = m.addPage(id)
        m.savePage(p.id, "Fluids\n" + NoteKit.clip("Give 20 mL/kg", "Nelson p. 4502", 12, 4510),
            NoteKit.encode(listOf(NStroke("pen", 0.004f, 0xFFD32F2F.toInt(), PenGeometry.shape(PenShape.OVAL, Offset(0.2f, 0.5f), Offset(0.7f, 0.7f))))))
        rule.setContent { MaterialTheme(lightColorScheme()) { NotebookView(m, Notebook(id, "Dengue", "lined"), PenState(null) {}, false, { _, _ -> }, {}, { _, _ -> }, Modifier.fillMaxSize()) } }
        rule.waitForIdle()
        val out = File("build/shots/notebook-phone.png"); out.parentFile?.mkdirs()
        rule.onRoot().captureRoboImage(out.path)
        assertTrue(out.length() > 1000)
    }
}
