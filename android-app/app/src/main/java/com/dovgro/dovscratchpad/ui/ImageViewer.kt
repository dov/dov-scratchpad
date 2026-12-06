package com.dovgro.dovscratchpad.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dovgro.dovscratchpad.data.Item
import com.dovgro.dovscratchpad.data.Repo

/** Full-screen viewer: swipe between the chat's images, pinch or double-tap to zoom, back to close. */
@Composable
fun ImageViewer(repo: Repo, images: List<Item>, startId: String, onShare: (Item) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val pager = rememberPagerState(initialPage = images.indexOfFirst { it.id == startId }.coerceAtLeast(0)) { images.size }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { images[it].id }) { page ->
            ViewerPage(repo, images[page])
        }
        Row(
            Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.4f))
                .windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClose) { Text("✕", color = Color.White, fontSize = 22.sp) }
            Text("${pager.currentPage + 1} / ${images.size}", Modifier.weight(1f), color = Color.White, fontSize = 14.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            TextButton({ images.getOrNull(pager.currentPage)?.let(onShare) }) { Text("Share", color = Color.White) }
        }
    }
}

@Composable
private fun ViewerPage(repo: Repo, item: Item) {
    val bmp by produceState<Bitmap?>(null, item.id) {
        value = try { decodeBitmap(repo.ensureBlob(item), 2400) } catch (e: Exception) { null }
    }
    val b = bmp
    if (b == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
    } else {
        Zoomable(b, item.name)
    }
}

/** A picture fitted to the space: pinch or double-tap to zoom, drag to pan (one finger only pans when zoomed in). */
@Composable
fun Zoomable(bmp: Bitmap, description: String?) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        // Size of the picture when it is fitted to the screen at scale 1.
        val fit = minOf(w / bmp.width, h / bmp.height)
        val shownW = bmp.width * fit
        val shownH = bmp.height * fit
        fun clamp(o: Offset, s: Float) = Offset(
            o.x.coerceIn(-maxOf(0f, (shownW * s - w) / 2), maxOf(0f, (shownW * s - w) / 2)),
            o.y.coerceIn(-maxOf(0f, (shownH * s - h) / 2), maxOf(0f, (shownH * s - h) / 2)),
        )
        Image(
            bmp.asImageBitmap(), description,
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                    })
                }
                .pointerInput(Unit) {
                    // Only take the gesture when zoomed or pinching, so a one-finger swipe still pages.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val ev = awaitPointerEvent()
                            if (ev.changes.size > 1 || scale > 1f) {
                                val ns = (scale * ev.calculateZoom()).coerceIn(1f, 6f)
                                offset = clamp(offset + ev.calculatePan(), ns)
                                scale = ns
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
            contentScale = ContentScale.Fit,
        )
    }
}
