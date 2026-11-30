package com.smartscan.print

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val Panel = Color(0xFF101514)

/** Crop presets as portrait width / height. Landscape pictures use the inverse. */
private val PRESETS = listOf(
    "A4 / A5" to 0.7071f,
    "Letter" to 0.7727f,
    "ID card" to 0.6306f,
    "Receipt" to 0.4f
)

private fun toOffsets(q: FloatArray) = List(4) { Offset(q[2 * it], q[2 * it + 1]) }

private fun toFloats(q: List<Offset>): FloatArray {
    val o = FloatArray(8)
    for (i in 0 until 4) { o[2 * i] = q[i].x; o[2 * i + 1] = q[i].y }
    return o
}

private fun rotateOffsets(q: List<Offset>): List<Offset> = q.map { Offset(1f - it.y, it.x) }

/**
 * Crop editor: four draggable corners plus four edge handles, a magnifier while dragging, rotate, automatic
 * re-detection, presets, undo, reset and a perspective-corrected preview. The original image is never changed:
 * only the chosen corners are stored with the page.
 */
@Composable
fun CropScreen(vm: AppViewModel) {
    val page = vm.cropQueue.getOrNull(vm.cropIndex)
    if (page == null) {
        LaunchedEffect(Unit) { vm.cropCancel() }
        return
    }
    key(page) { CropEditor(vm, page) }
}

