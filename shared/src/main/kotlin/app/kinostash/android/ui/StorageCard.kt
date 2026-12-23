package app.kinostash.android.ui

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.downloads.AutoClean
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.LOW_STORAGE_BYTES
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.formatBytes

/** How the download drive's space splits, for the storage bar. */
object StorageSplit {
    /** Fractions of the bar for (watched downloads, other downloads); free space is the rest. */
    fun fractions(watched: Long, downloads: Long, free: Long): Pair<Float, Float> {
        val total = (downloads + free).coerceAtLeast(1)
        val w = watched.coerceIn(0, downloads)
        return (w.toFloat() / total) to ((downloads - w).toFloat() / total)
    }
}

/**
 * Downloads storage at a glance: a bar of what Kinostash's downloads take against the space left,
 * with a one-tap clean-up of downloads you've already watched.
 */
@Composable
fun StorageCard(modifier: Modifier = Modifier, compact: Boolean = false) {
    // Recount when a download finishes or goes, or something is watched; not on progress ticks.
    val done by OfflineDownloads.store.items.collectDerived { all -> all.filter { it.status == DownloadStatus.COMPLETED }.map { it.id }.toSet() }
    val watchedIds by Core.history.watchedIds.collectAsState()
    // (The numbers are for where new ones go; the bar is about the room there.)
    val here = remember(done, OfflineDownloads.away) { OfflineDownloads.rootDir().path }
    val every = remember(done) { OfflineDownloads.store.items.value.filter { it.id in done } }
    val all = remember(every, here) { every.filter { it.folder == null || it.folder == here } }
    val used = remember(all) { all.sumOf { AutoClean.sizeOf(it) } }
    val elsewhere = remember(every, here, OfflineDownloads.away) { (every - all.toSet()).filter { !OfflineDownloads.isAway(it) }.sumOf { AutoClean.sizeOf(it) } }
    val watched = remember(done, watchedIds) { AutoClean.watchedDownloads() }
    val watchedSize = remember(watched) { watched.sumOf { AutoClean.sizeOf(it) } }
    val watchedHere = remember(watched, here) { watched.filter { it.folder == null || it.folder == here }.sumOf { AutoClean.sizeOf(it) } }
    val free = remember(done, here) { AutoClean.freeBytes() }
    var confirm by remember { mutableStateOf(false) }
    val low = free < LOW_STORAGE_BYTES
    if (every.isEmpty() || free == Long.MAX_VALUE) return RoomElsewhere(low = false, modifier)

    val (fw, fo) = StorageSplit.fractions(watchedHere, used, free)
    if (compact) {
        // One quiet line and a thin bar, like a file manager's footer: the numbers, not a card about them.
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MainWithAction(minMain = 140.dp, main = {
                Text(
                    "${formatBytes(used)} used · " + (if (low) "only ${formatBytes(free)} free" else "${formatBytes(free)} free") + (if (elsewhere > 0) " · ${formatBytes(elsewhere)} elsewhere" else ""),
                    color = if (low) Color(0xFFFF8A80) else Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }) {
                if (watched.isNotEmpty()) TextButton(onClick = { confirm = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                    Text("Clear watched · ${formatBytes(watchedSize)}", color = Accent, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(FreeColor)) {
                if (fo > 0f) Box(Modifier.fillMaxHeight().weight(fo.coerceAtLeast(0.005f)).background(Accent))
                if (fw > 0f) Box(Modifier.fillMaxHeight().weight(fw.coerceAtLeast(0.005f)).background(Accent.copy(alpha = 0.45f)))
                val rest = 1f - fo - fw
                if (rest > 0f) Box(Modifier.fillMaxHeight().weight(rest))
            }
            RoomElsewhere(low)
        }
    } else Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface1).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MainWithAction(minMain = 120.dp, main = {
            Column {
                Text("Storage", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Downloads use ${formatBytes(used)}", color = Muted, fontSize = 12.sp)
            }
        }) {
            Text(
                if (low) "Low: ${formatBytes(free)} free" else "${formatBytes(free)} free",
                color = if (low) Color(0xFFFF8A80) else Muted, fontSize = 12.sp, fontWeight = if (low) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(FreeColor)) {
            if (fo > 0f) Box(Modifier.fillMaxHeight().weight(fo.coerceAtLeast(0.005f)).background(Accent))
            if (fw > 0f) Box(Modifier.fillMaxHeight().weight(fw.coerceAtLeast(0.005f)).background(Accent.copy(alpha = 0.45f)))
            val rest = 1f - fo - fw
            if (rest > 0f) Box(Modifier.fillMaxHeight().weight(rest))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (used > watchedSize) Legend(Accent, "Unwatched ${formatBytes(used - watchedSize)}")
            if (watchedSize > 0) Legend(Accent.copy(alpha = 0.45f), "Watched ${formatBytes(watchedSize)}")
            Legend(FreeColor, "Free")
        }
        if (watched.isNotEmpty()) MainWithAction(minMain = 120.dp, main = {
            Text("${watched.size} already watched", color = Muted, fontSize = 12.sp)
        }) {
            TextButton(onClick = { confirm = true }) { Text("Delete them · ${formatBytes(watchedSize)}", color = Accent, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete watched downloads?") },
        text = { Text(watched.take(8).joinToString("\n") { it.title } + if (watched.size > 8) "\n…and ${watched.size - 8} more" else "") },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                val n = watched.size
                val freed = AutoClean.delete(watched)
                Core.platform.toast("Deleted $n (${formatBytes(freed)} freed)")
            }) { Text("Delete", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    )
}

/** Free space: visible against the card in every background style. */
private val FreeColor get() = Muted.copy(alpha = 0.28f)

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp))
    }
}
