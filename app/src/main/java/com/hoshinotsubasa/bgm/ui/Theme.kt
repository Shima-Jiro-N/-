package com.hoshinotsubasa.bgm.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

object HoshinoColors {
    val BgDeep = Color(0xFF0B0F19)
    val BgNav = Color(0xFF0E1422)
    val CardBg = Color(0xFF151C2C)
    val CardBgElevated = Color(0xFF1B2438)
    val CardBorder = Color(0xFF26324A)
    val Gold = Color(0xFFF5C518)
    val GoldSoft = Color(0x2AF5C518)
    val Cyan = Color(0xFF38BDF8)
    val CyanSoft = Color(0x2638BDF8)
    val StopRed = Color(0xFFEF5350)
    val StopRedSoft = Color(0x29EF5350)
    val KeepGray = Color(0xFF94A3B8)
    val KeepGraySoft = Color(0x2494A3B8)
    val OkGreen = Color(0xFF22C55E)
    val OkGreenSoft = Color(0x2422C55E)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextMuted = Color(0xFF94A3B8)
}

private val StarwardDarkColors = darkColorScheme(
    primary = HoshinoColors.Gold,
    onPrimary = Color(0xFF11151F),
    primaryContainer = HoshinoColors.CardBgElevated,
    onPrimaryContainer = HoshinoColors.TextPrimary,
    secondary = HoshinoColors.Cyan,
    onSecondary = Color(0xFF09131C),
    secondaryContainer = Color(0xFF18263A),
    onSecondaryContainer = HoshinoColors.TextPrimary,
    tertiary = HoshinoColors.Cyan,
    background = HoshinoColors.BgDeep,
    onBackground = HoshinoColors.TextPrimary,
    surface = HoshinoColors.CardBg,
    onSurface = HoshinoColors.TextPrimary,
    surfaceVariant = HoshinoColors.CardBgElevated,
    onSurfaceVariant = HoshinoColors.TextMuted,
    outline = HoshinoColors.CardBorder,
    outlineVariant = HoshinoColors.CardBorder,
    error = HoshinoColors.StopRed,
    onError = Color.White,
    errorContainer = Color(0xFF3B151B),
    onErrorContainer = Color(0xFFFFD6D6)
)

@Composable
fun HoshinoBgmTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val ctrl = WindowCompat.getInsetsController(window, view)
            ctrl.isAppearanceLightStatusBars = false
            ctrl.isAppearanceLightNavigationBars = false
        }
    }

    MaterialTheme(
        colorScheme = StarwardDarkColors,
        content = content
    )
}
// === END_OF_FILE ===
