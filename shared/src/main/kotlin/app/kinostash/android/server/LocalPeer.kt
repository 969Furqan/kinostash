package app.kinostash.android.server

import app.kinostash.android.platform.replaceFile
import app.kinostash.android.server.PlayerServer.Companion.answer
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread

/**
 * Learns from the streaming server what's in a torrent: which files, and a checksum for every piece of them. The server knows once
 * others have told it. But there's no address to ask it for that, and only some versions write it down, some of the time. Those who
 * share a torrent tell each other, though; every torrent program does (BEP 9 and 10). So this is one of them, for the server on this
 * device only: it hears of it from a tracker of its own ([source]), connects, and is asked.
 *
 * Nobody counts it among those who share a film: it says hello only once the server [knows] what's in it, and a moment later it's gone.
 * What it's told is kept in [folder], and it's certain: a torrent's own name is the checksum of just that.
 */
internal class LocalPeer(private val folder: File, private val knows: (hash: String) -> Boolean) {
    private val tracker = PlayerServer("torrent-tracker") { q, s -> announce(q.path, s.getOutputStream()) }
    private val room = Semaphore(16)
    private val peer: ServerSocket by lazy {
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { server ->
            thread(isDaemon = true, name = "torrent-peer") {
                while (true) {
                    val s = try { server.accept() } catch (e: IOException) { if (server.isClosed) return@thread else continue }
                    if (!room.tryAcquire()) { runCatching { s.close() }; continue }
                    thread(isDaemon = true, name = "torrent-peer-talks") { try { s.use(::meet) } catch (_: IOException) {} finally { room.release() } }
                }
            }
        }
    }
    /** Those that are being asked for, each on one connection, and how often the server wouldn't say. */
    private val asking = ConcurrentHashMap<String, Socket>()
    private val refused = ConcurrentHashMap<String, Int>()

    /** Where the server hears of it, one of the places where it looks for those who share [hash]. */
    fun source(hash: String) = "tracker:http://127.0.0.1:${tracker.port}/${hash.lowercase()}/announce"

    /** What's in that torrent, as a torrent file. Null as long as the server hasn't told. */
    fun file(hash: String): File? = File(folder, hash.lowercase()).takeIf { HASH.matches(it.name) && it.isFile }

    private fun announce(path: String, out: OutputStream) {
        val hash = path.split('/').getOrNull(1)?.takeIf(HASH::matches)
        val asks = hash != null && file(hash) == null && (refused[hash] ?: 0) < MOST_REFUSED
        val at = if (asks) byteArrayOf(127, 0, 0, 1, (peer.localPort shr 8).toByte(), peer.localPort.toByte()) else ByteArray(0)
        val said = "d8:intervali${if (asks) AGAIN_S else 3_600}e5:peers${at.size}:".toByteArray() + at + "e".toByteArray()
        out.answer(200, listOf("Content-Type" to "text/plain", "Content-Length" to "${said.size}")); out.write(said); out.flush()
    }

    private fun meet(s: Socket) {
        s.soTimeout = 20_000; s.tcpNoDelay = true
        val input = DataInputStream(s.getInputStream().buffered()); val out = s.getOutputStream()
        val hello = ByteArray(68).also(input::readFully)
        if (!hello.copyOf(HELLO.size).contentEquals(HELLO)) return
        val name = hello.copyOfRange(28, 48); val hash = name.joinToString("") { "%02x".format(it) }
        // (After it has told, the server comes back a few times.)
        if (file(hash) != null) return
        // (A torrent that's started afresh comes with a new connection, and the one before is over.)
        asking.put(hash, s)?.let { runCatching { it.close() } }
        try {
            // (It gives up on somebody who says nothing for twenty seconds. The tracker sends it here again then.)
            val until = System.nanoTime() + PATIENCE_MS * 1_000_000; var pause = 150L
            while (!knows(hash)) { if (System.nanoTime() > until || asking[hash] !== s) return; Thread.sleep(pause); pause = (pause * 5 / 4).coerceAtMost(1_000) }
            out.write(HELLO + ByteArray(8).also { it[5] = 0x10 } + name + "-KS0100-".toByteArray() + ByteArray(12).also(SecureRandom()::nextBytes))
            out.write(message(0, "d1:md11:ut_metadatai${OURS}eee"))
            val told = ask(input, out)
            if (told != null && MessageDigest.getInstance("SHA-1").digest(told).contentEquals(name)) keep(hash, told) else refused.merge(hash, 1, Int::plus)
        } finally { asking.remove(hash, s) }
    }

    /** What's in it, piece by piece. Null: the server wouldn't say. */
    private fun ask(input: DataInputStream, out: OutputStream): ByteArray? {
        var theirs = 0; var size = 0; var no = 0; var n = 0; val all = ByteArrayOutputStream()
        fun next() { out.write(message(theirs, "d8:msg_typei0e5:piecei${n}ee")); out.flush() }
        while (true) {
            val long = input.readInt()
            if (long == 0) continue // (it's still there)
            if (long !in 1..MOST_MESSAGE) return null
            val kind = input.readUnsignedByte(); val body = ByteArray(long - 1).also(input::readFully)
            if (kind != EXTENDED || body.isEmpty()) continue
            val text = String(body, 1, body.size - 1, Charsets.ISO_8859_1)
            fun number(of: String) = Regex("\\d:${of}i(\\d{1,9})e").find(text)?.groupValues?.get(1)?.toInt()
            when (body[0].toInt()) {
                0 -> { theirs = number("ut_metadata") ?: return null; size = number("metadata_size") ?: 0; next() }
                OURS -> {
                    val end = text.indexOf("ee").takeIf { it >= 0 }?.let { it + 2 } ?: return null // (then comes the piece itself)
                    val what = text.substring(0, end); fun said(of: String) = Regex("\\d:${of}i(\\d{1,9})e").find(what)?.groupValues?.get(1)?.toInt()
                    if (said("msg_type") != 1) { if (++no > 3) return null; Thread.sleep(300); next(); continue }
                    if (said("piece") != n) continue
                    said("total_size")?.let { size = it }
                    val k = text.length - end; all.write(body, 1 + end, k); n++
                    if (size > 0 && all.size() >= size || k < PIECE) return all.toByteArray()
                    if (all.size() > MOST) return null
                    next()
                }
            }
        }
    }

    private fun message(to: Int, text: String): ByteArray =
        ByteBuffer.allocate(6 + text.length).putInt(2 + text.length).put(EXTENDED.toByte()).put(to.toByte()).put(text.toByteArray(Charsets.ISO_8859_1)).array()

    private fun keep(hash: String, told: ByteArray) {
        folder.mkdirs()
        val new = File(folder, "$hash.new"); new.outputStream().use { it.write("d4:info".toByteArray()); it.write(told); it.write('e'.code) }
        replaceFile(new, File(folder, hash))
        folder.listFiles()?.sortedByDescending { it.lastModified() }?.drop(MOST_KEPT)?.forEach { it.delete() }
    }

    private companion object {
        val HASH = Regex("[0-9a-f]{40}")
        val HELLO = byteArrayOf(19) + "BitTorrent protocol".toByteArray()
        /** The kind of message that's for whatever was added later, and the number that has here. */
        const val EXTENDED = 20
        const val OURS = 3
        const val PIECE = 16 * 1024
        const val MOST_MESSAGE = 4 * 1024 * 1024
        const val MOST = 32 * 1024 * 1024
        const val MOST_KEPT = 40
        const val MOST_REFUSED = 5
        const val PATIENCE_MS = 17_000L
        /** The server asks the tracker again after so many seconds. */
        const val AGAIN_S = 5
    }
}
