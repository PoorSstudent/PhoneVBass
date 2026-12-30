package com.phonevbass.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phonevbass.audio.AudioEngineController
import kotlin.math.log2
import kotlin.math.roundToInt

private const val SWEEP_LOW_HZ = 80f
private const val SWEEP_HIGH_HZ = 400f
private const val DEFAULT_BOX_RATIO = 360f / 130f

/**
 * Interactive 20-second speaker low-end roll-off calibration dialog.
 * Uses a centered card Dialog so horizontal sweep drags never fight bottom-sheet dismiss gestures.
 */
@Composable
fun CalibrationSheet(
    initialCutoffHz: Float,
    englishUi: Boolean,
    onApply: (cutoffHz: Float, boxF0Hz: Float) -> Unit,
    onDismiss: () -> Unit,
) {
    var freqHz by remember(initialCutoffHz) {
        mutableFloatStateOf(initialCutoffHz.coerceIn(SWEEP_LOW_HZ, SWEEP_HIGH_HZ))
    }
    val sweepPlaying by AudioEngineController.sweepPlaying.collectAsState()

    val proportionalBoxF0 = remember(freqHz) {
        (freqHz * DEFAULT_BOX_RATIO).roundToInt().toFloat().coerceIn(120f, 1000f)
    }

    DisposableEffect(Unit) {
        onDispose {
            AudioEngineController.stopCalibrationSweep()
        }
    }

    Dialog(
        onDismissRequest = {
            AudioEngineController.stopCalibrationSweep()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            shape = RoundedCornerShape(14.dp),
            color = VbColors.Card,
            border = BorderStroke(1.dp, VbColors.Border),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = VbStrings.calSheetTitle(englishUi),
                    color = VbColors.Text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )

                Text(
                    text = VbStrings.calSheetDesc(englishUi),
                    color = VbColors.TextMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )

                // Live Frequency Readout + Roll-off Gradient Bar
                VbSubtlePanel {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "${freqHz.roundToInt()} Hz",
                            color = VbColors.Accent,
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = VbStrings.calHint(freqHz, englishUi),
                            color = VbColors.TextMuted,
                            fontSize = 11.5.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(12.dp),
                        ) {
                            val barH = 8.dp.toPx()
                            val barTop = (size.height - barH) / 2f
                            drawRoundRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        VbColors.Green,
                                        VbColors.Orange,
                                        VbColors.Red,
                                    ),
                                ),
                                topLeft = Offset(0f, barTop),
                                size = Size(size.width, barH),
                                cornerRadius = CornerRadius(barH / 2f, barH / 2f),
                            )
                            val lLo = log2(SWEEP_LOW_HZ)
                            val lHi = log2(SWEEP_HIGH_HZ)
                            val frac = ((lHi - log2(freqHz.coerceIn(SWEEP_LOW_HZ, SWEEP_HIGH_HZ))) /
                                (lHi - lLo)).coerceIn(0f, 1f)
                            val markerX = frac * size.width
                            drawLine(
                                color = Color.White,
                                start = Offset(markerX, 0f),
                                end = Offset(markerX, size.height),
                                strokeWidth = 3.dp.toPx(),
                            )
                        }
                    }
                }

                // Reversed log frequency slider (left = 400 Hz, right = 80 Hz)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("400 Hz", color = VbColors.TextSubtle, fontSize = 11.sp)
                        Text("200 Hz", color = VbColors.TextSubtle, fontSize = 11.sp)
                        Text("80 Hz", color = VbColors.TextSubtle, fontSize = 11.sp)
                    }
                    VbLogFreqSlider(
                        freqHz = freqHz,
                        onFreqChange = { next ->
                            freqHz = next
                            if (sweepPlaying) {
                                AudioEngineController.updateCalibrationFreq(next)
                            }
                        },
                        lowHz = SWEEP_LOW_HZ,
                        highHz = SWEEP_HIGH_HZ,
                        defaultHz = 130f,
                    )
                }

                // Play / Stop Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (sweepPlaying) {
                        VbDangerButton(
                            text = VbStrings.calStopTone(englishUi),
                            onClick = { AudioEngineController.stopCalibrationSweep() },
                            modifier = Modifier.weight(1f),
                            minHeight = 42.dp,
                        )
                    } else {
                        VbPrimaryButton(
                            text = VbStrings.calPlayTone(englishUi),
                            onClick = { AudioEngineController.startCalibrationSweep(freqHz) },
                            modifier = Modifier.weight(1f),
                            minHeight = 42.dp,
                        )
                    }
                }

                Text(
                    text = VbStrings.calFooterNote(englishUi, proportionalBoxF0),
                    color = VbColors.TextSubtle,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )

                HorizontalDivider(thickness = 1.dp, color = VbColors.Border)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VbSecondaryButton(
                        text = VbStrings.cancel(englishUi),
                        onClick = {
                            AudioEngineController.stopCalibrationSweep()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    VbPrimaryButton(
                        text = VbStrings.calApply(englishUi),
                        onClick = {
                            AudioEngineController.stopCalibrationSweep()
                            onApply(freqHz.roundToInt().toFloat(), proportionalBoxF0)
                        },
                        modifier = Modifier.weight(1f),
                        minHeight = 40.dp,
                    )
                }
            }
        }
    }
}
