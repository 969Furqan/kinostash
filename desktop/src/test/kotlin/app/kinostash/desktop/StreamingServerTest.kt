package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.server.NodeStreamingServer
import app.kinostash.android.server.ServerState
import app.kinostash.android.server.ServerUrls
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * The streaming server's usual port is often taken: Stremio, open or asleep in the background, has the
 * same server there. Ours goes to the next port then, and the app has to follow it.
 */
class StreamingServerTest {
    private val taken = mutableListOf<AutoCloseable>()
    private lateinit var server: NodeStreamingServer
    private var words = ""

    @Before fun setUp() {
        val platform = TestPlatform("server"); Core.init(platform); OfflineDownloads.init()
        val dir = File(platform.filesDir, "stremio-server")
        // One that has worked before is on the disk: nothing to download.
        File(dir, "bin").mkdirs(); File(dir, "bin/server-v0.0.1.js").writeText("")
        platform.prefs("stremio_server_updates").edit().putString("good", "v0.0.1").putLong("last_check", System.currentTimeMillis()).commit()
        server = object : NodeStreamingServer(dir) {
            override fun nodeCommand(script: File) =
                listOf(ProcessHandle.current().info().command().get(), "-cp", System.getProperty("java.class.path"), StandInServer::class.java.name)
            override fun environment(env: MutableMap<String, String>) { env["WORDS"] = words }
            override fun killStale(pid: Int) {}
            override val pulseMs get() = 200L
            override val pulseWaitMs get() = 400
        }
    }

    @After fun tearDown() {
        server.stop()
        taken.forEach { it.close() }
        OfflineDownloads.setStreaming(this, false)
        ServerUrls.base = ServerUrls.BASE_URL
    }

    /** A program Android has put to sleep: its port takes calls, and nobody ever answers them. */
    private fun asleepOnThePort() { runCatching { taken += ServerSocket(11470, 50, InetAddress.getByName("127.0.0.1")) } }

    /** Stremio is open: its server answers, and it isn't ours. */
    private fun stremioOnThePort() {
        val other = runCatching { HttpServer.create(InetSocketAddress(11470), 0) }.getOrNull() ?: return
        other.createContext("/") { it.answer("""{"values":{"appPath":"/somewhere/stremio-server"}}""") }
        other.start(); taken += AutoCloseable { other.stop(0) }
    }

    private fun start() = runBlocking { withTimeout(25_000) { server.ensureRunning() } }

    private fun assertItsOurs() {
        assertTrue("${server.state.value}", server.state.value is ServerState.Ready)
        assertNotEquals(ServerUrls.BASE_URL, ServerUrls.base)
        val it = java.net.URL("${ServerUrls.base}/settings").readText()
        assertTrue(it, Core.platform.filesDir.name in it && "/somewhere" !in it)
        val hash = "a".repeat(40)
        assertTrue(server.torrentUrl(hash, 2, emptyList()).startsWith("${ServerUrls.base}/$hash/2?"))
        assertTrue(ServerUrls.createUrl(hash).startsWith(ServerUrls.base))
        // What's written down with a download stays the same wherever the server is today.
        assertEquals("${ServerUrls.BASE_URL}/$hash/2", OfflineDownloads.sourceUrlOf(StreamItem("A", "", "", hash, 2, null, emptyList(), null)))
    }

    @Test fun itsPortIsTakenByAProgramThatsAsleep() {
        asleepOnThePort()
        start(); assertItsOurs()
        val at = ServerUrls.base
        start() // it's running: nothing starts again
        assertEquals(at, ServerUrls.base)
    }

    @Test fun stremioIsOpen() { stremioOnThePort(); start(); assertItsOurs() }

    @Test fun aLaterVersionSaysItDifferently() { words = "Listening on"; stremioOnThePort(); start(); assertItsOurs() }

    // --- It doesn't answer any more ----------------------------------------------------------------

    private fun ask(path: String) = runCatching { (java.net.URL(ServerUrls.base + path).openConnection() as java.net.HttpURLConnection).run { readTimeout = 1_000; connectTimeout = 500; try { inputStream.bufferedReader().readText() } finally { disconnect() } } }.getOrNull()
    private fun who() = ask("/who")
    private fun wait(ms: Long, what: () -> Boolean): Boolean { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { if (what()) return true; Thread.sleep(50) }; return false }

