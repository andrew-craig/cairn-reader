package com.cairnapp.cairnreader.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalResources

private val LocalCairnColors = staticCompositionLocalOf { LightColors }

/** The brand's colours and type as a Material 3 theme. Applied once, at the root. */
@Composable
fun CairnTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (darkTheme) DarkColors else LightColors
    val assets = LocalResources.current.assets
    CompositionLocalProvider(LocalCairnColors provides colors) {
        MaterialTheme(
            colorScheme = remember(colors) { materialColors(colors) },
            typography = remember(assets) { cairnTypography(assets) },
            content = content,
        )
    }
}

object CairnTheme {
    /** For the tokens Material has no role for (`success`, `warning`, `info`, `brand`); the rest are in
     *  `MaterialTheme.colorScheme`. */
    val colors: CairnColors
        @Composable @ReadOnlyComposable get() = LocalCairnColors.current
}

/**
 * Every Material role, from the tokens. The constructor (rather than `lightColorScheme`) makes a role
 * without a token a compile error instead of Material's baseline purple.
 */
internal fun materialColors(colors: CairnColors) = ColorScheme(
    primary = colors.primary,
    onPrimary = colors.background,
    primaryContainer = colors.hover,
    onPrimaryContainer = colors.text,
    inversePrimary = colors.background,
    secondary = colors.textSecondary,
    onSecondary = colors.background,
    // The selected item's indicator in the navigation bar, and selected chips.
    secondaryContainer = colors.hover,
    onSecondaryContainer = colors.text,
    tertiary = colors.brand,
    onTertiary = colors.onAccent,
    tertiaryContainer = colors.hover,
    onTertiaryContainer = colors.text,
    background = colors.background,
    onBackground = colors.text,
    surface = colors.background,
    onSurface = colors.text,
    // Not card: Material looks a container's content colour up by the container's value, so a role that
    // shares the card's colour gives its own content colour to every sheet, menu and dialog.
    surfaceVariant = colors.hover,
    onSurfaceVariant = colors.textSecondary,
    surfaceTint = colors.card,
    inverseSurface = colors.text,
    inverseOnSurface = colors.background,
    error = colors.error,
    // Not onAccent: white on the dark mode's error is only 3.4:1.
    onError = colors.background,
    errorContainer = colors.error,
    onErrorContainer = colors.background,
    // Outlines of controls (text fields, switches) need 3:1, which the border token does not have.
    outline = colors.textSecondary,
    outlineVariant = colors.border,
    // Material applies its own alpha.
    scrim = colors.overlay.copy(alpha = 1f),
    surfaceBright = colors.background,
    surfaceDim = colors.hover,
    surfaceContainerLowest = colors.background,
    surfaceContainerLow = colors.card,
    surfaceContainer = colors.card,
    surfaceContainerHigh = colors.card,
    surfaceContainerHighest = colors.hover,
    primaryFixed = colors.hover,
    primaryFixedDim = colors.hover,
    onPrimaryFixed = colors.text,
    onPrimaryFixedVariant = colors.textSecondary,
    secondaryFixed = colors.hover,
    secondaryFixedDim = colors.hover,
    onSecondaryFixed = colors.text,
    onSecondaryFixedVariant = colors.textSecondary,
    tertiaryFixed = colors.hover,
    tertiaryFixedDim = colors.hover,
    onTertiaryFixed = colors.text,
    onTertiaryFixedVariant = colors.textSecondary,
)
