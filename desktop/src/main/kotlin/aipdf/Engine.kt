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
                            val pages = TextUtil.stripRepeats(st.getText(doc).split(MARK))
                            store.addPages(id, (0..(end - p)).map { k -> (p + k) to TextUtil.chunk(pages.getOrElse(k) { "" }) })
                            progress("$label — page $end/$n")
                            p = end + 1
                        }
                        store.markDone(id, n)
                        runCatching { store.computeOffset(id) }
                    }
                    else -> {
                        val sections = when (kind) { "epub" -> Formats.epubChapters(f); "docx" -> Formats.docxSections(f); else -> Formats.txtParts(f) }
                        store.addPages(id, sections.mapIndexed { k, s -> (k + 1) to TextUtil.chunk(s) })
                        store.markDone(id, sections.size)
                    }
                }
            } catch (e: Stopped) { throw e
            } catch (e: Throwable) { progress("Couldn't read $name: ${e.message}"); store.markDone(id, -1) }
        }
        store.needOffset().forEach { runCatching { store.computeOffset(it) } }
        progress("Library up to date")
    }

    companion object { const val MARK = "\n\u0000PG\u0000\n" }
}

