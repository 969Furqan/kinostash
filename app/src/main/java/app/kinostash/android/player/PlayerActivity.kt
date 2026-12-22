package app.kinostash.android.player

import app.kinostash.android.Core
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.kinostash.android.data.PlayerChoice
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.formatBytes
import app.kinostash.android.server.StremioServer
import app.kinostash.android.ui.KinostashTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** One selectable audio or subtitle track: one of the file's own ([group]), or an [addon] subtitle. */
data class TrackOption(val label: String, val group: Tracks.Group?, val index: Int, val selected: Boolean, val addon: SubtitleItem? = null)

/**
 * Fullscreen player: torrents through Stremio's server, direct links and downloaded files. The TV app
 * uses the same player with its own remote-control screen (see [content]).
 */
open class PlayerActivity : ComponentActivity() {
    var player: ExoPlayer? = null
        private set
    lateinit var req: PlayRequest
        private set
    /** Series: the next episode, offered at the end (created once [req] is known). */
    val upNext by lazy { app.kinostash.android.player.UpNext(req, lifecycleScope) { finish() } }
    private var online = false
    /** Watches this copy each second and rescues it when it stalls (see [app.kinostash.android.player.PlaybackRecovery]). */
    private var recoveryWatch: Job? = null
    /** An addon subtitle, read. We draw these ourselves, so adding or choosing one never touches the video. */
    private class AddonTrack(val sub: SubtitleItem, val lines: List<app.kinostash.android.player.Cue>)
    /** The addon subtitles loaded for this video. */
    private var addonTracks: List<AddonTrack> = emptyList()
    /** The one on screen (null: subtitles are off, or one of the file's own is chosen). */
    private var shownAddon: AddonTrack? = null
    /** Being loaded right now, and ones that couldn't be (tried again only after all the others). */
    private val pendingSubs = mutableSetOf<SubtitleItem>()
    private val failedSubs = mutableSetOf<SubtitleItem>()
    /** One of the file's own subtitles was picked by hand: it stays. */
    private var ownSubtitleChosen = false
    /** The file's own subtitles stop the player, so they're off for this video. */
    private var ownSubtitlesFailed = false
    /** Every subtitle the addons offer for this video; loaded on demand from the CC menu. */
    val availableSubs = mutableStateOf<List<SubtitleItem>>(emptyList())
    val loadingSubs = mutableStateOf(false)

    private var currentUri: Uri? = null
    /** Reconnects or swaps a copy that fails, won't start, stalls or keeps buffering (Settings → Player). */
    private val recovery by lazy {
        app.kinostash.android.player.PlaybackRecovery(
            streams = { wait -> Core.addons.streamsSoon(req.metaType, req.videoId, wait).items },
            autoSwitch = { settings.autoSwitchSource },
            pref = { settings.quality },
            looking = { reason -> status.value = app.kinostash.android.player.PlaybackRecovery.lookingNote(reason); isBuffering.value = true },
        )
    }
    /** This copy has started playing (reset for each source). */
    private var sourceStarted = false
    /** Where this copy was asked to start, for a switch before it started. */
    private var startResume = 0L
    private val settings get() = Core.settings

