package app.kinostash.android.player.styled

import android.content.Context
import android.os.Build
import java.io.File
import kotlin.concurrent.thread

/**
 * The device's own fonts, for words whose font isn't in the film. Looking through all of them takes seconds the first time (there are
 * hundreds, for all the world's scripts); what's found is kept until the system changes.
 */
internal object SystemFonts {
    private val folders get() = (System.getProperty("kinostash.fonts")?.split(':') ?: listOf("/system/fonts", "/product/fonts", "/system_ext/fonts")).map(::File).filter { it.isDirectory }

    /** For what's in none of them, and until they're looked through. */
    val fallback: String? by lazy {
        val all = folders.flatMap { it.listFiles().orEmpty().toList() }.filter { it.canRead() }
        (listOf("Roboto-Regular.ttf", "NotoSans-Regular.ttf", "DroidSans.ttf").firstNotNullOfOrNull { n -> all.firstOrNull { it.name == n } } ?: all.firstOrNull { it.extension == "ttf" })?.path
    }

    private fun home(context: Context) = File(File(context.cacheDir, "system-fonts"), Integer.toHexString((Build.FINGERPRINT + folders).hashCode()))

    /** What tells libass where they are; null while they haven't been looked through. */
    fun ready(context: Context): String? = home(context).let { h -> File(h, "fonts.conf").takeIf { it.exists() && File(h, "looked").exists() }?.path }

    /** Those who wait for it, while it's going on. */
    private var waiting: ArrayList<(String) -> Unit>? = null

    /** Look through them, and then [then] (on another thread, with what [ready] says from then on). */
    fun look(context: Context, then: (String) -> Unit) {
        synchronized(this) { waiting?.let { it += then; return }; waiting = arrayListOf(then) }
        thread(name = "System fonts", priority = Thread.MIN_PRIORITY) {
            runCatching {
                val home = home(context)
                home.parentFile?.listFiles()?.filter { it != home }?.forEach { it.deleteRecursively() } // the system was another one then
                home.mkdirs()
                val conf = File(home, "fonts.conf")
                conf.writeText(conf(home))
                StyledNative.lookThroughFonts(conf.path)
                File(home, "looked").writeText("")
            }
            val told = synchronized(this) { waiting.orEmpty().toList().also { waiting = null } }
            ready(context)?.let { conf -> told.forEach { it(conf) } }
        }
    }

    /** Fontconfig's own way of saying it. (Emoji aren't outlines, and can't be drawn here.) */
    private fun conf(home: File) = buildString {
        append("<?xml version=\"1.0\"?>\n<fontconfig>\n")
        folders.forEach { append("<dir>").append(it.path).append("</dir>\n") }
        append("<cachedir>").append(home.path).append("</cachedir>\n")
        append("<selectfont><rejectfont><glob>*Emoji*</glob></rejectfont></selectfont>\n")
        for ((kind, names) in listOf("sans-serif" to "Roboto,Noto Sans,Droid Sans", "serif" to "Noto Serif,Droid Serif", "monospace" to "Droid Sans Mono,Roboto Mono,Cutive Mono")) {
            append("<alias><family>").append(kind).append("</family><prefer>")
            names.split(',').forEach { append("<family>").append(it).append("</family>") }
            append("</prefer></alias>\n")
        }
        append("<config><rescan><int>0</int></rescan></config>\n</fontconfig>\n")
    }
}
