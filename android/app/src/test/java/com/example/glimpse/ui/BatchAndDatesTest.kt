package com.example.glimpse.ui

import com.example.glimpse.data.AlbumPhoto
import com.example.glimpse.ui.album.photoDateGroups
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.TimeZone

class BatchAndDatesTest {
    @Test fun uploadedDayUsesDeviceZoneAndEditedDaysStayFixed() {
        val previous = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
            val first = AlbumPhoto("a", "READY", "2026-11-30T16:00:00Z", "")
            val second = first.copy(id = "b", createdAt = "2026-12-01T04:00:00Z")
            val changed = first.copy(id = "c", organizeDate = "2024-05-18")
            val groups = photoDateGroups(listOf(first, changed, second))
            assertEquals(listOf("2026-12-01", "2024-05-18"), groups.keys.toList())
            assertEquals(listOf(second, first), groups["2026-12-01"])
            assertEquals(listOf(changed), groups["2024-05-18"])
        } finally {
            TimeZone.setDefault(previous)
        }
    }

    @Test fun savesSelectionOrAllAndRetriesOnlyFailedPhotos() = runBlocking {
        val results = listOf("a", "b", "c")
        assertEquals(listOf("c", "a"), batchTargets(listOf("c", "missing", "a", "c"), results))
        val all = batchTargets(results, results)
        val calls = mutableListOf<String>()
        var status = BatchSaveProgress("album", all.size)
        saveBatch(all, status, save = {
            calls.add(it)
            if (it == "b") throw IOException()
        }, onProgress = { status = it })
        assertEquals(results, calls)
        assertEquals(2, status.saved)
        assertEquals(listOf("b"), status.failedIds)
        assertFalse(status.busy)
        saveBatch(status.failedIds, BatchSaveProgress("album", 1), save = { calls.add(it) }, onProgress = { status = it })
        assertEquals(listOf("a", "b", "c", "b"), calls)
        assertEquals(1, status.saved)
    }
}
