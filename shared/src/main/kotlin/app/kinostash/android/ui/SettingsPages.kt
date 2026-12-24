package app.kinostash.android.ui

import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.outlined.Check
import app.kinostash.android.Core
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.data.PlayerChoice
import app.kinostash.android.downloads.OfflineDownloads

@Composable
internal fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, onChange: (Float) -> Unit, onDone: () -> Unit = {}) {
    Text(label, fontSize = 14.sp)
    Slider(
        value = value, onValueChange = onChange, onValueChangeFinished = onDone, valueRange = range, steps = steps,
        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
    )
}

@Composable
internal fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Accent))
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 14.sp)
    }
}

/** A short set of choices as one row of chips (wraps when narrow), instead of a tall radio list. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChoiceChips(options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (v, label) ->
            val on = v == selected
            androidx.compose.material3.FilterChip(
                selected = on, onClick = { onPick(v) },
                label = { Text(label, fontSize = 14.sp, maxLines = 1) },
                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
            )
        }
    }
}

@Composable
fun GeneralSettings() {
    val s = Core.settings
    var start by remember { mutableStateOf(s.startPage) }
    var quality by remember { mutableStateOf(s.quality) }
    var sound by remember { mutableStateOf(s.soundLanguage) }
    AppearanceSection()
    Section("Open the app on") {
        ChoiceChips(listOf("home" to "Home", "library" to "Library", "downloads" to "Downloads"), start) { start = it; s.startPage = it }
        Text("Takes effect the next time the app starts.", color = Muted, fontSize = 12.sp)
        Core.platform.goingOnWords?.let { (title, what) ->
            var on by remember { mutableStateOf(app.kinostash.android.data.GoingOn.on) }
            Spacer(Modifier.height(8.dp))
            ToggleRow(title, what, on) { on = it; app.kinostash.android.data.GoingOn.on = it }
        }
    }
    Section("Preferred quality") {
        Text(
            "Used by \"Play best\", \"Download best\" and season downloads. If it isn't available, the next lower quality " +
                "is used (then higher), and among those the source with the most seeders, for the fastest start and downloads.",
            color = Muted, fontSize = 12.sp,
        )
        ChoiceChips(app.kinostash.android.data.QualityPref.entries.map { it to it.label }, quality) { quality = it; s.quality = it }
    }
    MobileDataSection()
    Section("Sound") {
        Text(
            "What films and shows should be in. Play, downloads and the next episode take copies with this sound, and the player " +
                "chooses it when a file has several. What you choose while watching a show stays that way for that show.",
            color = Muted, fontSize = 12.sp,
        )
        ChoiceChips(SOUND_LANGUAGES, sound) { sound = it; s.soundLanguage = it }
    }
    ClearDataSection()
}

/** Accent colour and background shade; the app recolours as you pick. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection() {
    Section("Appearance") {
        Text("Themes", fontSize = 14.sp)
        Text("A matching colour and background in one tap; or pick each yourself below.", color = Muted, fontSize = 12.sp)
        ThemePresetPicker(Modifier.padding(top = 8.dp, bottom = 14.dp))
        Text("Accent colour", fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AccentColor.entries.forEach { a ->
                val selected = Appearance.accent == a
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { Appearance.accent = a }.padding(2.dp)) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(a.color)
                            .then(if (selected) Modifier.border(3.dp, androidx.compose.ui.graphics.Color.White, androidx.compose.foundation.shape.CircleShape) else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) androidx.compose.material3.Icon(
                            androidx.compose.material.icons.Icons.Outlined.Check, "Selected",
                            tint = androidx.compose.ui.graphics.lerp(a.color, androidx.compose.ui.graphics.Color.Black, 0.8f),
                        )
                    }
                    Text(a.label, fontSize = 11.sp, color = if (selected) androidx.compose.ui.graphics.Color.White else Muted, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("Text size", fontSize = 14.sp)
        Spacer(Modifier.height(6.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextSize.entries.forEach { t ->
                androidx.compose.material3.FilterChip(
                    Appearance.textSize == t, { Appearance.textSize = t },
                    { Text(t.label, fontSize = (13 * t.scale).sp) },
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        ToggleRow(
            "Bolder text",
            "Ordinary text a little heavier, easier to read on small or dim screens.",
            Appearance.boldText,
        ) { Appearance.boldText = it }
        ToggleRow(
            "High contrast",
            "Brighter grey text and more distinct cards. Easier to read from the sofa or in bright light.",
            Appearance.highContrast,
        ) { Appearance.highContrast = it }
        ToggleRow(
            "Colour from the artwork",
            "Each title's page takes its colour from its poster: buttons, links and the glow behind it.",
            Appearance.titleTint,
        ) { Appearance.titleTint = it }
        ToggleRow(
            "Reduce motion",
            "Pages change with a quick fade instead of sliding and zooming.",
            Appearance.reduceMotion,
        ) { Appearance.reduceMotion = it }
        Spacer(Modifier.height(14.dp))
        Text("Background", fontSize = 14.sp)
        // A little picture of each: the page colour with a card and a button on it, in your accent.
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BackgroundStyle.entries.forEach { b ->
                val selected = Appearance.background == b
                Column(
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable { Appearance.background = b }.padding(2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.size(92.dp, 64.dp).clip(RoundedCornerShape(10.dp)).background(b.bg)
                            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else b.surface2, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                    ) {
                        Column(Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)).background(b.surface1).padding(6.dp)) {
                            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(0.7f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(b.muted.copy(alpha = 0.7f)))
                            Spacer(Modifier.height(5.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.foundation.layout.Box(Modifier.size(22.dp, 9.dp).clip(RoundedCornerShape(5.dp)).background(Accent))
                                Spacer(Modifier.width(4.dp))
                                androidx.compose.foundation.layout.Box(Modifier.size(16.dp, 9.dp).clip(RoundedCornerShape(5.dp)).background(b.surface2))
                            }
                        }
                        if (selected) androidx.compose.material3.Icon(
                            androidx.compose.material.icons.Icons.Outlined.Check, "Selected", tint = Accent,
                            modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp).size(16.dp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(b.label, fontSize = 13.sp, color = if (selected) androidx.compose.ui.graphics.Color.White else Muted)
                }
            }
        }
        Text(Appearance.background.description, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Recent searches and cached pictures/subtitles: each can be cleared on its own. */
