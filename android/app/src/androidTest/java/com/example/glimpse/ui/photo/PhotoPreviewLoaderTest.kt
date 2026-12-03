package com.example.glimpse.ui.photo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoPreviewLoaderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun largeImageIsDownsampledAndOriginalIsUntouched() {
        val file = File.createTempFile("preview-large", ".png", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(3200, 2400, Bitmap.Config.RGB_565)
            bitmap.eraseColor(Color.GREEN)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            val original = file.readBytes()
            val preview = loadPhotoPreview(context.contentResolver, Uri.fromFile(file))
            assertTrue(max(preview.bitmap.width, preview.bitmap.height) <= 1600)
            assertEquals(4f / 3f, preview.bitmap.width.toFloat() / preview.bitmap.height, 0.01f)
            assertTrue(original.contentEquals(file.readBytes()))
            preview.bitmap.recycle()
        } finally { file.delete() }
    }

    @Test
    fun jpegExifRotationIsApplied() {
        val file = File.createTempFile("preview-rotation", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.BLUE)
            canvas.drawRect(0f, 0f, 80f, 80f, Paint().apply { color = Color.RED })
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            bitmap.recycle()
            ExifInterface(file.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val preview = loadPhotoPreview(context.contentResolver, Uri.fromFile(file))
            assertEquals(80, preview.bitmap.width)
            assertEquals(160, preview.bitmap.height)
            assertTrue(Color.red(preview.bitmap.getPixel(40, 20)) > 200)
            assertTrue(Color.blue(preview.bitmap.getPixel(40, 140)) > 200)
            preview.bitmap.recycle()
        } finally { file.delete() }
    }

    @Test
    fun unreadableImageFailsWithoutReturningAnInvalidPreview() {
        val file = File.createTempFile("preview-invalid", ".png", context.cacheDir)
        try {
            file.writeText("not an image")
            assertThrows(IOException::class.java) {
                loadPhotoPreview(context.contentResolver, Uri.fromFile(file))
            }
        } finally { file.delete() }
    }
}
