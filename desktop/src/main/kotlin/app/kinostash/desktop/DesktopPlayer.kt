package app.kinostash.desktop

import androidx.compose.ui.graphics.toComposeImageBitmap
import app.kinostash.android.player.Glances
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import app.kinostash.android.Core
import app.kinostash.android.data.PlayerChoice
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamKind
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.OfflineSubtitles
import app.kinostash.android.downloads.Unfinished
import app.kinostash.android.downloads.formatBytes
import app.kinostash.android.player.AheadOnly
import app.kinostash.android.player.Cue
import app.kinostash.android.player.MobileData
import app.kinostash.android.player.OverDamage
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.player.Reserve
import app.kinostash.android.player.SubtitleParser
import app.kinostash.android.player.SubtitleFile
import app.kinostash.android.player.SubtitleFiles
import app.kinostash.android.player.knownLanguage
import app.kinostash.android.player.languageDisplayName
import app.kinostash.android.server.ServerUrls
import app.kinostash.android.server.address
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    val session = app.kinostash.android.ui.appState { mutableStateOf<PlayerSession?>(null) }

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
        app.kinostash.android.player.notePlayed(req, req.stream)
        if (Core.settings.player != PlayerChoice.BUILT_IN) {
            Core.appScope.launch { openExternally(req, app.kinostash.android.player.ResumePoint.of(req.videoId, req.downloadId, Core.settings.autoResume)) }
            return
        }
        // Peers are found while the player window and video engine load, not after. (For one that's being downloaded the download does that.)
        if (req.filePath == null && Unfinished.of(req) == null) Core.warmUp(req.stream)
        // The next episode goes on with the volume, the mute and the dimming of this one.
        val before = session.value
        before?.close()
        // (The next episode, in a watch party: the party goes on in this player.)
        session.value = PlayerSession(app.kinostash.android.groups.WatchParties.carryOn(req), before)
    }

    override fun playDownload(d: DownloadItem) {
        val gone = if (d.status == DownloadStatus.COMPLETED) OfflineDownloads.missing(d) else "This hasn't finished downloading yet."
        if (gone == null) return play(
            PlayRequest(
                stream = null, title = d.title, metaType = d.metaType ?: "movie", metaId = d.metaId ?: d.id,
                videoId = d.videoId ?: d.id, metaName = d.showName ?: d.title, poster = d.poster,
                label = d.episodeTitle, filePath = d.filePath, downloadId = d.id,
            ),
        )
        // Still downloading: what's there of it is played, and the rest comes in meanwhile (see [Unfinished]). Or its drive isn't
        // connected: then it's streamed from the very source it's from. Both need internet, unless there's enough of it.
        if (!Core.platform.isOnline() && !Unfinished.hasSome(d, app.kinostash.android.player.ResumePoint.share(d))) {
            Core.platform.toast("$gone Connect to the internet to watch it now.", long = true)
            return
        }
        if (d.status == DownloadStatus.COMPLETED) Core.platform.toast("$gone Streaming it instead.", long = true)
        play(
            PlayRequest(
                stream = d.source, title = d.title, metaType = d.metaType ?: "movie", metaId = d.metaId ?: d.id, videoId = d.videoId ?: d.id,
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

    internal val films get() = runCatching { (Core.server as? DesktopServer)?.films }.getOrNull()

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
                films?.open(s.infoHash, s.trackers, s.sizeBytes, s.fileIdx)
                ServerUrls.torrentUrl(s.infoHash, s.fileIdx, s.trackers)
            }
            else -> s?.address()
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

    /** Films are decoded without the graphics card, until the app is closed: it gave no picture. */
    @Volatile internal var inSoftware = false
    /** (For tests: a card like that.) */
    @Volatile internal var cardIsBlind = false

    /** Fullscreen playback happens in its own borderless window (see [FullscreenPlayerWindow]). */
    val fullscreen = app.kinostash.android.ui.appState { mutableStateOf(false) }
    /** The main app window (to put fullscreen on the same monitor). */
    var mainWindow: java.awt.Window? = null
    /** Nobody sees the window: nothing needs to be drawn. */
    val minimized get() = !fullscreen.value && (mainWindow as? java.awt.Frame)?.let { it.extendedState and java.awt.Frame.ICONIFIED != 0 } == true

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

/** Playing this many seconds without a single picture: there won't be one. */
private const val UNSEEN_S = 4
/** A film from the disk that has given nothing at all for this many seconds can't be read. (A drive that was asleep takes a few.) */
@Volatile internal var SILENT_S = 15
/** Playing, but the picture hasn't moved for this long: treated as buffering (see watchPlayback). */
private const val FROZEN_MS = 3_000L
/** The screen stays on this long while a film loads, or waits for its data or the internet. */
private const val LOADING_AWAKE_MS = 15 * 60_000L
/** After pausing with a media key, that key is kept this long to play on with, also from another window. */
private const val KEY_PAUSE_MS = 10 * 60_000L

/** How the picture fills the window, kept per show (see [app.kinostash.android.player.TrackMemory]). */
enum class Fit(val label: String, val kept: String?) {
    FIT("Fit", null), ZOOM("Crop", app.kinostash.android.player.TrackMemory.CROP), STRETCH("Stretch", app.kinostash.android.player.TrackMemory.STRETCH);
    val next get() = entries[(ordinal + 1) % entries.size]
}

/** One playing video: libVLC decodes into a frame buffer that the Compose UI draws. [before]: the one it follows. */
class PlayerSession(initial: PlayRequest, before: PlayerSession? = null) {
    var req = initial
        private set(v) { field = v; source.value = v.source }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // The VLC engine is loaded in the background (it can take a moment), so the player shows at once.
    private var factory: MediaPlayerFactory? = null
    @Volatile var mp: EmbeddedMediaPlayer? = null
        private set
    private val still = StillPicture()
    /** The same, to ask it for something (not only how things are). */
    private val engine: EmbeddedMediaPlayer? get() { still.wake(); return mp }

    // UI state
    val frame = mutableStateOf<ImageBitmap?>(null)
    val frameVersion = mutableIntStateOf(0)
    val title = mutableStateOf(initial.title)
    val status = mutableStateOf<String?>("Loading…")
    val error = mutableStateOf<String?>(null)
    /** The copy that's on; null for a download. */
    val source = mutableStateOf(initial.source)
    val problem = mutableStateOf<app.kinostash.android.data.PlaybackProblem?>(null)
    val isPlaying = mutableStateOf(false)
    val isBuffering = mutableStateOf(true)
    /** The picture stands still, and VLC doesn't say that it's waiting. */
    val stuck = mutableStateOf(false)
    val positionMs = mutableLongStateOf(0)
    val durationMs = mutableLongStateOf(0)
    /** One that's being downloaded is here as far as this. */
    val hereMs = mutableLongStateOf(0)
    val skip = mutableStateOf<app.kinostash.android.player.SkipSession?>(null)
    val volume: MutableIntState = mutableIntStateOf(before?.volume?.intValue ?: Core.settings.playerVolume)
    val muted: MutableState<Boolean> = mutableStateOf(before?.muted?.value == true)
    /** A dark layer over the picture, 0 (none) to 0.85. */
    val dim: MutableFloatState = mutableFloatStateOf(before?.dim?.floatValue ?: 0f)
    val fit = mutableStateOf(Fit.entries.firstOrNull { it.kept == app.kinostash.android.player.TrackMemory.fit(initial.metaId) } ?: Fit.FIT)
    val speed = mutableFloatStateOf(1f)
    val resumedFrom = mutableLongStateOf(0)
    /** A live channel: it has no length (VLC gives how far it can be wound back), and nothing to come back to. */
    val live = mutableStateOf(false)
    val subtitleDelayMs = mutableIntStateOf(Core.settings.subtitleDelayMs)
    val tracksVersion = mutableIntStateOf(0)
    val subStyleVersion = mutableIntStateOf(0)
    private val subtitles = app.kinostash.android.player.SubtitleChoices()
    /** There are no subtitles you can read: another copy that has some. */
    val unread = app.kinostash.android.player.NothingToRead()
    val availableSubs get() = subtitles.all
    /** The addon's subtitle that came on by itself. */
    @Volatile private var pickedForYou: SubtitleItem? = null
    private var subtitleJob: Job? = null
    private val choosing = Mutex()
    val loadingSubs = mutableStateOf(false)
    /** Subtitle lines currently shown from an addon/offline subtitle file. */
    val cues = mutableStateOf<List<Cue>>(emptyList())

    private var online = false
    /** The download it's played from while that's still coming in (see [Unfinished]). */
    private var coming: DownloadItem? = null
    private val makeWay = app.kinostash.android.player.MakeWay(this) { System.nanoTime() / 1_000_000 }
    private var currentUrl: String? = null
    /** Reconnects or swaps a copy that fails, won't start, stalls or keeps buffering (Settings → Player). */
    private val recovery = app.kinostash.android.player.PlaybackRecovery(
        streams = { wait -> Core.addons.streamsSoon(req.metaType, req.videoId, wait).items },
        autoSwitch = { Core.settings.autoSwitchSource },
        pref = { app.kinostash.android.player.TrackMemory.quality(req.metaId) },
        ranker = app.kinostash.android.player.CopyRanker.of({ req.metaType }, { req.metaId }),
        looking = { reason -> status.value = app.kinostash.android.player.PlaybackRecovery.lookingNote(reason); isBuffering.value = true },
        internet = app.kinostash.android.data.Connectivity::reachable,
    )
    /** VLC has opened this copy and knows what's in it. The first data from where it starts can still take a while. */
    @Volatile private var opened = false
    /** Which copy is open (counted), and which one VLC was last seen playing somewhere in. */
    @Volatile private var copy = 0
    @Volatile private var arrivedIn = -1
    /** This copy plays: VLC is somewhere in it. Until then it says 0:00, also when it starts in the middle. */
    private val arrived get() = arrivedIn == copy
    /** Where this copy was told to start. */
    @Volatile private var startAt = 0L
    /** How often something was started here: tells whether what was going on is still about the same copy. */
    @Volatile private var starts = 0
    /** It has been watched to its end. */
    @Volatile private var over = false
    /** Where a copy ended long before its end, and was reconnected. */
    @Volatile private var endedEarlyAt = -1L
    /** The download that's played from its file, what was known about damage in it when it was opened, and whether it has been waited for once that it's put right. */
    var fromDownload by mutableStateOf<String?>(null)
        private set
    @Volatile private var openedAs = 0
    @Volatile private var awaited = false
    /** When the film last had to wait for the network. */
    @Volatile private var waitedAt = 0L
    /** Small pictures of the film, for the seek bar. (From the network only while the film itself comes in well, and not when that's paid for by the gigabyte.) */
    val glances = Glances(scope, mayFetch = {
        !app.kinostash.android.player.MobileData.saving && !isBuffering.value && System.currentTimeMillis() - waitedAt > 10_000 && !copyChange.hasBeside
    }) { points, w, h ->
        java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, w, h, points, 0, w) }.toComposeImageBitmap()
    }
    /** How many pictures VLC has handed over of this copy. */
    @Volatile private var pictures = 0
    /** Watches this copy each second and rescues it when it stalls. */
    private var recoveryWatch: Job? = null
    /** The addon subtitles loaded for this video, and their lines (we draw those ourselves). */
    private val attached = java.util.concurrent.CopyOnWriteArrayList<SubtitleItem>()
    private val attachedCues = java.util.concurrent.ConcurrentHashMap<SubtitleItem, List<Cue>>()
    /** Those of them with a look of their own (.ass): VLC draws these from a file, like the ones in the film. */
    private val scripts = java.util.concurrent.ConcurrentHashMap<SubtitleItem, File>()
    /** What VLC calls them in this copy; and all the tracks it had when it got another one that it hasn't named yet. */
    private val scriptTracks = java.util.concurrent.ConcurrentHashMap<SubtitleItem, Int>()
    @Volatile private var tracksBefore: Set<Int>? = null
    private val handing = kotlinx.coroutines.sync.Mutex()
    /** The one on screen (null: subtitles are off, or one of the file's own is chosen). */
    @Volatile private var activeAddon: SubtitleItem? = null
    @Volatile private var activeCues: List<Cue> = emptyList()
    /** One of the file's own subtitles was picked by hand: it stays. */
    @Volatile private var ownSubtitleChosen = false
    @Volatile private var ownTrack = -1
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
                        if (DesktopPlayer.cardIsBlind && !DesktopPlayer.inSoftware) return
                        pictures++
                        val bufs = buffers
                        if (bufs.isEmpty()) return
                        // Nothing new to see: the same picture again (paused, above all), or the window is minimized. (Seen again, the
                        // film's next picture is there in a moment, and a paused one is drawn anew by VLC.)
                        val shown = bufs[current].takeIf { frame.value === it.image }?.pixels
                        if (frame.value != null && DesktopPlayer.minimized || shown != null && StillPicture.same(nativeBuffers[0], shown)) {
                            if (!wantsPlay) still.rest()
                            return
                        }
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
            override fun playing(mediaPlayer: MediaPlayer) {
                val first = !opened
                opened = true; isPlaying.value = true; isBuffering.value = false; status.value = null; error.value = null; problem.value = null
                applySound()
                // (VLC forgets it with each copy.)
                if (first && subtitleDelayMs.intValue != 0) scope.launch { applyDelay() }
                // Paused while it was loading: it stays paused. (Never from VLC's own thread.)
                if (!wantsPlay) scope.launch { if (!wantsPlay) engine?.controls()?.setPause(true) }
            }
            override fun paused(mediaPlayer: MediaPlayer) { isPlaying.value = false }
            override fun stopped(mediaPlayer: MediaPlayer) { isPlaying.value = false }
            override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) { isBuffering.value = newCache < 100f }
            override fun lengthChanged(mediaPlayer: MediaPlayer, newLength: Long) { durationMs.longValue = if (live.value) 0 else newLength }
            override fun elementaryStreamAdded(mediaPlayer: MediaPlayer, type: uk.co.caprica.vlcj.media.TrackType, id: Int) { tracksVersion.intValue++ }
            override fun elementaryStreamSelected(mediaPlayer: MediaPlayer, type: uk.co.caprica.vlcj.media.TrackType, id: Int) {
                // VLC turns on a file's default subtitles by itself, once it finds them: not when
                // subtitles are off, or on top of the addon one we're drawing.
                if (type == uk.co.caprica.vlcj.media.TrackType.TEXT && id >= 0 && ownSubtitlesOff()) scope.launch { if (ownSubtitlesOff() && id !in scriptTracks.values && tracksBefore?.contains(id) != false) engine?.subpictures()?.setTrack(-1) }
            }
            override fun error(mediaPlayer: MediaPlayer) {
                // Not on VLC's own thread: switching stops and restarts the player.
                scope.launch {
                    // A dropped connection mid-film is reconnected once in a while; otherwise try another copy.
                    // (VLC doesn't say what went wrong, so any error mid-film may be the connection.)
                    act(recovery.onError(started = arrived, network = true)) { showProblem("VLC_PLAYBACK_ERROR") }
                }
            }
            override fun finished(mediaPlayer: MediaPlayer) {
                // vlcj has VLC stopped now, on another thread, and that waits for this one to be done here. So nothing in
                // here may ask VLC anything: the two would wait for each other for good, and the window with them.
                val at = lastSeen; val length = durationMs.longValue
                // VLC also says this when the connection breaks off for good, or when it can't read any more of a damaged download: that's not the end of the film.
                val early = if (online) live.value || OverDamage.breaksOff(at, length) else !awaited && OverDamage.breaksOff(at, length) && OfflineDownloads.canBeRepaired(fromDownload, openedAs)
                // At the same place again: then the file itself stops there, and another copy is needed.
                val again = early && endedEarlyAt >= 0 && kotlin.math.abs(at - endedEarlyAt) < 5_000
                if (early) { endedEarlyAt = at; isPlaying.value = false; isBuffering.value = true } else over = true
                onceStopped(mediaPlayer) {
                    saveProgress(force = true, pos = at)
                    if (early) act(recovery.onError(started = true, network = !again)) { showProblem(if (again) "VLC_READ_POSITION_OUT_OF_RANGE" else "VLC_IO_ENDED_EARLY") }
                    // A series goes on to the next episode (which replaces this window's video).
                    else withContext(Dispatchers.Main) { if (!upNext.onEnded()) DesktopPlayer.closeAll() }
                }
            }
        })
    }

    /** After the stop vlcj has asked for at the end of a film: it mustn't hit whatever plays next. */
    private fun onceStopped(player: MediaPlayer, then: suspend () -> Unit) {
        runCatching { player.submit { scope.launch { then() } } }.onFailure { scope.launch { then() } }
    }

    private suspend fun start(resumeAt: Long?) {
        starts++
        party.value?.copyChanged()
        error.value = null; problem.value = null
        if (skip.value?.videoId != req.videoId) skip.value = app.kinostash.android.player.SkipSession(req.metaId, req.videoId, scope)
        val p = mp ?: return
        val local = req.filePath?.let(::File)?.takeIf { it.exists() } ?: req.stream?.let { OfflineDownloads.completedFileFor(it) }
        if (local == null && req.stream?.infoHash != null && Unfinished.of(req) == null) status.value = "Starting streaming server…"
        // One that's still being downloaded is played from what's there of it, and the rest comes in where you are.
        coming = if (local == null) Unfinished.of(req) else null
        Unfinished.watch(this, coming)
        val url = coming?.let(Unfinished::address) ?: DesktopPlayer.resolveUrl(req) ?: run { error.value = "Nothing to play"; return }
        // Closed while the streaming server was starting: don't hold downloads back for a closed player.
        if (closed) return
        if (url != currentUrl) live.value = false
        currentUrl = url
        online = local == null
        glances.of(if (local != null) Glances.Source.file(local) else coming?.let(Unfinished::look) ?: Glances.Source.link(url, shared = req.stream?.infoHash != null))
        if (online && req.stream?.infoHash == null && coming == null) askIfLive(url)
        val resume = resumeAt ?: app.kinostash.android.player.ResumePoint.of(req.videoId, req.downloadId, Core.settings.autoResume)
        // Subtitles saved with a download work offline and are attached from the start.
        val downloadId = req.downloadId ?: local?.let { f -> OfflineDownloads.store.items.value.firstOrNull { it.filePath == f.absolutePath }?.id }
        OfflineDownloads.setWatching(this, downloadId.takeIf { local != null } ?: coming?.id)
        fromDownload = downloadId.takeIf { local != null }; openedAs = fromDownload?.let(OfflineDownloads.store::get)?.damaged ?: 0
        fromDownload?.let(OfflineDownloads::compareOnce)
        DesktopPlayer.films?.playing(this, req.stream?.infoHash?.takeIf { online && coming == null }, req.stream?.trackers.orEmpty())
        if (resumeAt == null) {
            val saved = (downloadId.takeIf { local != null } ?: coming?.id)?.let(OfflineSubtitles::saved).orEmpty()
            subtitles.copyIs(req, saved)
            saved.forEach { if (it !in attached) attached += it }
        }
        status.value = if (req.stream?.infoHash != null && local == null) "Finding peers…" else "Loading…"
        // Downloaded files are never switched; streams are watched for stalls from here on.
        recovery.beginSource(req.stream, online = online, yours = req.stream != null && req.stream?.key == picked)
        // Until playback reaches where it resumes, the player reads 0:00: no intro to offer (or skip) there.
        if (resume > 0) skip.value?.resumingAt(resume)
        open(url, resume)
        // A new video starts at the speed you use for this show (normal speed otherwise).
        // (A watch party has one speed for everyone.)
        if (resumeAt == null) speed.floatValue = app.kinostash.android.player.TrackMemory.speed(req.metaId)?.takeIf { party.value == null && req.party == null } ?: 1f
        if (speed.floatValue != 1f) p.controls().setRate(speed.floatValue)
        if (resume > 0 && resumeAt == null && req.party == null) resumedFrom.longValue = resume // ("Start over" would take everyone along)
        watchPlayback(req.stream?.infoHash?.takeIf { local == null })
        scope.launch { applyRememberedAudio() }
        // One saved with the download (or already loaded) comes on right away; an addon subtitle that's
        // on carries on with another copy.
        if (activeAddon == null) attachedIn(preferredSubtitleLanguage())?.let { pickedForYou = it; selectAddon(it) }
        subtitleJob?.cancel(); unread.clear()
        subtitleJob = scope.launch { lookForSubtitles() }
    }

    /** Open [url] at [resume]: paused, if that's what you want. */
    private fun open(url: String, resume: Long) {
        val at = if (live.value) 0 else resume
        opened = false; over = false; copy++; startAt = at; pictures = 0
        positionMs.longValue = at
        // (Another copy doesn't know the addon's file yet: its words until it does.)
        scriptTracks.clear(); tracksBefore = null
        activeAddon?.takeIf { scripts.containsKey(it) }?.let { activeCues = attachedCues[it].orEmpty(); drawnByVlc(it) }
        // VLC reads up to 16 MB ahead, and before it goes anywhere else in the file it waits for what it's
        // reading to come in. In a torrent that's a whole piece nobody needs, twice for every start in the
        // middle. (The streaming server reads ahead by itself.)
        // A link is loaded ahead here, and what was played stays while it's watched. (Of a torrent, the streaming server does that on a computer.)
        val from = if (online && coming == null && !live.value && !url.startsWith(ServerUrls.base)) Reserve.address(this, url, req.stream?.filename, watched) else url.also { Reserve.leave(this) }
        val ahead = if (from != url || url.startsWith(ServerUrls.base)) arrayOf(":prefetch-buffer-size=256", ":prefetch-read-size=16384") else emptyArray()
        engine?.media()?.play(from, *listOfNotNull(":start-time=${at / 1000.0}", ":start-paused".takeIf { !wantsPlay }, ":avcodec-hw=none".takeIf { DesktopPlayer.inSoftware }).toTypedArray(), *ahead)
    }

    @Volatile private var pausedAt = 0L
    private val watched = object : Reserve.Watched {
        override val lengthMs get() = durationMs.longValue
        override val loads get() = wantsPlay || System.currentTimeMillis() - pausedAt < 5 * 60_000L
    }

    /** VLC plays a live channel like a film a few seconds long: ask what it is. */
    private fun askIfLive(url: String) {
        scope.launch {
            if (!StreamKind.isLive(url) || currentUrl != url) return@launch
            live.value = true; durationMs.longValue = 0
        }
    }

    /**
     * Where the film is. While VLC is still waiting for the first data there, or has opened it paused,
     * it says 0:00 (that must not become the place you were); after the end or an error it says nothing.
     * Asked from several threads: what the copy before still says doesn't count for this one.
     */
    private fun where(): Long {
        val which = copy; val open = opened
        val t = mp?.status()?.time() ?: -1
        if (t > 0 && open) arrivedIn = which
        return if (!arrived) startAt else if (t >= 0) t else positionMs.longValue
    }

    /** The same as of a moment ago, without asking VLC: while that's busy stopping, whoever asks has to wait. */
    private val lastSeen get() = if (arrived) positionMs.longValue else startAt

    private var soundJob: Job? = null

    /**
     * Give VLC the volume and the mute, as soon as it takes them: it forgets what it's told before its
     * sound is there, which is a moment after playback starts. (And Windows remembers an app's last
     * ones, so a film could be silent because the one before it was muted.)
     */
    private fun applySound() {
        soundJob?.cancel()
        soundJob = scope.launch {
            var waited = 0; var told = 0
            while (isActive && told < 25) {
                val a = mp?.audio() ?: return@launch
                if (a.volume() >= 0) {
                    if (a.volume() == volume.intValue && a.isMute == muted.value) return@launch
                    a.setVolume(volume.intValue); a.setMute(muted.value)
                    told++
                }
                delay(if (waited++ < 100) 20 else 500) // (a film without sound never gets there)
            }
        }
    }

    /** A better-seeded copy offered while this stream stays stuck (see [app.kinostash.android.player.PlaybackRecovery]). */
    val stallSuggestion = mutableStateOf<StreamItem?>(null)

    /** On a metered connection a torrent comes in only as far ahead as it's needed (see [AheadOnly]). */
    private var aheadWatch: Job? = null
    private val ahead = object : AheadOnly.Film {
        override val positionMs get() = where()
        override val durationMs get() = this@PlayerSession.durationMs.longValue
        override val speed get() = if (wantsPlay && arrived) this@PlayerSession.speed.floatValue else 0f
        override val waiting get() = wantsPlay && (isBuffering.value || !arrived) && error.value == null
    }

    /**
     * Once a second: show what a buffering torrent is doing (peers, speed), and let the recovery
     * rules rescue a copy that won't start, stalls or keeps buffering. [hash] is null for links.
     */
    private fun watchPlayback(hash: String?) {
        recoveryWatch?.cancel()
        stallSuggestion.value = null
        aheadWatch?.cancel()
        aheadWatch = hash?.let { h -> scope.launch { AheadOnly(ahead).watch(h, req.stream?.fileIdx) { MobileData.saving } } }
        recoveryWatch = scope.launch {
            var lastPos = -1L
            var frozenSince = 0L
            var unseen = 0
            var silent = 0; var blamed = false
            while (isActive) {
                delay(1_000)
                val p = mp ?: continue
                if (error.value != null || recovery.waiting) continue
                val pos = where()
                // VLC can sit "playing" on a link that sends nothing, without saying it's buffering:
                // a picture that hasn't moved for a few seconds while playing counts as buffering too.
                val now = System.currentTimeMillis()
                frozenSince = if (wantsPlay && opened && !over && pos == lastPos) (frozenSince.takeIf { it != 0L } ?: now) else 0L
                lastPos = pos
                stuck.value = frozenSince != 0L && now - frozenSince >= FROZEN_MS
                val buffering = isBuffering.value || stuck.value
                if (buffering) waitedAt = now
                // What's on the disk is there at once. When there's nothing in it that VLC can make anything of, it doesn't say so: it sits there for
                // good, or its clock runs and there's never a picture, whoever decodes it.
                val blind = !online && arrived && pictures == 0 && DesktopPlayer.inSoftware && p.video().trackCount() > 0
                silent = if (!online && wantsPlay && opened && !over && (stuck.value || !arrived || blind)) silent + 1 else 0
                if (silent >= SILENT_S) {
                    silent = 0
                    if (blamed) DesktopPlayer.inSoftware = false // (it wasn't the graphics card, then)
                    val got = arrived; if (pictures == 0) { arrivedIn = -1; positionMs.longValue = startAt } // (nothing of it has been seen: it goes on where it was opened)
                    engine?.controls()?.stop()
                    act(recovery.onError(started = got, network = false)) { showProblem("VLC_NOTHING_COMES") }
                    continue
                }
                // It goes on, and there's no picture: the graphics card can't cope with its format (or says it can). VLC can do it without.
                unseen = if (!buffering && isPlaying.value && arrived && pictures == 0 && p.video().trackCount() > 0) unseen + 1 else 0
                if (unseen >= UNSEEN_S && !DesktopPlayer.inSoftware) {
                    unseen = 0; DesktopPlayer.inSoftware = true; blamed = true
                    app.kinostash.android.data.ProblemLog.record("Player", "No picture with the graphics card's decoder; decoding without it from now on")
                    currentUrl?.let { u -> withContext(Dispatchers.Main) { open(u, startAt) } }
                    continue // (nothing of it has been seen yet)
                }
                val swarm = if (hash != null && buffering) app.kinostash.android.player.TorrentSwarm.stats(hash) else null
                // (While the server was asked, the film may have gone on: then there's nothing more to say.)
                val waits = isBuffering.value || stuck.value
                if (!waits && arrived) status.value = null
                else if (swarm != null) status.value = app.kinostash.android.player.StallWatch.status(swarm.peers, swarm.speed, stalled = swarm.speed < app.kinostash.android.player.StallWatch.SLOW && swarm.peers > 0)
                val action = recovery.tick(
                    app.kinostash.android.player.PlaybackRecovery.Sample(
                        wantsPlay = wantsPlay, buffering = buffering && waits, started = arrived,
                        positionMs = pos, swarm = swarm,
                    ),
                )
                stallSuggestion.value = recovery.offer
                if (copyChange.hasBeside && !arrived) status.value = app.kinostash.android.player.PlaybackRecovery.ALONGSIDE_NOTE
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
                val url = currentUrl
                if (action.restartSwarm && hash != null && url != null) {
                    val pos = where()
                    if (app.kinostash.android.player.TorrentSwarm.reconnect(hash, req.stream?.trackers.orEmpty())) {
                        withContext(Dispatchers.Main) { open(url, pos) }
                    }
                } else retry(byHand = false)
            }
            is app.kinostash.android.player.PlaybackRecovery.Action.Offline -> {
                isBuffering.value = true
                status.value = app.kinostash.android.player.PlaybackRecovery.OFFLINE_NOTE
                val here = starts
                while (starts == here && !recovery.reachable()) { delay(2_000); if (goesOn()) return recovery.backOnline() }
                if (starts != here) return // you've gone on to something else meanwhile
                recovery.backOnline()
                act(app.kinostash.android.player.PlaybackRecovery.Action.Reconnect(action.restartSwarm, app.kinostash.android.player.PlaybackRecovery.BACK_NOTE), otherwise)
            }
            is app.kinostash.android.player.PlaybackRecovery.Action.Switch -> {
                val before = req.stream?.infoHash
                switchSource(action.stream, byHand = false)
                Core.platform.toast(app.kinostash.android.player.SourceFallback.switchedNote(action.stream, action.reason))
                if (before != null) app.kinostash.android.player.TorrentSwarm.forget(before, action.stream.infoHash) // (should others turn up now, they'd only slow this one down)
            }
            is app.kinostash.android.player.PlaybackRecovery.Action.Alongside -> copyChange.alongside(action.stream, action.own) { how -> if (!closed) act(recovery.besideDone(action.stream, how, arrived)) {} }
            is app.kinostash.android.player.PlaybackRecovery.Action.Alone -> { copyChange.endAlongside(); action.stream.infoHash?.let { app.kinostash.android.player.TorrentSwarm.forget(it, req.stream?.infoHash) } }
            is app.kinostash.android.player.PlaybackRecovery.Action.NoneLeft -> when (action.reason) {
                app.kinostash.android.player.SourceFallback.Reason.FAILED_TO_START, app.kinostash.android.player.SourceFallback.Reason.NOT_HERE,
                app.kinostash.android.player.SourceFallback.Reason.FAILED_MIDWAY -> { status.value = null; otherwise() }
                else -> app.kinostash.android.player.PlaybackRecovery.noneLeftNote(action.reason)?.let { if (!goesOn()) status.value = it }
            }
        }
    }

    /** It plays: whatever it waited for has come in by itself while something was being done about it. */
    private fun goesOn() = arrived && isPlaying.value && !isBuffering.value && !stuck.value && error.value == null

    // --- Subtitles ---------------------------------------------------------------------------

    /** Ask the addons what subtitles there are for this copy, and put one in your language on when the video has none of its own. */
    private suspend fun lookForSubtitles() = coroutineScope {
        val url = currentUrl
        launch { chooseSubtitle() }
        subtitles.ask(req, url) { chooseSubtitle() }
        // Older downloads without saved subtitles: save them now that we're online.
        req.downloadId?.let { id -> OfflineDownloads.store.get(id)?.let { item -> Core.appScope.launch { runCatching { OfflineSubtitles.fetch(item) } } } }
        if (online && tracksKnown()) {
            delay(5_000)
            subtitles.askAgain(req, url) { chooseSubtitle() }
            val lang = preferredSubtitleLanguage()
            if (lang.isNotBlank() && activeAddon == null && !ownSubtitleChosen && ownIn(lang) == null) unread.look(req, embeddedSubtitleTracks().map { knownLanguage(languageOf(it.label)) }, audioTracks().firstOrNull { it.selected }?.let { languageOf(it.label) })
        }
    }

    /** The film's own subtitles in [lang]. */
    private fun ownIn(lang: String) = embeddedSubtitleTracks().firstOrNull { t ->
        OfflineSubtitles.sameLanguage(languageOf(t.label), lang) || t.label.contains(languageDisplayName(lang), true) || t.label.contains(lang, true)
    }

    private suspend fun chooseSubtitle() = choosing.withLock { pickSubtitles(); betterSubtitle() }

    /** Subtitles in your language come on by themselves: the file's own if it has them, else an addon's. */
    private suspend fun pickSubtitles() {
        val lang = preferredSubtitleLanguage()
        if (lang.isBlank() || activeAddon != null || ownSubtitleChosen) return
        attachedIn(lang)?.let { pickedForYou = it; selectAddon(it); return }
        if (!tracksKnown() || activeAddon != null || ownSubtitleChosen) return // (or you've picked one meanwhile)
        val own = ownIn(lang)
        if (own != null) { engine?.subpictures()?.setTrack(own.id); tracksVersion.intValue++; return }
        val read = subtitles.inLanguage(lang).take(2).firstOrNull { loadSub(it) } ?: subtitles.best(lang)?.takeIf { loadSub(it) }
        if (read == null) {
            // Those of the film that don't say what they're in may well be yours.
            val unnamed = embeddedSubtitleTracks().takeIf { l -> l.none { it.selected } }?.firstOrNull { knownLanguage(languageOf(it.label)) == null }
            if (unnamed != null && activeAddon == null && !ownSubtitleChosen && app.kinostash.android.player.NothingToRead.mayBeYours(req)) { engine?.subpictures()?.setTrack(unnamed.id); tracksVersion.intValue++ }
            return
        }
        if (activeAddon == null && !ownSubtitleChosen && preferredSubtitleLanguage() == lang) { pickedForYou = read; selectAddon(read) }
    }

    /** The one that came on by itself gives way to one that's timed better for this copy. (Not one you picked, or have re-timed.) */
    private suspend fun betterSubtitle() {
        val lang = preferredSubtitleLanguage()
        fun mayChange() = activeAddon != null && activeAddon == pickedForYou && subtitleDelayMs.intValue == Core.settings.subtitleDelayMs && preferredSubtitleLanguage() == lang
        if (lang.isBlank() || !mayChange()) return
        val best = subtitles.best(lang) ?: return
        if (best == activeAddon || !mayChange() || !loadSub(best) || !mayChange()) return
        pickedForYou = best; selectAddon(best)
    }

    /**
     * Waits until this copy plays and VLC has listed its tracks, however long a torrent takes to
     * start. False if another copy took its place.
     */
    private suspend fun tracksKnown(): Boolean {
        val url = currentUrl
        while (!opened) { delay(200); if (currentUrl != url) return false }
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
        val file = try { withTimeoutOrNull(10_000) { SubtitleFiles.file(sub) } } finally { loadingSubs.value = false }
        if (file == null) { failedSubs += sub; return false }
        keep(sub, file)
        attached.addIfAbsent(sub)
        tracksVersion.intValue++
        return true
    }

    private fun keep(sub: SubtitleItem, file: SubtitleFile) {
        attachedCues[sub] = file.lines
        file.script?.let { s -> runCatching { scripts[sub] = File.createTempFile("sub", ".ass", File(Core.platform.cacheDir, "styled").apply { mkdirs() }).apply { writeText(s); deleteOnExit() } } }
    }

    /** Draw this addon subtitle from now on. */
    private suspend fun selectAddon(sub: SubtitleItem) {
        val lines = attachedCues[sub] ?: SubtitleFiles.file(sub)?.also { keep(sub, it) }?.lines ?: run { failedSubs += sub; attached -= sub; return }
        activeCues = lines
        activeAddon = sub
        ownSubtitleChosen = false
        engine?.subpictures()?.setTrack(-1) // don't also show a built-in track
        if (scripts.containsKey(sub)) drawnByVlc(sub)
        tracksVersion.intValue++
    }

    /** Let VLC show [sub] as it was made, once the film is open; until then (or if it can't) we show its words. */
    private fun drawnByVlc(sub: SubtitleItem) {
        val which = copy
        scope.launch {
            while (!opened) { delay(50); if (copy != which) return@launch }
            handing.withLock {
                if (copy != which || activeAddon != sub) return@launch
                val known = scriptTracks[sub]
                if (known != null) engine?.subpictures()?.setTrack(known) else {
                    val before = subtitleIds(); tracksBefore = before
                    // (Chosen as it comes in: what's on at that moment would be missing otherwise.)
                    val added = engine?.media()?.addSlave(uk.co.caprica.vlcj.media.MediaSlaveType.SUBTITLE, scripts[sub]!!.toPath().toUri().toASCIIString(), true) == true
                    val id = if (!added) null else (1..50).firstNotNullOfOrNull { delay(60); (subtitleIds() - before).firstOrNull() }
                    if (copy != which) return@launch
                    if (id != null) scriptTracks[sub] = id
                    tracksBefore = null
                    if (id == null) return@launch
                }
                if (activeAddon == sub) { activeCues = emptyList(); cues.value = emptyList() }
                else engine?.subpictures()?.setTrack(if (ownSubtitleChosen) ownTrack else -1) // you've chosen something else meanwhile
            }
            tracksVersion.intValue++
        }
    }

    private fun subtitleIds(): Set<Int> = mp?.subpictures()?.trackDescriptions().orEmpty().mapTo(HashSet()) { it.id() }.apply { remove(-1) }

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
        mp?.subpictures()?.trackDescriptions().orEmpty().filter { it.id() >= 0 && it.id() !in scriptTracks.values && tracksBefore?.contains(it.id()) != false }
            .map { Track(it.id(), it.description() ?: "Track ${it.id()}", activeAddon == null && mp?.subpictures()?.track() == it.id()) }

    fun subtitleTracks(): List<Track> {
        val loaded = attached.toList(); val names = subtitles.names(loaded)
        return embeddedSubtitleTracks() + loaded.mapIndexed { i, s -> Track(-100 - i, names[i], activeAddon == s, s) }
    }

    /** The subtitle language for this video: what you picked for this show, else the default ("" = off). */
    private fun preferredSubtitleLanguage(): String =
        app.kinostash.android.player.TrackMemory.subtitles(req.metaId)?.let { if (it == app.kinostash.android.player.TrackMemory.OFF) "" else it } ?: Core.settings.subtitleLanguage

    /** Once VLC lists the tracks: the sound you want for this title, not a dub that happens to come first in the file. */
    private suspend fun applyRememberedAudio() {
        val wanted = app.kinostash.android.player.Sound.tracks(req.metaId).ifEmpty { return }
        if (!tracksKnown()) return
        fun Track.says(code: String) = OfflineSubtitles.sameLanguage(app.kinostash.android.player.languageCode(languageOf(label)), code) || label.contains(languageDisplayName(code), true) || label.contains(code, true)
        val tracks = audioTracks()
        val right = wanted.firstNotNullOfOrNull { l -> tracks.filter { it.says(l) }.ifEmpty { null } } ?: return
        if (right.none { it.selected }) { engine?.audio()?.setTrack(right.first().id); tracksVersion.intValue++ }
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
            t == null -> { ownSubtitleChosen = false; activeAddon = null; activeCues = emptyList(); cues.value = emptyList(); engine?.subpictures()?.setTrack(-1) }
            t.addon != null -> { pickedForYou = null; scope.launch { selectAddon(t.addon) } }
            else -> { ownSubtitleChosen = true; ownTrack = t.id; activeAddon = null; activeCues = emptyList(); cues.value = emptyList(); engine?.subpictures()?.setTrack(t.id) }
        }
        tracksVersion.intValue++
    }

    fun audioTracks(): List<Track> =
        mp?.audio()?.trackDescriptions().orEmpty().filter { it.id() >= 0 }
            .map { Track(it.id(), it.description() ?: "Track ${it.id()}", mp?.audio()?.track() == it.id()) }

    fun selectAudio(t: Track) {
        engine?.audio()?.setTrack(t.id); tracksVersion.intValue++
        languageOf(t.label).takeIf { it.isNotBlank() && it != t.label }?.let { app.kinostash.android.player.TrackMemory.rememberAudio(req.metaId, it) }
    }

    /** Shift subtitles (addon ones by our renderer, built-in ones and those with a look of their own through VLC). */
    fun changeSubtitleDelay(deltaMs: Int) {
        subtitleDelayMs.intValue += deltaMs
        applyDelay()
    }
    private fun applyDelay() { engine?.subpictures()?.setDelay(subtitleDelayMs.intValue * 1000L) }

    // --- Playback ----------------------------------------------------------------------------

    /** What you want: playing (also while it loads or buffers), or paused. */
    var wantsPlay by mutableStateOf(true)
        private set

    fun play() {
        if (error.value != null && !engineMissing.value) return retry()
        wantsPlay = true
        handedOver = false
        engine?.controls()?.setPause(false)
    }
    fun pause() { if (wantsPlay) pausedAt = System.currentTimeMillis(); wantsPlay = false; keyPausedAt = 0; engine?.controls()?.setPause(true) }
    fun togglePlay() { if (wantsPlay && error.value == null) pause() else play() }

    /** The player's window is the one in front. */
    @Volatile var inFront = false
    /** When it was paused with a media key; 0 when it was paused by anything else. */
    @Volatile private var keyPausedAt = 0L

    /** A media key of the keyboard or headset (see [MediaKeys]). */
    fun pressed(key: MediaKeys.Key) {
        val step = Core.settings.seekStepSec * 1000L
        when (key) {
            MediaKeys.Key.PLAY_PAUSE -> { togglePlay(); if (!wantsPlay) keyPausedAt = System.currentTimeMillis() }
            MediaKeys.Key.STOP -> { pause(); keyPausedAt = System.currentTimeMillis() }
            MediaKeys.Key.NEXT -> app.kinostash.android.player.pressedNext(upNext, skip.value, where(), durationMs.longValue, ::seekTo) { seekBy(step) }
            MediaKeys.Key.PREVIOUS -> seekBy(-step)
        }
    }

    // --- Watch party -------------------------------------------------------------------------

    val party = mutableStateOf<app.kinostash.android.groups.PartySession?>(null)
    /** Series: the next episode, offered at the end. Playing it replaces this session. (Made right away: the window is drawn while the loop below already asks for it.) */
    val upNext = app.kinostash.android.player.UpNext(initial, scope, { party.value }) { if (DesktopPlayer.session.value === this) DesktopPlayer.closeAll() }

    private val partyPlayer = object : app.kinostash.android.groups.PartyPlayer {
        override fun positionMs() = where()
        override fun isPlaying() = wantsPlay
        // (A film that can't be played isn't something to wait for.)
        override fun isBuffering() = error.value == null && (isBuffering.value || !opened || !arrived && wantsPlay)
        override fun isLoaded() = mp != null && opened && error.value == null && (durationMs.longValue > 0 || live.value)
        override fun isOver() = over
        override fun isLive() = live.value
        override fun play() { wantsPlay = true; engine?.controls()?.setPause(false) }
        override fun pause() { this@PlayerSession.pause() }
        override fun seekTo(ms: Long) { skip.value?.appSeek(); goTo(ms) }
        // (A live channel is where it is: everyone's counts from another moment.)
        override fun setRate(rate: Float) { engine?.controls()?.setRate(if (live.value) 1f else rate) }
    }

    private fun attachParty(ref: app.kinostash.android.groups.PartyRef) {
        party.value?.stop()
        if (speed.floatValue != 1f) { speed.floatValue = 1f; engine?.controls()?.setRate(1f) }
        party.value = app.kinostash.android.groups.PartySession(
            ref, partyPlayer, scope, // (Not when you're going to sleep after this episode.)
            onNext = { if (!app.kinostash.android.player.SleepTimer.stopsAfterEpisode) Core.appScope.launch(Dispatchers.Main) { app.kinostash.android.groups.WatchParties.join(ref.groupId) } },
        ).also { it.start() }
    }

    private fun leaveParty() { party.value?.stop(); party.value = null }

    /** Turn what's playing into a watch party in [groupId] (you host it). */
    fun startParty(groupId: String) {
        val ref = app.kinostash.android.groups.WatchParties.start(groupId, req, where(), wantsPlay, lobby = true)
        req = req.copy(party = ref)
        attachParty(ref)
    }
    fun seekBy(deltaMs: Long) { if (mp != null) seekTo(where() + deltaMs) }
    /** Say what went wrong in plain words, and note it in the problem log (Settings → About). */
    private fun showProblem(code: String) {
        val torrent = req.stream?.infoHash != null && online
        val p = beingRepaired(code) ?: app.kinostash.android.data.PlaybackProblem.explain(code, null, torrent = torrent, local = !online)
        problem.value = p
        error.value = p.title
        app.kinostash.android.data.ProblemLog.record(
            "Player (Windows)",
            "${p.title} [${p.code}] · ${req.metaType} ${req.videoId} · ${if (!online) "downloaded" else if (torrent) "torrent" else "link"} · ${status.value ?: ""}",
        )
    }

    /** A download that can't be played on as it is: it's put right first, and goes on by itself then. Null: there's nothing to be done about it. */
    private fun beingRepaired(code: String): app.kinostash.android.data.PlaybackProblem? {
        val id = fromDownload?.takeIf { !awaited } ?: return null
        val said = OfflineDownloads.repairFirst(id, openedAs, code) ?: return null
        awaited = true
        val here = starts
        scope.launch {
            OfflineDownloads.untilRepaired(id)
            if (starts == here && error.value != null) retry(byHand = false)
        }
        return said
    }

    /** Try the same source again from where it stopped. Yours ([byHand]) plays; by itself, a paused film stays paused. */
    fun retry(byHand: Boolean = true) {
        val pos = where()
        error.value = null; problem.value = null
        if (byHand && party.value == null) wantsPlay = true
        scope.launch { start(resumeAt = pos.takeIf { it > 0 }) }
    }

    /** You jump there (and in a watch party everyone with you). */
    fun seekTo(ms: Long) { goTo(ms)?.let { party.value?.jumped(it) } }

    private fun goTo(ms: Long): Long? {
        if (live.value) return null
        val d = durationMs.longValue
        val to = if (d > 1_000) ms.coerceIn(0, d - 1_000) else ms.coerceAtLeast(0)
        if (!arrived) startAt = to
        engine?.controls()?.setTime(to)
        positionMs.longValue = to
        return to
    }
    fun startOver() { seekTo(0); resumedFrom.longValue = 0 }
    fun setSpeed(v: Float) {
        if (party.value != null) { if (v != 1f) Core.platform.toast("In a watch party everyone watches at normal speed"); return }
        speed.floatValue = v; engine?.controls()?.setRate(v); app.kinostash.android.player.TrackMemory.rememberSpeed(req.metaId, v)
    }
    private var volumeJob: Job? = null

    fun setVolume(v: Int) {
        volume.intValue = v.coerceIn(0, 200)
        engine?.audio()?.setVolume(volume.intValue)
        if (muted.value && volume.intValue > 0) toggleMute() // louder or softer: you want to hear it
        volumeJob?.cancel()
        volumeJob = scope.launch { delay(800); keepVolume() }
    }
    /** For the next film. (Not silence: that would look like a film without sound.) */
    private fun keepVolume() { volume.intValue.takeIf { it > 0 && it != Core.settings.playerVolume }?.let { Core.settings.playerVolume = it } }
    fun toggleMute() { val m = !muted.value; engine?.audio()?.setMute(m); muted.value = m }
    fun nextFit() { fit.value = fit.value.next; app.kinostash.android.player.TrackMemory.rememberFit(req.metaId, fit.value.kept) }

    /** Another copy getting ready while this one plays on. */
    val copyChange = app.kinostash.android.player.CopyChange(scope, object : app.kinostash.android.player.CopyChange.Film {
        override val positionMs get() = where()
        override val durationMs get() = this@PlayerSession.durationMs.longValue
        override val playing get() = wantsPlay
        override val shows get() = opened && arrived && error.value == null && !live.value
        override val waiting get() = isBuffering.value
        override suspend fun address(stream: StreamItem) = DesktopPlayer.resolveUrl(req.copy(stream = stream, filePath = null, downloadId = null))
        override fun change(stream: StreamItem, byHand: Boolean) = switchSource(stream, byHand)
        override fun stay(stream: StreamItem, why: app.kinostash.android.player.CopyChange.Why) {
            app.kinostash.android.player.TrackMemory.rememberQuality(req.metaId, req.source?.videoQuality)
            Core.platform.toast(app.kinostash.android.player.CopyChange.staying(stream, req.source, why), long = true)
        }
        override suspend fun drop(hash: String) = app.kinostash.android.player.TorrentSwarm.forget(hash, req.stream?.infoHash)
    }, readsExtras = true)

    /** The copy you picked last ([StreamItem.key]). */
    private var picked: String? = initial.stream?.key.takeIf { initial.byHand }

    /** Another copy, picked from the list, by its quality or by itself: the show goes on in that quality. This one plays on until it's ready. */
    fun pickSource(stream: StreamItem) {
        picked = stream.key
        app.kinostash.android.player.TrackMemory.rememberQuality(req.metaId, stream.videoQuality)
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
        if (byHand && party.value == null) wantsPlay = true
        engine?.controls()?.stop()
        ownSubtitleChosen = false // the other copy has its own subtitles: pick from those afresh
        endedEarlyAt = -1
        req = req.copy(stream = stream, filePath = null, downloadId = null)
        subtitles.copyIs(req)
        app.kinostash.android.player.notePlayed(req, stream, byHand || stream.key == picked)
        isBuffering.value = true
        status.value = "Switching source…"
        scope.launch { start(resumeAt = pos) }
    }

    /** It plays in another app (until you play it here again). */
    @Volatile private var handedOver = false

    fun openExternally() {
        val url = currentUrl ?: return
        pause()
        handedOver = true
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val vlc = if (isWindows) listOf("${System.getenv("ProgramFiles")}\\VideoLAN\\VLC\\vlc.exe").firstOrNull { File(it).exists() }
        else listOf("/usr/bin/vlc", "/snap/bin/vlc").firstOrNull { File(it).exists() }
        val file = File(url).takeIf { it.isFile }
        if (vlc != null) ProcessBuilder(vlc, "--start-time=${positionMs.longValue / 1000}", url).start()
        else if (file != null) (Core.device as DesktopPlatform).openFile(file) else Core.platform.openUrl(url)
    }

    private fun saveProgress(force: Boolean = false, pos: Long = lastSeen) {
        val dur = durationMs.longValue
        if (!opened || live.value || dur <= 0) return
        Core.history.update(
            WatchEntry(req.videoId, req.metaId, req.metaType, req.metaName, req.poster, req.label, pos, dur, System.currentTimeMillis()),
            force = force,
        )
        req.downloadId?.let { OfflineDownloads.savePosition(it, if (dur - pos < 60_000) 0 else pos) }
    }

    /** What this film needs for itself: the screen kept on, the media keys, the connection when it streams. Nothing more once it's closed. */
    @Synchronized
    private fun claim(screen: Boolean, keys: Boolean) {
        KeepAwake.set(screen && !closed)
        MediaKeys.hold(keys && !closed)
        if (closed) makeWay.end() else makeWay.update(online && !Unfinished.isHere(this), wantsPlay || handedOver)
    }

    fun close() {
        closed = true
        claim(screen = false, keys = false)
        party.value?.stop()
        runCatching { saveProgress(force = true); keepVolume() }
        // A downloaded video's resume point is kept with the download: write it now (nothing else
        // may save the downloads list before the app closes).
        runCatching { OfflineDownloads.store.flush(force = true) }
        recoveryWatch?.cancel()
        scope.cancel()
        DesktopPlayer.films?.playing(this, null)
        Reserve.leave(this)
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
        // (Only then does it let go of its file, which may be waiting to be deleted or moved.)
        Thread { runCatching { engine?.controls()?.stop(); engine?.release(); factory?.release() }; OfflineDownloads.setWatching(this, null); Unfinished.watch(this, null); scripts.values.forEach { it.delete() } }.start()
    }

    /** Settings changed in the style panel: the built-in subtitles' style applies from the next video. */
    fun styleChanged() { subStyleVersion.intValue++ }

    // Last, so that everything above is there before any of this runs.
    init {
        // You leave Wi-Fi for a phone's hotspot: on with a copy that fits, if that's what you want.
        scope.launch {
            MobileData.whileOn(object : MobileData.Film {
                override val request get() = req
                override val streams get() = online && opened && arrived && error.value == null
                override val left get() = this@PlayerSession.durationMs.longValue.let { if (it > 0) (1 - where().toFloat() / it).coerceIn(0f, 1f) else 1f }
                override fun change(to: StreamItem) = copyChange.to(to)
            })
        }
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
        initial.party?.let { ref -> scope.launch { attachParty(ref) } }
        scope.launch {
            var waitingSince = 0L
            while (isActive) {
                if (mp != null) {
                    val t = where()
                    positionMs.longValue = t
                    durationMs.longValue.let { d -> hereMs.longValue = if (d > 0) (Unfinished.upTo(this@PlayerSession, t.toFloat() / d) ?: Reserve.upTo(this@PlayerSession, t.toFloat() / d))?.let { (it * d).toLong() } ?: 0 else 0 }
                    upNext.onProgress(t, durationMs.longValue, wantsPlay)
                    skip.value?.onProgress(t, durationMs.longValue)
                    if (app.kinostash.android.player.SleepTimer.consumeIfDue() && wantsPlay) {
                        leaveParty() // the others go on without you
                        withContext(Dispatchers.Main) { pause() }
                        Core.platform.toast("Sleep timer: paused")
                    }
                    if (activeCues.isNotEmpty()) cues.value = if (arrived) SubtitleParser.at(activeCues, t - subtitleDelayMs.intValue) else emptyList()
                }
                val now = System.currentTimeMillis()
                // The screen stays on while it plays, and for a while as it loads or waits.
                val on = wantsPlay && error.value == null
                waitingSince = if (!on || (isPlaying.value && !isBuffering.value)) 0L else if (waitingSince == 0L) now else waitingSince
                claim(
                    screen = on && (waitingSince == 0L || now - waitingSince < LOADING_AWAKE_MS),
                    keys = on || inFront || now - keyPausedAt < KEY_PAUSE_MS,
                )
                delay(200)
            }
        }
        scope.launch { while (isActive) { delay(5_000); saveProgress() } }
    }
}
