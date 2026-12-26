package app.kinostash.android.data

import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.SmartDownloads
import app.kinostash.android.ui.TitleActions

/** Something that happened while you weren't looking, for the system's own notifications ([app.kinostash.android.platform.Platform.tell]). */
data class Notice(
    /** A later one with the same key takes this one's place. */
    val key: String,
    val kind: Kind,
    val title: String,
    val text: String,
    /** The film or show it's about, when that's known. */
    val metaType: String?,
    val metaId: String?,
    /** What "Watch" plays: the film, or the first of the episodes. */
    val watch: Watch?,
    /** What "Download" gets; none when they're here already, or come by themselves. */
    val download: List<String> = emptyList(),
    /** What it's about: the downloads (the next one of the show joins them), or the new episodes (told again when they're here). */
    val items: List<String> = emptyList(),
) {
    enum class Kind { DOWNLOADED, NEW_EPISODES, /** What you've been waiting for ([WaitingList]). */ AVAILABLE, /** What came of checking a download for damage. */ CHECKED }

    /** [code]: which one of several ("S1E3"). */
    data class Watch(val videoId: String, val code: String?)

    companion object {
        private const val MOST = 6
        private fun list(codes: List<String>) = codes.take(MOST).joinToString(", ") + if (codes.size > MOST) " and ${codes.size - MOST} more" else ""

        fun readyKey(id: String) = "ready:$id"
        fun newKey(id: String) = "new:$id"
        fun hereKey(id: String) = "here:$id"

        /** A film, or episodes of one show, that can be watched now. */
        fun available(of: List<WaitingList.Entry>): Notice {
            val first = of.first(); fun code(e: WaitingList.Entry) = e.label?.substringBefore(" · ")
            return Notice(
                hereKey(first.metaId), Kind.AVAILABLE, "Now available: ${first.name}", if (of.size == 1) first.label ?: "You can watch it now" else list(of.map { code(it) ?: it.name }),
                first.type, first.metaId, Watch(first.videoId, code(first).takeIf { of.size > 1 }), download = of.map { it.videoId }, items = of.map { it.videoId },
            )
        }

        /** [items], a film or episodes of one show, are downloaded. */
        fun downloaded(items: List<DownloadItem>): Notice {
            val sorted = items.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
            fun code(d: DownloadItem) = if (d.season != null && d.episode != null) "S${d.season}E${d.episode}" else null
            val first = sorted.first()
            return Notice(
                readyKey(first.groupKey), Kind.DOWNLOADED, "Ready to watch: ${first.groupName}",
                if (sorted.size > 1) "${sorted.size} episodes: " + list(sorted.map { code(it) ?: it.episodeTitle ?: it.title })
                else listOfNotNull(code(first), first.episodeTitle).joinToString(" ").ifBlank { "Downloaded" },
                first.metaType, first.metaId, first.videoId?.let { Watch(it, if (sorted.size > 1) code(first) else null) }, items = items.map { it.id },
            )
        }

        /** A download was checked for damage, or repaired: [how] it turned out, and [more] about that. */
        fun checked(d: DownloadItem, how: String, more: String) = Notice(
            "checked:${d.id}", Kind.CHECKED, "$how: ${d.groupName}", listOfNotNull(if (d.season != null && d.episode != null) "S${d.season}E${d.episode}:" else null, more).joinToString(" "),
            d.metaType, d.metaId, d.videoId?.let { Watch(it, null) }, items = listOf(d.id),
        )

        /** Episodes of one show came out. [upTo]: the one you'd watch next; [comeByThemselves]: they'll be downloaded anyway. */
        fun newEpisodes(eps: List<EpisodeRelease>, upTo: EpisodeRelease = eps.first(), comeByThemselves: Boolean = false): Notice {
            val first = eps.first()
            fun name(e: EpisodeRelease) = listOf(e.code, e.title).filter { it.isNotBlank() }.joinToString(" ")
            return Notice(
                newKey(first.metaId), Kind.NEW_EPISODES, (if (eps.size == 1) "New episode: " else "${eps.size} new episodes: ") + first.showName, list(eps.map(::name)),
                "series", first.metaId, Watch(upTo.videoId, upTo.code.takeIf { (eps.size > 1 || upTo.videoId != first.videoId) && it.isNotBlank() }),
                download = if (comeByThemselves) emptyList() else eps.map { it.videoId }, items = eps.map { it.videoId },
            )
        }
    }
}

/** All there is to tell, a few times a day: new episodes, and what you've been waiting for. */
object News {
    suspend fun look(): List<Notice> = part { EpisodeNews.look() } + part { Core.waiting.look() }
    private suspend fun part(look: suspend () -> List<Notice>) = try { look() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
}

/** Looks for new episodes of the shows in your library, and tells about each of them once. */
object EpisodeNews {
    suspend fun look(now: Long = System.currentTimeMillis()): List<Notice> {
        val on = Core.settings.episodeNotifications
        if (on) runCatching { Core.upcoming.refresh() }
        val prefs = Core.platform.prefs("episode_notifier")
        val (fresh, told) = Core.upcoming.news(prefs.getStringSet("told", null), prefs.getLong("last_check", now - Upcoming.DAY), now)
        prefs.edit().putLong("last_check", now).putStringSet("told", told).apply()
        if (!on) return emptyList() // (turned on again later: no pile of old ones)
        val followed = SmartDownloads.followed.shows.value.filter(SmartDownloads::looksAfter).map { it.metaId }.toSet()
        // (Those that have downloaded themselves already were told about then.)
        return fresh.filter { TitleActions.downloaded(it.videoId) == null }.groupBy { it.metaId }
            .map { (id, eps) -> Notice.newEpisodes(eps, Core.upcoming.upTo(id, now) ?: eps.first(), comeByThemselves = id in followed) }
    }
}
