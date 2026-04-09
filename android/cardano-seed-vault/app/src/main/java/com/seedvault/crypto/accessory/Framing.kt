package com.seedvault.crypto.accessory

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Length-prefixed UTF-8 JSON framing for the AOA bulk endpoint stream.
 *
 * Both directions use the same wire format:
 *   - 4-byte big-endian unsigned length
 *   - exactly that many UTF-8 bytes of body
 *
 * Frame bodies are bounded to 64 KiB on read so a malicious or buggy peer
 * cannot make us allocate unbounded memory. The seed payload is well under
 * 1 KiB in practice.
 */
internal const val MAX_FRAME_BYTES: Int = 65_536

internal object Framing {

    /**
     * Read one length-prefixed frame and return its body as a UTF-8 String.
     *
     * Returns `null` on a clean EOF (peer closed before sending any bytes).
     * Throws [IOException] on a partial read mid-frame, on an oversize length
     * header, or on a negative length.
     */
    fun readFrame(input: InputStream): String? {
        val first = input.read()
        if (first == -1) return null

        val header = ByteArray(4)
        header[0] = first.toByte()
        readExactly(input, header, offset = 1, len = 3)

        val length = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN).int
        if (length < 0) {
            throw IOException("frame length is negative ($length)")
        }
        if (length > MAX_FRAME_BYTES) {
            throw IOException("frame length $length exceeds max $MAX_FRAME_BYTES")
        }
        if (length == 0) return ""

        val body = ByteArray(length)
        readExactly(input, body, offset = 0, len = length)
        return String(body, Charsets.UTF_8)
    }

    /**
     * Write [body] as a length-prefixed frame and flush the stream.
     *
     * Throws [IOException] if the encoded body exceeds [MAX_FRAME_BYTES].
     */
    fun writeFrame(output: OutputStream, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FRAME_BYTES) {
            throw IOException("frame body ${bytes.size} bytes exceeds max $MAX_FRAME_BYTES")
        }
        val header = ByteBuffer.allocate(4)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(bytes.size)
            .array()
        output.write(header)
        output.write(bytes)
        output.flush()
    }

    private fun readExactly(input: InputStream, buf: ByteArray, offset: Int, len: Int) {
        var read = 0
        while (read < len) {
            val n = input.read(buf, offset + read, len - read)
            if (n == -1) {
                throw IOException(
                    "connection closed mid-frame after ${offset + read} of ${offset + len} bytes",
                )
            }
            read += n
        }
    }
}
