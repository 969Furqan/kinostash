package app.kinostash.android.ui

/** What a stream list says when some addons didn't answer (shared by phone and desktop). */
object StreamsNotice {
    /** Heading and text for a list with no streams, given the addons that [failed] to answer. */
    fun empty(failed: List<String>): Pair<String, String> =
        if (failed.isEmpty()) "No streams found" to
            "Your stream addons had nothing for this. Try again, or add a stream addon (e.g. Torrentio) in Settings → Addons."
        else "Couldn't reach ${names(failed)}" to
            "${if (failed.size == 1) "It" else "They"} didn't answer, so there may be streams for this after all. Check your connection and try again."

    /** Why Play or Download found nothing, in a line, given the addons that [failed] to answer. */
    fun nothingToPlay(failed: List<String>, online: Boolean = true): String = when {
        !online -> "You're offline, and this isn't downloaded"
        failed.isEmpty() -> "No streams found"
        else -> "No streams found: ${names(failed)} didn't answer. Try again in a moment."
    }

    /** A line above a list that may be missing some addons' streams, or null when every addon answered. */
    fun missing(failed: List<String>): String? =
        if (failed.isEmpty()) null else "${names(failed)} didn't answer, so some streams may be missing."

    /** Heading and text for a search with no results, given the addons that [failed] to answer. */
    fun nothingFound(query: String, failed: List<String>, online: Boolean = true, canSearch: Boolean = true): Pair<String, String> = when {
        !online -> "You're offline" to "Search needs the internet. It carries on by itself once you're back online."
        !canSearch -> "Nothing to search with" to "None of your addons can be searched. Add one with catalogs (e.g. Cinemeta) in Settings → Addons."
        failed.isEmpty() -> "Nothing found for “$query”" to "Check the spelling, or try the original title."
        else -> "Couldn't reach ${names(failed)}" to
            "${if (failed.size == 1) "It" else "They"} didn't answer, so “$query” may be there after all. Check your connection and try again."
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
