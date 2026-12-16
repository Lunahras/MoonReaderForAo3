package com.moonreader.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.moonreader.app.data.repo.AppSettings

val ACCENT_COLORS = listOf(
    0xFF7E57C2, 0xFF3F51B5, 0xFF1E88E5, 0xFF00897B, 0xFF43A047,
    0xFFF4511E, 0xFF990000, 0xFFD81B60, 0xFF6D4C41, 0xFF546E7A,
)

private fun on(c: Color) = if (c.luminance() > 0.5f) Color.Black else Color.White

@Composable
fun MoonTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val accent = Color(settings.accentColor)
    val amber = Color(0xFFFFB300)
    val scheme = if (dark) {
        val p = lerp(accent, Color.White, 0.25f)
        darkColorScheme(
            primary = p, onPrimary = on(p),
            primaryContainer = lerp(accent, Color.Black, 0.55f), onPrimaryContainer = lerp(accent, Color.White, 0.85f),
            secondary = lerp(p, Color.Gray, 0.35f), onSecondary = Color.Black,
            secondaryContainer = lerp(accent, Color(0xFF1C1B1F), 0.75f), onSecondaryContainer = lerp(accent, Color.White, 0.85f),
            tertiary = amber, onTertiary = Color.Black,
            tertiaryContainer = Color(0xFF5C4400), onTertiaryContainer = Color(0xFFFFE08A),
        )
    } else {
        lightColorScheme(
            primary = accent, onPrimary = on(accent),
            primaryContainer = lerp(accent, Color.White, 0.8f), onPrimaryContainer = lerp(accent, Color.Black, 0.6f),
            secondary = lerp(accent, Color.Gray, 0.4f), onSecondary = Color.White,
            secondaryContainer = lerp(accent, Color.White, 0.88f), onSecondaryContainer = lerp(accent, Color.Black, 0.65f),
            tertiary = Color(0xFFE65100), onTertiary = Color.White,
            tertiaryContainer = Color(0xFFFFE0B2), onTertiaryContainer = Color(0xFF4A1C00),
        )
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        com.moonreader.app.ui.components.LocalStatusPalette provides
            com.moonreader.app.ui.components.STATUS_SCHEMES[settings.statusScheme.coerceIn(0, 2)].let { if (dark) it.third else it.second },
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