    @Test fun stuckInTheMiddleOfAFilm() {
        start(); val first = who()!!
        OfflineDownloads.setStreaming(this, true)
        ask("/hang"); assertEquals(null, who())
        assertTrue("another one is there", wait(12_000) { who().let { it != null && it != first } })
        assertTrue("${server.state.value}", wait(3_000) { server.state.value is ServerState.Ready })
        assertTrue("it's in the report", "didn't answer any more" in app.kinostash.android.data.ProblemLog.report("test"))
        assertTrue("the first one is gone", !ProcessHandle.of(first.toLong()).map { it.isAlive }.orElse(false))
        // And again.
        val second = who()!!; ask("/hang")
        assertTrue("a third one", wait(12_000) { who().let { it != null && it != second } })
    }

    @Test fun busyForAMomentIsFine() {
        start(); val first = who()!!
        OfflineDownloads.setStreaming(this, true)
        repeat(4) { ask("/busy"); Thread.sleep(500) }
        assertEquals(first, who())
    }

    @Test fun stuckWhileNobodyNeedsIt() {
        start(); val first = who()!!
        ask("/hang"); Thread.sleep(2_500)
        assertTrue("left alone", ProcessHandle.of(first.toLong()).map { it.isAlive }.orElse(false))
        start() // now it's needed
        assertNotEquals(first, who()); assertTrue(server.state.value is ServerState.Ready)
    }

    @Test fun itEndsInTheMiddleOfAFilm() {
        start(); val first = who()!!
        ask("/end"); assertTrue(wait(5_000) { server.state.value is ServerState.Stopped }); Thread.sleep(700)
        assertTrue("nobody needs it", server.state.value is ServerState.Stopped)
        start(); val second = who()!!; assertNotEquals(first, second)
        OfflineDownloads.setStreaming(this, true); Thread.sleep(300)
        ask("/end")
        assertTrue("there again", wait(12_000) { who().let { it != null && it != second } })
    }

    /** The app is closed with a download on: it doesn't come back by itself. */
    @Test fun stoppedInTheMiddleOfAFilm() {
        start(); val first = who()!!
        OfflineDownloads.setStreaming(this, true); Thread.sleep(300)
        server.stop(); Thread.sleep(2_500)
        assertEquals(null, who()); assertTrue("${server.state.value}", server.state.value is ServerState.Stopped)
        assertTrue(!ProcessHandle.of(first.toLong()).map { it.isAlive }.orElse(false))
    }

    @Test fun itsUsualPlace() {
        start()
        // (Unless something else on this computer has the port.)
        if (runCatching { java.net.URL("${ServerUrls.BASE_URL}/settings").readText() }.getOrNull()?.contains(Core.platform.filesDir.absolutePath) == true)
            assertEquals(ServerUrls.BASE_URL, ServerUrls.base)
    }
}

/** Stands in for Stremio's server.js: takes the first free port of the five, says so, and says who it is. */
object StandInServer {
    @JvmStatic fun main(args: Array<String>) {
        val s = (11470..11474).firstNotNullOf { runCatching { HttpServer.create(InetSocketAddress(it), 0) }.getOrNull() }
        val folder = org.json.JSONObject.quote(System.getenv("APP_PATH"))
        // (It has one thread for everything, as the real one does.)
        s.createContext("/who") { it.answer("${ProcessHandle.current().pid()}") }
        s.createContext("/hang") { Thread.sleep(600_000) }
        s.createContext("/busy") { Thread.sleep(350); it.answer("") }
        s.createContext("/end") { Runtime.getRuntime().halt(1) }
        s.createContext("/") { it.answer("""{"values":{"appPath":$folder}}""") }
        s.start()
        println((System.getenv("WORDS").ifEmpty { "EngineFS server started at" }) + " http://127.0.0.1:${s.address.port}")
    }
}

private fun com.sun.net.httpserver.HttpExchange.answer(text: String) {
    val b = text.toByteArray(); sendResponseHeaders(200, b.size.toLong()); responseBody.use { it.write(b) }
}
