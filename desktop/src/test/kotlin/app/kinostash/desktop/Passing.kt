package app.kinostash.desktop

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** A folder for this run of the tests, gone when it's over. (Left behind, these had filled a whole disk after some days.) */
fun passing(name: String): File = Files.createTempDirectory(name).toFile().also { Passing.all += it }

private object Passing {
    val all = CopyOnWriteArrayList<File>()
    init { Runtime.getRuntime().addShutdownHook(Thread { all.forEach { it.deleteRecursively() } }) }
}
