//! PhoneVBass Rust DSP Engine + Zero-Dependency Raw JNI FFI (`com.phonevbass.audio.NativeDsp`).
//!
//! Signal chain (strictly 11.00 ms fixed latency = 528 smp @ 48 kHz, zero heap allocs in RT loop):
//!   Pre-EQ [Stages 0-3] -> Tone Macro (±4 dB) + 15-Band ISO 266 EQ -> AsymEarpieceHPF (opt) -> Post-EQ [Stages 4A-4C]
//!
//! JNI vtable indices verified directly via NDK 27 `jni.h` `_Static_assert`:
//!   NewStringUTF              = 167
//!   GetArrayLength            = 171
//!   GetFloatArrayElements     = 189
//!   ReleaseFloatArrayElements = 197
//!   GetFloatArrayRegion       = 205
//!   SetFloatArrayRegion       = 213
//!   GetDirectBufferAddress    = 230
//!   GetDirectBufferCapacity   = 231

pub mod dsp;
pub mod eq15;

use core::ffi::{c_char, c_void};
use core::sync::atomic::{AtomicBool, AtomicI32, AtomicU32, Ordering};

use dsp::{
    norm_bass, norm_box_f0, norm_ceiling, norm_cutoff, norm_protect, DspEngine, MxcsrFtzDazGuard,
    NUM_PARAMS, PARAM_BASS, PARAM_BOX_F0, PARAM_CEILING, PARAM_CUTOFF, PARAM_ISO_ADPT, PARAM_MODE,
    PARAM_PROTECT, PARAM_WARMTH,
};
use eq15::{Eq15AndTone, EQ_BANDS};

pub const ENGINE_VERSION_C: &[u8] =
    b"PhoneVBass-DSP 0.1.3-alpha (v0.2.4 + Track2 Hybrid_O_N3 + Phone SLS)\0";
const SILENCE_THRESH: f64 = 1e-6; // -120 dBFS true-silence fast-path threshold
const DEFAULT_PROTECT_DB: f64 = -5.0; // SLS 0.85 Xmax hard-wall default

// ==============================================================================
// UNIFIED ENGINE (PURE RUST, CALLABLE FROM BOTH HOST TESTS & ANDROID JNI)
// ==============================================================================

pub struct PhoneVBassEngine {
    pub dsp: Box<DspEngine>,
    pub eq: Eq15AndTone,
    bypass: bool,
    silent_frames_count: u64,
    silence_sleep_threshold: u64,
    in_silence_sleep: bool,
    pub last_in_peak_db: f32,
    pub last_out_peak_db: f32,
    pub last_gr4a_db: f32,
    pub last_gr4b_db: f32,
}

impl PhoneVBassEngine {
    pub fn new(sample_rate: f64) -> Box<Self> {
        let mut dsp = DspEngine::new_boxed(sample_rate);
        // Default smartphone SLS profile: Cutoff 130 Hz, BoxF0 360 Hz, Warmth 50%, IsoAdpt 60%, Protect -5.0 dBFS, Ceiling -1.0 dBTP
        let init_norm = [
            0.0_f32,
            norm_cutoff(130.0),
            norm_bass(100.0),
            0.50,
            0.60,
            norm_box_f0(360.0),
            norm_protect(DEFAULT_PROTECT_DB),
            norm_ceiling(-1.0),
        ];
        dsp.set_params_immediate(&init_norm);
        dsp.set_asym_guard(0, 195.0);
        dsp.set_vbs_enabled(true);
        let silence_sleep_threshold = (dsp.sample_rate() * 0.100).round() as u64; // 4800 smp @ 48 kHz

        Box::new(Self {
            eq: Eq15AndTone::new(dsp.sample_rate()),
            dsp,
            bypass: false,
            silent_frames_count: 0,
            silence_sleep_threshold,
            in_silence_sleep: false,
            last_in_peak_db: -96.0,
            last_out_peak_db: -96.0,
            last_gr4a_db: 0.0,
            last_gr4b_db: 0.0,
        })
    }

    pub fn is_in_silence_sleep(&self) -> bool {
        self.in_silence_sleep
    }

    pub fn reset(&mut self) {
        self.dsp.reset();
        self.eq.reset();
        self.silent_frames_count = 0;
        self.in_silence_sleep = false;
        self.last_in_peak_db = -96.0;
        self.last_out_peak_db = -96.0;
        self.last_gr4a_db = 0.0;
        self.last_gr4b_db = 0.0;
    }

    pub fn latency_samples(&self) -> i32 {
        self.dsp.initial_delay_samples()
    }

    pub fn set_bypass(&mut self, bypass: bool) {
        if self.bypass != bypass {
            self.bypass = bypass;
            self.reset();
        }
    }

