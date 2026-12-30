package com.phonevbass.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phonevbass.model.DspConfig
import com.phonevbass.model.ServiceUiState
import kotlin.math.abs

@Composable
fun HomeScreen(
    config: DspConfig,
    uiState: ServiceUiState,
    onToggleCapture: (Boolean) -> Unit,
    onUpdateConfig: ((DspConfig) -> DspConfig) -> Unit,
    onOpenCalibration: () -> Unit,
    onOpenSettings: (focusSetup: Boolean) -> Unit,
) {
    val en = config.englishUi
    val statusPad = WindowInsets.statusBars.asPaddingValues()
    val navPad = WindowInsets.navigationBars.asPaddingValues()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VbColors.Bg)
            .verticalScroll(rememberScrollState())
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = statusPad.calculateTopPadding() + 12.dp,
                bottom = navPad.calculateBottomPadding() + 20.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ─── Top Bar ────────────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VbWaveformLogo(size = 28.dp)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = VbStrings.APP_NAME,
                color = VbColors.Text,
                fontSize = 18.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.weight(1f))
            VbHealthPill(
                status = uiState.health,
                label = VbStrings.healthLabel(en, uiState.health),
                onClick = { onOpenSettings(true) },
            )
            Spacer(modifier = Modifier.width(6.dp))
            VbChip(
                text = VbStrings.langToggle(en),
                active = false,
                onClick = { onUpdateConfig { it.copy(englishUi = !it.englishUi) } },
            )
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onOpenSettings(false) },
                shape = RoundedCornerShape(8.dp),
                color = VbColors.Card,
                border = BorderStroke(1.dp, VbColors.Border),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = VbStrings.settings(en),
                        tint = VbColors.Text,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // ─── Compact Actionable Amber Banners ───────────────────────────────
        val hasMutePermission = uiState.shizukuGranted || uiState.dumpGranted
        if (!hasMutePermission) {
            CompactWarningBanner(
                title = VbStrings.setupBannerTitle(en),
                body = VbStrings.setupBannerBody(en),
                actionLabel = VbStrings.goConfigure(en),
                onAction = { onOpenSettings(true) },
            )
        }

        if (uiState.oemAudioDetected.isNotEmpty()) {
            val names = uiState.oemAudioDetected.joinToString(" / ")
            CompactWarningBanner(
                title = VbStrings.oemBannerTitle(en, names),
                body = VbStrings.oemBannerBody(en),
                actionLabel = if (config.oemCompatMode) {
                    VbStrings.compatActiveChip(en)
                } else {
                    VbStrings.enableCompat(en)
                },
                actionHighlighted = config.oemCompatMode,
                onAction = {
                    if (!config.oemCompatMode) {
                        onUpdateConfig { it.copy(oemCompatMode = true) }
                    } else {
                        onOpenSettings(false)
                    }
                },
            )
        }

        // ─── Hero Card: Global Capture Master + Virtual Bass + Strength ─────
        VbCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = VbStrings.globalServiceTitle(en),
                            color = VbColors.Text,
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (uiState.capturing) {
                            VbBadge(
                                text = if (uiState.exclusiveLoopbackActive) {
                                    VbStrings.exclusiveBadge(en)
                                } else {
                                    VbStrings.fallbackBadge(en)
                                },
                                textColor = if (uiState.exclusiveLoopbackActive) VbColors.Green else VbColors.Accent,
                                backgroundColor = if (uiState.exclusiveLoopbackActive) VbColors.GreenBg else VbColors.AccentSoft,
                                borderColor = if (uiState.exclusiveLoopbackActive) VbColors.GreenBorder else VbColors.AccentBorder,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = when {
                            uiState.capturing && uiState.exclusiveLoopbackActive ->
                                VbStrings.globalServiceExclusiveOn(en)
                            uiState.capturing ->
                                VbStrings.globalServiceOn(
                                    en,
                                    uiState.activeSessionsCount,
                                    uiState.mutedSessionsCount,
                                )
                            uiState.shizukuGranted ->
                                VbStrings.globalServiceExclusiveOff(en)
                            else ->
                                VbStrings.globalServiceOff(en)
                        },
                        color = if (uiState.capturing && uiState.exclusiveLoopbackActive) {
                            VbColors.Green
                        } else {
                            VbColors.TextMuted
                        },
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                VbSwitch(
                    checked = uiState.capturing,
                    onCheckedChange = onToggleCapture,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (uiState.exclusiveLoopbackActive || uiState.shizukuGranted) {
                    VbStrings.exclusiveSleepNote(en)
                } else {
                    VbStrings.capturePrivacySleepNote(en)
                },
                color = VbColors.TextSubtle,
                fontSize = 10.5.sp,
                lineHeight = 14.5.sp,
            )

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(thickness = 1.dp, color = VbColors.Border)
            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = VbStrings.vbassToggleTitle(en),
                        color = VbColors.Text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (config.vbassEnabled) {
                            VbStrings.vbassToggleOn(en)
                        } else {
                            VbStrings.vbassToggleOff(en)
                        },
                        color = VbColors.TextMuted,
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                VbSwitch(
                    checked = config.vbassEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateConfig { it.copy(vbassEnabled = enabled) }
                    },
                    compact = true,
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (config.vbassEnabled) 1f else 0.5f),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = VbStrings.vbassStrength(en),
                        color = VbColors.Text,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = VbStrings.doubleTapReset50(en),
                        color = VbColors.TextSubtle,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${config.bassPct.toInt()}%",
                        color = VbColors.Accent,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                VbFlatSlider(
                    value = config.bassPct,
                    onValueChange = { v -> onUpdateConfig { it.copy(bassPct = v) } },
                    valueRange = 0f..100f,
                    step = 1f,
                    defaultValue = 50f,
                    enabled = config.vbassEnabled,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("0%", color = VbColors.TextSubtle, fontSize = 10.5.sp)
                    Text("50%", color = VbColors.TextSubtle, fontSize = 10.5.sp)
                    Text("100%", color = VbColors.TextSubtle, fontSize = 10.5.sp)
                }
            }
        }

        // ─── Card 2: Quick 3-Band Tone Overlay (±4.0 dB) ────────────────────
        val toneIsFlat = abs(config.toneBassDb) < 0.05f &&
            abs(config.toneMidDb) < 0.05f &&
            abs(config.toneTrebleDb) < 0.05f

        VbCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = VbStrings.quickToneTitle(en),
                        color = VbColors.Text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = VbStrings.quickToneSub(en),
                        color = VbColors.TextMuted,
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                VbChip(
                    text = VbStrings.reset(en),
                    active = false,
                    enabled = !toneIsFlat,
                    onClick = {
                        onUpdateConfig {
                            it.copy(toneBassDb = 0f, toneMidDb = 0f, toneTrebleDb = 0f)
                        }
                    },
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            VbLabeledSlider(
                label = VbStrings.toneBass(en),
                subtitle = "120 Hz",
                valueText = formatSignedDb(config.toneBassDb),
                value = config.toneBassDb,
                onValueChange = { v -> onUpdateConfig { it.copy(toneBassDb = v) } },
                valueRange = -4f..4f,
                step = 0.5f,
                defaultValue = 0f,
            )
            Spacer(modifier = Modifier.height(10.dp))
            VbLabeledSlider(
                label = VbStrings.toneMid(en),
                subtitle = "1 kHz",
                valueText = formatSignedDb(config.toneMidDb),
                value = config.toneMidDb,
                onValueChange = { v -> onUpdateConfig { it.copy(toneMidDb = v) } },
                valueRange = -4f..4f,
                step = 0.5f,
                defaultValue = 0f,
            )
            Spacer(modifier = Modifier.height(10.dp))
            VbLabeledSlider(
                label = VbStrings.toneTreble(en),
                subtitle = "6 kHz",
                valueText = formatSignedDb(config.toneTrebleDb),
                value = config.toneTrebleDb,
                onValueChange = { v -> onUpdateConfig { it.copy(toneTrebleDb = v) } },
                valueRange = -4f..4f,
                step = 0.5f,
                defaultValue = 0f,
            )
        }

        // ─── Card 3: Speaker Low-End Calibration Card ───────────────────────
        VbCard(
            padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = VbColors.AccentSoft,
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = VbColors.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = VbStrings.calibrateTitle(en),
                        color = VbColors.Text,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = VbStrings.calibrateSub(en, config.cutoffHz, config.boxF0Hz),
                        color = VbColors.TextMuted,
                        fontSize = 11.5.sp,
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VbSecondaryButton(
                    text = VbStrings.calibrateBtn(en),
                    onClick = onOpenCalibration,
                    modifier = Modifier.weight(1f),
                )
                VbPrimaryButton(
                    text = VbStrings.advancedSettingsBtn(en),
                    onClick = { onOpenSettings(false) },
                    modifier = Modifier.weight(1f),
                    minHeight = 40.dp,
                )
            }
        }
    }
}

@Composable
private fun CompactWarningBanner(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
    actionHighlighted: Boolean = false,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = VbColors.OrangeBg,
        border = BorderStroke(1.dp, VbColors.OrangeBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = VbColors.Orange,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = VbColors.Text,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = body,
                    color = VbColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
                Spacer(modifier = Modifier.height(7.dp))
                VbChip(
                    text = actionLabel,
                    active = actionHighlighted,
                    textColorOverride = if (actionHighlighted) VbColors.Green else VbColors.Orange,
                    onClick = onAction,
                )
            }
        }
    }
}
