package com.dovgro.dovscratchpad.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dovgro.dovscratchpad.data.Item
import com.dovgro.dovscratchpad.data.Photo
import com.dovgro.dovscratchpad.data.Repo
import com.dovgro.dovscratchpad.data.State
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

private val EDITED_FORMAT = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

/** Decodes an image file, downsampled so its longer side is about [maxDim] px, honouring EXIF rotation. */
suspend fun decodeBitmap(file: File, maxDim: Int): Bitmap? = withContext(Dispatchers.IO) {
    try {
        decodeSvg(file, maxDim)?.let { return@withContext it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
        var bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return@withContext null
        val o = Photo.orientation(file)
        if (o != 1) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Photo.orientationMatrix(o), true)
        bmp
    } catch (e: Exception) {
        null
    }
}

/** Renders an SVG file onto a transparent bitmap whose longer side is [maxDim] px; null when the file is not an SVG. */
private fun decodeSvg(file: File, maxDim: Int): Bitmap? {
    val head = file.inputStream().use { it.readNBytes(1024) }.toString(Charsets.UTF_8)
    if (!head.contains("<svg")) return null
    val svg = file.inputStream().use { com.caverock.androidsvg.SVG.getFromInputStream(it) }
    var w = svg.documentWidth
    var h = svg.documentHeight
    if (w <= 0f || h <= 0f) {
        val vb = svg.documentViewBox
        w = vb?.width() ?: 0f
        h = vb?.height() ?: 0f
    }
    if (w <= 0f || h <= 0f) { w = 512f; h = 512f }
    if (svg.documentViewBox == null) svg.setDocumentViewBox(0f, 0f, w, h)   // so that resizing scales the drawing
    val k = maxDim / maxOf(w, h)
    val bmp = Bitmap.createBitmap(maxOf(1, (w * k).toInt()), maxOf(1, (h * k).toInt()), Bitmap.Config.ARGB_8888)
    svg.setDocumentWidth(bmp.width.toFloat()); svg.setDocumentHeight(bmp.height.toFloat())
    svg.renderToCanvas(android.graphics.Canvas(bmp))
    return bmp
}

/** Forgets the decoded pictures (called when decrypted copies are dropped). */
fun clearThumbs() = thumbs.evictAll()

/**
 * The picture for a bubble. A concealed (encrypted, not yet revealed) image gets a blurred stand-in: it is shrunk to about
 * 20 px, which the display scales up smoothly. The full-size picture is not kept for it.
 */
private suspend fun loadThumb(repo: Repo, item: Item): Bitmap? = withContext(Dispatchers.IO) {
    val key = if (item.concealed) "b:" + item.id else item.id
    thumbs.get(key)?.let { return@withContext it }
    try {
        val full = decodeBitmap(repo.ensureBlob(item), if (item.concealed) 96 else 900) ?: return@withContext null
        if (!item.concealed) return@withContext full.also { thumbs.put(key, it) }
        val k = 20f / maxOf(full.width, full.height)
        Bitmap.createScaledBitmap(full, maxOf(1, (full.width * k).toInt()), maxOf(1, (full.height * k).toInt()), true)
            .also { thumbs.put(key, it) }
    } catch (e: Exception) {
        null
    }
}

