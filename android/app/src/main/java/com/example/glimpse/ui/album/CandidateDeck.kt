package com.example.glimpse.ui.album

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import com.example.glimpse.data.CandidatePhoto
import com.example.glimpse.data.MatchedFace
import com.example.glimpse.data.MatchDecision
import com.example.glimpse.ui.CandidateDecision
import com.example.glimpse.ui.photo.RemoteThumbnail
import kotlin.math.min
import kotlinx.coroutines.launch

private val Highlight = Color(0xFFFFD166)
private val DeckButtonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

/**
 * "혹시 이 사진에도 있나요?" (issue #22): one photo at a time with the matched face outlined.
 * Swipe right or "나 맞아요" puts it in my photos, swipe left or "아니에요" hides it for good.
 * No score is shown; the member decides.
 */
@Composable
internal fun CandidateDeck(
    candidates: List<CandidatePhoto>,
    remaining: Int,
    lastDecision: CandidateDecision?,
    error: String?,
    onDecide: (CandidatePhoto, MatchDecision) -> Unit,
    onUndo: () -> Unit,
    onDismissError: () -> Unit,
) {
    val candidate = candidates.firstOrNull()
    if (candidate == null && lastDecision == null) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (candidate == null) {
                // All answered: say what the last answer did, and still allow undoing it.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(
                            if (lastDecision?.decision == MatchDecision.CONFIRMED) R.string.candidate_confirmed_notice
                            else R.string.candidate_rejected_notice
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onUndo) { Text(stringResource(R.string.candidate_undo)) }
                }
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.candidate_title), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.candidate_progress, remaining), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(R.string.candidate_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            SwipeCard(candidate, onDecide)
            if (error != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismissError) { Text(stringResource(R.string.close)) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { onDecide(candidate, MatchDecision.REJECTED) },
                    contentPadding = DeckButtonPadding, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.candidate_no_button), maxLines = 1, softWrap = false)
                }
                val undo = stringResource(R.string.candidate_undo_description)
                TextButton(onClick = onUndo, enabled = lastDecision != null, contentPadding = DeckButtonPadding,
                    modifier = Modifier.widthIn(min = 64.dp).heightIn(min = 48.dp)
                        .semantics { contentDescription = undo }) {
                    Text(stringResource(R.string.candidate_undo))
                }
                Button(onClick = { onDecide(candidate, MatchDecision.CONFIRMED) },
                    contentPadding = DeckButtonPadding, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.candidate_yes_button), fontWeight = FontWeight.Bold,
                        maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun SwipeCard(candidate: CandidatePhoto, onDecide: (CandidatePhoto, MatchDecision) -> Unit) {
    val offset = remember(candidate.id) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val yes = stringResource(R.string.candidate_yes)
    val no = stringResource(R.string.candidate_no)
    // A new card (or one brought back by undo) always starts in the middle.
    LaunchedEffect(candidate.id) { offset.snapTo(0f) }
    BoxWithConstraints(Modifier.fillMaxWidth().height(260.dp)) {
        val width = with(LocalDensity.current) { maxWidth.toPx() }
        val threshold = width * 0.28f
        fun fling(decision: MatchDecision) {
            scope.launch {
                offset.animateTo(if (decision == MatchDecision.CONFIRMED) width * 1.2f else -width * 1.2f, tween(180))
                onDecide(candidate, decision)
            }
        }
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    translationX = offset.value
                    rotationZ = offset.value / width * 12f
                }
                .clip(RoundedCornerShape(18.dp))
                .pointerInput(candidate.id) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            when {
                                offset.value > threshold -> fling(MatchDecision.CONFIRMED)
                                offset.value < -threshold -> fling(MatchDecision.REJECTED)
                                else -> scope.launch { offset.animateTo(0f) }
                            }
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f) } },
                    ) { change, amount ->
                        change.consume()
                        scope.launch { offset.snapTo(offset.value + amount) }
                    }
                }
                // Swiping is not the only way: TalkBack users get the same two choices.
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(yes) { onDecide(candidate, MatchDecision.CONFIRMED); true },
                        CustomAccessibilityAction(no) { onDecide(candidate, MatchDecision.REJECTED); true },
                    )
                },
        ) {
            RemoteThumbnail(
                photoId = candidate.id,
                url = candidate.displayUrl,
                contentDescription = stringResource(R.string.candidate_photo_description),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                overlay = candidate.faceBox?.let { box -> { w, h -> FaceHighlight(box, w, h) } },
            )
            val progress = (offset.value / threshold).coerceIn(-1f, 1f)
            Stamp(yes, Color(0xFF8FB2FF), Modifier.align(Alignment.TopStart).alpha(progress.coerceAtLeast(0f)))
            Stamp(no, Color(0xFFC9C9D6), Modifier.align(Alignment.TopEnd).alpha((-progress).coerceAtLeast(0f)))
        }
    }
}

@Composable
private fun Stamp(text: String, color: Color, modifier: Modifier) {
    Surface(
        modifier = modifier.padding(14.dp),
        shape = RoundedCornerShape(10.dp),
        color = Color(0xB3141A2E),
        border = BorderStroke(2.dp, color),
    ) {
        Text(text, color = Color.White, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

/** Outline the matched face. The box is a fraction of the picture, drawn where ContentScale.Fit put it. */
@Composable
private fun FaceHighlight(box: MatchedFace, imageWidth: Int, imageHeight: Int) {
    Canvas(Modifier.fillMaxSize()) {
        if (imageWidth <= 0 || imageHeight <= 0) return@Canvas
        val scale = min(size.width / imageWidth, size.height / imageHeight)
        val shownWidth = imageWidth * scale
        val shownHeight = imageHeight * scale
        val left = (size.width - shownWidth) / 2 + box.left.coerceIn(0f, 1f) * shownWidth
        val top = (size.height - shownHeight) / 2 + box.top.coerceIn(0f, 1f) * shownHeight
        val pad = 4.dp.toPx()
        drawRoundRect(
            color = Highlight,
            topLeft = Offset(left - pad, top - pad),
            size = Size(box.width * shownWidth + pad * 2, box.height * shownHeight + pad * 2),
            cornerRadius = CornerRadius(8.dp.toPx()),
            style = Stroke(width = 3.dp.toPx()),
        )
    }
}
