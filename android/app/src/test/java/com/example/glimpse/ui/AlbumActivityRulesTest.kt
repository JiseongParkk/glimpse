package com.example.glimpse.ui

import com.example.glimpse.data.AlbumActivity
import com.example.glimpse.data.MemberActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumActivityRulesTest {
    private fun member(name: String, uploads: Int = 1, seen: Int? = null, matching: Boolean = false, me: Boolean = false) =
        MemberActivity(name, me, uploads, faceRegistered = seen != null, appearanceCount = seen, matching = matching)

    private fun activity(vararg members: MemberActivity, analyzing: Int = 0) =
        AlbumActivity(members.size, members.count { it.uploadCount > 0 }, 30, analyzing, members.toList())

    @Test
    fun pointsOutTheFriendClearlyInFewestPhotos() {
        val notes = activityNotes(activity(member("alice", seen = 12), member("bob", seen = 3), member("carol", seen = 9)))
        assertEquals("bob", notes.leastSeen?.name)
        assertEquals(listOf("bob", "carol", "alice"), notes.counted.map { it.name })
    }

    @Test
    fun saysNothingWhenTheAlbumIsEven() {
        assertNull(activityNotes(activity(member("alice", seen = 10), member("bob", seen = 6))).leastSeen)
    }

    @Test
    fun needsTwoConsentingMembersAndFinishedAnalysis() {
        // Only alice registered a face; bob is never counted, so there is no comparison.
        assertNull(activityNotes(activity(member("alice", seen = 10), member("bob"))).leastSeen)
        assertNull(activityNotes(activity(member("alice", seen = 10), member("bob", seen = 1), analyzing = 4)).leastSeen)
    }

    @Test
    fun membersStillBeingMatchedAreNotJudged() {
        val notes = activityNotes(activity(member("alice", seen = 10), member("bob", seen = 0, matching = true)))
        assertNull(notes.leastSeen)
        assertEquals(2, notes.counted.size)
    }

    @Test
    fun listsWhoHasNotSharedIncludingMe() {
        val notes = activityNotes(activity(member("me", uploads = 0, me = true), member("bob", uploads = 4), member("carol", uploads = 0)))
        assertEquals(listOf("me", "carol"), notes.notShared.map { it.name })
    }
}
