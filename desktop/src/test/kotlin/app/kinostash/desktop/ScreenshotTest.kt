package app.kinostash.desktop

import app.kinostash.android.ui.PartyStartView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import app.kinostash.android.Core
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.ui.Bg
import app.kinostash.android.ui.KinostashTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Renders the shared (Android) screens to PNGs at phone size, headless, with real addon data and
 * some sample downloads and history. For looking at UI changes without a phone.
 * Opt-in: KS_SHOTS=/some/dir ./gradlew :desktop:test --tests '*ScreenshotTest*'
 * (KS_SHOTS_ONLY=home,detail limits which screens are drawn).
 */
class ScreenshotTest {
    private val out = System.getenv("KS_SHOTS")?.let(::File)
    private val only = System.getenv("KS_SHOTS_ONLY")?.split(',')?.map { it.trim() }?.toSet()

    private fun shot(
        name: String, seconds: Int = 8, widthDp: Int = 412, heightDp: Int = 900,
        accent: app.kinostash.android.ui.AccentColor = app.kinostash.android.ui.AccentColor.AMBER,
        background: app.kinostash.android.ui.BackgroundStyle = app.kinostash.android.ui.BackgroundStyle.DARK,
        textSize: app.kinostash.android.ui.TextSize = app.kinostash.android.ui.TextSize.DEFAULT,
        highContrast: Boolean = false,
        boldText: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        if (only != null && name !in only) return
        app.kinostash.android.ui.Appearance.accent = accent
        app.kinostash.android.ui.Appearance.background = background
        app.kinostash.android.ui.Appearance.textSize = textSize
        app.kinostash.android.ui.Appearance.highContrast = highContrast
        app.kinostash.android.ui.Appearance.boldText = boldText
        val density = 2f
        val scene = ImageComposeScene((widthDp * density).toInt(), (heightDp * density).toInt(), Density(density)) {
            // Like the app's Scaffold: background colour and the light content colour.
            KinostashTheme { androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = Bg) { content() } }
        }
        val start = System.nanoTime()
        // Let loads finish: render frames for a while (network results, images, animations).
        repeat(seconds * 10) { scene.render(System.nanoTime() - start); Thread.sleep(100) }
        val img = scene.render(System.nanoTime() - start)
        File(out, "$name.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        println("shot: $name")
    }

