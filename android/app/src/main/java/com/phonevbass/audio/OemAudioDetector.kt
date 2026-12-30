package com.phonevbass.audio

import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.AudioEffect
import android.os.Build

/**
 * Detects installed OEM audio enhancement services and vendor AudioEffect descriptors
 * that may double-process or trigger Smart-PA pumping when stacked after PhoneVBass.
 */
object OemAudioDetector {
    private val KNOWN_PACKAGES: List<Pair<String, String>> = listOf(
        "com.oplus.audio.effectcenter" to "OReality Audio",
        "com.oplus.holoaudio" to "Holo Audio",
        "com.dolby.daxservice" to "Dolby Atmos",
        "com.dolby.daxappui" to "Dolby Atmos",
        "se.dirac.acs" to "Dirac Audio",
        "com.miui.misound" to "Xiaomi Sound",
        "com.dts.dtsxultra" to "DTS:X Ultra",
        "com.dts.dtsx" to "DTS:X",
        "com.sec.android.app.soundalive" to "SoundAlive",
        "com.huawei.sound" to "Huawei Sound",
        "com.hihonor.sound" to "Honor Sound"
    )

    private val EFFECT_KEYWORDS: List<Pair<String, String>> = listOf(
        "dolby" to "Dolby Atmos",
        "atmos" to "Dolby Atmos",
        "oreality" to "OReality Audio",
        "holo" to "Holo Audio",
        "dirac" to "Dirac Audio",
        "dtsx" to "DTS:X",
        "dts" to "DTS Audio",
        "misound" to "Xiaomi Sound",
        "soundalive" to "SoundAlive",
        "spatializer" to "Spatial Audio"
    )

    fun detect(context: Context): List<String> {
        val detected = linkedSetOf<String>()
        val pm = context.applicationContext.packageManager

        for ((pkg, label) in KNOWN_PACKAGES) {
            if (isPackageEnabled(pm, pkg)) {
                detected.add(label)
            }
        }

        try {
            val effects = AudioEffect.queryEffects()
            if (effects != null) {
                for (desc in effects) {
                    val combined = "${desc.name ?: ""} ${desc.implementor ?: ""}".lowercase()
                    for ((keyword, label) in EFFECT_KEYWORDS) {
                        if (combined.contains(keyword)) {
                            detected.add(label)
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Best-effort probe; never block startup on OEM HAL restrictions.
        }

        return detected.toList()
    }

    private fun isPackageEnabled(pm: PackageManager, packageName: String): Boolean {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            info.enabled
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Throwable) {
            false
        }
    }
}
