package com.seedcarrier.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenGeneratorTest {

    @Test
    fun `generate returns 43-character URL-safe base64 string`() {
        val token = TokenGenerator.generate()
        // 32 bytes → base64url without padding = 43 chars
        assertEquals(43, token.length)
    }

    @Test
    fun `generate uses only URL-safe characters`() {
        // URL-safe base64: A-Z, a-z, 0-9, -, _
        val urlSafePattern = Regex("^[A-Za-z0-9_-]+$")
        repeat(50) {
            val token = TokenGenerator.generate()
            assertTrue(
                "Token '$token' contains non-URL-safe characters",
                urlSafePattern.matches(token),
            )
        }
    }

    @Test
    fun `generate produces unique tokens`() {
        val tokens = (1..100).map { TokenGenerator.generate() }.toSet()
        // With 256 bits of entropy, collisions are astronomically unlikely
        assertEquals(100, tokens.size)
    }

    @Test
    fun `generate does not contain padding characters`() {
        repeat(50) {
            val token = TokenGenerator.generate()
            assertTrue("Token should not contain '='", '=' !in token)
        }
    }

    @Test
    fun `two sequential tokens are different`() {
        val token1 = TokenGenerator.generate()
        val token2 = TokenGenerator.generate()
        assertNotEquals(token1, token2)
    }
}
