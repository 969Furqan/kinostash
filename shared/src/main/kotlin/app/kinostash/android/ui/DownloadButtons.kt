package app.kinostash.android.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.OfflineDownloads

/** How a download is doing, where its title or a copy of it is shown. */
data class DownloadNow(val id: String, val status: DownloadStatus, val words: String) {
    val busy get() = status.isActive
    /** Without how far it is (unless it's getting there), for a tag. */
    val short get() = if (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.COMPLETED) words else words.substringBefore(" · ")

    companion object {
        fun of(d: DownloadItem?): DownloadNow? = d?.takeIf { !OfflineDownloads.isGone(it) }?.let { DownloadNow(it.id, it.status, DownloadStatusText.brief(it)) }
    }
}

/** This video's download, whichever copy of it. (Another state only when there's something else to say, not with every tick.) */
@Composable
fun rememberDownload(videoId: String): State<DownloadNow?> = OfflineDownloads.store.items.collectDerived(videoId) { DownloadNow.of(OfflineDownloads.of(videoId, it)) }

/** The download of exactly this [copy]. */
@Composable
fun rememberDownload(copy: StreamItem, videoId: String): State<DownloadNow?> =
    OfflineDownloads.store.items.collectDerived(copy.key, videoId) { DownloadNow.of(OfflineDownloads.of(copy, videoId, it)) }

/**
 * Next to Play: downloads the best copy of a video ([label]). Once there's a download of it, says how it's doing, and a tap
 * pauses it, carries on with it, or tries again when it failed.
 */
@Composable
fun DownloadButton(label: String, best: StreamItem, about: DownloadMeta) {
    val now by rememberDownload(about.videoId)
    val d = now
    OutlinedButton(
        onClick = { tapDownload(d) { if (d != null) OfflineDownloads.resume(d.id) else Core.platform.toast(TitleActions.download(best, about)) } },
        enabled = d?.status != DownloadStatus.COMPLETED,
    ) {
        DownloadIcon(d)
        Spacer(Modifier.width(6.dp))
        Text(d?.words ?: label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** In a list of copies: downloads this [copy]; or pauses its download, carries on with it, tries again. */
@Composable
fun DownloadCopyButton(copy: StreamItem, about: DownloadMeta, filled: Boolean) {
    val now by rememberDownload(copy, about.videoId)
    val d = now
    val tap = { tapDownload(d) { Core.platform.toast(TitleActions.download(copy, about)) } }
    val enabled = d?.status != DownloadStatus.COMPLETED
    if (filled) FilledTonalIconButton(tap, enabled = enabled) { DownloadIcon(d, LocalContentColor.current) }
    else IconButton(tap, enabled = enabled) { DownloadIcon(d, if (d != null) Accent else Color.White) }
}

/** Pauses a download that's running or waiting; for any other, [ask]s for it (again). */
fun tapDownload(d: DownloadNow?, ask: () -> Unit) { if (d?.busy == true) OfflineDownloads.pause(d.id) else ask() }

/** What a tap on a download's button does. */
fun downloadAction(d: DownloadNow?, start: String = "Download"): String = when (d?.status) {
    null -> start
    DownloadStatus.COMPLETED -> "Downloaded"
    DownloadStatus.PAUSED -> "Resume download"
    DownloadStatus.FAILED -> "Retry download"
    else -> "Pause download"
}

@Composable
fun DownloadIcon(d: DownloadNow?, tint: Color = Accent, start: String = "Download") = Icon(
    when (d?.status) {
        null, DownloadStatus.PAUSED -> Icons.Outlined.Download
        DownloadStatus.COMPLETED -> Icons.Outlined.DownloadDone
        DownloadStatus.FAILED -> Icons.Outlined.Refresh
        else -> Icons.Outlined.Pause
    },
    downloadAction(d, start), tint = tint,
)
