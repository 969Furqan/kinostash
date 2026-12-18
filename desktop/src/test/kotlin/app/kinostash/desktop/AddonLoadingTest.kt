package app.kinostash.desktop

import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AddonHealth
import app.kinostash.android.data.AddonHealthText
import app.kinostash.android.data.AddonHttp
import app.kinostash.android.data.AddonUnavailableException
import app.kinostash.android.data.HttpStatusException
import app.kinostash.android.data.ProgressiveCache
import app.kinostash.android.data.fanOut
import app.kinostash.android.data.firstInOrder
import app.kinostash.android.ui.StreamsNotice
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** Addon health: per-addon time limits, skipping an addon that's down, and bringing it back. */
class AddonHealthTest {
    private var now = 1_000_000L
    private val health = AddonHealth { now }

    @Test fun skippedAfterThreeFailuresInARowThenTestedAgain() {
        repeat(2) { health.failure("a", "Can't connect") }
        assertTrue(health.allow("a")) // two failures: still asked
        health.failure("a", "Can't connect")
        assertFalse(health.allow("a"))
        assertEquals(AddonHealth.State.DOWN, health.statusOf("a")!!.state)
        now += AddonHealth.COOL_DOWN_MS
        assertTrue(health.allow("a"))   // one test call when the cool-down ends...
        assertFalse(health.allow("a"))  // ...and only one
        health.success("a", 300)
        assertTrue(health.allow("a"))
        assertEquals(AddonHealth.State.OK, health.statusOf("a")!!.state)
    }

    @Test fun aTestCallThatNeverSettlesDoesntSkipTheAddonForGood() {
        repeat(3) { health.failure("a", "x") }
        now += AddonHealth.COOL_DOWN_MS
        assertTrue(health.allow("a"))  // the test call…
        health.ended("a")              // …was cancelled (its screen closed)
        assertTrue(health.allow("a"))  // so another may test it
        assertFalse(health.allow("a"))
        now += 61_000                  // and one that never came back at all doesn't block it either
        assertTrue(health.allow("a"))
    }

    @Test fun failedTestCallDoublesTheCoolDown() {
        repeat(3) { health.failure("a", "x") }
        now += AddonHealth.COOL_DOWN_MS
        assertTrue(health.allow("a"))
        health.failure("a", "x")
        now += AddonHealth.COOL_DOWN_MS
        assertFalse(health.allow("a")) // now 60 s
        now += AddonHealth.COOL_DOWN_MS
        assertTrue(health.allow("a"))
    }

    @Test fun coolDownIsCapped() {
        repeat(3) { health.failure("a", "x") }
        repeat(10) { now += AddonHealth.MAX_COOL_DOWN_MS; assertTrue(health.allow("a")); health.failure("a", "x") }
        now += AddonHealth.MAX_COOL_DOWN_MS
        assertTrue(health.allow("a"))
    }

    @Test fun failuresWhileOfflineDontCount() {
        repeat(5) { health.failure("a", "Can't connect", offline = true) }
        assertTrue(health.allow("a"))
    }

    @Test fun aSuccessResetsTheCount() {
        repeat(2) { health.failure("a", "x") }
        health.success("a", 100)
        repeat(2) { health.failure("a", "x") }
        assertTrue(health.allow("a"))
    }

    @Test fun slowAddonGetsMoreTimeWithinTheMax() {
        assertEquals(8_000, health.budget("k", 8_000, 15_000)) // unknown: the default
        health.success("fast", 400)
        assertEquals(8_000, health.budget("fast", 8_000, 15_000)) // never less than the default
        repeat(5) { health.success("k", 4_000) }
        assertEquals(12_000, health.budget("k", 8_000, 15_000))
        repeat(5) { health.success("k", 9_000) }
        assertEquals(15_000, health.budget("k", 8_000, 15_000))
        assertEquals(AddonHealth.State.SLOW, health.statusOf("k")!!.state)
    }

    @Test fun beingCutOffCountsAsSlow() {
        health.success("k", 5_000)
        val before = health.budget("k", 8_000, 30_000)
        health.gaveUpAfter("k", 15_000)
        assertTrue(health.budget("k", 8_000, 30_000) > before)
    }

