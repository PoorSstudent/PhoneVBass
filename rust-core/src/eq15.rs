//! Exact 15-band ISO 266 peaking Biquad Graphic EQ + 3-band Tone Macro (+/- 4 dB).
//! Matches desktop `LaptopVBass` (`model.rs` / `apo/generator.rs`) exactly:
//!   - Tone Macro: LSC 120 Hz Q=0.707, PK 1000 Hz Q=0.707, HSC 6000 Hz Q=0.707 (each [-4, +4] dB)
//!   - 15-Band EQ: [25, 40, 63, 100, 160, 250, 400, 630, 1000, 1600, 2500, 4000, 6300, 10000, 16000] Hz
//!                 Q = 2.15, gains [-15, +15] dB, preamp [-12, +12] dB
//! Zero heap allocations, zero panics, zero added latency (+0.00 ms).

use crate::dsp::BiquadTdf2Stereo;

pub const EQ_BANDS: usize = 15;
pub const EQ_FREQS_HZ: [f64; EQ_BANDS] = [
    25.0, 40.0, 63.0, 100.0, 160.0, 250.0, 400.0, 630.0, 1000.0, 1600.0, 2500.0, 4000.0, 6300.0,
    10000.0, 16000.0,
];
pub const EQ_DEFAULT_Q: f64 = 2.15;
pub const EQ_MIN_GAIN_DB: f64 = -15.0;
pub const EQ_MAX_GAIN_DB: f64 = 15.0;
pub const EQ_MIN_PREAMP_DB: f64 = -12.0;
pub const EQ_MAX_PREAMP_DB: f64 = 12.0;

pub const TONE_RANGE_DB: f64 = 4.0;
pub const TONE_BASS_FC_HZ: f64 = 120.0;
pub const TONE_MID_FC_HZ: f64 = 1000.0;
pub const TONE_TREBLE_FC_HZ: f64 = 6000.0;
pub const TONE_Q: f64 = 0.707;

const ACTIVE_EPS_DB: f64 = 0.002;
const SMOOTH_EPS_DB: f64 = 0.001;

#[inline]
fn db_to_lin(db: f64) -> f64 {
    10.0_f64.powf(db * 0.05)
}

#[inline]
fn clamp_finite(v: f64, lo: f64, hi: f64) -> f64 {
    if v.is_finite() {
        v.clamp(lo, hi)
    } else {
        0.0
    }
}

#[derive(Clone)]
pub struct Eq15AndTone {
    fs: f64,
    smooth_a_sb: f64,
    subblock_rem: usize,

    // Home 3-band tone macro (matches desktop generator.rs: LSC 120, PK 1000, HSC 6000 @ Q=0.707)
    tone_filters: [BiquadTdf2Stereo; 3],
    tone_target_db: [f64; 3],
    tone_cur_db: [f64; 3],
    tone_active: [bool; 3],
    tone_smoothing: bool,

    // 15-band ISO 266 peaking Graphic EQ + preamp
    eq_enabled: bool,
    eq_filters: [BiquadTdf2Stereo; EQ_BANDS],
    eq_target_db: [f64; EQ_BANDS],
    eq_cur_db: [f64; EQ_BANDS],
    eq_active: [bool; EQ_BANDS],
    eq_smoothing: bool,

    preamp_target_lin: f64,
    preamp_cur_lin: f64,
    preamp_smooth_a_sample: f64,
    any_eq_active: bool,
}

impl Eq15AndTone {
    pub fn new(sample_rate: f64) -> Self {
        let mut s = Self {
            fs: 48000.0,
            smooth_a_sb: 0.0,
            subblock_rem: 0,
            tone_filters: [BiquadTdf2Stereo::default(); 3],
            tone_target_db: [0.0; 3],
            tone_cur_db: [0.0; 3],
            tone_active: [false; 3],
            tone_smoothing: false,
            eq_enabled: false,
            eq_filters: [BiquadTdf2Stereo::default(); EQ_BANDS],
            eq_target_db: [0.0; EQ_BANDS],
            eq_cur_db: [0.0; EQ_BANDS],
            eq_active: [false; EQ_BANDS],
            eq_smoothing: false,
            preamp_target_lin: 1.0,
            preamp_cur_lin: 1.0,
            preamp_smooth_a_sample: 0.0,
            any_eq_active: false,
        };
        s.set_sample_rate(sample_rate);
        s
    }

