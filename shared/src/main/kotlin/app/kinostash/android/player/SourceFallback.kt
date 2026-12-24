package app.kinostash.android.player

import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.SoundWish
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality

/**
 * Ranks copies of a video for [SourceFallback]: by default [StreamPicker] and [VideoQuality], the
 * app's one source of truth for quality, so automatic switching picks the way "Play best" does.
 */
interface CopyRanker {
    /** The copy to play among [copies] for [pref], or null when none fits. */
    fun best(copies: List<StreamItem>, pref: QualityPref): StreamItem?

    /** Where [quality] sits from the highest (0) down, or null when it isn't a known quality. */
    fun rank(quality: String?): Int?

    /** Those of [copies] that can take [current]'s place: they sound as they should. */
    fun fitting(copies: List<StreamItem>, current: StreamItem?): List<StreamItem> = copies

    companion object {
        val Picker: CopyRanker = object : CopyRanker {
            override fun best(copies: List<StreamItem>, pref: QualityPref) = StreamPicker.pick(copies, pref)
            override fun rank(quality: String?) = VideoQuality.of(quality)?.ordinal
        }

        /** For a title: copies with the sound you want for it, or with that of the one you chose; on mobile data, ones that fit. */
        fun of(type: () -> String, metaId: () -> String): CopyRanker = object : CopyRanker by Picker {
            override fun best(copies: List<StreamItem>, pref: QualityPref) = StreamPicker.pick(copies, pref, sound = Sound.wish(type(), metaId(), copies), room = MobileData.room(type(), metaId()))
            override fun fitting(copies: List<StreamItem>, current: StreamItem?): List<StreamItem> {
                val wish = Sound.wish(type(), metaId(), copies)
                val chosen = current?.takeIf { wish.fit(it) < SoundWish.AMONG }?.sound?.languages?.singleOrNull()
                val right = StreamPicker.sounding(copies, if (chosen != null) wish.copy(language = chosen) else wish)
                return MobileData.room(type(), metaId())?.let { StreamPicker.within(right, it) } ?: right
            }
        }
    }
}

/**
 * Keeps a video playing when its copy lets you down: a copy that errors, doesn't start in time,
 * stays stuck mid-film or keeps buffering is swapped for the next best one (up to [MAX_SWITCHES]
 * automatic switches per video, never one already tried), and a dropped connection mid-film is
 * first simply reconnected. Settings → Player can turn the switching off. [PlaybackRecovery]
 * decides when; this class decides what to switch to.
 */
