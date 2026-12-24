package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** One file of a torrent: its place in it ([idx]; -1: whichever is the biggest), its name with the folders it's in, and its size (0: not known). */
data class TorrentFile(val idx: Int, val name: String, val size: Long = 0)

/** What the others who have a torrent say it is. */
data class TorrentInfo(val name: String, val files: List<TorrentFile>) {
    /** The films or episodes in it, in their order ("Episode 2" before "Episode 10"), without samples, bonus material and a site's own little clip. */
    val videos: List<TorrentFile> by lazy {
        val all = files.filter { FileTitle.isVideo(it.name) }
        val big = all.maxOfOrNull { it.size } ?: 0
        val real = all.filter { it.size >= big / 20 }
        real.filterNot { FileTitle.isExtra(it.name) }.ifEmpty { real }.sortedBy { f -> f.name.lowercase().replace(NUMBER) { it.value.padStart(6, '0') } }
    }

    companion object {
        private val NUMBER = Regex("""\d{1,5}""")

        /** From the streaming server's answer; null when that doesn't say. */
        fun from(text: String): TorrentInfo? = runCatching {
            val o = JSONObject(text)
            val files = o.getJSONArray("files")
            TorrentInfo(o.getString("name"), (0 until files.length()).map { i ->
                files.getJSONObject(i).let { TorrentFile(i, it.getString("path").replace('\\', '/'), it.optLong("length")) }
            })
        }.getOrNull()?.takeIf { it.files.isNotEmpty() }
    }
}

/**
 * The magnet and video links you opened yourself. Each is a copy of its title, or of some of its
 * episodes: first among the copies there, and the one Play takes. A link whose title isn't known
 * has a page of its own.
 */
class OwnLinks(platform: Platform) {
    /** What a link leads to: a torrent ([infoHash], and who may know the others that have it) or a video's address ([url]). [name]: as the link has it. */
    data class Copy(val infoHash: String?, val url: String?, val trackers: List<String> = emptyList(), val name: String? = null) {
        val key: String get() = infoHash ?: url.orEmpty()
    }

    /** [copies]: which film or episode (by video id) each of its files is. */
    data class Link(val copy: Copy, val name: String, val titleId: String, val type: String, val copies: Map<String, TorrentFile>)

    private val file = SavedFile(File(platform.profileDir, "own_links.json"))
    /** Newest first. */
    @Volatile private var links: List<Link> = file.load { text -> SavedFile.list(text) { a, i -> read(a.getJSONObject(i)) } }.orEmpty()
    /** Which copies there are has changed. */
    var onChange: (() -> Unit)? = null

    fun has(link: Link): Boolean = links.any { it.copy.key == link.copy.key && it.titleId == link.titleId }

    /** (Once its title is known, the page of its own it had until then stays: it may be in the library, or half watched.) */
    @Synchronized fun add(link: Link) {
        if (links.firstOrNull() != link) change((listOf(link) + links.filterNot { it.copy.key == link.copy.key && isOwn(it.titleId) == isOwn(link.titleId) }).take(MAX))
    }

    /** Whether [stream] is here because of a link that can go. (A page of a link's own can't: that would be all there is of it.) */
    fun canForget(stream: StreamItem, titleId: String): Boolean = stream.own && !isOwn(titleId) && links.any { it.copy.key == (stream.infoHash ?: stream.url) }

    /** No longer list the copy [stream] is. */
    @Synchronized fun forget(stream: StreamItem) = change(links.filterNot { it.copy.key == (stream.infoHash ?: stream.url) && !isOwn(it.titleId) })

