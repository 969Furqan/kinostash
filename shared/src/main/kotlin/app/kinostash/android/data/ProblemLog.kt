package app.kinostash.android.data

import app.kinostash.android.Core
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What went wrong recently (playback errors, failed downloads, crashes), kept on this device only
 * so a report can be shared from Settings → About. Links and torrent hashes are blanked out before
 * anything is written, so a report never carries a debrid token or a magnet.
 */
object ProblemLog {
    const val MAX_ENTRIES = 60
    private const val SEP = "\n----\n"

    @Volatile private var dir: File? = null
    private val file get() = (dir ?: runCatching { Core.platform.filesDir }.getOrNull())?.let { File(it, "problems.log") }

    /** For crash handlers that run before (or without) Core: where to write. */
    fun init(filesDir: File) { dir = filesDir }

    /** Blank out what could identify an account or a file: URLs (host kept), magnets, info hashes. */
    fun redact(text: String): String = text
        .replace(Regex("""magnet:\?\S+"""), "magnet:…")
        .replace(Regex("""(https?://[^/\s:]+)(:\d+)?[^\s"')]*""")) { m -> m.groupValues[1] + "/…" }
        .replace(Regex("""\b[0-9a-fA-F]{40}\b""")) { it.value.take(6) + "…" }

    fun record(where: String, message: String, error: Throwable? = null) {
        runCatching {
            val f = file ?: return
            val trace = error?.let { e -> StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString().lines().take(25).joinToString("\n") }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val entry = redact("$stamp · $where\n$message" + (trace?.let { "\n$it" } ?: ""))
            synchronized(this) {
                val kept = entries(f).takeLast(MAX_ENTRIES - 1)
                f.writeText((kept + entry).joinToString(SEP))
            }
        }
    }

    private fun entries(f: File): List<String> =
        if (f.exists()) f.readText().split(SEP).filter { it.isNotBlank() } else emptyList()

    fun count(): Int = runCatching { file?.let { entries(it).size } ?: 0 }.getOrDefault(0)

    fun clear() { runCatching { file?.delete() } }

    /** The full report: version and system, then the newest problems first. */
    fun report(system: String): String {
        val list = runCatching { file?.let { entries(it) } }.getOrNull().orEmpty().asReversed()
        return "Kinostash ${runCatching { Core.platform.appVersion }.getOrDefault("?")} · $system\n" +
            "${list.size} problem${if (list.size == 1) "" else "s"} recorded (newest first)\n\n" + list.joinToString("\n\n")
    }

    /** Java's own idea of the system; Android adds the phone model through its platform. */
    fun systemLine(): String = listOfNotNull(
        System.getProperty("os.name"), System.getProperty("os.version"), System.getProperty("os.arch"),
    ).joinToString(" ")
}

/**
 * A playback failure said plainly: what happened, what to do, and which buttons help. Built from
 * the player's error code (Media3 names on Android, a short tag on desktop) and what was playing.
 */
data class PlaybackProblem(val title: String, val detail: String, val fixes: List<Fix>, val code: String, /** The download that's being repaired for it. */ val repairs: String? = null) {
    enum class Fix(val label: String) { RETRY("Retry"), OTHER_SOURCE("Try another source"), EXTERNAL("Open in another player") }

    companion object {
        fun explain(code: String, httpStatus: Int? = null, torrent: Boolean, local: Boolean): PlaybackProblem {
            val c = code.uppercase()
            fun p(title: String, detail: String, vararg fixes: Fix) = PlaybackProblem(title, detail, fixes.toList(), code + (httpStatus?.let { " · HTTP $it" } ?: ""))
            return when {
                local && ("FILE_NOT_FOUND" in c || "NO_PERMISSION" in c) ->
                    p("The downloaded file is missing", "It may have been moved, deleted or the storage removed. Download it again or stream it instead.", Fix.OTHER_SOURCE)
                "BAD_HTTP_STATUS" in c || httpStatus != null -> when (httpStatus) {
                    401, 403 -> p("This source refused the request", "The link needs an account or has expired. Pick another copy.", Fix.OTHER_SOURCE, Fix.RETRY)
                    404, 410 -> p("This link no longer works", "The file was removed from where it was hosted. Pick another copy.", Fix.OTHER_SOURCE)
                    in 500..599 -> p("The source's server is having trouble", "It's on their side; it often clears up in a minute.", Fix.RETRY, Fix.OTHER_SOURCE)
                    else -> p("This source sent an error", "Pick another copy, or try again.", Fix.OTHER_SOURCE, Fix.RETRY)
                }
                "CONNECTION_FAILED" in c || "TIMEOUT" in c || "NETWORK" in c -> if (torrent)
                    p("Lost touch with the streaming engine", "It may have been busy starting up. Trying again usually works.", Fix.RETRY, Fix.OTHER_SOURCE)
                else p("Couldn't reach this source", "Check your internet connection, then try again.", Fix.RETRY, Fix.OTHER_SOURCE)
                "READ_POSITION_OUT_OF_RANGE" in c -> p("This copy is incomplete", "The file ends early. Pick another copy.", Fix.OTHER_SOURCE)
                "CONTAINER_UNSUPPORTED" in c -> p("This file type isn't supported here", "Another player such as VLC can usually open it, or pick another copy.", Fix.EXTERNAL, Fix.OTHER_SOURCE)
                "MALFORMED" in c || "PARSING" in c -> p("This file is damaged or isn't a video", "Pick another copy; releases with more seeders are usually fine.", Fix.OTHER_SOURCE)
                "DECOD" in c || "FORMAT" in c -> p("Your device can't play this video's format", "Often a 10-bit or HEVC/x265 release. A 1080p x264 copy or another player usually works.", Fix.OTHER_SOURCE, Fix.EXTERNAL)
                "AUDIO" in c -> p("The sound couldn't start", "Another copy usually has a different audio format.", Fix.OTHER_SOURCE, Fix.RETRY)
                "STREAM_SERVER" in c -> p("The streaming engine didn't start", "Try again; if it keeps happening, restart Kinostash.", Fix.RETRY)
                "IO_UNSPECIFIED" in c && torrent -> p("This copy stopped sending data", "The people sharing it may have gone. Try again, or pick a copy with more seeders.", Fix.RETRY, Fix.OTHER_SOURCE)
                "IO" in c -> p("The connection to this source was lost", "Try again, or pick another copy.", Fix.RETRY, Fix.OTHER_SOURCE)
                else -> p("This video couldn't be played", "Try again, pick another copy, or open it in another player.", Fix.RETRY, Fix.OTHER_SOURCE, Fix.EXTERNAL)
            }
        }
    }
}
