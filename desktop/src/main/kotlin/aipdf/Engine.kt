package aipdf

import org.apache.pdfbox.text.PDFTextStripper
import java.io.File

/** Scans the library folder (and subfolders) and indexes new/changed books. */
class Indexer(private val store: Store) {
    /** Thrown when the user stops reading (or picks another folder). */
    object Stopped : Exception() { private fun readResolve(): Any = Stopped }

    fun sync(root: File, stop: () -> Boolean = { false }, progress: (String) -> Unit) {
        progress("Scanning your folder…")
        if (!root.isDirectory) { progress("Folder not found: ${root.path}"); return }
        val found = root.walkTopDown().onEnter { !stop() }.filter { it.isFile && Formats.kindOf(it.name) != null }.toList()
        if (stop()) throw Stopped
        store.removeMissing(found.map { it.path }.toSet())
        // once: learn abbreviations and index entries from books read before (from the text already kept)
        runCatching { progress("Learning abbreviations from your books…"); store.learnAll(stop) }
        // small books first, so new books are ready quickly
        found.sortedBy { it.length() }.forEachIndexed { i, f ->
            if (stop()) throw Stopped
            val kind = Formats.kindOf(f.name)!!
            val cat = f.parentFile.relativeTo(root).path.replace('\\', '/').ifEmpty { "General" }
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
                        while (p <= n) {
                            if (stop()) throw Stopped
                            val end = minOf(n, p + 49)
                            st.startPage = p; st.endPage = end
                            val pages = TextUtil.stripRepeats(st.getText(doc).split(MARK)).toMutableList()
                            // tables written row by row ("Amoxicillin | 40 mg/kg/dose | 2 g per dose"), so a search lands on the exact row
                            for (k in pages.indices) if (p + k <= end && PdfTables.likely(pages[k]))
                                runCatching { PdfTables.rebuild(pages[k], Formats.glyphs(doc, p + k)) }.getOrNull()?.let { pages[k] = it }
                            store.addPages(id, (0..(end - p)).map { k -> (p + k) to TextUtil.chunk(pages.getOrElse(k) { "" }) })
                            progress("$label — page $end/$n")
                            p = end + 1
                        }
                        store.markDone(id, n)
                        runCatching { store.computeOffset(id) }
                        runCatching { store.setLabels(id, SearchKit.labels(PdfNotes.outline(doc), n)) }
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
        }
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
        progress("Library up to date")
    }

    /** A Word, EPUB or text section's title: its first line. */
    private fun sectionLabels(sections: List<String>): Array<String?> = arrayOf<String?>(null) + sections.map { s ->
        s.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.removePrefix("## ")?.take(80)?.takeIf { it.length in 2..80 }
    }

    companion object { const val MARK = "\n\u0000PG\u0000\n" }
}

