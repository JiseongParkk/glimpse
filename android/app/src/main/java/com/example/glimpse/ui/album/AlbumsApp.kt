package com.example.glimpse.ui.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import com.example.glimpse.ui.photo.PhotoPickerScreen
import java.util.UUID

// Temporary UI data. Replace this state with the authenticated albums API later.
private data class PreviewAlbum(val id: String, val title: String)

private val albumListSaver = listSaver<List<PreviewAlbum>, String>(
    save = { albums -> albums.flatMap { listOf(it.id, it.title) } },
    restore = { values -> values.chunked(2).map { PreviewAlbum(it[0], it[1]) } }
)

@Composable
fun AlbumsApp() {
    var albums by rememberSaveable(stateSaver = albumListSaver) { mutableStateOf(emptyList<PreviewAlbum>()) }
    var route by rememberSaveable { mutableStateOf("list") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = albums.firstOrNull { it.id == selectedId }
    val photoStates = rememberSaveableStateHolder()
    val backToList = { route = "list" }
    BackHandler(enabled = route == "detail" || route == "photo") {
        route = if (route == "photo") "detail" else "list"
    }

    when {
        route == "create" -> CreateAlbumScreen(
            onBack = backToList,
            onCreate = { title ->
                albums = listOf(PreviewAlbum(UUID.randomUUID().toString(), title)) + albums
                route = "list"
            }
        )
        route == "photo" && selected != null -> photoStates.SaveableStateProvider(selected.id) {
            PhotoPickerScreen(albumTitle = selected.title, onBack = { route = "detail" })
        }
        route == "detail" && selected != null -> AlbumDetailScreen(
            album = selected, onBack = backToList, onPreview = { route = "photo" }
        )
        else -> AlbumListScreen(
            albums = albums,
            onCreate = { route = "create" },
            onOpen = { selectedId = it; route = "detail" }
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
private fun AlbumListScreen(albums: List<PreviewAlbum>, onCreate: () -> Unit, onOpen: (String) -> Unit) {
    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
                contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.tagline), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item { PreviewNotice() }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.my_albums), style = MaterialTheme.typography.headlineSmall)
                        Text(stringResource(R.string.album_count, albums.size), style = MaterialTheme.typography.labelLarge)
                    }
                }
                item {
                    Button(onClick = onCreate, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.create_album))
                    }
                }
                if (albums.isEmpty()) {
                    item {
                        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(R.string.albums_empty), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.albums_empty_hint), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                items(albums, key = { it.id }) { album ->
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
                                Text(stringResource(R.string.album_local_metadata),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateAlbumScreen(onBack: () -> Unit, onCreate: (String) -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var discard by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val normalized = title.trim()
    val valid = normalized.isNotEmpty() && title.length <= 50
    val requestBack = { if (title.isNotEmpty()) discard = true else onBack() }
    val submit = { if (valid) { keyboard?.hide(); onCreate(normalized) } }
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
                    isError = title.length > 50,
                    supportingText = { Text(stringResource(if (title.length > 50) R.string.album_name_too_long
                        else R.string.album_name_length, title.length)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
                PreviewNotice()
                Button(onClick = submit, enabled = valid, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.create_album))
                }
            }
        }
    }
}

@Composable
private fun AlbumDetailScreen(album: PreviewAlbum, onBack: () -> Unit, onPreview: () -> Unit) {
    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back_to_albums)) }
                Text(album.title, style = MaterialTheme.typography.headlineMedium)
                Text(stringResource(R.string.album_local_metadata), color = MaterialTheme.colorScheme.onSurfaceVariant)
                PreviewNotice()
                Text(stringResource(R.string.album_photos), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.album_no_photos))
                Button(onClick = onPreview, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.preview_photo_action))
                }
                Text(stringResource(R.string.album_preview_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
