package app.kinostash.desktop

import app.kinostash.android.downloads.Checksums
import app.kinostash.android.server.LocalPeer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random

/** Has the streaming server tell what's in a torrent, as those who share one tell each other. */
class LocalPeerTest {
    private val folder = Files.createTempDirectory("ks-peer").toFile()
    @Volatile private var knows = true
    private val peer = LocalPeer(File(folder, "torrents")) { knows }
    @After fun end() { folder.deleteRecursively() }

    /** What's in a torrent of [mb] MB (its description, without the outer shell), and its name. */
    private fun info(mb: Int): Pair<ByteArray, String> {
        val film = ByteArray(mb shl 20).also(Random(3)::nextBytes); val piece = 1 shl 14
        val sums = (0 until (film.size + piece - 1) / piece).map { MessageDigest.getInstance("SHA-1").digest(film.copyOfRange(it * piece, minOf(film.size, (it + 1) * piece))) }.reduce(ByteArray::plus)
        val info = "d6:lengthi${film.size}e4:name8:film.mkv12:piece lengthi${piece}e6:pieces${sums.size}:".toByteArray() + sums + "e".toByteArray()
        return info to MessageDigest.getInstance("SHA-1").digest(info).joinToString("") { "%02x".format(it) }
    }

    /** Stands in for the streaming server: it asks the tracker who shares [hash] … */
    private fun who(hash: String): Pair<Int, Int?> {
        val said = URL(peer.source(hash).removePrefix("tracker:") + "?info_hash=x&compact=1").openStream().use { it.readBytes() }; val text = String(said, Charsets.ISO_8859_1)
        val n = text.substringAfter("5:peers").substringBefore(':').toInt(); val at = text.indexOf(':', text.indexOf("5:peers") + 7) + 1
        assertTrue(text, n == 0 || text.substring(at, at + 4) == "\u007f\u0000\u0000\u0001")
        return text.substringAfter("intervali").substringBefore('e').toInt() to if (n == 0) null else (said[at + 4].toInt() and 0xFF shl 8) or (said[at + 5].toInt() and 0xFF)
    }

    /** … and connects to them, like its version [new] does: says how big it is with every piece, not only at first. */
    private inner class Server(private val hash: String, private val info: ByteArray, private val new: Boolean = true, private val refuses: Int = 0) {
        val s = Socket("127.0.0.1", who(hash).second!!).apply { soTimeout = 5_000 }; private val input = DataInputStream(s.getInputStream()); private val out = s.getOutputStream()
        init { out.write(byteArrayOf(19) + "BitTorrent protocol".toByteArray() + ByteArray(8).also { it[5] = 0x10 } + hash.chunked(2).map { it.toInt(16).toByte() }.toByteArray() + "-TS0008-123456789012".toByteArray()) }
        private fun say(to: Int, text: String, more: ByteArray = ByteArray(0)) = out.write(ByteBuffer.allocate(6 + text.length + more.size).putInt(2 + text.length + more.size).put(20).put(to.toByte()).put(text.toByteArray()).put(more).array())
        /** Whether it says hello within [ms]. */
        fun hello(ms: Int): Boolean { s.soTimeout = ms; return try { val b = ByteArray(68).also(input::readFully); s.soTimeout = 5_000; assertEquals(hash, b.copyOfRange(28, 48).joinToString("") { "%02x".format(it) }); true } catch (_: SocketTimeoutException) { false } }
        /** Answers what it's asked until there's nothing more: how often that was. */
        fun tell(): Int {
            out.write(byteArrayOf(0, 0, 0, 0)); out.write(byteArrayOf(0, 0, 0, 3, 5, 1, 2)) // (it's still there; and what it has of the film, which nobody asked for)
            say(0, if (new) "d1:md11:ut_metadatai1ee13:metadata_sizei${info.size}ee" else "d1:md11:ut_metadatai1eee"); var asked = 0; var ours = 0
            while (true) {
                val n = try { input.readInt() } catch (_: java.io.EOFException) { return asked } catch (_: java.net.SocketException) { return asked }
                val b = ByteArray(n).also(input::readFully); assertEquals(20, b[0].toInt()); val text = String(b, 2, n - 2)
                if (b[1].toInt() == 0) { ours = Regex("11:ut_metadatai(\\d+)e").find(text)!!.groupValues[1].toInt(); continue }
                assertEquals("the number it gave", 1, b[1].toInt()); asked++; val piece = Regex("5:piecei(\\d+)e").find(text)!!.groupValues[1].toInt()
                if (asked <= refuses) { say(ours, "d8:msg_typei2e5:piecei${piece}ee"); continue }
                say(ours, "d8:msg_typei1e5:piecei${piece}e${if (new) "10:total_sizei${info.size}e" else ""}e", info.copyOfRange(minOf(info.size, piece shl 14), minOf(info.size, (piece + 1) shl 14)))
            }
        }
    }

