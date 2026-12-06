package com.dovgro.dovscratchpad.ui

import android.media.MediaPlayer
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.launch
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dovgro.dovscratchpad.data.Item
import com.dovgro.dovscratchpad.data.Repo
import kotlinx.coroutines.delay

private fun clock(ms: Int): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Full-screen player for a video message: play/pause, seek bar, share, back to close. */
@Composable
fun MediaPlayerScreen(repo: Repo, item: Item, onShare: (Item) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val file by produceState<java.io.File?>(null, item.id) {
        value = try { repo.ensureBlob(item) } catch (e: Exception) { null }
    }
    var failed by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<VideoView?>(null) }
    var ready by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(true) }
    var pos by remember { mutableIntStateOf(0) }
    var dur by remember { mutableIntStateOf(0) }
    var seeking by remember { mutableStateOf(false) }
    var seekTo by remember { mutableFloatStateOf(0f) }
    var ended by remember { mutableStateOf(false) }

    // Pause when the app goes to the background.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, view) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP && view?.isPlaying == true) { view?.pause(); playing = false }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); view?.stopPlayback() }
    }
    // Follow the playback position.
    LaunchedEffect(view, ready) {
        while (ready) {
            val v = view
            if (v != null && !seeking) pos = v.currentPosition
            delay(250)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val f = file
        if (f != null && !failed) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setOnPreparedListener { mp: MediaPlayer ->
                            dur = mp.duration; ready = true; start(); playing = true
                        }
                        setOnCompletionListener { playing = false; ended = true; pos = duration }
                        setOnErrorListener { _, _, _ -> failed = true; true }
                        setVideoPath(f.path)
                        view = this
                    }
                },
                modifier = Modifier.align(Alignment.Center).fillMaxSize(),
            )
        }
        if (failed) Text("Cannot play this file.", Modifier.align(Alignment.Center), color = Color.White)
        else if (!ready) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)

        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.4f))
                .windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClose) { Text("✕", color = Color.White, fontSize = 22.sp) }
            Text(item.name ?: "", Modifier.weight(1f), color = Color.White, fontSize = 14.sp, maxLines = 1,
                style = TextStyle(textDirection = TextDirection.Content))
            TextButton({ onShare(item) }) { Text("Share", color = Color.White) }
        }
        if (ready) Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f))
                .windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton({
                val v = view ?: return@TextButton
                if (v.isPlaying) { v.pause(); playing = false }
                else { if (ended) { v.seekTo(0); ended = false }; v.start(); playing = true }
            }) { Text(if (playing) "❚❚" else "▶", color = Color.White, fontSize = 22.sp) }
            Text(clock(if (seeking) seekTo.toInt() else pos), color = Color.White, fontSize = 12.sp,
                style = TextStyle(textDirection = TextDirection.Ltr))
            Slider(
                value = if (seeking) seekTo else pos.toFloat(),
                onValueChange = { seeking = true; seekTo = it },
                onValueChangeFinished = { view?.seekTo(seekTo.toInt()); pos = seekTo.toInt(); seeking = false; ended = false },
                valueRange = 0f..dur.coerceAtLeast(1).toFloat(),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
            )
            Text(clock(dur), color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp),
                style = TextStyle(textDirection = TextDirection.Ltr))
        }
    }
}

/** Only one audio message plays at a time. */
private object AudioFocus { var current: MediaPlayer? = null
    fun take(mp: MediaPlayer) { current?.takeIf { it !== mp }?.let { try { if (it.isPlaying) it.pause() } catch (_: Exception) {} }; current = mp } }

/** Inline audio player for a bubble: play/pause, seek bar and time, like the web app's <audio>. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AudioInline(repo: Repo, item: Item, onLongClick: () -> Unit) {
    var mp by remember(item.id) { mutableStateOf<MediaPlayer?>(null) }
    var loading by remember(item.id) { mutableStateOf(false) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var playing by remember(item.id) { mutableStateOf(false) }
    var pos by remember(item.id) { mutableIntStateOf(0) }
    var dur by remember(item.id) { mutableIntStateOf(0) }
    var seeking by remember(item.id) { mutableStateOf(false) }
    var seekTo by remember(item.id) { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    DisposableEffect(item.id) { onDispose { mp?.let { if (AudioFocus.current === it) AudioFocus.current = null; it.release() } } }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, mp) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) { try { mp?.takeIf { it.isPlaying }?.pause() } catch (_: Exception) {}; playing = false } }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(mp, playing) {
        while (playing) { mp?.let { if (!seeking) pos = it.currentPosition }; delay(250) }
    }
    fun toggle() {
        val p = mp
        if (p != null) {
            if (playing) { p.pause(); playing = false }
            else { if (pos >= dur - 50) { p.seekTo(0); pos = 0 }; AudioFocus.take(p); p.start(); playing = true }
            return
        }
        if (loading) return
        loading = true; failed = false
        scope.launch {
            try {
                val f = repo.ensureBlob(item)
                val np = MediaPlayer()
                np.setDataSource(f.path)
                np.setOnCompletionListener { playing = false; pos = np.duration }
                np.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
                np.setOnPreparedListener { dur = it.duration; mp = it; loading = false; AudioFocus.take(it); it.start(); playing = true }
                np.prepareAsync()
            } catch (e: Exception) { failed = true; loading = false }
        }
    }
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = onLongClick)) {
        Text(item.name ?: "audio", color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, maxLines = 1,
            style = TextStyle(textDirection = TextDirection.Content))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (loading) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
            else TextButton(::toggle, Modifier.width(48.dp), contentPadding = PaddingValues(0.dp)) { Text(if (playing) "❚❚" else "▶", fontSize = 20.sp) }
            Slider(
                value = if (seeking) seekTo else pos.toFloat(),
                onValueChange = { if (mp != null) { seeking = true; seekTo = it } },
                onValueChangeFinished = { mp?.seekTo(seekTo.toInt()); pos = seekTo.toInt(); seeking = false },
                valueRange = 0f..dur.coerceAtLeast(1).toFloat(),
                enabled = mp != null, modifier = Modifier.weight(1f),
            )
            Text(if (failed) "error" else clock(if (mp != null) (if (seeking) seekTo.toInt() else pos) else 0) + if (dur > 0) " / " + clock(dur) else "",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp),
                style = TextStyle(textDirection = TextDirection.Ltr))
        }
    }
}
