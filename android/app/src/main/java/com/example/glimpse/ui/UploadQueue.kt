package com.example.glimpse.ui

import com.example.glimpse.data.GlimpseException
import com.example.glimpse.data.UploadStep
import java.util.UUID

/** Photos picked together; the Photo Picker never returns more than this at once (screen S04). */
const val MAX_UPLOAD_BATCH = 20

/** One picked photo. Its [requestId] stays the same across retries, so the server never makes a duplicate. */
data class UploadItem(
    val uri: String,
    val requestId: String = "upload-${UUID.randomUUID()}",
    val state: UploadState = UploadState.Idle,
) {
    /** Waiting to start, or failed in a way that may succeed on another try. */
    val runnable: Boolean
        get() = state == UploadState.Idle || (state is UploadState.Failed && state.retryable)
}

/**
 * A new pick replaces the list. Photos picked again keep their upload ID and result,
 * so re-picking never uploads the same photo twice.
 */
fun mergeSelection(current: List<UploadItem>, uris: List<String>): List<UploadItem> {
    val known = current.associateBy { it.uri }
    return uris.distinct().take(MAX_UPLOAD_BATCH).map { known[it] ?: UploadItem(it) }
}

/**
 * Upload the runnable items one by one (only [only] when given). A failed photo never stops
 * the others; it keeps its message and can be retried on its own. An expired session stops
 * the run and is rethrown so the caller can sign out.
 */
suspend fun runUploads(
    items: List<UploadItem>,
    only: String? = null,
    update: (uri: String, state: UploadState) -> Unit,
    uploadOne: suspend (item: UploadItem, onStep: (UploadStep) -> Unit) -> Unit,
) {
    for (item in items) {
        if (!item.runnable || (only != null && item.uri != only)) continue
        update(item.uri, UploadState.Reading)
        try {
            uploadOne(item) { step -> update(item.uri, UploadState.InProgress(step)) }
            update(item.uri, UploadState.Done)
        } catch (error: GlimpseException) {
            update(item.uri, UploadState.Failed(error.message, error.retryable))
            if (error.code == "SESSION_EXPIRED") throw error
        }
    }
}
