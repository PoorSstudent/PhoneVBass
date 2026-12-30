//! Exact f64 LaptopVBass v0.2.4-alpha DSP Core (zero heap allocs, zero panics, RT-safe).
//! Option A (V24_Champ_C_p4) micro-tuned lush body, punch & cleanliness:
//!   - Cutoff in [80, 220] Hz, BoxF0 in [120, 650] Hz, fs in [32000, 192000] Hz, 11.00 ms fixed DSP latency
//!   - Stage 0: Parallel 0 ms Sidechain (28-80 Hz 6th-order Cheby-II anchor + 120 ms rhythm memory + vocal/piano/nasal guards)
//!   - Stage 1: Causal SAM Excursion-Aware True-Fundamental Extension (shared BW2_HP(f_open) + complementary LR4(fc)) + 7.00 ms delay
//!   - Stage 2: Smooth 98-114 Hz Dual-Subband QuadPhase H2..H5 + vocal H4/H5 trim + Rhodes-safe Kick Exciter (m_frac^4, -48 dBFS) + SAM Handoff
//!   - Stage 3: Wide Open BW2 Post-NLD Bandpass (0.80*fc .. 2.60*fc [320..410 Hz]) + +3.0 dB Pitch-Dominance EQ + 2.05x Wet Crest Guard
//!   - Stage 4A: 10 Hz DC Blocker + LF-Only Fullband Hybrid Excursion Limiter (f_prot = clamp(2.2*BoxF0, 550, 1300) Hz, 2.00 ms lookahead)
//!   - Stage 4B: Slow RMS Thermal Limiter (tau = 2.0 s)
//!   - Stage 4C: 4x Polyphase Quarter-Rate 49-Tap Kaiser True-Peak Brickwall Limiter (2.00 ms @ 48 kHz)

use core::f64::consts::{LN_2, LOG2_E, PI, SQRT_2};

/// Exact IEEE-754 hardware paired sqrt for two guaranteed non-negative values (SSE2 `sqrtpd` / NEON `vsqrtq_f64`).
#[inline(always)]
fn hw_sqrt_pair_nonneg(a: f64, b: f64) -> (f64, f64) {
    #[cfg(target_arch = "x86_64")]
    unsafe {
        use core::arch::x86_64::{_mm_set_pd, _mm_sqrt_pd, _mm_storeu_pd};
        let v = _mm_sqrt_pd(_mm_set_pd(b, a));
        let mut out = [0.0_f64; 2];
        _mm_storeu_pd(out.as_mut_ptr(), v);
        (out[0], out[1])
    }
    #[cfg(target_arch = "aarch64")]
    unsafe {
        use core::arch::aarch64::{vdupq_n_f64, vgetq_lane_f64, vsetq_lane_f64, vsqrtq_f64};
        let v = vsetq_lane_f64(b, vdupq_n_f64(a), 1);
        let r = vsqrtq_f64(v);
        (vgetq_lane_f64(r, 0), vgetq_lane_f64(r, 1))
    }
    #[cfg(not(any(target_arch = "x86_64", target_arch = "aarch64")))]
    {
        (a.sqrt(), b.sqrt())
    }
}

/// Exact IEEE-754 hardware sqrt for guaranteed non-negative inputs (SSE2 `sqrtsd` / ARM64 `fsqrt`).
#[inline(always)]
fn hw_sqrt_nonneg(x: f64) -> f64 {
    #[cfg(target_arch = "x86_64")]
    unsafe {
        use core::arch::x86_64::{_mm_cvtsd_f64, _mm_set_sd, _mm_sqrt_sd};
        let v = _mm_set_sd(x);
        _mm_cvtsd_f64(_mm_sqrt_sd(v, v))
    }
    #[cfg(target_arch = "aarch64")]
    unsafe {
        let out: f64;
        core::arch::asm!(
            "fsqrt {out:d}, {inp:d}",
            inp = in(vreg) x,
            out = lateout(vreg) out,
            options(pure, nomem, nostack, preserves_flags),
        );
        out
    }
    #[cfg(not(any(target_arch = "x86_64", target_arch = "aarch64")))]
    {
        x.sqrt()
    }
}

/// Fast, branchless, zero-libm `base.powf(exp).clamp(0.75, 2.0)` accurate to < 1e-6 (< 0.00001 dB).
#[inline(always)]
fn fast_pow_clamped_iso(base: f64, exp: f64) -> f64 {
    // IEEE-754 decomposition: base = 2^e * m, m in [1, 2)
    let bits = base.to_bits();
    let e = ((bits >> 52) as i64) - 1023;
    let m = f64::from_bits((bits & 0x000F_FFFF_FFFF_FFFF) | 0x3FF0_0000_0000_0000);
    // ln(m) via exact Padé/Atanh series t = (m-1)/(m+1) in [0, 1/3)
    let t = (m - 1.0) / (m + 1.0);
    let t2 = t * t;
    let ln_m = 2.0 * t * (1.0 + t2 * (1.0 / 3.0 + t2 * (0.2 + t2 * (1.0 / 7.0 + t2 * (1.0 / 9.0)))));
    let log2_base = (e as f64) + ln_m * LOG2_E;
    // Clamp exponent in log2 domain to [log2(0.75), log2(2.0)] = [-0.41503749927884376, 1.0]
    let y = (exp * log2_base).clamp(-0.41503749927884376, 1.0);
    let z = y * LN_2;
    // Degree-8 Horner exp(z) on [-0.288, +0.693] (max error < 1.3e-7)
    let res = 1.0
        + z * (1.0
            + z * (0.5
                + z * (1.0 / 6.0
                    + z * (1.0 / 24.0
                        + z * (1.0 / 120.0
                            + z * (1.0 / 720.0 + z * (1.0 / 5040.0 + z * (1.0 / 40320.0))))))));
    res.clamp(0.75, 2.0)
}

pub const NUM_PARAMS: usize = 8;
pub const NUM_PROGRAMS: usize = 4;

// Parameter indices
pub const PARAM_MODE: usize = 0;
pub const PARAM_CUTOFF: usize = 1;
pub const PARAM_BASS: usize = 2;
pub const PARAM_WARMTH: usize = 3;
pub const PARAM_ISO_ADPT: usize = 4;
pub const PARAM_BOX_F0: usize = 5;
pub const PARAM_PROTECT: usize = 6;
pub const PARAM_CEILING: usize = 7;

// Strict <= 7 ASCII char VST2.4 parameter names (kVstMaxParamStrLen = 8)
pub const PARAM_NAMES: [&str; NUM_PARAMS] = [
    "Mode", "Cutoff", "Bass", "Warmth", "IsoAdpt", "BoxF0", "Protect", "Ceiling",
];

pub const PARAM_LABELS: [&str; NUM_PARAMS] = [
    "", "Hz", "%", "%", "%", "Hz", "dBFS", "dBTP",
];

#[repr(u8)]
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum StageMode {
    AllInOne = 0,
    PreEq = 1,
    PostEq = 2,
}

#[derive(Clone, Copy, Debug)]
pub struct PresetDef {
    pub name: &'static str,
    pub short_label: &'static str,
    /// Acoustic parameters [Cutoff, Bass, Warmth, IsoAdpt, BoxF0, Protect, Ceiling] normalized in [0, 1].
    /// Mode (param 0) is preserved on preset switch so split Pre-EQ / Post-EQ EqAPO chains stay intact.
    pub params_1_to_7: [f32; 7],
}

pub const fn norm_cutoff(fc: f64) -> f32 {
    ((fc - 80.0) / 320.0) as f32
}
pub const fn norm_bass(pct: f64) -> f32 {
    (pct / 300.0) as f32
}
pub const fn norm_box_f0(f0: f64) -> f32 {
    ((f0 - 120.0) / 880.0) as f32
}
pub const fn norm_protect(db: f64) -> f32 {
    ((db + 18.0) / 18.0) as f32
}
pub const fn norm_ceiling(db: f64) -> f32 {
    ((db + 3.0) / 2.7) as f32
}

pub const PRESETS: [PresetDef; NUM_PROGRAMS] = [
    PresetDef {
        name: "Laptop Default (120Hz)",
        short_label: "Default 120Hz",
        params_1_to_7: [
            norm_cutoff(120.0),
            norm_bass(100.0),
            0.50,
            0.60,
            norm_box_f0(240.0),
            norm_protect(-4.0),
            norm_ceiling(-1.0),
        ],
    },
    PresetDef {
        name: "Standard 175Hz (170Hz)",
        short_label: "Laptop 170Hz",
        params_1_to_7: [
            norm_cutoff(170.0),
            norm_bass(160.0),
            0.55,
            0.60,
            norm_box_f0(350.0),
            norm_protect(-2.5),
            norm_ceiling(-1.0),
        ],
    },
    PresetDef {
        name: "Thin Ultrabook (180Hz)",
        short_label: "Thin2W 180Hz",
        params_1_to_7: [
            norm_cutoff(180.0),
            norm_bass(150.0),
            0.55,
            0.60,
            norm_box_f0(450.0),
            norm_protect(-5.0),
            norm_ceiling(-1.0),
        ],
    },
    PresetDef {
        name: "Large Woofer (85Hz)",
        short_label: "Large 85Hz",
        params_1_to_7: [
            norm_cutoff(85.0),
            norm_bass(100.0),
            0.45,
            0.60,
            norm_box_f0(150.0),
            norm_protect(-3.0),
            norm_ceiling(-1.0),
        ],
    },
];

pub fn default_params_norm() -> [f32; NUM_PARAMS] {
    let p = PRESETS[0].params_1_to_7;
    [0.0, p[0], p[1], p[2], p[3], p[4], p[5], p[6]]
}

#[inline]
pub fn clamp01(v: f32) -> f32 {
    if !v.is_finite() {
        return 0.0;
    }
    if v < 0.0 {
        0.0
    } else if v > 1.0 {
        1.0
    } else {
        v
    }
}

#[inline]
pub fn decode_mode(p: f32) -> StageMode {
    let v = clamp01(p);
    if v < 0.25 {
        StageMode::AllInOne
    } else if v <= 0.75 {
        StageMode::PreEq
    } else {
        StageMode::PostEq
    }
}

#[inline]
pub fn decode_cutoff(p: f32) -> f64 {
    80.0 + 320.0 * (clamp01(p) as f64)
}

#[inline]
pub fn decode_bass(p: f32) -> f64 {
    3.0 * (clamp01(p) as f64)
}

#[inline]
pub fn decode_box_f0(p: f32) -> f64 {
    120.0 + 880.0 * (clamp01(p) as f64)
}

#[inline]
pub fn decode_protect_db(p: f32) -> f64 {
    -18.0 + 18.0 * (clamp01(p) as f64)
}

#[inline]
pub fn decode_ceiling_db(p: f32) -> f64 {
    -3.0 + 2.7 * (clamp01(p) as f64)
}

pub fn format_param_display(index: usize, val: f32) -> String {
    let p = clamp01(val);
    match index {
        PARAM_MODE => match decode_mode(p) {
            StageMode::AllInOne => "All".to_string(),
            StageMode::PreEq => "PreEQ".to_string(),
            StageMode::PostEq => "PostEQ".to_string(),
        },
        PARAM_CUTOFF => format!("{:.0}", decode_cutoff(p)),
        PARAM_BASS => format!("{:.0}", decode_bass(p) * 100.0),
        PARAM_WARMTH | PARAM_ISO_ADPT => format!("{:.0}", p * 100.0),
        PARAM_BOX_F0 => format!("{:.0}", decode_box_f0(p)),
        PARAM_PROTECT => format!("{:.1}", decode_protect_db(p)),
        PARAM_CEILING => format!("{:.2}", decode_ceiling_db(p)),
        _ => String::new(),
    }
}

pub fn format_param_ui_text(index: usize, val: f32) -> String {
    let p = clamp01(val);
    match index {
        PARAM_MODE => match decode_mode(p) {
            StageMode::AllInOne => "All-in-One".to_string(),
            StageMode::PreEq => "Pre-EQ".to_string(),
            StageMode::PostEq => "Post-EQ".to_string(),
        },
        PARAM_CUTOFF => format!("{:.0} Hz", decode_cutoff(p)),
        PARAM_BASS => format!("{:.0} %", decode_bass(p) * 100.0),
        PARAM_WARMTH | PARAM_ISO_ADPT => format!("{:.0} %", p * 100.0),
        PARAM_BOX_F0 => format!("{:.0} Hz", decode_box_f0(p)),
        PARAM_PROTECT => format!("{:.1} dBFS", decode_protect_db(p)),
        PARAM_CEILING => format!("{:.2} dBTP", decode_ceiling_db(p)),
        _ => String::new(),
    }
}

// ==============================================================================
// SCOPED FTZ/DAZ GUARD (x86_64 MXCSR FTZ|DAZ, aarch64 FPCR.FZ bit 24)
// ==============================================================================

pub struct MxcsrFtzDazGuard {
    #[cfg(target_arch = "x86_64")]
    saved_csr: u32,
    #[cfg(target_arch = "aarch64")]
    saved_fpcr: u64,
}

impl MxcsrFtzDazGuard {
    #[inline]
    pub fn enter() -> Self {
        #[cfg(target_arch = "x86_64")]
        unsafe {
            let mut prev: u32 = 0;
            core::arch::asm!("stmxcsr [{}]", in(reg) &mut prev, options(nostack, preserves_flags));
            // Bit 15 = FTZ (0x8000), Bit 6 = DAZ (0x0040)
            let next: u32 = prev | 0x8040;
            core::arch::asm!("ldmxcsr [{}]", in(reg) &next, options(nostack, preserves_flags));
            Self { saved_csr: prev }
        }
        #[cfg(target_arch = "aarch64")]
        unsafe {
            let prev: u64;
            core::arch::asm!("mrs {}, fpcr", out(reg) prev, options(nomem, nostack, preserves_flags));
            // Bit 24 = FZ (flush-to-zero)
            let next: u64 = prev | (1u64 << 24);
            core::arch::asm!("msr fpcr, {}", in(reg) next, options(nomem, nostack, preserves_flags));
            Self { saved_fpcr: prev }
        }
        #[cfg(not(any(target_arch = "x86_64", target_arch = "aarch64")))]
        {
            Self {}
        }
    }
}

impl Drop for MxcsrFtzDazGuard {
    #[inline]
    fn drop(&mut self) {
        #[cfg(target_arch = "x86_64")]
        unsafe {
            let saved = self.saved_csr;
            core::arch::asm!("ldmxcsr [{}]", in(reg) &saved, options(nostack, preserves_flags));
        }
        #[cfg(target_arch = "aarch64")]
        unsafe {
            let saved = self.saved_fpcr;
            core::arch::asm!("msr fpcr, {}", in(reg) saved, options(nomem, nostack, preserves_flags));
        }
    }
}

// ==============================================================================
// EXACT f64 FILTER PRIMITIVES (TDF-II BIQUADS, 1ST-ORDER ALLPASS, BILINEAR DESIGN)
// ==============================================================================

#[derive(Clone, Copy, Default)]
pub struct BiquadTdf2 {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    s1: f64,
    s2: f64,
}

impl BiquadTdf2 {
    #[inline]
    pub fn set_coefs(&mut self, b0: f64, b1: f64, b2: f64, a1: f64, a2: f64) {
        self.b0 = b0;
        self.b1 = b1;
        self.b2 = b2;
        self.a1 = a1;
        self.a2 = a2;
    }

    #[inline]
    pub fn reset(&mut self) {
        self.s1 = 0.0;
        self.s2 = 0.0;
    }

    #[inline]
    pub fn process(&mut self, x: f64) -> f64 {
        let y = self.b0 * x + self.s1;
        self.s1 = self.b1 * x - self.a1 * y + self.s2;
        self.s2 = self.b2 * x - self.a2 * y;
        y
    }

    pub fn design_butter2_lpf(&mut self, fc: f64, fs: f64) {
        let fc_c = fc.clamp(5.0, 0.48 * fs);
        let w0 = 2.0 * PI * fc_c / fs;
        let al = w0.sin() / SQRT_2;
        let cw = w0.cos();
        let a0 = 1.0 + al;
        self.set_coefs(
            (1.0 - cw) / (2.0 * a0),
            (1.0 - cw) / a0,
            (1.0 - cw) / (2.0 * a0),
            -2.0 * cw / a0,
            (1.0 - al) / a0,
        );
    }

    pub fn design_butter2_hpf(&mut self, fc: f64, fs: f64) {
        self.design_hpf_q(fc, 1.0 / SQRT_2, fs);
    }

    pub fn design_hpf_q(&mut self, f0: f64, q: f64, fs: f64) {
        let fc_c = f0.clamp(5.0, 0.48 * fs);
        let w0 = 2.0 * PI * fc_c / fs;
        let al = w0.sin() / (2.0 * q.max(0.1));
        let cw = w0.cos();
        let a0 = 1.0 + al;
        self.set_coefs(
            (1.0 + cw) / (2.0 * a0),
            -(1.0 + cw) / a0,
            (1.0 + cw) / (2.0 * a0),
            -2.0 * cw / a0,
            (1.0 - al) / a0,
        );
    }

