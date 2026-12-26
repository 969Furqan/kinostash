package app.kinostash.android.downloads

/** Plain-language status for a download: a short tag, a detail line, and readable errors. */
object DownloadStatusText {
    enum class Tone { ACTIVE, WAITING, READY, PAUSED, FAILED }

    /** The tag shown next to a download, e.g. "Downloading" or "Ready". */
    fun tag(i: DownloadItem): Pair<String, Tone> = when (i.status) {
        DownloadStatus.DOWNLOADING -> when {
            i.mending != null -> verb(i.mending)
            i.bytesDone > 0 -> "Downloading"
            else -> "Starting"
        } to Tone.ACTIVE
        DownloadStatus.QUEUED -> when {
            i.error == DownloadEngine.STREAMING_NOTE -> "On hold" to Tone.WAITING
            i.error == DownloadEngine.REFRESH_NOTE -> "Reconnecting" to Tone.WAITING
            StorageGuard.isNote(i.error) -> "Needs space" to Tone.WAITING
            i.error == DownloadEngine.CHARGING_NOTE -> "Plug in" to Tone.WAITING
            i.error == DownloadEngine.WINDOW_NOTE -> "Scheduled" to Tone.WAITING
            i.error == DownloadEngine.OFFLINE_NOTE -> "Offline" to Tone.WAITING
            i.error == DownloadEngine.REPLACING_NOTE -> "Switching copy" to Tone.WAITING
            i.error == DownloadEngine.MOVING_NOTE -> "Moving" to Tone.WAITING
            i.error == DownloadEngine.AWAY_NOTE -> app.kinostash.android.Core.platform.awayTag to Tone.WAITING
            i.error?.startsWith("Retrying") == true -> "Retrying" to Tone.WAITING
            else -> "Queued" to Tone.WAITING
        }
        DownloadStatus.WAITING_FOR_WIFI -> "Waiting for Wi‑Fi" to Tone.WAITING
        DownloadStatus.PAUSED -> "Paused" to Tone.PAUSED
        DownloadStatus.COMPLETED -> when {
            OfflineDownloads.isAway(i) -> app.kinostash.android.Core.platform.awayTag to Tone.WAITING
            i.repair && i.mending != null -> verb(i.mending) to Tone.ACTIVE
            else -> "Ready" to Tone.READY
        }
        DownloadStatus.FAILED -> "Failed" to Tone.FAILED
    }

    /** The same where nothing around it says that it's about a download, and with how far it is: "Downloading 34%", "Download waiting for Wi‑Fi · 34%", "Download failed". */
    fun brief(i: DownloadItem): String {
        val far = far(i)
        val what = when {
            i.status == DownloadStatus.COMPLETED -> return "Downloaded" + if (OfflineDownloads.isAway(i)) " · ${low(app.kinostash.android.Core.platform.awayTag)}" else ""
            i.status == DownloadStatus.DOWNLOADING && far != null -> return "Downloading $far"
            i.error == DownloadEngine.CHARGING_NOTE && i.status == DownloadStatus.QUEUED -> "waits for charging"
            i.error == DownloadEngine.AWAY_NOTE && i.status == DownloadStatus.QUEUED -> "on hold: ${low(tag(i).first)}"
            else -> low(tag(i).first)
        }
        return listOfNotNull("Download $what", far.takeIf { i.status != DownloadStatus.FAILED }).joinToString(" · ")
    }

    /** Where it's about this device among others: "Downloading here · 34%", "Waiting for Wi‑Fi here", "Download failed here". */
    fun here(i: DownloadItem): String = when (i.status) {
        DownloadStatus.COMPLETED -> "Downloaded here"
        DownloadStatus.FAILED -> "Download failed here"
        else -> listOfNotNull("${tag(i).first} here", far(i)).joinToString(" · ")
    }

    /** How far it is: "34%", or what's there of it as long as nobody has said how big it'll be. Null before the start. */
    private fun far(i: DownloadItem): String? = when {
        i.bytesDone <= 0 -> null
        i.bytesTotal > 0 -> "${(i.progress * 100).toInt()}%"
        else -> formatBytes(i.bytesDone)
    }

    private fun low(s: String) = s.replaceFirstChar { it.lowercase() }

    /** What isn't finished of a title, taken together: "downloading 34%", "waiting for Wi‑Fi at 34%", "paused at 34%". Null when nothing's left to do. */
    fun together(items: List<DownloadItem>): String? {
        val active = items.filter { it.status.isActive }
        val left = active + items.filter { it.status == DownloadStatus.PAUSED }
        if (left.isEmpty()) return null
        val total = left.sumOf { it.bytesTotal }
        val pct = if (total > 0) (left.sumOf { it.bytesDone } * 100 / total).toInt().coerceIn(0, 100) else 0
        if (active.any { it.status == DownloadStatus.DOWNLOADING }) return if (total > 0) "downloading $pct%" else "downloading"
        val what = if (active.isEmpty()) "paused" else active.map { low(tag(it).first) }.distinct().singleOrNull() ?: "waiting"
        return if (pct > 0) "$what at $pct%" else what
    }

