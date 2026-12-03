//! The Unsigned Keyboard engine for Linux: a line-based backend for the IBus wrapper
//! (ibus-engine-unsigned.py) and the pack/settings manager command line.
//!
//! Packs are files:
//! - bundled: `index.json` and pack ZIPs written by `packtool build --platform linux`, in
//!   /usr/share/unsigned-keyboard/packs (or the colon-separated dirs in
//!   $UNSIGNED_KEYBOARD_PACKS);
//! - imported: `*.zip` in ~/.local/share/unsigned-keyboard/packs;
//! - the user's changes: ~/.local/share/unsigned-keyboard/state.json (removed, disabled);
//! - settings & learned pairs: ~/.local/share/unsigned-keyboard/{settings,learned}.json.
//!
//! Every IBus engine is one installed hardware-keyboard typing method (phonetic or Romanized
//! Latin / English), listed from the packs in use (`--ibus-xml`), so installing or removing a
//! pack adds or removes engines.
//!
//! Pack commands: `ibus-engine-unsigned packs [list | import <file> [--yes] | disable <id> |
//! enable <id> | remove <id> | restore <id>]`.
//! Settings commands: `ibus-engine-unsigned settings [show | set <autocorrect|next_word|incognito>
//! <on|off> | clear-learned]`.
//!
//! Backend commands, one per line on stdin, one reply line each:
//!   LIST                       → INPUT_METHODS <json array of {id, name, short_label, language, style}>
//!   SET_INPUT_METHOD <id>      → OK | ERROR <reason>
//!   CANDIDATES <text>          → CANDIDATES <json array of {text, kind}>, best first
//!   CORRECT <text>             → CORRECTION <word> | CORRECTION
//!   NEXT_WORDS <prev>          → NEXT_WORDS <json array of strings>
//!   LEARN <prev>\t<word>       → OK
//!   SETTINGS                   → SETTINGS <json object>
//!   SET_SETTING <key> <on|off> → OK | ERROR <reason>
//!   TRANSLITERATE <text>       → RESULT <text>
//!   RELOAD                     → OK <number of packs in use>
//!   QUIT

use std::collections::BTreeMap;
use std::io::{self, BufRead, Write};
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use transliterator::format::index::Index;
use transliterator::format::{Payload, ResourceKind};
use transliterator::Engine;

mod companion;

const SYSTEM_PACKS: &str = "/usr/share/unsigned-keyboard/packs";
const CANDIDATE_LIMIT: usize = 9;
const MAX_LEARNED_PREV: usize = 300;
const MAX_LEARNED_NEXT: usize = 16;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
struct Settings {
    #[serde(default = "default_true")]
    autocorrect: bool,
    #[serde(default = "default_true")]
    next_word: bool,
    #[serde(default)]
    incognito: bool,
}

fn default_true() -> bool {
    true
}

impl Default for Settings {
    fn default() -> Self {
        Self { autocorrect: true, next_word: true, incognito: false }
    }
}

/// method_id -> prev_word_lower -> next_word -> count
type LearnedStore = BTreeMap<String, BTreeMap<String, BTreeMap<String, u32>>>;

fn bundled_dirs() -> Vec<PathBuf> {
    match std::env::var("UNSIGNED_KEYBOARD_PACKS") {
        Ok(v) => v.split(':').filter(|s| !s.is_empty()).map(PathBuf::from).collect(),
        Err(_) => vec![user_dir().join("bundled-packs"), PathBuf::from(SYSTEM_PACKS)],
    }
}

fn user_dir() -> PathBuf {
    let data = std::env::var_os("XDG_DATA_HOME")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".local/share")))
        .unwrap_or_else(|| PathBuf::from("."));
    data.join("unsigned-keyboard")
}

fn imported_dir() -> PathBuf {
    user_dir().join("packs")
}

fn state_file() -> PathBuf {
    user_dir().join("state.json")
}

fn settings_file() -> PathBuf {
    user_dir().join("settings.json")
}

fn learned_file() -> PathBuf {
    user_dir().join("learned.json")
}

