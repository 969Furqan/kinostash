package app.kinostash.android.downloads

/**
 * Keeps downloads from filling the device: one waits (instead of failing over and over) while
 * there isn't room for the rest of it plus a small reserve, and carries on by itself once there is.
 */
object StorageGuard {
    /** Always left free, so the phone/PC (and the app's own saves) keep working. */
    const val RESERVE = 300L * 1024 * 1024
    const val NOTE_PREFIX = "Needs "
    const val NOTE_SUFFIX = " more free space"

    /**
     * Bytes still missing for [item] given [free] bytes available, or null when it fits.
     * [onDisk] is the size of its partial file: a split download sets the full size up front,
     * which (on Windows) already takes that space, so it isn't counted twice.
     */
    fun shortfall(item: DownloadItem, free: Long, onDisk: Long = 0): Long? {
        val remaining = if (item.bytesTotal > 0) (item.bytesTotal - maxOf(item.bytesDone, onDisk)).coerceAtLeast(0) else 0L
        val missing = remaining + RESERVE - free
        return missing.takeIf { it > 0 }
    }

    /** While running, stop only when the reserve itself is almost gone (sizes can be estimates). */
    fun mustStop(free: Long): Boolean = free < RESERVE / 2

    fun note(missing: Long) = NOTE_PREFIX + formatBytes(missing) + NOTE_SUFFIX
    fun isNote(error: String?) = error != null && error.startsWith(NOTE_PREFIX) && error.endsWith(NOTE_SUFFIX)

    /** An error from a file getting bigger than its card takes (see [Place.mostPerFile]). */
    fun isTooBig(t: Throwable?): Boolean = generateSequence(t) { it.cause }.any { e -> e.message?.let { "EFBIG" in it || "file too large" in it.lowercase() } == true }

    /** An error from the disk being full (Linux/Android ENOSPC, Windows "not enough space"). */
    fun isDiskFull(t: Throwable?): Boolean {
        var e = t
        while (e != null) {
            val m = e.message?.lowercase() ?: ""
            if ("no space left" in m || "enospc" in m || "not enough space" in m || "disk full" in m) return true
            e = e.cause
        }
        return false
    }
}
