package com.dovgro.dovscratchpad.ui

import android.media.MediaRecorder
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dovgro.dovscratchpad.data.Repo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** An AAC (.m4a) microphone recording into the cache dir. */
class Mic(private val ctx: android.content.Context) {
    val file = File(ctx.cacheDir, "voice-${System.nanoTime()}.m4a")
    private var rec: MediaRecorder? = null

    fun start(): Boolean {
        var r: MediaRecorder? = null
        return try {
            @Suppress("DEPRECATION")
            r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(64_000)
            r.setAudioSamplingRate(44_100)
            r.setOutputFile(file.path)
            r.prepare(); r.start()
            rec = r
            true
        } catch (e: Exception) { r?.release(); false }
    }
    fun pause() { try { rec?.pause() } catch (e: Exception) { } }
    fun resume() { try { rec?.resume() } catch (e: Exception) { } }
    /** Stops recording; true if a usable file was written. */
    fun stop(): Boolean {
        val r = rec ?: return false
        rec = null
        return try { r.stop(); file.length() > 0 } catch (e: Exception) { false } finally { r.release() }
    }
    fun discard() { stop(); file.delete() }
}

/** Saves a recording as an audio message and removes the temp file. */
suspend fun sendVoice(repo: Repo, file: File, name: String = "", note: String = "") {
    var fileName = name.trim().replace('/', '_')
    if (fileName.isEmpty()) fileName = "voice-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    if (!fileName.endsWith(".m4a", ignoreCase = true)) fileName += ".m4a"
    try { repo.addFile(file, fileName, "audio/mp4", note) } finally { file.delete() }
}

/** The recorder dialog: recording starts when Record is pressed; Send saves it as an audio message. */
@Composable
fun VoiceRecorder(repo: Repo, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mic = remember { Mic(ctx) }
    var recording by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var secs by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }

    DisposableEffect(Unit) { onDispose { mic.discard() } }
    LaunchedEffect(recording, paused) { while (recording && !paused) { delay(250); secs++ } }
    fun cancel() { mic.discard(); onClose() }
    BackHandler(onBack = ::cancel)

    AlertDialog(
        onDismissRequest = { if (!sending) cancel() },
        title = { Text(if (error) "Cannot record" else if (!recording) "Voice message" else if (paused) "Paused" else "Recording…") },
        text = {
            if (error) Text("The microphone is not available.")
            else Column { Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(if (recording && !paused) androidx.compose.ui.graphics.Color.Red else androidx.compose.ui.graphics.Color.Gray, RoundedCornerShape(6.dp)))
                Spacer(Modifier.width(10.dp))
                val t = secs / 4
                Text("%d:%02d".format(t / 60, t % 60), Modifier.weight(1f), fontSize = 28.sp)
                if (!recording) Button(onClick = { if (mic.start()) recording = true else error = true }) { Text("Record") }
                else TextButton(enabled = !sending, onClick = {
                    if (paused) mic.resume() else mic.pause(); paused = !paused
                }) { Text(if (paused) "Resume" else "Pause") }
            }
                Spacer(Modifier.height(8.dp))
                NameNoteFields(name, { name = it }, note, { note = it }, namePlaceholder = "Name (optional)")
            }
        },
        confirmButton = {
            if (!error) TextButton(enabled = recording && !sending, onClick = {
                sending = true
                val ok = mic.stop()
                scope.launch {
                    if (ok) withContext(Dispatchers.IO) { sendVoice(repo, mic.file, name, note) } else mic.file.delete()
                    onClose()
                }
            }) { Text("Send") }
        },
        dismissButton = { TextButton(onClick = ::cancel) { Text(if (error) "Close" else "Cancel") } },
    )
}

/** The two text fields shared by the voice dialog and the rename dialog. */
@Composable
fun NameNoteFields(name: String, onName: (String) -> Unit, note: String, onNote: (String) -> Unit, namePlaceholder: String = "Name") {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(name, onName, Modifier.fillMaxWidth(), label = { Text(namePlaceholder) }, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
        OutlinedTextField(note, onNote, Modifier.fillMaxWidth(), label = { Text("Note (searchable)") }, maxLines = 3,
            textStyle = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
    }
}