@Composable
private fun Thumb(repo: Repo, item: Item, onClick: () -> Unit, onLongClick: () -> Unit) {
    val key = if (item.concealed) "b:" + item.id else item.id
    var bmp by remember(item.id, item.concealed) { mutableStateOf(thumbs.get(key)) }
    LaunchedEffect(item.id, item.concealed) { if (bmp == null) bmp = loadThumb(repo, item) }
    val b = bmp
    val shape = RoundedCornerShape(8.dp)
    if (b != null && item.concealed) {
        Box(Modifier.width(240.dp).clip(shape).combinedClickable(onClick = onClick, onLongClick = onLongClick), contentAlignment = Alignment.Center) {
            Image(b.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 360.dp), contentScale = ContentScale.Crop)
            Text("🔒 tap to reveal", color = Color.White, fontSize = 14.sp, modifier = Modifier.background(Color(0x66000000), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
        }
    } else if (b == null) {
        Box(Modifier.width(240.dp).height(140.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            Text(item.name ?: "", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
    } else {
        Image(b.asImageBitmap(), item.name, Modifier.width(240.dp).heightIn(max = 360.dp).clip(shape).combinedClickable(onClick = onClick, onLongClick = onLongClick),
            contentScale = ContentScale.Fit)
    }
}

fun humanSize(n: Long): String {
    if (n < 1024) return "$n B"
    var v = n / 1024.0
    for (u in listOf("KB", "MB", "GB")) {
        if (v < 1024 || u == "GB") return if (v < 10) "%.1f %s".format(v, u) else "%.0f %s".format(v, u)
        v /= 1024
    }
    return ""
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Bubble(
    repo: Repo, item: Item,
    onOpen: () -> Unit, onShare: () -> Unit, onCopy: () -> Unit, onCopyImage: () -> Unit, onSave: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onUnlock: () -> Unit = {}, onToggleEncrypt: () -> Unit = {}, onReveal: () -> Unit = {}, onHide: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    var linkUrl by remember { mutableStateOf<String?>(null) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val time = remember(item.createdAt) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(item.createdAt)) }
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp)) {
        Surface(
            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 1.dp,
            modifier = Modifier.widthIn(max = 340.dp).alpha(if (item.state == State.PENDING_ADD) 0.6f else 1f)
                .combinedClickable(onClick = {}, onLongClick = { linkUrl = null; menu = true }),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).width(IntrinsicSize.Max)) {
                if (item.isFile) {
                    if (item.isImage) Thumb(repo, item, if (item.concealed) onReveal else onOpen, onLongClick = { linkUrl = null; menu = true })
                    else if (item.isAudio && item.state != State.FAILED && !item.sha256.isNullOrEmpty()) AudioInline(repo, item, onLongClick = { linkUrl = null; menu = true })
                    else Row(Modifier.fillMaxWidth().combinedClickable(
                            onClick = if (item.locked) onUnlock else if (item.concealed) onReveal else onOpen,
                            onLongClick = { linkUrl = null; menu = true }).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (item.locked || item.concealed) "🔒" else if (item.isVideo) "▶" else if (item.isAudio) "🎵" else "📄", fontSize = 24.sp)
                        Text(item.name ?: "file", color = MaterialTheme.colorScheme.primary,
                            style = TextStyle(textDirection = TextDirection.Content))
                    }
                    Spacer(Modifier.height(4.dp))
                }
                if (item.locked && !item.isFile) Text("🔒 «encrypted»" + if (repo.canEncrypt) " (wrong password?)" else if (repo.vaultEnabled.value) " (tap to unlock)" else " (set the encryption password in the settings)",
                    modifier = Modifier.clickable(enabled = !repo.canEncrypt && repo.vaultEnabled.value, onClick = onUnlock),
                    fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (item.concealed && !item.isFile) Text("🔒 «encrypted» (tap to reveal)", modifier = Modifier.clickable(onClick = onReveal),
                    fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                item.text?.let { MarkdownText(it, onLongClick = { url -> linkUrl = url; menu = true }) }
                item.editedAt?.let {
                    Text("edited at " + EDITED_FORMAT.format(Date(it)), fontSize = 12.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = TextStyle(textDirection = TextDirection.Ltr))
                }
                Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    val meta = buildString {
                        if (item.encrypted && !item.locked) append("🔒  ")
                        append(time)
                        if (item.isFile) append("  ·  ").append(humanSize(item.size))
                        when (item.state) {
                            State.PENDING_ADD -> append("  ·  sending…")
                            State.FAILED -> append("  ·  failed")
                        }
                    }
                    Text(meta, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = TextStyle(textDirection = TextDirection.Ltr))
                }
            }
            DropdownMenu(menu, { menu = false }) {
                linkUrl?.let { u ->
                    DropdownMenuItem({ Text("Open link") }, { menu = false; runCatching { uriHandler.openUri(u) } })
                    DropdownMenuItem({ Text("Copy link") }, { menu = false; clipboard.setText(androidx.compose.ui.text.AnnotatedString(u)) })
                }
                if (item.concealed) DropdownMenuItem({ Text("Reveal") }, { menu = false; onReveal() })
                else if (item.locked) { if (repo.vaultEnabled.value && !repo.canEncrypt) DropdownMenuItem({ Text("Unlock") }, { menu = false; onUnlock() }) }
                else {
                    if (!item.text.isNullOrEmpty()) DropdownMenuItem({ Text("Copy text") }, { menu = false; onCopy() })
                    if (item.isImage && item.state != State.FAILED) DropdownMenuItem({ Text("Copy image") }, { menu = false; onCopyImage() })
                    if (item.isVideo && item.state != State.FAILED) DropdownMenuItem({ Text("Play") }, { menu = false; onOpen() })
                    if (item.isFile && item.state != State.FAILED && !item.isImage && !item.isVideo) DropdownMenuItem({ Text("Open") }, { menu = false; onOpen() })
                    if (item.isFile && item.state != State.FAILED) DropdownMenuItem({ Text("Save as…") }, { menu = false; onSave() })
                    val editable = item.state == State.SYNCED || item.state == State.PENDING_EDIT
                    if (item.isFile) {
                        if (item.state == State.SYNCED && !item.isMedia)
                            DropdownMenuItem({ Text(if (item.fileEncrypted) "Remove encryption" else "Encrypt 🔒") }, { menu = false; onToggleEncrypt() })
                    } else if (!item.text.isNullOrEmpty() && editable)
                        DropdownMenuItem({ Text(if (item.encrypted) "Remove encryption" else "Encrypt 🔒") }, { menu = false; onToggleEncrypt() })
                    if (item.encrypted) DropdownMenuItem({ Text("Hide 🔒") }, { menu = false; onHide() })
                    if (item.state != State.FAILED) DropdownMenuItem({ Text("Share") }, { menu = false; onShare() })
                    if (editable) DropdownMenuItem({ Text("Edit…") }, { menu = false; onEdit() })
                }
                DropdownMenuItem({ Text("Delete") }, { menu = false; onDelete() })
            }
        }
    }
}
