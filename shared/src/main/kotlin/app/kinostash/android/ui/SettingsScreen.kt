package app.kinostash.android.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Clear
import app.kinostash.android.Core
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Home
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.outlined.ContentPaste
import app.kinostash.android.server.ServerState
import kotlinx.coroutines.launch

enum class SettingsPage(val title: String, val subtitle: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    GENERAL("General", "Theme, text size, start page, quality, sound", androidx.compose.material.icons.Icons.Outlined.Tune),
    HOME("Home rows", "Which rows show, and their order", androidx.compose.material.icons.Icons.Outlined.Home),
    PLAYER("Player", "Gestures, seeking, external players", androidx.compose.material.icons.Icons.Outlined.PlayCircle),
    SUBTITLES("Subtitles", "Language, size, colours, position, delay", androidx.compose.material.icons.Icons.Outlined.ClosedCaption),
    DOWNLOADS("Downloads", "Wi‑Fi only, smart downloads, auto-delete", androidx.compose.material.icons.Icons.Outlined.Download),
    LIBRARY("Library & backup", "New-episode alerts, backup and restore", androidx.compose.material.icons.Icons.Outlined.Notifications),
    UPDATES("App updates", "Check now, automatic updates", androidx.compose.material.icons.Icons.Outlined.SystemUpdate),
    ACCOUNT("Profiles & Stremio account", "Who uses this device, your TV, sign in, import addons and library", androidx.compose.material.icons.Icons.Outlined.AccountCircle),
    ADDONS("Addons", "Catalogs and stream sources", androidx.compose.material.icons.Icons.Outlined.Extension),
    SERVER("Streaming server", "Torrent speed, status, log", androidx.compose.material.icons.Icons.Outlined.Dns),
    ABOUT("About", "Version, developer, licences", androidx.compose.material.icons.Icons.Outlined.Info);

    /** The subtitle with what's set now where that's more useful, e.g. "Theme: Teal, Midnight · Large text". */
    val summary: String get() = runCatching {
        when (this) {
            GENERAL -> listOfNotNull(
                "Theme: ${Appearance.accent.label}, ${Appearance.background.label}",
                Appearance.textSize.takeIf { it != TextSize.DEFAULT }?.let { "${it.label} text" },
                "high contrast".takeIf { Appearance.highContrast },
                when (val q = Core.settings.quality) {
                    app.kinostash.android.data.QualityPref.BEST -> "fastest streams"
                    app.kinostash.android.data.QualityPref.HIGHEST -> "highest quality"
                    else -> q.label
                },
            ).joinToString(" · ")
            DOWNLOADS -> listOfNotNull(
                if (app.kinostash.android.downloads.OfflineDownloads.wifiOnly.value) "Wi‑Fi only" else "Any network",
                if (app.kinostash.android.downloads.SmartDownloads.ahead > 0) "smart downloads on" else "smart downloads off",
            ).joinToString(" · ")
            else -> subtitle
        }
    }.getOrDefault(subtitle)
}

/** What an addon provides, in words (internal ones like the addon catalog are left out). */
private val RESOURCE_LABELS = mapOf("catalog" to "Catalogs", "meta" to "Info", "stream" to "Streams", "subtitles" to "Subtitles")
/** What it gives: "Catalogs · Info · Streams". */
internal fun app.kinostash.android.data.Addon.offers(): String = resources.keys.mapNotNull { RESOURCE_LABELS[it] }.distinct().joinToString(" · ")

private val SETTINGS_GROUPS = listOf(
    "WATCHING" to listOf(SettingsPage.GENERAL, SettingsPage.HOME, SettingsPage.PLAYER, SettingsPage.SUBTITLES),
    "YOUR STUFF" to listOf(SettingsPage.ADDONS, SettingsPage.ACCOUNT, SettingsPage.DOWNLOADS, SettingsPage.LIBRARY),
    "APP" to listOf(SettingsPage.SERVER, SettingsPage.UPDATES, SettingsPage.ABOUT),
).also { groups -> check(groups.flatMap { it.second }.toSet() == SettingsPage.entries.toSet()) }

