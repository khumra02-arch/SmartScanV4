@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.smartscan.print

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.DateFormat
import java.util.Date

private val SORTS = listOf("Newest", "Name", "Pages", "Size")

/**
 * Document library: search (name and recognised text), folders, favourites, grid / list, sorting, bulk select
 * (move, share, delete) and the "Recently deleted" bin (30 days).
 */
@Composable
fun DocumentsScreen(vm: AppViewModel, onView: (DocEntry) -> Unit, onShare: (DocEntry) -> Unit) {
    LaunchedEffect(Unit) { vm.refreshRecents() }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") } // all, fav, bin, or "f:<folder>"
    var grid by remember { mutableStateOf(true) }
    var sort by remember { mutableIntStateOf(0) }
    var sortMenu by remember { mutableStateOf(false) }
    // selection lives in the ViewModel: it survives grid/list switches, folder changes and screen rotation
    val selecting = vm.selecting
    val selected = vm.selection
    var shareMenu by remember { mutableStateOf(false) }
    var favMenu by remember { mutableStateOf(false) }
    val exportPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) vm.exportSelected(uri) }
    // forget documents that no longer exist (deleted / moved to the bin elsewhere)
    LaunchedEffect(vm.recents) { val ids = vm.recents.map { it.id }.toSet(); vm.selection.removeAll { it !in ids } }
    var renameTarget by remember { mutableStateOf<DocEntry?>(null) }
    var renameText by remember { mutableStateOf("") }
    var moveTargets by remember { mutableStateOf<List<Long>?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var folderText by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<List<Long>?>(null) }
    var folderMenu by remember { mutableStateOf<String?>(null) }
    var renameFolderOld by remember { mutableStateOf<String?>(null) }

    val inBin = filter == "bin"
    val q = query.trim()
    val base = if (inBin) vm.trash else vm.recents
    var shown = base.filter {
        val inScope = when {
            filter == "fav" -> it.fav
            filter.startsWith("f:") -> it.folder == filter.removePrefix("f:")
            else -> true
        }
        inScope && (q.isEmpty() || it.name.contains(q, true) || it.ocr.contains(q, true))
    }
    shown = when (sort) {
        1 -> shown.sortedBy { it.name.lowercase() }
        2 -> shown.sortedByDescending { it.pages }
        3 -> shown.sortedByDescending { File(it.pdf).length() }
        else -> shown.sortedByDescending { it.created }
    }
    fun toggle(e: DocEntry) { if (e.id in selected) selected.remove(e.id) else selected.add(e.id) }
    fun endSelect() { vm.endSelection() }
    val allShownSelected = shown.isNotEmpty() && shown.all { it.id in selected }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (selecting) "${selected.size} selected" else "Documents", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (selecting) {
                TextButton({ if (allShownSelected) vm.deselect(shown.map { it.id }) else vm.selectAll(shown.map { it.id }) }) {
                    Text(if (allShownSelected) "Deselect all" else "Select all")
                }
                TextButton({ selected.clear() }, enabled = selected.isNotEmpty()) { Text("Clear") }
                IconButton({ endSelect() }) { Icon(Icons.Rounded.Close, "Cancel selection") }
            } else if (!inBin) {
                IconButton({ vm.selecting = true }) { Icon(Icons.Rounded.CheckCircle, "Select") }
            }
            Box {
                IconButton({ sortMenu = true }) { Icon(Icons.Rounded.SwapVert, "Sort") }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    SORTS.forEachIndexed { i, n -> DropdownMenuItem({ Text(if (i == sort) "$n  (current)" else n) }, { sort = i; sortMenu = false }) }
                }
            }
            IconButton({ grid = !grid }) { Icon(if (grid) Icons.Rounded.ViewAgenda else Icons.Rounded.GridView, "View") }
        }
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(28.dp),
            placeholder = { Text("Search names and recognised text") }, leadingIcon = { Icon(Icons.Rounded.Search, null) }
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(filter == "all", { filter = "all" }, { Text("All") })
            FilterChip(filter == "fav", { filter = "fav" }, { Text("Favourites") }, leadingIcon = { Icon(Icons.Rounded.Star, null, Modifier.size(16.dp)) })
            vm.folders.forEach { f ->
                Box {
                    FilterChip(filter == "f:$f", { if (filter == "f:$f") folderMenu = f else filter = "f:$f" }, { Text(f) }, leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(16.dp)) })
                    DropdownMenu(folderMenu == f, { folderMenu = null }) {
                        DropdownMenuItem({ Text("Rename folder") }, { folderMenu = null; folderText = f; renameFolderOld = f })
                        DropdownMenuItem({ Text("Delete folder (keeps documents)") }, { folderMenu = null; vm.deleteFolder(f); if (filter == "f:$f") filter = "all" })
                    }
                }
            }
            FilterChip(false, { folderText = ""; newFolder = true }, { Text("New folder") }, leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(16.dp)) })
            FilterChip(inBin, { filter = "bin" }, { Text("Recently deleted") }, leadingIcon = { Icon(Icons.Rounded.Delete, null, Modifier.size(16.dp)) })
        }
        if (vm.folders.isNotEmpty()) Muted("Tip: tap an open folder again to rename or delete it.", 11)
        if (inBin) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Muted("Deleted documents are removed automatically after 30 days.", 12, Modifier.weight(1f))
                if (vm.trash.isNotEmpty()) TextButton({ vm.emptyTrash() }) { Text("Empty") }
            }
        }
        if (shown.isEmpty()) EmptyState(if (inBin) "The bin is empty." else if (base.isEmpty()) "No documents yet.\nScanned PDFs appear here." else "Nothing matches.")

        @Composable
        fun menuFor(e: DocEntry, exists: Boolean) {
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    if (inBin) {
                        DropdownMenuItem({ Text("Restore") }, { menu = false; vm.restoreFromTrash(e) }, leadingIcon = { Icon(Icons.Rounded.Restore, null) })
                        DropdownMenuItem({ Text("Delete forever") }, { menu = false; vm.deleteForever(e) }, leadingIcon = { Icon(Icons.Rounded.DeleteForever, null) })
                    } else {
                        DropdownMenuItem({ Text(if (e.fav) "Remove favourite" else "Add to favourites") }, { menu = false; vm.setFavorite(e, !e.fav) },
                            leadingIcon = { Icon(if (e.fav) Icons.Rounded.StarBorder else Icons.Rounded.Star, null) })
                        DropdownMenuItem({ Text("Edit / retake pages") }, { menu = false; vm.editDocument(e) }, enabled = exists, leadingIcon = { Icon(Icons.Rounded.Crop, null) })
                        DropdownMenuItem({ Text("Extract text") }, { menu = false; vm.runOcr(File(e.pdf), e.id, e.name) }, enabled = exists, leadingIcon = { Icon(Icons.Rounded.TextFields, null) })
                        DropdownMenuItem({ Text("Move to folder") }, { menu = false; moveTargets = listOf(e.id) }, leadingIcon = { Icon(Icons.Rounded.Folder, null) })
                        DropdownMenuItem({ Text("Print") }, { menu = false; vm.openForPrint(e) }, enabled = exists, leadingIcon = { Icon(Icons.Rounded.Print, null) })
                        DropdownMenuItem({ Text("Share") }, { menu = false; onShare(e) }, enabled = exists, leadingIcon = { Icon(Icons.Rounded.Share, null) })
                        DropdownMenuItem({ Text("Rename") }, { menu = false; renameText = e.name; renameTarget = e }, enabled = exists, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                        DropdownMenuItem({ Text("Duplicate") }, { menu = false; vm.duplicate(e) }, enabled = exists, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) })
                        DropdownMenuItem({ Text("Delete") }, { menu = false; confirmDelete = listOf(e.id) }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                    }
                }
            }
        }

        val bottomPad = if (selecting) 72.dp else 0.dp
        if (grid) {
            LazyVerticalGrid(
                GridCells.Adaptive(160.dp), Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                gridItems(shown, key = { it.id }) { e ->
                    val exists = File(e.pdf).exists()
                    val on = e.id in selected
                    Surface(
                        modifier = Modifier.combinedClickable(onClick = { if (selecting) toggle(e) else if (exists && !inBin) onView(e) }, onLongClick = { if (!inBin) { vm.selecting = true; if (e.id !in selected) selected.add(e.id) } }), shape = RoundedCornerShape(16.dp), shadowElevation = 2.dp,
                        color = MaterialTheme.colorScheme.surface, border = if (on) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null
                    ) {
                        Column {
                            Box {
                                DocThumb(e, Modifier.fillMaxWidth().aspectRatio(0.78f))
                                if (e.fav) Icon(Icons.Rounded.Star, "Favourite", tint = Color(0xFFFFB300), modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(20.dp))
                                if (selecting) Icon(
                                    if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, if (on) "Selected" else "Not selected",
                                    tint = if (on) MaterialTheme.colorScheme.primary else Color.White,
                                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp)
                                )
                            }
                            Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(e.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Muted("${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.created))} - ${e.pages} p", 11)
                                }
                                if (!selecting) menuFor(e, exists)
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(bottomPad + 8.dp)) }
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.id }) { e ->
                    val exists = File(e.pdf).exists()
                    val on = e.id in selected
                    Surface(
                        modifier = Modifier.combinedClickable(onClick = { if (selecting) toggle(e) else if (exists && !inBin) onView(e) }, onLongClick = { if (!inBin) { vm.selecting = true; if (e.id !in selected) selected.add(e.id) } }), shape = RoundedCornerShape(14.dp), shadowElevation = 1.dp,
                        color = MaterialTheme.colorScheme.surface, border = if (on) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null
                    ) {
                        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            DocThumb(e, Modifier.size(width = 52.dp, height = 68.dp).clip(RoundedCornerShape(8.dp)))
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (e.fav) Icon(Icons.Rounded.Star, null, tint = Color(0xFFFFB300), modifier = Modifier.size(16.dp))
                                    Text(e.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Muted("${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.created))} - ${e.pages} page(s) - ${File(e.pdf).length() / 1024} KB" +
                                    (if (e.folder.isNotEmpty()) " - ${e.folder}" else ""), 12)
                            }
                            if (selecting) Icon(
                                if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, if (on) "Selected" else "Not selected",
                                tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, modifier = Modifier.size(28.dp)
                            )
                            else menuFor(e, exists)
                        }
                    }
                }
                item { Spacer(Modifier.height(bottomPad + 8.dp)) }
            }
        }

        if (selecting) {
            val has = selected.isNotEmpty()
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer, shadowElevation = 6.dp, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Box {
                        BulkBtn(Icons.Rounded.Share, "Share", has) { shareMenu = true }
                        DropdownMenu(shareMenu, { shareMenu = false }) {
                            DropdownMenuItem({ Text("Share ${selected.size} PDF file(s)") }, { shareMenu = false; vm.shareSelectedPdfs() })
                            DropdownMenuItem({ Text("Share as pictures (JPEG)") }, { shareMenu = false; vm.shareSelectedImages() })
                        }
                    }
                    BulkBtn(Icons.Rounded.Folder, "Move", has) { moveTargets = selected.toList() }
                    BulkBtn(Icons.Rounded.ContentCopy, "Copy", has) { vm.copySelected() }
                    Box {
                        BulkBtn(Icons.Rounded.Star, "Favourite", has) { favMenu = true }
                        DropdownMenu(favMenu, { favMenu = false }) {
                            DropdownMenuItem({ Text("Add to favourites") }, { favMenu = false; vm.favoriteSelected(true) })
                            DropdownMenuItem({ Text("Remove from favourites") }, { favMenu = false; vm.favoriteSelected(false) })
                        }
                    }
                    BulkBtn(Icons.Rounded.MergeType, "Merge", selected.size >= 2) { vm.mergeSelected(false) }
                    BulkBtn(Icons.Rounded.Compress, "Compress", has) { vm.compressSelected() }
                    BulkBtn(Icons.Rounded.Print, "Print", has) { vm.printSelected() }
                    BulkBtn(Icons.Rounded.Download, "Export", has) { exportPick.launch(null) }
                    BulkBtn(Icons.Rounded.Delete, "Delete", has) { confirmDelete = selected.toList() }
                }
            }
        }
    }

    renameTarget?.let { t ->
        AlertDialog(
            onDismissRequest = { renameTarget = null }, title = { Text("Rename PDF") },
            text = { OutlinedTextField(renameText, { renameText = it }, singleLine = true, label = { Text("File name") }) },
            confirmButton = { TextButton({ vm.renameRecent(t, renameText); renameTarget = null }) { Text("Save") } },
            dismissButton = { TextButton({ renameTarget = null }) { Text("Cancel") } }
        )
    }
    confirmDelete?.let { ids ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null }, title = { Text("Delete ${ids.size} document(s)?") },
            text = { Text("They move to Recently deleted and can be restored for 30 days.") },
            confirmButton = { TextButton({ vm.moveToTrash(ids); confirmDelete = null; endSelect() }) { Text("Delete") } },
            dismissButton = { TextButton({ confirmDelete = null }) { Text("Cancel") } }
        )
    }
    moveTargets?.let { ids ->
        AlertDialog(
            onDismissRequest = { moveTargets = null }, title = { Text("Move to folder") },
            text = {
                Column {
                    TextButton({ vm.moveTo(ids, ""); moveTargets = null; endSelect() }) { Text("No folder (main list)") }
                    vm.folders.forEach { f -> TextButton({ vm.moveTo(ids, f); moveTargets = null; endSelect() }) { Text(f) } }
                    if (vm.folders.isEmpty()) Muted("Create a folder first with \"New folder\".", 12)
                }
            },
            confirmButton = { TextButton({ moveTargets = null }) { Text("Cancel") } }
        )
    }
    if (newFolder) {
        AlertDialog(
            onDismissRequest = { newFolder = false }, title = { Text("New folder") },
            text = { OutlinedTextField(folderText, { folderText = it }, singleLine = true, label = { Text("Folder name") }) },
            confirmButton = { TextButton({ vm.createFolder(folderText); newFolder = false }) { Text("Create") } },
            dismissButton = { TextButton({ newFolder = false }) { Text("Cancel") } }
        )
    }
    renameFolderOld?.let { old ->
        AlertDialog(
            onDismissRequest = { renameFolderOld = null }, title = { Text("Rename folder") },
            text = { OutlinedTextField(folderText, { folderText = it }, singleLine = true, label = { Text("Folder name") }) },
            confirmButton = { TextButton({ vm.renameFolder(old, folderText); if (filter == "f:$old") filter = "f:${folderText.trim()}"; renameFolderOld = null }) { Text("Save") } },
            dismissButton = { TextButton({ renameFolderOld = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun BulkBtn(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val c = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.35f)
        Icon(icon, label, tint = c, modifier = Modifier.size(24.dp))
        Text(label, color = c, fontSize = 11.sp, maxLines = 1)
    }
}
