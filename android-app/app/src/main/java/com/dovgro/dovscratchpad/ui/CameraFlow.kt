package com.dovgro.dovscratchpad.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.dovgro.dovscratchpad.data.*
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt

private fun capturesDir(ctx: android.content.Context) = File(ctx.cacheDir, "captures")

/** Take a photo with the front or back camera, crop it, pick a resolution, and send it. */
@Composable
fun CameraFlow(repo: Repo, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var shot by remember { mutableStateOf<File?>(null) }
    // Temporary captures never outlive the flow (cancelled, retaken or sent).
    DisposableEffect(Unit) {
        capturesDir(ctx).deleteRecursively()
        onDispose { capturesDir(ctx).deleteRecursively() }
    }
    val f = shot
    if (f == null) CameraScreen(onCaptured = { shot = it }, onClose = onClose)
    else CropScreen(repo, f, onRetake = { f.delete(); shot = null }, onDone = onClose)
}

/** Send a picture from the phone's gallery: copy it aside, then offer the same crop / resolution screen as a fresh photo. */
@Composable
fun ImageFlow(repo: Repo, uri: android.net.Uri, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var file by remember { mutableStateOf<File?>(null) }
    var jpeg by remember { mutableStateOf(true) }
    LaunchedEffect(uri) {
        try {
            withContext(Dispatchers.IO) {
                capturesDir(ctx).deleteRecursively()
                val f = File(capturesDir(ctx).apply { mkdirs() }, "pick_${System.currentTimeMillis()}.jpg")
                ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                jpeg = ctx.contentResolver.getType(uri) == "image/jpeg"
                f
            }.let { file = it }
        } catch (e: Exception) {
            Toast.makeText(ctx, "Could not open the picture: ${e.message}", Toast.LENGTH_LONG).show(); onClose()
        }
    }
    DisposableEffect(Unit) { onDispose { capturesDir(ctx).deleteRecursively() } }
    val f = file
    if (f == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) { CircularProgressIndicator(color = Color.White) }
        BackHandler(onBack = onClose)
    } else CropScreen(repo, f, onRetake = onClose, onDone = onClose, retakeLabel = "Cancel", original = jpeg)
}

internal suspend fun <T> ListenableFuture<T>.await(ctx: android.content.Context): T = suspendCancellableCoroutine { c ->
    addListener({
        try { c.resume(get()) } catch (e: Exception) { c.resumeWithException(e) }
    }, ContextCompat.getMainExecutor(ctx))
}

@Composable
private fun CameraScreen(onCaptured: (File) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val owner = ctx as ComponentActivity
    BackHandler(onBack = onClose)
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    val capture = remember { ImageCapture.Builder().build() }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var facing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var canFlip by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try { provider = ProcessCameraProvider.getInstance(ctx).await(ctx) }
        catch (e: Exception) { Toast.makeText(ctx, "Camera unavailable: ${e.message}", Toast.LENGTH_LONG).show(); onClose() }
    }
    LaunchedEffect(provider, facing) {
        val p = provider ?: return@LaunchedEffect
        val back = p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
        val front = p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
        canFlip = back && front
        // Use the lens we asked for, or the only one there is.
        val lens = when {
            facing == CameraSelector.LENS_FACING_FRONT && front -> CameraSelector.LENS_FACING_FRONT
            facing == CameraSelector.LENS_FACING_BACK && back -> CameraSelector.LENS_FACING_BACK
            back -> CameraSelector.LENS_FACING_BACK
            else -> CameraSelector.LENS_FACING_FRONT
        }
        try {
            p.unbindAll()
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            p.bindToLifecycle(owner, CameraSelector.Builder().requireLensFacing(lens).build(), preview, capture)
        } catch (e: Exception) {
            Toast.makeText(ctx, "Cannot open the camera: ${e.message}", Toast.LENGTH_LONG).show()
            onClose()
        }
    }
    // Release the camera as soon as this screen goes away (otherwise the privacy indicator stays on).
    DisposableEffect(provider) { onDispose { provider?.unbindAll() } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        TextButton(onClose, Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.statusBars).padding(4.dp)) {
            Text("✕", color = Color.White, fontSize = 24.sp)
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 24.dp)) {
            // Shutter
            Box(
                Modifier.align(Alignment.Center).size(76.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
                    .background(if (busy) Color.Gray else Color.White, CircleShape)
                    .clickable(enabled = !busy) {
                        busy = true
                        capture.targetRotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0
                        val file = File(capturesDir(ctx).apply { mkdirs() }, "cap_${System.currentTimeMillis()}.jpg")
                        capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),
                            ContextCompat.getMainExecutor(ctx),
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(r: ImageCapture.OutputFileResults) { onCaptured(file) }
                                override fun onError(e: ImageCaptureException) {
                                    busy = false
                                    Toast.makeText(ctx, "Could not take the photo: ${e.message}", Toast.LENGTH_LONG).show()
                                }
                            })
                    },
            )
            if (canFlip) {
                Box(
                    Modifier.align(Alignment.CenterEnd).padding(end = 28.dp).size(52.dp)
                        .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                        .clickable {
                            facing = if (facing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                        }
                        .semantics { contentDescription = "Switch between the front and back camera" },
                    contentAlignment = Alignment.Center,
                ) { FlipCameraIcon() }
            }
        }
    }
}

