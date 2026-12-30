package com.phonevbass.ui

import com.phonevbass.model.HealthStatus

/**
 * Bilingual string helper matching LaptopVBass's plain, friendly Chinese-default / English copy.
 */
fun tr(en: Boolean, zhText: String, enText: String): String = if (en) enText else zhText

object VbStrings {
    const val APP_NAME = "PhoneVBass"
    const val APP_VERSION = "v0.2.0-alpha"
    const val CORE_DISPLAY_VERSION = "PhoneVBass-DSP 0.1.4-alpha (v0.2.4 + Hybrid_O_N3 + SLS)"
    const val GITHUB_URL = "https://github.com/PoorSstudent/LaptopVBass"
    const val GITHUB_REPO = "PoorSstudent/LaptopVBass"
    const val ADB_DUMP_CMD = "adb shell pm grant com.phonevbass android.permission.DUMP"

    fun healthLabel(en: Boolean, status: HealthStatus): String = when (status) {
        HealthStatus.GREEN -> tr(en, "正常运行", "Running")
        HealthStatus.ORANGE -> tr(en, "需要注意", "Attention")
        HealthStatus.RED -> tr(en, "未运行", "Stopped")
    }

    fun langToggle(en: Boolean): String = if (en) "中文" else "EN"

    // Top bar & Navigation
    fun settings(en: Boolean) = tr(en, "设置", "Settings")
    fun back(en: Boolean) = tr(en, "返回", "Back")
    fun reset(en: Boolean) = tr(en, "重置", "Reset")
    fun done(en: Boolean) = tr(en, "完成", "Done")
    fun cancel(en: Boolean) = tr(en, "取消", "Cancel")
    fun close(en: Boolean) = tr(en, "关闭", "Close")
    fun copy(en: Boolean) = tr(en, "复制", "Copy")
    fun copied(en: Boolean) = tr(en, "已复制", "Copied")

