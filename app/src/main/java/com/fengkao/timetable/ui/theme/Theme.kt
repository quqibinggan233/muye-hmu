package com.fengkao.timetable.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import android.app.Activity

private val LightScheme = lightColorScheme(
    primary = Color(0xFF174B8E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8EDF4),
    onPrimaryContainer = Color(0xFF174B8E),
    secondary = Color(0xFF5A6172),
    secondaryContainer = Color(0xFFE6ECFA),
    onSecondaryContainer = Color(0xFF1D1D1F),
    background = Color(0xFFF5F5F7),
    onBackground = Color(0xFF1D1D1F),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1D1D1F),
    surfaceVariant = Color(0xFFE6ECFA),
    onSurfaceVariant = Color(0xB83C3C43),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFD8E0F2),
    error = Color(0xFFD64541),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF7CB8FF),
    onPrimary = Color(0xFF0A192F),
    primaryContainer = Color(0xFF1B3558),
    onPrimaryContainer = Color(0xFFD6E8FF),
    secondary = Color(0xFFB4BCD0),
    secondaryContainer = Color(0xFF283044),
    onSecondaryContainer = Color(0xFFE2E8F8),
    background = Color(0xFF060608),
    onBackground = Color(0xF5FFFFFF),
    surface = Color(0xFF1C1C20),
    onSurface = Color(0xF5FFFFFF),
    surfaceVariant = Color(0xFF252832),
    onSurfaceVariant = Color(0xC8EBEBF5),
    outline = Color(0xFF525866),
    outlineVariant = Color(0xFF323642),
    error = Color(0xFFFF7B72),
)

private val AppTypography = Typography(
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelMedium = TextStyle(fontSize = 12.sp),
    labelSmall = TextStyle(fontSize = 11.sp),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** 外观模式：跟随系统 / 固定浅色 / 固定深色。 */
enum class ThemeMode(val stored: String, val label: String) {
    System("system", "跟随系统"),
    Light("light", "浅色"),
    Dark("dark", "深色");

    companion object {
        fun of(stored: String?): ThemeMode = entries.firstOrNull { it.stored == stored } ?: System
    }
}

/** 当前外观偏好，由设置页写入，TimetableTheme 读取。 */
object ThemePreference {
    var mode by mutableStateOf(ThemeMode.System)
}

@Composable
fun TimetableTheme(content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (ThemePreference.mode) {
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
        ThemeMode.System -> systemDark
    }
    if (IsDark != dark) updateThemeDark(dark)
    val view = LocalView.current
    val context = LocalContext.current
    LaunchedEffect(dark) {
        updateThemeDark(dark)
        // 强制浅色/深色时同步系统栏图标明暗，避免深色页面配深色状态栏文字。
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