    /** "Moving to SD card · 45%", for one that's on its way to another place, or waits for it. */
    fun moving(i: DownloadItem, now: DownloadMover.Now?): String? = when {
        now?.id == i.id -> "Moving to ${now.to.name} · ${now.percent}%"
        i.moveTo != null -> "Will be moved"
        else -> null
    }

    /** "Moving 3 downloads to SD card · 45%" */
    fun moving(now: DownloadMover.Now): String = "Moving ${if (now.left == 0) "a download" else "${now.left + 1} downloads"} to ${now.to.name} · ${now.percent}%"

    /** "12 min left", "1 h 5 min left", or null without a steady speed. */
    fun timeLeft(i: DownloadItem): String? {
        if (i.status != DownloadStatus.DOWNLOADING || i.speed < 16 * 1024 || i.bytesTotal <= 0) return null
        return eta((i.bytesTotal - i.bytesDone).coerceAtLeast(0) / i.speed)
    }

    /** Everything still downloading, taken together. */
    class Overall(
        val count: Int, val speed: Long, val done: Long, val total: Long, val timeLeft: String?,
        /** Clock time the queue should be done by ("23:40", "tomorrow 07:15"), for waits over an hour. */
        val doneBy: String? = null,
        /** None is transferring yet (all queued: waiting for hours, Wi‑Fi, charging, a free slot…). */
        val waiting: Boolean = false,
    ) {
        val progress: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
        /** "2 downloading · 4.2 MB/s · about 18 min left", plus "· done by 23:40" for long waits. */
        val line: String get() = listOfNotNull(
            if (waiting) "$count waiting" else "$count downloading",
            speed.takeIf { it > 0 }?.let { "${formatBytes(it)}/s" },
            timeLeft?.let { if (it.startsWith("under")) it else "about $it" },
            doneBy?.let { "done by $it" },
        ).joinToString(" · ")
    }

    /** Null when nothing is downloading or queued. */
    fun overall(items: List<DownloadItem>, now: java.time.LocalDateTime = java.time.LocalDateTime.now()): Overall? {
        val active = items.filter { it.status.isActive }
        if (active.isEmpty()) return null
        val speed = active.sumOf { it.speed }
        val total = active.sumOf { it.bytesTotal }
        val done = active.sumOf { it.bytesDone }
        // A time only when every size is known and the speed is steady.
        val secs = if (speed >= 16 * 1024 && active.all { it.bytesTotal > 0 }) (total - done).coerceAtLeast(0) / speed else null
        val left = secs?.let { eta(it) }
        return Overall(active.size, speed, done, total, left, secs?.takeIf { left != null }?.let { doneBy(now, it) }, waiting = active.none { it.status == DownloadStatus.DOWNLOADING })
    }