    pub fn set_sample_rate(&mut self, sample_rate: f64) {
        let fs = if sample_rate.is_finite() {
            sample_rate.clamp(32000.0, 192000.0)
        } else {
            48000.0
        };
        self.fs = fs;
        self.smooth_a_sb = (-32.0 / (0.020 * fs)).exp();
        self.preamp_smooth_a_sample = (-1.0 / (0.020 * fs)).exp();
        self.redesign_tone_all();
        self.redesign_eq_all();
        self.reset();
    }

    pub fn reset(&mut self) {
        for f in &mut self.tone_filters {
            f.reset();
        }
        for f in &mut self.eq_filters {
            f.reset();
        }
        self.subblock_rem = 0;
    }

    #[inline]
    fn redesign_tone_band(&mut self, idx: usize) {
        let g = self.tone_cur_db[idx];
        match idx {
            0 => self.tone_filters[0].design_low_shelf(TONE_BASS_FC_HZ, TONE_Q, g, self.fs),
            1 => self.tone_filters[1].design_peaking(TONE_MID_FC_HZ, TONE_Q, g, self.fs),
            _ => self.tone_filters[2].design_high_shelf(TONE_TREBLE_FC_HZ, TONE_Q, g, self.fs),
        }
    }

    fn redesign_tone_all(&mut self) {
        for i in 0..3 {
            self.redesign_tone_band(i);
        }
    }

    #[inline]
    fn redesign_eq_band(&mut self, idx: usize) {
        self.eq_filters[idx].design_peaking(EQ_FREQS_HZ[idx], EQ_DEFAULT_Q, self.eq_cur_db[idx], self.fs);
    }

    fn redesign_eq_all(&mut self) {
        for i in 0..EQ_BANDS {
            self.redesign_eq_band(i);
        }
    }

    pub fn set_tone_smoothed(&mut self, bass_db: f64, mid_db: f64, treble_db: f64) {
        self.tone_target_db[0] = clamp_finite(bass_db, -TONE_RANGE_DB, TONE_RANGE_DB);
        self.tone_target_db[1] = clamp_finite(mid_db, -TONE_RANGE_DB, TONE_RANGE_DB);
        self.tone_target_db[2] = clamp_finite(treble_db, -TONE_RANGE_DB, TONE_RANGE_DB);
        self.tone_smoothing = true;
    }

    pub fn set_tone_immediate(&mut self, bass_db: f64, mid_db: f64, treble_db: f64) {
        let vals = [
            clamp_finite(bass_db, -TONE_RANGE_DB, TONE_RANGE_DB),
            clamp_finite(mid_db, -TONE_RANGE_DB, TONE_RANGE_DB),
            clamp_finite(treble_db, -TONE_RANGE_DB, TONE_RANGE_DB),
        ];
        for i in 0..3 {
            self.tone_target_db[i] = vals[i];
            self.tone_cur_db[i] = vals[i];
            let act = vals[i].abs() >= ACTIVE_EPS_DB;
            if act {
                self.redesign_tone_band(i);
            } else {
                self.tone_filters[i].reset();
            }
            self.tone_active[i] = act;
        }
        self.tone_smoothing = false;
    }

    pub fn set_eq15_smoothed(&mut self, enabled: bool, preamp_db: f64, gains_db: &[f64; EQ_BANDS]) {
        self.eq_enabled = enabled;
        let pre = if enabled {
            clamp_finite(preamp_db, EQ_MIN_PREAMP_DB, EQ_MAX_PREAMP_DB)
        } else {
            0.0
        };
        self.preamp_target_lin = db_to_lin(pre);
        for i in 0..EQ_BANDS {
            self.eq_target_db[i] = if enabled {
                clamp_finite(gains_db[i], EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)
            } else {
                0.0
            };
        }
        self.eq_smoothing = true;
        self.any_eq_active = true;
    }

    pub fn set_eq15_immediate(&mut self, enabled: bool, preamp_db: f64, gains_db: &[f64; EQ_BANDS]) {
        self.eq_enabled = enabled;
        let pre = if enabled {
            clamp_finite(preamp_db, EQ_MIN_PREAMP_DB, EQ_MAX_PREAMP_DB)
        } else {
            0.0
        };
        self.preamp_target_lin = db_to_lin(pre);
        self.preamp_cur_lin = self.preamp_target_lin;
        let mut any = (self.preamp_cur_lin - 1.0).abs() > 1e-5;
        for i in 0..EQ_BANDS {
            let g = if enabled {
                clamp_finite(gains_db[i], EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)
            } else {
                0.0
            };
            self.eq_target_db[i] = g;
            self.eq_cur_db[i] = g;
            let act = g.abs() >= ACTIVE_EPS_DB;
            if act {
                self.redesign_eq_band(i);
                any = true;
            } else {
                self.eq_filters[i].reset();
            }
            self.eq_active[i] = act;
        }
        self.eq_smoothing = false;
        self.any_eq_active = any;
    }

