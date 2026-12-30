package com.phonevbass.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phonevbass.model.HealthStatus
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin
import java.util.Locale

/**
 * Exact dark slate/indigo palette mirroring desktop LaptopVBass (`src/ui/theme.rs`).
 */
object VbColors {
    val Bg = Color(17, 19, 24)               // #111318
    val Card = Color(25, 28, 36)             // #191C24
    val CardAlt = Color(33, 37, 48)          // #212530
    val Border = Color(46, 51, 64)           // #2E3340
    val Text = Color(240, 243, 248)          // #F0F3F8
    val TextMuted = Color(156, 166, 184)     // #9CA6B8
    val TextSubtle = Color(112, 122, 140)    // #707A8C
    val Accent = Color(0x3B, 0x82, 0xF6)     // #3B82F6
    val AccentDeep = Color(0x25, 0x63, 0xEB) // #2563EB
    val AccentSoft = Color(0x3B, 0x82, 0xF6, 42)
    val AccentBorder = Color(0x3B, 0x82, 0xF6, 110)
    val AccentText = Color.White
    val TrackOff = Color(56, 62, 76)         // #383E4C

    val Green = Color(34, 197, 94)           // #22C55E
    val GreenBg = Color(34, 197, 94, 34)
    val GreenBorder = Color(34, 197, 94, 86)

    val Orange = Color(245, 158, 11)         // #F59E0B
    val OrangeBg = Color(245, 158, 11, 36)
    val OrangeBorder = Color(245, 158, 11, 90)

    val Red = Color(239, 68, 68)             // #EF4444
    val RedBg = Color(239, 68, 68, 38)
    val RedBorder = Color(239, 68, 68, 100)

    fun healthDotAndBg(status: HealthStatus): Triple<Color, Color, Color> = when (status) {
        HealthStatus.GREEN -> Triple(Green, GreenBg, GreenBorder)
        HealthStatus.ORANGE -> Triple(Orange, OrangeBg, OrangeBorder)
        HealthStatus.RED -> Triple(Red, RedBg, RedBorder)
    }
}

private val DarkColorScheme = darkColorScheme(
    primary = VbColors.Accent,
    onPrimary = VbColors.AccentText,
    secondary = VbColors.AccentSoft,
    onSecondary = VbColors.Text,
    background = VbColors.Bg,
    onBackground = VbColors.Text,
    surface = VbColors.Card,
    onSurface = VbColors.Text,
    surfaceVariant = VbColors.CardAlt,
    onSurfaceVariant = VbColors.TextMuted,
    outline = VbColors.Border,
    error = VbColors.Red,
    onError = Color.White,
)

private val PhoneVBassTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp,
        color = VbColors.Text,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = VbColors.Text,
    ),
    titleSmall = TextStyle(
        fontSize = 14.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = VbColors.Text,
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        color = VbColors.Text,
        lineHeight = 18.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 11.5.sp,
        color = VbColors.TextMuted,
        lineHeight = 16.sp,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = VbColors.TextMuted,
    ),
    labelSmall = TextStyle(
        fontSize = 10.5.sp,
        color = VbColors.TextSubtle,
    ),
)

@Composable
fun PhoneVBassTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = PhoneVBassTypography,
        content = content,
    )
}

/**
 * Rounded card container matching LaptopVBass `card_frame` (12dp radius, 1dp hairline border).
 */
@Composable
fun VbCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(16.dp),
    borderColor: Color = VbColors.Border,
    backgroundColor: Color = VbColors.Card,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(padding),
            content = content,
        )
    }
}

/**
 * Recessed sub-panel matching LaptopVBass `subtle_panel_frame` (10dp radius).
 */
@Composable
fun VbSubtlePanel(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    borderColor: Color = VbColors.Border,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = VbColors.CardAlt,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(padding),
            content = content,
        )
    }
}

/**
 * Compact badge matching LaptopVBass `badge`.
 */
