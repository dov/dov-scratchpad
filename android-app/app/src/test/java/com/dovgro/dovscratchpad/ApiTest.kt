package com.dovgro.dovscratchpad

import com.dovgro.dovscratchpad.data.Api
import com.dovgro.dovscratchpad.data.ApiException
import com.dovgro.dovscratchpad.data.Item
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs the real web-app/server/server.py and drives the Android API client against it. */
class ApiTest {
    companion object {
        private lateinit var proc: Process
        private lateinit var dataDir: File
        private var port = 0
        private const val TOKEN = "test-token"

        @BeforeClass @JvmStatic fun start() {
            // Unit tests run with the module directory (android-app/app) as the working directory.
            val script = File("../../web-app/server/server.py").canonicalFile
            assertTrue("server not found at $script", script.exists())
            port = ServerSocket(0).use { it.localPort }
            dataDir = Files.createTempDirectory("sp-test").toFile()
            proc = ProcessBuilder("python3", script.path)
                .redirectErrorStream(true)
                .apply { environment().putAll(mapOf("SP_DATA" to dataDir.path, "SP_PORT" to "$port", "SP_TOKEN" to TOKEN)) }
                .start()
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline) {
                try { URL("http://127.0.0.1:$port/").openStream().close(); return } catch (_: Exception) { Thread.sleep(100) }
            }
            fail("server did not start")
        }

        @AfterClass @JvmStatic fun stop() { proc.destroy(); dataDir.deleteRecursively() }
    }

    private fun api(token: String = TOKEN) = Api("http://127.0.0.1:$port", token)
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test fun badTokenIsRejected() {
        val e = runCatching { api("nope").changes(0) }.exceptionOrNull()
        assertTrue(e is ApiException && e.code == 401)
    }

    @Test fun textRoundTripDeleteAndBidi() {
        val a = api()
        val base = a.changes(0).seq
        val id = UUID.randomUUID().toString()
        val text = "שלום hello\n\nשורה שניה"
        val posted = a.postItem(Item(id = id, kind = "text", text = text, createdAt = 42))
        assertEquals(text, posted.text)
        assertEquals(posted.seq, a.postItem(Item(id = id, kind = "text", text = text, createdAt = 42)).seq) // idempotent
        val ch = a.changes(base)
        assertEquals(listOf(id), ch.items.map { it.id })
        assertEquals(text, ch.items[0].text)
        a.deleteItem(id)
        val tomb = a.changes(base).items.single()
        assertTrue(tomb.deleted); assertNull(tomb.text)
        val e = runCatching { a.deleteItem(UUID.randomUUID().toString()) }.exceptionOrNull()
        assertTrue(e is ApiException && e.code == 404)
    }

    @Test fun fileUploadDownload() {
        val a = api()
        val data = ByteArray(300_000) { (it * 31).toByte() }
        val h = sha(data)
        val src = File.createTempFile("upload", ".bin").apply { writeBytes(data); deleteOnExit() }
        val id = UUID.randomUUID().toString()
        val item = Item(id = id, kind = "file", name = "תמונה.jpg", mime = "image/jpeg", size = data.size.toLong(), sha256 = h, createdAt = 1)
        val e = runCatching { a.postItem(item) }.exceptionOrNull()          // blob not uploaded yet
        assertTrue(e is ApiException && e.code == 409)
        a.putBlob(h, src)
        val got = a.postItem(item)
        assertEquals("תמונה.jpg", got.name)
        val dst = File.createTempFile("download", ".bin").apply { delete(); deleteOnExit() }
        a.downloadBlob(h, dst)
        assertArrayEquals(data, dst.readBytes())
        a.deleteItem(id)
    }

    @Test fun eventsReportNewItems() {
        val a = api()
        val conn = a.openEvents()
        val seen = CountDownLatch(2)           // the initial state, then our change
        val t = Thread { try { Api.readEvents(conn.inputStream) { seen.countDown() } } catch (_: Exception) {} }
        t.start()
        Thread.sleep(300)
        a.postItem(Item(id = UUID.randomUUID().toString(), kind = "text", text = "ping", createdAt = 1))
        assertTrue("no SSE event", seen.await(5, TimeUnit.SECONDS))
        conn.disconnect()
    }
}