    // Home Screen
    fun globalServiceTitle(en: Boolean) = tr(en, "全局虚拟低音", "Global Virtual Bass")
    fun exclusiveBadge(en: Boolean) = tr(en, "独占路由 · 免录屏", "Exclusive · No Cast")
    fun fallbackBadge(en: Boolean) = tr(en, "内录兼容模式", "Capture Fallback")
    fun globalServiceExclusiveOn(en: Boolean) = tr(
        en,
        "独占路由模式 · 0ms 延迟（免录屏）",
        "Exclusive Loopback · 0ms Lag (No Screen Cast)",
    )
    fun globalServiceOn(en: Boolean, sessions: Int, muted: Int) = tr(
        en,
        if (sessions > 0) "内录兼容模式（已接管 $muted/$sessions 个播放会话）"
        else "内录兼容模式，播放音乐或视频即可生效",
        if (sessions > 0) "Capture Fallback ($muted/$sessions sessions muted)"
        else "Capture Fallback — play any music or video",
    )
    fun globalServiceExclusiveOff(en: Boolean) = tr(
        en,
        "Shizuku 已就绪：点击开启独占路由（免录屏弹窗，0ms 延迟）",
        "Shizuku ready: tap to start exclusive loopback (no screen cast, 0ms lag)",
    )
    fun globalServiceOff(en: Boolean) = tr(
        en,
        "点击开关启动免 Root 全局处理（授 Shizuku 免录屏，否则回退内录）",
        "Toggle on to start rootless audio (Shizuku = no cast, otherwise capture fallback)",
    )
    fun exclusiveSleepNote(en: Boolean) = tr(
        en,
        "无录屏弹窗、刷短视频 0ms 零延迟生效；静音 2.0 秒自动休眠省电",
        "No screen-cast prompt, 0ms lag across short videos; auto-sleeps after 2.0s of silence",
    )
    fun capturePrivacySleepNote(en: Boolean) = tr(
        en,
        "屏幕共享弹窗仅用于安卓免 Root 读取内部音频，绝不录制任何画面；静音 2.0 秒自动休眠省电",
        "The screen-share prompt is only used by Android for rootless audio capture (zero video recorded); auto-sleeps after 2.0s of silence to save battery",
    )
    fun vbassToggleTitle(en: Boolean) = tr(en, "虚拟低音合成", "Virtual Bass Synthesis")
    fun vbassToggleOn(en: Boolean) = tr(
        en,
        "增强手机扬声器低频下潜与弹性",
        "Enhances phone speaker bass depth & punch",
    )
    fun vbassToggleOff(en: Boolean) = tr(
        en,
        "已停用低音合成；音色、15段EQ与保护仍生效",
        "Synthesis off; Tone, 15-band EQ & protection stay active",
    )
    fun vbassStrength(en: Boolean) = tr(en, "虚拟低音强度", "Bass Strength")
    fun doubleTapReset50(en: Boolean) = tr(en, "双击滑块恢复 50%", "Double-tap to reset to 50%")
    fun quickToneTitle(en: Boolean) = tr(en, "音色微调", "Quick Tone")
    fun quickToneSub(en: Boolean) = tr(
        en,
        "独立叠加于 15 段均衡器之上（±4.0 dB 安全范围）",
        "Stacks cleanly over 15-band EQ (±4.0 dB safe range)",
    )
    fun toneBass(en: Boolean) = tr(en, "低音", "Bass")
    fun toneMid(en: Boolean) = tr(en, "中音", "Mid")
    fun toneTreble(en: Boolean) = tr(en, "高音", "Treble")
    fun calibrateTitle(en: Boolean) = tr(en, "扬声器下潜校准", "Speaker Calibration")
    fun calibrateSub(en: Boolean, cutoffHz: Float, boxF0Hz: Float) = tr(
        en,
        "当前分频 ${cutoffHz.toInt()} Hz · 腔体 ${boxF0Hz.toInt()} Hz · 约 20 秒扫频听出真实下潜",
        "Cutoff ${cutoffHz.toInt()} Hz · BoxF0 ${boxF0Hz.toInt()} Hz · 20s sweep to find true roll-off",
    )
    fun calibrateBtn(en: Boolean) = tr(en, "开始校准", "Calibrate")
    fun advancedSettingsBtn(en: Boolean) = tr(en, "高级设置 →", "Settings →")
    fun oemBannerTitle(en: Boolean, names: String) = tr(
        en,
        "检测到系统自带音效：$names",
        "OEM audio effect detected: $names",
    )
    fun oemBannerBody(en: Boolean) = tr(
        en,
        "建议先在系统设置中关闭杜比/OReality 等音效，避免叠加失真；无法关闭时可开启「系统自带音效兼容模式」。",
        "Turn off Dolby/OReality in system settings first to avoid double-processing, or enable OEM Compatibility Mode.",
    )
    fun setupBannerTitle(en: Boolean) = tr(
        en,
        "尚未授予免原声静音权限（Shizuku / DUMP）",
        "Original-app muting permission missing (Shizuku / DUMP)",
    )
    fun setupBannerBody(en: Boolean) = tr(
        en,
        "点击前往设置完成一键授权或复制 ADB 命令，避免原声与处理声叠加。",
        "Open Settings to authorize Shizuku or copy the one-time ADB command so original audio is muted cleanly.",
    )
    fun goConfigure(en: Boolean) = tr(en, "去设置", "Configure")
    fun enableCompat(en: Boolean) = tr(en, "开启兼容模式", "Enable Compat")
    fun compatActiveChip(en: Boolean) = tr(en, "兼容模式已开", "Compat ON")