@Composable
fun VbBadge(
    text: String,
    modifier: Modifier = Modifier,
    textColor: Color = VbColors.TextMuted,
    backgroundColor: Color = VbColors.CardAlt,
    borderColor: Color = VbColors.Border,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * Live status pill with solid Green / Orange / Red dot matching LaptopVBass `health_pill`.
 */
@Composable
fun VbHealthPill(
    status: HealthStatus,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (dot, bg, border) = VbColors.healthDotAndBg(status)
    Surface(
        modifier = modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = bg,
        border = BorderStroke(1.dp, border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.5.dp)
                    .background(dot, CircleShape),
            )
            Text(
                text = label,
                color = dot,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Signature PhoneVBass waveform app mark matching LaptopVBass's procedural `.ico`.
 */
@Composable
fun VbWaveformLogo(
    size: Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(size * 0.24f)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF4B91FA), VbColors.Accent, VbColors.AccentDeep),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val path = Path()
            val steps = 32
            for (i in 0..steps) {
                val nx = 0.14f + (0.86f - 0.14f) * (i.toFloat() / steps)
                val waveY = 0.5f - 0.21f *
                    sin((nx - 0.18f) * 2f * PI.toFloat() * 1.45f) *
                    exp(-((nx - 0.50f) * 3.2f).pow(2))
                val px = nx * w
                val py = waveY * h
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(
                path = path,
                color = Color.White,
                style = Stroke(
                    width = w * 0.095f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

/**
 * Tactile animated pill toggle switch matching LaptopVBass `toggle_switch` & `small_toggle_switch`.
 */
@Composable
fun VbSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val trackW = if (compact) 40.dp else 48.dp
    val trackH = if (compact) 22.dp else 26.dp
    val knobSize = if (compact) 16.dp else 20.dp
    val pad = (trackH - knobSize) / 2f

    val trackColor by animateColorAsState(
        targetValue = if (checked) VbColors.Accent else VbColors.TrackOff,
        animationSpec = tween(140),
        label = "switchTrack",
    )
    val knobOffset by animateDpAsState(
        targetValue = if (checked) trackW - knobSize - pad else pad,
        animationSpec = tween(140),
        label = "switchKnob",
    )

    Box(
        modifier = modifier
            .size(trackW, trackH)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(trackColor)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = knobOffset)
                .size(knobSize)
                .background(Color.White, CircleShape)
                .border(0.5.dp, Color.Black.copy(alpha = 0.14f), CircleShape),
        )
    }
}

/**
 * Sleek flat horizontal slider with filled accent track, bipolar center tick, and double-tap reset.
 * Mirrors LaptopVBass `custom_hslider` with comfortable Android touch hit target.
 */
@Composable
fun VbFlatSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float,
    defaultValue: Float,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val minVal = valueRange.start
    val maxVal = valueRange.endInclusive
    val span = (maxVal - minVal).coerceAtLeast(1e-6f)
    val isBipolar = minVal < -0.01f && maxVal > 0.01f

    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinish by rememberUpdatedState(onValueChangeFinished)
    val latestDefault by rememberUpdatedState(defaultValue)

    fun quantize(raw: Float): Float {
        val stepped = if (step > 0f) {
            round((raw - minVal) / step) * step + minVal
        } else {
            raw
        }
        return stepped.coerceIn(minVal, maxVal)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .pointerInput(enabled, minVal, maxVal, step) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onDoubleTap = {
                        latestOnChange(latestDefault.coerceIn(minVal, maxVal))
                        latestOnFinish?.invoke()
                    },
                    onTap = { pos ->
                        val padPx = 10.dp.toPx()
                        val trackW = (size.width - padPx * 2f).coerceAtLeast(1f)
                        val t = ((pos.x - padPx) / trackW).coerceIn(0f, 1f)
                        latestOnChange(quantize(minVal + t * span))
                        latestOnFinish?.invoke()
                    },
                )
            }
            .pointerInput(enabled, minVal, maxVal, step) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { pos ->
                        val padPx = 10.dp.toPx()
                        val trackW = (size.width - padPx * 2f).coerceAtLeast(1f)
                        val t = ((pos.x - padPx) / trackW).coerceIn(0f, 1f)
                        latestOnChange(quantize(minVal + t * span))
                    },
                    onDragEnd = { latestOnFinish?.invoke() },
                    onDragCancel = { latestOnFinish?.invoke() },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val padPx = 10.dp.toPx()
                        val trackW = (size.width - padPx * 2f).coerceAtLeast(1f)
                        val t = ((change.position.x - padPx) / trackW).coerceIn(0f, 1f)
                        latestOnChange(quantize(minVal + t * span))
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val padPx = 10.dp.toPx()
            val trackLeft = padPx
            val trackRight = size.width - padPx
            val trackW = (trackRight - trackLeft).coerceAtLeast(1f)
            val cy = size.height / 2f
            val railH = 5.5.dp.toPx()
            val railR = CornerRadius(railH / 2f, railH / 2f)

            drawRoundRect(
                color = VbColors.TrackOff,
                topLeft = Offset(trackLeft, cy - railH / 2f),
                size = Size(trackW, railH),
                cornerRadius = railR,
            )

            val frac = ((value - minVal) / span).coerceIn(0f, 1f)
            val thumbX = trackLeft + frac * trackW

            if (isBipolar) {
                val zeroFrac = ((0f - minVal) / span).coerceIn(0f, 1f)
                val zeroX = trackLeft + zeroFrac * trackW
                drawLine(
                    color = VbColors.TextSubtle,
                    start = Offset(zeroX, cy - 7.dp.toPx()),
                    end = Offset(zeroX, cy + 7.dp.toPx()),
                    strokeWidth = 1.2.dp.toPx(),
                )
                val fillLeft = minOf(zeroX, thumbX)
                val fillRight = maxOf(zeroX, thumbX)
                if (fillRight > fillLeft) {
                    drawRoundRect(
                        color = VbColors.Accent,
                        topLeft = Offset(fillLeft, cy - railH / 2f),
                        size = Size(fillRight - fillLeft, railH),
                        cornerRadius = railR,
                    )
                }
            } else {
                drawRoundRect(
                    color = VbColors.Accent,
                    topLeft = Offset(trackLeft, cy - railH / 2f),
                    size = Size((thumbX - trackLeft).coerceAtLeast(0f), railH),
                    cornerRadius = railR,
                )
            }

            val thumbR = 8.5.dp.toPx()
            drawCircle(
                color = VbColors.AccentSoft,
                radius = thumbR + 4.dp.toPx(),
                center = Offset(thumbX, cy),
            )
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(thumbX, cy),
            )
            drawCircle(
                color = VbColors.Accent,
                radius = thumbR,
                center = Offset(thumbX, cy),
                style = Stroke(width = 2.2.dp.toPx()),
            )
        }
    }
}

