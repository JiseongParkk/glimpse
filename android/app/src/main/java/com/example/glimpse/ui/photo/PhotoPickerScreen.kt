package com.example.glimpse.ui.photo

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import com.example.glimpse.ui.theme.Ink1
import com.example.glimpse.ui.theme.Ink2
import com.example.glimpse.ui.theme.Ink3
import com.example.glimpse.ui.theme.Violet
import com.example.glimpse.ui.theme.VioletContainer
import com.example.glimpse.ui.theme.VioletDeep
import com.example.glimpse.ui.theme.VioletLight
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
 * Photo selection and preview. [selectedContent] is shown above the primary
 * action once a photo is previewed; it receives the photo and a key that
 * changes on every new pick. Without it (preview mode) only the picker shows.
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
    val isLoading = preview == PreviewState.Loading
    val currentUri = selectedUri
    val isReady = preview is PreviewState.Ready

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Ink1,
        bottomBar = {
            Surface(color = Ink1) {
                Column(
                    modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (selectedContent != null && currentUri != null && isReady) {
                        selectedContent(Uri.parse(currentUri), "$currentUri#$selectionVersion")
                    }
                    PremiumButton(
                        text = stringResource(if (currentUri == null) R.string.select_photo else R.string.select_another_photo),
                        onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                        enabled = !isLoading,
                        primary = true,
                    )
                    if (currentUri != null) {
                        PremiumButton(
                            text = stringResource(R.string.clear_photo),
                            onClick = { selectedUri = null },
                            primary = false,
                        )
                    }
                }
            }
        }
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                if (onBack != null) {
                    TextButton(onClick = onBack) {
                        Text(
                            stringResource(R.string.back_to_album),
                            style = MaterialTheme.typography.labelLarge,
                            color = VioletLight
                        )
                    }
                }

                // Header: app name chip, large headline, quiet tagline.
                if (albumTitle != null) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(Violet.copy(alpha = 0.16f))
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            stringResource(R.string.app_name),
                            style = MaterialTheme.typography.labelMedium,
                            color = VioletLight
                        )
                    }
                }
                Text(
                    albumTitle ?: stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    stringResource(R.string.tagline),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.preview_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(R.string.preview_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                PhotoFrame(preview)

                (preview as? PreviewState.Ready)?.photo?.displayName?.let { name ->
                    Text(
                        name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 4:5 photo card with a soft drop shadow and a light top edge, like a lit glass plate. */
@Composable
private fun PhotoFrame(preview: PreviewState) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier.fillMaxWidth().aspectRatio(4f / 5f)
            .shadow(24.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(shape)
            .background(Ink2)
            .border(
                1.dp,
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.14f), Ink3)),
                shape
            ),
        contentAlignment = Alignment.Center
    ) {
        when (preview) {
            PreviewState.Empty -> Text(
                stringResource(R.string.preview_empty),
                modifier = Modifier.padding(32.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            PreviewState.Loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(28.dp), color = Violet)
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.preview_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            PreviewState.Failed -> Text(
                stringResource(R.string.preview_error),
                modifier = Modifier.padding(32.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
            is PreviewState.Ready -> Image(
                bitmap = preview.photo.bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.selected_photo_description),
                modifier = Modifier.fillMaxSize(),
                // Fit shows the whole photo; nothing is cut off at the edges.
                contentScale = ContentScale.Fit
            )
        }
    }
}

/**
 * Pill button with depth.
 * primary: deep violet gradient, colored glow beneath, and a white highlight on the top edge.
 * secondary: glass surface with a hairline edge.
 * Disabled buttons fade instead of disappearing so the layout stays still.
 */
@Composable
private fun PremiumButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(14.dp)
    val fill = if (primary) {
        // Deep violet only: white text stays above 6.8:1 contrast across the whole button.
        Brush.linearGradient(listOf(VioletDeep, Color(0xFF4A31B8)))
    } else {
        Brush.verticalGradient(listOf(Ink3, Ink2))
    }
    val edge = if (primary) {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.Transparent))
    } else {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent))
    }
    Box(
        modifier = Modifier.fillMaxWidth().height(48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .shadow(
                elevation = if (primary) 12.dp else 0.dp,
                shape = shape,
                ambientColor = VioletDeep,
                spotColor = VioletDeep,
            )
            .clip(shape)
            .background(fill)
            .border(1.dp, edge, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (primary) Color.White else MaterialTheme.colorScheme.onSurface
        )
    }
}