    @Test fun settingsText() {
        assertNull(AddonHealthText.of(AddonHealth.Status(AddonHealth.State.OK, 300, null, null)))
        assertEquals(
            "Not responding (Can't connect). Kinostash skips it for now and tries it again by itself.",
            AddonHealthText.of(AddonHealth.Status(AddonHealth.State.DOWN, null, "Can't connect", 1L)),
        )
        assertTrue(AddonHealthText.of(AddonHealth.Status(AddonHealth.State.SLOW, 8_600, null, null))!!.contains("about 9 s"))
    }
}

class AddonHttpTest {
    @Test fun kindsFromTheAddonProtocol() {
        assertEquals(AddonHttp.Kind.MANIFEST, AddonHttp.kindOf("https://a.io/manifest.json"))
        assertEquals(AddonHttp.Kind.CATALOG, AddonHttp.kindOf("https://a.io/catalog/movie/top.json"))
        assertEquals(AddonHttp.Kind.CATALOG, AddonHttp.kindOf("https://a.io/catalog/movie/top/genre=Action&skip=100.json"))
        assertEquals(AddonHttp.Kind.SEARCH, AddonHttp.kindOf("https://a.io/catalog/movie/top/search=dune.json"))
        assertEquals(AddonHttp.Kind.META, AddonHttp.kindOf("https://a.io/meta/series/tt0903747.json"))
        assertEquals(AddonHttp.Kind.STREAM, AddonHttp.kindOf("https://torrentio.strem.fun/sort=qualitysize|qualityfilter=cam/stream/movie/tt1.json"))
        assertEquals(AddonHttp.Kind.SUBTITLES, AddonHttp.kindOf("https://a.io/subtitles/movie/tt1/videoHash=x.json"))
        assertEquals(AddonHttp.Kind.OTHER, AddonHttp.kindOf("https://api.github.com/repos/x/y/releases/tags/v1"))
    }

    @Test fun addonKeyIsTheBaseUrl() {
        assertEquals("https://a.io/conf", AddonHttp.addonKey("https://a.io/conf/manifest.json"))
        assertEquals("https://a.io/conf", AddonHttp.addonKey("https://a.io/conf/catalog/movie/top.json"))
        assertEquals("https://torrentio.strem.fun/sort=qualitysize", AddonHttp.addonKey("https://torrentio.strem.fun/sort=qualitysize/stream/movie/tt1.json"))
        assertNull(AddonHttp.addonKey("https://api.github.com/repos/x/y"))
    }

    @Test fun whatIsWorthAnotherTry() {
        listOf(408, 429, 500, 502, 503, 504, 522).forEach { assertTrue("$it", AddonHttp.retryableStatus(it)) }
        listOf(400, 401, 403, 404, 410).forEach { assertFalse("$it", AddonHttp.retryableStatus(it)) }
        assertTrue(AddonHttp.addonIsUp(404))
        assertFalse(AddonHttp.addonIsUp(503))
    }

    @Test fun backoffGrowsAndFitsTheTimeLeft() {
        val r = Random(1)
        val first = AddonHttp.backoffMs(1, 10_000, random = r)!!
        assertTrue(first in 200..400)
        val second = AddonHttp.backoffMs(2, 10_000, random = r)!!
        assertTrue(second in 400..800)
        assertNull(AddonHttp.backoffMs(1, 1_000, random = r)) // not enough time left for a try
        assertEquals(2_000L, AddonHttp.backoffMs(1, 10_000, retryAfterMs = 2_000))
        assertEquals(3_000L, AddonHttp.retryAfterMs("3"))
        assertNull(AddonHttp.retryAfterMs("Wed, 21 Oct 2026 07:28:00 GMT"))
    }

    @Test fun defaultFreshnessOnlyWhenTheAddonSaysNothing() {
        assertEquals(30 * 60L, AddonHttp.Kind.CATALOG.freshMs / 1000)
        assertEquals(0L, AddonHttp.Kind.MANIFEST.freshMs) // installing always fetches the current manifest
        assertEquals(0L, AddonHttp.Kind.SUBTITLES.freshMs)
    }
}

