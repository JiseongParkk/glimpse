package com.example.glimpse.ui.album

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import com.example.glimpse.data.Album
import com.example.glimpse.data.FoundPhoto
import com.example.glimpse.data.UploadStep
import com.example.glimpse.data.readPhotoForUpload
import com.example.glimpse.ui.ActionState
import com.example.glimpse.ui.GlimpseViewModel
import com.example.glimpse.ui.Loadable
import com.example.glimpse.ui.UploadState
import com.example.glimpse.ui.photo.PhotoPreview
import com.example.glimpse.ui.photo.RemoteThumbnail
import com.example.glimpse.ui.photo.loadPhotoPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "내 사진" tab of the album screen (S03): prompt to register, or search results (SD-05). */
@Composable
internal fun MyPhotosTab(
    model: GlimpseViewModel,
    album: Album,
    onManageFace: () -> Unit,
    onOpen: (String) -> Unit,
) {
    LaunchedEffect(album.id) {
        if (model.faceAlbumId != album.id) model.openFace(album.id)
    }
    val profileState = if (model.faceAlbumId == album.id) model.faceProfile else Loadable.Loading
    when (val profile = profileState) {
        Loadable.Loading -> CircularProgressIndicator()
        is Loadable.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(profile.message, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { model.openFace(album.id) }) { Text(stringResource(R.string.retry)) }
        }
        is Loadable.Ready -> if (!profile.value.isReady) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.my_photos_intro_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.my_photos_intro_body), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = onManageFace, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.register_face))
                    }
                }
            }
        } else {
            // First visit to the tab runs the search; later visits keep the last result.
            LaunchedEffect(album.id) { if (model.search == null) model.searchMyPhotos(album.id) }
            SearchResults(model, album, onOpen)
            TextButton(onClick = onManageFace) { Text(stringResource(R.string.manage_face)) }
        }
    }
}

@Composable
private fun SearchResults(model: GlimpseViewModel, album: Album, onOpen: (String) -> Unit) {
    val ready = (model.search as? Loadable.Ready)?.value
    // "혹시 이 사진에도 있나요?" sits on top of the results, so nobody has to look for it (issue #22).
    if (ready != null) {
        CandidateDeck(
            candidates = ready.candidates,
            remaining = ready.candidateCount,
            lastDecision = model.lastDecision?.takeIf { it.albumId == album.id },
            error = model.decisionError,
            onDecide = { candidate, decision -> model.decideCandidate(album.id, candidate, decision) },
            onUndo = model::undoDecision,
            onDismissError = model::dismissDecisionError,
        )
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (ready != null) stringResource(R.string.my_photos_found_title_count, ready.photos.size)
            else stringResource(R.string.my_photos_found_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { model.searchMyPhotos(album.id) }, enabled = model.search != Loadable.Loading) {
            Text(stringResource(R.string.search_again))
        }
    }
    when (val state = model.search) {
        null, Loadable.Loading -> Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(24.dp))
            Text(stringResource(R.string.searching))
        }
        is Loadable.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
        is Loadable.Ready -> {
            val result = state.value
            if (result.pendingCount > 0) {
                // Distinguish "no results" from "not analyzed yet" (design section 16).
                Notice(stringResource(R.string.search_pending_notice, result.pendingCount))
            }
            if (result.truncated) Notice(stringResource(R.string.search_truncated_notice))
            if (result.photos.isEmpty()) {
                Text(stringResource(
                    if (result.candidates.isNotEmpty()) R.string.search_no_results_with_candidates
                    else R.string.search_no_results
                ))
            } else {
                Text(stringResource(R.string.search_result_count, result.photos.size),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectableResults(model, album.id, result.photos, onOpen)
            }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
        Text(text, Modifier.padding(12.dp).fillMaxWidth(), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SelectableResults(model: GlimpseViewModel, albumId: String, photos: List<FoundPhoto>, onOpen: (String) -> Unit) {
    var selecting by rememberSaveable(albumId) { mutableStateOf(false) }
    var selected by rememberSaveable(albumId) { mutableStateOf(arrayListOf<String>()) }
    var pending by rememberSaveable(albumId) { mutableStateOf(arrayListOf<String>()) }
    val resolver = LocalContext.current.applicationContext.contentResolver
    val ids = photos.map { it.id }.distinct()
    val selectedIds = selected.intersect(ids.toSet())
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) model.saveOriginals(albumId, pending) { writeOriginalToFolder(resolver, tree, it) }
        pending = arrayListOf()
    }
    val progress = model.batchSave?.takeIf { it.albumId == albumId }
    val enabled = model.batchSave?.busy != true && pending.isEmpty()
    fun chooseFolder(targets: Collection<String>) {
        pending = ArrayList(targets)
        folder.launch(null)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = enabled, onClick = {
            selecting = !selecting
            selected = arrayListOf()
        }) { Text(if (selecting) "선택 취소" else "여러 장 선택") }
        OutlinedButton(onClick = { chooseFolder(ids) }, enabled = enabled) { Text("전체 저장 (${ids.size})") }
    }
    if (selecting) {
        Button(onClick = { chooseFolder(selectedIds) }, enabled = enabled && selectedIds.isNotEmpty()) {
            Text("선택 저장 (${selectedIds.size})")
        }
    }
    progress?.let {
        Text(if (it.busy) "원본 저장 중 ${it.finished}/${it.total}" else "저장 완료 ${it.saved}장 · 실패 ${it.failedIds.size}장")
        val failed = it.failedIds.intersect(ids.toSet())
        if (!it.busy && failed.isNotEmpty()) {
            TextButton(enabled = enabled, onClick = { chooseFolder(failed) }) { Text("실패한 사진 다시 저장") }
        }
    }
    FoundGrid(photos, selecting, selectedIds, onOpen) { id ->
        selected = ArrayList(if (id in selectedIds) selectedIds - id else selectedIds + id)
    }
}

