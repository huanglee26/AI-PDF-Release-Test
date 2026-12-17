package com.makitian.aipdf

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/** Page figures (charts, tables, flowcharts) shown inside the chat. */
object Figures {
    private val VISUAL_Q = Regex("(?i)\\b(algorithm|flow ?chart|figure|fig\\.?|chart|table|diagram|picture|image|illustration|graph|steps|protocol|pathway|box)")
    private val DOSE_Q = Regex("(?i)\\b(dose|doses|dosage|dosing|mg|regimen|drugs?|medications?|treat|treatment|therapy|management|agents?)\\b")
    private val DOSE_TEXT = Regex("(?i)\\d+(?:\\.\\d+)?(?:\\s*[-\u2013]\\s*\\d+(?:\\.\\d+)?)?\\s*(?:mg|mcg|µg|g|ml|mL|units?|IU|mEq|mmol)(?:/(?:kg|d|day|h|dose|m2))?\\b")
    private val VISUAL_TEXT = Regex("(?i)\\b(figure \\d|fig\\. ?\\d|table \\d|box [a-e]\\b|algorithm|flow ?chart|appendix [a-z]\\b|diagram)")

    /** Which source (index) should be shown as a picture, or -1. Only PDF pages can be shown. */
    fun pick(question: String, hits: List<Hit>): Int {
        val pdf = hits.withIndex().filter { it.value.kind == "pdf" }
        if (pdf.isEmpty()) return -1
        val visualPage = pdf.firstOrNull { VISUAL_TEXT.containsMatchIn(it.value.text) }
        // dose tables come out of the text scrambled, so the AI reads that page as a picture
        val topic = Db.terms(question).filter { !DOSE_Q.matches(it) && it.length > 3 }
        fun fit(t: String) = topic.count { w -> t.contains(w.take(maxOf(4, w.length - 2)), ignoreCase = true) }
        val dosePage = pdf.filter { p -> DOSE_TEXT.findAll(p.value.text).count() >= 3 && (topic.isEmpty() || fit(p.value.text) > 0) }
            .maxByOrNull { p -> fit(p.value.text) * 10 - p.index }
        return when {
            DOSE_Q.containsMatchIn(question) && dosePage != null -> dosePage.index
            VISUAL_Q.containsMatchIn(question) -> (visualPage ?: pdf.first()).index
            visualPage != null && visualPage.index == 0 -> 0
            else -> -1
        }
    }

    /** The picture cache (under its size limit) and the pictures you kept. */
    fun cacheDir(ctx: Context) = File(ctx.cacheDir, "figs")
    fun keptDir(ctx: Context) = File(ctx.filesDir, "pictures")
    /** Size limit of the picture cache (Settings), in MB; 0: none. */
    @Volatile var capMb = 300

    /** The page as an image with the empty margins trimmed away; kept in the picture cache (JPEG, about 4× smaller than PNG). */
    fun file(ctx: Context, h: Hit): File? = page(ctx, h.fileId, h.uri, h.page) ?:
        runCatching { Lib.get(ctx).db.uriOf(h.fileId) }.getOrNull()?.takeIf { it != h.uri }?.let { page(ctx, h.fileId, it, h.page) }

    fun page(ctx: Context, fileId: Long, uri: String, page: Int): File? = runCatching {
        PicStore.find(cacheDir(ctx), keptDir(ctx), fileId, page)?.let { return it }
        val f = PicStore.target(cacheDir(ctx), fileId, page)
        val bmp = ctx.contentResolver.openFileDescriptor(Uri.parse(uri), "r")!!.use { fd ->
            PdfRenderer(fd).use { r ->
                r.openPage((page - 1).coerceIn(0, r.pageCount - 1)).use { p ->
                    Bitmap.createBitmap(1400, (p.height * 1400f / p.width).toInt(), Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(android.graphics.Color.WHITE)
                        p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
        val out = trim(bmp)
        f.parentFile?.mkdirs(); f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        PicStore.trim(cacheDir(ctx), capMb * 1_000_000L)
        f
    }.getOrNull()

    fun bitmap(f: File): Bitmap? = BitmapFactory.decodeFile(f.path)

    /** Crops away white margins so the content fills the width. */
    private fun trim(b: Bitmap): Bitmap {
        val w = b.width; val h = b.height
        val row = IntArray(w)
        fun inkRow(y: Int): Boolean { b.getPixels(row, 0, w, 0, y, w, 1); return row.any { (it and 0xFF) < 235 || ((it shr 8) and 0xFF) < 235 } }
        fun inkCol(x: Int): Boolean { for (y in 0 until h step 3) { val p = b.getPixel(x, y); if ((p and 0xFF) < 235 || ((p shr 8) and 0xFF) < 235) return true }; return false }
        var top = 0; while (top < h - 1 && !inkRow(top)) top++
        var bottom = h - 1; while (bottom > top && !inkRow(bottom)) bottom--
        var left = 0; while (left < w - 1 && !inkCol(left)) left++
        var right = w - 1; while (right > left && !inkCol(right)) right--
        val pad = 16
        val l = (left - pad).coerceAtLeast(0); val t = (top - pad).coerceAtLeast(0)
        val r = (right + pad).coerceAtMost(w - 1); val btm = (bottom + pad).coerceAtMost(h - 1)
        return if (r - l < 50 || btm - t < 50) b else Bitmap.createBitmap(b, l, t, r - l + 1, btm - t + 1)
    }

    /** Share text, with the figure attached when there is one. */
    /** Text with several pictures (pages for an online AI). */
    fun shareMany(ctx: Context, text: String, pics: List<File>) {
        if (pics.isEmpty()) return share(ctx, text, null)
        runCatching {
            val uris = ArrayList(pics.map { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", it) })
            val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/jpeg").putExtra(Intent.EXTRA_TEXT, text)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            copyToo(ctx, text)
            ctx.startActivity(Intent.createChooser(i, "Send to an online AI"))
        }
    }

    /** Many apps keep only the pictures when both are shared: the text is copied as well, ready to paste. */
    private fun copyToo(ctx: Context, text: String) {
        ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("AI-PDF", text))
        android.widget.Toast.makeText(ctx, "The text is copied too: paste it if only the picture arrives", android.widget.Toast.LENGTH_LONG).show()
    }

    /** [figure]: a picture to send with the text ([copy]: also copy the text, as many apps drop it). */
    fun share(ctx: Context, text: String, figure: File?, copy: Boolean = false) {
        runCatching {
            if (figure != null && copy) copyToo(ctx, text)
            val i = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, text)
            if (figure != null) {
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", figure)
                i.setType(if (figure.name.endsWith(".png")) "image/png" else "image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else i.setType("text/plain")
            ctx.startActivity(Intent.createChooser(i, "Share"))
        }
    }
}
