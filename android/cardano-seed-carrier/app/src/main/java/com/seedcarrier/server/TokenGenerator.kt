package com.seedcarrier.server

import java.security.SecureRandom
import java.util.Base64

/** Generates cryptographically secure one-time tokens for seed transfer auth. */
object TokenGenerator {

    /** Generate a 256-bit URL-safe base64 token (43 characters). */
    fun generate(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
