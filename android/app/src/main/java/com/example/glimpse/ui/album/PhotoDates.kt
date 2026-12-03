package com.example.glimpse.ui.album

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.glimpse.data.AlbumPhoto
import com.example.glimpse.ui.GlimpseViewModel
import com.example.glimpse.ui.PhotoDateDraft
import com.example.glimpse.ui.photo.RemoteThumbnail
import java.util.Calendar
import java.util.Locale

@Composable
internal fun DateEditor(draft: PhotoDateDraft, model: GlimpseViewModel) {
    val context = LocalContext.current
    // Empty target opens the common calendar. Photo ids are nonempty.
    var target by rememberSaveable(draft.albumId) { mutableStateOf<String?>(null) }
    fun currentDay(photo: AlbumPhoto): String {
        val custom = if (photo.id in draft.changes) draft.changes[photo.id] else photo.organizeDate
        return custom ?: uploadDay(photo.createdAt)
    }
    target?.let { id ->
        DisposableEffect(id, context) {
            val row = draft.photos.firstOrNull { it.id == id } ?: draft.photos.first()
            val date = Calendar.getInstance()
            val parts = currentDay(row).split("-").mapNotNull(String::toIntOrNull)
            if (parts.size == 3) date.set(parts[0], parts[1] - 1, parts[2])
            val picker = DatePickerDialog(context, { _, year, month, day ->
                val ids = if (id.isEmpty()) draft.photos.mapTo(mutableSetOf()) { it.id } else setOf(id)
                model.stageDate(ids, String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day))
                target = null
            }, date.get(Calendar.YEAR), date.get(Calendar.MONTH), date.get(Calendar.DAY_OF_MONTH))
            picker.setOnCancelListener { target = null }
            picker.show()
            onDispose { picker.dismiss() }
        }
    }
    AlertDialog(onDismissRequest = model::dismissDates, title = { Text("사진 날짜 변경") },
        text = {
            Column {
                Text("각 사진의 날짜를 누르거나 같은 날짜를 한 번에 적용하세요.")
                TextButton(onClick = { target = "" }, enabled = !draft.saving) { Text("모두 같은 날짜로") }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(draft.photos, key = { it.id }) { photo ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RemoteThumbnail(photoId = photo.id, url = photo.displayUrl,
                                contentDescription = "앨범 사진", modifier = Modifier.size(48.dp))
                            Column(Modifier.padding(start = 6.dp)) {
                                Text("업로드 ${uploadDay(photo.createdAt)}", style = MaterialTheme.typography.labelSmall)
                                TextButton(onClick = { target = photo.id }, enabled = !draft.saving) {
                                    Text(currentDay(photo))
                                }
                                TextButton(onClick = { model.stageDate(setOf(photo.id), null) },
                                    enabled = !draft.saving && (if (photo.id in draft.changes)
                                        draft.changes[photo.id] else photo.organizeDate) != null) { Text("업로드일로 복원") }
                            }
                        }
                    }
                }
                draft.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = model::commitDates, enabled = !draft.saving && draft.changes.isNotEmpty()) {
                Text(if (draft.saving) "저장 중…" else "변경 저장 (${draft.changes.size})")
            }
        },
        dismissButton = { TextButton(onClick = model::dismissDates, enabled = !draft.saving) { Text("닫기") } })
}