/** [AddonClient.getJson] against a local addon that misbehaves on purpose. */
class AddonClientTest {
    companion object {
        private lateinit var server: HttpServer
        private val hits = ConcurrentHashMap<String, AtomicInteger>()
        /** path -> list of (status, delayMs) answers in turn; the last one repeats. */
        private val script = ConcurrentHashMap<String, List<Pair<Int, Long>>>()
        private lateinit var base: String

        @BeforeClass @JvmStatic fun start() {
            server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.executor = java.util.concurrent.Executors.newCachedThreadPool()
            server.createContext("/") { ex ->
                val path = ex.requestURI.path
                val n = hits.getOrPut(path) { AtomicInteger() }.getAndIncrement()
                if (path.startsWith("/gz/")) {
                    // Gzipped, like an addon behind Express compression: empty first, results later.
                    val text = if (n == 0) """{"streams":[]}""" else """{"streams":[{"url":"http://x/$n"}]}"""
                    val packed = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()
                    ex.responseHeaders.add("Content-Encoding", "gzip")
                    ex.sendResponseHeaders(200, packed.size.toLong())
                    ex.responseBody.use { it.write(packed) }
                    return@createContext
                }
                val answers = script[path] ?: listOf(200 to 0L)
                val (code, wait) = answers[minOf(n, answers.lastIndex)]
                if (wait > 0) Thread.sleep(wait)
                val body = (if (code == 200) """{"metas":[{"id":"tt$n","name":"answer $n"}]}""" else "oops").toByteArray()
                ex.sendResponseHeaders(code, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()
            base = "http://127.0.0.1:${server.address.port}"
            AddonClient.installCache(java.nio.file.Files.createTempDirectory("addon-cache").toFile())
        }

        @AfterClass @JvmStatic fun stop() { server.stop(0) }
    }

    private fun url(addon: String) = "$base/$addon/catalog/movie/top.json"
    private fun hitsOf(addon: String) = hits["/$addon/catalog/movie/top.json"]?.get() ?: 0

    @Test fun serverHiccupIsTriedAgain() = runBlocking {
        script["/hiccup/catalog/movie/top.json"] = listOf(503 to 0L, 200 to 0L)
        val json = AddonClient.getJson(url("hiccup"))
        assertEquals("answer 1", json.getJSONArray("metas").getJSONObject(0).getString("name"))
        assertEquals(2, hitsOf("hiccup"))
    }

    @Test fun notFoundIsNotRetriedAndDoesNotMarkTheAddonDown() = runBlocking {
        script["/missing/catalog/movie/top.json"] = listOf(404 to 0L)
        repeat(4) {
            try { AddonClient.getJson(url("missing")); fail() } catch (e: HttpStatusException) { assertEquals(404, e.code) }
        }
        assertEquals(4, hitsOf("missing"))
        assertTrue(AddonClient.health.allow("$base/missing"))
    }

    @Test fun identicalRequestsAtOnceShareOne() = runBlocking {
        script["/shared/catalog/movie/top.json"] = listOf(200 to 300L)
        val all = (1..6).map { async(Dispatchers.IO) { AddonClient.getJson(url("shared")) } }.awaitAll()
        assertEquals(1, hitsOf("shared"))
        assertEquals(1, all.map { it.toString() }.distinct().size)
    }

    @Test fun downAddonIsSkippedQuickly() = runBlocking {
        script["/down/catalog/movie/top.json"] = listOf(503 to 0L)
        repeat(AddonHealth.TRIP_AFTER) { runCatching { AddonClient.getJson(url("down")) } }
        val before = hitsOf("down")
        assertEquals(AddonHttp.MAX_ATTEMPTS * AddonHealth.TRIP_AFTER, before) // each call tried 3 times
        val t = System.currentTimeMillis()
        try { AddonClient.getJson(url("down")); fail() } catch (_: AddonUnavailableException) {}
        assertTrue(System.currentTimeMillis() - t < 1_000)
        assertEquals(before, hitsOf("down")) // not asked at all
        assertEquals(AddonHealth.State.DOWN, AddonClient.health.statusOf("$base/down")!!.state)
    }

    @Test fun oneBrokenCatalogDoesntSkipTheAddon() = runBlocking {
        script["/half/catalog/movie/broken.json"] = listOf(500 to 0L)
        script["/half/catalog/movie/top.json"] = listOf(200 to 0L)
        repeat(AddonHealth.TRIP_AFTER + 1) { runCatching { AddonClient.getJson("$base/half/catalog/movie/broken.json") } }
        AddonClient.getJson("$base/half/catalog/movie/top.json") // still asked, not skipped
        assertEquals(1, hits["/half/catalog/movie/top.json"]?.get())
        assertEquals(AddonHealth.State.OK, AddonClient.health.statusOf("$base/half")!!.state)
    }

    @Test fun emptyAnswersArentKept() = runBlocking {
        assertTrue(AddonHttp.isEmptyAnswer("""{"streams":[]}"""))
        assertTrue(AddonHttp.isEmptyAnswer("""{ "metas" : [ ] , "cacheMaxAge": 0 }"""))
        assertFalse(AddonHttp.isEmptyAnswer("""{"streams":[{"url":"x"}]}"""))
        assertFalse(AddonHttp.isEmptyAnswer(null))
    }

    @Test fun gzippedEmptyAnswersArentKeptEither() = runBlocking {
        val u = "$base/gz/stream/movie/tt1.json"
        assertEquals(0, AddonClient.getJson(u).getJSONArray("streams").length())
        assertEquals(1, AddonClient.getJson(u).getJSONArray("streams").length()) // asked again, not the kept empty one
        assertEquals(2, hits["/gz/stream/movie/tt1.json"]?.get())
    }

    @Test fun askingAgainSkipsTheKeptAnswerAndTestsADownAddon() = runBlocking {
        script["/again/catalog/movie/top.json"] = listOf(503 to 0L, 503 to 0L, 503 to 0L, 503 to 0L, 503 to 0L, 503 to 0L, 503 to 0L, 503 to 0L, 503 to 0L, 200 to 0L)
        repeat(AddonHealth.TRIP_AFTER) { runCatching { AddonClient.getJson(url("again")) } }
        assertEquals(AddonHealth.State.DOWN, AddonClient.health.statusOf("$base/again")!!.state)
        val n = hitsOf("again")
        // "Check now" / "Try again": asked even though it's being skipped, and its answer brings it back.
        val json = AddonClient.getJson(url("again"), fresh = true)
        assertEquals(n + 1, hitsOf("again"))
        assertEquals("answer $n", json.getJSONArray("metas").getJSONObject(0).getString("name"))
        assertEquals(AddonHealth.State.OK, AddonClient.health.statusOf("$base/again")!!.state)
        // A fresh request goes to the addon even with a fresh answer on disk.
        AddonClient.getJson(url("again"), fresh = true)
        assertEquals(n + 2, hitsOf("again"))
    }

    @Test fun answersWithoutCachingHeadersAreKeptForAWhile() = runBlocking {
        script["/stale/catalog/movie/top.json"] = listOf(200 to 0L, 500 to 0L)
        val first = AddonClient.getJson(url("stale")).toString()
        // Kept on disk (no caching headers, so the catalog default applies): it isn't asked again.
        assertEquals(first, AddonClient.getJson(url("stale")).toString())
        assertEquals(1, hitsOf("stale"))
    }

    @Test fun afterARefreshTheAddonIsAskedAgainAndOldAnswersAreTheFallback() = runBlocking {
        script["/refresh/catalog/movie/top.json"] = listOf(200 to 0L, 200 to 0L, 503 to 0L)
        AddonClient.getJson(url("refresh"))
        Thread.sleep(1_100) // the refresh must come after the answer was kept
        AddonClient.refreshAll()
        Thread.sleep(1_100)
        val second = AddonClient.getJson(url("refresh"))
        assertEquals("answer 1", second.getJSONArray("metas").getJSONObject(0).getString("name"))
        Thread.sleep(1_100)
        AddonClient.refreshAll()
        Thread.sleep(1_100)
        // The addon now fails every time: the answer kept on disk is used instead of an error.
        val third = AddonClient.getJson(url("refresh"))
        assertEquals("answer 1", third.getJSONArray("metas").getJSONObject(0).getString("name"))
        assertEquals(2 + AddonHttp.MAX_ATTEMPTS, hitsOf("refresh"))
    }
}

class PartialResultsTest {
    @Test fun failedSourcesAreNamed() = runBlocking {
        val last = fanOut(
            listOf("Torrentio", "Broken", "Hanging"), timeoutMs = 300,
            fetch = { s -> when (s) { "Broken" -> error("down"); "Hanging" -> { delay(10_000); "late" }; else -> "ok" } },
            merge = { it }, name = { it },
        ).last()
        assertEquals(listOf("ok"), last.items)
        assertEquals(listOf("Broken", "Hanging"), last.failed)
    }

    @Test fun anEmptyAnswerIsNotAFailure() = runBlocking {
        val last = fanOut(listOf(1, 2), 1_000, fetch = { if (it == 1) null else "x" }, merge = { it }, name = { "n$it" }).last()
        assertEquals(emptyList<String>(), last.failed)
    }

    @Test fun perSourceTimeLimits() = runBlocking {
        val last = fanOut(
            listOf(400L, 400L), timeoutMs = 100, timeoutFor = { 900L },
            fetch = { delay(it); it }, merge = { it }, name = { "s" },
        ).last()
        assertEquals(listOf(400L, 400L), last.items) // given 900 ms each instead of 100
    }

    @Test fun tryAgainAsksAfresh() = runBlocking {
        val cache = ProgressiveCache<String>(CoroutineScope(SupervisorJob() + Dispatchers.Default), max = 4, ttlMs = 60_000)
        val calls = AtomicInteger()
        fun start() = fanOut(listOf(1), 1_000, fetch = { calls.incrementAndGet(); "r" }, merge = { it })
        cache.get("k") { start() }.last()
        cache.get("k") { start() }.last()
        assertEquals(1, calls.get())
        cache.get("k", fresh = true) { start() }.last()
        assertEquals(2, calls.get())
    }

    @Test fun resultsMissingASourceAreKeptOnlyBriefly() = runBlocking {
        val cache = ProgressiveCache<String>(CoroutineScope(SupervisorJob() + Dispatchers.Default), max = 4, ttlMs = 60_000, partialTtlMs = 200)
        val calls = AtomicInteger()
        fun start() = fanOut(listOf(1, 2), 1_000, fetch = { calls.incrementAndGet(); if (it == 2) error("down") else "r" }, merge = { it }, name = { "n$it" })
        cache.get("k") { start() }.last()
        cache.get("k") { start() }.last()
        assertEquals(2, calls.get())
        delay(300)
        cache.get("k") { start() }.last()
        assertEquals(4, calls.get())
    }

    @Test fun firstInOrderPrefersTheEarlierSource() = runBlocking {
        val r = firstInOrder(listOf(150L, 10L), hedgeMs = 100) { ms -> delay(ms); "after $ms" }
        assertEquals("after 150", r) // the second answered sooner, but the first came within the wait
    }

    @Test fun firstInOrderDoesNotWaitForASlowSource() = runBlocking {
        val t = System.currentTimeMillis()
        val r = firstInOrder(listOf(5_000L, 10L), hedgeMs = 100) { ms -> delay(ms); "after $ms" }
        assertEquals("after 10", r)
        assertTrue(System.currentTimeMillis() - t < 1_000)
    }

    @Test fun firstInOrderMovesOnAtOnceAfterAFailure() = runBlocking {
        val t = System.currentTimeMillis()
        val r = firstInOrder(listOf<Long?>(null, -1L, 10L), hedgeMs = 2_000) { ms ->
            when (ms) { null -> null; -1L -> error("broken"); else -> { delay(ms); "after $ms" } }
        }
        assertEquals("after 10", r)
        assertTrue(System.currentTimeMillis() - t < 1_000)
        assertNull(firstInOrder(listOf(1, 2), 50) { null as String? })
        assertNull(firstInOrder(emptyList<Int>(), 50) { "x" })
    }

    @Test fun noticeText() {
        assertNull(StreamsNotice.missing(emptyList()))
        assertEquals("TorrentsDB didn't answer, so some streams may be missing.", StreamsNotice.missing(listOf("TorrentsDB")))
        assertEquals("A, B and 2 more", StreamsNotice.names(listOf("A", "B", "C", "D")))
        assertEquals("Couldn't reach Torrentio and TorrentsDB", StreamsNotice.empty(listOf("Torrentio", "TorrentsDB")).first)
        assertEquals("No streams found", StreamsNotice.empty(emptyList()).first)
    }
}