    #[inline(always)]
    fn update_subblock(&mut self) {
        let a = self.smooth_a_sb;
        let om = 1.0 - a;

        if self.tone_smoothing {
            let mut still = false;
            for i in 0..3 {
                let tgt = self.tone_target_db[i];
                let cur = self.tone_cur_db[i];
                if (cur - tgt).abs() > SMOOTH_EPS_DB {
                    let next = a * cur + om * tgt;
                    self.tone_cur_db[i] = if (next - tgt).abs() <= SMOOTH_EPS_DB {
                        tgt
                    } else {
                        still = true;
                        next
                    };
                    if self.tone_cur_db[i].abs() >= ACTIVE_EPS_DB || tgt.abs() >= ACTIVE_EPS_DB {
                        self.redesign_tone_band(i);
                        self.tone_active[i] = true;
                    } else {
                        self.tone_filters[i].reset();
                        self.tone_active[i] = false;
                    }
                } else {
                    self.tone_cur_db[i] = tgt;
                    if tgt.abs() < ACTIVE_EPS_DB {
                        if self.tone_active[i] {
                            self.tone_filters[i].reset();
                            self.tone_active[i] = false;
                        }
                    } else {
                        self.tone_active[i] = true;
                    }
                }
            }
            self.tone_smoothing = still;
        }

        if self.eq_smoothing {
            let mut still = (self.preamp_cur_lin - self.preamp_target_lin).abs() > 1e-5;
            let mut any = still || (self.preamp_target_lin - 1.0).abs() > 1e-5;
            for i in 0..EQ_BANDS {
                let tgt = self.eq_target_db[i];
                let cur = self.eq_cur_db[i];
                if (cur - tgt).abs() > SMOOTH_EPS_DB {
                    let next = a * cur + om * tgt;
                    self.eq_cur_db[i] = if (next - tgt).abs() <= SMOOTH_EPS_DB {
                        tgt
                    } else {
                        still = true;
                        next
                    };
                    if self.eq_cur_db[i].abs() >= ACTIVE_EPS_DB || tgt.abs() >= ACTIVE_EPS_DB {
                        self.redesign_eq_band(i);
                        self.eq_active[i] = true;
                        any = true;
                    } else {
                        self.eq_filters[i].reset();
                        self.eq_active[i] = false;
                    }
                } else {
                    self.eq_cur_db[i] = tgt;
                    if tgt.abs() < ACTIVE_EPS_DB {
                        if self.eq_active[i] {
                            self.eq_filters[i].reset();
                            self.eq_active[i] = false;
                        }
                    } else {
                        self.eq_active[i] = true;
                        any = true;
                    }
                }
            }
            self.eq_smoothing = still;
            self.any_eq_active = any;
        }
    }

    #[inline(always)]
    pub fn process(&mut self, x_l: f64, x_r: f64) -> (f64, f64) {
        // Fast-path: skip all tone + 15-band EQ work when flat and idle (0% CPU).
        if !self.tone_smoothing
            && !self.eq_smoothing
            && !self.any_eq_active
            && !self.tone_active[0]
            && !self.tone_active[1]
            && !self.tone_active[2]
        {
            return (x_l, x_r);
        }

        if self.tone_smoothing || self.eq_smoothing {
            if self.subblock_rem == 0 {
                self.subblock_rem = 32;
                self.update_subblock();
            }
            self.subblock_rem -= 1;
            let a = self.preamp_smooth_a_sample;
            self.preamp_cur_lin = a * self.preamp_cur_lin + (1.0 - a) * self.preamp_target_lin;
        }

        let mut sig = [x_l, x_r];

        // Stage 2: Home 3-band tone controls (active whenever non-flat)
        if self.tone_active[0] {
            sig = self.tone_filters[0].process(sig);
        }
        if self.tone_active[1] {
            sig = self.tone_filters[1].process(sig);
        }
        if self.tone_active[2] {
            sig = self.tone_filters[2].process(sig);
        }

        // Stage 3: 15-band ISO 266 peaking Graphic EQ + preamp
        if self.any_eq_active {
            sig[0] *= self.preamp_cur_lin;
            sig[1] *= self.preamp_cur_lin;
            for i in 0..EQ_BANDS {
                if self.eq_active[i] {
                    sig = self.eq_filters[i].process(sig);
                }
            }
        }

        (sig[0], sig[1])
    }
}
