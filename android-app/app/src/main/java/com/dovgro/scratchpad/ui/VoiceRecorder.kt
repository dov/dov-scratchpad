package com.dovgro.scratchpad.ui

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
import com.dovgro.scratchpad.data.Repo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Records from the microphone (AAC in an .m4a file) as soon as it appears; Send saves it as an audio message. */
@Composable
fun VoiceRecorder(repo: Repo, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = remember { File(ctx.cacheDir, "voice-${System.nanoTime()}.m4a") }
    var rec by remember { mutableStateOf<MediaRecorder?>(null) }
    var error by remember { mutableStateOf(false) }
    var secs by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }

    fun stop(): Boolean {
        val r = rec ?: return false
        rec = null
        return try { r.stop(); true } catch (e: Exception) { false } finally { r.release() }
    }
    DisposableEffect(Unit) {
        try {
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(64_000)
            r.setAudioSamplingRate(44_100)
            r.setOutputFile(file.path)
            r.prepare(); r.start()
            rec = r
        } catch (e: Exception) { error = true }
        onDispose { stop(); file.delete() }
    }
    LaunchedEffect(rec, paused) { while (rec != null && !paused) { delay(250); secs++ } }
    fun cancel() { stop(); file.delete(); onClose() }
    BackHandler(onBack = ::cancel)

    AlertDialog(
        onDismissRequest = { if (!sending) cancel() },
        title = { Text(if (error) "Cannot record" else if (paused) "Paused" else "Recording…") },
        text = {
            if (error) Text("The microphone is not available.")
            else Column { Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(if (paused) androidx.compose.ui.graphics.Color.Gray else androidx.compose.ui.graphics.Color.Red, RoundedCornerShape(6.dp)))
                Spacer(Modifier.width(10.dp))
                val t = secs / 4
                Text("%d:%02d".format(t / 60, t % 60), Modifier.weight(1f), fontSize = 28.sp)
                TextButton(enabled = rec != null && !sending, onClick = {
                    try { if (paused) rec?.resume() else rec?.pause(); paused = !paused } catch (e: Exception) { }
                }) { Text(if (paused) "Resume" else "Pause") }
            }
                Spacer(Modifier.height(8.dp))
                NameNoteFields(name, { name = it }, note, { note = it }, namePlaceholder = "Name (optional)")
            }
        },
        confirmButton = {
            if (!error) TextButton(enabled = rec != null && !sending, onClick = {
                sending = true
                val ok = stop()
                scope.launch {
                    if (ok && file.length() > 0) {
                        var fileName = name.trim().replace('/', '_')
                        if (fileName.isEmpty()) fileName = "voice-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                        if (!fileName.endsWith(".m4a", ignoreCase = true)) fileName += ".m4a"
                        withContext(Dispatchers.IO) { repo.addFile(file, fileName, "audio/mp4", note) }
                    }
                    file.delete(); onClose()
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
