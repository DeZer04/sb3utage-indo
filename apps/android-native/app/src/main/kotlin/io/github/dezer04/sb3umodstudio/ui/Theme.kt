package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** The site's colour tokens (docs/assets/site.css + docs/modstudio/studio.css), light and dark. */
@Immutable
data class StudioColors(
    val bg: Color, val paper: Color, val ink: Color, val muted: Color, val line: Color,
    val crimson: Color, val crimsonInk: Color, val crimsonWash: Color, val gold: Color, val ok: Color, val warn: Color,
    val surface2: Color, val hover: Color,
    // the 3D stage (same in both themes)
    val stage: Color = Color(0xFF1C1714), val stage2: Color = Color(0xFF3A2A20), val onStage: Color = Color(0xFFF2ECE6),
    val onStageMuted: Color = Color(0xFFD3C7BA), val highlight: Color = Color(0xFFFFD34D),
)

val LightStudio = StudioColors(
    bg = Color(0xFFF3F4F6), paper = Color(0xFFFFFFFF), ink = Color(0xFF15171C), muted = Color(0xFF5A606B), line = Color(0xFFDCDFE5),
    crimson = Color(0xFFB3202A), crimsonInk = Color(0xFFFFFFFF), crimsonWash = Color(0xFFF9E3E4), gold = Color(0xFF946818),
    ok = Color(0xFF1D7A4B), warn = Color(0xFF9A5A00), surface2 = Color(0xFFF7F7F9), hover = Color(0x12B3202A),
)
val DarkStudio = StudioColors(
    bg = Color(0xFF111216), paper = Color(0xFF1A1C22), ink = Color(0xFFE9EAEE), muted = Color(0xFF9AA0AB), line = Color(0xFF2B2E36),
    crimson = Color(0xFFFF5A62), crimsonInk = Color(0xFF1A0B0C), crimsonWash = Color(0xFF36191C), gold = Color(0xFFD9A74B),
    ok = Color(0xFF4CC38A), warn = Color(0xFFE0A34A), surface2 = Color(0xFF20232A), hover = Color(0x1AFF5A62),
)

val LocalStudio = staticCompositionLocalOf { LightStudio }

/** "": follow the system, "light", "dark" (the web studio's sb3ums.theme values) */
@Composable
fun StudioTheme(mode: String = "", content: @Composable () -> Unit) {
    val dark = when (mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val c = if (dark) DarkStudio else LightStudio
    val scheme = if (dark) darkColorScheme(
        primary = c.crimson, onPrimary = c.crimsonInk, primaryContainer = c.crimsonWash, background = c.bg, onBackground = c.ink,
        surface = c.paper, onSurface = c.ink, surfaceVariant = c.surface2, onSurfaceVariant = c.muted, outline = c.line,
        secondary = c.gold, error = c.crimson,
    ) else lightColorScheme(
        primary = c.crimson, onPrimary = c.crimsonInk, primaryContainer = c.crimsonWash, background = c.bg, onBackground = c.ink,
        surface = c.paper, onSurface = c.ink, surfaceVariant = c.surface2, onSurfaceVariant = c.muted, outline = c.line,
        secondary = c.gold, error = c.crimson,
    )
    androidx.compose.runtime.CompositionLocalProvider(LocalStudio provides c) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
