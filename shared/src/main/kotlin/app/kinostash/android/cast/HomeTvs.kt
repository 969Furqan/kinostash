package app.kinostash.android.cast

import app.kinostash.android.Core
import app.kinostash.android.data.FilmIndex
import app.kinostash.android.data.RangeFile
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.OfflineSubtitles
import app.kinostash.android.downloads.Unfinished
import app.kinostash.android.player.Cue
import app.kinostash.android.player.Glances
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.ResumePoint
import app.kinostash.android.player.SkipSegment
import app.kinostash.android.player.SkipSession
import app.kinostash.android.player.SleepTimer
import app.kinostash.android.player.SubtitleChoices
import app.kinostash.android.player.SubtitleFiles
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.player.notePlayed
import app.kinostash.android.server.address
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.InetAddress

/** The TVs at home that play without an app on them ([Renderer]), and what's on one of them from here ([Casting]). */
object HomeTvs {
    private val _found = MutableStateFlow<List<Renderer>>(emptyList())
    val found: StateFlow<List<Renderer>> get() = _found
    private val _looking = MutableStateFlow(false)
    val looking: StateFlow<Boolean> get() = _looking
    private val _on = MutableStateFlow<Casting?>(null)
    /** What's on a TV from here now; null: nothing. */
    val on: StateFlow<Casting?> get() = _on

    private val prefs get() = Core.device.prefs("home_tvs")
    @Volatile private var lookedAt = 0L
    /** Who didn't answer the last time. (An answer can get lost.) */
    private val quiet = HashSet<String>()

    /** (Tests look elsewhere.) */
    internal var finder: suspend (Collection<InetAddress>, (Renderer) -> Unit) -> Unit = { also, found -> Renderers.look(also = also, found = found) }

    /** There's been one here before: it's worth looking again without being asked to. */
    val known: Boolean get() = runCatching { prefs.getString("addresses", null) }.getOrNull()?.isNotBlank() == true

    /** Looks who's there. Not [again]: only when that was a while ago. */
    fun look(again: Boolean = true) {
        if (_looking.value || !again && System.currentTimeMillis() - lookedAt < FRESH_MS) return
        _looking.value = true
        Core.appScope.launch(Dispatchers.IO) {
            val now = LinkedHashMap<String, Renderer>()
            val before = prefs.getString("addresses", null).orEmpty().split(' ').filter { it.isNotBlank() }.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull()?.takeIf { a -> a.isSiteLocalAddress || a.isLinkLocalAddress } }
            fun show(gone: Set<String>) = synchronized(now) { _found.value = (now.values + _found.value.filter { it.id !in now && it.id !in gone }).sortedBy { it.name.lowercase() } }
            try { finder(before) { r -> synchronized(now) { now[r.id] = r }; show(emptySet()) } }
            finally {
                lookedAt = System.currentTimeMillis()
                val silent = _found.value.map { it.id }.filterTo(HashSet()) { it !in now && it != _on.value?.tv?.id }
                show(silent.filterTo(HashSet()) { it in quiet }); quiet.clear(); quiet += silent
                val all = (now.values.map { it.address.hostAddress.orEmpty() } + before.map { it.hostAddress.orEmpty() }).distinct().take(6)
                prefs.edit().putString("addresses", all.joinToString(" ")).apply()
                _looking.value = false
            }
        }
    }

    /** Puts [req] on [tv], at [resumeMs] or where it was left off. False: there's no way from here to there. */
    fun play(tv: Renderer, req: PlayRequest, resumeMs: Long?): Boolean {
        val at = resumeMs ?: ResumePoint.of(req.videoId, req.downloadId, Core.settings.autoResume)
        val r = req.copy(party = null)
        val on = _on.value
        // (One that plays goes on with this one; one that's still getting ready is left for it.)
        if (on != null && !on.over.value) { if (on.tv.id == tv.id && (on.now.value != null || on.trouble.value != null)) { on.play(r, at); return true }; on.stop() }
        val own = CastServer.ownAddress(tv.address) ?: return false
        // (What's been playing here goes on there as it is; what's only been chosen by the app may be another copy.)
        val c = Casting(tv, r, at, own, Core.appScope, AppWorld(), pace, free = resumeMs == null)
        _on.value = c
        Core.platform.onTv(c)
        Core.appScope.launch { c.over.first { it }; if (_on.value === c) { _on.value = null; Core.platform.onTv(null) } }
        return true
    }

    /** (For tests.) */
    internal suspend fun forget() { end(); withTimeoutOrNull(5_000) { _looking.first { !it } }; _on.value = null; _found.value = emptyList(); quiet.clear(); lookedAt = 0; pace = 1_000 }
    internal var pace = 1_000L

    /** This app's about to close: the TV stops, too. */
    suspend fun end() { _on.value?.let { c -> c.stop(); withTimeoutOrNull(2_000) { c.over.first { it } } } }

    private const val FRESH_MS = 60_000L
}

