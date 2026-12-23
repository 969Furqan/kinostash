package app.kinostash.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.kinostash.android.Core
import app.kinostash.android.data.Backup
import app.kinostash.android.downloads.OfflineDownloads
import kotlinx.coroutines.launch

/**
 * The first time Kinostash opens on a new device: a few choices that make the first evening go
 * well (anime catalog, subtitle language, Wi‑Fi only), or bring everything over from a backup.
 * Everything here can be changed later in Settings.
 */
object FirstRun {
    const val ANIME_ADDON = "https://anime-kitsu.strem.fun/manifest.json"
    private val prefs by lazy { Core.platform.prefs("welcome") }

    /** New here: never welcomed, and nothing watched or saved yet (someone updating already has history). */
    fun shouldWelcome(): Boolean {
        if (prefs.getBoolean("done", false)) return false
        val fresh = Core.library.items.value.isEmpty() && Core.history.entries.value.isEmpty()
        if (!fresh) done()
        return fresh
    }

    fun done() = prefs.edit().putBoolean("done", true).apply()

    /** The subtitle language to suggest: the device's language when we know it, else English. */
    fun suggestedLanguage(deviceLang: String = java.util.Locale.getDefault().language): String =
        deviceLang.takeIf { l -> LANGUAGES.any { it.first == l && l.isNotEmpty() } } ?: "en"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Welcome(preview: Boolean = false, later: Boolean = false) {
    var show by remember { mutableStateOf(preview || runCatching { FirstRun.shouldWelcome() }.getOrDefault(false)) }
    if (!show || later) return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var anime by remember { mutableStateOf<Boolean?>(null) }
    val suggested = remember { FirstRun.suggestedLanguage() }
    var lang by remember { mutableStateOf(suggested) }
    var sound by remember { mutableStateOf("") }
    var wifi by remember { mutableStateOf(OfflineDownloads.wifiOnly.value) }
    var restore by remember { mutableStateOf<Pair<String, Backup.Summary>?>(null) }

    fun finish() {
        Core.settings.subtitleLanguage = lang
        Core.settings.soundLanguage = sound
        OfflineDownloads.setWifiOnly(wifi)
        if (anime == true) scope.launch { runCatching { Core.addons.install(FirstRun.ANIME_ADDON) } }
        FirstRun.done()
        show = false
    }

    val page: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize().background(Bg), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Welcome to Kinostash", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 34.sp)
                    Text(
                        "Movies, shows and anime from your addons, streamed or downloaded. A few quick choices; you can change them any time in Settings.",
                        color = Muted, fontSize = 14.sp, lineHeight = 20.sp,
                    )
                }
                Choice("Pick a look", "Colours for the whole app. Tap one to see it.") { ThemePresetPicker() }
                Choice("Do you watch anime?", "Adds an anime catalog with seasons, episodes and Japanese titles.") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("Yes", anime == true) { anime = true }
                        Chip("Not really", anime == false) { anime = false }
                    }
                }
                Choice("Sound", "What films and shows should be in, when there's a copy with it.") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        (listOf("", suggested, "en").distinct()).forEach { code -> Chip(SOUND_LANGUAGES.first { it.first == code }.second, sound == code) { sound = code } }
                    }
                }
                Choice("Subtitles", "Turned on in this language when a video has them.") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val options = (listOf(suggested, "en") + listOf("") ).distinct()
                        options.forEach { code -> Chip(LANGUAGES.firstOrNull { it.first == code }?.second ?: code, lang == code) { lang = code } }
                    }
                    Text("More languages in Settings → Subtitles.", color = Muted, fontSize = 12.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Download on Wi‑Fi only", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("Saves your mobile data; downloads continue when you're back on Wi‑Fi.", color = Muted, fontSize = 13.sp)
                    }
                    Switch(wifi, { wifi = it }, colors = SwitchDefaults.colors(checkedTrackColor = Accent))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { finish() }, modifier = Modifier.fillMaxWidth().height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1C1300)),
                    ) { Text("Start watching", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = {
                        Core.platform.importFile(Backup.MIME) { text ->
                            val sum = text?.let(Backup::summary)
                            if (text != null && sum == null) Core.platform.toast("That file isn't a Kinostash backup", long = true)
                            if (text != null && sum != null) restore = text to sum
                        }
                    }) { Text("Moving from another device? Restore a backup", color = Accent, fontSize = 13.sp) }
                    Text("Have a Stremio account? Sign in later in Settings → Stremio account to bring your addons and library.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
    if (preview) page()
    else Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) { page() }
    restore?.let { (text, sum) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { restore = null },
            title = { Text("Restore this backup?") },
            text = { Text("${sum.libraryItems} in your library · ${sum.historyItems} watched · ${sum.settings} settings" + (if (sum.from.isNotBlank()) "\nFrom ${sum.from}" else "") + "\n\nKinostash restarts to finish.") },
            confirmButton = {
                TextButton(onClick = {
                    restore = null
                    FirstRun.done()
                    if (Backup.restore(Core.platform, text)) Core.platform.restartApp() else Core.platform.toast("Couldn't restore that backup", long = true)
                }) { Text("Restore", color = Accent) }
            },
            dismissButton = { TextButton(onClick = { restore = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Choice(title: String, hint: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(hint, color = Muted, fontSize = 13.sp)
        }
        content()
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected, onClick, { Text(label, fontSize = 14.sp) }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim, selectedLabelColor = Color.White))
}