    // Calibration Sheet
    fun calSheetTitle(en: Boolean) = tr(en, "扬声器下潜校准", "Speaker Low-End Calibration")
    fun calSheetDesc(en: Boolean) = tr(
        en,
        "播放纯净低频正弦波，从 400 Hz 缓慢向右滑向 80 Hz。\n在刚好能清晰听到声音、不闷不破音的位置停下，然后点击「应用校准」。",
        "Plays a clean sine tone. Slowly slide from 400 Hz down to 80 Hz.\nStop where your speaker still plays cleanly, then tap Apply.",
    )
    fun calPlayTone(en: Boolean) = tr(en, "▶ 播放试听音", "▶ Play Tone")
    fun calStopTone(en: Boolean) = tr(en, "■ 停止试听", "■ Stop Tone")
    fun calApply(en: Boolean) = tr(en, "应用校准", "Apply")
    fun calHint(hz: Float, en: Boolean): String = when {
        hz >= 280f -> tr(en, "高频偏保守 — 适合极小腔体或单扬声器", "Conservative — suited for very tiny speakers")
        hz >= 190f -> tr(en, "常见轻薄手机扬声器物理滚降区间", "Typical slim phone speaker roll-off zone")
        hz >= 125f -> tr(en, "大腔体双扬手机常见下潜区间", "Larger dual-speaker phone roll-off zone")
        else -> tr(en, "超低频段 — 请确认听到的是基音而非破音", "Sub-bass — confirm true pitch, not distortion")
    }
    fun calFooterNote(en: Boolean, previewBoxF0: Float) = tr(
        en,
        "应用后将自动设置分频点与腔体谐振频率（约 ${previewBoxF0.toInt()} Hz），不会改动音色或 15 段均衡器。",
        "Automatically sets Cutoff and proportional BoxF0 (~${previewBoxF0.toInt()} Hz). Tone & 15-band EQ stay untouched.",
    )

    // Settings Screen
    fun eq15EntryTitle(en: Boolean) = tr(en, "15 段图形均衡器", "15-Band Graphic EQ")
    fun eq15EntrySub(en: Boolean) = tr(
        en,
        "ISO 266（25 Hz – 16 kHz），支持导入/导出电脑端 Equalizer APO 曲线",
        "ISO 266 (25 Hz – 16 kHz) with Equalizer APO GraphicEQ import/export",
    )
    fun eqOn(en: Boolean) = tr(en, "已开启", "ON")
    fun eqOff(en: Boolean) = tr(en, "已关闭", "OFF")

    fun advVbassTitle(en: Boolean) = tr(en, "手机扬声器适配（高级虚拟低音）", "Phone Speaker Tuning (Advanced)")
    fun advResetDefaults(en: Boolean) = tr(en, "恢复参数", "Reset")
    fun paramCutoff(en: Boolean) = tr(en, "分频截止频率 (Cutoff)", "Cutoff Frequency")
    fun paramBoxF0(en: Boolean) = tr(en, "腔体谐振频率 (BoxF0)", "Enclosure Resonance (BoxF0)")
    fun paramWarmth(en: Boolean) = tr(en, "谐波温暖度 (Warmth)", "Harmonic Warmth")
    fun paramWarmthSub(en: Boolean) = tr(en, "低值清亮，高值厚暖", "Lower = crisp, higher = warm")
    fun paramProtect(en: Boolean) = tr(en, "冲程保护阈值 (Protect)", "Excursion Protect")
    fun paramProtectSub(en: Boolean) = tr(en, "越低越保守保护扬声器", "Lower = stricter protection")

    fun asymTitle(en: Boolean) = tr(en, "非对称双扬听筒保护", "Asymmetric Earpiece Protection")
    fun asymSub(en: Boolean) = tr(
        en,
        "针对「底部主扬声器 + 顶部微听筒」双扬手机：仅对听筒声道轻柔高通，避免破音而不影响主扬声器低音。",
        "For bottom-main + top-earpiece dual speakers: gently high-passes only the earpiece channel to prevent crackle.",
    )
    fun asymOff(en: Boolean) = tr(en, "关闭", "Off")
    fun asymLeft(en: Boolean) = tr(en, "左声道", "Left")
    fun asymRight(en: Boolean) = tr(en, "右声道", "Right")
    fun asymFreq195(en: Boolean) = tr(en, "195 Hz（推荐）", "195 Hz (Rec.)")
    fun asymFreq220(en: Boolean) = tr(en, "220 Hz（强力）", "220 Hz (Strong)")
    fun asymTestLeft(en: Boolean) = tr(en, "测左声道", "Test Left")
    fun asymTestRight(en: Boolean) = tr(en, "测右声道", "Test Right")