/** What a [Casting] needs, from the app. */
internal class AppWorld : Casting.World {
    /** The streaming server's been told about it. */
    private var reads = false
    override val firewall: Boolean get() = System.getProperty("os.name").orEmpty().startsWith("Windows")

    override suspend fun find(r: PlayRequest, say: (String) -> Unit): Casting.Found? {
        val id = r.downloadId ?: r.stream?.let { OfflineDownloads.completedFileFor(it) }?.let { f -> OfflineDownloads.store.items.value.firstOrNull { it.filePath == f.absolutePath }?.id }
        val local = r.filePath?.let(::File)?.takeIf { it.exists() } ?: r.stream?.let { OfflineDownloads.completedFileFor(it) }
        notePlayed(r, r.stream)
        if (local != null) {
            OfflineDownloads.setWatching(this, id)
            return Casting.Found(local, null, local.length(), local.name, runCatching { local.inputStream().use { s -> ByteArray(HEAD).let { it.copyOf(s.read(it).coerceAtLeast(0)) } } }.getOrDefault(ByteArray(0))) { length(local.length(), Glances.Source.file(local).reader) }
        }
        // One that's still being downloaded is played from what's there of it, and the rest comes in where the TV is.
        val coming = Unfinished.of(r)
        Unfinished.watch(this, coming); OfflineDownloads.setWatching(this, coming?.id)
        val hash = r.stream?.infoHash
        if (coming == null && hash != null) {
            say("Starting streaming server…")
            try { Core.server.ensureRunning() } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
            Core.server.reading(this, r.stream); reads = true
            say("Finding peers…")
        }
        val url = coming?.let(Unfinished::address) ?: try { r.stream?.address() } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return null
        val film = RangeFile(url)
        val head = try { withTimeoutOrNull(if (hash != null) 90_000 else 20_000) { film.read(0, HEAD) } } catch (e: java.io.IOException) { null } ?: return null
        val size = try { withTimeoutOrNull(5_000) { film.size() } } catch (e: java.io.IOException) { null }
        return Casting.Found(null, url, size, r.stream?.filename ?: url.substringBefore('?').substringAfterLast('/'), head) { size?.let { length(it, film) } }
    }

    /** (To its last key picture: that's near enough.) */
    private suspend fun length(size: Long, film: FilmIndex.Reader): Long? = withTimeoutOrNull(20_000) { FilmIndex.of(size, film)?.video?.times?.lastOrNull() }?.takeIf { it > 60_000 }

    /** The subtitles you'd have in the player: in this title's language, the ones that fit this copy best. */
    override suspend fun words(r: PlayRequest): List<Cue>? {
        val lang = (TrackMemory.subtitles(r.metaId)?.let { if (it == TrackMemory.OFF) "" else it } ?: Core.settings.subtitleLanguage).ifBlank { return null }
        val choices = SubtitleChoices().apply { copyIs(r, r.downloadId?.let(OfflineSubtitles::saved).orEmpty()) }
        choices.ask(r, null) {}
        val delay = Core.settings.subtitleDelayMs
        return choices.best(lang)?.let { SubtitleFiles.cues(it) }?.let { l -> if (delay == 0) l else l.map { it.copy(startMs = (it.startMs + delay).coerceAtLeast(0), endMs = (it.endMs + delay).coerceAtLeast(0)) } }
    }

    override fun progress(r: PlayRequest, at: Long, length: Long, done: Boolean) {
        if (length <= 0 || r.metaId.isBlank()) return
        Core.history.update(WatchEntry(r.videoId, r.metaId, r.metaType, r.metaName, r.poster, r.label, at, length, System.currentTimeMillis()), force = done)
        r.downloadId?.let { OfflineDownloads.savePosition(it, if (length - at < 60_000) 0 else at) }
    }

    override fun resume(r: PlayRequest): Long = ResumePoint.of(r.videoId, r.downloadId, Core.settings.autoResume)

    override suspend fun other(r: PlayRequest, tried: List<PlayRequest>): PlayRequest? {
        val had = tried.mapNotNull { it.stream?.key }.toSet()
        val left = runCatching { Core.addons.streams(r.metaType, r.videoId) }.getOrDefault(emptyList()).filter { it.isPlayable && it.key !in had }
        val copy = left.filter(::plain).ifEmpty { left }.let { l -> StreamPicker.pick(l, Core.settings.quality) } ?: return null
        return r.copy(stream = copy, filePath = null, downloadId = null, byHand = false)
    }