    // UI state (read by PlayerUi)
    val status = mutableStateOf<String?>("Loading…")
    val error = mutableStateOf<String?>(null)
    /** The current error in plain words with its fixes (null for plain messages like "Nothing to play"). */
    val problem = mutableStateOf<app.kinostash.android.data.PlaybackProblem?>(null)
    val isPlaying = mutableStateOf(false)
    val isBuffering = mutableStateOf(true)
    /** False until the first picture is on screen; the loading screen shows until then. */
    val firstFrame = mutableStateOf(false)
    val positionMs = mutableLongStateOf(0)
    val durationMs = mutableLongStateOf(0)
    val skip = androidx.compose.runtime.mutableStateOf<app.kinostash.android.player.SkipSession?>(null)
    val bufferedMs = mutableLongStateOf(0)
    val resumedFrom = mutableLongStateOf(0)
    val subtitleDelayMs = mutableIntStateOf(0)
    val speed = mutableFloatStateOf(1f)
    val title = mutableStateOf("")
    val tracksVersion = mutableIntStateOf(0)
    /** Current subtitle cues, drawn by our own overlay so the video's zoom/stretch doesn't resize them. */
    val cues = mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList())
    /** Bumped whenever subtitle style settings change, so the overlay restyles live. */
    val subStyleVersion = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        req = pending ?: return finish()
        title.value = req.title
        subtitleDelayMs.intValue = settings.subtitleDelayMs
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(30_000)
            .setReadTimeoutMs(120_000) // torrent pieces can take a while
            .setAllowCrossProtocolRedirects(true)
        // Start as soon as 1.5 s is buffered (the default waits for 2.5 s), and keep up to 50 s ahead.
        // Torrent pieces arrive in bursts, so time matters more than a byte budget.
        val load = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 1_500, 3_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        player = ExoPlayer.Builder(this, KinostashRenderers(this))
            .setLoadControl(load)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .build().also { p ->
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().apply {
                    // What you picked for this show last time wins over the general default.
                    val remembered = TrackMemory.subtitles(req.metaId)
                    val lang = remembered ?: settings.subtitleLanguage
                    if (lang.isBlank() || lang == TrackMemory.OFF) setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    else setPreferredTextLanguage(lang).setSelectUndeterminedTextLanguage(false)
                    TrackMemory.audio(req.metaId)?.let { setPreferredAudioLanguage(it) }
                }.build()
                // The speed you watch this show at (e.g. 1.25× for a slow-paced series).
                TrackMemory.speed(req.metaId)?.let { speed.floatValue = it; p.setPlaybackSpeed(it) }
                p.addListener(object : Player.Listener {
                    override fun onPlayerError(e: PlaybackException) {
                        // A subtitle the player can't handle shouldn't stop the video: retry once without subtitles.
                        if (!ownSubtitlesFailed && (e.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK || app.kinostash.android.player.SubtitleCrash.isSubtitleCrash(e))) {
                            retryWithoutSubtitles()
                            return
                        }
                        val http = generateSequence<Throwable>(e) { it.cause }
                            .firstNotNullOfOrNull { (it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode }
                        // A dropped connection mid-film is reconnected once in a while; otherwise try another copy.
                        val network = e.errorCode in 2000..2999
                        val started = sourceStarted
                        lifecycleScope.launch {
                            act(recovery.onError(started, network)) { showProblem(e.errorCodeName, http, e) }
                        }
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        isBuffering.value = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
                        if (state == Player.STATE_READY) { sourceStarted = true; status.value = null; error.value = null; problem.value = null }
                        if (state == Player.STATE_ENDED) { saveProgress(force = true); if (!upNext.onEnded()) finish() }
                    }
                    override fun onIsPlayingChanged(playing: Boolean) { isPlaying.value = playing }
                    override fun onRenderedFirstFrame() { firstFrame.value = true }
                    override fun onTracksChanged(tracks: Tracks) {
                        tracksVersion.intValue++
                        // Now it's known which subtitles the file has itself.
                        if (!tracks.isEmpty) lifecycleScope.launch { autoPickSubtitle(); addPreferredSubtitles() }
                    }
                    override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) { if (shownAddon == null) cues.value = cueGroup.cues }
                })
            }
        req.party?.let { attachParty(it) }
        setContent { content() }
        lifecycleScope.launch { start(resumeAt = null) }
        lifecycleScope.launch {
            while (isActive) {
                player?.let { p ->
                    positionMs.longValue = p.currentPosition
                    upNext.onProgress(p.currentPosition, p.duration.coerceAtLeast(0), p.playWhenReady)
                    skip.value?.onProgress(p.currentPosition, p.duration.coerceAtLeast(0))
                    if (SleepTimer.consumeIfDue() && p.isPlaying) { p.pause(); Core.platform.toast("Sleep timer: paused") }
                    durationMs.longValue = p.duration.takeIf { it != C.TIME_UNSET } ?: 0
                    bufferedMs.longValue = p.bufferedPosition
                }
                delay(250)
            }
        }
        lifecycleScope.launch { while (isActive) { delay(5_000); saveProgress() } }
        // The chosen addon subtitle, drawn at the current moment minus the delay (ten times a second).
        lifecycleScope.launch {
            var drawnFor: AddonTrack? = null
            var drawn: List<String> = emptyList()
            while (isActive) {
                delay(100)
                val t = shownAddon
                if (t == null) { drawnFor = null; continue }
                val p = player ?: continue
                val now = SubtitleParser.at(t.lines, p.currentPosition - subtitleDelayMs.intValue).map { it.text }
                if (t !== drawnFor || now != drawn) {
                    drawnFor = t; drawn = now
                    cues.value = now.map { androidx.media3.common.text.Cue.Builder().setText(it).build() }
                }
            }
        }
    }

    /** The player's screen: touch controls on phones (the TV app shows remote-control ones). */
    @androidx.compose.runtime.Composable
    protected open fun content() { KinostashTheme { PlayerUi(this); app.kinostash.android.ui.TvRemoteHost() } }

    /** Resolve what to play and start it. [resumeAt] overrides the saved position (source switches). */
    private suspend fun start(resumeAt: Long?) {
        error.value = null; problem.value = null
        // Skip intro / credits for this episode (kept across source switches of the same episode).
        if (skip.value?.videoId != req.videoId) skip.value = app.kinostash.android.player.SkipSession(req.metaId, req.videoId, lifecycleScope)
        val s = req.stream
        val local = req.filePath?.let(::File)?.takeIf { it.exists() } ?: s?.let { OfflineDownloads.completedFileFor(it) }
        val uri: Uri = when {
            local != null -> Uri.fromFile(local)
            s?.infoHash != null -> {
                online = true
                OfflineDownloads.setStreaming(true) // downloads step aside while you watch
                status.value = "Starting streaming server…"
                val ok = runCatching { Core.server.ensureRunning() }
                if (ok.isFailure) { showProblem("STREAM_SERVER", null, ok.exceptionOrNull()); return }
                status.value = "Finding peers…"
                Uri.parse((Core.server as app.kinostash.android.server.NodeStreamingServer).torrentUrl(s.infoHash, s.fileIdx, s.trackers))
            }
            s?.url != null -> { online = true; OfflineDownloads.setStreaming(true); Uri.parse(s.url) }
            else -> { error.value = "Nothing to play"; return }
        }
        currentUri = uri
        val resume = resumeAt ?: ResumePoint.of(req.videoId, req.downloadId, settings.autoResume)

        // Hand off to another player app if that's the choice.
        if (settings.player != PlayerChoice.BUILT_IN) {
            ExternalPlayer.open(this, uri, req.title, resume, settings.player)
            finish()
            return
        }

        // Subtitles saved with a download work offline and are attached from the start.
        val downloadId = req.downloadId ?: local?.let { f ->
            app.kinostash.android.downloads.OfflineDownloads.store.items.value.firstOrNull { it.filePath == f.absolutePath }?.id
        }
        if (local != null && resumeAt == null) downloadId?.let { id ->
            val saved = app.kinostash.android.downloads.OfflineSubtitles.saved(id)
            if (saved.isNotEmpty()) lifecycleScope.launch { addSubtitles(saved); autoPickSubtitle() }
        }
        // Start right away; addon subtitles are fetched in the background (they used to delay playback,
        // even for downloaded files, while up to 40 subtitle files were fetched one by one).
        sourceStarted = false
        startResume = resume
        // Downloaded files are never switched; streams are watched for stalls from here on.
        recovery.beginSource(s, online = local == null)
        if (resume > 0) skip.value?.resumingAt(resume)
        load(uri, resume)
        if (resume > 0 && resumeAt == null) resumedFrom.longValue = resume
        if (s?.infoHash == null || local != null) status.value = null
        watchPlayback(s?.infoHash?.takeIf { local == null })
        if (resumeAt == null) lifecycleScope.launch { fetchAddonSubtitles() }
    }

    /** The subtitle language for this video: what you picked for this show, else the default ("" = off). */
    private fun wantedSubtitleLanguage(): String =
        TrackMemory.subtitles(req.metaId)?.let { if (it == TrackMemory.OFF) "" else it } ?: settings.subtitleLanguage

    /** List the addons' subtitles, and load ones in your language if the video has none of its own. */
    private suspend fun fetchAddonSubtitles() {
        // The file's hash, size and name: subtitles timed for this exact copy come first.
        val extra = runCatching { app.kinostash.android.data.VideoHash.extraFor(currentUri?.toString(), req.stream?.filename) }.getOrDefault("")
        val list = withTimeoutOrNull(8_000) { runCatching { Core.addons.subtitles(req.metaType, req.videoId, extra) }.getOrNull() }
            .orEmpty().distinctBy { it.url }
        availableSubs.value = list
        // Older downloads without saved subtitles: save them now that we're online.
        req.downloadId?.let { id ->
            app.kinostash.android.downloads.OfflineDownloads.store.get(id)?.let { item ->
                Core.appScope.launch { runCatching { app.kinostash.android.downloads.OfflineSubtitles.fetch(item) } }
            }
        }
        addPreferredSubtitles()
    }

    /** Subtitles in your language from the addons, when neither the file nor the download has any. */
    private suspend fun addPreferredSubtitles() {
        val lang = wantedSubtitleLanguage()
        // (Until the file's own tracks are known this waits: it's called again when they are.)
        if (lang.isBlank() || player?.currentTracks?.isEmpty != false || hasOwnSubtitles(lang) || addonTracks.any { sameLanguage(it.sub.lang, lang) }) return
        addSubtitles(availableSubs.value.filter { sameLanguage(it.lang, lang) }.take(2))
        autoPickSubtitle()
    }

    /** The file has usable subtitles of its own in [lang] (ones for foreign parts only don't count). */
    private fun hasOwnSubtitles(lang: String): Boolean = !ownSubtitlesFailed && player?.currentTracks?.groups.orEmpty().any { g ->
        g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { i ->
            val f = g.getTrackFormat(i)
            g.isTrackSupported(i) && f.selectionFlags and C.SELECTION_FLAG_FORCED == 0 && sameLanguage(f.language, lang)
        }
    }

    /**
     * Subtitles in your language come on by themselves: the file's own when it has them (the player
     * picks those), else the first addon one loaded. What you choose, or turn off, stays that way.
     */
    private fun autoPickSubtitle() {
        val p = player ?: return
        if (shownAddon != null || ownSubtitleChosen || p.currentTracks.isEmpty) return
        val lang = wantedSubtitleLanguage()
        if (lang.isBlank() || hasOwnSubtitles(lang)) return
        val t = addonTracks.firstOrNull { sameLanguage(it.sub.lang, lang) } ?: return
        showAddon(t)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    /** Draw this addon subtitle from now on (null: stop drawing one). */
    private fun showAddon(t: AddonTrack?) {
        if (shownAddon === t) return
        shownAddon = t
        cues.value = emptyList() // the line on screen was the other one's
        tracksVersion.intValue++
    }

    private fun sameLanguage(a: String?, b: String?) = app.kinostash.android.downloads.OfflineSubtitles.sameLanguage(a, b)

    /** Fetch and read [subs] side by side and add the ones that could be read to the list; true if any. */
    private suspend fun addSubtitles(subs: List<SubtitleItem>): Boolean {
        val new = subs.filter { s -> s !in pendingSubs && addonTracks.none { it.sub == s } }
        if (new.isEmpty()) return false
        pendingSubs += new
        loadingSubs.value = true
        try {
            val read = kotlinx.coroutines.coroutineScope {
                new.map { s -> async { s to withTimeoutOrNull(10_000) { SubtitleFiles.cues(s) } } }.awaitAll()
            }
            failedSubs += read.filter { it.second == null }.map { it.first }
            val ok = read.mapNotNull { (s, lines) -> lines?.let { AddonTrack(s, it) } }
            addonTracks = addonTracks + ok
            return ok.isNotEmpty()
        } finally {
            pendingSubs -= new.toSet()
            loadingSubs.value = pendingSubs.isNotEmpty()
            tracksVersion.intValue++
        }
    }

    /** Load the next addon subtitle in [lang] that isn't loaded yet, and show it. One that can't be read is passed over. */
    fun loadAddonSubtitle(lang: String) {
        lifecycleScope.launch {
            val tried = mutableSetOf<SubtitleItem>()
            while (tried.size < 3) {
                val next = availableSubs.value.filter { s -> s.lang == lang && s !in tried && s !in pendingSubs && addonTracks.none { it.sub == s } }
                    .minByOrNull { if (it in failedSubs) 1 else 0 } ?: break
                tried += next
                if (addSubtitles(listOf(next))) {
                    selectTrack(C.TRACK_TYPE_TEXT, tracks(C.TRACK_TYPE_TEXT).firstOrNull { it.addon == next })
                    return@launch
                }
            }
            if (tried.isEmpty()) return@launch // all of them are loaded, or being loaded
            android.widget.Toast.makeText(this@PlayerActivity, "Couldn't load a subtitle in ${languageName(lang)}. Try again, or pick another language.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun attachedAddonCount(lang: String) = addonTracks.count { it.sub.lang == lang }

    /** (Re)load [uri] at [positionMs]. */
    private fun load(uri: Uri, positionMs: Long, playWhenReady: Boolean = true) {
        val p = player ?: return
        p.setMediaItem(MediaItem.fromUri(uri), positionMs)
        p.prepare()
        p.playWhenReady = playWhenReady
    }

    /** A better-seeded copy offered while this stream stays stuck (see [app.kinostash.android.player.PlaybackRecovery]). */
    val stallSuggestion = mutableStateOf<StreamItem?>(null)

    /**
     * Once a second: show what a buffering torrent is doing (peers, speed), and let the recovery
     * rules rescue a copy that won't start, stalls or keeps buffering. [hash] is null for links.
     */
    private fun watchPlayback(hash: String?) {
        recoveryWatch?.cancel()
        stallSuggestion.value = null
        recoveryWatch = lifecycleScope.launch {
            while (isActive) {
                delay(1_000)
                val p = player ?: continue
                if (error.value != null) continue
                val buffering = isBuffering.value
                val swarm = if (hash != null && buffering) app.kinostash.android.player.TorrentSwarm.stats(hash) else null
                if (swarm != null) status.value = app.kinostash.android.player.StallWatch.status(swarm.peers, swarm.speed, stalled = swarm.speed < app.kinostash.android.player.StallWatch.SLOW && swarm.peers > 0)
                val action = recovery.tick(
                    app.kinostash.android.player.PlaybackRecovery.Sample(
                        wantsPlay = p.playWhenReady, buffering = buffering, started = sourceStarted,
                        positionMs = p.currentPosition, swarm = swarm,
                    ),
                )
                stallSuggestion.value = recovery.offer
                act(action) {}
                if (action is app.kinostash.android.player.PlaybackRecovery.Action.Switch) return@launch // the new copy has its own watch
            }
        }
    }

    /** Do what the recovery rules decided; [otherwise] runs when an error leaves nothing to switch to. */
    private suspend fun act(action: app.kinostash.android.player.PlaybackRecovery.Action, otherwise: () -> Unit) {
        when (action) {
            app.kinostash.android.player.PlaybackRecovery.Action.None -> Unit
            is app.kinostash.android.player.PlaybackRecovery.Action.Reconnect -> {
                status.value = action.message
                val hash = req.stream?.infoHash
                val uri = currentUri
                if (action.restartSwarm && hash != null && uri != null) {
                    val pos = player?.currentPosition ?: 0
                    if (app.kinostash.android.player.TorrentSwarm.reconnect(hash, req.stream?.trackers.orEmpty())) load(uri, pos)
                } else retry()
            }
            is app.kinostash.android.player.PlaybackRecovery.Action.Switch -> {
                switchSource(action.stream)
                Core.platform.toast(app.kinostash.android.player.SourceFallback.switchedNote(action.stream, action.reason))
            }
            is app.kinostash.android.player.PlaybackRecovery.Action.NoneLeft -> when (action.reason) {
                app.kinostash.android.player.SourceFallback.Reason.FAILED_TO_START,
                app.kinostash.android.player.SourceFallback.Reason.FAILED_MIDWAY -> { status.value = null; otherwise() }
                else -> app.kinostash.android.player.PlaybackRecovery.noneLeftNote(action.reason)?.let { status.value = it }
            }
        }
    }

    /** The file's own subtitles stop the player: play on without them, with an addon's instead if there are any. */
    private fun retryWithoutSubtitles() {
        ownSubtitlesFailed = true
        ownSubtitleChosen = false
        val uri = currentUri ?: return
        val p = player ?: return
        val pos = p.currentPosition
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        status.value = "This file's own subtitles aren't supported. Playing without them…"
        load(uri, pos)
        lifecycleScope.launch { addPreferredSubtitles() }
        lifecycleScope.launch {
            delay(4_000)
            if (error.value == null && status.value?.startsWith("This file") == true) status.value = null
        }
    }

    // --- Actions used by the UI ------------------------------------------------------------

    fun togglePlay() { player?.let { if (it.isPlaying) it.pause() else it.play() } }

    fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val dur = p.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        p.seekTo((p.currentPosition + deltaMs).coerceIn(0, dur))
    }

    fun seekTo(ms: Long) { player?.seekTo(ms.coerceAtLeast(0)) }

    fun startOver() { seekTo(0); resumedFrom.longValue = 0 }

    fun setSpeed(v: Float) { speed.floatValue = v; player?.setPlaybackSpeed(v); TrackMemory.rememberSpeed(req.metaId, v) }

    // --- Watch party -------------------------------------------------------------------------

    val party = mutableStateOf<app.kinostash.android.groups.PartySession?>(null)

    private val partyPlayer = object : app.kinostash.android.groups.PartyPlayer {
        override fun positionMs() = player?.currentPosition ?: 0
        override fun isPlaying() = player?.playWhenReady == true
        override fun isBuffering() = player?.playbackState == Player.STATE_BUFFERING
        override fun isLoaded() = player?.playbackState.let { it == Player.STATE_READY || it == Player.STATE_ENDED }
        override fun play() { player?.play() }
        override fun pause() { player?.pause() }
        override fun seekTo(ms: Long) { skip.value?.appSeek(); player?.seekTo(ms.coerceAtLeast(0)) }
        override fun setRate(rate: Float) { player?.setPlaybackSpeed(rate) }
    }

    private fun attachParty(ref: app.kinostash.android.groups.PartyRef) {
        party.value?.stop()
        party.value = app.kinostash.android.groups.PartySession(ref, partyPlayer, lifecycleScope).also { it.start() }
    }

    /** Turn what's playing into a watch party in [groupId] (you host it). */
    fun startParty(groupId: String) {
        val p = player ?: return
        val ref = app.kinostash.android.groups.WatchParties.start(groupId, req, p.currentPosition, p.playWhenReady, lobby = true)
        req = req.copy(party = ref)
        attachParty(ref)
    }

    fun tracks(type: Int): List<TrackOption> {
        val p = player ?: return emptyList()
        val list = mutableListOf<TrackOption>()
        p.currentTracks.groups.filter { it.type == type }.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val label = listOfNotNull(
                    f.label ?: f.language?.let(::languageName),
                    f.channelCount.takeIf { type == C.TRACK_TYPE_AUDIO && it > 0 }?.let { "${it}ch" },
                ).joinToString(" · ").ifBlank { "Track ${list.size + 1}" }
                list += TrackOption(label, g, i, g.isTrackSelected(i))
            }
        }
        if (type == C.TRACK_TYPE_TEXT) addonTracks.forEachIndexed { i, t ->
            val same = addonTracks.filter { it.sub.lang == t.sub.lang }
            val label = languageName(t.sub.lang) + " · addon" + if (same.size > 1) " ${same.indexOf(t) + 1}" else ""
            list += TrackOption(label, null, ADDON_INDEX + i, t === shownAddon, t.sub)
        }
        return list
    }

    fun selectTrack(type: Int, option: TrackOption?) {
        val p = player ?: return
        val addon = option?.addon?.let { s -> addonTracks.firstOrNull { it.sub == s } ?: return }
        if (type == C.TRACK_TYPE_TEXT) { ownSubtitleChosen = option?.group != null; showAddon(addon) }
        val b = p.trackSelectionParameters.buildUpon()
        if (option?.group == null) {
            b.setTrackTypeDisabled(type, true)
        } else {
            b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.index))
        }
        // Remember the language for this show's next episodes, and for another copy of this one (a
        // track that doesn't say its language changes nothing).
        val language = addon?.sub?.lang ?: option?.group?.getTrackFormat(option.index)?.language
        when (type) {
            C.TRACK_TYPE_AUDIO -> { language?.let { b.setPreferredAudioLanguage(it) }; TrackMemory.rememberAudio(req.metaId, language) }
            C.TRACK_TYPE_TEXT -> if (option == null || language != null) {
                language?.let { b.setPreferredTextLanguage(it) }
                TrackMemory.rememberSubtitles(req.metaId, language)
            }
        }
        p.trackSelectionParameters = b.build()
    }

    /**
     * Change the subtitle delay. Addon subtitles follow it at once (we draw them ourselves);
     * subtitles built into the video file can't be re-timed.
     */
    fun changeSubtitleDelay(deltaMs: Int) {
        subtitleDelayMs.intValue += deltaMs
        val d = subtitleDelayMs.intValue
        val note = when {
            shownAddon == null && tracks(C.TRACK_TYPE_TEXT).any { it.selected } ->
                "This subtitle is part of the video file and can't be re-timed. Pick one marked \"addon\" (they're timed for this copy when available)."
            d == 0 -> "Subtitles back on time"
            else -> "Subtitles %.2f s %s".format(kotlin.math.abs(d) / 1000.0, if (d > 0) "later" else "earlier")
        }
        android.widget.Toast.makeText(this, note, android.widget.Toast.LENGTH_SHORT).show()
        // Nothing to reload: the subtitle drawn on screen follows the new delay straight away.
    }

    /** Switch to another stream and continue from the same moment. */
    fun switchSource(stream: StreamItem) {
        recoveryWatch?.cancel()
        val pos = if (sourceStarted) player?.currentPosition ?: 0 else startResume
        saveProgress(force = true)
        player?.stop()
        // The other copy has its own subtitles: pick from those afresh. An addon's carries on as it is.
        ownSubtitleChosen = false
        if (ownSubtitlesFailed) {
            ownSubtitlesFailed = false
            if (shownAddon == null && wantedSubtitleLanguage().isNotBlank()) player?.let { p ->
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
            }
        }
        req = req.copy(stream = stream, filePath = null, downloadId = null)
        isBuffering.value = true
        status.value = "Switching source…"
        lifecycleScope.launch { start(resumeAt = pos) }
    }

    /** Say what went wrong in plain words, and note it in the problem log (Settings → About). */
    private fun showProblem(code: String, httpStatus: Int?, cause: Throwable?) {
        val local = currentUri?.scheme == "file"
        val p = app.kinostash.android.data.PlaybackProblem.explain(code, httpStatus, torrent = req.stream?.infoHash != null && !local, local = local)
        problem.value = p
        error.value = p.title
        val root = cause?.let { generateSequence(it) { c -> c.cause }.last() }
        app.kinostash.android.data.ProblemLog.record(
            "Player",
            "${p.title} [${p.code}] · ${req.metaType} ${req.videoId} · ${if (local) "downloaded" else if (req.stream?.infoHash != null) "torrent" else "link"}" +
                (root?.message?.let { "\n${it.take(300)}" } ?: ""),
            cause,
        )
    }

    /** Try the same source again from where it stopped. */
    fun retry() {
        val pos = player?.currentPosition ?: 0
        error.value = null; problem.value = null
        lifecycleScope.launch { start(resumeAt = pos.takeIf { it > 0 }) }
    }

    fun openExternally() {
        val uri = currentUri ?: return
        val choice = settings.player.takeIf { it != PlayerChoice.BUILT_IN } ?: PlayerChoice.ASK
        player?.pause()
        ExternalPlayer.open(this, uri, req.title, player?.currentPosition ?: 0, choice)
    }

    // --- Brightness / volume (vertical swipes) -----------------------------------------------

    private val audio by lazy { getSystemService(AudioManager::class.java) }

    /** Current brightness 0..1 (system value until the player changes it). */
    fun brightness(): Float {
        val w = window.attributes.screenBrightness
        if (w >= 0) return w
        return runCatching { android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
    }

    fun setBrightness(v: Float) {
        window.attributes = window.attributes.apply { screenBrightness = v.coerceIn(0.01f, 1f) }
    }

    fun volume(): Float {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
    }

    fun setVolume(v: Float) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v.coerceIn(0f, 1f) * max).toInt(), 0)
    }

    // --- Progress ----------------------------------------------------------------------------

    private fun saveProgress(force: Boolean = false) {
        val p = player ?: return
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val pos = p.currentPosition
        Core.history.update(
            WatchEntry(req.videoId, req.metaId, req.metaType, req.metaName, req.poster, req.label, pos, dur, System.currentTimeMillis()),
            force = force,
        )
        req.downloadId?.let { OfflineDownloads.savePosition(it, if (dur - pos < 60_000) 0 else pos) }
    }

    override fun onStop() {
        super.onStop()
        saveProgress(force = true)
        OfflineDownloads.store.flush(force = true)
        player?.pause()
    }

    override fun onDestroy() {
        party.value?.stop()
        // Clean up watched downloads (this one included, if you just finished it).
        saveProgress(force = true)
        app.kinostash.android.downloads.AutoClean.run(excludeVideoId = if (isFinishing) null else req.videoId)
        player?.release()
        player = null
        if (online) OfflineDownloads.setStreaming(false)
        super.onDestroy()
    }

    companion object {
        /** Where addon subtitles' numbers start in the track list (the file's own have theirs below). */
        private const val ADDON_INDEX = 1_000

        // The request is handed over in memory (it holds a whole stream description).
        @Volatile private var pending: PlayRequest? = null

        /** Which player screen opens: the phone's, or the TV app's. */
        @Volatile var screen: Class<out PlayerActivity> = PlayerActivity::class.java

        fun start(ctx: Context, req: PlayRequest) {
            pending = req
            ctx.startActivity(Intent(ctx, screen).apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }

        private fun isOnline(ctx: Context): Boolean {
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        fun startDownload(ctx: Context, d: DownloadItem) {
            if (d.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED) return start(
                ctx,
                PlayRequest(
                    stream = null, title = d.title, metaType = d.metaType ?: "movie", metaId = d.metaId ?: d.id,
                    videoId = d.videoId ?: d.id, metaName = d.showName ?: d.title, poster = d.poster,
                    label = d.episodeTitle, filePath = d.filePath, downloadId = d.id,
                ),
            )
            // Still downloading: stream from the very source being downloaded (the parts already
            // fetched are in the streaming server's cache, so they start instantly). Needs internet:
            // half a file can't be played reliably (no seeking past it, some MP4s won't start).
            if (!isOnline(ctx)) {
                android.widget.Toast.makeText(ctx, "This hasn't finished downloading yet. Connect to the internet to watch it now.", android.widget.Toast.LENGTH_LONG).show()
                return
            }
            val stream = StreamItem(
                addonName = "Download", name = d.subtitle, description = "", infoHash = d.infoHash, fileIdx = d.fileIdx,
                url = if (d.infoHash == null) d.sourceUrl else null, trackers = d.trackers, filename = d.filename,
            )
            start(
                ctx,
                PlayRequest(
                    stream = stream, title = d.title, metaType = d.metaType ?: "movie", metaId = d.metaId ?: d.id,
                    videoId = d.videoId ?: d.id, metaName = d.showName ?: d.title, poster = d.poster,
                    label = d.episodeTitle, downloadId = d.id,
                ),
            )
        }

        /** "eng"/"en" -> "English" (subtitle addons mostly use 3-letter codes). */
        fun languageName(code: String): String {
            val c = code.lowercase()
            val locale = if (c.length == 3) java.util.Locale.getAvailableLocales().firstOrNull { runCatching { it.isO3Language == c }.getOrDefault(false) } else null
            val name = (locale ?: java.util.Locale.forLanguageTag(c)).getDisplayLanguage(java.util.Locale.getDefault())
            return name.takeIf { it.isNotBlank() && it.lowercase() != c }?.replaceFirstChar { it.uppercase() } ?: code
        }
    }
}
