package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.platform.Platform
import app.kinostash.android.update.AppRelease
import app.kinostash.android.update.UpdateState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** The downloaded update is kept until it's installed: reopening the app must not download it again. */
class UpdatesTest {
    private class Versioned(base: Platform, override val appVersion: String) : Platform by base

    private val bytes = Random(1).nextBytes(3 * 1024 * 1024)
    private val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val full = AtomicInteger()
    private val ranged = AtomicInteger()

    /** Serves the fake installer, with Range support like GitHub's release downloads. */
    private fun server(): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/kinostash-9.9.9-windows-x64.msi") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull() ?: 0
            if (range != null) ranged.incrementAndGet() else full.incrementAndGet()
            val body = bytes.copyOfRange(from, bytes.size)
            if (range != null) ex.responseHeaders.add("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
            ex.sendResponseHeaders(if (range != null) 206 else 200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @Test fun downloadedUpdateSurvivesRestartsUntilInstalled() {
        val srv = server()
        try {
            val base = TestPlatform("updates")
            val name = "kinostash-9.9.9-windows-x64.msi"
            val rel = AppRelease("9.9.9", "", "http://127.0.0.1:${srv.address.port}/$name", name, sha, 0, "")

            Core.init(Versioned(base, "0.16.1"))
            val first = runBlocking { DesktopUpdates().prepare(rel) }!!
            assertEquals(1, full.get())
            assertTrue(first.file.readBytes().contentEquals(bytes))

            // Reopen the app: the update is ready straight away and isn't downloaded again.
            Core.init(Versioned(base, "0.16.1"))
            val again = DesktopUpdates()
            assertTrue(again.state.value is UpdateState.ReadyToInstall)
            runBlocking { again.prepare(rel) }
            assertEquals(1, full.get())

            // A download cut short continues where it stopped.
            first.file.delete()
            File(first.file.parentFile, "$name.part").writeBytes(bytes.copyOf(1024 * 1024))
            Core.init(Versioned(base, "0.16.1"))
            val resumed = runBlocking { DesktopUpdates().prepare(rel) }!!
            assertEquals(1, full.get())
            assertEquals(1, ranged.get())
            assertTrue(resumed.file.readBytes().contentEquals(bytes))

            // Once that version is installed, the copy is removed.
            Core.init(Versioned(base, "9.9.9"))
            val after = DesktopUpdates()
            assertFalse(after.state.value is UpdateState.ReadyToInstall)
            assertFalse(resumed.file.exists())
        } finally {
            srv.stop(0)
        }
    }
}
