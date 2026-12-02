package com.saltktv.spw.ktv.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun KtvText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = KtvPalette.TextPrimary,
    fontSize: TextUnit = 13.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    textAlign: TextAlign = TextAlign.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = color,
            fontSize = fontSize,
            fontWeight = fontWeight,
            textAlign = textAlign,
            letterSpacing = letterSpacing
        ),
        maxLines = maxLines,
        overflow = overflow
    )
}

@Composable
fun KtvSectionCard(
    modifier: Modifier = Modifier,
    backgroundColor: Color = KtvPalette.GlassSurfaceSubtle,
    borderColor: Color = KtvPalette.BorderHairline,
    cornerRadius: Dp = KtvRadius.Lg,
    paddingHorizontal: Dp = 14.dp,
    paddingVertical: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(backgroundColor)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = paddingHorizontal, vertical = paddingVertical),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
fun KtvStatusPill(
    text: String,
    accent: Color = KtvPalette.Cyan,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(KtvRadius.Pill)
    Box(
        modifier = modifier
            .clip(shape)
            .background(accent.copy(alpha = 0.14f))
            .border(1.dp, accent.copy(alpha = 0.34f), shape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        KtvText(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent
        )
    }
}

/**
 * Sleek dark frosted-glass tooltip. When [text] is null/blank the content is rendered
 * directly with zero overhead, so every call site can pass an optional hint freely.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KtvTooltip(
    text: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    if (text.isNullOrBlank()) {
        content()
        return
    }
    val tip = text
    TooltipArea(
        tooltip = {
            val shape = RoundedCornerShape(KtvRadius.Sm)
            Box(
                modifier = Modifier
                    .clip(shape)
                    .background(KtvPalette.GlassSurfaceElevated)
                    .border(1.dp, KtvPalette.BorderSubtle, shape)
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                KtvText(
                    text = tip,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = KtvPalette.TextPrimary
                )
            }
        },
        modifier = modifier,
        delayMillis = 300,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 16.dp)),
        content = content
    )
}

/**
 * Refined glass icon/text toolbar button with desktop hover feedback and optional count badge.
 */
@Composable
fun KtvIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: KtvIconType? = null,
    label: String? = null,
    badgeCount: Int? = null,
    active: Boolean = false,
    accent: Color = KtvPalette.Cyan,
    enabled: Boolean = true,
    height: Dp = 32.dp,
    tooltip: String? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(KtvRadius.Sm)

    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled -> Color(0x0DFFFFFF)
            active -> accent.copy(alpha = if (hovered) 0.26f else 0.18f)
            hovered -> KtvPalette.ControlSurfaceHover
            else -> KtvPalette.ControlSurface
        },
        animationSpec = tween(140)
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            !enabled -> Color(0x0DFFFFFF)
            active -> accent.copy(alpha = 0.44f)
            hovered -> KtvPalette.BorderSubtle
            else -> KtvPalette.BorderHairline
        },
        animationSpec = tween(140)
    )
    val fgColor = when {
        !enabled -> KtvPalette.TextSubtle
        active -> if (accent == KtvPalette.Rose) Color(0xFFFFA3B8) else accent
        hovered -> KtvPalette.TextPrimary
        else -> KtvPalette.TextSecondary
    }

    val horizontalPadding = when {
        label != null || badgeCount != null -> 9.dp
        else -> 0.dp
    }

    KtvTooltip(text = if (label.isNullOrBlank()) tooltip else null) {
        Box(
            modifier = modifier
                .height(height)
                .defaultMinSize(minWidth = height)
                .clip(shape)
                .background(bgColor)
                .border(1.dp, borderColor, shape)
                .then(
                    if (enabled) {
                        Modifier
                            .hoverable(interactionSource)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
                    } else Modifier
                )
                .padding(horizontal = horizontalPadding),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (icon != null) {
                    KtvVectorIcon(icon = icon, tint = fgColor, size = 14.dp)
                }
                if (label != null) {
                    KtvText(
                        text = label,
                        color = fgColor,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
                if (badgeCount != null && badgeCount > 0) {
                    Box(
                        modifier = Modifier
                            .height(16.dp)
                            .defaultMinSize(minWidth = 16.dp)
                            .clip(RoundedCornerShape(KtvRadius.Pill))
                            .background(KtvPalette.Rose)
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        KtvText(
                            text = if (badgeCount > 99) "99+" else "$badgeCount",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}

/**
 * Primary/Secondary CTA button for modals, cards, and chips.
 */
@Composable
fun KtvActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: KtvIconType? = null,
    primary: Boolean = false,
    active: Boolean = false,
    accent: Color = KtvPalette.Rose,
    enabled: Boolean = true,
    compact: Boolean = false
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(if (compact) KtvRadius.Xs else KtvRadius.Sm)

    val bgBrush: Brush = when {
        !enabled -> Brush.horizontalGradient(listOf(Color(0x12FFFFFF), Color(0x12FFFFFF)))
        primary -> Brush.horizontalGradient(
            listOf(
                accent.copy(alpha = if (hovered) 1.0f else 0.90f),
                if (accent == KtvPalette.Rose) KtvPalette.RoseLight.copy(alpha = if (hovered) 1.0f else 0.88f)
                else accent.copy(alpha = if (hovered) 0.85f else 0.72f)
            )
        )
        active -> Brush.horizontalGradient(
            listOf(accent.copy(alpha = if (hovered) 0.28f else 0.20f), accent.copy(alpha = if (hovered) 0.22f else 0.14f))
        )
        else -> Brush.horizontalGradient(
            listOf(
                if (hovered) KtvPalette.ControlSurfaceHover else KtvPalette.ControlSurface,
                if (hovered) KtvPalette.ControlSurfaceHover else KtvPalette.ControlSurface
            )
        )
    }

    val borderColor = when {
        !enabled -> Color(0x10FFFFFF)
        primary -> Color.Transparent
        active -> accent.copy(alpha = 0.45f)
        hovered -> KtvPalette.BorderSubtle
        else -> KtvPalette.BorderHairline
    }

    val fgColor = when {
        !enabled -> KtvPalette.TextSubtle
        primary -> Color.White
        active -> if (accent == KtvPalette.Rose) Color(0xFFFFA3B8) else accent
        hovered -> KtvPalette.TextPrimary
        else -> KtvPalette.TextSecondary
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(bgBrush)
            .border(1.dp, borderColor, shape)
            .then(
                if (enabled) {
                    Modifier
                        .hoverable(interactionSource)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
                } else Modifier
            )
            .padding(
                horizontal = if (compact) 8.dp else 12.dp,
                vertical = if (compact) 5.dp else 7.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) {
                KtvVectorIcon(icon = icon, tint = fgColor, size = if (compact) 12.dp else 13.dp)
            }
            KtvText(
                text = label,
                color = fgColor,
                fontSize = if (compact) 11.sp else 12.sp,
                fontWeight = if (primary || active) FontWeight.SemiBold else FontWeight.Medium
            )
        }
    }
}

/**
 * Compact segmented control (used for Vocal Mode: 伴奏 | 导唱 | 原唱 and Picker Tabs).
 */
@Composable
fun KtvSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = KtvPalette.Cyan,
    accentOverrides: Map<Int, Color> = emptyMap(),
    equalWidth: Boolean = false
) {
    val containerShape = RoundedCornerShape(KtvRadius.Sm)
    Row(
        modifier = modifier
            .clip(containerShape)
            .background(Color(0x10FFFFFF))
            .border(1.dp, KtvPalette.BorderHairline, containerShape)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val itemAccent = accentOverrides[idx] ?: accent
            val interactionSource = remember { MutableInteractionSource() }
            val hovered by interactionSource.collectIsHoveredAsState()
            val itemShape = RoundedCornerShape(KtvRadius.Xs)

            val bg by animateColorAsState(
                targetValue = when {
                    selected -> itemAccent.copy(alpha = 0.22f)
                    hovered -> Color(0x14FFFFFF)
                    else -> Color.Transparent
                },
                animationSpec = tween(140)
            )
            val textColor = when {
                selected -> if (itemAccent == KtvPalette.Rose) Color(0xFFFFA3B8) else Color(0xFFE0F2FE)
                hovered -> KtvPalette.TextPrimary
                else -> KtvPalette.TextMuted
            }

            Box(
                modifier = Modifier
                    .then(if (equalWidth) Modifier.weight(1f) else Modifier)
                    .clip(itemShape)
                    .background(bg)
                    .hoverable(interactionSource)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interactionSource, indication = null) { onSelect(idx) }
                    .padding(horizontal = if (equalWidth) 4.dp else 9.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                KtvText(
                    text = label,
                    fontSize = 11.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = textColor
                )
            }
        }
    }
}

/**
 * Compact unified pitch stepper: [ − | 原调/+2 | + ].
 */
@Composable
fun KtvPitchStepper(
    semitones: Float,
    onDecrease: () -> Unit,
    onReset: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(KtvRadius.Sm)
    val intSemi = semitones.roundToInt()
    val shifted = intSemi != 0
    val label = when {
        intSemi > 0 -> "+$intSemi"
        intSemi < 0 -> "$intSemi"
        else -> "原调"
    }

    Row(
        modifier = modifier
            .height(30.dp)
            .clip(shape)
            .background(Color(0x10FFFFFF))
            .border(
                1.dp,
                if (shifted) KtvPalette.Gold.copy(alpha = 0.35f) else KtvPalette.BorderHairline,
                shape
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StepperCell(text = "−", tooltip = "降调 (-1 半音 · 快捷键 [)", onClick = onDecrease)
        val resetInteraction = remember { MutableInteractionSource() }
        val resetHovered by resetInteraction.collectIsHoveredAsState()
        Box(
            modifier = Modifier
                .widthIn(min = 38.dp)
                .height(30.dp)
                .background(if (resetHovered) Color(0x18FFFFFF) else Color.Transparent)
                .hoverable(resetInteraction)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = resetInteraction, indication = null, onClick = onReset)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            KtvText(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (shifted) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    shifted -> KtvPalette.Gold
                    resetHovered -> KtvPalette.TextPrimary
                    else -> KtvPalette.TextSecondary
                }
            )
        }
        StepperCell(text = "+", tooltip = "升调 (+1 半音 · 快捷键 ])", onClick = onIncrease)
    }
}

@Composable
private fun StepperCell(text: String, tooltip: String, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    KtvTooltip(text = tooltip) {
        Box(
            modifier = Modifier
                .height(30.dp)
                .background(if (hovered) Color(0x1FFFFFFF) else Color.Transparent)
                .hoverable(interactionSource)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            KtvText(
                text = text,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (hovered) KtvPalette.TextPrimary else KtvPalette.TextSecondary
            )
        }
    }
}

@Composable
fun KtvToggleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    accent: Color = KtvPalette.Mint,
    modifier: Modifier = Modifier
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) accent else Color(0x28FFFFFF),
        animationSpec = tween(160)
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 16.dp else 2.dp,
        animationSpec = tween(160)
    )
    Box(
        modifier = modifier
            .size(width = 36.dp, height = 20.dp)
            .clip(RoundedCornerShape(KtvRadius.Pill))
            .background(trackColor)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

/**
 * High-precision horizontal fader slider for the floating 4-stem mixer and mic gain.
 */
@Composable
fun KtvFaderSlider(
    label: String,
    value: Float,
    minValue: Float = 0f,
    maxValue: Float = 1.5f,
    accent: Color = KtvPalette.Cyan,
    onValueChange: (Float) -> Unit,
    valueFormatter: (Float) -> String = { "${(it * 100f).roundToInt()}%" },
    modifier: Modifier = Modifier
) {
    val span = (maxValue - minValue).coerceAtLeast(0.01f)
    val fraction = ((value - minValue) / span).coerceIn(0f, 1f)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            KtvText(text = label, fontSize = 11.sp, color = KtvPalette.TextSecondary, fontWeight = FontWeight.Medium)
            KtvText(text = valueFormatter(value), fontSize = 11.sp, color = accent, fontWeight = FontWeight.Bold)
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp)
                .pointerHoverIcon(PointerIcon.Hand)
                .pointerInput(minValue, maxValue) {
                    detectTapGestures { offset ->
                        val ratio = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        onValueChange(minValue + ratio * span)
                    }
                }
                .pointerInput(minValue, maxValue) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        val ratio = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        onValueChange(minValue + ratio * span)
                    }
                }
        ) {
            val trackH = 4.5.dp.toPx()
            val cy = size.height / 2f
            val r = trackH / 2f
            drawRoundRect(
                color = Color(0x26FFFFFF),
                topLeft = Offset(0f, cy - r),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(r, r)
            )
            val fillW = (size.width * fraction).coerceAtLeast(0f)
            if (fillW > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(listOf(accent.copy(alpha = 0.62f), accent)),
                    topLeft = Offset(0f, cy - r),
                    size = Size(fillW, trackH),
                    cornerRadius = CornerRadius(r, r)
                )
            }
            val thumbR = 5.5.dp.toPx()
            val thumbX = fillW.coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))
            drawCircle(color = accent.copy(alpha = 0.30f), radius = thumbR + 3.dp.toPx(), center = Offset(thumbX, cy))
            drawCircle(color = Color.White, radius = thumbR, center = Offset(thumbX, cy))
        }
    }
}
