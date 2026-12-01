package com.dovgro.scratchpad.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.dovgro.scratchpad.Config
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

enum class SyncStatus { IDLE, SYNCING, OK, OFFLINE, AUTH }

/**
 * The single owner of local data and of talking to the server.
 * Local changes go to the outbox (item state != SYNCED) and are pushed by [sync]; then the
 * server's changes are pulled. [sync] is safe to call from anywhere, any number of times.
 */
class Repo private constructor(context: Context) {
    private val ctx = context.applicationContext
    private val db = Db(ctx)
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val items = MutableStateFlow<List<Item>>(emptyList())
    val status = MutableStateFlow(SyncStatus.IDLE)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    val serverUrl = MutableStateFlow(prefs.getString("url", null) ?: Config.DEFAULT_SERVER)
    val token = MutableStateFlow(prefs.getString("token", "") ?: "")

    private val syncLock = Mutex()
    @Volatile private var syncAgain = false

    init {
        File(ctx.filesDir, "outbox").mkdirs()
        reload()
    }

    fun saveSettings(url: String, tok: String) {
        val u = url.trim().ifEmpty { Config.DEFAULT_SERVER }
        prefs.edit().putString("url", u).putString("token", tok.trim()).apply()
        if (u != serverUrl.value) db.since = 0   // a different server has different sequence numbers
        serverUrl.value = u
        token.value = tok.trim()
        syncAsync()
    }

    private fun api() = Api(serverUrl.value, token.value)
    private fun reload() { items.value = db.visible() }

