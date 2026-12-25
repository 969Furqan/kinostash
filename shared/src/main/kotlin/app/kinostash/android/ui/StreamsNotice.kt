package app.kinostash.android.ui

import app.kinostash.android.data.TitleFinder

/** What a stream list says when some addons didn't answer (shared by phone and desktop). */
object StreamsNotice {
    /**
     * Heading and text for a list with no streams, given the addons that [failed] to answer. [asking]: they're asked again by themselves.
     * [unlisted]: they can't even be asked for this show ([app.kinostash.android.data.AddonRepository.isUnlisted]). [elsewhere]: one of them knows
     * where it can be watched instead, which is listed below.
     */
    fun empty(failed: List<String>, asking: Boolean = false, unlisted: Boolean = false, elsewhere: Boolean = false): Pair<String, String> =
        if (failed.isNotEmpty() && asking) "Waiting for ${names(failed)}" to
            "${if (failed.size == 1) "It hasn't" else "They haven't"} answered yet. Kinostash keeps asking, and shows the streams here as soon as they come in."
        else if (failed.isEmpty() && elsewhere) "Nothing to play in Kinostash" to
            "Your addons have no streams for this, but they know where else you can watch it: see below."
        else if (failed.isEmpty() && unlisted) "Your addons don't know this show" to
            "It has no entry on IMDb or Kitsu yet, and stream addons look shows up by those. Once it has one, its streams turn up here by themselves."
        else if (failed.isEmpty()) "No streams found" to
            "Your stream addons had nothing for this. Try again, or add a stream addon (e.g. Torrentio) in Settings → Addons."
        else "Couldn't reach ${names(failed)}" to
            "${if (failed.size == 1) "It" else "They"} didn't answer, so there may be streams for this after all. Check your connection and try again."

    /** Why Play or Download found nothing, in a line, given the addons that [failed] to answer. [elsewhere]: where it can be watched instead. */
    fun nothingToPlay(failed: List<String>, online: Boolean = true, elsewhere: List<String> = emptyList(), unlisted: Boolean = false): String = when {
        !online -> "You're offline, and this isn't downloaded"
        elsewhere.isNotEmpty() -> "Nothing to play here, but it's on ${names(elsewhere)}: see its streams"
        unlisted -> "Your addons don't know this show yet. Its list of streams has other ways to watch it."
        failed.isEmpty() -> "No streams found"
        else -> "No streams found: ${names(failed)} didn't answer. Try again in a moment."
    }

    /** While Play waits for the addons that [failed] to answer the first time. */
    fun askingAgain(failed: List<String>): String = "${names(failed)} ${if (failed.size == 1) "hasn't" else "haven't"} answered yet. Asking once more…"

    /** A line above a list that may be missing some addons' streams, or null when every addon answered. */
    fun missing(failed: List<String>, asking: Boolean = false): String? = when {
        failed.isEmpty() -> null
        asking -> "${names(failed)} ${if (failed.size == 1) "hasn't" else "haven't"} answered yet. Kinostash keeps asking, so more streams may come in."
        else -> "${names(failed)} didn't answer, so some streams may be missing."
    }

    /** Heading and text for a search with no results, given the addons that [failed] to answer. */
    fun nothingFound(query: String, failed: List<String>, online: Boolean = true, canSearch: Boolean = true): Pair<String, String> = when {
        !online -> "You're offline" to "Search needs the internet. It carries on by itself once you're back online."
        !canSearch -> "Nothing to search with" to "None of your addons can be searched. Add one with catalogs (e.g. Cinemeta) in Settings → Addons."
        failed.isEmpty() -> "Nothing found for “$query”" to "Check the spelling, or try the original title."
        else -> "Couldn't reach ${names(failed)}" to
            "${if (failed.size == 1) "It" else "They"} didn't answer, so “$query” may be there after all. Check your connection and try again."
    }

    /** Heading and text for a link, or something sent by another app, that led to no title. */
    fun noTitle(none: TitleFinder.None, online: Boolean = true): Pair<String, String> = when (none.why) {
        TitleFinder.Why.NO_ANSWER -> if (online) "Couldn't look that up" to "There was no answer. Check your connection and try again, or search for the name."
            else "You're offline" to "Finding the title needs the internet. It carries on by itself once you're back online."
        TitleFinder.Why.ONE_EPISODE -> "That looks like one episode" to
            "The link is for ${none.name?.let { "“$it”" } ?: "an episode"}, but doesn't say of which series. Search for the series by name."
        TitleFinder.Why.UNKNOWN -> "That title isn't known here" to "None of your addons has it. Search for the name instead."
        TitleFinder.Why.ADDON -> "That's an addon" to "Add it to Kinostash to use its catalogs, streams or subtitles."
        TitleFinder.Why.NO_PEERS -> "Nobody who has it answered" to
            "This torrent doesn't say what it is, and nobody who has it is online right now. Try again later, or search for the name."
        TitleFinder.Why.NO_COPY -> "That's no link to a video" to "It takes a magnet link, or the address of a video itself. A web page doesn't do."
        TitleFinder.Why.NO_TITLE -> "No title found in that" to "It doesn't say which movie or series it's about. Search for the name instead."
    }

    /**
     * Heading and text for Home without an addon to get anything from. [waiting]: the first ones
     * couldn't be had yet (rather than all removed). [some]: there are addons, but none has catalogs.
     */
    fun noAddons(waiting: Boolean, online: Boolean, some: Boolean = false): Pair<String, String> = when {
        some -> "Nothing to browse yet" to "None of your addons has catalogs. Add one that does (e.g. Cinemeta) in Settings → Addons."
        !waiting -> "No addons" to "Catalogs, streams and subtitles all come from addons. Install the default ones, or add your own in Settings → Addons."
        online -> "Couldn't get the first addons" to "Catalogs, streams and subtitles all come from them. Check your connection and try again."
        else -> "You're offline" to "Catalogs and streams come from addons. The first ones are installed by themselves once you're online."
    }

    /** A line under search results that may be missing some addons' titles, or null when every addon answered. */
    fun someMissing(failed: List<String>): String? =
        if (failed.isEmpty()) null else "${names(failed)} didn't answer, so some titles may be missing."

    /** "A", "A and B", "A, B and C", "A, B and 2 more". */
    fun names(list: List<String>): String = when (list.size) {
        0 -> ""
        1 -> list[0]
        2 -> "${list[0]} and ${list[1]}"
        3 -> "${list[0]}, ${list[1]} and ${list[2]}"
        else -> "${list[0]}, ${list[1]} and ${list.size - 2} more"
    }
}
