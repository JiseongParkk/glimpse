package com.example.glimpse.ui.album

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.glimpse.R
import com.example.glimpse.data.AlbumPhoto
import com.example.glimpse.ui.ActionState
import com.example.glimpse.ui.DownloadState
import com.example.glimpse.ui.photo.RemoteThumbnail
import java.io.IOException

/**
 * Screen S06 in a dialog: the photo, its analysis status, saving the original (FR-09)
 * and, for the uploader or the album owner, deletion (UC-10).
 */
@Composable
internal fun PhotoViewerDialog(
    photoId: String,
    displayUrl: String,
    albumPhoto: AlbumPhoto?,
    statusLabel: String,
    canRetryAnalysis: Boolean,
    retryState: ActionState,
    onRetryAnalysis: () -> Unit,
    canDelete: Boolean,
    deleteState: ActionState,
    onDelete: () -> Unit,
    canDownload: Boolean,
    download: DownloadState,
    onDownload: () -> Unit,
    onLocationRequested: () -> Unit,
    onSave: (write: ((ByteArray) -> Unit)?) -> Unit,
    onClose: () -> Unit,
    /** Extra actions under the download button, e.g. "여기 나도 있어요". */
    extra: (@Composable () -> Unit)? = null,
) {
    var confirm by rememberSaveable(photoId) { mutableStateOf(false) }
    val resolver = LocalContext.current.contentResolver
    val saveTo: (Uri?) -> Unit = { uri ->
        onSave(uri?.let { target ->
            { bytes: ByteArray ->
                resolver.openOutputStream(target)?.use { it.write(bytes) } ?: throw IOException("No output stream")
            }
        })
    }
    // The system save dialog needs a concrete type; originals are only JPEG or PNG.
    val saveJpeg = rememberLauncherForActivityResult(CreateDocument("image/jpeg"), saveTo)
    val savePng = rememberLauncherForActivityResult(CreateDocument("image/png"), saveTo)
    LaunchedEffect(download) {
        if (download is DownloadState.Ready && download.photoId == photoId) {
            // Moves to ChoosingLocation first, so recomposition after rotation does not open a second dialog.
            onLocationRequested()
            (if (download.file.mimeType == "image/png") savePng else saveJpeg).launch(download.file.fileName)
        }
    }

    val mine = download.photoId == photoId
    val saving = mine && download !is DownloadState.Saved && download !is DownloadState.Failed
    val busy = deleteState == ActionState.Busy || retryState == ActionState.Busy || saving
    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(24.dp), modifier = Modifier.widthIn(max = 600.dp).padding(16.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RemoteThumbnail(
                    photoId = photoId,
                    url = displayUrl,
                    contentDescription = stringResource(R.string.album_photo_description),
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)),
                    contentScale = ContentScale.Fit,
                )
                val uploader = when {
                    albumPhoto?.uploadedByMe == true -> stringResource(R.string.uploader_me)
                    albumPhoto?.uploaderName != null -> albumPhoto.uploaderName
                    else -> stringResource(R.string.uploader_unknown)
                }
                Text(stringResource(R.string.photo_uploader, uploader), style = MaterialTheme.typography.bodyMedium)
                Text(statusLabel, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (deleteState is ActionState.Failed) {
                    Text(deleteState.message, color = MaterialTheme.colorScheme.error)
                }
                if (retryState is ActionState.Failed) {
                    Text(retryState.message, color = MaterialTheme.colorScheme.error)
                }
                if (canRetryAnalysis) {
                    Text(stringResource(R.string.analysis_failed_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = onRetryAnalysis, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.retry_analysis))
                    }
                }
                if (mine && download is DownloadState.Saved) {
                    Text(stringResource(R.string.download_saved), color = MaterialTheme.colorScheme.primary)
                }
                if (mine && download is DownloadState.Failed) {
                    Text(download.message, color = MaterialTheme.colorScheme.error)
                }
                if (canDownload) {
                    OutlinedButton(onClick = onDownload, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.download_original))
                    }
                }
                extra?.invoke()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (canDelete) {
                        OutlinedButton(
                            onClick = { confirm = true },
                            enabled = !busy,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) { Text(stringResource(R.string.delete_photo)) }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.close)) }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.delete_photo_title)) },
            text = { Text(stringResource(R.string.delete_photo_message)) },
            confirmButton = {
                TextButton(onClick = { confirm = false; onDelete() }) {
                    Text(stringResource(R.string.delete_photo), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