    // ------------------------------------------------------------------ local changes
    fun addText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        db.insert(Item(id = UUID.randomUUID().toString(), kind = "text", text = t,
            createdAt = System.currentTimeMillis(), state = State.PENDING_ADD))
        reload(); syncAsync()
    }

    /** Copies a shared/picked file into the outbox right away (the URI grant may not last). */
    suspend fun addUri(uri: Uri, caption: String? = null) {
        var name: String? = null
        withContext(Dispatchers.IO) {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0)
            }
        }
        val n = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        addStream(n, ctx.contentResolver.getType(uri), caption) {
            ctx.contentResolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
        }
    }

    /** Adds a file we made ourselves (e.g. a processed camera photo). The caller deletes [file] afterwards. */
    suspend fun addFile(file: File, name: String, mime: String, caption: String? = null) =
        addStream(name, mime, caption) { file.inputStream() }

    private suspend fun addStream(name: String, mimeHint: String?, caption: String?, open: () -> java.io.InputStream) =
        withContext(Dispatchers.IO) {
            val id = UUID.randomUUID().toString()
            val out = File(ctx.filesDir, "outbox/$id")
            try {
                val md = MessageDigest.getInstance("SHA-256")
                var size = 0L
                open().use { i ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            md.update(buf, 0, n); o.write(buf, 0, n); size += n
                            if (size > Config.MAX_FILE_BYTES) throw FileTooLarge(name)
                        }
                    }
                }
                val mime = mimeHint
                    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                    ?: "application/octet-stream"
                val sha = md.digest().joinToString("") { "%02x".format(it) }
                db.insert(Item(id = id, kind = "file", text = caption?.trim()?.ifEmpty { null }, name = name, mime = mime,
                    size = size, sha256 = sha, createdAt = System.currentTimeMillis(),
                    state = State.PENDING_ADD, localPath = out.path))
                reload(); syncAsync()
            } catch (e: FileTooLarge) {
                out.delete(); messages.tryEmit("${e.message} is too large (max 100 MB)")
            } catch (e: Exception) {
                out.delete(); messages.tryEmit("Could not read the file: ${e.message}")
            }
        }

    /**
     * Edits a message: its text, or for a file its name and note. The edit is stamped with the time it was made
     * (shown as "edited at ..."), and sent to the server on the next sync.
     */
    fun edit(item: Item, newText: String?, newName: String? = null) {
        val cur = db.get(item.id) ?: return
        if (cur.state != State.SYNCED && cur.state != State.PENDING_EDIT) return
        val text = newText?.trim()?.ifEmpty { null }
        var name = cur.name
        if (cur.isFile) {
            val oldName = cur.name ?: "file"
            var n = (newName ?: oldName).trim().replace('/', '_').ifEmpty { oldName }
            val ext = oldName.substringAfterLast('.', "")
            if (ext.isNotEmpty() && !n.contains('.')) n += ".$ext"     // keep the extension so Open / Save as still work
            name = n
        } else if (text == null) return                                  // a text message cannot be emptied
        if (text == cur.text && name == cur.name) return
        db.setEdit(cur.id, text, name, System.currentTimeMillis())
        reload(); syncAsync()
    }

    /** Hides the item at once; the server delete happens in the next sync. */
    fun delete(item: Item) {
        val cur = db.get(item.id) ?: return
        db.setState(cur.id, State.PENDING_DELETE)
        reload(); syncAsync()
    }

    // ------------------------------------------------------------------ sync
    fun syncAsync() { scope.launch { sync() } }

    suspend fun sync() {
        if (token.value.isBlank()) { status.value = SyncStatus.AUTH; return }
        syncAgain = true
        if (!syncLock.tryLock()) return          // the running sync will loop again
        try {
            withContext(Dispatchers.IO) {
                status.value = SyncStatus.SYNCING
                try {
                    while (syncAgain) {
                        syncAgain = false
                        val api = api()
                        push(api)
                        pull(api)
                    }
                    status.value = SyncStatus.OK
                } catch (e: ApiException) {
                    status.value = if (e.code == 401) SyncStatus.AUTH else SyncStatus.OFFLINE
                } catch (e: IOException) {
                    status.value = SyncStatus.OFFLINE
                }
                reload()
            }
        } finally {
            syncLock.unlock()
        }
        if (syncAgain) syncAsync()               // a request arrived just as the last loop finished
    }

    private fun push(api: Api) {
        for (it in db.withState(State.PENDING_ADD, State.PENDING_EDIT, State.PENDING_DELETE).sortedBy { it.state == State.PENDING_DELETE }) {
            if (it.state == State.PENDING_EDIT) {
                try { api.putItem(it); db.setState(it.id, State.SYNCED) }
                catch (e: ApiException) {
                    if (e.code == 404 && e.message.orEmpty().contains("no such item")) db.delete(it.id)   // deleted elsewhere meanwhile (an old server without edit support also says 404: keep the edit queued)
                    else if (e.code == 400) db.setState(it.id, State.SYNCED)
                    else throw e
                }
                continue
            }
            if (it.state == State.PENDING_DELETE) {
                try { api.deleteItem(it.id) } catch (e: ApiException) { if (e.code != 404) throw e }
                db.delete(it.id)
                it.localPath?.let { p -> File(p).delete() }
                it.sha256?.let { sha -> dropBlobIfUnused(sha) }
                continue
            }
            try {
                if (it.isFile) {
                    val f = File(it.localPath ?: throw IOException("outbox file missing"))
                    if (!f.exists()) throw ApiException(400, "outbox file missing")
                    api.putBlob(it.sha256!!, f)
                    api.postItem(it)
                    // Keep the bytes as the cached copy so we never download our own upload.
                    val cached = blobFile(it.sha256)
                    cached.parentFile?.mkdirs()
                    if (!f.renameTo(cached)) { f.copyTo(cached, overwrite = true); f.delete() }
                    db.setState(it.id, State.SYNCED, clearLocal = true)
                } else {
                    api.postItem(it)
                    db.setState(it.id, State.SYNCED)
                }
            } catch (e: ApiException) {
                if (e.code in listOf(400, 413)) db.setState(it.id, State.FAILED) else throw e
            }
        }
        reload()
    }

    private fun pull(api: Api) {
        do {
            val ch = api.changes(db.since)
            val dropped = db.applyChanges(ch)
            dropped.forEach { dropBlobIfUnused(it) }
            if (ch.items.isNotEmpty()) reload()
        } while (ch.more)
    }

    private fun dropBlobIfUnused(sha: String) { if (!db.sha256InUse(sha)) blobFile(sha).delete() }

    /** Live updates: blocks while the app is in the foreground, reconnecting with a backoff. */
    suspend fun listen() = withContext(Dispatchers.IO) {
        var backoff = 2_000L
        while (isActive) {
            if (token.value.isBlank()) { delay(2_000); continue }
            try {
                val conn = api().openEvents()
                val h = coroutineContext[Job]!!.invokeOnCompletion { conn.disconnect() }
                try {
                    Api.readEvents(conn.inputStream) { backoff = 2_000L; syncAsync() }
                } finally { h.dispose(); conn.disconnect() }
            } catch (e: ApiException) {
                if (e.code == 401) status.value = SyncStatus.AUTH
            } catch (_: IOException) {
            }
            if (!isActive) break
            delay(backoff)
            backoff = minOf(backoff * 2, 60_000L)
        }
    }

    // ------------------------------------------------------------------ files
    private fun blobFile(sha: String) = File(ctx.cacheDir, "blobs/$sha")
    private val downloads = ConcurrentHashMap<String, Mutex>()

    /** The file's bytes, downloading them on first use. */
    suspend fun ensureBlob(item: Item): File = withContext(Dispatchers.IO) {
        val sha = item.sha256 ?: throw IOException("not a file")
        item.localPath?.let { p -> File(p).takeIf { it.exists() }?.let { return@withContext it } }
        val f = blobFile(sha)
        if (f.exists()) return@withContext f
        downloads.getOrPut(sha) { Mutex() }.withLock {
            if (!f.exists()) api().downloadBlob(sha, f)
        }
        f
    }

    /** A content:// URI named like the original file, for opening or sharing with other apps. */
    suspend fun exportUri(item: Item): Uri {
        val src = ensureBlob(item)
        return withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "exports/${item.id}").apply { mkdirs() }
            val dst = File(dir, (item.name ?: "file").replace('/', '_'))
            if (!dst.exists()) src.copyTo(dst)
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", dst)
        }
    }

    private class FileTooLarge(name: String) : IOException(name)

    companion object {
        @Volatile private var inst: Repo? = null
        fun get(ctx: Context): Repo = inst ?: synchronized(this) { inst ?: Repo(ctx).also { inst = it } }
    }
}