/** The usual "switch camera" symbol: two circular arrows. */
@Composable
private fun FlipCameraIcon() {
    Canvas(Modifier.size(28.dp)) {
        val k = size.width / 28f
        val stroke = 2.2f * k
        val c = Offset(14f * k, 14f * k)
        val r = 9f * k
        fun arrow(startDeg: Float, sweepDeg: Float) {
            drawArc(Color.White, startDeg, sweepDeg, false, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r),
                style = Stroke(stroke, cap = StrokeCap.Round))
            // Arrowhead at the end of the arc, pointing along the direction of travel (clockwise).
            val end = Math.toRadians((startDeg + sweepDeg).toDouble())
            val radial = Offset(Math.cos(end).toFloat(), Math.sin(end).toFloat())
            val tangent = Offset(-radial.y, radial.x)
            val p = c + radial * r
            val head = Path().apply {
                moveTo((p + tangent * (5f * k)).x, (p + tangent * (5f * k)).y)
                lineTo((p + radial * (4f * k)).x, (p + radial * (4f * k)).y)
                lineTo((p - radial * (4f * k)).x, (p - radial * (4f * k)).y)
                close()
            }
            drawPath(head, Color.White)
        }
        arrow(200f, 130f)
        arrow(20f, 130f)
    }
}

// ---------------------------------------------------------------------------------------- crop

private const val L = 1
private const val T = 2
private const val R = 4
private const val B = 8
private const val MOVE = 16

