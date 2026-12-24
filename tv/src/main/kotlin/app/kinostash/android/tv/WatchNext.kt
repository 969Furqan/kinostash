package app.kinostash.android.tv

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract.PreviewPrograms
import android.media.tv.TvContract.WatchNextPrograms
import app.kinostash.android.Core
import app.kinostash.android.data.GoOn
import app.kinostash.android.ui.Artwork
import app.kinostash.android.ui.MainActivity

/**
 * The TV's own row of things to go on with ("Continue watching" or "Play next" on its home screen): what you left off
 * in and the next episodes, each a press away from playing.
 */
object WatchNext {
    /** One of ours that's there already. */
    private class Row(val id: Long, val link: String, val at: Long, val seen: Boolean)

    fun update(ctx: Context, list: List<GoOn>) {
        val resolver = ctx.contentResolver
        // (Taken off that row by hand: it stays off until you watch it again. What you've watched by now was before that,
        // even if the row didn't know yet.)
        val prefs = Core.device.prefs("watch_next"); val off = prefs.getStringSet("off", null).orEmpty().toMutableSet()
        val there = rows(ctx)
        there.filter { !it.seen }.forEach { r -> val t = r.link.title(); off += "$t ${maxOf(r.at, list.firstOrNull { it.link.title() == t }?.at ?: 0)}" }
        val wanted = list.filter { g -> off.none { it.substringBeforeLast(' ') == g.link.title() && it.substringAfterLast(' ').toLong() >= g.at } }
        off.removeAll { o -> list.none { it.link.title() == o.substringBeforeLast(' ') && o.substringAfterLast(' ').toLong() >= it.at } }
        prefs.edit().putStringSet("off", off).apply()

        // One row for a title: its next episode takes the place of the one before.
        val had = there.filter { it.seen }.associateBy { it.link.title() }
        (there - had.values.filter { r -> wanted.any { it.link.title() == r.link.title() } }.toSet())
            .forEach { resolver.delete(ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, it.id), null, null) }
        for (g in wanted) {
            val v = values(ctx, g); val old = had[g.link.title()]
            if (old == null || resolver.update(ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, old.id), v, null, null) == 0) resolver.insert(WatchNextPrograms.CONTENT_URI, v)
        }
    }

    /** "series|tt1" of "series|tt1|tt1:1:3". */
    private fun String.title() = substringBeforeLast('|')

    private fun rows(ctx: Context): List<Row> = buildList {
        val columns = arrayOf(WatchNextPrograms._ID, WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, WatchNextPrograms.COLUMN_BROWSABLE)
        ctx.contentResolver.query(WatchNextPrograms.CONTENT_URI, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) add(Row(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2), c.getInt(3) != 0))
        }
    }

    private fun values(ctx: Context, g: GoOn) = ContentValues().apply {
        put(WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, g.link)
        put(WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, if (g.isNext) WatchNextPrograms.WATCH_NEXT_TYPE_NEXT else WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
        put(WatchNextPrograms.COLUMN_TYPE, if (g.type == "series") PreviewPrograms.TYPE_TV_EPISODE else PreviewPrograms.TYPE_MOVIE)
        put(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, g.at)
        put(WatchNextPrograms.COLUMN_TITLE, g.name)
        put(WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, g.season?.toString())
        put(WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, g.episode?.toString())
        put(WatchNextPrograms.COLUMN_EPISODE_TITLE, g.part)
        put(WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, g.positionMs.takeIf { it > 0 }?.toInt())
        put(WatchNextPrograms.COLUMN_DURATION_MILLIS, g.durationMs.takeIf { it > 0 }?.toInt())
        // A wide picture where there's one: that's what these rows show.
        val wide = Artwork.backdrop(g.metaId)
        put(WatchNextPrograms.COLUMN_POSTER_ART_URI, wide ?: g.poster)
        put(WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, if (wide != null) PreviewPrograms.ASPECT_RATIO_16_9 else PreviewPrograms.ASPECT_RATIO_2_3)
        put(WatchNextPrograms.COLUMN_INTENT_URI, intent(ctx, g).toUri(Intent.URI_INTENT_SCHEME))
    }

    private fun intent(ctx: Context, g: GoOn): Intent = Intent(Intent.ACTION_VIEW).setClass(ctx, TvActivity::class.java)
        .putExtra(MainActivity.EXTRA_FROM_US, true).putExtra(MainActivity.EXTRA_GO_ON, g.link)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}
