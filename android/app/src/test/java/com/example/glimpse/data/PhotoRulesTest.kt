package com.example.glimpse.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PhotoRulesTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x00)
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)

    @Test
    fun acceptsJpegAndPng() {
        PhotoRules.validate("image/jpeg", jpeg)
        PhotoRules.validate("image/png", png)
    }

    @Test
    fun rejectsOtherTypesAndMismatchedContent() {
        assertEquals("UNSUPPORTED_TYPE", assertThrows(GlimpseException::class.java) {
            PhotoRules.validate("image/heic", jpeg)
        }.code)
        assertEquals("UNSUPPORTED_TYPE", assertThrows(GlimpseException::class.java) {
            PhotoRules.validate("image/png", jpeg)
        }.code)
        assertEquals("UNSUPPORTED_TYPE", assertThrows(GlimpseException::class.java) {
            PhotoRules.validate("image/jpeg", ByteArray(0))
        }.code)
    }

    @Test
    fun rejectsFilesOverFiveMegabytes() {
        val big = ByteArray(PhotoRules.MAX_BYTES + 1).also { jpeg.copyInto(it) }
        assertEquals("TOO_LARGE", assertThrows(GlimpseException::class.java) {
            PhotoRules.validate("image/jpeg", big)
        }.code)
    }

    @Test
    fun checksumMatchesTheServerFormat() {
        // Same value as Python: base64.b64encode(hashlib.sha256(b"abc").digest())
        assertEquals("ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0=", sha256Base64("abc".toByteArray()))
    }
}
