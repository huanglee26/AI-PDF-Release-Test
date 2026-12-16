package com.makitian.aipdf

/**
 * Short book titles from long file names ("[Robbins Pathology] Vinay Kumar, … - Robbins & Cotran Pathologic Basis of Disease
 * (2020, Elsevier) - libgen.li" → "Robbins & Cotran Pathologic Basis of Disease"), and splitting a book into equal parts.
 * Shared by the phone and PC apps.
 */
object TitleKit {
    private val JUNK = Regex("(?i)\\b(?:libgen(?:\\.[a-z]+)?|lib\\.gen|z-?lib(?:rary)?(?:\\.[a-z]+)?|b-ok\\.[a-z]+|dokumen\\.pub|epdf\\.pub|vdoc\\.pub|pdfcoffee(?:\\.com)?|" +
        "pdfdrive(?:\\.com)?|ebook3000|ebooksclub|www\\.[a-z0-9.-]+|true pdf|retail|ocr(?:ed)?|scan(?:ned)?|compressed|watermarked)\\b")
    private val FUNCTION = setOf("of", "and", "the", "in", "for", "to", "with", "on", "a", "an", "de", "der", "y", "et", "at", "by", "from", "into")
    private val WORD = Regex("[\\p{L}\\p{N}'’]+")

    /** A short title for a book: from the title stored in the file when it's a real one, else from the file name. */
    fun suggest(fileName: String, meta: String? = null): String {
        val fromName = clean(fileName)
        val m = meta?.let { clean(it) }?.takeIf { goodMeta(it, fromName) }
        return shorten(m ?: fromName).ifBlank { fileName.substringBeforeLast('.').trim() }
    }

    private fun goodMeta(m: String, fromName: String): Boolean {
        if (m.length !in 4..150 || m.none { it.isLetter() }) return false
        if (Regex("(?i)untitled|microsoft|\\.(?:docx?|pdf|indd|qxd|tex|dvi)\\b|^(?:title|book|cover|document|print|pdf)$|^[a-z0-9_-]+$").containsMatchIn(m)) return false
        val nameWords = WORD.findAll(fromName.lowercase()).map { it.value }.filter { it.length >= 4 }.toSet()
        // a stored title that has nothing in common with the file name is often the wrong one (a chapter, a template)
        return nameWords.size < 2 || WORD.findAll(m.lowercase()).any { it.value in nameWords }
    }

    /** The file name without tags, site names, ids, page ranges, year/publisher, and author lists. */
    fun clean(raw: String): String {
        var s = raw.trim().replace(Regex("(?i)\\.(pdf|epub|docx?|txt)$"), "").replace(Regex("\\s*\\(\\d{1,2}\\)$"), "")
        // a name with no spaces uses - or _ between words
        if (!s.contains(' ')) s = s.replace('_', ' ').replace(Regex("(?<=[\\p{L}\\p{N}])-(?=[\\p{L}\\p{N}])"), " ")
        s = s.replace('_', ' ')
            .replace(Regex("^\\d{5,}\\s*[-_ ]\\s*"), "")                       // 549966496-Textbook…
            .replace(Regex("\\[[^\\]]*\\]|\\{[^}]*\\}"), " ")                       // [Robbins Pathology]
            .replace(Regex("\\(([^()]*)\\)")) { m ->                             // (2020, Elsevier), (z-lib.org); keep (Vol. 1)
                val inside = m.groupValues[1]
                if (Regex("\\b(?:1[89]|20)\\d\\d\\b").containsMatchIn(inside) || JUNK.containsMatchIn(inside) || inside.isBlank()) " " else m.value
            }
            .replace(Regex("(?i)\\s*\\bp(?:p|ages?)?\\.?\\s*\\d+\\s*[-–]\\s*\\d+\\s*$"), "")   // p631-730
            .replace(Regex("\\s*\\(\\d{1,2}\\)\\s*$"), "")                       // "(1)" from a second download
            .replace(JUNK, " ")
            .replace(Regex("\\s+"), " ").trim()
        // "Authors - Title" (or "Title - Author"): keep the parts that read like a title
        val parts = s.split(Regex("\\s+[-–—]\\s+|\\s+[-–—]$|^[-–—]\\s+")).map { it.trim(' ', ',', ';', '.', '-') }.filter { it.isNotBlank() }
        val keep = parts.filterNot(::authors).ifEmpty { parts }
        return keep.joinToString(" - ").replace(Regex("\\s+"), " ").trim(' ', ',', ';', '-', '–', '.')
    }

