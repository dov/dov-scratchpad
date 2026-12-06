package com.dovgro.dovscratchpad.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.dovgro.dovscratchpad.Config
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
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
    /** The encryption password while it is known (empty when none is set, or locked behind the fingerprint). */
    val encPassword = MutableStateFlow(prefs.getString("enc_password", "") ?: "")
    /** True when the password is kept encrypted by a fingerprint-protected key instead of in the clear. */
    val vaultEnabled = MutableStateFlow(prefs.contains("vault_ct"))
    private var backgroundedAt = 0L

    private val crypto = Crypto(salt())
    val canEncrypt get() = crypto.hasPassword

    /** This device's random encryption salt, made once. */
    private fun salt(): ByteArray {
        prefs.getString("enc_salt", null)?.let { return java.util.Base64.getDecoder().decode(it) }
        return ByteArray(16).also {
            java.security.SecureRandom().nextBytes(it)
            prefs.edit().putString("enc_salt", java.util.Base64.getEncoder().encodeToString(it)).apply()
        }
    }

    private val syncLock = Mutex()
    @Volatile private var syncAgain = false

    /** When on, new images and documents (and text) are sent encrypted. Set by the 🔒 toggle in the composer. */
    val encryptNew = MutableStateFlow(false)
    /** Counts the times decrypted copies were dropped (lock, hide): the UI clears its picture cache then. */
    val wipes = MutableStateFlow(0)

    private val revealed = HashSet<String>()   // ids of encrypted messages currently shown (declared before init, which reloads)

    init {
        File(ctx.filesDir, "outbox").mkdirs()
        wipePlain()                               // decrypted copies from a previous run
        crypto.setPassword(encPassword.value)
        reload()                                  // plain messages show at once...
        scope.launch { crypto.warm(); reload() }  // ...encrypted ones once the key is derived
    }

    fun saveSettings(url: String, tok: String) {
        val u = url.trim().ifEmpty { Config.DEFAULT_SERVER }
        prefs.edit().putString("url", u).putString("token", tok.trim()).apply()
        if (u != serverUrl.value) db.since = 0   // a different server has different sequence numbers
        serverUrl.value = u
        token.value = tok.trim()
        syncAsync()
    }

    private fun b64(b: ByteArray) = java.util.Base64.getEncoder().encodeToString(b)

    /** Uses [pw] now (a changed password re-locks or unlocks the messages). */
    private fun applyPassword(pw: String) {
        wipePlain()
        encPassword.value = pw
        crypto.setPassword(pw)
        reload()
        scope.launch { crypto.warm(); reload() }
    }

    /**
     * Sets the encryption password. With [vault] (iv and ciphertext of the password under the fingerprint-protected
     * key) it is not stored in the clear; without, it is. A blank [pw] removes it.
     */
    fun setPassword(pw: String, vault: Pair<ByteArray, ByteArray>? = null) {
        val e = prefs.edit()
        if (pw.isNotEmpty() && vault != null) {
            e.remove("enc_password").putString("vault_iv", b64(vault.first)).putString("vault_ct", b64(vault.second))
        } else {
            e.remove("vault_iv").remove("vault_ct")
            if (pw.isEmpty()) e.remove("enc_password") else e.putString("enc_password", pw)
        }
        e.apply()
        vaultEnabled.value = pw.isNotEmpty() && vault != null
        applyPassword(pw)
    }

    /** The stored (iv, ciphertext) of the fingerprint-protected password, if any. */
    fun vaultBlob(): Pair<ByteArray, ByteArray>? {
        val d = java.util.Base64.getDecoder()
        val iv = prefs.getString("vault_iv", null) ?: return null
        val ct = prefs.getString("vault_ct", null) ?: return null
        return d.decode(iv) to d.decode(ct)
    }

    /** The fingerprint check passed: use the password until [lock]. */
    fun unlock(pw: String) = applyPassword(pw)

    /** The key stored for the fingerprint can no longer be used (a fingerprint was added): forget it. */
    fun dropVault() {
        prefs.edit().remove("vault_iv").remove("vault_ct").apply()
        vaultEnabled.value = false
        applyPassword("")
        messages.tryEmit("Fingerprints changed: enter the encryption password again in the settings")
    }

    /** Forgets the in-memory password again (only when a fingerprint can bring it back). */
    fun lock() { synchronized(revealed) { revealed.clear() }; if (vaultEnabled.value && encPassword.value.isNotEmpty()) applyPassword("") else wipes.value++ }

    /** Called when the app leaves or returns to the foreground: locks after [LOCK_AFTER_MS] away. */
    fun backgrounded() { hideAll(); backgroundedAt = android.os.SystemClock.elapsedRealtime() }
    fun foregrounded() {
        if (backgroundedAt != 0L && android.os.SystemClock.elapsedRealtime() - backgroundedAt >= LOCK_AFTER_MS) lock()
        backgroundedAt = 0L
    }

    private fun api() = Api(serverUrl.value, token.value)
    private fun reload() { items.value = db.visible().map(::view) }

    /** What the UI shows: encrypted text is decrypted here and only here; the database keeps the ciphertext. */
    private fun view(it: Item): Item {
        if (it.isFile && Crypto.isEncryptedFile(it.text)) return viewFile(it)
        if (!Crypto.isEncrypted(it.text)) return it
        val t = if (crypto.hasPassword) crypto.decrypt(it.text!!) else null
        val shown = synchronized(revealed) { it.id in revealed }
        return it.copy(text = if (shown) t else null, encrypted = true, locked = t == null, concealed = t != null && !shown)
    }

    /** An encrypted file: the server's item has a dummy name and type; the real ones are in the encrypted [Item.text]. */
    private fun viewFile(it: Item): Item {
        val json = if (crypto.hasPassword) crypto.decrypt(it.text!!) else null
        val meta = try { json?.let { j -> JSONObject(j) } } catch (e: Exception) { null }
            ?: return it.copy(text = null, name = "encrypted file", mime = "application/octet-stream", encrypted = true, locked = true, fileEncrypted = true)
        val shown = synchronized(revealed) { it.id in revealed }
        return it.copy(
            name = if (shown) meta.optString("name", "file") else "«encrypted»",
            mime = meta.optString("mime", "application/octet-stream"),
            size = meta.optLong("size", it.size),
            text = if (shown) meta.optString("note").ifEmpty { null } else null,
            encrypted = true, concealed = !shown, fileEncrypted = true,
        )
    }

    /** Drops what was decrypted to disk (pictures, files made ready for opening or sharing). */
    private fun wipePlain() {
        File(ctx.cacheDir, "plain").deleteRecursively()
        File(ctx.cacheDir, "exports").deleteRecursively()
        wipes.value++
    }

    /** Encrypted messages show a placeholder until revealed; they are hidden again when the app goes to the background. */
    fun reveal(id: String) { synchronized(revealed) { revealed += id }; reload() }
    fun hide(id: String) { synchronized(revealed) { revealed -= id }; reload(); wipes.value++ }
    private fun hideAll() { if (synchronized(revealed) { revealed.isNotEmpty().also { revealed.clear() } }) { reload(); wipes.value++ } }

    // ------------------------------------------------------------------ local changes
    fun addText(text: String, encrypt: Boolean = false) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (encrypt && !crypto.hasPassword) { messages.tryEmit("Set an encryption password in the settings first"); return }
        db.insert(Item(id = UUID.randomUUID().toString(), kind = "text", text = if (encrypt) crypto.encrypt(t) else t,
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
                val note = caption?.trim()?.ifEmpty { null }
                if (encryptNew.value) {
                    encryptRefusal(mime, size)?.let { out.delete(); messages.tryEmit(it); return@withContext }
                    db.insert(encryptedFileItem(id, out, name, mime, size, note, System.currentTimeMillis()))
                } else db.insert(Item(id = id, kind = "file", text = note, name = name, mime = mime,
                    size = size, sha256 = sha, createdAt = System.currentTimeMillis(),
                    state = State.PENDING_ADD, localPath = out.path))
                reload(); syncAsync()
            } catch (e: FileTooLarge) {
                out.delete(); messages.tryEmit("${e.message} is too large (max 100 MB)")
            } catch (e: Exception) {
                out.delete(); messages.tryEmit("Could not read the file: ${e.message}")
            }
        }

    /** Why a file cannot be sent encrypted right now, or null when it can. */
    private fun encryptRefusal(mime: String, size: Long): String? = when {
        !crypto.hasPassword ->
            if (vaultEnabled.value) "Unlock first (tap a 🔒 message), then send again" else "Set an encryption password in the settings first"
        mime.startsWith("audio/") || mime.startsWith("video/") -> "Voice, audio and video cannot be encrypted yet: turn off 🔒 to send this"
        size > ENC_MAX_BYTES -> "Encrypted files can be at most 32 MB for now"
        else -> null
    }

    /**
     * Encrypts the file at [file] in place and describes it as an item: the server sees a dummy name and type, and the
     * real name, type, size and note travel encrypted in [Item.text] (prefix `sp-encf1:`).
     */
    private fun encryptedFileItem(id: String, file: File, name: String, mime: String, size: Long, note: String?, createdAt: Long): Item {
        val blob = crypto.encryptBytes(file.readBytes())
        file.writeBytes(blob)
        val meta = JSONObject().put("name", name).put("mime", mime).put("size", size).apply { if (note != null) put("note", note) }
        return Item(id = id, kind = "file", text = crypto.encrypt(meta.toString(), Crypto.FILE_PREFIX), name = "encrypted",
            mime = "application/octet-stream", size = blob.size.toLong(),
            sha256 = MessageDigest.getInstance("SHA-256").digest(blob).joinToString("") { "%02x".format(it) },
            createdAt = createdAt, state = State.PENDING_ADD, localPath = file.path)
    }

    /**
     * Encrypts an existing image or document, or turns it back into a plain one. The file's contents change, so this makes a
     * new message with the same date and removes the old one (other devices see one disappear and one appear).
     */
    suspend fun reencode(view: Item, encrypt: Boolean) = withContext(Dispatchers.IO) {
        val cur = db.get(view.id) ?: return@withContext
        if (!cur.isFile || cur.state != State.SYNCED || view.locked) return@withContext
        if (encrypt == view.fileEncrypted) return@withContext
        val meta: Triple<String, String, String?> = when {
            Crypto.isEncryptedFile(cur.text) -> {
                val j = JSONObject(crypto.decrypt(cur.text!!) ?: return@withContext)
                Triple(j.optString("name", "file"), j.optString("mime", "application/octet-stream"), j.optString("note").ifEmpty { null })
            }
            Crypto.isEncrypted(cur.text) -> Triple(cur.name ?: "file", cur.mime ?: "application/octet-stream", crypto.decrypt(cur.text!!) ?: return@withContext)
            else -> Triple(cur.name ?: "file", cur.mime ?: "application/octet-stream", cur.text)
        }
        val (name, mime, note) = meta
        if (encrypt) encryptRefusal(mime, cur.size)?.let { messages.tryEmit(it); return@withContext }
        val id = UUID.randomUUID().toString()
        val out = File(ctx.filesDir, "outbox/$id")
        try {
            ensureBlob(view).copyTo(out, overwrite = true)                 // the plain contents
            val size = out.length()
            val item = if (encrypt) encryptedFileItem(id, out, name, mime, size, note, cur.createdAt)
            else Item(id = id, kind = "file", text = note, name = name, mime = mime, size = size,
                sha256 = MessageDigest.getInstance("SHA-256").digest(out.readBytes()).joinToString("") { "%02x".format(it) },
                createdAt = cur.createdAt, state = State.PENDING_ADD, localPath = out.path)
            db.insert(item)
            db.setState(cur.id, State.PENDING_DELETE)
            reload(); syncAsync()
        } catch (e: Exception) {
            out.delete(); messages.tryEmit("Could not ${if (encrypt) "encrypt" else "decrypt"} the file: ${e.message}")
        }
    }

    /** An encrypted file's name and note live inside its encrypted text; edit them there. */
    private fun editEncryptedFile(cur: Item, newText: String?, newName: String?) {
        val meta = try { JSONObject(crypto.decrypt(cur.text!!) ?: return) } catch (e: Exception) { return }
        val oldName = meta.optString("name", "file")
        var n = (newName ?: oldName).trim().replace('/', '_').ifEmpty { oldName }
        val ext = oldName.substringAfterLast('.', "")
        if (ext.isNotEmpty() && !n.contains('.')) n += ".$ext"
        val note = newText?.trim()?.ifEmpty { null }
        if (n == oldName && note == meta.optString("note").ifEmpty { null }) return
        meta.put("name", n)
        if (note == null) meta.remove("note") else meta.put("note", note)
        db.setEdit(cur.id, crypto.encrypt(meta.toString(), Crypto.FILE_PREFIX), cur.name, System.currentTimeMillis())
        reload(); syncAsync()
    }

    /**
     * Edits a message: its text, or for a file its name and note. The edit is stamped with the time it was made
     * (shown as "edited at ..."), and sent to the server on the next sync.
     */
    fun edit(item: Item, newText: String?, newName: String? = null, encrypt: Boolean = item.encrypted) {
        val cur = db.get(item.id) ?: return
        if (cur.state != State.SYNCED && cur.state != State.PENDING_EDIT) return
        if (item.locked || item.concealed) return                        // its text is not known here: saving would destroy it
        if (cur.isFile && Crypto.isEncryptedFile(cur.text)) return editEncryptedFile(cur, newText, newName)
        val text = newText?.trim()?.ifEmpty { null }
        if (encrypt && text != null && !crypto.hasPassword) { messages.tryEmit("Set an encryption password in the settings first"); return }
        var name = cur.name
        if (cur.isFile) {
            val oldName = cur.name ?: "file"
            var n = (newName ?: oldName).trim().replace('/', '_').ifEmpty { oldName }
            val ext = oldName.substringAfterLast('.', "")
            if (ext.isNotEmpty() && !n.contains('.')) n += ".$ext"     // keep the extension so Open / Save as still work
            name = n
        } else if (text == null) return                                  // a text message cannot be emptied
        val wasEncrypted = Crypto.isEncrypted(cur.text)
        val curPlain = if (wasEncrypted) crypto.decrypt(cur.text!!) else cur.text
        if (text == curPlain && name == cur.name && (encrypt && text != null) == wasEncrypted) return
        if (encrypt && text != null && !wasEncrypted) synchronized(revealed) { revealed -= cur.id }   // newly encrypted: hide it at once
        db.setEdit(cur.id, if (encrypt && text != null) crypto.encrypt(text) else text, name, System.currentTimeMillis())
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
        val raw = fetchBlob(item)
        if (!item.fileEncrypted) return@withContext raw
        // An encrypted file is decrypted to a copy that is dropped again when the app locks or restarts.
        val plain = File(ctx.cacheDir, "plain/${item.sha256}")
        synchronized(this@Repo) {
            if (!plain.exists()) {
                val bytes = crypto.decryptBytes(raw.readBytes()) ?: throw IOException("cannot decrypt (wrong password?)")
                plain.parentFile?.mkdirs()
                plain.writeBytes(bytes)
            }
        }
        plain
    }

    private suspend fun fetchBlob(item: Item): File = withContext(Dispatchers.IO) {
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
        const val LOCK_AFTER_MS = 5 * 60 * 1000L
        private const val ENC_MAX_BYTES = 32L * 1024 * 1024   // encrypted files are handled in memory
        @Volatile private var inst: Repo? = null
        fun get(ctx: Context): Repo = inst ?: synchronized(this) { inst ?: Repo(ctx).also { inst = it } }
    }
}
