package com.example.glimpse.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException
import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Upload policy shared with the server (design section 09). */
object PhotoRules {
    const val MAX_BYTES = 5 * 1024 * 1024
    private val signatures = mapOf(
        "image/jpeg" to byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
        "image/png" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
    )
    val mimeTypes: Set<String> get() = signatures.keys

    /** Throws a user-facing error when the bytes cannot be uploaded as [mimeType]. */
    fun validate(mimeType: String?, bytes: ByteArray) {
        val signature = signatures[mimeType] ?: throw unsupportedType()
        if (bytes.size > MAX_BYTES) throw tooLarge()
        if (bytes.isEmpty() || bytes.size < signature.size ||
            !signature.indices.all { bytes[it] == signature[it] }
        ) {
            throw unsupportedType()
        }
    }

    fun tooLarge() = GlimpseException("TOO_LARGE", "5MB 이하 사진만 올릴 수 있어요.", retryable = false)

    fun unsupportedType() = GlimpseException("UNSUPPORTED_TYPE", "JPEG 또는 PNG 사진만 올릴 수 있어요.", retryable = false)
}

class PhotoFile(val name: String, val mimeType: String, val bytes: ByteArray) {
    val checksumSha256: String by lazy { sha256Base64(bytes) }
}

@OptIn(ExperimentalEncodingApi::class)
fun sha256Base64(bytes: ByteArray): String =
    Base64.Default.encode(MessageDigest.getInstance("SHA-256").digest(bytes))

/**
 * Reads the selected photo unchanged, as the original is what gets stored.
 * Run off the main thread.
 */
fun readPhotoForUpload(resolver: ContentResolver, uri: Uri): PhotoFile {
    val mimeType = resolver.getType(uri)
    if (mimeType !in PhotoRules.mimeTypes) throw PhotoRules.unsupportedType()
    var name: String? = null
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (nameIndex >= 0) name = cursor.getString(nameIndex)
            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex) && cursor.getLong(sizeIndex) > PhotoRules.MAX_BYTES) {
                throw PhotoRules.tooLarge()
            }
        }
    }
    val bytes = resolver.openInputStream(uri)?.use { input ->
        // Read one byte past the limit so an unreported size is still caught.
        val buffer = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            buffer.write(chunk, 0, read)
            if (buffer.size() > PhotoRules.MAX_BYTES) throw PhotoRules.tooLarge()
        }
        buffer.toByteArray()
    } ?: throw IOException("Unable to open photo")
    PhotoRules.validate(mimeType, bytes)
    val extension = if (mimeType == "image/png") ".png" else ".jpg"
    val fileName = name?.trim()?.take(200)?.ifEmpty { null } ?: "photo$extension"
    return PhotoFile(fileName, mimeType!!, bytes)
}
