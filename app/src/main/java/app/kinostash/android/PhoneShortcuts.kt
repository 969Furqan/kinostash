package app.kinostash.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.kinostash.android.data.GoOn
import app.kinostash.android.downloads.DownloadService
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.MainActivity
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap

/**
 * A long press on Kinostash's icon: what you could go on watching, and your downloads. One tap and it plays.
 * (Each can be dragged to the home screen too: one there keeps going on with its title.)
 */
object PhoneShortcuts {
    /** Phones show four of them, with the first nearest to the icon. */
    private const val TITLES = 3
    private const val DOWNLOADS = "downloads"
    /** 108 dp of an adaptive icon at the highest density. The middle two thirds of it are what's seen. */
    private const val SIZE = 432
    private var shown: List<String>? = null

    suspend fun update(ctx: Context, list: List<GoOn>) {
        val titles = list.take(minOf(TITLES, ShortcutManagerCompat.getMaxShortcutCountPerActivity(ctx) - 1))
        val downloads = OfflineDownloads.store.items.value.any { it.status == DownloadStatus.COMPLETED }
        val now = titles.map { "${it.link} ${it.name} ${it.number}" } + listOfNotNull(DOWNLOADS.takeIf { downloads && titles.isNotEmpty() })
        if (now == shown) return // (Android counts how often they change)
        val made = titles.mapIndexed { i, t ->
            ShortcutInfoCompat.Builder(ctx, "title:${t.metaId}")
                .setShortLabel(t.name).setLongLabel(listOfNotNull(t.name, t.number).joinToString(" · "))
                .setIcon(poster(ctx, t.poster)?.let(IconCompat::createWithAdaptiveBitmap) ?: IconCompat.createWithResource(ctx, ctx.applicationInfo.icon))
                .setIntent(MainActivity.intent(ctx).putExtra(MainActivity.EXTRA_GO_ON, t.link)).setRank(i).build()
        } + listOfNotNull(
            if (DOWNLOADS !in now) null
            else ShortcutInfoCompat.Builder(ctx, DOWNLOADS).setShortLabel("Downloads").setIcon(IconCompat.createWithAdaptiveBitmap(arrow()))
                .setIntent(MainActivity.intent(ctx).putExtra(DownloadService.EXTRA_OPEN_DOWNLOADS, true)).setRank(titles.size).build(),
        )
        if (runCatching { ShortcutManagerCompat.setDynamicShortcuts(ctx, made) }.getOrDefault(false)) shown = now
    }

    /** The poster, whole in the part that's seen, on itself made bigger and darker. */
    private suspend fun poster(ctx: Context, url: String?): Bitmap? {
        val r = SingletonImageLoader.get(ctx).execute(ImageRequest.Builder(ctx).data(url ?: return null).size(SIZE, SIZE * 3 / 2).allowHardware(false).build())
        val p = (r as? SuccessResult)?.image?.toBitmap() ?: return null
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888); val c = Canvas(out); val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        fun draw(width: Int) { val h = width * p.height / p.width; c.drawBitmap(p, null, Rect((SIZE - width) / 2, (SIZE - h) / 2, (SIZE + width) / 2, (SIZE + h) / 2), paint) }
        draw(SIZE); c.drawColor(0x99000000.toInt()); draw(SIZE * 3 / 4)
        return out
    }

    private fun arrow(): Bitmap {
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        c.drawColor(0xFF16171C.toInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5A623.toInt(); strokeWidth = 22f; strokeCap = Paint.Cap.ROUND }
        val m = SIZE / 2f
        c.drawLine(m, m - 80, m, m + 40, p); c.drawLine(m - 52, m - 10, m, m + 42, p); c.drawLine(m + 52, m - 10, m, m + 42, p); c.drawLine(m - 70, m + 88, m + 70, m + 88, p)
        return out
    }
}