fn load_settings() -> Settings {
    std::fs::read_to_string(settings_file())
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn save_settings(settings: &Settings) -> io::Result<()> {
    std::fs::create_dir_all(user_dir())?;
    let json = serde_json::to_string_pretty(settings).unwrap();
    std::fs::write(settings_file(), format!("{json}\n"))
}

fn load_learned() -> LearnedStore {
    std::fs::read_to_string(learned_file())
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn save_learned(learned: &LearnedStore) -> io::Result<()> {
    std::fs::create_dir_all(user_dir())?;
    let json = serde_json::to_string(learned).unwrap();
    std::fs::write(learned_file(), json)
}

fn record_learned(store: &mut LearnedStore, method: &str, prev: &str, word: &str) {
    let prev = prev.trim().to_lowercase();
    let word = word.trim();
    if prev.is_empty() || word.is_empty() || word.chars().count() > 40 {
        return;
    }
    let by_method = store.entry(method.to_string()).or_default();
    if !by_method.contains_key(&prev) && by_method.len() >= MAX_LEARNED_PREV {
        if let Some(first_key) = by_method.keys().next().cloned() {
            by_method.remove(&first_key);
        }
    }
    let followers = by_method.entry(prev).or_default();
    let count = followers.entry(word.to_string()).or_insert(0);
    *count = count.saturating_add(1).min(1000);
    if followers.len() > MAX_LEARNED_NEXT {
        let mut ranked: Vec<(String, u32)> = followers.iter().map(|(k, v)| (k.clone(), *v)).collect();
        ranked.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        ranked.truncate(MAX_LEARNED_NEXT);
        *followers = ranked.into_iter().collect();
    }
}

fn learned_pairs(store: &LearnedStore, method: &str, prev: &str) -> Vec<(String, u32)> {
    let key = prev.trim().to_lowercase();
    store
        .get(method)
        .and_then(|m| m.get(&key))
        .map(|f| f.iter().map(|(w, c)| (w.clone(), *c)).collect())
        .unwrap_or_default()
}

/// Index of the first bundled dir that has one (for the default input method).
fn read_index(dir: &Path) -> Option<Index> {
    serde_json::from_slice(&std::fs::read(dir.join("index.json")).ok()?).ok()
}

fn load_from(dirs: &[PathBuf], imported: Option<&Path>, state_path: Option<&Path>) -> (Engine, Option<String>) {
    let mut engine = Engine::new();
    let mut default = None;
    let mut loaded_any_index = false;
    for dir in dirs {
        let Some(index) = read_index(dir) else {
            continue;
        };
        loaded_any_index = true;
        default.get_or_insert(index.default_input_method.clone());
        for entry in &index.packs {
            match std::fs::read(dir.join(&entry.file)) {
                Ok(bytes) => {
                    if let Err(e) = engine.add_bundled(bytes, entry.removable) {
                        eprintln!("{}: {e}", entry.file);
                    }
                }
                Err(e) => eprintln!("{}: {e}", entry.file),
            }
        }
    }
    if !loaded_any_index && !dirs.is_empty() {
        eprintln!("{}: no index.json", dirs[0].display());
    }
    if let Some(dir) = imported {
        if let Ok(entries) = std::fs::read_dir(dir) {
            let mut files: Vec<PathBuf> = entries
                .flatten()
                .map(|e| e.path())
                .filter(|p| p.extension().is_some_and(|e| e == "zip"))
                .collect();
            files.sort();
            for file in files {
                match std::fs::read(&file).map(|b| engine.add_imported(b)) {
                    Ok(Ok(_)) => {}
                    Ok(Err(e)) => eprintln!("{}: {e}", file.display()),
                    Err(e) => eprintln!("{}: {e}", file.display()),
                }
            }
        }
    }
    if let Some(path) = state_path {
        if let Ok(state) = std::fs::read_to_string(path) {
            if let Err(e) = engine.set_state(&state) {
                eprintln!("{e}");
            }
        }
    }
    engine.rebuild();
    (engine, default)
}

fn load() -> (Engine, Option<String>) {
    load_from(&bundled_dirs(), Some(&imported_dir()), Some(&state_file()))
}

fn method_style(engine: &Engine, id: &str) -> Option<&'static str> {
    let pack = engine.store().get(id)?;
    let Payload::InputMethod(m) = &pack.payload else { return None };
    if m.transliteration.is_some() {
        Some("phonetic")
    } else if pack.manifest.script.as_deref().is_some_and(|s| s.eq_ignore_ascii_case("Latn")) {
        Some("latin")
    } else {
        None
    }
}

/// Hardware-keyboard typing methods (phonetic and Latin/Romanized).
fn input_methods(engine: &Engine) -> Vec<serde_json::Value> {
    let store = engine.store();
    let mut items: Vec<(u8, String, serde_json::Value)> = store
        .list()
        .into_iter()
        .filter(|p| p.kind == ResourceKind::InputMethod)
        .filter_map(|p| {
            let pack = store.get(&p.id)?;
            let Payload::InputMethod(m) = &pack.payload else { return None };
            let style = method_style(engine, &p.id)?;
            let rank = if style == "phonetic" {
                0
            } else if pack.manifest.language.as_deref() == Some("en") {
                2
            } else {
                1
            };
            Some((
                rank,
                p.id.clone(),
                serde_json::json!({
                    "id": p.id,
                    "name": m.name,
                    "short_label": m.short_label,
                    "language": pack.manifest.language,
                    "style": style,
                }),
            ))
        })
        .collect();
    items.sort_by(|a, b| a.0.cmp(&b.0).then_with(|| a.1.cmp(&b.1)));
    items.into_iter().map(|(_, _, v)| v).collect()
}

fn xml_escape(text: &str) -> String {
    text.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}

/// `<engines>` for IBus: one engine per typing method, named `unsigned:<pack id>`.
fn ibus_engines_xml(engine: &Engine) -> String {
    let mut xml = String::from("<engines>\n");
    for im in input_methods(engine) {
        let id = im["id"].as_str().unwrap_or_default();
        let name = im["name"].as_str().unwrap_or(id);
        let style = im["style"].as_str().unwrap_or("phonetic");
        let display = if style == "latin" && im["language"].as_str() != Some("en") && !name.to_lowercase().contains("latin") {
            format!("{name} Latin")
        } else {
            name.to_string()
        };
        xml.push_str(&format!(
            "  <engine>\n    <name>unsigned:{}</name>\n    <language>{}</language>\n    <license>MIT</license>\n    <author>Unsigned Labs</author>\n    <icon>input-keyboard</icon>\n    <layout>us</layout>\n    <longname>{} (Unsigned)</longname>\n    <description>{}</description>\n    <symbol>{}</symbol>\n    <rank>50</rank>\n  </engine>\n",
            xml_escape(id),
            xml_escape(im["language"].as_str().unwrap_or("")),
            xml_escape(&display),
            xml_escape(id),
            xml_escape(im["short_label"].as_str().unwrap_or("")),
        ));
    }
    xml.push_str("</engines>\n");
    xml
}

fn save_state(engine: &Engine) -> io::Result<()> {
    std::fs::create_dir_all(user_dir())?;
    std::fs::write(state_file(), engine.state())
}

fn file_name(id: &str) -> String {
    format!("{id}.zip")
}

fn packs_command(args: &[String]) -> Result<String, String> {
    let (mut engine, _) = load();
    let id = || args.get(1).cloned().ok_or_else(|| "which pack?".to_string());
    let io = |e: io::Error| e.to_string();
    match args.first().map(String::as_str).unwrap_or("list") {
        "list" => {
            let list: Vec<serde_json::Value> = serde_json::from_str(&engine.list()).unwrap();
            let mut out = String::new();
            for p in list {
                let flags = [
                    (p["removed"] == true, "removed"),
                    (p["disabled"] == true, "off"),
                    (p["removable"] == false, "kept"),
                    (p["origin"] == "imported", "imported"),
                ];
                let flags: Vec<&str> = flags.iter().filter(|(on, _)| *on).map(|(_, f)| *f).collect();
                out.push_str(&format!(
                    "{}  {}  {}  {}",
                    p["id"].as_str().unwrap(),
                    p["version"].as_str().unwrap(),
                    p["name"].as_str().unwrap(),
                    flags.join(",")
                ));
                if let Some(problem) = p["problem"].as_str() {
                    out.push_str(&format!("  ({problem})"));
                }
                out.push('\n');
            }
            Ok(out)
        }
        "import" => {
            let path = id()?;
            let bytes = std::fs::read(&path).map_err(io)?;
            let plan: serde_json::Value = serde_json::from_str(&engine.plan_import(&bytes)?).unwrap();
            let confirmed = args.iter().any(|a| a == "--yes");
            if plan["needs_confirmation"] == true && !confirmed {
                return Err(format!("this replaces installed packs: {}; run again with --yes", plan["packs"]));
            }
            let ids: Vec<String> = serde_json::from_str(&engine.import(&bytes, confirmed)?).unwrap();
            std::fs::create_dir_all(imported_dir()).map_err(io)?;
            for id in &ids {
                std::fs::write(imported_dir().join(file_name(id)), engine.imported_bytes(id).unwrap()).map_err(io)?;
            }
            Ok(format!("imported {}\n", ids.join(", ")))
        }
        "disable" | "enable" => {
            let id = id()?;
            let disabled = args[0] == "disable";
            if disabled {
                let dependents: Vec<serde_json::Value> = serde_json::from_str(&engine.dependents(&id)).unwrap();
                if !dependents.is_empty() && !args.iter().any(|a| a == "--yes") {
                    let names: Vec<&str> = dependents.iter().filter_map(|d| d["name"].as_str()).collect();
                    return Err(format!("{} need {id}; run again with --yes to switch it off anyway", names.join(", ")));
                }
            }
            engine.set_disabled(&id, disabled)?;
            save_state(&engine).map_err(io)?;
            Ok(format!("{id} {}\n", if disabled { "switched off" } else { "switched on" }))
        }
        "remove" => {
            let id = id()?;
            let origin = engine.remove(&id)?;
            if origin == "imported" {
                std::fs::remove_file(imported_dir().join(file_name(&id))).map_err(io)?;
            }
            save_state(&engine).map_err(io)?;
            Ok(format!("{id} removed\n"))
        }
        "restore" => {
            let id = id()?;
            engine.restore(&id)?;
            save_state(&engine).map_err(io)?;
            Ok(format!("{id} restored\n"))
        }
        other => Err(format!("unknown packs command {other}")),
    }
}

fn parse_bool(value: &str) -> Result<bool, String> {
    match value.to_ascii_lowercase().as_str() {
        "on" | "true" | "1" | "yes" => Ok(true),
        "off" | "false" | "0" | "no" => Ok(false),
        _ => Err(format!("expected on or off, got {value}")),
    }
}

fn apply_setting(settings: &mut Settings, key: &str, value: &str) -> Result<(), String> {
    let flag = parse_bool(value)?;
    match key {
        "autocorrect" => settings.autocorrect = flag,
        "next_word" => settings.next_word = flag,
        "incognito" => settings.incognito = flag,
        _ => return Err(format!("unknown setting {key} (use autocorrect, next_word, or incognito)")),
    }
    Ok(())
}

fn settings_command(args: &[String]) -> Result<String, String> {
    let io = |e: io::Error| e.to_string();
    let mut settings = load_settings();
    match args.first().map(String::as_str).unwrap_or("show") {
        "show" => Ok(format!("{}\n", serde_json::to_string_pretty(&settings).unwrap())),
        "set" => {
            let key = args.get(1).ok_or("usage: settings set <autocorrect|next_word|incognito> <on|off>")?;
            let val = args.get(2).ok_or("usage: settings set <autocorrect|next_word|incognito> <on|off>")?;
            apply_setting(&mut settings, key, val)?;
            save_settings(&settings).map_err(io)?;
            Ok(format!("{key} = {val}\n"))
        }
        "clear-learned" => {
            if learned_file().exists() {
                std::fs::remove_file(learned_file()).map_err(io)?;
            }
            Ok("learned words cleared\n".to_string())
        }
        other => Err(format!("unknown settings command {other}")),
    }
}

fn transliteration_of(engine: &Engine, input_method: &str) -> Option<String> {
    match engine.store().get(input_method).map(|p| &p.payload) {
        Some(Payload::InputMethod(m)) => m.transliteration.clone(),
        _ => None,
    }
}

fn candidates_reply(engine: &Engine, input_method: &str, arg: &str) -> String {
    let store = engine.store();
    if method_style(engine, input_method) == Some("latin") {
        let preds: Vec<serde_json::Value> = store
            .latin_predictions(input_method, arg, CANDIDATE_LIMIT)
            .into_iter()
            .filter(|w| !store.blocked_word(input_method, w, true))
            .map(|text| serde_json::json!({"text": text, "kind": "word"}))
            .collect();
        return format!("CANDIDATES {}", serde_json::to_string(&preds).unwrap());
    }
    let items: Vec<_> = store
        .candidates(input_method, arg, CANDIDATE_LIMIT)
        .into_iter()
        .filter(|c| !store.blocked_word(input_method, &c.text, true))
        .collect();
    format!("CANDIDATES {}", serde_json::to_string(&items).unwrap())
}

fn correction_reply(engine: &Engine, settings: &Settings, input_method: &str, arg: &str) -> String {
    if !settings.autocorrect {
        return "CORRECTION".to_string();
    }
    let store = engine.store();
    let corrected = match method_style(engine, input_method) {
        Some("phonetic") => store.phonetic_correction(input_method, arg),
        Some("latin") => store.latin_correction(input_method, arg),
        _ => None,
    };
    match corrected {
        Some(word) if word != arg => format!("CORRECTION {word}"),
        _ => "CORRECTION".to_string(),
    }
}

fn next_words_reply(
    engine: &Engine,
    settings: &Settings,
    learned: &LearnedStore,
    input_method: &str,
    previous: &str,
) -> String {
    if !settings.next_word || previous.trim().is_empty() {
        return "NEXT_WORDS []".to_string();
    }
    let pairs = if settings.incognito {
        Vec::new()
    } else {
        learned_pairs(learned, input_method, previous)
    };
    let store = engine.store();
    let words: Vec<String> = store
        .next_words(input_method, previous, &pairs, CANDIDATE_LIMIT)
        .into_iter()
        .filter(|w| !store.blocked_word(input_method, w, true))
        .collect();
    format!("NEXT_WORDS {}", serde_json::to_string(&words).unwrap())
}

fn handle_command(
    engine: &mut Engine,
    settings: &mut Settings,
    learned: &mut LearnedStore,
    input_method: &mut String,
    line: &str,
    persist: bool,
) -> Option<String> {
    let line = line.trim_end_matches(['\r', '\n']);
    let (command, arg) = line.split_once(' ').unwrap_or((line, ""));
    let reply = match command {
        "LIST" => format!("INPUT_METHODS {}", serde_json::Value::from(input_methods(engine))),
        "SET_INPUT_METHOD" => {
            if input_methods(engine).iter().any(|im| im["id"] == arg) {
                *input_method = arg.to_string();
                "OK".to_string()
            } else {
                format!("ERROR {arg} isn't an installed typing method")
            }
        }
        "CANDIDATES" => candidates_reply(engine, input_method, arg),
        "CORRECT" => correction_reply(engine, settings, input_method, arg),
        "NEXT_WORDS" => next_words_reply(engine, settings, learned, input_method, arg),
        "LEARN" => {
            if !settings.incognito {
                if let Some((prev, word)) = arg.split_once('\t') {
                    record_learned(learned, input_method, prev, word);
                    if persist {
                        let _ = save_learned(learned);
                    }
                }
            }
            "OK".to_string()
        }
        "SETTINGS" => format!("SETTINGS {}", serde_json::to_string(settings).unwrap()),
        "SET_SETTING" => match arg.split_once(' ') {
            Some((k, v)) => match apply_setting(settings, k, v) {
                Ok(()) => {
                    if persist {
                        let _ = save_settings(settings);
                    }
                    "OK".to_string()
                }
                Err(e) => format!("ERROR {e}"),
            },
            None => "ERROR expected SET_SETTING <key> <on|off>".to_string(),
        },
        "TRANSLITERATE" => match transliteration_of(engine, input_method) {
            Some(id) => format!("RESULT {}", engine.store().transliterate(&id, arg)),
            None => format!("RESULT {arg}"),
        },
        "RELOAD" => {
            *engine = load().0;
            *settings = load_settings();
            *learned = load_learned();
            format!("OK {}", engine.store().list().len())
        }
        "QUIT" => return None,
        "" => return Some(String::new()),
        _ => "ERROR unknown command".to_string(),
    };
    Some(reply)
}

fn serve() {
    let (mut engine, default) = load();
    let mut settings = load_settings();
    let mut learned = load_learned();
    let mut input_method = default.unwrap_or_default();
    let stdout = io::stdout();
    let mut out = stdout.lock();
    writeln!(out, "READY").unwrap();
    out.flush().unwrap();

    for line in io::stdin().lock().lines() {
        let Ok(line) = line else { break };
        match handle_command(&mut engine, &mut settings, &mut learned, &mut input_method, &line, true) {
            None => break,
            Some(reply) if reply.is_empty() => continue,
            Some(reply) => {
                writeln!(out, "{reply}").unwrap();
                out.flush().unwrap();
            }
        }
    }
}

fn print_help() {
    print!(
        "Unsigned Keyboard — Linux IME & Companion CLI\n\n\
Commands:\n\
  unsigned-keyboard doctor                               Diagnose distro, Wayland/X11, IBus/Fcitx5, packs & models\n\
  unsigned-keyboard setup [--framework auto|ibus|fcitx5] Configure IBus and/or Fcitx5 integration\n\
  unsigned-keyboard packs [list|import|enable|disable|remove|restore]\n\
  unsigned-keyboard settings [show|set <key> <on|off>|clear-learned]\n\
  unsigned-keyboard registry [list [--kind <kind>]|install <pack-id>]\n\
  unsigned-keyboard models [list|remove <id>]\n\
  unsigned-keyboard translate --from <lang> --to <lang> <text>\n\
  unsigned-keyboard transcribe <audio.wav>\n\
  unsigned-keyboard --ibus-xml                           Print IBus engines XML\n\
  unsigned-keyboard --fcitx5-conf                        Print Fcitx5 input method configs\n"
    );
}

fn setup_command(args: &[String]) -> Result<String, String> {
    let mut framework = "auto".to_string();
    let mut bin_path = std::env::current_exe().unwrap_or_else(|_| PathBuf::from("/usr/local/bin/ibus-engine-unsigned"));
    let mut wrapper_dir = user_dir().join("libexec");
    if !wrapper_dir.is_dir() {
        wrapper_dir = PathBuf::from("/usr/libexec");
    }
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--framework" if i + 1 < args.len() => {
                framework = args[i + 1].clone();
                i += 2;
            }
            "--bin" if i + 1 < args.len() => {
                bin_path = PathBuf::from(&args[i + 1]);
                i += 2;
            }
            "--wrappers" if i + 1 < args.len() => {
                wrapper_dir = PathBuf::from(&args[i + 1]);
                i += 2;
            }
            other => return Err(format!("unknown setup option: {other}")),
        }
    }
    let (engine, _) = load();
    let methods = input_methods(&engine);
    companion::setup_framework(&methods, &framework, &bin_path, &wrapper_dir, &user_dir())
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let run_result: Option<Result<String, String>> = match args.first().map(String::as_str) {
        Some("--help" | "-h" | "help") => {
            print_help();
            return;
        }
        Some("--ibus-xml") => {
            print!("{}", ibus_engines_xml(&load().0));
            return;
        }
        Some("--fcitx5-conf") => {
            let (engine, _) = load();
            let methods = input_methods(&engine);
            for (name, body) in companion::fcitx5_input_methods_conf(&methods) {
                println!("# {name}\n{body}");
            }
            return;
        }
        Some("doctor") => Some(Ok(companion::doctor_report(&load().0, &user_dir()))),
        Some("setup") => Some(setup_command(&args[1..])),
        Some("packs") => Some(packs_command(&args[1..])),
        Some("settings") => Some(settings_command(&args[1..])),
        Some("registry") => {
            let (mut engine, _) = load();
            Some(companion::registry_command(&args[1..], &mut engine, &user_dir()))
        }
        Some("models") => Some(companion::models_command(&args[1..], &user_dir())),
        Some("translate") => Some(companion::translate_cli_command(&args[1..], &user_dir())),
        Some("transcribe") => Some(companion::transcribe_cli_command(&args[1..], &user_dir())),
        _ => None,
    };
    match run_result {
        Some(Ok(text)) => print!("{text}"),
        Some(Err(e)) => {
            eprintln!("{e}");
            std::process::exit(1);
        }
        None => serve(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::process::Command;

    fn build_fixture_engine() -> (Engine, String) {
        let out = std::env::temp_dir().join(format!("unsigned-linux-test-{}", std::process::id()));
        let repo = Path::new(env!("CARGO_MANIFEST_DIR")).join("../..");
        let status = Command::new("cargo")
            .args([
                "run",
                "--quiet",
                "--manifest-path",
                repo.join("crates/packtool/Cargo.toml").to_str().unwrap(),
                "--",
                "build",
                out.to_str().unwrap(),
                "--platform",
                "linux",
                "--packs",
                repo.join("fixtures/packs").to_str().unwrap(),
            ])
            .status()
            .unwrap();
        assert!(status.success());
        let (engine, default) = load_from(&[out.clone()], None, None);
        let _ = std::fs::remove_dir_all(&out);
        (engine, default.unwrap_or_default())
    }

    #[test]
    fn lists_both_phonetic_and_latin_methods_and_supports_learning_and_incognito() {
        let (mut engine, mut current) = build_fixture_engine();
        let mut settings = Settings::default();
        let mut learned = LearnedStore::new();

        let list = input_methods(&engine);
        let styles: Vec<(&str, &str)> = list
            .iter()
            .map(|v| (v["id"].as_str().unwrap(), v["style"].as_str().unwrap()))
            .collect();
        assert!(styles.contains(&("org.example.input.toy", "phonetic")));
        assert!(styles.contains(&("org.example.input.latin", "latin")));

        let xml = ibus_engines_xml(&engine);
        assert!(xml.contains("unsigned:org.example.input.toy"));
        assert!(xml.contains("unsigned:org.example.input.latin"));

        // Switch to Latin method and test learning + next words + incognito
        assert_eq!(
            handle_command(&mut engine, &mut settings, &mut learned, &mut current, "SET_INPUT_METHOD org.example.input.latin", false).as_deref(),
            Some("OK")
        );
        assert_eq!(
            handle_command(&mut engine, &mut settings, &mut learned, &mut current, "LEARN hello\tunsigned", false).as_deref(),
            Some("OK")
        );
        let reply = handle_command(&mut engine, &mut settings, &mut learned, &mut current, "NEXT_WORDS hello", false).unwrap();
        assert!(reply.contains("unsigned"), "expected learned next word in {reply}");

        // Incognito hides learned words and refuses to learn new ones
        assert_eq!(
            handle_command(&mut engine, &mut settings, &mut learned, &mut current, "SET_SETTING incognito on", false).as_deref(),
            Some("OK")
        );
        assert_eq!(
            handle_command(&mut engine, &mut settings, &mut learned, &mut current, "LEARN secret\tword", false).as_deref(),
            Some("OK")
        );
        let hidden = handle_command(&mut engine, &mut settings, &mut learned, &mut current, "NEXT_WORDS hello", false).unwrap();
        assert!(!hidden.contains("unsigned"), "incognito must not expose learned words: {hidden}");
        assert!(!learned.get("org.example.input.latin").is_some_and(|m| m.contains_key("secret")));

        // Companion Fcitx5 config generation & doctor diagnostics
        let fcitx = companion::fcitx5_input_methods_conf(&list);
        assert!(fcitx.iter().any(|(f, _)| f == "org-example-input-toy.conf"));
        assert!(fcitx.iter().any(|(f, _)| f == "org-example-input-latin.conf"));
        let tmp_user = std::env::temp_dir().join(format!("unsigned-companion-test-{}", std::process::id()));
        let report = companion::doctor_report(&engine, &tmp_user);
        assert!(report.contains("Unsigned Keyboard · Linux Diagnostics"));
        assert!(report.contains("Active packs:"));
    }
}