@Composable
fun SettingsScreen() {
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var find by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    PlatformBackHandler(enabled = page != null) { page = null }
    // The menu keeps its own scroll position; every page opens at its top (pages don't share one).
    val menuScroll = rememberScrollState()
    androidx.compose.animation.AnimatedContent(
        targetState = page,
        transitionSpec = { (if (targetState != null) Motion.forward() else Motion.back()).using(null) },
        label = "settings",
    ) { p ->
    val scroll = if (p == null) menuScroll else rememberScrollState()
    Column(
        Modifier.fillMaxSize().background(Bg).verticalScroll(scroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (p == null) {
            Text("Settings", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
            androidx.compose.material3.OutlinedTextField(
                value = find, onValueChange = { find = it }, singleLine = true,
                placeholder = { Text("Search settings", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(androidx.compose.material.icons.Icons.Outlined.Search, null) },
                trailingIcon = { if (find.isNotEmpty()) IconButton(onClick = { find = "" }) { Icon(androidx.compose.material.icons.Icons.Outlined.Clear, "Clear") } },
                shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
            )
            if (find.isNotBlank()) {
                val hits = remember(find) { SettingsIndex.search(find) }
                if (hits.isEmpty()) Text("No setting matches “${find.trim()}”.", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(4.dp))
                else Card(colors = CardDefaults.cardColors(containerColor = Surface1), modifier = Modifier.fillMaxWidth()) {
                    hits.forEachIndexed { i, h ->
                        if (i > 0) androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 56.dp), color = Surface2)
                        Row(
                            Modifier.fillMaxWidth().clickable { page = h.page }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(h.page.icon, null, tint = Accent, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(18.dp))
                            Column(Modifier.weight(1f)) {
                                Text(h.label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                Text("In ${h.page.title}", fontSize = 12.sp, color = Muted)
                            }
                            Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Muted)
                        }
                    }
                }
            } else
            // Grouped lists, so the whole menu fits on about one screen.
            SETTINGS_GROUPS.forEach { (heading, pages) ->
                Text(heading, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                Card(colors = CardDefaults.cardColors(containerColor = Surface1), modifier = Modifier.fillMaxWidth()) {
                    pages.forEachIndexed { i, sp ->
                        if (i > 0) androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 56.dp), color = Surface2)
                        Row(
                            Modifier.fillMaxWidth().clickable { page = sp }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(sp.icon, null, tint = Accent, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(18.dp))
                            Column(Modifier.weight(1f)) {
                                Text(sp.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                Text(sp.summary, fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Muted)
                        }
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { page = null }) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                Text(p.title, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalPageScroll provides scroll) { SettingsPageContent(p) }
        }
    }
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Surface1), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun AccountCard() {
    val scope = rememberCoroutineScope()
    val account = Core.account
    val email by account.email.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var createMode by remember { mutableStateOf(false) }

    fun runSync(after: String) {
        scope.launch {
            val r = runCatching { app.kinostash.android.data.AccountSync.afterSignIn() }
            busy = false
            val res = r.getOrNull()
            val msg: String = if (res == null) {
                "$after, but syncing failed: ${r.exceptionOrNull()?.message}"
            } else buildString {
                append(after).append(". ").append(res.addonsImported).append(" addons, ")
                append(res.libraryImported).append(" titles imported")
                if (res.libraryPushed > 0) append(", ").append(res.libraryPushed).append(" sent to Stremio")
                if (res.addonsAddedToAccount > 0) append(", ").append(res.addonsAddedToAccount).append(" addons added to your account")
                if (res.watchedSynced > 0) append(", watched progress updated for ").append(res.watchedSynced).append(" titles")
            }
            Core.platform.toast(msg, long = true)
        }
    }

    if (email != null) {
        Section("Signed in") {
            Text(email ?: "", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Your library, watched episodes and resume points stay in sync with Stremio, both ways: when Kinostash opens, " +
                    "when you come back to it, and every 10 minutes. Changes made while offline are kept and sent once you're back online.",
                color = Muted, fontSize = 12.sp,
            )
            val sync by Core.stremioSync.status.collectAsState()
            val now = remember(sync) { System.currentTimeMillis() }
            Text(
                listOfNotNull(
                    when {
                        sync.syncing -> "Syncing…"
                        sync.lastSync == 0L -> "Not synced yet"
                        now - sync.lastSync < 60_000 -> "Synced just now"
                        now - sync.lastSync < 3_600_000 -> "Synced ${(now - sync.lastSync) / 60_000} min ago"
                        else -> "Last synced " + java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(sync.lastSync))
                    },
                    sync.pending.takeIf { it > 0 }?.let { "$it ${if (it == 1) "change" else "changes"} waiting to be sent" },
                    sync.error?.let { "last try failed: $it" },
                ).joinToString(" · "),
                color = if (sync.error != null) Color(0xFFFF8A80) else Muted, fontSize = 12.sp,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(enabled = !busy && !sync.syncing, colors = ButtonDefaults.buttonColors(containerColor = Accent), onClick = {
                    busy = true
                    scope.launch {
                        val r = runCatching { Core.stremioSync.syncNow(full = true) }
                        busy = false
                        Core.platform.toast(r.fold(
                            { n -> if (n == 0) "Synced. Everything was already up to date." else "Synced. $n ${if (n == 1) "title" else "titles"} updated here." },
                            { "Couldn't sync: ${it.message ?: "no connection"}. Changes are kept and sent later." },
                        ), long = r.isFailure)
                    }
                }) {
                    Text(if (busy || sync.syncing) "Syncing…" else "Sync now", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = { account.logout(); Core.stremioSync.reset() }) { Text("Sign out", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        return
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.material3.FilterChip(!createMode, { createMode = false }, { Text("Sign in") },
            colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
        androidx.compose.material3.FilterChip(createMode, { createMode = true }, { Text("Create account") },
            colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
    }
    var mail by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var pass2 by remember { mutableStateOf("") }
    var agree by remember { mutableStateOf(false) }
    var marketing by remember { mutableStateOf(false) }
    Section(if (createMode) "Create a Stremio account" else "Sign in to Stremio") {
        Text(
            if (createMode) CREATE_HINT else SIGNIN_HINT,
            color = Muted, fontSize = 12.sp,
        )
        val minLength = if (createMode) 6 else 1
        val matches = !createMode || (pass == pass2 && agree)
        val valid: Boolean = !busy && mail.contains("@") && pass.length >= minLength && matches
        val go: () -> Unit = {
            busy = true
            scope.launch {
                val r = runCatching {
                    if (createMode) account.register(mail.trim(), pass, marketing) else account.login(mail.trim(), pass)
                }
                pass = ""; pass2 = ""
                if (r.isSuccess) runSync(if (createMode) "Account created" else "Signed in")
                else {
                    busy = false
                    Core.platform.toast((if (createMode) "Sign-up failed: " else "Sign-in failed: ") + r.exceptionOrNull()?.message, long = true)
                }
            }
        }
        OutlinedTextField(mail, { mail = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = nextField(KeyboardType.Email))
        OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = if (createMode) nextField(KeyboardType.Password) else lastField(KeyboardType.Password),
            keyboardActions = if (createMode) androidx.compose.foundation.text.KeyboardActions.Default else submit(valid, go))
        if (createMode) {
            OutlinedTextField(pass2, { pass2 = it }, label = { Text("Repeat password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = lastField(KeyboardType.Password), keyboardActions = submit(valid, go),
                isError = pass2.isNotEmpty() && pass2 != pass)
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Checkbox(agree, { agree = it })
                Text("I agree to Stremio's Terms of Service and Privacy Policy", fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
            Row {
                androidx.compose.material3.TextButton(onClick = { Core.platform.openUrl("https://www.stremio.com/tos") }) { Text("Terms") }
                androidx.compose.material3.TextButton(onClick = { Core.platform.openUrl("https://www.stremio.com/privacy") }) { Text("Privacy Policy") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Checkbox(marketing, { marketing = it })
                Text("Send me Stremio news (optional)", fontSize = 13.sp)
            }
        }
        Button(enabled = valid, colors = ButtonDefaults.buttonColors(containerColor = Accent), onClick = go) {
            Text(if (busy) "Please wait…" else if (createMode) "Create account" else "Sign in", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (createMode && pass.isNotEmpty() && pass.length < 6) Text("Use at least 6 characters.", color = Muted, fontSize = 12.sp)
    }
}

/** How an addon has been answering lately: nothing when it's fine, a note when it's slow or down. */
@Composable
private fun AddonHealthLine(st: app.kinostash.android.data.AddonHealth.Status, onCheckNow: () -> Unit) {
    val text = app.kinostash.android.data.AddonHealthText.of(st) ?: return
    val down = st.state == app.kinostash.android.data.AddonHealth.State.DOWN
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = if (down) Color(0xFFFFB74D) else Muted, fontSize = 12.sp, modifier = Modifier.weight(1f, fill = false))
        if (down) TextButton(onClick = onCheckNow) { Text("Check now", color = Accent, fontSize = 12.sp, maxLines = 1) }
    }
}

@Composable
private fun AddonsCard() {
    val scope = rememberCoroutineScope()
    val repo = Core.addons
    val addons by repo.addons.collectAsState()
    val health by app.kinostash.android.data.AddonClient.health.status.collectAsState()
    var url by remember { mutableStateOf("") }
    Section("Addons") {
        Text("Paste an addon link (https://…/manifest.json or stremio://…). Configure Torrentio at torrentio.strem.fun/configure and paste its link here.", color = Muted, fontSize = 13.sp)
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        val add: () -> Unit = {
            scope.launch {
                val r = runCatching { repo.install(url) }
                Core.platform.toast(r.fold({ "Installed ${it.name}" }, { "Couldn't install: ${it.message}" }))
                if (r.isSuccess) url = ""
            }
        }
        // The link box keeps a usable width; the Add button goes underneath on a narrow screen.
        MainWithAction(minMain = 200.dp, wholeWords = false, main = {
            OutlinedTextField(
                url, { url = it }, keyboardOptions = lastField(KeyboardType.Uri), keyboardActions = submit(url.isNotBlank(), add), singleLine = true, placeholder = { Text("Addon link", maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    if (url.isEmpty()) IconButton(onClick = { clipboard.getText()?.text?.trim()?.let { url = it } }) {
                        Icon(Icons.Outlined.ContentPaste, "Paste", tint = Muted)
                    }
                },
            )
        }) {
            Button(enabled = url.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Accent), onClick = add) { Text("Add", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        var removing by remember { mutableStateOf<app.kinostash.android.data.Addon?>(null) }
        val scroll = LocalPageScroll.current; val height = remember { intArrayOf(-1) }
        Column(Modifier.onSizeChanged { (_, h) ->
            // One was installed with a button further down, and is listed up here now: the page goes along, so that button stays where it is.
            if (height[0] >= 0 && h != height[0] && PageScroll.installingBelow) { PageScroll.installingBelow = false; scroll?.dispatchRawDelta((h - height[0]).toFloat()) }
            height[0] = h
        }, verticalArrangement = Arrangement.spacedBy(8.dp)) { addons.forEachIndexed { i, a ->
            // Name first; the move/remove buttons go underneath when they'd squeeze it.
            MainWithAction(minMain = 170.dp, gap = 0.dp, wholeWords = false, main = { Row(verticalAlignment = Alignment.CenterVertically) {
                // Addons without a (working) logo get their initials instead of a blank gap.
                var logoFailed by remember(a.logo) { mutableStateOf(false) }
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    if (a.logo.isNullOrBlank() || logoFailed) Avatar(a.name, 36.dp)
                    else AsyncImage(a.logo, null, contentScale = ContentScale.Fit, onError = { logoFailed = true }, modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(a.offers(), if (a.version.isBlank()) "" else "v${a.version}").filter { it.isNotEmpty() }.joinToString(" · "),
                        color = Muted, fontSize = 12.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                    )
                    health[a.baseUrl]?.let { st -> AddonHealthLine(st) { repo.checkNow(a) } }
                }
            } }) { Row {
                IconButton(enabled = i > 0, onClick = { repo.move(a, up = true) }) { Icon(Icons.Outlined.KeyboardArrowUp, "Move up") }
                IconButton(enabled = i < addons.lastIndex, onClick = { repo.move(a, up = false) }) { Icon(Icons.Outlined.KeyboardArrowDown, "Move down") }
                IconButton(onClick = { removing = a }) { Icon(Icons.Outlined.Delete, "Remove", tint = Muted) }
            } }
        } }
        removing?.let { a ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { removing = null },
                title = { Text("Remove ${a.name}?") },
                text = { Text("Its catalogs and streams disappear from Kinostash. You can add it again with its link.") },
                confirmButton = { TextButton(onClick = { repo.remove(a); removing = null }) { Text("Remove", color = Color(0xFFFF8A80), maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            )
        }
        if (addons.isEmpty()) {
            val installing by repo.installingFirst.collectAsState()
            OutlinedButton(enabled = !installing, onClick = {
                Core.appScope.launch {
                    runCatching { repo.installFirst(again = true) }
                    if (repo.addons.value.isEmpty()) Core.platform.toast("Couldn't install them. Check your connection.")
                }
            }) { Text(if (installing) "Installing…" else "Install default addons", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        StreamSources()
    }
}

/** Extra torrent sources, and how streams from all addons are combined. */
@Composable
fun StreamSources() {
    val scope = rememberCoroutineScope()
    val addons by Core.addons.addons.collectAsState()
    var hideJunk by remember { mutableStateOf(Core.settings.hideJunkStreams) }
    Text("Stream sources", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
    Text(
        "Kinostash asks every stream addon at once and combines their answers into one list: the same " +
            "torrent from two addons shows once, with both addons' trackers, so it finds peers faster.",
        color = Muted, fontSize = 12.sp,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Hide cam copies and extras", fontSize = 14.sp)
            Text("Cinema recordings (poor picture and sound), and featurettes or samples instead of the film.", color = Muted, fontSize = 12.sp)
        }
        androidx.compose.material3.Switch(
            checked = hideJunk,
            onCheckedChange = { hideJunk = it; Core.settings.hideJunkStreams = it; Core.addons.streamRulesChanged() },
            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Accent),
        )
    }
    data class Extra(val name: String, val hint: String, val manifest: String?, val setup: String?)
    val extras = listOf(
        Extra("TorrentsDB", "YTS, EZTV, 1337x, The Pirate Bay, Nyaa and more. No setup.", app.kinostash.android.data.AddonRepository.TORRENTSDB, null),
        Extra("MediaFusion", "Movies, series, sports and live TV in many languages. Set it up, then paste its link above.", null, "https://mediafusion.elfhosted.com/configure"),
        Extra("Comet", "Fast torrent and debrid search. Set it up, then paste its link above.", null, "https://comet.elfhosted.com/configure"),
        Extra("AIOStreams", "Combines many addons and debrid services with detailed filters. Pick a public instance, set it up, then paste its link above.", null, "https://aiostreams.org/getting-started/public-instances"),
    )
    extras.forEach { e ->
        val installed = addons.any { it.name.contains(e.name, ignoreCase = true) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(e.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(e.hint, color = Muted, fontSize = 12.sp)
            }
            Spacer(Modifier.width(8.dp))
            when {
                installed -> Text("Added", color = Muted, fontSize = 13.sp)
                e.manifest != null -> OutlinedButton(onClick = {
                    PageScroll.installingBelow = true
                    scope.launch {
                        val r = runCatching { Core.addons.install(e.manifest) }.onFailure { PageScroll.installingBelow = false }
                        Core.platform.toast(r.fold({ "Added ${it.name}" }, { "Couldn't add ${e.name}: ${it.message}" }))
                    }
                }) { Text("Add", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                e.setup != null -> OutlinedButton(onClick = { Core.platform.openUrl(e.setup) }) { Text("Set up", color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

@Composable
private fun NotificationsCard() {
    var on by remember { mutableStateOf(Core.settings.episodeNotifications) }
    val phone = Core.platform.runsWhenClosed
    Section("New episodes") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Notify me about new episodes", fontSize = 14.sp)
                Text(if (phone) "For series in your library, checked twice a day." else "For series in your library, while Kinostash is open in the background.", color = Muted, fontSize = 12.sp)
            }
            androidx.compose.material3.Switch(
                checked = on,
                onCheckedChange = { on = it; Core.settings.episodeNotifications = it; if (it && !Core.platform.mayNotify()) Core.platform.allowNotifications() },
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Accent),
            )
        }
        if (on) NotificationsBlocked()
    }
}

/** When the phone doesn't let Kinostash show notifications: that, and the way to change it. */
@Composable
internal fun NotificationsBlocked() {
    // (It's changed on a page of the system's, or in its own question: Kinostash has the focus again after either.)
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    if (remember(focused) { Core.platform.mayNotify() }) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Your phone doesn't let Kinostash show notifications.", color = androidx.compose.material3.MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = { Core.platform.allowNotifications() }) { Text("Allow", color = Accent, maxLines = 1) }
    }
}

@Composable
private fun ServerCard() {
    val server = Core.server
    val state by server.state.collectAsState()
    val pending by server.pendingUpdate.collectAsState()
    Section("Streaming server") {
        Text(
            when (val s = state) {
                is ServerState.Ready -> "Running: Stremio server ${s.version}"
                ServerState.Starting -> "Starting…"
                ServerState.Stopped -> "Not running (starts when you play a torrent)"
                is ServerState.Failed -> "Failed: ${s.message}"
            },
            fontSize = 14.sp,
        )
        Text(
            pending?.let { "Update $it downloaded. It will be used the next time the server starts." }
                ?: "Kinostash runs Stremio's own streaming server (downloaded from dl.strem.io) and keeps it up to date automatically.",
            color = if (pending != null) Accent else Muted, fontSize = 12.sp,
        )
        var profile by remember { mutableStateOf(Core.settings.torrentProfile) }
        Text("Torrent speed", fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        app.kinostash.android.data.TorrentProfile.entries.forEach { p ->
            ChoiceRow("${p.label} · ${p.hint}", profile == p) {
                profile = p; Core.settings.torrentProfile = p
                // Applies to torrents started from now on.
                if (state is ServerState.Ready) (server as? app.kinostash.android.server.NodeStreamingServer)?.let { s ->
                    Thread { runCatching { s.applyTorrentProfile() } }.start()
                }
            }
        }
        OutlinedButton(onClick = {
            val log = runCatching { server.logFile.readLines().takeLast(200).joinToString("\n") }.getOrDefault("(no log)")
            Core.platform.shareText("Share server log", log)
        }) { Text("Share server log", maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun UpdatesCard() {
    val scope = rememberCoroutineScope()
    val settings = Core.settings
    val state by Core.updates.state.collectAsState()
    val lastCheck by Core.updates.lastCheck.collectAsState()
    var autoCheck by remember { mutableStateOf(settings.autoCheckUpdates) }
    var frequency by remember { mutableStateOf(settings.updateFrequency) }
    var notify by remember { mutableStateOf(settings.notifyUpdates) }
    var autoDownload by remember { mutableStateOf(settings.autoDownloadUpdates) }
    fun reschedule() = Core.updates.reschedule()

    Section("App updates") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Kinostash ${Core.platform.appVersion}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (lastCheck > 0) "Last checked: ${dayLabel(lastCheck)}, ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(lastCheck))}"
                    else "Not checked yet",
                    color = Muted, fontSize = 12.sp,
                )
            }
            val busy = state is app.kinostash.android.update.UpdateState.Checking ||
                state is app.kinostash.android.update.UpdateState.Downloading
            OutlinedButton(modifier = Modifier.capWidth(), enabled = !busy, onClick = { scope.launch { Core.updates.check() } }) { Text("Check now", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        UpdateStatus(state)
        when (val s = state) {
            is app.kinostash.android.update.UpdateState.Available -> Button(
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
                onClick = { scope.launch { Core.updates.downloadAndInstall(s.release) } },
            ) { Text("Download & install ${s.release.version}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            is app.kinostash.android.update.UpdateState.ReadyToInstall -> Button(
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
                onClick = { scope.launch { Core.updates.installPrepared(s) } },
            ) { Text("Install ${s.release.version}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            is app.kinostash.android.update.UpdateState.Installing -> Button(
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
                onClick = { scope.launch { Core.updates.reinstall(s) } },
            ) { Text("Install again", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            is app.kinostash.android.update.UpdateState.Failed -> Button(
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
                onClick = { scope.launch { Core.updates.check() } },
            ) { Text("Try again", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            else -> Unit
        }
        val pageUrl = when (val s = state) {
            is app.kinostash.android.update.UpdateState.Available -> s.release.pageUrl
            is app.kinostash.android.update.UpdateState.ReadyToInstall -> s.release.pageUrl
            else -> "https://github.com/${app.kinostash.android.update.UPDATE_REPO}/releases"
        }
        androidx.compose.material3.TextButton(onClick = {
            Core.platform.openUrl(pageUrl)
        }) { Text("Release notes & all versions") }

        androidx.compose.material3.HorizontalDivider(color = Surface2)
        ToggleRow("Check for updates automatically", "Looks for new versions on GitHub.", autoCheck) {
            autoCheck = it; settings.autoCheckUpdates = it; reschedule()
        }
        if (autoCheck) {
            Text("How often", fontSize = 13.sp, color = Muted)
            app.kinostash.android.data.UpdateFrequency.entries.forEach { f ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { frequency = f; settings.updateFrequency = f; reschedule() },
                ) {
                    androidx.compose.material3.RadioButton(
                        selected = frequency == f, onClick = null,
                        colors = androidx.compose.material3.RadioButtonDefaults.colors(selectedColor = Accent),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(f.label, fontSize = 14.sp)
                }
            }
            ToggleRow("Notify me about updates", "A notification when a new version is found, even if the app is closed.", notify) {
                notify = it; settings.notifyUpdates = it
                if (it && !Core.platform.mayNotify()) Core.platform.allowNotifications()
            }
            if (notify) NotificationsBlocked()
            ToggleRow("Download updates automatically on Wi‑Fi", "Ready to install with one tap. Never uses mobile data.", autoDownload) {
                autoDownload = it; settings.autoDownloadUpdates = it
            }
        }
    }
}

@Composable
internal fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            Text(subtitle, color = Muted, fontSize = 12.sp)
        }
        androidx.compose.material3.Switch(
            checked = checked, onCheckedChange = onChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Accent),
        )
    }
}

@Composable
fun UpdateStatus(state: app.kinostash.android.update.UpdateState) {
    when (val s = state) {
        app.kinostash.android.update.UpdateState.Checking -> Text("Checking…", color = Muted, fontSize = 13.sp)
        app.kinostash.android.update.UpdateState.UpToDate -> Text("You have the latest version.", color = Muted, fontSize = 13.sp)
        is app.kinostash.android.update.UpdateState.Available -> {
            Text("Version ${s.release.version} is available (${app.kinostash.android.downloads.formatBytes(s.release.sizeBytes)}).", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (s.release.notes.isNotBlank()) Text(s.release.notes.take(1200), color = Muted, fontSize = 12.sp)
        }
        is app.kinostash.android.update.UpdateState.Downloading -> {
            Text("Downloading ${s.release.version}… ${(s.progress * 100).toInt()}%", fontSize = 13.sp)
            androidx.compose.material3.LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth(), color = Accent)
        }
        is app.kinostash.android.update.UpdateState.ReadyToInstall -> {
            s.note?.let { Text(it, color = Muted, fontSize = 13.sp) }
            Text("Version ${s.release.version} is downloaded and verified. Tap Install.", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        is app.kinostash.android.update.UpdateState.Installing -> Text(
            "Installing ${s.release.version}… confirm in the system dialog. (The first time, Android asks you to allow installs from Kinostash.) " +
                "If no dialog appeared or you closed it, tap Install again. The download is kept, so nothing is downloaded twice.",
            fontSize = 13.sp,
        )
        is app.kinostash.android.update.UpdateState.Failed -> Text(s.message, color = androidx.compose.ui.graphics.Color(0xFFFF8A80), fontSize = 13.sp)
        app.kinostash.android.update.UpdateState.Idle -> Unit
    }
}

@Composable
private fun AboutCard() {
    Section("Kinostash ${Core.platform.appVersion}") {
        androidx.compose.material3.TextButton(onClick = {
            Core.platform.openUrl("https://github.com/${app.kinostash.android.update.UPDATE_REPO}/issues")
        }) { Text("Ask or report something", color = Accent) }
        androidx.compose.material3.TextButton(onClick = {
            Core.platform.openUrl("https://github.com/${app.kinostash.android.update.UPDATE_REPO}")
        }) { Text("Source code on GitHub", color = Accent) }
    }
    ProblemReportsSection()
    if (Support.enabled) Section("Support Kinostash") {
        Text(
            "Kinostash is free and has no ads. If you enjoy it, you can support its development on Patreon. " +
                "Entirely optional: everything in the app stays free either way.",
            color = Muted, fontSize = 13.sp,
        )
        androidx.compose.material3.Button(
            onClick = { Core.platform.openUrl(Support.PATREON_URL) },
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Accent, contentColor = androidx.compose.ui.graphics.Color(0xFF1A1205)),
        ) { Text("Support on Patreon", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    Section("Licences") {
        Text(
            "Kinostash is open source (MIT). Not affiliated with Stremio. It uses Stremio addons and Stremio's streaming server " +
                "(downloaded from Stremio at runtime), nodejs-mobile (MIT) and AndroidX Media3 (Apache-2.0). " +
                "Only stream and download content you have the right to.",
            color = Muted, fontSize = 12.sp,
        )
    }
}

private const val CREATE_HINT = "A free Stremio account syncs your library and addons with Stremio on your other devices. " +
    "Torrentio, OpenSubtitles and Cinemeta are added to it automatically."
private const val SIGNIN_HINT = "Imports your addons and library and keeps the library in sync. Kinostash only stores the login token."

/** The page that settings are shown on, so what's on it can keep its place. */
val LocalPageScroll = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.foundation.ScrollState?> { null }
internal object PageScroll { /** An addon is being installed with a button below the list of them. */ var installingBelow = false }

/** The contents of one settings page (used as a page on Android, as the right pane on desktop). */
@Composable
fun SettingsPageContent(p: SettingsPage) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (p) {
                SettingsPage.GENERAL -> GeneralSettings()
                SettingsPage.HOME -> HomeRowsSettings()
                SettingsPage.PLAYER -> PlayerSettings()
                SettingsPage.SUBTITLES -> SubtitleSettings()
                SettingsPage.DOWNLOADS -> DownloadSettings()
                SettingsPage.LIBRARY -> {
                    NotificationsCard()
                    ListImportSection(); BackupSection()
                }
                SettingsPage.UPDATES -> UpdatesCard()
                SettingsPage.ACCOUNT -> { ProfilesCard(); TvLinksCard(); AccountCard() }
                SettingsPage.ADDONS -> { DebridCard(); AddonsCard(); RecommendedCatalogs() }
                SettingsPage.SERVER -> ServerCard()
                SettingsPage.ABOUT -> AboutCard()
            }
    }
}


/** What went wrong recently on this device, to look at and send when something misbehaves. Nothing is sent by itself. */
@Composable
private fun ProblemReportsSection() {
    var count by remember { mutableStateOf(app.kinostash.android.data.ProblemLog.count()) }
    var preview by remember { mutableStateOf<String?>(null) }
    Section("Problem reports") {
        Text(
            if (count == 0) "Nothing has gone wrong recently. If playback fails, a download gives up or the app crashes, it's noted here so you can send it."
            else "$count problem${if (count == 1) "" else "s"} noted on this device. Links and torrent hashes are blanked out, and nothing is sent unless you send it.",
            color = Muted, fontSize = 12.sp,
        )
        if (count > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { preview = app.kinostash.android.data.ProblemLog.report(Core.platform.deviceInfo) }) { Text("View and send", color = Accent, maxLines = 1) }
            TextButton(onClick = { app.kinostash.android.data.ProblemLog.clear(); count = 0 }) { Text("Clear", color = Muted, maxLines = 1) }
        }
    }
    preview?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Problem report") },
            text = {
                androidx.compose.foundation.layout.Box(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(text, fontSize = 11.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, lineHeight = 15.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val body = java.net.URLEncoder.encode(text.take(4_000), "UTF-8").replace("+", "%20")
                    val subject = java.net.URLEncoder.encode("Kinostash problem report (${Core.platform.appVersion})", "UTF-8").replace("+", "%20")
                    Core.platform.openUrl("https://github.com/${app.kinostash.android.update.UPDATE_REPO}/issues/new?title=$subject&body=$body")
                    preview = null
                }) { Text("Report on GitHub", color = Accent, maxLines = 1) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { Core.platform.shareText("Kinostash problem report", text); preview = null }) { Text("Share / copy", maxLines = 1) }
                    TextButton(onClick = { preview = null }) { Text("Close", color = Muted, maxLines = 1) }
                }
            },
        )
    }
}


/** Back up the library, history, addons and settings to a file, or restore one (this device or another). */
@Composable
fun BackupSection() {
    val platform = Core.platform
    val prefs = remember { platform.prefs("backup") }
    var last by remember { mutableStateOf(prefs.getLong("last", 0L)) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<String, app.kinostash.android.data.Backup.Summary>?>(null) }
    fun date(ms: Long) = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ms))
    Section("Backup and restore") {
        Text(
            "Your library, watch history, addons and settings in one file. Keep it in Drive, or restore it on a new phone or PC. " +
                "Sign-ins and downloaded videos aren't included.",
            color = Muted, fontSize = 12.sp,
        )
        Text(if (last > 0) "Last backup: ${date(last)}" else "Not backed up yet", color = if (last > 0) Muted else Accent, fontSize = 12.sp)
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    val text = runCatching { app.kinostash.android.data.Backup.export(platform) }.getOrNull()
                    if (text == null) { busy = false; platform.toast("Couldn't put the backup together"); return@Button }
                    platform.exportFile(app.kinostash.android.data.Backup.fileName(), app.kinostash.android.data.Backup.MIME, text) { ok ->
                        busy = false
                        if (ok) { val now = System.currentTimeMillis(); prefs.edit().putLong("last", now).apply(); last = now; platform.toast("Backup saved") }
                    }
                },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Accent),
            ) { Text("Back up now", maxLines = 1) }
            androidx.compose.material3.OutlinedButton(enabled = !busy, onClick = {
                platform.importFile(app.kinostash.android.data.Backup.MIME) { text ->
                    if (text == null) return@importFile
                    val sum = app.kinostash.android.data.Backup.summary(text)
                    if (sum == null) platform.toast("That file isn't a Kinostash backup", long = true) else pending = text to sum
                }
            }) { Text("Restore…", maxLines = 1) }
        }
    }
    pending?.let { (text, sum) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Restore this backup?") },
            text = {
                Text(
                    "From ${date(sum.created)}" + (if (sum.from.isNotBlank()) " · ${sum.from}" else "") + "\n" +
                        "${sum.libraryItems} in your library · ${sum.historyItems} watched · ${sum.settings} settings\n\n" +
                        "This replaces the library, history, addons and settings on this device. Downloads stay. Kinostash restarts to finish.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    if (app.kinostash.android.data.Backup.restore(platform, text)) platform.restartApp()
                    else platform.toast("Couldn't restore that backup", long = true)
                }) { Text("Restore", color = Accent, maxLines = 1) }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel", maxLines = 1) } },
        )
    }
}

/** Bring in a list from elsewhere: an IMDb list or watchlist export, a Trakt CSV, any file of IMDb ids. */
@Composable
fun ListImportSection() {
    val platform = Core.platform
    var found by remember { mutableStateOf<app.kinostash.android.data.ListImport.Result?>(null) }
    Section("Import or export a list") {
        Text(
            "Add titles from an IMDb list or watchlist (on IMDb: your list → ⋯ → Export), a Trakt export, " +
                "or any CSV or text file with IMDb links. Titles already in your library stay as they are; your ratings come along.",
            color = Muted, fontSize = 12.sp,
        )
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.OutlinedButton(onClick = {
            // Any type: phones often label CSV files as spreadsheets (application/vnd.ms-excel).
            platform.importFile("*/*") { text ->
                if (text == null) return@importFile
                val r = app.kinostash.android.data.ListImport.parse(text)
                if (r.items.isEmpty() && r.ratings.isEmpty()) platform.toast("No movies or series found in that file (it needs IMDb ids like tt0111161)", long = true)
                else found = r
            }
        }) { Text("Import a file…", maxLines = 1) }
        // The other way: your library as a list for Trakt, IMDb-style sites or another app.
        androidx.compose.material3.OutlinedButton(onClick = {
            val items = Core.library.items.value
            val csv = app.kinostash.android.data.ListImport.export(items, Core.ratings.all.value)
            platform.exportFile("kinostash-library.csv", "text/csv", csv) { ok ->
                if (ok) platform.toast("Saved ${items.count { it.id.startsWith("tt") }} titles as a list")
            }
        }) { Text("Export my library…", maxLines = 1) }
        }
    }
    found?.let { r ->
        val have = remember(r) { r.items.count { Core.library.contains(it.id) } }
        val newRatings = remember(r) { r.ratings.keys.count { Core.ratings[it] == null } }
        val movies = r.items.count { it.type == "movie" }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { found = null },
            title = { Text(if (r.items.size > have) "Add ${r.items.size - have} to your library?" else "Bring in your ratings?") },
            text = {
                Text(
                    listOfNotNull(
                        "$movies ${if (movies == 1) "movie" else "movies"} and ${r.items.size - movies} series in the file.",
                        have.takeIf { it > 0 }?.let { "$it already in your library." },
                        r.skipped.takeIf { it > 0 }?.let { "$it episodes or other items left out." },
                        newRatings.takeIf { it > 0 }?.let { "Your ratings for $it ${if (it == 1) "title" else "titles"} come along too." },
                    ).joinToString("\n"),
                )
            },
            confirmButton = {
                TextButton(enabled = r.items.size > have || newRatings > 0, onClick = {
                    val added = Core.library.merge(r.items)
                    val rated = Core.ratings.merge(r.ratings)
                    found = null
                    platform.toast(listOfNotNull(
                        "Added $added ${if (added == 1) "title" else "titles"} to your library",
                        rated.takeIf { it > 0 }?.let { "$it ${if (it == 1) "rating" else "ratings"}" },
                    ).joinToString(" with "))
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { runCatching { Core.upcoming.refresh() } }
                }) { Text("Add", color = Accent) }
            },
            dismissButton = { TextButton(onClick = { found = null }) { Text("Cancel") } },
        )
    }
}
