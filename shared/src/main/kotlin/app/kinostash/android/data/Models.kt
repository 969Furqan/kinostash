package app.kinostash.android.data

/** A catalog an addon offers (from its manifest). */
data class CatalogDef(
    val type: String,
    val id: String,
    val name: String,
    val supportsSearch: Boolean,
    val requiresExtra: Boolean,
    /** Values for the catalog's "genre" filter, if it has one. */
    val genres: List<String> = emptyList(),
)

/** An installed Stremio addon. */
data class Addon(
    val transportUrl: String,
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val logo: String?,
    val types: List<String>,
    val catalogs: List<CatalogDef>,
    /** resource name -> (types, idPrefixes); empty lists mean "any". */
    val resources: Map<String, Pair<List<String>, List<String>>>,
) {
    val baseUrl: String get() = transportUrl.substringBefore("/manifest.json").trimEnd('/')

    fun supports(resource: String, type: String, id: String): Boolean {
        val (rTypes, rPrefixes) = resources[resource] ?: return false
        val typeOk = rTypes.isEmpty() || type in rTypes
        val prefixOk = rPrefixes.isEmpty() || rPrefixes.any { id.startsWith(it) }
        return typeOk && prefixOk
    }
}

data class MetaPreview(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val releaseInfo: String?,
    val imdbRating: String? = null,
    /** Release time as ISO-8601, if the catalog gave one. */
    val released: String? = null,
    /** From an anime catalog (Kitsu etc.). */
    val anime: Boolean = false,
) {
    val releasedAt: Long? get() = released?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
}

data class Video(
    val id: String,
    val title: String,
    val season: Int?,
    val episode: Int?,
    /** Release time as ISO-8601 (e.g. 2026-11-30T04:00:00.000Z), if known. */
    val released: String?,
    val thumbnail: String?,
    /** A sentence or two about the episode, if the addon gives one. */
    val overview: String? = null,
    /** Which episode it is on IMDb ("tt2560140:2:1"), where [id] is another site's (Kitsu). */
    val imdbId: String? = null,
) {
    val releasedAt: Long? get() = released?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
    val releasedDate: String? get() = released?.take(10)
}

data class MetaDetail(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val logo: String?,
    val description: String?,
    val releaseInfo: String?,
    val runtime: String?,
    val genres: List<String>,
    val imdbRating: String?,
    val videos: List<Video>,
    /** e.g. "Continuing" or "Ended" for series. */
    val status: String? = null,
    val cast: List<String> = emptyList(),
    val director: List<String> = emptyList(),
    /** YouTube id of the first trailer, if the addon lists one. */
    val trailerYt: String? = null,
    /** How many people watch it, for comparing two titles (0: not known). */
    val popularity: Double = 0.0,
    /** Its IMDb id, where [id] is another site's (Kitsu, TMDB). */
    val imdbId: String? = null,
    /** Where it was made, as the addon writes it: "South Korea", "France". */
    val countries: List<String> = emptyList(),
    /** The addon doesn't say that (anime sites don't): it's what it looks like. */
    val countriesGuessed: Boolean = false,
)

