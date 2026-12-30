package com.phonevbass.model

enum class HealthStatus { GREEN, ORANGE, RED }

data class ServiceUiState(
    val health: HealthStatus = HealthStatus.RED,
    val capturing: Boolean = false,
    val exclusiveLoopbackActive: Boolean = false,
    val shizukuAvailable: Boolean = false,
    val shizukuGranted: Boolean = false,
    val dumpGranted: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val oemAudioDetected: List<String> = emptyList(),
    val activeSessionsCount: Int = 0,
    val mutedSessionsCount: Int = 0,
    val statusReasonZh: String = "未启动",
    val statusReasonEn: String = "Stopped",
    val coreVersion: String = "0.2.0-alpha",
    val inPeakDb: Float = -96f,
    val outPeakDb: Float = -96f,
    val gr4aDb: Float = 0f
)
