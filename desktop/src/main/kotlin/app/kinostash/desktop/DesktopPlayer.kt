package app.kinostash.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import app.kinostash.android.Core
import app.kinostash.android.data.PlayerChoice
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.OfflineSubtitles
import app.kinostash.android.downloads.formatBytes
import app.kinostash.android.player.Cue
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.player.SubtitleParser
import app.kinostash.android.player.SubtitleFiles
import app.kinostash.android.player.languageDisplayName
import app.kinostash.android.server.ServerUrls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.nio.ByteBuffer

/** A subtitle or audio track the user can pick. [addon] = a subtitle file we draw ourselves. */
data class Track(val id: Int, val label: String, val selected: Boolean, val addon: SubtitleItem? = null)

/** Opens videos in a player window. One video plays at a time. */
object DesktopPlayer : PlayerLauncher {
    val session = mutableStateOf<PlayerSession?>(null)

    /** libVLC: bundled with the installer, or a VLC installed on the system. */
    private val vlcAvailable: Boolean by lazy {
        val bundled = System.getProperty("compose.application.resources.dir")?.let { File(it, "vlc") }?.takeIf { File(it, "libvlc.dll").exists() || File(it, "libvlc.so").exists() }
        if (bundled != null) runCatching {
            com.sun.jna.NativeLibrary.addSearchPath(uk.co.caprica.vlcj.binding.support.runtime.RuntimeUtil.getLibVlcLibraryName(), bundled.absolutePath)
            com.sun.jna.NativeLibrary.addSearchPath(uk.co.caprica.vlcj.binding.support.runtime.RuntimeUtil.getLibVlcCoreLibraryName(), bundled.absolutePath)
            uk.co.caprica.vlcj.binding.lib.LibVlc.libvlc_get_version()
            return@lazy true
        }
        runCatching { NativeDiscovery().discover() }.getOrDefault(false)
    }

    override fun play(req: PlayRequest) {
        Core.lastStreams.record(req.videoId, req.stream)
        if (Core.settings.player != PlayerChoice.BUILT_IN) {
            Core.appScope.launch { openExternally(req, app.kinostash.android.player.ResumePoint.of(req.videoId, req.downloadId, Core.settings.autoResume)) }
            return
        }
        // Peers are found while the player window and video engine load, not after.
        if (req.filePath == null) Core.warmUp(req.stream)
        session.value?.close()
        session.value = PlayerSession(req)
    }

    override fun playDownload(d: DownloadItem) {
        if (d.status == DownloadStatus.COMPLETED) return play(
            PlayRequest(
                stream = null, title = d.title, metaType = d.metaType ?: "movie", metaId = d.metaId ?: d.id,
                videoId = d.videoId ?: d.id, metaName = d.showName ?: d.title, poster = d.poster,
                label = d.episodeTitle, filePath = d.filePath, downloadId = d.id,
            ),
        )
        // Still downloading: stream it from the very source being downloaded (needs internet).
        if (!Core.platform.isOnline()) {
            Core.platform.toast("This hasn't finished downloading yet. Connect to the internet to watch it now.", long = true)
            return
        }
        play(
            PlayRequest(
                stream = StreamItem("Download", d.subtitle, "", d.infoHash, d.fileIdx, if (d.infoHash == null) d.sourceUrl else null, d.trackers, d.filename),
                title = d.title, metaType = d.metaType ?: "movie", metaId = d.metaId ?: d.id, videoId = d.videoId ?: d.id,
                metaName = d.showName ?: d.title, poster = d.poster, label = d.episodeTitle, downloadId = d.id,
            ),
        )
    }

    /** VLC (or the system's default player) outside Kinostash. */
    private suspend fun openExternally(req: PlayRequest, positionMs: Long = 0) {
        val url = resolveUrl(req) ?: return
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val vlc = if (isWindows) listOf(
            "${System.getenv("ProgramFiles")}\\VideoLAN\\VLC\\vlc.exe", "${System.getenv("ProgramFiles(x86)")}\\VideoLAN\\VLC\\vlc.exe",
        ).firstOrNull { File(it).exists() } else listOf("/usr/bin/vlc", "/snap/bin/vlc", "/usr/local/bin/vlc").firstOrNull { File(it).exists() }
        if (vlc != null) {
            ProcessBuilder(listOf(vlc, "--start-time=${positionMs / 1000}", "--meta-title=${req.title}", url)).start()
            if (!vlcAvailable && Core.settings.player == PlayerChoice.BUILT_IN) Core.platform.toast("Playing in VLC")
        } else {
            Core.platform.toast("No video player found. Install VLC (videolan.org) to play videos.", long = true)
            Core.platform.openUrl("https://www.videolan.org/vlc/")
        }
    }

