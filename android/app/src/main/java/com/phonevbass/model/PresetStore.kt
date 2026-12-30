package com.phonevbass.model

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

object PresetStore {
    private const val PREFS_NAME = "phone_vbass_prefs"
    private const val KEY_CONFIG_JSON = "dsp_config_v1"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): DspConfig {
        val raw = prefs(context).getString(KEY_CONFIG_JSON, null) ?: return DspConfig()
        return try {
            fromJson(JSONObject(raw)).clamped()
        } catch (_: Exception) {
            DspConfig()
        }
    }

    fun save(context: Context, config: DspConfig) {
        val sanitized = config.clamped()
        prefs(context).edit()
            .putString(KEY_CONFIG_JSON, toJson(sanitized).toString())
            .apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_CONFIG_JSON).apply()
    }

    internal fun toJson(cfg: DspConfig): JSONObject {
        val eqArray = JSONArray()
        for (i in 0 until DspConfig.EQ_BAND_COUNT) {
            val v = cfg.eqBandsDb.getOrElse(i) { 0f }
            eqArray.put(if (v.isFinite()) v.toDouble() else 0.0)
        }
        val excludedArray = JSONArray()
        cfg.excludedPackages.sorted().forEach { excludedArray.put(it) }

        return JSONObject().apply {
            put("masterEnabled", cfg.masterEnabled)
            put("vbassEnabled", cfg.vbassEnabled)
            put("bassPct", cfg.bassPct.toDouble())
            put("toneBassDb", cfg.toneBassDb.toDouble())
            put("toneMidDb", cfg.toneMidDb.toDouble())
            put("toneTrebleDb", cfg.toneTrebleDb.toDouble())
            put("cutoffHz", cfg.cutoffHz.toDouble())
            put("boxF0Hz", cfg.boxF0Hz.toDouble())
            put("warmthPct", cfg.warmthPct.toDouble())
            put("isoAdptPct", cfg.isoAdptPct.toDouble())
            put("protectDb", cfg.protectDb.toDouble())
            put("oemCompatMode", cfg.oemCompatMode)
            put("asymMode", cfg.asymMode)
            put("asymHpfHz", cfg.asymHpfHz.toDouble())
            put("eqEnabled", cfg.eqEnabled)
            put("eqPreampDb", cfg.eqPreampDb.toDouble())
            put("eqBandsDb", eqArray)
            put("excludedPackages", excludedArray)
            put("englishUi", cfg.englishUi)
        }
    }

    internal fun fromJson(obj: JSONObject): DspConfig {
        val d = DspConfig()
        val eqArr = obj.optJSONArray("eqBandsDb")
        val bands = List(DspConfig.EQ_BAND_COUNT) { i ->
            if (eqArr != null && i < eqArr.length()) {
                eqArr.optDouble(i, 0.0).toFloat()
            } else {
                0f
            }
        }
        val exclArr = obj.optJSONArray("excludedPackages")
        val excluded = buildSet {
            if (exclArr != null) {
                for (i in 0 until exclArr.length()) {
                    val pkg = exclArr.optString(i, "").trim()
                    if (pkg.isNotEmpty()) add(pkg)
                }
            }
        }
        return DspConfig(
            masterEnabled = obj.optBoolean("masterEnabled", d.masterEnabled),
            vbassEnabled = obj.optBoolean("vbassEnabled", d.vbassEnabled),
            bassPct = obj.optDouble("bassPct", d.bassPct.toDouble()).toFloat(),
            toneBassDb = obj.optDouble("toneBassDb", d.toneBassDb.toDouble()).toFloat(),
            toneMidDb = obj.optDouble("toneMidDb", d.toneMidDb.toDouble()).toFloat(),
            toneTrebleDb = obj.optDouble("toneTrebleDb", d.toneTrebleDb.toDouble()).toFloat(),
            cutoffHz = obj.optDouble("cutoffHz", d.cutoffHz.toDouble()).toFloat(),
            boxF0Hz = obj.optDouble("boxF0Hz", d.boxF0Hz.toDouble()).toFloat(),
            warmthPct = obj.optDouble("warmthPct", d.warmthPct.toDouble()).toFloat(),
            isoAdptPct = obj.optDouble("isoAdptPct", d.isoAdptPct.toDouble()).toFloat(),
            protectDb = obj.optDouble("protectDb", d.protectDb.toDouble()).toFloat(),
            oemCompatMode = obj.optBoolean("oemCompatMode", d.oemCompatMode),
            asymMode = obj.optInt("asymMode", d.asymMode),
            asymHpfHz = obj.optDouble("asymHpfHz", d.asymHpfHz.toDouble()).toFloat(),
            eqEnabled = obj.optBoolean("eqEnabled", d.eqEnabled),
            eqPreampDb = obj.optDouble("eqPreampDb", d.eqPreampDb.toDouble()).toFloat(),
            eqBandsDb = bands,
            excludedPackages = excluded,
            englishUi = obj.optBoolean("englishUi", d.englishUi)
        )
    }
}