    @Test fun screens() {
        assumeTrue("set KS_SHOTS to a folder to draw screenshots", out != null)
        out!!.mkdirs()
        val platform = TestPlatform("shots")
        seed(platform.filesDir)
        Core.init(platform)
        Core.player = object : PlayerLauncher {
            override fun play(req: PlayRequest) {}
            override fun playDownload(d: app.kinostash.android.downloads.DownloadItem) {}
        }
        Core.server = object : app.kinostash.android.server.StreamingServer {
            override val state = kotlinx.coroutines.flow.MutableStateFlow<app.kinostash.android.server.ServerState>(app.kinostash.android.server.ServerState.Ready("v4.21.1"))
            override val pendingUpdate = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
            override val logFile = File(platform.filesDir, "server.log")
            override suspend fun ensureRunning() {}
        }
        OfflineDownloads.init()
        // Shows whose next episodes download by themselves: one coming up, one without a good copy yet, one off.
        platform.prefs("downloads").edit().putInt("smart_ahead", 1).apply()
        app.kinostash.android.downloads.SmartDownloads.followed.run {
            val now = System.currentTimeMillis(); val day = 24 * 3600_000L
            fun add(id: String, name: String, next: String?, at: Long, off: Boolean = false) {
                finished(id, "series", name, "$id:1:1", now); update(id) { it.copy(next = next, nextAt = at, checkAt = now + 9 * day, off = off) }
            }
            add("s1", "Severance", "S3E4", now + 3 * day); add("s2", "The Last of Us", "S3E1", now - 3 * 3600_000L)
            add("s3", "Slow Horses", null, 0); add("s4", "The Bear", "S5E2", now + day, off = true)
        }
        kotlinx.coroutines.runBlocking { runCatching { Core.addons.installFirst() } }

        shot("home", 12) { app.kinostash.android.ui.HomeScreen(onOpen = { _, _ -> }) }
        shot("search", 8) { app.kinostash.android.ui.PendingSearch.query = "batman"; app.kinostash.android.ui.HomeScreen(onOpen = { _, _ -> }) }
        shot("skeleton-phone", 1) { app.kinostash.android.ui.DetailSkeleton(wide = false) }
        shot("skeleton-desktop", 1, widthDp = 1280, heightDp = 760) { app.kinostash.android.ui.DetailSkeleton(wide = true) }
        shot("detail-series", 10) { app.kinostash.android.ui.DetailScreen("series", "tt0903747", onBack = {}, onPickVideo = {}) }
        shot("detail-movie", 10) { app.kinostash.android.ui.DetailScreen("movie", "tt0111161", onBack = {}, onPickVideo = {}) }
        shot("streams", 15) { app.kinostash.android.ui.StreamsScreen("movie", "tt0111161", "tt0111161", onBack = {}, onOpenDownloads = {}) }
        shot("catalog", 10) { app.kinostash.android.ui.CatalogScreen("https://v3-cinemeta.strem.io/manifest.json|movie|top#movie", "Comedy", onBack = {}, onOpen = { _, _ -> }) }
        shot("narrow-catalog", 10, widthDp = 320, heightDp = 760, textSize = app.kinostash.android.ui.TextSize.LARGEST) { app.kinostash.android.ui.CatalogScreen("https://v3-cinemeta.strem.io/manifest.json|movie|top#movie", "Comedy", onBack = {}, onOpen = { _, _ -> }) }
        shot("narrow-settings-general", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.GENERAL) } }
        shot("narrow-settings-home", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.HOME) } }
        shot("narrow-settings-player", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.PLAYER) } }
        shot("narrow-settings-subtitles", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.SUBTITLES) } }
        shot("narrow-settings-downloads", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.DOWNLOADS) } }
        shot("narrow-settings-library", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.LIBRARY) } }
        shot("narrow-settings-account", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.ACCOUNT) } }
        shot("settings-addons-phone", 4, heightDp = 900) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.ADDONS) } }
        shot("narrow-settings-addons", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.ADDONS) } }
        shot("narrow-settings-server", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.SERVER) } }
        shot("narrow-settings-about", 4, widthDp = 320, heightDp = 1500, textSize = app.kinostash.android.ui.TextSize.LARGEST) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.ABOUT) } }
        shot("downloads", 4) { app.kinostash.android.ui.DownloadsScreen() }
        shot("settings-downloads", 2, heightDp = 1900) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.DOWNLOADS) } }
        shot("welcome", 2, heightDp = 860) { app.kinostash.android.ui.Welcome(preview = true) }
        shot("problem", 2, heightDp = 420) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), contentAlignment = androidx.compose.ui.Alignment.Center) {
                app.kinostash.android.ui.ProblemView(app.kinostash.android.data.PlaybackProblem.explain("ERROR_CODE_IO_UNSPECIFIED", null, torrent = true, local = false), onFix = {})
            }
        }
        shot("skip-pill", 2, heightDp = 220) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val sk = androidx.compose.runtime.remember { app.kinostash.android.player.SkipSession("tt2560140", "tt2560140:1:1", scope).also { it.segments.value = listOf(app.kinostash.android.player.SkipSegment(app.kinostash.android.player.SkipSegment.Kind.INTRO, 47_000, 137_000)) } }
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF203040))) {
                app.kinostash.android.player.SkipPill(sk, 60_000, 1_540_000, upNextShowing = false, onSeek = {}, modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd).padding(24.dp))
            }
        }
        shot("library", 6) { app.kinostash.android.ui.LibraryScreen(onOpen = { _, _ -> }) }
        shot("settings", 3) { app.kinostash.android.ui.SettingsScreen() }
        shot("settings-addons", 6) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.ADDONS) } }
        shot("settings-server", 3) { androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.SERVER) } }
        shot("upnext", 6, widthDp = 900, heightDp = 420) {
            val u = remember {
                app.kinostash.android.player.UpNext(
                    app.kinostash.android.player.PlayRequest(null, "x", "movie", "tt0903747", "tt0903747:1:3", "Breaking Bad", null, null),
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
                ).apply {
                    val v = app.kinostash.android.data.Video("tt0903747:1:4", "Cancer Man", 1, 4, null, "https://episodes.metahub.space/tt0903747/1/4/w780.jpg", "Walter finally tells his family that he has cancer. Meanwhile, the DEA believes Albuquerque has a new, big-time player to worry about.")
                    next.value = app.kinostash.android.data.MetaDetail("tt0903747", "series", "Breaking Bad", null, "https://images.metahub.space/background/medium/tt0903747/img", null, null, null, null, emptyList(), null, listOf(v)) to v
                    countdown.value = 7
                }
            }
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF203040))) { app.kinostash.android.player.UpNextCard(u, Modifier.align(androidx.compose.ui.Alignment.BottomEnd).padding(24.dp)) }
        }
        shot("settings-general-mocha", 3, heightDp = 1400, background = app.kinostash.android.ui.BackgroundStyle.MOCHA, accent = app.kinostash.android.ui.AccentColor.SAND) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.GENERAL) } }
        shot("settings-general", 3) { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) { app.kinostash.android.ui.SettingsPageContent(app.kinostash.android.ui.SettingsPage.GENERAL) } }
        // The same screens in other looks.
        shot("theme-teal-midnight", 10, accent = app.kinostash.android.ui.AccentColor.TEAL, background = app.kinostash.android.ui.BackgroundStyle.MIDNIGHT) {
            app.kinostash.android.ui.DetailScreen("series", "tt0903747", onBack = {}, onPickVideo = {})
        }
        shot("theme-rose-black", 10, accent = app.kinostash.android.ui.AccentColor.ROSE, background = app.kinostash.android.ui.BackgroundStyle.BLACK) {
            app.kinostash.android.ui.LibraryScreen(onOpen = { _, _ -> })
        }
        shot("text-largest-home", 12, textSize = app.kinostash.android.ui.TextSize.LARGEST) { app.kinostash.android.ui.HomeScreen(onOpen = { _, _ -> }) }
        shot("text-largest-detail", 10, textSize = app.kinostash.android.ui.TextSize.LARGEST) { app.kinostash.android.ui.DetailScreen("movie", "tt0111161", onBack = {}, onPickVideo = {}) }
        shot("groups", 3) { app.kinostash.android.ui.GroupsScreen() }
        shot("root", 10) { app.kinostash.android.ui.Root() }
        // Desktop pages, at window size.
        shot("desktop-board", 12, widthDp = 1200, heightDp = 760) { app.kinostash.desktop.ui.BoardPage(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-topbar-narrow", 4, widthDp = 640, heightDp = 80) { app.kinostash.desktop.ui.TopBar(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-topbar-wide", 4, widthDp = 1100, heightDp = 80) { app.kinostash.desktop.ui.TopBar(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-downloads", 4, widthDp = 1200, heightDp = 760) { app.kinostash.desktop.ui.DownloadsPage() }
        // Overflow check: the smallest sizes people use, and the largest text.
        val L = app.kinostash.android.ui.TextSize.LARGEST
        shot("desktop-detail-movie-narrow", 12, widthDp = 960, heightDp = 760) { app.kinostash.desktop.ui.DetailPage(remember { app.kinostash.desktop.ui.DesktopNav() }, "movie", "tt0111161") }
        shot("desktop-detail-series-narrow", 12, widthDp = 960, heightDp = 760) { app.kinostash.desktop.ui.DetailPage(remember { app.kinostash.desktop.ui.DesktopNav() }, "series", "tt0903747") }
        shot("desktop-detail-movie-wide", 12, widthDp = 1400, heightDp = 860) { app.kinostash.desktop.ui.DetailPage(remember { app.kinostash.desktop.ui.DesktopNav() }, "movie", "tt0111161") }
        shot("desktop-board-narrow", 12, widthDp = 900, heightDp = 700) { app.kinostash.desktop.ui.BoardPage(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-downloads-narrow", 4, widthDp = 900, heightDp = 700) { app.kinostash.desktop.ui.DownloadsPage() }
        shot("desktop-library-narrow", 8, widthDp = 900, heightDp = 700, textSize = L) { app.kinostash.desktop.ui.LibraryPage(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-library-wide", 8, widthDp = 1400, heightDp = 760) { app.kinostash.desktop.ui.LibraryPage(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-discover-narrow", 10, widthDp = 900, heightDp = 700, textSize = L) { app.kinostash.desktop.ui.DiscoverPage(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-detail-seasons", 10, widthDp = 1280, heightDp = 760) { app.kinostash.desktop.ui.DetailPage(remember { app.kinostash.desktop.ui.DesktopNav() }, "series", "tt2560140") }
        fun seeAll(kind: String, link: String, option: String): @Composable () -> Unit = { app.kinostash.desktop.ui.DiscoverPage(remember { app.kinostash.desktop.ui.DesktopNav() }, app.kinostash.desktop.ui.Page(app.kinostash.desktop.ui.Page.Kind.DISCOVER, kind, link, option)) }
        shot("desktop-discover-anime", 10, widthDp = 1280, heightDp = 760, content = seeAll("anime", "kinostash:anime|anime|seasons", ""))
        shot("desktop-discover-new", 10, widthDp = 1280, heightDp = 760, content = seeAll("movie", "https://v3-cinemeta.strem.io/manifest.json|movie|year#movie", "2026"))
        shot("catalog-anime", 10) { app.kinostash.android.ui.CatalogScreen("kinostash:anime|anime|seasons", null, onBack = {}, onOpen = { _, _ -> }) }
        shot("home-anime", 12) { app.kinostash.android.ui.HomeTabs.current = "anime"; app.kinostash.android.ui.HomeScreen(onOpen = { _, _ -> }) }
        shot("desktop-board-anime", 14, widthDp = 1200, heightDp = 1100) { app.kinostash.android.ui.HomeTabs.current = "anime"; app.kinostash.desktop.ui.BoardPage(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-calendar-narrow", 8, widthDp = 900, heightDp = 700, textSize = L) { app.kinostash.desktop.ui.CalendarPage(remember { app.kinostash.desktop.ui.DesktopNav() }) }
        shot("desktop-settings-narrow", 6, widthDp = 900, heightDp = 900, textSize = L) { app.kinostash.desktop.ui.SettingsPage() }
        shot("desktop-addons-narrow", 6, widthDp = 900, heightDp = 700, textSize = L) { app.kinostash.desktop.ui.AddonsPage() }
        shot("desktop-search-narrow", 10, widthDp = 900, heightDp = 700, textSize = L) { app.kinostash.desktop.ui.SearchPage(remember { app.kinostash.desktop.ui.DesktopNav() }, "breaking") }
        shot("narrow-search", 10, widthDp = 320, heightDp = 1100, textSize = L) { app.kinostash.android.ui.PendingSearch.query = "breaking"; app.kinostash.android.ui.HomeScreen(onOpen = { _, _ -> }) }
        shot("narrow-home", 12, widthDp = 320, heightDp = 760, textSize = L) { app.kinostash.android.ui.HomeScreen(onOpen = { _, _ -> }) }
        shot("narrow-detail-movie", 10, widthDp = 320, heightDp = 900, textSize = L) { app.kinostash.android.ui.DetailScreen("movie", "tt0111161", onBack = {}, onPickVideo = {}) }
        shot("narrow-detail-series", 10, widthDp = 320, heightDp = 1200, textSize = L) { app.kinostash.android.ui.DetailScreen("series", "tt0903747", onBack = {}, onPickVideo = {}) }
        shot("narrow-streams", 15, widthDp = 320, heightDp = 900, textSize = L) { app.kinostash.android.ui.StreamsScreen("movie", "tt0111161", "tt0111161", onBack = {}, onOpenDownloads = {}) }
        shot("narrow-downloads", 4, widthDp = 320, heightDp = 900, textSize = L) { app.kinostash.android.ui.DownloadsScreen() }
        shot("contrast-downloads", 4, highContrast = true) { app.kinostash.android.ui.DownloadsScreen() }
        shot("contrast-desktop-detail", 12, widthDp = 1200, heightDp = 760, highContrast = true) { app.kinostash.desktop.ui.DetailPage(remember { app.kinostash.desktop.ui.DesktopNav() }, "series", "tt0903747") }
        shot("contrast-streams", 15, highContrast = true) { app.kinostash.android.ui.StreamsScreen("movie", "tt0111161", "tt0111161", onBack = {}, onOpenDownloads = {}) }
        shot("select-bar", 6, heightDp = 420) {
            androidx.compose.foundation.layout.Column {
                androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.padding(16.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                    listOf("tt0111161" to true, "tt0468569" to false).forEach { (id, on) ->
                        androidx.compose.foundation.layout.Box {
                            app.kinostash.android.ui.Poster("https://images.metahub.space/poster/medium/$id/img", "Title", null, width = 108.dp) {}
                            app.kinostash.android.ui.SelectMark(on, androidx.compose.ui.Modifier.size(108.dp, 162.dp))
                        }
                    }
                }
                app.kinostash.android.ui.SelectionBar(setOf("a", "b"), listOf("a", "b", "c"), {}, {})
            }
        }
        shot("rating", 7, heightDp = 160) {
            app.kinostash.android.Core.ratings.set("tt-shot", 7)
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) {
                app.kinostash.android.ui.RatingStars("tt-shot")
                app.kinostash.android.ui.RatingStars("tt-none")
            }
        }
        shot("bold-detail", 10, boldText = true) { app.kinostash.android.ui.DetailScreen("movie", "tt0111161", onBack = {}, onPickVideo = {}) }
        shot("contrast-library", 6, highContrast = true) { app.kinostash.android.ui.LibraryScreen(onOpen = { _, _ -> }) }
        shot("contrast-detail", 10, highContrast = true) { app.kinostash.android.ui.DetailScreen("movie", "tt0111161", onBack = {}, onPickVideo = {}) }
        shot("narrow-library", 6, widthDp = 320, heightDp = 760, textSize = L) { app.kinostash.android.ui.LibraryScreen(onOpen = { _, _ -> }) }
        shot("narrow-settings", 3, widthDp = 320, heightDp = 900, textSize = L) { app.kinostash.android.ui.SettingsScreen() }
        shot("narrow-groups", 3, widthDp = 320, heightDp = 760, textSize = L) { app.kinostash.android.ui.GroupsScreen() }
        val loader: @androidx.compose.runtime.Composable () -> Unit = {
            app.kinostash.android.ui.CinemaLoader(
                art = "https://images.metahub.space/background/medium/tt1375666/img", logo = "https://images.metahub.space/logo/medium/tt1375666/img",
                name = "Inception", label = null, steps = app.kinostash.android.ui.LoadStage.steps(torrent = true, local = false), stage = 1,
                status = "Finding peers…", facts = listOf("2010 · 148 min · Action, Sci-Fi"), onCancel = {},
            )
        }
        shot("loader", 4, content = loader)
        shot("group-watchlist", 4, heightDp = 340) {
            fun w(id: String, name: String, votes: Int, by: String) = app.kinostash.android.groups.WatchItem("movie", id, name, "https://images.metahub.space/poster/medium/$id/img", by, "Ann", 0, (0 until votes).map { "m$it" }.toSet() + if (votes > 2) setOf(app.kinostash.android.Core.groups.myId) else emptySet())
            androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
                app.kinostash.android.ui.WatchlistSection("g", listOf(w("tt1375666", "Inception", 3, "x"), w("tt0111161", "The Shawshank Redemption", 1, "x"), w("tt0468569", "The Dark Knight", 0, "y")), host = false)
            }
        }
        shot("together", 4, heightDp = 400) {
            val eps = (1..2).flatMap { se -> (1..8).map { e -> app.kinostash.android.data.Video("tt0903747:$se:$e", "Episode $e", se, e, "2010-01-01T00:00:00.000Z", null) } }
            val m = app.kinostash.android.data.MetaDetail("tt0903747", "series", "Breaking Bad", null, null, null, null, null, null, emptyList(), null, eps)
            val me = app.kinostash.android.Core.groups.myId
            val t = app.kinostash.android.groups.TogetherShow("series", "tt0903747", "Breaking Bad", null, "x", app.kinostash.android.groups.Ep.of("tt0903747:1:4"),
                mapOf(me to app.kinostash.android.groups.Ep.of("tt0903747:2:1")!!, "ben" to app.kinostash.android.groups.Ep.of("tt0903747:1:6")!!))
            androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) { app.kinostash.android.ui.TogetherGroupCard(m, "g", "Couch crew", t, mapOf("ben" to "Ben")) }
        }
        shot("together-behind", 4, heightDp = 460) {
            val eps = (1..2).flatMap { se -> (1..8).map { e -> app.kinostash.android.data.Video("tt0903747:$se:$e", "Episode $e", se, e, "2010-01-01T00:00:00.000Z", null) } }
            val m = app.kinostash.android.data.MetaDetail("tt0903747", "series", "Breaking Bad", null, null, null, null, null, null, emptyList(), null, eps)
            val me = app.kinostash.android.Core.groups.myId
            val t = app.kinostash.android.groups.TogetherShow("series", "tt0903747", "Breaking Bad", null, "x", app.kinostash.android.groups.Ep.of("tt0903747:1:6"),
                mapOf(me to app.kinostash.android.groups.Ep.of("tt0903747:1:3")!!, "ben" to app.kinostash.android.groups.Ep.of("tt0903747:1:6")!!))
            androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) { app.kinostash.android.ui.TogetherGroupCard(m, "g", "Couch crew", t, mapOf("ben" to "Ben")) }
        }
        shot("movie-nights", 4, heightDp = 420) {
            val now = System.currentTimeMillis()
            fun night(id: String, title: String, imdb: String, at: Long) = app.kinostash.android.groups.MovieNight(
                id, app.kinostash.android.downloads.DownloadMeta(title, "https://images.metahub.space/poster/medium/$imdb/img", "movie", imdb, imdb, title), null, at, "x", "Ann")
            androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
                app.kinostash.android.ui.MovieNightsSection("g", listOf(night("1", "Inception", "tt1375666", now + 10 * 60_000), night("2", "The Shawshank Redemption", "tt0111161", now + 2 * 86_400_000L)), true,
                    mapOf("tt1375666" to app.kinostash.android.ui.MineDl(app.kinostash.android.downloads.DownloadStatus.COMPLETED, 100, "1", "Downloaded here"),
                        "tt0111161" to app.kinostash.android.ui.MineDl(app.kinostash.android.downloads.DownloadStatus.DOWNLOADING, 42, "2", "Downloading here · 42%")))
            }
        }
        shot("party-lobby", 4, widthDp = 900, heightDp = 420) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                loader()
                PartyStartView(app.kinostash.android.groups.PartySession.LobbyState(2, 3, listOf("Ben")), null, host = true)
            }
        }
        shot("party-countdown", 4, widthDp = 900, heightDp = 420) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) { loader(); PartyStartView(null, 3, host = true) }
        }
        shot("desktop-loader", 4, widthDp = 1200, heightDp = 700, content = loader)
        shot("desktop-downloads-tall", 4, widthDp = 1200, heightDp = 1300) { app.kinostash.desktop.ui.DownloadsPage() }
    }

    /** Sample downloads, history and library, written where the app reads them. */
    private fun seed(dir: File) {
        val now = System.currentTimeMillis()
        fun poster(id: String) = "https://images.metahub.space/poster/medium/$id/img"
        File(dir, "offline_downloads.json").writeText(
            """[
            {"id":"d1","title":"Breaking Bad · S1E1","subtitle":"1080P · 1.4 GB · Torrentio","poster":"${poster("tt0903747")}","metaType":"series","metaId":"tt0903747","videoId":"tt0903747:1:1","sourceUrl":"http://127.0.0.1:11470/a/1","infoHash":"a","fileIdx":1,"showName":"Breaking Bad","season":1,"episode":1,"episodeTitle":"Pilot","status":"COMPLETED","bytesDone":1400000000,"bytesTotal":1400000000,"addedAt":${now - 5000}},
            {"id":"d2","title":"Breaking Bad · S1E2","subtitle":"1080P · 1.3 GB · Torrentio","poster":"${poster("tt0903747")}","metaType":"series","metaId":"tt0903747","videoId":"tt0903747:1:2","sourceUrl":"http://127.0.0.1:11470/a/2","infoHash":"a","fileIdx":2,"showName":"Breaking Bad","season":1,"episode":2,"episodeTitle":"Cat's in the Bag...","status":"DOWNLOADING","bytesDone":600000000,"bytesTotal":1300000000,"addedAt":${now - 4000}},
            {"id":"d3","title":"The Shawshank Redemption","subtitle":"2160P · 12 GB · Torrentio","poster":"${poster("tt0111161")}","metaType":"movie","metaId":"tt0111161","videoId":"tt0111161","sourceUrl":"http://127.0.0.1:11470/b/0","infoHash":"b","fileIdx":0,"showName":"The Shawshank Redemption","status":"PAUSED","bytesDone":3000000000,"bytesTotal":12000000000,"addedAt":${now - 3000}},
            {"id":"d4","title":"Inception","subtitle":"720P · 1 GB","poster":"${poster("tt1375666")}","metaType":"movie","metaId":"tt1375666","videoId":"tt1375666","sourceUrl":"http://127.0.0.1:11470/c/0","infoHash":"c","fileIdx":0,"showName":"Inception","status":"FAILED","error":"No peers","bytesDone":0,"bytesTotal":0,"addedAt":${now - 2000}}
            ]""",
        )
        File(dir, "library.json").writeText(
            """[
            {"id":"tt0903747","type":"series","name":"Breaking Bad","poster":"${poster("tt0903747")}","addedAt":${now - 50000}},
            {"id":"tt0468569","type":"movie","name":"The Dark Knight","poster":"${poster("tt0468569")}","addedAt":${now - 40000}},
            {"id":"tt0111161","type":"movie","name":"The Shawshank Redemption","poster":"${poster("tt0111161")}","addedAt":${now - 30000}},
            {"id":"tt1375666","type":"movie","name":"Inception","poster":"${poster("tt1375666")}","addedAt":${now - 20000}},
            {"id":"tt0944947","type":"series","name":"Game of Thrones","poster":"${poster("tt0944947")}","addedAt":${now - 10000}}
            ]""",
        )
        File(dir, "library_categories.json").writeText("""{"Watch later":["tt1375666","tt0944947"]}""")
        File(dir, "watch_history.json").writeText(
            """[
            {"videoId":"tt0903747:1:3","metaId":"tt0903747","type":"series","name":"Breaking Bad","poster":"${poster("tt0903747")}","label":"S1E3","positionMs":1200000,"durationMs":2800000,"updatedAt":${now - 1000}},
            {"videoId":"tt0903747:1:1","metaId":"tt0903747","type":"series","name":"Breaking Bad","poster":"${poster("tt0903747")}","label":"S1E1","positionMs":1,"durationMs":1,"updatedAt":${now - 9000}},
            {"videoId":"tt1375666","metaId":"tt1375666","type":"movie","name":"Inception","poster":"${poster("tt1375666")}","label":null,"positionMs":1,"durationMs":1,"updatedAt":${now - 7000}},
            {"videoId":"tt0468569","metaId":"tt0468569","type":"movie","name":"The Dark Knight","poster":"${poster("tt0468569")}","label":null,"positionMs":3000000,"durationMs":9000000,"updatedAt":${now - 2000}}
            ]""",
        )
    }
}
