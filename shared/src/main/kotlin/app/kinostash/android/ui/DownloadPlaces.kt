package app.kinostash.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.LOW_STORAGE_BYTES
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.Place
import app.kinostash.android.downloads.StorageGuard
import app.kinostash.android.downloads.formatBytes
import app.kinostash.android.downloads.onDisk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The places downloads can be kept in at the moment. */
class PlacesNow(val here: Place, val all: List<Place>, val free: Map<File, Long>, /** The chosen one, when it isn't there. */ val away: File?, /** What deleted ones left behind, and how much that is. */ val strays: List<File>, val straySize: Long)

/** Looked up off the main thread, and again when a card comes or goes, or with another [again]. */
@Composable
fun placesNow(again: Any? = null, strays: Boolean = false): PlacesNow? {
    val away = OfflineDownloads.away
    return produceState<PlacesNow?>(null, again, away) {
        value = withContext(Dispatchers.IO) {
            val all = Core.platform.downloadPlaces(); val here = OfflineDownloads.rootDir()
            val left = if (strays) runCatching { OfflineDownloads.strays() }.getOrDefault(emptyList()) else emptyList()
            PlacesNow(all.firstOrNull { it.dir == here } ?: Place.of(here), all, all.associate { it.dir to it.free }, Core.platform.awayDownloadsDir(), left, left.sumOf { d -> d.walkTopDown().filter { it.isFile }.sumOf { it.length() } })
        }
    }.value
}

/**
 * Changes where new downloads go. What's there already can go along, if you like: that's asked right after.
 * Put [Ask] where it's used.
 */
class PlaceChange {
    private var to by mutableStateOf<Place?>(null)
    var times by mutableIntStateOf(0); private set

    fun choose(place: Place) {
        if (!OfflineDownloads.keepIn(place.dir)) return
        OfflineDownloads.stopMoving() // (to the place before)
        times++; to = place
    }

    @Composable fun Ask() {
        val place = to ?: return
        val list = remember(place) { OfflineDownloads.elsewhere(place.dir) }
        if (list.isEmpty()) {
            androidx.compose.runtime.LaunchedEffect(place) { Core.platform.toast("New downloads are saved to: ${place.name}"); to = null }
            return
        }
        AlertDialog(
            onDismissRequest = { to = null },
            title = { Text("Move your downloads there, too?") },
            text = { Text("New downloads are saved to ${place.name} from now on. ${amount(list)} from before can go there as well. You can watch them meanwhile.") },
            confirmButton = { TextButton(onClick = { OfflineDownloads.move(list, place.dir); to = null }) { Text("Move them", color = Accent) } },
            dismissButton = { TextButton(onClick = { to = null }) { Text("Leave them") } },
        )
    }
}

/** "14 downloads (8.2 GB)" */
private fun amount(list: List<DownloadItem>) = "${list.size} download${if (list.size == 1) "" else "s"}" + (list.sumOf { it.onDisk }.takeIf { it > 0 }?.let { " (${formatBytes(it)})" } ?: "")

