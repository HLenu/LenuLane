package net.steampp.wattkit.ui.cupertino

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

object CupertinoColors {
    private data class Palette(
        val brandPrimary: Color,
        val brandSecondary: Color,
        val brandContainer: Color,
        val brandOnContainer: Color,
        val cardBorder: Color,
        val systemBackground: Color,
        val secondarySystemBackground: Color,
        val tertiarySystemBackground: Color,
        val systemGroupedBackground: Color,
        val secondarySystemGroupedBackground: Color,
        val tertiarySystemGroupedBackground: Color,
        val systemGreen: Color,
        val systemOrange: Color,
        val systemPink: Color,
        val systemPurple: Color,
        val systemRed: Color,
        val systemTeal: Color,
        val systemYellow: Color,
        val activeMint: Color,
        val systemGray: Color,
        val systemGray2: Color,
        val systemGray3: Color,
        val systemGray4: Color,
        val systemGray5: Color,
        val systemGray6: Color,
        val label: Color,
        val secondaryLabel: Color,
        val tertiaryLabel: Color,
        val quaternaryLabel: Color,
        val separator: Color,
        val opaqueSeparator: Color,
        val tertiarySystemFill: Color
    )

    private val light = Palette(
        brandPrimary = Color(0xFF53699A),
        brandSecondary = Color(0xFF8AA8DC),
        brandContainer = Color(0xFFDFE6F5),
        brandOnContainer = Color(0xFF394B73),
        cardBorder = Color(0x2453699A),
        systemBackground = Color(0xFFFFFFFF),
        secondarySystemBackground = Color(0xFFF2F3F6),
        tertiarySystemBackground = Color(0xFFFFFFFF),
        systemGroupedBackground = Color(0xFFF2F3F6),
        secondarySystemGroupedBackground = Color(0xFFFFFFFF),
        tertiarySystemGroupedBackground = Color(0xFFDDE4F2),
        systemGreen = Color(0xFF24724F),
        systemOrange = Color(0xFF97500E),
        systemPink = Color(0xFF9B496A),
        systemPurple = Color(0xFF6455A1),
        systemRed = Color(0xFFB23F41),
        systemTeal = Color(0xFF4E6E9F),
        systemYellow = Color(0xFFD4A73A),
        activeMint = Color(0xFF24724F),
        systemGray = Color(0xFF65718A),
        systemGray2 = Color(0xFF98A3B8),
        systemGray3 = Color(0xFFB5C0D4),
        systemGray4 = Color(0xFFC9D2E3),
        systemGray5 = Color(0xFFDDE4F2),
        systemGray6 = Color(0xFFF2F3F6),
        label = Color(0xFF1A2336),
        secondaryLabel = Color(0xFF55627A),
        tertiaryLabel = Color(0xFF5F6C82),
        quaternaryLabel = Color(0xFFB5C0D4),
        separator = Color(0x2653699A),
        opaqueSeparator = Color(0xFFCFD8EA),
        tertiarySystemFill = Color(0x1653699A)
    )

    private val dark = Palette(
        brandPrimary = Color(0xFF91A9E4),
        brandSecondary = Color(0xFF7897D1),
        brandContainer = Color(0xFF2B3954),
        brandOnContainer = Color(0xFFDCE6FF),
        cardBorder = Color(0x448EA6E2),
        systemBackground = Color(0xFF141A26),
        secondarySystemBackground = Color(0xFF1F2530),
        tertiarySystemBackground = Color(0xFF252C38),
        systemGroupedBackground = Color(0xFF14171E),
        secondarySystemGroupedBackground = Color(0xFF1E232D),
        tertiarySystemGroupedBackground = Color(0xFF292F3C),
        systemGreen = Color(0xFF50C890),
        systemOrange = Color(0xFFE9A75C),
        systemPink = Color(0xFFD982A0),
        systemPurple = Color(0xFFA39BE0),
        systemRed = Color(0xFFF07672),
        systemTeal = Color(0xFF88A9E3),
        systemYellow = Color(0xFFE7C16B),
        activeMint = Color(0xFF55C99A),
        systemGray = Color(0xFF8B97AE),
        systemGray2 = Color(0xFF75829A),
        systemGray3 = Color(0xFF5F6D85),
        systemGray4 = Color(0xFF4A5870),
        systemGray5 = Color(0xFF35425A),
        systemGray6 = Color(0xFF253147),
        label = Color(0xFFF0F3FA),
        secondaryLabel = Color(0xFFB1BDD2),
        tertiaryLabel = Color(0xFF8D9AB2),
        quaternaryLabel = Color(0xFF69778F),
        separator = Color(0x446B85B8),
        opaqueSeparator = Color(0xFF39475E),
        tertiarySystemFill = Color(0xFF2C3547)
    )

    private val LocalDark = compositionLocalOf { false }
    val isDark: Boolean @Composable get() = LocalDark.current
    private val palette: Palette @Composable get() = if (LocalDark.current) dark else light