/**
 * Reversed logarithmic frequency slider: left = `highHz`, right = `lowHz`.
 * Matches LaptopVBass `custom_log_freq_slider` for natural human pitch calibration.
 */
@Composable
fun VbLogFreqSlider(
    freqHz: Float,
    onFreqChange: (Float) -> Unit,
    lowHz: Float,
    highHz: Float,
    defaultHz: Float,
    modifier: Modifier = Modifier,
) {
    val lLo = log2(lowHz)
    val lHi = log2(highHz)
    val latestOnChange by rememberUpdatedState(onFreqChange)

    fun freqFromX(x: Float, width: Float, padPx: Float): Float {
        val trackW = (width - padPx * 2f).coerceAtLeast(1f)
        val t = ((x - padPx) / trackW).coerceIn(0f, 1f)
        return 2f.pow(lHi - t * (lHi - lLo)).roundToInt().toFloat().coerceIn(lowHz, highHz)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .pointerInput(lowHz, highHz) {
                detectTapGestures(
                    onDoubleTap = { latestOnChange(defaultHz.coerceIn(lowHz, highHz)) },
                    onTap = { pos -> latestOnChange(freqFromX(pos.x, size.width.toFloat(), 10.dp.toPx())) },
                )
            }
            .pointerInput(lowHz, highHz) {
                detectHorizontalDragGestures(
                    onDragStart = { pos ->
                        latestOnChange(freqFromX(pos.x, size.width.toFloat(), 10.dp.toPx()))
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        latestOnChange(freqFromX(change.position.x, size.width.toFloat(), 10.dp.toPx()))
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val padPx = 10.dp.toPx()
            val trackLeft = padPx
            val trackRight = size.width - padPx
            val trackW = (trackRight - trackLeft).coerceAtLeast(1f)
            val cy = size.height / 2f
            val railH = 6.dp.toPx()
            val railR = CornerRadius(railH / 2f, railH / 2f)

            drawRoundRect(
                color = VbColors.TrackOff,
                topLeft = Offset(trackLeft, cy - railH / 2f),
                size = Size(trackW, railH),
                cornerRadius = railR,
            )

            val frac = ((lHi - log2(freqHz.coerceIn(lowHz, highHz))) / (lHi - lLo)).coerceIn(0f, 1f)
            val thumbX = trackLeft + frac * trackW

            drawRoundRect(
                color = VbColors.Accent,
                topLeft = Offset(trackLeft, cy - railH / 2f),
                size = Size((thumbX - trackLeft).coerceAtLeast(0f), railH),
                cornerRadius = railR,
            )

            val thumbR = 9.5.dp.toPx()
            drawCircle(
                color = VbColors.AccentSoft,
                radius = thumbR + 4.5.dp.toPx(),
                center = Offset(thumbX, cy),
            )
            drawCircle(
                color = Color.White,
                radius = thumbR,
                center = Offset(thumbX, cy),
            )
            drawCircle(
                color = VbColors.Accent,
                radius = thumbR,
                center = Offset(thumbX, cy),
                style = Stroke(width = 2.4.dp.toPx()),
            )
        }
    }
}

/**
 * Labeled horizontal slider row with value readout matching LaptopVBass `labeled_slider`.
 */
@Composable
fun VbLabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float,
    defaultValue: Float,
    subtitle: String? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = label,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) VbColors.Text else VbColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        color = VbColors.TextSubtle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = valueText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = if (enabled) VbColors.Accent else VbColors.TextSubtle,
            )
        }
        VbFlatSlider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            step = step,
            defaultValue = defaultValue,
            enabled = enabled,
        )
    }
}

