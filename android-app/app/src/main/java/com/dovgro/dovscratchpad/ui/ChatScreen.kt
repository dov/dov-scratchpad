package com.dovgro.dovscratchpad.ui

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.dovgro.dovscratchpad.data.Item
import com.dovgro.dovscratchpad.data.Repo
import com.dovgro.dovscratchpad.data.Vault
import com.dovgro.dovscratchpad.data.matches
import com.dovgro.dovscratchpad.data.queryWords
import com.dovgro.dovscratchpad.data.State
import com.dovgro.dovscratchpad.data.SyncStatus
import java.text.DateFormat
import java.util.Date

private sealed interface Row {
    data class Day(val label: String) : Row
    data class Msg(val item: Item) : Row
}

private fun rows(items: List<Item>): List<Row> {
    val fmt = DateFormat.getDateInstance(DateFormat.FULL)
    val out = ArrayList<Row>()
    var day = ""
    for (it in items) {
        val d = fmt.format(Date(it.createdAt))
        if (d != day) { out += Row.Day(d); day = d }
        out += Row.Msg(it)
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    repo: Repo,
    onDocument: () -> Unit,
    onLocation: () -> Unit,
    onOpen: (Item) -> Unit,
    onShare: (Item) -> Unit,
    onCopy: (Item) -> Unit,
    onCopyImage: (Item) -> Unit,
    onSave: (Item) -> Unit,
) {
    val items by repo.items.collectAsState()
    val status by repo.status.collectAsState()
    val token by repo.token.collectAsState()
    val encryptNew by repo.encryptNew.collectAsState()
    val wipes by repo.wipes.collectAsState()
    LaunchedEffect(wipes) { clearThumbs() }
    var showSettings by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<Item?>(null) }
    var viewerId by remember { mutableStateOf<String?>(null) }
    var playerId by remember { mutableStateOf<String?>(null) }
    var editTarget by remember { mutableStateOf<Item?>(null) }
    var showVoice by remember { mutableStateOf(false) }
    var showCamera by remember { mutableStateOf(false) }
    var showPhotos by remember { mutableStateOf(false) }
    var pickedUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val activity = context as androidx.fragment.app.FragmentActivity
    val unlock = { unlockVault(activity, repo) }
    val toggleEncrypt = { item: Item ->
        if (item.isFile) {
            val enc = !item.fileEncrypted
            val go = { activity.lifecycleScope.launch { repo.reencode(item, enc) }; Unit }
            if (enc && !repo.canEncrypt) {
                if (repo.vaultEnabled.value) unlockVault(activity, repo, then = go)
                else Toast.makeText(context, "Set an encryption password in the settings first", Toast.LENGTH_LONG).show()
            } else go()
        } else if (!item.encrypted && !repo.canEncrypt) {
            // With the fingerprint lock on, unlock and then carry on with the encryption.
            if (repo.vaultEnabled.value) unlockVault(activity, repo, then = { repo.edit(item, item.text, item.name, true) })
            else Toast.makeText(context, "Set an encryption password in the settings first", Toast.LENGTH_LONG).show()
        } else repo.edit(item, item.text, item.name, !item.encrypted)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) showVoice = true else Toast.makeText(context, "Microphone permission is needed to record", Toast.LENGTH_LONG).show()
    }
    val quickMicPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) Toast.makeText(context, "Hold the microphone button to record", Toast.LENGTH_SHORT).show()
        else Toast.makeText(context, "Microphone permission is needed to record", Toast.LENGTH_LONG).show()
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) showCamera = true else Toast.makeText(context, "Camera permission is needed to take photos", Toast.LENGTH_LONG).show()
    }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val words = remember(query) { queryWords(query) }
    val shown = remember(items, words) { items.filter { it.matches(words) } }
    val rows = remember(shown) { rows(shown) }
    BackHandler(enabled = searching) { searching = false; query = "" }
    val list = rememberLazyListState()

    // Jump to the newest message when it changes (own message, or one arriving from another device).
    val lastId = shown.lastOrNull()?.id
    LaunchedEffect(lastId, words) { if (rows.isNotEmpty()) list.scrollToItem(rows.lastIndex) }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()) {
        TopBar(status, searching, query, onQuery = { query = it },
            onSearch = { searching = true }, onCloseSearch = { searching = false; query = "" },
            onSettings = { showSettings = true })
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { refreshing = true; scope.launch { repo.sync(); refreshing = false } },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            if (rows.isEmpty()) {
                Text(if (words.isEmpty()) "Nothing saved yet." else "No matches.", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 8.dp)) {
                items(rows, key = { if (it is Row.Msg) it.item.id else (it as Row.Day).label }) { row ->
                    when (row) {
                        is Row.Day -> Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface) {
                                Text(row.label, Modifier.padding(horizontal = 10.dp, vertical = 2.dp), fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        is Row.Msg -> Bubble(repo, row.item, onOpen = { if (row.item.isImage) viewerId = row.item.id else if (row.item.isVideo) playerId = row.item.id else onOpen(row.item) }, onShare = { onShare(row.item) },
                            onCopy = { onCopy(row.item) }, onUnlock = { unlockVault(activity, repo, row.item.id) }, onReveal = { repo.reveal(row.item.id) }, onHide = { repo.hide(row.item.id) }, onToggleEncrypt = { toggleEncrypt(row.item) }, onCopyImage = { onCopyImage(row.item) },
                            onSave = { onSave(row.item) }, onEdit = { editTarget = row.item }, onDelete = { confirmDelete = row.item })
                    }
                }
            }
        }
        Composer(
            encrypt = encryptNew, onEncrypt = { repo.encryptNew.value = it },
            onSend = { text, encrypt ->
                if (encrypt && !repo.canEncrypt) {
                    if (repo.vaultEnabled.value) { Toast.makeText(context, "Unlock first, then send again", Toast.LENGTH_SHORT).show(); unlock() }
                    else Toast.makeText(context, "Set an encryption password in the settings first", Toast.LENGTH_LONG).show()
                    false
                } else { repo.addText(text, encrypt); true }
            },
            onDocument = onDocument, onLocation = onLocation,
            hasMic = { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
            requestMic = { quickMicPermission.launch(Manifest.permission.RECORD_AUDIO) },
            onVoiceNote = { f -> scope.launch { withContext(Dispatchers.IO) { sendVoice(repo, f) } } },
            onVoice = {
                focus.clearFocus()
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) showVoice = true
                else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            },
            onPhoto = {
                focus.clearFocus()                      // hide the keyboard so it does not shift the camera screen
                showPhotos = true
            },
        )
    }
    viewerId?.let { id ->
        val images = shown.filter { it.isImage && it.state != State.FAILED && !it.concealed && !it.locked }
        if (images.none { it.id == id }) viewerId = null
        else ImageViewer(repo, images, id, onShare = onShare, onClose = { viewerId = null })
    }
    playerId?.let { id ->
        val media = shown.firstOrNull { it.id == id && it.isVideo && it.state != State.FAILED }
        if (media == null) playerId = null
        else MediaPlayerScreen(repo, media, onShare = onShare, onClose = { playerId = null })
    }
    if (showVoice) VoiceRecorder(repo, onClose = { showVoice = false })
    if (showCamera) CameraFlow(repo, onClose = { showCamera = false })
    if (showPhotos) PhotoSheet(
        onDismiss = { showPhotos = false },
        onCamera = {
            showPhotos = false
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) showCamera = true
            else cameraPermission.launch(Manifest.permission.CAMERA)
        },
        onPick = { showPhotos = false; pickedUri = it },
    )
    pickedUri?.let { ImageFlow(repo, it, onClose = { pickedUri = null }) }
    }

    editTarget?.let { item ->
        var name by remember(item.id) { mutableStateOf(item.name ?: "") }
        var text by remember(item.id) { mutableStateOf(item.text ?: "") }
        var encrypt by remember(item.id) { mutableStateOf(item.encrypted) }
        AlertDialog(
            onDismissRequest = { editTarget = null },
            title = { Text("Edit") },
            text = {
                Column {
                    if (item.isFile) NameNoteFields(name, { name = it }, text, { text = it })
                    else OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), maxLines = 10,
                        textStyle = TextStyle(textDirection = TextDirection.Content))
                    if (!item.isFile) Row(Modifier.fillMaxWidth().clickable { encrypt = !encrypt }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(encrypt, { encrypt = it })
                        Text("Encrypt 🔒")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = item.isFile || text.isNotBlank(), onClick = {
                    if (encrypt && !repo.canEncrypt) {
                        if (repo.vaultEnabled.value) unlockVault(activity, repo, then = { repo.edit(item, text, name, true); editTarget = null })
                        else Toast.makeText(context, "Set an encryption password in the settings first", Toast.LENGTH_LONG).show()
                    } else { repo.edit(item, text, name, encrypt); editTarget = null }
                }) { Text("Save") }
            },
            dismissButton = { TextButton({ editTarget = null }) { Text("Cancel") } },
        )
    }

    confirmDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this message?") },
            text = { Text("It will be removed from all your devices.") },
            confirmButton = { TextButton({ repo.delete(item); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton({ confirmDelete = null }) { Text("Cancel") } },
        )
    }
    if (showSettings || token.isBlank()) SettingsDialog(repo, required = token.isBlank(), onDismiss = { showSettings = false })
}

