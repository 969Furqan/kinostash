package app.kinostash.android.ui

import androidx.compose.ui.unit.em
import androidx.compose.runtime.getValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.kinostash.android.Core

/** An accent colour you can pick in Settings → General → Appearance. */
enum class AccentColor(val label: String, val color: Color) {
    AMBER("Amber", Color(0xFFFFB547)),     // the original: film-reel gold
    CORAL("Coral", Color(0xFFFF7A66)),
    ROSE("Rose", Color(0xFFFF6FA8)),
    VIOLET("Violet", Color(0xFFB39DFF)),
    BLUE("Blue", Color(0xFF6FB6FF)),
    TEAL("Teal", Color(0xFF4FD1C5)),
    GREEN("Green", Color(0xFF7BD88F)),
    LIME("Lime", Color(0xFFC6E26B)),
    SAND("Sand", Color(0xFFE6C9A2)),
}

/** The background shades: [bg] behind everything, cards on [surface1], raised parts on [surface2]. */
enum class BackgroundStyle(val label: String, val description: String, val bg: Color, val surface1: Color, val surface2: Color, val muted: Color) {
    DARK("Dark", "Soft charcoal", Color(0xFF0E0F13), Color(0xFF17191F), Color(0xFF20232B), Color(0xFFA3A8B4)),
    BLACK("Black", "True black, saves battery on OLED screens", Color(0xFF000000), Color(0xFF0F1012), Color(0xFF1A1C20), Color(0xFFA3A8B4)),
    MIDNIGHT("Midnight", "Deep blue", Color(0xFF0A1226), Color(0xFF132039), Color(0xFF1C2B4B), Color(0xFFA9B5D0)),
    MOCHA("Mocha", "Warm brown, easy on the eyes at night", Color(0xFF14100D), Color(0xFF1F1915), Color(0xFF2A231D), Color(0xFFB8AC9F)),
    PLUM("Plum", "Deep purple", Color(0xFF120D18), Color(0xFF1C1525), Color(0xFF281E33), Color(0xFFB3A8C2)),
    FOREST("Forest", "Deep green", Color(0xFF0C130F), Color(0xFF141E18), Color(0xFF1E2B23), Color(0xFFA6B5AB)),
}

/** Ready-made looks: an accent and a background that go well together, picked in one tap. */
enum class ThemePreset(val label: String, val accent: AccentColor, val background: BackgroundStyle) {
    CINEMA("Cinema", AccentColor.AMBER, BackgroundStyle.DARK),
    OCEAN("Ocean", AccentColor.TEAL, BackgroundStyle.MIDNIGHT),
    COSY("Cosy", AccentColor.SAND, BackgroundStyle.MOCHA),
    NEON("Neon", AccentColor.ROSE, BackgroundStyle.BLACK),
    DUSK("Dusk", AccentColor.VIOLET, BackgroundStyle.PLUM),
    GROVE("Grove", AccentColor.LIME, BackgroundStyle.FOREST),
    ;
    val selected: Boolean get() = Appearance.accent == accent && Appearance.background == background
    fun apply() { Appearance.accent = accent; Appearance.background = background }
}

/** Text size across the app, on top of the system's own setting. */
enum class TextSize(val label: String, val scale: Float) {
    DEFAULT("Default", 1f), LARGE("Large", 1.12f), LARGEST("Extra large", 1.25f),
}

/** The current look. Changing it recolours the whole app at once (colours below are read from here). */
object Appearance {
    private val prefs by lazy { Core.platform.prefs("appearance") }
    private val accentState = appState { mutableStateOf(AccentColor.AMBER) }
    private val backgroundState = appState { mutableStateOf(BackgroundStyle.DARK) }
    private val textSizeState = appState { mutableStateOf(TextSize.DEFAULT) }
    private val contrastState = appState { mutableStateOf(false) }
    private val titleTintState = appState { mutableStateOf(true) }
    private val reduceMotionState = appState { mutableStateOf(false) }
    private val boldTextState = appState { mutableStateOf(false) }
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            accentState.value = AccentColor.entries.find { it.name == prefs.getString("accent", null) } ?: AccentColor.AMBER
            backgroundState.value = BackgroundStyle.entries.find { it.name == prefs.getString("background", null) } ?: BackgroundStyle.DARK
            textSizeState.value = TextSize.entries.find { it.name == prefs.getString("text_size", null) } ?: TextSize.DEFAULT
            contrastState.value = prefs.getBoolean("high_contrast", false)
            titleTintState.value = prefs.getBoolean("title_tint", true)
            reduceMotionState.value = prefs.getBoolean("reduce_motion", false)
            boldTextState.value = prefs.getBoolean("bold_text", false)
        }.onFailure { loaded = false } // Core not ready yet (e.g. very early): try again later
    }

    var accent: AccentColor
        get() { load(); return accentState.value }
        set(v) { accentState.value = v; runCatching { prefs.edit().putString("accent", v.name).apply() } }

    var background: BackgroundStyle
        get() { load(); return backgroundState.value }
        set(v) { backgroundState.value = v; runCatching { prefs.edit().putString("background", v.name).apply() } }

    var textSize: TextSize
        get() { load(); return textSizeState.value }
        set(v) { textSizeState.value = v; runCatching { prefs.edit().putString("text_size", v.name).apply() } }

    /** Brighter secondary text and more distinct cards, for reading from a distance or in sunlight. */
    var highContrast: Boolean
        get() { load(); return contrastState.value }
        set(v) { contrastState.value = v; runCatching { prefs.edit().putBoolean("high_contrast", v).apply() } }

    /** Title pages take a colour from their own artwork (backdrop glow and Play button). */
    var titleTint: Boolean
        get() { load(); return titleTintState.value }
        set(v) { titleTintState.value = v; runCatching { prefs.edit().putBoolean("title_tint", v).apply() } }

    /** Ordinary text a step heavier (medium instead of regular), for small or dim screens. */
    var boldText: Boolean
        get() { load(); return boldTextState.value }
        set(v) { boldTextState.value = v; runCatching { prefs.edit().putBoolean("bold_text", v).apply() } }

    /** Pages swap with a short fade instead of sliding and zooming (for anyone motion bothers). */
    var reduceMotion: Boolean
        get() { load(); return reduceMotionState.value }
        set(v) { reduceMotionState.value = v; runCatching { prefs.edit().putBoolean("reduce_motion", v).apply() } }
}