class SourceFallback(
    private val ranker: CopyRanker = CopyRanker.Picker,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Why a copy is being replaced; each reason looks for a different kind of replacement. */
    enum class Reason(val label: String) {
        /** It failed before showing a picture. */
        FAILED_TO_START("That copy didn't play"),
        /** This device can't show its format. The next one has another, so that's not a sign of trouble to count. */
        NOT_HERE("That copy's format doesn't play on this device"),
        /** It failed mid-film. */
        FAILED_MIDWAY("That copy stopped working"),
        /** No picture after a long wait. */
        NOT_STARTING("That copy isn't starting"),
        /** Mid-film, almost no data has come for a long while: look for a better-shared copy. */
        STALLED("That copy is stuck"),
        /** Data comes, but slower than the video plays: look for a lighter copy. */
        TOO_SLOW("That copy keeps buffering"),
    }

    private val tried = HashSet<String>()
    var switches = 0
        private set
    private var lastSameRetry = 0L
    /** Copies whose format doesn't play here. */
    private var formats = 0

    /** Remember [s] so it isn't picked again (also for a copy in trouble you switch away from yourself). */
    fun noteTried(s: StreamItem?) { s?.let { tried += key(it) } }

    /** Nobody sent anything of this one, so not of the other files in its torrent either. */
    fun noteDead(s: StreamItem?) { noteTried(s); s?.infoHash?.let { dead += it.lowercase() } }
    private val dead = HashSet<String>()

    /** The copy you had before you changed to another one yourself, when it played well. */
    private var good: StreamItem? = null

    /** You changed from [s] to another copy, for the quality say: if that one lets you down, [s] is the one to go back to. */
    fun noteGood(s: StreamItem) { tried -= key(s); good = s }

    fun wasTried(s: StreamItem) = key(s) in tried

    /** No automatic switches left for this video. */
    val exhausted get() = switches >= MAX_SWITCHES

    /** Count a switch made outside [choose] (taking an offered copy automatically). */
    fun countSwitch() { switches++ }

    /** A dropped connection after it started: reconnect the same copy, at most once every 2 minutes. */
    fun retrySame(): Boolean {
        val t = now()
        if (lastSameRetry != 0L && t - lastSameRetry < SAME_RETRY_GAP_MS) return false
        lastSameRetry = t
        return true
    }

    /**
     * The next copy to switch to among [streams], or null when none are left, none fits [reason],
     * or enough were tried. Counts as one of the [MAX_SWITCHES].
     */
    fun choose(streams: List<StreamItem>, current: StreamItem?, pref: QualityPref, reason: Reason = Reason.FAILED_MIDWAY): StreamItem? {
        if (reason == Reason.NOT_STARTING) noteDead(current) else noteTried(current)
        if (reason == Reason.NOT_HERE) return if (++formats > MAX_FORMATS) null else candidate(streams, current, pref, reason)?.takeIf(app.kinostash.android.data.DeviceFormats::shows)
        if (exhausted) return null
        return candidate(streams, current, pref, reason)?.also { switches++ }
    }

    /** What [choose] would pick, without counting it: for offering a copy you can switch to yourself. */
    fun candidate(streams: List<StreamItem>, current: StreamItem?, pref: QualityPref, reason: Reason): StreamItem? {
        fun free(s: StreamItem) = s.isPlayable && key(s) !in tried && (current == null || key(s) != key(current))
        good?.takeIf { free(it) && (reason != Reason.TOO_SLOW || lighter(listOf(it), current) != null) }?.let { return it }
        val nothing = dead + listOfNotNull(current?.infoHash?.lowercase()?.takeIf { reason == Reason.NOT_STARTING })
        val others = streams.filter(::free).let { all -> all.filter { it.infoHash?.lowercase() !in nothing }.ifEmpty { all } }
        val left = app.kinostash.android.data.DeviceFormats.shown(ranker.fitting(others, current))
        if (left.isEmpty()) return null
        val sameQuality = current?.quality?.let { q -> left.filter { it.quality == q } }.orEmpty()
        return when (reason) {
            Reason.FAILED_TO_START, Reason.FAILED_MIDWAY, Reason.NOT_STARTING, Reason.NOT_HERE ->
                // Same quality as what you were getting first, then whatever the picker likes best.
                ranker.best(sameQuality, pref) ?: ranker.best(left, pref) ?: left.first()
            Reason.STALLED -> {
                // A copy that's clearly better shared (or a direct link) first, the same quality if there's one;
                // with none, any other copy still beats one that sends nothing.
                val better = left.filter { betterShared(it, current) }
                ranker.best(better.filter { it.quality == current?.quality }, pref) ?: ranker.best(better, pref)
                    ?: ranker.best(sameQuality, pref) ?: ranker.best(left, pref) ?: left.first()
            }
            Reason.TOO_SLOW -> lighter(left, current)
        }
    }

    /**
     * For a copy that keeps buffering: a direct link of the same quality (instant), else the best
     * copy of a lower quality. Null when there's nothing lighter, so you stay on this one.
     */
    private fun lighter(left: List<StreamItem>, current: StreamItem?): StreamItem? {
        if (current == null) return null
        if (current.isTorrent) left.firstOrNull { !it.isTorrent && it.quality != null && it.quality == current.quality }?.let { return it }
        // Unknown quality: a clearly better-shared copy is the only thing that's surely lighter going.
        val mine = ranker.rank(current.quality) ?: return ranker.best(left.filter { betterShared(it, current) }, QualityPref.BEST)
        val lower = left.filter { c -> ranker.rank(c.quality)?.let { it > mine } == true }
        return ranker.best(lower, QualityPref.HIGHEST)
    }

    /** [s] is clearly better shared than [current]: a direct link, or a torrent with many more seeders. */
    fun betterShared(s: StreamItem, current: StreamItem?): Boolean {
        if (!s.isTorrent) return true
        val mine = current?.takeIf { it.isTorrent }?.seeders ?: 0
        return (s.seeders ?: 0) >= maxOf(BETTER_MIN_SEEDS, mine * 2)
    }

    companion object {
        const val MAX_SWITCHES = 3
        const val MAX_FORMATS = 6
        const val SAME_RETRY_GAP_MS = 120_000L
        /** No picture yet after this long: try another copy (torrents only when hardly any data comes). */
        const val START_TIMEOUT_TORRENT_MS = 45_000L
        const val START_TIMEOUT_LINK_MS = 30_000L
        /** A torrent fetching faster than this is just a slow start, not a dead copy. */
        const val STARTING_SPEED = 96L * 1024
        /** Mid-film: once a better copy is offered, switch to it if still stuck after this long. */
        const val STALL_SWITCH_MS = 30_000L
        /** A copy offered for a stuck torrent has at least this many seeders (and twice its own). */
        const val BETTER_MIN_SEEDS = 20

        fun key(s: StreamItem): String = s.infoHash?.let { it.lowercase() + ":" + (s.fileIdx ?: -1) } ?: s.url.orEmpty()

        /** Whether a copy that hasn't shown a picture after [elapsedMs] should be given up on. */
        fun startTimedOut(elapsedMs: Long, torrent: Boolean, speed: Long): Boolean =
            if (torrent) elapsedMs >= START_TIMEOUT_TORRENT_MS && speed < STARTING_SPEED else elapsedMs >= START_TIMEOUT_LINK_MS

        /** "Switched to another copy (1080p · 214 seeders)". */
        fun switchedNote(s: StreamItem, reason: Reason? = null): String =
            (if (reason == Reason.TOO_SLOW) "Switched to a lighter copy" else if (reason == Reason.NOT_HERE) "Switched to a copy this device can show" else "Switched to another copy") +
                listOfNotNull(VideoQuality.label(s.quality), s.seeders?.let { "$it seeders" }).joinToString(" · ").let { if (it.isEmpty()) "" else " ($it)" }
    }
}
