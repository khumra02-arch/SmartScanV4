@file:OptIn(ExperimentalMaterial3Api::class)

package com.smartscan.print

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Built-in PDF viewer: recent documents open here, not in another app. Double-tap zooms. */
@Composable
fun ViewerScreen(vm: AppViewModel, onShare: (DocEntry) -> Unit, onOther: (DocEntry) -> Unit) {
    val e = vm.viewing
    if (e == null) {
        androidx.compose.runtime.LaunchedEffect(Unit) { vm.go(Screen.RECENTS) }
        return
    }
    val file = File(e.pdf)
    val count by produceState(0, file) { value = withContext(Dispatchers.IO) { Pipeline.pdfPageCount(file) } }
    var zoom by remember { mutableStateOf(1f) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.go(Screen.RECENTS) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text(e.name, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$count page(s)  -  double-tap to zoom", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton({ vm.editDocument(e) }) { Icon(Icons.Rounded.Edit, "Edit pages") }
            IconButton({ vm.openForPrint(e) }) { Icon(Icons.Rounded.Print, "Print") }
            IconButton({ onShare(e) }) { Icon(Icons.Rounded.Share, "Share") }
            IconButton({ onOther(e) }) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open in another app") }
        }
        if (count == 0) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
                val w = maxWidth
                Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                    LazyColumn(
                        Modifier.width(w * zoom).pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = { zoom = if (zoom > 1.2f) 1f else 2.4f })
                        },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items((0 until count).toList()) { i -> PdfPage(file, i, zoom) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfPage(file: File, index: Int, zoom: Float) {
    val bmp by produceState<Bitmap?>(null, file, zoom) {
        value = withContext(Dispatchers.IO) { Pipeline.renderPage(file, index, if (zoom > 1.2f) 2000 else 1100) }
    }
    val b = bmp
    if (b == null) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.707f).clip(RoundedCornerShape(6.dp)).background(androidx.compose.ui.graphics.Color.White), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    } else {
        Image(b.asImageBitmap(), "Page ${index + 1}", Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.FillWidth)
    }
}
