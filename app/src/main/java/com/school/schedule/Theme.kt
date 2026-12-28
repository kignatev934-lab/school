package com.school.schedule

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Shapes
import androidx.compose.material.Typography
import androidx.compose.material.darkColors
import androidx.compose.material.lightColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val Terracotta = Color(0xFFC96442)
private val TerracottaSoft = Color(0xFFD97B59)

private val LightPalette = lightColors(
    primary = Terracotta,
    primaryVariant = Color(0xFFA9502F),
    secondary = Terracotta,
    secondaryVariant = Color(0xFFA9502F),
    background = Color(0xFFFAF9F5),
    surface = Color(0xFFFFFEFB),
    error = Color(0xFFB3261E),
    onPrimary = Color.White,
    onSecondary = Color.White,
    onBackground = Color(0xFF2B2A27),
    onSurface = Color(0xFF2B2A27),
    onError = Color.White
)

private val DarkPalette = darkColors(
    primary = TerracottaSoft,
    primaryVariant = Terracotta,
    secondary = TerracottaSoft,
    secondaryVariant = TerracottaSoft,
    background = Color(0xFF262624),
    surface = Color(0xFF30302E),
    error = Color(0xFFF2B8B5),
    onPrimary = Color.White,
    onSecondary = Color.White,
    onBackground = Color(0xFFF0EEE6),
    onSurface = Color(0xFFF0EEE6),
    onError = Color(0xFF3B0A08)
)

private fun serif(size: Int) = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = FontWeight.Medium,
    fontSize = size.sp
)

private val AppTypography = Typography(
    h5 = serif(28),
    h6 = serif(22),
    subtitle1 = TextStyle(fontSize = 16.sp),
    body1 = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    body2 = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    caption = TextStyle(fontSize = 13.sp)
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp)
)

/** 0 = system, 1 = dark, 2 = light. */
var themeMode by mutableStateOf(0)

@Composable
fun ScheduleTheme(content: @Composable () -> Unit) {
    val system = isSystemInDarkTheme()
    val dark = if (themeMode == 0) system else themeMode == 1
    val colors = if (dark) DarkPalette else LightPalette
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val background = colors.background.toArgb()
            window.setBackgroundDrawable(ColorDrawable(background))
            window.statusBarColor = background
            window.navigationBarColor = background
            val insets = WindowCompat.getInsetsController(window, view)
            insets.isAppearanceLightStatusBars = !dark
            insets.isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colors = colors, typography = AppTypography, shapes = AppShapes, content = content)
}
