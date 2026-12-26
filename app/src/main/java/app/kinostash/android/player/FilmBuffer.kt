package app.kinostash.android.player

import android.app.ActivityManager
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * How much of the film the player has in memory: up to 50 seconds ahead (it starts as soon as 1.5 are there; pieces of torrents arrive in
 * bursts, so time matters more than bytes), and what was just shown, so that a skip back is there at once. Everything before and after that
 * comes from the disk (see [Reserve]).
 */
@UnstableApi
internal class FilmBuffer(context: Context) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), 15_000, 15_000, 50_000, 50_000, 1_500, 1_500, 3_000, 3_000, C.LENGTH_UNSET, true, true, 0, true,
) {
    /** What may go into that: a sixth of what the app gets, and never more than 48 MB. */
    private val most = (context.getSystemService(ActivityManager::class.java)?.memoryClass ?: 128) * 1024L * 1024 / 6
    @Volatile private var backUs = 5_000_000L

    /** A film of so many [bytes] takes so [long]. (The best copies need several megabytes for each second.) */
    fun fits(bytes: Long, long: Long) {
        if (bytes > 0 && long > 0) backUs = (minOf(most, 48L * 1024 * 1024).toDouble() / bytes * long * 1_000).toLong().coerceAtMost(30_000_000)
    }

    override fun getBackBufferDurationUs(playerId: PlayerId): Long = backUs
}
