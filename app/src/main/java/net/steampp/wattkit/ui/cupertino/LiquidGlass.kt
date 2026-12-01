package net.steampp.wattkit.ui.cupertino

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Liquid Glass Modifier inspired by Apple Music & iOS translucent materials.
 * Produces crisp content atop a clean translucent backdrop with a soft specular light rim.
 */
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(24.dp),
    backgroundColor: Color = CupertinoColors.liquidGlassBar,
    borderStrokeWidth: Dp = 0.6.dp,
    showSpecularBorder: Boolean = true
): Modifier {
    val base = this
        .clip(shape)
        .background(backgroundColor)

    return if (showSpecularBorder) {
        val rim = CupertinoColors.liquidGlassBorder
        base.border(
            BorderStroke(
                width = borderStrokeWidth,
                brush = Brush.verticalGradient(
                    listOf(
                        rim,
                        rim.copy(alpha = rim.alpha * 0.55f),
                        rim.copy(alpha = rim.alpha * 0.25f)
                    )
                )
            ),
            shape = shape
        )
    } else {
        base
    }
}
