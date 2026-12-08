package com.makitian.aipdf

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

// The quiz maker itself is in StudyCore.kt (shared with the PC app); this is the phone's printable export.

/** A printable PDF: the questions (or cards), then the answers. */
fun StudyMaker.pdf(ctx: Context, out: Uri, title: String, items: List<StudyItem>) {
    val doc = PdfDocument()
    val w = 595; val h = 842; val m = 48
    val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f }
    val head = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16f; isFakeBoldText = true }
    var pageNo = 0; var page: PdfDocument.Page? = null; var y = 0
    fun newPage() { page?.let(doc::finishPage); pageNo++; page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, pageNo).create()); y = m }
    fun draw(text: String, p: TextPaint, gap: Int = 6) {
        val l = StaticLayout.Builder.obtain(text, 0, text.length, p, w - 2 * m).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        if (page == null || y + l.height > h - m) newPage()
        val c = page!!.canvas
        c.save(); c.translate(m.toFloat(), y.toFloat()); l.draw(c); c.restore()
        y += l.height + gap
    }
    draw(title, head, 12)
    items.forEachIndexed { k, i ->
        draw(when (i.type) {
            "mcq" -> "${k + 1}. ${i.front}\n" + i.choices.mapIndexed { n, c -> "   ${'A' + n}) $c" }.joinToString("\n")
            "tf" -> "${k + 1}. True or false: ${i.front}"
            else -> "${k + 1}. ${i.front}"
        }, body, 10)
    }
    draw("Answers", head, 12)
    items.forEachIndexed { k, i ->
        draw("${k + 1}. " + when (i.type) { "mcq" -> "${'A' + i.rightIndex}) ${i.answerText}"; else -> i.answer } +
            (if (i.why.isNotBlank()) " — ${i.why}" else "") + " (p. ${i.page})", body)
    }
    page?.let(doc::finishPage)
    ctx.contentResolver.openOutputStream(out)!!.use { doc.writeTo(it) }
    doc.close()
}
