package aipdf

import org.apache.pdfbox.text.PDFTextStripper
import java.io.File

/** Scans the library folder (and subfolders) and indexes new/changed books. */
class Indexer(private val store: Store) {
    /** Thrown when the user stops reading (or picks another folder). */
    object Stopped : Exception() { private fun readResolve(): Any = Stopped }

    /** Reads new and changed books from all your folders. Returns the folders that couldn't be found (their books are kept). */
    fun sync(roots: List<File>, stop: () -> Boolean = { false }, progress: (String) -> Unit): List<File> {
        progress("Scanning your folders…")
        val (open, closed) = roots.partition { it.isDirectory }
        // a book in two overlapping folders counts once, under the first
        val home = LinkedHashMap<File, File>()
        open.forEach { root -> root.walkTopDown().onEnter { !stop() }.filter { it.isFile && Formats.kindOf(it.name) != null }.forEach { home.putIfAbsent(it, root) } }
        val found = home.keys.toList()
        if (stop()) throw Stopped
        // a drive that is unplugged now isn't an empty folder: its books stay
        store.removeMissing(found.map { it.path }.toSet() + store.books().map { it.path }.filter { p -> closed.any { p.startsWith(it.path + File.separator) } })
        store.findRows()
        // once: learn abbreviations and index entries from books read before (from the text already kept)
        runCatching { progress("Learning abbreviations from your books…"); store.learnAll(stop) }
        // books read by an earlier version get their subject now
        sortNew(stop, progress)
        // small books first, so new books are ready quickly
        found.sortedBy { it.length() }.forEachIndexed { i, f ->
            if (stop()) throw Stopped
            val kind = Formats.kindOf(f.name)!!
            val cat = f.parentFile.relativeTo(home.getValue(f)).path.replace('\\', '/').ifEmpty { "General" }
            val name = f.name.substringBeforeLast('.')
            val id = store.upsert(f.path, name, cat, f.lastModified(), f.length(), kind) ?: return@forEachIndexed
            val label = "Indexing ${i + 1}/${found.size}: $name"
            progress(label)
            try {
                when (kind) {
                    "pdf" -> Formats.openPdf(f).use { doc ->
                        val n = doc.numberOfPages
                        val st = PDFTextStripper().apply { pageEnd = MARK }
                        var p = 1
                        val printed = arrayOfNulls<String>(n + 1)   // the chapter as each page's running header prints it
                        while (p <= n) {
                            if (stop()) throw Stopped
                            val end = minOf(n, p + 99)
                            // running headers are found by comparing 50 pages (over more, one chapter's header would no longer stand out)
                            val pages = (p..end).chunked(50).flatMap { g ->
                                st.startPage = g.first(); st.endPage = g.last()
                                val t = st.getText(doc).split(MARK)
                                if (g.last() < end) { if (stop()) throw Stopped; progress("$label — page ${g.last()}/$n") }
                                g.forEachIndexed { k, page -> printed[page] = t.getOrElse(k) { "" }.lines().filter { BookText.chapterLine(it) != null }.joinToString("\n") }
                                TextUtil.stripRepeats(List(g.size) { t.getOrElse(it) { "" } })
                            }.toMutableList()
                            // tables written row by row ("Amoxicillin | 40 mg/kg/dose | 2 g per dose"), so a search lands on the exact row
                            for (k in pages.indices) if (p + k <= end && PdfTables.likely(pages[k]))
                                runCatching { PdfTables.rebuild(pages[k], Formats.glyphs(doc, p + k)) }.getOrNull()?.let { pages[k] = it }
                            store.addPages(id, (0..(end - p)).map { k -> (p + k) to TextUtil.chunk(pages.getOrElse(k) { "" }) })
                            progress("$label — page $end/$n")
                            p = end + 1
                        }
                        store.markDone(id, n)
                        runCatching { store.computeOffset(id) }
                        runCatching { val ch = BookText.Chapters()
                            store.setLabels(id, SearchKit.labels(PdfNotes.outline(doc), n).also { l -> for (k in 1..n) l[k] = ch.title(k, l[k], printed[k].orEmpty()) }) }
                    }
                    else -> {
                        // Word and EPUB: the reader's sections, with each table row on one line with its column names
                        val sections = when (kind) { "epub" -> Formats.epubIndex(f); "docx" -> Formats.docxIndex(f); else -> Formats.txtParts(f) }
                        store.addPages(id, sections.mapIndexed { k, s -> (k + 1) to TextUtil.chunk(s) })
                        store.markDone(id, sections.size)
                        runCatching { store.setLabels(id, sectionLabels(sections)) }
                    }
                }
            } catch (e: Stopped) { throw e
            } catch (e: Throwable) { progress("Couldn't read $name: ${e.message}"); store.markDone(id, -1) }
            if (kind == "pdf") store.mend(id)
            sortNew(stop)
        }
        // words cut at line ends in books read by an earlier version: last, so new books don't wait for it
        val cut = store.needMending()
        cut.forEachIndexed { i, id -> if (stop()) throw Stopped; progress("Repairing words split by the PDF: book ${i + 1} of ${cut.size}"); store.mend(id) }
        store.needOffset().forEach { runCatching { store.computeOffset(it) } }
        // books read before section titles were kept: get their titles now (quick: contents only)
        store.needLabels().forEach { b ->
            if (stop()) throw Stopped
            runCatching {
                val f = File(b.path)
                val labels = when (b.kind) {
                    "pdf" -> Formats.openPdf(f).use { SearchKit.labels(PdfNotes.outline(it), it.numberOfPages) }
                    "epub" -> sectionLabels(Formats.epubChapters(f)); "docx" -> sectionLabels(Formats.docxSections(f)); else -> sectionLabels(Formats.txtParts(f))
                }
                store.setLabels(b.id, labels)
            }.onFailure { store.setLabels(b.id, arrayOf()) }
        }
        return closed
    }

    /** Works out the subject of books that have been read but not sorted yet (from the text already kept). */
    private fun sortNew(stop: () -> Boolean, progress: ((String) -> Unit)? = null) {
        val todo = store.needSubject()
        todo.forEachIndexed { i, (id, name) ->
            if (stop()) throw Stopped
            progress?.invoke("Sorting your books by subject: ${i + 1} of ${todo.size}")
            store.setSubject(id, runCatching { SubjectKit.guess(name, store.sample(id)) }.getOrDefault(""))
        }
    }

    /** A Word, EPUB or text section's title: its first line. */
    private fun sectionLabels(sections: List<String>): Array<String?> = arrayOf<String?>(null) + sections.map { s ->
        s.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.removePrefix("## ")?.take(80)?.takeIf { it.length in 2..80 }
    }

    companion object { const val MARK = "\n\u0000PG\u0000\n" }
}

