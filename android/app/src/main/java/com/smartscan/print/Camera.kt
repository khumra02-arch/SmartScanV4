package com.smartscan.print

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private tailrec fun Context.componentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.componentActivity()
    else -> null
}

/** Frame-to-frame bookkeeping for auto capture. Only touched from the analysis thread. */
private class LiveTracker {
    var last: FloatArray? = null
    var stableSince = 0L
    var lostSince = 0L
    var armed = true
    var shotQuad: FloatArray? = null

    fun shift(a: FloatArray, b: FloatArray): Float {
        var m = 0f
        for (i in 0 until 8) m = max(m, abs(a[i] - b[i]))
        return m
    }
}

private fun quadArea(q: FloatArray): Float {
    var s = 0f
    for (i in 0 until 4) {
        val j = (i + 1) % 4
        s += q[2 * i] * q[2 * j + 1] - q[2 * j] * q[2 * i + 1]
    }
    return abs(s) / 2f
}

/**
 * In-app scanner camera (CameraX). The page outline is found live (native detector on the preview frames),
 * drawn over the preview, and the camera shoots by itself once the page has been steady for the chosen time.
 * Tap to focus, pinch to zoom, exposure slider, timer, torch, blur and low-light warnings.
 * Every shot can be discarded or retaken; Done sends them to the crop editor.
 */
