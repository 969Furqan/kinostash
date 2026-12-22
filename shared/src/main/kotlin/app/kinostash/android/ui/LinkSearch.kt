package app.kinostash.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.OwnLinks
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.TitleLinks
import kotlinx.coroutines.delay

/**
 * A link in a search box: the [title] it's for (and which episode, [videoId]), only its [name]
 * (search for that with [go]), or why there's [none]; nothing yet while it's looked up. [addon]:
 * it's for an addon instead.
 */
class LinkSearch(val found: TitleFinder.Title?, val name: String?, val none: TitleFinder.None?, val addon: String?, val again: () -> Unit, val go: () -> Unit) {
    val title: MetaPreview? get() = found?.item
    val videoId: String? get() = found?.videoId
    val looking: Boolean get() = title == null && name == null && none == null
    /** It goes where the best match of a search goes. */
    val top: TopResult get() = TopResult(title, pending = looking)
}

/**
 * What a link (or an IMDb id) in the search box is for; null when [query] is just words to search
 * for. It's looked up [pauseMs] after the last letter (0: it's asked for as it is). When all the
 * link tells is a name, [onWords] gets that, to put in the box instead: at once if the link was
 * pasted. One typed letter by letter may not be all there yet, so there it waits for
 * [LinkSearch.go] (the Search key).
 */
@Composable
fun rememberLinkSearch(query: String, pauseMs: Long = 0, onWords: (String) -> Unit): LinkSearch? {
    val before = remember { arrayOf("") }
    val typed = remember(query) { (pauseMs > 0 && isTyping(before[0], query)).also { before[0] = query } }
    val clue = remember(query) { TitleLinks.inSearch(query) } ?: return null
    var found by remember(clue) { mutableStateOf(TitleFinder.known(clue)) }
    var attempt by remember(clue) { mutableIntStateOf(0) }
    var all by remember(clue) { mutableStateOf(!typed) }
    val words by rememberUpdatedState(onWords)
    LaunchedEffect(clue, attempt) { if (found == null) { delay(pauseMs); found = TitleFinder.find(clue) } }
    val name = (found as? TitleFinder.Words)?.text
    LaunchedEffect(clue, name, all) { if (name != null && all) words(name) }
    val again: () -> Unit = { found = null; attempt++ }
    OnReconnect { if ((found as? TitleFinder.None)?.passing == true) again() }
    return LinkSearch(found as? TitleFinder.Title, name.takeIf { !all }, found as? TitleFinder.None, clue.addon, again, go = { all = true })
}

/** Whether [now] is [before] with a letter or two typed or deleted, rather than pasted. */
internal fun isTyping(before: String, now: String): Boolean {
    val start = before.commonPrefixWith(now).length
    val end = before.drop(start).commonSuffixWith(now.drop(start)).length
    return maxOf(before.length, now.length) - start - end <= 2
}

/** The title a link led to opens. If the link was a copy of it, that's the one Play takes (also if it was opened before, and others since): say so, as it isn't seen on the page itself. */
fun openOwn(found: TitleFinder.Title?) {
    TitleFinder.keep(found?.link ?: return)
    if (OwnLinks.isOwn(found.item.id)) return
    Core.platform.toast(if (TitleActions.downloaded(found.videoId ?: found.item.id) != null) "You have this downloaded. Your link is among the streams." else "Play uses the copy from your link")
}

/** While what's in a torrent is being asked for: why that takes a while. */
@Composable
fun AskingNote(modifier: Modifier = Modifier) {
    val asking by TitleFinder.asking.collectAsState()
    if (asking) Text("Asking others who have this torrent what's in it. That can take a minute.", modifier, color = Muted, fontSize = 13.sp)
}

/** Under the search box, when a link didn't lead to its title: why, and what to do. [onDone]: it's been dealt with (an addon added). */
@Composable
fun LinkNotice(link: LinkSearch, onDone: () -> Unit) {
    if (link.name != null) EmptyState(Icons.Outlined.Search, "“${link.name}”", "That's what this link says the title is called.", action = {
        OutlinedButton(onClick = link.go) { Text("Search for it", color = Accent) }
    })
    val none = link.none ?: return
    val online by Connectivity.online.collectAsState()
    val (head, body) = StreamsNotice.noTitle(none, online)
    EmptyState(if (none.passing) Icons.Outlined.CloudOff else if (link.addon != null) Icons.Outlined.Extension else Icons.Outlined.SearchOff, head, body, action = {
        if (link.addon != null) OutlinedButton(onClick = { installFromLink(link.addon); onDone() }) { Text("Add it", color = Accent) }
        else if (none.passing) OutlinedButton(onClick = link.again) { Text("Try again", color = Accent) }
    })
}
