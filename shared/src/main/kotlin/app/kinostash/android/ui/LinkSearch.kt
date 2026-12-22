package app.kinostash.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Extension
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
import app.kinostash.android.data.Connectivity
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.TitleFinder
import app.kinostash.android.data.TitleLinks
import kotlinx.coroutines.delay

/** A link in a search box: the [title] it's for, or why there's [none]; neither while it's looked up. [addon]: it's for an addon instead. */
class LinkSearch(val title: MetaPreview?, val none: TitleFinder.None?, val addon: String?, val again: () -> Unit) {
    val looking: Boolean get() = title == null && none == null
    /** It goes where the best match of a search goes. */
    val top: TopResult get() = TopResult(title, pending = looking)
}

/**
 * What a link (or an IMDb id) in the search box is for; null when [query] is just words to search
 * for. It's looked up [pauseMs] after the last letter. When all the link tells is a name, [onWords]
 * gets that, to put in the box instead.
 */
@Composable
fun rememberLinkSearch(query: String, pauseMs: Long = 0, onWords: (String) -> Unit): LinkSearch? {
    val clue = remember(query) { TitleLinks.inSearch(query) } ?: return null
    var found by remember(clue) { mutableStateOf(TitleFinder.known(clue)) }
    var attempt by remember(clue) { mutableIntStateOf(0) }
    val words by rememberUpdatedState(onWords)
    LaunchedEffect(clue, attempt) {
        if (found == null) { delay(pauseMs); found = TitleFinder.find(clue) }
        (found as? TitleFinder.Words)?.let { words(it.text) }
    }
    val again: () -> Unit = { found = null; attempt++ }
    OnReconnect { if ((found as? TitleFinder.None)?.why == TitleFinder.Why.NO_ANSWER) again() }
    return LinkSearch((found as? TitleFinder.Title)?.item, found as? TitleFinder.None, clue.addon, again)
}

/** Under the search box, when a link led to no title: why, and what to do. [onDone]: it's been dealt with (an addon added). */
@Composable
fun LinkNotice(link: LinkSearch, onDone: () -> Unit) {
    val none = link.none ?: return
    val online by Connectivity.online.collectAsState()
    val (head, body) = StreamsNotice.noTitle(none, online)
    EmptyState(if (none.why == TitleFinder.Why.NO_ANSWER) Icons.Outlined.CloudOff else if (link.addon != null) Icons.Outlined.Extension else Icons.Outlined.SearchOff, head, body, action = {
        if (link.addon != null) OutlinedButton(onClick = { installFromLink(link.addon); onDone() }) { Text("Add it", color = Accent) }
        else if (none.why == TitleFinder.Why.NO_ANSWER) OutlinedButton(onClick = link.again) { Text("Try again", color = Accent) }
    })
}
