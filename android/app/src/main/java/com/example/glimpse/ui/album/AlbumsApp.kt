package com.example.glimpse.ui.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import com.example.glimpse.ui.main.GlassRoot
import com.example.glimpse.ui.main.UnscaledContent
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.glimpse.R
import com.example.glimpse.data.Album
import com.example.glimpse.data.AlbumPhoto
import com.example.glimpse.data.GlimpseRepository
import com.example.glimpse.data.GlimpseServices
import com.example.glimpse.ui.ActionState
import com.example.glimpse.ui.DownloadState
import com.example.glimpse.ui.GlimpseViewModel
import com.example.glimpse.ui.InviteInbox
import com.example.glimpse.ui.Loadable
import com.example.glimpse.ui.ManualAddState
import com.example.glimpse.ui.auth.AuthFlow
import com.example.glimpse.ui.main.PreviewApp
import com.example.glimpse.ui.photo.PhotoPickerScreen
import com.example.glimpse.ui.photo.RemoteThumbnail

@Composable
fun AlbumsApp(repository: GlimpseRepository = GlimpseServices.repository) {
    val model: GlimpseViewModel = viewModel { GlimpseViewModel(repository) }
    var route by rememberSaveable { mutableStateOf("list") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(model.signedIn) {
        if (!model.signedIn) route = "list"
    }
    // Invite links opened from outside the app (MainActivity) arrive here.
    val incoming = InviteInbox.token
    LaunchedEffect(incoming) {
        if (incoming != null) {
            model.offerInvite(incoming)
            InviteInbox.token = null
        }
    }
    if (!model.signedIn) {
        AuthFlow(model)
        return
    }
    if (!model.isRemote) {
        // Preview mode (no server): the new app screens run on sample data.
        PreviewApp()
        return
    }

    val shell = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val albums = (model.albums as? Loadable.Ready)?.value.orEmpty()
    val selected = albums.firstOrNull { it.id == selectedId }
    val backToList = { route = "list" }
    BackHandler(enabled = route in setOf("detail", "photo", "settings", "face")) {
        route = if (route == "detail") "list" else "detail"
    }

    if (model.pendingInvite != null) {
        JoinInviteDialog(model, onJoined = { albumId -> selectedId = albumId; route = "detail" })
    }

    when {
        route == "settings" && selected != null -> AlbumSettingsScreen(
            model = model, album = selected, onBack = { route = "detail" },
            onLeft = { selectedId = null; route = "list" },
        )
        route == "settings" && model.albums is Loadable.Ready -> LaunchedEffect(Unit) { route = "list" }
        route == "photo" && selected != null -> UploadPhotoScreen(model, selected, onBack = { route = "detail" })
        route == "face" && selected != null -> FaceProfileScreen(model, selected, onBack = { route = "detail" })
        route == "detail" && selected != null -> GlassRoot {
            UnscaledContent {
                AlbumDetailScreen(model = model, album = selected, onBack = backToList,
                    onAddPhoto = { route = "photo" }, onSettings = { route = "settings" },
                    onManageFace = { route = "face" })
            }
        }
        else -> shell.SaveableStateProvider("glass-home") {
            PreviewApp(remote = model,
                onOpenAlbum = { selectedId = it; route = "detail" },
                onShareAlbum = { selectedId = it; route = "settings" })
        }
    }
}

@Composable
private fun PreviewNotice() {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp)) {
        Text(stringResource(R.string.albums_preview_notice), modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ErrorWithRetry(message: String, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(message, color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
private fun roleLabel(album: Album) =
    stringResource(if (album.role == "OWNER") R.string.album_role_owner else R.string.album_role_member)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumDetailScreen(
    model: GlimpseViewModel,
    album: Album,
    onBack: () -> Unit,
    onAddPhoto: () -> Unit,
    onSettings: () -> Unit,
    onManageFace: () -> Unit,
) {
    LaunchedEffect(album.id) {
        if (model.photosAlbumId != album.id) model.loadPhotos(album.id)
    }
    val photos = if (model.photosAlbumId == album.id) model.photos else Loadable.Loading
    // The "내 사진" tab shows its counts before it is opened, so the face profile and the
    // search are loaded with the album (issue #22: candidates should not hide in a tab).
    LaunchedEffect(album.id, model.isRemote) {
        if (model.isRemote && model.faceAlbumId != album.id) model.openFace(album.id)
    }
    val faceReady = model.faceAlbumId == album.id && (model.faceProfile as? Loadable.Ready)?.value?.isReady == true
    LaunchedEffect(album.id, faceReady) {
        if (faceReady && model.search == null) model.searchMyPhotos(album.id)
    }
    // 0 = all photos, 1 = my photos (S03). Preview mode has no face search.
    var tab by rememberSaveable(album.id) { mutableStateOf(0) }
    var openPhotoId by rememberSaveable(album.id) { mutableStateOf<String?>(null) }
    val messages = remember(album.id) { SnackbarHostState() }
    val savedMessage = stringResource(R.string.download_saved)
    val download = model.download
    LaunchedEffect(download) {
        if (tab == 1 && download is DownloadState.Saved && download.photoId == openPhotoId) {
            openPhotoId = null
            messages.showSnackbar(savedMessage)
        }
    }
    val openPhoto: (String) -> Unit = { id ->
        model.resetDeletePhoto()
        model.resetDownload()
        openPhotoId = id
    }

    Scaffold(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(messages) }) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onBack, modifier = Modifier.weight(1f, fill = false)) {
                        Text(stringResource(R.string.back_to_albums))
                    }
                    Spacer(Modifier.weight(1f))
                    if (model.isRemote) {
                        TextButton(onClick = onSettings) { Text(stringResource(R.string.album_settings)) }
                    }
                }
                Text(album.title, style = MaterialTheme.typography.headlineMedium)
                Text(roleLabel(album), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!model.isRemote) PreviewNotice()
                if (model.isRemote) {
                    PrimaryTabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 },
                            text = { Text(stringResource(R.string.tab_all_photos)) })
                        Tab(selected = tab == 1, onClick = { tab = 1 },
                            text = { Text(myPhotosTabLabel(model, album)) })
                    }
                }
                if (tab == 1 && model.isRemote) {
                    MyPhotosTab(model, album, onManageFace, openPhoto)
                } else {
                    model.activity?.let { ActivityCard(it) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.album_photos), style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f))
                        if (model.isRemote) {
                            TextButton(onClick = { model.loadPhotos(album.id) }) { Text(stringResource(R.string.refresh)) }
                        }
                    }
                    when (photos) {
                        Loadable.Loading -> CircularProgressIndicator()
                        is Loadable.Failed -> ErrorWithRetry(photos.message) { model.loadPhotos(album.id) }
                        is Loadable.Ready ->
                            if (photos.value.isEmpty()) Text(stringResource(R.string.album_no_photos))
                            else PhotoGrid(photos.value, album, onEdit = { model.editDates(album.id, it) }) { openPhoto(it.id) }
                    }
                }
                Button(onClick = onAddPhoto, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (model.isRemote) R.string.upload_photo_action else R.string.preview_photo_action))
                }
                if (!model.isRemote) {
                    Text(stringResource(R.string.album_preview_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    model.dateDraft?.takeIf { it.albumId == album.id }?.let { DateEditor(it, model) }
    openPhotoId?.let { id ->
        val albumPhoto = (photos as? Loadable.Ready)?.value?.firstOrNull { it.id == id }
        // A match may be outside the loaded album page. The search API only returns READY photos.
        val (url, status) = if (tab == 1) {
            if (model.faceAlbumId != album.id) return@let
            val found = (model.search as? Loadable.Ready)?.value?.photos?.firstOrNull { it.id == id }
                ?: return@let
            found.displayUrl to "READY"
        } else {
            if (albumPhoto == null) return@let
            albumPhoto.displayUrl to albumPhoto.status
        }
        val canManage = model.isRemote && (album.role == "OWNER" || albumPhoto?.uploadedByMe == true)
        PhotoViewerDialog(
            photoId = id,
            displayUrl = url,
            albumPhoto = albumPhoto,
            statusLabel = photoStatusLabel(status),
            canRetryAnalysis = canManage && status == "FAILED",
            retryState = model.retryAnalysisState,
            onRetryAnalysis = { model.retryAnalysis(album.id, id) },
            canDelete = canManage,
            deleteState = model.deletePhotoState,
            onDelete = { model.deletePhoto(album.id, id) { openPhotoId = null } },
            canDownload = model.isRemote,
            download = download,
            onDownload = { model.downloadPhoto(album.id, id) },
            onLocationRequested = model::downloadLocationRequested,
            onSave = model::saveDownload,
            onClose = { openPhotoId = null; model.resetManualAdd() },
            extra = if (tab == 0 && faceReady && status == "READY") {
                { MyPhotoAction(model, album.id, albumPhoto) }
            } else null,
        )
    }
}

/** "내 사진 N · 확인 M" once a search has run, plain "내 사진" before that. */
@Composable
private fun myPhotosTabLabel(model: GlimpseViewModel, album: Album): String {
    val result = (model.search as? Loadable.Ready)?.value?.takeIf { model.faceAlbumId == album.id }
        ?: return stringResource(R.string.tab_my_photos)
    return if (result.candidateCount > 0) {
        stringResource(R.string.tab_my_photos_with_candidates, result.photos.size, result.candidateCount)
    } else {
        stringResource(R.string.tab_my_photos_count, result.photos.size)
    }
}

@Composable
private fun photoStatusLabel(status: String) = stringResource(
    when (status) {
        "QUEUED" -> R.string.photo_status_queued
        "PROCESSING" -> R.string.photo_status_processing
        "READY" -> R.string.photo_status_ready
        "NO_FACE" -> R.string.photo_status_no_face
        "FAILED" -> R.string.photo_status_failed
        else -> R.string.photo_status_unknown
    }
)

@Composable
private fun PhotoGrid(photos: List<AlbumPhoto>, album: Album, onEdit: (List<AlbumPhoto>) -> Unit,
                      onOpen: (AlbumPhoto) -> Unit) {
    var picking by rememberSaveable(album.id) { mutableStateOf(false) }
    var selected by rememberSaveable(album.id) { mutableStateOf(arrayListOf<String>()) }
    val editable = photos.filter { album.role == "OWNER" || it.uploadedByMe }
    val groups = remember(photos, java.util.TimeZone.getDefault().id) {
        photoDateGroups(photos)
    }
    val waiting = photos.count { it.status == "QUEUED" || it.status == "PROCESSING" }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.photo_summary, photos.size, waiting),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (editable.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picking = !picking; selected = arrayListOf() }) {
                    Text(if (picking) "선택 취소" else "날짜 변경")
                }
                if (picking) {
                    val targets = editable.filter { it.id in selected }
                    Button(enabled = targets.isNotEmpty(), onClick = {
                        onEdit(targets)
                        picking = false
                        selected = arrayListOf()
                    }) { Text("날짜 지정 (${targets.size})") }
                }
            }
        }
        groups.forEach { (day, group) ->
            Text(day, style = MaterialTheme.typography.titleMedium)
            group.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { photo ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val allowed = album.role == "OWNER" || photo.uploadedByMe
                            val action = if (picking) Modifier.toggleable(value = photo.id in selected,
                                enabled = allowed, role = Role.Checkbox, onValueChange = { checked ->
                                    selected = ArrayList(if (checked) selected + photo.id else selected - photo.id)
                                })
                            else Modifier.clickable { onOpen(photo) }
                            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).then(action)) {
                                RemoteThumbnail(photoId = photo.id, url = photo.displayUrl,
                                    contentDescription = stringResource(R.string.album_photo_description),
                                    modifier = Modifier.fillMaxSize())
                                if (picking) Surface(modifier = Modifier.align(Alignment.TopEnd)) {
                                    Checkbox(checked = photo.id in selected, onCheckedChange = null, enabled = allowed)
                                }
                            }
                            Text(photoStatusLabel(photo.status), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun UploadPhotoScreen(model: GlimpseViewModel, album: Album, onBack: () -> Unit) {
    if (model.isRemote) {
        MultiUploadScreen(model, album, onBack)
    } else {
        PhotoPickerScreen(albumTitle = album.title, onBack = onBack)
    }
}


/**
 * "여기 나도 있어요" in the photo viewer: adds a photo the search missed to my photos.
 * It never changes the registered face (issue #22).
 */
@Composable
private fun MyPhotoAction(model: GlimpseViewModel, albumId: String, photo: AlbumPhoto?) {
    photo ?: return
    val state = model.manualAdd
    when {
        state is ManualAddState.Added && state.photoId == photo.id -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.added_to_my_photos), color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { model.undoAddToMyPhotos(albumId, photo.id) }) {
                Text(stringResource(R.string.candidate_undo))
            }
        }
        model.isInMyPhotos(albumId, photo.id) -> Text(stringResource(R.string.in_my_photos),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (state is ManualAddState.Failed && state.photoId == photo.id) {
                Text(state.message, color = MaterialTheme.colorScheme.error)
            }
            OutlinedButton(
                onClick = { model.addToMyPhotos(albumId, photo) },
                enabled = !(state is ManualAddState.Busy),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.add_to_my_photos)) }
            Text(stringResource(R.string.add_to_my_photos_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
