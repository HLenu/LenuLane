package net.steampp.wattkit.ui.cupertino

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared visual metrics for the Cupertino-style component system.
 * Keep new screens aligned to these tokens instead of inventing local dimensions.
 */
object CupertinoTokens {
    object Spacing {
        val xSmall = 4.dp
        val small = 8.dp
        val medium = 12.dp
        val large = 16.dp
        val xLarge = 24.dp
        val sectionHeaderBottom = 6.dp
        val pageHeaderVertical = 8.dp
        val cellVertical = 11.dp
        val dividerWithIcon = 58.dp
        val searchInset = 10.dp
        val iconGap = 12.dp
        val accessoryGap = 8.dp
        val subtitleGap = 2.dp
        val pageSubtitleGap = 3.dp
        val pillHorizontal = 14.dp
        val pillVertical = 7.dp
    }

    object Radius {
        val small = 7.dp
        val medium = 10.dp
        val large = 12.dp
        val extraLarge = 16.dp
        val sheet = 28.dp
        val pill = 32.dp
    }

    object Size {
        val iconContainer = 30.dp
        val icon = 18.dp
        val searchFieldHeight = 36.dp
        val sheetActionMinHeight = 48.dp
        val switchWidth = 51.dp
        val switchHeight = 31.dp
        val switchThumb = 27.dp
        val switchPressedThumb = 31.dp
    }

    object Typography {
        val caption = 12.sp
        val body = 16.sp
        val pageTitle = 32.sp
    }
}
