package com.example.passportphoto.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Soft navy with a teal accent on a pale blue-grey page, with white cards. Green, amber and red are kept for check results.
val LightColors = lightColorScheme(
    primary = Color(0xFF2F5D8A), onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E6F5), onPrimaryContainer = Color(0xFF0F2F4D),
    secondary = Color(0xFF35706E), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5EBE8), onSecondaryContainer = Color(0xFF123B39),
    background = Color(0xFFF4F7FB), onBackground = Color(0xFF1B2733),
    surface = Color(0xFFF4F7FB), onSurface = Color(0xFF1B2733),
    surfaceVariant = Color(0xFFDFE7EF), onSurfaceVariant = Color(0xFF53606D),
    surfaceTint = Color(0xFF2F5D8A),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
    outline = Color(0xFF768492), outlineVariant = Color(0xFFCFD8E1),
)

val DarkColors = darkColorScheme(
    primary = Color(0xFFA5C8EC), onPrimary = Color(0xFF0C3150),
    primaryContainer = Color(0xFF27496B), onPrimaryContainer = Color(0xFFD8E6F5),
    secondary = Color(0xFF9CCFCB), onSecondary = Color(0xFF0B3735),
    secondaryContainer = Color(0xFF285350), onSecondaryContainer = Color(0xFFD5EBE8),
    background = Color(0xFF111A23), onBackground = Color(0xFFE2E9F0),
    surface = Color(0xFF111A23), onSurface = Color(0xFFE2E9F0),
    surfaceVariant = Color(0xFF33414E), onSurfaceVariant = Color(0xFFB6C2CE),
    surfaceTint = Color(0xFFA5C8EC),
    surfaceContainerLowest = Color(0xFF1B2732), surfaceContainerLow = Color(0xFF1B2732), surfaceContainer = Color(0xFF1B2732),
    surfaceContainerHigh = Color(0xFF22303C), surfaceContainerHighest = Color(0xFF1F2C38),
    outline = Color(0xFF8694A2), outlineVariant = Color(0xFF3A4957),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
