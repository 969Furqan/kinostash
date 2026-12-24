package app.kinostash.desktop

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.concurrent.thread

/** (That Java takes it, and what it's good for, is tried with the installed app: "opening" in .github/windows-ui-check.) */
class ClassArchiveTest {
    private val folder = File(System.getProperty("java.io.tmpdir"), "ks-classes-${System.nanoTime()}")
    private val ready = File(folder, "classes-1.26.0.jsa")
    private val list = File(folder, "resources/classes.lst")
    private var told = emptyMap<String, String>()

    @Before fun setUp() { ClassArchive.over = false; list.parentFile.mkdirs(); list.writeText("java/lang/Object id: 0\n") }
    @After fun tearDown() { folder.deleteRecursively() }

    private fun java(what: String): (Map<String, String>, File) -> Process? = { v, dir ->
        assumeTrue(File("/bin/sh").exists())
        told = v; ProcessBuilder("/bin/sh", "-c", what.replace("NEW", v.getValue("_JAVA_OPTIONS").substringAfter("SharedArchiveFile="))).directory(dir).start()
    }
    private fun there() = folder.list()!!.filter { it.endsWith("jsa") }

    @Test fun itTakesThePlaceOfOlderOnes() {
        File(folder, "classes-1.25.0.jsa").writeText("old"); File(folder, "new-1.jsa").apply { writeText("half"); setLastModified(1) }
        assertTrue(ClassArchive.make(ready, list, java("cat resources/classes.lst > NEW")))
        assertEquals(listOf(ready.name), there()); assertEquals(list.readText(), ready.readText())
        assertTrue("no path in it, whatever the folder is called", folder.path !in told.getValue("_JAVA_OPTIONS") && "resources/classes.lst " in told.getValue("_JAVA_OPTIONS"))
        // One that Java doesn't take is made anew.
        assertTrue(ClassArchive.make(ready, list, java("echo newer > NEW"))); assertEquals("newer\n", ready.readText())
    }

    @Test fun whatWentWrongLeavesNothing() {
        assertFalse(ClassArchive.make(ready, list, java("echo half > NEW; exit 1"))); assertEquals(emptyList<String>(), there())
        assertFalse(ClassArchive.make(ready, list, java("true"))); assertEquals(emptyList<String>(), there())
        assertFalse(ClassArchive.make(ready, list) { _, _ -> null })
        assertFalse("nothing to make it from", ClassArchive.make(ready, File(folder, "none.lst"), java("echo x > NEW")))
        assertFalse("not run from a package", ClassArchive.make(null, null, java("echo x > NEW")))
        ready.writeText("good")
        assertFalse(ClassArchive.make(ready, list, java("exit 3"))); assertEquals("the one that's there stays", "good", ready.readText())
    }

    /** The app is closed while it's being made, and an update waits for its files. */
    @Test fun nothingGoesOnOnceTheAppIsClosed() {
        // (Closed just as it's done: then it isn't put in place any more.)
        ClassArchive.over = true; assertFalse(ClassArchive.make(ready, list, java("echo x > NEW"))); assertEquals(emptyList<String>(), there()); ClassArchive.over = false
        val at = System.currentTimeMillis(); var made = true
        val t = thread { made = ClassArchive.make(ready, list, java("sleep 30; echo x > NEW")) }
        Thread.sleep(300); ClassArchive.stop(); t.join(10_000)
        assertFalse(made); assertFalse(t.isAlive); assertTrue(System.currentTimeMillis() - at < 10_000); assertEquals(emptyList<String>(), there())
    }
}
