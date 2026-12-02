//! Clipboard history kept by a keyboard: recent text clips, newest first, with pins and expiry.
//! Platforms decide what may be recorded (sensitive clips, private fields) and where it is stored.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Clip {
    pub text: String,
    /// Milliseconds since the Unix epoch when the text was last copied.
    pub time: u64,
    #[serde(default)]
    pub pinned: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ClipboardHistory {
    pub clips: Vec<Clip>,
}

/// Unpinned clips kept at most.
pub const MAX_UNPINNED: usize = 25;
pub const MAX_PINNED: usize = 50;
/// Longer text is not kept: history is for snippets, and the store stays small.
pub const MAX_CLIP_CHARS: usize = 5000;

impl ClipboardHistory {
    /// Parses a stored history; anything unreadable starts an empty one.
    pub fn from_json(json: &str) -> Self {
        serde_json::from_str(json).unwrap_or_default()
    }

    pub fn to_json(&self) -> String {
        serde_json::to_string(self).unwrap_or_else(|_| "{\"clips\":[]}".into())
    }

    /// Records copied text at the front. Copying a kept text again moves it up and keeps its pin.
    /// Blank or overlong text is ignored. Returns whether the history changed.
    pub fn add(&mut self, text: &str, now: u64) -> bool {
        if text.trim().is_empty() || text.chars().count() > MAX_CLIP_CHARS {
            return false;
        }
        let pinned = match self.clips.iter().position(|c| c.text == text) {
            Some(i) => self.clips.remove(i).pinned,
            None => false,
        };
        self.clips.insert(0, Clip { text: text.to_string(), time: now, pinned });
        self.trim();
        true
    }

    pub fn set_pinned(&mut self, text: &str, pinned: bool) -> bool {
        let pins = self.clips.iter().filter(|c| c.pinned).count();
        let Some(clip) = self.clips.iter_mut().find(|c| c.text == text) else {
            return false;
        };
        if clip.pinned == pinned || (pinned && pins >= MAX_PINNED) {
            return false;
        }
        clip.pinned = pinned;
        true
    }

    pub fn remove(&mut self, text: &str) -> bool {
        let before = self.clips.len();
        self.clips.retain(|c| c.text != text);
        before != self.clips.len()
    }

    /// "Clear all" keeps pinned clips, as pinning promises.
    pub fn clear_unpinned(&mut self) -> bool {
        let before = self.clips.len();
        self.clips.retain(|c| c.pinned);
        before != self.clips.len()
    }

    /// Drops unpinned clips older than `max_age_ms` (and any from the future, after a clock change).
    pub fn expire(&mut self, now: u64, max_age_ms: u64) -> bool {
        let before = self.clips.len();
        self.clips
            .retain(|c| c.pinned || (c.time <= now && now - c.time <= max_age_ms));
        before != self.clips.len()
    }

    /// Clips whose text contains every word of `query`, ignoring case; pinned clips first.
    pub fn search(&self, query: &str) -> Vec<&Clip> {
        let query = query.to_lowercase();
        let terms: Vec<&str> = query.split_whitespace().collect();
        let mut found: Vec<&Clip> = self
            .clips
            .iter()
            .filter(|c| {
                let text = c.text.to_lowercase();
                terms.iter().all(|t| text.contains(t))
            })
            .collect();
        found.sort_by_key(|c| !c.pinned);
        found
    }

    fn trim(&mut self) {
        let mut unpinned = 0;
        self.clips.retain(|c| {
            if c.pinned {
                return true;
            }
            unpinned += 1;
            unpinned <= MAX_UNPINNED
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn texts(h: &ClipboardHistory) -> Vec<&str> {
        h.clips.iter().map(|c| c.text.as_str()).collect()
    }

    #[test]
    fn newest_copy_comes_first_and_repeats_move_up_keeping_the_pin() {
        let mut h = ClipboardHistory::default();
        h.add("one", 1);
        h.add("two", 2);
        h.set_pinned("one", true);
        assert!(h.add("one", 3));
        assert_eq!(texts(&h), ["one", "two"]);
        assert_eq!(h.clips[0], Clip { text: "one".into(), time: 3, pinned: true });
    }

    #[test]
    fn blank_and_overlong_text_is_not_recorded() {
        let mut h = ClipboardHistory::default();
        assert!(!h.add("  \n", 1));
        assert!(!h.add(&"x".repeat(MAX_CLIP_CHARS + 1), 1));
        assert!(h.add(&"👩‍💻".repeat(10), 1));
        assert_eq!(h.clips.len(), 1);
    }

    #[test]
    fn only_unpinned_clips_are_capped() {
        let mut h = ClipboardHistory::default();
        h.add("keep", 0);
        h.set_pinned("keep", true);
        for n in 1..=MAX_UNPINNED + 3 {
            h.add(&format!("c{n}"), n as u64);
        }
        assert_eq!(h.clips.len(), MAX_UNPINNED + 1);
        assert!(h.clips.iter().any(|c| c.text == "keep"));
        assert!(!h.clips.iter().any(|c| c.text == "c3"));
        assert!(h.clips.iter().any(|c| c.text == "c4"));
    }

    #[test]
    fn clear_all_keeps_pins_and_delete_removes_one() {
        let mut h = ClipboardHistory::default();
        for t in ["a", "b", "c"] {
            h.add(t, 1);
        }
        h.set_pinned("b", true);
        assert!(h.remove("c"));
        assert!(!h.remove("missing"));
        assert!(h.clear_unpinned());
        assert_eq!(texts(&h), ["b"]);
        assert!(h.set_pinned("b", false));
        assert!(h.clear_unpinned());
        assert!(h.clips.is_empty());
    }

    #[test]
    fn expiry_spares_pins_and_drops_future_times() {
        let mut h = ClipboardHistory::default();
        h.add("old", 1_000);
        h.add("pinned old", 1_000);
        h.set_pinned("pinned old", true);
        h.add("fresh", 9_000);
        h.add("future", 99_000);
        assert!(h.expire(10_000, 5_000));
        assert_eq!(texts(&h), ["fresh", "pinned old"]);
        assert!(!h.expire(10_000, 5_000));
        assert!(h.expire(14_001, 5_000));
        assert_eq!(texts(&h), ["pinned old"]);
    }

    #[test]
    fn search_needs_every_word_and_lists_pins_first() {
        let mut h = ClipboardHistory::default();
        h.add("Meet at the Station", 1);
        h.add("station road 12", 2);
        h.add("ভাষা আন্দোলন", 3);
        h.set_pinned("Meet at the Station", true);
        let found: Vec<&str> = h.search("STATION").iter().map(|c| c.text.as_str()).collect();
        assert_eq!(found, ["Meet at the Station", "station road 12"]);
        let found: Vec<&str> = h.search("road station").iter().map(|c| c.text.as_str()).collect();
        assert_eq!(found, ["station road 12"]);
        assert_eq!(h.search("ভাষা")[0].text, "ভাষা আন্দোলন");
        assert_eq!(h.search("").len(), 3);
    }

    #[test]
    fn stored_json_round_trips_and_garbage_starts_empty() {
        let mut h = ClipboardHistory::default();
        h.add("a\"b\nc", 5);
        h.set_pinned("a\"b\nc", true);
        assert_eq!(ClipboardHistory::from_json(&h.to_json()), h);
        assert_eq!(ClipboardHistory::from_json("not json"), ClipboardHistory::default());
        assert!(!ClipboardHistory::from_json(r#"{"clips":[{"text":"x","time":1}]}"#).clips[0].pinned);
    }
}
