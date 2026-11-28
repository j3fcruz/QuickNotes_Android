package com.patronhubdevs.quicknotes.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 4dp spacing scale. Use these instead of literal dp values so every screen shares one rhythm. */
object Space {
    val x1 = 4.dp; val x2 = 8.dp; val x3 = 12.dp; val x4 = 16.dp; val x5 = 20.dp; val x6 = 24.dp; val x8 = 32.dp; val x12 = 48.dp
    /** Minimum interactive size (Android accessibility guideline). */
    val touch = 48.dp
    /** Readable content width on tablets / landscape; forms and settings are centred at this width. */
    val contentMaxWidth = 640.dp
}

/** Radii: 8 (chips, small), 12 (fields, buttons, cards), 16 (sheets, dialogs). Deliberately modest. */
object QnShapes {
    val small = RoundedCornerShape(8.dp); val medium = RoundedCornerShape(12.dp); val large = RoundedCornerShape(16.dp)
    val material = Shapes(extraSmall = RoundedCornerShape(4.dp), small = small, medium = medium, large = large, extraLarge = RoundedCornerShape(24.dp))
}

/** Semantic status colours that Material 3 does not provide. Always pair with an icon or text (never colour alone). */
@Immutable
class ExtraColors(
    val success: Color, val onSuccess: Color, val successContainer: Color, val onSuccessContainer: Color,
    val warning: Color, val onWarning: Color, val warningContainer: Color, val onWarningContainer: Color,
    val info: Color, val onInfo: Color, val infoContainer: Color, val onInfoContainer: Color,
)

internal val LightExtra = ExtraColors(
    Color(0xFF15803D), Color.White, Color(0xFFDCFCE7), Color(0xFF14532D),
    Color(0xFFB45309), Color.White, Color(0xFFFEF3C7), Color(0xFF78350F),
    Color(0xFF0369A1), Color.White, Color(0xFFE0F2FE), Color(0xFF0C4A6E),
)
internal val DarkExtra = ExtraColors(
    Color(0xFF4ADE80), Color(0xFF052E16), Color(0xFF12301F), Color(0xFFBBF7D0),
    Color(0xFFFBBF24), Color(0xFF3B2503), Color(0xFF3A2A0A), Color(0xFFFDE68A),
    Color(0xFF38BDF8), Color(0xFF082F49), Color(0xFF0D2A40), Color(0xFFBAE6FD),
)

internal val LocalExtraColors = staticCompositionLocalOf { LightExtra }
/** True when the user disabled system animations (animator duration scale 0): components then skip motion. */
val LocalReducedMotion = staticCompositionLocalOf { false }

/** True when the app's own theme (not the system's) is dark; use for per-content colours such as note backgrounds. */
val LocalIsDark = staticCompositionLocalOf { false }
@Composable @ReadOnlyComposable fun isAppDark(): Boolean = LocalIsDark.current

val MaterialTheme.extra: ExtraColors @Composable @ReadOnlyComposable get() = LocalExtraColors.current
