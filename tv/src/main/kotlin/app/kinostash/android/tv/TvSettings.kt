package app.kinostash.android.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.DataUse
import app.kinostash.android.data.QualityPref
import app.kinostash.android.ui.Accent
import app.kinostash.android.ui.LANGUAGES
import app.kinostash.android.ui.SOUND_LANGUAGES
import app.kinostash.android.ui.Muted
import app.kinostash.android.ui.lastField
import app.kinostash.android.ui.nextField
import app.kinostash.android.ui.submit
import app.kinostash.android.update.UpdateState
import kotlinx.coroutines.launch

private enum class Panel { SIGN_IN, QUALITY, DATA, SOUND, SUBTITLES, ADDONS, ADD_ADDON, DEBRID, PROFILES, ADD_PROFILE, PAIR, LINKS }

/** Settings: what a TV needs, one list, each choice in a panel on the right. */
@Composable
fun TvSettings() {
    val s = Core.settings
    val email by Core.account.email.collectAsState()
    val addons by Core.addons.addons.collectAsState()
    val update by Core.updates.state.collectAsState()
    var panel by remember { mutableStateOf<Panel?>(null) }
    // Settings are plain values, not state: bump this after a change, so what's shown is read again
    // (the rows stay the same ones, so the one with focus keeps it).
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 48.dp, top = 36.dp, end = 48.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { PageTitle("Settings", Modifier.padding(bottom = 16.dp)) }
            item { Section("Profiles") }
            item(key = "prof") {
                SettingRow("Who's watching", remember(tick) { Core.profiles.current.name + if (Core.profiles.several) " · press to switch" else " · add people so each gets their own progress and My List" }) {
                    if (Core.profiles.several) app.kinostash.android.ui.ProfileGate.show = true else panel = Panel.ADD_PROFILE
                }
            }
            item(key = "profm") { SettingRow("Manage profiles", remember(tick) { "${Core.profiles.all.size} on this TV · add or remove people" }) { panel = Panel.PROFILES } }
            item { Section("Account") }
            // The easy way first: type a code on the phone instead of an email and password on the remote.
            item {
                SettingRow("Sign in with your phone", "Shows a code to type in Kinostash on your phone: it brings your account, addons and debrid service, and Play on TV works") {
                    panel = Panel.PAIR
                }
            }
            item {
                SettingRow("Stremio account", email ?: "Not signed in · or sign in here with email and password") {
                    if (email == null) panel = Panel.SIGN_IN
                    else { Core.account.logout(); Core.platform.toast("Signed out") }
                }
            }
            item(key = "links") {
                val n = remember(tick) { app.kinostash.android.data.TvLink.links.value.size }
                SettingRow("Linked phones and computers", if (n == 0) "None yet: sign in with your phone to link it" else "$n linked · they can Play on TV and work as a remote") { panel = Panel.LINKS }
            }
            if (email != null) item { SettingRow("Sync now", "Bring your library and progress up to date with Stremio") { Core.platform.toast("Syncing with Stremio…"); scope.launch { val n = runCatching { Core.stremioSync.syncNow(full = true) }; Core.platform.toast(if (n.isSuccess) "Up to date with Stremio" else "Sync failed: ${n.exceptionOrNull()?.message}") } } }
            item { Section("Playback") }
            item(key = "q") { SettingRow("Preferred quality", remember(tick) { s.quality.label }) { panel = Panel.QUALITY } }
            item(key = "data") { SettingRow("On a phone's hotspot", remember(tick) { (s.mobileData ?: DataUse.AS_ON_WIFI).label }) { panel = Panel.DATA } }
            item(key = "sound") { SettingRow("Sound", remember(tick) { SOUND_LANGUAGES.firstOrNull { it.first == s.soundLanguage }?.second ?: s.soundLanguage }) { panel = Panel.SOUND } }
            item(key = "sub") { SettingRow("Subtitles", remember(tick) { LANGUAGES.firstOrNull { it.first == s.subtitleLanguage }?.second ?: s.subtitleLanguage }) { panel = Panel.SUBTITLES } }
            item(key = "res") { SettingRow("Resume where you stopped", remember(tick) { onOff(s.autoResume) }) { s.autoResume = !s.autoResume; tick++ } }
            Core.platform.goingOnWords?.let { (title, hint) ->
                item(key = "out") { SettingRow(title, remember(tick) { onOff(app.kinostash.android.data.GoingOn.on) + " · $hint" }) { app.kinostash.android.data.GoingOn.run { on = !on }; tick++ } }
            }
            item(key = "skip") { SettingRow("Skip intros by themselves", remember(tick) { onOff(s.autoSkipIntro) }) { s.autoSkipIntro = !s.autoSkipIntro; tick++ } }
            item(key = "sw") { SettingRow("Switch copies when one stalls", remember(tick) { onOff(s.autoSwitchSource) }) { s.autoSwitchSource = !s.autoSwitchSource; tick++ } }
            item { Section("Addons") }
            item(key = "debrid") {
                val d = remember(tick) { app.kinostash.android.data.Debrid.service }
                SettingRow("Debrid service", d?.let { "${it.label}" + (app.kinostash.android.data.Debrid.user?.let { u -> " · $u" } ?: "") + " · press to disconnect" } ?: "Not set · copies Real-Debrid, AllDebrid, Premiumize or TorBox has ready start instantly") {
                    if (d == null) panel = Panel.DEBRID
                    else scope.launch { app.kinostash.android.data.Debrid.disconnect(); tick++; Core.platform.toast("Disconnected ${d.label}") }
                }
            }
            item { SettingRow("Your addons", "${addons.size} installed · ${addons.take(4).joinToString(", ") { it.name }}") { panel = Panel.ADDONS } }
            item { Section("About") }
            item {
                val status = when (val u = update) {
                    UpdateState.Checking -> "Checking…"
                    UpdateState.UpToDate -> "You have the latest version"
                    is UpdateState.Available -> "${u.release.version} is available"
                    is UpdateState.Downloading -> "Downloading ${u.release.version} · ${(u.progress * 100).toInt()}%"
                    is UpdateState.ReadyToInstall -> "${u.release.version} is ready to install"
                    is UpdateState.Failed -> "Couldn't check: ${u.message}"
                    else -> "Kinostash for TV ${Core.platform.appVersion}"
                }
                SettingRow("Check for updates", status) { scope.launch { runCatching { Core.updates.check(quiet = false) } } }
            }
        }
        when (panel) {
            Panel.SIGN_IN -> SignInPanel { panel = null }
            Panel.QUALITY -> SidePanel("Preferred quality", onClose = { panel = null }) {
                items(QualityPref.entries, key = { it.name }) { q ->
                    PanelRow(q.label, selected = q == s.quality) { s.quality = q; tick++; panel = null }
                }
            }
            Panel.DATA -> SidePanel("On a phone's hotspot", onClose = { panel = null }) {
                items(DataUse.entries, key = { it.name }) { u ->
                    PanelRow(u.label, u.hint, selected = u == (s.mobileData ?: DataUse.AS_ON_WIFI)) { s.mobileData = u; tick++; panel = null }
                }
            }
            Panel.SOUND -> SidePanel("Sound", onClose = { panel = null }) {
                items(SOUND_LANGUAGES, key = { it.first }) { (code, name) ->
                    PanelRow(name, if (code.isEmpty()) "The way it was made" else null, selected = code == s.soundLanguage) { s.soundLanguage = code; tick++; panel = null }
                }
            }
            Panel.SUBTITLES -> SidePanel("Subtitles", onClose = { panel = null }) {
                item(key = "look") {
                    var own by remember { mutableStateOf(s.subtitleOwnLook) }
                    PanelRow(app.kinostash.android.ui.OWN_LOOK, if (own) "On: with their fonts, colours and signs" else "Off: in plain letters", selected = own) { own = !own; s.subtitleOwnLook = own }
                }
                items(LANGUAGES, key = { it.first }) { (code, name) ->
                    PanelRow(name, selected = code == s.subtitleLanguage) { s.subtitleLanguage = code; tick++; panel = null }
                }
            }
            Panel.ADDONS -> SidePanel("Your addons", onClose = { panel = null }) {
                item { PanelRow("Add an addon", "Type its link (https://…/manifest.json)") { panel = Panel.ADD_ADDON } }
                items(addons, key = { it.transportUrl }) { a ->
                    var confirm by remember { mutableStateOf(false) }
                    PanelRow(a.name, if (confirm) "Press OK again to remove it" else a.description.take(90)) {
                        if (confirm) { Core.addons.remove(a); Core.platform.toast("Removed ${a.name}") } else confirm = true
                    }
                }
            }
            Panel.ADD_ADDON -> AddAddonPanel { panel = null }
            Panel.DEBRID -> DebridPanel { tick++; panel = null }
            Panel.PROFILES -> SidePanel("Profiles", onClose = { panel = null }) {
                item { PanelRow("Add a person", "Their own Continue watching, history, My List and Stremio account") { panel = Panel.ADD_PROFILE } }
                items(Core.profiles.all, key = { it.id }) { p ->
                    var confirm by remember { mutableStateOf(false) }
                    val me = p.id == Core.profiles.current.id
                    val removable = !me && p.id != app.kinostash.android.data.Profiles.MAIN
                    PanelRow(
                        p.name,
                        when { me -> "Watching now"; confirm -> "Press OK again to remove ${p.name} and their progress"; removable -> "Press OK to remove"; else -> "The TV's first profile" },
                        selected = me,
                    ) {
                        if (!removable) return@PanelRow
                        if (confirm) { Core.profiles.remove(p.id); tick++; Core.platform.toast("Removed ${p.name}"); panel = null } else confirm = true
                    }
                }
            }
            Panel.ADD_PROFILE -> AddProfilePanel { tick++; panel = null }
            Panel.PAIR -> PairPanel { tick++; panel = null }
            Panel.LINKS -> SidePanel("Linked phones and computers", onClose = { panel = null }) {
                val links = app.kinostash.android.data.TvLink.links.value
                if (links.isEmpty()) item { Text("Nothing linked yet. Choose \"Sign in with your phone\" to link one.", color = Muted, fontSize = 14.sp) }
                items(links, key = { it.id }) { l ->
                    var confirm by remember { mutableStateOf(false) }
                    PanelRow(l.name, if (confirm) "Press OK again to unlink it" else "Can send things to play here and work as a remote. Press OK to unlink") {
                        if (confirm) { app.kinostash.android.data.TvLink.forget(l); tick++; Core.platform.toast("Unlinked ${l.name}"); panel = null } else confirm = true
                    }
                }
            }
            null -> Unit
        }
    }
}

