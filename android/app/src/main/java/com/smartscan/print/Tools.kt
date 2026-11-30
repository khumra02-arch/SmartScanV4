@file:OptIn(ExperimentalMaterial3Api::class)

package com.smartscan.print

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallSplit
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private class ToolDef(val id: String, val icon: ImageVector, val title: String, val sub: String, val multi: Boolean = false)

private val TOOLS = listOf(
    ToolDef("merge", Icons.Rounded.MergeType, "Merge PDFs", "Combine several files", true),
    ToolDef("split", Icons.Rounded.CallSplit, "Split PDF", "One file per page range"),
    ToolDef("extract", Icons.Rounded.ContentCut, "Extract pages", "Keep only some pages"),
    ToolDef("delete", Icons.Rounded.Delete, "Delete pages", "Remove pages from a PDF"),
    ToolDef("rotate", Icons.Rounded.RotateRight, "Rotate pages", "Turn pages 90 / 180 / 270"),
    ToolDef("compress", Icons.Rounded.Compress, "Compress", "Smaller file size"),
    ToolDef("protect", Icons.Rounded.Lock, "Protect with password", "Encrypt a PDF (AES)"),
    ToolDef("numbers", Icons.Rounded.FormatListNumbered, "Page numbers", "Add 1 / N to every page"),
    ToolDef("watermark", Icons.Rounded.WaterDrop, "Watermark", "Text across every page"),
    ToolDef("images", Icons.Rounded.PhotoLibrary, "Images to PDF", "Pick pictures, make a PDF"),
    ToolDef("toimages", Icons.Rounded.Image, "PDF to images", "Export pages as pictures"),
    ToolDef("ocr", Icons.Rounded.TextFields, "Extract text", "Offline OCR of any PDF"),
    ToolDef("info", Icons.Rounded.Info, "File information", "Pages, size, date")
)