    pub fn design_lpf_q(&mut self, f0: f64, q: f64, fs: f64) {
        let f_c = f0.clamp(10.0, 0.48 * fs);
        let w0 = 2.0 * PI * f_c / fs;
        let al = w0.sin() / (2.0 * q);
        let cw = w0.cos();
        let a0 = 1.0 + al;
        self.set_coefs(
            (1.0 - cw) / (2.0 * a0),
            (1.0 - cw) / a0,
            (1.0 - cw) / (2.0 * a0),
            -2.0 * cw / a0,
            (1.0 - al) / a0,
        );
    }

    pub fn design_hp1(&mut self, fc: f64, fs: f64) {
        let f_c = fc.clamp(5.0, 0.45 * fs);
        let t = (PI * f_c / fs).tan();
        let b0 = 1.0 / (1.0 + t);
        let a1 = (t - 1.0) / (1.0 + t);
        self.set_coefs(b0, -b0, 0.0, a1, 0.0);
    }

    pub fn design_lp1(&mut self, fc: f64, fs: f64) {
        let f_c = fc.clamp(5.0, 0.45 * fs);
        let t = (PI * f_c / fs).tan();
        let b0 = t / (1.0 + t);
        let a1 = (t - 1.0) / (1.0 + t);
        self.set_coefs(b0, b0, 0.0, a1, 0.0);
    }

    pub fn design_peaking(&mut self, f0: f64, q: f64, gain_db: f64, fs: f64) {
        let f_c = f0.clamp(10.0, 0.45 * fs);
        let a = 10.0_f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * f_c / fs;
        let al = w0.sin() / (2.0 * q.max(0.1));
        let cw = w0.cos();
        let a0 = 1.0 + al / a;
        self.set_coefs(
            (1.0 + al * a) / a0,
            -2.0 * cw / a0,
            (1.0 - al * a) / a0,
            -2.0 * cw / a0,
            (1.0 - al / a) / a0,
        );
    }

    pub fn design_low_shelf(&mut self, f0: f64, q: f64, gain_db: f64, fs: f64) {
        let f_c = f0.clamp(10.0, 0.45 * fs);
        let a = 10.0_f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * f_c / fs;
        let cw = w0.cos();
        let al = w0.sin() / (2.0 * q.max(0.1));
        let two_sq_a_al = 2.0 * hw_sqrt_nonneg(a) * al;
        let a0 = (a + 1.0) + (a - 1.0) * cw + two_sq_a_al;
        self.set_coefs(
            a * ((a + 1.0) - (a - 1.0) * cw + two_sq_a_al) / a0,
            2.0 * a * ((a - 1.0) - (a + 1.0) * cw) / a0,
            a * ((a + 1.0) - (a - 1.0) * cw - two_sq_a_al) / a0,
            -2.0 * ((a - 1.0) + (a + 1.0) * cw) / a0,
            ((a + 1.0) + (a - 1.0) * cw - two_sq_a_al) / a0,
        );
    }

    pub fn design_high_shelf(&mut self, f0: f64, q: f64, gain_db: f64, fs: f64) {
        let f_c = f0.clamp(10.0, 0.45 * fs);
        let a = 10.0_f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * f_c / fs;
        let cw = w0.cos();
        let al = w0.sin() / (2.0 * q.max(0.1));
        let two_sq_a_al = 2.0 * hw_sqrt_nonneg(a) * al;
        let a0 = (a + 1.0) - (a - 1.0) * cw + two_sq_a_al;
        self.set_coefs(
            a * ((a + 1.0) + (a - 1.0) * cw + two_sq_a_al) / a0,
            -2.0 * a * ((a - 1.0) + (a + 1.0) * cw) / a0,
            a * ((a + 1.0) + (a - 1.0) * cw - two_sq_a_al) / a0,
            2.0 * ((a - 1.0) - (a + 1.0) * cw) / a0,
            ((a + 1.0) - (a - 1.0) * cw - two_sq_a_al) / a0,
        );
    }
}

/// Stereo paired TDF-II biquad sharing identical coefficients (SSE2 on x86_64, NEON float64x2_t on aarch64).
#[derive(Clone, Copy, Default)]
pub struct BiquadTdf2Stereo {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    s1: [f64; 2],
    s2: [f64; 2],
}

impl BiquadTdf2Stereo {
    pub fn copy_coefs_from(&mut self, src: &BiquadTdf2) {
        self.b0 = src.b0;
        self.b1 = src.b1;
        self.b2 = src.b2;
        self.a1 = src.a1;
        self.a2 = src.a2;
    }
    pub fn design_hp1(&mut self, fc: f64, fs: f64) {
        let mut tmp = BiquadTdf2::default();
        tmp.design_hp1(fc, fs);
        self.copy_coefs_from(&tmp);
    }
    pub fn design_butter2_lpf(&mut self, fc: f64, fs: f64) {
        let mut tmp = BiquadTdf2::default();
        tmp.design_butter2_lpf(fc, fs);
        self.copy_coefs_from(&tmp);
    }
    pub fn design_butter2_hpf(&mut self, fc: f64, fs: f64) {
        let mut tmp = BiquadTdf2::default();
        tmp.design_butter2_hpf(fc, fs);
        self.copy_coefs_from(&tmp);
    }
    pub fn design_lpf_q(&mut self, f0: f64, q: f64, fs: f64) {
        let mut tmp = BiquadTdf2::default();
        tmp.design_lpf_q(f0, q, fs);
        self.copy_coefs_from(&tmp);
    }
    pub fn design_lp1(&mut self, fc: f64, fs: f64) {
        let mut tmp = BiquadTdf2::default();
        tmp.design_lp1(fc, fs);
        self.copy_coefs_from(&tmp);
    }
    pub fn design_peaking(&mut self, f0: f64, q: f64, gain_db: f64, fs: f64) {
        let mut tmp = BiquadTdf2::default();
        tmp.design_peaking(f0, q, gain_db, fs);
        self.copy_coefs_from(&tmp);
    }
    pub fn design_low_shelf(&mut self, f0: f64, q: f64, gain_db: f64, fs: f64) {
        let mut tmp = BiquadTdf2::default();
        tmp.design_low_shelf(f0, q, gain_db, fs);
        self.copy_coefs_from(&tmp);
    }
    pub fn design_high_shelf(&mut self, f0: f64, q: f64, gain_db: f64, fs: f64) {
        let mut tmp = BiquadTdf2::default();
        tmp.design_high_shelf(f0, q, gain_db, fs);
        self.copy_coefs_from(&tmp);
    }
    #[inline]
    pub fn reset(&mut self) {
        self.s1 = [0.0; 2];
        self.s2 = [0.0; 2];
    }
    #[inline(always)]
    pub fn process(&mut self, x: [f64; 2]) -> [f64; 2] {
        #[cfg(target_arch = "x86_64")]
        unsafe {
            use core::arch::x86_64::{_mm_add_pd, _mm_loadu_pd, _mm_mul_pd, _mm_set1_pd, _mm_storeu_pd, _mm_sub_pd};
            let vx = _mm_loadu_pd(x.as_ptr());
            let vs1 = _mm_loadu_pd(self.s1.as_ptr());
            let vs2 = _mm_loadu_pd(self.s2.as_ptr());
            let vy = _mm_add_pd(_mm_mul_pd(_mm_set1_pd(self.b0), vx), vs1);
            let ns1 = _mm_add_pd(
                _mm_sub_pd(_mm_mul_pd(_mm_set1_pd(self.b1), vx), _mm_mul_pd(_mm_set1_pd(self.a1), vy)),
                vs2,
            );
            let ns2 = _mm_sub_pd(_mm_mul_pd(_mm_set1_pd(self.b2), vx), _mm_mul_pd(_mm_set1_pd(self.a2), vy));
            _mm_storeu_pd(self.s1.as_mut_ptr(), ns1);
            _mm_storeu_pd(self.s2.as_mut_ptr(), ns2);
            let mut out = [0.0_f64; 2];
            _mm_storeu_pd(out.as_mut_ptr(), vy);
            out
        }
        #[cfg(target_arch = "aarch64")]
        unsafe {
            use core::arch::aarch64::{
                vaddq_f64, vdupq_n_f64, vld1q_f64, vmulq_f64, vst1q_f64, vsubq_f64,
            };
            let vx = vld1q_f64(x.as_ptr());
            let vs1 = vld1q_f64(self.s1.as_ptr());
            let vs2 = vld1q_f64(self.s2.as_ptr());
            let vy = vaddq_f64(vmulq_f64(vdupq_n_f64(self.b0), vx), vs1);
            let ns1 = vaddq_f64(
                vsubq_f64(vmulq_f64(vdupq_n_f64(self.b1), vx), vmulq_f64(vdupq_n_f64(self.a1), vy)),
                vs2,
            );
            let ns2 = vsubq_f64(vmulq_f64(vdupq_n_f64(self.b2), vx), vmulq_f64(vdupq_n_f64(self.a2), vy));
            vst1q_f64(self.s1.as_mut_ptr(), ns1);
            vst1q_f64(self.s2.as_mut_ptr(), ns2);
            let mut out = [0.0_f64; 2];
            vst1q_f64(out.as_mut_ptr(), vy);
            out
        }
        #[cfg(not(any(target_arch = "x86_64", target_arch = "aarch64")))]
        {
            let y0 = self.b0 * x[0] + self.s1[0];
            let y1 = self.b0 * x[1] + self.s1[1];
            self.s1[0] = self.b1 * x[0] - self.a1 * y0 + self.s2[0];
            self.s1[1] = self.b1 * x[1] - self.a1 * y1 + self.s2[1];
            self.s2[0] = self.b2 * x[0] - self.a2 * y0;
            self.s2[1] = self.b2 * x[1] - self.a2 * y1;
            [y0, y1]
        }
    }
}

#[derive(Clone, Copy, Default)]
struct Complex {
    re: f64,
    im: f64,
}

impl Complex {
    #[inline]
    fn new(re: f64, im: f64) -> Self {
        Self { re, im }
    }
    #[inline]
    fn add(self, o: Self) -> Self {
        Self::new(self.re + o.re, self.im + o.im)
    }
    #[inline]
    fn sub(self, o: Self) -> Self {
        Self::new(self.re - o.re, self.im - o.im)
    }
    #[inline]
    fn mul(self, o: Self) -> Self {
        Self::new(self.re * o.re - self.im * o.im, self.re * o.im + self.im * o.re)
    }
    #[inline]
    fn div(self, o: Self) -> Self {
        let d = (o.re * o.re + o.im * o.im).max(1e-30);
        Self::new((self.re * o.re + self.im * o.im) / d, (self.im * o.re - self.re * o.im) / d)
    }
    #[inline]
    fn abs(self) -> f64 {
        (self.re * self.re + self.im * self.im).sqrt()
    }
    #[inline]
    fn sqrt(self) -> Self {
        let r = self.abs();
        let re = ((r + self.re).max(0.0) * 0.5).sqrt();
        let im_abs = ((r - self.re).max(0.0) * 0.5).sqrt();
        let im = if self.im < 0.0 { -im_abs } else { im_abs };
        Self::new(re, im)
    }
}

/// Exact closed-form 4th-order Chebyshev Type-II lowpass (2 cascaded biquads, exact DC gain = 1.0).
/// Flat passband + steep stopband notches (e.g., 124 Hz & 300 Hz @ f_stop=115 Hz) with low group delay!
fn design_cheby2_4_lpf(stages: &mut [BiquadTdf2Stereo; 2], f_stop: f64, rs_db: f64, fs: f64) {
    let f_c = f_stop.clamp(15.0, 0.45 * fs);
    let ws = 2.0 * (PI * f_c / fs).tan();
    let eps_inv = (10.0_f64.powf(rs_db * 0.1) - 1.0).max(1e-12).sqrt();
    let mu = (eps_inv + (eps_inv * eps_inv + 1.0).sqrt()).ln() / 4.0;
    let sh = mu.sinh();
    let ch = mu.cosh();
    let two = Complex::new(2.0, 0.0);

    for m in 0..2 {
        let theta = PI * ((2 * m + 1) as f64) / 8.0;
        let sin_t = theta.sin();
        let cos_t = theta.cos();
        let p1_re = -sh * sin_t;
        let p1_im = ch * cos_t;
        let p1_sq = p1_re * p1_re + p1_im * p1_im;
        let sp = Complex::new(ws * p1_re / p1_sq, -ws * p1_im / p1_sq);

        let zp = two.add(sp).div(two.sub(sp));
        let a1 = -2.0 * zp.re;
        let a2 = zp.re * zp.re + zp.im * zp.im;

        let wz = ws / cos_t.max(1e-12);
        let wz2 = wz * wz;
        let zz_re = (4.0 - wz2) / (4.0 + wz2);
        let b1_raw = -2.0 * zz_re;

        let g = (1.0 + a1 + a2) / (2.0 + b1_raw).max(1e-12);
        let mut tmp = BiquadTdf2::default();
        tmp.set_coefs(g, g * b1_raw, g, a1, a2);
        stages[m].copy_coefs_from(&tmp);
    }
}

/// Exact closed-form 4th-order Chebyshev Type-II highpass (2 cascaded biquads, exact Nyquist gain = 1.0).
/// Symmetric dual of Band 1's Cheby2-4 LPF: gives -30 dB rejection of 55 Hz sub-bass out of Band 2 with zero extra CPU!
fn design_cheby2_4_hpf(stages: &mut [BiquadTdf2Stereo; 2], f_stop: f64, rs_db: f64, fs: f64) {
    let f_c = f_stop.clamp(15.0, 0.45 * fs);
    let ws = 2.0 * (PI * f_c / fs).tan();
    let eps_inv = (10.0_f64.powf(rs_db * 0.1) - 1.0).max(1e-12).sqrt();
    let mu = (eps_inv + (eps_inv * eps_inv + 1.0).sqrt()).ln() / 4.0;
    let sh = mu.sinh();
    let ch = mu.cosh();
    let two = Complex::new(2.0, 0.0);

    for m in 0..2 {
        let theta = PI * ((2 * m + 1) as f64) / 8.0;
        let sin_t = theta.sin();
        let cos_t = theta.cos();
        let sp = Complex::new(-ws * sh * sin_t, ws * ch * cos_t);

        let zp = two.add(sp).div(two.sub(sp));
        let a1 = -2.0 * zp.re;
        let a2 = zp.re * zp.re + zp.im * zp.im;

        let wz = ws * cos_t;
        let wz2 = wz * wz;
        let zz_re = (4.0 - wz2) / (4.0 + wz2);
        let b1_raw = -2.0 * zz_re;

        // Unity Nyquist (z = -1) gain normalization
        let g = (1.0 - a1 + a2) / (2.0 - b1_raw).max(1e-12);
        let mut tmp = BiquadTdf2::default();
        tmp.set_coefs(g, g * b1_raw, g, a1, a2);
        stages[m].copy_coefs_from(&tmp);
    }
}

/// Exact closed-form 6th-order Chebyshev Type-II lowpass (3 cascaded biquads, exact DC gain = 1.0).
/// Matches `scipy.signal.cheby2(6, rs_db, f_stop, btype="low", fs=fs, output="sos")` to < 1e-12 across 32..192 kHz.
fn design_cheby2_6_lpf(stages: &mut [BiquadTdf2Stereo; 3], f_stop: f64, rs_db: f64, fs: f64) {
    let f_c = f_stop.clamp(10.0, 0.45 * fs);
    let ws = 2.0 * (PI * f_c / fs).tan();
    let eps_inv = (10.0_f64.powf(rs_db * 0.1) - 1.0).max(1e-12).sqrt();
    let mu = (eps_inv + (eps_inv * eps_inv + 1.0).sqrt()).ln() / 6.0;
    let sh = mu.sinh();
    let ch = mu.cosh();
    let two = Complex::new(2.0, 0.0);

    for m in 0..3 {
        let theta = PI * ((2 * m + 1) as f64) / 12.0;
        let sin_t = theta.sin();
        let cos_t = theta.cos();
        // Analog Type-I pole -> reciprocal Type-II pole scaled by ws
        let p1_re = -sh * sin_t;
        let p1_im = ch * cos_t;
        let p1_sq = p1_re * p1_re + p1_im * p1_im;
        let sp = Complex::new(ws * p1_re / p1_sq, -ws * p1_im / p1_sq);

        // Bilinear digital pole z_p = (2 + sp) / (2 - sp)
        let zp = two.add(sp).div(two.sub(sp));
        let a1 = -2.0 * zp.re;
        let a2 = zp.re * zp.re + zp.im * zp.im;

        // Analog imaginary-axis zero j * wz -> bilinear unit-circle zero
        let wz = ws / cos_t.max(1e-12);
        let wz2 = wz * wz;
        let zz_re = (4.0 - wz2) / (4.0 + wz2);
        let b1_raw = -2.0 * zz_re;

        // Unit DC gain normalization per biquad section
        let g = (1.0 + a1 + a2) / (2.0 + b1_raw).max(1e-12);
        let mut tmp = BiquadTdf2::default();
        tmp.set_coefs(g, g * b1_raw, g, a1, a2);
        stages[m].copy_coefs_from(&tmp);
    }
}

