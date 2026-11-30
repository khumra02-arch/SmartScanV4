package com.smartscan.print

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/** One page being scanned. `original` is a private copy of the input and is never modified. */
class ScanPage(val name: String, val original: File) {
    var rotate = 0
    var handle = 0L
    var recommended by mutableIntStateOf(Native.MODE_BW)
    var mode by mutableIntStateOf(Native.MODE_BW)
    var before by mutableStateOf<Bitmap?>(null)
    var after by mutableStateOf<Bitmap?>(null)
    var failed by mutableStateOf(false)
    private var beforeRotate = -1

    /** Page corners chosen by the user, normalised 0..1 in the rotated image (null = detect automatically). */
    var quad: FloatArray? = null
    /** Corners found automatically, offered as the starting point of the crop editor. */
    var suggested: FloatArray? = null
    /** True for pages taken from a PDF: they are already flat, so no crop step is offered on import. */
    var fromPdf = false
    /** Brightness / contrast (-100..100), re-applied after every processing run. */
    var brightness = 0
    var contrast = 0

    fun release() {
        if (handle != 0L) Native.free(handle)
        handle = 0L
    }

    internal fun needsBeforeThumb() = before == null || beforeRotate != rotate
    internal fun markBeforeThumb() { beforeRotate = rotate }
}

object Pipeline {
    private const val MAX_PDF_PAGES = 60

    fun modeName(m: Int) = when (m) {
        Native.MODE_ORIGINAL -> "Original"
        Native.MODE_BW -> "Smart Black & White"
        Native.MODE_SAVER -> "Toner Saver"
        Native.MODE_MAGIC -> "Magic Color"
        Native.MODE_GRAY -> "Grayscale"
        else -> "Auto"
    }

    private fun displayName(ctx: Context, uri: Uri): String {
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { if (it.isNotBlank()) return it }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "image.jpg"
    }

    /** Copies the inputs into app storage (originals stay untouched) and expands PDFs into page images. */
    fun importUris(ctx: Context, uris: List<Uri>): List<ScanPage> {
        val dir = File(ctx.filesDir, "originals").apply { mkdirs() }
        val out = ArrayList<ScanPage>()
        for (u in uris) {
            val name = displayName(ctx, u)
            val mime = ctx.contentResolver.getType(u) ?: ""
            val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val f = File(dir, "${System.currentTimeMillis()}_${out.size}_$safe")
            val ok = ctx.contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { o -> i.copyTo(o) }; true } ?: false
            if (!ok) continue
            if (mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)) out += expandPdf(f, name)
            else out += ScanPage(name, f)
        }
        return out
    }

    private fun expandPdf(src: File, name: String): List<ScanPage> {
        val pages = ArrayList<ScanPage>()
        val base = name.substringBeforeLast('.')
        ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                for (i in 0 until minOf(r.pageCount, MAX_PDF_PAGES)) {
                    r.openPage(i).use { p ->
                        val w = 1654 // A4 at ~200 dpi
                        val h = (w.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val f = File(src.parentFile, "${src.name}_p${i + 1}.jpg")
                        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                        bmp.recycle()
                        pages += ScanPage("$base (page ${i + 1})", f).also { it.fromPdf = true }
                    }
                }
            }
        }
        return pages
    }

    /** Platform decoder: EXIF-aware, handles formats OpenCV may lack (e.g. HEIC on Android 10+). */
    internal fun decodeBitmap(f: File, maxSide: Int): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { dec, info, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val mx = max(info.size.width, info.size.height)
            if (mx > maxSide) {
                val s = maxSide.toFloat() / mx
                dec.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
            }
        }
    }.getOrNull()

    internal fun rotated(b: Bitmap, deg: Int): Bitmap {
        if (deg % 360 == 0) return b
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    /** Quad after turning the image 90 degrees clockwise: (x, y) becomes (1 - y, x). */
    fun rotateQuadCw(q: FloatArray): FloatArray {
        val o = FloatArray(8)
        for (i in 0 until 4) { o[2 * i] = 1f - q[2 * i + 1]; o[2 * i + 1] = q[2 * i] }
        return o
    }

    /** Default crop: the whole picture with a small inset. */
    fun fullQuad(inset: Float = 0.03f): FloatArray =
        floatArrayOf(inset, inset, 1f - inset, inset, 1f - inset, 1f - inset, inset, 1f - inset)

    /** Finds the page outline in the original image and stores it as the editor's starting point. */
    fun detect(page: ScanPage) {
        if (page.suggested != null) return
        val out = FloatArray(8)
        val ok = runCatching { Native.detectImage(page.original.readBytes(), page.rotate, out) }.getOrDefault(false)
        page.suggested = if (ok) out else null
    }

    /** The original, upright (EXIF + page rotation), at most maxSide pixels: shown by the crop editor. */
    fun preview(page: ScanPage, maxSide: Int): Bitmap? = decodeBitmap(page.original, maxSide)?.let { rotated(it, page.rotate) }

    /** Perspective-corrected result of the given corners, without any enhancement (crop preview). */
    fun previewCrop(page: ScanPage, quad: FloatArray, maxSide: Int): Bitmap? {
        val info = IntArray(4)
        val h = Native.process(page.original.readBytes(), Native.MODE_ORIGINAL, 1, page.rotate, quad, info)
        if (h == 0L) return null
        val bytes = Native.encode(h, 1, 85, maxSide)
        Native.free(h)
        return bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    }

    /** Runs the engine on one page and refreshes its before/after previews. Call off the main thread. */
    fun run(page: ScanPage, mode: Int, crop: Boolean) {
        val info = IntArray(4)
        val c = if (crop) 1 else 0
        var h = Native.process(page.original.readBytes(), mode, c, page.rotate, page.quad, info)
        if (h == 0L) {
            val bmp = decodeBitmap(page.original, 3200)
            if (bmp != null) {
                val bos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, bos)
                bmp.recycle()
                h = Native.process(bos.toByteArray(), mode, c, page.rotate, page.quad, info)
            }
        }
        if (h == 0L) {
            page.failed = true
            return
        }
        if (page.brightness != 0 || page.contrast != 0) Native.adjust(h, page.brightness, page.contrast)
        page.release()
        page.handle = h
        page.recommended = info[0]
        page.mode = info[1]
        page.failed = false
        Native.encode(h, 0, 90, 1100)?.let { page.after = BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (page.needsBeforeThumb()) {
            decodeBitmap(page.original, 900)?.let { page.before = rotated(it, page.rotate) }
            page.markBeforeThumb()
        }
    }

    /** First page of a PDF as a small bitmap (document thumbnails). */
    fun renderFirstPage(file: File, widthPx: Int): Bitmap? = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                if (r.pageCount == 0) null
                else r.openPage(0).use { p ->
                    val h = (widthPx.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    }.getOrNull()

    fun pdfPageCount(file: File): Int = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd -> PdfRenderer(pfd).use { it.pageCount } }
    }.getOrDefault(0)

    /** One PDF page at the given width (viewer). Rendered on demand so large files stay light. */
    fun renderPage(file: File, index: Int, widthPx: Int): Bitmap? = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                r.openPage(index).use { p ->
                    val h = (widthPx.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    }.getOrNull()

    /** Renders a PDF into small bitmaps for the print preview. */
    fun renderPdf(file: File, widthPx: Int): List<Bitmap> {
        val out = ArrayList<Bitmap>()
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                for (i in 0 until minOf(r.pageCount, 30)) {
                    r.openPage(i).use { p ->
                        val h = (widthPx.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        out += bmp
                    }
                }
            }
        }
        return out
    }
}
