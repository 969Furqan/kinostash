@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kinostash.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.Video
import kotlinx.coroutines.launch

/** Where a film or an episode can be watched when it isn't here: the pages and apps addons know of, and YouTube. */
object Elsewhere {
    private val CHINESE = setOf("China", "CN", "Hong Kong", "HK", "Taiwan", "TW")
    private val EASTERN = CHINESE + setOf("Japan", "JP", "South Korea", "Korea", "KR", "Thailand", "TH")

    /** Its publishers put a good many of them on YouTube themselves, the first episodes above all. */
    fun isChinese(meta: MetaDetail) = meta.countries.any { it in CHINESE }

    /** What to look for on YouTube: "Oriental Martial Academy EP01", as those who put shows there write it. */
    fun words(meta: MetaDetail, video: Video?): String {
        val e = video?.episode ?: return listOfNotNull(meta.name, meta.releaseInfo?.trim()?.take(4)?.takeIf { y -> y.length == 4 && y.all { it.isDigit() } }).joinToString(" ")
        val s = video.season ?: 1
        val two = { n: Int -> n.toString().padStart(2, '0') }
        return if (meta.countries.none { it in EASTERN }) "${meta.name} S${two(s)}E${two(e)}" else meta.name + (if (s > 1) " Season $s" else "") + " EP${two(e)}"
    }

    fun lookOnYouTube(meta: MetaDetail, video: Video?) = Core.platform.openUrl("https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(words(meta, video), "UTF-8"))

    /** Goes to where [s] leads. (Stremio's own links mean a page here.) */
    fun open(s: StreamItem) { val page = s.page ?: return; if (page.startsWith("stremio:", ignoreCase = true)) Incoming.open(page) else Core.platform.openElsewhere(page, s.tvPage) }

    /** What the addon says about it, in a line: "Subscription", "Rent, Buy". */
    fun about(s: StreamItem): String = (listOf(s.description.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it != s.name }.joinToString(" · ")) + s.addonName).filter { it.isNotEmpty() }.joinToString("  ·  ")
}

/** One place where it can be watched, as a row of the phone's and Windows' lists. */
@Composable
fun ElsewhereRow(s: StreamItem, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface1).clickable { Elsewhere.open(s) }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.name.ifBlank { s.addonName }, color = androidx.compose.material3.MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Elsewhere.about(s), fontSize = 12.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Opens elsewhere", Modifier.padding(start = 12.dp).size(18.dp), tint = Muted)
    }
}

/** Above those rows. */
@Composable
fun ElsewhereHeading(modifier: Modifier = Modifier) = Text("Watch it elsewhere", modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp), color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)

/** Under what an empty list says: what can be done about it. [middle]: in the middle of the page. */
@Composable
fun NoCopiesActions(copies: Copies, meta: MetaDetail?, video: Video?, videoId: String, middle: Boolean = false) {
    var adding by remember(videoId) { mutableStateOf(false) }
    val waiting by Core.waiting.entries.collectAsState()
    Column(horizontalAlignment = if (middle) Alignment.CenterHorizontally else Alignment.Start, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, if (middle) Alignment.CenterHorizontally else Alignment.Start), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            @Composable fun button(name: String, does: () -> Unit) = OutlinedButton(onClick = does) { Text(name, color = Accent, maxLines = 1) }
            button("Try again", copies.again)
            if (meta != null) { button("Look on YouTube") { Elsewhere.lookOnYouTube(meta, video) }; button("Add a link") { adding = true } }
            if (meta != null) { if (waiting.any { it.videoId == videoId }) button("You'll be told · Stop") { Core.waiting.remove(videoId) } else button("Tell me when it's there") { TellMe.wait(meta, video) } }
        }
        if (meta != null && Elsewhere.isChinese(meta)) Text(
            "Publishers of Chinese shows put many episodes on YouTube themselves, free and with subtitles.", color = Muted, fontSize = 12.sp, textAlign = if (middle) TextAlign.Center else TextAlign.Start,
        )
    }
    if (adding && meta != null) AddLinkDialog(meta, videoId, onAdded = copies.again) { adding = false }
}

/** What you want to be told about once it can be watched ([app.kinostash.android.data.WaitingList]): a press opens its page. Nothing when there's none. */
@Composable
fun WaitingFor(modifier: Modifier = Modifier, onOpen: (type: String, id: String) -> Unit) {
    val all by Core.waiting.entries.collectAsState()
    if (all.isEmpty()) return
    Column(modifier) {
        Text("You'll be told when it's there", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
        for (e in all.asReversed()) Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(Surface1).clickable { onOpen(e.type, e.metaId) }.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(e.name, color = androidx.compose.material3.MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                e.label?.let { Text(it, fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            IconButton(onClick = { Core.waiting.remove(e.videoId) }) { Icon(Icons.Outlined.Close, "No longer wait for ${e.name}", Modifier.size(18.dp), tint = Muted) }
        }
    }
}

/** A copy of your own for this very film or episode. */
@Composable
private fun AddLinkDialog(meta: MetaDetail, videoId: String, onAdded: () -> Unit, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun add() {
        busy = true; wrong = null
        scope.launch {
            when (val f = TitleFinder.add(text, MetaPreview(meta.id, meta.type, meta.name, meta.poster, meta.releaseInfo), videoId)) {
                is TitleFinder.Title -> {
                    val other = f.videoId?.takeIf { it != videoId }?.let { id -> meta.videos.firstOrNull { it.id == id } }
                    Core.platform.toast(if (other == null) "Added. Play takes this copy." else "That's ${TitleActions.label(other).substringBefore(" · ")}: it's in the list there")
                    onAdded(); onClose()
                }
                is TitleFinder.None -> { wrong = StreamsNotice.noTitle(f).let { (head, body) -> "$head. $body" }; busy = false }
                is TitleFinder.Words -> busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = onClose, containerColor = Surface1,
        title = { Text("Add a link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("A magnet link, or the address of a video. It's put with this ${if (meta.type == "movie") "film" else "episode"}, or with those its files say they are.", color = Muted, fontSize = 13.sp)
                OutlinedTextField(text, { text = it; wrong = null }, Modifier.fillMaxWidth(), placeholder = { Text("magnet:?xt=…", color = Muted) }, singleLine = true, enabled = !busy, keyboardOptions = lastField(androidx.compose.ui.text.input.KeyboardType.Uri), keyboardActions = submit(text.isNotBlank(), ::add))
                if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Surface2); AskingNote() }
                wrong?.let { Text(it, color = Accent, fontSize = 13.sp) }
            }
        },
        confirmButton = { TextButton(onClick = ::add, enabled = !busy && text.isNotBlank()) { Text("Add", color = if (busy || text.isBlank()) Muted else Accent, maxLines = 1) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel", color = Muted, maxLines = 1) } },
    )
}
