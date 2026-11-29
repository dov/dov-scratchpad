package com.dovgro.scratchpad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dovgro.scratchpad.data.Item
import com.dovgro.scratchpad.data.Repo
import com.dovgro.scratchpad.data.SyncWorker
import com.dovgro.scratchpad.ui.ChatScreen
import com.dovgro.scratchpad.ui.ScratchPadTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var repo: Repo

    override fun onCreate(savedInstanceState: Bundle?) {
        // The top bar is always dark blue, so the status bar icons are always light.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        repo = Repo.get(this)
        SyncWorker.schedule(this)
        if (savedInstanceState == null) handleIntent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repo.syncAsync()
                launch { repo.listen() }                       // live updates while visible
                repo.messages.collect { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() }
            }
        }

        setContent {
            ScratchPadTheme {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    lifecycleScope.launch { uris.forEach { repo.addUri(it) } }
                }
                ChatScreen(
                    repo,
                    onAttach = { picker.launch(arrayOf("*/*")) },
                    onOpen = { open(it) },
                    onShare = { share(it) },
                    onCopy = { copy(it) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** "Share to Scratch Pad": text, one file or several files (text becomes the caption of a single file). */
    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val uris: List<Uri> = if (intent.action == Intent.ACTION_SEND) {
            listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            )
        } else {
            (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList()
        }
        lifecycleScope.launch {
            if (uris.isEmpty()) {
                if (!text.isNullOrBlank()) repo.addText(text)
            } else {
                uris.forEachIndexed { i, u -> repo.addUri(u, if (uris.size == 1 && i == 0) text else null) }
            }
        }
        setIntent(Intent(this, MainActivity::class.java))   // do not re-handle on recreation
    }

    private fun open(item: Item) {
        lifecycleScope.launch {
            try {
                val uri = repo.exportUri(item)
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mime ?: "*/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: android.content.ActivityNotFoundException) {
                Toast.makeText(this@MainActivity, "No app can open this file", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Could not load the file: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun share(item: Item) {
        lifecycleScope.launch {
            try {
                val send = Intent(Intent.ACTION_SEND)
                if (item.isFile) {
                    val uri = repo.exportUri(item)
                    send.setType(item.mime ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else send.setType("text/plain")
                item.text?.let { send.putExtra(Intent.EXTRA_TEXT, it) }
                startActivity(Intent.createChooser(send, null))
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Could not share: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copy(item: Item) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Scratch Pad", item.text ?: return))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }
}
