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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
    val haptic = LocalHapticFeedback.current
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
                onValueChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange?.invoke(next)
                }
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
            .heightIn(min = CupertinoTokens.Size.searchFieldHeight)
            .clip(RoundedCornerShape(CupertinoTokens.Radius.medium))
            .background(CupertinoColors.tertiarySystemFill)
            .padding(horizontal = CupertinoTokens.Spacing.searchInset, vertical = 6.dp),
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
 * Dedicated form text field replacing search-field reuse in dialogs and settings.
 * Supports multi-line input, keyboard types, secret masking, paste action, and inline validation errors.
 */
@Composable
fun LaneTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    errorText: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    isSecret: Boolean = false,
    showPasteButton: Boolean = false
) {
    var secretVisible by remember(isSecret) { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    val borderColor = if (errorText != null) CupertinoColors.systemRed else CupertinoColors.cardBorder

    Column(modifier = modifier.fillMaxWidth()) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (errorText != null) CupertinoColors.systemRed else CupertinoColors.secondaryLabel
            )
            Spacer(modifier = Modifier.height(4.dp))
        }

        Surface(
            shape = RoundedCornerShape(CupertinoTokens.Radius.medium),
            color = CupertinoColors.tertiarySystemFill,
            border = BorderStroke(if (errorText != null) 1.dp else 0.5.dp, borderColor),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = singleLine,
                    minLines = minLines,
                    maxLines = maxLines,
                    keyboardOptions = keyboardOptions,
                    visualTransformation = if (isSecret && !secretVisible) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    textStyle = TextStyle(
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = CupertinoColors.label
                    ),
                    cursorBrush = SolidColor(CupertinoColors.brandPrimary),
                    modifier = Modifier.weight(1f),
                    decorationBox = { innerTextField ->
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                text = placeholder,
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                maxLines = if (singleLine) 1 else 3,
                                overflow = TextOverflow.Ellipsis,
                                color = CupertinoColors.tertiaryLabel
                            )
                        }
                        innerTextField()
                    }
                )

                if (showPasteButton) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.ContentPaste,
                        contentDescription = "从剪贴板粘贴",
                        tint = CupertinoColors.brandPrimary,
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .clickable {
                                val pasted = clipboardManager.getText()?.text
                                if (!pasted.isNullOrEmpty()) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onValueChange(pasted)
                                }
                            }
                    )
                }

                if (isSecret) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = if (secretVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (secretVisible) "隐藏内容" else "显示内容",
                        tint = CupertinoColors.secondaryLabel,
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .clickable { secretVisible = !secretVisible }
                    )
                }

                if (value.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(CupertinoColors.systemGray3)
                            .clickable { onValueChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = "清除输入",
                            tint = CupertinoColors.systemBackground,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            }
        }

        if (!errorText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = errorText,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = CupertinoColors.systemRed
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
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(
                if (isSelected) CupertinoColors.brandPrimary else CupertinoColors.tertiarySystemFill
            )
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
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


/**
 * Shared bottom sheet: drag-to-dismiss and back handling come from ModalBottomSheet,
 * while colors and radius follow the Cupertino palette so every screen speaks the same language.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LaneBottomSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        containerColor = CupertinoColors.secondarySystemGroupedBackground,
        scrimColor = CupertinoColors.label.copy(alpha = 0.32f),
        shape = RoundedCornerShape(
            topStart = CupertinoTokens.Radius.sheet,
            topEnd = CupertinoTokens.Radius.sheet
        ),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = CupertinoTokens.Spacing.xLarge)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = CupertinoTokens.Spacing.small)
                    .size(width = 36.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(CupertinoColors.systemGray4)
            )
            if (title != null) {
                Spacer(modifier = Modifier.height(CupertinoTokens.Spacing.large))
                Text(
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoColors.label
                )
                Spacer(modifier = Modifier.height(CupertinoTokens.Spacing.medium))
            }
            content()
            Spacer(modifier = Modifier.height(CupertinoTokens.Spacing.xLarge))
        }
    }
}

/**
 * Tappable (or static informational) row used inside [LaneBottomSheet] menus and detail sheets.
 */
@Composable
fun LaneSheetAction(
    title: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    icon: ImageVector? = null,
    subtitle: String? = null,
    isDestructive: Boolean = false,
    trailingContent: (@Composable () -> Unit)? = null
) {
    val haptic = LocalHapticFeedback.current
    val contentColor = if (isDestructive) CupertinoColors.systemRed else CupertinoColors.label
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CupertinoTokens.Radius.large))
            .then(
                if (onClick != null) {
                    Modifier.clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    }
                } else {
                    Modifier
                }
            )
            .heightIn(min = CupertinoTokens.Size.sheetActionMinHeight)
            .padding(horizontal = CupertinoTokens.Spacing.large, vertical = CupertinoTokens.Spacing.medium),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(CupertinoTokens.Size.iconContainer)
                    .clip(RoundedCornerShape(CupertinoTokens.Radius.small))
                    .background(if (isDestructive) CupertinoColors.systemRed else CupertinoColors.brandPrimary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = CupertinoColors.foregroundFor(if (isDestructive) CupertinoColors.systemRed else CupertinoColors.brandPrimary),
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(CupertinoTokens.Spacing.iconGap))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = contentColor
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(CupertinoTokens.Spacing.subtitleGap))
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = CupertinoColors.secondaryLabel
                )
            }
        }
        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(CupertinoTokens.Spacing.accessoryGap))
            trailingContent()
        }
    }
}

/**
 * Inline status line that replaces success toasts for copy/toggle/save feedback.
 * Reserve the row only while a message is shown so layouts do not jump permanently.
 */
@Composable
fun LaneInlineNotice(
    message: String?,
    modifier: Modifier = Modifier,
    isError: Boolean = false
) {
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = CupertinoTokens.Spacing.small)
                .clip(RoundedCornerShape(CupertinoTokens.Radius.medium))
                .background(
                    if (isError) CupertinoColors.systemRed.copy(alpha = 0.12f)
                    else CupertinoColors.systemGreen.copy(alpha = 0.14f)
                )
                .padding(horizontal = CupertinoTokens.Spacing.medium, vertical = CupertinoTokens.Spacing.small),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                contentDescription = null,
                tint = if (isError) CupertinoColors.systemRed else CupertinoColors.systemGreen,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(CupertinoTokens.Spacing.small))
            Text(
                text = message.orEmpty(),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = if (isError) CupertinoColors.systemRed else CupertinoColors.label
            )
        }
    }
}