/** Secondary text in high contrast: near-white, still a step below the main text. */
private val HighContrastMuted = Color(0xFFD9DCE3)

/**
 * The colours on screen right now. While the theme changes they glide from the old shades to the
 * new ones (set by [KinostashTheme]); before the theme is first shown they are the targets.
 */
private object Live {
    val accent = appState { mutableStateOf<Color?>(null) }
    val bg = appState { mutableStateOf<Color?>(null) }
    val surface1 = appState { mutableStateOf<Color?>(null) }
    val surface2 = appState { mutableStateOf<Color?>(null) }
    val muted = appState { mutableStateOf<Color?>(null) }
}

private fun targetSurface1() = Appearance.background.let { if (Appearance.highContrast) lerp(it.surface1, Color.White, 0.04f) else it.surface1 }
private fun targetSurface2() = Appearance.background.let { if (Appearance.highContrast) lerp(it.surface2, Color.White, 0.10f) else it.surface2 }
private fun targetMuted() = if (Appearance.highContrast) HighContrastMuted else Appearance.background.muted

/** A page's own accent (a title page tinted from its artwork); null elsewhere. */
val LocalPageAccent = androidx.compose.runtime.compositionLocalOf<Color?> { null }

val Accent: Color @Composable get() = LocalPageAccent.current ?: AppAccent
/** The app-wide accent, ignoring any page's own colour (for code outside composition). */
val AppAccent: Color get() = Live.accent.value ?: Appearance.accent.color
/** The accent toned down for selected chips and other filled backgrounds. */
val AccentDim: Color @Composable get() = lerp(Surface2, Accent, 0.45f)
val Bg: Color get() = Live.bg.value ?: Appearance.background.bg
val Surface1: Color get() = Live.surface1.value ?: targetSurface1()
val Surface2: Color get() = Live.surface2.value ?: targetSurface2()
val Muted: Color get() = Live.muted.value ?: targetMuted()
/** Light grey text over pictures, made white in high contrast. */
val Color.orWhiteInContrast: Color get() = if (Appearance.highContrast) Color.White else this
/** Hints a step quieter than [Muted] (counts, shortcut hints); full [Muted] in high contrast. */
val MutedFaint: Color get() = if (Appearance.highContrast) Muted else Muted.copy(alpha = 0.65f)

/**
 * Material's type scale with each style's line spacing as a proportion of its size rather than a
 * fixed amount, so a smaller caption (most text sets its own size) gets snug, even lines instead
 * of inheriting the 24 sp spacing of 16 sp body text.
 */
private val ProportionalType: androidx.compose.material3.Typography = androidx.compose.material3.Typography().run {
    fun androidx.compose.ui.text.TextStyle.prop() =
        if (fontSize.isSp && lineHeight.isSp) copy(lineHeight = (lineHeight.value / fontSize.value).coerceAtMost(1.45f).em) else this
    copy(
        displayLarge = displayLarge.prop(), displayMedium = displayMedium.prop(), displaySmall = displaySmall.prop(),
        headlineLarge = headlineLarge.prop(), headlineMedium = headlineMedium.prop(), headlineSmall = headlineSmall.prop(),
        titleLarge = titleLarge.prop(), titleMedium = titleMedium.prop(), titleSmall = titleSmall.prop(),
        bodyLarge = bodyLarge.prop(), bodyMedium = bodyMedium.prop(), bodySmall = bodySmall.prop(),
        labelLarge = labelLarge.prop(), labelMedium = labelMedium.prop(), labelSmall = labelSmall.prop(),
    )
}

