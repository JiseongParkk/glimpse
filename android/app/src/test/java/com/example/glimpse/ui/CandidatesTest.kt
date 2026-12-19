package com.example.glimpse.ui

import com.example.glimpse.data.CandidatePhoto
import com.example.glimpse.data.FoundPhoto
import com.example.glimpse.data.MatchDecision
import com.example.glimpse.data.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CandidatesTest {
    private val a = CandidatePhoto("a", "https://s3/a", null)
    private val b = CandidatePhoto("b", "https://s3/b", null)
    private val mine = FoundPhoto("m", 99.0, "https://s3/m")
    private val result = SearchResult(listOf(mine), false, 0, listOf(a, b), candidateCount = 12)

    @Test
    fun confirmMovesTheCardIntoMyPhotos() {
        val after = applyDecision(result, a, MatchDecision.CONFIRMED)
        assertEquals(listOf("m", "a"), after.photos.map { it.id })
        assertEquals(listOf("b"), after.candidates.map { it.id })
        assertEquals(11, after.candidateCount)
    }

    @Test
    fun rejectOnlyRemovesTheCard() {
        val after = applyDecision(result, a, MatchDecision.REJECTED)
        assertEquals(listOf("m"), after.photos.map { it.id })
        assertEquals(listOf("b"), after.candidates.map { it.id })
    }

    @Test
    fun undoPutsTheCardBackOnTop() {
        for (decision in MatchDecision.entries) {
            assertEquals(result, revertDecision(applyDecision(result, a, decision), a, decision))
        }
    }

    @Test
    fun repeatedCallsChangeNothing() {
        val once = applyDecision(result, a, MatchDecision.CONFIRMED)
        assertSame(once, applyDecision(once, a, MatchDecision.CONFIRMED))
        assertSame(result, revertDecision(result, a, MatchDecision.CONFIRMED))
    }
}