/** PDF tools. Everything runs on the phone. Output PDFs are added to Documents. */
@Composable
fun ToolsScreen(vm: AppViewModel, onPickImages: () -> Unit, onShareImages: (List<File>) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var op by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var ranges by remember { mutableStateOf("") }
    var qIdx by remember { mutableIntStateOf(1) }
    var rotIdx by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("CONFIDENTIAL") }
    var info by remember { mutableStateOf<String?>(null) }

    fun picked(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val copies = withContext(Dispatchers.IO) { uris.mapNotNull { PdfTools.copyToCache(ctx, it) } }
            if (copies.isEmpty()) { vm.message = "Could not read the file."; return@launch }
            files = copies
        }
    }
    val pickOne = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked(listOfNotNull(it)) }
    val pickMany = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }

    fun start(t: ToolDef) {
        op = t.id
        files = emptyList()
        ranges = ""
        if (t.id == "protect") text = ""
        if (t.id == "images") { onPickImages(); return }
        if (t.multi) pickMany.launch(arrayOf("application/pdf")) else pickOne.launch(arrayOf("application/pdf"))
    }

    fun run() {
        val f = files
        val o = op
        val q = PdfTools.QUALITIES[qIdx]
        val high = PdfTools.QUALITIES[2]
        val prefs = vm.prefsForTools()
        val app = vm.appContext()
        val rotDeg = intArrayOf(90, 180, 270)[rotIdx]
        val rg = ranges
        val wm = text
        files = emptyList()
        op = ""
        val title = TOOLS.first { it.id == o }.title
        when (o) {
            "info" -> { info = f.joinToString("\n\n") { PdfTools.info(app, it) } }
            "ocr" -> vm.runOcr(f[0], -1, f[0].nameWithoutExtension)
            else -> vm.runTool(title) {
                val src = f[0]
                val count = Pipeline.pdfPageCount(src)
                val base = src.nameWithoutExtension.ifBlank { "Document" }
                fun save(srcs: List<PdfTools.Src>, name: String, qq: PdfTools.Quality, stamp: ((android.graphics.Bitmap, Int, Int) -> Unit)? = null): Int {
                    val out = PdfTools.uniqueFile(app, name)
                    val n = PdfTools.build(app, prefs, srcs, qq, out, stamp) { i, t -> vm.showToolStatus("$title: page $i of $t") }
                    if (n > 0) vm.registerPdf(out, n) else out.delete()
                    return n
                }
                fun tooMany(n: Int) = "Too many pages ($n). This tool handles up to ${PdfTools.MAX_PAGES} pages at a time."
                when (o) {
                    "merge" -> {
                        val srcs = f.flatMap { PdfTools.allPages(it) }
                        if (srcs.size > PdfTools.MAX_PAGES) return@runTool tooMany(srcs.size)
                        val n = save(srcs, "Merged", q)
                        if (n == 0) "Could not merge these files." else "Merged $n pages. Find it in Documents."
                    }
                    "split" -> {
                        val groups = PdfTools.parseRanges(rg, count) ?: return@runTool "Enter page ranges like 1-3,5 (this file has $count pages)."
                        var made = 0
                        groups.forEachIndexed { gi, g -> if (save(g.map { PdfTools.Src(src, it) }, "Part ${gi + 1}", high) > 0) made++ }
                        "Created $made file(s) in Documents."
                    }
                    "extract" -> {
                        val groups = PdfTools.parseRanges(rg, count) ?: return@runTool "Enter page ranges like 1-3,5 (this file has $count pages)."
                        val idx = groups.flatten().distinct()
                        if (idx.size > PdfTools.MAX_PAGES) return@runTool tooMany(idx.size)
                        val n = save(idx.map { PdfTools.Src(src, it) }, "Extract", high)
                        if (n == 0) "Nothing extracted." else "Extracted $n pages."
                    }
                    "delete" -> {
                        val groups = PdfTools.parseRanges(rg, count) ?: return@runTool "Enter the pages to delete like 2,4-5 (this file has $count pages)."
                        val drop = groups.flatten().toSet()
                        val keep = (0 until count).filter { it !in drop }
                        if (keep.isEmpty()) return@runTool "That would delete every page."
                        if (keep.size > PdfTools.MAX_PAGES) return@runTool tooMany(keep.size)
                        val n = save(keep.map { PdfTools.Src(src, it) }, "Edited", high)
                        if (n == 0) "Failed." else "Deleted ${drop.size} page(s); new file has $n."
                    }
                    "rotate" -> {
                        val groups = PdfTools.parseRanges(rg, count) ?: return@runTool "Enter the pages to rotate like 1,3-4 (this file has $count pages)."
                        val turn = groups.flatten().toSet()
                        if (count > PdfTools.MAX_PAGES) return@runTool tooMany(count)
                        val n = save((0 until count).map { PdfTools.Src(src, it, if (it in turn) rotDeg else 0) }, "Rotated", high)
                        if (n == 0) "Failed." else "Rotated ${turn.size} page(s)."
                    }
                    "compress" -> {
                        if (count > PdfTools.MAX_PAGES) return@runTool tooMany(count)
                        val out = PdfTools.uniqueFile(app, "$base compressed")
                        val n = PdfTools.build(app, prefs, PdfTools.allPages(src), q, out) { i, t -> vm.showToolStatus("Compressing page $i of $t") }
                        if (n == 0) { out.delete(); "Could not compress." }
                        else if (out.length() >= src.length()) { out.delete(); "This PDF is already small (${src.length() / 1024} KB); compressing would not help." }
                        else { vm.registerPdf(out, n); "${src.length() / 1024} KB -> ${out.length() / 1024} KB. Saved as a new document." }
                    }
                    "protect" -> {
                        if (wm.length < 4) return@runTool "Use a password of at least 4 characters."
                        val out = PdfTools.uniqueFile(app, "$base protected")
                        val ok = runCatching {
                            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
                            com.tom_roush.pdfbox.pdmodel.PDDocument.load(src).use { d ->
                                val pol = com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                                    wm, wm, com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission())
                                pol.encryptionKeyLength = 128
                                pol.isPreferAES = true
                                d.protect(pol)
                                d.save(out)
                            }
                        }.isSuccess
                        if (!ok) { out.delete(); "Could not protect this file (it may already be encrypted)." }
                        else { vm.registerPdf(out, count); "Protected copy saved in Documents. Open it with any PDF viewer and enter the password. Keep the password: it cannot be recovered." }
                    }
                    "numbers" -> {
                        if (count > PdfTools.MAX_PAGES) return@runTool tooMany(count)
                        val n = save(PdfTools.allPages(src), "$base numbered", high, PdfTools.pageNumberStamp())
                        if (n == 0) "Failed." else "Page numbers added."
                    }
                    "watermark" -> {
                        if (count > PdfTools.MAX_PAGES) return@runTool tooMany(count)
                        val n = save(PdfTools.allPages(src), "$base watermarked", high, PdfTools.watermarkStamp(wm.ifBlank { "COPY" }))
                        if (n == 0) "Failed." else "Watermark added."
                    }
                    "toimages" -> {
                        val imgs = PdfTools.toImages(app, src)
                        if (imgs.isEmpty()) return@runTool "Could not export the pages."
                        Handler(Looper.getMainLooper()).post { onShareImages(imgs) }
                        "${imgs.size} picture(s) ready."
                    }
                    else -> "Unknown tool."
                }
            }
        }
    }

    val busy = vm.toolStatus
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("PDF tools", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Everything happens on your phone. Results are added to Documents.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (busy != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(busy, fontSize = 13.sp)
        }
        TOOLS.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { t -> ToolCard(t, busy == null, Modifier.weight(1f)) { start(t) } }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Password protection uses the open-source PdfBox library (Apache-2.0) on your phone. The in-app viewer cannot open protected files: use another PDF viewer. " +
                        "Tools rebuild pages as pictures, so selectable text from the original PDF is not kept (scans have none).",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (op.isNotEmpty() && files.isNotEmpty()) {
        val def = TOOLS.first { it.id == op }
        val pageCount = remember(files) { Pipeline.pdfPageCount(files[0]) }
        AlertDialog(
            onDismissRequest = { op = ""; files = emptyList() },
            title = { Text(def.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (files.size > 1) "${files.size} files selected" else "$pageCount page(s) in the file", fontSize = 13.sp)
                    if (op in listOf("split", "extract", "delete", "rotate")) {
                        OutlinedTextField(ranges, { ranges = it.filter { c -> c.isDigit() || c == ',' || c == '-' || c == ' ' } }, singleLine = true,
                            label = { Text(if (op == "split") "Ranges, e.g. 1-3,4-6" else "Pages, e.g. 1,3-5") })
                    }
                    if (op == "rotate") ChipRow(listOf("90 right", "180", "270 (90 left)"), rotIdx) { rotIdx = it }
                    if (op == "watermark") OutlinedTextField(text, { text = it.take(24) }, singleLine = true, label = { Text("Watermark text") })
                    if (op == "protect") OutlinedTextField(text, { text = it.take(32) }, singleLine = true, label = { Text("Password (min 4)") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                    if (op == "compress" || op == "merge") {
                        Text("Quality", fontSize = 13.sp)
                        ChipRow(PdfTools.QUALITIES.map { it.label }, qIdx) { qIdx = it }
                    }
                }
            },
            confirmButton = { TextButton({ run() }) { Text(if (op == "info") "Show" else "Start") } },
            dismissButton = { TextButton({ op = ""; files = emptyList() }) { Text("Cancel") } }
        )
    }
    info?.let { t ->
        AlertDialog(onDismissRequest = { info = null }, title = { Text("File information") }, text = { Text(t) },
            confirmButton = { TextButton({ info = null }) { Text("OK") } })
    }
}

@Composable
private fun ToolCard(t: ToolDef, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp, modifier = modifier) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                Icon(t.icon, null, tint = MaterialTheme.colorScheme.primary)
            }
            Text(t.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1)
            Text(t.sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}
