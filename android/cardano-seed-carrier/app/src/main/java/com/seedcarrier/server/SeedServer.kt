package com.seedcarrier.server

import fi.iki.elonen.NanoHTTPD
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One-shot localhost HTTP server that serves the seed exactly once.
 *
 * Binds to 127.0.0.1:8730. Requires a Bearer token in the Authorization header.
 * After a successful GET /seed, the server stops itself and zeroizes the mnemonic.
 * Auto-stops after [timeoutMs] if no valid request is received.
 */
class SeedServer(
    private val mnemonic: CharArray,
    private val passphrase: String,
    private val token: String,
    private val onComplete: (success: Boolean, message: String) -> Unit,
    private val timeoutMs: Long = 5 * 60 * 1000L,
) : NanoHTTPD("127.0.0.1", PORT) {

    private val served = AtomicBoolean(false)
    private var timeoutThread: Thread? = null

    override fun start() {
        super.start()
        // Auto-stop after timeout
        timeoutThread = Thread {
            try {
                Thread.sleep(timeoutMs)
                if (!served.get()) {
                    zeroize()
                    safeStop()
                    onComplete(false, "Timed out after ${timeoutMs / 1000}s — no request received")
                }
            } catch (_: InterruptedException) {
                // Server was stopped before timeout — expected
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    override fun serve(session: IHTTPSession): Response {
        // Only allow GET /seed
        if (session.method != Method.GET || session.uri != "/seed") {
            return newFixedLengthResponse(
                Response.Status.NOT_FOUND, MIME_JSON, """{"error":"not found"}"""
            )
        }

        // Check one-shot
        if (served.get()) {
            return newFixedLengthResponse(
                Response.Status.lookup(410), MIME_JSON, """{"error":"already served"}"""
            )
        }

        // Validate bearer token (constant-time comparison)
        val authHeader = session.headers["authorization"] ?: ""
        val expectedHeader = "Bearer $token"
        if (!constantTimeEquals(authHeader, expectedHeader)) {
            return newFixedLengthResponse(
                Response.Status.UNAUTHORIZED, MIME_JSON, """{"error":"unauthorized"}"""
            )
        }

        // Mark as served
        if (!served.compareAndSet(false, true)) {
            return newFixedLengthResponse(
                Response.Status.lookup(410), MIME_JSON, """{"error":"already served"}"""
            )
        }

        // Build response with seed data
        val mnemonicStr = String(mnemonic)
        val json = buildString {
            append("""{"mnemonic":""")
            append('"')
            append(mnemonicStr.replace("\"", "\\\""))
            append('"')
            append(""","passphrase":""")
            append('"')
            append(passphrase.replace("\"", "\\\""))
            append('"')
            append('}')
        }

        val response = newFixedLengthResponse(Response.Status.OK, MIME_JSON, json)

        // Schedule shutdown after response is sent
        Thread {
            Thread.sleep(200) // Let the response flush
            zeroize()
            safeStop()
            onComplete(true, "Seed delivered successfully")
        }.apply {
            isDaemon = true
            start()
        }

        return response
    }

    private fun safeStop() {
        timeoutThread?.interrupt()
        try {
            stop()
        } catch (_: Exception) {
            // Already stopped
        }
    }

    private fun zeroize() {
        mnemonic.fill('\u0000')
    }

    companion object {
        const val PORT = 8730
        private const val MIME_JSON = "application/json"

        /** Constant-time string comparison to prevent timing attacks on the token. */
        private fun constantTimeEquals(a: String, b: String): Boolean {
            val aBytes = a.toByteArray(Charsets.UTF_8)
            val bBytes = b.toByteArray(Charsets.UTF_8)
            return MessageDigest.isEqual(aBytes, bBytes)
        }
    }
}
