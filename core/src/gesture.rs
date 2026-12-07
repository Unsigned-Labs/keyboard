//! Offline, dictionary-constrained gesture matching. Coordinates are caller-owned active key
//! rectangles, never a fixed keyboard. No strokes or editor data are retained by the engine.
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct GestureKey {
    pub text: String,
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct StrokePoint {
    pub x: f64,
    pub y: f64,
    pub time_ms: u64,
}
#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum GestureCase {
    #[default]
    Lower,
    Title,
    Upper,
}
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct GestureRequest {
    pub keys: Vec<GestureKey>,
    pub points: Vec<StrokePoint>,
    pub limit: usize,
    pub sensitivity: f64,
    #[serde(default)]
    pub case: GestureCase,
    #[serde(default = "block_default")]
    pub block_offensive: bool,
}
fn block_default() -> bool {
    true
}
#[derive(Clone, Debug, Serialize)]
pub struct GestureCandidate {
    pub text: String,
    pub score: f64,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum CancelReason {
    InvalidRequest,
    InvalidGeometry,
    DurationOutOfRange,
    StrokeTooShort,
    OutOfBounds,
}
#[derive(Clone, Debug)]
pub enum GestureOutcome {
    Cancelled(CancelReason),
    Decoded(GestureResult),
}

impl GestureOutcome {
    pub fn into_result(self) -> GestureResult {
        match self {
            Self::Cancelled(_) => GestureResult::default(),
            Self::Decoded(result) => result,
        }
    }
}
#[derive(Clone, Debug, Default, Serialize)]
pub struct GestureResult {
    pub candidates: Vec<GestureCandidate>,
    pub raw: String,
}
pub(crate) struct GestureWord {
    pub text: String,
    pub reading: String,
    pub count: u64,
    pub offensive: bool,
}
type Point = (f64, f64);
const RESAMPLE_N: usize = 32;

#[inline]
fn distance_sq(a: Point, b: Point) -> f64 {
    let dx = a.0 - b.0;
    let dy = a.1 - b.1;
    dx * dx + dy * dy
}

#[inline]
fn distance(a: Point, b: Point) -> f64 {
    (a.0 - b.0).hypot(a.1 - b.1)
}

#[inline]
fn center_of(centers: &[Option<Point>; 26], c: char) -> Option<Point> {
    if c.is_ascii_lowercase() {
        centers[(c as u8 - b'a') as usize]
    } else {
        None
    }
}

fn resample_into(points: &[Point], out: &mut [Point; RESAMPLE_N]) {
    let length: f64 = points.windows(2).map(|w| distance(w[0], w[1])).sum();
    if length < 0.001 {
        out.fill(points[0]);
        return;
    }
    out[0] = points[0];
    let mut segment = 1;
    let mut traversed = 0.;
    let mut seg_len = distance(points[0], points[1]);
    for (i, slot) in out.iter_mut().enumerate().skip(1) {
        let target = length * i as f64 / (RESAMPLE_N - 1) as f64;
        while segment + 1 < points.len() && traversed + seg_len < target {
            traversed += seg_len;
            segment += 1;
            seg_len = distance(points[segment - 1], points[segment]);
        }
        let a = points[segment - 1];
        let b = points[segment];
        let t = ((target - traversed) / seg_len.max(0.001)).clamp(0., 1.);
        *slot = (a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t);
    }
}

fn shape(a: &[Point; RESAMPLE_N], b: &[Point; RESAMPLE_N], inv_unit_sq: f64) -> f64 {
    // Banded dynamic time warping permits uneven finger speed and small corner overshoots.
    let mut previous = [f64::INFINITY; RESAMPLE_N + 1];
    let mut next = [f64::INFINITY; RESAMPLE_N + 1];
    previous[0] = 0.;
    for (i, p) in a.iter().enumerate() {
        next.fill(f64::INFINITY);
        for j in i.saturating_sub(5)..(i + 6).min(RESAMPLE_N) {
            let d_sq = distance_sq(*p, b[j]) * inv_unit_sq;
            next[j + 1] = d_sq + previous[j].min(previous[j + 1]).min(next[j]);
        }
        std::mem::swap(&mut previous, &mut next);
    }
    previous[RESAMPLE_N] / RESAMPLE_N as f64
}

pub(crate) fn decode(words: &[GestureWord], r: &GestureRequest) -> GestureResult {
    match decode_outcome(words, r) {
        GestureOutcome::Decoded(result) => result,
        GestureOutcome::Cancelled(_) => GestureResult::default(),
    }
}

pub(crate) fn decode_outcome(words: &[GestureWord], r: &GestureRequest) -> GestureOutcome {
    if r.points.len() < 2
        || r.points.len() > 2048
        || r.keys.is_empty()
        || r.keys.len() > 128
        || r.limit == 0
        || !r.sensitivity.is_finite()
        || !(0.5..=1.5).contains(&r.sensitivity)
    {
        return GestureOutcome::Cancelled(CancelReason::InvalidRequest);
    }
    if r.keys.iter().any(|k| {
        ![k.x, k.y, k.width, k.height].iter().all(|v| v.is_finite())
            || k.width <= 0.
            || k.height <= 0.
    }) || r
        .points
        .iter()
        .any(|p| !p.x.is_finite() || !p.y.is_finite())
        || r.points.windows(2).any(|p| p[1].time_ms < p[0].time_ms)
    {
        return GestureOutcome::Cancelled(CancelReason::InvalidGeometry);
    }
    let [first_stroke, .., last_stroke] = r.points.as_slice() else {
        return GestureOutcome::Cancelled(CancelReason::InvalidRequest);
    };
    let duration = last_stroke.time_ms.saturating_sub(first_stroke.time_ms);
    if !(40..=10_000).contains(&duration) {
        return GestureOutcome::Cancelled(CancelReason::DurationOutOfRange);
    }
    let mut centers: [Option<Point>; 26] = [None; 26];
    let unit = r.keys.iter().map(|k| k.width.min(k.height)).sum::<f64>() / r.keys.len() as f64;
    if !unit.is_finite() || unit < 0.001 {
        return GestureOutcome::Cancelled(CancelReason::InvalidGeometry);
    }
    for k in &r.keys {
        if let Some(c) = k
            .text
            .to_lowercase()
            .chars()
            .next()
            .filter(|_| k.text.chars().count() == 1)
        {
            if c.is_ascii_lowercase() {
                centers[(c as u8 - b'a') as usize] =
                    Some((k.x + k.width / 2., k.y + k.height / 2.));
            }
        }
    }
    let points: Vec<Point> = r.points.iter().map(|p| (p.x, p.y)).collect();
    let first = (first_stroke.x, first_stroke.y);
    let last = (last_stroke.x, last_stroke.y);
    let travel: f64 = points.windows(2).map(|w| distance(w[0], w[1])).sum();
    if travel < unit * 1.2 {
        return GestureOutcome::Cancelled(CancelReason::StrokeTooShort);
    }
    // Far outside the active letter geometry is a cancellation, not a guessed word.
    let out_of_bounds_sq = (unit * 2.5) * (unit * 2.5);
    if points.iter().any(|p| {
        centers
            .iter()
            .flatten()
            .all(|c| distance_sq(*p, *c) > out_of_bounds_sq)
    }) {
        return GestureOutcome::Cancelled(CancelReason::OutOfBounds);
    }
    let mut out = GestureResult::default();
    for p in &points {
        let mut nearest: Option<(char, f64)> = None;
        for (idx, center) in centers.iter().enumerate() {
            let Some(k) = center else { continue };
            let d_sq = distance_sq(*p, *k);
            let c = (b'a' + idx as u8) as char;
            if nearest.is_none_or(|(_, best_d)| d_sq < best_d) {
                nearest = Some((c, d_sq));
            }
        }
        if let Some((c, _)) = nearest {
            if !out.raw.ends_with(c) && out.raw.len() < 64 {
                out.raw.push(c);
            }
        }
    }
    let mut observed = [(0.0, 0.0); RESAMPLE_N];
    resample_into(&points, &mut observed);
    let inv_unit_sq = 1.0 / (unit * unit);
    let max_end_sq = (1.15 * r.sensitivity) * (1.15 * r.sensitivity);
    let mut best: HashMap<&str, f64> = HashMap::new();
    let mut path: Vec<Point> = Vec::with_capacity(32);
    let mut ideal = [(0.0, 0.0); RESAMPLE_N];
    for w in words {
        if r.block_offensive && w.offensive {
            continue;
        }
        let Some(start_key) = w.reading.chars().next().and_then(|c| center_of(&centers, c)) else {
            continue;
        };
        let Some(end_key) = w
            .reading
            .chars()
            .next_back()
            .and_then(|c| center_of(&centers, c))
        else {
            continue;
        };
        let start_sq = distance_sq(first, start_key) * inv_unit_sq;
        let end_sq = distance_sq(last, end_key) * inv_unit_sq;
        if start_sq > max_end_sq || end_sq > max_end_sq {
            continue;
        }
        path.clear();
        for c in w.reading.chars() {
            let Some(p) = center_of(&centers, c) else {
                path.clear();
                break;
            };
            // Double letters normally have no separate motion; the dictionary restores them.
            if path.last() != Some(&p) {
                path.push(p);
            }
        }
        if path.len() < 2 {
            continue;
        }
        let ideal_length: f64 = path.windows(2).map(|p| distance(p[0], p[1])).sum();
        let ratio = travel / ideal_length.max(unit);
        if !(0.45..=2.2).contains(&ratio) {
            continue;
        }
        resample_into(&path, &mut ideal);
        let error = shape(&observed, &ideal, inv_unit_sq);
        if error > 0.9 * r.sensitivity {
            continue;
        }
        let score = error * 5. + (start_sq + end_sq) * 1.5 + ratio.ln().abs() * 0.5
            - (w.count.max(1) as f64).ln() * 0.035;
        let old = best.entry(w.text.as_str()).or_insert(f64::INFINITY);
        *old = old.min(score);
    }
    let mut candidates: Vec<_> = best
        .into_iter()
        .map(|(text, score)| GestureCandidate {
            text: text.to_string(),
            score,
        })
        .collect();
    candidates.sort_by(|a, b| a.score.total_cmp(&b.score).then(a.text.cmp(&b.text)));
    candidates.truncate(r.limit.min(12));
    for c in &mut candidates {
        c.text = match r.case {
            GestureCase::Lower => c.text.clone(),
            GestureCase::Upper => c.text.to_uppercase(),
            GestureCase::Title => {
                let mut chars = c.text.chars();
                chars
                    .next()
                    .map(|f| f.to_uppercase().collect::<String>() + chars.as_str())
                    .unwrap_or_default()
            }
        };
    }
    out.candidates = candidates;
    GestureOutcome::Decoded(out)
}
