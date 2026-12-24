package app.kinostash.android.player.styled

import java.io.File

/**
 * The fonts that come inside a film, for its subtitles. They're put into files as the film is read: together they can be tens of
 * megabytes, and most of the time nobody needs them (the subtitles are off, or others are on). No more than [most] bytes of them.
 */
internal class FilmFonts(private val folder: File, private val most: Long) {
    class Font(val name: String, val file: File, val size: Int)

    private val fonts = ArrayList<Font>()
    private var told: ((Font) -> Unit)? = null

    /** What's there by now, and [more] for each that turns up later. */
    fun listen(more: ((Font) -> Unit)?): List<Font> = synchronized(fonts) { told = more; fonts.toList() }

    /** A file for one more, of [size] bytes; null when there's no room for it, or it's here already (the film is being read again). */
    fun room(name: String, size: Int): File? = synchronized(fonts) {
        if (fonts.any { it.name == name && it.size == size } || fonts.size >= MOST_FONTS || fonts.sumOf { it.size.toLong() } + size > most) return null
        folder.mkdirs()
        File(folder, "${fonts.size}.font").also { it.delete() }
    }

    /** It's all in the [file] now. */
    fun add(name: String, file: File, size: Int) {
        val font = Font(name, file, size)
        synchronized(fonts) { fonts += font; told }?.invoke(font)
    }

    /** Nobody needs them any more. */
    fun delete() { listen(null); folder.deleteRecursively() }

    // They're part of how the player describes a track, and it goes by that when the film is loaded again: the one you picked is still
    // the same one then, whatever became of its fonts.
    override fun equals(other: Any?) = other is FilmFonts
    override fun hashCode() = 1

    private companion object { const val MOST_FONTS = 300 }
}
