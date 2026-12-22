package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val UabDarkColorScheme = darkColorScheme(
  primary = Cyan400,
  onPrimary = Navy950,
  primaryContainer = Cobalt900,
  onPrimaryContainer = Cobalt100,
  secondary = Teal300,
  onSecondary = Teal900,
  secondaryContainer = Teal900,
  onSecondaryContainer = Teal100,
  tertiary = Cyan500,
  onTertiary = Navy950,
  background = Navy950,
  onBackground = Ice50,
  surface = Navy900,
  onSurface = Ice50,
  surfaceVariant = Navy800,
  onSurfaceVariant = Slate400,
  surfaceContainerLow = Navy900,
  surfaceContainer = Navy800,
  surfaceContainerHigh = Slate700,
  outline = Slate600,
  error = Color(0xFFF87171),
  onError = Crimson900,
  errorContainer = Crimson900,
  onErrorContainer = Crimson200,
)

private val UabLightColorScheme = lightColorScheme(
  primary = Cobalt600,
  onPrimary = Color.White,
  primaryContainer = Cobalt100,
  onPrimaryContainer = Cobalt900,
  secondary = Teal600,
  onSecondary = Color.White,
  secondaryContainer = Teal100,
  onSecondaryContainer = Teal900,
  tertiary = Cyan500,
  onTertiary = Navy950,
  background = Ice50,
  onBackground = Navy900,
  surface = Color.White,
  onSurface = Navy900,
  surfaceVariant = Ice100,
  onSurfaceVariant = Slate600,
  surfaceContainerLow = Ice50,
  surfaceContainer = Ice100,
  surfaceContainerHigh = Slate200,
  outline = Slate400,
  error = Crimson600,
  onError = Color.White,
  errorContainer = Color(0xFFFEE2E2),
  onErrorContainer = Crimson900,
)

val UabShapes = Shapes(
  small = RoundedCornerShape(10.dp),
  medium = RoundedCornerShape(14.dp),
  large = RoundedCornerShape(20.dp),
  extraLarge = RoundedCornerShape(26.dp),
)

@Composable
fun UabTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  dynamicColor: Boolean = false,
  content: @Composable () -> Unit,
) {
  val colorScheme =
    when {
      dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
        val context = LocalContext.current
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
      }
      darkTheme -> UabDarkColorScheme
      else -> UabLightColorScheme
    }

  MaterialTheme(
    colorScheme = colorScheme,
    typography = UabTypography,
    shapes = UabShapes,
    content = content,
  )
}
