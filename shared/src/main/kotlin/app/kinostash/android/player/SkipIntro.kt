package app.kinostash.android.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** A stretch of an episode worth skipping. Times in milliseconds. */
data class SkipSegment(val kind: Kind, val startMs: Long, val endMs: Long, val learned: Boolean = false) {
    enum class Kind(val label: String) { INTRO("Skip intro"), CREDITS("Skip credits") }
}

/** Which show/season/episode a video id points at: "tt2560140:3:5" (IMDb) or "kitsu:7442:5". */
data class EpisodeRef(val imdb: String?, val kitsu: Int?, val season: Int?, val episode: Int) {
    companion object {
        fun parse(videoId: String): EpisodeRef? {
            val p = videoId.split(':')
            return when {
                p.size == 3 && p[0] == "kitsu" -> EpisodeRef(null, p[1].toIntOrNull() ?: return null, null, p[2].toIntOrNull() ?: return null)
                p.size == 3 && p[0].startsWith("tt") -> EpisodeRef(p[0], null, p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null)
                else -> null
            }
        }
    }
}

/**
 * Intro and credits times from AniSkip (community-voted, anime), found through the public
 * IMDb/Kitsu → MyAnimeList id map. Results are kept on disk so downloaded episodes skip offline.
 */
object SkipTimes {
    /** AniSkip times for a differently cut copy (a few seconds longer or shorter) don't line up. */
    const val LENGTH_TOLERANCE_MS = 20_000L

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    }
    private val prefs by lazy { Core.platform.prefs("skip_times") }
    /** videoId → (MAL id, episode in that entry), or null when the show isn't on AniSkip. */
    private val malCache: MutableMap<String, Pair<Int, Int>?> = java.util.Collections.synchronizedMap(HashMap()) // null = not on AniSkip
    private val kitsuCounts: MutableMap<Int, Int?> = java.util.Collections.synchronizedMap(HashMap())

    /** AniSkip results kept as they came, with each one's episode length, filtered against the real length on use. */
    fun parse(raw: String, durationMs: Long): List<SkipSegment> = runCatching {
        val results = JSONObject(raw).optJSONArray("results") ?: return emptyList()
        (0 until results.length()).mapNotNull { i ->
            val r = results.getJSONObject(i)
            val kind = when (r.optString("skipType")) {
                "op", "mixed-op" -> SkipSegment.Kind.INTRO
                "ed", "mixed-ed" -> SkipSegment.Kind.CREDITS
                else -> return@mapNotNull null
            }
            val len = (r.optDouble("episodeLength", 0.0) * 1000).toLong()
            if (durationMs > 0 && len > 0 && abs(len - durationMs) > LENGTH_TOLERANCE_MS) return@mapNotNull null
            val iv = r.getJSONObject("interval")
            val s = (iv.getDouble("startTime") * 1000).toLong()
            val e = (iv.getDouble("endTime") * 1000).toLong()
            if (e - s < 10_000) null else SkipSegment(kind, s, e)
        }.groupBy { it.kind }.map { (_, v) -> v.first() }
    }.getOrDefault(emptyList())

    /**
     * The TV entries of an IMDb show for one season, oldest first. A season split into parts
     * (e.g. "Season 3" and "Season 3 Part 2") has several, as (MAL id, Kitsu id).
     */
    fun seasonParts(armJson: String, season: Int): List<Pair<Int, Int?>> = runCatching {
        val a = JSONArray(armJson)
        (0 until a.length()).map { a.getJSONObject(it) }
            .filter { it.optString("media") == "TV" && it.has("myanimelist") }
            .filter { (if (it.has("themoviedb-season")) it.optInt("themoviedb-season") else it.optInt("thetvdb-season", -1)) == season }
            .map { it.getInt("myanimelist") to (if (it.has("kitsu")) it.getInt("kitsu") else null) }
            .sortedBy { it.first }
    }.getOrDefault(emptyList())

    /** Which part an episode number falls in, given each part's episode count (null = unknown). */
    fun pickPart(parts: List<Pair<Int, Int?>>, episode: Int): Pair<Int, Int>? {
        if (parts.isEmpty()) return null
        if (parts.size == 1) return parts[0].first to episode
        var rest = episode
        for ((i, part) in parts.withIndex()) {
            if (i == parts.lastIndex) return part.first to rest
            val count = part.second ?: return null
            if (rest <= count) return part.first to rest
            rest -= count
        }
        return null
    }

    private fun get(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).header("User-Agent", "Kinostash").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    }.getOrNull()

    private fun kitsuCount(kitsu: Int?): Int? = kitsu?.let { id ->
        if (kitsuCounts.containsKey(id)) return@let kitsuCounts[id]
        (get("https://kitsu.app/api/edge/anime/$id?fields%5Banime%5D=episodeCount")
                ?.let { runCatching { JSONObject(it).getJSONObject("data").getJSONObject("attributes").optInt("episodeCount").takeIf { n -> n > 0 } }.getOrNull() })
            .also { kitsuCounts[id] = it }
    }

    private fun resolve(videoId: String): Pair<Int, Int>? {
        if (malCache.containsKey(videoId)) return malCache[videoId]
        val ref = EpisodeRef.parse(videoId) ?: return null
        val out = when {
            ref.kitsu != null -> get("https://arm.haglund.dev/api/v2/ids?source=kitsu&id=${ref.kitsu}")
                ?.let { runCatching { JSONObject(it).optInt("myanimelist").takeIf { m -> m > 0 } }.getOrNull() }
                ?.let { it to ref.episode }
            ref.imdb != null && ref.season != null && ref.season > 0 -> get("https://arm.haglund.dev/api/v2/imdb?id=${ref.imdb}")
                ?.let { seasonParts(it, ref.season) }
                ?.let { parts -> pickPart(parts.map { (mal, kitsu) -> mal to if (parts.size > 1) kitsuCount(kitsu) else null }, ref.episode) }
            else -> null
        }
        malCache[videoId] = out
        return out
    }

    /** Skip times for an episode of [durationMs] (0 when not known yet), from disk or the network. */
    suspend fun forEpisode(videoId: String, durationMs: Long): List<SkipSegment> = withContext(Dispatchers.IO) {
        if (EpisodeRef.parse(videoId) == null) return@withContext emptyList()
        prefs.getString(videoId, null)?.let { saved -> parse(saved, durationMs).takeIf { it.isNotEmpty() }?.let { return@withContext it } }
        val (mal, ep) = resolve(videoId) ?: return@withContext emptyList()
        val raw = get("https://api.aniskip.com/v2/skip-times/$mal/$ep?types%5B%5D=op&types%5B%5D=ed&episodeLength=${durationMs / 1000}")
            ?: return@withContext emptyList()
        if (parse(raw, 0).isNotEmpty()) prefs.edit().putString(videoId, raw).apply()
        parse(raw, durationMs)
    }

    /** Look an episode up ahead of time (when it's queued for download), so it skips offline too. */
    fun prefetch(videoId: String) {
        if (EpisodeRef.parse(videoId) == null || prefs.getString(videoId, null) != null) return
        kotlin.concurrent.thread(name = "skip-prefetch", isDaemon = true) { kotlinx.coroutines.runBlocking { forEpisode(videoId, 0) } }
    }
}