/** A white line magnifier, drawn so it matches the monochrome ⚙ next to it (the 🔍 emoji is coloured). */
@Composable
private fun SearchIcon() {
    Canvas(Modifier.size(22.dp)) {
        val stroke = 2.dp.toPx()
        val r = size.width * 0.32f
        val c = Offset(size.width * 0.42f, size.height * 0.42f)
        drawCircle(Color.White, r, c, style = Stroke(stroke))
        val d = r * 0.72f
        drawLine(Color.White, Offset(c.x + d, c.y + d), Offset(size.width * 0.9f, size.height * 0.9f), stroke, StrokeCap.Round)
    }
}

/** A white cogwheel (eight teeth and a hole), drawn like [SearchIcon] because the ⚙ glyph renders as a ring with a dot. */
@Composable
private fun SettingsIcon() {
    Canvas(Modifier.size(24.dp)) {
        val c = Offset(size.width / 2, size.height / 2)
        val tip = size.width * 0.48f
        val body = size.width * 0.35f
        fun pt(deg: Float, r: Float): Offset {
            val a = Math.toRadians(deg.toDouble())
            return Offset(c.x + r * Math.cos(a).toFloat(), c.y + r * Math.sin(a).toFloat())
        }
        val gear = Path().apply {
            fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
            for (i in 0 until 8) {
                val a = i * 45f
                val p = listOf(pt(a - 13f, body), pt(a - 9f, tip), pt(a + 9f, tip), pt(a + 13f, body))
                if (i == 0) moveTo(p[0].x, p[0].y) else lineTo(p[0].x, p[0].y)
                p.drop(1).forEach { lineTo(it.x, it.y) }
            }
            close()
            addOval(androidx.compose.ui.geometry.Rect(c, size.width * 0.15f))
        }
        drawPath(gear, Color.White)
    }
}