/// Exact closed-form 4th-order Butterworth bandpass (matches scipy.signal.butter(2, [f_lo, f_hi], 'band') to ~1e-11).
#[allow(dead_code)]
fn design_bw4_bp(stages: &mut [BiquadTdf2; 2], f_lo: f64, f_hi: f64, fs: f64) {
    let fl = f_lo.clamp(5.0, 0.45 * fs);
    let fh = f_hi.clamp(fl + 5.0, 0.48 * fs);
    let w1 = 2.0 * (PI * fl / fs).tan();
    let w2 = 2.0 * (PI * fh / fs).tan();
    let bw = w2 - w1;
    let w0 = (w1 * w2).sqrt();

    let inv_s2 = 1.0 / SQRT_2;
    let c = Complex::new(-0.5 * bw * inv_s2, 0.5 * bw * inv_s2);
    let r = c.mul(c).sub(Complex::new(w0 * w0, 0.0)).sqrt();
    let poles_s = [c.add(r), c.sub(r)];

    let wc = 2.0 * (0.5 * w0).atan();
    let e_m1 = Complex::new(wc.cos(), -wc.sin());
    let e_m2 = e_m1.mul(e_m1);
    let two = Complex::new(2.0, 0.0);

    for (idx, &s) in poles_s.iter().enumerate() {
        let z = two.add(s).div(two.sub(s));
        let a1 = -2.0 * z.re;
        let a2 = z.re * z.re + z.im * z.im;
        let num = Complex::new(1.0, 0.0).sub(e_m2);
        let den = Complex::new(1.0, 0.0)
            .add(Complex::new(a1, 0.0).mul(e_m1))
            .add(Complex::new(a2, 0.0).mul(e_m2));
        let g = den.div(num).abs();
        stages[idx].set_coefs(g, 0.0, -g, a1, a2);
    }
}

#[derive(Clone, Copy, Default)]
struct Allpass1 {
    a: f64,
    x1: f64,
    y1: f64,
}

impl Allpass1 {
    #[inline]
    fn design(&mut self, fp: f64, fs: f64) {
        let f = fp.clamp(1.0, 0.48 * fs);
        let t = (PI * f / fs).tan();
        self.a = (1.0 - t) / (1.0 + t);
    }
    #[inline]
    fn reset(&mut self) {
        self.x1 = 0.0;
        self.y1 = 0.0;
    }
    #[inline]
    fn process(&mut self, x: f64) -> f64 {
        // H(z) = (-a + z^-1) / (1 - a z^-1)
        let y = -self.a * x + self.x1 + self.a * self.y1;
        self.x1 = x;
        self.y1 = y;
        y
    }
}

#[derive(Clone, Copy, Default)]
struct HilbertAp2 {
    a: [Allpass1; 2],
    b: [Allpass1; 2],
}

impl HilbertAp2 {
    fn design(&mut self, fp_a: [f64; 2], fp_b: [f64; 2], fs: f64) {
        for i in 0..2 {
            self.a[i].design(fp_a[i], fs);
            self.b[i].design(fp_b[i], fs);
        }
    }
    fn reset(&mut self) {
        for i in 0..2 {
            self.a[i].reset();
            self.b[i].reset();
        }
    }
    #[inline]
    fn process(&mut self, x: f64) -> (f64, f64) {
        let xr0 = self.a[0].process(x);
        let xr = self.a[1].process(xr0);
        let xi0 = self.b[0].process(x);
        let xi = self.b[1].process(xi0);
        (xr, xi)
    }
}

// ==============================================================================
// FIXED-SIZE RING DELAY LINES & O(1) LOOKAHEAD LIMITER PRIMITIVES
// ==============================================================================

#[derive(Clone)]
struct RingDelayStereo<const CAP: usize> {
    buf: [[f64; 2]; CAP],
    wp: usize,
    delay: usize,
}

impl<const CAP: usize> RingDelayStereo<CAP> {
    fn set_delay(&mut self, d: usize) {
        self.delay = d.min(CAP - 1);
    }
    fn reset(&mut self) {
        self.buf = [[0.0; 2]; CAP];
        self.wp = 0;
    }
    #[inline(always)]
    fn process(&mut self, x: [f64; 2]) -> [f64; 2] {
        let mask = CAP - 1;
        self.buf[self.wp] = x;
        let rp = self.wp.wrapping_sub(self.delay) & mask;
        self.wp = (self.wp + 1) & mask;
        self.buf[rp]
    }
}

/// Fixed-capacity O(1) monotonic sliding-minimum deque (CAP = 512, power of 2).
#[derive(Clone)]
struct O1MinDeque {
    idx: [u64; 512],
    val: [f64; 512],
    head: usize,
    tail: usize,
    len: usize,
    sample_counter: u64,
    window: u64,
}

impl O1MinDeque {
    fn set_window(&mut self, w: usize) {
        self.window = (w.clamp(1, 511)) as u64;
    }
    fn reset(&mut self) {
        self.head = 0;
        self.tail = 0;
        self.len = 0;
        self.sample_counter = 0;
    }
    #[inline]
    fn push_and_min(&mut self, v: f64) -> f64 {
        const MASK: usize = 511;
        let cur_idx = self.sample_counter;
        self.sample_counter = cur_idx.wrapping_add(1);

        while self.len > 0 {
            let back = self.tail.wrapping_sub(1) & MASK;
            if self.val[back] >= v {
                self.tail = back;
                self.len -= 1;
            } else {
                break;
            }
        }
        if self.len < 512 {
            self.idx[self.tail] = cur_idx;
            self.val[self.tail] = v;
            self.tail = (self.tail + 1) & MASK;
            self.len += 1;
        }
        while self.len > 0 {
            let oldest = self.idx[self.head];
            if cur_idx.wrapping_sub(oldest) >= self.window {
                self.head = (self.head + 1) & MASK;
                self.len -= 1;
            } else {
                break;
            }
        }
        if self.len > 0 {
            self.val[self.head]
        } else {
            v
        }
    }
}

/// Fixed-capacity O(1) running-sum boxcar smoother with periodic resync (zero float64 drift).
#[derive(Clone)]
struct O1Boxcar {
    buf: [f64; 512],
    pos: usize,
    len: usize,
    inv_len: f64,
    sum: f64,
    resync_cnt: u32,
}

impl O1Boxcar {
    fn set_len(&mut self, l: usize) {
        self.len = l.clamp(1, 512);
        self.inv_len = 1.0 / (self.len as f64);
        self.reset();
    }
    fn reset(&mut self) {
        let mut i = 0;
        while i < self.len {
            self.buf[i] = 1.0;
            i += 1;
        }
        self.pos = 0;
        self.sum = self.len as f64;
        self.resync_cnt = 0;
    }
    #[inline]
    fn process(&mut self, x: f64) -> f64 {
        let old = self.buf[self.pos];
        self.buf[self.pos] = x;
        self.sum += x - old;
        self.pos += 1;
        if self.pos >= self.len {
            self.pos = 0;
        }
        self.resync_cnt = self.resync_cnt.wrapping_add(1);
        if (self.resync_cnt & 4095) == 0 {
            let mut acc = 0.0;
            let mut i = 0;
            while i < self.len {
                acc += self.buf[i];
                i += 1;
            }
            self.sum = acc;
        }
        self.sum * self.inv_len
    }
}

#[derive(Clone)]
struct O1LookaheadGainComputer {
    a_rel: f64,
    g_rel: f64,
    idle_count: usize,
    total_window: usize,
    deque: O1MinDeque,
    box1: O1Boxcar,
    box2: O1Boxcar,
}

impl O1LookaheadGainComputer {
    fn configure(&mut self, w_hold: usize, w1: usize, w2: usize, rel_ms: f64, fs: f64) {
        self.a_rel = (-1.0 / (rel_ms * 1e-3 * fs)).exp();
        self.total_window = w_hold + w1 + w2 + 2;
        self.deque.set_window(w_hold);
        self.box1.set_len(w1);
        self.box2.set_len(w2);
        self.reset();
    }
    fn reset(&mut self) {
        self.g_rel = 1.0;
        self.idle_count = self.total_window;
        self.deque.reset();
        self.box1.reset();
        self.box2.reset();
    }
    #[inline(always)]
    fn process(&mut self, det: f64, ceil_lin: f64) -> f64 {
        if det <= ceil_lin && self.g_rel >= 0.999_999_999 {
            if self.idle_count >= self.total_window {
                return 1.0;
            }
            self.idle_count += 1;
            self.g_rel = 1.0;
            let g_hold = self.deque.push_and_min(1.0);
            let g1 = self.box1.process(g_hold);
            return self.box2.process(g1);
        }
        self.idle_count = 0;
        let g_req = if det > ceil_lin {
            (ceil_lin / det.max(1e-12)).min(1.0)
        } else {
            1.0
        };
        if g_req < self.g_rel {
            self.g_rel = g_req;
        } else {
            self.g_rel = self.a_rel * self.g_rel + (1.0 - self.a_rel) * g_req;
        }
        let g_hold = self.deque.push_and_min(self.g_rel);
        let g1 = self.box1.process(g_hold);
        self.box2.process(g1)
    }
}

// ==============================================================================
// EXACT 49-TAP 4x POLYPHASE KAISER (beta=6.0, fc=0.25*Nyq_4x) TRUE-PEAK DETECTOR
// ==============================================================================

const TP_PHASE0_TAP6: f64 = 1.00023198366998223e+00;

const TP_PHASE1: [f64; 12] = [
    -1.09521991691138355e-03,
    5.98324936932671889e-03,
    -1.83587827369455295e-02,
    4.47018755104218873e-02,
    -1.01453223893056485e-01,
    2.87564711901439951e-01,
    8.96254485124034717e-01,
    -1.59742395405170129e-01,
    6.72118204197632851e-02,
    -2.91794083573901006e-02,
    1.09214710095583336e-02,
    -2.88279535609913158e-03,
];

const TP_PHASE2: [f64; 12] = [
    -2.62125027909942314e-03,
    1.15755525532588652e-02,
    -3.29198434870126913e-02,
    7.76041491390218052e-02,
    -1.78440229728189431e-01,
    6.24759842298057699e-01,
    6.24759842298057699e-01,
    -1.78440229728189431e-01,
    7.76041491390218052e-02,
    -3.29198434870126913e-02,
    1.15755525532588652e-02,
    -2.62125027909942314e-03,
];

const TP_PHASE3: [f64; 12] = [
    -2.88279535609913158e-03,
    1.09214710095583336e-02,
    -2.91794083573901006e-02,
    6.72118204197632851e-02,
    -1.59742395405170129e-01,
    8.96254485124034717e-01,
    2.87564711901439951e-01,
    -1.01453223893056485e-01,
    4.47018755104218873e-02,
    -1.83587827369455295e-02,
    5.98324936932671889e-03,
    -1.09521991691138355e-03,
];

/// Doubled-ring stereo 4x polyphase Kaiser true-peak detector (zero index masking, symmetric phase 2, SSE2 stereo pairs).
#[derive(Clone, Copy)]
struct PolyphaseTp4xStereo {
    hist: [[f64; 2]; 32],
    wp: usize,
}

impl PolyphaseTp4xStereo {
    fn reset(&mut self) {
        self.hist = [[0.0; 2]; 32];
        self.wp = 0;
    }
    #[inline(always)]
    fn process_peak(&mut self, x: [f64; 2]) -> f64 {
        let cur = self.wp + 16;
        self.hist[self.wp] = x;
        self.hist[cur] = x;
        self.wp = (self.wp + 1) & 15;

        // Contiguous base index in [5..21], so base + 0..12 is statically in bounds of hist[32]
        let base = cur - 11;

        #[cfg(target_arch = "x86_64")]
        unsafe {
            use core::arch::x86_64::{
                _mm_add_pd, _mm_andnot_pd, _mm_loadu_pd, _mm_max_pd, _mm_mul_pd, _mm_set1_pd,
                _mm_setzero_pd, _mm_storeu_pd,
            };
            let ptr = self.hist.as_ptr().add(base);
            let sign_mask = _mm_set1_pd(-0.0_f64);

            // Phase 0: tap 6 -> s[5]
            let p0 = _mm_mul_pd(_mm_set1_pd(TP_PHASE0_TAP6), _mm_loadu_pd((*ptr.add(5)).as_ptr()));

            // Unrolled SSE2 stereo FIR for Phase 1, Phase 2 (6 symmetric pairs), Phase 3
            let mut p1 = _mm_setzero_pd();
            let mut p2 = _mm_setzero_pd();
            let mut p3 = _mm_setzero_pd();

            let mut h = 0;
            while h < 6 {
                let va = _mm_loadu_pd((*ptr.add(h)).as_ptr());
                let vb = _mm_loadu_pd((*ptr.add(11 - h)).as_ptr());

                p2 = _mm_add_pd(p2, _mm_mul_pd(_mm_set1_pd(TP_PHASE2[h]), _mm_add_pd(va, vb)));

                let c_lo = _mm_set1_pd(TP_PHASE3[h]);
                let c_hi = _mm_set1_pd(TP_PHASE1[h]);
                p1 = _mm_add_pd(p1, _mm_add_pd(_mm_mul_pd(c_lo, va), _mm_mul_pd(c_hi, vb)));
                p3 = _mm_add_pd(p3, _mm_add_pd(_mm_mul_pd(c_hi, va), _mm_mul_pd(c_lo, vb)));
                h += 1;
            }

            let a0 = _mm_andnot_pd(sign_mask, p0);
            let a1 = _mm_andnot_pd(sign_mask, p1);
            let a2 = _mm_andnot_pd(sign_mask, p2);
            let a3 = _mm_andnot_pd(sign_mask, p3);
            let vmax = _mm_max_pd(_mm_max_pd(a0, a1), _mm_max_pd(a2, a3));
            let mut out = [0.0_f64; 2];
            _mm_storeu_pd(out.as_mut_ptr(), vmax);
            out[0].max(out[1])
        }

        #[cfg(not(target_arch = "x86_64"))]
        {
            let s = &self.hist[base..base + 12];
            let p0_0 = (TP_PHASE0_TAP6 * s[5][0]).abs();
            let p0_1 = (TP_PHASE0_TAP6 * s[5][1]).abs();
            let mut p1 = [0.0_f64; 2];
            let mut p2 = [0.0_f64; 2];
            let mut p3 = [0.0_f64; 2];
            let mut h = 0;
            while h < 6 {
                let sa = s[h];
                let sb = s[11 - h];
                let c2 = TP_PHASE2[h];
                p2[0] += c2 * (sa[0] + sb[0]);
                p2[1] += c2 * (sa[1] + sb[1]);
                let clo = TP_PHASE3[h];
                let chi = TP_PHASE1[h];
                p1[0] += clo * sa[0] + chi * sb[0];
                p1[1] += clo * sa[1] + chi * sb[1];
                p3[0] += chi * sa[0] + clo * sb[0];
                p3[1] += chi * sa[1] + clo * sb[1];
                h += 1;
            }
            let ml = p0_0.max(p1[0].abs()).max(p2[0].abs()).max(p3[0].abs());
            let mr = p0_1.max(p1[1].abs()).max(p2[1].abs()).max(p3[1].abs());
            ml.max(mr)
        }
    }
}

// ==============================================================================
// DAMPED ANALYTIC-PHASOR CONSTANTS
// ==============================================================================

const HILB1_FPA: [f64; 2] = [10.24, 97.86];
const HILB1_FPB: [f64; 2] = [37.99, 362.94];
const HILB2_FPA: [f64; 2] = [18.789, 163.900];
const HILB2_FPB: [f64; 2] = [67.115, 585.199];

const E_MIN: f64 = 1.9952623149688795e-3; // 10^(-54/20)
const E_MIN_SQ: f64 = E_MIN * E_MIN;
const R_REF: f64 = 0.251188643150958; // 10^(-12/20)
const C_SQ: f64 = 1.5; // c^2 = 1 + beta^2, beta^2 = 0.5
const C_CU: f64 = 1.8371173070873836; // 1.5^(3/2)
const C_Q4: f64 = 2.25; // 1.5^2
const C_Q5: f64 = 2.7556759606310754; // 1.5^(5/2)

// ==============================================================================
// v1.3.0 DISTILLED CAUSAL ENVELOPE, ONE-POLE & TROUGH-REBOUND BEATING PRIMITIVES
// ==============================================================================

#[derive(Clone, Copy, Default)]
struct EnvAr1 {
    a_atk: f64,
    a_rel: f64,
    cur: f64,
}

impl EnvAr1 {
    fn configure(&mut self, atk_ms: f64, rel_ms: f64, fs: f64) {
        self.a_atk = (-1.0 / (atk_ms * 1e-3 * fs)).exp();
        self.a_rel = (-1.0 / (rel_ms * 1e-3 * fs)).exp();
    }
    #[inline]
    fn reset(&mut self) {
        self.cur = 0.0;
    }
    #[inline(always)]
    fn process(&mut self, v: f64) -> f64 {
        let a = if v > self.cur { self.a_atk } else { self.a_rel };
        self.cur = a * self.cur + (1.0 - a) * v;
        self.cur
    }
}

#[derive(Clone, Copy, Default)]
struct OnePole1 {
    a: f64,
    cur: f64,
}

