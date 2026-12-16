package aipdf

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.system.exitProcess

/**
 * Self-test run by the Windows build with the app's own bundled Java (not the real window):
 * reads a small library of every file type, searches it, opens pages, and (when a model file is given)
 * loads the AI and answers a question. Exits with 1 and says what broke if anything fails.
 *   AI-PDF.exe --self-test <work folder> [model file]   (report in <work folder>/selftest.log)
 */
fun selfTest(args: List<String>) {
    val work = File(args.getOrNull(0) ?: "smoke").apply { deleteRecursively(); mkdirs() }
    // the app has no console window, so the report goes to a file
    System.setOut(java.io.PrintStream(java.io.FileOutputStream(File(work, "selftest.log")), true, "UTF-8"))
    System.setErr(System.out)
    val model = args.getOrNull(1)?.let(::File)?.takeIf { it.exists() }
    val fails = ArrayList<String>()
    fun check(what: String, ok: Boolean, info: Any? = null) {
        println((if (ok) "PASS " else "FAIL ") + what + (info?.let { " — $it" } ?: ""))
        if (!ok) fails += what
    }
    fun waitFor(what: String, secs: Int, done: () -> Boolean): Boolean {
        repeat(secs * 4) { if (done()) return true; Thread.sleep(250) }
        println("TIMEOUT $what"); return false
    }
    println("Java ${System.getProperty("java.version")} on ${System.getProperty("os.name")}")

    // ---- a small library: PDF (2 pages), Word, EPUB and TXT, in a subfolder too ----
    val books = File(work, "books").apply { mkdirs() }
    File(books, "Science").mkdirs()
    PDDocument().use { d ->
        val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
        listOf(
            listOf("Chapter 1 Photosynthesis", "Chlorophyll absorbs red and blue light in the leaf.", "Plants release oxygen as a by-product.", "1"),
            listOf("Chapter 2 Respiration", "Mitochondria make ATP from glucose and oxygen.", "The usual dose of amoxicillin is 875/125 mg twice daily.", "2"),
        ).forEach { lines ->
            val pg = PDPage(); d.addPage(pg)
            PDPageContentStream(d, pg).use { cs ->
                var y = 720f
                lines.forEach { t -> cs.beginText(); cs.setFont(font, 12f); cs.newLineAtOffset(72f, y); cs.showText(t); cs.endText(); y -= 20f }
            }
        }
        d.save(File(books, "Science/Biology Basics.pdf"))
    }
    File(books, "Notes.txt").writeText("Volcanoes\n\nMagma that reaches the surface is called lava. Basalt forms when lava cools quickly.\n")
    ZipOutputStream(File(books, "History.docx").outputStream()).use { z ->
        z.putNextEntry(ZipEntry("[Content_Types].xml")); z.write("<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>".toByteArray())
        z.putNextEntry(ZipEntry("word/document.xml")); z.write(("<?xml version=\"1.0\"?><w:document xmlns:w=\"w\"><w:body>" +
            "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>The Silk Road</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>Merchants carried silk, spices and paper between China and Rome.</w:t></w:r></w:p>" +
            "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>Maintenance fluids in children</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>Holliday-Segar method for maintenance fluids: 100 mL/kg/day for the first 10 kg, 50 mL/kg/day for the next 10 kg, " +
            "and 20 mL/kg/day for each kg over 20 kg. The 4-2-1 rule gives the hourly rate: 4 mL/kg/h for the first 10 kg, " +
            "2 mL/kg/h for the next 10 kg, and 1 mL/kg/h for each kg above 20 kg.</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>Myocardial infarction is treated with aspirin and urgent reperfusion of the blocked coronary artery.</w:t></w:r></w:p>" +
            "</w:body></w:document>").toByteArray())
    }
    ZipOutputStream(File(books, "Ocean.epub").outputStream()).use { z ->
        fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()) }
        put("mimetype", "application/epub+zip")
        put("META-INF/container.xml", "<?xml version=\"1.0\"?><container><rootfiles><rootfile full-path=\"OEBPS/book.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>")
        put("OEBPS/book.opf", "<?xml version=\"1.0\"?><package><manifest><item id=\"c1\" href=\"c1.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c1\"/></spine></package>")
        put("OEBPS/c1.xhtml", "<html><body><h1>Tides</h1><p>The pull of the Moon causes two high tides each day.</p>" +
            "<ul><li>Spring tides</li><li>Neap tides</li></ul><p><img src=\"img/moon.png\" width=\"200\" height=\"100\"/></p>" +
            "<table><tr><th>Tide</th><th>When</th></tr><tr><td>Spring</td><td>Full and new moon</td></tr></table></body></html>")
        z.putNextEntry(ZipEntry("OEBPS/img/moon.png")); javax.imageio.ImageIO.write(java.awt.image.BufferedImage(20, 10, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", z)
    }

    // ---- the real app state, as the window uses it ----
    val s = AppState(CoroutineScope(SupervisorJob() + Dispatchers.Default))
    s.useFolder(books.path)
    Thread.sleep(500)
    check("library read", waitFor("library", 120) { !s.busy && s.status.contains("up to date") }, s.status)
    val lib = s.books
    check("all 4 books read", lib.size == 4 && lib.all { it.done && it.pages > 0 }, lib.map { "${it.name}:${it.pages}" })
    // ---- search by meaning: "heart attack" finds the page about myocardial infarction (no shared words) ----
    check("search by meaning ready", Meaning.present() && s.meaningInfo.startsWith("Ready"), s.meaningInfo)
    Meaning.encoder()?.let { enc ->
        val v = enc.embed(listOf("heart attack", "myocardial infarction", "merchants traded silk"))
        fun cos(a: FloatArray, b: FloatArray) = a.indices.sumOf { (a[it] * b[it]).toDouble() }
        println("MEANING: heart attack~MI=${"%.2f".format(cos(v[0], v[1]))} heart attack~silk=${"%.2f".format(cos(v[0], v[2]))}")
        check("meaning: heart attack is close to myocardial infarction", cos(v[0], v[1]) > cos(v[0], v[2]) + 0.1)
        val st = Store(File(APP_DIR, "library.db"))
        val hits = st.search("heart attack", null, 3, emptyList(), null, enc.embed(listOf("heart attack"))[0])
        check("search by meaning finds it", hits.any { it.text.contains("Myocardial infarction") }, hits.map { it.text.take(60) })
        check("words alone don't find it", st.search("heart attack", null, 3).none { it.text.contains("Myocardial infarction") })
    }
    check("subfolder becomes a category", lib.any { it.category == "Science" }, lib.map { it.category }.distinct())
    // the filter: one folder, or several (with the books' own folders first)
    run {
        s.changeSortMode("off")
        val st = Store(File(APP_DIR, "library.db")).also { it.sortMode = "off" }
        fun inFolders(vararg f: String) = st.search("chlorophyll lava", f.toSet(), 10, opts = SearchKit.Opts(focus = false)).map { h -> s.books.first { it.id == h.fileId }.category }.toSet()
        check("search in one folder", inFolders("Science") == setOf("Science"), inFolders("Science"))
        check("search in two folders", inFolders("Science", "General") == setOf("Science", "General"), inFolders("Science", "General"))
        s.toggleShelf("Science"); s.toggleShelf("General"); check("two folders ticked", s.shelves == setOf("Science", "General"), s.shelves)
        s.toggleShelf("General"); check("one folder unticked", s.shelves == setOf("Science"), s.shelves)
        s.allBooks(); check("all books again", s.shelves.isEmpty())
        // sorted by subject
        s.changeSortMode("all")
        val bio = { s.books.first { it.kind == "pdf" } }
        check("book sorted by subject", bio().category == "Science/Biology", bio().category)
        s.renameBook(bio(), bio().name, "My shelf/Plants"); check("my own folder for a book", bio().category == "My shelf/Plants", bio().category)
        s.renameBook(bio(), bio().name, ""); check("back to automatic", bio().category == "Science/Biology", bio().category)
        s.changeSortMode("loose"); check("a book in a subfolder keeps it", bio().category == "Science", bio().category)
        // a second place for books, then taken out again
        val more = File(work, "more").apply { mkdirs() }
        File(more, "Contracts.txt").writeText("Law of contracts\n\nA contract is a meeting of minds between two persons. The court may award damages to the plaintiff when the defendant breaches it.\n")
        s.addFolder(more.path); check("second folder read", waitFor("second folder", 120) { !s.busy && s.books.size == lib.size + 1 && s.books.all { it.done } }, s.books.map { it.name })
        s.removeFolder(s.folders.last()); check("second folder removed, the rest kept", waitFor("remove folder", 120) { !s.busy && s.books.map { it.id }.toSet() == lib.map { it.id }.toSet() }, s.books.map { it.name })
        check("its files are still there", File(more, "Contracts.txt").exists())
        // each book's passages are looked up by their rows, and that finds all of them
        fun texts(where: String) = st.c.createStatement().use { q -> q.executeQuery("SELECT rowid, text FROM chunks WHERE $where ORDER BY rowid").use { r -> buildList { while (r.next()) add(r.getLong(1) to r.getString(2)) } } }
        check("a book's passages found by their rows", s.books.all { b -> st.rowsOf(b.id).startsWith("rowid>=") && texts(st.rowsOf(b.id)).let { it.isNotEmpty() && it == texts("file_id=${b.id}") } }, s.books.map { st.rowsOf(it.id) })
        check("nothing left to prepare", st.countMissingVecs() == 0 && st.missingVecs(5).isEmpty(), st.countMissingVecs())
    }
    val pdf = lib.firstOrNull { it.kind == "pdf" }
    check("PDF has 2 pages", pdf?.pages == 2, pdf?.pages)
    pdf?.let { b ->
        check("find in book", s.findInBook(b.id, "mitochondria").any { it.first == 2 }, s.findInBook(b.id, "mitochondria").map { it.first })
        val img = runCatching { Formats.openPdf(File(b.path)).use { Formats.renderPage(it, 0, 1f, listOf("chlorophyll")) } }
        check("PDF page renders", img.getOrNull()?.let { it.width > 100 } == true, img.exceptionOrNull()?.message)
        // marks on a PDF page: text under a highlighted area, and a copy of the book with the marks drawn in
        val under = runCatching { Formats.openPdf(File(b.path)).use { PdfNotes.textIn(it, 1, androidx.compose.ui.geometry.Rect(0.05f, 0.05f, 0.95f, 0.2f)) } }
        check("text under a highlight", under.getOrNull()?.contains("Chlorophyll") == true, under.getOrNull() ?: under.exceptionOrNull()?.message)
        val marks = listOf(
            Annot(1, b.id, 1, "ink", Ink.encode("pen", 0.004f, listOf(androidx.compose.ui.geometry.Offset(0.1f, 0.1f), androidx.compose.ui.geometry.Offset(0.5f, 0.2f))), "", "", Ink.COLORS[1]),
            Annot(2, b.id, 1, "ink", Ink.encode("hl", 0.02f, listOf(androidx.compose.ui.geometry.Offset(0.1f, 0.3f), androidx.compose.ui.geometry.Offset(0.6f, 0.3f))), "", "", Ink.HIGHLIGHT),
            Annot(3, b.id, 2, "rect", Ink.rectJson(androidx.compose.ui.geometry.Rect(0.1f, 0.1f, 0.6f, 0.15f)), "Mitochondria", "remember this", Ink.HIGHLIGHT))
        val out = File(work, "with-notes.pdf")
        val ex = runCatching { PdfNotes.export(File(b.path), out, marks) }
        check("copy with my notes", ex.getOrNull() == 2 && out.length() > File(b.path).length() &&
            Formats.openPdf(out).use { d -> d.getPage(1).annotations.any { it.contents == "remember this" } }, ex.exceptionOrNull()?.message)
        check("contents list read", runCatching { Formats.openPdf(File(b.path)).use { PdfNotes.outline(it) } }.isSuccess)
        val shots = File(work, "shots")
        // the pen toolbar's marks: a study cover stays in the app, a sticky note becomes a PDF comment; marks move; the lasso finds them
        run {
            val O = { x: Float, y: Float -> androidx.compose.ui.geometry.Offset(x, y) }
            val cover = Annot(4, b.id, 1, "mask", Ink.rectJson(androidx.compose.ui.geometry.Rect(0.3f, 0.3f, 0.5f, 0.35f)), "", "hidden", 0)
            val sticky = Annot(5, b.id, 1, "sticky", Ink.rectJson(androidx.compose.ui.geometry.Rect(0.7f, 0.1f, 0.735f, 0.127f)), "", "sticky here", 0)
            val out2 = File(work, "with-notes-2.pdf")
            val ex2 = runCatching { PdfNotes.export(File(b.path), out2, marks + cover + sticky) }
            val comments = runCatching { Formats.openPdf(out2).use { d -> d.getPage(0).annotations.mapNotNull { it.contents } } }.getOrDefault(emptyList())
            check("sticky note saved as a PDF comment", ex2.isSuccess && "sticky here" in comments && "hidden" !in comments, ex2.exceptionOrNull()?.message ?: comments)
            val m = Ink.rect(Ink.moved(cover, O(0.1f, 0.05f)))
            check("a cover moves", m != null && kotlin.math.abs(m.left - 0.4f) < 1e-4f && kotlin.math.abs(m.bottom - 0.4f) < 1e-4f, m)
            val line = Ink.decode(Ink.moved(marks[0], O(0.1f, 0f)))?.pts
            check("a pen line moves", line != null && kotlin.math.abs(line[0].x - 0.2f) < 1e-4f, line)
            val loop = listOf(O(0.05f, 0.05f), O(0.65f, 0.05f), O(0.65f, 0.5f), O(0.05f, 0.5f))
            val inLoop = (marks.filter { it.page == 1 } + cover + sticky).filter { a -> Ink.points(a).let { it.isNotEmpty() && it.all { p -> PenGeometry.inside(loop, p) } } }.map { it.id }
            check("lasso picks the marks inside it", inLoop == listOf(1L, 2L, 4L), inLoop)
            check("eraser removes a cover", Ink.hit(cover, listOf(O(0.4f, 0.32f)), 0.02f))
            check("an arrow is drawn as lines", PenGeometry.shape(PenShape.ARROW, O(0.1f, 0.1f), O(0.5f, 0.3f)).size == 5)
            val circle = List(60) { k -> val t = k * Math.PI * 2 / 59; O((0.5 + 0.2 * Math.cos(t)).toFloat(), (0.5 + 0.15 * Math.sin(t)).toFloat()) }
            check("a rough circle held still becomes a circle", PenGeometry.snap(circle).size == 49)
            check("a rough line held still becomes straight", PenGeometry.snap(listOf(O(0.1f, 0.1f), O(0.2f, 0.12f), O(0.3f, 0.13f), O(0.5f, 0.2f))).size == 2)
            val prLine = Annot(8, b.id, 1, "ink", Ink.encode("pen", 0.004f, listOf(O(0.1f, 0.5f), O(0.3f, 0.5f), O(0.5f, 0.55f)), listOf(0.1f, 0.6f, 1f)), "", "", Ink.COLORS[1])
            check("pressure is kept", Ink.decode(prLine.data)?.pr == listOf(0.1f, 0.6f, 1f))
            val big = Ink.decode(Ink.transformed(prLine, O(0.1f, 0.5f), 2f, O(0f, 0f)))
            check("a selection resizes", big != null && kotlin.math.abs(big.pts[1].x - 0.5f) < 1e-4f && kotlin.math.abs(big.width - 0.008f) < 1e-5f, big)
            val out3 = File(work, "with-notes-3.pdf")
            check("a pressure line is saved into the PDF", runCatching { PdfNotes.export(File(b.path), out3, listOf(prLine)) }.getOrNull() == 1 && out3.length() > 0)
            // notebooks: a page with typing, a link back to the book and a drawing; saved as a PDF; drawn on screen
            val nbId = s.notes.addNotebook("Dengue", "lined")
            val np = s.notes.addPage(nbId)
            val clip = NoteKit.clip("Chlorophyll absorbs red and blue light", "Biology Basics p. 1", b.id, 1)
            s.notes.savePage(np.id, "Fluids for dengue\n" + clip, NoteKit.encode(listOf(NStroke("pen", 0.004f, Ink.COLORS[1], PenGeometry.shape(PenShape.OVAL, O(0.2f, 0.6f), O(0.6f, 0.8f))),
                NStroke("pen", 0.005f, Ink.COLORS[2], List(20) { k -> O(0.2f + k * 0.02f, 0.85f) }, List(20) { k -> k / 19f }))))
            val back = s.notes.pages(nbId).firstOrNull()
            check("notebook page saved", back != null && back.text.contains("(book:${b.id}:1)") && NoteKit.decode(back.ink).size == 2, back)
            check("notebook link to the book page", back != null && NoteKit.links(back.text) == listOf(Triple("Biology Basics p. 1", b.id, 1)))
            val nbPdf = File(work, "notebook.pdf")
            val nbOut = s.exportNotebook(Notebook(nbId, "Dengue", "lined"), s.notes.pages(nbId), nbPdf)
            val nbText = runCatching { Formats.openPdf(nbPdf).use { org.apache.pdfbox.text.PDFTextStripper().getText(it) } }.getOrDefault("")
            check("notebook saved as a PDF", nbOut.isSuccess && nbText.contains("Fluids for dengue") && nbText.contains("Biology Basics p. 1") && !nbText.contains("book:"),
                nbOut.exceptionOrNull()?.message ?: nbText.take(200))
            check("notebook draws", Shots.screen(shots, "notebook") {
                NotebookView(s.notes, Notebook(nbId, "Dengue", "lined"), s.pen, true, { _, _ -> }, {}, { _, _ -> }, Modifier.fillMaxSize())
            })
            check("notebook beside a book draws", Shots.screen(shots, "reader-notebook") {
                BookAndNotes(true, { m -> NotebookView(s.notes, Notebook(nbId, "Dengue", "lined"), s.pen, true, { _, _ -> }, {}, { _, _ -> }, m, false, {}) },
                    { m -> androidx.compose.foundation.layout.Box(m.background(Color.White)) { androidx.compose.material3.Text("The book's page", Modifier.padding(24.dp)) } }, false)
            })
            var saved = ""
            PenState(null) { saved = it }.apply { tool = PenTool.MASK; place = "right"; store() }
            check("pen toolbar choices are kept", PenState(saved) {}.let { it.tool == PenTool.MASK && it.place == "right" }, saved)
            check("pen toolbar draws", Shots.screen(shots, "pen-toolbar") {
                val st = remember { PenState(null) {} }
                Column {
                    PenBar(st, false, canUndo = true, canRedo = false, onUndo = {}, onRedo = {}, onClearPage = {}, onMasks = {}, onDone = {})
                    Row(Modifier.weight(1f)) {
                        PenBar(st, true, canUndo = true, canRedo = true, onUndo = {}, onRedo = {}, onClearPage = {}, onMasks = {}, onDone = {})
                        androidx.compose.foundation.Canvas(Modifier.padding(16.dp).size(420.dp, 560.dp).background(Color.White)) {
                            Ink.draw(this, listOf(marks[0], marks[1], cover, cover.copy(id = 6, data = Ink.rectJson(androidx.compose.ui.geometry.Rect(0.3f, 0.45f, 0.6f, 0.5f))), sticky,
                                Annot(7, b.id, 1, "ink", Ink.encode("pen", 0.004f, PenGeometry.shape(PenShape.OVAL, O(0.1f, 0.6f), O(0.5f, 0.8f))), "", "", Ink.COLORS[2])),
                                null, 0, null, revealed = setOf(6L), selected = setOf(7L))
                        }
                    }
                }
            })
        }
    }

    // ---- Word and EPUB keep their layout: headings, lists, tables, pictures ----
    run {
        val f = File(work, "Rich.docx"); writeRichDocx(f)
        val r = runCatching { Formats.docxRich(f) }
        val sec = r.getOrNull()?.firstOrNull()
        check("Word layout read", sec != null, r.exceptionOrNull()?.message)
        if (sec != null) {
            val paras = sec.blocks.filterIsInstance<RichBlock.Para>()
            val table = sec.blocks.filterIsInstance<RichBlock.Table>().firstOrNull()
            check("Word heading", paras.any { it.heading == 1 && sec.text.substring(it.start, it.end) == "Dengue" })
            check("Word numbered and bulleted lists", paras.map { it.marker }.containsAll(listOf("1.", "2.", "•")), paras.map { it.marker })
            check("Word bold text", sec.styles.any { it.bold && sec.text.substring(it.start, it.end) == "fluids" }, sec.styles.map { sec.text.substring(it.start, it.end) })
            check("Word table", table != null && table.rows.size == 2 && table.rows[0].cells.size == 2 && table.rows[0].cells[0].back != null,
                table?.rows?.map { r -> r.cells.map { c -> c.paras.joinToString("/") { sec.text.substring(it.start, it.end) } } })
            val pic = paras.flatMap { it.images }.firstOrNull()
            check("Word picture", pic != null && java.util.zip.ZipFile(f).use { z -> z.getEntry(pic.key) != null } && pic.ratio > 0.4f && pic.ratio < 0.6f, pic?.key)
            check("Word text same as index", Formats.docxSections(f) == listOf(sec.text), Formats.docxSections(f))
            val doc = Formats.openText(f, "docx")
            check("Word opens with layout", doc.rich != null && doc.zip != null)
            val shots = File(work, "shots")
            check("Word page draws", Shots.section(shots, "word", doc, 0, false) && Shots.section(shots, "word", doc, 0, true))
            doc.close()
        }
        val ep = lib.firstOrNull { it.kind == "epub" }
        val ch = ep?.let { runCatching { Formats.openText(File(it.path), "epub") }.getOrNull() }
        check("EPUB opens with layout", ch?.rich?.size == 1 && ch.rich!![0].blocks.any { it is RichBlock.Table } &&
            ch.rich!![0].blocks.filterIsInstance<RichBlock.Para>().any { it.marker == "•" } &&
            ch.rich!![0].blocks.filterIsInstance<RichBlock.Para>().any { p -> p.images.any { i -> ch.zip!!.getEntry(i.key) != null } },
            ch?.rich?.firstOrNull()?.let { dumpBlocks(it) })
        if (ch != null) check("EPUB page draws", Shots.section(File(work, "shots"), "epub", ch, 0, false))
        ch?.close()
    }

    // ---- a deck made by hand: saved, reviewed, exported (no AI needed) ----
    run {
        val st = Store(File(work, "decktest.db")).also { it.ensureTables() }
        val d = st.addDeck("Cards: test", "cards", 1, 1, 2)
        st.saveItem(StudyItem(0, d, "card", "What absorbs red light?", emptyList(), "Chlorophyll ≥ µ", "", 1, 1))
        val items = st.studyItems(d)
        check("deck saved", items.size == 1 && st.decks().first().count == 1, items)
        st.saveItem(StudyMaker.review(items[0], 2))
        check("review schedules the card", st.studyItems(d)[0].due > System.currentTimeMillis(), st.studyItems(d)[0].due)
        val pdfOut = File(work, "cards.pdf")
        val r = runCatching { StudyPdf.write(pdfOut, "Cards: test", st.studyItems(d)) }
        check("study PDF written", r.isSuccess && pdfOut.length() > 500, r.exceptionOrNull()?.message)
        st.addAnnot(Annot(0, 1, 1, "texthl", "[0,5]", "Hello", "a note", 0xFFFFD600.toInt()))
        st.addBookmark(1, 2, "Page 2"); st.addChapter(1, 1, "Chapter 1")
        check("notes, bookmarks and chapters saved", st.annots(1).size == 1 && st.bookmarks(1).size == 1 && st.chapters(1).size == 1)
    }

    // ---- stopping and choosing another folder while reading ----
    s.stopReading(); Thread.sleep(500)
    check("Stop clears reading", waitFor("stop", 20) { !s.busy })

    // ---- the folder picker script must at least be valid PowerShell ----
    if (System.getProperty("os.name").startsWith("Windows", true)) {
        val p = ProcessBuilder("powershell", "-NoProfile", "-Command", "\$null = [ScriptBlock]::Create(\$env:PICKER); 'ok'")
            .apply { environment()["PICKER"] = AppState.pickerScript("C:\\Users\\it's me\\Books") }.redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim(); p.waitFor()
        check("folder picker script is valid", out.endsWith("ok"), out.take(300))
    }

    // ---- asking without a model: the best passages ----
    fun ask(q: String, secs: Int): Msg? {
        s.ask(q)
        val m = s.msgs.lastOrNull() ?: return null
        waitFor("answer to: $q", secs) { m.done && !s.generating }
        return m
    }
    val a0 = ask("What does chlorophyll absorb?", 60)
    check("search finds the passage (no model)", a0?.sources?.any { it.text.contains("Chlorophyll", true) } == true, a0?.text?.take(200))
    val a1 = ask("Who carried silk between China and Rome?", 60)
    check("search finds Word text", a1?.sources?.any { it.text.contains("silk", true) } == true, a1?.sources?.map { it.book })
    val a2 = ask("What causes tides?", 60)
    check("search finds EPUB text", a2?.sources?.any { it.text.contains("Moon", true) } == true, a2?.sources?.map { it.book })

    check("memory size detected", Models.ramGb > 0, "${Models.ramGb} GB")
    check("model fit labels", Models.LIST.all { runCatching { Models.fit(it, 0) }.isSuccess }, Models.LIST.map { "${it.name}: ${Models.fit(it, 0).label}" })
    check("version compare", Updater.newer("v1.2", "1.1") && !Updater.newer("v1.1", "1.1") && Updater.newer("1.10", "1.9") && !Updater.newer("v1.0", "1.1"))
    File(work, "update.ps1").writeText(Updater.script())   // used by the build's self-update test
    val rel = Updater.latest()
    println("Latest release on GitHub: ${rel?.tag ?: "(none yet or not reachable)"} · Windows zip: ${rel?.zipUrl ?: "-"}")
    check("this copy can update itself", Updater.installDir() != null, Updater.installDir())
    if (System.getProperty("os.name").startsWith("Windows", true)) {
        val p = ProcessBuilder("powershell", "-NoProfile", "-Command", "\$null = [ScriptBlock]::Create(\$env:UPD); 'ok'")
            .apply { environment()["UPD"] = Updater.script() }.redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim(); p.waitFor()
        check("update script is valid", out.endsWith("ok"), out.take(300))
    }
    check("graphics card check runs", runCatching { LlamaAi.gpus() }.isSuccess, runCatching { LlamaAi.gpus() }.getOrNull())

    // ---- the AI model ----
    if (model != null) {
        s.use(model.path)
        waitFor("model", 600) { s.modelInfo != "Loading…" && !s.modelInfo.startsWith("None") }
        check("model loads", !s.modelInfo.startsWith("Failed") && s.modelInfo != "Loading…", s.modelInfo)
        if (!s.modelInfo.startsWith("Failed")) {
            s.setAnswerStyle("quick")
            val t0 = System.currentTimeMillis()
            val a = ask("What is the usual dose of amoxicillin?", 1200)
            println("ANSWER (${(System.currentTimeMillis() - t0) / 1000}s):\n${a?.text}\n")
            check("AI answers from the book", a != null && a.text.contains("875") && !a.text.startsWith("Error") && !a.text.contains("stopped with an error"), a?.text?.take(300))
            // a question that shows a page picture: the AI looks at it (or answers from the text if it can't)
            // a calculation from the book's formula, for the weight asked about
            s.newChat()
            val calc = ask("maintenance fluids for a 36 kg child", 1500)
            println("CALC ANSWER:\n${calc?.text}\n")
            check("calculation answer uses the weight asked about", calc != null && calc.text.contains("36") && !calc.text.contains("doesn't use the value you gave"), calc?.text?.take(300))
            println("CALC RESULT: " + (if (calc != null && (calc.text.contains("1820") || calc.text.contains("1,820") || calc.text.contains("76"))) "right total" else "no right total"))
            s.newChat()
            val f = ask("Explain the figure about chlorophyll", 1200)
            println("FIGURE ANSWER:\n${f?.text}\n")
            check("AI answers with a figure", f != null && f.figure >= 0 && f.text.isNotBlank() && !f.text.contains("stopped with an error"), f?.text?.take(300))
            // the calculation check (only when asked for: it takes a while)
            val runs = System.getenv("CALC_RUNS")?.trim()?.toIntOrNull() ?: 0
            if (runs > 0) {
                val dir = File(work, "calc-books").apply { mkdirs() }
                CalcCheck.writeBook(File(dir, "Dengue HighYield Reviewer.docx"))
                s.useFolder(dir.path)
                Thread.sleep(500)
                check("calculation check library read", waitFor("calc library", 400) { !s.busy && s.status.contains("up to date") }, s.status)
                // first the AI alone (the app's own sums off), then with them on
                for (mode in listOf(false, true)) {
                s.changeCalc(mode)
                val tag = if (mode) "with the app's sums" else "AI alone"
                var ok = 0; var total = 0; var secs = 0L; var differs = 0
                CalcCheck.PROBES.forEachIndexed { i, p ->
                    repeat(runs) { r ->
                        s.newChat()
                        val t0 = System.currentTimeMillis()
                        val a = ask(p.question, 900)
                        val took = (System.currentTimeMillis() - t0) / 1000; secs += took
                        val good = a != null && CalcCheck.right(p, a.text) && CalcCheck.clean(a.text)
                        total++; if (good) ok++
                        println("CALC [$tag] ${if (good) "RIGHT" else "WRONG"} q${i + 1} run ${r + 1} (${took}s): ${p.question}")
                        if (a != null && a.text.contains("gives a different amount from the app's calculation")) differs++
                        if (!good || mode) println("    ANSWER: " + (a?.text ?: "(none)").replace("\n", " ⏎ ").take(1200))
                        if (!good) println("    SOURCES: " + (a?.sources?.joinToString(" || ") { it.text.replace("\n", " ⏎ ").take(400) } ?: ""))
                    }
                }
                if (mode) println("CALC CHECK (with the app's sums): the AI's own result disagreed with the app's sum in $differs of $total answers (noted in the answer)")
                println("CALC CHECK ($tag): $ok of $total right (${if (total > 0) ok * 100 / total else 0}%) · average ${if (total > 0) secs / total else 0}s per answer")
                }
                s.changeCalc(true)
                // a follow-up that only gives the weight: the earlier question's age, sex and creatinine are kept
                repeat(runs) {
                    s.newChat()
                    ask("if the creatinine is 105, what is the gfr of a 65 year old male", 900)
                    val f = ask("the weight is 70kg", 900)
                    val t = f?.text ?: ""
                    val good = t.contains("68 mL/min") && t.contains("61.4") && !Regex("(?i)\\bkg child").containsMatchIn(t) && CalcCheck.clean(t)
                    println("CALC FOLLOW-UP ${if (good) "RIGHT" else "WRONG"}: " + t.replace("\n", " ⏎ ").take(1500))
                }
            }
            File(APP_DIR, "errors.log").takeIf { it.exists() }?.let { println("errors.log:\n" + it.readText().takeLast(3000)) }

            // ---- saved answers and chat history ----
            check("chats are kept", s.chats.isNotEmpty() && s.chatId != null, s.chats.map { it.title })
            val ans = s.msgs.lastOrNull { !it.user }
            if (ans != null) {
                s.toggleSave(ans); waitFor("save", 10) { ans.savedId != null && s.saved.isNotEmpty() }
                check("answer saved", s.saved.any { it.answer == ans.text }, s.saved.size)
                val cid = s.chatId!!
                s.newChat(); s.openChat(cid); waitFor("open chat", 10) { s.msgs.isNotEmpty() }
                check("chat opens again", s.msgs.size >= 2 && s.msgs.any { it.savedId != null }, s.msgs.size)
            }
            // ---- a short quiz from the book ----
            val bio = s.books.firstOrNull { it.kind == "pdf" }
            if (bio != null) {
                s.makeStudy(StudyReq("quiz", "mcq", "easy", 2, "Quiz: Biology", bio.id, 1, 2))
                Thread.sleep(500)
                waitFor("quiz", 900) { !s.generating }
                val deck = s.decks.firstOrNull()
                println("STUDY: status=${s.studyStatus} decks=${s.decks.map { it.name + ":" + it.count }}")
                deck?.let { d -> s.studyItems(d.id).forEach { println("  Q: ${it.front} | ${it.choices} | ${it.answerText}") } }
                check("quiz making ends without an error", s.studyStatus?.startsWith("Stopped") != true, s.studyStatus)
                if (deck != null && deck.count > 0) {
                    val anki = File(work, "quiz.txt"); val pdfOut = File(work, "quiz.pdf")
                    s.exportDeck(deck, anki, false); s.exportDeck(deck, pdfOut, true)
                    waitFor("export", 30) { anki.length() > 0 && pdfOut.length() > 0 }
                    check("quiz exports (Anki and PDF)", anki.length() > 0 && pdfOut.length() > 500, "${anki.length()} / ${pdfOut.length()}")
                    check("quiz screen draws", Shots.screen(File(work, "shots"), "quiz") { StudyScreen(s, deck.id, { _, _, _ -> }) {} })
                }
                // screens: Ask with the answer, Saved, and a PDF page with marks and the Notes panel
                val shots = File(work, "shots")
                check("Ask screen draws", Shots.screen(shots, "ask") { AskScreen(s) { _, _ -> } })
                check("Saved screen draws", Shots.screen(shots, "saved") { SavedScreen(s) { _, _ -> } })
                s.addAnnot(Annot(0, bio.id, 1, "rect", Ink.rectJson(androidx.compose.ui.geometry.Rect(0.08f, 0.08f, 0.7f, 0.12f)), "Chlorophyll absorbs red and blue light", "Remember the colours", Ink.HIGHLIGHT))
                s.addAnnot(Annot(0, bio.id, 1, "ink", Ink.encode("pen", 0.004f, listOf(androidx.compose.ui.geometry.Offset(0.1f, 0.2f), androidx.compose.ui.geometry.Offset(0.4f, 0.25f), androidx.compose.ui.geometry.Offset(0.6f, 0.2f))), "", "", Ink.COLORS[1]))
                check("Reader with notes draws", Shots.screen(shots, "reader-notes") { Reader(s, ReadReq(bio, 1, emptyList(), null), {}, {}, startPanel = 2) })
                s.books.firstOrNull { it.kind == "epub" }?.let { e -> Shots.screen(shots, "reader-epub") { Reader(s, ReadReq(e, 1, emptyList(), null), {}, {}, startPanel = 0) } }
            }
        }
    } else println("SKIP model (no model file given)")

    // ---- search check: a made-up medical library whose answer pages are known (SampleLibrary) ----
    run {
        val dir = File(work, "check-books").apply { mkdirs() }
        val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
        fun safe(t: String) = t.map { ch -> if (runCatching { font.encode(ch.toString()) }.isSuccess) ch else '?' }.joinToString("")
        fun wrap(t: String): List<String> { val out = ArrayList<String>(); var cur = ""; t.split(' ').forEach { w -> if (cur.length + w.length > 88) { out += cur; cur = w } else cur = if (cur.isEmpty()) w else "$cur $w" }; out += cur; return out }
        SampleLibrary.BOOKS.forEach { b ->
            PDDocument().use { d ->
                val outline = org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline(); d.documentCatalog.documentOutline = outline
                var chapter: org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem? = null; var chapterName = ""
                b.pages.forEach { pg ->
                    val page = PDPage(); d.addPage(page)
                    PDPageContentStream(d, page).use { cs ->
                        var y = 740f
                        wrap(safe(pg.text)).forEach { line -> cs.beginText(); cs.setFont(font, 11f); cs.newLineAtOffset(60f, y); cs.showText(line); cs.endText(); y -= 15f }
                    }
                    fun item(title: String) = org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem().apply {
                        this.title = title; destination = org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination().apply { setPage(page) }
                    }
                    if (pg.chapter != chapterName) { chapterName = pg.chapter; chapter = item(pg.chapter).also { outline.addLast(it) } }
                    if (pg.section.isNotBlank()) chapter?.addLast(item(pg.section))
                }
                d.save(File(dir, b.name + ".pdf"))
            }
        }
        s.useFolder(dir.path)
        Thread.sleep(500)
        check("sample library read", waitFor("sample library", 400) { !s.busy && s.status.contains("up to date") }, s.status)
        check("sharper source picking ready", s.rerankInfo == "Ready", s.rerankInfo)
        val before = s.runCheck(SampleLibrary.PROBES, SearchKit.Opts.OFF)
        val noRerank = s.runCheck(SampleLibrary.PROBES, SearchKit.Opts(rerank = false))
        val after = s.runCheck(SampleLibrary.PROBES)
        println("SEARCH CHECK before (v1.4): " + SearchKit.summary(before))
        println("SEARCH CHECK titles, page kinds, question kind, focus: " + SearchKit.summary(noRerank))
        println("SEARCH CHECK all, with the sharper look: " + SearchKit.summary(after))
        before.filter { it.rank != 1 }.forEach { println("  BEFORE MISS ${it.rank} ${it.probe.question} -> ${it.got.take(3)}") }
        after.filter { it.rank != 1 }.forEach { println("  AFTER MISS ${it.rank} ${it.probe.question} -> ${it.got.take(3)}") }
        val t0 = System.nanoTime()
        SampleLibrary.PROBES.take(5).forEach { s.findSources(it.question + " please") }
        println("SEARCH TIME ms per question (with the sharper look): ${(System.nanoTime() - t0) / 5_000_000}")
        val t1 = System.nanoTime(); s.findSources(SampleLibrary.PROBES[0].question + " please"); println("SEARCH TIME ms repeated question: ${(System.nanoTime() - t1) / 1_000_000}")
        check("search check: right page in the top 3 for at least 27 of 30", after.count { it.rank in 1..3 } >= 27, SearchKit.summary(after))
        check("search check: right page first at least as often as before", after.count { it.rank == 1 } >= before.count { it.rank == 1 },
            "${before.count { it.rank == 1 }} -> ${after.count { it.rank == 1 }}")
        val trimmed = SearchKit.trim(SampleLibrary.BOOKS[0].pages[2].text.repeat(4), SearchKit.words("skin pinch dehydration"), 400)
        check("the AI gets the part of a long page with the question's words", trimmed.contains("skin pinch") && trimmed.length < 700, trimmed)
    }

    // ---- a PDF table read row by row from the letters' positions (PdfTables) ----
    run {
        val f = File(work, "table.pdf")
        AnswerCheck.writeTablePdf(f)
        val rows = runCatching { Formats.openPdf(f).use { doc ->
            val flat = PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(doc)
            PdfTables.rebuild(flat, Formats.glyphs(doc, 1))
        } }.getOrElse { "error: ${it.message}" }
        println("PDF TABLE:\n$rows")
        check("PDF table read row by row", rows?.contains("| Drug: Clindamycin | Children: 10 mg/kg every 8 hours | Adults: 300 mg every 8 hours | Duration: 7 days |") == true &&
            rows.contains("Doxycycline is not given to children under 8 years."), rows)
    }

    // ---- the answer check: questions with known answers, asked with the real AI (only when asked for: it takes a while) ----
    val answerRuns = System.getenv("ANSWER_RUNS")?.trim()?.toIntOrNull() ?: 0
    if (answerRuns > 0 && model != null && !s.modelInfo.startsWith("Failed") && !s.modelInfo.startsWith("None")) {
        val dir = File(work, "answer-books").apply { mkdirs() }
        File(work, "check-books").listFiles()?.forEach { it.copyTo(File(dir, it.name), true) }
        CalcCheck.writeBook(File(dir, "Dengue HighYield Reviewer.docx"))
        AnswerCheck.writeTablePdf(File(dir, "Skin Infection Guide.pdf"))
        AnswerCheck.writeAlgorithmPdf(File(dir, "Fever Algorithms.pdf"))
        s.useFolder(dir.path)
        Thread.sleep(500)
        check("answer check library read", waitFor("answer library", 600) { !s.busy && s.status.contains("up to date") }, s.status)
        val styles = (System.getenv("ANSWER_STYLES")?.trim()?.ifEmpty { null } ?: "detailed").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        for (st in styles) {
            s.setAnswerStyle(st)
            var ok = 0; var total = 0; var secs = 0L; var clean = 0; var asked = 0; var askTotal = 0; var backed = 0.0; var flows = 0; var flowTotal = 0
            AnswerCheck.PROBES.forEachIndexed { i, p ->
                repeat(answerRuns) { r ->
                    s.newChat()
                    val t0 = System.currentTimeMillis()
                    val a = ask(p.question, 1500)
                    val took = (System.currentTimeMillis() - t0) / 1000; secs += took
                    val text = a?.text ?: ""
                    val good = AnswerCheck.right(p, text)
                    val flags = AnswerCheck.flagged(text)
                    val share = AnswerKit.backedShare(text, a?.sources?.map { it.text } ?: emptyList(), p.question)
                    total++; if (good) ok++; if (flags == 0) clean++; backed += share
                    if (p.kind == AnswerCheck.Kind.ASK_WEIGHT) { askTotal++; if (AnswerCheck.askedWeight(text)) asked++ }
                    if (p.kind == AnswerCheck.Kind.ALGORITHM) { flowTotal++; if (AnswerCheck.followable(text)) flows++
                        println("    STEPS: " + FlowKit.parse(text).joinToString(" | ") { "${it.kind} ${it.label}: ${it.text.take(60)} Y:${it.yes?.label ?: it.yes?.text?.take(30)} N:${it.no?.label ?: it.no?.text?.take(30)}" }) }
                    println("ANSWER [$st] ${if (good) "RIGHT" else "WRONG"} q${i + 1} run ${r + 1} (${took}s, ⚠️ lines: $flags, backed ${(share * 100).toInt()}%): ${p.question}")
                    println("    ANSWER: " + text.replace("\n", " ⏎ ").take(1500))
                    if (!good) println("    SOURCES: " + (a?.sources?.joinToString(" || ") { "${it.book} p${it.page}: " + it.text.replace("\n", " ⏎ ").take(300) } ?: ""))
                }
            }
            println("ANSWER CHECK ($st): $ok of $total right (${if (total > 0) ok * 100 / total else 0}%) · no ⚠️ lines in $clean of $total · " +
                "sentences the cited pages back up: ${if (total > 0) (backed * 100 / total).toInt() else 0}% · " +
                "asked for the weight in $asked of $askTotal · algorithms to follow step by step: $flows of $flowTotal · average ${if (total > 0) secs / total else 0}s per answer")
        }
    }

    s.close()
    println(if (fails.isEmpty()) "ALL PASSED" else "FAILED: ${fails.joinToString("; ")}")
    exitProcess(if (fails.isEmpty()) 0 else 1)
}

