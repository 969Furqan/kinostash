package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.server.address
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.kinostash.android.data.PlayerChoice
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.Unfinished
import app.kinostash.android.downloads.formatBytes
import app.kinostash.android.player.styled.StyledSubtitles
import app.kinostash.android.server.StremioServer
import app.kinostash.android.ui.KinostashTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    val upNext by lazy { app.kinostash.android.player.UpNext(req, lifecycleScope, { party.value }) { finish() } }
    /** It streams (rather than playing a downloaded file). */
    private var online = false
    private val makeWay = MakeWay(this, SystemClock::elapsedRealtime)
    /** Watches this copy each second and rescues it when it stalls (see [app.kinostash.android.player.PlaybackRecovery]). */
    private var recoveryWatch: Job? = null
    /** An addon subtitle, read. We draw these ourselves, so adding or choosing one never touches the video. */
    private class AddonTrack(val sub: SubtitleItem, val lines: List<app.kinostash.android.player.Cue>, /** An .ass file with a look of its own. */ val script: String?)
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
    private val subtitles = SubtitleChoices()
    /** There are no subtitles you can read: another copy that has some. */
    val unread = NothingToRead()
    val availableSubs get() = subtitles.all
    /** The addon's subtitle that came on by itself. */
    private var pickedForYou: SubtitleItem? = null
    private var subtitleJob: Job? = null
    private val choosing = Mutex()
    val loadingSubs = mutableStateOf(false)

    private var currentUri: Uri? = null
    /** Reconnects or swaps a copy that fails, won't start, stalls or keeps buffering (Settings → Player). */
    private val recovery by lazy {
        app.kinostash.android.player.PlaybackRecovery(
            streams = { wait -> Core.addons.streamsSoon(req.metaType, req.videoId, wait).items },
            autoSwitch = { settings.autoSwitchSource },
            pref = { TrackMemory.quality(req.metaId) },
            ranker = CopyRanker.of({ req.metaType }, { req.metaId }),
            looking = { reason -> status.value = app.kinostash.android.player.PlaybackRecovery.lookingNote(reason); isBuffering.value = true },
            internet = app.kinostash.android.data.Connectivity::reachable,
        )
    }
    /** This copy has started playing (reset for each source). */
    private var sourceStarted = false
    /** It has had a picture on screen. */
    internal var pictured = false
    /** It's known that this device can't show it: another one is on its way. */
    private var notHere = false
    /** Where this copy was asked to start, for a switch before it started. */
    private var startResume = 0L
    /** How often something was started here: tells whether what was going on is still about the same copy. */
    private var starts = 0
    private val settings get() = Core.settings

    /** What you want: playing (also while it loads, buffers or waits for a call to end), or paused. */
    val wantsPlay = mutableStateOf(true)
    /** Another app needs the sound for a moment (a call, an alarm, the assistant): waiting to carry on. */
    val held = mutableStateOf(false)
    /** Why it's waiting, in plain words, while [held]. */
    val heldNote = mutableStateOf("")
    /** The player is on screen. */
    private var visible = false
    private var leftAt = 0L
    /** It plays in another app, until you're back here. */
    private var handedOver = false
    /** The screen stays on until then: while it plays, and for a while after. */
    private var awakeUntil = 0L
    private val sound: SoundFocus by lazy {
        SoundFocus(
            applicationContext,
            onHeld = { on ->
                if (on) heldNote.value = if (sound.callOrRinging) "On hold for your call" else "On hold while another app uses the sound"
                held.value = on
                applyPlay()
            },
            onTaken = { pause() },
            onQuieter = { on -> player?.volume = if (on) 0.2f else 1f },
        )
    }
    private var buttons: MediaButtons? = null

    // UI state (read by PlayerUi)
    val status = mutableStateOf<String?>("Loading…")
    val error = mutableStateOf<String?>(null)
    /** The copy that's on; null for a download. */
    val source = mutableStateOf<StreamItem?>(null)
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
    /** Draws subtitles that have a look of their own, the film's and addons'. */
    val styled by lazy { StyledSubtitles(this).also { it.wanted = settings.subtitleOwnLook } }
    /** Bumped whenever subtitle style settings change, so the overlay restyles live. */
    val subStyleVersion = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Back again after Android closed the app meanwhile: the same film, where it was.
        val back = savedInstanceState?.getString(SAVED_REQUEST)?.let { runCatching { PlayRequest.fromJson(org.json.JSONObject(it)) }.getOrNull() }
        // (The next episode, in a watch party: the party goes on in this player.)
        req = back ?: pending?.let(app.kinostash.android.groups.WatchParties::carryOn) ?: return finish()
        picked = req.stream?.key.takeIf { req.byHand }
        source.value = req.source
        if (back != null) { wantsPlay.value = savedInstanceState?.getBoolean(SAVED_PLAYING) == true; leftAt = savedInstanceState?.getLong(SAVED_LEFT) ?: 0 }
        title.value = req.title
        subtitleDelayMs.intValue = settings.subtitleDelayMs
        styled.laterMs = settings.subtitleDelayMs
        volumeControlStream = AudioManager.STREAM_MUSIC // the volume keys mean the film's sound, also before it starts
        // The next episode keeps the brightness you set for this one.
        if (SystemClock.elapsedRealtime() - lastOpenAt < 60_000) lastBrightness?.let { setBrightness(it) } else lastBrightness = null
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(30_000)
            .setReadTimeoutMs(120_000) // torrent pieces can take a while
            .setAllowCrossProtocolRedirects(true)
        player = ExoPlayer.Builder(this, KinostashRenderers(this, styled, { runOnUiThread(::tooSlow) }) { subtitleDelayMs.intValue })
            .setLoadControl(buffer)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http), styled.reader))
            // (Subtitles that are to keep their look, or not any more, change over while the film plays.)
            .setTrackSelector(DefaultTrackSelector(this).apply { setParameters(buildUponParameters().setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)) })
            // (Sharing the sound with calls and other apps is up to [sound].)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            // Headphones unplugged, or their battery empty: pause instead of going on out loud.
            .setHandleAudioBecomingNoisy(true)
            .build().also { p ->
                p.setVideoFrameMetadataListener(styled)
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().apply {
                    // What you picked for this show last time wins over the general default.
                    val remembered = TrackMemory.subtitles(req.metaId)
                    val lang = remembered ?: settings.subtitleLanguage
                    if (lang.isBlank() || lang == TrackMemory.OFF) setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    else setPreferredTextLanguage(lang).setSelectUndeterminedTextLanguage(NothingToRead.mayBeYours(req))
                    // The sound you want for it, not a dub that happens to come first in the file.
                    Sound.tracks(req.metaId).let { if (it.isNotEmpty()) setPreferredAudioLanguages(*it.toTypedArray()) }
                }.build()
                // The speed you watch this show at (e.g. 1.25× for a slow-paced series). A watch party has one for everyone.
                TrackMemory.speed(req.metaId)?.takeIf { req.party == null }?.let { speed.floatValue = it; p.setPlaybackSpeed(it) }
                p.addListener(object : Player.Listener {
                    override fun onPlayerError(e: PlaybackException) {
                        // Paused for longer than a live channel can be wound back: go on with what's on now.
                        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { p.seekToDefaultPosition(); p.prepare(); return }
                        // A subtitle the player can't handle shouldn't stop the video: retry once without subtitles.
                        if (!ownSubtitlesFailed && (e.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK || app.kinostash.android.player.SubtitleCrash.isSubtitleCrash(e))) {
                            retryWithoutSubtitles()
                            return
                        }
                        if (overDamage(e)) return
                        // Its format doesn't play on this device: on to a copy that has another.
                        val tried = (e as? ExoPlaybackException)?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }?.rendererFormat
                        if (!pictured && e.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED && MimeTypes.isVideo(tried?.sampleMimeType)) return noPicture(tried, e)
                        val http = generateSequence<Throwable>(e) { it.cause }
                            .firstNotNullOfOrNull { (it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode }
                        // A dropped connection mid-film is reconnected once in a while; otherwise try another copy.
                        val network = e.errorCode in 2000..2999
                        val started = sourceStarted
                        val here = starts
                        lifecycleScope.launch {
                            // Not what its address looks like, maybe: a film in pieces without ".m3u8", or the other way round.
                            val uri = currentUri
                            if (!started && e.errorCode in 3000..3999 && kind == null && uri?.scheme?.startsWith("http") == true && req.stream?.infoHash == null) {
                                val found = app.kinostash.android.data.StreamKind.of(uri.toString())
                                if (starts != here) return@launch // you've gone on to something else meanwhile
                                if (found != null) { kind = found; return@launch load(uri, startResume) }
                            }
                            act(recovery.onError(started, network)) { showProblem(e.errorCodeName, http, e) }
                        }
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        isBuffering.value = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
                        noteWaits(state)
                        if (state == Player.STATE_READY) { sourceStarted = true; status.value = null; error.value = null; problem.value = null }
                        if (state == Player.STATE_ENDED) { saveProgress(force = true); if (!upNext.onEnded()) finish() }
                    }
                    override fun onIsPlayingChanged(playing: Boolean) { isPlaying.value = playing; tellButtons() }
                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        // The player paused by itself: the headphones are gone.
                        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) pause()
                    }
                    override fun onRenderedFirstFrame() { firstFrame.value = true; pictured = true }
                    override fun onVideoSizeChanged(size: VideoSize) { styled.video = size }
                    override fun onTracksChanged(tracks: Tracks) {
                        tracksVersion.intValue++
                        if (!tracks.isEmpty) known = true
                        // (Without a decoder for its picture the player just plays the sound.)
                        val pictures = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                        if (pictures.isNotEmpty() && pictures.none { it.isSupported(true) } && Decoders.told) noPicture(pictures[0].getTrackFormat(0))
                        // Now it's known which subtitles the file has itself.
                        if (!tracks.isEmpty) lifecycleScope.launch { autoPickSubtitle(); chooseSubtitle() }
                    }
                    override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) { if (shownAddon == null) cues.value = cueGroup.cues }
                })
            }
        styled.damaged = { runOnUiThread { if (!isDestroyed) foundDamage() } }
        styled.breaksOff = { us -> runOnUiThread { readsTo = us?.div(1_000) } }
        buttons = MediaButtons(this)
        req.party?.let { attachParty(it) }
        setContent { content() }
        stayAwake(LOADING_AWAKE_MS)
        val at = savedInstanceState?.takeIf { back != null }?.getLong(SAVED_POSITION)?.takeIf { it > 0 }
        lifecycleScope.launch { start(resumeAt = at, opened = true) }
        lifecycleScope.launch {
            while (isActive) {
                lastOpenAt = SystemClock.elapsedRealtime()
                player?.let { p ->
                    positionMs.longValue = p.currentPosition
                    live.value = p.isCurrentMediaItemLive
                    upNext.onProgress(p.currentPosition, p.length, p.playWhenReady)
                    skip.value?.onProgress(p.currentPosition, p.length)
                    if (p.isPlaying) { stayAwake(); sound.afterCall() }
                    if (SleepTimer.consumeIfDue() && wantsPlay.value) {
                        leaveParty() // the others go on without you
                        pause()
                        awakeUntil = 0 // you're asleep: the screen can go off
                        Core.platform.toast("Sleep timer: paused")
                    }
                    // (Not known while another copy loads: then it's still as long as the one before.)
                    if (p.length > 0 || live.value) durationMs.longValue = p.length
                    buffer.fits(currentUri?.takeIf { it.scheme == "file" }?.path?.let { File(it).length() } ?: Reserve.size(this@PlayerActivity), p.length)
                    // (Of one that's being downloaded, or loaded ahead: as far as it's here.)
                    val here = if (p.length > 0) (p.currentPosition.toFloat() / p.length).let { Unfinished.upTo(this@PlayerActivity, it) ?: Reserve.upTo(this@PlayerActivity, it) }?.let { (it * p.length).toLong() } else null
                    bufferedMs.longValue = maxOf(p.bufferedPosition, here ?: 0)
                    tellButtons()
                }
                keepScreenOn()
                makeWay()
                delay(250)
            }
        }
        lifecycleScope.launch { while (isActive) { delay(5_000); saveProgress() } }
        // You leave Wi-Fi: on with a copy that fits, if that's what you want.
        lifecycleScope.launch {
            MobileData.whileOn(object : MobileData.Film {
                override val request get() = req
                override val streams get() = online && error.value == null && firstFrame.value
                override val left get() = this@PlayerActivity.durationMs.longValue.let { if (it > 0) (1 - where().toFloat() / it).coerceIn(0f, 1f) else 1f }
                override fun change(to: StreamItem) = copyChange.to(to)
            })
        }
        // The chosen addon subtitle, drawn at the current moment minus the delay (ten times a second).
        lifecycleScope.launch {
            var drawnFor: AddonTrack? = null
            var drawn: List<String> = emptyList()
            while (isActive) {
                delay(100)
                val t = shownAddon
                if (t == null || styled.fileShown) { drawnFor = null; continue }
                val p = player ?: continue
                val now = SubtitleParser.at(t.lines, p.currentPosition - subtitleDelayMs.intValue).map { it.text }
                if (t !== drawnFor || now != drawn) {
                    drawnFor = t; drawn = now
                    cues.value = now.map { androidx.media3.common.text.Cue.Builder().setText(it).build() }
                }
            }
        }
    }

    /** Where the streaming server has [stream]'s video. */
    private suspend fun torrentAddress(stream: StreamItem): String? = runCatching { stream.address() }.getOrNull()

    /** The player's screen: touch controls on phones (the TV app shows remote-control ones). */
    @androidx.compose.runtime.Composable
    protected open fun content() { KinostashTheme { PlayerUi(this); app.kinostash.android.ui.TvRemoteHost() } }

    /**
     * Resolve what to play and start it. [resumeAt] overrides the saved position (source switches).
     * [opened]: the film was just opened, instead of carrying on with it from another copy.
     */
    private suspend fun start(resumeAt: Long?, opened: Boolean = resumeAt == null) {
        starts++
        party.value?.copyChanged()
        error.value = null; problem.value = null
        // Skip intro / credits for this episode (kept across source switches of the same episode).
        if (skip.value?.videoId != req.videoId) skip.value = app.kinostash.android.player.SkipSession(req.metaId, req.videoId, lifecycleScope)
        val s = req.stream
        val local = req.filePath?.let(::File)?.takeIf { it.exists() } ?: s?.let { OfflineDownloads.completedFileFor(it) }
        // One that's still being downloaded is played from what's there of it, and the rest comes in where you are.
        val coming = if (local == null) Unfinished.of(req) else null
        Unfinished.watch(this, coming)
        online = local == null && s != null
        streams = online && coming == null
        makeWay()
        val uri: Uri = when {
            local != null -> Uri.fromFile(local)
            coming != null -> Uri.parse(Unfinished.address(coming))
            s?.infoHash != null -> {
                status.value = "Starting streaming server…"
                val ok = runCatching { Core.server.ensureRunning() }
                if (ok.isFailure) { showProblem("STREAM_SERVER", null, ok.exceptionOrNull()); return }
                status.value = "Finding peers…"
                Uri.parse(app.kinostash.android.server.ServerUrls.torrentUrl(s.infoHash, s.fileIdx, s.trackers))
            }
            s?.url != null -> Uri.parse(s.address() ?: s.url)
            else -> { error.value = "Nothing to play"; return }
        }
        val sameCopy = uri == currentUri
        if (!sameCopy) { kind = null; live.value = false }
        currentUri = uri
        glances.of(when { local != null -> Glances.Source.file(local); coming != null -> Unfinished.look(coming); uri.scheme?.startsWith("http") == true -> Glances.Source.link(uri.toString(), shared = req.stream?.infoHash != null); else -> null })
        styled.film("${req.videoId} ${s?.key ?: local?.name}")
        val resume = resumeAt ?: ResumePoint.of(req.videoId, req.downloadId, settings.autoResume)

        // Hand off to another player app if that's the choice.
        if (settings.player != PlayerChoice.BUILT_IN) {
            // (Not while you're in another app: Android wouldn't let it open from there.)
            lifecycle.withStarted { ExternalPlayer.open(this, uri, req.title, resume, settings.player) }
            finish()
            return
        }

        // Subtitles saved with a download work offline and are attached from the start.
        val downloadId = req.downloadId ?: local?.let { f ->
            app.kinostash.android.downloads.OfflineDownloads.store.items.value.firstOrNull { it.filePath == f.absolutePath }?.id
        }
        OfflineDownloads.setWatching(this, downloadId.takeIf { local != null } ?: coming?.id)
        fromDownload = downloadId.takeIf { local != null }; openedAs = fromDownload?.let(OfflineDownloads.store::get)?.damaged ?: 0
        // (Once the film is on: that comes first.)
        fromDownload?.let { id -> val here = starts; lifecycleScope.launch { delay(COMPARE_MS); if (starts == here && error.value == null) OfflineDownloads.compareOnce(id) } }
        if (opened) {
            val saved = (downloadId.takeIf { local != null } ?: coming?.id)?.let(app.kinostash.android.downloads.OfflineSubtitles::saved).orEmpty()
            subtitles.copyIs(req, saved)
            if (saved.isNotEmpty()) lifecycleScope.launch { addSubtitles(saved); autoPickSubtitle() }
        }
        // Start right away; addon subtitles are fetched in the background (they used to delay playback,
        // even for downloaded files, while up to 40 subtitle files were fetched one by one).
        sourceStarted = false; pictured = false; notHere = false; known = false
        if (!sameCopy) damage.reset()
        startResume = resume
        // Downloaded files are never switched; streams are watched for stalls from here on.
        recovery.beginSource(s, online = local == null, yours = s != null && s.key == picked)
        if (resume > 0) skip.value?.resumingAt(resume)
        load(uri, resume)
        if (resume > 0 && resumeAt == null && req.party == null) resumedFrom.longValue = resume // ("Start over" would take everyone along)
        if (s?.infoHash == null || local != null) status.value = null
        watchPlayback(s?.infoHash?.takeIf { local == null })
        subtitleJob?.cancel(); unread.clear()
        subtitleJob = lifecycleScope.launch { lookForSubtitles() }
    }

    /** The subtitle language for this video: what you picked for this show, else the default ("" = off). */
    private fun wantedSubtitleLanguage(): String =
        TrackMemory.subtitles(req.metaId)?.let { if (it == TrackMemory.OFF) "" else it } ?: settings.subtitleLanguage

    /** Ask the addons what subtitles there are for this copy, and put one in your language on when the video has none of its own. */
    private suspend fun lookForSubtitles() = kotlinx.coroutines.coroutineScope {
        val uri = currentUri?.toString()
        launch { chooseSubtitle() } // of those that are here already, another one may fit another copy better
        subtitles.ask(req, uri) { chooseSubtitle() }
        // Older downloads without saved subtitles: save them now that we're online.
        req.downloadId?.let { id ->
            app.kinostash.android.downloads.OfflineDownloads.store.get(id)?.let { item ->
                Core.appScope.launch { runCatching { app.kinostash.android.downloads.OfflineSubtitles.fetch(item) } }
            }
        }
        if (online) {
            while (!sourceStarted || !isPlaying.value) delay(500)
            delay(5_000)
            subtitles.askAgain(req, uri) { chooseSubtitle() }
            val lang = wantedSubtitleLanguage()
            if (lang.isNotBlank() && shownAddon == null && !ownSubtitleChosen && !hasOwnSubtitles(lang)) unread.look(req, tracks { f -> f.takeIf { it.selectionFlags and C.SELECTION_FLAG_FORCED == 0 } }.map { f -> f.language?.takeIf { it != C.LANGUAGE_UNDETERMINED } }, heard())
        }
    }

    /** What the sound that's on is in, if it says. */
    private fun heard(): String? = player?.currentTracks?.groups.orEmpty().filter { it.type == C.TRACK_TYPE_AUDIO }.firstNotNullOfOrNull { g -> (0 until g.length).firstOrNull(g::isTrackSelected)?.let { g.getTrackFormat(it).language } }

    private suspend fun chooseSubtitle() = choosing.withLock { addPreferredSubtitles(); betterSubtitle() }

    /** Subtitles in your language from the addons, when neither the file nor the download has any. */
    private suspend fun addPreferredSubtitles() {
        val lang = wantedSubtitleLanguage()
        // (Until the file's own tracks are known this waits: it's called again when they are.)
        if (lang.isBlank() || player?.currentTracks?.isEmpty != false || hasOwnSubtitles(lang) || addonTracks.any { sameLanguage(it.sub.lang, lang) }) return
        addSubtitles(subtitles.inLanguage(lang).take(2))
        if (addonTracks.none { sameLanguage(it.sub.lang, lang) }) subtitles.best(lang)?.let { addSubtitles(listOf(it)) } // neither could be read
        autoPickSubtitle()
    }

    /** The one that came on by itself gives way to one that's timed better for this copy. (Not one you picked, or have re-timed.) */
    private suspend fun betterSubtitle() {
        val lang = wantedSubtitleLanguage()
        fun mayChange() = shownAddon != null && shownAddon?.sub == pickedForYou && subtitleDelayMs.intValue == settings.subtitleDelayMs && wantedSubtitleLanguage() == lang
        if (lang.isBlank() || !mayChange()) return
        val best = subtitles.best(lang) ?: return
        if (best == pickedForYou || !mayChange()) return
        addSubtitles(listOf(best))
        val t = addonTracks.firstOrNull { it.sub == best } ?: return
        if (!mayChange()) return
        pickedForYou = best
        // (Often it's word for word the one saved with the download: nothing to see then.)
        if (t.lines != shownAddon?.lines) showAddon(t) else { shownAddon = t; tracksVersion.intValue++ }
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
        pickedForYou = t.sub
        showAddon(t)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    /** Draw this addon subtitle from now on (null: stop drawing one). */
    private fun showAddon(t: AddonTrack?) {
        if (shownAddon === t) return
        shownAddon = t
        cues.value = emptyList() // the line on screen was the other one's
        drawAddon()
        tracksVersion.intValue++
    }

    /** The addon's subtitle keeps the look it was made with, if it has one (and may use the fonts that are in the film). */
    private fun drawAddon() = styled.file(shownAddon?.script?.takeIf { styled.can }, tracks { it.customData }.firstOrNull())

    /** Something about each of the film's own subtitles. */
    private fun <T> tracks(what: (Format) -> T?): List<T> =
        player?.currentTracks?.groups.orEmpty().filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { g -> (0 until g.length).mapNotNull { what(g.getTrackFormat(it)) } }

    /** Some subtitles here come with a look of their own. */
    val haveOwnLook get() = addonTracks.any { it.script != null } || tracks { f -> f.takeIf { it.sampleMimeType == MimeTypes.TEXT_SSA } }.isNotEmpty()

    /** The one that's on is shown in it. */
    val ownLookShown get() = styled.can && (styled.fileShown || shownAddon == null && player?.currentTracks?.groups.orEmpty().any { g -> g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.isTrackSelected(it) && g.getTrackFormat(it).sampleMimeType == MimeTypes.TEXT_SSA } })

    /** Subtitles keep the look they were made with, or show in the one you've chosen for all. */
    fun keepOwnLook(on: Boolean) {
        settings.subtitleOwnLook = on
        styled.wanted = on
        cues.value = emptyList()
        drawAddon()
        subStyleVersion.intValue++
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
                new.map { s -> async { s to withTimeoutOrNull(10_000) { SubtitleFiles.file(s) } } }.awaitAll()
            }
            failedSubs += read.filter { it.second == null }.map { it.first }
            val ok = read.mapNotNull { (s, file) -> file?.let { AddonTrack(s, it.lines, it.script) } }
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

    /** What [currentUri] is (see [app.kinostash.android.data.StreamKind]), when its address doesn't say so. */
    private var kind: String? = null
    /** A live channel: it has no length, and nothing to come back to. */
    val live = mutableStateOf(false)
    /** How long the film is; 0 while that's not known, and for a live channel (what it has is only how far it can be wound back). */
    private val Player.length get() = if (isCurrentMediaItemLive || duration == C.TIME_UNSET) 0L else duration.coerceAtLeast(0)

    /** (Re)load [uri] at [positionMs]. Plays only if that's what you want: a paused film stays paused. */
    private fun load(uri: Uri, positionMs: Long) {
        val p = player ?: return
        // What streams is loaded ahead, and what was played stays while it's watched: it's read from an address on this device.
        readsTo = null
        val at = if (streams && kind == null && !live.value) Uri.parse(Reserve.address(this, uri.toString(), req.stream?.filename, watched)) else uri.also { Reserve.leave(this) }
        val item = MediaItem.Builder().setUri(at).setMimeType(kind).build()
        try {
            // (A live channel starts at what's on now; that's not its beginning.)
            p.setMediaItem(item, if (positionMs <= 0 || live.value) C.TIME_UNSET else positionMs)
        } catch (e: IllegalStateException) { // a kind of address that nothing here can play
            lifecycleScope.launch { act(recovery.onError(started = false, network = false)) { showProblem("CONTAINER_UNSUPPORTED", null, e) } }
            return
        }
        p.prepare()
        if (wantsPlay.value && visible) sound.take(asked = false)
        applyPlay()
    }

    /** It comes from the network, and isn't being downloaded at the same time. */
    private var streams = false
    private val watched = object : Reserve.Watched {
        override val lengthMs get() = this@PlayerActivity.durationMs.longValue
        override val loads get() = visible
    }
    private val buffer by lazy { FilmBuffer(this) }

    /** On mobile data a torrent comes in only as far ahead as it's needed (see [AheadOnly]). */
    private var aheadWatch: Job? = null
    private val ahead = object : AheadOnly.Film {
        override val positionMs get() = where()
        override val durationMs get() = this@PlayerActivity.durationMs.longValue
        override val speed get() = if (isPlaying.value) this@PlayerActivity.speed.floatValue else 0f
        override val waiting get() = wantsPlay.value && (isBuffering.value || !sourceStarted) && error.value == null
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
        aheadWatch?.cancel()
        aheadWatch = hash?.let { h -> lifecycleScope.launch { AheadOnly(ahead).watch(h, req.stream?.fileIdx) { MobileData.saving } } }
        recoveryWatch = lifecycleScope.launch {
            var blind = 0
            while (isActive) {
                delay(1_000)
                val p = player ?: continue
                if (error.value != null || recovery.waiting) continue
                if (brokenOff()) continue
                // It plays, you're looking, and nothing's to be seen.
                val picture = p.videoFormat
                blind = if (!pictured && picture != null && isPlaying.value && visible) blind + 1 else 0
                if (blind >= BLIND_S) { blind = 0; noPicture(picture) }
                val buffering = isBuffering.value
                val swarm = if (hash != null && buffering) app.kinostash.android.player.TorrentSwarm.stats(hash) else null
                // (While the server was asked, the film may have gone on: then there's nothing more to say.)
                val waits = isBuffering.value
                if (swarm != null && waits) status.value = app.kinostash.android.player.StallWatch.status(swarm.peers, swarm.speed, stalled = swarm.speed < app.kinostash.android.player.StallWatch.SLOW && swarm.peers > 0)
                val action = recovery.tick(
                    app.kinostash.android.player.PlaybackRecovery.Sample(
                        wantsPlay = p.playWhenReady, buffering = buffering && waits, started = sourceStarted,
                        positionMs = p.currentPosition, swarm = swarm,
                    ),
                )
                stallSuggestion.value = recovery.offer
                if (copyChange.hasBeside && !sourceStarted) status.value = app.kinostash.android.player.PlaybackRecovery.ALONGSIDE_NOTE
                else if (status.value == app.kinostash.android.player.PlaybackRecovery.ALONGSIDE_NOTE) status.value = null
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
                if (goesOn()) return
                status.value = action.message
                val hash = req.stream?.infoHash
                val uri = currentUri
                if (action.restartSwarm && hash != null && uri != null) {
                    val pos = player?.currentPosition ?: 0
                    if (app.kinostash.android.player.TorrentSwarm.reconnect(hash, req.stream?.trackers.orEmpty())) load(uri, pos)
                } else retry(byHand = false)
            }
            is app.kinostash.android.player.PlaybackRecovery.Action.Offline -> {
                val here = starts
                // (Nobody's waiting for it while you're in another app.)
                while (!visible || !recovery.reachable()) {
                    if (starts != here) return // another copy plays now
                    if (goesOn()) return recovery.backOnline()
                    status.value = app.kinostash.android.player.PlaybackRecovery.OFFLINE_NOTE
                    isBuffering.value = true
                    delay(2_000)
                }
                if (starts != here) return // you've gone on to something else meanwhile
                recovery.backOnline()
                act(app.kinostash.android.player.PlaybackRecovery.Action.Reconnect(action.restartSwarm, app.kinostash.android.player.PlaybackRecovery.BACK_NOTE), otherwise)
            }
            is app.kinostash.android.player.PlaybackRecovery.Action.Switch -> {
                val before = req.stream?.infoHash
                switchSource(action.stream, byHand = false)
                Core.platform.toast(app.kinostash.android.player.SourceFallback.switchedNote(action.stream, action.reason))
                if (before != null) TorrentSwarm.forget(before, action.stream.infoHash) // (should others turn up now, they'd only slow this one down)
            }
            is app.kinostash.android.player.PlaybackRecovery.Action.Alongside -> copyChange.alongside(action.stream, action.own) { how -> if (!isFinishing) act(recovery.besideDone(action.stream, how, sourceStarted)) {} }
            is app.kinostash.android.player.PlaybackRecovery.Action.Alone -> { copyChange.endAlongside(); action.stream.infoHash?.let { TorrentSwarm.forget(it, req.stream?.infoHash) } }
            is app.kinostash.android.player.PlaybackRecovery.Action.NoneLeft -> when (action.reason) {
                app.kinostash.android.player.SourceFallback.Reason.FAILED_TO_START, app.kinostash.android.player.SourceFallback.Reason.NOT_HERE,
                app.kinostash.android.player.SourceFallback.Reason.FAILED_MIDWAY -> { status.value = null; otherwise() }
                else -> app.kinostash.android.player.PlaybackRecovery.noneLeftNote(action.reason)?.let { if (!goesOn()) status.value = it }
            }
        }
    }

    /** It plays, or could: whatever it waited for has come in by itself while something was being done about it. */
    private fun goesOn() = sourceStarted && error.value == null && player?.playbackState == Player.STATE_READY

    /** This device can't show what's in this copy ([format]): on to one in another format, and none like it for the next episode. */
    private fun noPicture(format: Format?, cause: Throwable? = null) {
        if (notHere) return
        // The device only thought it could: from here on the app decodes it itself.
        if (app.kinostash.android.player.own.OwnPicture.can(format) && format?.let(Decoders::look)?.let(app.kinostash.android.data.DeviceFormats::deviceFails) == true) {
            player?.run { stop(); prepare() }
            return
        }
        notHere = true
        app.kinostash.android.data.DeviceFormats.notHere(req.stream.takeIf { online }, format?.let(Decoders::look))
        lifecycleScope.launch {
            act(recovery.onFormat()) { player?.stop(); showProblem("DECODING_FORMAT_UNSUPPORTED", null, cause) }
        }
    }

    /** Small pictures of the film, for the seek bar. (From the network only while the film itself has something in hand, and not when that's paid for by the gigabyte.) */
    val glances: Glances by lazy {
        val own = app.kinostash.android.player.own.Native.knows(app.kinostash.android.player.own.Native.H264)
        Glances(lifecycleScope, mayFetch = {
            !MobileData.saving && !copyChange.hasBeside && (!isPlaying.value || bufferedMs.longValue - positionMs.longValue > 8_000 || bufferedMs.longValue >= durationMs.longValue - 1_000)
        }, decoder = if (own) Glances.Decoder.Own else app.kinostash.android.player.own.SystemGlance(applicationContext)) { points, w, h ->
            android.graphics.Bitmap.createBitmap(points, w, h, android.graphics.Bitmap.Config.RGB_565).asImageBitmap()
        }
    }

    /** The app decodes the picture itself, and this device is too slow for that: on to a copy that's easier. (With none there it goes on as well as it can.) */
    private fun tooSlow() {
        if (notHere) return
        notHere = true
        app.kinostash.android.data.DeviceFormats.tooSlow(player?.videoFormat?.let(Decoders::look))
        lifecycleScope.launch { act(recovery.onFormat()) { } }
    }

    // --- Damaged places -----------------------------------------------------------------------------

    /** What's in this copy is known: it's a film, whatever is wrong with it further on. */
    private var known = false
    /** The download that's played from its file. */
    internal var fromDownload by mutableStateOf<String?>(null)
        private set
    /** What was known about damage in it when it was opened. */
    private var openedAs = 0
    private val damage = OverDamage()
    private var damageSaid = -1
    /** That it's repaired has been waited for already: once is enough. */
    private var awaited = false

    /** The film stops at a place that can't be read: it goes on behind that. False: it's something else, or there's no way past it. */
    private fun overDamage(e: PlaybackException): Boolean {
        val uri = currentUri ?: return false
        val cannotBeRead = when (e.errorCode) {
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> known
            // (What's found there made no sense at all, or it breaks off.)
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> known && generateSequence<Throwable>(e) { it.cause }.any { it is androidx.media3.exoplayer.upstream.Loader.UnexpectedLoaderException || it is java.io.EOFException && !online }
            // (The device's decoder can't be brought to go on after something like that.)
            PlaybackException.ERROR_CODE_DECODING_FAILED -> pictured
            else -> false
        }
        if (!cannotBeRead || live.value) return false
        val to = damage.next(where(), again = online && req.stream?.infoHash != null, most = if (online) 4 else 60) ?: return false
        foundDamage()
        startResume = to
        status.value = OverDamage.NOTE
        load(uri, to)
        return true
    }

    /** Something in this film can't be read, and is left out. A download is put right in the background, if there's something to go by. */
    private fun foundDamage() {
        if (streams && req.stream?.infoHash != null) Reserve.forget(this)
        if (damageSaid == starts) return
        damageSaid = starts
        val d = fromDownload?.let(OfflineDownloads.store::get)
        d?.let { OfflineDownloads.foundDamage(it.id) }
        Core.platform.toast(OfflineDownloads.damageNote(d), long = true)
    }

    /** When it last had to wait for the film (for the log: what somebody means by "it keeps loading"). */
    private var waitsSince = 0L
    private fun noteWaits(state: Int) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (state == Player.STATE_BUFFERING) { if (waitsSince == 0L) waitsSince = now }
        else if (waitsSince > 0) { if (state == Player.STATE_READY) android.util.Log.i("KinostashPlayer", "goes on at ${player?.currentPosition} after ${now - waitsSince} ms"); waitsSince = 0 }
    }

    /** Nothing behind this moment of the film can be read; null: that isn't so, or not known. */
    private var readsTo: Long? = null

    /**
     * The film is there, and long before its end: its clock would run on without a picture and without sound. So it's another copy's turn, or
     * this one is put right first.
     */
    private fun brokenOff(): Boolean {
        val p = player ?: return false
        val to = readsTo ?: return false
        if (!p.isPlaying || p.currentPosition < to || !OverDamage.breaksOff(to, p.length)) return false
        readsTo = null
        p.stop(); p.seekTo(to)
        saveProgress(force = true)
        lifecycleScope.launch { act(recovery.onError(started = true, network = false)) { showProblem("ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE", null, null) } }
        return true
    }

    /** A download that can't even begin, as it's damaged at its beginning, or breaks off: it's put right first, and goes on by itself then. Null: it's something else, or there's nothing to be done about it. */
    private fun beingRepaired(code: String): app.kinostash.android.data.PlaybackProblem? {
        val id = fromDownload?.takeIf { !awaited && ("PARSING" in code || "OUT_OF_RANGE" in code) } ?: return null
        val said = OfflineDownloads.repairFirst(id, openedAs, code) ?: return null
        awaited = true
        val here = starts
        lifecycleScope.launch {
            OfflineDownloads.untilRepaired(id)
            if (starts == here && error.value != null) retry(byHand = false)
        }
        return said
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
        lifecycleScope.launch { chooseSubtitle() }
        lifecycleScope.launch {
            delay(4_000)
            if (error.value == null && status.value?.startsWith("This file") == true) status.value = null
        }
    }

    // --- Actions used by the UI ------------------------------------------------------------

    /** Play now. While another app has the sound for a moment, this carries on without waiting for it. */
    fun play() {
        if (error.value != null) return retry()
        wantsPlay.value = true
        stayAwake(LOADING_AWAKE_MS)
        if (visible) sound.take(asked = true)
        applyPlay()
    }

    fun pause() {
        wantsPlay.value = false
        stayAwake()
        applyPlay()
    }

    fun togglePlay() { if (wantsPlay.value && !held.value && error.value == null) pause() else play() }

    /** Play when you want it to, no other app needs the sound, and you're here to watch. */
    private fun applyPlay() {
        val go = wantsPlay.value && !held.value && visible && !isFinishing
        player?.let { if (it.playWhenReady != go) it.playWhenReady = go }
        tellButtons()
    }

    private fun tellButtons() {
        val p = player ?: return
        buttons?.update(wantsPlay.value && !held.value, p.isPlaying, p.currentPosition, durationMs.longValue, p.playbackParameters.speed)
    }

    /** Silence at once when you leave, not when the next screen has covered this one. */
    override fun finish() {
        super.finish()
        applyPlay()
    }

    private fun makeWay() = makeWay.update(online && !Unfinished.isHere(this), wantsPlay.value || handedOver, visible || handedOver)

    /** The screen stays on this long from now: while a film plays or loads, and for a while after; then the device's own timeout applies. */
    private fun stayAwake(ms: Long = if (party.value != null) PARTY_AWAKE_MS else PAUSED_AWAKE_MS) { awakeUntil = SystemClock.elapsedRealtime() + ms }

    private fun keepScreenOn() {
        val on = SystemClock.elapsedRealtime() < awakeUntil
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (on == (window.attributes.flags and flag != 0)) return
        if (on) window.addFlags(flag) else window.clearFlags(flag)
    }

    /** "Next" on headphones (often two quick presses): the next episode when it's offered, past the intro or credits, else a jump forward. */
    fun pressedNext() {
        app.kinostash.android.player.pressedNext(upNext, skip.value, positionMs.longValue, durationMs.longValue, ::seekTo, ::pressedForward)
    }
    fun pressedForward() = seekBy(settings.seekStepSec * 1000L)
    fun pressedBack() = seekBy(-settings.seekStepSec * 1000L)

    fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val dur = p.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        seekTo((p.currentPosition + deltaMs).coerceIn(0, dur))
    }

    /** You jump there (and in a watch party everyone with you). */
    fun seekTo(ms: Long) {
        val to = ms.coerceAtLeast(0)
        player?.seekTo(to)
        positionMs.longValue = to // (at once: the bar mustn't go back to where it was until it's asked again)
        party.value?.jumped(to)
    }

    fun startOver() { seekTo(0); resumedFrom.longValue = 0 }

    fun setSpeed(v: Float) {
        if (party.value != null) { if (v != 1f) Core.platform.toast("In a watch party everyone watches at normal speed"); return }
        speed.floatValue = v; player?.setPlaybackSpeed(v); TrackMemory.rememberSpeed(req.metaId, v)
    }

    // --- Watch party -------------------------------------------------------------------------

    val party = mutableStateOf<app.kinostash.android.groups.PartySession?>(null)

    private val partyPlayer = object : app.kinostash.android.groups.PartyPlayer {
        override fun positionMs() = where()
        override fun isPlaying() = wantsPlay.value
        // (A call counts as loading: the others wait a moment, and this player catches up afterwards. A film that can't be played doesn't.)
        override fun isBuffering() = error.value == null && (held.value || !sourceStarted || player?.playbackState == Player.STATE_BUFFERING)
        override fun isLoaded() = sourceStarted && error.value == null
        override fun isOver() = player?.playbackState == Player.STATE_ENDED
        override fun isAway() = !visible
        override fun isLive() = live.value
        override fun play() { wantsPlay.value = true; if (visible) sound.take(asked = false); applyPlay() }
        override fun pause() { this@PlayerActivity.pause() }
        // (A live channel is where it is: everyone's counts from another moment.)
        override fun seekTo(ms: Long) { if (live.value) return; skip.value?.appSeek(); player?.seekTo(ms.coerceAtLeast(0)) }
        override fun setRate(rate: Float) { player?.setPlaybackSpeed(if (live.value) 1f else rate) }
    }

    private fun attachParty(ref: app.kinostash.android.groups.PartyRef) {
        party.value?.stop()
        if (speed.floatValue != 1f) { speed.floatValue = 1f; player?.setPlaybackSpeed(1f) }
        party.value = app.kinostash.android.groups.PartySession(
            ref, partyPlayer, lifecycleScope, // (Not when you're going to sleep after this episode.)
            onNext = { if (!SleepTimer.stopsAfterEpisode) { app.kinostash.android.groups.WatchParties.join(ref.groupId); finish() } },
        ).also { it.start() }
    }

    private fun leaveParty() { party.value?.stop(); party.value = null }

    /** Turn what's playing into a watch party in [groupId] (you host it). */
    fun startParty(groupId: String) {
        if (player == null) return
        val ref = app.kinostash.android.groups.WatchParties.start(groupId, req, where(), wantsPlay.value, lobby = true)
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
        // Two of the same name (the second is often for the hard of hearing) can be told apart.
        SubtitleChoices.numbered(list.map { it.label }).forEachIndexed { i, name -> if (name != list[i].label) list[i] = list[i].copy(label = name) }
        if (type == C.TRACK_TYPE_TEXT) subtitles.names(addonTracks.map { it.sub }).forEachIndexed { i, name ->
            val t = addonTracks[i]
            list += TrackOption(name, null, ADDON_INDEX + i, t === shownAddon, t.sub)
        }
        return list
    }

    fun selectTrack(type: Int, option: TrackOption?) {
        val p = player ?: return
        val addon = option?.addon?.let { s -> addonTracks.firstOrNull { it.sub == s } ?: return }
        if (type == C.TRACK_TYPE_TEXT) { ownSubtitleChosen = option?.group != null; pickedForYou = null; showAddon(addon) }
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

    /** Change the subtitle delay. Whatever subtitle is on follows it at once; nothing is loaded again for it. */
    fun changeSubtitleDelay(deltaMs: Int) {
        subtitleDelayMs.intValue += deltaMs
        val d = subtitleDelayMs.intValue
        styled.laterMs = d
        val note = if (d == 0) "Subtitles back on time" else "Subtitles %.2f s %s".format(kotlin.math.abs(d) / 1000.0, if (d > 0) "later" else "earlier")
        android.widget.Toast.makeText(this, note, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Where the film is, also while a copy is still loading. */
    private fun where(): Long = if (sourceStarted) player?.currentPosition ?: 0 else startResume

    /** Another copy getting ready while this one plays on. */
    val copyChange = CopyChange(lifecycleScope, object : CopyChange.Film {
        // (Asked from other threads, which the player itself doesn't take.)
        override val positionMs get() = this@PlayerActivity.positionMs.longValue
        override val durationMs get() = this@PlayerActivity.durationMs.longValue
        override val playing get() = wantsPlay.value
        override val shows get() = firstFrame.value && sourceStarted && error.value == null && !live.value
        override val waiting get() = isBuffering.value
        override suspend fun address(stream: StreamItem) = torrentAddress(stream)
        override fun change(stream: StreamItem, byHand: Boolean) { if (!isFinishing) switchSource(stream, byHand) }
        override fun stay(stream: StreamItem, why: CopyChange.Why) {
            TrackMemory.rememberQuality(req.metaId, req.source?.videoQuality)
            Core.platform.toast(CopyChange.staying(stream, req.source, why), long = true)
        }
        override suspend fun drop(hash: String) = TorrentSwarm.forget(hash, req.stream?.infoHash)
    })

    /** The copy you picked last ([StreamItem.key]). */
    private var picked: String? = null

    /** Another copy, picked from the list, by its quality or by itself: the show goes on in that quality. This one plays on until it's ready. */
    fun pickSource(stream: StreamItem) {
        picked = stream.key
        TrackMemory.rememberQuality(req.metaId, stream.videoQuality)
        if (stream.key == req.source?.key && error.value == null) copyChange.cancel() else copyChange.to(stream)
    }

    /**
     * Switch to another stream and continue from the same moment. One you pick yourself plays, also when
     * the film was paused (in a watch party, everyone's play or pause stands).
     */
    fun switchSource(stream: StreamItem, byHand: Boolean = true) {
        copyChange.cancel(stream)
        recoveryWatch?.cancel()
        val pos = where()
        saveProgress(force = true)
        if (byHand && party.value == null) { wantsPlay.value = true; stayAwake(LOADING_AWAKE_MS) }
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
        subtitles.copyIs(req)
        source.value = stream
        notePlayed(req, stream, byHand || stream.key == picked)
        // (One you picked in another language is to be heard in that.)
        Sound.tracks(req.metaId).let { l -> if (l.isNotEmpty()) player?.let { p -> p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setPreferredAudioLanguages(*l.toTypedArray()).build() } }
        player?.let { p -> p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setSelectUndeterminedTextLanguage(NothingToRead.mayBeYours(req)).build() }
        isBuffering.value = true
        status.value = "Switching source…"
        lifecycleScope.launch { start(resumeAt = pos) }
    }

    /** Say what went wrong in plain words, and note it in the problem log (Settings → About). */
    private fun showProblem(code: String, httpStatus: Int?, cause: Throwable?) {
        val local = currentUri?.scheme == "file"
        val p = beingRepaired(code) ?: app.kinostash.android.data.PlaybackProblem.explain(code, httpStatus, torrent = req.stream?.infoHash != null && !local, local = local)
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
    fun retry(byHand: Boolean = true) {
        val pos = where()
        error.value = null; problem.value = null
        if (byHand && party.value == null) { wantsPlay.value = true; stayAwake(LOADING_AWAKE_MS) }
        lifecycleScope.launch { start(resumeAt = pos.takeIf { it > 0 }) }
    }

    fun openExternally() {
        val uri = currentUri ?: return
        val choice = settings.player.takeIf { it != PlayerChoice.BUILT_IN } ?: PlayerChoice.ASK
        pause()
        handedOver = ExternalPlayer.open(this, uri, req.title, player?.currentPosition ?: 0, choice)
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
        val b = v.coerceIn(0.01f, 1f)
        window.attributes = window.attributes.apply { screenBrightness = b }
        lastBrightness = b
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
        val dur = p.length.takeIf { it > 0 } ?: return
        val pos = p.currentPosition
        Core.history.update(
            WatchEntry(req.videoId, req.metaId, req.metaType, req.metaName, req.poster, req.label, pos, dur, System.currentTimeMillis()),
            force = force,
        )
        req.downloadId?.let { OfflineDownloads.savePosition(it, if (dur - pos < 60_000) 0 else pos) }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        buttons?.on(true)
        if (!::req.isInitialized) return
        // It was still loading, or a call covered it: it plays now, unless you left it a long time ago.
        // (In a watch party it does what the others do.)
        if (party.value == null && leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > 10 * 60_000L) wantsPlay.value = false
        if (wantsPlay.value) stayAwake(LOADING_AWAKE_MS) else stayAwake()
        if (wantsPlay.value && player?.playbackState != Player.STATE_IDLE) sound.take(asked = false)
        applyPlay()
    }

    override fun onResume() { super.onResume(); handedOver = false }

    override fun onStop() {
        super.onStop()
        saveProgress(force = true)
        OfflineDownloads.store.flush(force = true)
        visible = false
        styled.away()
        leftAt = SystemClock.elapsedRealtime()
        // Paused when you come back; one that was still loading, or on hold for the call that's
        // covering it now, starts then.
        if (sourceStarted && !held.value && !isChangingConfigurations) wantsPlay.value = false
        applyPlay()
        makeWay()
        if (!held.value) sound.letGo()
        buttons?.on(false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::req.isInitialized) return
        outState.putString(SAVED_REQUEST, req.toJson().toString())
        outState.putLong(SAVED_POSITION, where())
        outState.putBoolean(SAVED_PLAYING, wantsPlay.value)
        outState.putLong(SAVED_LEFT, leftAt)
    }

    override fun onDestroy() {
        lastOpenAt = SystemClock.elapsedRealtime()
        sound.letGo()
        buttons?.release()
        if (app.kinostash.android.cast.HomeTvs.on.value != null) app.kinostash.android.cast.CastService.claimButtons()
        party.value?.stop()
        // Clean up watched downloads (this one included, if you just finished it).
        saveProgress(force = true)
        app.kinostash.android.downloads.AutoClean.run(excludeVideoId = if (isFinishing) null else req.videoId)
        player?.release()
        player = null
        styled.release()
        makeWay.end()
        OfflineDownloads.setWatching(this, null)
        Unfinished.watch(this, null)
        Reserve.leave(this)
        super.onDestroy()
    }

    companion object {
        /** Playing this long without a picture: there won't be one. */
        private const val BLIND_S = 8
        /** Where addon subtitles' numbers start in the track list (the file's own have theirs below). */
        private const val ADDON_INDEX = 1_000

        private const val SAVED_REQUEST = "request"
        private const val SAVED_POSITION = "position"
        private const val SAVED_PLAYING = "playing"
        private const val SAVED_LEFT = "left"

        /** How long the screen stays on: after pausing, in a watch party (someone will play it again), and while a film loads. */
        private const val PAUSED_AWAKE_MS = 5 * 60_000L
        private const val PARTY_AWAKE_MS = 30 * 60_000L
        private const val LOADING_AWAKE_MS = 15 * 60_000L
        private const val COMPARE_MS = 5_000L

        /** The brightness last set in the player, and when a player was last open: the next episode keeps it. */
        private var lastBrightness: Float? = null
        private var lastOpenAt = -60_000L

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
            val gone = if (d.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED) OfflineDownloads.missing(d) else "This hasn't finished downloading yet."
            if (gone == null) return start(
                ctx,
                PlayRequest(
                    stream = null, title = d.title, metaType = d.metaType ?: "movie", metaId = d.metaId ?: d.id,
                    videoId = d.videoId ?: d.id, metaName = d.showName ?: d.title, poster = d.poster,
                    label = d.episodeTitle, filePath = d.filePath, downloadId = d.id,
                ),
            )
            // Still downloading: what's there of it is played, and the rest comes in meanwhile (see [Unfinished]). Or its card
            // is out: then it's streamed from the very source it's from. Both need internet, unless there's enough of it.
            if (!isOnline(ctx) && !Unfinished.hasSome(d, app.kinostash.android.player.ResumePoint.share(d))) {
                android.widget.Toast.makeText(ctx, "$gone Connect to the internet to watch it now.", android.widget.Toast.LENGTH_LONG).show()
                return
            }
            if (d.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED) Core.platform.toast("$gone Streaming it instead.", long = true)
            start(
                ctx,
                PlayRequest(
                    stream = d.source, title = d.title, metaType = d.metaType ?: "movie", metaId = d.metaId ?: d.id,
                    videoId = d.videoId ?: d.id, metaName = d.showName ?: d.title, poster = d.poster,
                    label = d.episodeTitle, downloadId = d.id,
                ),
            )
        }

        /** "eng"/"en" -> "English" (subtitle addons mostly use 3-letter codes). */
        fun languageName(code: String): String = languageDisplayName(code)
    }
}
