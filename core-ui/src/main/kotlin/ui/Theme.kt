package com.patronhubdevs.quicknotes.ui

import android.app.Activity
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

// Palette follows the PatronHubDevs design: cool off-white / deep-navy surfaces, one strong blue accent.
private val Light = lightColorScheme(
    primary = Color(0xFF1F4FD8), onPrimary = Color.White, primaryContainer = Color(0xFFDCE6FF), onPrimaryContainer = Color(0xFF0B2A7A),
    secondary = Color(0xFF2563EB), onSecondary = Color.White, secondaryContainer = Color(0xFFDCE6FF), onSecondaryContainer = Color(0xFF0B2A7A),
    tertiary = Color(0xFF0E7490), onTertiary = Color.White, inverseSurface = Color(0xFF1E293B), inverseOnSurface = Color(0xFFF1F5F9), inversePrimary = Color(0xFF9DB8FF),
    background = Color(0xFFF5F7FA), surface = Color.White, onBackground = Color(0xFF0F172A), onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFEEF2F8), onSurfaceVariant = Color(0xFF4B5873), outline = Color(0xFF8793AB), outlineVariant = Color(0xFFDDE3EE),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFFCE4E2), onErrorContainer = Color(0xFF5C0F0A),
    surfaceContainer = Color(0xFFF0F3F9), surfaceContainerHigh = Color(0xFFE9EDF5),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF3D78F2), onPrimary = Color.White, primaryContainer = Color(0xFF16306E), onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFF6BA2FF), onSecondary = Color(0xFF06193F), secondaryContainer = Color(0xFF1B3270), onSecondaryContainer = Color(0xFFD6E3FF),
    tertiary = Color(0xFF38BDF8), onTertiary = Color(0xFF05263A), inverseSurface = Color(0xFFE2E8F5), inverseOnSurface = Color(0xFF0F172A), inversePrimary = Color(0xFF1F4FD8),
    background = Color(0xFF090F1E), surface = Color(0xFF0E1630), onBackground = Color(0xFFE8EEFA), onSurface = Color(0xFFE8EEFA),
    surfaceVariant = Color(0xFF141E3A), onSurfaceVariant = Color(0xFFA3B0CB), outline = Color(0xFF6B7899), outlineVariant = Color(0xFF1F2A4A),
    error = Color(0xFFFF8A80), onError = Color(0xFF3B0907), errorContainer = Color(0xFF4A1512), onErrorContainer = Color(0xFFFFDAD6),
    surfaceContainer = Color(0xFF111A36), surfaceContainerHigh = Color(0xFF17213F),
)

/** Display / Headline / Title / Body / Label (+ caption = bodySmall / labelSmall). Weights and line heights are fixed here, never per screen. */
val QnTypography = Typography(
    displaySmall = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.2.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.2.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.3.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
)

@Composable
private fun rememberReducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** @param mode 0 system, 1 light, 2 dark */
@Composable
fun QuickNotesTheme(mode: Int, content: @Composable () -> Unit) {
    val dark = when (mode) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        // Edge-to-edge: bars are transparent (enableEdgeToEdge in the Activity); only the icon contrast follows OUR theme, which can differ from the system's.
        val window = (view.context as? Activity)?.window
        if (window != null) WindowCompat.getInsetsController(window, view).let { it.isAppearanceLightStatusBars = !dark; it.isAppearanceLightNavigationBars = !dark }
    }
    CompositionLocalProvider(LocalExtraColors provides (if (dark) DarkExtra else LightExtra), LocalIsDark provides dark, LocalReducedMotion provides rememberReducedMotion()) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, typography = QnTypography, shapes = QnShapes.material, content = content)
    }
}
