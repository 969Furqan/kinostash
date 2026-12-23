package app.kinostash.android.server

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where a player reads this copy from: the streaming server for a torrent, and [LinkRelay] for a link whose
 * own server wants certain headers. Throws when it's a torrent and the streaming server can't be started.
 */
suspend fun StreamItem.address(): String? = when {
    infoHash != null -> { Core.server.ensureRunning(); ServerUrls.torrentUrl(infoHash, fileIdx, trackers) }
    url != null && headers.isNotEmpty() -> LinkRelay.address(url, headers)
    else -> url
}

/** The subtitles that come with a link to [url]: when they're on the same site, it's told the same [headers] for them. */
fun ownSubtitles(url: String?, headers: Map<String, String>, subtitles: List<SubtitleItem>): List<SubtitleItem> {
    val site = url?.toHttpUrlOrNull()?.host
    return if (headers.isEmpty() || site == null) subtitles
        else subtitles.map { if (it.url.toHttpUrlOrNull()?.host == site) it.copy(url = LinkRelay.address(it.url, headers)) else it }
}