private fun cropBitmap(bmp: Bitmap, crop: NormRect): Bitmap {
    if (crop.isWhole) return bmp
    val x = (crop.left * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
    val y = (crop.top * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
    val w = ((crop.right - crop.left) * bmp.width).roundToInt().coerceIn(1, bmp.width - x)
    val h = ((crop.bottom - crop.top) * bmp.height).roundToInt().coerceIn(1, bmp.height - y)
    return Bitmap.createBitmap(bmp, x, y, w, h)
}

/**
 * Review of a fresh photo. Normally the picture can be zoomed and panned to check it; "Crop" switches to an
 * editor with a draggable rectangle, and "Done" brings back the view showing just the cropped part.
 */
@Composable
private fun CropScreen(repo: Repo, file: File, onRetake: () -> Unit, onDone: () -> Unit, retakeLabel: String = "Retake", original: Boolean = true) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val preview by produceState<Bitmap?>(null, file) { value = Photo.preview(file, 2400) }
    var turns by remember { mutableIntStateOf(0) }                  // extra quarter turns clockwise chosen by the user
    val orientation = rotateOrientation(remember(file) { Photo.orientation(file) }, turns)
    val shown = remember(file, orientation) { Photo.displaySize(file, orientation) }   // the size the user sees, in pixels
    var crop by remember { mutableStateOf(NormRect.WHOLE) }         // the crop that has been applied
    var draft by remember { mutableStateOf(NormRect.WHOLE) }        // the rectangle being edited
    var editing by remember { mutableStateOf(false) }
    var res by remember { mutableStateOf(Resolution.MEDIUM) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    BackHandler { if (editing) editing = false else onRetake() }
    fun rotate() { turns = (turns + 1) % 4; crop = crop.rotatedCw(); draft = draft.rotatedCw() }

    Column(Modifier.fillMaxSize().background(Color.Black).imePadding()) {
        Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (editing) {
                TextButton({ editing = false }) { Text("Cancel", color = Color.White) }
                Spacer(Modifier.weight(1f))
                TextButton(::rotate) { Text("↻", color = Color.White, fontSize = 22.sp) }
                TextButton({ draft = NormRect.WHOLE }, enabled = !draft.isWhole) {
                    Text("Reset", color = if (draft.isWhole) Color.Gray else Color.White)
                }
                TextButton({ crop = draft; editing = false }) { Text("Done", color = Color.White) }
            } else {
                TextButton(onRetake, enabled = !busy) { Text(retakeLabel, color = Color.White) }
                Spacer(Modifier.weight(1f))
                if (!crop.isWhole) TextButton({ crop = NormRect.WHOLE }, enabled = !busy) { Text("Reset crop", color = Color.White) }
                TextButton(::rotate, enabled = !busy && preview != null) { Text("↻", color = Color.White, fontSize = 22.sp) }
                TextButton({ draft = crop; editing = true }, enabled = !busy && preview != null) { Text("Crop", color = Color.White) }
            }
        }
        val base = preview
        val bmp = remember(base, turns) {
            if (base == null || turns == 0) base
            else Bitmap.createBitmap(base, 0, 0, base.width, base.height, Matrix().apply { postRotate(90f * turns) }, true)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (bmp == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            } else if (editing) {
                CropCanvas(bmp, draft, { draft = it }, Modifier.fillMaxSize())
            } else {
                val view = remember(bmp, crop) { cropBitmap(bmp, crop) }
                key(view) { Zoomable(view, null) }
            }
        }
        if (!editing) {
            OutlinedTextField(
                note, { note = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), enabled = !busy,
                placeholder = { Text("Note (searchable)", color = Color.Gray) }, maxLines = 3,
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 15.sp,
                    textDirection = androidx.compose.ui.text.style.TextDirection.Content),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.White, unfocusedBorderColor = Color.Gray, cursorColor = Color.White,
                    disabledBorderColor = Color.DarkGray, disabledTextColor = Color.Gray),
            )
            // Resolution of the cropped picture
            val cw = ((crop.right - crop.left) * shown.first).roundToInt().coerceAtLeast(1)
            val ch = ((crop.bottom - crop.top) * shown.second).roundToInt().coerceAtLeast(1)
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (r in Resolution.entries) {
                    val (w, h) = outputSize(cw, ch, r)
                    FilterChip(
                        selected = res == r, onClick = { res = r }, enabled = !busy, modifier = Modifier.weight(1f),
                        label = {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(r.label, fontSize = 14.sp)
                                Text("$w×$h", fontSize = 11.sp)
                            }
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            labelColor = Color.White, selectedLabelColor = Color.White,
                            containerColor = Color.Transparent, selectedContainerColor = Accent,
                        ),
                    )
                }
            }
            Button(
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val (w, h) = outputSize(cw, ch, Resolution.FULL)
                            if (original && res == Resolution.FULL && crop.isWhole && turns == 0 && w == cw && h == ch) {
                                repo.addFile(file, Photo.newName(), "image/jpeg", note)       // untouched original bytes
                            } else {
                                val out = File(file.parentFile, "out_${System.currentTimeMillis()}.jpg")
                                Photo.process(file, crop, res, out, orientation)
                                repo.addFile(out, Photo.newName(), "image/jpeg", note)
                                out.delete()
                            }
                            file.delete()
                            onDone()
                        } catch (e: Throwable) {
                            busy = false
                            Toast.makeText(ctx, "Could not process the photo: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                enabled = !busy && bmp != null,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            ) { Text(if (busy) "Preparing…" else "Send") }
        } else {
            Spacer(Modifier.navigationBarsPadding().height(12.dp))
        }
    }
}

