package app.kinostash.android.server

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * A small web server for this device's players, and nobody else: [serve] answers one question, and then that connection is over.
 * (At another [address] of this device it's for a TV at home: see [app.kinostash.android.cast.CastServer].)
 */
internal class PlayerServer(private val name: String, private val address: InetAddress = InetAddress.getByName("127.0.0.1"), private val serve: (Question, Socket) -> Unit) {
    class Question(val method: String, val path: String, val headers: Map<String, String>)

    private val server: ServerSocket by lazy {
        ServerSocket(0, 50, address).also { s ->
            thread(isDaemon = true, name = name) { while (true) { val c = try { s.accept() } catch (e: java.io.IOException) { if (s.isClosed) return@thread else continue }; thread(isDaemon = true, name = name) { c.use { runCatching { hear(it) } } } } }
        }
    }
    val port: Int get() = server.localPort
    /** Nobody gets in any more. */
    fun close() { runCatching { server.close() } }

    private fun hear(s: Socket) {
        s.soTimeout = 30_000
        val input = s.getInputStream().buffered()
        val (method, path) = input.line()?.split(' ')?.takeIf { it.size >= 2 } ?: return
        val headers = generateSequence { input.line()?.takeIf { it.isNotEmpty() } }.take(100).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        serve(Question(method, path, headers), s)
    }

    private fun InputStream.line(): String? {
        val b = StringBuilder()
        while (true) { val c = read(); if (c < 0) return b.toString().ifEmpty { null }; if (c == '\n'.code) return b.toString().trimEnd('\r'); if (b.length > 16_000) return null; b.append(c.toChar()) }
    }

    companion object {
        /** A part of an address that no other app can guess. */
        fun secret(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

        fun OutputStream.answer(code: Int, headers: List<Pair<String, String>> = listOf("Content-Length" to "0")) =
            write(("HTTP/1.1 $code Kinostash\r\n" + headers.joinToString("") { (k, v) -> "$k: $v\r\n" } + "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
    }
}
