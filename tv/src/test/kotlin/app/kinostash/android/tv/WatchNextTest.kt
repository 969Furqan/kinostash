package app.kinostash.android.tv

import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.media.tv.TvContract.WatchNextPrograms
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.GoOn
import app.kinostash.android.ui.Incoming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The TV's own row of things to go on with: what's put there, what the person takes off, and what a press on it does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class WatchNextTest {
    /** The part of the TV that keeps the row. */
    class Home : ContentProvider() {
        val rows = linkedMapOf<Long, ContentValues>(); private var n = 0L; var writes = 0
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri { writes++; rows[++n] = ContentValues(values).apply { put(WatchNextPrograms.COLUMN_BROWSABLE, 1) }; return ContentUris.withAppendedId(uri, n) }
        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int { writes++; val r = rows[ContentUris.parseId(uri)] ?: return 0; r.putAll(values); return 1 }
        override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int { writes++; return if (rows.remove(ContentUris.parseId(uri)) != null) 1 else 0 }
        override fun query(uri: Uri, columns: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor = MatrixCursor(columns).apply {
            rows.forEach { (id, v) -> addRow(columns!!.map { if (it == WatchNextPrograms._ID) id else v.get(it) }) }
        }
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var home: Home
    private val row get() = home.rows.values.sortedByDescending { it.getAsLong(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS) }
    private fun ContentValues.text(column: String) = getAsString(column)
    private val film = GoOn("movie", "tt1", "tt1", "A film", "https://x/p.jpg", positionMs = 600_000, durationMs = 6_000_000, at = 1_000)
    private val part = GoOn("series", "kitsu:5", "kitsu:5:3", "A show", "https://x/s.jpg", 1, 3, "Three", at = 2_000)

    @Before fun setUp() { home = Robolectric.buildContentProvider(Home::class.java).create("android.media.tv").get(); app.getSharedPreferences("watch_next", 0).edit().clear().commit() }
    @After fun tearDown() = Incoming.done()

    @Test fun whatsInTheRow() {
        WatchNext.update(app, listOf(part, film))
        val (s, f) = row
        assertEquals(WatchNextPrograms.WATCH_NEXT_TYPE_NEXT, s.getAsInteger(WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE)); assertEquals("A show", s.text(WatchNextPrograms.COLUMN_TITLE))
        assertEquals(listOf("1", "3", "Three"), listOf(WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, WatchNextPrograms.COLUMN_EPISODE_TITLE).map { s.text(it) })
        assertEquals("its poster, where there's no wide picture", "https://x/s.jpg", s.text(WatchNextPrograms.COLUMN_POSTER_ART_URI))
        assertEquals(WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE, f.getAsInteger(WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE)); assertEquals(600_000, f.getAsInteger(WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS))
        assertTrue(f.text(WatchNextPrograms.COLUMN_POSTER_ART_URI).contains("/background/")); assertNull(f.text(WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER))
        // You've watched on: the same place in the row, not a second one.
        WatchNext.update(app, listOf(part.copy(videoId = "kitsu:5:4", episode = 4, at = 3_000), film)); assertEquals(2, home.rows.size); assertEquals("4", row.first().text(WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER))
        WatchNext.update(app, listOf(film)); assertEquals(listOf("A film"), row.map { it.text(WatchNextPrograms.COLUMN_TITLE) })
        WatchNext.update(app, emptyList()); assertEquals(0, home.rows.size)
    }

    /** Taken off the TV's row with the remote: it doesn't come back until you watch it again. */
    @Test fun takenOffByHand() {
        WatchNext.update(app, listOf(part, film))
        home.rows.values.first { it.text(WatchNextPrograms.COLUMN_TITLE) == "A film" }.put(WatchNextPrograms.COLUMN_BROWSABLE, 0)
        repeat(3) { WatchNext.update(app, listOf(part, film)); assertEquals(listOf("A show"), row.map { it.text(WatchNextPrograms.COLUMN_TITLE) }) }
        WatchNext.update(app, listOf(film.copy(at = 5_000, positionMs = 900_000), part)); assertEquals(listOf("A film", "A show"), row.map { it.text(WatchNextPrograms.COLUMN_TITLE) })
        // Watched for some more seconds, which the row wasn't told, and then taken off.
        home.rows.values.first { it.text(WatchNextPrograms.COLUMN_TITLE) == "A film" }.put(WatchNextPrograms.COLUMN_BROWSABLE, 0)
        repeat(2) { WatchNext.update(app, listOf(film.copy(at = 5_500, positionMs = 904_000), part)); assertEquals(listOf("A show"), row.map { it.text(WatchNextPrograms.COLUMN_TITLE) }) }
        WatchNext.update(app, listOf(film.copy(at = 6_000, positionMs = 950_000), part)); assertEquals(2, home.rows.size)
    }

    @Test fun aPressGoesOnWithIt() {
        WatchNext.update(app, listOf(part))
        val intent = Intent.parseUri(row.single().text(WatchNextPrograms.COLUMN_INTENT_URI), Intent.URI_INTENT_SCHEME)
        assertEquals(TvActivity::class.java.name, intent.component?.className)
        val c = Robolectric.buildActivity(TvActivity::class.java, intent).create()
        assertEquals("kitsu:5", Incoming.item?.title?.item?.id); assertEquals("kitsu:5:3", Incoming.item?.watch); assertTrue(Incoming.item!!.goOn)
        c.get().finish()
    }
}
