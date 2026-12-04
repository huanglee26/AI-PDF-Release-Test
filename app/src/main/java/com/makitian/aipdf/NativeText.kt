package com.makitian.aipdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.models.selection.SelectionBoundary
import androidx.annotation.RequiresApi

/** Text features of Android's own PDF engine (Android 15+): no PDFBox, no extra memory. */
@RequiresApi(35)
object NativeText {
    fun highlight(r: PdfRenderer, i: Int, terms: List<String>, src: Bitmap): Bitmap = r.openPage(i).use { p ->
        val sx = src.width / p.width.toFloat(); val sy = src.height / p.height.toFloat()
        val rects = terms.filter { it.length >= 3 }.distinct().flatMap { t ->
            runCatching { p.searchText(t) }.getOrDefault(emptyList()).flatMap { it.bounds }
        }
        if (rects.isEmpty()) return@use src
        src.copy(Bitmap.Config.ARGB_8888, true).also { out ->
            val c = Canvas(out)
            val paint = Paint().apply { color = 0x66FFD600; xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY) }
            rects.forEach { b -> c.drawRect(RectF(b.left * sx, b.top * sy, b.right * sx, b.bottom * sy), paint) }
        }
    }

    fun textIn(r: PdfRenderer, i: Int, rel: RectF): String = r.openPage(i).use { p ->
        val a = Point((rel.left * p.width).toInt(), (rel.top * p.height).toInt())
        val b = Point((rel.right * p.width).toInt(), (rel.bottom * p.height).toInt())
        p.selectContent(SelectionBoundary(a), SelectionBoundary(b))?.selectedTextContents?.joinToString(" ") { it.text }?.trim() ?: ""
    }
}
