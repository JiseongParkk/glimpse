package com.example.glimpse.ui

import com.example.glimpse.data.GlimpseException
import kotlinx.coroutines.CancellationException

data class BatchSaveProgress(
    val albumId: String,
    val total: Int,
    val saved: Int = 0,
    val failedIds: List<String> = emptyList(),
) {
    val finished get() = saved + failedIds.size
    val busy get() = finished < total
}

internal fun batchTargets(requested: List<String>, results: List<String>): List<String> {
    val visible = results.toSet()
    return requested.distinct().filter { it in visible }
}

internal suspend fun saveBatch(ids: List<String>, initial: BatchSaveProgress, save: suspend (String) -> Unit,
                               onProgress: (BatchSaveProgress) -> Unit) {
    var progress = initial
    for (id in ids) {
        try {
            save(id)
            progress = progress.copy(saved = progress.saved + 1)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is GlimpseException && error.code == "SESSION_EXPIRED") throw error
            progress = progress.copy(failedIds = progress.failedIds + id)
        }
        onProgress(progress)
    }
}
