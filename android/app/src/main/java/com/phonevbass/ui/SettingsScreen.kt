package com.phonevbass.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phonevbass.audio.AudioEngineController
import com.phonevbass.model.DspConfig
import com.phonevbass.model.ServiceUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import java.util.Locale

@Composable
fun SettingsScreen(
    config: DspConfig,
    uiState: ServiceUiState,
    focusSetupSection: Boolean,
    onUpdateConfig: ((DspConfig) -> DspConfig) -> Unit,
    onResetAll: () -> Unit,
    onOpenEq15: () -> Unit,
    onBack: () -> Unit,
) {
    val en = config.englishUi
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scrollState = rememberScrollState()
    val statusPad = WindowInsets.statusBars.asPaddingValues()
    val navPad = WindowInsets.navigationBars.asPaddingValues()

    var copiedAdb by remember { mutableStateOf(false) }
    var appPickerOpen by remember { mutableStateOf(false) }
    var confirmResetOpen by remember { mutableStateOf(false) }
    var setupCardOffsetY by remember { mutableIntStateOf(0) }
    var didScrollToSetup by remember { mutableStateOf(false) }

    LaunchedEffect(focusSetupSection, setupCardOffsetY) {
        if (focusSetupSection && !didScrollToSetup && setupCardOffsetY > 0) {
            didScrollToSetup = true
            scrollState.animateScrollTo(setupCardOffsetY)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VbColors.Bg)
            .verticalScroll(scrollState)
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = statusPad.calculateTopPadding() + 12.dp,
                bottom = navPad.calculateBottomPadding() + 24.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ─── Top Bar ────────────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onBack),
                shape = RoundedCornerShape(8.dp),
                color = VbColors.Card,
                border = BorderStroke(1.dp, VbColors.Border),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = VbStrings.back(en),
                        tint = VbColors.Text,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = VbStrings.settings(en),
                color = VbColors.Text,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            VbChip(
                text = VbStrings.langToggle(en),
                active = false,
                onClick = { onUpdateConfig { it.copy(englishUi = !it.englishUi) } },
            )
        }

        // ─── 1. 15-Band Graphic EQ Entry Card ───────────────────────────────
        VbCard(
            padding = PaddingValues(0.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenEq15)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = VbColors.AccentSoft,
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Equalizer,
                            contentDescription = null,
                            tint = VbColors.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = VbStrings.eq15EntryTitle(en),
                        color = VbColors.Text,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = VbStrings.eq15EntrySub(en),
                        color = VbColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                VbBadge(
                    text = if (config.eqEnabled) VbStrings.eqOn(en) else VbStrings.eqOff(en),
                    textColor = if (config.eqEnabled) VbColors.Green else VbColors.TextSubtle,
                    backgroundColor = if (config.eqEnabled) VbColors.GreenBg else VbColors.CardAlt,
                    borderColor = if (config.eqEnabled) VbColors.GreenBorder else VbColors.Border,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = VbColors.TextSubtle,
                )
            }
        }

        // ─── 2. Phone Speaker Tuning (Advanced VBS) ─────────────────────────
        VbCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = VbStrings.advVbassTitle(en),
                    color = VbColors.Text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                VbChip(
                    text = VbStrings.advResetDefaults(en),
                    active = false,
                    onClick = {
                        onUpdateConfig {
                            it.copy(
                                cutoffHz = 130f,
                                boxF0Hz = 360f,
                                warmthPct = 50f,
                                isoAdptPct = 60f,
                                protectDb = -5.0f,
                                asymMode = 0,
                                asymHpfHz = 195f,
                                oemCompatMode = false,
                            )
                        }
                    },
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            VbLabeledSlider(
                label = VbStrings.paramCutoff(en),
                subtitle = "80 – 400 Hz",
                valueText = "${config.cutoffHz.toInt()} Hz",
                value = config.cutoffHz,
                onValueChange = { v -> onUpdateConfig { it.copy(cutoffHz = v) } },
                valueRange = 80f..400f,
                step = 1f,
                defaultValue = 130f,
            )
            Spacer(modifier = Modifier.height(8.dp))

            VbLabeledSlider(
                label = VbStrings.paramBoxF0(en),
                subtitle = "120 – 1000 Hz",
                valueText = "${config.boxF0Hz.toInt()} Hz",
                value = config.boxF0Hz,
                onValueChange = { v -> onUpdateConfig { it.copy(boxF0Hz = v) } },
                valueRange = 120f..1000f,
                step = 5f,
                defaultValue = 360f,
            )
            Spacer(modifier = Modifier.height(8.dp))

            VbLabeledSlider(
                label = VbStrings.paramWarmth(en),
                subtitle = VbStrings.paramWarmthSub(en),
                valueText = "${config.warmthPct.toInt()}%",
                value = config.warmthPct,
                onValueChange = { v -> onUpdateConfig { it.copy(warmthPct = v) } },
                valueRange = 0f..100f,
                step = 1f,
                defaultValue = 50f,
            )
            Spacer(modifier = Modifier.height(8.dp))

            VbLabeledSlider(
                label = VbStrings.paramProtect(en),
                subtitle = VbStrings.paramProtectSub(en),
                valueText = String.format(Locale.US, "%.1f dBFS", config.protectDb),
                value = config.protectDb,
                onValueChange = { v -> onUpdateConfig { it.copy(protectDb = v) } },
                valueRange = -18f..0f,
                step = 0.5f,
                defaultValue = -5.0f,
            )

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(thickness = 1.dp, color = VbColors.Border)
            Spacer(modifier = Modifier.height(12.dp))

            // Asymmetric Dual-Speaker Earpiece Protection
            Text(
                text = VbStrings.asymTitle(en),
                color = VbColors.Text,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = VbStrings.asymSub(en),
                color = VbColors.TextMuted,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    0 to VbStrings.asymOff(en),
                    1 to VbStrings.asymLeft(en),
                    2 to VbStrings.asymRight(en),
                ).forEach { (mode, label) ->
                    val active = config.asymMode == mode
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onUpdateConfig { it.copy(asymMode = mode) } },
                        shape = RoundedCornerShape(8.dp),
                        color = if (active) VbColors.AccentSoft else VbColors.CardAlt,
                        border = BorderStroke(1.dp, if (active) VbColors.Accent else VbColors.Border),
                    ) {
                        Text(
                            text = label,
                            color = if (active) VbColors.Accent else VbColors.TextMuted,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .padding(vertical = 8.dp)
                                .fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }

            if (config.asymMode != 0) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val is195 = abs(config.asymHpfHz - 195f) < 10f
                    VbChip(
                        text = VbStrings.asymFreq195(en),
                        active = is195,
                        onClick = { onUpdateConfig { it.copy(asymHpfHz = 195f) } },
                    )
                    VbChip(
                        text = VbStrings.asymFreq220(en),
                        active = !is195,
                        onClick = { onUpdateConfig { it.copy(asymHpfHz = 220f) } },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    1 to VbStrings.asymTestLeft(en),
                    2 to VbStrings.asymTestRight(en),
                ).forEach { (ch, label) ->
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { AudioEngineController.playEarpieceTestTone(ch) },
                        shape = RoundedCornerShape(8.dp),
                        color = VbColors.CardAlt,
                        border = BorderStroke(1.dp, VbColors.Border),
                    ) {
                        Text(
                            text = label,
                            color = VbColors.Accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .padding(vertical = 7.dp)
                                .fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(thickness = 1.dp, color = VbColors.Border)
            Spacer(modifier = Modifier.height(12.dp))

            // OEM Audio Compatibility Mode
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = VbStrings.oemCompatTitle(en),
                        color = VbColors.Text,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = VbStrings.oemCompatSub(en),
                        color = VbColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                VbSwitch(
                    checked = config.oemCompatMode,
                    onCheckedChange = { on -> onUpdateConfig { it.copy(oemCompatMode = on) } },
                    compact = true,
                )
            }
        }

        // ─── 3. Rootless Global Audio Setup Guide ───────────────────────────
        VbCard(
            modifier = Modifier.onGloballyPositioned { coords ->
                setupCardOffsetY = coords.positionInParent().y.roundToInt()
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = VbStrings.setupWizardTitle(en),
                    color = VbColors.Text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                VbChip(
                    text = VbStrings.refresh(en),
                    active = false,
                    onClick = { AudioEngineController.refreshDiagnostics(context) },
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Live Diagnostics Summary Panel
            VbSubtlePanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VbHealthPill(
                        status = uiState.health,
                        label = VbStrings.healthLabel(en, uiState.health),
                        onClick = { AudioEngineController.refreshDiagnostics(context) },
                    )
                    Text(
                        text = if (en) uiState.statusReasonEn else uiState.statusReasonZh,
                        color = VbColors.Text,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (uiState.exclusiveLoopbackActive) {
                        String.format(
                            Locale.US,
                            "Exclusive Loopback  ·  In %.1f dB  ·  Out %.1f dB  ·  GR %.1f dB",
                            uiState.inPeakDb,
                            uiState.outPeakDb,
                            uiState.gr4aDb,
                        )
                    } else {
                        String.format(
                            Locale.US,
                            "Sessions: %d/%d  ·  In %.1f dB  ·  Out %.1f dB  ·  GR %.1f dB",
                            uiState.mutedSessionsCount,
                            uiState.activeSessionsCount,
                            uiState.inPeakDb,
                            uiState.outPeakDb,
                            uiState.gr4aDb,
                        )
                    },
                    color = VbColors.TextSubtle,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Two-Tier Routing Mode Overview
            VbSubtlePanel(
                borderColor = if (uiState.shizukuGranted) VbColors.GreenBorder else VbColors.AccentBorder,
            ) {
                Text(
                    text = VbStrings.setupTier1Title(en),
                    color = if (uiState.shizukuGranted) VbColors.Green else VbColors.Accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = VbStrings.setupTier1Body(en),
                    color = VbColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(thickness = 1.dp, color = VbColors.Border)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = VbStrings.setupTier2Title(en),
                    color = VbColors.Text,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = VbStrings.setupTier2Body(en),
                    color = VbColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Shizuku Authorization
            VbSubtlePanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = VbStrings.shizukuStatusTitle(en),
                            color = VbColors.Text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = when {
                                uiState.shizukuGranted -> VbStrings.shizukuGranted(en)
                                uiState.shizukuAvailable -> VbStrings.shizukuNotGranted(en)
                                else -> VbStrings.shizukuMissing(en)
                            },
                            color = when {
                                uiState.shizukuGranted -> VbColors.Green
                                uiState.shizukuAvailable -> VbColors.Orange
                                else -> VbColors.TextMuted
                            },
                            fontSize = 11.5.sp,
                        )
                    }
                    if (uiState.shizukuAvailable && !uiState.shizukuGranted) {
                        Spacer(modifier = Modifier.width(8.dp))
                        VbPrimaryButton(
                            text = VbStrings.shizukuRequestBtn(en),
                            onClick = { AudioEngineController.requestShizukuPermission() },
                            minHeight = 36.dp,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // One-Time ADB DUMP Grant Command
            VbSubtlePanel {
                Text(
                    text = VbStrings.adbGrantTitle(en),
                    color = VbColors.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (uiState.dumpGranted) VbStrings.dumpGrantedLabel(en)
                    else VbStrings.dumpMissingLabel(en),
                    color = if (uiState.dumpGranted) VbColors.Green else VbColors.TextMuted,
                    fontSize = 11.5.sp,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .clickable {
                            clipboard.setText(AnnotatedString(VbStrings.ADB_DUMP_CMD))
                            copiedAdb = true
                        },
                    shape = RoundedCornerShape(7.dp),
                    color = VbColors.Bg,
                    border = BorderStroke(1.dp, VbColors.Border),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = VbStrings.ADB_DUMP_CMD,
                            color = VbColors.Accent,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = VbStrings.copy(en),
                            tint = if (copiedAdb) VbColors.Green else VbColors.TextMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (copiedAdb) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = VbStrings.copied(en),
                        color = VbColors.Green,
                        fontSize = 10.5.sp,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Battery Optimization Whitelist + ROM Keep-Alive Tips
            VbSubtlePanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = VbStrings.batteryTitle(en),
                            color = VbColors.Text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (uiState.batteryUnrestricted) VbStrings.batteryOk(en)
                            else VbStrings.batteryRestricted(en),
                            color = if (uiState.batteryUnrestricted) VbColors.Green else VbColors.Orange,
                            fontSize = 11.5.sp,
                        )
                    }
                    if (!uiState.batteryUnrestricted) {
                        Spacer(modifier = Modifier.width(8.dp))
                        VbSecondaryButton(
                            text = VbStrings.batteryBtn(en),
                            onClick = {
                                val pkgUri = Uri.parse("package:${context.packageName}")
                                val direct = Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    pkgUri,
                                )
                                runCatching { context.startActivity(direct) }
                                    .onFailure {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                                            )
                                        }
                                    }
                            },
                            minHeight = 34.dp,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = VbStrings.batteryRomTip(en),
                    color = VbColors.TextSubtle,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }

            // Android 15+ Screen Share Protection Friendly Tip
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = VbColors.AccentSoft,
                border = BorderStroke(1.dp, VbColors.AccentBorder),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = VbColors.Accent,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = VbStrings.a15NoticeTitle(en),
                            color = VbColors.Text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = VbStrings.a15NoticeBody(en),
                            color = VbColors.TextMuted,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = VbStrings.capturePrivacySleepNote(en),
                            color = VbColors.TextSubtle,
                            fontSize = 10.5.sp,
                            lineHeight = 14.5.sp,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // App Exclusion Picker
            VbSubtlePanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = VbStrings.excludeAppsTitle(en),
                            color = VbColors.Text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = VbStrings.excludeAppsSub(en, config.excludedPackages.size),
                            color = VbColors.TextMuted,
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    VbSecondaryButton(
                        text = VbStrings.excludeManageBtn(en),
                        onClick = { appPickerOpen = true },
                        minHeight = 36.dp,
                    )
                }
            }
        }

        // ─── 4. About & Reset Defaults ──────────────────────────────────────
        VbCard {
            Text(
                text = VbStrings.aboutTitle(en),
                color = VbColors.Text,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${VbStrings.APP_NAME} ${VbStrings.APP_VERSION}",
                    color = VbColors.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                val coreLabel = when {
                    uiState.coreVersion.startsWith("PhoneVBass-DSP", ignoreCase = true) ||
                        uiState.coreVersion.contains("Core ", ignoreCase = true) -> uiState.coreVersion
                    uiState.coreVersion.contains("sls", ignoreCase = true) -> "Core ${uiState.coreVersion}"
                    else -> VbStrings.CORE_DISPLAY_VERSION
                }
                VbBadge(text = coreLabel)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = VbStrings.aboutCredits(en),
                color = VbColors.TextMuted,
                fontSize = 11.5.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .clickable {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(VbStrings.GITHUB_URL)),
                            )
                        }
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "GitHub: ${VbStrings.GITHUB_REPO}",
                    color = VbColors.Accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = VbColors.Accent,
                    modifier = Modifier.size(14.dp),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            VbDangerButton(
                text = VbStrings.aboutResetAll(en),
                onClick = { confirmResetOpen = true },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    // ─── App Exclusion Picker Dialog ────────────────────────────────────────
    if (appPickerOpen) {
        AppExclusionDialog(
            englishUi = en,
            excludedPackages = config.excludedPackages,
            onTogglePackage = { pkg, excluded ->
                onUpdateConfig { cur ->
                    val next = cur.excludedPackages.toMutableSet()
                    if (excluded) next.add(pkg) else next.remove(pkg)
                    cur.copy(excludedPackages = next)
                }
            },
            onDismiss = { appPickerOpen = false },
        )
    }

    // ─── Reset Confirmation Dialog ──────────────────────────────────────────
    if (confirmResetOpen) {
        AlertDialog(
            onDismissRequest = { confirmResetOpen = false },
            containerColor = VbColors.Card,
            titleContentColor = VbColors.Text,
            textContentColor = VbColors.TextMuted,
            title = { Text(VbStrings.aboutResetConfirmTitle(en), fontWeight = FontWeight.Bold) },
            text = { Text(VbStrings.aboutResetConfirmBody(en), fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    confirmResetOpen = false
                    onResetAll()
                }) {
                    Text(VbStrings.reset(en), color = VbColors.Red, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetOpen = false }) {
                    Text(VbStrings.cancel(en), color = VbColors.TextMuted)
                }
            },
        )
    }
}

@Composable
private fun AppExclusionDialog(
    englishUi: Boolean,
    excludedPackages: Set<String>,
    onTogglePackage: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<Pair<String, String>>?>(null) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            AudioEngineController.getInstalledLaunchableApps(context)
                .map { it.packageName to it.label }
                .sortedBy { it.second.lowercase() }
        }
        apps = loaded
    }

    val filtered = remember(apps, query) {
        val list = apps ?: return@remember null
        val q = query.trim().lowercase()
        if (q.isEmpty()) list
        else list.filter { (pkg, lbl) ->
            lbl.lowercase().contains(q) || pkg.lowercase().contains(q)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 28.dp),
            shape = RoundedCornerShape(14.dp),
            color = VbColors.Card,
            border = BorderStroke(1.dp, VbColors.Border),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = VbStrings.excludeAppsTitle(englishUi),
                    color = VbColors.Text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            VbStrings.excludeSearchHint(englishUi),
                            color = VbColors.TextSubtle,
                            fontSize = 12.5.sp,
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = TextStyle(color = VbColors.Text, fontSize = 13.sp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VbColors.Accent,
                        unfocusedBorderColor = VbColors.Border,
                        focusedContainerColor = VbColors.CardAlt,
                        unfocusedContainerColor = VbColors.CardAlt,
                        cursorColor = VbColors.Accent,
                    ),
                    shape = RoundedCornerShape(9.dp),
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 380.dp),
                ) {
                    when {
                        filtered == null -> {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(180.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("…", color = VbColors.TextMuted, fontSize = 18.sp)
                            }
                        }
                        filtered.isEmpty() -> {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(180.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    VbStrings.excludeEmpty(englishUi),
                                    color = VbColors.TextSubtle,
                                    fontSize = 12.5.sp,
                                )
                            }
                        }
                        else -> {
                            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                                items(filtered, key = { it.first }) { (pkg, lbl) ->
                                    val checked = excludedPackages.contains(pkg)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onTogglePackage(pkg, !checked) }
                                            .padding(horizontal = 4.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { onTogglePackage(pkg, it) },
                                            colors = CheckboxDefaults.colors(
                                                checkedColor = VbColors.Accent,
                                                uncheckedColor = VbColors.TextSubtle,
                                                checkmarkColor = VbColors.AccentText,
                                            ),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = lbl,
                                                color = VbColors.Text,
                                                fontSize = 13.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = pkg,
                                                color = VbColors.TextSubtle,
                                                fontSize = 10.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    VbPrimaryButton(
                        text = VbStrings.done(englishUi),
                        onClick = onDismiss,
                        minHeight = 38.dp,
                    )
                }
            }
        }
    }
}
