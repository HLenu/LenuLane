package net.steampp.wattkit.ui.cupertino

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Standard iOS Switch (51dp x 31dp, thumb 27dp, spring transition)
 */
@Composable
fun CupertinoSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val trackColor = if (checked) CupertinoColors.brandPrimary else CupertinoColors.systemGray4
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 2.dp,
        animationSpec = spring(
            dampingRatio = 0.8f,
            stiffness = 500f
        ),
        label = "thumb_offset"
    )

    val thumbWidth by animateDpAsState(
        targetValue = if (isPressed) CupertinoTokens.Size.switchPressedThumb else CupertinoTokens.Size.switchThumb,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 500f),
        label = "thumb_width"
    )

    Box(
        modifier = modifier
            .size(width = CupertinoTokens.Size.switchWidth, height = CupertinoTokens.Size.switchHeight)
            .clip(CircleShape)
            .background(trackColor)
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled && onCheckedChange != null,
                role = Role.Switch,
                onValueChange = { next -> onCheckedChange?.invoke(next) }
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(width = thumbWidth, height = CupertinoTokens.Size.switchThumb)
                .shadow(elevation = 3.dp, shape = CircleShape)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

/**
 * iOS Inset Grouped Section Container with optional Header & Footer
 */
@Composable
fun CupertinoSection(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    containerColor: Color = CupertinoColors.secondarySystemGroupedBackground,
    cornerRadius: Dp = CupertinoTokens.Radius.large,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (title != null) {
            Text(
                text = title.uppercase(),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = CupertinoColors.secondaryLabel,
                letterSpacing = 0.5.sp,
                modifier = Modifier.padding(start = CupertinoTokens.Spacing.large, bottom = CupertinoTokens.Spacing.sectionHeaderBottom, top = CupertinoTokens.Spacing.large)
            )
        }

        Surface(
            shape = RoundedCornerShape(cornerRadius),
            color = containerColor,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content
            )
        }

        if (footer != null) {
            Text(
                text = footer,
                fontSize = 12.sp,
                color = CupertinoColors.tertiaryLabel,
                lineHeight = 16.sp,
                modifier = Modifier.padding(start = CupertinoTokens.Spacing.large, end = CupertinoTokens.Spacing.large, top = CupertinoTokens.Spacing.sectionHeaderBottom, bottom = CupertinoTokens.Spacing.small)
            )
        }
    }
}

/**
 * Standard iOS Settings Cell with leading icon container, title, subtitle & trailing accessory
 */
@Composable
fun CupertinoCell(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconBackgroundColor: Color = CupertinoColors.systemBlue,
    showDivider: Boolean = true,
    dividerIndent: Dp = if (icon != null) CupertinoTokens.Spacing.dividerWithIcon else CupertinoTokens.Spacing.large,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CupertinoTokens.Spacing.large, vertical = CupertinoTokens.Spacing.cellVertical),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(CupertinoTokens.Size.iconContainer)
                        .clip(RoundedCornerShape(CupertinoTokens.Radius.small))
                        .background(iconBackgroundColor),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = CupertinoColors.foregroundFor(iconBackgroundColor),
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(CupertinoTokens.Spacing.iconGap))
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    color = CupertinoColors.label
                )
                if (subtitle != null) {
                    Spacer(modifier = Modifier.height(CupertinoTokens.Spacing.subtitleGap))
                    Text(
                        text = subtitle,
                        fontSize = 12.sp,
                        color = CupertinoColors.secondaryLabel,
                        lineHeight = 16.sp
                    )
                }
            }

            if (trailingContent != null) {
                Spacer(modifier = Modifier.width(CupertinoTokens.Spacing.accessoryGap))
                trailingContent()
            }
        }

        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = dividerIndent)
                    .height(0.5.dp)
                    .background(CupertinoColors.separator)
            )
        }
    }
}

/**
 * iOS Standard Search Field (grey capsule with magnifying glass & clear button)
 */
@Composable
fun CupertinoSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "搜索",
    modifier: Modifier = Modifier,
    showSearchIcon: Boolean = true
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(CupertinoTokens.Size.searchFieldHeight)
            .clip(RoundedCornerShape(CupertinoTokens.Radius.medium))
            .background(CupertinoColors.tertiarySystemFill)
            .padding(horizontal = CupertinoTokens.Spacing.searchInset),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (showSearchIcon) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = CupertinoColors.secondaryLabel,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontSize = 15.sp,
                    color = CupertinoColors.label
                ),
                cursorBrush = SolidColor(CupertinoColors.systemBlue),
                modifier = Modifier.weight(1f),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = CupertinoColors.secondaryLabel
                        )
                    }
                    innerTextField()
                }
            )
            if (value.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(CupertinoColors.systemGray3)
                        .clickable { onValueChange("") },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "清除",
                        tint = CupertinoColors.systemBackground,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }
    }
}

/**
 * Standard iOS Large Title Page Header
 */
@Composable
fun CupertinoPageHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = CupertinoTokens.Spacing.large, vertical = CupertinoTokens.Spacing.pageHeaderVertical)
    ) {
        Text(
            text = title,
            fontSize = CupertinoTokens.Typography.pageTitle,
            fontWeight = FontWeight.Bold,
            color = CupertinoColors.label,
            letterSpacing = (-0.5).sp
        )
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(CupertinoTokens.Spacing.pageSubtitleGap))
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = CupertinoColors.secondaryLabel,
                lineHeight = 18.sp
            )
        }
    }
}

/**
 * iOS Pill Filter Tag
 */
@Composable
fun CupertinoFilterPill(
    text: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(
                if (isSelected) CupertinoColors.brandPrimary else CupertinoColors.tertiarySystemFill
            )
            .clickable { onClick() }
            .padding(horizontal = CupertinoTokens.Spacing.pillHorizontal, vertical = CupertinoTokens.Spacing.pillVertical),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isSelected) CupertinoColors.onBrandPrimary else CupertinoColors.secondaryLabel
        )
    }
}