/** An eye (crossed out while the text is shown), for revealing a password. */
@Composable
private fun EyeIcon(crossed: Boolean, color: Color) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width; val h = size.height
        val stroke = 1.8.dp.toPx()
        val eye = Path().apply {
            moveTo(w * 0.04f, h / 2)
            quadraticTo(w / 2, h * 0.02f, w * 0.96f, h / 2)
            quadraticTo(w / 2, h * 0.98f, w * 0.04f, h / 2)
            close()
        }
        drawPath(eye, color, style = Stroke(stroke, join = StrokeJoin.Round))
        drawCircle(color, w * 0.15f, Offset(w / 2, h / 2))
        if (crossed) drawLine(color, Offset(w * 0.15f, h * 0.9f), Offset(w * 0.85f, h * 0.1f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun TopBar(
    status: SyncStatus, searching: Boolean, query: String, onQuery: (String) -> Unit,
    onSearch: () -> Unit, onCloseSearch: () -> Unit, onSettings: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(Accent).windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 16.dp, vertical = if (searching) 6.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            TextField(
                query, onQuery, Modifier.weight(1f).focusRequester(focus),
                placeholder = { Text("Search", color = Color.White.copy(alpha = 0.7f)) },
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, textDirection = TextDirection.Content),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { /* the list already follows the text */ }),
                colors = TextFieldDefaults.colors(
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Color.White,
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.White.copy(alpha = 0.6f), unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            TextButton(onCloseSearch) { Text("✕", color = Color.White, fontSize = 20.sp) }
        } else {
            Text("Dov Scratchpad", Modifier.weight(1f), color = Color.White, fontSize = 20.sp)
            Text(
                when (status) {
                    SyncStatus.IDLE -> ""
                    SyncStatus.SYNCING -> "syncing…"
                    SyncStatus.OK -> "synced"
                    SyncStatus.OFFLINE -> "offline"
                    SyncStatus.AUTH -> "sign-in needed"
                },
                color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp,
            )
            Spacer(Modifier.width(12.dp))
            TextButton(onSearch) { SearchIcon() }
            TextButton(onSettings) { SettingsIcon() }
        }
    }
}

