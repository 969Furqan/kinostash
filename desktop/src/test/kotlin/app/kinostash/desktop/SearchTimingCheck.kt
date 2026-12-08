package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.AddonClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in (KS_LIVE=1, real network): time to the first search section, cold vs warmed connection. */
class SearchTimingCheck {
    @Test fun timing() {
        assumeTrue(System.getenv("KS_LIVE") != null)
        Core.init(TestPlatform("timing"))
        runBlocking {
            Core.addons.ensureDefaults()
            suspend fun firstSection(q: String): Long {
                val t = System.nanoTime()
                Core.addons.searchFlow(q).first { it.items.isNotEmpty() }
                return (System.nanoTime() - t) / 1_000_000
            }
            repeat(3) { i ->
                AddonClient.http.connectionPool.evictAll()
                val cold = firstSection("inception$i")
                AddonClient.http.connectionPool.evictAll()
                Core.addons.javaClass.getDeclaredField("warmedAt").apply { isAccessible = true }.setLong(Core.addons, 0L)
                Core.addons.warmSearch(); Thread.sleep(1500)
                val warm = firstSection("interstellar$i")
                println("TIMING cold=${cold}ms warm=${warm}ms")
            }
            val t = System.nanoTime(); Core.addons.searchFlow("interstellar0").first { it.items.isNotEmpty() }
            println("TIMING repeat-query=${(System.nanoTime() - t) / 1_000_000}ms")
        }
    }
}
