package com.dovgro.dovscratchpad.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Item states in the local database. */
object State {
    const val SYNCED = 0
    const val PENDING_ADD = 1
    const val PENDING_DELETE = 2
    const val FAILED = 3
    const val PENDING_EDIT = 4   // synced, with a local edit not yet sent
}

/** One message: either text, or a file (optionally with a caption in [text]). */
data class Item(
    val id: String,
    val seq: Long = 0,
    val kind: String,           // "text" or "file"
    val text: String? = null,
    val name: String? = null,
    val mime: String? = null,
    val size: Long = 0,
    val sha256: String? = null,
    val createdAt: Long,
    val deleted: Boolean = false,
    val state: Int = State.SYNCED,
    val localPath: String? = null,
    val editedAt: Long? = null,
    /** View only, never stored or sent: the message is encrypted, and [text] holds its decrypted text... */
    val encrypted: Boolean = false,
    /** ...or null when it could not be decrypted (no or wrong password). */
    val locked: Boolean = false,
    /** View only: decryptable, but hidden behind a placeholder until the user reveals it ([text] is null meanwhile). */
    val concealed: Boolean = false,
    /** View only: the file's contents are encrypted too ([name], [mime], [size] and [text] are the real ones, decrypted). */
    val fileEncrypted: Boolean = false,
) {
    val isFile get() = kind == "file"
    val isImage get() = isFile && mime?.startsWith("image/") == true
    val isVideo get() = isFile && mime?.startsWith("video/") == true
    val isAudio get() = isFile && mime?.startsWith("audio/") == true
    val isMedia get() = isVideo || isAudio

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("kind", kind); put("created_at", createdAt)
        if (text != null) put("text", text)
        if (isFile) { put("name", name); put("mime", mime); put("size", size); put("sha256", sha256) }
    }

    companion object {
        fun fromJson(o: JSONObject): Item {
            fun str(k: String) = if (o.isNull(k)) null else o.getString(k)
            return Item(
                id = o.getString("id"), seq = o.getLong("seq"), kind = o.getString("kind"),
                text = str("text"), name = str("name"), mime = str("mime"),
                size = if (o.isNull("size")) 0 else o.getLong("size"),
                sha256 = str("sha256"), createdAt = o.getLong("created_at"),
                deleted = o.optBoolean("deleted"),
                editedAt = if (o.isNull("edited_at")) null else o.getLong("edited_at"),
            )
        }
    }
}

data class Changes(val items: List<Item>, val seq: Long, val more: Boolean)

class ApiException(val code: Int, message: String) : IOException("HTTP $code: $message")

/** Plain-JVM client for the Dov Scratchpad server (see web-app/server/server.py). No android.* here. */
class Api(baseUrl: String, private val token: String) {
    private val base = baseUrl.trim().trimEnd('/')

    private fun open(path: String, method: String, readTimeoutMs: Int = 30_000): HttpURLConnection {
        val c = URL("$base/api/$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = readTimeoutMs
        c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun check(c: HttpURLConnection) {
        val code = c.responseCode
        if (code !in 200..299) {
            val msg = try { c.errorStream?.bufferedReader()?.readText().orEmpty() } catch (_: IOException) { "" }
            c.disconnect()
            throw ApiException(code, msg.take(200))
        }
    }

    private fun json(c: HttpURLConnection): String =
        try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() }

    fun changes(since: Long, limit: Int = 200): Changes {
        val c = open("changes?since=$since&limit=$limit", "GET")
        check(c)
        val o = JSONObject(json(c))
        val arr: JSONArray = o.getJSONArray("items")
        return Changes((0 until arr.length()).map { Item.fromJson(arr.getJSONObject(it)) },
            o.getLong("seq"), o.getBoolean("more"))
    }

    /** Idempotent: re-posting an existing id returns the existing item. */
    fun postItem(item: Item): Item {
        val c = open("items", "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(item.toJson().toString().toByteArray()) }
        check(c)
        return Item.fromJson(JSONObject(json(c)))
    }

    /** Sends an edit (new text and, for files, new name). An empty text clears a file's note. */
    fun putItem(item: Item) {
        val c = open("items/${item.id}", "PUT")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject().put("text", item.text ?: "").put("edited_at", item.editedAt ?: System.currentTimeMillis())
        if (item.isFile) body.put("name", item.name)
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        check(c)
        c.inputStream.use { it.readBytes() }
        c.disconnect()
    }

    fun deleteItem(id: String) {
        val c = open("items/$id", "DELETE")
        check(c)
        c.inputStream.use { it.readBytes() }
        c.disconnect()
    }

    fun putBlob(sha256: String, file: File) {
        val c = open("blobs/$sha256", "PUT", readTimeoutMs = 120_000)
        c.doOutput = true
        c.setFixedLengthStreamingMode(file.length())
        file.inputStream().use { i -> c.outputStream.use { o -> i.copyTo(o, 64 * 1024) } }
        check(c)
        c.inputStream.use { it.readBytes() }
        c.disconnect()
    }

    fun downloadBlob(sha256: String, dest: File) {
        val c = open("blobs/$sha256", "GET", readTimeoutMs = 120_000)
        check(c)
        val part = File(dest.path + ".part")
        part.parentFile?.mkdirs()
        try {
            c.inputStream.use { i -> part.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
            if (!part.renameTo(dest)) throw IOException("cannot move $part")
        } finally {
            part.delete()
            c.disconnect()
        }
    }

    /** Opens the Server-Sent Events stream; read it with [readEvents]. Disconnect the result to stop. */
    fun openEvents(): HttpURLConnection {
        val c = open("events", "GET", readTimeoutMs = 70_000) // the server pings every 25 s
        check(c)
        return c
    }

    companion object {
        /** Blocks, calling [onSeq] for every `data: {"seq": N}` event, until the stream ends or fails. */
        fun readEvents(stream: InputStream, onSeq: (Long) -> Unit) {
            stream.bufferedReader().forEachLine { line ->
                if (line.startsWith("data:")) {
                    val seq = try { JSONObject(line.substring(5)).getLong("seq") } catch (_: Exception) { -1 }
                    onSeq(seq)
                }
            }
        }
    }
}
