package app.kinostash.android.platform

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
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
}.getOrDefault(false)
