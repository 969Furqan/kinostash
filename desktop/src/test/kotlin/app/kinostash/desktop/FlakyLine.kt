package app.kinostash.desktop

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** The way to a server on this computer, as it is in life: it lags, gets stuck, breaks off, or dies without a word. */
class FlakyLine(private val to: Int) : Closeable {
    private val door = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port get() = door.localPort
    @Volatile var lagMs = 0L
    /** Nothing gets through until then; on connections that live on it all comes later. */
    @Volatile var stuckUntil = 0L
    /** Connections made before this get nothing through any more, though nothing says so. */
    @Volatile private var deadBefore = 0
    @Volatile private var made = 0
    /** Nobody gets in. */
    @Volatile var closed = false
    private val open = CopyOnWriteArrayList<Socket>()

    init {
        thread(isDaemon = true) {
            while (!door.isClosed) {
                val a = runCatching { door.accept() }.getOrNull() ?: break
                if (closed || System.currentTimeMillis() < stuckUntil) { a.close(); continue }
                val n = ++made
                val b = runCatching { Socket("127.0.0.1", to) }.getOrNull() ?: run { a.close(); null } ?: continue
                open += a; open += b
                fun pump(x: Socket, y: Socket) = thread(isDaemon = true) {
                    runCatching {
                        val i = x.getInputStream(); val o = y.getOutputStream(); val buf = ByteArray(16_384)
                        while (true) {
                            val k = i.read(buf); if (k < 0) break
                            if (lagMs > 0) Thread.sleep(lagMs)
                            while (System.currentTimeMillis() < stuckUntil) Thread.sleep(20)
                            if (n > deadBefore) { o.write(buf, 0, k); o.flush() }
                        }
                    }
                    if (n > deadBefore) { runCatching { x.close() }; runCatching { y.close() } }
                }
                pump(a, b); pump(b, a)
            }
        }
    }

    fun stick(ms: Long) { stuckUntil = System.currentTimeMillis() + ms }
    /** The network says that it's gone, and is for [ms]. */
    fun cut(ms: Long) { stuckUntil = System.currentTimeMillis() + ms; open.forEach { runCatching { it.close() } }; open.clear() }
    /** Nothing says so: what's sent just doesn't arrive. */
    fun die() { deadBefore = made }
    override fun close() { door.close(); open.forEach { runCatching { it.close() } } }
}

/** The relay itself (relay/server.mjs on Node); null where there's no Node. */
fun realRelay(port: Int): Process? {
    val dir = java.io.File("../relay").canonicalFile
    val node = runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false)
    if (!node || !java.io.File(dir, "node_modules/ws").exists()) return null
    return ProcessBuilder("node", "server.mjs").directory(dir)
        .apply { environment()["PORT"] = "$port"; environment()["DATA_DIR"] = java.nio.file.Files.createTempDirectory("relay").toString() }
        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().also { Thread.sleep(800) }
}
