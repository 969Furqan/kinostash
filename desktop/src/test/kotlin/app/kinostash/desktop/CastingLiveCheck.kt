package app.kinostash.desktop

import app.kinostash.android.cast.CastServer
import app.kinostash.android.cast.Casting
import app.kinostash.android.cast.Renderer
import app.kinostash.android.cast.Renderers
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.Cue
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Collections

/**
 * The same as [CastingTest] with real players in this network: gmediarender, rygel, Kodi, or a TV. KS_RENDERER says what (part of) its
 * name is. Not part of the usual run.
 */
class CastingLiveCheck {
    private val which = System.getenv("KS_RENDERER")
    private fun until(what: String, ms: Long = 40_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("Never: $what", System.currentTimeMillis() < end); Thread.sleep(50) } }

    @Test fun aRealOne() {
        assumeTrue(which != null)
        val film = File(System.getProperty("java.io.tmpdir"), "ks-cast.mkv")
        if (!film.exists()) check(ProcessBuilder("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24", "-f", "lavfi", "-i", "sine=sample_rate=48000", "-t", "120", "-c:v", "libx264", "-preset", "ultrafast", "-g", "48", "-pix_fmt", "yuv420p", "-c:a", "aac", film.path).inheritIO().start().waitFor() == 0)
        val began = System.currentTimeMillis(); val found = Collections.synchronizedList(ArrayList<Renderer>())
        runBlocking { Renderers.look(4_000) { println("RESULT ${System.currentTimeMillis() - began} ms: ${it.name} by ${it.maker}, ${it.model}, at ${it.address}"); found += it } }
        val tv = found.first { which!! in it.name }
        println("RESULT takes ${runBlocking { tv.takes() }.filter { it.startsWith("video") }.take(12)}, volume ${runBlocking { runCatching { tv.volume() } }}")
        val kept = Collections.synchronizedList(ArrayList<String>())
        val world = object : Casting.World {
            override suspend fun find(r: PlayRequest, say: (String) -> Unit) = Casting.Found(film, null, film.length(), film.name, film.inputStream().use { it.readNBytes(512) })
            override suspend fun words(r: PlayRequest) = listOf(Cue(1_000, 5_000, "Hello"))
            override fun progress(r: PlayRequest, at: Long, length: Long, done: Boolean) { kept += "$at of $length${if (done) ", done" else ""}" }
            override suspend fun other(r: PlayRequest, tried: List<PlayRequest>) = null
            override suspend fun next(r: PlayRequest) = null
            override fun resume(r: PlayRequest) = 0L
        }
        val r = PlayRequest(StreamItem("Test", "x", "", null, null, "http://x/x", emptyList(), "x"), "Film", "movie", "tt1", "tt1", "Film & more", null, null)
        val start = System.currentTimeMillis(); val c = Casting(tv, r, 30_000, CastServer.ownAddress(tv.address)!!, CoroutineScope(SupervisorJob() + Dispatchers.Default), world)
        var said: Any? = null
        fun talk() { val s = Triple(c.note.value, c.trouble.value, c.now.value?.let { "${it.positionMs / 1000} of ${it.durationMs / 1000}, playing ${it.playing}" }); if (s != said) { said = s; println("RESULT ${System.currentTimeMillis() - start} ms: $s") } }
        until("it plays from 30 s") { talk(); c.trouble.value == null && c.now.value?.let { it.playing && it.positionMs in 31_000..60_000 && it.durationMs > 100_000 } == true }
        c.toggle(); until("paused") { talk(); c.now.value?.playing == false }; val at = c.now.value!!.positionMs; Thread.sleep(3_000); talk(); assertTrue(c.now.value!!.positionMs - at < 1_500)
        c.toggle(); until("on again") { talk(); (c.now.value?.positionMs ?: 0) > at + 2_000 }
        c.seekTo(100_000); until("there") { talk(); (c.now.value?.positionMs ?: 0) > 101_000 }
        c.louder(-3); Thread.sleep(1_500); println("RESULT volume ${c.volume.value}")
        until("it's over by itself") { talk(); c.over.value }; println("RESULT kept: $kept"); assertTrue(kept.last().endsWith("done"))
    }
}
