package com.example.glimpse.ui.album

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import com.example.glimpse.data.Album
import com.example.glimpse.data.PhotoFile
import com.example.glimpse.data.UploadStep
import com.example.glimpse.data.readPhotoForUpload
import com.example.glimpse.ui.GlimpseViewModel
import com.example.glimpse.ui.MAX_UPLOAD_BATCH
import com.example.glimpse.ui.UploadItem
import com.example.glimpse.ui.UploadState
import com.example.glimpse.ui.photo.PhotoPreview
import com.example.glimpse.ui.photo.loadPhotoPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ROW_THUMBNAIL_EDGE = 256

/** Screen S04: pick several photos, confirm consent, upload each with its own progress and retry. */
@Composable
fun MultiUploadScreen(model: GlimpseViewModel, album: Album, onBack: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    LaunchedEffect(album.id) { model.openUploads(album.id) }
    var consent by rememberSaveable(album.id) { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(PickMultipleVisualMedia(MAX_UPLOAD_BATCH)) { uris ->
        // Cancelling keeps the current list.
        if (uris.isNotEmpty()) model.selectUploads(album.id, uris.map { it.toString() })
    }
    val read: (String) -> PhotoFile = { readPhotoForUpload(resolver, Uri.parse(it)) }
    val items = model.uploads
    val running = model.uploadRunning
    val done = items.count { it.state == UploadState.Done }
    val failed = items.count { it.state is UploadState.Failed }
    val waiting = items.count { it.runnable }

    Scaffold(modifier = Modifier.fillMaxSize()) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                contentPadding = PaddingValues(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onBack) { Text(stringResource(R.string.back_to_album)) }
                        Text(album.title, style = MaterialTheme.typography.headlineLarge)
                        Text(stringResource(R.string.upload_photo_action), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.upload_hint, MAX_UPLOAD_BATCH),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item {
                    OutlinedButton(
                        onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                        enabled = !running, modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(if (items.isEmpty()) R.string.upload_pick else R.string.upload_pick_again))
                    }
                }
                if (items.isEmpty()) {
                    item {
                        Text(stringResource(R.string.upload_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(items, key = { it.uri }) { item ->
                    UploadRow(
                        item = item, resolver = resolver, running = running,
                        onRetry = { model.startUploads(album.id, item.uri, read) },
                        onRemove = { model.removeUpload(item.uri) },
                    )
                }
                if (items.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.upload_progress, items.size, done),
                                style = MaterialTheme.typography.titleMedium)
                            if (running) {
                                LinearProgressIndicator(progress = { done.toFloat() / items.size },
                                    modifier = Modifier.fillMaxWidth())
                            }
                            if (!running && failed > 0) {
                                Text(stringResource(R.string.upload_failed_count, failed),
                                    color = MaterialTheme.colorScheme.error)
                            }
                            if (waiting > 0 && !running) {
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .toggleable(value = consent, role = Role.Checkbox) { consent = it },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = consent, onCheckedChange = null)
                                    Text(stringResource(R.string.upload_consent),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.padding(start = 8.dp))
                                }
                                Button(
                                    onClick = { model.startUploads(album.id, read = read) },
                                    enabled = consent, modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(R.string.upload_start, waiting))
                                }
                            }
                            if (!running && done == items.size) {
                                Text(stringResource(R.string.upload_done))
                                Button(onClick = { model.clearUploads(); onBack() }, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.back_to_album_action))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UploadRow(
    item: UploadItem,
    resolver: ContentResolver,
    running: Boolean,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
) {
    val preview by produceState<PhotoPreview?>(null, item.uri) {
        value = try {
            withContext(Dispatchers.IO) { loadPhotoPreview(resolver, Uri.parse(item.uri), ROW_THUMBNAIL_EDGE) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
    val state = item.state
    val busy = state is UploadState.Reading || state is UploadState.InProgress
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(64.dp).clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            preview?.let {
                Image(it.bitmap.asImageBitmap(), contentDescription = stringResource(R.string.selected_photo_description),
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(preview?.displayName ?: stringResource(R.string.upload_unnamed),
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(
                when (state) {
                    UploadState.Idle -> stringResource(R.string.upload_waiting)
                    UploadState.Reading -> stringResource(R.string.upload_reading)
                    is UploadState.InProgress -> stringResource(when (state.step) {
                        UploadStep.REQUESTING -> R.string.upload_requesting
                        UploadStep.UPLOADING -> R.string.upload_sending
                        UploadStep.CONFIRMING -> R.string.upload_confirming
                    })
                    UploadState.Done -> stringResource(R.string.upload_item_done)
                    is UploadState.Failed -> state.message
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state is UploadState.Failed) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (!running) {
            when {
                state is UploadState.Failed && state.retryable ->
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                state != UploadState.Done && !busy ->
                    TextButton(onClick = onRemove) { Text(stringResource(R.string.upload_remove)) }
            }
        }
    }
}
