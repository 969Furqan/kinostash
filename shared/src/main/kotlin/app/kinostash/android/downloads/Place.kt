package app.kinostash.android.downloads

import app.kinostash.android.Core
import java.io.File

/** Somewhere downloads can be kept: the phone, its memory card, a folder on one of the PC's drives. */
data class Place(
    val dir: File,
    /** "Phone", "SD card"; on Windows the folder itself. */
    val name: String,
    /**
     * A memory card or a USB stick. Files are written there from start to end: to write further on in one, it would first have
     * to be filled up to there, which takes as long as the download itself.
     */
    val card: Boolean = false,
    /** The most that fits in one file (see [FAT32_MOST]). */
    val mostPerFile: Long = Long.MAX_VALUE,
) {
    val free: Long get() = freeIn(dir)

    companion object {
        /** Cards up to 32 GB mostly come formatted as FAT32, which can't have bigger files. */
        const val FAT32_MOST = 4L * 1024 * 1024 * 1024 - 1

        fun freeIn(dir: File): Long = runCatching { dir.apply { mkdirs() }.usableSpace }.getOrDefault(0)

        /** The place [dir] belongs to (one that isn't offered any more: just that folder). */
        fun of(dir: File): Place = Core.platform.downloadPlaces().firstOrNull { it.dir == dir } ?: Core.platform.placeAt(dir)
    }
}
