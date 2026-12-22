package app.kinostash.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.kinostash.android.Core
import app.kinostash.android.data.Connectivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Why Home has nothing to browse, and what its [button] does about it. */
class NoAddons(val head: String, val body: String, val button: String?, val act: () -> Unit)

/**
 * What Home says without an addon to get anything from: the first ones couldn't be had, all were
 * removed, or none has catalogs. Null while the first ones are being installed (or are about to be).
 */
@Composable
fun rememberNoAddons(): NoAddons? {
    val addons by Core.addons.addons.collectAsState()
    val installing by Core.addons.installingFirst.collectAsState()
    val online by Connectivity.online.collectAsState()
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(1_000); started = true }
    if (installing || !started) return null
    val waiting = Core.addons.awaitsFirst
    val (head, body) = StreamsNotice.noAddons(waiting, online, some = addons.isNotEmpty())
    val button = when { addons.isNotEmpty() || (waiting && !online) -> null; waiting -> "Try again"; else -> "Install default addons" }
    return NoAddons(head, body, button) { Core.appScope.launch { runCatching { Core.addons.installFirst(again = !waiting) } } }
}

/** [rememberNoAddons] on the phone and Windows. */
@Composable
fun NoAddonsNotice(modifier: Modifier = Modifier) {
    val none = rememberNoAddons()
    val online by Connectivity.online.collectAsState()
    if (none == null) Box(modifier.fillMaxWidth().height(300.dp)) { Loading() }
    else EmptyState(if (online) Icons.Outlined.Extension else Icons.Outlined.CloudOff, none.head, none.body, modifier, action = none.button?.let { b ->
        { OutlinedButton(onClick = none.act) { Text(b, color = Accent) } }
    })
}
