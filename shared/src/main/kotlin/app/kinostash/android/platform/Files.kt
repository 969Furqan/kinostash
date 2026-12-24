package app.kinostash.android.platform

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.StandardCopyOption

/**
 * Move [from] over [to], replacing it. (File.renameTo can't replace an existing file on Windows: it
 * just returns false, which silently lost saved changes there.) Returns false if it couldn't.
 */
fun replaceFile(from: File, to: File): Boolean = runCatching {
    try {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    true
}.getOrElse { it is InvalidPathException && from.renameTo(to) } // (a name with letters this system isn't set up for)

/**
 * Write [text] to this file all at once: into a temporary file next to it, then moved over it. If
 * the app is killed mid-write (Android does that freely), the old file stays whole; writing in place
 * would leave it cut short, read back as empty, and the next save would wipe the library or history.
 */
fun File.writeAtomic(text: String) = writeAtomic(text.toByteArray(Charsets.UTF_8))

fun File.writeAtomic(bytes: ByteArray) = writeAtomic { it.write(bytes) }

/** The same for something long, which [write] puts down piece by piece. */
fun File.writeAtomic(write: (java.io.OutputStream) -> Unit) {
    parentFile?.mkdirs()
    val tmp = File(parentFile, "$name.${java.util.UUID.randomUUID().toString().take(8)}.tmp")
    try {
        tmp.outputStream().use { file -> file.buffered().let { write(it); it.flush() }; file.fd.sync() }
        if (!replaceFile(tmp, this)) throw java.io.IOException("Couldn't replace $name")
    } finally {
        tmp.delete()
    }
}
