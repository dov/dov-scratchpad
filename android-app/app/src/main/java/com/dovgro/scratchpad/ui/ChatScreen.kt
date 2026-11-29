package com.dovgro.scratchpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dovgro.scratchpad.data.Item
import com.dovgro.scratchpad.data.Repo
import com.dovgro.scratchpad.data.State
import com.dovgro.scratchpad.data.SyncStatus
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

@Composable
fun ChatScreen(
    repo: Repo,
    onAttach: () -> Unit,
    onOpen: (Item) -> Unit,
    onShare: (Item) -> Unit,
    onCopy: (Item) -> Unit,
) {
    val items by repo.items.collectAsState()
    val status by repo.status.collectAsState()
    val token by repo.token.collectAsState()
    var showSettings by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<Item?>(null) }
    var viewerId by remember { mutableStateOf<String?>(null) }
    val rows = remember(items) { rows(items) }
    val list = rememberLazyListState()

    // Jump to the newest message when it changes (own message, or one arriving from another device).
    val lastId = items.lastOrNull()?.id
    LaunchedEffect(lastId) { if (rows.isNotEmpty()) list.scrollToItem(rows.lastIndex) }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()) {
        TopBar(status, onSettings = { showSettings = true }, onSync = { repo.syncAsync() })
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (rows.isEmpty()) {
                Text("Nothing saved yet.", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                        is Row.Msg -> Bubble(repo, row.item, onOpen = { if (row.item.isImage) viewerId = row.item.id else onOpen(row.item) }, onShare = { onShare(row.item) },
                            onCopy = { onCopy(row.item) }, onDelete = { confirmDelete = row.item })
                    }
                }
            }
        }
        Composer(onSend = { repo.addText(it) }, onAttach = onAttach)
    }
    viewerId?.let { id ->
        val images = items.filter { it.isImage && it.state != State.FAILED }
        if (images.none { it.id == id }) viewerId = null
        else ImageViewer(repo, images, id, onShare = onShare, onClose = { viewerId = null })
    }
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

@Composable
private fun TopBar(status: SyncStatus, onSettings: () -> Unit, onSync: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Accent).windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Scratch Pad", Modifier.weight(1f), color = Color.White, fontSize = 20.sp)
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
        TextButton(onSync) { Text("↻", color = Color.White, fontSize = 20.sp) }
        TextButton(onSettings) { Text("⚙", color = Color.White, fontSize = 20.sp) }
    }
}

@Composable
private fun Composer(onSend: (String) -> Unit, onAttach: () -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        TextButton(onAttach) { Text("📎", fontSize = 22.sp) }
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
        FilledIconButton({ if (text.isNotBlank()) { onSend(text); text = "" } }, Modifier.padding(start = 6.dp, bottom = 4.dp)) {
            Text("➤", color = Color.White)
        }
    }
}

@Composable
private fun SettingsDialog(repo: Repo, required: Boolean, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf(repo.serverUrl.value) }
    var token by remember { mutableStateOf(repo.token.value) }
    AlertDialog(
        onDismissRequest = { if (!required) onDismiss() },
        title = { Text(if (required) "Sign in" else "Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(url, { url = it }, label = { Text("Server") }, singleLine = true)
                OutlinedTextField(token, { token = it }, label = { Text("Access token") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = {
            TextButton({ repo.saveSettings(url, token); onDismiss() }, enabled = token.isNotBlank()) { Text("Save") }
        },
        dismissButton = if (required) null else ({ TextButton(onDismiss) { Text("Cancel") } }),
    )
}
