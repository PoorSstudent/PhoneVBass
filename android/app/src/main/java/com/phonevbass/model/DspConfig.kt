package com.phonevbass.model

data class DspConfig(
    val masterEnabled: Boolean = true,
    val vbassEnabled: Boolean = true,
    val bassPct: Float = 50f,
    val toneBassDb: Float = 0f,
    val toneMidDb: Float = 0f,
    val toneTrebleDb: Float = 0f,
    val cutoffHz: Float = 130f,
    val boxF0Hz: Float = 360f,
    val warmthPct: Float = 50f,
    val isoAdptPct: Float = 60f,
    val protectDb: Float = -5.0f,
    val oemCompatMode: Boolean = false,
    val asymMode: Int = 0,
    val asymHpfHz: Float = 195f,
    val eqEnabled: Boolean = false,
    val eqPreampDb: Float = 0f,
    val eqBandsDb: List<Float> = List(EQ_BAND_COUNT) { 0f },
    val excludedPackages: Set<String> = emptySet(),
    val englishUi: Boolean = false
) {
    /** Output true-peak ceiling in dBTP (-3.0 in OEM compatibility mode, -1.0 default). */
    val ceilingDb: Float
        get() = if (oemCompatMode) -3.0f else -1.0f

    /** Returns a sanitized copy guaranteed to lie within valid DSP parameter bounds. */
    fun clamped(): DspConfig {
        val sanitizedBands = List(EQ_BAND_COUNT) { idx ->
            eqBandsDb.getOrElse(idx) { 0f }.finiteOr(0f).coerceIn(-15f, 15f)
        }
        return copy(
            bassPct = bassPct.finiteOr(50f).coerceIn(0f, 100f),
            toneBassDb = toneBassDb.finiteOr(0f).coerceIn(-4f, 4f),
            toneMidDb = toneMidDb.finiteOr(0f).coerceIn(-4f, 4f),
            toneTrebleDb = toneTrebleDb.finiteOr(0f).coerceIn(-4f, 4f),
            cutoffHz = cutoffHz.finiteOr(130f).coerceIn(80f, 400f),
            boxF0Hz = boxF0Hz.finiteOr(360f).coerceIn(120f, 1000f),
            warmthPct = warmthPct.finiteOr(50f).coerceIn(0f, 100f),
            isoAdptPct = isoAdptPct.finiteOr(60f).coerceIn(0f, 100f),
            protectDb = protectDb.finiteOr(-5.0f).coerceIn(-18f, 0f),
            asymMode = asymMode.coerceIn(0, 2),
            asymHpfHz = asymHpfHz.finiteOr(195f).coerceIn(160f, 240f),
            eqPreampDb = eqPreampDb.finiteOr(0f).coerceIn(-12f, 12f),
            eqBandsDb = sanitizedBands
        )
    }

    private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

    companion object {
        const val EQ_BAND_COUNT = 15
        val EQ_FREQS_HZ = listOf(
            25, 40, 63, 100, 160, 250, 400, 630, 1000, 1600, 2500, 4000, 6300, 10000, 16000
        )
    }
}
