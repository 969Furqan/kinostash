package app.kinostash.desktop

import app.kinostash.android.Core
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * At every start Java finds, reads and checks some 8,000 classes one by one, which is half of the time until there's
 * something to see. An archive that has them all prepared is just mapped into memory (Java's "class data sharing"). It's
 * only good for the very files it was made from, so it's made on this computer, anew for each version: by Java itself, in
 * a process of its own without a window, from the list of classes in the package (resources/common/classes.lst).
 * The launcher's settings say where it is (see build.gradle.kts). Without it the app starts as it always did.
 */
object ClassArchive {
    /** What the script that installs an update starts the new version with, so that its first start is a quick one. */
    const val MAKE = "--prepare"
    /** What the process that makes it is started with: should Java go on to start the app all the same, it ends right away. */
    const val NOTHING = "--nothing"

    /** Where it belongs; null when the app doesn't run from a package. */
    private val file: File? = System.getProperty("kinostash.classes")?.let(::File)
    private val launcher: String? = System.getProperty("jpackage.app-path")

    /** This start came from it. */
    val used: Boolean get() = "sharing" in System.getProperty("java.vm.info").orEmpty()

    /** What Java says about it, in the cache: in case it doesn't work. */
    private const val SAID = "prepare.log"

    @Volatile private var making: Process? = null
    @Volatile internal var over = false

    /**
     * Makes it: some seconds on one core. It takes its place once it's complete, however this ends. Returns whether it's there.
     * [start]: the app's launcher, with these variables set for it.
     */
    fun make(
        ready: File? = file, list: File? = ready?.let { File(it.parentFile, "resources/classes.lst") },
        start: (Map<String, String>, File) -> Process? = ::startLauncher,
    ): Boolean {
        val folder = ready?.parentFile ?: return false
        if (list?.isFile != true) return false
        tidy(ready, folder)
        val new = File(folder, "new-${ProcessHandle.current().pid()}.jsa").apply { delete() }
        try {
            // (No path is written in it: these variables are read in the computer's old alphabet, which may not have the name of your folder.)
            val p = start(mapOf("_JAVA_OPTIONS" to "-Xshare:dump -XX:SharedClassListFile=${list.relativeTo(folder).invariantSeparatorsPath} -XX:SharedArchiveFile=${new.name}"), folder) ?: return false
            making = p
            if (over) stop()
            if (!p.waitFor(3, TimeUnit.MINUTES)) { stop(); return false }
            // (The app is closing: an update may be about to take the place of all this. The next start makes it.)
            if (over || p.exitValue() != 0 || new.length() == 0L) return false
            ready.delete() // (one that Java doesn't take, or else it's in use and stays)
            return new.renameTo(ready) || ready.isFile
        } finally {
            making = null
            new.delete()
        }
    }

    private fun startLauncher(variables: Map<String, String>, folder: File): Process? = launcher?.let { exe ->
        // (The launcher leaves notes to itself there, by which the new one would take itself for this one.)
        ProcessBuilder(exe, NOTHING).directory(folder).apply { environment().run { keys.removeAll { it.startsWith("_JPACKAGE") }; putAll(variables) } }
            .redirectInput(ProcessBuilder.Redirect.from(File(if (File.separatorChar == '\\') "NUL" else "/dev/null")))
            .redirectErrorStream(true).redirectOutput(File(cacheFolder().apply { mkdirs() }, SAID)).start()
    }

    /** Those of older versions, and what was left half done. */
    private fun tidy(ready: File, folder: File) {
        folder.listFiles { f -> f.extension == "jsa" && f != ready && (f.name.startsWith("classes-") || System.currentTimeMillis() - f.lastModified() > 10 * 60_000) }?.forEach { it.delete() }
    }

    /** The app is ending, and an update may be about to take the place of its files: nothing of it may still be running then. */
    fun stop() {
        over = true
        making?.let { p -> runCatching { p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly().waitFor(3, TimeUnit.SECONDS) } }
    }

    /** For the next start: made once the app has come up and nothing is playing, if this one had to do without. */
    suspend fun whenThereIsTime(isBusy: () -> Boolean = { DesktopPlayer.session.value != null }) = withContext(Dispatchers.IO) {
        val ready = file ?: return@withContext
        val began = System.currentTimeMillis()
        delay(30_000)
        if (used) return@withContext tidy(ready, ready.parentFile)
        // (It doesn't work on this computer, for whatever reason: then it isn't tried for ever.)
        val prefs = Core.device.prefs("updater"); val tries = prefs.getString("archive_tries", null)?.substringAfter("${ready.name}:", "")?.toIntOrNull() ?: 0
        while (isBusy()) delay(60_000)
        if (tries >= 3 || ready.lastModified() > began) return@withContext
        prefs.edit().putString("archive_tries", "${ready.name}:${tries + 1}").apply()
        runCatching { make() }
        Unit
    }
}