@Composable
private fun CropEditor(vm: AppViewModel, page: ScanPage) {
    val scope = rememberCoroutineScope()
    val startRot = remember(page) { page.rotate }
    var rot by remember(page) { mutableIntStateOf(page.rotate) }
    val initial = remember(page) { toOffsets(page.quad ?: page.suggested ?: Pipeline.fullQuad()) }
    val q = remember(page) { mutableStateListOf<Offset>().apply { addAll(initial) } }
    val history = remember(page) { mutableStateListOf<List<Offset>>() }
    var active by remember(page) { mutableIntStateOf(-1) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var note by remember(page) { mutableStateOf<String?>(null) }
    var busy by remember(page) { mutableStateOf(false) }
    var preview by remember(page) { mutableStateOf<Bitmap?>(null) }

    val base by produceState<Bitmap?>(null, page) { value = withContext(Dispatchers.IO) { Pipeline.decodeBitmap(page.original, 1600) } }
    val bmp = remember(base, rot) { base?.let { Pipeline.rotated(it, rot) } }
    val image = remember(bmp) { bmp?.asImageBitmap() }

    fun push() { history.add(q.toList()); if (history.size > 40) history.removeAt(0) }
    fun setQuad(n: List<Offset>) { for (i in 0 until 4) q[i] = n[i] }

    fun applyPreset(portraitAspect: Float) {
        val b = bmp ?: return
        val ia = b.width.toFloat() / b.height
        val a = if (ia > 1f) 1f / portraitAspect else portraitAspect
        var nw: Float
        var nh: Float
        if (a > ia) { nw = 0.94f; nh = nw * b.width / (a * b.height) } else { nh = 0.94f; nw = nh * b.height * a / b.width }
        nw = min(nw, 0.98f); nh = min(nh, 0.98f)
        val l = (1f - nw) / 2f; val t = (1f - nh) / 2f
        push()
        setQuad(listOf(Offset(l, t), Offset(l + nw, t), Offset(l + nw, t + nh), Offset(l, t + nh)))
    }

    fun rotate() {
        push()
        rot = (rot + 90) % 360
        page.rotate = rot
        setQuad(rotateOffsets(q.toList()))
        // history entries were made for the old orientation: rotate them too
        for (i in history.indices) history[i] = rotateOffsets(history[i])
    }

    fun autoDetect() {
        if (busy) return
        busy = true
        scope.launch {
            val out = FloatArray(8)
            val ok = withContext(Dispatchers.IO) {
                runCatching { Native.detectImage(page.original.readBytes(), rot, out) }.getOrDefault(false)
            }
            busy = false
            if (ok) { push(); setQuad(toOffsets(out)); note = null }
            else note = "No page edge found - drag the corners yourself"
        }
    }

    fun showPreview() {
        if (busy) return
        busy = true
        page.rotate = rot
        val qf = toFloats(q.toList())
        scope.launch {
            val b = withContext(Dispatchers.IO) { runCatching { Pipeline.previewCrop(page, qf, 1000) }.getOrNull() }
            busy = false
            if (b != null) preview = b else note = "Could not build the preview"
        }
    }

    fun cancel() { page.rotate = startRot; vm.cropCancel() }

    Column(Modifier.fillMaxSize().background(Panel)) {
        // ---- top bar
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ cancel() }) { Icon(Icons.Rounded.Close, "Discard", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text("Crop page", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                Text(
                    if (vm.cropQueue.size > 1) "${vm.cropIndex + 1} of ${vm.cropQueue.size} - drag the corners" else "Drag the corners to fit the page",
                    color = Color(0xFF9FB3AE), fontSize = 12.sp
                )
            }
            if (vm.cropFromCamera) {
                TextButton({ page.rotate = startRot; vm.cropRetake() }) {
                    Icon(Icons.Rounded.Replay, null, Modifier.size(18.dp), tint = Color(0xFF7DE8D6))
                    Spacer(Modifier.width(4.dp))
                    Text("Retake", color = Color(0xFF7DE8D6))
                }
            }
            IconButton({ if (history.isNotEmpty()) { setQuad(history.removeAt(history.size - 1)) } }, enabled = history.isNotEmpty()) {
                Icon(Icons.Rounded.Undo, "Undo", tint = if (history.isNotEmpty()) Color.White else Color(0xFF55635F))
            }
        }

        // ---- image + handles
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp).onSizeChanged { boxSize = it },
            contentAlignment = Alignment.Center
        ) {
            val b = bmp
            if (b == null || image == null) {
                CircularProgressIndicator(color = Color.White)
            } else {
                val scale = min(boxSize.width.toFloat() / b.width, boxSize.height.toFloat() / b.height)
                val dispW = b.width * scale
                val dispH = b.height * scale
                val ox = (boxSize.width - dispW) / 2f
                val oy = (boxSize.height - dispH) / 2f

                Image(image, "Page", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                Canvas(
                    Modifier.fillMaxSize().pointerInput(b, boxSize) {
                        val grab = 48.dp.toPx()
                        detectDragGestures(
                            onDragStart = { pos ->
                                var best = -1
                                var bestD = Float.MAX_VALUE
                                for (i in 0 until 4) {
                                    val c = Offset(ox + q[i].x * dispW, oy + q[i].y * dispH)
                                    val d = hypot(c.x - pos.x, c.y - pos.y)
                                    if (d < bestD) { bestD = d; best = i }
                                }
                                for (i in 0 until 4) {
                                    val j = (i + 1) % 4
                                    val c = Offset(ox + (q[i].x + q[j].x) / 2f * dispW, oy + (q[i].y + q[j].y) / 2f * dispH)
                                    val d = hypot(c.x - pos.x, c.y - pos.y)
                                    if (d < bestD - 12f) { bestD = d; best = 4 + i }
                                }
                                if (bestD <= grab * 1.6f) { active = best; push() } else active = -1
                            },
                            onDragEnd = { active = -1 },
                            onDragCancel = { active = -1 },
                            onDrag = { change, drag ->
                                change.consume()
                                val dx = drag.x / dispW
                                val dy = drag.y / dispH
                                fun mv(i: Int) { q[i] = Offset((q[i].x + dx).coerceIn(0f, 1f), (q[i].y + dy).coerceIn(0f, 1f)) }
                                if (active in 0..3) mv(active)
                                else if (active >= 4) { mv(active - 4); mv((active - 4 + 1) % 4) }
                            }
                        )
                    }
                ) {
                    val pts = q.map { Offset(ox + it.x * dispW, oy + it.y * dispH) }
                    val dim = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, size))
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1..3) lineTo(pts[i].x, pts[i].y)
                        close()
                    }
                    drawPath(dim, Color(0x99000000))
                    val outline = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1..3) lineTo(pts[i].x, pts[i].y)
                        close()
                    }
                    drawPath(outline, Color(0xFF3DD6C0), style = Stroke(width = 2.5.dp.toPx()))
                    for (i in 0 until 4) {
                        val j = (i + 1) % 4
                        val m = Offset((pts[i].x + pts[j].x) / 2f, (pts[i].y + pts[j].y) / 2f)
                        drawCircle(Color.White, 7.dp.toPx(), m)
                        drawCircle(Color(0xFF3DD6C0), 4.5.dp.toPx(), m)
                    }
                    for (i in 0 until 4) {
                        drawCircle(Color(0x553DD6C0), 18.dp.toPx(), pts[i])
                        drawCircle(Color.White, 11.dp.toPx(), pts[i], style = Stroke(width = 3.dp.toPx()))
                    }

                    // magnifier while a handle is dragged
                    if (active >= 0) {
                        val hp = if (active < 4) q[active] else {
                            val i = active - 4
                            val j = (i + 1) % 4
                            Offset((q[i].x + q[j].x) / 2f, (q[i].y + q[j].y) / 2f)
                        }
                        val side = max(80, (min(b.width, b.height) * 0.16f).roundToInt())
                        if (b.width > side && b.height > side) {
                            val cx = hp.x * b.width
                            val cy = hp.y * b.height
                            val left = (cx - side / 2f).roundToInt().coerceIn(0, b.width - side)
                            val top = (cy - side / 2f).roundToInt().coerceIn(0, b.height - side)
                            val ls = 112.dp.toPx()
                            val onLeft = hp.x * dispW + ox > size.width / 2f
                            val lx = if (onLeft) 6.dp.toPx() else size.width - ls - 6.dp.toPx()
                            val ly = 6.dp.toPx()
                            val circle = Path().apply { addOval(Rect(Offset(lx, ly), Size(ls, ls))) }
                            clipPath(circle) {
                                drawRect(Color.Black, Offset(lx, ly), Size(ls, ls))
                                drawImage(
                                    image, srcOffset = IntOffset(left, top), srcSize = IntSize(side, side),
                                    dstOffset = IntOffset(lx.roundToInt(), ly.roundToInt()), dstSize = IntSize(ls.roundToInt(), ls.roundToInt())
                                )
                            }
                            drawCircle(Color.White, ls / 2f, Offset(lx + ls / 2f, ly + ls / 2f), style = Stroke(width = 2.dp.toPx()))
                            val fx = lx + (cx - left) / side * ls
                            val fy = ly + (cy - top) / side * ls
                            drawLine(Color(0xFFFF5252), Offset(fx - 9.dp.toPx(), fy), Offset(fx + 9.dp.toPx(), fy), 1.5.dp.toPx())
                            drawLine(Color(0xFFFF5252), Offset(fx, fy - 9.dp.toPx()), Offset(fx, fy + 9.dp.toPx()), 1.5.dp.toPx())
                        }
                    }
                }
            }
            if (busy) CircularProgressIndicator(color = Color.White)
            note?.let {
                Surface(
                    shape = RoundedCornerShape(14.dp), color = Color(0xDD000000),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
                ) { Text(it, color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) }
            }
        }

        // ---- presets + tools + done
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PRESETS.forEach { (name, a) -> PresetPill(name) { applyPreset(a) } }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            CropTool(Icons.Rounded.RotateRight, "Rotate") { rotate() }
            CropTool(Icons.Rounded.AutoFixHigh, "Auto") { autoDetect() }
            CropTool(Icons.Rounded.CropFree, "Full page") { push(); setQuad(toOffsets(Pipeline.fullQuad(0.01f))) }
            CropTool(Icons.Rounded.Restore, "Reset") { push(); setQuad(initial) }
            CropTool(Icons.Rounded.Visibility, "Preview") { showPreview() }
        }
        Button(
            { vm.cropConfirm(toFloats(q.toList()), rot) },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(52.dp),
            shape = RoundedCornerShape(26.dp)
        ) {
            Icon(Icons.Rounded.Check, null, Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (vm.cropIndex < vm.cropQueue.size - 1) "Next page" else "Done",
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
            )
        }
    }

    preview?.let { pb ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Straightened page") },
            text = {
                Image(pb.asImageBitmap(), "Preview", Modifier.fillMaxWidth().height(380.dp), contentScale = ContentScale.Fit)
            },
            confirmButton = { TextButton({ preview = null }) { Text("Back to crop") } }
        )
    }
}

@Composable
private fun PresetPill(label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(18.dp), color = Color(0xFF22302D)) {
        Text(label, color = Color(0xFFE3ECE9), fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
    }
}

@Composable
private fun CropTool(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(24.dp))
        Text(label, color = Color(0xFFB8C7C3), fontSize = 11.sp, maxLines = 1)
    }
}
