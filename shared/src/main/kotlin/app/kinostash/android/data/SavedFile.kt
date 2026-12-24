package app.kinostash.android.data

import app.kinostash.android.Core
import app.kinostash.android.platform.writeAtomic
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A file with something you'd hate to lose (library, history, ratings, addons, groups, downloads).
 * One damaged entry costs only that entry. A file that can't be read at all is set aside as
 * "<name>.unreadable" rather than overwritten, and its last good copy (kept about once a day) is
 * used instead of starting empty.
 */
class SavedFile(private val file: File) {
    private val copy = File(file.path + ".good")

    /** What [parse] makes of the file, else of its last good copy; null when there's nothing to read. */
    fun <T : Any> load(parse: (String) -> T): T? {
        if (!file.isFile) return null
        val text = readText()
        if (text != null) runCatching { parse(text) }.getOrNull()?.let { keepCopy(text); return it }
        runCatching { file.copyTo(File(file.path + ".unreadable"), overwrite = true) }
        return runCatching { parse(copy.readText()) }.getOrNull()
    }

    fun save(text: String) { runCatching { file.writeAtomic(text) } }

    /** A long list, one after the other: all of it as one text would take a lot of memory. */
    fun <T> save(entries: List<T>, json: (T) -> JSONObject) {
        runCatching {
            file.writeAtomic { out ->
                val w = out.bufferedWriter()
                entries.forEachIndexed { i, e -> w.append(if (i == 0) '[' else ',').append(json(e).toString()) }
                if (entries.isEmpty()) w.append('[')
                w.append(']').flush()
            }
        }
    }

    /** Tried a few times: on Windows a virus scanner can hold a file for a moment. */
    private fun readText(): String? {
        repeat(5) { i ->
            runCatching { return file.readText() }
            Thread.sleep(40L * (i + 1))
        }
        return null
    }

    private fun keepCopy(text: String) {
        if (text.trim().length <= 2 || System.currentTimeMillis() - copy.lastModified() < DAY_MS) return // empty, or copied today
        // (By then the file can be gone: a profile that was removed. Nothing of it should come back.)
        Core.appScope.launch { runCatching { withoutCopying { if (file.isFile) copy.writeAtomic(text) } } }
    }

    companion object {
        private const val DAY_MS = 20 * 3600_000L
        private val copying = Any()

        /** Runs [block] while no safety copies are being written: a folder it deletes stays deleted. */
        fun <T> withoutCopying(block: () -> T): T = synchronized(copying, block)

        /** The entries of a JSON list that [read] makes sense of. Throws when there are some but none can be read. */
        fun <T : Any> list(text: String, read: (JSONArray, Int) -> T?): List<T> {
            val a = JSONArray(text)
            val out = (0 until a.length()).mapNotNull { i -> runCatching { read(a, i) }.getOrNull() }
            require(out.isNotEmpty() || a.length() == 0) { "Nothing readable in it" }
            return out
        }

        /** The same for a JSON object (in its order). */
        fun <T : Any> map(text: String, read: (JSONObject, String) -> T?): Map<String, T> {
            val o = JSONObject(text)
            val out = LinkedHashMap<String, T>()
            o.keys().forEach { k -> runCatching { read(o, k) }.getOrNull()?.let { out[k] = it } }
            require(out.isNotEmpty() || o.length() == 0) { "Nothing readable in it" }
            return out
        }
    }
}