    pub fn set_vbs_enabled(&mut self, enabled: bool) {
        self.dsp.set_vbs_enabled(enabled);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn set_vbs_params(
        &mut self,
        cutoff_hz: f32,
        bass_pct: f32,
        warmth_pct: f32,
        iso_adpt_pct: f32,
        box_f0_hz: f32,
        protect_db: f32,
        ceiling_db: f32,
        asym_mode: i32,
        asym_hpf_hz: f32,
        immediate: bool,
    ) {
        let fc = if cutoff_hz.is_finite() {
            (cutoff_hz as f64).clamp(80.0, 400.0)
        } else {
            130.0
        };
        let bass = if bass_pct.is_finite() {
            (bass_pct as f64).clamp(0.0, 300.0)
        } else {
            100.0
        };
        let warmth = if warmth_pct.is_finite() {
            (warmth_pct as f32 / 100.0).clamp(0.0, 1.0)
        } else {
            0.5
        };
        let iso = if iso_adpt_pct.is_finite() {
            (iso_adpt_pct as f32 / 100.0).clamp(0.0, 1.0)
        } else {
            0.6
        };
        let f0 = if box_f0_hz.is_finite() {
            (box_f0_hz as f64).clamp(120.0, 1000.0)
        } else {
            360.0
        };
        let prot = if protect_db.is_finite() {
            (protect_db as f64).clamp(-18.0, 0.0)
        } else {
            DEFAULT_PROTECT_DB
        };
        let ceil = if ceiling_db.is_finite() {
            (ceiling_db as f64).clamp(-3.0, -0.3)
        } else {
            -1.0
        };

        let mut norm = [0.0_f32; NUM_PARAMS];
        norm[PARAM_MODE] = 0.0; // Always unified AllInOne inside PhoneVBassEngine
        norm[PARAM_CUTOFF] = norm_cutoff(fc);
        norm[PARAM_BASS] = norm_bass(bass);
        norm[PARAM_WARMTH] = warmth;
        norm[PARAM_ISO_ADPT] = iso;
        norm[PARAM_BOX_F0] = norm_box_f0(f0);
        norm[PARAM_PROTECT] = norm_protect(prot);
        norm[PARAM_CEILING] = norm_ceiling(ceil);

        if immediate {
            self.dsp.set_params_immediate(&norm);
        } else {
            self.dsp.set_params_smoothed(&norm);
        }
        self.dsp.set_asym_guard(asym_mode, asym_hpf_hz as f64);
    }

    pub fn set_tone_macro(&mut self, bass_db: f32, mid_db: f32, treble_db: f32, immediate: bool) {
        if immediate {
            self.eq
                .set_tone_immediate(bass_db as f64, mid_db as f64, treble_db as f64);
        } else {
            self.eq
                .set_tone_smoothed(bass_db as f64, mid_db as f64, treble_db as f64);
        }
    }

    pub fn set_eq15(
        &mut self,
        enabled: bool,
        preamp_db: f32,
        gains_db: &[f32; EQ_BANDS],
        immediate: bool,
    ) {
        let mut g64 = [0.0_f64; EQ_BANDS];
        for i in 0..EQ_BANDS {
            g64[i] = gains_db[i] as f64;
        }
        if immediate {
            self.eq.set_eq15_immediate(enabled, preamp_db as f64, &g64);
        } else {
            self.eq.set_eq15_smoothed(enabled, preamp_db as f64, &g64);
        }
    }

    #[inline]
    fn sanitize_in(x: f32) -> f64 {
        if x.is_finite() {
            (x as f64).clamp(-10.0, 10.0)
        } else {
            0.0
        }
    }

    #[inline]
    fn sanitize_out(y: f64) -> f32 {
        if y.is_finite() {
            y.clamp(-10.0, 10.0) as f32
        } else {
            0.0
        }
    }

    #[inline]
    fn peak_to_db(peak: f64) -> f32 {
        if peak <= 1.58489319e-5 {
            -96.0
        } else {
            (20.0 * peak.log10()).clamp(-96.0, 24.0) as f32
        }
    }

    #[inline(always)]
    pub fn process_sample(&mut self, x_l: f64, x_r: f64) -> (f64, f64) {
        self.dsp.smooth_params_tick();
        let (pre_l, pre_r) = self.dsp.process_pre_eq(x_l, x_r);
        let (eq_l, eq_r) = self.eq.process(pre_l, pre_r);
        self.dsp.process_post_eq(eq_l, eq_r)
    }

    /// Process an interleaved stereo buffer (`[L0, R0, L1, R1, ...]`) in place. Zero allocs, zero panics.
    pub fn process_interleaved_f32(&mut self, buf: &mut [f32], frames: usize) {
        let _ = self.process_interleaved_pre_gain_f32(buf, frames, 1.0);
    }

    /// Zero-copy friendly interleaved stereo processor with input headroom `pre_gain` (`0.0..=1.0`)
    /// and true-silence fast-path (skips ALL DSP math once raw input stays `< 1e-6` for `> 100 ms`).
    /// Returns raw input block peak `max(|L|, |R|)` before scaling/DSP.
    pub fn process_interleaved_pre_gain_f32(
        &mut self,
        buf: &mut [f32],
        frames: usize,
        pre_gain: f32,
    ) -> f32 {
        let _ftz = MxcsrFtzDazGuard::enter();
        let safe_frames = frames.min(buf.len() / 2);
        if safe_frames == 0 {
            return 0.0;
        }
        let gain = if pre_gain.is_finite() {
            (pre_gain as f64).clamp(0.0, 1.0)
        } else {
            1.0
        };

        // Fast raw input peak scan for true-silence sleep gating (branchless, L1-hot).
        let mut raw_in_pk = 0.0_f64;
        for i in 0..safe_frames {
            let l = Self::sanitize_in(buf[i * 2]);
            let r = Self::sanitize_in(buf[i * 2 + 1]);
            let p = l.abs().max(r.abs());
            if p > raw_in_pk {
                raw_in_pk = p;
            }
        }

        if self.bypass {
            for i in 0..safe_frames {
                let l = Self::sanitize_in(buf[i * 2]);
                let r = Self::sanitize_in(buf[i * 2 + 1]);
                buf[i * 2] = Self::sanitize_out(l);
                buf[i * 2 + 1] = Self::sanitize_out(r);
            }
            self.silent_frames_count = 0;
            self.in_silence_sleep = false;
            self.last_gr4a_db = 0.0;
            self.last_gr4b_db = 0.0;
            self.last_in_peak_db = Self::peak_to_db(raw_in_pk);
            self.last_out_peak_db = self.last_in_peak_db;
            return raw_in_pk as f32;
        }

        // True silence fast-path: once silent (> -120 dBFS absent) past 100 ms (well past 11 ms delay + IIR tail),
        // reset state once and zero output with ZERO DSP math until a non-silent sample arrives!
        if raw_in_pk < SILENCE_THRESH {
            self.silent_frames_count = self.silent_frames_count.saturating_add(safe_frames as u64);
            if self.silent_frames_count > self.silence_sleep_threshold {
                if !self.in_silence_sleep {
                    self.in_silence_sleep = true;
                    self.dsp.reset();
                    self.eq.reset();
                }
                for v in &mut buf[..safe_frames * 2] {
                    *v = 0.0;
                }
                self.last_gr4a_db = 0.0;
                self.last_gr4b_db = 0.0;
                self.last_in_peak_db = Self::peak_to_db(raw_in_pk);
                self.last_out_peak_db = -96.0;
                return raw_in_pk as f32;
            }
        } else {
            self.silent_frames_count = 0;
            self.in_silence_sleep = false;
        }

        let mut out_pk = 0.0_f64;
        self.dsp.reset_block_gr();
        for i in 0..safe_frames {
            let l = Self::sanitize_in(buf[i * 2]) * gain;
            let r = Self::sanitize_in(buf[i * 2 + 1]) * gain;
            let (yl, yr) = self.process_sample(l, r);
            let op = yl.abs().max(yr.abs());
            if op > out_pk {
                out_pk = op;
            }
            buf[i * 2] = Self::sanitize_out(yl);
            buf[i * 2 + 1] = Self::sanitize_out(yr);
        }
        let (gr4a, gr4b) = self.dsp.block_gr_db();
        self.last_gr4a_db = gr4a;
        self.last_gr4b_db = gr4b;
        self.last_in_peak_db = Self::peak_to_db(raw_in_pk);
        self.last_out_peak_db = Self::peak_to_db(out_pk);
        raw_in_pk as f32
    }
}

// ==============================================================================
// LOCK-FREE / WAIT-FREE SEQLOCK PARAMETER BRIDGE (UI THREAD -> RT AUDIO THREAD)
// ==============================================================================

struct SharedState {
    // Simple atomic flags
    bypass: AtomicBool,
    vbs_enabled: AtomicBool,
    reset_seq: AtomicU32,