/**
 * Remembers where you skip the opening yourself (a jump of about a minute or two, early in an
 * episode) and offers the same skip on the show's next episodes. Works for any show, offline.
 */
object SkipLearner {
    const val MIN_JUMP_MS = 45_000L
    const val MAX_JUMP_MS = 160_000L
    const val EARLY_MS = 10 * 60_000L

    private val prefs by lazy { Core.platform.prefs("skip_learned") }

    fun isIntroSkip(fromMs: Long, toMs: Long): Boolean = fromMs < EARLY_MS && (toMs - fromMs) in MIN_JUMP_MS..MAX_JUMP_MS

    fun save(metaId: String, fromMs: Long, toMs: Long) = prefs.edit().putString(metaId, "$fromMs,$toMs").apply()

    fun learned(metaId: String): SkipSegment? = prefs.getString(metaId, null)?.split(',')?.let { p ->
        val s = p.getOrNull(0)?.toLongOrNull() ?: return null
        val e = p.getOrNull(1)?.toLongOrNull() ?: return null
        SkipSegment(SkipSegment.Kind.INTRO, s, e, learned = true)
    }

    fun forget(metaId: String) = prefs.edit().remove(metaId).apply()
}

/**
 * Notices your own seeks from the position the player reports (several double-taps in a row count
 * as one jump) and hands finished forward jumps to [onJump]. Seeks the app makes itself are ignored.
 */
class JumpDetector(private val onJump: (fromMs: Long, toMs: Long) -> Unit) {
    private var lastPos = -1L
    private var lastAt = 0L
    /** Where natural playback started; a jump only counts after a few seconds of real playing (not a stuck load at 0:00). */
    private var playedFrom = -1L
    private var jumpFrom = -1L
    private var jumpTo = -1L
    private var jumpAt = 0L
    private var ignoreUntil = 0L

    /** The next couple of seconds of movement is the app's own seek (resume, Skip button, source switch). */
    fun ignoreNext(nowMs: Long) { ignoreUntil = nowMs + 2_500; jumpFrom = -1 }

    fun sample(posMs: Long, nowMs: Long) {
        if (lastPos < 0 || nowMs < ignoreUntil) { lastPos = posMs; lastAt = nowMs; playedFrom = posMs; jumpFrom = -1; return }
        val expected = lastPos + (nowMs - lastAt) * 2 + 2_000 // up to 2× speed plus slack
        when {
            posMs > expected -> {
                // A forward jump; one that follows straight on from the last joins it (repeated double-taps).
                if (jumpFrom >= 0 && nowMs - jumpAt < 3_000) jumpTo = posMs
                else if (lastPos - playedFrom >= 3_000) { jumpFrom = lastPos; jumpTo = posMs }
                else playedFrom = posMs // not playing long enough to be your seek (e.g. resuming)
                jumpAt = nowMs
            }
            posMs < lastPos - 3_000 -> { jumpFrom = -1; playedFrom = posMs } // went back: not an intro skip
        }
        if (jumpFrom >= 0 && nowMs - jumpAt >= 3_000) { onJump(jumpFrom, jumpTo); jumpFrom = -1; playedFrom = posMs }
        lastPos = posMs; lastAt = nowMs
    }
}