    fun oemCompatTitle(en: Boolean) = tr(en, "系统自带音效兼容模式", "OEM Audio Compatibility Mode")
    fun oemCompatSub(en: Boolean) = tr(
        en,
        "真峰值上限压至 -3.0 dBTP。建议优先关闭系统 OReality/杜比等音效；若系统无法关闭，请开启此项避免叠加爆音。",
        "Lowers true-peak ceiling to -3.0 dBTP. Prefer disabling system OReality/Dolby first; enable this if unable to turn them off.",
    )

    fun setupWizardTitle(en: Boolean) = tr(en, "免 Root 全局音频设置向导", "Rootless Audio Setup Guide")
    fun setupTier1Title(en: Boolean) = tr(
        en,
        "推荐：Shizuku 独占路由模式",
        "Recommended: Shizuku Exclusive Loopback",
    )
    fun setupTier1Body(en: Boolean) = tr(
        en,
        "无录屏弹窗、刷短视频 0 ms 零延迟生效、支持所有 App（由 Shizuku 执行 AudioPolicy 纯回环路由）。",
        "No screen-cast prompt, 0 ms lag across short videos, supports all apps via AudioPolicy pure loopback.",
    )
    fun setupTier2Title(en: Boolean) = tr(
        en,
        "备选：免 Shizuku 兼容内录模式",
        "Fallback: No-Shizuku Capture Mode",
    )
    fun setupTier2Body(en: Boolean) = tr(
        en,
        "需录屏授权弹窗 + 一次性电脑 ADB DUMP 授权；若系统不支持独占路由将自动回退至此模式。",
        "Requires screen-cast consent + one-time ADB DUMP grant; used automatically if exclusive loopback is unavailable.",
    )
    fun shizukuStatusTitle(en: Boolean) = tr(en, "Shizuku 授权状态", "Shizuku Authorization")
    fun shizukuGranted(en: Boolean) = tr(en, "已连接并已授权（推荐）", "Connected & granted (recommended)")
    fun shizukuNotGranted(en: Boolean) = tr(en, "检测到 Shizuku，点击一键申请授权", "Shizuku detected — tap to authorize")
    fun shizukuMissing(en: Boolean) = tr(en, "未检测到 Shizuku 运行（也可改用下方 ADB 一次授权）", "Shizuku not running (or use one-time ADB grant below)")
    fun shizukuRequestBtn(en: Boolean) = tr(en, "一键申请授权", "Request Auth")

    fun adbGrantTitle(en: Boolean) = tr(en, "电脑 ADB 一次授权（免 Shizuku 备选）", "One-Time ADB Grant (No-Shizuku Option)")
    fun dumpGrantedLabel(en: Boolean) = tr(en, "DUMP 权限已授予", "DUMP permission granted")
    fun dumpMissingLabel(en: Boolean) = tr(en, "连接电脑执行一次即可永久生效（重启不丢失）：", "Run once via USB ADB (persists across reboots):")

    fun batteryTitle(en: Boolean) = tr(en, "电池优化白名单与保活", "Battery Optimization & Keep-Alive")
    fun batteryOk(en: Boolean) = tr(en, "已加入无限制白名单", "Unrestricted battery enabled")
    fun batteryRestricted(en: Boolean) = tr(en, "尚未关闭电池优化，息屏后可能被系统冻结", "Battery optimization active — may freeze in background")
    fun batteryBtn(en: Boolean) = tr(en, "前往开启无限制", "Allow Unrestricted")
    fun batteryRomTip(en: Boolean) = tr(
        en,
        "保活提示：在 ColorOS / HyperOS / OriginOS 的最近任务卡片中建议「锁定」本应用，并关闭后台自动清理。",
        "Tip: On ColorOS / HyperOS / OriginOS, lock this app in Recents and allow background running to avoid killing audio.",
    )

    fun a15NoticeTitle(en: Boolean) = tr(en, "Android 15+ 提示：关闭屏幕共享保护", "Android 15+ Tip: Disable Screen Share Protection")
    fun a15NoticeBody(en: Boolean) = tr(
        en,
        "全局内录依赖系统媒体投影接口。若遇到敏感界面静音或黑屏提示，可在「开发者选项 → 禁用屏幕共享保护」中关闭以获得顺滑体验。",
        "Global capture uses MediaProjection. If sensitive apps pause audio, toggle off screen-sharing protection in Developer Options.",
    )

