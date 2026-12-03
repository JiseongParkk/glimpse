package com.example.glimpse.ui

import com.example.glimpse.data.GlimpseException
import com.example.glimpse.data.UploadStep
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screen S04: several photos, each with its own progress and retry (AT-03, AT-04). */
class UploadQueueTest {
    private fun run(
        items: List<UploadItem>,
        only: String? = null,
        failWith: Map<String, GlimpseException> = emptyMap(),
    ): Pair<List<UploadItem>, List<String>> {
        var current = items
        val attempts = mutableListOf<String>()
        runBlocking {
            runUploads(current, only, update = { uri, state ->
                current = current.map { if (it.uri == uri) it.copy(state = state) else it }
            }) { item, onStep ->
                attempts += "${item.uri}:${item.requestId}"
                onStep(UploadStep.REQUESTING)
                failWith[item.uri]?.let { throw it }
            }
        }
        return current to attempts
    }

    @Test
    fun oneFailureDoesNotStopTheOthers() {
        val items = listOf(UploadItem("a"), UploadItem("b"), UploadItem("c"))
        val (result, _) = run(items, failWith = mapOf("b" to GlimpseException("NETWORK", "연결이 끊겼어요.", true)))
        assertEquals(UploadState.Done, result[0].state)
        assertEquals(UploadState.Failed("연결이 끊겼어요.", true), result[1].state)
        assertEquals(UploadState.Done, result[2].state)
    }

    @Test
    fun retryUploadsOnlyThatPhotoWithTheSameRequestId() {
        val items = listOf(
            UploadItem("a", "req-a", UploadState.Done),
            UploadItem("b", "req-b", UploadState.Failed("x", retryable = true)),
            UploadItem("c", "req-c"),
        )
        val (result, attempts) = run(items, only = "b")
        assertEquals(listOf("b:req-b"), attempts)
        assertEquals(UploadState.Done, result[1].state)
        assertEquals(UploadState.Idle, result[2].state)
    }

    @Test
    fun finishedAndPermanentlyFailedPhotosAreSkipped() {
        val items = listOf(
            UploadItem("a", "req-a", UploadState.Done),
            UploadItem("b", "req-b", UploadState.Failed("5MB 초과", retryable = false)),
            UploadItem("c", "req-c", UploadState.Failed("일시 오류", retryable = true)),
        )
        val (_, attempts) = run(items)
        assertEquals(listOf("c:req-c"), attempts)
    }

    @Test
    fun expiredSessionStopsTheRun() {
        val items = listOf(UploadItem("a"), UploadItem("b"))
        assertThrows(GlimpseException::class.java) {
            run(items, failWith = mapOf("a" to GlimpseException("SESSION_EXPIRED", "다시 로그인해 주세요.", false)))
        }
    }

    @Test
    fun pickingAgainKeepsUploadIdsAndResults() {
        val first = mergeSelection(emptyList(), listOf("a", "b", "a"))
        assertEquals(listOf("a", "b"), first.map { it.uri })
        val uploaded = first.map { if (it.uri == "a") it.copy(state = UploadState.Done) else it }
        val second = mergeSelection(uploaded, listOf("a", "c"))
        assertEquals(first[0].requestId, second[0].requestId)
        assertEquals(UploadState.Done, second[0].state)
        assertTrue(second[1].requestId != first[1].requestId)
        assertEquals(MAX_UPLOAD_BATCH, mergeSelection(emptyList(), (1..50).map { "u$it" }).size)
    }
}
