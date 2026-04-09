package com.seedvault.crypto.accessory

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class FramingTest {

    @Test
    fun `write then read round-trips a JSON body`() {
        val out = ByteArrayOutputStream()
        Framing.writeFrame(out, """{"type":"hello"}""")

        val parsed = Framing.readFrame(ByteArrayInputStream(out.toByteArray()))
        assertEquals("""{"type":"hello"}""", parsed)
    }

    @Test
    fun `write then read round-trips an empty body`() {
        val out = ByteArrayOutputStream()
        Framing.writeFrame(out, "")

        val parsed = Framing.readFrame(ByteArrayInputStream(out.toByteArray()))
        assertEquals("", parsed)
    }

    @Test
    fun `read returns null on clean EOF`() {
        val parsed = Framing.readFrame(ByteArrayInputStream(ByteArray(0)))
        assertNull(parsed)
    }

    @Test
    fun `read throws on truncated header`() {
        // Only one byte of the 4-byte length header
        val partial = ByteArrayInputStream(byteArrayOf(0x00))
        assertThrows(IOException::class.java) {
            Framing.readFrame(partial)
        }
    }

    @Test
    fun `read throws on truncated body`() {
        val out = ByteArrayOutputStream()
        Framing.writeFrame(out, """{"type":"hello"}""")

        // Drop the last 5 body bytes
        val raw = out.toByteArray()
        val truncated = raw.copyOfRange(0, raw.size - 5)
        assertThrows(IOException::class.java) {
            Framing.readFrame(ByteArrayInputStream(truncated))
        }
    }

    @Test
    fun `read rejects oversize length header`() {
        // Length header = 100 MiB
        val header = byteArrayOf(0x06, 0x40, 0x00, 0x00)
        assertThrows(IOException::class.java) {
            Framing.readFrame(ByteArrayInputStream(header))
        }
    }

    @Test
    fun `read rejects negative length header`() {
        // Length header = 0xFFFFFFFF, interpreted as a signed Int = -1
        val header = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        assertThrows(IOException::class.java) {
            Framing.readFrame(ByteArrayInputStream(header))
        }
    }

    @Test
    fun `read handles partial reads (single-byte input stream)`() {
        val out = ByteArrayOutputStream()
        Framing.writeFrame(out, """{"type":"get_seed"}""")

        // Wrap in a stream that yields one byte per call to force the
        // readExactly loop to spin.
        val drip = object : InputStream() {
            private val src = ByteArrayInputStream(out.toByteArray())
            override fun read(): Int = src.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val byte = src.read()
                if (byte == -1) return -1
                b[off] = byte.toByte()
                return 1
            }
        }
        assertEquals("""{"type":"get_seed"}""", Framing.readFrame(drip))
    }

    @Test
    fun `write rejects oversize body`() {
        val out = ByteArrayOutputStream()
        val tooBig = "a".repeat(MAX_FRAME_BYTES + 1)
        assertThrows(IOException::class.java) {
            Framing.writeFrame(out, tooBig)
        }
    }

    @Test
    fun `write then read round-trips a multibyte UTF-8 body`() {
        val out = ByteArrayOutputStream()
        val body = """{"type":"seed","mnemonic":"абракадабра 🚀"}"""
        Framing.writeFrame(out, body)

        val parsed = Framing.readFrame(ByteArrayInputStream(out.toByteArray()))
        assertEquals(body, parsed)
    }
}
