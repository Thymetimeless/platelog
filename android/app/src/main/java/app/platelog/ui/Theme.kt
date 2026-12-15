package app.platelog.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Design A "Coral Pop": the web app's palette (src/style.css), light and dark. Contrast checked for WCAG AA. */
data class Palette(
    val bg: Color, val card: Color, val text: Color, val muted: Color, val line: Color,
    val accent: Color, val accent2: Color, val onAccent: Color, val gradA: Color, val gradB: Color, val danger: Color,
    val carbsBg: Color, val carbsInk: Color, val carbsBar: Color,
    val proteinBg: Color, val proteinInk: Color, val proteinBar: Color,
    val fatBg: Color, val fatInk: Color, val fatBar: Color,
    val waterBg: Color, val waterInk: Color, val peachBg: Color,
    val greenBg: Color, val violetBg: Color, val skyBg: Color,
)

val LightPalette = Palette(
    bg = Color(0xFFFFF7F2), card = Color.White, text = Color(0xFF2B2420), muted = Color(0xFF6F625A), line = Color(0xFFF0E2D9),
    accent = Color(0xFFC2410C), accent2 = Color(0xFFD6336C), onAccent = Color.White,
    gradA = Color(0xFFFF7A3D), gradB = Color(0xFFF0457A), danger = Color(0xFFC92A2A),
    carbsBg = Color(0xFFFFF1D6), carbsInk = Color(0xFF8A5A00), carbsBar = Color(0xFFF59F00),
    proteinBg = Color(0xFFFFE3E8), proteinInk = Color(0xFFA61E4D), proteinBar = Color(0xFFE64980),
    fatBg = Color(0xFFFFF6CC), fatInk = Color(0xFF7A5D00), fatBar = Color(0xFFFAB005),
    waterBg = Color(0xFFE7F0FF), waterInk = Color(0xFF1864AB), peachBg = Color(0xFFFFE8D9),
    greenBg = Color(0xFFE3F9E9), violetBg = Color(0xFFF1E9FF), skyBg = Color(0xFFDFF1FF),
)

val DarkPalette = Palette(
    bg = Color(0xFF1B1512), card = Color(0xFF261E1A), text = Color(0xFFF6EDE7), muted = Color(0xFFB8AAA0), line = Color(0xFF3A2E28),
    accent = Color(0xFFFF8A5C), accent2 = Color(0xFFFF7AA2), onAccent = Color(0xFF1B1512),
    gradA = Color(0xFFFF7A3D), gradB = Color(0xFFF0457A), danger = Color(0xFFFF6B6B),
    carbsBg = Color(0xFF3A2C10), carbsInk = Color(0xFFFFD27A), carbsBar = Color(0xFFF59F00),
    proteinBg = Color(0xFF3D1A26), proteinInk = Color(0xFFFFA8C5), proteinBar = Color(0xFFE64980),
    fatBg = Color(0xFF3A3210), fatInk = Color(0xFFFFE066), fatBar = Color(0xFFFAB005),
    waterBg = Color(0xFF142A45), waterInk = Color(0xFFA5D8FF), peachBg = Color(0xFF3B2418),
    greenBg = Color(0xFF173323), violetBg = Color(0xFF2A1F40), skyBg = Color(0xFF132C40),
)

val LocalPalette = staticCompositionLocalOf { LightPalette }

@Composable
fun PlateLogTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val p = if (dark) DarkPalette else LightPalette
    val scheme = if (dark) {
        darkColorScheme(primary = p.accent, onPrimary = p.onAccent, background = p.bg, surface = p.card, onSurface = p.text, error = p.danger)
    } else {
        lightColorScheme(primary = p.accent, onPrimary = p.onAccent, background = p.bg, surface = p.card, onSurface = p.text, error = p.danger)
    }
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
