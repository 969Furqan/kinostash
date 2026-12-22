package app.kinostash.android.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.AddonClient
import app.kinostash.android.update.UPDATE_REPO

/**
 * After an update, once: what changed in this version (its release notes from GitHub). Nothing is
 * shown on a fresh install, offline, or when the notes can't be fetched.
 */
@Composable
fun WhatsNew(later: Boolean = false) {
    var notes by remember { mutableStateOf<String?>(null) }
    val version = Core.platform.appVersion
    LaunchedEffect(version) {
        val prefs = Core.platform.prefs("whats_new")
        val last = prefs.getString("seen", null)
        prefs.edit().putString("seen", version).apply()
        if (last == null || last == version) return@LaunchedEffect // first run, or nothing new
        notes = runCatching {
            AddonClient.getJson("https://api.github.com/repos/$UPDATE_REPO/releases/tags/v$version").optString("body")
        }.getOrNull()?.let(ReleaseNotes::clean)?.takeIf { it.isNotBlank() }
    }
    val n = notes ?: return
    if (later) return
    AlertDialog(
        onDismissRequest = { notes = null },
        title = { Text("What's new in $version") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { ReleaseNotes.Body(n) } },
        confirmButton = { TextButton(onClick = { notes = null }) { Text("Nice", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        // One quiet, optional link, only here after an update.
        dismissButton = if (Support.enabled) ({
            TextButton(onClick = { Core.platform.openUrl(Support.PATREON_URL) }) { Text("Support Kinostash", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }) else null,
    )
}

object ReleaseNotes {
    /** Release notes as plain text: no footer, no headings, list markers as bullets. */
    fun clean(md: String): String {
        val out = ArrayList<String>()
        for (raw in md.substringBefore("\n---").lines()) {
            if (raw.trimStart().startsWith("#")) continue
            when {
                raw.isBlank() -> if (out.lastOrNull()?.isNotEmpty() == true) out += ""
                Regex("""^\s*[-*] """).containsMatchIn(raw) -> out += raw.replaceFirst(Regex("""^\s*[-*] """), "• ")
                // A wrapped line of the item above: joined back into one paragraph.
                raw.startsWith("  ") && out.lastOrNull()?.isNotEmpty() == true -> out[out.lastIndex] = out.last() + " " + raw.trim()
                else -> out += raw.trim()
            }
        }
        return out.joinToString("\n").trim()
    }

    /** **bold** parts drawn bold, the rest as plain text. */
    @Composable
    fun Body(text: String) {
        Text(
            buildAnnotatedString {
                text.split("**").forEachIndexed { i, part ->
                    if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part) } else append(part)
                }
            },
            fontSize = 14.sp,
        )
    }
}
