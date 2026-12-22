package app.kinostash.desktop

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Kinostash started again while it runs. (The second one is another copy in here, or a process of its own.) */
class OneCopyTest {
    private val dir = Files.createTempDirectory("ks-one").toFile()
    private val copies = mutableListOf<OneCopy>()
    private val processes = mutableListOf<Process>()
    private fun copy() = OneCopy(dir).also { copies += it }

    @After fun end() { copies.forEach { it.gone() }; processes.forEach { it.destroyForcibly() } }

    @Test fun theSecondOneHandsOverWhatItWasStartedWith() {
        val asked = CopyOnWriteArrayList<List<String>>()
        val first = copy().apply { onOpen = { asked += it; true } }
        assertTrue("the only one", first.start(emptyList()))
        assertFalse("there's one already", copy().start(listOf("magnet:?xt=urn:btih:abc&dn=Amélie — été 水")))
        assertFalse(copy().start(emptyList()))
        assertEquals(listOf(listOf("magnet:?xt=urn:btih:abc&dn=Amélie — été 水"), emptyList()), asked.toList())
    }

    @Test fun oneOnItsWayOutIsWaitedFor() {
        val first = copy().apply { onOpen = { error("it's closing, and must not take this on") } }
        first.start(emptyList())
        first.closing()
        Thread { Thread.sleep(1_200); first.gone() }.start()
        val t0 = System.currentTimeMillis()
        assertTrue("the next one is the one now", copy().start(listOf("film.mkv"), stuck = { error("nothing to ask") }))
        assertTrue("it waited", System.currentTimeMillis() - t0 >= 1_000)
        // …and the one after that finds it.
        assertFalse(copy().start(emptyList()))
    }

    @Test fun oneThatIsBusyForAMomentIsAskedAgain() {
        var times = 0
        copy().apply { onOpen = { ++times > 2 } }.start(emptyList())
        assertFalse(copy().start(listOf("film.mkv")))
        assertEquals(3, times)
    }

    @Test fun oneThatDoesntAnswerIsEndedOnlyWhenYouSaySo() {
        // A process of its own, which holds the lock and never answers.
        val other = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path, "-cp", System.getProperty("java.class.path"), "app.kinostash.desktop.Frozen", dir.path)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start().also { processes += it }
        assertEquals("ready", other.inputStream.bufferedReader().readLine())
        var questions = 0
        assertFalse("left alone", copy().start(emptyList(), patienceMs = 500, stuck = { questions++; false }))
        assertTrue(other.isAlive)
        assertTrue("ended, and this is the one now", copy().start(emptyList(), patienceMs = 500, stuck = { questions++; true }))
        assertEquals(2, questions)
        assertTrue(other.waitFor(5, TimeUnit.SECONDS))
        assertFalse("found by the next one", copy().start(emptyList()))
    }

    @Test fun whateverAnOldRunLeftBehindIsNoObstacle() {
        File(dir, "running.lock").writeText("")
        File(dir, "running.json").writeText("""{"pid":1,"port":1,"secret":"x"}""")
        assertTrue(copy().start(emptyList(), stuck = { error("nothing to ask") }))
        assertEquals(ProcessHandle.current().pid(), JSONObject(File(dir, "running.json").readText()).getLong("pid"))
    }

    @Test fun strangersAtTheDoorGetNothing() {
        val asked = CopyOnWriteArrayList<List<String>>()
        copy().apply { onOpen = { asked += it; true } }.start(emptyList())
        val port = JSONObject(File(dir, "running.json").readText()).getInt("port")
        for (said in listOf("GET / HTTP/1.1", """{"secret":"guess","open":["C:\\bad.mkv"]}""", "")) java.net.Socket("127.0.0.1", port).use { c ->
            c.getOutputStream().run { write((said + "\n").toByteArray()); flush() }
            assertEquals(null, c.getInputStream().bufferedReader().readLine())
        }
        assertTrue(asked.isEmpty())
        assertFalse("it still answers its own", copy().start(listOf("film.mkv")))
        assertEquals(listOf(listOf("film.mkv")), asked.toList())
    }
}

/** A Kinostash that's there but stuck: for [OneCopyTest], as a process of its own. */
object Frozen {
    @JvmStatic fun main(args: Array<String>) {
        OneCopy(File(args[0])).apply { onOpen = { false } }.start(emptyList())
        println("ready")
        Thread.sleep(60_000)
    }
}
