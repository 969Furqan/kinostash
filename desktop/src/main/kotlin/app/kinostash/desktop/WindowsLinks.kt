package app.kinostash.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg.HKEY
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
import com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE
import java.io.File

/**
 * Tells Windows what Kinostash can open, for this person only (that needs no administrator): magnet and Stremio
 * links, and films through "Open with". Kinds of links that nothing else on the computer opens come here by
 * themselves. Any other stays with the app that has it, until you choose Kinostash in Windows' own settings.
 */
object WindowsLinks {
    private const val LINK = "Kinostash.Link"
    private const val VIDEO = "Kinostash.Video"
    private const val OWN = "Software\\Kinostash"
    private const val ABOUT = "$OWN\\Capabilities"
    private const val APPS = "Software\\RegisteredApplications"
    private const val CLASSES = "Software\\Classes"
    val SCHEMES = listOf("magnet", "stremio")
    val VIDEOS = listOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "wmv", "flv", "ts", "m2ts", "mpg", "mpeg", "ogv", "3gp", "vob", "divx")

    data class Value(val key: String, val name: String, val text: String)

    /** Everything Windows should know about the program at [exe]. [free]: the kinds of links nobody else opens. */
    internal fun values(exe: String, free: List<String>): List<Value> {
        fun opens(id: String, what: String, link: Boolean) = listOfNotNull(
            Value("$CLASSES\\$id", "", what),
            Value("$CLASSES\\$id", "URL Protocol", "").takeIf { link },
            Value("$CLASSES\\$id\\DefaultIcon", "", "\"$exe\",0"),
            Value("$CLASSES\\$id\\shell\\open\\command", "", command(exe)),
        )
        return opens(LINK, "Kinostash", link = true) + opens(VIDEO, "Video", link = false) +
            Value("$CLASSES\\$VIDEO\\shell\\open", "FriendlyAppName", "Kinostash") +
            VIDEOS.map { Value("$CLASSES\\.$it\\OpenWithProgids", VIDEO, "") } +
            Value(ABOUT, "ApplicationName", "Kinostash") +
            Value(ABOUT, "ApplicationDescription", "Movies and series from Stremio addons, with offline downloads") +
            SCHEMES.map { Value("$ABOUT\\URLAssociations", it, LINK) } +
            VIDEOS.map { Value("$ABOUT\\FileAssociations", ".$it", VIDEO) } +
            Value(APPS, "Kinostash", ABOUT) +
            free.flatMap { opens(it, "URL:$it", link = true) }
    }

    private fun command(exe: String) = "\"$exe\" \"%1\""

    /**
     * Whether a kind of links is ours to open: no other program that's still there does. [mine]: the command this
     * person has for it, [all]: the one for everybody on the computer.
     */
    internal fun free(exe: String, mine: String?, all: String?, there: (String) -> Boolean = { '%' in it || !File(it).isAbsolute || File(it).exists() }): Boolean =
        listOf(mine, all).none { !it.isNullOrBlank() && it != command(exe) && there(program(it)) }

    /** The program in a command like `"C:\Program Files\qBittorrent\qbittorrent.exe" "%1"`. */
    internal fun program(command: String) = command.trim().let { c -> if (c.startsWith('"')) c.drop(1).substringBefore('"') else PROGRAM.find(c)?.value ?: c.substringBefore(' ').let { if ('.' in it.substringAfterLast('\\')) it else "$it.exe" } }
    private val PROGRAM = Regex("""^.+?\.(?:exe|com|bat|cmd)(?=\s|$)""", RegexOption.IGNORE_CASE)

    /** Off the screen's thread. Written only where it isn't so already. */
    fun register(exe: String? = DesktopUpdates.appExe()) {
        exe ?: return
        runCatching {
            val (free, taken) = SCHEMES.partition { free(exe, opener(HKEY_CURRENT_USER, it), opener(HKEY_LOCAL_MACHINE, it)) }
            var changed = false
            values(exe, free).filter { text(HKEY_CURRENT_USER, it.key, it.name) != it.text }.forEach { v ->
                Advapi32Util.registryCreateKey(HKEY_CURRENT_USER, v.key); Advapi32Util.registrySetStringValue(HKEY_CURRENT_USER, v.key, v.name, v.text)
                changed = true
            }
            // A program put on the computer for everybody since: ours, for this person, would stand in its way.
            taken.forEach { changed = giveUp(it, exe) || changed }
            if (changed) lookAgain()
        }
    }

    /** Kinostash is being uninstalled: links it opened are free for others again, and "Open with" doesn't name it any more. */
    fun forget(exe: String? = DesktopUpdates.appExe()) {
        exe ?: return
        SCHEMES.forEach { runCatching { giveUp(it, exe) } }
        VIDEOS.forEach { runCatching { Advapi32Util.registryDeleteValue(HKEY_CURRENT_USER, "$CLASSES\\.$it\\OpenWithProgids", VIDEO) } }
        runCatching { Advapi32Util.registryDeleteValue(HKEY_CURRENT_USER, APPS, "Kinostash") }
        listOf("$CLASSES\\$LINK", "$CLASSES\\$VIDEO", OWN).forEach { runCatching { delete(it) } }
        runCatching { lookAgain() }
    }

    /** Whether another program would open [link]: Kinostash's own needn't be sent out only to come back in. */
    fun elsewhere(link: String): Boolean {
        val scheme = SCHEMES.firstOrNull { link.startsWith("$it:", ignoreCase = true) } ?: return true
        val exe = DesktopUpdates.appExe() ?: return true
        // What you chose in Windows' settings; else what's there by itself.
        val chosen = text(HKEY_CURRENT_USER, "Software\\Microsoft\\Windows\\Shell\\Associations\\UrlAssociations\\$scheme\\UserChoice", "ProgId")
        if (chosen != null) return chosen != LINK
        return listOf(HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE).firstNotNullOfOrNull { opener(it, scheme) }.let { !it.isNullOrBlank() && it != command(exe) }
    }

    private fun text(root: HKEY, key: String, name: String) = runCatching { Advapi32Util.registryGetStringValue(root, key, name) }.getOrNull()
    private fun opener(root: HKEY, scheme: String) = text(root, "$CLASSES\\$scheme\\shell\\open\\command", "")

    /** True: it was ours. */
    private fun giveUp(scheme: String, exe: String): Boolean {
        if (opener(HKEY_CURRENT_USER, scheme) != command(exe)) return false
        delete("$CLASSES\\$scheme")
        return true
    }

    /** With everything in it. */
    private fun delete(key: String) {
        if (!Advapi32Util.registryKeyExists(HKEY_CURRENT_USER, key)) return
        Advapi32Util.registryGetKeys(HKEY_CURRENT_USER, key).forEach { delete("$key\\$it") }
        Advapi32Util.registryDeleteKey(HKEY_CURRENT_USER, key)
    }

    /** Explorer and browsers read it anew (SHCNE_ASSOCCHANGED). */
    private fun lookAgain() = com.sun.jna.Native.load("shell32", Shell::class.java).SHChangeNotify(0x08000000, 0, null, null)

    @Suppress("FunctionName")
    private interface Shell : com.sun.jna.win32.StdCallLibrary { fun SHChangeNotify(what: Int, flags: Int, a: com.sun.jna.Pointer?, b: com.sun.jna.Pointer?) }
}