/** Settings → Downloads: the phone or its memory card, or (Windows) any folder. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadPlaceSection() {
    val change = remember { PlaceChange() }
    var gone by remember { mutableStateOf(false) }
    val now = placesNow(change.times, strays = true)
    val items by OfflineDownloads.store.items.collectAsState()
    val moving by OfflineDownloads.moving.collectAsState()
    Section("Where downloads are saved") {
        if (now == null) { Text("…", color = Muted, fontSize = 12.sp); return@Section }
        val here = now.here
        if (Core.platform.picksFolders) {
            Text(here.dir.path, fontSize = 14.sp)
            now.away?.let { Text("${it.path} isn't connected. Until it is, new downloads are saved here.", color = Warn, fontSize = 12.sp) }
            Text(listOfNotNull("${formatBytes(now.free[here.dir] ?: here.free)} free", FAT32_WORDS.takeIf { here.mostPerFile < Long.MAX_VALUE }).joinToString(" · "), color = Muted, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Do("Change folder…") { Core.platform.pickFolder("Where should new downloads go?", here.dir) { change.choose(Core.platform.placeAt(it)) } }
                Do("Open folder") { Core.platform.openFolder(here.dir) }
            }
        } else {
            if (now.all.size > 1) now.all.forEach { p -> PlaceRow(p, now.free[p.dir] ?: 0, p.dir == here.dir) { if (p.dir != here.dir) change.choose(p) } }
            else Text("On the phone · ${formatBytes(now.free[here.dir] ?: here.free)} free", fontSize = 14.sp)
            if (now.away != null) Text("The memory card you chose isn't in the phone. Until it's back, new downloads are saved on the phone.", color = Warn, fontSize = 12.sp)
        }
        MovingLine(moving, items, here)
        if (now.strays.isNotEmpty() && !gone) StraysLine(now) { gone = true }
        if (!Core.platform.picksFolders) Text("Downloads are kept in Kinostash's own folder, and go when you uninstall the app.", color = Muted, fontSize = 12.sp)
    }
    change.Ask()
}

/** What deleted downloads left on the disk. */
@Composable
private fun StraysLine(now: PlacesNow, onGone: () -> Unit) {
    var ask by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Left over from deleted downloads: ${formatBytes(now.straySize)}", fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = { ask = true }) { Text("Delete…", color = Accent) }
    }
    if (!ask) return
    val names = remember(now) { now.strays.map { d -> d.walkTopDown().filter { it.isFile }.maxByOrNull { it.length() }?.name ?: d.name } }
    AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("Delete what's left over?") },
        text = { Text("These files are still there, but not in your list of downloads any more:\n\n" + names.take(8).joinToString("\n") + if (names.size > 8) "\n…and ${names.size - 8} more" else "") },
        confirmButton = { TextButton(onClick = { OfflineDownloads.deleteStrays(now.strays); ask = false; onGone() }) { Text("Delete ${formatBytes(now.straySize)}", color = Accent) } },
        dismissButton = {
            if (Core.platform.picksFolders) TextButton(onClick = { Core.platform.openFolder(now.strays.first().parentFile) }) { Text("Show folder") }
            TextButton(onClick = { ask = false }) { Text("Keep them") }
        },
    )
}

/** What's on its way there, or could go there. */
@Composable
private fun MovingLine(moving: app.kinostash.android.downloads.DownloadMover.Now?, items: List<DownloadItem>, here: Place) {
    val waits = items.count { it.moveTo != null }
    if (moving != null || waits > 0) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(moving?.let(DownloadStatusText::moving) ?: "$waits to be moved", fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { OfflineDownloads.stopMoving() }) { Text("Stop", color = Accent) }
        }
        if (moving != null) GlidingBar(moving.progress, Accent, Color(0x22FFFFFF), Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)))
        return
    }
    val others = OfflineDownloads.elsewhere(here.dir, items)
    if (others.isNotEmpty()) Do("Move ${amount(others)} " + if (Core.platform.picksFolders) "here" else "to: ${here.name}") { OfflineDownloads.move(others, here.dir) }
}

/** (In line with the text around it.) */
@Composable
private fun Do(what: String, onClick: () -> Unit) = TextButton(onClick = onClick, contentPadding = PaddingValues(0.dp)) { Text(what, color = Accent) }

private const val FAT32_WORDS = "takes files up to 4 GB; bigger ones are saved elsewhere"
private val Warn = Color(0xFFFFB74D)

@Composable
private fun PlaceRow(p: Place, free: Long, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Accent))
        Column(Modifier.padding(start = 8.dp)) {
            Text(p.name, fontSize = 14.sp)
            Text(listOfNotNull("${formatBytes(free)} free", "takes files up to 4 GB; bigger ones go to the phone".takeIf { p.mostPerFile < Long.MAX_VALUE }).joinToString(" · "), color = Muted, fontSize = 12.sp)
        }
    }
}

/** Little room left where downloads go, and much more in another place: one tap to use that one. */
@Composable
fun RoomElsewhere(low: Boolean, modifier: Modifier = Modifier) {
    val waits by OfflineDownloads.store.items.collectDerived { all -> all.any { StorageGuard.isNote(it.error) } }
    val change = remember { PlaceChange() }
    if (low || waits) {
        val now = placesNow(change.times to waits)
        val better = now?.all?.filter { it.dir != now.here.dir }?.maxByOrNull { now.free[it.dir] ?: 0 }
            ?.takeIf { (now.free[it.dir] ?: 0) > maxOf(LOW_STORAGE_BYTES / 2, 2 * (now.free[now.here.dir] ?: 0)) }
        if (better != null) Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${better.name} has ${formatBytes(now.free[better.dir] ?: 0)} free", color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = { change.choose(better) }) { Text("Save there", color = Accent, fontSize = 13.sp) }
        }
    }
    change.Ask()
}