/** A stream from a stream addon: a torrent ([infoHash]) or a direct link ([url]). */
data class StreamItem(
    val addonName: String,
    val name: String,
    val description: String,
    val infoHash: String?,
    val fileIdx: Int?,
    val url: String?,
    val trackers: List<String>,
    val filename: String?,
    /** What the addon calls the copies that belong together, one episode to the next (see [Release]). */
    val groups: List<String> = emptyList(),
    /** The file's size in bytes, when the addon gives it apart from its description. */
    val videoSize: Long? = null,
    /** What the link's server wants to be told before it hands out the video ("Referer: …"). */
    val headers: Map<String, String> = emptyMap(),
    /** Subtitles that come with this very copy. */
    val subtitles: List<SubtitleItem> = emptyList(),
    /** Not a copy but where it can be watched: a page, or an app's ("Netflix", a video on YouTube). */
    val page: String? = null,
    /** The same on a TV, whose apps go by other addresses. */
    val tvPage: String? = null,
    /** By its name it's another episode than the one it was offered for: "S7E5" (see [OtherEpisodes]). */
    val other: String? = null,
) {
    val isTorrent get() = infoHash != null
    /** There's nothing to play here: it leads somewhere else. */
    val opensElsewhere get() = page != null && infoHash == null && url == null
    val isPlayable get() = infoHash != null || (url?.startsWith("http") == true)
    // Parsed once per stream (lists sort and redraw by these), with patterns compiled once.
    val seeders: Int? by lazy(LazyThreadSafetyMode.PUBLICATION) { SEEDERS.find(description)?.groupValues?.get(1)?.toIntOrNull() }
    val sizeLabel: String? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        SIZE.find(description)?.groupValues?.get(1) ?: videoSize?.let { app.kinostash.android.downloads.formatBytes(it) } ?: ANY_SIZE.find(description)?.groupValues?.get(1)
    }
    /** The file size in bytes when the addon says it ("💾 1.6 GB", or "4.2 GB" in its description), else null. */
    val sizeBytes: Long? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        videoSize?.let { return@lazy it }
        val m = SIZE.find(description) ?: ANY_SIZE.find(description) ?: return@lazy null
        val label = m.groupValues[1]
        val n = Regex("""[\d.,]+""").find(label)?.value?.replace(',', '.')?.toDoubleOrNull() ?: return@lazy null
        val unit = when (label.first { it.isLetter() }.uppercaseChar()) { 'K' -> 1L shl 10; 'M' -> 1L shl 20; 'G' -> 1L shl 30; 'T' -> 1L shl 40; else -> return@lazy null }
        (n * unit).toLong()
    }
    /** Its resolution, from the addon's name and description; null when they don't say. */
    val videoQuality: VideoQuality? by lazy(LazyThreadSafetyMode.PUBLICATION) { VideoQuality.parse("$name $description") }
    /** What its names say about the languages of its sound. */
    val sound: SoundLanguages.Said by lazy(LazyThreadSafetyMode.PUBLICATION) { SoundLanguages.read(description, name, filename) }
    /** What they say about how its picture is packed: its file's name first, then the one line of its description that's about the file, then all of it. */
    val look: Look by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val lines = description.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        Look.read(videoQuality, filename, *lines.filter { FILE_LINE.containsMatchIn(it) }.toTypedArray(), *lines.toTypedArray(), name)
    }
    /** [videoQuality]'s key: "2160p", "1440p", "1080p"…, or null. */
    val quality: String? get() = videoQuality?.key

    /** From a link you opened yourself (an addon may have it too). */
    val own: Boolean get() = addonName.startsWith(OwnLinks.NAME)

    /** Picture and sound details worth knowing before you pick (HDR, DV, HEVC, REMUX, Atmos…). */
    val tags: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val t = listOfNotNull(name, description, filename).joinToString(" ").replace('.', ' ').replace('_', ' ')
        STREAM_TAGS.filter { (_, re) -> re.containsMatchIn(t) }.map { it.first }
            .let { l -> if ("HDR10+" in l) l - "HDR" else l }
    }
    /** Which addon it came from, short: "Torrentio +1" when several addons had it. */
    val sourceLabel: String get() = addonName.split(" + ").let { if (it.size > 1) "${it[0]} +${it.size - 1}" else addonName }

    /** Stable key for "is this exact stream already downloaded". */
    val key: String get() = infoHash?.let { "$it/${fileIdx ?: -1}" } ?: url ?: page.orEmpty()

    private companion object {
        private val FILE_LINE = Regex("""(?i)\.(mkv|mp4|avi|webm|ts|m4v)$""")
        val SEEDERS = Regex("""👤\s*(\d+)""")
        val SIZE = Regex("""💾\s*([\d.,]+\s*[KMGT]B)""")
        private val ANY_SIZE = Regex("""\b(\d+(?:[.,]\d+)?\s?[KMGT]i?B)\b""", RegexOption.IGNORE_CASE)
    }
}

data class SubtitleItem(
    val id: String,
    val url: String,
    val lang: String,
    /** The release it was made for, when its addon says so: "720p.BluRay.x264-CtrlHD". */
    val release: String? = null,
    /** What its own file is called: sometimes that says more. */
    val file: String? = null,
    /** Its addon found it by the fingerprint of the file it was asked about ([VideoHash]): made for exactly that one. */
    val byFingerprint: Boolean = false,
)

/**
 * Picture and sound details shown as tags and filters, in display order. The companion of
 * [VideoQuality] for everything that isn't a resolution: a new tag (another codec, HDR format or
 * audio format) is one line here, and [StreamItem.tags], the tag filters and [StreamTags.ORDER] follow.
 */
private val STREAM_TAGS = listOf(
    "DV" to Regex("""(?i)(?<![a-z])(dv|dovi|dolby ?vision)(?![a-z])"""),
    "HDR10+" to Regex("""(?i)hdr10(\+|plus)"""),
    "HDR" to Regex("""(?i)(?<![a-z])hdr(10)?(?![a-z+])"""),
    "REMUX" to Regex("""(?i)(?<![a-z])remux(?![a-z])"""),
    "HEVC" to Regex("""(?i)(?<![a-z])(hevc|x265|h ?265)(?![a-z0-9])"""),
    "AV1" to Regex("""(?i)(?<![a-z])av1(?![a-z0-9])"""),
    "10-bit" to Regex("""(?i)10 ?bit"""),
    "Atmos" to Regex("""(?i)(?<![a-z])atmos(?![a-z])"""),
)

object StreamTags {
    /** Every tag, in display order (for filters). */
    val ORDER: List<String> get() = STREAM_TAGS.map { it.first }
}
