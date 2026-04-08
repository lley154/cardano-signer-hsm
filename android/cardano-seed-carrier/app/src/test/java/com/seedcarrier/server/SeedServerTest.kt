package com.seedcarrier.server

import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeedServerTest {

    private var server: SeedServer? = null

    @After
    fun tearDown() {
        try { server?.stop() } catch (_: Exception) {}
    }

    private fun createServer(
        mnemonic: String = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about",
        passphrase: String = "testpass",
        token: String = "test-token-123",
        onComplete: (Boolean, String) -> Unit = { _, _ -> },
        timeoutMs: Long = 10_000L,
    ): SeedServer {
        val s = SeedServer(
            mnemonic = mnemonic.toCharArray(),
            passphrase = passphrase,
            token = token,
            onComplete = onComplete,
            timeoutMs = timeoutMs,
        )
        server = s
        return s
    }

    private fun httpGet(path: String, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val conn = URL("http://127.0.0.1:${SeedServer.PORT}$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }

            val code = conn.responseCode
            val body = try {
                conn.inputStream.bufferedReader().readText()
            } catch (_: Exception) {
                conn.errorStream?.bufferedReader()?.readText() ?: ""
            }
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPost(path: String, body: String = ""): Pair<Int, String> {
        val conn = URL("http://127.0.0.1:${SeedServer.PORT}$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.doOutput = true
            conn.outputStream.write(body.toByteArray())

            val code = conn.responseCode
            val respBody = try {
                conn.inputStream.bufferedReader().readText()
            } catch (_: Exception) {
                conn.errorStream?.bufferedReader()?.readText() ?: ""
            }
            return code to respBody
        } finally {
            conn.disconnect()
        }
    }

    // --- Route validation ---

    @Test
    fun `GET unknown path returns 404`() {
        val srv = createServer()
        srv.start()
        Thread.sleep(100)

        val (code, body) = httpGet("/unknown")
        assertEquals(404, code)
        assertTrue(body.contains("not found"))
    }

    @Test
    fun `POST to seed returns 404`() {
        val srv = createServer()
        srv.start()
        Thread.sleep(100)

        val (code, _) = httpPost("/seed")
        assertEquals(404, code)
    }

    @Test
    fun `GET root returns 404`() {
        val srv = createServer()
        srv.start()
        Thread.sleep(100)

        val (code, _) = httpGet("/")
        assertEquals(404, code)
    }

    // --- Auth validation ---

    @Test
    fun `GET seed without auth returns 401`() {
        val srv = createServer(token = "secret-token")
        srv.start()
        Thread.sleep(100)

        val (code, body) = httpGet("/seed")
        assertEquals(401, code)
        assertTrue(body.contains("unauthorized"))
    }

    @Test
    fun `GET seed with wrong token returns 401`() {
        val srv = createServer(token = "correct-token")
        srv.start()
        Thread.sleep(100)

        val (code, _) = httpGet("/seed", mapOf("Authorization" to "Bearer wrong-token"))
        assertEquals(401, code)
    }

    @Test
    fun `GET seed with malformed auth header returns 401`() {
        val srv = createServer(token = "mytoken")
        srv.start()
        Thread.sleep(100)

        val (code, _) = httpGet("/seed", mapOf("Authorization" to "Basic mytoken"))
        assertEquals(401, code)
    }

    // --- Successful delivery ---

    @Test
    fun `GET seed with valid token returns mnemonic and passphrase`() {
        val mnemonic = "zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo wrong"
        val passphrase = "my-secret-25th"
        val token = "valid-token-abc"

        val completeLatch = CountDownLatch(1)
        val successRef = AtomicBoolean(false)

        val srv = createServer(
            mnemonic = mnemonic,
            passphrase = passphrase,
            token = token,
            onComplete = { success, _ ->
                successRef.set(success)
                completeLatch.countDown()
            },
        )
        srv.start()
        Thread.sleep(100)

        val (code, body) = httpGet("/seed", mapOf("Authorization" to "Bearer $token"))
        assertEquals(200, code)

        // Parse JSON response
        val json = JsonParser.parseString(body).asJsonObject
        assertEquals(mnemonic, json.get("mnemonic").asString)
        assertEquals(passphrase, json.get("passphrase").asString)

        // Wait for onComplete callback
        assertTrue("onComplete should fire within 2s", completeLatch.await(2, TimeUnit.SECONDS))
        assertTrue("onComplete should report success", successRef.get())
    }

    // --- One-shot behavior ---

    @Test
    fun `second request after successful delivery returns 410 Gone`() {
        val token = "one-shot-token"
        val completeLatch = CountDownLatch(1)

        val srv = createServer(
            token = token,
            onComplete = { _, _ -> completeLatch.countDown() },
        )
        srv.start()
        Thread.sleep(100)

        // First request succeeds
        val (code1, _) = httpGet("/seed", mapOf("Authorization" to "Bearer $token"))
        assertEquals(200, code1)

        // Wait a bit but try before server stops
        Thread.sleep(50)

        // Second request should get 410
        try {
            val (code2, body2) = httpGet("/seed", mapOf("Authorization" to "Bearer $token"))
            assertEquals(410, code2)
            assertTrue(body2.contains("already served"))
        } catch (_: java.net.ConnectException) {
            // Server may have already stopped — that's also acceptable one-shot behavior
        }
    }

    // --- Mnemonic zeroization ---

    @Test
    fun `mnemonic is zeroized after successful delivery`() {
        val token = "zero-token"
        val mnemonicChars = "abandon abandon about".toCharArray()
        val completeLatch = CountDownLatch(1)

        val srv = SeedServer(
            mnemonic = mnemonicChars,
            passphrase = "pass",
            token = token,
            onComplete = { _, _ -> completeLatch.countDown() },
            timeoutMs = 10_000L,
        )
        server = srv
        srv.start()
        Thread.sleep(100)

        // Deliver the seed
        httpGet("/seed", mapOf("Authorization" to "Bearer $token"))

        // Wait for onComplete (which fires after zeroization)
        assertTrue(completeLatch.await(2, TimeUnit.SECONDS))

        // Verify the original CharArray was zeroized
        assertTrue(
            "Mnemonic CharArray should be zeroed",
            mnemonicChars.all { it == '\u0000' },
        )
    }

    // --- Timeout ---

    @Test
    fun `server calls onComplete with failure after timeout`() {
        val completeLatch = CountDownLatch(1)
        val successRef = AtomicBoolean(true)
        val msgRef = AtomicReference("")

        val srv = createServer(
            timeoutMs = 500L, // 500ms timeout for fast test
            onComplete = { success, msg ->
                successRef.set(success)
                msgRef.set(msg)
                completeLatch.countDown()
            },
        )
        srv.start()

        // Don't make any requests — let it time out
        assertTrue("onComplete should fire after timeout", completeLatch.await(3, TimeUnit.SECONDS))
        assertFalse("Should report failure on timeout", successRef.get())
        assertTrue("Message should mention timeout", msgRef.get().contains("Timed out"))
    }

    // --- Empty passphrase ---

    @Test
    fun `GET seed with empty passphrase returns valid JSON`() {
        val mnemonic = "zoo zoo zoo"
        val token = "empty-pass-token"

        val srv = createServer(
            mnemonic = mnemonic,
            passphrase = "",
            token = token,
        )
        srv.start()
        Thread.sleep(100)

        val (code, body) = httpGet("/seed", mapOf("Authorization" to "Bearer $token"))
        assertEquals(200, code)

        val json = JsonParser.parseString(body).asJsonObject
        assertEquals(mnemonic, json.get("mnemonic").asString)
        assertEquals("", json.get("passphrase").asString)
    }

    // --- Special characters in passphrase ---

    @Test
    fun `passphrase with special characters is properly escaped in JSON`() {
        val token = "special-token"
        val passphrase = """he said "hello" & bye"""

        val srv = createServer(
            passphrase = passphrase,
            token = token,
        )
        srv.start()
        Thread.sleep(100)

        val (code, body) = httpGet("/seed", mapOf("Authorization" to "Bearer $token"))
        assertEquals(200, code)

        val json = JsonParser.parseString(body).asJsonObject
        assertEquals(passphrase, json.get("passphrase").asString)
    }
}
