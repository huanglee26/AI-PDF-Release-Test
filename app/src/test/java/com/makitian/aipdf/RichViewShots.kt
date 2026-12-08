package com.makitian.aipdf

import android.graphics.Bitmap
import android.net.Uri
import android.text.SpannableStringBuilder
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Draws Word and EPUB pages the way the reader shows them (pictures in app/build/shots), and checks they draw. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h1600dp-xhdpi", application = android.app.Application::class)
class RichViewShots {
    @get:Rule val rule = createComposeRule()

    private fun png(): ByteArray {
        val b = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888); b.eraseColor(0xFF4FD1C5.toInt())
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun docx(): File {
        fun p(text: String, pPr: String = "", rPr: String = "") = "<w:p><w:pPr>$pPr</w:pPr><w:r>${if (rPr.isEmpty()) "" else "<w:rPr>$rPr</w:rPr>"}<w:t xml:space=\"preserve\">$text</w:t></w:r></w:p>"
        val num = { id: Int -> "<w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"$id\"/></w:numPr>" }
        val f = File.createTempFile("rich", ".docx")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(n: String, s: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(s) }
            put("word/_rels/document.xml.rels", "<Relationships><Relationship Id=\"rId5\" Target=\"media/pic.png\"/></Relationships>".toByteArray())
            put("word/numbering.xml", ("<w:numbering><w:abstractNum w:abstractNumId=\"0\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1.\"/></w:lvl></w:abstractNum>" +
                "<w:abstractNum w:abstractNumId=\"1\"><w:lvl w:ilvl=\"0\"><w:numFmt w:val=\"bullet\"/><w:lvlText w:val=\"●\"/></w:lvl></w:abstractNum>" +
                "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num><w:num w:numId=\"2\"><w:abstractNumId w:val=\"1\"/></w:num></w:numbering>").toByteArray())
            put("word/document.xml", ("<w:document><w:body>" +
                p("MODULE 1: Aedes-borne viral diseases", "<w:pStyle w:val=\"Heading1\"/>", "<w:b/><w:color w:val=\"1F4E79\"/>") +
                p("A. Aedes Mosquito Vectors", "<w:pStyle w:val=\"Heading2\"/>", "<w:b/><w:color w:val=\"2E5F8A\"/>") +
                "<w:p><w:pPr>${num(2)}</w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">Activity: </w:t></w:r><w:r><w:t>Active and biting primarily during the daytime.</w:t></w:r></w:p>" +
                "<w:p><w:pPr>${num(2)}</w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">Habitat: </w:t></w:r><w:r><w:t>They breed in small amounts of standing water.</w:t></w:r></w:p>" +
                p("Table — Vector Differentiation", "", "<w:b/>") +
                "<w:tbl><w:tblPr/><w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>" +
                "<w:tr>" + listOf("Feature", "Ae. aegypti", "Ae. albopictus").joinToString("") { "<w:tc><w:tcPr><w:shd w:val=\"clear\" w:fill=\"D9E6F2\"/></w:tcPr>${p(it, "", "<w:b/>")}</w:tc>" } + "</w:tr>" +
                "<w:tr>" + listOf("Size/markings", "Smaller, has white lyre-shaped markings", "Larger, has a single white stripe").joinToString("") { "<w:tc>${p(it)}</w:tc>" } + "</w:tr></w:tbl>" +
                p("Four steps", "<w:pStyle w:val=\"Heading3\"/>", "<w:b/><w:color w:val=\"3E7CB1\"/>") +
                p("History taking", num(1)) + p("Clinical examination", num(1)) + p("Laboratory investigations", num(1)) +
                "<w:p><w:r><w:drawing><wp:inline><wp:extent cx=\"1905000\" cy=\"952500\"/><a:blip r:embed=\"rId5\"/></wp:inline></w:drawing></w:r></w:p>" +
                p("Platelets fall and haematocrit rises during the critical phase.") + "</w:body></w:document>").toByteArray())
            put("word/media/pic.png", png())
        }
        return f
    }

    private fun shoot(name: String, sec: RichSection, zip: BookZip, night: Boolean) {
        val page = if (night) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        val fg = if (night) 0xFFDDDDDD.toInt() else 0xFF1E1E1E.toInt()
        val shown = SpannableStringBuilder(sec.text).also { RichSpans.apply(sec, it, page, 17f * 2f, 2f) }
        rule.setContent {
            MaterialTheme(colorScheme = if (night) darkColorScheme() else lightColorScheme()) {
                Column(Modifier.fillMaxSize()) { RichSectionView(sec, shown, page, fg, 17f, zip, { _, _, _ -> }, {}) }
            }
        }
        rule.waitForIdle(); Thread.sleep(1500); rule.waitForIdle()
        val out = File("build/shots/$name${if (night) "-night" else ""}.png")
        out.parentFile.mkdirs()
        rule.onRoot().captureRoboImage(out.path)
        assertTrue("picture of $name", out.length() > 1000)
    }

    @Test fun wordDay() = word(false)
    @Test fun wordNight() = word(true)

    private fun word(night: Boolean) {
        val f = docx()
        val parts = java.util.zip.ZipFile(f).use { z -> z.entries().toList().associate { it.name to z.getInputStream(it).readBytes() } }
        val sec = RichDoc.docx { parts[it] }.first()
        shoot("word", sec, BookZip(ApplicationProvider.getApplicationContext(), Uri.fromFile(f)), night)
    }

    @Test fun epub() {
        val f = File.createTempFile("book", ".epub")
        ZipOutputStream(f.outputStream()).use { z -> z.putNextEntry(ZipEntry("OEBPS/img/a.png")); z.write(png()) }
        val sec = RichDoc.html("""<html><body><h1>Chapter 1 &mdash; Tides</h1><p>The <b>Moon</b> pulls the sea <i>twice</i> a day; 10<sup>3</sup> waves.</p>
            <ul><li>Spring tides</li><li>Neap tides<ol><li>First quarter</li><li>Last quarter</li></ol></li></ul>
            <p style="text-align:center"><img src="img/a.png" width="200" height="100"/></p>
            <blockquote><p>A quoted line.</p></blockquote>
            <table><tr><th>Tide</th><th>When</th></tr><tr><td>Spring</td><td>Full and new moon</td></tr></table></body></html>""", "OEBPS/")
        shoot("epub", sec, BookZip(ApplicationProvider.getApplicationContext(), Uri.fromFile(f)), false)
    }
}
