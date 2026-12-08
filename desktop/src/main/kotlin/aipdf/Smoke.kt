package aipdf

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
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
            "<w:p><w:r><w:t>Merchants carried silk, spices and paper between China and Rome.</w:t></w:r></w:p></w:body></w:document>").toByteArray())
    }
    ZipOutputStream(File(books, "Ocean.epub").outputStream()).use { z ->
        fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()) }
        put("mimetype", "application/epub+zip")
        put("META-INF/container.xml", "<?xml version=\"1.0\"?><container><rootfiles><rootfile full-path=\"OEBPS/book.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>")
        put("OEBPS/book.opf", "<?xml version=\"1.0\"?><package><manifest><item id=\"c1\" href=\"c1.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c1\"/></spine></package>")
        put("OEBPS/c1.xhtml", "<html><body><h1>Tides</h1><p>The pull of the Moon causes two high tides each day.</p></body></html>")
    }

    // ---- the real app state, as the window uses it ----
    val s = AppState(CoroutineScope(SupervisorJob() + Dispatchers.Default))
    s.useFolder(books.path)
    Thread.sleep(500)
    check("library read", waitFor("library", 120) { !s.busy && s.status.contains("up to date") }, s.status)
    val lib = s.books
    check("all 4 books read", lib.size == 4 && lib.all { it.done && it.pages > 0 }, lib.map { "${it.name}:${it.pages}" })
    check("subfolder becomes a category", lib.any { it.category == "Science" }, lib.map { it.category }.distinct())
    val pdf = lib.firstOrNull { it.kind == "pdf" }
    check("PDF has 2 pages", pdf?.pages == 2, pdf?.pages)
    pdf?.let { b ->
        check("find in book", s.findInBook(b.id, "mitochondria").any { it.first == 2 }, s.findInBook(b.id, "mitochondria").map { it.first })
        val img = runCatching { Formats.openPdf(File(b.path)).use { Formats.renderPage(it, 0, 1f, listOf("chlorophyll")) } }
        check("PDF page renders", img.getOrNull()?.let { it.width > 100 } == true, img.exceptionOrNull()?.message)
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
            val f = ask("Explain the figure about chlorophyll", 1200)
            println("FIGURE ANSWER:\n${f?.text}\n")
            check("AI answers with a figure", f != null && f.figure >= 0 && f.text.isNotBlank() && !f.text.contains("stopped with an error"), f?.text?.take(300))
            File(APP_DIR, "errors.log").takeIf { it.exists() }?.let { println("errors.log:\n" + it.readText().takeLast(3000)) }
        }
    } else println("SKIP model (no model file given)")

    s.close()
    println(if (fails.isEmpty()) "ALL PASSED" else "FAILED: ${fails.joinToString("; ")}")
    exitProcess(if (fails.isEmpty()) 0 else 1)
}
