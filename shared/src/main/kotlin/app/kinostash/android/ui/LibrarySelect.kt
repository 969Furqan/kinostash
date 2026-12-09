package app.kinostash.android.ui

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import kotlinx.coroutines.launch

/** Doing the same to several library titles at once: remove (one Undo), mark watched, add to a category. */
object LibraryBulk {
    fun remove(ids: Collection<String>) {
        val gone = Core.library.items.value.filter { it.id in ids }.map { it to Core.library.categoriesOf(it.id) }
        if (gone.isEmpty()) return
        gone.forEach { (item, _) -> Core.library.remove(item.id) }
        Undo.offer("Removed ${gone.size} ${if (gone.size == 1) "title" else "titles"} from your library") {
            gone.forEach { (item, cats) -> Core.library.restore(item, cats) }
        }
    }

    fun addToCategory(ids: Collection<String>, name: String) {
        Core.library.items.value.filter { it.id in ids }.forEach { Core.library.setCategories(it, Core.library.categoriesOf(it.id) + name) }
    }

    /** Movies, and every aired episode of series; returns how many titles it could mark. */
    suspend fun setWatched(ids: Collection<String>, watched: Boolean): Int {
        var n = 0
        Core.library.items.value.filter { it.id in ids }.forEach { item ->
            val meta = runCatching { MetaCache.load(item.type, item.id) }.getOrNull() ?: return@forEach
            if (meta.type == "movie" || meta.videos.isEmpty()) TitleActions.setMovieWatched(meta, watched)
            else TitleActions.setWatched(meta, TitleActions.aired(meta), watched)
            n++
        }
        return n
    }
}

/** The tick on a poster while choosing several (filled when picked), and a tint over picked ones. */
@Composable
fun SelectMark(picked: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().then(if (picked) Modifier.background(Accent.copy(alpha = 0.22f), RoundedCornerShape(10.dp)).border(3.dp, Accent, RoundedCornerShape(10.dp)) else Modifier)) {
        Box(
            Modifier.align(Alignment.TopStart).padding(8.dp).size(26.dp).clip(CircleShape)
                .background(if (picked) Accent else Color(0x99000000)).border(2.dp, if (picked) Accent else Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (picked) Icon(Icons.Outlined.Check, "Selected", tint = Color.Black, modifier = Modifier.size(18.dp)) }
    }
}

/** "3 selected · All · Watched · Category · Remove · ✕", floating at the bottom while choosing. */
@Composable
fun SelectionBar(picked: Set<String>, all: List<String>, onPick: (Set<String>) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var catMenu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val cats by Core.library.categories.collectAsState()
    Column(modifier.padding(12.dp).shadow(8.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(Surface2).padding(start = 16.dp, end = 4.dp, bottom = 4.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (picked.isEmpty()) "Tap titles to select" else "${picked.size} selected", fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f).padding(end = 6.dp))
        TextButton(onClick = { onPick(if (picked.size == all.size) emptySet() else all.toSet()) }) { Text(if (picked.size == all.size) "None" else "All", color = Accent, maxLines = 1) }
        IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Stop selecting") }
      }
      Row(Modifier.horizontalScroll(rememberScrollState()).offset(x = (-12).dp), verticalAlignment = Alignment.CenterVertically) {
        val on = picked.isNotEmpty() && !busy
        TextButton(enabled = on, onClick = {
            busy = true
            scope.launch {
                val n = LibraryBulk.setWatched(picked, true)
                busy = false
                Core.platform.toast(if (n == picked.size) "Marked $n as watched" else "Marked $n of ${picked.size} as watched (couldn't load the others)")
                onClose()
            }
        }) { Text(if (busy) "Marking…" else "Watched", color = if (on) Accent else Muted, maxLines = 1) }
        Box {
            TextButton(enabled = on, onClick = { catMenu = true }) { Text("Category", color = if (on) Accent else Muted, maxLines = 1) }
            DropdownMenu(catMenu, { catMenu = false }) {
                if (cats.isEmpty()) DropdownMenuItem(text = { Text("No categories yet: make one with + Category", color = Muted) }, onClick = { catMenu = false })
                cats.keys.sorted().forEach { c ->
                    DropdownMenuItem(text = { Text(c) }, onClick = {
                        LibraryBulk.addToCategory(picked, c); catMenu = false
                        Core.platform.toast("Added ${picked.size} to “$c”"); onClose()
                    })
                }
            }
        }
        TextButton(enabled = on, onClick = { LibraryBulk.remove(picked); onClose() }) { Text("Remove", color = if (on) Color(0xFFFF8A80) else Muted, maxLines = 1) }
      }
    }
}
