//! The Unsigned Keyboard engine for Linux: a line-based backend for the IBus wrapper
//! (ibus-engine-unsigned.py) and the pack manager command line.
//!
//! Packs are files:
//! - bundled: `index.json` and pack ZIPs written by `packtool build --platform linux`, in
//!   /usr/share/unsigned-keyboard/packs (or the colon-separated dirs in
//!   $UNSIGNED_KEYBOARD_PACKS);
//! - imported: `*.zip` in ~/.local/share/unsigned-keyboard/packs;
//! - the user's changes: ~/.local/share/unsigned-keyboard/state.json (removed, disabled).
//!
//! Every IBus engine is one installed typing method that turns Latin keys into a script, listed
//! from the packs in use (`--ibus-xml`), so installing or removing a pack adds or removes engines.
//!
//! Pack commands: `ibus-engine-unsigned packs [list | import <file> [--yes] | disable <id> |
//! enable <id> | remove <id> | restore <id>]`.
//!
//! Backend commands, one per line on stdin, one reply line each:
//!   LIST                     → INPUT_METHODS <json array of {id, name, short_label, language}>
//!   SET_INPUT_METHOD <id>    → OK | ERROR <reason>
//!   CANDIDATES <text>        → CANDIDATES <json array of {text, kind}>, best first
//!   TRANSLITERATE <text>     → RESULT <text>
//!   RELOAD                   → OK <number of packs in use>
//!   QUIT

use std::io::{self, BufRead, Write};
use std::path::{Path, PathBuf};

use transliterator::format::index::Index;
use transliterator::format::{Payload, ResourceKind};
use transliterator::Engine;

const SYSTEM_PACKS: &str = "/usr/share/unsigned-keyboard/packs";
const CANDIDATE_LIMIT: usize = 9;

fn bundled_dirs() -> Vec<PathBuf> {
    match std::env::var("UNSIGNED_KEYBOARD_PACKS") {
        Ok(v) => v.split(':').filter(|s| !s.is_empty()).map(PathBuf::from).collect(),
        Err(_) => vec![PathBuf::from(SYSTEM_PACKS)],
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

/// Index of the first bundled dir that has one (for the default input method).
fn read_index(dir: &Path) -> Option<Index> {
    serde_json::from_slice(&std::fs::read(dir.join("index.json")).ok()?).ok()
}

fn load() -> (Engine, Option<String>) {
    let mut engine = Engine::new();
    let mut default = None;
    for dir in bundled_dirs() {
        let Some(index) = read_index(&dir) else {
            eprintln!("{}: no index.json", dir.display());
            continue;
        };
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
    if let Ok(entries) = std::fs::read_dir(imported_dir()) {
        let mut files: Vec<PathBuf> =
            entries.flatten().map(|e| e.path()).filter(|p| p.extension().is_some_and(|e| e == "zip")).collect();
        files.sort();
        for file in files {
            match std::fs::read(&file).map(|b| engine.add_imported(b)) {
                Ok(Ok(_)) => {}
                Ok(Err(e)) => eprintln!("{}: {e}", file.display()),
                Err(e) => eprintln!("{}: {e}", file.display()),
            }
        }
    }
    if let Ok(state) = std::fs::read_to_string(state_file()) {
        if let Err(e) = engine.set_state(&state) {
            eprintln!("{e}");
        }
    }
    engine.rebuild();
    (engine, default)
}

/// Typing methods that turn Latin keys into a script (what a hardware keyboard can use).
fn input_methods(engine: &Engine) -> Vec<serde_json::Value> {
    let store = engine.store();
    store
        .list()
        .into_iter()
        .filter(|p| p.kind == ResourceKind::InputMethod)
        .filter_map(|p| {
            let pack = store.get(&p.id)?;
            let Payload::InputMethod(m) = &pack.payload else { return None };
            m.transliteration.as_ref()?;
            Some(serde_json::json!({
                "id": p.id,
                "name": m.name,
                "short_label": m.short_label,
                "language": pack.manifest.language,
            }))
        })
        .collect()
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
        xml.push_str(&format!(
            "  <engine>\n    <name>unsigned:{}</name>\n    <language>{}</language>\n    <license>MIT</license>\n    <author>Unsigned Labs</author>\n    <icon>input-keyboard</icon>\n    <layout>us</layout>\n    <longname>{} (Unsigned)</longname>\n    <description>{}</description>\n    <symbol>{}</symbol>\n    <rank>50</rank>\n  </engine>\n",
            xml_escape(id),
            xml_escape(im["language"].as_str().unwrap_or("")),
            xml_escape(name),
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
                out.push_str(&format!("{}  {}  {}  {}", p["id"].as_str().unwrap(), p["version"].as_str().unwrap(), p["name"].as_str().unwrap(), flags.join(",")));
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

fn transliteration_of(engine: &Engine, input_method: &str) -> Option<String> {
    match engine.store().get(input_method).map(|p| &p.payload) {
        Some(Payload::InputMethod(m)) => m.transliteration.clone(),
        _ => None,
    }
}

fn serve() {
    let (mut engine, default) = load();
    let mut input_method = default.unwrap_or_default();
    let stdout = io::stdout();
    let mut out = stdout.lock();
    writeln!(out, "READY").unwrap();
    out.flush().unwrap();

    for line in io::stdin().lock().lines() {
        let Ok(line) = line else { break };
        let line = line.trim_end_matches(['\r', '\n']);
        let (command, arg) = line.split_once(' ').unwrap_or((line, ""));
        let reply = match command {
            "LIST" => format!("INPUT_METHODS {}", serde_json::Value::from(input_methods(&engine))),
            "SET_INPUT_METHOD" => {
                if input_methods(&engine).iter().any(|im| im["id"] == arg) {
                    input_method = arg.to_string();
                    "OK".to_string()
                } else {
                    format!("ERROR {arg} isn't an installed typing method")
                }
            }
            "CANDIDATES" => format!("CANDIDATES {}", engine.candidates(&input_method, arg, CANDIDATE_LIMIT)),
            "TRANSLITERATE" => match transliteration_of(&engine, &input_method) {
                Some(id) => format!("RESULT {}", engine.store().transliterate(&id, arg)),
                None => format!("RESULT {arg}"),
            },
            "RELOAD" => {
                engine = load().0;
                format!("OK {}", engine.store().list().len())
            }
            "QUIT" => break,
            "" => continue,
            _ => "ERROR unknown command".to_string(),
        };
        writeln!(out, "{reply}").unwrap();
        out.flush().unwrap();
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.first().map(String::as_str) {
        Some("--ibus-xml") => print!("{}", ibus_engines_xml(&load().0)),
        Some("packs") => match packs_command(&args[1..]) {
            Ok(text) => print!("{text}"),
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        _ => serve(),
    }
}
