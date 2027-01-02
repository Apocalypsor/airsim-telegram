package moe.dov.telesim.phonecontrol

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

/**
 * Colours Material has no role for. Tertiary is the violet of messages, primary the green of calls.
 */
@Immutable
internal class Palette(
    val dark: Boolean,
    val warning: Color,
    /** Background and initial of a contact's avatar, picked by name. */
    val avatars: List<Pair<Color, Color>>,
)

private val LightColors =
    lightColorScheme(
        primary = Color(0xFF0A7A40),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFC6F0D2),
        onPrimaryContainer = Color(0xFF04391D),
        secondaryContainer = Color(0xFFE3E9E5),
        onSecondaryContainer = Color(0xFF151C18),
        tertiary = Color(0xFF5A48D4),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFE4E0FF),
        onTertiaryContainer = Color(0xFF21146B),
        error = Color(0xFFB3261E),
        onError = Color.White,
        errorContainer = Color(0xFFFFDAD5),
        onErrorContainer = Color(0xFF4A0905),
        background = Color(0xFFF1F4F2),
        onBackground = Color(0xFF151C18),
        surface = Color(0xFFF1F4F2),
        onSurface = Color(0xFF151C18),
        onSurfaceVariant = Color(0xFF55605A),
        surfaceContainerLow = Color.White,
        surfaceContainer = Color.White,
        surfaceContainerHigh = Color(0xFFE3E9E5),
        surfaceContainerHighest = Color(0xFFD8E0DB),
        outline = Color(0xFF7C8881),
        outlineVariant = Color(0xFFD9E0DC),
        scrim = Color(0xFF0B120E),
    )

private val DarkColors =
    darkColorScheme(
        primary = Color(0xFF5FDB8B),
        onPrimary = Color(0xFF00391B),
        primaryContainer = Color(0xFF0C5230),
        onPrimaryContainer = Color(0xFFBBF5CD),
        secondaryContainer = Color(0xFF242C27),
        onSecondaryContainer = Color(0xFFE2E9E4),
        tertiary = Color(0xFFBEB4FF),
        onTertiary = Color(0xFF2A1C86),
        tertiaryContainer = Color(0xFF4234A3),
        onTertiaryContainer = Color(0xFFE6E1FF),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF5F120D),
        errorContainer = Color(0xFF7D1A14),
        onErrorContainer = Color(0xFFFFDAD5),
        background = Color(0xFF0C100E),
        onBackground = Color(0xFFE2E9E4),
        surface = Color(0xFF0C100E),
        onSurface = Color(0xFFE2E9E4),
        onSurfaceVariant = Color(0xFFA1ADA6),
        surfaceContainerLow = Color(0xFF171D1A),
        surfaceContainer = Color(0xFF171D1A),
        surfaceContainerHigh = Color(0xFF242C27),
        surfaceContainerHighest = Color(0xFF303933),
        outline = Color(0xFF7C8881),
        outlineVariant = Color(0xFF29312D),
        scrim = Color.Black,
    )

private val LightPalette =
    Palette(
        dark = false,
        warning = Color(0xFF855000),
        avatars =
            listOf(
                Color(0xFFC6F0D2) to Color(0xFF04391D),
                Color(0xFFE4E0FF) to Color(0xFF21146B),
                Color(0xFFFFE3BF) to Color(0xFF3D2400),
                Color(0xFFC9EBF2) to Color(0xFF06363F),
                Color(0xFFFBDCE6) to Color(0xFF4B1128),
                Color(0xFFDDE5F5) to Color(0xFF1B2C4A),
            ),
    )

private val DarkPalette =
    Palette(
        dark = true,
        warning = Color(0xFFFFBC66),
        avatars =
            listOf(
                Color(0xFF0C5230) to Color(0xFFBBF5CD),
                Color(0xFF4234A3) to Color(0xFFE6E1FF),
                Color(0xFF573800) to Color(0xFFFFE3BF),
                Color(0xFF0E4C59) to Color(0xFFC9EBF2),
                Color(0xFF6B2440) to Color(0xFFFBDCE6),
                Color(0xFF32456B) to Color(0xFFDDE5F5),
            ),
    )

/** Digits of the same width, so a running clock does not shake. */
internal const val TABULAR = "tnum"

private val Type =
    Typography(
        displaySmall = style(40, 48, FontWeight.Normal).copy(fontFeatureSettings = TABULAR),
        headlineLarge = style(32, 40, FontWeight.SemiBold),
        headlineMedium = style(26, 34, FontWeight.SemiBold),
        headlineSmall = style(22, 30, FontWeight.SemiBold),
        titleLarge = style(20, 28, FontWeight.SemiBold),
        titleMedium = style(16, 24, FontWeight.Medium),
        titleSmall = style(14, 20, FontWeight.Medium),
        bodyLarge = style(16, 24, FontWeight.Normal),
        bodyMedium = style(14, 21, FontWeight.Normal),
        bodySmall = style(13, 19, FontWeight.Normal),
        labelLarge = style(15, 20, FontWeight.Medium),
        labelMedium = style(13, 18, FontWeight.Medium),
        labelSmall = style(11, 14, FontWeight.Medium),
    )

private fun style(size: Int, line: Int, weight: FontWeight) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

internal val CardShape = RoundedRectangle(20.dp)
internal val PanelShape = RoundedRectangle(32.dp)
internal val ControlShape = Capsule()

private val LocalPalette = staticCompositionLocalOf { LightPalette }

internal val MaterialTheme.palette: Palette
    @Composable get() = LocalPalette.current

@Composable
internal fun TeleSIMTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = if (dark) DarkColors else LightColors
    CompositionLocalProvider(
        LocalPalette provides if (dark) DarkPalette else LightPalette,
        LocalContentColor provides colors.onSurface,
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = Type,
            content = content,
        )
    }
}