    private fun until(what: String, ok: () -> Boolean) { val end = System.nanoTime() + 10_000_000_000L; while (!ok()) { assertTrue("Never: $what", System.nanoTime() < end); Thread.sleep(20) } }

    /** Both versions, one piece and many, and one that wouldn't say at first. */
    @Test fun itsTold() {
        for ((n, server) in listOf(Triple(true, 0, 1), Triple(false, 0, 1), Triple(true, 2, 40), Triple(false, 1, 40)).withIndex()) {
            val (info, hash) = info(server.third + n); assertNull(peer.file(hash)); assertNotNull("it's to be asked", who(hash).second)
            val s = Server(hash, info, server.first, server.second); assertTrue(s.hello(3_000)); val asked = s.tell(); until("it's kept") { peer.file(hash) != null }
            assertArrayEquals("d4:info".toByteArray() + info + "e".toByteArray(), peer.file(hash)!!.readBytes()); assertEquals((server.third + n) * 64, Checksums.read(peer.file(hash)!!)!!.count)
            assertTrue("$asked", asked <= info.size / (1 shl 14) + 2 + server.second)
            assertEquals("that's all it wants", null, who(hash).second); assertEquals(hash.uppercase(), peer.file(hash.uppercase())!!.name.uppercase())
        }
    }

    /** As long as the server doesn't know itself, nobody says hello: it would be counted among those who share the film. */
    @Test fun onlyOnceItKnows() {
        knows = false; val (info, hash) = info(1); val s = Server(hash, info); assertFalse(s.hello(1_500)); knows = true; assertTrue(s.hello(3_000)); s.tell(); until("it's kept") { peer.file(hash) != null }
    }

    /** The torrent is started afresh (it's downloaded now, not only got ready): the new connection counts, whatever becomes of the one before. */
    @Test fun startedAfresh() {
        knows = false; val (info, hash) = info(1); val before = Server(hash, info); assertFalse(before.hello(600)); val now = Server(hash, info); knows = true
        assertTrue(now.hello(3_000)); now.tell(); until("it's kept") { peer.file(hash) != null }; before.s.close()
    }

    /** Something else than it should be isn't kept; and somebody who only ever sends that isn't asked for good. */
    @Test fun somethingElse() {
        val (info, hash) = info(1); val wrong = info.copyOf().also { it[200] = (it[200] + 1).toByte() }
        repeat(5) { val s = Server(hash, wrong); assertTrue(s.hello(3_000)); s.tell(); Thread.sleep(100); assertNull(peer.file(hash)) }
        assertNull(who(hash).second); assertTrue("${who(hash).first}", who(hash).first > 600)
    }

    /** Whoever else comes along gets nowhere. */
    @Test fun somebodyElse() {
        val (_, hash) = info(1); val port = who(hash).second!!
        for (b in listOf("GET / HTTP/1.1\r\n\r\n".padEnd(80, 'x').toByteArray(), ByteArray(68))) Socket("127.0.0.1", port).use { it.soTimeout = 3_000; it.getOutputStream().write(b); assertEquals(-1, runCatching { it.getInputStream().read() }.getOrDefault(-1)) }
        assertNull(peer.file("../../etc/passwd")); assertNull(peer.file("x".repeat(40)))
    }
}
