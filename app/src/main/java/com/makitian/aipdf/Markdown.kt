package com.makitian.aipdf

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/** Shows the AI's Markdown as real formatting: headings, bold, bullets, numbered steps and tappable [n] citations. */
object Markdown {
    private val LATEX = listOf("\\rightarrow" to "→", "\\Rightarrow" to "⇒", "\\to" to "→", "\\leftarrow" to "←", "\\geq" to "≥", "\\ge" to "≥",
        "\\leq" to "≤", "\\le" to "≤", "\\times" to "×", "\\pm" to "±", "\\approx" to "≈", "\\neq" to "≠", "\\degree" to "°",
        "^\\circ" to "°", "\\%" to "%", "\\uparrow" to "↑", "\\downarrow" to "↓", "\\cdot" to "·", "\\mu" to "µ")

    /** Turns LaTeX the model sometimes writes ($\\rightarrow$) into normal symbols. */
    fun clean(s: String): String {
        if (!s.contains('\\')) return s
        var t = s
        LATEX.forEach { (k, v) -> t = t.replace(Regex(Regex.escape(k) + "(?![A-Za-z])"), v) }
        return t.replace(Regex("\\$\\s*([→⇒←≥≤×±≈≠°%↑↓·µ])\\s*\\$"), " $1 ").replace(Regex("\\$([^$\\n]{1,12})\\$"), "$1")
    }

    private val INLINE = Regex("""\*\*(.+?)\*\*|(?<![\w*])[*_](?![\s*_])(.+?)(?<![\s*_])[*_](?![\w*])|`([^`]+)`|\[(\d+(?:\s*,\s*\d+)*)\]""")

    fun inline(s: String, cite: Color, citeBg: Color, onCite: (Int) -> Unit): AnnotatedString = buildAnnotatedString {
        var last = 0
        INLINE.findAll(s).forEach { m ->
            append(s.substring(last, m.range.first))
            val g = m.groupValues
            when {
                g[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[1]) }
                g[2].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[2]) }
                g[3].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(g[3]) }
                else -> g[4].split(',').mapNotNull { it.trim().toIntOrNull() }.forEach { n ->
                    append(" ")
                    withLink(LinkAnnotation.Clickable("cite$n",
                        TextLinkStyles(SpanStyle(color = cite, background = citeBg, fontSize = 0.8.em, fontWeight = FontWeight.Bold))) { onCite(n) }) {
                        append(" $n ")
                    }
                }
            }
            last = m.range.last + 1
        }
        append(s.substring(last))
    }

    /** Plain text for sharing and copying: no Markdown symbols. */
    fun plain(md: String) = clean(md).lines().joinToString("\n") { line ->
        val t = line.trimStart(); val pad = " ".repeat((line.length - t.length).coerceAtMost(6))
        val body = when {
            t.startsWith("#") -> t.trimStart('#').trim().uppercase()
            Regex("^[-*•+]\\s+").containsMatchIn(t) -> "• " + t.replaceFirst(Regex("^[-*•+]\\s+"), "")
            else -> t
        }
        pad + body.replace("**", "").replace(Regex("(?<![\\w*])[*_](?![\\s*_])(.+?)(?<![\\s*_])[*_](?![\\w*])"), "$1")
    }
}

@Composable
fun MarkdownText(md: String, onLine: ((Int, String) -> Unit)? = null, onCite: (Int) -> Unit) {
    val cite = MaterialTheme.colorScheme.onPrimaryContainer
    val citeBg = MaterialTheme.colorScheme.primaryContainer
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        var blank = false
        Markdown.clean(md).lines().forEach { line ->
            // a citation tapped: with the line it's on, so the book's own sentence for it can be shown
            fun inl(s: String) = Markdown.inline(s, cite, citeBg) { n -> if (onLine != null) onLine(n, line) else onCite(n) }
            val t = line.trimStart()
            val indent = ((line.length - t.length) / 2).coerceIn(0, 3)
            if (t.isBlank()) { if (!blank) Spacer(Modifier.height(4.dp)); blank = true; return@forEach }
            blank = false
            val bullet = Regex("^[-*•+]\\s+(.*)").find(t)
            val number = Regex("^(\\d+)[.)]\\s+(.*)").find(t)
            when {
                t.startsWith("#") -> Text(inl(t.trimStart('#').trim()), Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                bullet != null -> Row(Modifier.padding(start = (8 + indent * 16).dp)) {
                    Text(if (indent == 0) "•" else "◦", Modifier.width(16.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Text(inl(bullet.groupValues[1]))
                }
                number != null -> Row(Modifier.padding(start = (indent * 16).dp)) {
                    Text("${number.groupValues[1]}.", Modifier.width(26.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Text(inl(number.groupValues[2]))
                }
                else -> Text(inl(t))
            }
        }
    }
}