    /** Local file, streaming-server URL (torrents; starts the server) or direct link. */
    internal suspend fun resolveUrl(req: PlayRequest): String? {
        val s = req.stream
        req.filePath?.let(::File)?.takeIf { it.exists() }?.let { return it.absolutePath }
        s?.let { OfflineDownloads.completedFileFor(it) }?.let { return it.absolutePath }
        return when {
            s?.infoHash != null -> {
                runCatching { Core.server.ensureRunning() }.onFailure {
                    Core.platform.toast("Streaming server failed: ${it.message}", long = true); return null
                }
                ServerUrls.torrentUrl(s.infoHash, s.fileIdx, s.trackers)
            }
            s?.url != null -> s.url
            else -> null
        }
    }

    fun closeAll() { fullscreen.value = false; session.value?.close(); session.value = null }

    fun playExternally(req: PlayRequest) { Core.appScope.launch { openExternally(req) } }

    /** The bitmap's own pixel memory as a buffer, or null if its rows aren't tightly packed. */
    fun pixelMemory(b: Bitmap, w: Int, h: Int): ByteBuffer? = runCatching {
        val pm = b.peekPixels()!!
        check(pm.rowBytes == w * 4)
        com.sun.jna.Pointer(pm.addr).getByteBuffer(0, w.toLong() * h * 4)
    }.getOrNull()

    /** [w]×[h] shrunk (keeping its shape) to fit the largest screen; never enlarged. */
    fun frameSize(w: Int, h: Int): Pair<Int, Int> {
        val screens = runCatching {
            // Display modes are in physical pixels, whatever the scaling setting.
            java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { d -> d.displayMode.width to d.displayMode.height }
        }.getOrNull().orEmpty()
        val sw = screens.maxOfOrNull { it.first } ?: return w to h
        val sh = screens.maxOfOrNull { it.second } ?: return w to h
        val k = minOf(1.0, sw.toDouble() / w, sh.toDouble() / h)
        // Even sizes: some converters want them.
        return ((w * k).toInt() and 1.inv()).coerceAtLeast(2) to ((h * k).toInt() and 1.inv()).coerceAtLeast(2)
    }

    internal fun createFactory(): MediaPlayerFactory? {
        if (!vlcAvailable) return null
        val st = Core.settings
        // Style for subtitles built into the video file (addon subtitles are drawn by Kinostash itself).
        fun rgb(argb: Int) = (argb and 0xFFFFFF).toString()
        return MediaPlayerFactory(
            "--no-video-title-show", "--quiet",
            // Decode on the graphics card when it can (smooth 4K/HEVC), and start sooner: VLC's
            // default waits for a full second of network data, and the streaming server is local.
            "--avcodec-hw=any", "--network-caching=1000", "--file-caching=600",
            "--freetype-rel-fontsize=${(16 * 100 / st.subtitleSizePercent.coerceIn(50, 250)).coerceIn(6, 32)}",
            "--freetype-color=${rgb(st.subtitleTextColor)}",
            "--freetype-background-opacity=${(st.subtitleBackgroundColor ushr 24) and 0xFF}",
            "--freetype-background-color=${rgb(st.subtitleBackgroundColor)}",
            "--freetype-outline-thickness=${if (st.subtitleOutline) 4 else 0}",
            "--sub-margin=${st.subtitlePositionPercent * 6}",
        )
    }

    /** Fullscreen playback happens in its own borderless window (see [FullscreenPlayerWindow]). */
    val fullscreen = mutableStateOf(false)
    /** The main app window (to put fullscreen on the same monitor). */
    var mainWindow: java.awt.Window? = null

    private fun closeSession(s: PlayerSession) { fullscreen.value = false; s.close(); if (session.value === s) session.value = null }

    /** The player, inside the main window, over everything else. */
    @Composable
    fun Overlay() {
        val s = session.value ?: return
        PlayerOverlay(s) { closeSession(s) }
    }

    /** The fullscreen player window, when fullscreen is on. Call from the application scope. */
    @Composable
    fun FullscreenWindow() {
        val s = session.value ?: return
        if (fullscreen.value) FullscreenPlayerWindow(s) { closeSession(s) }
    }
}

/** Playing, but the picture hasn't moved for this long: treated as buffering (see watchPlayback). */
private const val FROZEN_MS = 3_000L

/** One playing video: libVLC decodes into a frame buffer that the Compose UI draws. */
class PlayerSession(initial: PlayRequest) {
    var req = initial
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // The VLC engine is loaded in the background (it can take a moment), so the player shows at once.
    private var factory: MediaPlayerFactory? = null
    @Volatile var mp: EmbeddedMediaPlayer? = null
        private set

