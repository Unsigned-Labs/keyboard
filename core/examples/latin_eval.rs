//! Drive the engine's Latin suggestions from a script (tools/eval-romanized.py).
//!
//!     cargo run --release --example latin_eval -- <pack dir> [<pack dir> ...]
//!
//! Loads every pack directory given (a directory with pack.json, or a directory of them), then
//! answers one JSON request per stdin line with one JSON line:
//! `{"op":"compose","method":…,"typed":…,"limit":4}` -> suggestion strip,
//! `{"op":"correct","method":…,"typed":…}` -> Space correction or null,
//! `{"op":"next","method":…,"previous":…,"limit":4}` -> next-word suggestions,
//! `{"op":"known","method":…,"typed":…}` -> whether the method's word list has the word,
//! `{"op":"candidates","method":…,"typed":…,"limit":8}` -> a phonetic style's candidates (texts),
//! `{"op":"phonetic_correct","method":…,"typed":…}` -> a phonetic style's Space correction or null,
//! `{"op":"convert","method":…,"typed":…}` -> what typing the text and Space commits.
//! Used by tools/eval-romanized.py, tools/eval-language-data.py and tools/eval-phonetic-typing.py.

use std::io::{BufRead, Write};
use std::path::Path;

use serde_json::{json, Value};
use transliterator::format::container::write_zip;
use transliterator::format::{Manifest, MANIFEST};
use transliterator::PackStore;

fn zip_dir(dir: &Path) -> Vec<u8> {
    let manifest_bytes = std::fs::read(dir.join(MANIFEST)).unwrap_or_else(|e| panic!("{}: {e}", dir.display()));
    let manifest: Manifest = serde_json::from_slice(&manifest_bytes).unwrap();
    let mut files = vec![(MANIFEST.to_string(), manifest_bytes)];
    for file in &manifest.files {
        files.push((file.path.clone(), std::fs::read(dir.join(&file.path)).unwrap()));
    }
    write_zip(&files).unwrap()
}

fn load(store: &mut PackStore, path: &Path) {
    if path.join(MANIFEST).is_file() {
        store.load(&zip_dir(path)).unwrap_or_else(|e| panic!("{}: {e}", path.display()));
        return;
    }
    let mut dirs: Vec<_> = std::fs::read_dir(path).unwrap().filter_map(|e| e.ok()).map(|e| e.path()).collect();
    dirs.sort();
    for dir in dirs.into_iter().filter(|d| d.join(MANIFEST).is_file()) {
        store.load(&zip_dir(&dir)).unwrap_or_else(|e| panic!("{}: {e}", dir.display()));
    }
}

fn main() {
    let mut store = PackStore::new();
    for arg in std::env::args().skip(1) {
        load(&mut store, Path::new(&arg));
    }
    let stdout = std::io::stdout();
    let mut out = stdout.lock();
    for line in std::io::stdin().lock().lines() {
        let request: Value = serde_json::from_str(&line.unwrap()).expect("one JSON request per line");
        let text = |name: &str| request[name].as_str().unwrap_or_default().to_string();
        let limit = request["limit"].as_u64().unwrap_or(4) as usize;
        let answer = match request["op"].as_str() {
            Some("compose") => json!(store.latin_compose(&text("method"), &text("typed"), limit)),
            Some("correct") => json!(store.latin_correction(&text("method"), &text("typed"))),
            Some("next") => json!(store.next_words(&text("method"), &text("previous"), &[], limit)),
            Some("candidates") => {
                json!(store.candidates(&text("method"), &text("typed"), limit).into_iter().map(|c| c.text).collect::<Vec<_>>())
            }
            Some("phonetic_correct") => json!(store.phonetic_correction(&text("method"), &text("typed"))),
            Some("convert") => json!(store.convert(&text("method"), &text("typed"))),
            Some("known") => {
                let typed = text("typed").to_lowercase();
                json!(store.latin_predictions(&text("method"), &typed, 1).first() == Some(&typed))
            }
            other => panic!("unknown op {other:?}"),
        };
        writeln!(out, "{answer}").unwrap();
        out.flush().unwrap();
    }
}