    @Composable
    fun Theme(darkTheme: Boolean, content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalDark provides darkTheme) {
            val base = if (darkTheme) darkColorScheme() else lightColorScheme()
            val scheme = base.copy(
                primary = brandPrimary,
                onPrimary = onBrandPrimary,
                primaryContainer = brandContainer,
                onPrimaryContainer = brandOnContainer,
                secondary = brandSecondary,
                onSecondary = onBrandSecondary,
                secondaryContainer = tertiarySystemGroupedBackground,
                onSecondaryContainer = label,
                tertiary = systemTeal,
                onTertiary = foregroundFor(systemTeal),
                tertiaryContainer = brandContainer,
                onTertiaryContainer = brandOnContainer,
                background = systemGroupedBackground,
                onBackground = label,
                surface = secondarySystemGroupedBackground,
                onSurface = label,
                surfaceVariant = tertiarySystemGroupedBackground,
                onSurfaceVariant = secondaryLabel,
                surfaceTint = brandPrimary,
                outline = tertiaryLabel,
                outlineVariant = opaqueSeparator,
                scrim = Color.Black,
                error = systemRed,
                onError = foregroundFor(systemRed),
                errorContainer = if (darkTheme) Color(0xFF52252A) else Color(0xFFFCE8E7),
                onErrorContainer = if (darkTheme) Color(0xFFFFDAD8) else Color(0xFF721F25),
                surfaceBright = secondarySystemGroupedBackground,
                surfaceDim = systemGroupedBackground,
                surfaceContainer = secondarySystemGroupedBackground,
                surfaceContainerHigh = tertiarySystemGroupedBackground,
                surfaceContainerHighest = tertiarySystemGroupedBackground,
                surfaceContainerLow = systemGroupedBackground,
                surfaceContainerLowest = systemBackground
            )
            MaterialTheme(
                colorScheme = scheme,
                shapes = Shapes(
                    extraSmall = RoundedCornerShape(4.dp),
                    small = RoundedCornerShape(CupertinoTokens.Radius.small),
                    medium = RoundedCornerShape(CupertinoTokens.Radius.medium),
                    large = RoundedCornerShape(CupertinoTokens.Radius.large),
                    extraLarge = RoundedCornerShape(CupertinoTokens.Radius.extraLarge)
                ),
                content = content
            )
        }
    }

    val brandPrimary: Color @Composable get() = palette.brandPrimary
    val brandSecondary: Color @Composable get() = palette.brandSecondary
    val onBrandPrimary: Color @Composable get() = if (isDark) Color(0xFF14171E) else Color.White
    val onBrandSecondary: Color get() = Color(0xFF1A2336)

    fun foregroundFor(background: Color): Color =
        if (background.luminance() > 0.179f) Color.Black else Color.White
    val brandContainer: Color @Composable get() = palette.brandContainer
    val brandOnContainer: Color @Composable get() = palette.brandOnContainer
    val cardBorder: Color @Composable get() = palette.cardBorder
    val systemBackground: Color @Composable get() = palette.systemBackground
    val secondarySystemBackground: Color @Composable get() = palette.secondarySystemBackground
    val tertiarySystemBackground: Color @Composable get() = palette.tertiarySystemBackground
    val systemGroupedBackground: Color @Composable get() = palette.systemGroupedBackground
    val secondarySystemGroupedBackground: Color @Composable get() = palette.secondarySystemGroupedBackground
    val tertiarySystemGroupedBackground: Color @Composable get() = palette.tertiarySystemGroupedBackground
    val systemBlue: Color @Composable get() = brandPrimary
    val systemGreen: Color @Composable get() = palette.systemGreen
    val systemIndigo: Color @Composable get() = brandPrimary
    val systemOrange: Color @Composable get() = palette.systemOrange
    val systemPink: Color @Composable get() = palette.systemPink
    val systemPurple: Color @Composable get() = palette.systemPurple
    val systemRed: Color @Composable get() = palette.systemRed
    val systemTeal: Color @Composable get() = palette.systemTeal
    val systemYellow: Color @Composable get() = palette.systemYellow
    val systemMint: Color @Composable get() = brandSecondary
    val activeMint: Color @Composable get() = palette.activeMint
    val systemGray: Color @Composable get() = palette.systemGray
    val systemGray2: Color @Composable get() = palette.systemGray2
    val systemGray3: Color @Composable get() = palette.systemGray3
    val systemGray4: Color @Composable get() = palette.systemGray4
    val systemGray5: Color @Composable get() = palette.systemGray5
    val systemGray6: Color @Composable get() = palette.systemGray6
    val label: Color @Composable get() = palette.label
    val secondaryLabel: Color @Composable get() = palette.secondaryLabel
    val tertiaryLabel: Color @Composable get() = palette.tertiaryLabel
    val quaternaryLabel: Color @Composable get() = palette.quaternaryLabel
    val separator: Color @Composable get() = palette.separator
    val opaqueSeparator: Color @Composable get() = palette.opaqueSeparator
    val tertiarySystemFill: Color @Composable get() = palette.tertiarySystemFill
}