private enum class AttachGlyph { DOCUMENT, PHOTO, LOCATION, VOICE }

/** The microphone line glyph on a 28x28 grid scaled by [k]. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMic(color: Color, k: Float) {
    fun o(x: Float, y: Float) = Offset(x * k, y * k)
    val st = Stroke(2.2f * k, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawRoundRect(color, o(10.5f, 3f), androidx.compose.ui.geometry.Size(7f * k, 13f * k),
        androidx.compose.ui.geometry.CornerRadius(3.5f * k), style = st)
    drawArc(color, 0f, 180f, false, o(6f, 8f), androidx.compose.ui.geometry.Size(16f * k, 12f * k), style = st)
    drawLine(color, o(14f, 20f), o(14f, 25f), 2.2f * k, StrokeCap.Round)
    drawLine(color, o(10f, 25f), o(18f, 25f), 2.2f * k, StrokeCap.Round)
}

/** A round coloured button with a white line glyph and a caption, like the attach sheets of Telegram and WhatsApp. */
@Composable
private fun AttachOption(label: String, color: Color, glyph: AttachGlyph, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(56.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(28.dp)) {
                val k = size.width / 28f                       // the glyphs are drawn on a 28x28 grid
                val st = Stroke(2.2f * k, cap = StrokeCap.Round, join = StrokeJoin.Round)
                fun o(x: Float, y: Float) = Offset(x * k, y * k)
                when (glyph) {
                    AttachGlyph.DOCUMENT -> {
                        val page = Path().apply {
                            moveTo(7f * k, 3f * k); lineTo(16f * k, 3f * k); lineTo(22f * k, 9f * k)
                            lineTo(22f * k, 25f * k); lineTo(7f * k, 25f * k); close()
                        }
                        drawPath(page, Color.White, style = st)
                        drawPath(Path().apply { moveTo(16f * k, 3f * k); lineTo(16f * k, 9f * k); lineTo(22f * k, 9f * k) }, Color.White, style = st)
                        drawLine(Color.White, o(11f, 15f), o(18f, 15f), 2.2f * k, StrokeCap.Round)
                        drawLine(Color.White, o(11f, 19.5f), o(18f, 19.5f), 2.2f * k, StrokeCap.Round)
                    }
                    AttachGlyph.PHOTO -> {
                        // A framed picture with a sun and two hills.
                        drawRoundRect(Color.White, o(3f, 5f), androidx.compose.ui.geometry.Size(22f * k, 18f * k),
                            androidx.compose.ui.geometry.CornerRadius(3f * k), style = st)
                        drawCircle(Color.White, 2.2f * k, o(19f, 10.5f), style = st)
                        drawPath(Path().apply {
                            moveTo(3.5f * k, 21f * k); lineTo(10f * k, 14f * k); lineTo(15f * k, 19f * k)
                            lineTo(18f * k, 16f * k); lineTo(24.5f * k, 22f * k)
                        }, Color.White, style = st)
                    }
                    AttachGlyph.VOICE -> {
                        drawMic(Color.White, k)
                    }
                    AttachGlyph.LOCATION -> {
                        val pin = Path().apply {
                            moveTo(14f * k, 25f * k)
                            cubicTo(10f * k, 21f * k, 6f * k, 16f * k, 6f * k, 11f * k)
                            arcTo(androidx.compose.ui.geometry.Rect(6f * k, 3f * k, 22f * k, 19f * k), 180f, 180f, false)
                            cubicTo(22f * k, 16f * k, 18f * k, 21f * k, 14f * k, 25f * k)
                            close()
                        }
                        drawPath(pin, Color.White, style = st)
                        drawCircle(Color.White, 3.2f * k, o(14f, 11f), style = st)
                    }
                }
            }
        }
        Text(label, Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun Composer(encrypt: Boolean, onEncrypt: (Boolean) -> Unit, onSend: (String, Boolean) -> Boolean, onDocument: () -> Unit, onPhoto: () -> Unit, onLocation: () -> Unit, onVoice: () -> Unit,
                     hasMic: () -> Boolean, requestMic: () -> Unit, onVoiceNote: (java.io.File) -> Unit) {
    var text by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var recording by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var secs by remember { mutableIntStateOf(0) }
    LaunchedEffect(recording) { secs = 0; while (recording) { delay(250); secs++ } }
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Box {
            TextButton({ menu = true }) { Text("📎", fontSize = 22.sp) }
            DropdownMenu(menu, { menu = false }) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    AttachOption("Document", Color(0xFF5157AE), AttachGlyph.DOCUMENT) { menu = false; onDocument() }
                    AttachOption("Photo", Color(0xFFD3396D), AttachGlyph.PHOTO) { menu = false; onPhoto() }
                    AttachOption("Location", Color(0xFF1FA855), AttachGlyph.LOCATION) { menu = false; onLocation() }
                    AttachOption("Voice", Color(0xFFE8710A), AttachGlyph.VOICE) { menu = false; onVoice() }
                }
            }
        }
        if (recording) Row(Modifier.weight(1f).height(52.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(Color.Red, RoundedCornerShape(6.dp)))
            Spacer(Modifier.width(10.dp))
            val t = secs / 4
            Text("%d:%02d".format(t / 60, t % 60), fontSize = 18.sp)
            Spacer(Modifier.weight(1f))
            Text(if (cancelling) "Release to cancel" else "‹ Slide to cancel", color = if (cancelling) Color.Red else MaterialTheme.colorScheme.onSurfaceVariant)
        } else
        TextField(
            text, { text = it }, Modifier.weight(1f),
            placeholder = { Text("Write a note…") },
            // Each paragraph takes its direction from its first strong character.
            textStyle = TextStyle(fontSize = 16.sp, textDirection = TextDirection.Content),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 6, shape = RoundedCornerShape(22.dp),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                focusedContainerColor = MaterialTheme.colorScheme.background, unfocusedContainerColor = MaterialTheme.colorScheme.background,
            ),
        )
        if (!recording) TextButton({ onEncrypt(!encrypt) }, Modifier.padding(start = 2.dp)) {
            Text(if (encrypt) "🔒" else "🔓", fontSize = 20.sp, modifier = Modifier.alpha(if (encrypt) 1f else 0.45f))
        }
        if (text.isNotBlank()) FilledIconButton({ if (onSend(text, encrypt)) text = "" }, Modifier.padding(start = 6.dp, bottom = 4.dp)) {
            Text("➤", color = Color.White)
        } else Box(
            Modifier.padding(start = 6.dp, bottom = 4.dp).size(40.dp)
                .background(if (recording) Color.Red else MaterialTheme.colorScheme.primary, CircleShape)
                .pointerInput(Unit) {
                    val cancelDist = 100.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (!hasMic()) { requestMic(); waitForUpOrCancellation(); return@awaitEachGesture }
                        val mic = Mic(ctx)
                        if (!mic.start()) { waitForUpOrCancellation(); return@awaitEachGesture }
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        val t0 = System.currentTimeMillis()
                        recording = true; cancelling = false
                        var cancel = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id }
                            if (c == null || !c.pressed) { if (c == null) cancel = true; break }
                            cancelling = c.position.x - down.position.x < -cancelDist
                            c.consume()
                        }
                        cancel = cancel || cancelling
                        recording = false; cancelling = false
                        val ok = mic.stop()
                        if (cancel || !ok || System.currentTimeMillis() - t0 < 600) {
                            mic.file.delete()
                            if (!cancel) android.widget.Toast.makeText(ctx, "Hold to record, release to send", android.widget.Toast.LENGTH_SHORT).show()
                        } else onVoiceNote(mic.file)
                    }
                },
            contentAlignment = Alignment.Center,
        ) { Canvas(Modifier.size(22.dp)) { drawMic(Color.White, size.width / 28f) } }
    }
}

