package com.example.glimpse.ui

import com.example.glimpse.data.AlbumActivity
import com.example.glimpse.data.MemberActivity

/** What the album activity card says, worked out apart from the screen so it can be tested. */
data class ActivityNotes(
    /** Members who have not shared any photo yet (the caller included). */
    val notShared: List<MemberActivity>,
    /** Members who registered a face, fewest appearances first. */
    val counted: List<MemberActivity>,
    /** The consenting member clearly in the fewest photos, if there is one worth pointing out. */
    val leastSeen: MemberActivity?,
)

/**
 * "Who is barely in the photos" needs at least two counted members and a real gap:
 * the fewest must be below half of the most, so an even album says nothing.
 * Members still being matched are left out, since their count is not final.
 */
fun activityNotes(activity: AlbumActivity): ActivityNotes {
    val counted = activity.members
        .filter { it.faceRegistered && it.appearanceCount != null }
        .sortedBy { it.appearanceCount }
    val settled = counted.filterNot { it.matching }
    val fewest = settled.minByOrNull { it.appearanceCount!! }
    val most = settled.maxOfOrNull { it.appearanceCount!! } ?: 0
    val leastSeen = fewest?.takeIf {
        settled.size >= 2 && activity.analyzingCount == 0 && it.appearanceCount!! * 2 < most
    }
    return ActivityNotes(
        notShared = activity.members.filter { it.uploadCount == 0 },
        counted = counted,
        leastSeen = leastSeen,
    )
}
