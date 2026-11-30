package com.smartscan.print

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Screen { HOME, REVIEW, PRINT, RECENTS, SETTINGS, CAMERA, CROP, VIEWER, TOOLS }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    val prefs = Prefs(ctx)
    private val history = History(ctx)

    var screen by mutableStateOf(Screen.HOME)
    val pages = mutableStateListOf<ScanPage>()
    var current by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
    var message by mutableStateOf<String?>(null)
    var modeChoice by mutableIntStateOf(Native.MODE_AUTO)
    var paper by mutableIntStateOf(prefs.paper)
    var pdfFile by mutableStateOf<File?>(null)
    var pdfPages by mutableIntStateOf(0)
    var pdfMonochrome by mutableStateOf(true)
    var recents by mutableStateOf<List<DocEntry>>(emptyList())

    /** Set by the "Smart Black & White" / "Toner Saver" shortcuts for the next import. */
    var forcedMode = Native.MODE_AUTO
    /** True when the in-app camera should add pages to the current document instead of starting a new one. */
    var cameraAppend = false
    /** Set by "Print Document": jump to the print screen as soon as the PDF is ready. */
    var printWhenReady = false

    /** Pages waiting in the crop editor (new captures / imports, or one page being re-cropped). */
    val cropQueue = mutableStateListOf<ScanPage>()
    var cropIndex by mutableIntStateOf(0)
    /** True when the crop editor was reached from the in-app camera: "Retake" is offered. */
    var cropFromCamera by mutableStateOf(false)
    /** Page that the next import / capture replaces (Retake in the editor). */
    var retakePage: ScanPage? = null
    /** Document opened in the built-in PDF viewer. */
    var viewing by mutableStateOf<DocEntry?>(null)

    private var docId = -1L
    private var docName = ""

    fun go(s: Screen) {
        if (s == Screen.RECENTS) refreshRecents()
        screen = s
    }

    var trash by mutableStateOf<List<DocEntry>>(emptyList())
    var folders by mutableStateOf<List<String>>(emptyList())
    var ocrText by mutableStateOf<String?>(null)
    var ocrTitle = ""
    var ocrBusy by mutableStateOf(false)
    /** Progress line of a running PDF tool, null when idle. */
    var toolStatus by mutableStateOf<String?>(null)

    fun refreshRecents() {
        viewModelScope.launch(Dispatchers.IO) {
            recents = history.list()
            folders = history.folders()
            trash = history.listTrash()
        }
    }

    // ---------------------------------------------------------------- library
    private fun lib(block: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { block(); recents = history.list(); folders = history.folders(); trash = history.listTrash() }
    }

    fun setFavorite(e: DocEntry, fav: Boolean) = lib { history.setFav(e.id, fav) }
    fun moveTo(ids: List<Long>, folder: String) = lib { ids.forEach { history.setFolder(it, folder) } }
    fun createFolder(name: String) {
        val n = name.trim().replace(Regex("[\\/:*?\"<>|]"), "_").take(40)
        if (n.isBlank()) { message = "Enter a folder name."; return }
        lib { history.addFolder(n) }
    }
    fun renameFolder(old: String, new: String) {
        val n = new.trim().take(40)
        if (n.isBlank()) { message = "Enter a folder name."; return }
        lib { history.renameFolder(old, n) }
    }
    fun deleteFolder(name: String) = lib { history.deleteFolder(name) }
    fun moveToTrash(ids: List<Long>) = lib { ids.forEach { history.trash(it) } }
    fun restoreFromTrash(e: DocEntry) = lib { history.restore(e.id) }
    fun deleteForever(e: DocEntry) = lib { history.delete(e) }
    fun emptyTrash() = lib { history.listTrash().forEach { history.delete(it) } }

    fun duplicate(e: DocEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            val src = File(e.pdf)
            if (!src.exists()) { message = "The file is missing."; return@launch }
            val dst = PdfTools.uniqueFile(ctx, e.name + " copy")
            src.copyTo(dst)
            val id = history.upsert(-1, dst.nameWithoutExtension, dst.absolutePath, e.pages, e.mode)
            history.setFolder(id, e.folder)
            recents = history.list()
            message = "Duplicated."
        }
    }

    /** Stores a PDF made by a tool as a normal document. */
    fun registerPdf(f: File, pages: Int) {
        history.upsert(-1, f.nameWithoutExtension, f.absolutePath, pages, Native.MODE_ORIGINAL)
        recents = history.list()
    }

    // ---------------------------------------------------------------- multi-select and bulk actions
    val selection = mutableStateListOf<Long>()
    var selecting by mutableStateOf(false)
    /** Files waiting to be handed to the Android share sheet (consumed by the UI). */
    var shareRequest by mutableStateOf<List<File>?>(null)

    fun selectAll(ids: List<Long>) { ids.forEach { if (it !in selection) selection.add(it) } }
    fun deselect(ids: List<Long>) { selection.removeAll(ids.toSet()) }
    fun endSelection() { selection.clear(); selecting = false }
    fun selectedDocs(): List<DocEntry> = selection.mapNotNull { id -> recents.firstOrNull { it.id == id } }

    /** Runs op for every selected document with progress; a missing or failing document never stops the others. */
    private fun runBulk(title: String, clearAfter: Boolean = false, op: (DocEntry) -> Boolean) {
        val docs = selectedDocs()
        if (docs.isEmpty()) { message = "Select documents first."; return }
        runTool(title) {
            var ok = 0
            var bad = 0
            docs.forEachIndexed { i, d ->
                showToolStatus("$title ${i + 1} of ${docs.size}")
                val r = try { File(d.pdf).exists() && op(d) } catch (e: Throwable) { false }
                if (r) ok++ else bad++
            }
            recents = history.list()
            if (clearAfter) endSelection()
            "$title: $ok done" + if (bad > 0) ", $bad skipped (missing, unreadable or too large)" else ""
        }
    }

    fun shareSelectedPdfs() {
        val docs = selectedDocs()
        if (docs.isEmpty()) { message = "Select documents first."; return }
        val files = docs.map { File(it.pdf) }
        if (files.none { it.exists() }) { message = "The selected files are missing."; return }
        shareRequest = files
    }

    /** Every page of every selected document as a JPEG picture, then the share sheet. */
    fun shareSelectedImages() {
        val docs = selectedDocs()
        if (docs.isEmpty()) { message = "Select documents first."; return }
        runTool("Preparing pictures") {
            val imgs = ArrayList<File>()
            docs.forEachIndexed { i, d ->
                showToolStatus("Preparing pictures ${i + 1} of ${docs.size}")
                val f = File(d.pdf)
                if (f.exists() && imgs.size < Sharing.MAX_FILES) imgs += PdfTools.toImages(ctx, f)
            }
            if (imgs.isEmpty()) "Could not create pictures from the selection."
            else {
                shareRequest = imgs.take(Sharing.MAX_FILES)
                "${imgs.size} picture(s) ready"
            }
        }
    }

    fun copySelected() = runBulk("Copying") { d ->
        val dst = PdfTools.uniqueFile(ctx, d.name + " copy")
        File(d.pdf).copyTo(dst)
        val id = history.upsert(-1, dst.nameWithoutExtension, dst.absolutePath, d.pages, d.mode)
        history.setFolder(id, d.folder)
        true
    }

    fun favoriteSelected(fav: Boolean) {
        val docs = selectedDocs()
        if (docs.isEmpty()) { message = "Select documents first."; return }
        lib { docs.forEach { history.setFav(it.id, fav) } }
    }

    fun compressSelected() = runBulk("Compressing") { d ->
        val src = File(d.pdf)
        if (Pipeline.pdfPageCount(src) > PdfTools.MAX_PAGES) false
        else {
            val out = PdfTools.uniqueFile(ctx, d.name + " compressed")
            val n = PdfTools.build(ctx, prefs, PdfTools.allPages(src), PdfTools.QUALITIES[1], out)
            if (n > 0 && out.length() < src.length()) { history.upsert(-1, out.nameWithoutExtension, out.absolutePath, n, Native.MODE_ORIGINAL); true }
            else { out.delete(); false }
        }
    }

    /** Copies the selected PDFs into a folder the user picked (Downloads, SD card, USB ...). */
    fun exportSelected(tree: Uri) = runBulk("Exporting") { d ->
        val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
        val dst = android.provider.DocumentsContract.createDocument(ctx.contentResolver, parent, "application/pdf", d.name + ".pdf")
        if (dst == null) false
        else {
            ctx.contentResolver.openOutputStream(dst)?.use { o -> File(d.pdf).inputStream().use { it.copyTo(o) } }
            true
        }
    }

    /** Merges the selected PDFs (in selection order) into one new document; optionally opens it for printing. */
    fun mergeSelected(thenPrint: Boolean = false) {
        val docs = selectedDocs()
        if (docs.size < 2) { message = "Select at least two PDFs to merge."; return }
        runTool("Merging") {
            val files = docs.map { File(it.pdf) }
            val missing = files.count { !it.exists() }
            if (missing > 0) return@runTool "$missing selected file(s) are missing. Nothing was merged."
            val srcs = files.flatMap { PdfTools.allPages(it) }
            if (srcs.size > PdfTools.MAX_PAGES) return@runTool "Too many pages (${srcs.size}). Merging handles up to ${PdfTools.MAX_PAGES} pages at once."
            val out = PdfTools.uniqueFile(ctx, "Merged")
            val n = PdfTools.build(ctx, prefs, srcs, PdfTools.QUALITIES[2], out) { i, t -> showToolStatus("Merging page $i of $t") }
            if (n == 0) { out.delete(); return@runTool "Could not merge these files." }
            registerPdf(out, n)
            if (thenPrint) {
                val e = recents.firstOrNull { it.pdf == out.absolutePath }
                if (e != null) viewModelScope.launch(Dispatchers.Main) { endSelection(); openForPrint(e) }
            }
            "Merged $n pages into ${out.nameWithoutExtension}."
        }
    }

    /** Android prints one document per job, so several documents are merged first. */
    fun printSelected() {
        val docs = selectedDocs()
        when {
            docs.isEmpty() -> message = "Select documents first."
            docs.size == 1 -> if (File(docs[0].pdf).exists()) { endSelection(); openForPrint(docs[0]) } else message = "The file is missing."
            else -> mergeSelected(true)
        }
    }

    // ---------------------------------------------------------------- OCR
    fun runOcr(file: File, id: Long, title: String) {
        if (ocrBusy) return
        if (!Ocr.available(ctx)) { message = "Text recognition files are not part of this build."; return }
        ocrBusy = true
        ocrTitle = title
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val text = Ocr.recognizePdf(ctx, file, Ocr.codes(prefs.ocrLang)) { i, n -> status = "Reading text $i of $n..." }
                if (text == null) message = "Text recognition could not start."
                else {
                    if (id >= 0) history.setOcr(id, text)
                    ocrText = if (text.isBlank()) "(No text found. Handwriting and very blurry pages are not recognised reliably.)" else text
                    recents = history.list()
                }
            } catch (e: Throwable) {
                message = "Text recognition failed: ${e.message}"
            }
            ocrBusy = false
        }
    }

    fun ocrCurrent() {
        val f = pdfFile ?: return
        runOcr(f, docId, documentName())
    }

    // ---------------------------------------------------------------- PDF tools
    fun runTool(title: String, work: () -> String) {
        if (toolStatus != null) return
        toolStatus = "$title..."
        viewModelScope.launch(Dispatchers.Default) {
            try {
                message = work()
            } catch (e: Throwable) {
                message = "$title failed: ${e.message}"
            }
            toolStatus = null
        }
    }

    fun showToolStatus(s: String) { toolStatus = s }
    fun prefsForTools() = prefs
    fun appContext() = ctx

    /**
     * Imports the files. Photos then go to the crop editor (corners pre-filled by the automatic detector);
     * PDF pages and "Print" imports are processed straight away. append = add to the current document.
     * editing = reopen a stored document: its pages are rebuilt and the same PDF is replaced when done.
     */
    fun ingest(uris: List<Uri>, append: Boolean = false, fromCamera: Boolean = false, editing: DocEntry? = null, preCropped: Boolean = false) {
        if (uris.isEmpty() || busy) return
        if (!append) {
            pages.forEach { it.release() }
            pages.clear()
            cropQueue.clear()
            pdfFile = null
            pdfPages = 0
            current = 0
            if (editing != null) {
                docId = editing.id
                docName = editing.name
            } else {
                docId = -1
                docName = "Scan_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            }
            modeChoice = forcedMode
        }
        forcedMode = Native.MODE_AUTO
        screen = Screen.REVIEW
        busy = true
        status = "Reading files..."
        viewModelScope.launch(Dispatchers.Default) {
            var openedCrop = false
            try {
                val imported = Pipeline.importUris(ctx, uris)
                if (imported.isEmpty()) {
                    message = "Could not read the selected file."
                } else {
                    val old = if (append) retakePage else null
                    retakePage = null
                    withContext(Dispatchers.Main) {
                        val at = if (old != null) pages.indexOf(old) else -1
                        if (at >= 0) {
                            old?.release()
                            pages.removeAt(at)
                            pages.addAll(at, imported)
                            current = at
                        } else {
                            pages.addAll(imported)
                        }
                    }
                    val photos = imported.filter { !it.fromPdf }
                    if (prefs.confirmCrop && !printWhenReady && photos.isNotEmpty() && !preCropped) {
                        status = "Finding page edges..."
                        photos.forEach { Pipeline.detect(it) }
                        withContext(Dispatchers.Main) {
                            cropQueue.clear()
                            cropQueue.addAll(photos)
                            cropIndex = 0
                            cropFromCamera = fromCamera
                            screen = Screen.CROP
                        }
                        openedCrop = true
                    } else {
                        processPages(emptyList(), !preCropped && prefs.autoCrop)
                    }
                }
            } catch (e: Throwable) {
                message = "Something went wrong: ${e.message}"
            }
            busy = false
            if (!openedCrop) {
                if (printWhenReady && pdfFile != null) screen = Screen.PRINT
                printWhenReady = false
                if (pages.isEmpty()) screen = Screen.HOME
            }
        }
    }

    /** Processes every page that has no result yet plus `extra` (re-cropped pages), then rebuilds the PDF. */
    private fun processPages(extra: List<ScanPage>, crop: Boolean = prefs.autoCrop) {
        val todo = (pages.filter { it.handle == 0L && !it.failed } + extra).distinct()
        // Two pages at a time: about twice as fast on multi-page scans, with bounded memory.
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(2, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            val mode = modeChoice
            todo.map { p ->
                pool.submit {
                    Pipeline.run(p, mode, crop)
                    status = "Processing ${done.incrementAndGet()} of ${todo.size}..."
                }
            }.forEach { runCatching { it.get() } }
        } finally {
            pool.shutdown()
        }
        if (pages.any { it.failed }) message = "Some images could not be processed and were skipped."
        buildPdf()
    }

    // ---------------------------------------------------------------- crop editor

    /** The user confirmed the corners of the current page. */
    fun cropConfirm(q: FloatArray, rotate: Int) {
        val p = cropQueue.getOrNull(cropIndex) ?: return
        p.rotate = rotate
        p.quad = q
        if (cropIndex < cropQueue.size - 1) cropIndex++ else finishCrop()
    }

    private fun finishCrop() {
        val queue = cropQueue.toList()
        cropQueue.clear()
        screen = Screen.REVIEW
        if (busy) return
        busy = true
        status = "Processing..."
        viewModelScope.launch(Dispatchers.Default) {
            try {
                processPages(queue)
            } catch (e: Throwable) {
                message = "Something went wrong: ${e.message}"
            }
            busy = false
            if (printWhenReady && pdfFile != null) screen = Screen.PRINT
            printWhenReady = false
            if (pages.isEmpty()) screen = Screen.HOME
        }
    }

    /** Back / discard in the crop editor: new pages are dropped, pages that were already scanned stay. */
    fun cropCancel() {
        cropQueue.filter { it.after == null && it.handle == 0L }.forEach { it.release(); pages.remove(it) }
        cropQueue.clear()
        screen = if (pages.isEmpty()) Screen.HOME else Screen.REVIEW
    }

    /** Discards the page in the editor and returns to the camera for another shot. */
    fun cropRetake() {
        val p = cropQueue.getOrNull(cropIndex) ?: return
        cropQueue.remove(p)
        pages.remove(p)
        p.release()
        runCatching { p.original.delete() }
        if (cropQueue.isEmpty()) {
            cameraAppend = pages.isNotEmpty()
            screen = Screen.CAMERA
        } else {
            cropIndex = cropIndex.coerceAtMost(cropQueue.size - 1)
        }
    }

    fun cropPrevious() { if (cropIndex > 0) cropIndex-- }

    /** Opens the crop editor for the page that is shown in the review screen. */
    fun recropCurrent() {
        val p = pages.getOrNull(current) ?: return
        if (busy) return
        viewModelScope.launch(Dispatchers.Default) {
            Pipeline.detect(p)
            withContext(Dispatchers.Main) {
                cropQueue.clear()
                cropQueue.add(p)
                cropIndex = 0
                cropFromCamera = false
                screen = Screen.CROP
            }
        }
    }

    /** Camera shot that replaces the current page. */
    fun retakeCurrent() {
        retakePage = pages.getOrNull(current)
        cameraAppend = true
    }

    /** Re-opens a stored document: its pages can be re-cropped, re-filtered, reordered, extended. */
    fun editDocument(e: DocEntry) {
        val f = File(e.pdf)
        if (!f.exists()) { message = "The file is missing."; return }
        ingest(listOf(Uri.fromFile(f)), editing = e)
    }

    fun openViewer(e: DocEntry) {
        viewing = e
        screen = Screen.VIEWER
    }

    private fun buildPdf() {
        val ok = pages.filter { it.handle != 0L }
        if (ok.isEmpty()) {
            status = "Nothing could be processed."
            return
        }
        status = "Creating PDF..."
        val (w, h) = prefs.paperPt()
        val bytes = Native.buildPdf(ok.map { it.handle }.toLongArray(), w, h, prefs.marginPt(), prefs.jpegQuality())
        if (bytes == null) {
            status = "PDF creation failed."
            return
        }
        val dir = File(ctx.filesDir, "docs").apply { mkdirs() }
        val f = File(dir, "$docName.pdf")
        f.writeBytes(bytes)
        pdfFile = f
        pdfPages = ok.size
        pdfMonochrome = ok.all { it.mode == Native.MODE_BW || it.mode == Native.MODE_SAVER || it.mode == Native.MODE_GRAY }
        docId = history.upsert(docId, docName, f.absolutePath, ok.size, ok.first().mode)
        status = "PDF ready: ${ok.size} page(s), ${bytes.size / 1024} KB"
    }

    private fun relaunch(work: () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch(Dispatchers.Default) {
            try {
                work()
                buildPdf()
            } catch (e: Throwable) {
                message = "Something went wrong: ${e.message}"
            }
            busy = false
        }
    }

    fun changeMode(m: Int) {
        modeChoice = m
        relaunch {
            pages.forEachIndexed { i, p ->
                status = "Processing ${i + 1} of ${pages.size}..."
                Pipeline.run(p, m, prefs.autoCrop)
            }
        }
    }

    fun rotateCurrent() {
        val p = pages.getOrNull(current) ?: return
        p.rotate = (p.rotate + 90) % 360
        p.quad = p.quad?.let { Pipeline.rotateQuadCw(it) }
        p.suggested = p.suggested?.let { Pipeline.rotateQuadCw(it) }
        relaunch {
            status = "Rotating..."
            Pipeline.run(p, modeChoice, prefs.autoCrop)
        }
    }

    fun removeCurrent() {
        val p = pages.getOrNull(current) ?: return
        p.release()
        pages.remove(p)
        if (pages.isEmpty()) {
            pdfFile = null
            screen = Screen.HOME
            return
        }
        current = current.coerceAtMost(pages.size - 1)
        relaunch { }
    }

    fun changePaper(index: Int) {
        prefs.paper = index
        paper = index
        if (pages.isNotEmpty()) relaunch { }
    }

    /** Opens a stored PDF from "Recent documents" on the print screen. */
    fun openForPrint(e: DocEntry) {
        pages.forEach { it.release() }
        pages.clear()
        pdfFile = File(e.pdf)
        pdfPages = e.pages
        pdfMonochrome = e.mode == Native.MODE_BW || e.mode == Native.MODE_SAVER || e.mode == Native.MODE_GRAY
        docName = e.name
        screen = Screen.PRINT
    }

    fun deleteRecent(e: DocEntry) {
        moveToTrash(listOf(e.id))
    }

    fun clearAllData() {
        pages.forEach { it.release() }
        pages.clear()
        pdfFile = null
        history.clearEverything()
        recents = emptyList()
        message = "History and all stored files were deleted."
    }

    private fun cleanName(n: String): String =
        n.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").removeSuffix(".pdf").trim().take(80)

    /** Renames the current document and its PDF file. */
    fun rename(newName: String) {
        val clean = cleanName(newName)
        if (clean.isBlank()) { message = "Enter a name."; return }
        val old = pdfFile
        if (old == null) { docName = clean; return }
        val nf = File(old.parentFile, "$clean.pdf")
        if (nf != old && nf.exists()) { message = "A document with that name already exists."; return }
        if (nf == old || old.renameTo(nf)) {
            docName = clean
            pdfFile = nf
            val mode = pages.firstOrNull { it.handle != 0L }?.mode ?: Native.MODE_BW
            docId = history.upsert(docId, clean, nf.absolutePath, pdfPages, mode)
            message = "Renamed to $clean.pdf"
        } else message = "Could not rename the file."
    }

    /** Renames a document from the Recent documents list. */
    fun renameRecent(e: DocEntry, newName: String) {
        val clean = cleanName(newName)
        if (clean.isBlank()) { message = "Enter a name."; return }
        val old = File(e.pdf)
        val nf = File(old.parentFile, "$clean.pdf")
        if (nf != old && nf.exists()) { message = "A document with that name already exists."; return }
        if (nf == old || !old.exists() || old.renameTo(nf)) {
            history.rename(e.id, clean, nf.absolutePath)
            if (pdfFile == old) { pdfFile = nf; docName = clean }
            refreshRecents()
        } else message = "Could not rename the file."
    }

    /** Brightness / contrast of the current page (or every page). */
    fun adjust(brightness: Int, contrast: Int, all: Boolean) {
        val targets = if (all) pages.toList() else listOfNotNull(pages.getOrNull(current))
        targets.forEach { it.brightness = brightness; it.contrast = contrast }
        relaunch {
            targets.forEachIndexed { i, p ->
                status = "Processing ${i + 1} of ${targets.size}..."
                Pipeline.run(p, modeChoice, prefs.autoCrop)
            }
        }
    }

    /** Moves the current page one place left (-1) or right (+1) and rebuilds the PDF. */
    fun movePage(delta: Int) {
        val to = current + delta
        if (busy || current !in pages.indices || to !in pages.indices) return
        val p = pages.removeAt(current)
        pages.add(to, p)
        current = to
        relaunch { }
    }

    /** Writes every processed page as a JPEG (for sharing as pictures) and returns the files. */
    fun exportImages(onReady: (List<File>) -> Unit) {
        val src = pages.filter { it.handle != 0L }
        if (src.isEmpty()) { message = "Nothing to share yet."; return }
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
            val files = src.mapIndexedNotNull { i, p ->
                Native.encode(p.handle, 1, 92, 0)?.let { b ->
                    File(dir, "${documentName()}_${i + 1}.jpg").also { it.writeBytes(b) }
                }
            }
            withContext(Dispatchers.Main) { if (files.isEmpty()) message = "Could not create the images." else onReady(files) }
        }
    }

    fun documentName(): String = docName.ifBlank { "Scan" }

    override fun onCleared() {
        pages.forEach { it.release() }
        super.onCleared()
    }
}