impl OnePole1 {
    fn configure(&mut self, tau_ms: f64, fs: f64) {
        self.a = (-1.0 / (tau_ms * 1e-3 * fs)).exp();
    }
    #[inline]
    fn reset(&mut self) {
        self.cur = 0.0;
    }
    #[inline(always)]
    fn process(&mut self, v: f64) -> f64 {
        self.cur = self.a * self.cur + (1.0 - self.a) * v;
        self.cur
    }
}

/// Zero-latency causal trough-rebound analytic envelope beating detector (polyphonic chord IMD guard).
#[derive(Clone, Copy, Default)]
struct TroughReboundBeat {
    a_rf: f64,
    a_pr: f64,
    a_sm: f64,
    fs: f64,
    r_f: f64,
    r_pk: f64,
    r_prev: f64,
    b_sm: f64,
}

impl TroughReboundBeat {
    fn configure(&mut self, fs: f64) {
        self.fs = fs;
        self.a_rf = (-1.0 / (0.0018 * fs)).exp();
        self.a_pr = (-1.0 / (0.080 * fs)).exp();
        self.a_sm = (-1.0 / (0.040 * fs)).exp();
        self.reset();
    }
    #[inline]
    fn reset(&mut self) {
        self.r_f = 0.0;
        self.r_pk = 1e-5;
        self.r_prev = 0.0;
        self.b_sm = 0.0;
    }
    #[inline(always)]
    fn process(&mut self, r: f64) -> f64 {
        self.r_f = self.a_rf * self.r_f + (1.0 - self.a_rf) * r;
        let rv = self.r_f;
        if rv > self.r_pk {
            self.r_pk = rv;
        } else {
            self.r_pk = self.a_pr * self.r_pk + (1.0 - self.a_pr) * rv;
        }
        let dr = rv - self.r_prev;
        self.r_prev = rv;
        let reb = if dr > 0.0 && self.r_pk > 2e-3 {
            let depth = ((self.r_pk - rv) / self.r_pk).max(0.0);
            (dr * self.fs) * depth / (self.r_pk + 2e-3)
        } else {
            0.0
        };
        self.b_sm = self.a_sm * self.b_sm + (1.0 - self.a_sm) * reb;
        self.b_sm
    }
}

// ==============================================================================
// MAIN LAPTOPVBASS v2.0.0 (NEXTGEN-4) CAUSAL DSP ENGINE
// ==============================================================================

const V13_THETA_ABS: f64 = 0.014;
const V13_K_FRM: f64 = 0.18;
const V13_K_MID: f64 = 0.14;
const V13_PNO_THRESH: f64 = 2.60;
const V13_PNO_SLOPE: f64 = 0.95;
const V20_SAM_X_LIN: f64 = 0.50;
const V20_DRY_TIGHT_MAX: f64 = 0.82;
const V20_SAM_BOOST_SCALE: f64 = 0.35; // Gentle auxiliary physical fill (max +3.8 dB); VBS always >= 70% primary!
const V20_SAM_G_MAX_CAP: f64 = 1.55;
const V20_VBS_HANDOFF_FLOOR: f64 = 0.88; // Upper-bass VBS stays >= 88% even at whisper volume; deep sub stays 100%!
const V13_B2_CAP_HZ: f64 = 116.0;
const V13_B2_GAIN: f64 = 1.00;
const V13_KICK_GAIN: f64 = 1.52;
const V13_NASAL_DUCK: f64 = 1.15;
const V24_VOX_H45_FLOOR: f64 = 0.65; // Vocal-aware H4/H5-only trim (H2/H3 strictly 1.000!)
const V20_POST_LPF_MUL: f64 = 2.70; // Track 2 O_EcoBalanced (was 2.60)
const V13_WET_SCALE: f64 = 1.64;
const V22_WET_REL_CAP: f64 = 2.05; // Re-centered for v0.2.4-alpha wide Stage 3 (exact 1.000 steady zero-loss!)
const C_Q6: f64 = 3.375; // 1.5^3 for O4 gated H6

/// Fast, branchless, zero-libm `2^y` for `y in [0.0, 2.5]` (accurate to < 1e-6).
#[inline(always)]
fn fast_exp2_small_nonneg(y: f64) -> f64 {
    let yc = y.clamp(0.0, 2.5);
    let k = yc as i32; // 0, 1, or 2
    let f = yc - (k as f64); // [0, 1)
    let z = f * LN_2; // [0, 0.6932)
    let p = 1.0
        + z * (1.0
            + z * (0.5
                + z * (1.0 / 6.0
                    + z * (1.0 / 24.0
                        + z * (1.0 / 120.0 + z * (1.0 / 720.0 + z * (1.0 / 5040.0)))))));
    // Exact IEEE-754 power-of-two scale (0 -> 1.0, 1 -> 2.0, 2 -> 4.0)
    f64::from_bits(((k + 1023) as u64) << 52) * p
}

// Track 2 O_EcoBalanced constants (zero added latency, +0.00 ms)
const O1_ALPHA0: f64 = 0.58;
const O1_H2_FLR: f64 = 0.35;
const O1_GMAX4: f64 = 1.65;
const O1_GMAX5: f64 = 2.00;
const O1_F_START: f64 = 112.0;
const O1_F_FULL: f64 = 180.0;
const O1_F_REF: f64 = 58.0;
const O4_W6: f64 = 0.22;
const O5C_DEF_THR: f64 = 0.36;
const O5C_DEF_SLOPE: f64 = 0.55;
const O5C_DEF_FLOOR: f64 = 0.58;
const O6B_BEAT_THR: f64 = 8.0;
const O6B_BEAT_SCALE: f64 = 11.0;
const O6B_BEAT_F2: f64 = 0.86;
const O6B_BEAT_F3: f64 = 0.56;
const O6B_BEAT_F45: f64 = 0.38;

// N3 excursion-driven dynamic spectral centroid tilt (silent below x_thr=0.55)
const N3_TILT_MAX_DB: f64 = 9.0;
const N3_X_THR: f64 = 0.55;
const N3_F0_REF: f64 = 60.0;
const N3_LOG2_K_OVER_2: [f64; 4] = [
    0.0,
    0.5849625007211562, // log2(3/2)
    1.0,                // log2(4/2)
    1.3219280948873624, // log2(5/2)
];

// O2 RobOpt joint-phase unit-circle anchor LUT (fc = 85, 110, 150, 180 Hz; clamped outside [85, 180])
// Exact minimax anchors from Track 2 O_EcoBalanced (zero Nelder-Mead in RT/config path).
const O2_ANCHOR_FC: [f64; 4] = [85.0, 110.0, 150.0, 180.0];
const O2_ANCHOR_PHI3: [f64; 4] = [-0.527278, 1.509602, 2.734263, -3.113157];
const O2_ANCHOR_PHI4: [f64; 4] = [1.400715, -0.716360, -2.543981, -0.625085];
const O2_ANCHOR_PHI5: [f64; 4] = [3.046587, -2.318908, 2.000038, -1.496951];

#[inline]
fn speaker_q_ts(fc: f64) -> f64 {
    (0.75 + 0.10 * (fc - 85.0) / 95.0).clamp(0.75, 0.85)
}

#[inline]
fn eta_rad_box(f: f64, box_f0: f64, q_ts: f64) -> f64 {
    let r = f / box_f0.max(1.0);
    let r2 = r * r;
    let d1 = 1.0 - r2;
    let d2 = r / q_ts.max(0.1);
    r2 / hw_sqrt_nonneg(d1 * d1 + d2 * d2).max(1e-12)
}

/// O1: b1-only closed-box radiation-optimal harmonic gain multipliers normalized in linear SPL power.
fn compute_o1_radopt_gains(fc: f64, box_f0: f64, q_ts: f64) -> [f64; 4] {
    let s_c = ((fc - O1_F_START) / (O1_F_FULL - O1_F_START)).clamp(0.0, 1.0);
    let alpha_rad = O1_ALPHA0 * s_c;
    if alpha_rad <= 1e-6 {
        return [1.0, 1.0, 1.0, 1.0];
    }
    let ec = eta_rad_box(fc, box_f0, q_ts).max(1e-6);
    let g2_min = 1.0 + (O1_H2_FLR - 1.0) * ((fc - 95.0) / 85.0).clamp(0.0, 1.0);
    let mins = [g2_min, 0.72, 0.85, 0.85];
    let maxs = [1.05, 1.40, O1_GMAX4, O1_GMAX5];
    let mut eta_k = [0.0_f64; 4];
    let mut g_raw = [1.0_f64; 4];
    for i in 0..4 {
        let fk = ((i + 2) as f64) * O1_F_REF;
        let ek = eta_rad_box(fk, box_f0, q_ts);
        eta_k[i] = ek;
        let mut gk = (ek / ec).max(1e-12).powf(alpha_rad).clamp(mins[i], maxs[i]);
        if fk > 320.0 {
            let d = (fk - 320.0) / 140.0;
            gk *= 1.0 / (1.0 + d * d);
        }
        g_raw[i] = gk;
    }
    let w_nom = [
        0.82 * 0.88 * C_SQ,
        0.98 * 0.65 * C_CU,
        1.05 * 0.36 * C_Q4,
        1.05 * 0.34 * C_Q5 * ((fc - 100.0) / 60.0).clamp(0.15, 1.0),
    ];
    let mut p0 = 0.0_f64;
    let mut p1 = 0.0_f64;
    for i in 0..4 {
        let a0 = w_nom[i] * eta_k[i];
        let a1 = a0 * g_raw[i];
        p0 += a0 * a0;
        p1 += a1 * a1;
    }
    let c_norm = hw_sqrt_nonneg(p0 / p1.max(1e-18));
    [
        g_raw[0] * c_norm,
        g_raw[1] * c_norm,
        g_raw[2] * c_norm,
        g_raw[3] * c_norm,
    ]
}

/// Unit-circle shortest-arc interpolation between O2 anchor angles (zero +-pi wrapping cliff).
#[inline]
fn interp_angle_unit_circle(fc: f64, vals: &[f64; 4]) -> (f64, f64) {
    if fc <= O2_ANCHOR_FC[0] {
        return (vals[0].cos(), vals[0].sin());
    }
    if fc >= O2_ANCHOR_FC[3] {
        return (vals[3].cos(), vals[3].sin());
    }
    for i in 0..3 {
        let f_lo = O2_ANCHOR_FC[i];
        let f_hi = O2_ANCHOR_FC[i + 1];
        if fc >= f_lo && fc <= f_hi {
            let t = (fc - f_lo) / (f_hi - f_lo);
            let cx = (1.0 - t) * vals[i].cos() + t * vals[i + 1].cos();
            let sy = (1.0 - t) * vals[i].sin() + t * vals[i + 1].sin();
            let mag = hw_sqrt_nonneg((cx * cx + sy * sy).max(1e-24));
            return (cx / mag, sy / mag);
        }
    }
    (vals[3].cos(), vals[3].sin())
}

/// Fast, branchless, zero-libm exp(u) for micro-dynamics u in [-0.35, +0.30] (error < 4e-4 = 0.003 dB).
#[inline(always)]
fn fast_exp_small(u: f64) -> f64 {
    1.0 + u * (1.0 + u * (0.5 + u * (1.0 / 6.0 + u * (1.0 / 24.0))))
}

const E_GATE_B1: f64 = 3.981071705534973e-3; // 10^(-48/20)
const E_GATE_B1_SQ: f64 = E_GATE_B1 * E_GATE_B1;
const E_GATE_B2: f64 = 0.01; // 10^(-40/20) = -40 dBFS
const E_GATE_B2_SQ: f64 = E_GATE_B2 * E_GATE_B2; // 10^(-40/10) = 1e-4
const E_GATE_K_SQ: f64 = E_GATE_B1_SQ; // -48 dBFS kick-onset gate (keeps CoalLag <= 16 ms & Rhodes clean)

pub struct DspEngine {
    fs: f64,
    mode: StageMode,
    bypass: bool,

    // Target parameters (updated from atomics before processing)
    target_fc: f64,
    target_bass: f64,
    target_iso: f64,
    target_box_f0: f64,
    // Pre-converted linear harmonic & protection targets (zero per-sample powf/exp2 in audio loop!)
    target_w2: f64,
    target_w4: f64,
    target_w5: f64,
    target_inv_u_xmax: f64,
    target_ceil_exc: f64,
    target_th_lin: f64,
    target_ceil_tp: f64,

    // Smoothed parameter states (20 ms 1-pole)
    smooth_a_sample: f64,
    smooth_a_subblock: f64,
    fc_cur: f64,
    bass_cur: f64,
    iso_cur: f64,
    box_f0_cur: f64,
    w2_cur: f64,
    w4_cur: f64,
    w5_cur: f64,
    inv_u_xmax_cur: f64,
    ceil_exc_cur: f64,
    th_lin_cur: f64,
    ceil_tp_cur: f64,
    params_smoothing: bool,
    subblock_rem: usize,

    // Envelope time constants (shared by phasor & thermal)
    a_atk_fast: f64,
    a_rel_fast: f64,
    a_atk_slow: f64,
    a_rel_slow: f64,
    a_rel_b2_slow: f64,
    a_rel_kick_fast: f64,
    a_thermal: f64,

    // Stage 0 (Parallel Sidechain, 0 ms audio-path latency):
    //   Deep-Sub Brickwall Anchor [28..78 Hz] (BW2_HP(28) + 6th-order Cheby2(36 dB @ 80 Hz)) paired [xm, xs]
    sc_deep_hp: BiquadTdf2Stereo,
    sc_deep_cheby: [BiquadTdf2Stereo; 3],
    //   Vocal/Formant Guard [320..3200 Hz], Nasal Monitor [300..560 Hz] & Causal Residual-Deficit Band [fc..2.35*fc]
    sc_frm_hp: BiquadTdf2,
    sc_frm_lp: BiquadTdf2,
    sc_nas_hp: BiquadTdf2,
    sc_nas_lp: BiquadTdf2,
    sc_nat_hp: BiquadTdf2,
    sc_nat_lp: BiquadTdf2,
    //   Sidechain envelopes
    env_deep_m: EnvAr1,
    env_deep_s: EnvAr1,
    env_frm: EnvAr1,
    env_nas: EnvAr1,
    env_nat_harm: EnvAr1,
    env_dry_alpha: EnvAr1,
    env_dk_fast: EnvAr1,
    env_dk_slow: EnvAr1,

    // Stage 1: Causal SAM Excursion-Aware True-Fundamental Extension + 7.50 ms Attack-Coalescence Delay
    //   Single shared BW2_HP(f_open) feeding ONE complementary LR4(fc) crossover (100% phase-coherent!)
    sam_hx_est: BiquadTdf2Stereo,
    env_sam_xbar: EnvAr1,
    env_sam_eta: EnvAr1,
    dry_open_hp: BiquadTdf2Stereo,
    dry_split_lp: [BiquadTdf2Stereo; 2],
    dry_split_hp: [BiquadTdf2Stereo; 2],
    dry_delay: RingDelayStereo<2048>,
    d_dry_smp: usize,

    // Stage 2: Clean + Q弹 Dual-Subband + Full-Range Kick Exciter with Optimal Per-Class QuadPhase H2..H5
    //   Band 1: True Sub [26 .. f_b1] paired [xm, xs] (HP1 + 4th-order Cheby-II -> -30 dB @ >=104..148 Hz)
    b1_hp1: BiquadTdf2Stereo,
    b1_cheby: [BiquadTdf2Stereo; 2],
    b1_em: OnePole1,
    b1_es: OnePole1,
    b1_hilb: HilbertAp2,
    b1_e2: f64,
    b1_eslow: f64,
    b1_genv_cached: f64,
    b1_iso_raw_cached: f64,
    b1_ctrl_rem: u8,
    //   Clean+Q弹 Band-1 primitives: polyphonic beat IMD guard, differential harmonic decay (H2..H5), micro-silence
    b1_beat: TroughReboundBeat,
    b1_env_atk_f: EnvAr1,
    b1_env_atk_s: EnvAr1,
    b1_env_h2: EnvAr1,
    b1_env_h3: EnvAr1,
    b1_env_h4: EnvAr1,
    b1_env_h5: EnvAr1,
    b1_micro_f: EnvAr1,
    b1_micro_s: EnvAr1,
    b1_micro_pk: EnvAr1,
    b1_micro_sm: OnePole1,
    b1_env_vox_h45: EnvAr1,
    //   Precomputed smooth unit-circle O2 RobOpt rotation scalars (0 trig in audio loop!)
    qp_c3: f64,
    qp_s3: f64,
    qp_c4: f64,
    qp_s4: f64,
    qp_c5: f64,
    qp_s5: f64,
    //   Track 2 O1 RadOpt b1-only multipliers, O4 H6 sub-55 Hz detector, & N3 dynamic centroid tilt
    o1_rg: [f64; 4],
    h6_lp: BiquadTdf2,
    env_ultra: EnvAr1,
    n3_tilt_cur: f64,
    n3_max_step: f64,
    n3_h_spl_w0: [f64; 4],
    n3_s0: f64,
    n3_g: [f64; 4],

