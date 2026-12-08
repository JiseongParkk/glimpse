package com.example.glimpse.ui

import com.example.glimpse.data.CandidatePhoto
import com.example.glimpse.data.FoundPhoto
import com.example.glimpse.data.MatchDecision
import com.example.glimpse.data.SearchResult

/** One "나 맞아요" / "아니에요" on a candidate card, remembered for undo (issue #22). */
data class CandidateDecision(val albumId: String, val candidate: CandidatePhoto, val decision: MatchDecision)

/** "여기 나도 있어요" from the photo viewer. */
sealed interface ManualAddState {
    data object Idle : ManualAddState
    data class Busy(val photoId: String) : ManualAddState
    data class Added(val photoId: String) : ManualAddState
    data class Failed(val photoId: String, val message: String) : ManualAddState
}

/** The card leaves the stack; a confirmed photo joins the end of my photos. */
internal fun applyDecision(result: SearchResult, candidate: CandidatePhoto, decision: MatchDecision): SearchResult {
    if (result.candidates.none { it.id == candidate.id }) return result
    val photos = if (decision == MatchDecision.CONFIRMED && result.photos.none { it.id == candidate.id }) {
        result.photos + FoundPhoto(candidate.id, similarity = null, displayUrl = candidate.displayUrl, confirmed = true)
    } else {
        result.photos
    }
    return result.copy(
        photos = photos,
        candidates = result.candidates.filter { it.id != candidate.id },
        candidateCount = (result.candidateCount - 1).coerceAtLeast(0),
    )
}

/** Exactly undoes [applyDecision]: the card is back on top and leaves my photos again. */
internal fun revertDecision(result: SearchResult, candidate: CandidatePhoto, decision: MatchDecision): SearchResult {
    if (result.candidates.any { it.id == candidate.id }) return result
    val photos = if (decision == MatchDecision.CONFIRMED) {
        result.photos.filterNot { it.id == candidate.id && it.confirmed }
    } else {
        result.photos
    }
    return result.copy(
        photos = photos,
        candidates = listOf(candidate) + result.candidates,
        candidateCount = result.candidateCount + 1,
    )
}
