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
fn distance(a: Point, b: Point) -> f64 {
    (a.0 - b.0).hypot(a.1 - b.1)
}
fn resample(points: &[Point], count: usize) -> Vec<Point> {
    let length: f64 = points.windows(2).map(|w| distance(w[0], w[1])).sum();
    if length < 0.001 {
        return vec![points[0]; count];
    }
    let mut result = vec![points[0]];
    let mut segment = 1;
    let mut traversed = 0.;
    for i in 1..count {
        let target = length * i as f64 / (count - 1) as f64;
        while segment + 1 < points.len()
            && traversed + distance(points[segment - 1], points[segment]) < target
        {
            traversed += distance(points[segment - 1], points[segment]);
            segment += 1;
        }
        let a = points[segment - 1];
        let b = points[segment];
        let t = ((target - traversed) / distance(a, b).max(0.001)).clamp(0., 1.);
        result.push((a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t));
    }
    result
}
fn shape(a: &[Point], b: &[Point], unit: f64) -> f64 {
    // Banded dynamic time warping permits uneven finger speed and small corner overshoots.
    let n = a.len();
    let mut previous = vec![f64::INFINITY; n + 1];
    previous[0] = 0.;
    for (i, p) in a.iter().enumerate() {
        let mut next = vec![f64::INFINITY; n + 1];
        for j in i.saturating_sub(5)..(i + 6).min(n) {
            let d = distance(*p, b[j]) / unit;
            next[j + 1] = d * d + previous[j].min(previous[j + 1]).min(next[j]);
        }
        previous = next;
    }
    previous[n] / n as f64
}
pub(crate) fn decode(words: &[GestureWord], r: &GestureRequest) -> GestureResult {
    let mut out = GestureResult::default();
    if r.points.len() < 2
        || r.points.len() > 2048
        || r.keys.is_empty()
        || r.keys.len() > 128
        || r.limit == 0
        || !r.sensitivity.is_finite()
        || !(0.5..=1.5).contains(&r.sensitivity)
    {
        return out;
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
        return out;
    }
    let duration = r
        .points
        .last()
        .unwrap()
        .time_ms
        .saturating_sub(r.points[0].time_ms);
    if !(40..=10_000).contains(&duration) {
        return out;
    }
    let mut centers = HashMap::new();
    let unit = r.keys.iter().map(|k| k.width.min(k.height)).sum::<f64>() / r.keys.len() as f64;
    if !unit.is_finite() || unit < 0.001 {
        return out;
    }
    for k in &r.keys {
        if let Some(c) = k
            .text
            .to_lowercase()
            .chars()
            .next()
            .filter(|_| k.text.chars().count() == 1)
        {
            if c.is_ascii_alphabetic() {
                centers.insert(c, (k.x + k.width / 2., k.y + k.height / 2.));
            }
        }
    }
    let points: Vec<_> = r.points.iter().map(|p| (p.x, p.y)).collect();
    let first = points[0];
    let last = *points.last().unwrap();
    let travel: f64 = points.windows(2).map(|w| distance(w[0], w[1])).sum();
    if travel < unit * 1.2 {
        return out;
    }
    // Far outside the active letter geometry is a cancellation, not a guessed word.
    if points
        .iter()
        .any(|p| centers.values().all(|c| distance(*p, *c) > unit * 2.5))
    {
        return out;
    }
    for p in &points {
        if let Some((c, _)) = centers
            .iter()
            .map(|(c, k)| (c, distance(*p, *k)))
            .min_by(|a, b| a.1.total_cmp(&b.1).then(a.0.cmp(b.0)))
        {
            if !out.raw.ends_with(*c) && out.raw.len() < 64 {
                out.raw.push(*c);
            }
        }
    }
    let observed = resample(&points, 32);
    let mut best: HashMap<String, f64> = HashMap::new();
    for w in words {
        if r.block_offensive && w.offensive {
            continue;
        }
        let Some(start_key) = w.reading.chars().next().and_then(|c| centers.get(&c)) else {
            continue;
        };
        let Some(end_key) = w.reading.chars().next_back().and_then(|c| centers.get(&c)) else {
            continue;
        };
        let start = distance(first, *start_key) / unit;
        let end = distance(last, *end_key) / unit;
        if start > 1.15 * r.sensitivity || end > 1.15 * r.sensitivity {
            continue;
        }
        let mut path = vec![];
        for c in w.reading.chars() {
            let Some(p) = centers.get(&c) else {
                path.clear();
                break;
            };
            // Double letters normally have no separate motion; the dictionary restores them.
            if path.last() != Some(p) {
                path.push(*p);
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
        let error = shape(&observed, &resample(&path, 32), unit);
        if error > 0.9 * r.sensitivity {
            continue;
        }
        let score = error * 5. + (start * start + end * end) * 1.5 + ratio.ln().abs() * 0.5
            - (w.count.max(1) as f64).ln() * 0.035;
        let old = best.entry(w.text.clone()).or_insert(f64::INFINITY);
        *old = old.min(score);
    }
    let mut candidates: Vec<_> = best
        .into_iter()
        .map(|(text, score)| GestureCandidate { text, score })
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
    out
}