    // UI state
    val frame = mutableStateOf<ImageBitmap?>(null)
    val frameVersion = mutableIntStateOf(0)
    val title = mutableStateOf(initial.title)
    val status = mutableStateOf<String?>("Loading…")
    val error = mutableStateOf<String?>(null)
    val problem = mutableStateOf<app.kinostash.android.data.PlaybackProblem?>(null)
    val isPlaying = mutableStateOf(false)
    val isBuffering = mutableStateOf(true)
    val positionMs = mutableLongStateOf(0)
    val durationMs = mutableLongStateOf(0)
    val skip = mutableStateOf<app.kinostash.android.player.SkipSession?>(null)
    val volume = mutableIntStateOf(100)
    val speed = mutableFloatStateOf(1f)
    val resumedFrom = mutableLongStateOf(0)
    val subtitleDelayMs = mutableIntStateOf(0)
    val tracksVersion = mutableIntStateOf(0)
    val subStyleVersion = mutableIntStateOf(0)
    val availableSubs = mutableStateOf<List<SubtitleItem>>(emptyList())
    val loadingSubs = mutableStateOf(false)
    /** Subtitle lines currently shown from an addon/offline subtitle file. */
    val cues = mutableStateOf<List<Cue>>(emptyList())

    private var online = false
    private var currentUrl: String? = null
    /** Reconnects or swaps a copy that fails, won't start, stalls or keeps buffering (Settings → Player). */
    private val recovery = app.kinostash.android.player.PlaybackRecovery(
        streams = { wait -> Core.addons.streamsSoon(req.metaType, req.videoId, wait).items },
        autoSwitch = { Core.settings.autoSwitchSource },
        pref = { Core.settings.quality },
        looking = { reason -> status.value = app.kinostash.android.player.PlaybackRecovery.lookingNote(reason); isBuffering.value = true },
    )
    /** This copy has started playing (reset for each source). */
    @Volatile private var sourceStarted = false
    private var startResume = 0L
    /** Watches this copy each second and rescues it when it stalls. */
    private var recoveryWatch: Job? = null
    /** The addon subtitles loaded for this video, and their lines (we draw those ourselves). */
    private val attached = java.util.concurrent.CopyOnWriteArrayList<SubtitleItem>()
    private val attachedCues = java.util.concurrent.ConcurrentHashMap<SubtitleItem, List<Cue>>()
    /** The one on screen (null: subtitles are off, or one of the file's own is chosen). */
    @Volatile private var activeAddon: SubtitleItem? = null
    @Volatile private var activeCues: List<Cue> = emptyList()
    /** One of the file's own subtitles was picked by hand: it stays. */
    @Volatile private var ownSubtitleChosen = false
    /** Ones that couldn't be read (tried again only after all the others). */
    private val failedSubs = java.util.concurrent.ConcurrentHashMap.newKeySet<SubtitleItem>()

    // Frame buffer (BGRA) shared with the UI.
    // Three frame buffers in rotation: VLC writes the next frame into one the screen isn't drawing.
    /** libVLC couldn't be loaded, so this window can only offer to open the video elsewhere. */
    val engineMissing = mutableStateOf(false)
    /** Frame bitmaps (three, so the screen can draw one while the next is filled) and their pixel memory. */
    private class FrameBuffer(val bitmap: Bitmap, val image: ImageBitmap, val pixels: ByteBuffer?)
    @Volatile private var buffers: List<FrameBuffer> = emptyList()
    private var current = 0
    /** Set by the screen while it draws a frame, so that buffer is never overwritten mid-draw. */
    @Volatile var drawing: ImageBitmap? = null
    private var pixels: ByteArray = ByteArray(0)