    /** "Vinay Kumar, Abul Abbas, Jon Aster" or "John E. Hall": names, not a title. */
    private fun authors(p: String): Boolean {
        val w = p.split(Regex("[\\s,&]+")).filter { it.isNotBlank() }
        if (w.isEmpty() || w.size > 14 || p.any(Char::isDigit)) return false
        if (w.any { it.lowercase().trim('.', ',') in FUNCTION || it.lowercase() in setOf("textbook", "handbook", "manual", "guide", "principles", "essentials") }) return false
        if (!w.all { it.first().isUpperCase() }) return false
        return p.contains(',') || w.size <= 4 && w.any { Regex("^\\p{Lu}\\.$").matches(it) || it.length >= 2 } && w.size >= 2
    }

    /** At most about 80 characters: a long subtitle after ":" goes first, then whole words at the end. */
    private fun shorten(t: String, max: Int = 80): String {
        var s = t.trim()
        if (s.length > 60 && s.contains(':')) s = s.substringBefore(':').trim()
        if (s.length > max) s = s.take(max).substringBeforeLast(' ').trim(' ', ',', ';', '-', '–', ':')
        return s
    }

    /** A name a file can have on any system. */
    fun safeFile(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), " ").replace(Regex("\\s+"), " ").trim().take(120).ifBlank { "Book" }

    /** Pages 1…[count] in parts of [per] pages: 1–100, 101–200, … */
    fun parts(count: Int, per: Int): List<IntRange> =
        if (count <= 0 || per <= 0) emptyList() else (1..count step per).map { a -> a..minOf(a + per - 1, count) }

    fun partName(title: String, r: IntRange) = safeFile("$title p${r.first}-${r.last}")

    /** For the AI, when one is loaded: the title from the file name and the first pages. */
    fun aiPrompt(fileName: String, firstPages: String) =
        "Below are a book's file name and the text of its first pages. Reply with the book's title only, with the edition if it is shown " +
            "(for example: Nelson Textbook of Pediatrics, 21st edition). No authors, publisher or year. At most 12 words, one line.\n\n" +
            "File name: $fileName\n\nFirst pages:\n${firstPages.take(1500)}"

    fun parseAi(out: String): String? = out.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }
        ?.replace(Regex("(?i)^(?:the )?(?:book(?:'s)? )?title\\s*(?:is)?\\s*[:\\-]\\s*"), "")
        ?.trim('*', '"', '“', '”', '\'', '`', '.', ' ')
        ?.takeIf { it.length in 3..120 && it.any(Char::isLetter) && !it.contains("I can", true) && !it.contains("sorry", true) }
}

/**
 * A book's indexed text as one Markdown file for an online AI (Claude, ChatGPT, Gemini…): every page labelled with the book and
 * page so the AI can cite it, section names kept, table rows as "a | b | c". Far smaller than the PDF. Pictures are not included.
 */
object AiText {
    /** One page: number, section name (or null), text. */
    class Page(val n: Int, val section: String?, val text: String)

    /** Roughly how many tokens (word pieces) an AI counts for this text. */
    fun tokens(text: String) = (text.length / 4.0).toInt()
    fun tokens(pages: List<Page>) = pages.sumOf { it.text.length + 40 } / 4

    fun file(title: String, unit: String, pages: List<Page>, part: String? = null): String = buildString {
        append("# ").append(title).append(part?.let { " ($it)" } ?: "").append("\n\n")
        append("_Text of this book as read by AI-PDF, for reading by an AI. Each page starts with \"## $title, $unit N\": ")
        append("cite those pages. Pictures and figures are not included; tables are written row by row with \" | \" between columns._\n")
        var last: String? = null
        for (p in pages) {
            val body = p.text.trim()
            if (body.isEmpty()) continue
            append("\n## ").append(title).append(", ").append(unit).append(' ').append(p.n)
            if (p.section != null && p.section != last) append(" · ").append(p.section)
            last = p.section ?: last
            append("\n\n").append(body.replace(Regex("\n{3,}"), "\n\n")).append('\n')
        }
    }

    /** "about 85,000 tokens" in words people can use. */
    fun size(tokens: Int) = when {
        tokens < 1000 -> "under 1,000 tokens"
        else -> "about " + String.format(java.util.Locale.US, "%,d", (tokens + 500) / 1000 * 1000) + " tokens"
    }

    /** Splits a section label ("[Dengue › Treatment] text…") off the start of a page's text. */
    fun splitLabel(t: String): Pair<String?, String> {
        val m = Regex("^\\[([^\\]]{1,200})\\]\\s*").find(t) ?: return null to t
        return m.groupValues[1].trim() to t.substring(m.range.last + 1)
    }
}
