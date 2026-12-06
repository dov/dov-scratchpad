package com.dovgro.dovscratchpad

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dovgro.dovscratchpad.data.Item
import com.dovgro.dovscratchpad.data.Markdown
import com.dovgro.dovscratchpad.data.Locator
import com.dovgro.dovscratchpad.data.Repo
import com.dovgro.dovscratchpad.data.SyncWorker
import com.dovgro.dovscratchpad.ui.ChatScreen
import com.dovgro.dovscratchpad.ui.DovScratchpadTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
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
            DovScratchpadTheme {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    lifecycleScope.launch { uris.forEach { repo.addUri(it) } }
                }
                ChatScreen(
                    repo,
                    onDocument = { picker.launch(arrayOf("*/*")) },
                    onLocation = { shareLocation() },
                    onOpen = { open(it) },
                    onShare = { share(it) },
                    onCopy = { copy(it) },
                    onCopyImage = { copyImage(it) },
                    onSave = { save(it) },
                )
            }
        }
    }

    override fun onStop() { super.onStop(); repo.backgrounded() }
    override fun onStart() { super.onStart(); repo.foregrounded() }

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) sendLocation()
        else Toast.makeText(this, "Location permission is needed to share your location", Toast.LENGTH_LONG).show()
    }

    /** Asks for location permission if needed, then sends the current position as a message. */
    private fun shareLocation() {
        if (Locator.hasPermission(this)) sendLocation()
        else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun sendLocation() {
        Toast.makeText(this, "Getting your location…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val loc = Locator.current(this@MainActivity)
            if (loc == null) Toast.makeText(this@MainActivity, "Could not get your location. Is location turned on?", Toast.LENGTH_LONG).show()
            else repo.addText(Locator.message(loc))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** "Share to Dov Scratchpad": text, one file or several files (text becomes the caption of a single file). */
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

    /** Puts the picture itself on the clipboard, so it can be pasted into other apps. */
    private fun copyImage(item: Item) {
        lifecycleScope.launch {
            try {
                val uri = repo.exportUri(item)
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(contentResolver, "Dov Scratchpad image", uri))
                Toast.makeText(this@MainActivity, "Image copied", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Could not copy the image: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private var pendingSave: Item? = null
    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { dest ->
        val item = pendingSave.also { pendingSave = null }
        if (dest == null || item == null) return@registerForActivityResult
        lifecycleScope.launch {
            try {
                val src = repo.ensureBlob(item)
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(dest)?.use { out -> src.inputStream().use { it.copyTo(out) } }
                        ?: throw java.io.IOException("cannot write there")
                }
                Toast.makeText(this@MainActivity, "Saved", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Could not save: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** "Save as…": lets the user pick where on the device to put a copy of the file. */
    private fun save(item: Item) {
        pendingSave = item
        saveAs.launch(item.name ?: "file")
    }

    private fun copy(item: Item) {
        val cm = getSystemService(ClipboardManager::class.java)
        val raw = item.text ?: return
        val blocks = Markdown.parse(raw)
        // Rich targets (mail, documents) take the HTML; plain-text targets get the Markdown source as written.
        cm.setPrimaryClip(
            if (Markdown.hasFormatting(blocks)) ClipData.newHtmlText("Dov Scratchpad", raw, Markdown.toHtml(blocks))
            else ClipData.newPlainText("Dov Scratchpad", raw)
        )
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }
}
