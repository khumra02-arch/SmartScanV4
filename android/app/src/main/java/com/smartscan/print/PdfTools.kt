package com.smartscan.print

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Local PDF tools. Everything is rendered and rebuilt on the phone; nothing is uploaded. */
object PdfTools {
    class Quality(val label: String, val width: Int, val jpeg: Int)

    val QUALITIES = listOf(Quality("Small file", 900, 60), Quality("Balanced", 1300, 75), Quality("High quality", 1800, 88))
    const val MAX_PAGES = 40

    class Src(val file: File, val index: Int, val rotate: Int = 0)

    /** "1-3,5,8-9" -> [[0,1,2],[4],[7,8]] (zero based, limited to count). null when the text is not valid. */
    fun parseRanges(text: String, count: Int): List<List<Int>>? {
        val groups = ArrayList<List<Int>>()
        for (part in text.split(',', ';')) {
            val t = part.trim()
            if (t.isEmpty()) continue
            val ab = t.split('-')
            val a = ab[0].trim().toIntOrNull() ?: return null
            val b = if (ab.size == 1) a else (ab.getOrNull(1)?.trim()?.toIntOrNull() ?: return null)
            if (ab.size > 2 || a < 1 || b < a || a > count) return null
            groups += (a..minOf(b, count)).map { it - 1 }
        }
        return if (groups.isEmpty()) null else groups
    }

    fun copyToCache(ctx: Context, uri: Uri): File? = runCatching {
        var name = "Document"
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { if (it.isNotBlank()) name = it.removeSuffix(".pdf").removeSuffix(".PDF") }
        }
        name = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60)
        val dir = File(ctx.cacheDir, "tools/${System.nanoTime()}").apply { mkdirs() }
        val f = File(dir, "$name.pdf")
        ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } } ?: return null
        f
    }.getOrNull()

    fun uniqueFile(ctx: Context, base: String): File {
        val dir = File(ctx.filesDir, "docs").apply { mkdirs() }
        val clean = base.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(70)
        var f = File(dir, "$clean.pdf")
        var n = 2
        while (f.exists()) { f = File(dir, "$clean ($n).pdf"); n++ }
        return f
    }

    fun info(ctx: Context, f: File): String {
        val pages = Pipeline.pdfPageCount(f)
        return "Pages: $pages\nSize: ${f.length() / 1024} KB\nModified: ${DateFormat.getDateTimeInstance().format(Date(f.lastModified()))}\nFile: ${f.name}"
    }

    /**
     * Renders the sources, optionally stamps them, and writes a new PDF with the app's paper size.
     * stamp(bitmap, pageNumber, total) draws on each page. Returns null when nothing could be built.
     */
    fun build(
        ctx: Context, prefs: Prefs, srcs: List<Src>, q: Quality, out: File,
        stamp: ((Bitmap, Int, Int) -> Unit)? = null, progress: (Int, Int) -> Unit = { _, _ -> }
    ): Int {
        if (srcs.isEmpty() || srcs.size > MAX_PAGES) return 0
        val handles = ArrayList<Long>()
        try {
            srcs.forEachIndexed { i, s ->
                progress(i + 1, srcs.size)
                var bmp = Pipeline.renderPage(s.file, s.index, q.width) ?: return@forEachIndexed
                if (s.rotate % 360 != 0) bmp = Pipeline.rotated(bmp, s.rotate)
                if (!bmp.isMutable) bmp = bmp.copy(Bitmap.Config.ARGB_8888, true)
                stamp?.invoke(bmp, i + 1, srcs.size)
                val bos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, bos)
                bmp.recycle()
                val h = Native.fromImage(bos.toByteArray(), 0)
                if (h != 0L) handles += h
            }
            if (handles.isEmpty()) return 0
            val (w, h) = prefs.paperPt()
            val bytes = Native.buildPdf(handles.toLongArray(), w, h, prefs.marginPt(), q.jpeg) ?: return 0
            out.writeBytes(bytes)
            return handles.size
        } finally {
            handles.forEach { Native.free(it) }
        }
    }

    fun allPages(f: File): List<Src> = (0 until Pipeline.pdfPageCount(f)).map { Src(f, it) }

    fun pageNumberStamp(): (Bitmap, Int, Int) -> Unit = { b, n, total ->
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY; textSize = b.width * 0.028f; textAlign = Paint.Align.CENTER
        }
        c.drawText("$n / $total", b.width / 2f, b.height - b.width * 0.03f, p)
    }

    fun watermarkStamp(text: String): (Bitmap, Int, Int) -> Unit = { b, _, _ ->
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(60, 90, 90, 90); textSize = b.width * 0.12f; textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        c.save()
        c.rotate(-35f, b.width / 2f, b.height / 2f)
        c.drawText(text, b.width / 2f, b.height / 2f, p)
        c.restore()
    }

    /** Every page as a JPEG file (for sharing as pictures). */
    fun toImages(ctx: Context, f: File): List<File> {
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        val base = f.nameWithoutExtension
        val out = ArrayList<File>()
        for (i in 0 until minOf(Pipeline.pdfPageCount(f), 60)) {
            val b = Pipeline.renderPage(f, i, 1654) ?: continue
            val o = File(dir, "${base}_${i + 1}.jpg")
            o.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            b.recycle()
            out += o
        }
        return out
    }
}
