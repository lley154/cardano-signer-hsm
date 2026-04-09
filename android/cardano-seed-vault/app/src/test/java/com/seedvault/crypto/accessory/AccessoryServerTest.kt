package com.seedvault.crypto.accessory

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Drives [AccessoryServer.runLoop] with byte-array streams instead of a real
 * USB file descriptor. The runLoop method is internal-visible specifically so
 * tests can exercise the wire protocol without an Android device.
 *
 * Robolectric is required because [AccessoryServer] uses [org.json.JSONObject]
 * to parse incoming frames, and that class is part of the Android stubs that
 * throw `RuntimeException("Stub!")` under plain JUnit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AccessoryServerTest {

    private fun framedRequests(vararg bodies: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (body in bodies) {
            Framing.writeFrame(out, body)
        }
        return out.toByteArray()
    }

    private fun parseFrames(bytes: ByteArray): List<String> {
        val results = mutableListOf<String>()
        val input: InputStream = ByteArrayInputStream(bytes)
        while (true) {
            val frame = Framing.readFrame(input) ?: break
            results += frame
        }
        return results
    }

    private fun newServer(
        mnemonic: CharArray = "abandon abandon about".toCharArray(),
        passphrase: String = "",
        onComplete: (Boolean, String) -> Unit = { _, _ -> },
    ): AccessoryServer {
        return AccessoryServer(mnemonic, passphrase, onComplete)
    }

    @Test
    fun `hello returns ack`() {
        val server = newServer()
        val input = ByteArrayInputStream(framedRequests("""{"type":"hello"}"""))
        val output = ByteArrayOutputStream()

        server.runLoop(input, output)

        val frames = parseFrames(output.toByteArray())
        assertEquals(1, frames.size)
        assertEquals("ack", JSONObject(frames[0]).getString("type"))
    }

    @Test
    fun `get_seed returns the mnemonic and passphrase`() {
        val mnemonic = "abandon abandon abandon art".toCharArray()
        var completedSuccess: Boolean? = null
        var completedMessage: String? = null
        val server = newServer(
            mnemonic = mnemonic,
            passphrase = "my-passphrase",
            onComplete = { ok, msg -> completedSuccess = ok; completedMessage = msg },
        )

        val input = ByteArrayInputStream(framedRequests("""{"type":"get_seed"}"""))
        val output = ByteArrayOutputStream()
        server.runLoop(input, output)

        val frames = parseFrames(output.toByteArray())
        assertEquals(1, frames.size)
        val resp = JSONObject(frames[0])
        assertEquals("seed", resp.getString("type"))
        assertEquals("abandon abandon abandon art", resp.getString("mnemonic"))
        assertEquals("my-passphrase", resp.getString("passphrase"))

        assertEquals(true, completedSuccess)
        assertNotNull(completedMessage)
    }

    @Test
    fun `hello followed by get_seed both work in one session`() {
        val server = newServer(mnemonic = "abandon art".toCharArray())
        val input = ByteArrayInputStream(
            framedRequests("""{"type":"hello"}""", """{"type":"get_seed"}"""),
        )
        val output = ByteArrayOutputStream()
        server.runLoop(input, output)

        val frames = parseFrames(output.toByteArray())
        assertEquals(2, frames.size)
        assertEquals("ack", JSONObject(frames[0]).getString("type"))
        assertEquals("seed", JSONObject(frames[1]).getString("type"))
    }

    @Test
    fun `replayed get_seed returns already_served`() {
        val server = newServer()
        // Two get_seed frames back to back. The first delivers; the second
        // should *not* be reached, because runLoop returns after a successful
        // get_seed. So we need to invoke runLoop twice on the same instance
        // to verify the served-flag check.
        val input1 = ByteArrayInputStream(framedRequests("""{"type":"get_seed"}"""))
        val output1 = ByteArrayOutputStream()
        server.runLoop(input1, output1)
        assertEquals("seed", JSONObject(parseFrames(output1.toByteArray())[0]).getString("type"))

        val input2 = ByteArrayInputStream(framedRequests("""{"type":"get_seed"}"""))
        val output2 = ByteArrayOutputStream()
        server.runLoop(input2, output2)
        val resp = JSONObject(parseFrames(output2.toByteArray())[0])
        assertEquals("error", resp.getString("type"))
        assertEquals("already_served", resp.getString("code"))
    }

    @Test
    fun `unknown type returns bad_request and keeps looping`() {
        val server = newServer()
        val input = ByteArrayInputStream(
            framedRequests("""{"type":"yodel"}""", """{"type":"hello"}"""),
        )
        val output = ByteArrayOutputStream()
        server.runLoop(input, output)

        val frames = parseFrames(output.toByteArray())
        assertEquals(2, frames.size)
        assertEquals("error", JSONObject(frames[0]).getString("type"))
        assertEquals("bad_request", JSONObject(frames[0]).getString("code"))
        assertEquals("ack", JSONObject(frames[1]).getString("type"))
    }

    @Test
    fun `non-JSON frame returns bad_request and keeps looping`() {
        val server = newServer()
        val input = ByteArrayInputStream(
            framedRequests("not json at all", """{"type":"hello"}"""),
        )
        val output = ByteArrayOutputStream()
        server.runLoop(input, output)

        val frames = parseFrames(output.toByteArray())
        assertEquals(2, frames.size)
        assertEquals("error", JSONObject(frames[0]).getString("type"))
        assertEquals("ack", JSONObject(frames[1]).getString("type"))
    }

    @Test
    fun `clean EOF exits without error`() {
        val server = newServer()
        var completed: Boolean? = null
        val s = newServer(onComplete = { ok, _ -> completed = ok })

        // Empty input — readFrame returns null, runLoop returns cleanly.
        s.runLoop(ByteArrayInputStream(ByteArray(0)), ByteArrayOutputStream())

        // No success, no failure — onComplete is only called for definitive
        // outcomes (seed served or I/O error).
        assertNull(completed)
    }

    @Test
    fun `mnemonic is zeroized after serving via close`() {
        val mnemonic = "abandon abandon art".toCharArray()
        val original = mnemonic.copyOf()
        val server = newServer(mnemonic = mnemonic)

        server.runLoop(
            ByteArrayInputStream(framedRequests("""{"type":"get_seed"}""")),
            ByteArrayOutputStream(),
        )
        // runLoop has returned but cleanup() runs from attach()'s finally
        // block in production. Trigger it manually here.
        server.close()

        val zeros = CharArray(original.size) { '\u0000' }
        assertArrayEquals(zeros, mnemonic)
    }

    @Test
    fun `close before serving zeroizes the mnemonic`() {
        val mnemonic = "abandon abandon art".toCharArray()
        val server = newServer(mnemonic = mnemonic)
        server.close()

        val zeros = CharArray(mnemonic.size) { '\u0000' }
        assertArrayEquals(zeros, mnemonic)
    }

    @Test
    fun `seed JSON escapes embedded quotes in passphrase`() {
        val server = newServer(
            mnemonic = "abandon art".toCharArray(),
            passphrase = """has"quote\and-backslash""",
        )
        val output = ByteArrayOutputStream()
        server.runLoop(
            ByteArrayInputStream(framedRequests("""{"type":"get_seed"}""")),
            output,
        )

        val frame = parseFrames(output.toByteArray()).single()
        // JSONObject should round-trip the escapes correctly
        val resp = JSONObject(frame)
        assertEquals("""has"quote\and-backslash""", resp.getString("passphrase"))
    }
}
