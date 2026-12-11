package app.kinostash.android.ui

/** What a stream list says when some addons didn't answer (shared by phone and desktop). */
object StreamsNotice {
    /** Heading and text for a list with no streams, given the addons that [failed] to answer. */
    fun empty(failed: List<String>): Pair<String, String> =
        if (failed.isEmpty()) "No streams found" to
            "Your stream addons had nothing for this. Try again, or add a stream addon (e.g. Torrentio) in Settings → Addons."
        else "Couldn't reach ${names(failed)}" to
            "${if (failed.size == 1) "It" else "They"} didn't answer, so there may be streams for this after all. Check your connection and try again."

    /** A line above a list that may be missing some addons' streams, or null when every addon answered. */
    fun missing(failed: List<String>): String? =
        if (failed.isEmpty()) null else "${names(failed)} didn't answer, so some streams may be missing."

    /** "A", "A and B", "A, B and C", "A, B and 2 more". */
    fun names(list: List<String>): String = when (list.size) {
        0 -> ""
        1 -> list[0]
        2 -> "${list[0]} and ${list[1]}"
        3 -> "${list[0]}, ${list[1]} and ${list[2]}"
        else -> "${list[0]}, ${list[1]} and ${list.size - 2} more"
    }
}
