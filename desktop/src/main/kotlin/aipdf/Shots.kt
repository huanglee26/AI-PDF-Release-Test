package aipdf

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Pictures of screens drawn off screen by the self-test, so the layout can be checked by eye. */
object Shots {
    /** On the window thread, where the app's own screens live: drawing from another one now and then met a screen that was just changing itself. */
    private fun <T> onUi(f: () -> T): T {
        if (java.awt.EventQueue.isDispatchThread()) return f()
        var r: Result<T>? = null
        java.awt.EventQueue.invokeAndWait { r = runCatching(f) }
        return r!!.getOrThrow()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    fun take(file: File, w: Int, h: Int, content: @Composable () -> Unit): Boolean = runCatching {
        file.parentFile.mkdirs()
        val scene = onUi { ImageComposeScene(w, h, Density(1.25f), content = content) }
        try {
            var t = 0L
            repeat(6) { onUi { scene.render(t) }; t += 500_000_000L; Thread.sleep(400) }   // let pictures and pages load
            file.writeBytes(onUi { scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes })
        } finally { onUi { scene.close() } }
        true
    }.onFailure { println("SHOT FAILED ${file.name}: ${it.stackTraceToString().take(1500)}") }.getOrDefault(false)

    /** A whole screen of the app, in its dark look. */
    fun screen(dir: File, name: String, content: @Composable () -> Unit) = take(File(dir, "$name.png"), 1240, 860) {
        MaterialTheme(colorScheme = AppTheme.Dark, typography = AppTheme.Type) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
    }

    /** A book section as the reader shows it, by day and in Night mode. */
    fun section(dir: File, name: String, doc: TextDoc, i: Int, night: Boolean): Boolean = take(File(dir, "$name${if (night) "-night" else ""}.png"), 1000, 1400) {
        MaterialTheme(colorScheme = if (night) AppTheme.Dark else AppTheme.Light) {
            Surface(Modifier.fillMaxSize(), color = if (night) Color.Black else MaterialTheme.colorScheme.surface) {
                val page = if (night) 0xFF000000.toInt() else MaterialTheme.colorScheme.surface.toArgb()
                val fg = if (night) 0xFFDDDDDD.toInt() else MaterialTheme.colorScheme.onSurface.toArgb()
                val sec = doc.shown[i]
                Column(Modifier.fillMaxSize().background(Color(page))) {
                    RichSectionView(sec, richText(sec, page, listOf("dengue"), Color(0x99FFD600), listOf(0 until minOf(6, sec.text.length))), page, fg, doc.zip, 780.dp)
                }
            }
        }
    }
}
