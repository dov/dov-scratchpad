package com.dovgro.dovscratchpad.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Local cache of the server's items plus the outbox (items whose [Item.state] is not SYNCED). */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "scratchpad.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE items (
            id TEXT PRIMARY KEY, seq INTEGER NOT NULL DEFAULT 0, kind TEXT NOT NULL,
            text TEXT, name TEXT, mime TEXT, size INTEGER NOT NULL DEFAULT 0, sha256 TEXT,
            created_at INTEGER NOT NULL, state INTEGER NOT NULL DEFAULT 0, local_path TEXT, edited_at INTEGER)""")
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("ALTER TABLE items ADD COLUMN edited_at INTEGER")
    }

    private fun values(it: Item) = ContentValues().apply {
        put("id", it.id); put("seq", it.seq); put("kind", it.kind); put("text", it.text)
        put("name", it.name); put("mime", it.mime); put("size", it.size); put("sha256", it.sha256)
        put("created_at", it.createdAt); put("state", it.state); put("local_path", it.localPath); put("edited_at", it.editedAt)
    }

    private fun item(c: Cursor) = Item(
        id = c.getString(0), seq = c.getLong(1), kind = c.getString(2), text = c.getString(3),
        name = c.getString(4), mime = c.getString(5), size = c.getLong(6), sha256 = c.getString(7),
        createdAt = c.getLong(8), state = c.getInt(9), localPath = c.getString(10),
        editedAt = if (c.isNull(11)) null else c.getLong(11),
    )

    private val cols = "id, seq, kind, text, name, mime, size, sha256, created_at, state, local_path, edited_at"

    fun insert(it: Item) { writableDatabase.insertOrThrow("items", null, values(it)) }

    fun get(id: String): Item? =
        readableDatabase.rawQuery("SELECT $cols FROM items WHERE id=?", arrayOf(id)).use { if (it.moveToFirst()) item(it) else null }

    /** Everything the UI shows (pending deletes are hidden), oldest first. */
    fun visible(): List<Item> =
        readableDatabase.rawQuery("SELECT $cols FROM items WHERE state<>? ORDER BY created_at, id", arrayOf("${State.PENDING_DELETE}"))
            .use { c -> buildList { while (c.moveToNext()) add(item(c)) } }

    fun withState(vararg states: Int): List<Item> =
        readableDatabase.rawQuery(
            "SELECT $cols FROM items WHERE state IN (${states.joinToString(",")}) ORDER BY created_at, id", null,
        ).use { c -> buildList { while (c.moveToNext()) add(item(c)) } }

    fun setState(id: String, state: Int, localPath: String? = null, clearLocal: Boolean = false) {
        val v = ContentValues().apply {
            put("state", state)
            if (clearLocal) putNull("local_path") else if (localPath != null) put("local_path", localPath)
        }
        writableDatabase.update("items", v, "id=?", arrayOf(id))
    }

    /** Stores a local edit and marks it for sending. */
    fun setEdit(id: String, text: String?, name: String?, editedAt: Long) {
        val v = ContentValues().apply { put("text", text); put("name", name); put("edited_at", editedAt); put("state", State.PENDING_EDIT) }
        writableDatabase.update("items", v, "id=?", arrayOf(id))
    }

    fun delete(id: String) { writableDatabase.delete("items", "id=?", arrayOf(id)) }

    fun sha256InUse(sha: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM items WHERE sha256=? LIMIT 1", arrayOf(sha)).use { it.moveToFirst() }

    var since: Long
        get() = readableDatabase.rawQuery("SELECT value FROM meta WHERE key='since'", null)
            .use { if (it.moveToFirst()) it.getString(0).toLong() else 0L }
        set(v) { writableDatabase.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('since', ?)", arrayOf(v.toString())) }

    /**
     * Applies a page of server changes and the new `since` marker atomically.
     * Returns the ids of files whose blobs may now be unreferenced (deleted items).
     */
    fun applyChanges(changes: Changes): List<String> {
        val db = writableDatabase
        val dropped = mutableListOf<String>()
        db.beginTransaction()
        try {
            for (s in changes.items) {
                val local = get(s.id)
                if (s.deleted) {
                    if (local != null) { local.sha256?.let { dropped += it }; delete(s.id) }
                } else if (local == null) {
                    insert(s)
                } else if (local.state != State.PENDING_DELETE && local.state != State.PENDING_EDIT) {
                    // The server's copy wins; keep our outbox file path until it has been moved to the cache.
                    val v = values(s.copy(state = State.SYNCED, localPath = local.localPath))
                    db.update("items", v, "id=?", arrayOf(s.id))
                }
            }
            since = changes.seq
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return dropped
    }
}
