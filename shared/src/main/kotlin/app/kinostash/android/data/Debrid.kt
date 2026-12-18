package app.kinostash.android.data

import app.kinostash.android.Core
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

/** A debrid service: it fetches torrents on its fast servers and streams them to you as plain links. */
enum class DebridService(
    /** The service's option name in Torrentio's configuration. */
    val torrentioKey: String,
    val label: String,
    /** Where to find your API key on the service's website. */
    val keyPage: String,
) {
    REAL_DEBRID("realdebrid", "Real-Debrid", "https://real-debrid.com/apitoken"),
    ALL_DEBRID("alldebrid", "AllDebrid", "https://alldebrid.com/apikeys"),
    PREMIUMIZE("premiumize", "Premiumize", "https://www.premiumize.me/account"),
    TORBOX("torbox", "TorBox", "https://torbox.app/settings"),
}

/** Your account on a debrid service, as it answered when the key was checked. */
data class DebridAccount(val service: DebridService, val user: String?, val premium: Boolean, val premiumUntil: Long?) {
    /** "Premium until 3 Mar 2027", "Not premium: only cached files play". */
    fun statusLine(now: Long = System.currentTimeMillis()): String = when {
        !premium -> "No premium: ${service.label} won't stream until you renew"
        premiumUntil != null && premiumUntil > now ->
            "Premium until " + java.time.Instant.ofEpochMilli(premiumUntil).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy"))
        else -> "Premium"
    }
}

/**
 * A debrid account in Settings, instead of configuring each addon on its website: paste the key
 * once and Kinostash checks it, then sets Torrentio up with it, showing only copies the service
 * already has ready (they start instantly, at full speed, and the "Play best" pick prefers them).
 * Other torrent addons keep working alongside, for titles the service doesn't have yet.
 */
object Debrid {
    private val prefs get() = Core.platform.prefs("debrid")

    val service: DebridService? get() = prefs.getString("service", null)?.let { s -> DebridService.entries.firstOrNull { it.name == s } }
    val key: String? get() = prefs.getString("key", null)?.takeIf { it.isNotBlank() }
    val user: String? get() = prefs.getString("user", null)

    /** Ask the service who this key belongs to. Throws with a plain message when it's wrong or unreachable. */
    suspend fun check(service: DebridService, key: String): DebridAccount = withContext(Dispatchers.IO) {
        val k = key.trim()
        if (k.length < 8) throw IOException("That key looks too short")
        val req = when (service) {
            DebridService.REAL_DEBRID -> Request.Builder().url("https://api.real-debrid.com/rest/1.0/user").header("Authorization", "Bearer $k")
            DebridService.ALL_DEBRID -> Request.Builder().url("https://api.alldebrid.com/v4/user?agent=kinostash").header("Authorization", "Bearer $k")
            DebridService.PREMIUMIZE -> Request.Builder().url("https://www.premiumize.me/api/account/info?apikey=" + URLEncoder.encode(k, "UTF-8"))
            DebridService.TORBOX -> Request.Builder().url("https://api.torbox.app/v1/api/user/me").header("Authorization", "Bearer $k")
        }.header("User-Agent", "Kinostash").build()
        val (code, body) = try {
            AddonClient.http.newCall(req).execute().use { it.code to (it.body?.string() ?: "") }
        } catch (e: IOException) { throw IOException("Couldn't reach ${service.label}. Check your connection.") }
        parse(service, code, body)
    }