@Composable
fun CameraScreen(vm: AppViewModel, onDone: (List<Uri>) -> Unit, onCancel: () -> Unit, onGallery: () -> Unit) {
    val ctx = LocalContext.current
    val owner = remember { ctx.componentActivity() }
    val haptic = LocalHapticFeedback.current
    val prefs = vm.prefs
    val shots = remember { mutableStateListOf<File>() }
    var torch by remember { mutableStateOf(false) }
    var capturing by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var autoOn by remember { mutableStateOf(prefs.autoCapture) }
    var timerSec by remember { mutableIntStateOf(prefs.timerSec) }
    var countdown by remember { mutableIntStateOf(0) }
    var liveQuad by remember { mutableStateOf<FloatArray?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var frameAspect by remember { mutableFloatStateOf(0.75f) }
    var warning by remember { mutableStateOf<String?>(null) }
    var focusAt by remember { mutableStateOf<Offset?>(null) }
    var showExposure by remember { mutableStateOf(false) }
    var exposure by remember { mutableFloatStateOf(0f) }
    var lastShot by remember { mutableStateOf<File?>(null) }

    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .build()
    }
    val analysis = remember {
        ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
    }
    val exec = remember { Executors.newSingleThreadExecutor() }
    val main = remember { Handler(Looper.getMainLooper()) }
    val tracker = remember { LiveTracker() }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    val stableMs = prefs.autoCaptureMs

    fun take() {
        if (capturing) return
        capturing = true
        flash = true
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        val f = File(dir, "shot_${System.currentTimeMillis()}.jpg")
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(f).build(),
            ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    shots += f
                    lastShot = f
                    capturing = false
                }
                override fun onError(exception: ImageCaptureException) {
                    capturing = false
                    vm.message = "Could not take the photo. Try again."
                }
            }
        )
    }
    val shoot = rememberUpdatedState<() -> Unit>({ take() })

    fun shutter() {
        if (capturing) return
        if (countdown > 0) { countdown = 0; return }
        if (timerSec > 0) countdown = timerSec else take()
    }

    DisposableEffect(owner) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3).build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                analysis.setAnalyzer(exec) { image ->
                    try {
                        val plane = image.planes[0]
                        val buf = plane.buffer
                        buf.rewind()
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        val out = FloatArray(11)
                        val found = Native.detectGray(bytes, image.width, image.height, plane.rowStride, image.imageInfo.rotationDegrees, out)
                        val now = System.currentTimeMillis()
                        if (out[10] > 0.2f) frameAspect = out[10]
                        warning = when {
                            out[9] in 1f..55f -> "Too dark - turn on the light"
                            out[8] in 0.1f..45f -> "Blurry - hold the phone steady"
                            else -> null
                        }
                        if (found) {
                            val q = out.copyOfRange(0, 8)
                            val prev = tracker.last
                            tracker.lostSince = 0L
                            val moved = if (prev == null) 1f else tracker.shift(prev, q)
                            if (prev == null || moved > 0.035f) tracker.stableSince = now
                            // light smoothing so the outline does not jitter
                            val shown = if (prev != null && moved < 0.12f) FloatArray(8) { prev[it] * 0.5f + q[it] * 0.5f } else q
                            tracker.last = shown
                            liveQuad = shown
                            val held = now - tracker.stableSince
                            progress = (held.toFloat() / stableMs).coerceIn(0f, 1f)
                            val shot = tracker.shotQuad
                            if (!tracker.armed && shot != null && tracker.shift(shot, q) > 0.12f) tracker.armed = true
                            if (autoOn && tracker.armed && progress >= 1f && out[8] >= 45f && quadArea(q) > 0.2f && !capturing && countdown == 0) {
                                tracker.armed = false
                                tracker.shotQuad = q
                                progress = 0f
                                main.post { shoot.value() }
                            }
                        } else {
                            if (tracker.lostSince == 0L) tracker.lostSince = now
                            if (now - tracker.lostSince > 700) {
                                tracker.last = null
                                tracker.stableSince = 0L
                                tracker.armed = true
                                liveQuad = null
                                progress = 0f
                            }
                        }
                    } catch (e: Throwable) {
                        // a bad frame is simply skipped
                    } finally {
                        image.close()
                    }
                }
                provider.unbindAll()
                if (owner != null) {
                    val sel = CameraSelector.DEFAULT_BACK_CAMERA
                    camera = try {
                        provider.bindToLifecycle(owner, sel, preview, capture, analysis)
                    } catch (e: Exception) {
                        // very old camera hardware: no live outline, manual capture still works
                        vm.message = "Live page detection is not supported on this phone's camera."
                        provider.unbindAll()
                        provider.bindToLifecycle(owner, sel, preview, capture)
                    }
                }
            } catch (e: Exception) {
                vm.message = "Camera error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            runCatching { analysis.clearAnalyzer() }
            runCatching { future.get().unbindAll() }
            exec.shutdown()
        }
    }
    LaunchedEffect(torch, camera) { camera?.cameraControl?.enableTorch(torch) }
    LaunchedEffect(flash) { if (flash) { delay(130); flash = false } }
    LaunchedEffect(focusAt) { if (focusAt != null) { delay(900); focusAt = null } }
    LaunchedEffect(lastShot) { if (lastShot != null) { delay(3500); lastShot = null } }
    LaunchedEffect(countdown) {
        if (countdown > 0) {
            delay(1000)
            if (countdown == 1) { countdown = 0; take() } else countdown -= 1
        }
    }

    val teal = MaterialTheme.colorScheme.primary
    val ready = Color(0xFF43D17A)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // ---- preview + live outline + gestures
        Box(Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(frameAspect)) {
            AndroidView({ previewView }, Modifier.fillMaxSize())
            Canvas(
                Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { off ->
                            val cam = camera ?: return@detectTapGestures
                            val pt = previewView.meteringPointFactory.createPoint(off.x, off.y)
                            cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
                            focusAt = off
                        }
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            val cam = camera ?: return@detectTransformGestures
                            val zs = cam.cameraInfo.zoomState.value ?: return@detectTransformGestures
                            cam.cameraControl.setZoomRatio((zs.zoomRatio * zoom).coerceIn(zs.minZoomRatio, zs.maxZoomRatio))
                        }
                    }
            ) {
                val q = liveQuad
                if (q != null) {
                    val pts = (0 until 4).map { Offset(q[2 * it] * size.width, q[2 * it + 1] * size.height) }
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1..3) lineTo(pts[i].x, pts[i].y)
                        close()
                    }
                    val col = if (progress > 0.6f) ready else teal
                    drawPath(path, col.copy(alpha = 0.18f + 0.15f * progress))
                    drawPath(path, col, style = Stroke(width = 3.dp.toPx()))
                    pts.forEach {
                        drawCircle(Color.White, 9.dp.toPx(), it)
                        drawCircle(col, 6.dp.toPx(), it)
                    }
                }
                focusAt?.let {
                    drawCircle(Color.White, 34.dp.toPx(), it, style = Stroke(width = 2.dp.toPx()))
                }
            }
            if (flash) Box(Modifier.fillMaxSize().background(Color(0xCCFFFFFF)))
            if (countdown > 0) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("$countdown", color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // ---- top bar
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
        ) {
            RoundBtn(Icons.Rounded.Close, "Close") { onCancel() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill(Icons.Rounded.AutoAwesome, if (autoOn) "Auto" else "Manual", autoOn) { autoOn = !autoOn; prefs.autoCapture = autoOn }
                Pill(Icons.Rounded.Timer, if (timerSec == 0) "Timer" else "${timerSec}s", timerSec > 0) {
                    timerSec = when (timerSec) { 0 -> 3; 3 -> 10; else -> 0 }
                    prefs.timerSec = timerSec
                }
                if (camera?.cameraInfo?.exposureState?.isExposureCompensationSupported == true) {
                    Pill(Icons.Rounded.WbSunny, "Light", showExposure) { showExposure = !showExposure }
                }
            }
            RoundBtn(if (torch) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff, "Light", if (torch) Color(0xFFFFD54F) else Color.White) { torch = !torch }
        }

        // ---- hint / warning
        val hint = warning
            ?: when {
                liveQuad == null -> "Looking for the page - fill the frame, tap to focus"
                autoOn && progress > 0f -> "Hold still - capturing automatically"
                autoOn -> "Page found - hold steady"
                else -> "Page found - tap the shutter"
            }
        Column(
            Modifier.align(Alignment.TopCenter).padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(shape = RoundedCornerShape(20.dp), color = if (warning != null) Color(0xDDB3261E) else Color(0x99000000)) {
                Text(hint, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
            }
            if (autoOn && progress > 0f) {
                Spacer(Modifier.height(6.dp))
                Box(Modifier.width(140.dp).height(4.dp).clip(CircleShape).background(Color(0x55FFFFFF))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0.02f, 1f)).height(4.dp).background(ready))
                }
            }
        }

        // ---- exposure slider
        val exp = camera?.cameraInfo?.exposureState
        if (showExposure && exp != null && exp.isExposureCompensationSupported) {
            val lo = exp.exposureCompensationRange.lower.toFloat()
            val hi = exp.exposureCompensationRange.upper.toFloat()
            Surface(
                shape = RoundedCornerShape(16.dp), color = Color(0x99000000),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 190.dp, start = 40.dp, end = 40.dp)
            ) {
                Slider(
                    value = exposure.coerceIn(lo, hi),
                    onValueChange = { exposure = it; camera?.cameraControl?.setExposureCompensationIndex(it.roundToInt()) },
                    valueRange = lo..hi, modifier = Modifier.padding(horizontal = 14.dp)
                )
            }
        }

        // ---- bottom controls
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xB3000000)).padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val last = lastShot
            if (last != null) {
                Surface(shape = RoundedCornerShape(14.dp), color = Color(0xFF1F2A28)) {
                    Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Page ${shots.size} captured", color = Color.White, fontSize = 13.sp)
                        TextButton({ shots.remove(last); last.delete(); lastShot = null }) {
                            Icon(Icons.Rounded.Replay, null, Modifier.size(16.dp), tint = Color(0xFF7DE8D6))
                            Spacer(Modifier.width(4.dp))
                            Text("Retake", color = Color(0xFF7DE8D6))
                        }
                    }
                }
            }
            if (shots.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(shots.toList(), key = { it.absolutePath }) { f ->
                        ShotThumb(f) { shots.remove(f); f.delete() }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onGallery, Modifier.size(52.dp)) { Icon(Icons.Rounded.PhotoLibrary, "Gallery", tint = Color.White, modifier = Modifier.size(30.dp)) }
                Box(
                    Modifier.size(78.dp).clip(CircleShape).background(if (capturing) Color.Gray else Color.White)
                        .clickable(enabled = !capturing) { shutter() },
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.size(62.dp).clip(CircleShape).background(teal))
                }
                Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                    if (shots.isNotEmpty()) {
                        Surface(
                            onClick = {
                                val uris = shots.map { FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", it) }
                                onDone(uris)
                            },
                            shape = CircleShape, color = teal, modifier = Modifier.size(52.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Check, "Done", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(28.dp))
                            }
                        }
                        Surface(shape = CircleShape, color = Color.White, modifier = Modifier.align(Alignment.TopEnd).size(20.dp)) {
                            Box(contentAlignment = Alignment.Center) { Text("${shots.size}", fontSize = 11.sp, color = Color.Black) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, tint: Color = Color.White, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = Color(0x66000000), modifier = Modifier.size(44.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, desc, tint = tint) }
    }
}

@Composable
private fun Pill(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(20.dp),
        color = if (on) MaterialTheme.colorScheme.primary else Color(0x66000000)
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = if (on) MaterialTheme.colorScheme.onPrimary else Color.White, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(label, color = if (on) MaterialTheme.colorScheme.onPrimary else Color.White, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun ShotThumb(f: File, onDiscard: () -> Unit) {
    val bmp by produceState<Bitmap?>(null, f) { value = withContext(Dispatchers.IO) { Pipeline.decodeBitmap(f, 220) } }
    Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF2B3532))) {
        bmp?.let { Image(it.asImageBitmap(), "Page", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(
            Modifier.align(Alignment.TopEnd).padding(2.dp).size(20.dp).clip(CircleShape).background(Color(0xCC000000)).clickable(onClick = onDiscard),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Rounded.Close, "Discard", tint = Color.White, modifier = Modifier.size(14.dp)) }
    }
}