@Composable
private fun ClearDataSection() {
    val searches by Core.searches.items.collectAsState()
    val ctx = coil3.compose.LocalPlatformContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var cached by remember { mutableStateOf<Long?>(null) }
    var tick by remember { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(tick) {
        cached = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Images.cachedBytes(Core.platform.cacheDir) }.getOrNull() }
    }
    Section("Clear data") {
        Text("Your library, watch history and downloads are never touched here.", color = Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Recent searches", fontSize = 14.sp)
                Text(if (searches.isEmpty()) "None saved" else "${searches.size} saved", color = Muted, fontSize = 12.sp)
            }
            androidx.compose.material3.TextButton(modifier = Modifier.capWidth(), enabled = searches.isNotEmpty(), onClick = { Core.searches.clear(); Core.platform.toast("Recent searches cleared") }) { Text("Clear") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Cached pictures and subtitles", fontSize = 14.sp)
                Text(cached?.let { app.kinostash.android.downloads.formatBytes(it) } ?: "…", color = Muted, fontSize = 12.sp)
            }
            androidx.compose.material3.TextButton(modifier = Modifier.capWidth(), enabled = (cached ?: 0) > 0, onClick = {
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { Images.clearCache(ctx, Core.platform.cacheDir) }
                    Core.platform.toast("Cache cleared")
                    tick++
                }
            }) { Text("Clear") }
        }
        var shows by remember { mutableStateOf(app.kinostash.android.player.TrackMemory.shows().size) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Per-show player choices", fontSize = 14.sp)
                Text(
                    (if (shows > 0) "$shows ${if (shows == 1) "show" else "shows"} · " else "") + "audio language, subtitles, speed and picture fit",
                    color = Muted, fontSize = 12.sp,
                )
            }
            androidx.compose.material3.TextButton(modifier = Modifier.capWidth(), onClick = {
                app.kinostash.android.player.TrackMemory.forgetAll(); shows = 0
                Core.platform.toast("Per-show choices forgotten")
            }) { Text("Forget") }
        }
    }
}

