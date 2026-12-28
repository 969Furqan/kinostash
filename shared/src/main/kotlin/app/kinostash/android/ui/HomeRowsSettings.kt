package app.kinostash.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kinostash.android.Core
import kotlinx.coroutines.launch

/** Settings → Home rows: genre rows, and which rows show in what order. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeRowsSettings() {
    val addons by Core.addons.addons.collectAsState()
    val version = HomeRows.version
    val rows = remember(addons, version) { HomeRows.all(addons) }

    Section("Genre rows") {
        Text("Genres that get their own row on Home (and on the Movies, Series or Anime tab).", color = Muted, fontSize = 13.sp)
        listOf("movie" to "Movies", "series" to "Series", HomeTabs.ANIME to "Anime").forEach { (type, label) ->
            val src = remember(addons, type) { HomeTabs.genreCatalog(addons, type) } ?: return@forEach
            val on = remember(version, type) { HomeRows.genres(type) }
            Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HomeTabs.visibleGenres(src.second).forEach { g ->
                    FilterChip(
                        selected = g in on, onClick = { HomeRows.setGenre(type, g, g !in on) }, label = { Text(g) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentDim),
                    )
                }
            }
        }
    }
    Section("Rows") {
        Text(
            "Switch rows on or off and change their order. \"Continue watching\" always comes first. " +
                "Rows from addons you install appear here too.",
            color = Muted, fontSize = 13.sp,
        )
        rows.forEachIndexed { i, r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.title(""), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${if (r.type.isEmpty()) "Movies & series" else HomeRows.typeLabel(r.type)} · ${r.source}",
                        color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(enabled = i > 0, onClick = { HomeRows.move(rows, r, up = true) }) { Icon(Icons.Outlined.KeyboardArrowUp, "Move up") }
                IconButton(enabled = i < rows.lastIndex, onClick = { HomeRows.move(rows, r, up = false) }) { Icon(Icons.Outlined.KeyboardArrowDown, "Move down") }
                Switch(
                    checked = HomeRows.isOn(r), onCheckedChange = { HomeRows.setOn(r, it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = Accent),
                )
            }
        }
        OutlinedButton(onClick = { HomeRows.reset() }) { Text("Reset rows and genres", maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

const val KITSU_URL = "https://anime-kitsu.strem.fun/manifest.json"

/** Whether the prompt to install Kitsu is there. (Once it's done, it stays until it's out of sight: gone at once, it would pull the page up under your finger.) */
object AnimePrompt {
    internal val keep = appState { mutableStateOf(false) }
    fun shows(tab: String, addons: List<app.kinostash.android.data.Addon>) = tab == HomeTabs.ANIME && addons.isNotEmpty() && (keep.value || !HomeTabs.hasAnimeCatalogs(addons))
}

/** On the Anime tab while no anime catalog is installed: one tap adds Kitsu's. */
@Composable
fun AnimeCatalogPrompt(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val addons by Core.addons.addons.collectAsState()
    val done = HomeTabs.hasAnimeCatalogs(addons)
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { AnimePrompt.keep.value = false } }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface2).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (done) "Anime Kitsu is installed" else "More anime", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(if (done) "Trending and top-rated anime are in the rows below." else "Install Anime Kitsu for trending and top-rated anime.", color = Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.width(12.dp))
        Button(modifier = Modifier.capWidth(), 
            enabled = !busy && !done,
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205)),
            onClick = {
                busy = true; AnimePrompt.keep.value = true
                scope.launch {
                    val res = runCatching { Core.addons.install(KITSU_URL) }
                    if (res.isFailure) AnimePrompt.keep.value = false
                    Core.platform.toast(res.fold({ "Installed ${it.name}" }, { "Couldn't install Anime Kitsu: ${it.message}" }))
                    busy = false
                }
            },
        ) { Text(if (done) "Installed" else if (busy) "Installing…" else "Install", maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

private data class Recommended(val id: String, val name: String, val about: String, val url: String)

/** Catalog addons worth having for Home: one tap installs them. */
private val RECOMMENDED = listOf(
    Recommended(
        "tmdb-addon", "The Movie Database (TMDB)", "Trending and latest releases (movies and series).",
        "https://94c8cb9f702d-tmdb-addon.baby-beamup.club/manifest.json",
    ),
    Recommended(
        "pw.ers.netflix-catalog", "Streaming Catalogs", "What's on Netflix, Disney+, Prime Video, HBO Max and Apple TV+.",
        "https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club/manifest.json",
    ),
    Recommended("community.anime.kitsu", "Anime Kitsu", "Trending, airing and top-rated anime.", KITSU_URL),
    Recommended(
        "community.trakt-tv", "Trakt", "Trending and popular movies and series on Trakt.",
        "https://2ecbbd610840-trakt.baby-beamup.club/manifest.json",
    ),
)

@Composable
fun RecommendedCatalogs() {
    val scope = rememberCoroutineScope()
    val addons by Core.addons.addons.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    Section("Recommended catalogs") {
        Text("Addons that add rows to Home. Their rows can be switched off or reordered in Settings → Home rows.", color = Muted, fontSize = 13.sp)
        RECOMMENDED.forEach { r ->
            val installed = addons.any { it.id == r.id }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(r.about, color = Muted, fontSize = 12.sp)
                }
                Spacer(Modifier.width(8.dp))
                if (installed) Text("Installed", color = Muted, fontSize = 13.sp)
                else Button(
                    enabled = busy == null,
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A1205)),
                    onClick = {
                        busy = r.id; PageScroll.installingBelow = true
                        scope.launch {
                            val res = runCatching { Core.addons.install(r.url) }
                            Core.platform.toast(res.fold({ "Installed ${it.name}" }, { "Couldn't install ${r.name}: ${it.message}" }))
                            if (res.isFailure) PageScroll.installingBelow = false
                            busy = null
                        }
                    },
                ) { Text(if (busy == r.id) "Installing…" else "Install", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
