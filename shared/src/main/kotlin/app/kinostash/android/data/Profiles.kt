package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import app.kinostash.android.platform.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One person using this device. */
data class Profile(val id: String, val name: String, val color: Long) {
    val initial: String get() = name.trim().firstOrNull()?.uppercase() ?: "?"
}

/**
 * The people who use this device. Each has their own watch progress and history, Continue watching,
 * watched marks, library (My List), ratings, searches, per-show audio/subtitle choices and Stremio
 * account. Addons, settings, downloads and groups belong to the device and are shared.
 *
 * The first profile ([MAIN]) uses the files the app has always used, so nothing moves for people
 * who never add a second one. Switching restarts the app, so every store loads the new person's data.
 */
class Profiles(private val device: Platform) {
    private val prefs: Prefs = device.prefs("profiles")

    val all: List<Profile>
        get() = runCatching {
            val arr = JSONArray(prefs.getString("list", null) ?: "[]")
            (0 until arr.length()).map { i -> arr.getJSONObject(i).let { Profile(it.getString("id"), it.getString("name"), it.getLong("color")) } }
        }.getOrDefault(emptyList()).ifEmpty { listOf(Profile(MAIN, "Me", COLORS[0])) }

    val current: Profile get() = prefs.getString("current", null)?.let { id -> all.firstOrNull { it.id == id } } ?: all.first()

    /** More than one person: the app asks who's watching when it opens. */
    val several: Boolean get() = all.size > 1

    /** Ask "Who's watching?" when the app opens (with more than one profile). */
    var askAtStart: Boolean
        get() = prefs.getBoolean("ask_at_start", true)
        set(v) = prefs.edit().putBoolean("ask_at_start", v).apply()

    /** True once, right after switching: the app was restarted for the person just picked, so don't ask again. */
    fun takeJustSwitched(): Boolean {
        val v = prefs.getBoolean("just_switched", false)
        if (v) prefs.edit().putBoolean("just_switched", false).apply()
        return v
    }

    private fun save(list: List<Profile>) {
        prefs.edit().putString("list", JSONArray(list.map { JSONObject().put("id", it.id).put("name", it.name).put("color", it.color) }).toString()).apply()
    }

    /** Add a person (a name of up to 20 characters); returns the new profile. */
    fun add(name: String): Profile {
        val list = all
        val clean = name.trim().take(20).ifBlank { "Profile ${list.size + 1}" }
        val p = Profile(java.util.UUID.randomUUID().toString().replace("-", "").take(12), clean, COLORS[list.size % COLORS.size])
        save(list + p)
        return p
    }

    fun rename(id: String, name: String) {
        val clean = name.trim().take(20).ifBlank { return }
        save(all.map { if (it.id == id) it.copy(name = clean) else it })
    }

    /**
     * Remove a person and everything that was theirs on this device. The profile in use and the
     * first one (which holds the app's original files) can't be removed.
     */
    fun remove(id: String) {
        if (id == MAIN || id == current.id || all.none { it.id == id } || id.isBlank() || id.contains('/') || id.contains('\\') || id.contains("..")) return
        save(all.filterNot { it.id == id })
        SavedFile.withoutCopying { File(device.filesDir, "profiles/$id").deleteRecursively() }
        PERSONAL_PREFS.forEach { runCatching { device.prefs(prefsName(id, it)).edit().clear().commit() } }
    }

    /** Become [id] and restart the app so everything loads that person's data. */
    fun switchTo(id: String) {
        if (all.none { it.id == id }) return
        prefs.edit().putString("current", id).putBoolean("just_switched", true).commit()
        app.kinostash.android.Core.saveNow()
        device.restartApp()
    }

    /**
     * Videos another person on this device has started and not finished: their downloads are kept
     * when the person using the app has watched them (auto-delete).
     */
    fun inProgressElsewhere(): Set<String> {
        val me = current.id
        return all.filter { it.id != me }.flatMap { p ->
            runCatching { WatchHistory(platformFor(p)).entries.value }.getOrDefault(emptyList())
                .filter { !it.over && !it.upNext && it.positionMs > 0 }.map { it.videoId }
        }.toSet()
    }

    /** The platform as [profile] sees it: their own files and personal settings, the device's for the rest. */
    fun platformFor(profile: Profile = current): Platform = ProfilePlatform(device, profile.id)

    companion object {
        const val MAIN = "main"

        /** Avatar colours, in the order new profiles get them. */
        val COLORS = listOf(0xFFF5A623, 0xFF4FC3F7, 0xFFEF5350, 0xFF66BB6A, 0xFFAB47BC, 0xFFFFCA28, 0xFF26A69A, 0xFFEC407A)

        /** Settings stores that belong to a person rather than the device. */
        val PERSONAL_PREFS = setOf("stremio_account", "stremio_sync", "watch_sync", "track_memory", "library_view", "episode_notifier")

        fun prefsName(profileId: String, name: String) = if (profileId == MAIN) name else "p_${profileId}_$name"
    }
}

/** [Platform] for one profile: [profileDir] and the personal settings stores are theirs; everything else is the device's. */
private class ProfilePlatform(private val device: Platform, private val profileId: String) : Platform by device {
    override val profileDir: File =
        if (profileId == Profiles.MAIN) device.filesDir else File(device.filesDir, "profiles/$profileId").apply { mkdirs() }

    override fun prefs(name: String): Prefs =
        if (name in Profiles.PERSONAL_PREFS) device.prefs(Profiles.prefsName(profileId, name)) else device.prefs(name)
}
