package com.example.glimpse.ui.album

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.example.glimpse.data.*
import com.example.glimpse.ui.photo.ThumbnailCache
import com.example.glimpse.ui.theme.GlimpseTheme
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SearchResultSaveTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cancelThenSaveMatchOutsideAlbumPageReturnsToResults() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val target = File.createTempFile("glimpse-result-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        val album = Album("a", "검색 시연", "ACTIVE", "MEMBER")
        val match = FoundPhoto("matched-photo", 99.0, "")
        val requests = mutableListOf<Pair<String, String>>()
        val repository = object : GlimpseRepository by LocalPreviewRepository() {
            override val isRemote = true
            override suspend fun albums() = listOf(album)
            override suspend fun photos(albumId: String) = emptyList<AlbumPhoto>()
            override suspend fun faceProfile(albumId: String) = FaceProfile("READY", null, FACE_CONSENT_VERSION)
            override suspend fun searchMyPhotos(albumId: String) = SearchResult(listOf(match), false, 0)
            override suspend fun downloadPhoto(albumId: String, photoId: String): DownloadedPhoto {
                requests.add(albumId to photoId)
                return DownloadedPhoto("original.png", "image/png", bytes)
            }
        }
        // First dismiss the Android save dialog, then choose a writable file on the second attempt.
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                var launches = 0
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                             input: I, options: ActivityOptionsCompat?) {
                    launches++
                    if (launches == 1) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                    else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))
                }
            }
        }

        try {
            ThumbnailCache.put(match.id, bitmap)
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    GlimpseTheme { AlbumsApp(repository) }
                }
            }
            compose.onNodeWithContentDescription("홈").assertIsSelected()
            compose.onNodeWithContentDescription("앨범").performClick()
            compose.onNodeWithText(album.title).performScrollTo().performClick()
            // The tab shows counts once the search ran ("내 사진 1"), see issue #22.
            compose.onNodeWithText("내 사진", substring = true).performClick()
            compose.onNodeWithContentDescription("앨범 사진").performScrollTo().performClick()
            compose.onNodeWithText("사진 삭제").assertDoesNotExist()
            compose.onNodeWithText("원본 저장").performScrollTo().performClick()
            compose.onNodeWithText("원본 저장").assertIsEnabled()
            assertEquals(0L, target.length())
            compose.onNodeWithText("원본 저장").performScrollTo().performClick()
            compose.waitUntil(timeoutMillis = 5000) {
                compose.onAllNodesWithText("원본 저장").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText("내 사진", substring = true).assertIsSelected()
            compose.onNodeWithContentDescription("앨범 사진").assertExists()
            compose.runOnIdle { assertEquals(List(2) { album.id to match.id }, requests) }
            assertArrayEquals(bytes, target.readBytes())
        } finally {
            ThumbnailCache.clear()
            target.delete()
        }
    }
}
