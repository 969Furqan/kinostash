package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import app.kinostash.android.platform.replaceFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Everything you'd hate to lose (library, history, addons, settings) in one file, to keep safe or
 * move to another phone or PC. Phone and Windows backups restore on either.
 *
 * Left out on purpose: sign-ins and group identities (restoring them elsewhere would clone an
 * account), Windows folder paths, caches, and the downloaded videos themselves.
 */
object Backup {
    const val FORMAT = 1
    const val MIME = "application/json"

    /** Data files, as written by their stores. */
    val FILES = listOf(
        "library.json", "library_categories.json", "watch_history.json", "search_history.json",
        "addons.json", "last_streams.json", "own_links.json", "waiting_for.json", "ratings.json",
    )

    /** Addons are the device's; the rest is the profile's (see Profiles). */
    private fun dirFor(platform: app.kinostash.android.platform.Platform, name: String) = if (name == "addons.json") platform.filesDir else platform.profileDir

    /** Settings stores worth carrying over. */
    val PREFS = listOf(
        "settings", "appearance", "catalog", "track_memory", "skip_learned", "skip_times",
        "downloads", "library_view", "downloads_view", "player_ui",
    )

    data class Summary(val created: Long, val from: String, val version: String, val files: Int, val settings: Int, val libraryItems: Int, val historyItems: Int)

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "kinostash-backup-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now)) + ".json"

    fun export(platform: Platform, now: Long = System.currentTimeMillis()): String {
        app.kinostash.android.Core.saveNow(whole = true) // (where you are in what's playing, too)
        val files = JSONObject()
        FILES.forEach { name -> File(dirFor(platform, name), name).takeIf { it.isFile }?.let { files.put(name, it.readText()) } }
        val prefs = JSONObject()
        PREFS.forEach { store ->
            val values = JSONObject()
            platform.prefs(store).all().forEach { (k, v) ->
                val typed = when (v) {
                    is Boolean -> JSONObject().put("t", "b").put("v", v)
                    is Int -> JSONObject().put("t", "i").put("v", v)
                    is Long -> JSONObject().put("t", "l").put("v", v)
                    is Float -> JSONObject().put("t", "s").put("v", v.toString())
                    is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                    null -> return@forEach
                    else -> JSONObject().put("t", "s").put("v", v.toString())
                }
                values.put(k, typed)
            }
            if (values.length() > 0) prefs.put(store, values)
        }
        return JSONObject()
            .put("kinostash_backup", FORMAT)
            .put("created", now)
            .put("from", platform.deviceInfo)
            .put("version", platform.appVersion)
            .put("files", files)
            .put("prefs", prefs)
            .toString()
    }

    /** What's in a backup, to show before restoring; null if it isn't a Kinostash backup. */
    fun summary(text: String): Summary? = runCatching {
        val o = JSONObject(text)
        if (o.optInt("kinostash_backup", 0) !in 1..FORMAT) return null
        val files = o.optJSONObject("files") ?: JSONObject()
        fun count(name: String) = files.optString(name, "").takeIf { it.isNotBlank() }?.let { runCatching { JSONArray(it).length() }.getOrNull() ?: runCatching { JSONObject(it).length() }.getOrNull() } ?: 0
        val prefs = o.optJSONObject("prefs") ?: JSONObject()
        Summary(
            created = o.optLong("created"), from = o.optString("from"), version = o.optString("version"),
            files = files.length(), settings = prefs.keys().asSequence().sumOf { prefs.getJSONObject(it).length() },
            libraryItems = count("library.json"), historyItems = count("watch_history.json"),
        )
    }.getOrNull()

    /**
     * Put a backup in place. Restored settings stores are replaced as a whole; data files are
     * swapped in atomically. The app should restart afterwards so everything reloads from disk.
     */
    fun restore(platform: Platform, text: String): Boolean {
        app.kinostash.android.Core.saveNow()
        return runCatching { restoreOrThrow(platform, text) }.getOrDefault(false)
    }

    private fun restoreOrThrow(platform: Platform, text: String): Boolean {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return false
        if (o.optInt("kinostash_backup", 0) !in 1..FORMAT) return false
        val files = o.optJSONObject("files") ?: JSONObject()
        // Check and stage everything first: a bad entry or a full disk changes nothing.
        val staged = FILES.filter { files.has(it) }.map { name ->
            if (files.opt(name) !is String) return false
            Triple(name, File(platform.filesDir, "$name.restore"), File(dirFor(platform, name), name))
        }
        val swapped = mutableListOf<Pair<File?, File>>() // (copy of the file it replaced, or none; the file)
        try {
            staged.forEach { (name, tmp, _) -> tmp.writeText(files.getString(name)) }
            // Then swap; if one can't be swapped in, put back the ones that were, so it's all or nothing.
            for ((name, tmp, target) in staged) {
                target.parentFile?.mkdirs()
                val before = target.takeIf { it.isFile }?.copyTo(File(platform.filesDir, "$name.before-restore"), overwrite = true)
                if (!replaceFile(tmp, target)) {
                    before?.delete()
                    swapped.asReversed().forEach { (prev, t) -> if (prev != null) replaceFile(prev, t) else t.delete() }
                    return false
                }
                swapped += before to target
            }
        } catch (e: Throwable) {
            swapped.asReversed().forEach { (prev, t) -> if (prev != null) replaceFile(prev, t) else t.delete() }
            throw e
        } finally {
            staged.forEach { it.second.delete() }
        }
        swapped.forEach { it.first?.delete() }
        if (files.has(WatchHistory.FILE)) File(platform.profileDir, WatchHistory.PLAYING).delete() // (that belonged to the one it replaced)
        val prefs = o.optJSONObject("prefs") ?: JSONObject()
        for (store in PREFS) {
            val values = prefs.optJSONObject(store) ?: continue
            val e = platform.prefs(store).edit().clear()
            for (k in values.keys()) {
                val typed = values.optJSONObject(k) ?: continue
                when (typed.optString("t")) {
                    "b" -> e.putBoolean(k, typed.optBoolean("v"))
                    "i" -> e.putInt(k, typed.optInt("v"))
                    "l" -> e.putLong(k, typed.optLong("v"))
                    "set" -> e.putStringSet(k, typed.optJSONArray("v")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet())
                    else -> e.putString(k, typed.optString("v"))
                }
            }
            e.commit()
        }
        return true
    }
}
