package com.smartscan.print

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/** Offline text recognition (Tesseract, bundled language files). No image ever leaves the phone. */
object Ocr {
    val LANG_NAMES = listOf("English", "Arabic", "Urdu", "All three")
    private val LANG_CODES = listOf("eng", "ara", "urd", "eng+ara+urd")

    fun codes(choice: Int) = LANG_CODES[choice.coerceIn(0, LANG_CODES.size - 1)]

    fun available(ctx: Context): Boolean =
        runCatching { ctx.assets.list("tessdata")?.any { it.endsWith(".traineddata") } == true }.getOrDefault(false)

    private fun dataRoot(ctx: Context): File {
        val root = File(ctx.filesDir, "tess")
        val td = File(root, "tessdata").apply { mkdirs() }
        ctx.assets.list("tessdata")?.forEach { n ->
            val f = File(td, n)
            if (!f.exists() || f.length() == 0L) ctx.assets.open("tessdata/$n").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        }
        return root
    }

    /** Reads every PDF page (max 30). Returns the text, or null when the engine could not start. */
    fun recognizePdf(ctx: Context, pdf: File, langs: String, progress: (Int, Int) -> Unit): String? {
        val api = TessBaseAPI()
        try {
            if (!api.init(dataRoot(ctx).absolutePath, langs)) return null
            val n = minOf(Pipeline.pdfPageCount(pdf), 30)
            val sb = StringBuilder()
            for (i in 0 until n) {
                progress(i + 1, n)
                val bmp: Bitmap = Pipeline.renderPage(pdf, i, 1654) ?: continue
                api.setImage(bmp)
                val t = api.getUTF8Text() ?: ""
                bmp.recycle()
                if (n > 1) sb.append("--- Page ").append(i + 1).append(" ---\n")
                sb.append(t.trim()).append("\n\n")
            }
            return sb.toString().trim()
        } finally {
            api.recycle()
        }
    }
}