    /** The same in a copy that's heard on every TV, in the same quality and well shared, when [r]'s may stay silent there. */
    override suspend fun suited(r: PlayRequest): PlayRequest {
        val s = r.stream?.takeIf { r.filePath == null && !r.byHand && silentOnMany(it) } ?: return r
        val others = Core.addons.streams(r.metaType, r.videoId).filter { it.isPlayable && !silentOnMany(it) && VideoQuality.rank(it.quality) == VideoQuality.rank(s.quality) && (it.seeders ?: 99) >= 5 }
        return StreamPicker.pick(others, TrackMemory.quality(r.metaId))?.let { r.copy(stream = it) } ?: r
    }

    override suspend fun hasNext(r: PlayRequest) = following(r) != null
    private suspend fun following(r: PlayRequest) = if (r.metaType != "series") null else MetaCache.load(r.metaType, r.metaId)?.let { m -> TitleActions.nextEpisode(m, r.videoId)?.let { m to it } }

    override suspend fun next(r: PlayRequest): PlayRequest? {
        val (meta, video) = following(r) ?: return null
        OfflineDownloads.store.items.value.filter { it.videoId == video.id && it.status != DownloadStatus.FAILED }.minByOrNull { if (it.status == DownloadStatus.COMPLETED) 0 else 1 }
            ?.takeIf { it.status == DownloadStatus.COMPLETED && OfflineDownloads.missing(it) == null || Unfinished.canBeWatched(it) }?.let { return it.request() }
        var found: PlayRequest? = null
        TitleActions.playBest(meta, video, ask = false) { found = it }?.let { Core.platform.toast(it) }
        return found?.let { suited(it) }
    }

    override fun soon(r: PlayRequest) { Core.appScope.launch { runCatching { following(r)?.let { (m, v) -> Core.addons.prefetchStreams(m.type, v.id) } } } }

    private var session: SkipSession? = null
    override fun skip(r: PlayRequest, at: Long, length: Long): Casting.Skip? {
        if (r.metaType != "series") return null
        val s = session?.takeIf { it.videoId == r.videoId } ?: SkipSession(r.metaId, r.videoId, Core.appScope).also { session = it }
        s.appSeek() // (a TV's word for where it is is too rough to learn an intro from what you skip)
        s.onProgress(at, length)
        return s.offer(at, length)?.let { Casting.Skip(it.kind.label, s.target(it, length), alone = it.kind == SkipSegment.Kind.INTRO && Core.settings.autoSkipIntro) }
    }

    override fun lastOne(): Boolean = SleepTimer.consumeEndOfEpisode()
    override fun asleep(): Boolean = SleepTimer.consumeIfDue().also { if (it) Core.platform.toast("Sleep timer: stopped on the TV") }

    override fun wrong(e: Exception) = app.kinostash.android.data.ProblemLog.record("TV at home", e.toString(), e)

    override fun left(r: PlayRequest?) { Unfinished.watch(this, null); OfflineDownloads.setWatching(this, null); if (reads) { reads = false; Core.server.reading(this, null) } }

    companion object {
        private const val HEAD = 512

        /** As far as its name says, its sound is one that many TVs don't play (DTS, TrueHD), and there's no other in it. */
        fun silentOnMany(s: StreamItem): Boolean = listOfNotNull(s.name, s.description, s.filename).joinToString(" ").let { SELDOM.containsMatchIn(it) && !USUAL.containsMatchIn(it) }
        private val SELDOM = Regex("""(?i)(?<![a-z0-9])(dts(?:-?(?:hd|es|x|ma))*|true-?hd)(?![a-z])""")
        private val USUAL = Regex("""(?i)(?<![a-z0-9])(aac|e?-?ac-?3|dd(?:p|\+|5|2)?|dolby digital|mp3)(?![a-z])""")

        /** What nearly every TV can play: H.264 in full HD at most, with a sound they all know. */
        internal fun plain(s: StreamItem): Boolean = !HARD.containsMatchIn(listOfNotNull(s.name, s.description, s.filename).joinToString(" ")) &&
            VideoQuality.rank(s.quality) >= VideoQuality.P1080.ordinal
        private val HARD = Regex("""(?i)(?<![a-z0-9])(hevc|[xh]\.?265|10[ .-]?bit|hi10p?|av1|vp9|xvid|divx|dts(?:-?hd|-?x)?|true-?hd|atmos|flac|opus|remux|dolby[ .]?vision|dv|hdr(?:10)?)(?![a-z0-9])""")

        /** A download, as something to play. */
        fun DownloadItem.request() = PlayRequest(
            stream = null, title = title, metaType = metaType ?: "movie", metaId = metaId ?: id, videoId = videoId ?: id,
            metaName = showName ?: title, poster = poster, label = episodeTitle, filePath = filePath.takeIf { status == DownloadStatus.COMPLETED }, downloadId = id,
        )
    }
}