    // SeqLock-protected VBS param bundle (odd = writing, even = consistent snapshot)
    vbs_seq: AtomicU32,
    vbs_cutoff: AtomicU32,
    vbs_bass: AtomicU32,
    vbs_warmth: AtomicU32,
    vbs_iso: AtomicU32,
    vbs_box_f0: AtomicU32,
    vbs_protect: AtomicU32,
    vbs_ceiling: AtomicU32,
    vbs_asym_mode: AtomicI32,
    vbs_asym_hpf: AtomicU32,

    // SeqLock-protected Tone Macro bundle
    tone_seq: AtomicU32,
    tone_bass: AtomicU32,
    tone_mid: AtomicU32,
    tone_treble: AtomicU32,

    // SeqLock-protected 15-band EQ bundle
    eq_seq: AtomicU32,
    eq_enabled: AtomicBool,
    eq_preamp: AtomicU32,
    eq_gains: [AtomicU32; EQ_BANDS],

    // Lock-free telemetry (RT -> UI)
    tel_in_peak_db: AtomicU32,
    tel_out_peak_db: AtomicU32,
    tel_gr4a_db: AtomicU32,
    tel_gr4b_db: AtomicU32,
}

impl SharedState {
    fn new() -> Self {
        Self {
            bypass: AtomicBool::new(false),
            vbs_enabled: AtomicBool::new(true),
            reset_seq: AtomicU32::new(0),
            vbs_seq: AtomicU32::new(0),
            vbs_cutoff: AtomicU32::new(130.0_f32.to_bits()),
            vbs_bass: AtomicU32::new(100.0_f32.to_bits()),
            vbs_warmth: AtomicU32::new(50.0_f32.to_bits()),
            vbs_iso: AtomicU32::new(60.0_f32.to_bits()),
            vbs_box_f0: AtomicU32::new(360.0_f32.to_bits()),
            vbs_protect: AtomicU32::new((-5.0_f32).to_bits()),
            vbs_ceiling: AtomicU32::new((-1.0_f32).to_bits()),
            vbs_asym_mode: AtomicI32::new(0),
            vbs_asym_hpf: AtomicU32::new(195.0_f32.to_bits()),
            tone_seq: AtomicU32::new(0),
            tone_bass: AtomicU32::new(0.0_f32.to_bits()),
            tone_mid: AtomicU32::new(0.0_f32.to_bits()),
            tone_treble: AtomicU32::new(0.0_f32.to_bits()),
            eq_seq: AtomicU32::new(0),
            eq_enabled: AtomicBool::new(false),
            eq_preamp: AtomicU32::new(0.0_f32.to_bits()),
            eq_gains: core::array::from_fn(|_| AtomicU32::new(0.0_f32.to_bits())),
            tel_in_peak_db: AtomicU32::new((-96.0_f32).to_bits()),
            tel_out_peak_db: AtomicU32::new((-96.0_f32).to_bits()),
            tel_gr4a_db: AtomicU32::new(0.0_f32.to_bits()),
            tel_gr4b_db: AtomicU32::new(0.0_f32.to_bits()),
        }
    }
}

struct HandleBox {
    engine: Box<PhoneVBassEngine>,
    shared: SharedState,
    applied_reset_seq: u32,
    applied_vbs_seq: u32,
    applied_tone_seq: u32,
    applied_eq_seq: u32,
}

impl HandleBox {
    /// Wait-free sync of any newly published UI parameter snapshots before processing a block.
    #[inline]
    fn sync_params_wait_free(&mut self) {
        let rseq = self.shared.reset_seq.load(Ordering::Acquire);
        if rseq != self.applied_reset_seq {
            self.applied_reset_seq = rseq;
            self.engine.reset();
        }

        self.engine
            .set_bypass(self.shared.bypass.load(Ordering::Acquire));
        self.engine
            .set_vbs_enabled(self.shared.vbs_enabled.load(Ordering::Acquire));

        let v1 = self.shared.vbs_seq.load(Ordering::Acquire);
        if v1 != self.applied_vbs_seq && (v1 & 1) == 0 {
            let cutoff = f32::from_bits(self.shared.vbs_cutoff.load(Ordering::Relaxed));
            let bass = f32::from_bits(self.shared.vbs_bass.load(Ordering::Relaxed));
            let warmth = f32::from_bits(self.shared.vbs_warmth.load(Ordering::Relaxed));
            let iso = f32::from_bits(self.shared.vbs_iso.load(Ordering::Relaxed));
            let box_f0 = f32::from_bits(self.shared.vbs_box_f0.load(Ordering::Relaxed));
            let protect = f32::from_bits(self.shared.vbs_protect.load(Ordering::Relaxed));
            let ceiling = f32::from_bits(self.shared.vbs_ceiling.load(Ordering::Relaxed));
            let asym_mode = self.shared.vbs_asym_mode.load(Ordering::Relaxed);
            let asym_hpf = f32::from_bits(self.shared.vbs_asym_hpf.load(Ordering::Relaxed));
            core::sync::atomic::fence(Ordering::Acquire);
            if self.shared.vbs_seq.load(Ordering::Relaxed) == v1 {
                self.applied_vbs_seq = v1;
                self.engine.set_vbs_params(
                    cutoff, bass, warmth, iso, box_f0, protect, ceiling, asym_mode, asym_hpf,
                    false,
                );
            }
        }

        let t1 = self.shared.tone_seq.load(Ordering::Acquire);
        if t1 != self.applied_tone_seq && (t1 & 1) == 0 {
            let bass = f32::from_bits(self.shared.tone_bass.load(Ordering::Relaxed));
            let mid = f32::from_bits(self.shared.tone_mid.load(Ordering::Relaxed));
            let treble = f32::from_bits(self.shared.tone_treble.load(Ordering::Relaxed));
            core::sync::atomic::fence(Ordering::Acquire);
            if self.shared.tone_seq.load(Ordering::Relaxed) == t1 {
                self.applied_tone_seq = t1;
                self.engine.set_tone_macro(bass, mid, treble, false);
            }
        }

        let e1 = self.shared.eq_seq.load(Ordering::Acquire);
        if e1 != self.applied_eq_seq && (e1 & 1) == 0 {
            let enabled = self.shared.eq_enabled.load(Ordering::Relaxed);
            let preamp = f32::from_bits(self.shared.eq_preamp.load(Ordering::Relaxed));
            let mut gains = [0.0_f32; EQ_BANDS];
            for i in 0..EQ_BANDS {
                gains[i] = f32::from_bits(self.shared.eq_gains[i].load(Ordering::Relaxed));
            }
            core::sync::atomic::fence(Ordering::Acquire);
            if self.shared.eq_seq.load(Ordering::Relaxed) == e1 {
                self.applied_eq_seq = e1;
                self.engine.set_eq15(enabled, preamp, &gains, false);
            }
        }
    }
}

/// Pure Rust helper for generating interleaved stereo phase-continuous sine sweep buffers.
pub fn generate_sweep_interleaved(
    freq_hz: f32,
    amplitude: f32,
    sample_rate: f32,
    phase_in: f64,
    out_stereo: &mut [f32],
    frames: usize,
) -> f64 {
    generate_channel_test_tone_interleaved(
        freq_hz,
        amplitude,
        sample_rate,
        0,
        phase_in,
        out_stereo,
        frames,
    )
}

/// Pure Rust helper for generating interleaved stereo or single-channel (`1=Left, 2=Right, 0=Stereo`)
/// phase-continuous test tones.
pub fn generate_channel_test_tone_interleaved(
    freq_hz: f32,
    amplitude: f32,
    sample_rate: f32,
    channel: i32,
    phase_in: f64,
    out_stereo: &mut [f32],
    frames: usize,
) -> f64 {
    let safe_frames = frames.min(out_stereo.len() / 2);
    let freq = if freq_hz.is_finite() {
        (freq_hz as f64).clamp(20.0, 2000.0)
    } else {
        120.0
    };
    let amp = if amplitude.is_finite() {
        (amplitude as f64).clamp(0.0, 0.5)
    } else {
        0.0
    };
    let sr = if sample_rate.is_finite() {
        (sample_rate as f64).clamp(8000.0, 192000.0)
    } else {
        48000.0
    };
    let mut phase = if phase_in.is_finite() {
        phase_in - phase_in.floor()
    } else {
        0.0
    };
    let step = freq / sr;
    let gain_l = if channel == 2 { 0.0 } else { amp };
    let gain_r = if channel == 1 { 0.0 } else { amp };
    for i in 0..safe_frames {
        let osc = (phase * core::f64::consts::TAU).sin();
        out_stereo[i * 2] = (osc * gain_l) as f32;
        out_stereo[i * 2 + 1] = (osc * gain_r) as f32;
        phase += step;
        if phase >= 1.0 {
            phase -= phase.floor();
        }
    }
    phase
}

// ==============================================================================
// RAW ZERO-DEPENDENCY JNI FFI (EXACT NDK 27 `jni.h` VTABLE INDICES)
// ==============================================================================

pub type JBoolean = u8;
pub type JInt = i32;
pub type JLong = i64;
pub type JFloat = f32;
pub type JDouble = f64;
pub type JSize = i32;
pub type JObject = *mut c_void;
pub type JClass = *mut c_void;
pub type JString = *mut c_void;
pub type JArray = *mut c_void;
pub type JFloatArray = *mut c_void;
pub type JNIEnv = *const *const *const c_void;

// Exact 0-based indices into `struct JNINativeInterface` (verified via NDK 27 clang _Static_assert).
const JNI_IDX_NEW_STRING_UTF: usize = 167;
const JNI_IDX_GET_ARRAY_LENGTH: usize = 171;
const JNI_IDX_GET_FLOAT_ARRAY_ELEMENTS: usize = 189;
const JNI_IDX_RELEASE_FLOAT_ARRAY_ELEMENTS: usize = 197;
const JNI_IDX_GET_FLOAT_ARRAY_REGION: usize = 205;
const JNI_IDX_SET_FLOAT_ARRAY_REGION: usize = 213;
const JNI_IDX_GET_DIRECT_BUFFER_ADDRESS: usize = 230;
const JNI_IDX_GET_DIRECT_BUFFER_CAPACITY: usize = 231;

type FnNewStringUTF = unsafe extern "C" fn(JNIEnv, *const c_char) -> JString;
type FnGetArrayLength = unsafe extern "C" fn(JNIEnv, JArray) -> JSize;
type FnGetFloatArrayElements = unsafe extern "C" fn(JNIEnv, JFloatArray, *mut JBoolean) -> *mut JFloat;
type FnReleaseFloatArrayElements = unsafe extern "C" fn(JNIEnv, JFloatArray, *mut JFloat, JInt);
type FnGetFloatArrayRegion = unsafe extern "C" fn(JNIEnv, JFloatArray, JSize, JSize, *mut JFloat);
type FnSetFloatArrayRegion = unsafe extern "C" fn(JNIEnv, JFloatArray, JSize, JSize, *const JFloat);
type FnGetDirectBufferAddress = unsafe extern "C" fn(JNIEnv, JObject) -> *mut c_void;
type FnGetDirectBufferCapacity = unsafe extern "C" fn(JNIEnv, JObject) -> JLong;

#[inline]
unsafe fn jni_fn<T: Copy>(env: JNIEnv, idx: usize) -> Option<T> {
    if env.is_null() {
        return None;
    }
    let table = *env;
    if table.is_null() {
        return None;
    }
    let fp = *table.add(idx);
    if fp.is_null() {
        return None;
    }
    Some(core::mem::transmute_copy(&fp))
}

#[inline]
unsafe fn handle_ref<'a>(handle: JLong) -> Option<&'a mut HandleBox> {
    if handle == 0 {
        None
    } else {
        Some(&mut *(handle as usize as *mut HandleBox))
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeCreate(
    _env: JNIEnv,
    _cls: JClass,
    sample_rate: JFloat,
) -> JLong {
    let sr = if sample_rate.is_finite() {
        (sample_rate as f64).clamp(32000.0, 192000.0)
    } else {
        48000.0
    };
    let hb = Box::new(HandleBox {
        engine: PhoneVBassEngine::new(sr),
        shared: SharedState::new(),
        applied_reset_seq: 0,
        applied_vbs_seq: 0,
        applied_tone_seq: 0,
        applied_eq_seq: 0,
    });
    Box::into_raw(hb) as usize as JLong
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeDestroy(
    _env: JNIEnv,
    _cls: JClass,
    handle: JLong,
) {
    if handle != 0 {
        unsafe {
            let _ = Box::from_raw(handle as usize as *mut HandleBox);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeReset(
    _env: JNIEnv,
    _cls: JClass,
    handle: JLong,
) {
    unsafe {
        if let Some(hb) = handle_ref(handle) {
            hb.shared.reset_seq.fetch_add(1, Ordering::Release);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeGetVersion(
    env: JNIEnv,
    _cls: JClass,
) -> JString {
    unsafe {
        match jni_fn::<FnNewStringUTF>(env, JNI_IDX_NEW_STRING_UTF) {
            Some(f) => f(env, ENGINE_VERSION_C.as_ptr() as *const c_char),
            None => core::ptr::null_mut(),
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeGetLatencySamples(
    _env: JNIEnv,
    _cls: JClass,
    handle: JLong,
) -> JInt {
    unsafe {
        match handle_ref(handle) {
            Some(hb) => hb.engine.latency_samples(),
            None => 0,
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeSetBypass(
    _env: JNIEnv,
    _cls: JClass,
    handle: JLong,
    bypass: JBoolean,
) {
    unsafe {
        if let Some(hb) = handle_ref(handle) {
            hb.shared.bypass.store(bypass != 0, Ordering::Release);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeSetVbsEnabled(
    _env: JNIEnv,
    _cls: JClass,
    handle: JLong,
    enabled: JBoolean,
) {
    unsafe {
        if let Some(hb) = handle_ref(handle) {
            hb.shared.vbs_enabled.store(enabled != 0, Ordering::Release);
        }
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeSetVbsParams(
    _env: JNIEnv,
    _cls: JClass,
    handle: JLong,
    cutoff_hz: JFloat,
    bass_pct: JFloat,
    warmth_pct: JFloat,
    iso_adpt_pct: JFloat,
    box_f0_hz: JFloat,
    protect_db: JFloat,
    ceiling_db: JFloat,
    asym_mode: JInt,
    asym_hpf_hz: JFloat,
) {
    unsafe {
        if let Some(hb) = handle_ref(handle) {
            let s = &hb.shared;
            let seq = s.vbs_seq.load(Ordering::Relaxed).wrapping_add(1) | 1;
            s.vbs_seq.store(seq, Ordering::Release);
            s.vbs_cutoff.store(cutoff_hz.to_bits(), Ordering::Relaxed);
            s.vbs_bass.store(bass_pct.to_bits(), Ordering::Relaxed);
            s.vbs_warmth.store(warmth_pct.to_bits(), Ordering::Relaxed);
            s.vbs_iso.store(iso_adpt_pct.to_bits(), Ordering::Relaxed);
            s.vbs_box_f0.store(box_f0_hz.to_bits(), Ordering::Relaxed);
            s.vbs_protect.store(protect_db.to_bits(), Ordering::Relaxed);
            s.vbs_ceiling.store(ceiling_db.to_bits(), Ordering::Relaxed);
            s.vbs_asym_mode.store(asym_mode, Ordering::Relaxed);
            s.vbs_asym_hpf.store(asym_hpf_hz.to_bits(), Ordering::Relaxed);
            s.vbs_seq.store(seq.wrapping_add(1), Ordering::Release);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeSetToneMacro(
    _env: JNIEnv,
    _cls: JClass,
    handle: JLong,
    bass_db: JFloat,
    mid_db: JFloat,
    treble_db: JFloat,
) {
    unsafe {
        if let Some(hb) = handle_ref(handle) {
            let s = &hb.shared;
            let seq = s.tone_seq.load(Ordering::Relaxed).wrapping_add(1) | 1;
            s.tone_seq.store(seq, Ordering::Release);
            s.tone_bass.store(bass_db.to_bits(), Ordering::Relaxed);
            s.tone_mid.store(mid_db.to_bits(), Ordering::Relaxed);
            s.tone_treble.store(treble_db.to_bits(), Ordering::Relaxed);
            s.tone_seq.store(seq.wrapping_add(1), Ordering::Release);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeSetEq15(
    env: JNIEnv,
    _cls: JClass,
    handle: JLong,
    enabled: JBoolean,
    preamp_db: JFloat,
    gains_db: JFloatArray,
) {
    if gains_db.is_null() {
        return;
    }
    unsafe {
        let Some(hb) = handle_ref(handle) else { return };
        let Some(get_len) = jni_fn::<FnGetArrayLength>(env, JNI_IDX_GET_ARRAY_LENGTH) else {
            return;
        };
        let Some(get_region) = jni_fn::<FnGetFloatArrayRegion>(env, JNI_IDX_GET_FLOAT_ARRAY_REGION)
        else {
            return;
        };
        let len = get_len(env, gains_db);
        if len < (EQ_BANDS as JSize) {
            return;
        }
        let mut local = [0.0_f32; EQ_BANDS];
        get_region(env, gains_db, 0, EQ_BANDS as JSize, local.as_mut_ptr());

        let s = &hb.shared;
        let seq = s.eq_seq.load(Ordering::Relaxed).wrapping_add(1) | 1;
        s.eq_seq.store(seq, Ordering::Release);
        s.eq_enabled.store(enabled != 0, Ordering::Relaxed);
        s.eq_preamp.store(preamp_db.to_bits(), Ordering::Relaxed);
        for i in 0..EQ_BANDS {
            s.eq_gains[i].store(local[i].to_bits(), Ordering::Relaxed);
        }
        s.eq_seq.store(seq.wrapping_add(1), Ordering::Release);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeProcessInterleaved(
    env: JNIEnv,
    _cls: JClass,
    handle: JLong,
    buffer: JFloatArray,
    frames: JInt,
) {
    if buffer.is_null() || frames <= 0 {
        return;
    }
    unsafe {
        let Some(hb) = handle_ref(handle) else { return };
        let Some(get_len) = jni_fn::<FnGetArrayLength>(env, JNI_IDX_GET_ARRAY_LENGTH) else {
            return;
        };
        let Some(get_elems) =
            jni_fn::<FnGetFloatArrayElements>(env, JNI_IDX_GET_FLOAT_ARRAY_ELEMENTS)
        else {
            return;
        };
        let Some(rel_elems) =
            jni_fn::<FnReleaseFloatArrayElements>(env, JNI_IDX_RELEASE_FLOAT_ARRAY_ELEMENTS)
        else {
            return;
        };

        let Some(needed) = (frames as usize).checked_mul(2) else {
            return;
        };
        let arr_len = get_len(env, buffer);
        if arr_len <= 0 || (arr_len as usize) < needed {
            return;
        }

        let ptr = get_elems(env, buffer, core::ptr::null_mut());
        if ptr.is_null() {
            return;
        }

        hb.sync_params_wait_free();
        let slice = core::slice::from_raw_parts_mut(ptr, needed);
        hb.engine.process_interleaved_f32(slice, frames as usize);

        hb.shared
            .tel_in_peak_db
            .store(hb.engine.last_in_peak_db.to_bits(), Ordering::Relaxed);
        hb.shared
            .tel_out_peak_db
            .store(hb.engine.last_out_peak_db.to_bits(), Ordering::Relaxed);
        hb.shared
            .tel_gr4a_db
            .store(hb.engine.last_gr4a_db.to_bits(), Ordering::Relaxed);
        hb.shared
            .tel_gr4b_db
            .store(hb.engine.last_gr4b_db.to_bits(), Ordering::Relaxed);

        rel_elems(env, buffer, ptr, 0);
    }
}

/// Zero-copy, zero-pinning direct `ByteBuffer` interleaved stereo processing (`v0.1.1-alpha`).
/// Returns raw input block peak (`max(|L|, |R|)` before `preGain` and DSP).
#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeProcessDirectBuffer(
    env: JNIEnv,
    _cls: JClass,
    handle: JLong,
    direct_buf: JObject,
    frames: JInt,
    pre_gain: JFloat,
) -> JFloat {
    if direct_buf.is_null() || frames <= 0 {
        return 0.0;
    }
    unsafe {
        let Some(hb) = handle_ref(handle) else {
            return 0.0;
        };
        let Some(get_addr) =
            jni_fn::<FnGetDirectBufferAddress>(env, JNI_IDX_GET_DIRECT_BUFFER_ADDRESS)
        else {
            return 0.0;
        };
        let Some(get_cap) =
            jni_fn::<FnGetDirectBufferCapacity>(env, JNI_IDX_GET_DIRECT_BUFFER_CAPACITY)
        else {
            return 0.0;
        };

        let Some(needed_floats) = (frames as usize).checked_mul(2) else {
            return 0.0;
        };
        let Some(needed_bytes) = needed_floats.checked_mul(core::mem::size_of::<f32>()) else {
            return 0.0;
        };

        let addr = get_addr(env, direct_buf);
        let cap_bytes = get_cap(env, direct_buf);
        if addr.is_null() || cap_bytes <= 0 || (cap_bytes as usize) < needed_bytes {
            return 0.0;
        }
        if ((addr as usize) & (core::mem::align_of::<f32>() - 1)) != 0 {
            return 0.0;
        }

        hb.sync_params_wait_free();
        let slice = core::slice::from_raw_parts_mut(addr as *mut f32, needed_floats);
        let raw_peak =
            hb.engine
                .process_interleaved_pre_gain_f32(slice, frames as usize, pre_gain);

        hb.shared
            .tel_in_peak_db
            .store(hb.engine.last_in_peak_db.to_bits(), Ordering::Relaxed);
        hb.shared
            .tel_out_peak_db
            .store(hb.engine.last_out_peak_db.to_bits(), Ordering::Relaxed);
        hb.shared
            .tel_gr4a_db
            .store(hb.engine.last_gr4a_db.to_bits(), Ordering::Relaxed);
        hb.shared
            .tel_gr4b_db
            .store(hb.engine.last_gr4b_db.to_bits(), Ordering::Relaxed);

        raw_peak
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeGenerateChannelTestTone(
    env: JNIEnv,
    _cls: JClass,
    freq_hz: JFloat,
    amplitude: JFloat,
    sample_rate: JFloat,
    channel: JInt,
    phase_in: JDouble,
    buffer: JFloatArray,
    frames: JInt,
) -> JDouble {
    if buffer.is_null() || frames <= 0 {
        return phase_in;
    }
    unsafe {
        let Some(get_len) = jni_fn::<FnGetArrayLength>(env, JNI_IDX_GET_ARRAY_LENGTH) else {
            return phase_in;
        };
        let Some(get_elems) =
            jni_fn::<FnGetFloatArrayElements>(env, JNI_IDX_GET_FLOAT_ARRAY_ELEMENTS)
        else {
            return phase_in;
        };
        let Some(rel_elems) =
            jni_fn::<FnReleaseFloatArrayElements>(env, JNI_IDX_RELEASE_FLOAT_ARRAY_ELEMENTS)
        else {
            return phase_in;
        };

        let Some(needed) = (frames as usize).checked_mul(2) else {
            return phase_in;
        };
        let arr_len = get_len(env, buffer);
        if arr_len <= 0 || (arr_len as usize) < needed {
            return phase_in;
        }

        let ptr = get_elems(env, buffer, core::ptr::null_mut());
        if ptr.is_null() {
            return phase_in;
        }
        let slice = core::slice::from_raw_parts_mut(ptr, needed);
        let phase_out = generate_channel_test_tone_interleaved(
            freq_hz,
            amplitude,
            sample_rate,
            channel,
            phase_in,
            slice,
            frames as usize,
        );
        rel_elems(env, buffer, ptr, 0);
        phase_out
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeGenerateSweepTone(
    env: JNIEnv,
    _cls: JClass,
    freq_hz: JFloat,
    amplitude: JFloat,
    sample_rate: JFloat,
    phase_in: JDouble,
    buffer: JFloatArray,
    frames: JInt,
) -> JDouble {
    if buffer.is_null() || frames <= 0 {
        return phase_in;
    }
    unsafe {
        let Some(get_len) = jni_fn::<FnGetArrayLength>(env, JNI_IDX_GET_ARRAY_LENGTH) else {
            return phase_in;
        };
        let Some(get_elems) =
            jni_fn::<FnGetFloatArrayElements>(env, JNI_IDX_GET_FLOAT_ARRAY_ELEMENTS)
        else {
            return phase_in;
        };
        let Some(rel_elems) =
            jni_fn::<FnReleaseFloatArrayElements>(env, JNI_IDX_RELEASE_FLOAT_ARRAY_ELEMENTS)
        else {
            return phase_in;
        };

        let Some(needed) = (frames as usize).checked_mul(2) else {
            return phase_in;
        };
        let arr_len = get_len(env, buffer);
        if arr_len <= 0 || (arr_len as usize) < needed {
            return phase_in;
        }

        let ptr = get_elems(env, buffer, core::ptr::null_mut());
        if ptr.is_null() {
            return phase_in;
        }
        let slice = core::slice::from_raw_parts_mut(ptr, needed);
        let phase_out = generate_sweep_interleaved(
            freq_hz,
            amplitude,
            sample_rate,
            phase_in,
            slice,
            frames as usize,
        );
        rel_elems(env, buffer, ptr, 0);
        phase_out
    }
}

#[no_mangle]
pub extern "system" fn Java_com_phonevbass_audio_NativeDsp_nativeGetTelemetry(
    env: JNIEnv,
    _cls: JClass,
    handle: JLong,
    out4: JFloatArray,
) {
    if out4.is_null() {
        return;
    }
    unsafe {
        let Some(hb) = handle_ref(handle) else { return };
        let Some(get_len) = jni_fn::<FnGetArrayLength>(env, JNI_IDX_GET_ARRAY_LENGTH) else {
            return;
        };
        let Some(set_region) = jni_fn::<FnSetFloatArrayRegion>(env, JNI_IDX_SET_FLOAT_ARRAY_REGION)
        else {
            return;
        };
        if get_len(env, out4) < 4 {
            return;
        }
        let vals = [
            f32::from_bits(hb.shared.tel_in_peak_db.load(Ordering::Relaxed)),
            f32::from_bits(hb.shared.tel_out_peak_db.load(Ordering::Relaxed)),
            f32::from_bits(hb.shared.tel_gr4a_db.load(Ordering::Relaxed)),
            f32::from_bits(hb.shared.tel_gr4b_db.load(Ordering::Relaxed)),
        ];
        set_region(env, out4, 0, 4, vals.as_ptr());
    }
}
