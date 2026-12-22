package app.kinostash.desktop

import app.kinostash.android.platform.writeAtomic
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock
import java.util.UUID

/**
 * Kinostash runs once per person: two copies would write the same files, and the second would stop the first
 * one's streaming server. Started again (a click on its icon, a link in the browser, a film in Explorer), the
 * new copy tells the one that's running what to open, and goes away.
 */
class OneCopy(private val dir: File) {
    /**
     * What this copy is asked to open by one started after it (nothing: only to come to the front). False: it
     * can't just now, ask again. On a thread of its own; the other one waits for the answer.
     */
    @Volatile var onOpen: (List<String>) -> Boolean = { true }

    private var file: RandomAccessFile? = null
    private var lock: FileLock? = null
    @Volatile private var door: ServerSocket? = null
    private val note = File(dir, "running.json")

    /**
     * True: this copy is the one, go on. False: another one opens [args].
     * [stuck]: one is there that doesn't answer; whether to end it and go on here.
     */
    fun start(args: List<String>, patienceMs: Long = 15_000, stuck: () -> Boolean = { true }): Boolean {
        val end = System.currentTimeMillis() + patienceMs
        while (true) {
            if (take()) return true
            if (runCatching { handOver(args) }.getOrDefault(false)) return false
            if (System.currentTimeMillis() > end) {
                if (!stuck()) return false
                if (take()) return true // (it was only slow to go)
                endOther()
                take()
                return true
            }
            Thread.sleep(200) // it's just starting, or on its way out
        }
    }

    /** This one is on its way out: a copy started from here on waits until it's gone, and is the one then. */
    @Synchronized fun closing() {
        runCatching { door?.close() }; door = null
        if (lock != null) runCatching { note.writeAtomic(me().toString()) }
    }

    /** (The lock goes with the process, however that ends. This is for tests.) */
    @Synchronized internal fun gone() {
        closing()
        runCatching { lock?.release() }; lock = null
        runCatching { file?.close() }; file = null
    }

    /** Be the one, unless another is. When that can't be told here, two are better than none. */
    @Synchronized private fun take(): Boolean {
        val f = runCatching { dir.mkdirs(); RandomAccessFile(File(dir, "running.lock"), "rw") }.getOrElse { return true }
        val l = try { f.channel.tryLock() } catch (_: java.nio.channels.OverlappingFileLockException) { null } catch (_: java.io.IOException) { f.close(); return true }
        if (l == null) { f.close(); return false }
        file = f; lock = l
        runCatching { listen() }
        return true
    }

    private fun me() = JSONObject().put("pid", ProcessHandle.current().pid())

    private fun listen() {
        val s = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val secret = UUID.randomUUID().toString()
        door = s
        note.writeAtomic(me().put("port", s.localPort).put("secret", secret).toString())
        Thread({
            while (!s.isClosed) runCatching {
                s.accept().use { c ->
                    c.soTimeout = 3_000
                    val said = JSONObject(c.getInputStream().bufferedReader().readLine().orEmpty())
                    if (said.getString("secret") != secret) return@use
                    val args = said.getJSONArray("open").let { a -> List(a.length()) { a.getString(it) } }
                    if (door === s && onOpen(args)) c.getOutputStream().run { write("ok\n".toByteArray()); flush() }
                }
            }
        }, "one-copy").apply { isDaemon = true }.start()
    }

    private fun handOver(args: List<String>): Boolean {
        val other = JSONObject(note.readText())
        Socket().use { c ->
            c.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), other.getInt("port")), 1_000)
            runCatching { letItComeForward(other.getInt("pid")) }
            c.soTimeout = 6_000
            c.getOutputStream().run { write((JSONObject().put("secret", other.getString("secret")).put("open", JSONArray(args)).toString() + "\n").toByteArray()); flush() }
            return c.getInputStream().bufferedReader().readLine() == "ok"
        }
    }

    private fun endOther() {
        val pid = runCatching { JSONObject(note.readText()).getLong("pid") }.getOrNull() ?: return
        val other = ProcessHandle.of(pid).orElse(null) ?: return
        // The number may be another program's by now.
        if (pid == ProcessHandle.current().pid() || other.info().command().orElse("?") != ProcessHandle.current().info().command().orElse("")) return
        other.destroyForcibly()
        runCatching { other.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS) }
    }

    /** Windows only lets the program that was just clicked put a window in front: it passes that on. */
    private fun letItComeForward(pid: Int) {
        if (!System.getProperty("os.name").lowercase().contains("win")) return
        com.sun.jna.Native.load("user32", Front::class.java).AllowSetForegroundWindow(pid)
    }
    @Suppress("FunctionName")
    private interface Front : com.sun.jna.win32.StdCallLibrary { fun AllowSetForegroundWindow(pid: Int): Boolean }
}
