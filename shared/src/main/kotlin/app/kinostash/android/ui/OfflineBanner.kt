package app.kinostash.android.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Shown while there's no internet: says so (catalogs and streams can't load) and, when there are
 * downloads ready, offers them, since those play without a connection.
 */
@Composable
fun OfflineBanner(onOpenDownloads: () -> Unit, modifier: Modifier = Modifier) {
    var offline by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            offline = withContext(Dispatchers.IO) { runCatching { !Core.platform.isOnline() }.getOrDefault(false) }
            delay(if (offline) 3_000 else 10_000)
        }
    }
    val ready by OfflineDownloads.store.items.collectDerived { all -> all.count { it.status == DownloadStatus.COMPLETED } }
    AnimatedVisibility(offline, modifier, enter = expandVertically(), exit = shrinkVertically()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF2A2116)).padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.CloudOff, null, tint = Accent, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("You're offline", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (ready > 0) "$ready download${if (ready == 1) "" else "s"} ready to watch" else "Catalogs and streams need a connection",
                    fontSize = 12.sp, color = Muted,
                )
            }
            if (ready > 0) TextButton(modifier = Modifier.capWidth(), onClick = onOpenDownloads) { Text("Downloads", color = Accent, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