private fun onOff(v: Boolean) = if (v) "On" else "Off"

@Composable
private fun Section(text: String) {
    Text(text.uppercase(), color = Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp, bottom = 2.dp, start = 4.dp))
}

@Composable
private fun SettingRow(title: String, value: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Row(
        Modifier.width(760.dp).rememberedFocus(focused).clip(RoundedCornerShape(12.dp))
            .background(if (focused) Color.White else Color(0x12FFFFFF))
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = if (focused) Color(0xFF111111) else Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(300.dp))
        Text(value, color = if (focused) Color(0xFF444444) else Muted, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Color.White, unfocusedBorderColor = Color(0x44FFFFFF), focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Accent,
)

/** Sign in to Stremio, then bring in its addons, library and progress (as on the phone). */
@Composable
private fun SignInPanel(onClose: () -> Unit) {
    var mail by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun go() {
        if (busy || mail.isBlank() || pass.isEmpty()) return
        busy = true
        scope.launch {
            val r = runCatching { Core.account.login(mail.trim(), pass) }
            if (r.isFailure) { busy = false; Core.platform.toast("Sign-in failed: ${r.exceptionOrNull()?.message}", long = true); return@launch }
            pass = ""
            val sync = runCatching { app.kinostash.android.data.AccountSync.afterSignIn() }.getOrNull()
            Core.platform.toast(sync?.let { "Signed in. ${it.addonsImported} addons and ${it.libraryImported} titles brought in" } ?: "Signed in", long = true)
            busy = false
            onClose()
        }
    }
    SidePanel("Sign in to Stremio", onClose = onClose) {
        item { Text("Your Stremio library, watched progress and addons come with you.", color = Muted, fontSize = 14.sp) }
        item {
            OutlinedTextField(mail, { mail = it }, Modifier.fillMaxWidth().remoteKeys(), singleLine = true, label = { Text("Email") },
                keyboardOptions = nextField(KeyboardType.Email), colors = fieldColors())
        }
        item {
            OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth().remoteKeys(), singleLine = true, label = { Text("Password") },
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = lastField(KeyboardType.Password), keyboardActions = submit(true, ::go), colors = fieldColors())
        }
        item {
            Spacer(Modifier.height(6.dp))
            TvButton(if (busy) "Signing in…" else "Sign in", primary = true, onClick = ::go)
        }
    }
}

