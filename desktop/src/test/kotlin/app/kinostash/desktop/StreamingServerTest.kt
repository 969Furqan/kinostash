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
        val platform = TestPlatform("server"); Core.init(platform)
        val dir = File(platform.filesDir, "stremio-server")
        // One that has worked before is on the disk: nothing to download.
        File(dir, "bin").mkdirs(); File(dir, "bin/server-v0.0.1.js").writeText("")
        platform.prefs("stremio_server_updates").edit().putString("good", "v0.0.1").putLong("last_check", System.currentTimeMillis()).commit()
        server = object : NodeStreamingServer(dir) {
            override fun nodeCommand(script: File) =
                listOf(ProcessHandle.current().info().command().get(), "-cp", System.getProperty("java.class.path"), StandInServer::class.java.name)
            override fun environment(env: MutableMap<String, String>) { env["WORDS"] = words }
            override fun killStale(pid: Int) {}
        }
    }

    @After fun tearDown() {
        server.stop()
        taken.forEach { it.close() }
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
        s.createContext("/") { it.answer("""{"values":{"appPath":$folder}}""") }
        s.start()
        println((System.getenv("WORDS").ifEmpty { "EngineFS server started at" }) + " http://127.0.0.1:${s.address.port}")
    }
}

private fun com.sun.net.httpserver.HttpExchange.answer(text: String) {
    val b = text.toByteArray(); sendResponseHeaders(200, b.size.toLong()); responseBody.use { it.write(b) }
}