    //   Band 2: Upper Bass [58..min(fc, 116) Hz] paired [xm, xs] (Cheby2-4 HP + LR4 LP + matched lush body)
    b2_hp: [BiquadTdf2Stereo; 2],
    b2_lp: [BiquadTdf2Stereo; 2],
    b2_em: OnePole1,
    b2_es: OnePole1,
    b2_hilb: HilbertAp2,
    b2_e2: f64,
    b2_eslow: f64,
    b2_beat: TroughReboundBeat,
    b2_env_atk_f: EnvAr1,
    b2_env_atk_s: EnvAr1,
    b2_env_h2: EnvAr1,
    b2_env_h3: EnvAr1,
    b2_micro_f: EnvAr1,
    b2_micro_s: EnvAr1,
    b2_micro_pk: EnvAr1,
    b2_micro_sm: OnePole1,
    b2_mix: f64,
    b2_active: bool,

    //   Branch 3: Percussive Kick-Transient Exciter [55 .. min(fc, 148) Hz] (0 ms artificial lag!)
    kick_hp2: BiquadTdf2,
    kick_lp: [BiquadTdf2; 2],
    kick_hilb: HilbertAp2,
    kick_e2: f64,
    kick_active: bool,

    // Stage 3: Unified O3a BW3_HP (max(0.85*fc, 72 Hz)) + O4/SLS BW2 Anti-Nasal LPF (2.70*fc, 330..420->620 Hz)
    //   + +3.0 dB Pitch-Dominance Anchor (150..275->440 Hz)
    //   + Zero-Loss Relative Wet Crest Guard (2.05x: exact 1.000 on steady bass, smoothly tames multi-branch spikes)
    post_hpf_hp1: BiquadTdf2,
    post_hpf_bq: BiquadTdf2,
    post_lpf: BiquadTdf2,
    post_dom_pk: BiquadTdf2,
    wet_iso_cached: f64,
    wet_crest_in_env: EnvAr1,
    wet_crest_pk_env: EnvAr1,
    wet_crest_gr_env: EnvAr1,

    // Optional Smartphone SLS Asymmetric Earpiece LF Guard (right before stereo-linked Stage 4A)
    asym_mode: u8,
    asym_hpf_hz: f64,
    asym_hpf: BiquadTdf2,
    vbs_enabled: bool,
    min_g_exc_block: f64,
    min_g_th_block: f64,

    // Stage 4A: 10 Hz PostEq DC Blocker + LF-Only Fullband Hybrid Excursion Limiter (L_exc = 2*round(0.001*fs) <= 512)
    post_dc_hp: BiquadTdf2Stereo,
    prot_lp: [BiquadTdf2Stereo; 2],
    prot_hp: [BiquadTdf2Stereo; 2],
    hx_est: BiquadTdf2Stereo,
    hx1_est: BiquadTdf2Stereo,
    exc_lf_delay: RingDelayStereo<512>,
    exc_hf_delay: RingDelayStereo<512>,
    exc_gain_comp: O1LookaheadGainComputer,
    l_exc_smp: usize,

    // Stage 4B: Slow RMS Thermal Limiter
    thermal_pwr: f64,

    // Stage 4C: 4x Polyphase True-Peak Brickwall Limiter (d_tp = 5 + W_tot <= 512)
    tp_det: PolyphaseTp4xStereo,
    tp_delay: RingDelayStereo<512>,
    tp_gain_comp: O1LookaheadGainComputer,
    d_tp_smp: usize,
}

impl DspEngine {
    /// Heap-allocate and initialize DspEngine in-place (< 1 KB stack usage, safe for audiodg.exe threads).
    pub fn new_boxed(sample_rate: f64) -> Box<Self> {
        let layout = std::alloc::Layout::new::<Self>();
        let ptr = unsafe { std::alloc::alloc_zeroed(layout) as *mut Self };
        if ptr.is_null() {
            std::alloc::handle_alloc_error(layout);
        }
        let mut eng = unsafe { Box::from_raw(ptr) };
        eng.init_defaults(sample_rate);
        eng
    }

    pub fn new(sample_rate: f64) -> Self {
        *Self::new_boxed(sample_rate)
    }

    fn compute_linear_targets(&mut self, warmth: f64, protect_db: f64, ceiling_db: f64) {
        let aw = 2.0 * warmth - 1.0;
        self.target_w2 = 0.88 * (-0.25 * aw).exp2();
        self.target_w4 = 0.36 * (0.42 * aw).exp2();
        self.target_w5 = 0.34 * (0.45 * aw).exp2();

        let u_xmax = 10.0_f64.powf(protect_db * 0.05).max(1e-6);
        self.target_inv_u_xmax = 1.0 / u_xmax;

        // Minimal SLS Patch 5: smooth linear exc_lead_db ramp 0.0 -> 1.0 dB across fc in [122.0, 128.0] Hz
        // (<= 122 Hz strictly 0.0 dB, >= 128 Hz full 1.0 dB, zero step click when dragging slider!)
        let exc_lead_db = ((self.target_fc - 122.0) / 6.0).clamp(0.0, 1.0);
        let exc_margin = 0.50 + 0.25 * (-7.0 - protect_db).clamp(0.0, 1.0) + exc_lead_db;
        self.target_ceil_exc = 10.0_f64.powf((protect_db - exc_margin) * 0.05);
        // Minimal SLS Patch 3: th_db lower bound unlocked to -19.5 dBFS (protect_db >= -13.5 dBFS bit-identical!)
        let th_db = (protect_db - 1.5).clamp(-19.5, -5.5);
        self.target_th_lin = 10.0_f64.powf(th_db * 0.05);
        // Tightened -0.50 dB detector margin prevents inter-sample 8xTP overshoot even under -4 dBFS loud mixes!
        self.target_ceil_tp = 10.0_f64.powf((ceiling_db - 0.50) * 0.05);
    }

    fn init_defaults(&mut self, sample_rate: f64) {
        let p = default_params_norm();
        self.fs = 48000.0;
        self.mode = decode_mode(p[PARAM_MODE]);
        self.bypass = false;
        self.vbs_enabled = true;
        self.asym_mode = 0;
        self.asym_hpf_hz = 195.0;
        self.min_g_exc_block = 1.0;
        self.min_g_th_block = 1.0;

        self.target_fc = decode_cutoff(p[PARAM_CUTOFF]);
        self.target_bass = decode_bass(p[PARAM_BASS]);
        self.target_iso = clamp01(p[PARAM_ISO_ADPT]) as f64;
        self.target_box_f0 = decode_box_f0(p[PARAM_BOX_F0]);
        self.compute_linear_targets(
            clamp01(p[PARAM_WARMTH]) as f64,
            decode_protect_db(p[PARAM_PROTECT]),
            decode_ceiling_db(p[PARAM_CEILING]),
        );

        self.fc_cur = self.target_fc;
        self.bass_cur = self.target_bass;
        self.iso_cur = self.target_iso;
        self.box_f0_cur = self.target_box_f0;
        self.w2_cur = self.target_w2;
        self.w4_cur = self.target_w4;
        self.w5_cur = self.target_w5;
        self.inv_u_xmax_cur = self.target_inv_u_xmax;
        self.ceil_exc_cur = self.target_ceil_exc;
        self.th_lin_cur = self.target_th_lin;
        self.ceil_tp_cur = self.target_ceil_tp;

        self.set_sample_rate(sample_rate);
    }

    pub fn set_sample_rate(&mut self, sample_rate: f64) {
        let fs = if sample_rate.is_finite() {
            sample_rate.clamp(32000.0, 192000.0)
        } else {
            48000.0
        };
        self.fs = fs;

        // 20 ms parameter smoothing
        self.smooth_a_sample = (-1.0 / (0.020 * fs)).exp();
        self.smooth_a_subblock = (-32.0 / (0.020 * fs)).exp();

        // Envelope time constants (0.3 ms ultra-fast C-inf smooth attack eliminates D4 beta^2=0.5 overshoot with zero kink IMD!)
        self.a_atk_fast = (-1.0 / (0.0003 * fs)).exp();
        self.a_rel_fast = (-1.0 / (0.060 * fs)).exp();
        self.a_atk_slow = (-1.0 / (0.015 * fs)).exp();
        self.a_rel_slow = (-1.0 / (0.150 * fs)).exp();
        self.a_rel_b2_slow = (-1.0 / (0.120 * fs)).exp();
        self.a_rel_kick_fast = (-1.0 / (0.045 * fs)).exp();
        self.a_thermal = 1.0 - (-1.0 / (2.0 * fs)).exp();

        // Stage 0 Sidechain filters & envelopes
        self.sc_deep_hp.design_butter2_hpf(28.0, fs);
        design_cheby2_6_lpf(&mut self.sc_deep_cheby, 80.0, 36.0, fs);
        self.sc_frm_hp.design_butter2_hpf(320.0, fs);
        self.sc_frm_lp.design_butter2_lpf(3200.0, fs);
        self.sc_nas_hp.design_butter2_hpf(300.0, fs);
        self.sc_nas_lp.design_butter2_lpf(560.0, fs);

        // Stage 0 & Stage 1 envelopes:
        //   - LOCKED 4.0 ms deep-sub attack (protects Ballad/Podcast <= -88.5/-157 dBFS!), 120 ms release balances bounce & sustain!
        //   - Fast anti-fatigue kick detector (0.8/28 vs 12/40 ms) tightens kick snap & cures 140 BPM double-kick collapse!
        self.env_deep_m.configure(4.0, 120.0, fs);
        self.env_deep_s.configure(4.0, 120.0, fs);
        self.env_frm.configure(5.0, 85.0, fs);
        self.env_nas.configure(6.0, 85.0, fs);
        self.env_nat_harm.configure(15.0, 120.0, fs);
        self.env_dry_alpha.configure(4.0, 130.0, fs);
        self.env_sam_xbar.configure(2.0, 90.0, fs);
        self.env_sam_eta.configure(4.0, 120.0, fs);
        self.env_dk_fast.configure(0.8, 28.0, fs);
        self.env_dk_slow.configure(12.0, 40.0, fs);
        self.h6_lp.design_butter2_lpf(55.0, fs);
        self.env_ultra.configure(6.0, 120.0, fs);
        self.n3_max_step = 12.0 / (0.10 * fs);

        // Exact fs-scaled delays:
        //   - 7.00 ms dry alignment keeps strict 22-pt worst-case latency <= 29.75 ms (incl. 10 ms WASAPI) across all 80..220 Hz!
        self.d_dry_smp = ((0.0070 * fs).round() as usize).min(2047);
        self.dry_delay.set_delay(self.d_dry_smp);

        // Stage 2 fixed-rate filters & detectors (v0.2.4-alpha V24_Champ_C_p4: 60/20/11/7 ms differential decay)
        self.b1_hp1.design_hp1(26.0, fs);
        self.b1_em.configure(20.0, fs);
        self.b1_es.configure(20.0, fs);
        self.b1_hilb.design(HILB1_FPA, HILB1_FPB, fs);
        self.b1_beat.configure(fs);
        self.b1_env_atk_f.configure(1.5, 28.0, fs);
        self.b1_env_atk_s.configure(12.0, 40.0, fs);
        self.b1_env_h2.configure(1.0, 60.0, fs);
        self.b1_env_h3.configure(1.0, 20.0, fs);
        self.b1_env_h4.configure(1.0, 11.0, fs);
        self.b1_env_h5.configure(1.0, 7.0, fs);
        self.b1_micro_f.configure(1.5, 22.0, fs);
        self.b1_micro_s.configure(12.0, 70.0, fs);
        self.b1_micro_pk.configure(2.0, 120.0, fs);
        self.b1_micro_sm.configure(4.0, fs);
        self.b1_env_vox_h45.configure(35.0, 120.0, fs);

        design_cheby2_4_hpf(&mut self.b2_hp, 58.0, 20.0, fs);
        self.b2_em.configure(16.0, fs);
        self.b2_es.configure(16.0, fs);
        self.b2_hilb.design(HILB2_FPA, HILB2_FPB, fs);
        self.b2_beat.configure(fs);
        self.b2_env_atk_f.configure(1.5, 28.0, fs);
        self.b2_env_atk_s.configure(12.0, 40.0, fs);
        self.b2_env_h2.configure(1.0, 60.0, fs);
        self.b2_env_h3.configure(1.0, 20.0, fs);
        self.b2_micro_f.configure(1.5, 22.0, fs);
        self.b2_micro_s.configure(12.0, 70.0, fs);
        self.b2_micro_pk.configure(2.0, 120.0, fs);
        self.b2_micro_sm.configure(4.0, fs);

        self.kick_hp2.design_butter2_hpf(55.0, fs);
        self.kick_hilb.design(HILB2_FPA, HILB2_FPB, fs);

        // Stage 3 Zero-Loss Relative Wet Crest Guard envelopes (0.00 dB pure-sine ripple across Warmth 0..100%)
        self.wet_crest_in_env.configure(0.5, 35.0, fs);
        self.wet_crest_pk_env.configure(0.15, 50.0, fs);
        self.wet_crest_gr_env.configure(0.3, 35.0, fs);

        // Stage 4A 10 Hz DC blocker (protects standalone PostEq excursion detector from upstream DC!)
        self.post_dc_hp.design_hp1(10.0, fs);

        // Stage 4A Excursion lookahead: L_exc = 2 * round(0.001 * fs) (always even; 96 @ 48k, 384 @ 192k)
        self.l_exc_smp = (2 * ((0.001 * fs).round() as usize)).clamp(4, 508);
        let w_hold_e = self.l_exc_smp + 1;
        let w1_e = self.l_exc_smp / 2 + 1;
        self.exc_lf_delay.set_delay(self.l_exc_smp);
        self.exc_hf_delay.set_delay(self.l_exc_smp);
        self.exc_gain_comp.configure(w_hold_e, w1_e, w1_e, 60.0, fs);

        // Stage 4C 4x True-Peak Brickwall: W_tot = round(0.00190 * fs) | 1 (always odd; 91 @ 48k -> d_tp = 96)
        let w_tot_tp = (((0.00190 * fs).round() as usize) | 1).clamp(9, 499);
        let w1_tp = (w_tot_tp + 1) / 2;
        let w_hold_tp = w_tot_tp + 2;
        self.d_tp_smp = 5 + w_tot_tp;
        self.tp_delay.set_delay(self.d_tp_smp);
        self.tp_gain_comp.configure(w_hold_tp, w1_tp, w1_tp, 60.0, fs);

        self.update_cutoff_filters(self.fc_cur);
        self.update_box_f0_filters(self.box_f0_cur);
        if self.asym_hpf_hz < 100.0 {
            self.asym_hpf_hz = 195.0;
        }
        self.asym_hpf.design_butter2_hpf(self.asym_hpf_hz, fs);
        self.reset();
    }

    pub fn reset(&mut self) {
        self.sc_deep_hp.reset();
        self.sc_deep_cheby[0].reset();
        self.sc_deep_cheby[1].reset();
        self.sc_deep_cheby[2].reset();
        self.sc_frm_hp.reset();
        self.sc_frm_lp.reset();
        self.sc_nas_hp.reset();
        self.sc_nas_lp.reset();
        self.sc_nat_hp.reset();
        self.sc_nat_lp.reset();
        self.env_deep_m.reset();
        self.env_deep_s.reset();
        self.env_frm.reset();
        self.env_nas.reset();
        self.env_nat_harm.reset();
        self.env_dry_alpha.reset();
        self.env_sam_xbar.reset();
        self.env_sam_eta.reset();
        self.env_dk_fast.reset();
        self.env_dk_slow.reset();

        self.sam_hx_est.reset();
        self.dry_open_hp.reset();
        self.dry_split_lp[0].reset();
        self.dry_split_lp[1].reset();
        self.dry_split_hp[0].reset();
        self.dry_split_hp[1].reset();
        self.dry_delay.reset();

        self.b1_hp1.reset();
        self.b1_cheby[0].reset();
        self.b1_cheby[1].reset();
        self.b1_em.reset();
        self.b1_es.reset();
        self.b1_hilb.reset();
        self.b1_e2 = 0.0;
        self.b1_eslow = 0.0;
        self.b1_genv_cached = 0.0;
        self.b1_iso_raw_cached = 1.0;
        self.b1_ctrl_rem = 0;
        self.b1_beat.reset();
        self.b1_env_atk_f.reset();
        self.b1_env_atk_s.reset();
        self.b1_env_h2.reset();
        self.b1_env_h3.reset();
        self.b1_env_h4.reset();
        self.b1_env_h5.reset();
        self.b1_micro_f.reset();
        self.b1_micro_s.reset();
        self.b1_micro_pk.reset();
        self.b1_micro_sm.reset();
        self.b1_micro_sm.cur = 1.0;
        self.b1_env_vox_h45.reset();

        self.reset_b2_state();

        self.kick_hp2.reset();
        self.kick_lp[0].reset();
        self.kick_lp[1].reset();
        self.kick_hilb.reset();
        self.kick_e2 = 0.0;

        self.h6_lp.reset();
        self.env_ultra.reset();
        self.n3_tilt_cur = 0.0;
        self.n3_g = [1.0; 4];
        self.post_hpf_hp1.reset();
        self.post_hpf_bq.reset();
        self.post_lpf.reset();
        self.post_dom_pk.reset();
        self.asym_hpf.reset();
        self.wet_iso_cached = 1.0;
        self.wet_crest_in_env.reset();
        self.wet_crest_pk_env.reset();
        self.wet_crest_gr_env.reset();

        self.post_dc_hp.reset();
        self.prot_lp[0].reset();
        self.prot_lp[1].reset();
        self.prot_hp[0].reset();
        self.prot_hp[1].reset();
        self.hx_est.reset();
        self.hx1_est.reset();
        self.exc_lf_delay.reset();
        self.exc_hf_delay.reset();
        self.tp_det.reset();
        self.tp_delay.reset();
        self.exc_gain_comp.reset();
        self.tp_gain_comp.reset();
        self.thermal_pwr = 0.0;
        self.min_g_exc_block = 1.0;
        self.min_g_th_block = 1.0;
        self.subblock_rem = 0;
    }