/** A small Word file with a heading, lists, bold text, a shaded table and a picture (for the self-test). */
fun writeRichDocx(f: File) {
    ZipOutputStream(f.outputStream()).use { z ->
        fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()) }
        put("[Content_Types].xml", "<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>")
        put("word/_rels/document.xml.rels", "<?xml version=\"1.0\"?><Relationships><Relationship Id=\"rId5\" Type=\"image\" Target=\"media/pic.png\"/></Relationships>")
        put("word/numbering.xml", "<?xml version=\"1.0\"?><w:numbering>" +
            "<w:abstractNum w:abstractNumId=\"0\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1.\"/></w:lvl></w:abstractNum>" +
            "<w:abstractNum w:abstractNumId=\"1\"><w:lvl w:ilvl=\"0\"><w:numFmt w:val=\"bullet\"/><w:lvlText w:val=\"\uF0B7\"/></w:lvl></w:abstractNum>" +
            "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num><w:num w:numId=\"2\"><w:abstractNumId w:val=\"1\"/></w:num></w:numbering>")
        fun p(text: String, pPr: String = "", rPr: String = "") = "<w:p><w:pPr>$pPr</w:pPr><w:r>${if (rPr.isEmpty()) "" else "<w:rPr>$rPr</w:rPr>"}<w:t xml:space=\"preserve\">$text</w:t></w:r></w:p>"
        val num = { id: Int -> "<w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"$id\"/></w:numPr>" }
        put("word/document.xml", "<?xml version=\"1.0\"?><w:document><w:body>" +
            "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:rPr><w:b/><w:color w:val=\"1F4E79\"/></w:rPr><w:t>Dengue</w:t></w:r></w:p>" +
            "<w:p><w:pPr><w:pStyle w:val=\"Heading2\"/></w:pPr><w:r><w:rPr><w:b/><w:color w:val=\"2E5F8A\"/></w:rPr><w:t>A. Vectors (Global Situationer)</w:t></w:r></w:p>" +
            "<w:p><w:pPr>${num(2)}</w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">Activity: </w:t></w:r><w:r><w:t>Active and biting primarily during the daytime.</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t xml:space=\"preserve\">Give oral </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>fluids</w:t></w:r><w:r><w:t xml:space=\"preserve\"> early.</w:t></w:r></w:p>" +
            p("Check hydration", num(1)) + p("Check platelets", num(1)) + p("Paracetamol for fever", num(2)) +
            "<w:tbl><w:tblPr/><w:tblGrid><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"6000\"/></w:tblGrid>" +
            "<w:tr><w:tc><w:tcPr><w:shd w:val=\"clear\" w:fill=\"D9E6F2\"/></w:tcPr>${p("Phase")}</w:tc><w:tc>${p("Days")}</w:tc></w:tr>" +
            "<w:tr><w:tc>${p("Febrile")}</w:tc><w:tc>${p("1 to 3")}</w:tc></w:tr></w:tbl>" +
            "<w:tbl><w:tblPr/><w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>" +
            "<w:tr>" + listOf("Certainty of the evidence", "Manifestations of dengue", "Manifestations of chikungunya", "Manifestations of Zika").joinToString("") {
                "<w:tc><w:tcPr><w:shd w:val=\"clear\" w:fill=\"D9E6F2\"/></w:tcPr><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>$it</w:t></w:r></w:p></w:tc>" } + "</w:tr>" +
            "<w:tr>" + listOf("HIGH (findings that differentiate them)", "Thrombocytopenia; Progressive increase in haematocrit; Leukopenia", "Arthralgia", "Pruritus")
                .joinToString("") { "<w:tc>${p(it)}</w:tc>" } + "</w:tr></w:tbl>" +
            "<w:p><w:r><w:drawing><wp:inline><wp:extent cx=\"1905000\" cy=\"952500\"/><a:graphic><a:blip r:embed=\"rId5\"/></a:graphic></wp:inline></w:drawing></w:r></w:p>" +
            p("The end.") + "</w:body></w:document>")
        z.putNextEntry(ZipEntry("word/media/pic.png")); javax.imageio.ImageIO.write(java.awt.image.BufferedImage(40, 20, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", z)
    }
}

fun dumpBlocks(s: RichSection) = s.blocks.joinToString("; ") { b ->
    when (b) {
        is RichBlock.Para -> "P(${b.marker}${s.text.substring(b.start, b.end).take(20)}${if (b.images.isNotEmpty()) " img" else ""})"
        is RichBlock.Table -> "T(${b.rows.size}x${b.rows.firstOrNull()?.cells?.size})"
    }
}