@Composable
private fun FoundGrid(photos: List<FoundPhoto>, selecting: Boolean, selected: Set<String>,
                      onOpen: (String) -> Unit, onToggle: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Ordered by similarity, then confirmed and hand-added ones; the value is a ranking,
        // not a probability (section 01), and is never shown.
        photos.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { photo ->
                    val action = if (selecting) Modifier.toggleable(value = photo.id in selected,
                        role = Role.Checkbox, onValueChange = { onToggle(photo.id) })
                    else Modifier.clickable { onOpen(photo.id) }
                    Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(12.dp)).then(action)) {
                        RemoteThumbnail(photoId = photo.id, url = photo.displayUrl,
                            contentDescription = stringResource(R.string.album_photo_description),
                            modifier = Modifier.fillMaxSize())
                        if (selecting) Surface(modifier = Modifier.align(Alignment.TopEnd)) {
                            Checkbox(checked = photo.id in selected, onCheckedChange = null)
                        }
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Screen S05: consent, one frontal photo, register / replace / delete (SD-04, UC-07, UC-11). */
@Composable
internal fun FaceProfileScreen(model: GlimpseViewModel, album: Album, onBack: () -> Unit) {
    LaunchedEffect(album.id) {
        if (model.faceAlbumId != album.id) model.openFace(album.id)
        model.resetFaceRegistration()
    }
    var replacing by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val profile = (model.faceProfile as? Loadable.Ready)?.value
    val ready = profile?.isReady == true

    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back_to_album)) }
                Text(stringResource(R.string.face_title), style = MaterialTheme.typography.headlineMedium)
                Text(album.title, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    model.faceProfile == Loadable.Loading -> CircularProgressIndicator()
                    model.faceProfile is Loadable.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text((model.faceProfile as Loadable.Failed).message, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = { model.openFace(album.id) }) { Text(stringResource(R.string.retry)) }
                    }
                    ready && !replacing && model.faceRegistration != UploadState.Done -> RegisteredFace(
                        model = model,
                        consentedAt = profile?.consentedAt,
                        onReplace = { replacing = true; model.resetFaceRegistration() },
                        onDelete = { confirmDelete = true },
                    )
                    else -> RegisterForm(model, album, onDone = { replacing = false; onBack() })
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_face_title)) },
            text = { Text(stringResource(R.string.delete_face_message)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; model.deleteFace(album.id) }) {
                    Text(stringResource(R.string.delete_face), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun RegisteredFace(model: GlimpseViewModel, consentedAt: String?, onReplace: () -> Unit, onDelete: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.face_registered), style = MaterialTheme.typography.titleMedium)
            if (consentedAt != null) {
                Text(stringResource(R.string.face_consented_at, consentedAt.take(10)),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Button(onClick = onReplace, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.replace_face)) }
    val deleting = model.faceDeleteState
    if (deleting is ActionState.Failed) Text(deleting.message, color = MaterialTheme.colorScheme.error)
    OutlinedButton(
        onClick = onDelete,
        enabled = deleting != ActionState.Busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.delete_face)) }
    Text(stringResource(R.string.delete_face_scope), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun RegisterForm(model: GlimpseViewModel, album: Album, onDone: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var agreed by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) {
            selected = uri.toString()
            model.resetFaceRegistration()
        }
    }
    val state = model.faceRegistration
    val busy = state is UploadState.Reading || state is UploadState.InProgress

    // Consent comes before choosing a photo, separately from sign-in (design section 16).
    Text(stringResource(R.string.consent_title), style = MaterialTheme.typography.titleLarge)
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.consent_purpose), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.consent_processing), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.consent_retention), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.consent_others), style = MaterialTheme.typography.bodyMedium)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = agreed, onCheckedChange = { agreed = it }, enabled = !busy)
        Text(stringResource(R.string.consent_agree))
    }
    Text(stringResource(R.string.face_photo_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedButton(
        onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
        enabled = agreed && !busy,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(if (selected == null) R.string.pick_face_photo else R.string.pick_another_photo)) }

    val uri = selected?.let(Uri::parse)
    if (uri != null) LocalPreview(uri)

    when (state) {
        UploadState.Reading, is UploadState.InProgress -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(
                when ((state as? UploadState.InProgress)?.step) {
                    null -> R.string.upload_reading
                    UploadStep.REQUESTING -> R.string.upload_requesting
                    UploadStep.UPLOADING -> R.string.upload_sending
                    UploadStep.CONFIRMING -> R.string.face_checking
                }
            ))
        }
        UploadState.Done -> {
            Text(stringResource(R.string.face_register_done))
            Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.go_find_my_photos))
            }
        }
        is UploadState.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
        UploadState.Idle -> Unit
    }
    if (state != UploadState.Done) {
        Button(
            onClick = { if (uri != null) model.registerFace(album.id) { readPhotoForUpload(resolver, uri) } },
            enabled = agreed && uri != null && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.register_face)) }
    }
}

@Composable
private fun LocalPreview(uri: Uri) {
    val resolver = LocalContext.current.contentResolver
    val preview by produceState<PhotoPreview?>(null, uri) {
        value = try {
            withContext(Dispatchers.IO) { loadPhotoPreview(resolver, uri) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    val bitmap = preview?.bitmap ?: return
    Box(Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(16.dp))) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.selected_photo_description),
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
    }
}