/**
 * [ProportionalType] with regular text a step heavier (Bolder text); heavier styles stay as they are.
 * Medium on Android (Roboto has it); semibold elsewhere, as Windows' Segoe UI has no medium and would
 * fall back to regular.
 */
private val BolderType: androidx.compose.material3.Typography = ProportionalType.run {
    val heavier = if (System.getProperty("java.vm.name").orEmpty().contains("Dalvik", ignoreCase = true)) androidx.compose.ui.text.font.FontWeight.Medium
        else androidx.compose.ui.text.font.FontWeight.SemiBold
    fun androidx.compose.ui.text.TextStyle.b() =
        if ((fontWeight?.weight ?: 400) < heavier.weight) copy(fontWeight = heavier) else this
    copy(
        displayLarge = displayLarge.b(), displayMedium = displayMedium.b(), displaySmall = displaySmall.b(),
        headlineLarge = headlineLarge.b(), headlineMedium = headlineMedium.b(), headlineSmall = headlineSmall.b(),
        titleLarge = titleLarge.b(), titleMedium = titleMedium.b(), titleSmall = titleSmall.b(),
        bodyLarge = bodyLarge.b(), bodyMedium = bodyMedium.b(), bodySmall = bodySmall.b(),
        labelLarge = labelLarge.b(), labelMedium = labelMedium.b(), labelSmall = labelSmall.b(),
    )
}

/** Give [content] its own accent colour (null keeps the app's): text, icons and Material controls. */
@Composable
fun PageAccent(color: Color?, content: @Composable () -> Unit) {
    // One structure whether or not there's a colour yet, so the page keeps its state (scroll
    // position) when the colour arrives.
    val color = color ?: AppAccent
    val base = MaterialTheme.colorScheme
    val s2 = Surface2
    val scheme = remember(base, color, s2) {
        base.copy(
            primary = color, onPrimary = lerp(color, Color.Black, 0.85f), tertiary = color, surfaceTint = color,
            primaryContainer = lerp(s2, color, 0.45f),
            secondaryContainer = lerp(s2, color, 0.18f), onSecondaryContainer = lerp(Color.White, color, 0.35f),
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalPageAccent provides color) {
        MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, content = content)
    }
}

@Composable
fun KinostashTheme(content: @Composable () -> Unit) {
    val hc = Appearance.highContrast
    // Changing the accent, background or contrast fades the whole app over a moment.
    val spec = androidx.compose.animation.core.tween<Color>(450)
    val accent by androidx.compose.animation.animateColorAsState(Appearance.accent.color, spec, label = "accent")
    val bg by androidx.compose.animation.animateColorAsState(Appearance.background.bg, spec, label = "bg")
    val s1 by androidx.compose.animation.animateColorAsState(targetSurface1(), spec, label = "surface1")
    val s2 by androidx.compose.animation.animateColorAsState(targetSurface2(), spec, label = "surface2")
    val muted by androidx.compose.animation.animateColorAsState(targetMuted(), spec, label = "muted")
    androidx.compose.runtime.SideEffect {
        Live.accent.value = accent; Live.bg.value = bg; Live.surface1.value = s1; Live.surface2.value = s2; Live.muted.value = muted
    }
    val scheme = remember(accent, bg, s1, s2, muted, hc) {
        darkColorScheme(
            primary = accent,
            onPrimary = lerp(accent, Color.Black, 0.85f),
            secondary = Color(0xFF8FC7FF),
            background = bg,
            surface = s1,
            surfaceVariant = s2,
            surfaceContainer = s1,
            surfaceContainerHigh = s2,
            onBackground = if (hc) Color.White else Color(0xFFECEDEF),
            onSurface = if (hc) Color.White else Color(0xFFECEDEF),
            onSurfaceVariant = muted,
            // Material's defaults for these are purple greys: tie them to the chosen palette instead
            // (tonal buttons, menus, sheets, dialogs and elevated cards use them).
            primaryContainer = lerp(s2, accent, 0.45f),
            onPrimaryContainer = Color.White,
            secondaryContainer = lerp(s2, accent, 0.18f),
            onSecondaryContainer = lerp(Color.White, accent, 0.35f),
            tertiary = accent,
            surfaceTint = accent,
            surfaceDim = bg,
            surfaceBright = lerp(s2, Color.White, 0.06f),
            surfaceContainerLowest = bg,
            surfaceContainerLow = lerp(bg, s1, 0.5f),
            surfaceContainerHighest = lerp(s2, Color.White, 0.04f),
            outline = lerp(muted, s2, 0.4f),
            outlineVariant = lerp(s2, muted, 0.25f),
        ).let { if (hc) it.copy(outline = Color(0xFFB8BCC6), outlineVariant = Color(0xFF7A7F8A)) else it }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val scale = Appearance.textSize.scale
    MaterialTheme(colorScheme = scheme, typography = if (Appearance.boldText) BolderType else ProportionalType) {
        if (scale == 1f) content()
        else androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, density.fontScale * scale),
            content = content,
        )
    }
}
