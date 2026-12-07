package app.kinostash.android.downloads

/** When watched downloads are deleted automatically. */
enum class AutoDeleteDelay(val label: String, val ms: Long) {
    OFF("Never", -1),
    IMMEDIATELY("Right after watching", 0),
    DAY("1 day after watching", 86_400_000L),
    THREE_DAYS("3 days after watching", 3 * 86_400_000L),
    WEEK("1 week after watching", 7 * 86_400_000L),
    MONTH("1 month after watching", 30 * 86_400_000L),
}

/** Free-space level under which "only when storage is low" kicks in. */
const val LOW_STORAGE_BYTES = 5L * 1024 * 1024 * 1024
