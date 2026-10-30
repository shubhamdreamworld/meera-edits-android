package com.meera.edits.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

val BrandTeal = Color(0xFF19E3C4)

private val LightColors = lightColorScheme(
    primary = Color(0xFF006A5E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF74F8DE),
    onPrimaryContainer = Color(0xFF00201B),
    secondary = Color(0xFF4A635E),
    secondaryContainer = Color(0xFFCCE8E1),
    tertiary = Color(0xFF42617A),
    tertiaryContainer = Color(0xFFC6E6FF),
    surface = Color(0xFFF5FBF8),
    onSurface = Color(0xFF171D1B),
    surfaceVariant = Color(0xFFDAE5E1),
    onSurfaceVariant = Color(0xFF3F4946),
    outline = Color(0xFF6F7976),
)

private val DarkColors = darkColorScheme(
    primary = BrandTeal,
    onPrimary = Color(0xFF003730),
    primaryContainer = Color(0xFF005046),
    onPrimaryContainer = Color(0xFF74F8DE),
    secondary = Color(0xFFB1CCC5),
    secondaryContainer = Color(0xFF334B46),
    tertiary = Color(0xFFAACAE6),
    tertiaryContainer = Color(0xFF2A4961),
    surface = Color(0xFF0F1B22),
    onSurface = Color(0xFFDEE4E1),
    surfaceVariant = Color(0xFF3F4946),
    onSurfaceVariant = Color(0xFFBEC9C5),
    outline = Color(0xFF89938F),
)

/** Slightly taller line heights so Devanagari never clips. */
private fun indicFriendlyTypography(): Typography {
    val base = Typography()
    fun TextStyle.taller(): TextStyle = copy(lineHeight = (fontSize.value * 1.5f).sp)
    return base.copy(
        bodyLarge = base.bodyLarge.taller(),
        bodyMedium = base.bodyMedium.taller(),
        bodySmall = base.bodySmall.taller(),
        labelLarge = base.labelLarge.taller(),
        labelMedium = base.labelMedium.taller(),
        titleMedium = base.titleMedium.taller(),
        titleSmall = base.titleSmall.taller(),
    )
}

@Composable
fun AppTheme(darkTheme: Boolean = isSystemInDarkTheme(), dynamicColor: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colorScheme, typography = remember { indicFriendlyTypography() }, content = content)
}