/** Asks for the fingerprint and, when it passes, makes the encryption password available until the app locks again. */
private fun unlockVault(activity: androidx.fragment.app.FragmentActivity, repo: Repo, reveal: String? = null, then: (() -> Unit)? = null) {
    val blob = repo.vaultBlob() ?: return
    Vault.unlock(activity, blob, onDone = { repo.unlock(it); reveal?.let(repo::reveal); then?.invoke() }, onInvalid = { repo.dropVault() },
        onFail = { Toast.makeText(activity, it, Toast.LENGTH_LONG).show() })
}

@Composable
private fun SettingsDialog(repo: Repo, required: Boolean, onDismiss: () -> Unit) {
    val activity = LocalContext.current as androidx.fragment.app.FragmentActivity
    var url by remember { mutableStateOf(repo.serverUrl.value) }
    var token by remember { mutableStateOf(repo.token.value) }
    val vaultOn = repo.vaultEnabled.value
    // With the fingerprint on, the password is not shown: leave the field empty to keep it.
    var encPw by remember { mutableStateOf(if (vaultOn) "" else repo.encPassword.value) }
    var fingerprint by remember { mutableStateOf(vaultOn) }
    var showPw by remember { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }
    val canFingerprint = remember { Vault.available(activity) }
    fun finish() { repo.saveSettings(url, token); onDismiss() }
    fun toast(m: String) = Toast.makeText(activity, m, Toast.LENGTH_LONG).show()
    fun save() {
        val pw = encPw.ifEmpty { repo.encPassword.value }        // blank: keep the current one, if it is known
        when {
            fingerprint && canFingerprint && pw.isNotEmpty() && (encPw.isNotEmpty() || !vaultOn) ->
                Vault.enroll(activity, pw, onDone = { repo.setPassword(pw, it); finish() }, onFail = { toast(it) })
            fingerprint && vaultOn && encPw.isEmpty() -> finish()           // nothing changed
            !fingerprint && vaultOn && pw.isEmpty() -> toast("Unlock first (or type the password) to turn the fingerprint off")
            else -> { if (encPw.isNotEmpty() || vaultOn != fingerprint || repo.encPassword.value.isNotEmpty()) repo.setPassword(pw); finish() }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!required) onDismiss() },
        title = { Text(if (required) "Sign in" else "Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(url, { url = it }, label = { Text("Server") }, singleLine = true)
                OutlinedTextField(token, { token = it }, label = { Text("Access token") }, singleLine = true,
                    visualTransformation = if (showToken) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton({ showToken = !showToken }) { EyeIcon(showToken, MaterialTheme.colorScheme.onSurfaceVariant) }
                    })
                OutlinedTextField(encPw, { encPw = it }, label = { Text("Encryption password") }, singleLine = true,
                    visualTransformation = if (showPw) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton({ showPw = !showPw }) { EyeIcon(showPw, MaterialTheme.colorScheme.onSurfaceVariant) }
                    },
                    placeholder = { if (vaultOn) Text("protected by fingerprint") },
                    supportingText = { Text("Used for 🔒 messages, on every device. If it is lost or changed, messages encrypted with the old one cannot be read.") })
                if (canFingerprint) Row(Modifier.fillMaxWidth().clickable { fingerprint = !fingerprint }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(fingerprint, { fingerprint = it })
                    Text("Unlock with fingerprint (locks after 5 minutes away)")
                }
            }
        },
        confirmButton = { TextButton({ save() }, enabled = token.isNotBlank()) { Text("Save") } },
        dismissButton = if (required) null else ({ TextButton(onDismiss) { Text("Cancel") } }),
    )
}
