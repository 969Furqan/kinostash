package app.kinostash.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.data.Connectivity
import app.kinostash.android.downloads.DownloadStatus
import kotlinx.coroutines.flow.drop

/** Runs [action] when the internet comes back while this is showing (not when it was there all along). */
@Composable
fun OnReconnect(action: () -> Unit) {
    val latest by androidx.compose.runtime.rememberUpdatedState(action)
    androidx.compose.runtime.LaunchedEffect(Unit) { Connectivity.online.drop(1).collect { online -> if (online) latest() } }
}

/** Without internet: says so, and points to what still works (your downloads). */
@Composable
fun OfflineBanner(onOpenDownloads: (() -> Unit)?, modifier: Modifier = Modifier) {
    val online by Connectivity.online.collectAsState()
    val items by app.kinostash.android.downloads.OfflineDownloads.store.items.collectAsState()
    val ready = items.count { it.status == DownloadStatus.COMPLETED }
    AnimatedVisibility(!online, modifier, enter = Motion.riseIn(), exit = Motion.riseOut()) {
        Row(
            Modifier.fillMaxWidth().background(Surface2).padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.CloudOff, null, tint = Muted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                if (ready > 0) "You're offline. Your $ready downloaded ${if (ready == 1) "video still plays" else "videos still play"}."
                else "You're offline. Kinostash carries on by itself when the internet is back.",
                fontSize = 13.sp, modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            )
            if (ready > 0 && onOpenDownloads != null) TextButton(onClick = onOpenDownloads) { Text("Downloads", color = Accent, fontWeight = FontWeight.SemiBold, maxLines = 1) }
        }
    }
}
