package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStore
import app.kinostash.android.platform.replaceFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StoreTest {
    @Test fun replaceFileOverwritesAnExistingFile() {
        val dir = Files.createTempDirectory("rf").toFile()
        val a = File(dir, "a").apply { writeText("new") }
        val b = File(dir, "b").apply { writeText("old") }
        assertTrue(replaceFile(a, b))
        assertEquals("new", b.readText())
    }

    @Test fun deletedDownloadsStayDeletedAfterRestart() {
        val p = TestPlatform("store")
        val s1 = DownloadStore(p)
        fun item(id: String) = DownloadItem(id, id, "", null, "movie", "m", "v$id", "http://x/$id", null, null, null)
        s1.add(item("one")); s1.add(item("two"))
        s1.remove("one")
        assertEquals(listOf("two"), DownloadStore(p).items.value.map { it.id }) // a fresh load, like reopening the app
    }
}
