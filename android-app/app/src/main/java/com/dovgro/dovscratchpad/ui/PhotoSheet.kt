package com.dovgro.dovscratchpad.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Permissions that let us list the phone's photos (on Android 14+ the user may share only a selection). */
private fun photoPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun canReadPhotos(ctx: Context) =
    photoPermissions().any { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

private fun recentPhotos(ctx: Context, limit: Int = 300): List<Uri> {
    val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val args = Bundle().apply {
        putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DATE_ADDED))
        putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, limit)
    }
    val out = ArrayList<Uri>()
    ctx.contentResolver.query(base, arrayOf(MediaStore.Images.Media._ID), args, null)?.use {
        while (it.moveToNext()) out += ContentUris.withAppendedId(base, it.getLong(0))
    }
    return out
}

private fun thumbnail(ctx: Context, uri: Uri): Bitmap? = try {
    if (Build.VERSION.SDK_INT >= 29) ctx.contentResolver.loadThumbnail(uri, Size(360, 360), null)
    else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 360 && bounds.outHeight / (sample * 2) >= 360) sample *= 2
        val bmp = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
        val deg = ctx.contentResolver.openInputStream(uri)?.use {
            when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
            }
        } ?: 0f
        if (bmp != null && deg != 0f) Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true) else bmp
    }
} catch (e: Exception) { null }

/**
 * Like the attach sheet of Telegram and WhatsApp: a pane that can be dragged taller, whose first tile is the live
 * camera (tap to open the camera) followed by the most recent pictures on the phone (tap to send one).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoSheet(onDismiss: () -> Unit, onCamera: () -> Unit, onPick: (Uri) -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(canReadPhotos(ctx)) }
    var asked by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = canReadPhotos(ctx); asked = true
    }
    LaunchedEffect(Unit) { if (!granted) request.launch(photoPermissions()) }
    val photos by produceState<List<Uri>>(emptyList(), granted) {
        value = if (granted) withContext(Dispatchers.IO) { try { recentPhotos(ctx) } catch (e: Exception) { emptyList() } } else emptyList()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        LazyVerticalGrid(
            GridCells.Fixed(3), Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "camera") { LiveCameraTile(onCamera, Modifier.aspectRatio(1f)) }
            items(photos, key = { it.toString() }) { uri -> PhotoTile(uri, Modifier.aspectRatio(1f).clickable { onPick(uri) }) }
            if (!granted && asked) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(2) }) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Allow access to your photos to see them here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton({ request.launch(photoPermissions()) }) { Text("Allow") }
                }
            }
        }
    }
}

@Composable
private fun PhotoTile(uri: Uri, modifier: Modifier) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, uri) { value = withContext(Dispatchers.IO) { thumbnail(ctx, uri) } }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant).semantics { contentDescription = "Photo" }) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** A live view of the back camera; tapping it asks to open the full camera. */
@Composable
private fun LiveCameraTile(onClick: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    var c = ctx
    while (c is android.content.ContextWrapper && c !is ComponentActivity) c = c.baseContext     // inside a dialog the context is wrapped
    val owner = c as ComponentActivity
    val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    Box(modifier.background(Color(0xFF202020)), contentAlignment = Alignment.Center) {
        if (granted) {
            val view = remember {
                PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; scaleType = PreviewView.ScaleType.FILL_CENTER }
            }
            var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
            LaunchedEffect(Unit) { provider = try { ProcessCameraProvider.getInstance(ctx).await(ctx) } catch (e: Exception) { null } }
            DisposableEffect(provider) {
                val p = provider
                if (p != null) try {
                    p.unbindAll()
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                } catch (e: Exception) { /* no camera: leave the dark tile */ }
                onDispose { p?.unbindAll() }          // release the camera as soon as the sheet goes away
            }
            AndroidView({ view }, Modifier.fillMaxSize())
        } else {
            Text("Camera", color = Color.White)
        }
        Box(Modifier.fillMaxSize().clickable(onClick = onClick).semantics { contentDescription = "Open the camera" })
    }
}