    private fun setupEngine() {
        factory = DesktopPlayer.createFactory()
        mp = factory?.mediaPlayers()?.newEmbeddedMediaPlayer()
        mp?.videoSurface()?.set(
            factory!!.videoSurfaces().newVideoSurface(
                object : BufferFormatCallback {
                    override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
                        // Never bigger than the screen: VLC scales while converting colours anyway, and a
                        // 4K frame on a 1080p screen is four times the memory to copy and upload per frame.
                        val (w, h) = DesktopPlayer.frameSize(sourceWidth, sourceHeight)
                        val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
                        // Old buffers are left to the garbage collector: the screen may still be drawing one.
                        buffers = List(3) {
                            val b = Bitmap().apply { allocPixels(info) }
                            // Write VLC's frame straight into the bitmap's memory (one native copy). If the
                            // rows are padded, fall back to copying through a byte array.
                            val direct = DesktopPlayer.pixelMemory(b, w, h)
                            FrameBuffer(b, b.asComposeImageBitmap(), direct)
                        }
                        if (buffers.any { it.pixels == null }) pixels = ByteArray(w * h * 4)
                        return RV32BufferFormat(w, h)
                    }
                    override fun allocatedBuffers(buffers: Array<out ByteBuffer>) {}
                },
                object : RenderCallback {
                    override fun display(mediaPlayer: MediaPlayer, nativeBuffers: Array<out ByteBuffer>, bufferFormat: BufferFormat) {
                        val bufs = buffers
                        if (bufs.isEmpty()) return
                        val busy = drawing
                        val next = (1..bufs.size).map { (current + it) % bufs.size }.first { i -> i != current && bufs[i].image !== busy }
                        val fb = bufs[next]
                        val src = nativeBuffers[0]
                        src.rewind()
                        val dst = fb.pixels
                        if (dst != null) {
                            dst.clear()
                            if (src.remaining() > dst.remaining()) src.limit(src.position() + dst.remaining())
                            dst.put(src)
                            fb.bitmap.notifyPixelsChanged()
                        } else {
                            src.get(pixels, 0, minOf(pixels.size, src.remaining()))
                            if (!fb.bitmap.installPixels(pixels)) return
                        }
                        current = next
                        frame.value = fb.image
                        frameVersion.intValue++
                    }
                },
                true,
            ),
        )
        mp?.events()?.addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
            override fun playing(mediaPlayer: MediaPlayer) { sourceStarted = true; isPlaying.value = true; isBuffering.value = false; status.value = null; error.value = null; problem.value = null; KeepAwake.set(true) }
            override fun paused(mediaPlayer: MediaPlayer) { isPlaying.value = false; KeepAwake.set(false) }
            override fun stopped(mediaPlayer: MediaPlayer) { isPlaying.value = false; KeepAwake.set(false) }
            override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) { isBuffering.value = newCache < 100f }
            override fun lengthChanged(mediaPlayer: MediaPlayer, newLength: Long) { durationMs.longValue = newLength }
            override fun elementaryStreamAdded(mediaPlayer: MediaPlayer, type: uk.co.caprica.vlcj.media.TrackType, id: Int) { tracksVersion.intValue++ }
            override fun elementaryStreamSelected(mediaPlayer: MediaPlayer, type: uk.co.caprica.vlcj.media.TrackType, id: Int) {
                // VLC turns on a file's default subtitles by itself, once it finds them: not when
                // subtitles are off, or on top of the addon one we're drawing.
                if (type == uk.co.caprica.vlcj.media.TrackType.TEXT && id >= 0 && ownSubtitlesOff()) scope.launch { mp?.subpictures()?.setTrack(-1) }
            }
            override fun error(mediaPlayer: MediaPlayer) {
                // Not on VLC's own thread: switching stops and restarts the player.
                scope.launch {
                    // A dropped connection mid-film is reconnected once in a while; otherwise try another copy.
                    // (VLC doesn't say what went wrong, so any error mid-film may be the connection.)
                    act(recovery.onError(started = sourceStarted, network = true)) { showProblem("VLC_PLAYBACK_ERROR") }
                }
            }
            override fun finished(mediaPlayer: MediaPlayer) {
                saveProgress(force = true)
                // A series goes on to the next episode (which replaces this window's video).
                scope.launch(Dispatchers.Main) { if (!upNext.onEnded()) DesktopPlayer.closeAll() }
            }
        })
    }

    init {
        scope.launch {
            status.value = "Preparing player…"
            try {
                withContext(Dispatchers.IO) { runCatching { setupEngine() } }
            } finally {
                // Closed while the engine was loading: let it go (close() left it, as it was still in use).
                engineReady = true
                if (!isActive) releaseEngine()
            }
            if (mp == null) {
                // No video engine: say so here instead of quietly opening another app.
                engineMissing.value = true
                error.value = "Kinostash's video engine didn't load. Reinstall Kinostash to fix it, or open this video in VLC for now."
                return@launch
            }
            start(resumeAt = null)
        }
        // After construction: the party fields below aren't initialised yet at this point.
        initial.party?.let { ref -> scope.launch { attachParty(ref) } }
        scope.launch {
            while (isActive) {
                mp?.let { p ->
                    val t = p.status().time()
                    if (t >= 0) positionMs.longValue = t
                    upNext.onProgress(t, durationMs.longValue, wantsPlay)
                    if (t >= 0) skip.value?.onProgress(t, durationMs.longValue)
                    if (app.kinostash.android.player.SleepTimer.consumeIfDue() && wantsPlay) {
                        withContext(Dispatchers.Main) { wantsPlay = false; p.controls().setPause(true); KeepAwake.set(false) }
                        Core.platform.toast("Sleep timer: paused")
                    }
                    if (activeCues.isNotEmpty()) cues.value = SubtitleParser.at(activeCues, t - subtitleDelayMs.intValue)
                }
                delay(200)
            }
        }
        scope.launch { while (isActive) { delay(5_000); saveProgress() } }
    }

    private suspend fun start(resumeAt: Long?) {
        error.value = null; problem.value = null
        if (skip.value?.videoId != req.videoId) skip.value = app.kinostash.android.player.SkipSession(req.metaId, req.videoId, scope)
        val p = mp ?: return
        val local = req.filePath?.let(::File)?.takeIf { it.exists() } ?: req.stream?.let { OfflineDownloads.completedFileFor(it) }
        if (local == null && req.stream?.infoHash != null) status.value = "Starting streaming server…"
        val url = DesktopPlayer.resolveUrl(req) ?: run { error.value = "Nothing to play"; return }
        // Closed while the streaming server was starting: don't hold downloads back for a closed player.
        if (closed) return
        currentUrl = url
        online = local == null
        if (online) OfflineDownloads.setStreaming(true) // downloads step aside while you watch
        val resume = resumeAt ?: app.kinostash.android.player.ResumePoint.of(req.videoId, req.downloadId, Core.settings.autoResume)
        // Subtitles saved with a download work offline and are attached from the start.
        val downloadId = req.downloadId ?: local?.let { f -> OfflineDownloads.store.items.value.firstOrNull { it.filePath == f.absolutePath }?.id }
        if (local != null && resumeAt == null && downloadId != null) OfflineSubtitles.saved(downloadId).forEach { if (it !in attached) attached += it }
        status.value = if (req.stream?.infoHash != null && local == null) "Finding peers…" else "Loading…"
        sourceStarted = false
        startResume = resume
        // Downloaded files are never switched; streams are watched for stalls from here on.
        recovery.beginSource(req.stream, online = online)
        // Until playback reaches where it resumes, the player reads 0:00: no intro to offer (or skip) there.
        if (resume > 0) skip.value?.resumingAt(resume)
        p.media().play(url, ":start-time=${resume / 1000.0}")
        p.audio().setVolume(volume.intValue)
        // A new video starts at the speed you use for this show (normal speed otherwise).
        if (resumeAt == null) speed.floatValue = app.kinostash.android.player.TrackMemory.speed(req.metaId) ?: 1f
        if (speed.floatValue != 1f) p.controls().setRate(speed.floatValue)
        if (resume > 0 && resumeAt == null) resumedFrom.longValue = resume
        watchPlayback(req.stream?.infoHash?.takeIf { local == null })
        scope.launch { applyRememberedAudio() }
        // One saved with the download (or already loaded) comes on right away; an addon subtitle that's
        // on carries on with another copy.
        if (activeAddon == null) attachedIn(preferredSubtitleLanguage())?.let { selectAddon(it) }
        scope.launch { if (resumeAt == null) fetchAddonSubtitles(); pickSubtitles() }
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
        recoveryWatch = scope.launch {
            var lastPos = -1L
            var frozenSince = 0L
            while (isActive) {
                delay(1_000)
                val p = mp ?: continue
                if (error.value != null) continue
                val pos = p.status().time().coerceAtLeast(0)
                // VLC can sit "playing" on a link that sends nothing, without saying it's buffering:
                // a picture that hasn't moved for a few seconds while playing counts as buffering too.
                val now = System.currentTimeMillis()
                frozenSince = if (wantsPlay && sourceStarted && pos == lastPos) (frozenSince.takeIf { it != 0L } ?: now) else 0L
                lastPos = pos
                val buffering = isBuffering.value || (frozenSince != 0L && now - frozenSince >= FROZEN_MS)
                val swarm = if (hash != null && buffering) app.kinostash.android.player.TorrentSwarm.stats(hash) else null
                if (swarm != null) status.value = app.kinostash.android.player.StallWatch.status(swarm.peers, swarm.speed, stalled = swarm.speed < app.kinostash.android.player.StallWatch.SLOW && swarm.peers > 0)
                else if (hash != null && !buffering && sourceStarted) status.value = null
                val action = recovery.tick(
                    app.kinostash.android.player.PlaybackRecovery.Sample(
                        wantsPlay = wantsPlay, buffering = buffering, started = sourceStarted,
                        positionMs = pos, swarm = swarm,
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
                val url = currentUrl
                if (action.restartSwarm && hash != null && url != null) {
                    val pos = mp?.status()?.time() ?: 0
                    if (app.kinostash.android.player.TorrentSwarm.reconnect(hash, req.stream?.trackers.orEmpty())) {
                        withContext(Dispatchers.Main) { mp?.media()?.play(url, ":start-time=${pos / 1000.0}") }
                    }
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

    // --- Subtitles ---------------------------------------------------------------------------

    private suspend fun fetchAddonSubtitles() {
        // The file's hash, size and name: subtitles timed for this exact copy come first.
        val extra = runCatching { app.kinostash.android.data.VideoHash.extraFor(currentUrl, req.stream?.filename) }.getOrDefault("")
        val list = withTimeoutOrNull(8_000) { runCatching { Core.addons.subtitles(req.metaType, req.videoId, extra) }.getOrNull() }
            .orEmpty().distinctBy { it.url }
        availableSubs.value = list
        // Older downloads without saved subtitles: save them now that we're online.
        req.downloadId?.let { id -> OfflineDownloads.store.get(id)?.let { item -> Core.appScope.launch { runCatching { OfflineSubtitles.fetch(item) } } } }
    }

    /** Subtitles in your language come on by themselves: the file's own if it has them, else an addon's. */
    private suspend fun pickSubtitles() {
        val lang = preferredSubtitleLanguage()
        if (lang.isBlank() || activeAddon != null || ownSubtitleChosen) return
        attachedIn(lang)?.let { selectAddon(it); return }
        if (!tracksKnown() || activeAddon != null || ownSubtitleChosen) return // (or you've picked one meanwhile)
        val own = embeddedSubtitleTracks().firstOrNull { t ->
            OfflineSubtitles.sameLanguage(languageOf(t.label), lang) || t.label.contains(languageDisplayName(lang), true) || t.label.contains(lang, true)
        }
        if (own != null) { mp?.subpictures()?.setTrack(own.id); tracksVersion.intValue++; return }
        val read = availableSubs.value.filter { OfflineSubtitles.sameLanguage(it.lang, lang) }.take(2).firstOrNull { loadSub(it) } ?: return
        if (activeAddon == null && !ownSubtitleChosen && preferredSubtitleLanguage() == lang) selectAddon(read)
    }

    /**
     * Waits until this copy plays and VLC has listed its tracks, however long a torrent takes to
     * start. False if another copy took its place.
     */
    private suspend fun tracksKnown(): Boolean {
        val url = currentUrl
        while (!sourceStarted) { delay(200); if (currentUrl != url) return false }
        delay(500) // they come in one by one
        return currentUrl == url
    }

    private fun attachedIn(lang: String) = if (lang.isBlank()) null else attached.firstOrNull { OfflineSubtitles.sameLanguage(it.lang, lang) }

    /** The file's own subtitles shouldn't show: an addon one is on, or subtitles are off. */
    private fun ownSubtitlesOff() = activeAddon != null || (!ownSubtitleChosen && preferredSubtitleLanguage().isBlank())

    private fun languageOf(label: String) = label.substringAfterLast('[').substringBefore(']').trim()

    /** Fetch and read [sub] and add it to the list; false if it can't be read. */
    private suspend fun loadSub(sub: SubtitleItem): Boolean {
        loadingSubs.value = true
        val lines = try { withTimeoutOrNull(10_000) { SubtitleFiles.cues(sub) } } finally { loadingSubs.value = false }
        if (lines == null) { failedSubs += sub; return false }
        attachedCues[sub] = lines
        attached.addIfAbsent(sub)
        tracksVersion.intValue++
        return true
    }

    /** Draw this addon subtitle from now on. */
    private suspend fun selectAddon(sub: SubtitleItem) {
        val lines = attachedCues[sub] ?: SubtitleFiles.cues(sub)?.also { attachedCues[sub] = it } ?: run { failedSubs += sub; attached -= sub; return }
        activeCues = lines
        activeAddon = sub
        ownSubtitleChosen = false
        mp?.subpictures()?.setTrack(-1) // don't also show a built-in track
        tracksVersion.intValue++
    }

    /** Load the next addon subtitle in [lang] that isn't loaded yet, and show it. One that can't be read is passed over. */
    fun loadAddonSubtitle(lang: String) {
        scope.launch {
            val tried = mutableSetOf<SubtitleItem>()
            while (tried.size < 3) {
                val next = availableSubs.value.filter { it.lang == lang && it !in attached && it !in tried }.minByOrNull { if (it in failedSubs) 1 else 0 } ?: break
                tried += next
                if (loadSub(next)) {
                    selectAddon(next)
                    app.kinostash.android.player.TrackMemory.rememberSubtitles(req.metaId, lang) // for this show's next episodes
                    return@launch
                }
            }
            if (tried.isNotEmpty()) Core.platform.toast("Couldn't load a subtitle in ${languageDisplayName(lang)}. Try again, or pick another language.")
        }
    }

    fun attachedAddonCount(lang: String) = attached.count { it.lang == lang }

    private fun embeddedSubtitleTracks(): List<Track> =
        mp?.subpictures()?.trackDescriptions().orEmpty().filter { it.id() >= 0 }
            .map { Track(it.id(), it.description() ?: "Track ${it.id()}", activeAddon == null && mp?.subpictures()?.track() == it.id()) }

    fun subtitleTracks(): List<Track> {
        val labels = attached.groupBy { it.lang }
        return embeddedSubtitleTracks() + attached.map { s ->
            val same = labels[s.lang].orEmpty()
            val n = if (same.size > 1) " ${same.indexOf(s) + 1}" else ""
            Track(-100 - attached.indexOf(s), languageDisplayName(s.lang) + " · addon" + n, activeAddon == s, s)
        }
    }

    /** The subtitle language for this video: what you picked for this show, else the default ("" = off). */
    private fun preferredSubtitleLanguage(): String =
        app.kinostash.android.player.TrackMemory.subtitles(req.metaId)?.let { if (it == app.kinostash.android.player.TrackMemory.OFF) "" else it } ?: Core.settings.subtitleLanguage

    /** Switch to the audio language picked for this show earlier (or for the copy before this one), once VLC lists the tracks. */
    private suspend fun applyRememberedAudio() {
        val want = app.kinostash.android.player.TrackMemory.audio(req.metaId) ?: return
        if (!tracksKnown()) return
        audioTracks().firstOrNull { !it.selected && (it.label.contains(want, true) || it.label.contains(languageDisplayName(want), true)) }
            ?.let { mp?.audio()?.setTrack(it.id); tracksVersion.intValue++ }
    }

    fun selectSubtitle(t: Track?) {
        // Remember the choice for this show's next episodes.
        when {
            t == null -> app.kinostash.android.player.TrackMemory.rememberSubtitles(req.metaId, null)
            t.addon != null -> app.kinostash.android.player.TrackMemory.rememberSubtitles(req.metaId, t.addon.lang)
            // Built-in track: only when VLC named its language ("… [English]").
            else -> languageOf(t.label).takeIf { it.isNotBlank() && it != t.label }?.let { app.kinostash.android.player.TrackMemory.rememberSubtitles(req.metaId, it) }
        }
        selectSubtitleNow(t)
    }

    private fun selectSubtitleNow(t: Track?) {
        when {
            t == null -> { ownSubtitleChosen = false; activeAddon = null; activeCues = emptyList(); cues.value = emptyList(); mp?.subpictures()?.setTrack(-1) }
            t.addon != null -> scope.launch { selectAddon(t.addon) }
            else -> { ownSubtitleChosen = true; activeAddon = null; activeCues = emptyList(); cues.value = emptyList(); mp?.subpictures()?.setTrack(t.id) }
        }
        tracksVersion.intValue++
    }

    fun audioTracks(): List<Track> =
        mp?.audio()?.trackDescriptions().orEmpty().filter { it.id() >= 0 }
            .map { Track(it.id(), it.description() ?: "Track ${it.id()}", mp?.audio()?.track() == it.id()) }

    fun selectAudio(t: Track) {
        mp?.audio()?.setTrack(t.id); tracksVersion.intValue++
        languageOf(t.label).takeIf { it.isNotBlank() && it != t.label }?.let { app.kinostash.android.player.TrackMemory.rememberAudio(req.metaId, it) }
    }

    /** Shift subtitles (addon ones by our renderer, built-in ones through VLC). */
    fun changeSubtitleDelay(deltaMs: Int) {
        subtitleDelayMs.intValue += deltaMs
        mp?.subpictures()?.setDelay(subtitleDelayMs.intValue * 1000L)
    }

    // --- Playback ----------------------------------------------------------------------------

    /** What the user wants: playing or paused (true while buffering too). */
    @Volatile var wantsPlay = true
        private set
    fun togglePlay() { wantsPlay = !wantsPlay; mp?.controls()?.setPause(!wantsPlay); KeepAwake.set(wantsPlay) }

    // --- Watch party -------------------------------------------------------------------------

    val party = mutableStateOf<app.kinostash.android.groups.PartySession?>(null)
    /** Series: the next episode, offered at the end. Playing it replaces this session. */
    val upNext by lazy { app.kinostash.android.player.UpNext(req, scope) }

    private val partyPlayer = object : app.kinostash.android.groups.PartyPlayer {
        override fun positionMs() = mp?.status()?.time()?.coerceAtLeast(0) ?: 0
        override fun isPlaying() = wantsPlay
        override fun isBuffering() = isBuffering.value
        override fun isLoaded() = mp != null && durationMs.longValue > 0
        override fun play() { wantsPlay = true; mp?.controls()?.setPause(false); KeepAwake.set(true) }
        override fun pause() { wantsPlay = false; mp?.controls()?.setPause(true); KeepAwake.set(false) }
        override fun seekTo(ms: Long) { skip.value?.appSeek(); this@PlayerSession.seekTo(ms) }
        override fun setRate(rate: Float) { mp?.controls()?.setRate(rate) }
    }

    private fun attachParty(ref: app.kinostash.android.groups.PartyRef) {
        party.value?.stop()
        party.value = app.kinostash.android.groups.PartySession(ref, partyPlayer, scope).also { it.start() }
    }

    /** Turn what's playing into a watch party in [groupId] (you host it). */
    fun startParty(groupId: String) {
        val ref = app.kinostash.android.groups.WatchParties.start(groupId, req, mp?.status()?.time() ?: 0, wantsPlay, lobby = true)
        req = req.copy(party = ref)
        attachParty(ref)
    }
    fun seekBy(deltaMs: Long) { mp?.let { seekTo(it.status().time() + deltaMs) } }
    /** Say what went wrong in plain words, and note it in the problem log (Settings → About). */
    private fun showProblem(code: String) {
        val torrent = req.stream?.infoHash != null && online
        val p = app.kinostash.android.data.PlaybackProblem.explain(code, null, torrent = torrent, local = !online)
        problem.value = p
        error.value = p.title
        app.kinostash.android.data.ProblemLog.record(
            "Player (Windows)",
            "${p.title} [${p.code}] · ${req.metaType} ${req.videoId} · ${if (!online) "downloaded" else if (torrent) "torrent" else "link"} · ${status.value ?: ""}",
        )
    }

    /** Try the same source again from where it stopped. */
    fun retry() {
        val pos = positionMs.longValue
        error.value = null; problem.value = null
        scope.launch { start(resumeAt = pos.takeIf { it > 0 }) }
    }

    fun seekTo(ms: Long) {
        val d = durationMs.longValue
        mp?.controls()?.setTime(if (d > 0) ms.coerceIn(0, d - 1000) else ms.coerceAtLeast(0))
        positionMs.longValue = ms
    }
    fun startOver() { seekTo(0); resumedFrom.longValue = 0 }
    fun setSpeed(v: Float) { speed.floatValue = v; mp?.controls()?.setRate(v); app.kinostash.android.player.TrackMemory.rememberSpeed(req.metaId, v) }
    fun setVolume(v: Int) { volume.intValue = v.coerceIn(0, 200); mp?.audio()?.setVolume(volume.intValue) }
    val muted = mutableStateOf(false)
    fun toggleMute() { val m = !muted.value; mp?.audio()?.setMute(m); muted.value = m }

    /** Switch to another stream and continue from the same moment. */
    fun switchSource(stream: StreamItem) {
        recoveryWatch?.cancel()
        val pos = if (sourceStarted) mp?.status()?.time() ?: 0 else startResume
        saveProgress(force = true)
        mp?.controls()?.stop()
        ownSubtitleChosen = false // the other copy has its own subtitles: pick from those afresh
        req = req.copy(stream = stream, filePath = null, downloadId = null)
        isBuffering.value = true
        status.value = "Switching source…"
        scope.launch { start(resumeAt = pos) }
    }

    fun openExternally() {
        val url = currentUrl ?: return
        mp?.controls()?.setPause(true)
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val vlc = if (isWindows) listOf("${System.getenv("ProgramFiles")}\\VideoLAN\\VLC\\vlc.exe").firstOrNull { File(it).exists() }
        else listOf("/usr/bin/vlc", "/snap/bin/vlc").firstOrNull { File(it).exists() }
        if (vlc != null) ProcessBuilder(vlc, "--start-time=${positionMs.longValue / 1000}", url).start() else Core.platform.openUrl(url)
    }

    private fun saveProgress(force: Boolean = false) {
        val p = mp ?: return
        val dur = p.status().length().takeIf { it > 0 } ?: return
        val pos = p.status().time().coerceAtLeast(0)
        Core.history.update(
            WatchEntry(req.videoId, req.metaId, req.metaType, req.metaName, req.poster, req.label, pos, dur, System.currentTimeMillis()),
            force = force,
        )
        req.downloadId?.let { OfflineDownloads.savePosition(it, if (dur - pos < 60_000) 0 else pos) }
    }

    fun close() {
        KeepAwake.set(false)
        party.value?.stop()
        runCatching { saveProgress(force = true) }
        // A downloaded video's resume point is kept with the download: write it now (nothing else
        // may save the downloads list before the app closes).
        runCatching { OfflineDownloads.store.flush(force = true) }
        recoveryWatch?.cancel()
        closed = true
        scope.cancel()
        if (online) OfflineDownloads.setStreaming(false)
        // While it's still loading, the loader lets it go when it's done (releasing it under its feet crashes).
        if (engineReady) releaseEngine()
        app.kinostash.android.downloads.AutoClean.run()
    }

    @Volatile private var engineReady = false
    @Volatile private var closed = false
    private val released = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Free VLC once, off the UI thread. */
    private fun releaseEngine() {
        if (!released.compareAndSet(false, true)) return
        Thread { runCatching { mp?.controls()?.stop(); mp?.release(); factory?.release() } }.start()
    }

    /** Settings changed in the style panel: the built-in subtitles' style applies from the next video. */
    fun styleChanged() { subStyleVersion.intValue++ }
}
