package com.example.glimpse.ui.album

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import com.example.glimpse.data.AlbumActivity
import com.example.glimpse.data.MemberActivity
import com.example.glimpse.ui.activityNotes

/**
 * "앨범 현황": who has not shared photos yet, and which friend is barely in them.
 * Appearances are counted only for members who registered a face with consent.
 */
@Composable
internal fun ActivityCard(activity: AlbumActivity) {
    val notes = activityNotes(activity)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.activity_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.activity_shared, activity.memberCount, activity.sharedMemberCount))
            if (notes.notShared.isEmpty()) {
                Text(stringResource(R.string.activity_all_shared), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val names = notes.notShared.map { memberName(it) }.joinToString(", ")
                Text(stringResource(R.string.activity_not_shared, names), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            notes.leastSeen?.let { least ->
                Text(
                    if (least.isMe) stringResource(R.string.activity_least_seen_me, least.appearanceCount ?: 0)
                    else stringResource(R.string.activity_least_seen, memberName(least), least.appearanceCount ?: 0),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (notes.counted.isNotEmpty()) {
                val counts = notes.counted.map { member ->
                    if (member.matching) stringResource(R.string.activity_count_matching, memberName(member))
                    else stringResource(R.string.activity_count, memberName(member), member.appearanceCount ?: 0)
                }.joinToString(" · ")
                Text(stringResource(R.string.activity_counts, counts), style = MaterialTheme.typography.bodySmall)
            }
            if (notes.counted.size < 2) {
                Text(stringResource(R.string.activity_need_two), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (activity.analyzingCount > 0) {
                Text(stringResource(R.string.activity_analyzing, activity.analyzingCount),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun memberName(member: MemberActivity): String = when {
    member.isMe -> stringResource(R.string.uploader_me)
    member.name != null -> member.name
    else -> stringResource(R.string.member_unknown)
}
