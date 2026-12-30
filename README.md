# PhoneVBass

**免 Root 安卓全局虚拟低音与 15 段图形均衡器 — 纯 Rust `f64` 零依赖 DSP 核心 + Jetpack Compose 极简界面，面向手机超线性扬声器（SLS）深度调优与超低功耗实时运行。**

**Rootless system-wide virtual bass & 15-band graphic EQ for Android 10+ — zero-dependency pure-Rust `f64` DSP core with a minimalist Jetpack Compose UI, tuned for phone super-linear speakers (SLS) and near-idle battery drain.**

> **当前状态 / Status：`0.2.0-alpha`** — 早期版本持续迭代中（`minSdk 29` / Android 10+，`arm64-v8a` & `x86_64`，`16 KB` 页面对齐，R8 精简安装包约 `2.9 MB`；内置 `PhoneVBass-DSP 0.1.4-alpha`）。

---

## 同系桌面端项目 / Sister Desktop Projects

PhoneVBass 与桌面端项目共享同一套纯 Rust 心理声学算法血统，职责解耦、独立演进：

| 项目 | 平台 | 仓库 | 协议 | 说明 |
|---|---|---|---|---|
| **PhoneVBass** | Android 10+ | 本仓库 [`PoorSstudent/PhoneVBass`](https://github.com/PoorSstudent/PhoneVBass) | MIT | 免 Root 全局音频捕获 + 纯 Rust DSP（`.so`）+ Compose 极简控制台 |
| **[LaptopVBass](https://github.com/PoorSstudent/LaptopVBass)** | Windows 64 | [`PoorSstudent/LaptopVBass`](https://github.com/PoorSstudent/LaptopVBass) | MIT | 极简纯 Rust 原生桌面前端（`egui`/`eframe`），零后台驻留 |
| **[LaptopVBass-Core](https://github.com/PoorSstudent/LaptopVBass-Core)** | Windows 64 | [`PoorSstudent/LaptopVBass-Core`](https://github.com/PoorSstudent/LaptopVBass-Core) | MIT | 零依赖纯 Rust VST 2.4 算法核心，运行于 Equalizer APO |

---

## 核心特性与 DSP 算法亮点 / Core Features & DSP Architecture

### 1. 纯 Rust `f64` 零依赖 DSP（`v0.2.4` + Track 2 `Hybrid_O_N3` + Phone SLS）

`rust-core/` 无任何外部 crate 依赖，内部全链路 `f64` 双精度运算、音频线程零堆分配、固定延迟 **`11.00 ms`（`528` 采样 @ `48 kHz`）**；`arm64-v8a` 启用 `FPCR.FZ` 防非规格化数与 NEON `float64x2_t` 双二阶加速，通过原生零依赖 JNI（`15/15` 符号）直连 Kotlin 引擎。

在完整移植 [`LaptopVBass-Core v0.2.4-alpha`](https://github.com/PoorSstudent/LaptopVBass-Core)（双子带阻尼解析相量 VBS、并行侧链语境门控、复音拍频护栏、阶次差分谐波衰减、冲程感知动态真基频延伸、三级扬声器保护与 `4×` 多相真峰值限幅）的基础上，集成面向微型扬声器的 **Track 2 `Hybrid_O_N3`（`O_EcoBalanced + N3`）省电调优**与手机 SLS 专属适配：

- **`O1`（`RadOpt` 辐射效率优配）**：按闭箱声学辐射效率与单基音 `b1` 响度归一化配权（`alpha0 = 0.58`，`h2_flr = 0.35`），减少无效低次能量浪费。
- **`O2`（`RobOpt` 最小冲程相位表）**：预计算 4 锚点（`85 / 110 / 150 / 180 Hz`）单位圆相位查找表（实时路径零三角函数求解），压低波峰因数换取更洁净声压裕量。
- **`O3`（`O3a/O3b/O3c` 死区止血）**：统一 `BW3(max(0.85·fc, 72 Hz))` 湿声高通、连续缩放 `f_open`（`fc ≤ 180 Hz` 上限 `125 Hz`，高于 `180 Hz` 平滑过渡至 `235 Hz`）与 `100–150 Hz` `SAM` 线性淡出，切除扬声器发不出声的死区功耗。
- **`O4`（超低音 `H6` 与带通整形）**：为极低频（`fc > 130 Hz`）按需引入受门控 `H6` 谐波（`w6 = 0.22`），搭配 `post_lpf` `2.70·fc` 低色散整形（`330–420 Hz`，高于 `180 Hz` 平滑放宽至 `620 Hz`）。
- **`O5c / O6b`（泛音缺口与拍频护栏）**：保护原生泛音不叠加发浑（`0.36 / 0.55 / 0.58`），并在多音和弦低频冲突时柔和抑制拍频互调（`f2 = 0.86 / f3 = 0.56 / f45 = 0.38`）。
- **`N3`（重载动态谐波重心迁移）**：基于实时闭箱冲程包络因果驱动谐波倾斜（`9.0 dB`、`x_thr = 0.55`）——中轻音量保留饱满暖厚低音（`tilt = 0 dB`），重载大推力时平滑将能量从 `H2` 迁向 `H3–H5`，显著削减低频死区功率、非线性失真（`NL%`）与振幅调制（`AM60`）。
- **手机 SLS 专属适配**：解锁 `Cutoff 80–400 Hz`（默认 `130 Hz`）与 `BoxF0 120–1000 Hz`（默认 `360 Hz`）、`122–128 Hz` 平滑 `0 → 1.0 dB` 冲程提前保护（默认 `Protect = -5.0 dBFS`）、可选**非对称双扬听筒高通保护**（`L / R`、`195 Hz` 或 `220 Hz`，附左右声道单路试听音），以及**系统音效兼容模式**（真峰值上限 `-3.0 dBTP`）。

> 算法原理参考（与 `LaptopVBass-Core` 同源）：Plomp (1967)、Schroeder (1970)、Larsen & Aarts (2004)、Oo & Gan (2010)、ISO 226、Zwicker & Fastl (2007)、Small (1972)、Klippel (2006) / IEC 62458、ITU-R BS.1770-4。

### 2. 极简防呆界面（Jetpack Compose）

- **首页开箱即用**：总开关与独立虚拟低音合成开关、`0–100%` 虚拟低音强度滑块（默认 `50%`，双击复位；`ISO 226` 等响度自适应 `60%` 在 DSP 后台自动生效，避免设置页冗余）、`±4.0 dB` 三段快捷音色（`120 Hz / 1 kHz / 6 kHz`，一键归零）、**🟢 / 🟠 / 🔴 实时状态胶囊**与中/英文一键切换。
- **20 秒手机下潜扫频校准**：反向对数滑块（`400 → 80 Hz`）播放纯净正弦波，停在扬声器刚好清晰发声的位置即可一键自动设置 `Cutoff` 与等比例 `BoxF0`，不改动你的音色和 EQ。
- **15 段 ISO 266 图形均衡器（`25 Hz – 16 kHz`）**：`±15 dB` 增益与 `±12 dB` 前级增益、支持手指在频响曲线上直接拖绘（虚线实时叠加首页 `±4 dB` 音色）、15 路触控竖向推子（双击归零），并支持复制/粘贴导入或导出电脑端 **Equalizer APO `GraphicEQ:`** 字符串（自动按对数频率插值兼容 31 段曲线）。

### 3. 免 Root 双模音频架构与超低功耗设计

- **首选：Shizuku `AudioPolicy` 独占纯回环模式（`ROUTE_FLAG_LOOP_BACK`，`0 ms` 延迟 & 免录屏）**：当 Shizuku 已授权时，通过 `UserService`（`com.android.shell` 上下文）注册纯回环 `AudioMix`（仅 `ROUTE_FLAG_LOOP_BACK = 0x2`，不含 `ROUTE_FLAG_RENDER`），严格排除自身与排除名单 UID 后直接接管媒体/游戏音频流并从同进程低延迟 `AudioTrack` 直出——**无录屏弹窗、刷短视频 `0 ms` 零延迟生效、支持所有 App**；旁路或 App 异常退出时通过 `deathToken.linkToDeath` 立即注销 `AudioPolicy`，绝不留静音。
- **备选：`MediaProjection` + `SessionMuter` 兼容内录模式**：未授权 Shizuku 或 ROM 不支持独占路由时自动无缝回退。强制 `.excludeUid(Process.myUid())` 与 `ALLOW_CAPTURE_BY_NONE` 双层防回授（**绝不录制任何画面**）；事件驱动 `SessionMuter` 通过 `AudioManager.registerAudioPlaybackCallback`（`URGENT_AUDIO` 同步线程）监听播放变化，并在系统匿名化 `uid=0 / sessionId=0` 时走直连 `IBinder.dump()` 或流式早停 `dumpsys audio` 快速发现，对 `2–12` 声道会话挂载 `DynamicsProcessing(-100 dB)`（`VARIANT_FAVOR_TIME_RESOLUTION`）并在 `idle`/`paused` 阶段预挂载保持。
- **零拷贝实时管线与预填充防爆音**：单一 `512` 帧（`10.67 ms`、`93.75` 次/秒）`DirectByteBuffer` JNI 零拷贝处理（`AudioRecord` / `AudioTrack` 均为 `4096` 帧缓冲），启动与唤醒前执行 `32 ms` 预填充与循环完整写入，配合 `2 ms` 淡入 / `5 ms` 淡出及低延迟 `FAST` 通道直出。
- **深度硬件休眠**：连续 `2.0 s` 静音（`< -100 dBFS`）后自动 `pause() + flush()` 释放输出硬件放大器并跳过 JNI/DSP 运算（Rust 内部另设 `100 ms` 真静音快速通路）；一旦回调报告 `STARTED` 或捕获到首个非静音采样即刻唤醒。退到后台时停止 UI 遥测刷新（`0` 后台唤醒）。

---

## English Summary

**PhoneVBass** brings the pure-Rust (`f64`, zero external crates) psychoacoustic engine of **[LaptopVBass-Core](https://github.com/PoorSstudent/LaptopVBass-Core)** to Android 10+ phones **without root**.

- **App `0.2.0-alpha` / DSP `0.1.4-alpha`**: Fixed `11.00 ms` latency (`528` samples @ `48 kHz`), `v0.2.4` core + **Track 2 `Hybrid_O_N3` (`O_EcoBalanced + N3`)** power-saving tuning (`O1` radiation-weighted harmonics, `O2` 4-anchor minimax phase LUT, `O3` dead-zone cutoffs, `O4` gated `H6` & `2.70·fc` LPF, `O5c/O6b` deficit/IMD guards, `N3` dynamic excursion centroid tilt) + phone SLS range (`80–400 Hz` / `120–1000 Hz`, `-5.0 dBFS` default protect, optional L/R earpiece HPF, `-3.0 dBTP` OEM compat mode).
- **Minimalist UI**: Global toggle, `0–100%` bass strength (default `50%`, automatic `ISO 226` `60%` adaptation), `±4 dB` quick tone, `400 → 80 Hz` sweep calibration, drag-to-paint 15-band ISO 266 EQ with Equalizer APO `GraphicEQ:` import/export, live `🟢 / 🟠 / 🔴` status pill, ZH/EN toggle.
- **Rootless Dual-Mode & Low-Power Audio**: **Primary Shizuku `AudioPolicy` pure loopback** (`ROUTE_FLAG_LOOP_BACK`, no screen-cast prompt, `0 ms` lag across short videos, `deathToken.linkToDeath` safety) with **automatic fallback** to `AudioPlaybackCapture` + event-driven `SessionMuter` (`URGENT_AUDIO` callback + `IBinder.dump()` / streaming discovery + `2–12 ch` `DynamicsProcessing` pre-attached across `idle`/`paused`/`started`), plus zero-copy `512`-frame `DirectByteBuffer`, `32 ms` prefill cushion, `2.0 s` silence deep sleep, and foreground-only telemetry.

---

## 使用指南：免 Root 授权步骤 / Setup Guide

1. **推荐 — 方式 A：Shizuku 独占路由模式（免录屏弹窗、`0 ms` 零延迟）**：启动 [Shizuku](https://github.com/RikkaApps/Shizuku) 后，在「设置 → 免 Root 全局音频设置向导」中点击「一键申请授权」。回到首页点击主开关即直接启动 `AudioPolicy` 纯回环路由，**无需允许屏幕共享**，支持所有 App，刷短视频即刻生效。
2. **备选 — 方式 B：免 Shizuku 兼容内录模式（电脑 ADB 一次授权）**：手机开启 USB 调试并连接电脑，执行一次（重启持久生效）：
   ```bash
   adb shell pm grant com.phonevbass android.permission.DUMP
   ```
   未授权 Shizuku 或系统不支持独占路由时，开启主开关会自动弹出「屏幕共享 / 录制」授权框（仅是 Android 读取内部音频的官方通道，**绝不录制或上传任何画面或声音**）并自动回退至此模式。
3. **常见 OEM 音效与日常共存提示**：
   - **系统自带音效（Dolby / OReality / DTS / Dirac 等）**：建议优先在系统声音设置中关闭以避免双重处理；若系统无法关闭，请点击首页提示条或「设置」开启 **「系统自带音效兼容模式」**（真峰值上限压至 `-3.0 dBTP`）。
   - **非对称双扬听筒保护**：若手机为「底部主扬声器 + 顶部微听筒」设计，可在「设置 → 测左声道 / 测右声道」听出听筒侧，仅对该声道启用 `195 Hz`（推荐）或 `220 Hz` 柔和高通，防止破音同时保留主扬声器低音。
   - **应用排除名单 & 后台保活**：对延迟敏感的音游/通话应用可在「设置 → 应用排除名单」勾选自动绕过；建议将本应用加入电池优化「无限制」白名单，并在 ColorOS / HyperOS / OriginOS 最近任务中锁定卡片防止后台被杀。Android 15+ 若遇敏感页面暂停捕获，可在开发者选项中关闭「屏幕共享保护」。

---

## 从源码编译与 CI 正式签名 / Build & Signing

### 本地构建

前置依赖：Rust `stable`（添加 `aarch64-linux-android`、`x86_64-linux-android` 目标）、JDK `17`、Android SDK `35` 及 **NDK `27.2.12479018`**。

```bash
# 1. 运行纯 Rust DSP 离线验证套件（100% 静默）
cd rust-core
cargo test --release
cargo run --release --bin dsp_verify

# 2. 使用 NDK 27 交叉编译 16 KB 页面对齐的 Android .so（设置对应平台 NDK 路径与 linker）
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
cargo build --release --lib --target aarch64-linux-android
cargo build --release --lib --target x86_64-linux-android
# strip 后分别复制到：
#   android/app/src/main/jniLibs/arm64-v8a/libphone_vbass.so
#   android/app/src/main/jniLibs/x86_64/libphone_vbass.so

# 3. 构建并校验 Release APK（默认启用 R8 与资源精简）
cd ../android
chmod +x gradlew
./gradlew testDebugUnitTest assembleRelease --no-daemon
```

> **提示（Windows 中文路径）**：在 Windows 上使用 Gradle/MinGW 时，建议将 `CARGO_TARGET_DIR` 指向纯 ASCII 路径；若 Gradle `TestWorker` 因路径编码报错，可直接通过 `JUnitCore` 运行单元测试。

### GitHub Actions 自动构建与正式签名 Secrets

仓库内置 [`.github/workflows/ci-release.yml`](.github/workflows/ci-release.yml)：每次推送自动运行 `dsp_verify`、交叉编译并校验 `16 KB` 对齐与 `15/15` JNI 导出、执行 Gradle 单测与 R8 Release 构建；推送 `v*` 标签时自动生成带 `SHA256SUMS.txt` 的 GitHub Release。

如需使用自己的正式发布签名，请在仓库 **Settings → Secrets and variables → Actions** 中配置以下 4 个可选 Secret：

| Secret 名称 | 说明 |
|---|---|
| `PHONEVBASS_KEYSTORE_BASE64` | `.jks` / `.keystore` 文件的 Base64 编码字符串 |
| `PHONEVBASS_KEYSTORE_PASSWORD` | Keystore 密码 |
| `PHONEVBASS_KEY_ALIAS` | 签名密钥别名（Alias） |
| `PHONEVBASS_KEY_PASSWORD` | 密钥密码 |

- **未配置上述 Secrets 时**：构建脚本与 CI 会自动回退到 **Debug 签名**，确保克隆仓库即可开箱编译。
- **签名切换提醒**：Android 不允许不同签名的 APK 直接覆盖升级；从调试签名切换到正式签名（或相反）前，请先卸载手机上的旧版本。

---

## 协议与隐私声明 / License & Privacy

- 本项目（含 Jetpack Compose 前端与 `rust-core/` 纯 Rust DSP 核心）均基于 **[MIT License](LICENSE)** 开源。
- **100% 本地离线运行**：零联网请求、零广告、零遥测数据上传，绝不录制、保存或传输任何屏幕画面或音频内容。
- 如需配合 [Shizuku](https://github.com/RikkaApps/Shizuku) 使用，请从其官方渠道单独安装。