@Composable
internal fun AddAddonPanel(onClose: () -> Unit) {
    var url by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun add() {
        if (busy || url.isBlank()) return
        busy = true
        scope.launch {
            val r = runCatching { Core.addons.install(url.trim()) }
            busy = false
            Core.platform.toast(r.map { "Added ${it.name}" }.getOrElse { "Couldn't add it: ${it.message}" })
            if (r.isSuccess) onClose()
        }
    }
    SidePanel("Add an addon", onClose = onClose) {
        item { Text("Easier from your phone or computer: addons added to your Stremio account arrive here when you sign in.", color = Muted, fontSize = 14.sp) }
        item {
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth().remoteKeys(), singleLine = true, label = { Text("Addon link") },
                keyboardOptions = lastField(KeyboardType.Uri), keyboardActions = submit(true, ::add), colors = fieldColors())
        }
        item { TvButton(if (busy) "Adding…" else "Add", primary = true, onClick = ::add) }
    }
}

/** Connect a debrid service with its API key (checked with the service, then Torrentio is set up with it). */
@Composable
private fun DebridPanel(onClose: () -> Unit) {
    var service by remember { mutableStateOf(app.kinostash.android.data.DebridService.REAL_DEBRID) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun connect() {
        if (busy || key.isBlank()) return
        busy = true
        scope.launch {
            runCatching { app.kinostash.android.data.Debrid.connect(service, key) }
                .onSuccess { Core.platform.toast("Connected ${service.label}"); onClose() }
                .onFailure { error = it.message }
            busy = false
        }
    }
    SidePanel("Debrid service", onClose = onClose) {
        item { Text("Pick your service and type its API key (find it at ${service.keyPage.removePrefix("https://")}).", color = Muted, fontSize = 14.sp) }
        items(app.kinostash.android.data.DebridService.entries, key = { it.name }) { s -> PanelRow(s.label, selected = s == service) { service = s; error = null } }
        item {
            OutlinedTextField(key, { key = it; error = null }, Modifier.fillMaxWidth().remoteKeys(), singleLine = true, label = { Text("${service.label} API key") },
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = lastField(KeyboardType.Password), keyboardActions = submit(true, ::connect), colors = fieldColors())
        }
        error?.let { e -> item { Text(e, color = Color(0xFFFFB74D), fontSize = 14.sp) } }
        item { TvButton(if (busy) "Checking…" else "Connect", primary = true, onClick = ::connect) }
    }
}

/** Add a person by name; they're picked from "Who's watching?" (or the menu's profile badge). */
@Composable
private fun AddProfilePanel(onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    fun add() {
        if (name.isBlank()) return
        val p = Core.profiles.add(name)
        Core.platform.toast("Added ${p.name}. Pick them from Who's watching.")
        onClose()
    }
    SidePanel("Add a person", onClose = onClose) {
        item { Text("Their name (each person gets their own progress, history and My List).", color = Muted, fontSize = 14.sp) }
        item { OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth().remoteKeys(), singleLine = true, label = { Text("Name") }, keyboardOptions = lastField(), keyboardActions = submit(true, ::add), colors = fieldColors()) }
        item { TvButton("Add", primary = true, onClick = ::add) }
    }
}

/** A code to type on the phone; the phone signs this TV in and links the two. */
@Composable
internal fun PairPanel(onClose: () -> Unit) {
    val state by app.kinostash.android.data.TvLink.tvPairing.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { app.kinostash.android.data.TvLink.startTvPairing() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { app.kinostash.android.data.TvLink.stopTvPairing() } }
    SidePanel("Sign in with your phone", onClose = onClose) {
        when (val st = state) {
            null, is app.kinostash.android.data.TvLink.TvPairing.Waiting -> {
                item { Text("On your phone or computer, open Kinostash › Settings › Profiles & Stremio account › Your TV, and type:", color = Muted, fontSize = 15.sp) }
                item {
                    Text(
                        (st as? app.kinostash.android.data.TvLink.TvPairing.Waiting)?.code?.let { app.kinostash.android.data.TvLink.pretty(it) } ?: "…",
                        color = Color.White, fontSize = 52.sp, fontWeight = FontWeight.Black, letterSpacing = 6.sp,
                        modifier = Modifier.padding(vertical = 18.dp),
                    )
                }
                item { Text("This TV gets the phone's Stremio account (or its addons) and debrid service. The code works for 10 minutes.", color = Muted, fontSize = 14.sp) }
                item { TvButton("New code") { app.kinostash.android.data.TvLink.startTvPairing() } }
            }
            is app.kinostash.android.data.TvLink.TvPairing.Applying -> item { Text("Signing in from ${st.from}…", color = Color.White, fontSize = 20.sp) }
            is app.kinostash.android.data.TvLink.TvPairing.Done -> {
                item { Text("Done", color = Accent, fontSize = 26.sp, fontWeight = FontWeight.Bold) }
                item { Text(st.summary, color = Color.White, fontSize = 16.sp) }
                item { Text("${st.from} can now Play on TV and work as a remote while Kinostash is open here.", color = Muted, fontSize = 14.sp) }
                item { TvButton("Close", primary = true) { onClose() } }
            }
            is app.kinostash.android.data.TvLink.TvPairing.Failed -> {
                item { Text(st.message, color = Color(0xFFFFB74D), fontSize = 16.sp) }
                item { TvButton("New code", primary = true) { app.kinostash.android.data.TvLink.startTvPairing() } }
            }
        }
    }
}
