package app.kinostash.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import app.kinostash.android.Core
import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.downloads.OfflineDownloads
import java.time.Instant
import java.time.ZoneId

/** Small counts for the navigation: what's downloading, today's episodes, a party in a group. */
object NavBadges {
    /** Episodes from your library that air today and you haven't watched yet. */
    fun episodesToday(releases: List<EpisodeRelease>, watched: Set<String>, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Int {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return releases.count { r -> r.videoId !in watched && Instant.ofEpochMilli(r.releasedAt).atZone(zone).toLocalDate() == today }
    }

    /** Downloads running or waiting (not paused or failed). */
    @Composable
    fun activeDownloads(): State<Int> = OfflineDownloads.store.items.collectDerived { all -> all.count { it.status.isActive } }

    @Composable
    fun episodesToday(): Int {
        val releases by Core.upcoming.releases.collectAsState()
        val watched by Core.history.watchedIds.collectAsState()
        return remember(releases, watched) { episodesToday(releases, watched) }
    }

    @Composable
    fun partyRunning(): Boolean {
        val live by Core.groups.live.collectAsState()
        return live.values.any { it.partyOn(Core.groups.relayNow()) != null }
    }
}
