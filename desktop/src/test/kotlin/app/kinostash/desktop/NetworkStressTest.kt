package app.kinostash.desktop

import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.fanOut
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.system.measureTimeMillis

/** Many addons answering at once, slowly, wrongly or never: loading stays bounded and nothing gets stuck. */
class NetworkStressTest {
    companion object {
        private lateinit var server: HttpServer
        private lateinit var base: String
        val hits = AtomicInteger()

        @BeforeClass @JvmStatic fun start() {
            server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.executor = java.util.concurrent.Executors.newCachedThreadPool()
            server.createContext("/") { ex ->
                hits.incrementAndGet()
                val path = ex.requestURI.path
                val r = Random(path.hashCode() + System.nanoTime())
                val (code, body) = when {
                    path.startsWith("/hang/") -> { Thread.sleep(30_000); 200 to "{}" }
                    path.startsWith("/flaky/") && r.nextInt(10) < 3 -> 503 to "busy"
                    path.startsWith("/junk/") -> 200 to "<html>oops</html>"
                    else -> { Thread.sleep(r.nextLong(0, 300)); 200 to """{"metas":[{"id":"tt1","type":"movie","name":"A"}]}""" }
                }
                val b = body.toByteArray()
                runCatching { ex.sendResponseHeaders(code, b.size.toLong()); ex.responseBody.use { it.write(b) } }
            }
            server.start()
            base = "http://127.0.0.1:${server.address.port}"
            runCatching { app.kinostash.android.Core.init(TestPlatform("netstress")) }
        }

        @AfterClass @JvmStatic fun stop() { server.stop(0) }
    }

    @Test fun hundredsOfRequestsAtOnce() = runBlocking {
        val kinds = listOf("ok", "flaky", "junk")
        val results = AtomicInteger(); val failures = AtomicInteger(); val unexpected = mutableListOf<Throwable>()
        val t = measureTimeMillis {
            (0 until 400).map { i ->
                async(Dispatchers.IO) {
                    val kind = kinds[i % 3]
                    val url = "$base/$kind${i % 25}/catalog/movie/c${i % 7}.json"
                    runCatching { AddonClient.getJson(url) }
                        .onSuccess { results.incrementAndGet() }
                        .onFailure { e -> if (e is java.io.IOException) failures.incrementAndGet() else synchronized(unexpected) { unexpected += e } }
                }
            }.awaitAll()
        }
        assertTrue("unexpected errors: ${unexpected.take(3)}", unexpected.isEmpty())
        assertEquals(400, results.get() + failures.get())
        assertTrue("400 requests took $t ms", t < 30_000)
    }

    @Test fun oneAddonHangingDoesntHoldUpTheList() = runBlocking {
        val sources = (0 until 12).map { if (it == 5) "$base/hang/catalog/movie/x.json" else "$base/fast$it/catalog/movie/top.json" }
        var complete = false
        val t = measureTimeMillis {
            withTimeout(15_000) {
                val last = fanOut(sources, timeoutMs = 3_000, fetch = { AddonClient.getJson(it) }, merge = { it.size.let { n -> List(n) { "x" } } }, name = { it }).last()
                complete = last.complete
                assertEquals(listOf("$base/hang/catalog/movie/x.json"), last.failed)
                assertEquals(11, last.items.size)
            }
        }
        assertTrue(complete)
        assertTrue("took $t ms with a hanging addon", t < 6_000)
    }

    @Test fun callersGivingUpDontBreakOthers() = runBlocking {
        val url = "$base/shared/catalog/movie/slow.json"
        // Half the callers give up quickly (a search moving on); the rest still get their answer.
        val impatient = (0 until 50).map { launch(Dispatchers.IO) { runCatching { withTimeout(20) { AddonClient.getJson(url, fresh = true) } } } }
        val patient = (0 until 50).map { async(Dispatchers.IO) { runCatching { AddonClient.getJson(url) }.isSuccess } }
        impatient.forEach { it.join() }
        assertTrue(patient.awaitAll().all { it })
    }
}
