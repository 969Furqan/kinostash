package app.kinostash.desktop

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * What the streaming server does with a torrent, in small: the film comes in whole pieces, one every
 * [pieceMs], for those who are reading it in turn, from where they are on. What's there is handed out at
 * once. Who hangs up isn't served any more.
 */
class InPieces(private val file: File, count: Int, private val pieceMs: Long) : Closeable {
    private val size = file.length()
    private val piece = (size + count - 1) / count
    private val lock = Object()
    private val there = BooleanArray(count)
    private val readers = ArrayList<Reader>()
    private class Reader(@Volatile var at: Int)
    /** The pieces that came in, in order. */
    val came = CopyOnWriteArrayList<Int>()

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val base = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) { runCatching { while (true) server.accept().let { s -> thread(isDaemon = true) { s.use { runCatching { serve(it) } } } } } }
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val next = synchronized(lock) { readers.firstNotNullOfOrNull { r -> (r.at until count).firstOrNull { !there[it] }?.also { readers -= r; readers += r } } ?: run { lock.wait(50); null } } ?: continue
                Thread.sleep(pieceMs)
                synchronized(lock) { there[next] = true; came += next; lock.notifyAll() }
            }
        }
    }

    override fun close() = server.close()

    private fun Socket.hungUp(): Boolean = try { soTimeout = 1; getInputStream().read() < 0 } catch (e: SocketTimeoutException) { false }

    private fun serve(s: Socket) {
        val asked = s.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine()?.takeIf { it.isNotEmpty() } }.toList() }
        val out = s.getOutputStream()
        if ("/stats.json" in asked.first() || !asked.first().startsWith("GET")) return out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        val (from, to) = Regex("bytes=(\\d+)-(\\d*)").find(asked.firstOrNull { it.startsWith("Range:", ignoreCase = true) } ?: "bytes=0-")!!.destructured
            .let { (a, b) -> a.toLong() to minOf(b.toLongOrNull() ?: (size - 1), size - 1) }
        val me = Reader((from / piece).toInt())
        synchronized(lock) { readers += me; lock.notifyAll() }
        try {
            RandomAccessFile(file, "r").use { f ->
                var at = from; val b = ByteArray(16 * 1024); f.seek(at)
                while (at <= to) {
                    me.at = (at / piece).toInt()
                    while (synchronized(lock) { if (!there[me.at]) lock.wait(20); !there[me.at] }) if (s.hungUp()) return
                    if (at == from) out.write("HTTP/1.1 206 Partial Content\r\nContent-Type: video/x-matroska\r\nAccept-Ranges: bytes\r\nContent-Range: bytes $from-$to/$size\r\nContent-Length: ${to - from + 1}\r\nConnection: close\r\n\r\n".toByteArray())
                    val n = f.read(b, 0, minOf(b.size.toLong(), to - at + 1, piece - at % piece).toInt())
                    out.write(b, 0, n); at += n
                }
                out.flush()
            }
        } finally { synchronized(lock) { readers -= me } }
    }
}
