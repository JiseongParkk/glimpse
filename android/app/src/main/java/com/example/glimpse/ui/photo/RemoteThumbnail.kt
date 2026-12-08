package com.example.glimpse.ui.photo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import com.example.glimpse.R
import com.example.glimpse.data.UrlConnectionTransport
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val THUMBNAIL_EDGE = 480

/**
 * Thumbnails by photo ID. Display URLs expire after a minute, so a decoded
 * thumbnail is kept for the session and dropped on sign-out (design section 16).
 */
object ThumbnailCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun get(photoId: String): Bitmap? = cache.get(photoId)

    fun put(photoId: String, bitmap: Bitmap) {
        cache.put(photoId, bitmap)
    }

    fun clear() = cache.evictAll()
}

private sealed interface ThumbnailState {
    data object Loading : ThumbnailState
    data object Failed : ThumbnailState
    data class Ready(val bitmap: Bitmap) : ThumbnailState
}

@Composable
fun RemoteThumbnail(
    photoId: String,
    url: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    /** Drawn over the loaded picture, given its pixel size (e.g. a face highlight). */
    overlay: (@Composable (imageWidth: Int, imageHeight: Int) -> Unit)? = null,
) {
    val state by produceState<ThumbnailState>(
        ThumbnailCache.get(photoId)?.let { ThumbnailState.Ready(it) } ?: ThumbnailState.Loading,
        photoId,
        url,
    ) {
        if (value is ThumbnailState.Ready) return@produceState
        value = try {
            val bitmap = withContext(Dispatchers.IO) { downloadThumbnail(url) }
            ThumbnailCache.put(photoId, bitmap)
            ThumbnailState.Ready(bitmap)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ThumbnailState.Failed
        } catch (_: OutOfMemoryError) {
            ThumbnailState.Failed
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        when (val current = state) {
            ThumbnailState.Loading -> CircularProgressIndicator(Modifier.size(20.dp))
            ThumbnailState.Failed -> Text(
                stringResource(R.string.thumbnail_failed),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            is ThumbnailState.Ready -> {
                Image(
                    bitmap = current.bitmap.asImageBitmap(),
                    contentDescription = contentDescription,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale,
                )
                overlay?.invoke(current.bitmap.width, current.bitmap.height)
            }
        }
    }
}

private fun downloadThumbnail(url: String): Bitmap {
    val response = UrlConnectionTransport().execute("GET", url, emptyMap(), null)
    if (response.status != 200) throw IOException("HTTP ${response.status}")
    return decodeThumbnail(response.body, THUMBNAIL_EDGE)
}

internal fun decodeThumbnail(bytes: ByteArray, maxEdge: Int): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Unsupported image")
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: throw IOException("Unable to decode image")
    val orientation = try {
        ExifInterface(ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (_: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }
    val rotation = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (rotation == 0f) return bitmap
    val matrix = Matrix().apply { setRotate(rotation) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
        if (it !== bitmap) bitmap.recycle()
    }
}