@Composable
fun PlayerSettings() {
    val s = Core.settings
    var player by remember { mutableStateOf(s.player) }
    var step by remember { mutableFloatStateOf(s.seekStepSec.toFloat()) }
    var max by remember { mutableFloatStateOf(s.seekMaxSec.toFloat()) }
    var bright by remember { mutableStateOf(s.swipeBrightness) }
    var vol by remember { mutableStateOf(s.swipeVolume) }
    var seekSwipe by remember { mutableStateOf(s.swipeSeek) }
    var resume by remember { mutableStateOf(s.autoResume) }

    Section("Play with") {
        Text("Streams and downloads open in this player. Kinostash's own player starts fastest and has subtitles, source switching and watch parties.", color = Muted, fontSize = 12.sp)
        ChoiceRow("Kinostash player (recommended)", player == PlayerChoice.BUILT_IN) { player = PlayerChoice.BUILT_IN; s.player = PlayerChoice.BUILT_IN }
        Text("Other players", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        PlayerChoice.entries.filter { it != PlayerChoice.BUILT_IN }.forEach { c -> ChoiceRow(c.label, player == c) { player = c; s.player = c } }
    }
    Section("When a copy won't play") {
        var autoSwitch by remember { mutableStateOf(s.autoSwitchSource) }
        ToggleRow("Switch copies automatically", "If a copy fails, won't start, gets stuck or keeps buffering, play the next best one from the same moment.", autoSwitch) { autoSwitch = it; s.autoSwitchSource = it }
    }
    Section("Skip intro") {
        var autoSkip by remember { mutableStateOf(s.autoSkipIntro) }
        Text(
            "A Skip intro / Skip credits button appears during openings and endings: anime times come from the AniSkip community, " +
                "and for any other show Kinostash remembers where you skip the opening yourself and offers it on the next episodes.",
            color = Muted, fontSize = 12.sp,
        )
        ToggleRow("Skip intros automatically", "Jump past the opening without asking; an Undo shows for a few seconds.", autoSkip) { autoSkip = it; s.autoSkipIntro = it }
    }
    Section("Double-tap to seek") {
        Text("Double-tap the left or right side to skip. Keep tapping to skip further.", color = Muted, fontSize = 12.sp)
        LabeledSlider("Skip per tap: ${step.toInt()} s", step, 5f..60f, steps = 10, onChange = {
            step = it; s.seekStepSec = it.toInt()
            if (max < it) { max = it; s.seekMaxSec = it.toInt() }
        })
        LabeledSlider("Maximum per gesture: ${max.toInt()} s", max, step..300f, onChange = { max = it; s.seekMaxSec = it.toInt() })
    }
    Section("Gestures") {
        Text("Turn these off if you swipe by accident. Brightness and volume can still be changed with your phone's buttons and quick settings.", color = Muted, fontSize = 12.sp)
        ToggleRow("Swipe on the left for brightness", "Slide up or down on the left half of the screen.", bright) { bright = it; s.swipeBrightness = it }
        ToggleRow("Swipe on the right for volume", "Slide up or down on the right half of the screen.", vol) { vol = it; s.swipeVolume = it }
        ToggleRow("Swipe sideways to seek", "Slide left or right anywhere to scrub back or forward; release to jump.", seekSwipe) { seekSwipe = it; s.swipeSeek = it }
    }
    Section("Resume") {
        ToggleRow("Continue where I left off", "Start each episode or movie from its saved position.", resume) { resume = it; s.autoResume = it }
    }
}

internal val LANGUAGES = listOf(
    "" to "Off by default", "en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian",
    "pt" to "Portuguese", "ru" to "Russian", "ar" to "Arabic", "hi" to "Hindi", "ur" to "Urdu", "tr" to "Turkish",
    "nl" to "Dutch", "pl" to "Polish", "sv" to "Swedish", "ja" to "Japanese", "ko" to "Korean", "zh" to "Chinese",
    "id" to "Indonesian", "fa" to "Persian", "bn" to "Bengali",
)
internal val SOUND_LANGUAGES = listOf("" to "Original") + LANGUAGES.filter { it.first.isNotEmpty() }
internal val TEXT_COLORS = listOf(0xFFFFFFFF, 0xFFFFEB3B, 0xFFFFB547, 0xFF8FC7FF, 0xFF7CFC9A, 0xFFFF8A80, 0xFF000000).map { it.toInt() }
internal val BG_COLORS: List<Int> = listOf(0x00000000L, 0x66000000L, 0xAA000000L, 0xFF000000L, 0x99FFFFFFL).map { it.toInt() }

@Composable
internal fun Swatches(colors: List<Int>, selected: Int, onPick: (Int) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        colors.forEach { c ->
            Box(
                Modifier.size(36.dp).clip(CircleShape)
                    .background(if (c ushr 24 == 0) Color.Transparent else Color(c))
                    .border(if (c == selected) 3.dp else 1.dp, if (c == selected) Accent else Muted, CircleShape)
                    .clickable { onPick(c) },
                contentAlignment = Alignment.Center,
            ) { if (c ushr 24 == 0) Text("∅", color = Muted) }
        }
    }
}