/** The picture fitted to the space, with a dimmed outside and a rectangle to drag by its corners, edges or inside. */
@Composable
private fun CropCanvas(bmp: Bitmap, crop: NormRect, onCrop: (NormRect) -> Unit, modifier: Modifier) {
    val image = remember(bmp) { bmp.asImageBitmap() }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val slop = with(LocalDensity.current) { 32.dp.toPx() }
    val current by rememberUpdatedState(crop)

    // Where the picture sits inside the canvas.
    fun fit(): Triple<Offset, Float, Float> {
        val s = minOf(box.width.toFloat() / bmp.width, box.height.toFloat() / bmp.height)
        val w = bmp.width * s; val h = bmp.height * s
        return Triple(Offset((box.width - w) / 2, (box.height - h) / 2), w, h)
    }

    Canvas(
        modifier.onSizeChanged { box = it }.pointerInput(bmp) {
            var mode = 0
            detectDragGestures(
                onDragStart = { p ->
                    val (o, w, h) = fit()
                    val c = current
                    val l = o.x + c.left * w; val r = o.x + c.right * w
                    val t = o.y + c.top * h; val b = o.y + c.bottom * h
                    val inX = p.x in (l - slop)..(r + slop); val inY = p.y in (t - slop)..(b + slop)
                    mode = 0
                    if (inY && abs(p.x - l) < slop) mode = mode or L
                    if (inY && abs(p.x - r) < slop) mode = mode or R
                    if (inX && abs(p.y - t) < slop) mode = mode or T
                    if (inX && abs(p.y - b) < slop) mode = mode or B
                    if (mode == 0 && p.x in l..r && p.y in t..b) mode = MOVE
                },
                onDrag = { change, d ->
                    if (mode == 0) return@detectDragGestures
                    change.consume()
                    val (_, w, h) = fit()
                    val dx = d.x / w; val dy = d.y / h
                    val c = current
                    val min = 0.08f
                    onCrop(
                        if (mode == MOVE) {
                            val mx = dx.coerceIn(-c.left, 1f - c.right); val my = dy.coerceIn(-c.top, 1f - c.bottom)
                            NormRect(c.left + mx, c.top + my, c.right + mx, c.bottom + my)
                        } else NormRect(
                            if (mode and L != 0) (c.left + dx).coerceIn(0f, c.right - min) else c.left,
                            if (mode and T != 0) (c.top + dy).coerceIn(0f, c.bottom - min) else c.top,
                            if (mode and R != 0) (c.right + dx).coerceIn(c.left + min, 1f) else c.right,
                            if (mode and B != 0) (c.bottom + dy).coerceIn(c.top + min, 1f) else c.bottom,
                        )
                    )
                },
            )
        }
    ) {
        if (box == IntSize.Zero) return@Canvas
        val (o, w, h) = fit()
        drawImage(image, dstOffset = IntOffset(o.x.roundToInt(), o.y.roundToInt()), dstSize = IntSize(w.roundToInt(), h.roundToInt()))
        val l = o.x + crop.left * w; val r = o.x + crop.right * w
        val t = o.y + crop.top * h; val b = o.y + crop.bottom * h
        val dim = Color(0xB3000000)
        drawRect(dim, Offset(o.x, o.y), Size(w, t - o.y))
        drawRect(dim, Offset(o.x, b), Size(w, o.y + h - b))
        drawRect(dim, Offset(o.x, t), Size(l - o.x, b - t))
        drawRect(dim, Offset(r, t), Size(o.x + w - r, b - t))
        drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
        // Corner handles and thirds guides
        val handle = 10.dp.toPx()
        for (cx in listOf(l, r)) for (cy in listOf(t, b)) drawCircle(Color.White, handle, Offset(cx, cy))
        for (i in 1..2) {
            drawLine(Color.White.copy(alpha = 0.35f), Offset(l + (r - l) * i / 3, t), Offset(l + (r - l) * i / 3, b), 1.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.35f), Offset(l, t + (b - t) * i / 3), Offset(r, t + (b - t) * i / 3), 1.dp.toPx())
        }
    }
}