    fn reset_b2_state(&mut self) {
        self.b2_hp[0].reset();
        self.b2_hp[1].reset();
        self.b2_lp[0].reset();
        self.b2_lp[1].reset();
        self.b2_em.reset();
        self.b2_es.reset();
        self.b2_hilb.reset();
        self.b2_e2 = 0.0;
        self.b2_eslow = 0.0;
        self.b2_beat.reset();
        self.b2_env_atk_f.reset();
        self.b2_env_atk_s.reset();
        self.b2_env_h2.reset();
        self.b2_env_h3.reset();
        self.b2_micro_f.reset();
        self.b2_micro_s.reset();
        self.b2_micro_pk.reset();
        self.b2_micro_sm.reset();
        self.b2_micro_sm.cur = 1.0;
    }

    pub fn initial_delay_samples(&self) -> i32 {
        match self.mode {
            StageMode::AllInOne => (self.d_dry_smp + self.l_exc_smp + self.d_tp_smp) as i32,
            StageMode::PreEq => self.d_dry_smp as i32,
            StageMode::PostEq => (self.l_exc_smp + self.d_tp_smp) as i32,
        }
    }

    pub fn active_2band(&self) -> bool {
        self.b2_active
    }

    pub fn xfade_alpha(&self) -> f64 {
        self.b2_mix
    }

    pub fn sample_rate(&self) -> f64 {
        self.fs
    }

    pub fn d_dry_samples(&self) -> usize {
        self.d_dry_smp
    }

    pub fn l_exc_samples(&self) -> usize {
        self.l_exc_smp
    }

    pub fn d_tp_samples(&self) -> usize {
        self.d_tp_smp
    }

    pub fn set_bypass(&mut self, bypass: bool) {
        if self.bypass != bypass {
            self.bypass = bypass;
            self.reset();
        }
    }

    pub fn set_vbs_enabled(&mut self, enabled: bool) {
        self.vbs_enabled = enabled;
    }

    pub fn set_asym_guard(&mut self, mode: i32, hpf_hz: f64) {
        let new_mode = match mode {
            1 => 1u8,
            2 => 2u8,
            _ => 0u8,
        };
        let hz = if hpf_hz.is_finite() {
            hpf_hz.clamp(160.0, 240.0)
        } else {
            195.0
        };
        if (hz - self.asym_hpf_hz).abs() > 0.01 {
            self.asym_hpf_hz = hz;
            self.asym_hpf.design_butter2_hpf(hz, self.fs);
        }
        if new_mode != self.asym_mode {
            self.asym_mode = new_mode;
            self.asym_hpf.reset();
        }
    }

    pub fn asym_mode(&self) -> u8 {
        self.asym_mode
    }

    pub fn asym_hpf_hz(&self) -> f64 {
        self.asym_hpf_hz
    }

    pub fn o1_radopt_gains(&self) -> [f64; 4] {
        self.o1_rg
    }

    pub fn n3_tilt_db(&self) -> f64 {
        self.n3_tilt_cur
    }

    #[inline]
    pub fn reset_block_gr(&mut self) {
        self.min_g_exc_block = 1.0;
        self.min_g_th_block = 1.0;
    }

    #[inline]
    pub fn block_gr_db(&self) -> (f32, f32) {
        let gr4a = if self.min_g_exc_block < 0.9999 {
            (-20.0 * self.min_g_exc_block.max(1e-6).log10()) as f32
        } else {
            0.0
        };
        let gr4b = if self.min_g_th_block < 0.9999 {
            (-20.0 * self.min_g_th_block.max(1e-6).log10()) as f32
        } else {
            0.0
        };
        (gr4a, gr4b)
    }

    /// Snap all parameters immediately without ramping (ideal for startup, preset load, and offline tests).
    pub fn set_params_immediate(&mut self, norm: &[f32; NUM_PARAMS]) -> bool {
        let new_mode = decode_mode(norm[PARAM_MODE]);
        let mode_changed = new_mode != self.mode;
        self.mode = new_mode;

        self.target_fc = decode_cutoff(norm[PARAM_CUTOFF]);
        self.target_bass = decode_bass(norm[PARAM_BASS]);
        self.target_iso = clamp01(norm[PARAM_ISO_ADPT]) as f64;
        self.target_box_f0 = decode_box_f0(norm[PARAM_BOX_F0]);
        self.compute_linear_targets(
            clamp01(norm[PARAM_WARMTH]) as f64,
            decode_protect_db(norm[PARAM_PROTECT]),
            decode_ceiling_db(norm[PARAM_CEILING]),
        );

        self.fc_cur = self.target_fc;
        self.bass_cur = self.target_bass;
        self.iso_cur = self.target_iso;
        self.box_f0_cur = self.target_box_f0;
        self.w2_cur = self.target_w2;
        self.w4_cur = self.target_w4;
        self.w5_cur = self.target_w5;
        self.inv_u_xmax_cur = self.target_inv_u_xmax;
        self.ceil_exc_cur = self.target_ceil_exc;
        self.th_lin_cur = self.target_th_lin;
        self.ceil_tp_cur = self.target_ceil_tp;
        self.params_smoothing = false;

        self.update_cutoff_filters(self.fc_cur);
        self.update_box_f0_filters(self.box_f0_cur);
        self.update_o1_and_n3_coefs();
        if mode_changed {
            self.reset();
        }
        mode_changed
    }

    /// Smooth real-time parameter target update (called per block from atomic table).
    /// Returns true if discrete Mode changed (requiring host initialDelay update).
    pub fn set_params_smoothed(&mut self, norm: &[f32; NUM_PARAMS]) -> bool {
        let new_mode = decode_mode(norm[PARAM_MODE]);
        let mode_changed = new_mode != self.mode;
        if mode_changed {
            self.mode = new_mode;
            self.reset();
        }
        self.target_fc = decode_cutoff(norm[PARAM_CUTOFF]);
        self.target_bass = decode_bass(norm[PARAM_BASS]);
        self.target_iso = clamp01(norm[PARAM_ISO_ADPT]) as f64;
        self.target_box_f0 = decode_box_f0(norm[PARAM_BOX_F0]);
        self.compute_linear_targets(
            clamp01(norm[PARAM_WARMTH]) as f64,
            decode_protect_db(norm[PARAM_PROTECT]),
            decode_ceiling_db(norm[PARAM_CEILING]),
        );
        self.params_smoothing = true;
        mode_changed
    }

    fn update_quadphase_coefs(&mut self) {
        // Track 2 O2 RobOpt joint-phase unit-circle interpolation across (85, 110, 150, 180 Hz) anchors
        // (clamped outside [85, 180]; zero wrapping cliffs, zero Nelder-Mead in RT/config path).
        let (c3, s3) = interp_angle_unit_circle(self.fc_cur, &O2_ANCHOR_PHI3);
        let (c4, s4) = interp_angle_unit_circle(self.fc_cur, &O2_ANCHOR_PHI4);
        let (c5, s5) = interp_angle_unit_circle(self.fc_cur, &O2_ANCHOR_PHI5);
        self.qp_c3 = c3;
        self.qp_s3 = s3;
        self.qp_c4 = c4;
        self.qp_s4 = s4;
        self.qp_c5 = c5;
        self.qp_s5 = s5;
    }

    fn update_o1_and_n3_coefs(&mut self) {
        let fc = self.fc_cur;
        let box_f0 = self.box_f0_cur;
        let q_ts = speaker_q_ts(fc);
        let rg = compute_o1_radopt_gains(fc, box_f0, q_ts);
        self.o1_rg = rg;

        let w5_1 = self.w5_cur * ((fc - 100.0) / 60.0).clamp(0.15, 1.0);
        let w_nom = [
            0.82 * self.w2_cur * rg[0] * C_SQ,
            0.98 * 0.65 * rg[1] * C_CU,
            1.05 * self.w4_cur * rg[2] * C_Q4,
            1.05 * w5_1 * rg[3] * C_Q5,
        ];
        let mut s0 = 0.0_f64;
        for i in 0..4 {
            let fk = ((i + 2) as f64) * N3_F0_REF;
            let h_spl = eta_rad_box(fk, box_f0, q_ts);
            let hw = (h_spl * w_nom[i]).max(1e-9);
            self.n3_h_spl_w0[i] = hw;
            s0 += hw_sqrt_nonneg(hw);
        }
        self.n3_s0 = s0;
    }

    fn update_cutoff_filters(&mut self, fc: f64) {
        let fs = self.fs;
        // Stage 0: Causal Residual Harmonic Deficit monitor [max(fc, 115) .. f_nat_hi]
        // Phone Patch #1: smooth cap unlock above 180 Hz prevents panic at fc > 225 Hz.
        let f_nat_lo = fc.max(115.0);
        let f_cap = 280.0 + 180.0 * ((fc - 180.0) / 170.0).clamp(0.0, 1.0);
        let f_nat_hi = (2.15 * fc).clamp(f_nat_lo + 55.0, f_cap.max(f_nat_lo + 55.0));
        self.sc_nat_hp.design_butter2_hpf(f_nat_lo, fs);
        self.sc_nat_lp.design_butter2_lpf(f_nat_hi, fs);

        // Stage 1: Single shared BW2_HP(f_open) + single complementary LR4(fc) crossover
        // O3b (fc <= 180: 0.72*fc clamped [54..125 Hz]) continuously joined to micro-SLS ramp (180..220 -> 235 Hz).
        let f_open = if fc <= 180.0 {
            (0.72 * fc).clamp(54.0, 125.0)
        } else {
            let s = ((fc - 180.0) / 40.0).clamp(0.0, 1.0);
            let f_tgt = (0.78 * fc).clamp(125.0, 235.0);
            125.0 + (f_tgt - 125.0) * s
        };
        self.dry_open_hp.design_butter2_hpf(f_open, fs);
        self.dry_split_lp[0].design_butter2_lpf(fc, fs);
        self.dry_split_lp[1].design_butter2_lpf(fc, fs);
        self.dry_split_hp[0].design_butter2_hpf(fc, fs);
        self.dry_split_hp[1].design_butter2_hpf(fc, fs);

        // Stage 2: Smooth cliff-free Band 1 / Band 2 handoff across 98..114 Hz
        let was_b2 = self.b2_active;
        self.b2_mix = ((fc - 98.0) / 16.0).clamp(0.0, 1.0);
        self.b2_active = self.b2_mix > 0.0;
        if !was_b2 && self.b2_active {
            self.reset_b2_state();
        }
        let f_b1_base = (fc * 1.48).clamp(115.0, 148.0);
        let f_b1_stop = f_b1_base + (115.0 - f_b1_base) * self.b2_mix;
        design_cheby2_4_lpf(&mut self.b1_cheby, f_b1_stop, 30.0, fs);

        if self.b2_active {
            let f_b2_hi = fc.min(V13_B2_CAP_HZ);
            self.b2_lp[0].design_butter2_lpf(f_b2_hi, fs);
            self.b2_lp[1].design_butter2_lpf(f_b2_hi, fs);
        }

        // Full-range Kick-Transient Exciter across all 80..400 Hz
        self.kick_active = true;
        let f_k_hi = (1.15 * fc).clamp(96.0, 148.0);
        self.kick_lp[0].design_butter2_lpf(f_k_hi, fs);
        self.kick_lp[1].design_butter2_lpf(f_k_hi, fs);

        // Stage 3: Unified O3a BW3(max(0.85*fc, 72)) + O4/SLS post_lpf (2.70*fc, 330..420->620 Hz)
        //   + post_dom_pk (1.55*fc, 150..275->440 Hz) — strictly continuous at 180 Hz!
        let f_hp3 = (0.85 * fc).max(72.0);
        self.post_hpf_hp1.design_hp1(f_hp3, fs);
        self.post_hpf_bq.design_hpf_q(f_hp3, 1.0, fs);

        let t_lp = ((fc - 180.0) / 60.0).clamp(0.0, 1.0);
        let lp_cap = 420.0 + (620.0 - 420.0) * t_lp;
        let f_post_hi = (V20_POST_LPF_MUL * fc).clamp(330.0, lp_cap);
        let t_pk = ((fc - 180.0) / 80.0).clamp(0.0, 1.0);
        let pk_cap = 275.0 + (440.0 - 275.0) * t_pk;
        let f_dom_pk = (1.55 * fc).clamp(150.0, pk_cap);
        self.post_lpf.design_butter2_lpf(f_post_hi, fs);
        self.post_dom_pk.design_peaking(f_dom_pk, 0.9, 3.0, fs);

        self.update_quadphase_coefs();
        self.update_o1_and_n3_coefs();
    }

