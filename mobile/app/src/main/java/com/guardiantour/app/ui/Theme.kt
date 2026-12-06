package com.guardiantour.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guardiantour.app.R

/** Colours from the GuardianTour prototype (Prototype/style.css), with a matching dark set. */
@Immutable
data class GtColors(
    val bg: Color,
    val surface: Color,
    val border: Color,
    val primary: Color,
    val primaryDark: Color,
    val accent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val text: Color,
    val textSecondary: Color,
    val chip: Color,
    val successBg: Color,
    val warningBg: Color,
    val dangerBg: Color,
    /** SOS button fill; white text on it stays above 4.5:1 in both modes. */
    val sos: Color,
)

private val Light = GtColors(
    bg = Color(0xFFF4F6FB), surface = Color.White, border = Color(0xFFE3E9F2),
    primary = Color(0xFF1A6D8F), primaryDark = Color(0xFF0F4B64), accent = Color(0xFFE05A3A),
    success = Color(0xFF047857), warning = Color(0xFFB45309), danger = Color(0xFFB91C1C),
    text = Color(0xFF1E293B), textSecondary = Color(0xFF5B6E8C), chip = Color(0xFFEEF2FF),
    successBg = Color(0xFFE3F7EF), warningBg = Color(0xFFFFF3E6), dangerBg = Color(0xFFFEE2E2),
    sos = Color(0xFFDC2626),
)

private val Dark = GtColors(
    bg = Color(0xFF0B1220), surface = Color(0xFF141C2B), border = Color(0xFF243044),
    primary = Color(0xFF5BB8DC), primaryDark = Color(0xFF8FD0EA), accent = Color(0xFFFF8A6B),
    success = Color(0xFF34D399), warning = Color(0xFFFBBF24), danger = Color(0xFFF87171),
    text = Color(0xFFE5EAF2), textSecondary = Color(0xFF9AA8BE), chip = Color(0xFF1E2A40),
    successBg = Color(0xFF0F2E25), warningBg = Color(0xFF33260C), dangerBg = Color(0xFF3A1416),
    sos = Color(0xFFDC2626),
)

val LocalGt = staticCompositionLocalOf { Light }

/** Kept for screens that only need the SOS colour. */
val SosRed = Color(0xFFDC2626)

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
    Font(R.font.inter_bold, FontWeight.ExtraBold),
)

private fun typography(): Typography {
    val base = Typography()
    fun TextStyle.inter() = copy(fontFamily = Inter)
    return Typography(
        displayLarge = base.displayLarge.inter(), displayMedium = base.displayMedium.inter(), displaySmall = base.displaySmall.inter(),
        headlineLarge = base.headlineLarge.inter(), headlineMedium = base.headlineMedium.inter(),
        headlineSmall = base.headlineSmall.inter().copy(fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.inter().copy(fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.inter().copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
        titleSmall = base.titleSmall.inter().copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.inter(), bodyMedium = base.bodyMedium.inter(), bodySmall = base.bodySmall.inter(),
        labelLarge = base.labelLarge.inter().copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.inter(), labelSmall = base.labelSmall.inter(),
    )
}

@Composable
fun GuardianTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val g = if (dark) Dark else Light
    val scheme = if (dark) {
        darkColorScheme(
            primary = g.primary, onPrimary = Color(0xFF062433), secondary = g.accent, error = g.danger,
            background = g.bg, surface = g.surface, onBackground = g.text, onSurface = g.text,
            onSurfaceVariant = g.textSecondary, outline = g.border, outlineVariant = g.border,
            surfaceContainer = g.surface, surfaceContainerHigh = g.surface, primaryContainer = g.chip,
        )
    } else {
        lightColorScheme(
            primary = g.primary, onPrimary = Color.White, secondary = g.accent, error = g.danger,
            background = g.bg, surface = g.surface, onBackground = g.text, onSurface = g.text,
            onSurfaceVariant = g.textSecondary, outline = g.border, outlineVariant = g.border,
            surfaceContainer = g.surface, surfaceContainerHigh = g.surface, primaryContainer = g.chip,
        )
    }
    CompositionLocalProvider(LocalGt provides g) {
        MaterialTheme(
            colorScheme = scheme,
            typography = typography(),
            shapes = Shapes(
                small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp),
            ),
            content = content,
        )
    }
}
