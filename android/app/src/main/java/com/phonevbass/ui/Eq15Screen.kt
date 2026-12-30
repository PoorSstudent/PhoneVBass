package com.phonevbass.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phonevbass.model.DspConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import java.util.Locale

private const val EQ_RANGE_DB = 15f

@Composable
fun Eq15Screen(
    config: DspConfig,
    onUpdateConfig: ((DspConfig) -> DspConfig) -> Unit,
    onBack: () -> Unit,
) {
    val en = config.englishUi
    val statusPad = WindowInsets.statusBars.asPaddingValues()
    val navPad = WindowInsets.navigationBars.asPaddingValues()
    val clipboard = LocalClipboardManager.current

    var importModalOpen by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    val bands = remember(config.eqBandsDb) {
        if (config.eqBandsDb.size == 15) config.eqBandsDb
        else List(15) { i -> config.eqBandsDb.getOrElse(i) { 0f } }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VbColors.Bg)
            .verticalScroll(rememberScrollState())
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
                text = VbStrings.eq15Title(en),
                color = VbColors.Text,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            VbSwitch(
                checked = config.eqEnabled,
                onCheckedChange = { on -> onUpdateConfig { it.copy(eqEnabled = on) } },
                compact = true,
            )
        }

        // ─── Toolbar Card: Actions + Preamp ─────────────────────────────────
        VbCard(padding = PaddingValues(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VbChip(
                    text = VbStrings.eq15ImportExport(en),
                    active = false,
                    onClick = {
                        importText = formatGraphicEqString(bands)
                        importError = null
                        importModalOpen = true
                    },
                )
                VbChip(
                    text = VbStrings.reset(en),
                    active = false,
                    enabled = config.eqEnabled,
                    onClick = {
                        onUpdateConfig {
                            it.copy(eqPreampDb = 0f, eqBandsDb = List(15) { 0f })
                        }
                    },
                )
                Spacer(modifier = Modifier.weight(1f))
                VbBadge(
                    text = if (config.eqEnabled) VbStrings.eqOn(en) else VbStrings.eqOff(en),
                    textColor = if (config.eqEnabled) VbColors.Green else VbColors.TextSubtle,
                    backgroundColor = if (config.eqEnabled) VbColors.GreenBg else VbColors.CardAlt,
                    borderColor = if (config.eqEnabled) VbColors.GreenBorder else VbColors.Border,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            VbLabeledSlider(
                label = VbStrings.eq15Preamp(en),
                valueText = formatSignedDb(config.eqPreampDb),
                value = config.eqPreampDb,
                onValueChange = { v -> onUpdateConfig { it.copy(eqPreampDb = v) } },
                valueRange = -12f..12f,
                step = 0.5f,
                defaultValue = 0f,
                enabled = config.eqEnabled,
            )
        }

        // ─── Interactive Response Curve Canvas + 15 Sliders ─────────────────
        VbCard(
            padding = PaddingValues(14.dp),
            modifier = Modifier.alpha(if (config.eqEnabled) 1f else 0.5f),
        ) {
            Text(
                text = VbStrings.eq15DragHint(en),
                color = VbColors.TextSubtle,
                fontSize = 11.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))

            InteractiveEqCurve(
                bands = bands,
                toneBassDb = config.toneBassDb,
                toneMidDb = config.toneMidDb,
                toneTrebleDb = config.toneTrebleDb,
                enabled = config.eqEnabled,
                onBandChange = { updates ->
                    onUpdateConfig { cur ->
                        val next = if (cur.eqBandsDb.size == 15) cur.eqBandsDb.toMutableList()
                        else MutableList(15) { i -> cur.eqBandsDb.getOrElse(i) { 0f } }
                        updates.forEach { (idx, db) -> next[idx] = db.coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB) }
                        cur.copy(eqBandsDb = next)
                    }
                },
            )

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = VbStrings.eq15ScrollHint(en),
                color = VbColors.TextSubtle,
                fontSize = 10.5.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val minBandWidth = 38.dp
                val fitsAll = maxWidth >= minBandWidth * 15
                val bandW: Dp = if (fitsAll) maxWidth / 15f else minBandWidth

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (fitsAll) Modifier else Modifier.horizontalScroll(rememberScrollState()),
                        ),
                ) {
                    for (i in 0 until 15) {
                        VerticalEqFader(
                            freqHz = DspConfig.EQ_FREQS_HZ[i],
                            gainDb = bands[i],
                            width = bandW,
                            enabled = config.eqEnabled,
                            onGainChange = { nextDb ->
                                onUpdateConfig { cur ->
                                    val next = if (cur.eqBandsDb.size == 15) cur.eqBandsDb.toMutableList()
                                    else MutableList(15) { j -> cur.eqBandsDb.getOrElse(j) { 0f } }
                                    next[i] = nextDb.coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB)
                                    cur.copy(eqBandsDb = next)
                                }
                            },
                        )
                    }
                }
            }
        }

        if (statusBanner != null) {
            Text(
                text = statusBanner ?: "",
                color = VbColors.Green,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }

    // ─── Equalizer APO GraphicEQ Import / Export Dialog ─────────────────────
    if (importModalOpen) {
        Dialog(
            onDismissRequest = { importModalOpen = false },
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
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = VbStrings.eq15ModalTitle(en),
                        color = VbColors.Text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = VbStrings.eq15ModalDesc(en),
                        color = VbColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    )
                    OutlinedTextField(
                        value = importText,
                        onValueChange = {
                            importText = it
                            importError = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(132.dp),
                        textStyle = TextStyle(
                            color = VbColors.Text,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VbColors.Accent,
                            unfocusedBorderColor = VbColors.Border,
                            focusedContainerColor = VbColors.CardAlt,
                            unfocusedContainerColor = VbColors.CardAlt,
                            cursorColor = VbColors.Accent,
                        ),
                        shape = RoundedCornerShape(9.dp),
                    )
                    if (importError != null) {
                        Text(
                            text = importError ?: "",
                            color = VbColors.Red,
                            fontSize = 11.5.sp,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VbSecondaryButton(
                            text = VbStrings.copy(en),
                            onClick = {
                                clipboard.setText(AnnotatedString(importText))
                                statusBanner = VbStrings.copied(en)
                            },
                            modifier = Modifier.weight(1f),
                        )
                        VbPrimaryButton(
                            text = VbStrings.eq15ImportApply(en),
                            onClick = {
                                val parsed = parseGraphicEqTo15(importText)
                                if (parsed != null) {
                                    onUpdateConfig {
                                        it.copy(eqEnabled = true, eqBandsDb = parsed)
                                    }
                                    statusBanner = VbStrings.eq15ImportSuccess(en)
                                    importError = null
                                    importModalOpen = false
                                } else {
                                    importError = VbStrings.eq15ImportError(en)
                                }
                            },
                            modifier = Modifier.weight(1.3f),
                            minHeight = 40.dp,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        VbChip(
                            text = VbStrings.close(en),
                            active = false,
                            onClick = { importModalOpen = false },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InteractiveEqCurve(
    bands: List<Float>,
    toneBassDb: Float,
    toneMidDb: Float,
    toneTrebleDb: Float,
    enabled: Boolean,
    onBandChange: (List<Pair<Int, Float>>) -> Unit,
) {
    val latestOnChange by rememberUpdatedState(onBandChange)
    val lastPainted = remember { mutableStateOf<Pair<Int, Float>?>(null) }

    val logMin = remember { ln(20.0) }
    val logMax = remember { ln(20000.0) }

    fun nearestBandAndDb(pos: Offset, width: Float, height: Float): Pair<Int, Float> {
        val tX = (pos.x / width.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val freq = exp(logMin + tX * (logMax - logMin))
        var bestI = 0
        var bestD = Double.MAX_VALUE
        for (i in DspConfig.EQ_FREQS_HZ.indices) {
            val d = abs(ln(freq) - ln(DspConfig.EQ_FREQS_HZ[i].toDouble()))
            if (d < bestD) {
                bestD = d
                bestI = i
            }
        }
        val tY = (pos.y / height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val rawDb = EQ_RANGE_DB - tY * 2f * EQ_RANGE_DB
        val snapped = (round(rawDb * 2f) * 0.5f).coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB)
        return bestI to snapped
    }

    val toneActive = abs(toneBassDb) > 0.01f || abs(toneMidDb) > 0.01f || abs(toneTrebleDb) > 0.01f

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth()) {
            // Y-axis dB labels
            Column(
                modifier = Modifier
                    .width(26.dp)
                    .height(172.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                for (db in listOf("+12", "+6", "0", "-6", "-12")) {
                    Text(
                        text = db,
                        color = VbColors.TextSubtle,
                        fontSize = 9.5.sp,
                    )
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(172.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(VbColors.CardAlt)
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectTapGestures(
                            onDoubleTap = { pos ->
                                val (idx, _) = nearestBandAndDb(pos, size.width.toFloat(), size.height.toFloat())
                                latestOnChange(listOf(idx to 0f))
                            },
                            onTap = { pos ->
                                val pair = nearestBandAndDb(pos, size.width.toFloat(), size.height.toFloat())
                                latestOnChange(listOf(pair))
                            },
                        )
                    }
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectDragGestures(
                            onDragStart = { pos ->
                                val pair = nearestBandAndDb(pos, size.width.toFloat(), size.height.toFloat())
                                lastPainted.value = pair
                                latestOnChange(listOf(pair))
                            },
                            onDragEnd = { lastPainted.value = null },
                            onDragCancel = { lastPainted.value = null },
                            onDrag = { change, _ ->
                                change.consume()
                                val (idx, db) = nearestBandAndDb(
                                    change.position,
                                    size.width.toFloat(),
                                    size.height.toFloat(),
                                )
                                val prev = lastPainted.value
                                val updates = mutableListOf<Pair<Int, Float>>()
                                if (prev != null && prev.first != idx) {
                                    val lo = minOf(prev.first, idx)
                                    val hi = maxOf(prev.first, idx)
                                    for (i in lo..hi) {
                                        val frac = (i - prev.first).toFloat() / (idx - prev.first).toFloat()
                                        val interp = prev.second + frac * (db - prev.second)
                                        val snapped = (round(interp * 2f) * 0.5f).coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB)
                                        updates.add(i to snapped)
                                    }
                                } else {
                                    updates.add(idx to db)
                                }
                                lastPainted.value = idx to db
                                latestOnChange(updates)
                            },
                        )
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height

                    fun freqToX(f: Double): Float {
                        val t = ((ln(f) - logMin) / (logMax - logMin)).coerceIn(0.0, 1.0)
                        return (t * w).toFloat()
                    }

                    fun dbToY(db: Float): Float {
                        val t = ((EQ_RANGE_DB - db) / (2f * EQ_RANGE_DB)).coerceIn(0f, 1f)
                        return t * h
                    }

                    // Border
                    drawRoundRect(
                        color = VbColors.Border,
                        cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                        style = Stroke(1.dp.toPx()),
                    )

                    // Horizontal dB grid
                    for (db in floatArrayOf(-12f, -6f, 0f, 6f, 12f)) {
                        val y = dbToY(db)
                        drawLine(
                            color = if (abs(db) < 0.01f) VbColors.TextSubtle else VbColors.Border,
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = if (abs(db) < 0.01f) 1.dp.toPx() else 0.7.dp.toPx(),
                        )
                    }

                    // Vertical freq grid
                    for (f in doubleArrayOf(31.5, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)) {
                        val x = freqToX(f)
                        drawLine(
                            color = VbColors.Border,
                            start = Offset(x, 0f),
                            end = Offset(x, h),
                            strokeWidth = 0.6.dp.toPx(),
                        )
                    }

                    val samples = 100
                    val zeroY = dbToY(0f)
                    val eqPath = Path()
                    val fillPath = Path()
                    val combPath = Path()

                    for (s in 0 until samples) {
                        val frac = s.toDouble() / (samples - 1)
                        val f = exp(logMin + frac * (logMax - logMin))
                        val eqDb = interpEq15Db(bands, f)
                        val x = freqToX(f)
                        val y = dbToY(eqDb)
                        if (s == 0) {
                            eqPath.moveTo(x, y)
                            fillPath.moveTo(x, zeroY)
                            fillPath.lineTo(x, y)
                        } else {
                            eqPath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }

                        if (toneActive) {
                            val combDb = (eqDb + approxHomeToneDb(toneBassDb, toneMidDb, toneTrebleDb, f))
                                .coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB)
                            val cy = dbToY(combDb)
                            if (s == 0) combPath.moveTo(x, cy) else combPath.lineTo(x, cy)
                        }
                    }

                    fillPath.lineTo(w, zeroY)
                    fillPath.close()

                    drawPath(path = fillPath, color = VbColors.AccentSoft)

                    if (toneActive) {
                        drawPath(
                            path = combPath,
                            color = VbColors.Orange,
                            style = Stroke(
                                width = 1.6.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                            ),
                        )
                    }

                    drawPath(
                        path = eqPath,
                        color = VbColors.Accent,
                        style = Stroke(
                            width = 2.4.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )

                    // Control dots
                    for (i in DspConfig.EQ_FREQS_HZ.indices) {
                        val cx = freqToX(DspConfig.EQ_FREQS_HZ[i].toDouble())
                        val cy = dbToY(bands[i])
                        drawCircle(color = Color.White, radius = 3.8.dp.toPx(), center = Offset(cx, cy))
                        drawCircle(
                            color = VbColors.Accent,
                            radius = 3.8.dp.toPx(),
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.6.dp.toPx()),
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 32.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            for (lbl in listOf("31", "125", "500", "1k", "4k", "16k")) {
                Text(text = lbl, color = VbColors.TextSubtle, fontSize = 9.5.sp)
            }
        }
    }
}

@Composable
private fun VerticalEqFader(
    freqHz: Int,
    gainDb: Float,
    width: Dp,
    enabled: Boolean,
    onGainChange: (Float) -> Unit,
) {
    val latestOnChange by rememberUpdatedState(onGainChange)

    fun dbFromY(y: Float, height: Float, padPx: Float): Float {
        val span = (height - padPx * 2f).coerceAtLeast(1f)
        val t = ((y - padPx) / span).coerceIn(0f, 1f)
        val raw = EQ_RANGE_DB - t * 2f * EQ_RANGE_DB
        return (round(raw * 2f) * 0.5f).coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB)
    }

    Column(
        modifier = Modifier.width(width),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = formatEqGainShort(gainDb),
            color = if (abs(gainDb) > 0.05f) VbColors.Accent else VbColors.TextSubtle,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        Box(
            modifier = Modifier
                .width(width)
                .height(148.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(
                        onDoubleTap = { latestOnChange(0f) },
                        onTap = { pos ->
                            latestOnChange(dbFromY(pos.y, size.height.toFloat(), 10.dp.toPx()))
                        },
                    )
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectVerticalDragGestures(
                        onDragStart = { pos ->
                            latestOnChange(dbFromY(pos.y, size.height.toFloat(), 10.dp.toPx()))
                        },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            latestOnChange(dbFromY(change.position.y, size.height.toFloat(), 10.dp.toPx()))
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val padPx = 10.dp.toPx()
                val top = padPx
                val bot = size.height - padPx
                val span = (bot - top).coerceAtLeast(1f)
                val cx = size.width / 2f
                val midY = (top + bot) / 2f
                val railW = 4.dp.toPx()

                drawRoundRect(
                    color = VbColors.TrackOff,
                    topLeft = Offset(cx - railW / 2f, top),
                    size = Size(railW, span),
                    cornerRadius = CornerRadius(railW / 2f, railW / 2f),
                )
                drawLine(
                    color = VbColors.TextSubtle,
                    start = Offset(cx - 6.dp.toPx(), midY),
                    end = Offset(cx + 6.dp.toPx(), midY),
                    strokeWidth = 1.dp.toPx(),
                )

                val frac = ((EQ_RANGE_DB - gainDb) / (2f * EQ_RANGE_DB)).coerceIn(0f, 1f)
                val thumbY = top + frac * span
                val fillTop = minOf(midY, thumbY)
                val fillBot = maxOf(midY, thumbY)
                if (fillBot > fillTop) {
                    drawRoundRect(
                        color = VbColors.Accent,
                        topLeft = Offset(cx - railW / 2f, fillTop),
                        size = Size(railW, fillBot - fillTop),
                        cornerRadius = CornerRadius(railW / 2f, railW / 2f),
                    )
                }

                val r = 6.5.dp.toPx()
                drawCircle(color = Color.White, radius = r, center = Offset(cx, thumbY))
                drawCircle(
                    color = VbColors.Accent,
                    radius = r,
                    center = Offset(cx, thumbY),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }
        Text(
            text = formatFreqShort(freqHz),
            color = VbColors.TextMuted,
            fontSize = 10.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

private fun interpEq15Db(gains: List<Float>, freqHz: Double): Float {
    val freqs = DspConfig.EQ_FREQS_HZ
    val lf = ln(freqHz)
    if (lf <= ln(freqs.first().toDouble())) return gains.first()
    if (lf >= ln(freqs.last().toDouble())) return gains.last()
    for (i in 0 until freqs.size - 1) {
        val l0 = ln(freqs[i].toDouble())
        val l1 = ln(freqs[i + 1].toDouble())
        if (lf in l0..l1) {
            val t = ((lf - l0) / (l1 - l0)).toFloat()
            return gains[i] * (1f - t) + gains[i + 1] * t
        }
    }
    return 0f
}

/**
 * Exact RBJ Audio EQ Cookbook biquad magnitude response (dB) matching desktop `eq15.rs`.
 */
private fun approxHomeToneDb(bassDb: Float, midDb: Float, trebleDb: Float, freqHz: Double): Float {
    val fs = 48_000.0
    val q = 0.707
    var sum = 0.0
    if (abs(bassDb) > 0.01f) sum += rbjLowShelfDb(freqHz, 120.0, q, bassDb.toDouble(), fs)
    if (abs(midDb) > 0.01f) sum += rbjPeakingDb(freqHz, 1000.0, q, midDb.toDouble(), fs)
    if (abs(trebleDb) > 0.01f) sum += rbjHighShelfDb(freqHz, 6000.0, q, trebleDb.toDouble(), fs)
    return sum.toFloat()
}

private fun biquadMagDb(
    b0: Double, b1: Double, b2: Double,
    a0: Double, a1: Double, a2: Double,
    freq: Double, fs: Double,
): Double {
    val w = 2.0 * PI * freq / fs
    val cos1 = cos(w)
    val sin1 = sin(w)
    val cos2 = cos(2.0 * w)
    val sin2 = sin(2.0 * w)
    val numRe = b0 + b1 * cos1 + b2 * cos2
    val numIm = -b1 * sin1 - b2 * sin2
    val denRe = a0 + a1 * cos1 + a2 * cos2
    val denIm = -a1 * sin1 - a2 * sin2
    val mag2 = (numRe * numRe + numIm * numIm) / (denRe * denRe + denIm * denIm).coerceAtLeast(1e-24)
    return 10.0 * log10(mag2.coerceAtLeast(1e-24))
}

private fun rbjPeakingDb(freq: Double, f0: Double, q: Double, gainDb: Double, fs: Double): Double {
    val a = 10.0.pow(gainDb / 40.0)
    val w0 = 2.0 * PI * f0 / fs
    val cosW0 = cos(w0)
    val alpha = sin(w0) / (2.0 * q)
    return biquadMagDb(
        1.0 + alpha * a, -2.0 * cosW0, 1.0 - alpha * a,
        1.0 + alpha / a, -2.0 * cosW0, 1.0 - alpha / a,
        freq, fs,
    )
}

private fun rbjLowShelfDb(freq: Double, f0: Double, q: Double, gainDb: Double, fs: Double): Double {
    val a = 10.0.pow(gainDb / 40.0)
    val w0 = 2.0 * PI * f0 / fs
    val cosW0 = cos(w0)
    val alpha = sin(w0) / (2.0 * q)
    val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
    return biquadMagDb(
        a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha),
        2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0),
        a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha),
        (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha,
        -2.0 * ((a - 1.0) + (a + 1.0) * cosW0),
        (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha,
        freq, fs,
    )
}

private fun rbjHighShelfDb(freq: Double, f0: Double, q: Double, gainDb: Double, fs: Double): Double {
    val a = 10.0.pow(gainDb / 40.0)
    val w0 = 2.0 * PI * f0 / fs
    val cosW0 = cos(w0)
    val alpha = sin(w0) / (2.0 * q)
    val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
    return biquadMagDb(
        a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha),
        -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0),
        a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha),
        (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha,
        2.0 * ((a - 1.0) - (a + 1.0) * cosW0),
        (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha,
        freq, fs,
    )
}

internal fun formatGraphicEqString(bands: List<Float>): String {
    val pairs = DspConfig.EQ_FREQS_HZ.indices.joinToString("; ") { i ->
        val f = DspConfig.EQ_FREQS_HZ[i]
        val g = bands.getOrElse(i) { 0f }
        val gStr = if (abs(g - round(g)) < 0.05f) String.format(Locale.US, "%.0f", g)
        else String.format(Locale.US, "%.1f", g)
        "$f $gStr"
    }
    return "GraphicEQ: $pairs"
}

/**
 * Parses an Equalizer APO `GraphicEQ:` string (any point count, incl. 31-band)
 * and log-frequency interpolates onto the 15 ISO 266 PhoneVBass bands.
 */
internal fun parseGraphicEqTo15(input: String): List<Float>? {
    val headerIdx = input.indexOf("GraphicEQ:", ignoreCase = true)
    val body = if (headerIdx >= 0) {
        input.substring(headerIdx + "GraphicEQ:".length).trim()
    } else {
        input.trim()
    }
    if (body.isEmpty()) return null

    val points = mutableListOf<Pair<Double, Double>>()
    val segments = body.split(Regex("[;\n\r,]+"))
    val ws = Regex("\\s+")
    for (seg in segments) {
        val tokens = seg.trim().split(ws).filter { it.isNotEmpty() }
        if (tokens.size >= 2) {
            val f = tokens[0].toDoubleOrNull()
            val g = tokens[1].toDoubleOrNull()
            if (f != null && g != null && f in 10.0..30000.0 && g.isFinite()) {
                points.add(f to g)
            }
        }
    }
    if (points.isEmpty()) return null
    points.sortBy { it.first }

    return DspConfig.EQ_FREQS_HZ.map { targetHz ->
        val tf = ln(targetHz.toDouble())
        val raw = when {
            points.size == 1 -> points.first().second
            targetHz <= points.first().first -> points.first().second
            targetHz >= points.last().first -> points.last().second
            else -> {
                var result = 0.0
                for (i in 0 until points.size - 1) {
                    val f0 = points[i].first
                    val f1 = points[i + 1].first
                    if (targetHz.toDouble() in f0..f1) {
                        val l0 = ln(f0)
                        val l1 = ln(f1)
                        val t = if (l1 > l0) (tf - l0) / (l1 - l0) else 0.0
                        result = points[i].second * (1.0 - t) + points[i + 1].second * t
                        break
                    }
                }
                result
            }
        }
        (round(raw.toFloat() * 2f) * 0.5f).coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB)
    }
}