    fn update_box_f0_filters(&mut self, box_f0: f64) {
        let fs = self.fs;
        let f_prot = (2.2 * box_f0).clamp(550.0, 1300.0);
        let f_hx1 = (1.25 * box_f0).min(0.45 * fs);
        self.sam_hx_est.design_lpf_q(box_f0, 0.85, fs);
        self.prot_lp[0].design_butter2_lpf(f_prot, fs);
        self.prot_lp[1].design_butter2_lpf(f_prot, fs);
        self.prot_hp[0].design_butter2_hpf(f_prot, fs);
        self.prot_hp[1].design_butter2_hpf(f_prot, fs);
        self.hx_est.design_lpf_q(box_f0, 0.85, fs);
        self.hx1_est.design_lp1(f_hx1, fs);
        self.update_o1_and_n3_coefs();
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

    /// Advance smoothed parameter states by 1 sample (invoked automatically by process_sample / PhoneVBassEngine).
    #[inline(always)]
    pub fn smooth_params_tick(&mut self) {
        if self.params_smoothing {
            // 32-sample sub-block coefficient smoothing for Cutoff & BoxF0
            if self.subblock_rem == 0 {
                self.subblock_rem = 32;
                let a_sb = self.smooth_a_subblock;
                let mut fc_dirty = false;
                if (self.fc_cur - self.target_fc).abs() > 1e-4 {
                    self.fc_cur = a_sb * self.fc_cur + (1.0 - a_sb) * self.target_fc;
                    if (self.fc_cur - self.target_fc).abs() < 1e-3 {
                        self.fc_cur = self.target_fc;
                    }
                    fc_dirty = true;
                }
                if fc_dirty {
                    self.update_cutoff_filters(self.fc_cur);
                } else if (self.w2_cur - self.target_w2).abs() > 1e-6 {
                    self.update_quadphase_coefs();
                    self.update_o1_and_n3_coefs();
                }
                let mut f0_dirty = false;
                if (self.box_f0_cur - self.target_box_f0).abs() > 1e-4 {
                    self.box_f0_cur = a_sb * self.box_f0_cur + (1.0 - a_sb) * self.target_box_f0;
                    if (self.box_f0_cur - self.target_box_f0).abs() < 1e-3 {
                        self.box_f0_cur = self.target_box_f0;
                    }
                    self.update_box_f0_filters(self.box_f0_cur);
                    f0_dirty = true;
                }
                if !fc_dirty
                    && !f0_dirty
                    && (self.bass_cur - self.target_bass).abs() < 1e-7
                    && (self.iso_cur - self.target_iso).abs() < 1e-7
                    && (self.w2_cur - self.target_w2).abs() < 1e-7
                    && (self.w4_cur - self.target_w4).abs() < 1e-7
                    && (self.w5_cur - self.target_w5).abs() < 1e-7
                    && (self.inv_u_xmax_cur - self.target_inv_u_xmax).abs() < 1e-7
                    && (self.ceil_exc_cur - self.target_ceil_exc).abs() < 1e-7
                    && (self.th_lin_cur - self.target_th_lin).abs() < 1e-7
                    && (self.ceil_tp_cur - self.target_ceil_tp).abs() < 1e-7
                {
                    self.bass_cur = self.target_bass;
                    self.iso_cur = self.target_iso;
                    self.w2_cur = self.target_w2;
                    self.w4_cur = self.target_w4;
                    self.w5_cur = self.target_w5;
                    self.inv_u_xmax_cur = self.target_inv_u_xmax;
                    self.ceil_exc_cur = self.target_ceil_exc;
                    self.th_lin_cur = self.target_th_lin;
                    self.ceil_tp_cur = self.target_ceil_tp;
                    self.params_smoothing = false;
                }
            }
            self.subblock_rem -= 1;

            let a_s = self.smooth_a_sample;
            let om_s = 1.0 - a_s;
            self.bass_cur = a_s * self.bass_cur + om_s * self.target_bass;
            self.iso_cur = a_s * self.iso_cur + om_s * self.target_iso;
            self.w2_cur = a_s * self.w2_cur + om_s * self.target_w2;
            self.w4_cur = a_s * self.w4_cur + om_s * self.target_w4;
            self.w5_cur = a_s * self.w5_cur + om_s * self.target_w5;
            self.inv_u_xmax_cur = a_s * self.inv_u_xmax_cur + om_s * self.target_inv_u_xmax;
            self.ceil_exc_cur = a_s * self.ceil_exc_cur + om_s * self.target_ceil_exc;
            self.th_lin_cur = a_s * self.th_lin_cur + om_s * self.target_th_lin;
            self.ceil_tp_cur = a_s * self.ceil_tp_cur + om_s * self.target_ceil_tp;
        }
    }

    /// Process Stages 0-3 (Pre-EQ VBS synthesis + 7.00 ms dry delay). When !vbs_enabled, passes transparent delayed dry.
    #[inline(always)]
    pub fn process_pre_eq(&mut self, x_l: f64, x_r: f64) -> (f64, f64) {
        let sig = [x_l, x_r];
        if !self.vbs_enabled {
            let dry = self.dry_delay.process(sig);
            return (dry[0].clamp(-8.0, 8.0), dry[1].clamp(-8.0, 8.0));
        }
            let xm = 0.5 * (sig[0] + sig[1]);
            let xs = 0.5 * (sig[0] - sig[1]);
            let ms = [xm, xs];

            // --- Stage 0: Parallel Sidechain (0 ms added signal-path latency) ---
            let d_hp = self.sc_deep_hp.process(ms);
            let d_c0 = self.sc_deep_cheby[0].process(d_hp);
            let d_c1 = self.sc_deep_cheby[1].process(d_c0);
            let d_deep = self.sc_deep_cheby[2].process(d_c1);

            let e_dm = self.env_deep_m.process(d_deep[0].abs());
            let e_ds = self.env_deep_s.process(d_deep[1].abs());
            let e_deep_tot = hw_sqrt_nonneg(e_dm * e_dm + 0.45 * e_ds * e_ds);

            let x_frm = self.sc_frm_lp.process(self.sc_frm_hp.process(xm));
            let x_nas = self.sc_nas_lp.process(self.sc_nas_hp.process(xm));
            let x_nat = self.sc_nat_lp.process(self.sc_nat_hp.process(xm));
            let e_frm = self.env_frm.process(x_frm.abs());
            let e_nas = self.env_nas.process(x_nas.abs());
            let e_nat_harm = self.env_nat_harm.process(x_nat.abs());

            let ed2 = e_deep_tot * e_deep_tot;
            let g_abs = ed2 / (ed2 + V13_THETA_ABS * V13_THETA_ABS);
            let r_sub = e_deep_tot / (e_deep_tot + V13_K_FRM * e_frm + 1e-7);
            // Normalized so pure sub-bass (r_sub -> 1) reaches exact 1.000 while voice-only (r_sub -> 0) stays 0.000
            let p_sub = (g_abs * ((1.0 + V13_K_MID) * r_sub / (r_sub + V13_K_MID))).clamp(0.0, 1.0);
            let p_sub2 = p_sub * p_sub;

            let frm_over_deep = e_frm / (e_deep_tot + 1e-6);
            let ex_pno = ((frm_over_deep - V13_PNO_THRESH).max(0.0)) / V13_PNO_SLOPE;
            let p_not_piano = 1.0 / (1.0 + ex_pno * ex_pno);

            let nasal_press = (e_nas / (e_deep_tot + 0.35 * e_nas + 1e-7)).clamp(0.0, 1.0);

            // --- Stage 1 (NextGen-4 P1): Causal SAM Excursion-Aware True-Fundamental Extension ---
            let sam_hx = self.sam_hx_est.process(sig);
            let x_norm = sam_hx[0].abs().max(sam_hx[1].abs()) * self.inv_u_xmax_cur;
            let x_bar = self.env_sam_xbar.process(x_norm);
            let eta_raw = ((V20_SAM_X_LIN - x_bar) / (0.38 * V20_SAM_X_LIN)).clamp(0.0, 1.0);
            let eta_true = self.env_sam_eta.process(eta_raw);

            let alpha_tight_raw = (V20_DRY_TIGHT_MAX
                * p_sub
                * ((x_bar - 0.42) / 0.36).clamp(0.0, 1.0))
                .clamp(0.0, V20_DRY_TIGHT_MAX);
            let alpha_tight = self.env_dry_alpha.process(alpha_tight_raw);
            // O3c: linear SAM efficiency gate 100 -> 150 Hz (harmonized with SLS: stays 0.0 above 150 Hz; excursion tightening preserved!)
            let eta_sam = ((150.0 - self.fc_cur) / 50.0).clamp(0.0, 1.0);
            let g_max = 1.0 + eta_sam * (V20_SAM_BOOST_SCALE * self.bass_cur).min(V20_SAM_G_MAX_CAP - 1.0);
            let bass_gate = p_sub2 * p_not_piano;
            let g_dry_ch = (1.0 - alpha_tight) + (g_max - 1.0) * bass_gate * eta_true;

            // Single shared BW2_HP(f_open) -> single complementary LR4(fc) crossover (zero comb notches!)
            let d_open = self.dry_open_hp.process(sig);
            let d_ch0 = self.dry_split_lp[0].process(d_open);
            let d_ch = self.dry_split_lp[1].process(d_ch0);
            let d_hi0 = self.dry_split_hp[0].process(d_open);
            let d_hi = self.dry_split_hp[1].process(d_hi0);
            let dry_pre_delay = [g_dry_ch * d_ch[0] + d_hi[0], g_dry_ch * d_ch[1] + d_hi[1]];
            let dry = self.dry_delay.process(dry_pre_delay);

            // VBS-Primary frequency-selective handoff (>= 70% VBS dominance at ALL volumes):
            //   - Deep sub < f_open stays 1.00x (100% full-strength VBS at every volume!)
            //   - Upper-bass [f_open, fc] stays >= 0.88x even at whisper volume while SAM adds gentle physical fill
            let g_ho_upper = V20_VBS_HANDOFF_FLOOR + (1.0 - V20_VBS_HANDOFF_FLOOR) * (1.0 - eta_true);

            // --- Stage 2 (NextGen-4 P2): Universal QuadPhase H2..H5 Dual-Subband + Kick Exciter ---
            let gamma = 1.0 - 0.25 * self.iso_cur;
            let w2_b = self.w2_cur;
            let w3_b = 0.65;
            let w4_b = self.w4_cur;
            let w5_1 = self.w5_cur * ((self.fc_cur - 100.0) / 60.0).clamp(0.15, 1.0);

            // Band 1: True Sub-Bass Core [26 .. f_b1_stop] paired [xm, xs] (HP1 + Cheby2-4)
            let xb1_0 = self.b1_hp1.process(ms);
            let xb1_1 = self.b1_cheby[0].process(xb1_0);
            let xb1 = self.b1_cheby[1].process(xb1_1);
            let em1 = self.b1_em.process(xb1[0] * xb1[0]);
            let es1 = self.b1_es.process(xb1[1] * xb1[1]);
            let m_frac1 = em1 / (em1 + 1.5 * es1 + 1e-12);
            let g_ms1 = 0.55 + 0.45 * m_frac1;

            let (xr1, xi1) = self.b1_hilb.process(xb1[0]);
            let r1_2 = xr1 * xr1 + xi1 * xi1;
            self.b1_e2 = if r1_2 > self.b1_e2 {
                self.a_atk_fast * self.b1_e2 + (1.0 - self.a_atk_fast) * r1_2
            } else {
                self.a_rel_fast * self.b1_e2 + (1.0 - self.a_rel_fast) * r1_2
            };
            let (r1, d1) = hw_sqrt_pair_nonneg(r1_2, r1_2 + 0.5 * self.b1_e2 + E_MIN_SQ);
            let inv_d1 = 1.0 / d1;
            let u1r = xr1 * inv_d1;
            let u1i = xi1 * inv_d1;
            let u1_2r = u1r * u1r - u1i * u1i;
            let u1_2i = 2.0 * u1r * u1i;
            let u1_3r = u1_2r * u1r - u1_2i * u1i;
            let u1_3i = u1_2r * u1i + u1_2i * u1r;
            let u1_4r = u1_2r * u1_2r - u1_2i * u1_2i;
            let u1_4i = 2.0 * u1_2r * u1_2i;
            let u1_5r = u1_4r * u1r - u1_4i * u1i;
            let u1_5i = u1_4r * u1i + u1_4i * u1r;

            // Track 2 O2 RobOpt joint-phase rotation (smooth unit-circle LUT, zero trig in audio loop!)
            let h1_3 = self.qp_c3 * u1_3r - self.qp_s3 * u1_3i;
            let h1_4 = self.qp_c4 * u1_4r - self.qp_s4 * u1_4i;
            let h1_5 = self.qp_c5 * u1_5r - self.qp_s5 * u1_5i;

            // Track 2 O6b Band-1 Polyphonic Beat/IMD Guard (thr 8.0/11.0, floors 0.86/0.56/0.38)
            let beat1 = self.b1_beat.process(r1);
            let b1_ex = (beat1 - O6B_BEAT_THR).max(0.0) / O6B_BEAT_SCALE;
            let g_beat1 = 1.0 / (1.0 + b1_ex * b1_ex);
            let g_b1_h2 = O6B_BEAT_F2 + (1.0 - O6B_BEAT_F2) * g_beat1;
            let g_b1_h3 = O6B_BEAT_F3 + (1.0 - O6B_BEAT_F3) * g_beat1;
            let g_b1_h45 = O6B_BEAT_F45 + (1.0 - O6B_BEAT_F45) * g_beat1;

            // v0.2.4-alpha V24_Champ_C_p4: Lush body + crisp attack differential decay (60/20/11/7 ms)
            // Threshold 1.04 guarantees exact 0.0 onset on ANY steady-state sine (zero level drift!), full 1.0 on drum hits!
            let atk1_f = self.b1_env_atk_f.process(r1);
            let atk1_s = self.b1_env_atk_s.process(r1);
            let onset1 = ((atk1_f / (atk1_s + 0.006) - 1.04) / 0.55).clamp(0.0, 1.0);
            let eh2 = self.b1_env_h2.process(onset1);
            let eh3 = self.b1_env_h3.process(onset1);
            let eh4 = self.b1_env_h4.process(onset1);
            let eh5 = self.b1_env_h5.process(onset1);
            let small_spk = ((self.fc_cur - 110.0) / 70.0).clamp(0.0, 1.0);
            let m2_sus = 1.02;
            let m2_atk = 1.30;
            let m3_atk = 1.46;
            let m2_dyn = m2_sus + (m2_atk - m2_sus) * eh2;
            let m3_sus = 0.72 + 0.16 * small_spk;
            let m4_sus = 0.54 + 0.22 * small_spk;
            let m5_sus = 0.38 + 0.26 * small_spk;
            let m3_dyn = m3_sus + (m3_atk - m3_sus) * eh3;
            let m4_dyn = m4_sus + (1.48 - m4_sus) * eh4;
            let m5_dyn = m5_sus + (1.52 - m5_sus) * eh5;

            // Soft Inter-Note Micro-Silence Elasticity (v0.2.4-alpha: 8% deadzone, +0.28 / -0.20)
            let mf = self.b1_micro_f.process(r1);
            let ms_e = self.b1_micro_s.process(r1);
            let mpk = self.b1_micro_pk.process(r1);
            let d_atk_m = ((mf / (ms_e + 0.006) - 1.04) / 0.55).clamp(0.0, 1.0);
            let s_tail_m = (((mpk - mf) / mpk.max(1e-4) - 0.08).max(0.0) / 0.92).clamp(0.0, 1.0);
            let g_micro = self.b1_micro_sm.process(fast_exp_small(0.28 * d_atk_m - 0.20 * (1.0 - d_atk_m) * s_tail_m));

            self.b1_eslow = if r1 > self.b1_eslow {
                self.a_atk_slow * self.b1_eslow + (1.0 - self.a_atk_slow) * r1
            } else {
                self.a_rel_slow * self.b1_eslow + (1.0 - self.a_rel_slow) * r1
            };
            if self.b1_ctrl_rem == 0 {
                self.b1_ctrl_rem = 7;
                let es2 = self.b1_eslow * self.b1_eslow;
                let g_gate1 = es2 / (es2 + E_GATE_B1_SQ);
                let g_iso1 = if gamma < 0.9999 {
                    let ratio = R_REF / self.b1_eslow.max(E_MIN);
                    let raw_iso_75 = fast_pow_clamped_iso(ratio, 1.0 - gamma).clamp(0.75, 1.90);
                    self.b1_iso_raw_cached = raw_iso_75;
                    let raw_iso = raw_iso_75.max(0.78);
                    1.0 + g_gate1 * (raw_iso - 1.0)
                } else {
                    self.b1_iso_raw_cached = 1.0;
                    1.0
                };
                self.b1_genv_cached = g_gate1 * g_iso1;
            } else {
                self.b1_ctrl_rem -= 1;
            }
            // N3 Excursion-driven dynamic harmonic centroid tilt (0 dB below x_thr=0.55; 12 dB/oct per 100 ms slew)
            let n3_tgt = if x_bar > N3_X_THR {
                let u_n3_lin = ((x_bar - N3_X_THR) / (0.85 - N3_X_THR)).min(1.0);
                N3_TILT_MAX_DB * u_n3_lin * hw_sqrt_nonneg(u_n3_lin)
            } else {
                0.0
            };
            if n3_tgt > 0.0 || self.n3_tilt_cur > 0.0 {
                let n3_step = (n3_tgt - self.n3_tilt_cur).clamp(-self.n3_max_step, self.n3_max_step);
                self.n3_tilt_cur = (self.n3_tilt_cur + n3_step).max(0.0);
            }
            if self.b1_ctrl_rem == 7 {
                if self.n3_tilt_cur <= 1e-6 {
                    self.n3_g = [1.0; 4];
                } else {
                    let exp_oct = self.n3_tilt_cur * (1.0 / 6.0206);
                    let g3 = fast_exp2_small_nonneg(exp_oct * N3_LOG2_K_OVER_2[1]);
                    let g4 = fast_exp2_small_nonneg(exp_oct * N3_LOG2_K_OVER_2[2]);
                    let g5 = fast_exp2_small_nonneg(exp_oct * N3_LOG2_K_OVER_2[3]);
                    let s_new = hw_sqrt_nonneg(self.n3_h_spl_w0[0])
                        + hw_sqrt_nonneg(self.n3_h_spl_w0[1] * g3)
                        + hw_sqrt_nonneg(self.n3_h_spl_w0[2] * g4)
                        + hw_sqrt_nonneg(self.n3_h_spl_w0[3] * g5);
                    let r_s = self.n3_s0 / s_new.max(1e-18);
                    let kappa = (r_s * r_s).clamp(0.30, 1.05);
                    self.n3_g = [kappa, g3 * kappa, g4 * kappa, g5 * kappa];
                }
            }

            // Track 2 O5c Residual Harmonic Deficit Guard (thr 0.36, slope 0.55, floor 0.58)
            let nat_ratio = e_nat_harm / (self.b1_eslow + 1e-5);
            let ex_nat = (nat_ratio - O5C_DEF_THR).max(0.0) / O5C_DEF_SLOPE;
            let g_deficit = O5C_DEF_FLOOR + (1.0 - O5C_DEF_FLOOR) / (1.0 + ex_nat * ex_nat);

            let sub_frac = (e_dm / (0.55 * self.b1_eslow + 1e-6)).clamp(0.0, 1.0);
            let g_ho_b1 = g_ho_upper + sub_frac * (1.0 - g_ho_upper);
            let g_n1_3 = 1.0 / (1.0 + 0.35 * V13_NASAL_DUCK * nasal_press);
            let g_n1_4 = 1.0 / (1.0 + 0.75 * V13_NASAL_DUCK * nasal_press);
            // Vocal-aware H4/H5-only trim (reuses e_frm 320-3200 Hz, 35/120 ms slew; H2/H3 strictly 1.000!)
            let v_occ = ((e_frm / (self.b1_eslow + 0.015) - 0.50) / 1.50).clamp(0.0, 1.0);
            let v_sl = self.b1_env_vox_h45.process(v_occ);
            let g_vh45 = V24_VOX_H45_FLOOR + (1.0 - V24_VOX_H45_FLOOR) * (1.0 - v_sl);
            let rg = self.o1_rg;
            let n3 = self.n3_g;
            let h1 = (0.82 * w2_b * rg[0] * C_SQ * g_b1_h2 * m2_dyn * n3[0]) * u1_2r
                + (0.98 * w3_b * rg[1] * C_CU * g_n1_3 * g_b1_h3 * m3_dyn * n3[1]) * h1_3
                + (1.05 * w4_b * rg[2] * C_Q4 * g_n1_4 * g_b1_h45 * g_vh45 * m4_dyn * n3[2]) * h1_4
                + (1.05 * w5_1 * rg[3] * C_Q5 * g_n1_4 * g_b1_h45 * g_vh45 * m5_dyn * n3[3]) * h1_5;
            let env_b1 = r1 * self.b1_genv_cached * g_ms1 * p_not_piano * p_sub2 * g_ho_b1 * g_deficit * g_micro;
            let mut y_b1 = env_b1 * h1;

            // Track 2 O4: Deep-sub (<= 55 Hz) triple-gated H6 for fc > 130 Hz (reuses sc_deep_hp output d_hp[0]!)
            if self.fc_cur > 130.0 {
                let x_ultra = self.h6_lp.process(d_hp[0]);
                let e_ultra = self.env_ultra.process(x_ultra.abs());
                let p_d_lin = ((e_ultra / (self.b1_eslow + 1e-5) - 0.55) / 0.30).clamp(0.0, 1.0);
                let p_deep = p_d_lin * p_d_lin;
                let w6_eff = O4_W6 * ((self.fc_cur - 130.0) / 45.0).clamp(0.0, 1.0);
                let u1_6r = u1_4r * u1_2r - u1_4i * u1_2i;
                y_b1 += env_b1 * (w6_eff * C_Q6 * p_deep * g_vh45 * g_b1_h45 * g_n1_4 * m5_dyn) * u1_6r;
            }

            // Band 2: Upper Bass [58 .. min(fc, 116) Hz] paired [xm, xs] (Cheby2-4 HP + LR4 LP + matched lush body)
            let mut y_b2 = 0.0;
            let mut r2_cur = 0.0;
            if self.b2_active {
                let xb2_h0 = self.b2_hp[0].process(ms);
                let xb2_h1 = self.b2_hp[1].process(xb2_h0);
                let xb2_l0 = self.b2_lp[0].process(xb2_h1);
                let xb2 = self.b2_lp[1].process(xb2_l0);
                let em2 = self.b2_em.process(xb2[0] * xb2[0]);
                let es2 = self.b2_es.process(xb2[1] * xb2[1]);
                let coh2 = em2 / (em2 + 2.6 * es2 + 1e-12);
                let g_ms2 = coh2 * coh2;

                let (xr2, xi2) = self.b2_hilb.process(xb2[0]);
                let r2_2 = xr2 * xr2 + xi2 * xi2;
                self.b2_e2 = if r2_2 > self.b2_e2 {
                    self.a_atk_fast * self.b2_e2 + (1.0 - self.a_atk_fast) * r2_2
                } else {
                    self.a_rel_fast * self.b2_e2 + (1.0 - self.a_rel_fast) * r2_2
                };
                let (r2, d2) = hw_sqrt_pair_nonneg(r2_2, r2_2 + 0.5 * self.b2_e2 + E_MIN_SQ);
                r2_cur = r2;
                let inv_d2 = 1.0 / d2;
                let u2r = xr2 * inv_d2;
                let u2i = xi2 * inv_d2;
                let u2_2r = u2r * u2r - u2i * u2i;
                let u2_2i = 2.0 * u2r * u2i;
                let u2_3i = u2_2r * u2i + u2_2i * u2r;

                let beat2 = self.b2_beat.process(r2);
                let b_ex = (beat2 - 12.0).max(0.0) / 14.0;
                let g_beat2 = 1.0 / (1.0 + b_ex * b_ex);

                self.b2_eslow = if r2 > self.b2_eslow {
                    self.a_atk_slow * self.b2_eslow + (1.0 - self.a_atk_slow) * r2
                } else {
                    self.a_rel_b2_slow * self.b2_eslow + (1.0 - self.a_rel_b2_slow) * r2
                };
                let e2s_sq = self.b2_eslow * self.b2_eslow;
                let g_gate2 = e2s_sq / (e2s_sq + E_GATE_B2_SQ);
                let g_n2_3 = 1.0 / (1.0 + 1.25 * V13_NASAL_DUCK * nasal_press);

                // Track 2 O5c Band-2 residual-deficit denominator (thr 0.36, slope 0.55, floor 0.58)
                let nr2 = e_nat_harm / (self.b1_eslow.max(self.b2_eslow) + 1e-5);
                let ex2 = (nr2 - O5C_DEF_THR).max(0.0) / O5C_DEF_SLOPE;
                let g_def_b2 = O5C_DEF_FLOOR + (1.0 - O5C_DEF_FLOOR) / (1.0 + ex2 * ex2);

                // Band-2 Differential Harmonic Decay + Micro-Silence Elasticity (matched to Band 1 v0.2.4-alpha)
                let atk2_f = self.b2_env_atk_f.process(r2);
                let atk2_s = self.b2_env_atk_s.process(r2);
                let onset2 = ((atk2_f / (atk2_s + 0.006) - 1.04) / 0.55).clamp(0.0, 1.0);
                let e2_h2 = self.b2_env_h2.process(onset2);
                let e2_h3 = self.b2_env_h3.process(onset2);
                let m2_b2 = m2_sus + (m2_atk - m2_sus) * e2_h2;
                let m3_b2 = m3_sus + (m3_atk - m3_sus) * e2_h3;
                let mf2 = self.b2_micro_f.process(r2);
                let ms2 = self.b2_micro_s.process(r2);
                let mpk2 = self.b2_micro_pk.process(r2);
                let d_atk2 = ((mf2 / (ms2 + 0.006) - 1.04) / 0.55).clamp(0.0, 1.0);
                let s_tail2 = (((mpk2 - mf2) / mpk2.max(1e-4) - 0.08).max(0.0) / 0.92).clamp(0.0, 1.0);
                let g_micro2 = self.b2_micro_sm.process(fast_exp_small(0.28 * d_atk2 - 0.20 * (1.0 - d_atk2) * s_tail2));

                let h2 = (0.85 * w2_b * C_SQ * m2_b2) * u2_2r
                    - (0.45 * w3_b * C_CU * g_beat2 * g_n2_3 * m3_b2) * u2_3i;
                y_b2 = (V13_B2_GAIN * self.b2_mix)
                    * (r2 * g_gate2 * g_ms2 * g_beat2 * p_sub2 * p_not_piano * g_ho_upper * g_def_b2 * g_micro2)
                    * h2;
            }

            // Branch 3: Full-Range Percussive Kick-Transient Exciter [55 .. min(fc, 148) Hz] (0 ms artificial lag!)
            // Driven by Branch 3's OWN smooth analytic envelope `rk` (1.5/28 vs 12/40 ms, threshold 1.22):
            //   - Fires IMMEDIATELY (~7 ms) on 150->50 Hz pitch-chirp kicks across ALL 4 speaker classes (tight CoalLag!)
            //   - Clean gates (p_sub^2 * m_frac1^2 * g_gate_k) + ISO 226 level law eliminate panned Rhodes/chord false-trigger & loud-mix overshoot!
            let mut y_kick = 0.0;
            let mut rk_cur = 0.0;
            let mut e_dk_s_cur = 0.0;
            if self.kick_active {
                let xk0 = self.kick_hp2.process(xm);
                let xk1 = self.kick_lp[0].process(xk0);
                let xk = self.kick_lp[1].process(xk1);
                let (xkr, xki) = self.kick_hilb.process(xk);
                let rk2 = xkr * xkr + xki * xki;
                self.kick_e2 = if rk2 > self.kick_e2 {
                    self.a_atk_fast * self.kick_e2 + (1.0 - self.a_atk_fast) * rk2
                } else {
                    self.a_rel_kick_fast * self.kick_e2 + (1.0 - self.a_rel_kick_fast) * rk2
                };
                let (rk, dk) = hw_sqrt_pair_nonneg(rk2, rk2 + 0.5 * self.kick_e2 + E_MIN_SQ);
                rk_cur = rk;
                let e_dk_f = self.env_dk_fast.process(rk);
                let e_dk_s = self.env_dk_slow.process(rk);
                e_dk_s_cur = e_dk_s;
                let kick_onset = ((e_dk_f / (e_dk_s + 0.006) - 1.22) / 0.45).clamp(0.0, 1.0);
                if kick_onset > 0.0 {
                    let g_iso_k = if gamma < 0.9999 {
                        fast_pow_clamped_iso(R_REF / e_dk_s.max(E_MIN), 1.0 - gamma).clamp(0.75, 1.90)
                    } else {
                        1.0
                    };
                    let edkf2 = e_dk_f * e_dk_f;
                    let g_gate_k = edkf2 / (edkf2 + E_GATE_K_SQ);
                    let m_f2 = m_frac1 * m_frac1;
                    let m_f4 = m_f2 * m_f2; // RT-safe m_frac1^4 Rhodes-rejection gate
                    let g_kick_tr = kick_onset * p_sub2 * p_not_piano * m_f4 * g_gate_k;
                    let inv_dk = 1.0 / dk;
                    let ukr = xkr * inv_dk;
                    let uki = xki * inv_dk;
                    let uk2r = ukr * ukr - uki * uki;
                    let uk2i = 2.0 * ukr * uki;
                    let uk3i = uk2r * uki + uk2i * ukr;
                    let uk4r = uk2r * uk2r - uk2i * uk2i;
                    let hk = (0.90 * w2_b * C_SQ) * uk2r
                        - (0.55 * w3_b * C_CU) * uk3i
                        + (0.25 * w4_b * C_Q4) * uk4r;
                    y_kick = V13_KICK_GAIN * (rk * g_kick_tr * g_ho_upper * g_iso_k) * hk;
                }
            }

            // --- Stage 3: Unified O3a BW3(max(0.85*fc, 72 Hz)) + O4/SLS BW2 Anti-Nasal LPF + +3.0 dB Pitch Anchor ---
            let wet_sum = y_b1 + y_b2 + y_kick;
            let w_hp = self.post_hpf_bq.process(self.post_hpf_hp1.process(wet_sum));
            let w_lp = self.post_lpf.process(w_hp);
            let mut w_post = self.post_dom_pk.process(w_lp) * (self.bass_cur * V13_WET_SCALE);

            // Zero-Loss Relative Wet Crest Guard (2.05x, re-centered for v0.2.4-alpha +3.0 dB wide BW2 Stage 3):
            //   - Exact 1.000 on steady-state bass / 808 / pure sines (0.00 dB added THD across Warmth 0..100%)
            //   - Smoothly tames freak multi-branch (B1+B2+Kick) in-phase voltage spikes without touching virtual bass loudness!
            if self.b1_ctrl_rem == 7 {
                self.wet_iso_cached = if gamma < 0.9999 {
                    if e_dk_s_cur <= self.b1_eslow {
                        self.b1_iso_raw_cached
                    } else {
                        fast_pow_clamped_iso(R_REF / e_dk_s_cur.max(E_MIN), 1.0 - gamma).clamp(0.75, 1.90)
                    }
                } else {
                    1.0
                };
            }
            let r_in = r1.max(r2_cur).max(rk_cur);
            let e_in = self.wet_crest_in_env.process(r_in * self.wet_iso_cached);
            let ew_pk = self.wet_crest_pk_env.process(w_post.abs());
            let cap_w = V22_WET_REL_CAP * self.bass_cur.max(0.05) * e_in;
            let g_rc_raw = if ew_pk > cap_w {
                (cap_w + 1e-6) / (ew_pk + 1e-6)
            } else {
                1.0
            };
            let g_rc = 1.0 - self.wet_crest_gr_env.process(1.0 - g_rc_raw);
            w_post *= g_rc;

            ((dry[0] + w_post).clamp(-8.0, 8.0), (dry[1] + w_post).clamp(-8.0, 8.0))
    }

    /// Process optional AsymEarpieceHPF + Post-EQ Protection Block (Stage 4A + 4B + 4C, 4.00 ms lookahead).
    #[inline(always)]
    pub fn process_post_eq(&mut self, x_l: f64, x_r: f64) -> (f64, f64) {
        let mut sig = [x_l, x_r];

        // Minimal SLS Patch 6: Optional single-channel BW2 earpiece HPF right before stereo-linked Stage 4A
        if self.asym_mode == 1 {
            sig[0] = self.asym_hpf.process(sig[0]);
        } else if self.asym_mode == 2 {
            sig[1] = self.asym_hpf.process(sig[1]);
        }

        // ==================== POST-EQ PROTECTION BLOCK (Stage 4A + 4B + 4C) ====================
        // 10 Hz DC blocker protects standalone PostEq excursion estimator from upstream DC offsets (0.007 dB @ 250 Hz!)
        sig = self.post_dc_hp.process(sig);

        // Stage 4A: LF-Only Fullband Hybrid Excursion Limiter (stereo paired, f_prot <= 1300 Hz untouched!)
        let lf0 = self.prot_lp[0].process(sig);
        let lf = self.prot_lp[1].process(lf0);
        let hf0 = self.prot_hp[0].process(sig);
        let hf = self.prot_hp[1].process(hf0);

        let hx = self.hx_est.process(sig);
        let hx1 = self.hx1_est.process(sig);
        let m_exc = hx[0]
            .abs()
            .max(hx[1].abs())
            .max(1.06 * hx1[0].abs().max(hx1[1].abs()));

        let g_exc = self.exc_gain_comp.process(m_exc, self.ceil_exc_cur);
        if g_exc < self.min_g_exc_block {
            self.min_g_exc_block = g_exc;
        }

        let lf_d = self.exc_lf_delay.process(lf);
        let hf_d = self.exc_hf_delay.process(hf);
        let y4a = [lf_d[0] * g_exc + hf_d[0], lf_d[1] * g_exc + hf_d[1]];

        // Stage 4B: Slow RMS Thermal Limiter (tau = 2.0 s)
        let pwr = 0.5 * (y4a[0] * y4a[0] + y4a[1] * y4a[1]);
        self.thermal_pwr = (1.0 - self.a_thermal) * self.thermal_pwr + self.a_thermal * pwr;
        let rms = hw_sqrt_nonneg(self.thermal_pwr.max(1e-18));
        let g_th = if rms > self.th_lin_cur {
            self.th_lin_cur / rms
        } else {
            1.0
        };
        if g_th < self.min_g_th_block {
            self.min_g_th_block = g_th;
        }

        let y4b = [y4a[0] * g_th, y4a[1] * g_th];

        // Stage 4C: 4x Polyphase True-Peak Brickwall Limiter (-0.50 dB detector safety margin)
        let m_tp = self.tp_det.process_peak(y4b);
        let g_tp = self.tp_gain_comp.process(m_tp, self.ceil_tp_cur);

        let out_d = self.tp_delay.process(y4b);
        (out_d[0] * g_tp, out_d[1] * g_tp)
    }

    /// Process a single stereo sample pair in f64 (zero allocs, zero panics).
    #[inline(always)]
    pub fn process_sample(&mut self, x_l: f64, x_r: f64) -> (f64, f64) {
        self.smooth_params_tick();
        match self.mode {
            StageMode::AllInOne => {
                let (pl, pr) = self.process_pre_eq(x_l, x_r);
                self.process_post_eq(pl, pr)
            }
            StageMode::PreEq => self.process_pre_eq(x_l, x_r),
            StageMode::PostEq => self.process_post_eq(x_l, x_r),
        }
    }

    /// Safe f32 stereo/multi-channel block processing supporting in-place buffers and 0-frame calls.
    pub unsafe fn process_block_f32(
        &mut self,
        inputs: *const *const f32,
        outputs: *mut *mut f32,
        num_inputs: usize,
        num_outputs: usize,
        sample_frames: usize,
    ) {
        if sample_frames == 0 || inputs.is_null() || outputs.is_null() || num_outputs == 0 {
            return;
        }
        let _mxcsr_guard = MxcsrFtzDazGuard::enter();

        let in0 = if num_inputs >= 1 { *inputs.add(0) } else { core::ptr::null() };
        let in1 = if num_inputs >= 2 { *inputs.add(1) } else { in0 };
        let out0 = *outputs.add(0);
        let out1 = if num_outputs >= 2 { *outputs.add(1) } else { core::ptr::null_mut() };

        if self.bypass {
            let mut i = 0;
            while i < sample_frames {
                let xl = if !in0.is_null() { Self::sanitize_in(*in0.add(i)) } else { 0.0 };
                let xr = if !in1.is_null() { Self::sanitize_in(*in1.add(i)) } else { xl };
                if !out0.is_null() {
                    *out0.add(i) = Self::sanitize_out(xl);
                }
                if !out1.is_null() {
                    *out1.add(i) = Self::sanitize_out(xr);
                }
                i += 1;
            }
        } else {
            let mut i = 0;
            while i < sample_frames {
                let xl = if !in0.is_null() { Self::sanitize_in(*in0.add(i)) } else { 0.0 };
                let xr = if !in1.is_null() { Self::sanitize_in(*in1.add(i)) } else { xl };
                let (yl, yr) = self.process_sample(xl, xr);
                if !out0.is_null() {
                    *out0.add(i) = Self::sanitize_out(yl);
                }
                if !out1.is_null() {
                    *out1.add(i) = Self::sanitize_out(yr);
                }
                i += 1;
            }
        }

        // Safely sanitize & pass through any extra channels (>= 2) in multi-channel hosts
        let mut ch = 2;
        while ch < num_outputs {
            let dst = *outputs.add(ch);
            if !dst.is_null() {
                if ch < num_inputs {
                    let src = *inputs.add(ch);
                    if !src.is_null() {
                        let mut i = 0;
                        while i < sample_frames {
                            *dst.add(i) = Self::sanitize_out(Self::sanitize_in(*src.add(i)));
                            i += 1;
                        }
                    } else {
                        core::ptr::write_bytes(dst, 0, sample_frames);
                    }
                } else {
                    core::ptr::write_bytes(dst, 0, sample_frames);
                }
            }
            ch += 1;
        }
    }
}
