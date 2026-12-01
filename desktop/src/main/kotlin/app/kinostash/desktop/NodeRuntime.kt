package app.kinostash.desktop

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * The official Node.js runtime that runs Stremio's server.js. Downloaded once from nodejs.org on
 * first use and checked against pinned SHA-256 hashes (the same Node version as on Android).
 */
object NodeRuntime {
    private const val VERSION = "v18.20.4"
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")
    private val arch = System.getProperty("os.arch").lowercase()

    private data class Dist(val file: String, val sha256: String)
    private val dist: Dist get() = when {
        isWindows -> Dist("node-$VERSION-win-x64.zip", "a2864d9048fb83cc85e3b2c3d18f5731b69cae8964bb029f5cdecbb0820eccd7")
        arch == "aarch64" || arch == "arm64" -> Dist("node-$VERSION-linux-arm64.tar.gz", "f4e0b8b1a89e5d6529e517d57b42ac5cbab0562d86e88566d8e90578257e2b16")
        else -> Dist("node-$VERSION-linux-x64.tar.gz", "c4b0827dc47609d0a8379e6de6c74b3934da0b1312c733b5ebdcac16e3f1e954")
    }

    /** Path to the node executable, downloading it first if needed (blocking). */
    @Synchronized
    fun ensure(baseDir: File): File {
        val root = File(baseDir, "node/$VERSION")
        val exe = if (isWindows) File(root, "node.exe") else File(root, "bin/node")
        if (exe.exists()) return exe
        val http = OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).build()
        val archive = File(baseDir, "node/${dist.file}").apply { parentFile.mkdirs() }
        http.newCall(Request.Builder().url("https://nodejs.org/dist/$VERSION/${dist.file}").build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Couldn't download Node.js (HTTP ${r.code})")
            archive.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        if (sha != dist.sha256) { archive.delete(); throw IOException("Node.js download failed verification") }
        val tmp = File(baseDir, "node/extract").apply { deleteRecursively(); mkdirs() }
        if (isWindows) unzip(archive, tmp)
        else {
            val p = ProcessBuilder("tar", "-xzf", archive.absolutePath, "-C", tmp.absolutePath).redirectErrorStream(true).start()
            if (p.waitFor() != 0) throw IOException("Couldn't unpack Node.js: " + p.inputStream.bufferedReader().readText())
        }
        val unpacked = tmp.listFiles()?.singleOrNull { it.isDirectory } ?: throw IOException("Unexpected Node.js archive")
        root.parentFile.mkdirs(); root.deleteRecursively()
        if (!unpacked.renameTo(root)) throw IOException("Couldn't install Node.js")
        tmp.deleteRecursively(); archive.delete()
        if (!isWindows) exe.setExecutable(true)
        return exe
    }

    private fun unzip(zip: File, into: File) {
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val f = File(into, e.name)
                if (!f.canonicalPath.startsWith(into.canonicalPath)) throw IOException("Bad zip entry")
                if (e.isDirectory) f.mkdirs() else { f.parentFile.mkdirs(); f.outputStream().use { z.copyTo(it) } }
            }
        }
    }
}