    fun excludeAppsTitle(en: Boolean) = tr(en, "应用排除名单", "Excluded Apps")
    fun excludeAppsSub(en: Boolean, count: Int) = tr(
        en,
        if (count > 0) "已排除 $count 个应用（游戏/通话等延迟敏感应用自动绕过）"
        else "勾选游戏、通话等对延迟敏感的应用，使其自动绕过内录处理",
        if (count > 0) "$count apps excluded (bypassed automatically for zero latency)"
        else "Check latency-sensitive apps (games, calls) to bypass capture",
    )
    fun excludeManageBtn(en: Boolean) = tr(en, "选择应用", "Choose Apps")
    fun excludeSearchHint(en: Boolean) = tr(en, "搜索应用名称或包名…", "Search app name or package...")
    fun excludeEmpty(en: Boolean) = tr(en, "未找到匹配应用", "No matching apps")

    fun diagnosticsTitle(en: Boolean) = tr(en, "运行状态诊断", "Live Diagnostics")
    fun refresh(en: Boolean) = tr(en, "刷新状态", "Refresh")

    fun aboutTitle(en: Boolean) = tr(en, "关于与重置", "About & Reset")
    fun aboutResetAll(en: Boolean) = tr(en, "重置全部默认设置", "Reset All Defaults")
    fun aboutResetConfirmTitle(en: Boolean) = tr(en, "确认重置全部设置？", "Reset all settings?")
    fun aboutResetConfirmBody(en: Boolean) = tr(
        en,
        "将把虚拟低音、音色、15 段均衡器及高级参数全部恢复为默认值。",
        "Restores Virtual Bass, Tone, 15-band EQ, and advanced parameters to defaults.",
    )
    fun aboutCredits(en: Boolean) = tr(
        en,
        "纯本地离线实时音频处理，无广告、无数据上传。",
        "100% offline real-time audio processing — no ads, no telemetry.",
    )

    // EQ 15 Screen
    fun eq15Title(en: Boolean) = tr(en, "15 段图形均衡器", "15-Band Graphic EQ")
    fun eq15Preamp(en: Boolean) = tr(en, "前级增益 (Preamp)", "Preamp")
    fun eq15DragHint(en: Boolean) = tr(
        en,
        "在曲线上滑动绘制（橙色虚线叠加主页 ±4 dB 音色）",
        "Drag curve to paint (orange dashed adds Home ±4 dB tone)",
    )
    fun eq15ScrollHint(en: Boolean) = tr(
        en,
        "左右滑动切换频段 · 上下拖动微调 · 双击归零",
        "Swipe left/right for bands · drag up/down · double-tap resets",
    )
    fun eq15ImportExport(en: Boolean) = tr(en, "导入/导出", "Import/Export")
    fun eq15ModalTitle(en: Boolean) = tr(en, "GraphicEQ 文本导入 / 导出", "GraphicEQ Import / Export")
    fun eq15ModalDesc(en: Boolean) = tr(
        en,
        "直接粘贴电脑端 Equalizer APO 的任意点数（含 31 段）GraphicEQ: 字符串，自动按对数频率插值到 15 段。",
        "Paste any Equalizer APO GraphicEQ: string (including 31-band); automatically log-interpolates to 15 bands.",
    )
    fun eq15ImportApply(en: Boolean) = tr(en, "导入并应用", "Import & Apply")
    fun eq15ImportError(en: Boolean) = tr(
        en,
        "未识别到有效的频率/增益数据（示例：GraphicEQ: 25 0; 100 2; 1000 -1）",
        "No valid frequency/gain points found (e.g. GraphicEQ: 25 0; 100 2; 1000 -1)",
    )
    fun eq15ImportSuccess(en: Boolean) = tr(
        en,
        "已成功导入并插值为 15 段均衡曲线",
        "Imported and log-interpolated to 15 bands",
    )
}