    /** "23:40" today, "tomorrow 07:15", or null when it's under an hour away (the minutes say enough). */
    internal fun doneBy(now: java.time.LocalDateTime, secs: Long): String? {
        if (secs < 3600) return null
        // Round up to the next 5 minutes: an estimate shouldn't look more exact than it is.
        val at = now.plusSeconds(secs).let { t -> t.withSecond(0).withNano(0).plusMinutes(((5 - t.minute % 5) % 5).toLong()) }
        val clock = at.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        return when (java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())) {
            0L -> clock
            1L -> "tomorrow $clock"
            else -> at.format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.ENGLISH))
        }
    }

    internal fun eta(secs: Long): String? {
        return when {
            secs < 60 -> "under a minute left"
            secs < 3600 -> "${secs / 60} min left"
            secs < 48 * 3600 -> ((secs % 3600) / 60).let { m -> if (m == 0L) "${secs / 3600} h left" else "${secs / 3600} h $m min left" }
            else -> null // too far off to be meaningful
        }
    }

    /** A technical error message in words people can act on. */
    fun friendlyError(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val retrying = raw.startsWith("Retrying")
        val core = raw.removePrefix("Retrying…").trim().removeSurrounding("(", ")")
        val plain = when {
            core.contains("HTTP 401") || core.contains("HTTP 403") -> "The source refused the download (its link may have expired)"
            core.contains("HTTP 404") || core.contains("HTTP 410") -> "The file isn't at this link any more"
            core.contains("HTTP 429") -> "The source is limiting downloads; trying again shortly"
            Regex("HTTP 5\\d\\d").containsMatchIn(core) -> "The source's server had a problem"
            core.contains("timeout", true) || core.contains("timed out", true) -> "The connection timed out"
            core.contains("ended early", true) || core.contains("reset", true) || core.contains("closed", true) -> "The connection dropped"
            core.contains("Unable to resolve host", true) || core.contains("UnknownHost", true) -> "No internet connection"
            core.contains("No space", true) || core.contains("ENOSPC") -> "Not enough storage space"
            core == "connection problem" -> "Connection problem"
            else -> core
        }
        return if (retrying) "$plain · retrying" else plain
    }

    /** The detail line under a download. */
    fun detail(i: DownloadItem): String {
        val size = if (i.bytesTotal > 0) "${formatBytes(i.bytesDone)} of ${formatBytes(i.bytesTotal)}" else formatBytes(i.bytesDone)
        val pct = "${(i.progress * 100).toInt()}%"
        return when (i.status) {
            DownloadStatus.DOWNLOADING -> when {
                i.mending != null -> mending(i.mending).replaceFirstChar { it.uppercase() }
                i.bytesDone > 0 -> listOfNotNull(
                    timeLeft(i) ?: if (i.speed < 16 * 1024) "Slow right now" else null,
                    pct, size, "${formatBytes(i.speed)}/s",
                    // Peer counts only matter when they explain a slow download.
                    i.peers.takeIf { it in 0..4 }?.let { if (it == 1) "1 person sharing" else "$it people sharing" },
                ).joinToString(" · ")
                i.error != null -> friendlyError(i.error)!!
                i.peers > 0 -> "Found ${i.peers} ${if (i.peers == 1) "person" else "people"} sharing it · starting…"
                i.peers == 0 -> "Looking for people sharing this file…"
                else -> "Getting ready…"
            }
            DownloadStatus.QUEUED -> when {
                i.error == DownloadEngine.STREAMING_NOTE -> "Paused while you stream; carries on afterwards" + if (i.bytesDone > 0) " · $pct" else ""
                i.error == DownloadEngine.REFRESH_NOTE -> "Finding more people sharing this file… · $pct"
                i.error == DownloadEngine.OFFLINE_NOTE -> "No internet right now; carries on when it's back" + if (i.bytesDone > 0) " · $pct" else ""
                i.error == DownloadEngine.REPLACING_NOTE -> "This copy kept failing. Looking for another copy of the same video…"
                i.error == DownloadEngine.MOVING_NOTE -> "Carries on in the new place" + if (i.bytesDone > 0) " · $pct" else ""
                i.error == DownloadEngine.AWAY_NOTE -> OfflineDownloads.awayWords(i).replaceFirstChar { it.uppercase() } + "; carries on when it's back" + if (i.bytesDone > 0) " · $pct" else ""
                i.error == DownloadEngine.WINDOW_NOTE -> app.kinostash.android.Core.settings.let { s ->
                    "Downloads run ${DownloadWindow.label(s.downloadFrom, s.downloadUntil)} (Settings › Downloads); starts at ${DownloadWindow.clock(s.downloadFrom)}"
                } + if (i.bytesDone > 0) " · $pct" else ""
                i.error == DownloadEngine.CHARGING_NOTE -> "Downloads only while charging (Settings › Downloads); starts when plugged in" + if (i.bytesDone > 0) " · $pct" else ""
                StorageGuard.isNote(i.error) -> i.error + "; carries on by itself once there's room" + if (i.bytesDone > 0) " · $pct" else ""
                i.error != null -> listOfNotNull(friendlyError(i.error), pct.takeIf { i.bytesDone > 0 }).joinToString(" · ")
                i.bytesDone > 0 -> "Starts when another download finishes · $pct"
                else -> "Starts when another download finishes"
            }
            DownloadStatus.WAITING_FOR_WIFI -> "Wi‑Fi only is on in Settings › Downloads" + if (i.bytesDone > 0) " · $pct" else ""
            DownloadStatus.PAUSED -> listOfNotNull(pct, size.takeIf { i.bytesDone > 0 }, friendlyError(i.error)).joinToString(" · ")
            DownloadStatus.COMPLETED -> if (i.repair && !OfflineDownloads.isAway(i)) damage(i)!! else (when {
                OfflineDownloads.isAway(i) -> OfflineDownloads.awayWords(i).replaceFirstChar { it.uppercase() }
                else -> damage(i) ?: "Available offline"
            }) + " · ${formatBytes(i.bytesTotal)}" + if (i.positionMs > 0) " · resume at ${i.positionMs / 60_000} min" else ""
            // (Where it says to pick another one, trying the same again won't help.)
            DownloadStatus.FAILED -> (friendlyError(i.error) ?: "Something went wrong").let { if ("Pick " in it) it else "$it · retry to try again" }
        }
    }

    /** What's wrong with one that's finished, what's being done about it, and for a while what came of checking it. */
    fun damage(i: DownloadItem, now: Long = System.currentTimeMillis()): String? = when {
        i.status != DownloadStatus.COMPLETED -> null
        i.repair -> i.mending?.let(::mending)?.replaceFirstChar { it.uppercase() } ?: i.error ?: "Starting…"
        i.damaged > 0 -> if (i.isTorrent && i.damaged > 1) "${i.damaged} parts of it are damaged" else "Part of it is damaged"
        i.checkedAt <= 0 || now - i.checkedAt > CHECKED_MS -> null
        i.mended == DownloadRepairs.NOBODY -> "Couldn't be checked: nobody who shares it can be reached"
        i.mended > 0 -> "${damaged(i.mended)} repaired"
        else -> "No damage found"
    }

    private fun damaged(parts: Int) = if (parts == 1) "1 damaged part" else "$parts damaged parts"
    /** So long it says what came of a check. */
    private const val CHECKED_MS = 7 * 24 * 3600_000L

    /** What's being done: "Checking", "Repairing". */
    fun verb(m: Mend): String = if (m.comparing) "Checking" else "Repairing"

    /** How that's going, and how long it still takes: "3 min left · 45% · 12 damaged parts to go · 2.1 MB/s". */
    fun mending(m: Mend): String = when {
        m.percent == null -> "Looking for someone who shares it, to compare it with"
        m.comparing -> listOfNotNull(if (m.waits) "Waiting for someone who shares it" else m.left?.let(::eta), "${m.percent}%", m.parts.takeIf { it > 0 }?.let { "${damaged(it)} so far" }).joinToString(" · ")
        else -> listOfNotNull(
            if (m.waits) "Nobody is sending right now" else m.left?.let(::eta), "${m.percent}%", "${damaged(m.parts)} to go",
            m.speed.takeIf { it > 0 && !m.waits }?.let { "${formatBytes(it)}/s" },
        ).joinToString(" · ")
    }

    /** The same for whoever is watching it: "Repairing this download · 3 min left". Null: nothing is being done about it. */
    fun whileItPlays(i: DownloadItem): String? = if (!i.repair || i.status != DownloadStatus.COMPLETED) null else i.mending?.let { m ->
        "${verb(m)} this download · " + (if (m.waits && !m.comparing) "nobody is sending right now" else m.left?.let(::eta) ?: "${m.percent ?: 0}%")
    } ?: i.error

    /** The same in short, next to what else there is of a title: "checking 34%". Null: none of [items] is being checked. */
    fun checking(items: List<DownloadItem>): String? =
        items.firstOrNull { it.repair && it.mending != null && it.status == DownloadStatus.COMPLETED }?.mending?.let { m -> listOfNotNull(low(verb(m)), m.percent?.let { "$it%" }).joinToString(" ") }

    /** The same for a line about all downloads: "Repairing Some Show S1E1 · 3 min left · 2 more after it". Null: nothing is being checked. */
    fun repairs(items: List<DownloadItem>): String? {
        val i = items.firstOrNull { it.repair && it.mending != null && it.status == DownloadStatus.COMPLETED } ?: return null
        val m = i.mending!!; val more = items.count { it.repair && it.id != i.id }
        val name = i.groupName.let { if (it.length > 26) it.take(25).trimEnd() + "…" else it } + if (i.season != null && i.episode != null) " S${i.season}E${i.episode}" else ""
        return listOfNotNull("${verb(m)} $name", (m.left?.let(::eta) ?: m.percent?.let { "$it%" }).takeIf { !m.waits }, more.takeIf { it > 0 }?.let { "$it more after it" }).joinToString(" · ")
    }

    private val SIZE = Regex("""^[\d.,]+\s*[KMGT]?B$""")

    /** How big its addon said it is, before any of it is here. */
    fun size(d: DownloadItem): Long? = d.subtitle.split(" · ").firstOrNull { SIZE.matches(it.trim()) }?.let { s ->
        val unit = "BKMGT".indexOf(s.trim().dropLast(1).last().uppercaseChar()).coerceAtLeast(0)
        Regex("[\\d.,]+").find(s)?.value?.replace(',', '.')?.toDoubleOrNull()?.let { (it * (1L shl 10 * unit)).toLong() }
    }

    /** The download's subtitle ("1080P · 1.4 GB · Torrentio") tidied: "1080p", "4K", and without the size when [dropSize]. */
    fun subtitle(d: DownloadItem, dropSize: Boolean = false): String =
        d.subtitle.split(" · ").map { it.trim() }.filter { it.isNotEmpty() && !(dropSize && SIZE.matches(it)) }
            .joinToString(" · ") { app.kinostash.android.data.VideoQuality.label(it) ?: it }
}