    /** A film sent here from another device, or by a watch party, may have a page only known there: keep one like it, to find it again. */
    @Synchronized fun learn(r: app.kinostash.android.player.PlayRequest) {
        val s = r.stream?.takeIf { isOwn(r.metaId) && !hasCopy(r.videoId) } ?: return
        val before = links.firstOrNull { it.titleId == r.metaId }
        val copy = before?.copy ?: Copy(s.infoHash, s.url.takeIf { s.infoHash == null }, s.trackers.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") }, r.metaName)
        val file = TorrentFile(s.fileIdx ?: -1, s.filename ?: r.metaName)
        if (copy.key.isNotEmpty()) add(Link(copy, before?.name ?: r.metaName, r.metaId, r.metaType, before?.copies.orEmpty() + (r.videoId to file)))
    }

    private fun change(to: List<Link>) {
        links = to
        file.save(JSONArray().apply { to.forEach { put(write(it)) } }.toString())
        onChange?.invoke()
    }

    /** The link behind a page of its own, to pass on. (Not one opened for a title everybody can look up.) */
    fun shareable(titleId: String): String? = links.firstOrNull { it.titleId == titleId && isOwn(titleId) }?.let { l -> stream(l, l.copies.values.first()) }?.let(StreamLinks::copyable)

    /** Whether there's a copy of this film or episode. */
    fun hasCopy(videoId: String): Boolean = links.any { videoId in it.copies }

    /** The copies of this film or episode, the link opened last first. */
    fun streams(videoId: String): List<StreamItem> = links.mapNotNull { l -> l.copies[videoId]?.let { stream(l, it) } }

    private fun stream(l: Link, f: TorrentFile): StreamItem {
        val name = f.name.substringAfterLast('/')
        // A file in a season's folder may leave it to the folder to say how good it is.
        val said = if (VideoQuality.parse(name) == null && l.name != name) "$name\n${l.name}" else name
        return StreamItem(
            addonName = NAME, name = NAME, description = listOfNotNull(said, sizeOf(f.size)).joinToString("\n"),
            infoHash = l.copy.infoHash, fileIdx = f.idx.takeIf { it >= 0 && l.copy.infoHash != null }, url = l.copy.url.takeIf { l.copy.infoHash == null },
            trackers = l.copy.trackers.map { "tracker:$it" }, filename = name,
        )
    }

    private fun sizeOf(bytes: Long): String? = when {
        bytes >= 1L shl 30 -> "💾 " + String.format(java.util.Locale.ROOT, "%.2f", bytes.toDouble() / (1L shl 30)).trimEnd('0').trimEnd('.') + " GB"
        bytes >= 1L shl 20 -> "💾 ${bytes shr 20} MB"
        else -> null
    }

    /** The page of a link whose title isn't known: what the file, or the torrent, calls itself. */
    fun meta(id: String): MetaDetail? {
        val l = links.firstOrNull { it.titleId == id } ?: return null
        val said = FileTitle.read(l.name)
        val files = l.copies.toList()
        val numbers = files.map { (_, f) -> FileTitle.episode(f.name, said?.season) }
        // Numbered as its files are, if every one says so; otherwise in their order.
        val numbered = numbers.none { it == null } && numbers.toSet().size == files.size
        return MetaDetail(
            id = id, type = l.type, name = said?.name ?: l.name, poster = null, background = null, logo = null,
            description = "From a link you opened: ${l.name}", releaseInfo = said?.year?.toString(), runtime = null, genres = emptyList(), imdbRating = null,
            videos = if (l.type == "movie") emptyList() else files.mapIndexed { i, (videoId, f) ->
                val (season, episode) = numbers[i]?.takeIf { numbered } ?: (1 to i + 1)
                Video(videoId, FileTitle.label(f.name), season ?: 1, episode, released = null, thumbnail = null)
            },
        )
    }

    private fun write(l: Link) = JSONObject()
        .put("hash", l.copy.infoHash).put("url", l.copy.url).put("trackers", JSONArray(l.copy.trackers)).put("said", l.copy.name)
        .put("name", l.name).put("title", l.titleId).put("type", l.type)
        .put("copies", JSONArray().apply { l.copies.forEach { (id, f) -> put(JSONObject().put("id", id).put("idx", f.idx).put("name", f.name).put("size", f.size)) } })

    private fun read(o: JSONObject): Link {
        val copies = o.getJSONArray("copies")
        return Link(
            Copy(o.optStr("hash"), o.optStr("url"), o.optJSONArray("trackers").strings(), o.optStr("said")), o.getString("name"), o.getString("title"), o.getString("type"),
            (0 until copies.length()).associate { i -> copies.getJSONObject(i).let { it.getString("id") to TorrentFile(it.getInt("idx"), it.getString("name"), it.optLong("size")) } },
        ).also { require(it.copy.key.isNotEmpty()) }
    }

    companion object {
        /** Who a copy from a link is from, where an addon's name would be. */
        const val NAME = "Your link"
        private const val PAGE = "link:"
        private const val MAX = 200

        /** Asked for copies like an addon. */
        internal val ADDON = Addon("kinostash:links", "app.kinostash.links", NAME, "1.0.0", "", null, emptyList(), emptyList(), emptyMap())

        /** Whether this is (an episode of) a page of a link's own: something only this device knows. */
        fun isOwn(id: String) = id.startsWith(PAGE)
        /** Something only this device has: such a link, or a file or an address you opened on this computer. Nobody else is told about it. */
        fun onlyHere(id: String) = isOwn(id) || id.startsWith("file:") || id.startsWith("url:")

        /** The id of [copy]'s own page. */
        fun pageOf(copy: Copy): String = PAGE + (copy.infoHash ?: MessageDigest.getInstance("SHA-1").digest(copy.url.orEmpty().toByteArray()).joinToString("") { "%02x".format(it) })
    }
}