@Composable
fun VbPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 42.dp,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(minHeight),
        shape = RoundedCornerShape(9.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = VbColors.Accent,
            contentColor = VbColors.AccentText,
            disabledContainerColor = VbColors.TrackOff,
            disabledContentColor = VbColors.TextSubtle,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp),
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun VbSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 40.dp,
) {
    Surface(
        modifier = modifier
            .height(minHeight)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(9.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(9.dp),
        color = VbColors.CardAlt,
        border = BorderStroke(1.dp, VbColors.Border),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = VbColors.Text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun VbDangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 40.dp,
) {
    Surface(
        modifier = modifier
            .height(minHeight)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(9.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(9.dp),
        color = VbColors.RedBg,
        border = BorderStroke(1.dp, VbColors.RedBorder),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = VbColors.Red,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun VbChip(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textColorOverride: Color? = null,
) {
    val bg = if (active) VbColors.AccentSoft else VbColors.CardAlt
    val border = if (active) VbColors.Accent else VbColors.Border
    val txt = textColorOverride ?: if (active) VbColors.Accent else VbColors.TextMuted
    Surface(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(7.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(7.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
    ) {
        Text(
            text = text,
            color = txt,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

fun formatSignedDb(v: Float): String {
    return if (abs(v) < 0.05f) "0.0 dB" else String.format(Locale.US, "%+.1f dB", v)
}

fun formatEqGainShort(v: Float): String {
    return if (abs(v) < 0.05f) "0"
    else if (abs(v - round(v)) < 0.05f) String.format(Locale.US, "%+.0f", v)
    else String.format(Locale.US, "%+.1f", v)
}

fun formatFreqShort(hz: Int): String {
    return if (hz >= 1000) {
        val k = hz / 1000f
        if (abs(k - round(k)) < 0.05f) String.format(Locale.US, "%.0fk", k)
        else String.format(Locale.US, "%.1fk", k)
    } else {
        hz.toString()
    }
}
