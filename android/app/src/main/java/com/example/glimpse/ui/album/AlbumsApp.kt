package com.example.glimpse.ui.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.glimpse.R
import com.example.glimpse.data.Album
import com.example.glimpse.data.AlbumPhoto
import com.example.glimpse.data.GlimpseRepository
import com.example.glimpse.data.GlimpseServices
import com.example.glimpse.data.UploadStep
import com.example.glimpse.data.readPhotoForUpload
import com.example.glimpse.ui.ActionState
import com.example.glimpse.ui.GlimpseViewModel
import com.example.glimpse.ui.InviteInbox
import com.example.glimpse.ui.Loadable
import com.example.glimpse.ui.UploadState
import com.example.glimpse.ui.auth.AuthFlow
import com.example.glimpse.ui.photo.PhotoPickerScreen
import com.example.glimpse.ui.photo.RemoteThumbnail
import java.util.UUID

private const val TITLE_MAX_LENGTH = 50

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
        route == "create" -> CreateAlbumScreen(
            state = model.createState,
            isRemote = model.isRemote,
            onBack = backToList,
            onCreate = { title, requestId -> model.createAlbum(title, requestId) { route = "list" } },
        )
        route == "photo" && selected != null -> UploadPhotoScreen(model, selected, onBack = { route = "detail" })
        route == "face" && selected != null -> FaceProfileScreen(model, selected, onBack = { route = "detail" })
        route == "detail" && selected != null -> AlbumDetailScreen(
            model = model, album = selected, onBack = backToList, onAddPhoto = { route = "photo" },
            onSettings = { route = "settings" }, onManageFace = { route = "face" },
        )
        else -> AlbumListScreen(
            model = model,
            onCreate = { model.resetCreateState(); route = "create" },
            onOpen = { selectedId = it; route = "detail" },
        )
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

