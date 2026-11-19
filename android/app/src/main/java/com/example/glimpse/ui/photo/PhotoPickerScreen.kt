package com.example.glimpse.ui.photo

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface PreviewState {
    data object Empty : PreviewState
    data object Loading : PreviewState
    data object Failed : PreviewState
    data class Ready(val photo: PhotoPreview) : PreviewState
}

/**
 * Photo selection and preview. [selectedContent] is shown under a successfully
 * previewed photo; it receives the photo and a key that changes on every new pick.
 */
@Composable
fun PhotoPickerScreen(
    albumTitle: String? = null,
    onBack: (() -> Unit)? = null,
    selectedContent: (@Composable (uri: Uri, selectionKey: String) -> Unit)? = null,
) {
    var selectedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var selectionVersion by rememberSaveable { mutableStateOf(0) }
    val resolver = LocalContext.current.contentResolver
    val preview by produceState<PreviewState>(PreviewState.Empty, selectedUri, selectionVersion) {
        val uri = selectedUri
        if (uri == null) {
            value = PreviewState.Empty
        } else {
            value = PreviewState.Loading
            value = try {
                val photo = withContext(Dispatchers.IO) { loadPhotoPreview(resolver, Uri.parse(uri)) }
                PreviewState.Ready(photo)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PreviewState.Failed
            } catch (_: OutOfMemoryError) {
                PreviewState.Failed
            }
        }
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        // Cancellation keeps the existing selection and its preview intact.
        if (uri != null) {
            selectedUri = uri.toString()
            selectionVersion += 1
        }
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (onBack != null) {
                    TextButton(onClick = onBack) { Text(stringResource(R.string.back_to_album)) }
                }
                Text(albumTitle ?: stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                Text(
                    stringResource(R.string.tagline),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.preview_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.preview_description), style = MaterialTheme.typography.bodyMedium)

                val shape = RoundedCornerShape(20.dp)
                Box(
                    modifier = Modifier.fillMaxWidth().height(320.dp).clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
                    contentAlignment = Alignment.Center
                ) {
                    when (val state = preview) {
                        PreviewState.Empty -> Text(
                            stringResource(R.string.preview_empty), modifier = Modifier.padding(24.dp),
                            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        PreviewState.Loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(Modifier.size(32.dp))
                            Spacer(Modifier.height(12.dp))
                            Text(stringResource(R.string.preview_loading))
                        }
                        PreviewState.Failed -> Text(
                            stringResource(R.string.preview_error), modifier = Modifier.padding(24.dp),
                            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error
                        )
                        is PreviewState.Ready -> Image(
                            bitmap = state.photo.bitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.selected_photo_description),
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit
                        )
                    }
                }
                (preview as? PreviewState.Ready)?.photo?.displayName?.let { name ->
                    Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(
                    onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                    modifier = Modifier.fillMaxWidth(), enabled = preview != PreviewState.Loading
                ) {
                    Text(stringResource(if (selectedUri == null) R.string.select_photo else R.string.select_another_photo))
                }
                if (selectedUri != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { selectedUri = null }) {
                            Text(stringResource(R.string.clear_photo))
                        }
                    }
                }
                val uri = selectedUri
                if (selectedContent != null && uri != null && preview is PreviewState.Ready) {
                    selectedContent(Uri.parse(uri), "$uri#$selectionVersion")
                }
            }
        }
    }
}