internal const val OWN_LOOK = "Anime subtitles as they were made"

@Composable
fun SubtitleSettings() {
    val s = Core.settings
    var lang by remember { mutableStateOf(s.subtitleLanguage) }
    var size by remember { mutableFloatStateOf(s.subtitleSizePercent.toFloat()) }
    var color by remember { mutableIntStateOf(s.subtitleTextColor) }
    var bg by remember { mutableIntStateOf(s.subtitleBackgroundColor) }
    var outline by remember { mutableStateOf(s.subtitleOutline) }
    var pos by remember { mutableFloatStateOf(s.subtitlePositionPercent.toFloat()) }
    var offX by remember { mutableFloatStateOf(s.subtitleOffsetXPercent.toFloat()) }
    var width by remember { mutableFloatStateOf(s.subtitleWidthPercent.toFloat()) }
    var delay by remember { mutableFloatStateOf(s.subtitleDelayMs.toFloat()) }

    // Live preview
    Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF2A3140)), contentAlignment = Alignment.BottomCenter) {
        Text(
            "This is how subtitles will look",
            color = Color(color), fontSize = (16 * size / 100).sp, fontWeight = FontWeight.Medium,
            style = if (outline) TextStyle(shadow = Shadow(Color.Black, blurRadius = 4f)) else TextStyle.Default,
            modifier = Modifier.padding(bottom = (pos * 1.2f).dp)
                .graphicsLayer { scaleX = width / 100f; translationX = offX / 100f * 300f }.background(Color(bg)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
    Section("Default language") {
        Text("Subtitles in this language are turned on automatically when available.", color = Muted, fontSize = 12.sp)
        // Every language in view, wrapping over a few lines (a sideways list hid most of them).
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LANGUAGES.forEach { (code, name) ->
                FilterChip(lang == code, { lang = code; s.subtitleLanguage = code }, { Text(name) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
            }
        }
    }
    Section("Style") {
        LabeledSlider("Size: ${size.toInt()}%", size, 50f..250f, onChange = { size = it; s.subtitleSizePercent = it.toInt() })
        Text("Text colour", fontSize = 14.sp)
        Swatches(TEXT_COLORS, color) { color = it; s.subtitleTextColor = it }
        Text("Background", fontSize = 14.sp)
        Swatches(BG_COLORS, bg) { bg = it; s.subtitleBackgroundColor = it }
        ToggleRow("Outline", "A dark edge around the letters for readability.", outline) { outline = it; s.subtitleOutline = it }
        LabeledSlider("Position: ${pos.toInt()}% from the bottom", pos, 0f..40f, onChange = { pos = it; s.subtitlePositionPercent = it.toInt() })
        LabeledSlider("Horizontal position: ${"%+d".format(offX.toInt())}%", offX, -40f..40f, onChange = { offX = it; s.subtitleOffsetXPercent = it.toInt() })
        LabeledSlider("Text width: ${width.toInt()}% (− squeeze, + stretch)", width, 50f..150f, onChange = { width = it; s.subtitleWidthPercent = it.toInt() })
        if (Core.platform.canShowPlain()) {
            var own by remember { mutableStateOf(s.subtitleOwnLook) }
            ToggleRow(OWN_LOOK, "Their fonts, colours and signs where they belong. Off: in the style above, like all others.", own) { own = it; s.subtitleOwnLook = it }
        }
        Text("You can also change all of this while watching (CC button → Style).", color = Muted, fontSize = 12.sp)
    }
    Section("Timing") {
        LabeledSlider(
            "Default delay: ${"%+.1f".format(delay / 1000)} s (− earlier, + later)", delay, -5000f..5000f, steps = 39,
            onChange = { delay = (it / 250).toInt() * 250f; s.subtitleDelayMs = delay.toInt() },
        )
        Text("You can also shift subtitles while watching (CC button).", color = Muted, fontSize = 12.sp)
    }
}

@Composable
fun DownloadSettings() {
    val wifi by OfflineDownloads.wifiOnly.collectAsState()
    Section("Network") {
        ToggleRow("Download on Wi‑Fi only", "Downloads pause on mobile data and continue on Wi‑Fi.", wifi) { OfflineDownloads.setWifiOnly(it) }
        if (Core.platform.hasBattery()) {
            var charging by remember { mutableStateOf(Core.settings.downloadWhileCharging) }
            ToggleRow("Only while charging", "Downloads wait until the device is plugged in, to save battery on long queues.", charging) {
                charging = it; Core.settings.downloadWhileCharging = it; OfflineDownloads.kick()
            }
        }
        DownloadHoursRow()
    }
    ConcurrentSection()
    SizeLimitSection()
    SmartDownloadsSection()
    SpeedLimitSection()
    AutoDeleteSection()
    DownloadPlaceSection()
}

@Composable
private fun ConcurrentSection() {
    val n by OfflineDownloads.maxActive.collectAsState()
    Section("Downloads at once") {
        Text(
            "More at once finishes a long queue sooner on a fast connection; fewer gets each one ready to watch sooner.",
            color = Muted, fontSize = 12.sp,
        )
        ChoiceChips(OfflineDownloads.CONCURRENT_CHOICES.map { it to "$it" }, n) { OfflineDownloads.setMaxActive(it) }
    }
}

@Composable
private fun SpeedLimitSection() {
    val sl = app.kinostash.android.downloads.SpeedLimit
    var limit by remember { mutableStateOf(sl.bytesPerSec) }
    Section("Download speed") {
        Text(
            "Cap how fast downloads go, all together, to leave room for someone watching or working on the same connection.",
            color = Muted, fontSize = 12.sp,
        )
        ChoiceChips(sl.CHOICES.map { it to sl.label(it) }, limit) { limit = it; sl.bytesPerSec = it }
    }
}

@Composable
private fun SizeLimitSection() {
    var gb by remember { mutableStateOf(Core.settings.downloadMaxGb) }
    Section("Largest file to download") {
        Text(
            "When you tap Download (or a season, or Smart downloads pick the next episode), the best copy under this size is " +
                "chosen, so one film doesn't fill your storage. Choosing a stream yourself ignores it.",
            color = Muted, fontSize = 12.sp,
        )
        ChoiceChips(listOf(0 to "No limit", 2 to "2 GB", 5 to "5 GB", 10 to "10 GB", 20 to "20 GB"), gb) { gb = it; Core.settings.downloadMaxGb = it }
    }
}

@Composable
private fun SmartDownloadsSection() {
    val smart = app.kinostash.android.downloads.SmartDownloads
    var ahead by remember { mutableStateOf(smart.ahead) }
    val shows by smart.followed.shows.collectAsState()
    Section("Smart downloads") {
        Text(
            "When you finish watching a downloaded episode, the next ones download by themselves, so there's always " +
                "something ready to watch offline. One that isn't out yet downloads once it is" +
                (if (Core.platform.runsWhenClosed) ", even while Kinostash is closed" else ", while Kinostash is open") +
                ". Pairs well with Auto-delete watched below.",
            color = Muted, fontSize = 12.sp,
        )
        ChoiceChips(listOf(0 to "Off", 1 to "Next episode", 2 to "Next 2", 3 to "Next 3"), ahead) { ahead = it; smart.ahead = it }
        // With it off, only the shows asked for on their own page are left.
        val listed = shows.filter { ahead > 0 || it.since > 0 }.sortedBy { it.name.lowercase() }
        listed.forEach { s -> ToggleRow(s.name, smart.status(s), smart.looksAfter(s)) { smart.turn(s.metaId, it) } }
        Text("For one show only: open it, tap the download button and choose New episodes automatically.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun AutoDeleteSection() {
    val s = Core.settings
    var delay by remember { mutableStateOf(s.autoDeleteDelay) }
    var movies by remember { mutableStateOf(s.autoDeleteMovies) }
    var onlyLow by remember { mutableStateOf(s.autoDeleteOnlyWhenLow) }
    var confirm by remember { mutableStateOf(false) }
    // Recount only when a download finishes/goes or something is watched, not on progress ticks
    // (sizes come from the disk).
    val done by OfflineDownloads.store.items.collectDerived { all -> all.filter { it.status == app.kinostash.android.downloads.DownloadStatus.COMPLETED }.map { it.id }.toSet() }
    val h by Core.history.watchedIds.collectAsState()
    val watched = remember(done, h) { app.kinostash.android.downloads.AutoClean.watchedDownloads() }
    val watchedSize = remember(watched) { watched.sumOf { app.kinostash.android.downloads.AutoClean.sizeOf(it) } }

    Section("Auto-delete watched") {
        Text("Free up space by removing downloads you've finished watching. Unwatched and half-watched downloads are never touched.", color = Muted, fontSize = 12.sp)
        val short = mapOf("OFF" to "Never", "IMMEDIATELY" to "Right away", "DAY" to "1 day", "THREE_DAYS" to "3 days", "WEEK" to "1 week", "MONTH" to "1 month")
        Text("Delete a download this long after you finish watching it:", fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
        ChoiceChips(app.kinostash.android.downloads.AutoDeleteDelay.entries.map { it to (short[it.name] ?: it.label) }, delay) {
            delay = it; s.autoDeleteDelay = it; app.kinostash.android.downloads.AutoClean.run()
        }
        if (delay != app.kinostash.android.downloads.AutoDeleteDelay.OFF) {
            ToggleRow("Include movies", "Off: only episodes of series are deleted.", movies) {
                movies = it; s.autoDeleteMovies = it; app.kinostash.android.downloads.AutoClean.run()
            }
            ToggleRow(
                "Only when storage is low",
                "Wait until less than ${app.kinostash.android.downloads.formatBytes(app.kinostash.android.downloads.LOW_STORAGE_BYTES)} is free " +
                    "(now ${app.kinostash.android.downloads.formatBytes(app.kinostash.android.downloads.AutoClean.freeBytes())} free).",
                onlyLow,
            ) { onlyLow = it; s.autoDeleteOnlyWhenLow = it; app.kinostash.android.downloads.AutoClean.run() }
        }
        androidx.compose.material3.OutlinedButton(enabled = watched.isNotEmpty(), onClick = { confirm = true }) {
            Text(if (watched.isEmpty()) "No watched downloads" else "Delete ${watched.size} watched now (${app.kinostash.android.downloads.formatBytes(watchedSize)})")
        }
    }
    if (confirm) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete watched downloads?") },
        text = { Text(watched.take(8).joinToString("\n") { it.title } + if (watched.size > 8) "\n…and ${watched.size - 8} more" else "") },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                confirm = false
                val freed = app.kinostash.android.downloads.AutoClean.delete(watched)
                Core.platform.toast("Deleted ${watched.size} (${app.kinostash.android.downloads.formatBytes(freed)} freed)")
            }) { Text("Delete") }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}

/** The ready-made looks as pills (drawn in each look's own colours); a tap applies one. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ThemePresetPicker(modifier: Modifier = Modifier) {
    // Each: the background as a pill with the accent as a dot and the name in it.
    androidx.compose.foundation.layout.FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemePreset.entries.forEach { t ->
            val selected = t.selected
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
            androidx.compose.foundation.layout.Row(
                Modifier.clip(shape).background(t.background.surface2)
                    .border(if (selected) 2.dp else 1.dp, if (selected) t.accent.color else t.background.muted.copy(alpha = 0.3f), shape)
                    .clickable { t.apply() }.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.foundation.layout.Box(Modifier.size(14.dp).clip(androidx.compose.foundation.shape.CircleShape).background(t.accent.color))
                Text(t.label, fontSize = 13.sp, color = androidx.compose.ui.graphics.Color.White, modifier = Modifier.padding(start = 8.dp))
                if (selected) androidx.compose.material3.Icon(
                    androidx.compose.material.icons.Icons.Outlined.Check, "Selected", tint = t.accent.color,
                    modifier = Modifier.padding(start = 4.dp).size(16.dp),
                )
            }
        }
    }
}

/** "Only during set hours" with from/until steppers: e.g. an off-peak or unmetered night window. */
@Composable
private fun DownloadHoursRow() {
    val s = Core.settings
    var on by remember { mutableStateOf(s.downloadWindowOn) }
    var from by remember { mutableStateOf(s.downloadFrom) }
    var until by remember { mutableStateOf(s.downloadUntil) }
    ToggleRow(
        "Only during set hours",
        "Downloads wait outside these hours and start by themselves when they begin. For off-peak or unmetered night data.",
        on,
    ) { on = it; s.downloadWindowOn = it; OfflineDownloads.kick() }
    androidx.compose.animation.AnimatedVisibility(on) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            HourStepper("From", from) { from = it; s.downloadFrom = it; OfflineDownloads.kick() }
            HourStepper("Until", until) { until = it; s.downloadUntil = it; OfflineDownloads.kick() }
        }
    }
}

@Composable
private fun HourStepper(label: String, hour: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(end = 4.dp))
        androidx.compose.material3.IconButton(onClick = { onChange((hour + 23) % 24) }) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Remove, "Earlier")
        }
        Text(app.kinostash.android.downloads.DownloadWindow.clock(hour), fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        androidx.compose.material3.IconButton(onClick = { onChange((hour + 1) % 24) }) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Add, "Later")
        }
    }
}
