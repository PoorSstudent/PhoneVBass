package com.phonevbass.model

import android.content.Context
import android.content.SharedPreferences

object PresetStore {
    private const val PREFS_NAME = "phone_vbass_prefs"
    private const val KEY_CONFIG_JSON = "dsp_config_v1"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): DspConfig {
        val raw = prefs(context).getString(KEY_CONFIG_JSON, null) ?: return DspConfig()
        return try {
            fromJsonString(raw)
        } catch (_: Exception) {
            DspConfig()
        }
    }

    fun save(context: Context, config: DspConfig) {
        val sanitized = config.clamped()
        prefs(context).edit()
            .putString(KEY_CONFIG_JSON, toJsonString(sanitized))
            .apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_CONFIG_JSON).apply()
    }

    /**
     * Encodes [DspConfig] to standard JSON with zero Android runtime dependency so it can be
     * transported verbatim across `IAudioPolicyEngine` Binder IPC and unit-tested on pure JVM.
     */
    fun toJsonString(config: DspConfig): String {
        val c = config.clamped()
        val sb = StringBuilder(384)
        sb.append('{')
        sb.append("\"masterEnabled\":").append(c.masterEnabled).append(',')
        sb.append("\"vbassEnabled\":").append(c.vbassEnabled).append(',')
        sb.append("\"bassPct\":").append(finiteDouble(c.bassPct)).append(',')
        sb.append("\"toneBassDb\":").append(finiteDouble(c.toneBassDb)).append(',')
        sb.append("\"toneMidDb\":").append(finiteDouble(c.toneMidDb)).append(',')
        sb.append("\"toneTrebleDb\":").append(finiteDouble(c.toneTrebleDb)).append(',')
        sb.append("\"cutoffHz\":").append(finiteDouble(c.cutoffHz)).append(',')
        sb.append("\"boxF0Hz\":").append(finiteDouble(c.boxF0Hz)).append(',')
        sb.append("\"warmthPct\":").append(finiteDouble(c.warmthPct)).append(',')
        sb.append("\"isoAdptPct\":").append(finiteDouble(c.isoAdptPct)).append(',')
        sb.append("\"protectDb\":").append(finiteDouble(c.protectDb)).append(',')
        sb.append("\"oemCompatMode\":").append(c.oemCompatMode).append(',')
        sb.append("\"asymMode\":").append(c.asymMode).append(',')
        sb.append("\"asymHpfHz\":").append(finiteDouble(c.asymHpfHz)).append(',')
        sb.append("\"eqEnabled\":").append(c.eqEnabled).append(',')
        sb.append("\"eqPreampDb\":").append(finiteDouble(c.eqPreampDb)).append(',')
        sb.append("\"eqBandsDb\":[")
        for (i in 0 until DspConfig.EQ_BAND_COUNT) {
            if (i > 0) sb.append(',')
            sb.append(finiteDouble(c.eqBandsDb.getOrElse(i) { 0f }))
        }
        sb.append("],\"excludedPackages\":[")
        c.excludedPackages.sorted().forEachIndexed { idx, pkg ->
            if (idx > 0) sb.append(',')
            appendJsonString(sb, pkg)
        }
        sb.append("],\"englishUi\":").append(c.englishUi)
        sb.append('}')
        return sb.toString()
    }

    /** Decodes JSON produced by [toJsonString] or legacy `org.json.JSONObject` prefs safely. */
    fun fromJsonString(raw: String): DspConfig {
        val trimmed = raw.trim()
        if (!trimmed.startsWith('{') || !trimmed.endsWith('}')) return DspConfig()
        val d = DspConfig()
        val map = parseFlatJsonObject(trimmed)

        fun bool(key: String, fallback: Boolean): Boolean =
            map[key]?.toBooleanStrictOrNull() ?: fallback

        fun float(key: String, fallback: Float): Float =
            map[key]?.toDoubleOrNull()?.toFloat() ?: fallback

        fun int(key: String, fallback: Int): Int =
            map[key]?.toDoubleOrNull()?.toInt() ?: fallback

        val parsedBands = map["eqBandsDb"]?.let { parseNumberArray(it) } ?: emptyList()
        val bands = List(DspConfig.EQ_BAND_COUNT) { i ->
            parsedBands.getOrElse(i) { 0f }
        }
        val excluded = map["excludedPackages"]?.let { parseStringArray(it) } ?: emptySet()

        return DspConfig(
            masterEnabled = bool("masterEnabled", d.masterEnabled),
            vbassEnabled = bool("vbassEnabled", d.vbassEnabled),
            bassPct = float("bassPct", d.bassPct),
            toneBassDb = float("toneBassDb", d.toneBassDb),
            toneMidDb = float("toneMidDb", d.toneMidDb),
            toneTrebleDb = float("toneTrebleDb", d.toneTrebleDb),
            cutoffHz = float("cutoffHz", d.cutoffHz),
            boxF0Hz = float("boxF0Hz", d.boxF0Hz),
            warmthPct = float("warmthPct", d.warmthPct),
            isoAdptPct = float("isoAdptPct", d.isoAdptPct),
            protectDb = float("protectDb", d.protectDb),
            oemCompatMode = bool("oemCompatMode", d.oemCompatMode),
            asymMode = int("asymMode", d.asymMode),
            asymHpfHz = float("asymHpfHz", d.asymHpfHz),
            eqEnabled = bool("eqEnabled", d.eqEnabled),
            eqPreampDb = float("eqPreampDb", d.eqPreampDb),
            eqBandsDb = bands,
            excludedPackages = excluded,
            englishUi = bool("englishUi", d.englishUi)
        ).clamped()
    }

    private fun finiteDouble(v: Float): Double = if (v.isFinite()) v.toDouble() else 0.0

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
    }

    private fun parseFlatJsonObject(json: String): Map<String, String> {
        val result = HashMap<String, String>(24)
        var i = 1
        val n = json.length - 1
        while (i < n) {
            i = skipWhitespace(json, i, n)
            if (i >= n) break
            if (json[i] == ',') {
                i++
                continue
            }
            if (json[i] != '"') break
            val (key, afterKey) = readJsonString(json, i)
            i = skipWhitespace(json, afterKey, n)
            if (i >= n || json[i] != ':') break
            i = skipWhitespace(json, i + 1, n)
            if (i >= n) break

            val valueStart = i
            val valueEnd: Int
            when (json[i]) {
                '[' -> {
                    valueEnd = findMatchingBracket(json, i, n)
                    result[key] = json.substring(valueStart, valueEnd)
                }
                '"' -> {
                    val (strVal, afterStr) = readJsonString(json, i)
                    result[key] = strVal
                    valueEnd = afterStr
                }
                else -> {
                    var j = i
                    while (j < n && json[j] != ',' && !json[j].isWhitespace()) j++
                    result[key] = json.substring(valueStart, j)
                    valueEnd = j
                }
            }
            i = valueEnd
        }
        return result
    }

    private fun parseNumberArray(raw: String): List<Float> {
        val inner = raw.removePrefix("[").removeSuffix("]").trim()
        if (inner.isEmpty()) return emptyList()
        return inner.split(',').mapNotNull { it.trim().toDoubleOrNull()?.toFloat() }
    }

    private fun parseStringArray(raw: String): Set<String> {
        val out = LinkedHashSet<String>()
        var i = 1
        val n = raw.length - 1
        while (i < n) {
            i = skipWhitespace(raw, i, n)
            if (i >= n) break
            if (raw[i] == ',') {
                i++
                continue
            }
            if (raw[i] != '"') break
            val (s, next) = readJsonString(raw, i)
            val trimmed = s.trim()
            if (trimmed.isNotEmpty()) out.add(trimmed)
            i = next
        }
        return out
    }

    private fun skipWhitespace(s: String, start: Int, end: Int): Int {
        var i = start
        while (i < end && s[i].isWhitespace()) i++
        return i
    }

    private fun readJsonString(s: String, startQuote: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startQuote + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val esc = s[i + 1]) {
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('"')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> sb.append(esc)
                }
                i += 2
                continue
            }
            if (c == '"') return sb.toString() to (i + 1)
            sb.append(c)
            i++
        }
        return sb.toString() to i
    }

    private fun findMatchingBracket(s: String, openIdx: Int, limit: Int): Int {
        var inString = false
        var depth = 0
        var i = openIdx
        while (i < limit) {
            val c = s[i]
            if (inString) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) return i + 1
                    }
                }
            }
            i++
        }
        return limit
    }
}
