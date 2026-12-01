package net.steampp.wattkit.ui.cupertino

import androidx.compose.runtime.mutableStateOf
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
        val tertiarySystemFill: Color,
        val liquidGlassBar: Color,
        val liquidGlassBorder: Color,
        val liquidGlassCard: Color
    )

    private val darkMode = mutableStateOf(false)
    var isDark: Boolean
        get() = darkMode.value
        set(value) { darkMode.value = value }

    private val light = Palette(
        brandPrimary = Color(0xFF53699A),
        brandSecondary = Color(0xFF8AA8DC),
        brandContainer = Color(0xFFDFE6F5),
        brandOnContainer = Color(0xFF394B73),
        cardBorder = Color(0x2453699A),
        systemBackground = Color(0xFFFFFFFF),
        secondarySystemBackground = Color(0xFFE9EDF7),
        tertiarySystemBackground = Color(0xFFFFFFFF),
        systemGroupedBackground = Color(0xFFE9EDF7),
        secondarySystemGroupedBackground = Color(0xFFFFFFFF),
        tertiarySystemGroupedBackground = Color(0xFFDDE4F2),
        systemGreen = Color(0xFF2E9E6B),
        systemOrange = Color(0xFFD98A3C),
        systemPink = Color(0xFFC9688A),
        systemPurple = Color(0xFF7B73BA),
        systemRed = Color(0xFFD9534F),
        systemTeal = Color(0xFF6B8AC4),
        systemYellow = Color(0xFFD4A73A),
        activeMint = Color(0xFF2E9E6B),
        systemGray = Color(0xFF7D889E),
        systemGray2 = Color(0xFF98A3B8),
        systemGray3 = Color(0xFFB5C0D4),
        systemGray4 = Color(0xFFC9D2E3),
        systemGray5 = Color(0xFFDDE4F2),
        systemGray6 = Color(0xFFE9EDF7),
        label = Color(0xFF1A2336),
        secondaryLabel = Color(0xFF55627A),
        tertiaryLabel = Color(0xFF7D889E),
        quaternaryLabel = Color(0xFFB5C0D4),
        separator = Color(0x2653699A),
        opaqueSeparator = Color(0xFFCFD8EA),
        tertiarySystemFill = Color(0x1653699A),
        liquidGlassBar = Color(0xF2F7F9FD),
        liquidGlassBorder = Color(0x2653699A),
        liquidGlassCard = Color(0xFAFFFFFF)
    )

    private val dark = Palette(
        brandPrimary = Color(0xFF91A9E4),
        brandSecondary = Color(0xFF7897D1),
        brandContainer = Color(0xFF2B3954),
        brandOnContainer = Color(0xFFDCE6FF),
        cardBorder = Color(0x448EA6E2),
        systemBackground = Color(0xFF141A26),
        secondarySystemBackground = Color(0xFF1C2535),
        tertiarySystemBackground = Color(0xFF222D40),
        systemGroupedBackground = Color(0xFF111723),
        secondarySystemGroupedBackground = Color(0xFF1B2536),
        tertiarySystemGroupedBackground = Color(0xFF263249),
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
        tertiarySystemFill = Color(0xFF283650),
        liquidGlassBar = Color(0xF21B2536),
        liquidGlassBorder = Color(0x557D95C5),
        liquidGlassCard = Color(0xFA1C2638)
    )

    private val palette: Palette
        get() = if (isDark) dark else light

    val brandPrimary get() = palette.brandPrimary
    val brandSecondary get() = palette.brandSecondary
    val onBrandPrimary get() = if (isDark) Color(0xFF111723) else Color.White
    val onBrandSecondary get() = Color(0xFF1A2336)

    fun foregroundFor(background: Color): Color =
        if (background.luminance() > 0.42f) Color(0xFF111723) else Color.White
    val brandContainer get() = palette.brandContainer
    val brandOnContainer get() = palette.brandOnContainer
    val cardBorder get() = palette.cardBorder
    val systemBackground get() = palette.systemBackground
    val secondarySystemBackground get() = palette.secondarySystemBackground
    val tertiarySystemBackground get() = palette.tertiarySystemBackground
    val systemGroupedBackground get() = palette.systemGroupedBackground
    val secondarySystemGroupedBackground get() = palette.secondarySystemGroupedBackground
    val tertiarySystemGroupedBackground get() = palette.tertiarySystemGroupedBackground
    val systemBlue get() = brandPrimary
    val systemGreen get() = palette.systemGreen
    val systemIndigo get() = brandPrimary
    val systemOrange get() = palette.systemOrange
    val systemPink get() = palette.systemPink
    val systemPurple get() = palette.systemPurple
    val systemRed get() = palette.systemRed
    val systemTeal get() = palette.systemTeal
    val systemYellow get() = palette.systemYellow
    val systemMint get() = brandSecondary
    val activeMint get() = palette.activeMint
    val systemGray get() = palette.systemGray
    val systemGray2 get() = palette.systemGray2
    val systemGray3 get() = palette.systemGray3
    val systemGray4 get() = palette.systemGray4
    val systemGray5 get() = palette.systemGray5
    val systemGray6 get() = palette.systemGray6
    val label get() = palette.label
    val secondaryLabel get() = palette.secondaryLabel
    val tertiaryLabel get() = palette.tertiaryLabel
    val quaternaryLabel get() = palette.quaternaryLabel
    val separator get() = palette.separator
    val opaqueSeparator get() = palette.opaqueSeparator
    val tertiarySystemFill get() = palette.tertiarySystemFill
    val liquidGlassBar get() = palette.liquidGlassBar
    val liquidGlassBorder get() = palette.liquidGlassBorder
    val liquidGlassCard get() = palette.liquidGlassCard
}
