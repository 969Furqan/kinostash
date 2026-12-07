package app.kinostash.desktop

import app.kinostash.android.Core
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class StreamsLiveCheck {
    @Test fun live() {
        assumeTrue(System.getenv("KS_LIVE") != null)
        Core.init(TestPlatform("live"))
        runBlocking {
            Core.addons.ensureDefaults()
            println("addons: " + Core.addons.addons.value.map { it.name })
            val t = System.currentTimeMillis()
            println("meta: " + Core.addons.meta("movie", "tt0111161")?.name + " in " + (System.currentTimeMillis() - t))
            val t2 = System.currentTimeMillis()
            Core.addons.streamsFlow("movie", "tt0111161").collect { p -> println("+${System.currentTimeMillis() - t2}ms ${p.items.size} streams complete=${p.complete} first=${p.items.firstOrNull()?.addonName}") }
        }
    }
}
