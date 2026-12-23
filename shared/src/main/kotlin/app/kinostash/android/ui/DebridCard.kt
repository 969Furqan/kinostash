package app.kinostash.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import app.kinostash.android.data.Debrid
import app.kinostash.android.data.DebridAccount
import app.kinostash.android.data.DebridService
import kotlinx.coroutines.launch

/**
 * Settings › Addons: connect a debrid account with its key. Kinostash checks the key, then sets up
 * Torrentio with it (copies the service already has start instantly); no addon website needed.
 */
@Composable
internal fun DebridCard() {
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf(Debrid.service) }
    var account by remember { mutableStateOf<DebridAccount?>(null) }
    var service by remember { mutableStateOf(Debrid.service ?: DebridService.REAL_DEBRID) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Section("Debrid service") {
        val c = connected
        if (c != null) {
            Text("${c.label}" + (Debrid.user?.let { " · $it" } ?: ""), fontWeight = FontWeight.SemiBold)
            Text(
                account?.statusLine() ?: "Connected with key ${Debrid.masked(Debrid.key)}. Torrentio shows the copies ${c.label} has ready; they start instantly.",
                color = Muted, fontSize = 13.sp,
            )
            error?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFFFB74D), fontSize = 13.sp) }
            ButtonPair(gap = 10.dp) {
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true; error = null
                    scope.launch {
                        runCatching { Debrid.check(c, Debrid.key.orEmpty()) }.onSuccess { account = it }.onFailure { error = it.message }
                        busy = false
                    }
                }) { Text(if (busy) "Checking…" else "Check account", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch { Debrid.disconnect(); connected = null; account = null; busy = false; Core.platform.toast("Disconnected ${c.label}") }
                }) { Text("Disconnect", color = Accent, maxLines = 1) }
            }
            return@Section
        }
        Text(
            "Have Real-Debrid, AllDebrid, Premiumize or TorBox? Paste its API key: copies it already has start instantly at full speed, with no peers needed.",
            color = Muted, fontSize = 13.sp,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DebridService.entries.forEach { s ->
                FilterChip(s == service, { service = s; error = null }, { Text(s.label) }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim))
            }
        }
        val ready = key.isNotBlank() && !busy
        val connect: () -> Unit = {
            busy = true; error = null
            scope.launch {
                runCatching { Debrid.connect(service, key) }
                    .onSuccess { account = it; connected = service; key = ""; Core.platform.toast("Connected ${service.label}") }
                    .onFailure { error = it.message ?: "Couldn't connect" }
                busy = false
            }
        }
        OutlinedTextField(
            key, { key = it; error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = lastField(androidx.compose.ui.text.input.KeyboardType.Password), keyboardActions = submit(ready, connect),
            placeholder = { Text("${service.label} API key", maxLines = 1) },
            visualTransformation = PasswordVisualTransformation(),
            isError = error != null,
            supportingText = error?.let { e -> { Text(e) } },
        )
        ButtonPair(gap = 10.dp) {
            Button(enabled = ready, colors = ButtonDefaults.buttonColors(containerColor = Accent), onClick = connect) {
                Text(if (busy) "Checking…" else "Connect", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = { Core.platform.openUrl(service.keyPage) }) { Text("Get your key", color = Accent, maxLines = 1) }
        }
    }
}