/** One playing episode's skip state: what to offer at the current position, and learning from your skips. */
class SkipSession(val metaId: String, val videoId: String, private val scope: CoroutineScope) {
    val segments = mutableStateOf<List<SkipSegment>>(emptyList())
    private var fetchedFor = -1L
    private val detector = JumpDetector { from, to ->
        if (SkipLearner.isIntroSkip(from, to) && segments.value.none { it.kind == SkipSegment.Kind.INTRO && !it.learned }) {
            SkipLearner.save(metaId, from, to)
            if (segments.value.none { it.kind == SkipSegment.Kind.INTRO }) segments.value = segments.value + SkipSegment(SkipSegment.Kind.INTRO, from, to, learned = true)
        }
    }

    init { SkipLearner.learned(metaId)?.let { segments.value = listOf(it) } }

    /** Where playback is resuming to: nothing is offered until it gets there (it reads 0:00 meanwhile). */
    @Volatile private var resumeTo = 0L

    fun resumingAt(ms: Long) { resumeTo = ms; appSeek() }

    /** Call with each position update. Looks the episode up once its length is known. */
    fun onProgress(posMs: Long, durationMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (resumeTo > 0 && posMs >= resumeTo - 3_000) resumeTo = 0
        detector.sample(posMs, nowMs)
        if (durationMs > 0 && fetchedFor < 0) {
            fetchedFor = durationMs
            scope.launch {
                val found = SkipTimes.forEpisode(videoId, durationMs)
                if (found.isNotEmpty()) {
                    // Community times win; a learned intro stays only if the show has no intro on record.
                    val learned = segments.value.filter { it.learned && found.none { f -> f.kind == it.kind } }
                    segments.value = found + learned
                }
            }
        }
    }

    /** Before any seek the app makes itself, so it isn't mistaken for you skipping. */
    fun appSeek() = detector.ignoreNext(System.currentTimeMillis())

    /** What to offer at [posMs]: inside a segment, or (learned intros drift a little) just before one. */
    fun offer(posMs: Long, durationMs: Long): SkipSegment? = if (resumeTo > 0) null else segments.value.firstOrNull { s ->
        // Nothing until the video has loaded: before that the player says 0:00, even when you're about
        // to carry on from the middle of the episode (resuming), and an offer there would show (or
        // auto-skip) an intro you're nowhere near.
        if (durationMs <= 0 || s.startMs >= durationMs) return@firstOrNull false
        val from = if (s.learned) s.startMs - 8_000 else s.startMs
        val until = s.endMs - if (s.learned) 8_000 else 2_000
        posMs in from..until
    }

    /** Where Skip takes you. */
    fun target(s: SkipSegment, durationMs: Long): Long = if (durationMs > 0) s.endMs.coerceAtMost(durationMs - 500) else s.endMs
}

/**
 * The "Skip intro" / "Skip credits" pill, bottom right. With auto-skip on, intros are skipped by
 * themselves and the pill briefly offers to go back. Hidden while the Up next card shows.
 */
@Composable
fun SkipPill(session: SkipSession, positionMs: Long, durationMs: Long, upNextShowing: Boolean, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    val offer = session.offer(positionMs, durationMs)?.takeIf { !(upNextShowing && it.kind == SkipSegment.Kind.CREDITS) }
    var dismissed by remember { mutableStateOf<SkipSegment?>(null) }
    var undo by remember { mutableStateOf<Long?>(null) }
    val auto = Core.settings.autoSkipIntro
    LaunchedEffect(offer) {
        if (offer != null && auto && offer.kind == SkipSegment.Kind.INTRO && dismissed != offer) {
            dismissed = offer
            undo = positionMs
            session.appSeek(); onSeek(session.target(offer, durationMs))
        }
    }
    LaunchedEffect(undo) { if (undo != null) { delay(5_000); undo = null } }
    val label = when {
        undo != null -> "Intro skipped · Undo"
        offer != null && dismissed != offer -> offer.kind.label
        else -> null
    }
    AnimatedVisibility(
        label != null, modifier,
        enter = app.kinostash.android.ui.Motion.popIn(0.85f), exit = app.kinostash.android.ui.Motion.popOut(0.9f),
    ) {
        var shown by remember { mutableStateOf(label ?: "") }
        if (label != null) shown = label
        Row(
            Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xE6FFFFFF)).clickable {
                val back = undo
                if (back != null) { undo = null; session.appSeek(); onSeek(back) }
                else offer?.let { dismissed = it; session.appSeek(); onSeek(session.target(it, durationMs)) }
            }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (undo == null) { Icon(Icons.Outlined.SkipNext, null, tint = Color.Black, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(6.dp)) }
            Text(shown, color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}