@Composable
private fun AlbumListScreen(model: GlimpseViewModel, onCreate: () -> Unit, onOpen: (String) -> Unit) {
    val state = model.albums
    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
                contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.tagline), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (model.isRemote) {
                            TextButton(onClick = model::signOut) { Text(stringResource(R.string.sign_out)) }
                        }
                    }
                }
                if (!model.isRemote) item { PreviewNotice() }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.my_albums), style = MaterialTheme.typography.headlineSmall)
                        if (state is Loadable.Ready) {
                            Text(stringResource(R.string.album_count, state.value.size),
                                style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                item {
                    Button(onClick = onCreate, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.create_album))
                    }
                }
                if (model.isRemote) {
                    item { JoinWithLinkButton(model) }
                }
                when (state) {
                    Loadable.Loading -> item {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    is Loadable.Failed -> item { ErrorWithRetry(state.message, model::refreshAlbums) }
                    is Loadable.Ready -> {
                        if (state.value.isEmpty()) item { EmptyAlbums() }
                        items(state.value, key = { it.id }) { album -> AlbumCard(album, onOpen) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyAlbums() {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.albums_empty), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.albums_empty_hint), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun AlbumCard(album: Album, onOpen: (String) -> Unit) {
    Card(onClick = { onOpen(album.id) }, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.primaryContainer,
                RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Text(album.title.take(1), style = MaterialTheme.typography.headlineSmall)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(album.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(roleLabel(album), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CreateAlbumScreen(
    state: ActionState,
    isRemote: Boolean,
    onBack: () -> Unit,
    onCreate: (title: String, requestId: String) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf("") }
    var discard by rememberSaveable { mutableStateOf(false) }
    // One ID per draft, so a retried create cannot make a second album.
    val requestId = rememberSaveable { "album-${UUID.randomUUID()}" }
    val keyboard = LocalSoftwareKeyboardController.current
    val busy = state == ActionState.Busy
    val normalized = title.trim()
    val valid = normalized.isNotEmpty() && title.length <= TITLE_MAX_LENGTH && !busy
    val requestBack: () -> Unit = {
        if (!busy) {
            if (title.isNotEmpty()) discard = true else onBack()
        }
    }
    val submit = { if (valid) { keyboard?.hide(); onCreate(normalized, requestId) } }
    BackHandler { requestBack() }
    if (discard) {
        AlertDialog(onDismissRequest = { discard = false },
            title = { Text(stringResource(R.string.discard_album_title)) },
            text = { Text(stringResource(R.string.discard_album_message)) },
            confirmButton = { TextButton(onClick = { discard = false; onBack() }) {
                Text(stringResource(R.string.discard_album))
            } },
            dismissButton = { TextButton(onClick = { discard = false }) {
                Text(stringResource(R.string.keep_editing))
            } })
    }
    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                TextButton(onClick = requestBack) { Text(stringResource(R.string.back_to_albums)) }
                Text(stringResource(R.string.create_album), style = MaterialTheme.typography.headlineMedium)
                Text(stringResource(R.string.create_album_hint))
                OutlinedTextField(value = title, onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.album_name)) },
                    placeholder = { Text(stringResource(R.string.album_name_example)) }, singleLine = true,
                    enabled = !busy,
                    isError = title.length > TITLE_MAX_LENGTH,
                    supportingText = { Text(stringResource(if (title.length > TITLE_MAX_LENGTH) R.string.album_name_too_long
                        else R.string.album_name_length, title.length)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
                if (!isRemote) PreviewNotice()
                if (state is ActionState.Failed) Text(state.message, color = MaterialTheme.colorScheme.error)
                Button(onClick = submit, enabled = valid, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (busy) R.string.creating_album else R.string.create_album))
                }
            }
        }
    }
}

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
    // 0 = all photos, 1 = my photos (S03). Preview mode has no face search.
    var tab by rememberSaveable(album.id) { mutableStateOf(0) }
    var openPhotoId by rememberSaveable(album.id) { mutableStateOf<String?>(null) }
    Scaffold { insets ->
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
                            text = { Text(stringResource(R.string.tab_my_photos)) })
                    }
                }
                if (tab == 1 && model.isRemote) {
                    MyPhotosTab(model, album, onManageFace)
                } else {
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
                            else PhotoGrid(photos.value, onOpen = { openPhotoId = it.id; model.resetDeletePhoto() })
                    }
                    val opened = (photos as? Loadable.Ready)?.value?.firstOrNull { it.id == openPhotoId }
                    if (opened != null) {
                        PhotoViewerDialog(
                            photo = opened,
                            statusLabel = photoStatusLabel(opened.status),
                            canDelete = model.isRemote && (opened.uploadedByMe || album.role == "OWNER"),
                            deleteState = model.deletePhotoState,
                            onDelete = { model.deletePhoto(album.id, opened.id) { openPhotoId = null } },
                            onClose = { openPhotoId = null },
                        )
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
private fun PhotoGrid(photos: List<AlbumPhoto>, onOpen: (AlbumPhoto) -> Unit) {
    val waiting = photos.count { it.status == "QUEUED" || it.status == "PROCESSING" }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.photo_summary, photos.size, waiting),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // At most 100 photos per page in M1, so a plain grid inside the scrolling column is enough.
        photos.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { photo ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RemoteThumbnail(
                            photoId = photo.id,
                            url = photo.displayUrl,
                            contentDescription = stringResource(R.string.album_photo_description),
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                                .clickable { onOpen(photo) },
                        )
                        Text(photoStatusLabel(photo.status), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun UploadPhotoScreen(model: GlimpseViewModel, album: Album, onBack: () -> Unit) {
    if (!model.isRemote) {
        PhotoPickerScreen(albumTitle = album.title, onBack = onBack)
        return
    }
    val resolver = LocalContext.current.contentResolver
    PhotoPickerScreen(albumTitle = album.title, onBack = onBack) { uri, selectionKey ->
        // A new pick gets a new upload ID; retries of the same pick reuse it.
        val requestId = rememberSaveable(selectionKey) { "upload-${UUID.randomUUID()}" }
        LaunchedEffect(selectionKey) { model.prepareUpload(selectionKey) }
        UploadSection(
            state = model.upload,
            onUpload = { model.upload(album.id, requestId) { readPhotoForUpload(resolver, uri) } },
            onDone = onBack,
        )
    }
}

@Composable
private fun UploadSection(state: UploadState, onUpload: () -> Unit, onDone: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (state) {
            UploadState.Idle -> Button(onClick = onUpload, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.upload_to_album))
            }
            UploadState.Reading, is UploadState.InProgress -> {
                val label = when ((state as? UploadState.InProgress)?.step) {
                    null -> R.string.upload_reading
                    UploadStep.REQUESTING -> R.string.upload_requesting
                    UploadStep.UPLOADING -> R.string.upload_sending
                    UploadStep.CONFIRMING -> R.string.upload_confirming
                }
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(label))
            }
            UploadState.Done -> {
                Text(stringResource(R.string.upload_done))
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.back_to_album_action))
                }
            }
            is UploadState.Failed -> {
                Text(state.message, color = MaterialTheme.colorScheme.error)
                if (state.retryable) {
                    Button(onClick = onUpload, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.retry))
                    }
                } else {
                    Text(stringResource(R.string.upload_pick_another), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