    /** The service's answer about an account, as [DebridAccount]; throws when the key isn't accepted. */
    fun parse(service: DebridService, code: Int, body: String, now: Long = System.currentTimeMillis()): DebridAccount {
        val j = runCatching { JSONObject(body) }.getOrNull()
        val rejected = IOException("${service.label} didn't accept that key. Copy it again from ${service.keyPage.removePrefix("https://")}")
        if (code == 401 || code == 403) throw rejected
        if (j == null || code !in 200..299) throw IOException("${service.label} answered with an error (HTTP $code). Try again in a moment.")
        return when (service) {
            DebridService.REAL_DEBRID -> {
                if (j.has("error")) throw rejected
                val until = j.optString("expiration").takeIf { it.isNotBlank() }?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
                DebridAccount(service, j.optString("username").ifBlank { null }, j.optString("type") == "premium" || j.optLong("premium") > 0, until)
            }
            DebridService.ALL_DEBRID -> {
                if (j.optString("status") != "success") throw rejected
                val u = j.optJSONObject("data")?.optJSONObject("user") ?: throw rejected
                DebridAccount(service, u.optString("username").ifBlank { null }, u.optBoolean("isPremium"), u.optLong("premiumUntil").takeIf { it > 0 }?.times(1000))
            }
            DebridService.PREMIUMIZE -> {
                if (j.optString("status") != "success") throw rejected
                val until = j.optLong("premium_until", 0).takeIf { it > 0 }?.times(1000)
                DebridAccount(service, j.optString("customer_id").ifBlank { null }, until != null && until > now, until)
            }
            DebridService.TORBOX -> {
                if (!j.optBoolean("success")) throw rejected
                val d = j.optJSONObject("data") ?: throw rejected
                val until = d.optString("premium_expires_at").takeIf { it.isNotBlank() && it != "null" }?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
                DebridAccount(service, d.optString("email").ifBlank { null }, d.optInt("plan") > 0, until)
            }
        }
    }

    // --- Torrentio's configuration (https://torrentio.strem.fun/<options>/manifest.json) -----------

    const val TORRENTIO = "https://torrentio.strem.fun"
    private const val TORRENTIO_ID = "com.stremio.torrentio.addon"

    /** Torrentio's options, in order: "sort=qualitysize|realdebrid=KEY" -> [(sort, qualitysize), (realdebrid, KEY)]. */
    fun options(manifestUrl: String?): List<Pair<String, String>> {
        val base = manifestUrl?.takeIf { it.startsWith(TORRENTIO) } ?: return emptyList()
        val cfg = base.removePrefix(TORRENTIO).removeSuffix("/manifest.json").trim('/')
        if (cfg.isEmpty()) return emptyList()
        return URLDecoder.decode(cfg, "UTF-8").split('|').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 && it[0].isNotBlank() }?.let { it[0] to it[1] } }
    }

    /**
     * [manifestUrl]'s Torrentio set up for [service] with [key] (or with no debrid, given nulls),
     * keeping your other Torrentio options (providers, sorting, languages…).
     */
    fun torrentioUrl(manifestUrl: String?, service: DebridService?, key: String?): String {
        val debridKeys = DebridService.entries.map { it.torrentioKey }.toSet() + setOf("debridlink", "offcloud", "putio", "easydebrid", "debridoptions")
        val kept = options(manifestUrl).filter { it.first !in debridKeys }
        val added = if (service != null && key != null) listOf(service.torrentioKey to key.trim(), "debridoptions" to "nodownloadlinks") else emptyList()
        val all = kept + added
        if (all.isEmpty()) return "$TORRENTIO/manifest.json"
        return "$TORRENTIO/" + all.joinToString("|") { (k, v) -> "$k=$v" } + "/manifest.json"
    }

    /** Check [key], then set Torrentio up with it (installing Torrentio if you'd removed it) and remember the account. */
    suspend fun connect(service: DebridService, key: String): DebridAccount {
        val account = check(service, key)
        val current = Core.addons.addons.value.firstOrNull { it.id == TORRENTIO_ID }?.transportUrl
        Core.addons.install(torrentioUrl(current, service, key))
        prefs.edit().putString("service", service.name).putString("key", key.trim()).putString("user", account.user).apply()
        return account
    }

    /** After the addons were replaced (e.g. from a Stremio account): set Torrentio up with the saved key again. */
    suspend fun reapply() {
        val s = service ?: return
        val k = key ?: return
        val current = Core.addons.addons.value.firstOrNull { it.id == TORRENTIO_ID }?.transportUrl
        val wanted = torrentioUrl(current, s, k)
        if (current != wanted) Core.addons.install(wanted)
    }

    /** Forget the account and put Torrentio back to plain torrents. */
    suspend fun disconnect() {
        val current = Core.addons.addons.value.firstOrNull { it.id == TORRENTIO_ID }?.transportUrl
        if (current != null) runCatching { Core.addons.install(torrentioUrl(current, null, null)) }
        prefs.edit().remove("service").remove("key").remove("user").apply()
    }

    /** The key with all but its last 4 characters hidden, for showing in Settings. */
    fun masked(key: String?): String = key?.let { "•".repeat(6) + it.takeLast(4) } ?: ""
}
