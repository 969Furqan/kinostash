package app.kinostash.android

import android.content.Context
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowEnvironment
import java.io.File

/** The phone's memory card as a place for downloads: offered while it's in, and the phone in its stead while it's out. */
@RunWith(RobolectricTestRunner::class)
class MemoryCardTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Test fun aCardThatComesAndGoes() {
        var slot: File? = null
        val p = AndroidPlatform(object : android.content.ContextWrapper(ctx) {
            override fun getExternalFilesDirs(type: String?) = listOfNotNull(getExternalFilesDir(type), slot?.let { File(it, "Android/data/$packageName/files/$type") }).toTypedArray()
        })
        assertEquals("without a card there's only the phone", listOf("Phone"), p.downloadPlaces().map { it.name })
        val card = File(ctx.cacheDir, "1A2B-3C4D").also { slot = it }; ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_MOUNTED)
        val (phone, onCard) = p.downloadPlaces()
        assertEquals("Memory card", onCard.name); assertTrue(onCard.card); assertFalse(phone.card); assertTrue(onCard.dir.path, onCard.dir.startsWith(card))
        assertEquals(phone.dir, p.downloadsDir)
        p.keepDownloadsIn(onCard.dir)
        assertEquals(onCard.dir, p.downloadsDir); assertNull(p.awayDownloadsDir()); assertTrue(p.isThere(File(onCard.dir, "a/Film.mkv")))
        ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_UNMOUNTED)
        assertEquals("the phone, until it's back", phone.dir, p.downloadsDir); assertEquals(onCard.dir, p.awayDownloadsDir())
        assertFalse(p.isThere(File(onCard.dir, "a/Film.mkv"))); assertTrue(p.isThere(File(phone.dir, "a/Film.mkv"))); assertEquals(1, p.downloadPlaces().size)
        ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_MOUNTED)
        assertEquals(onCard.dir, p.downloadsDir)
        p.keepDownloadsIn(phone.dir); assertEquals(phone.dir, p.downloadsDir)
    }

    /** "Play with" another app: a film on the card has an address for it, like one on the phone. */
    @Test fun aFilmOnTheCardOpensInAnotherPlayer() {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File("/storage/1A2B-3C4D/Android/data/${ctx.packageName}/files/Movies/a/Film.mkv"))
        assertEquals("content", uri.scheme); assertTrue("$uri", uri.path!!.startsWith("/card/1A2B-3C4D/"))
    }
}
