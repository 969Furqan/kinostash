package app.kinostash.desktop

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.kinostash.android.Core
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.SleepTimer
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.appState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.concurrent.thread

/** State that a background thread brings to life while a screen is being drawn: that screen has to be able to read it. */
class AppStateTest {
    @Before fun setUp() { Core.init(TestPlatform("app-state")) }

    /** [make] on another thread, once a screen has begun; then that screen does [use] with it. */
    private fun <T> whileDrawing(make: () -> T, use: (T) -> Unit) {
        val screen = Snapshot.takeMutableSnapshot()
        try {
            var made: Result<T>? = null
            thread { made = runCatching(make) }.join()
            screen.enter { use(made!!.getOrThrow()) }
        } finally { screen.dispose() }
    }

    @Test fun aScreenCanReadStateThatIsNewerThanItself() {
        assertThrows("(why there's appState)", IllegalStateException::class.java) { whileDrawing({ mutableStateOf("a") }) { it.value } }
        whileDrawing({ appState { mutableStateOf("a") } }) { assertEquals("a", it.value); it.value = "b"; assertEquals("b", it.value) }
        whileDrawing({ appState { mutableIntStateOf(3) } }) { assertEquals(3, it.intValue) }
        whileDrawing({ appState { mutableStateMapOf<String, Int>() } }) { assertEquals(null, it["a"]); it["a"] = 1; assertEquals(1, it["a"]) }
        // Made by a screen itself, also one that only looks: others can read it meanwhile.
        val looking = Snapshot.takeSnapshot()
        try { assertEquals("c", looking.enter { appState { mutableStateOf("c") } }.value) } finally { looking.dispose() }
        // And it's ordinary state after that.
        val s = appState { mutableStateOf(1) }
        s.value = 2
        assertEquals(2, s.value)
        whileDrawing({ s.value = 3 }) { assertEquals("as it was when the screen began", 2, s.value) }
        assertEquals(3, s.value)
    }

    /** The player's loop works on another thread from the moment a film is opened, also while its window is first drawn. */
    @Test fun thePlayerIsDrawnWhileItGetsGoing() {
        val s = PlayerSession(PlayRequest(null, "Film", "series", "tt7750001", "tt7750001:1:1", "Film", null, null, filePath = "/nowhere/film.mkv"))
        try {
            val scene = ImageComposeScene(900, 500, Density(1f)) {
                KinostashTheme {
                    remember { thread { s.upNext.countdown.value; SleepTimer.consumeIfDue() }.join() }
                    PlayerOverlay(s) {}
                }
            }
            try { scene.render() } finally { scene.close() }
        } finally { s.close() }
    }

    /** The plain way in an object goes well nearly always, so nothing else would show it. */
    @Test fun objectsMakeTheirStateWithAppState() {
        val plain = Regex("""\bmutable\w*State(List|Map)?Of\b""")
        val bad = listOf("../shared/src/main", "../app/src/main", "../tv/src/main", "src/main").flatMap { dir ->
            File(dir).walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
                var inObject = false
                f.readLines().mapIndexedNotNull { i, line ->
                    if (line.isNotEmpty() && !line[0].isWhitespace()) inObject = Regex("""^(\w+ )*object \w""").containsMatchIn(line) && !line.trimEnd().endsWith("}")
                    val own = line.startsWith("val ") || line.startsWith("var ") || Regex("""^(private|internal) (val|var) """).containsMatchIn(line) || Regex("""^(\w+ )*object \w""").containsMatchIn(line)
                    val here = own || (inObject && Regex("""^ {4}((private|internal) )?(val|var) """).containsMatchIn(line))
                    "${f.name}:${i + 1}".takeIf { here && plain.containsMatchIn(line) && "appState" !in line }
                }
            }.toList()
        }
        assertEquals("use appState { } for these", emptyList<String>(), bad)
    }

    @Test fun startsAgainWithTheFilmItWasOpenedWith() {
        val f = File("film.mkv")
        assertEquals(listOf("film.mkv"), CrashGuard.reopen(listOf("film.mkv"), f.absolutePath))
        assertEquals("another one was on", emptyList<String>(), CrashGuard.reopen(listOf("film.mkv"), "/other/film.mkv"))
        assertEquals("closed by then", emptyList<String>(), CrashGuard.reopen(listOf("film.mkv"), null))
        assertEquals(emptyList<String>(), CrashGuard.reopen(emptyList(), f.absolutePath))
    }
}
