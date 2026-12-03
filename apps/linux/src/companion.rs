//! Linux companion CLI: desktop/IME diagnostics (`doctor`), automatic IBus/Fcitx5 setup
//! (`setup`), signed Nostr kind-30078 registry browsing & verified pack/model downloads
//! (`registry`), and offline voice/translation model management (`models`, `translate`, `transcribe`).

use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use serde::Deserialize;
use transliterator::format::registry_sig::{
    sha256_hex, verify_catalog_signature, UNSIGNED_REGISTRY_PUBKEY,
};
use transliterator::format::{speech, translation};
use transliterator::Engine;

pub const DEFAULT_REGISTRY_BASE: &str = "https://registry.keyboard.unsigned.in";

#[derive(Debug, Deserialize)]
struct RegistryCatalog {
    schema_version: u32,
    packs: Vec<RegistryPackEntry>,
}

#[derive(Debug, Clone, Deserialize)]
struct RegistryPackEntry {
    id: String,
    version: String,
    kind: String,
    name: String,
    #[serde(default)]
    languages: Vec<String>,
    size: u64,
    sha256: String,
    license: String,
    #[serde(default)]
    install: Vec<InstallRef>,
}

#[derive(Debug, Clone, Deserialize)]
struct InstallRef {
    id: String,
    version: String,
}

pub fn models_dir(user_root: &Path) -> PathBuf {
    user_root.join("models")
}

fn verified_ts_file(user_root: &Path) -> PathBuf {
    user_root.join("registry_verified_at")
}

fn read_min_verified_ts(user_root: &Path) -> u64 {
    fs::read_to_string(verified_ts_file(user_root))
        .ok()
        .and_then(|s| s.trim().parse::<u64>().ok())
        .unwrap_or(0)
}

fn write_min_verified_ts(user_root: &Path, ts: u64) {
    let _ = fs::create_dir_all(user_root);
    let _ = fs::write(verified_ts_file(user_root), format!("{ts}\n"));
}

fn command_exists(name: &str) -> bool {
    Command::new("sh")
        .args(["-c", &format!("command -v {name} >/dev/null 2>&1")])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map(|s| s.success())
        .unwrap_or(false)
}

fn process_running(name: &str) -> bool {
    Command::new("pgrep")
        .args(["-x", name])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map(|s| s.success())
        .unwrap_or(false)
}

fn python_has_gi_ibus() -> bool {
    Command::new("python3")
        .args(["-c", "import gi; gi.require_version('IBus', '1.0'); from gi.repository import IBus"])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map(|s| s.success())
        .unwrap_or(false)
}

fn detect_distro() -> String {
    let Ok(raw) = fs::read_to_string("/etc/os-release") else {
        return "Linux (unknown distro)".into();
    };
    for line in raw.lines() {
        if let Some(val) = line.strip_prefix("PRETTY_NAME=") {
            return val.trim_matches('"').to_string();
        }
    }
    "Linux".into()
}

pub fn doctor_report(engine: &Engine, user_root: &Path) -> String {
    let distro = detect_distro();
    let session = std::env::var("XDG_SESSION_TYPE").unwrap_or_else(|_| "unknown".into());
    let desktop = std::env::var("XDG_CURRENT_DESKTOP").unwrap_or_else(|_| "unknown".into());
    let has_ibus = command_exists("ibus");
    let ibus_running = process_running("ibus-daemon");
    let has_fcitx5 = command_exists("fcitx5");
    let fcitx5_running = process_running("fcitx5");
    let has_py_gi = python_has_gi_ibus();
    let has_curl = command_exists("curl");
    let packs_count = engine.store().list().len();
    let models = list_installed_models(user_root);

    let mut out = String::new();
    out.push_str("Unsigned Keyboard · Linux Diagnostics\n");
    out.push_str("-------------------------------------\n");
    out.push_str(&format!("Distro:   {distro}\n"));
    out.push_str(&format!("Desktop:  {desktop} (session: {session})\n"));
    out.push_str(&format!(
        "IBus:     {} ({})\n",
        if has_ibus { "installed" } else { "not found" },
        if ibus_running { "running" } else { "not running" }
    ));
    out.push_str(&format!(
        "Fcitx5:   {} ({})\n",
        if has_fcitx5 { "installed" } else { "not found" },
        if fcitx5_running { "running" } else { "not running" }
    ));
    out.push_str(&format!(
        "Python3 GI (IBus): {}\n",
        if has_py_gi { "OK" } else { "missing" }
    ));
    out.push_str(&format!(
        "curl (registry):   {}\n",
        if has_curl { "OK" } else { "missing" }
    ));
    out.push_str(&format!("Active packs:      {packs_count}\n"));
    out.push_str(&format!("Offline models:    {}\n", models.len()));

    let mut hints = Vec::new();
    if !has_ibus && !has_fcitx5 {
        if distro.to_ascii_lowercase().contains("arch") {
            hints.push("Neither IBus nor Fcitx5 was detected. On Arch/Wayland, install Fcitx5 (`sudo pacman -S fcitx5 fcitx5-configtool`) or IBus (`sudo pacman -S ibus python-gobject`), then re-run `unsigned-keyboard setup`.");
        } else {
            hints.push("Neither IBus nor Fcitx5 was detected. Install IBus (`sudo apt install ibus python3-gi`) or Fcitx5 (`sudo pacman -S fcitx5 fcitx5-configtool`), then re-run `unsigned-keyboard setup`.");
        }
    }
    if desktop.to_ascii_lowercase().contains("hyprland") && !fcitx5_running && !ibus_running {
        hints.push("Hyprland detected: add `exec-once = fcitx5 -d` (or `ibus-daemon -drx`) to your Hyprland config after installing an IME framework.");
    }
    if has_ibus && !has_py_gi {
        hints.push("IBus is installed but `python3-gi` (IBus GI bindings) is missing. Install `python3-gi` (Debian/Ubuntu), `python3-gobject` (Fedora), or `python-gobject` (Arch).");
    }
    if session.eq_ignore_ascii_case("wayland") && fcitx5_running {
        hints.push("Wayland + Fcitx5 detected: ensure your compositor/desktop selects Fcitx5 as the Virtual Keyboard (KDE: System Settings -> Virtual Keyboard -> Fcitx 5).");
    }
    if packs_count == 0 {
        hints.push("No packs loaded. Re-run the universal installer or set UNSIGNED_KEYBOARD_PACKS.");
    }
    if !hints.is_empty() {
        out.push_str("\nAction items:\n");
        for h in hints {
            out.push_str(&format!("  - {h}\n"));
        }
    } else {
        out.push_str("\nStatus: Ready.\n");
    }
    out
}

pub fn fcitx5_addon_conf() -> String {
    "[Addon]\nName=Unsigned Keyboard\nCategory=InputMethod\nVersion=1.2.0\nLibrary=unsigned-keyboard\nType=SharedLibrary\nOnDemand=True\nConfigurable=True\n"
        .to_string()
}

pub fn fcitx5_input_methods_conf(methods: &[serde_json::Value]) -> Vec<(String, String)> {
    methods
        .iter()
        .filter_map(|m| {
            let id = m.get("id")?.as_str()?;
            let name = m.get("name")?.as_str()?;
            let lang = m.get("language").and_then(|v| v.as_str()).unwrap_or("en");
            let file_slug = id.replace('.', "-");
            let body = format!(
                "[InputMethod]\nName={name} (Unsigned)\nIcon=input-keyboard\nLabel={lang}\nLangCode={lang}\nAddon=unsigned-keyboard\nConfigurable=True\n"
            );
            Some((format!("{file_slug}.conf"), body))
        })
        .collect()
}

pub fn setup_framework(
    methods: &[serde_json::Value],
    framework: &str,
    bin_path: &Path,
    wrapper_dir: &Path,
    user_root: &Path,
) -> Result<String, String> {
    let chosen = match framework {
        "auto" => {
            if process_running("fcitx5") {
                "fcitx5"
            } else if process_running("ibus-daemon") || command_exists("ibus") {
                "ibus"
            } else if command_exists("fcitx5") {
                "fcitx5"
            } else {
                "none"
            }
        }
        "ibus" | "fcitx5" | "both" => framework,
        other => return Err(format!("unknown framework '{other}' (expected auto, ibus, fcitx5, or both)")),
    };

    if chosen == "none" {
        return Err("Neither IBus nor Fcitx5 is installed on this system. Install IBus (`sudo apt install ibus python3-gi`) or Fcitx5 (`sudo pacman -S fcitx5`), then re-run `unsigned-keyboard setup`.".into());
    }

    let mut report = String::new();
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| user_root.to_path_buf());

    if chosen == "ibus" || chosen == "both" {
        let component_dir = home.join(".local/share/ibus/component");
        fs::create_dir_all(&component_dir).map_err(|e| format!("{}: {e}", component_dir.display()))?;
        let py = wrapper_dir.join("ibus-engine-unsigned.py");
        let xml = format!(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<component>\n    <name>in.unsigned.IBus.Unsigned</name>\n    <description>Unsigned Keyboard Input Method Engine</description>\n    <exec>{} --ibus</exec>\n    <version>1.2.0</version>\n    <author>Unsigned Labs</author>\n    <license>MIT</license>\n    <homepage>https://keyboard.unsigned.in</homepage>\n    <textdomain>ibus-unsigned</textdomain>\n    <engines exec=\"{} --ibus-xml\" />\n</component>\n",
            py.display(),
            bin_path.display()
        );
        let xml_path = component_dir.join("unsigned.xml");
        fs::write(&xml_path, xml).map_err(|e| format!("{}: {e}", xml_path.display()))?;
        report.push_str(&format!("Configured IBus component: {}\n", xml_path.display()));
        if command_exists("ibus") {
            let _ = Command::new("ibus").arg("write-cache").status();
        }
        if !python_has_gi_ibus() {
            report.push_str("Note: python3-gi (IBus GObject bindings) is not installed yet — install it before enabling in Keyboard settings.\n");
        }
    }

    if chosen == "fcitx5" || chosen == "both" {
        let fcitx_base = home.join(".local/share/fcitx5");
        let addon_dir = fcitx_base.join("addon");
        let im_dir = fcitx_base.join("inputmethod");
        fs::create_dir_all(&addon_dir).map_err(|e| format!("{}: {e}", addon_dir.display()))?;
        fs::create_dir_all(&im_dir).map_err(|e| format!("{}: {e}", im_dir.display()))?;
        let addon_path = addon_dir.join("unsigned-keyboard.conf");
        fs::write(&addon_path, fcitx5_addon_conf()).map_err(|e| format!("{}: {e}", addon_path.display()))?;
        let confs = fcitx5_input_methods_conf(methods);
        for (fname, content) in &confs {
            fs::write(im_dir.join(fname), content).map_err(|e| e.to_string())?;
        }
        report.push_str(&format!(
            "Configured Fcitx5 metadata ({} input methods) under {}\n",
            confs.len(),
            fcitx_base.display()
        ));
        report.push_str("Note: Open `fcitx5-configtool` (or run `fcitx5-remote -r`) to activate Unsigned Keyboard.\n");
    }

    Ok(report)
}

fn curl_bytes(url: &str) -> Result<Vec<u8>, String> {
    let out = Command::new("curl")
        .args(["-fsSL", "--max-time", "30", url])
        .output()
        .map_err(|e| format!("failed to run curl: {e}"))?;
    if !out.status.success() {
        return Err(format!(
            "GET {url} failed: {}",
            String::from_utf8_lossy(&out.stderr).trim()
        ));
    }
    Ok(out.stdout)
}

fn curl_to_file(url: &str, dest: &Path) -> Result<(), String> {
    let status = Command::new("curl")
        .args(["-fsSL", "--retry", "2", "-o"])
        .arg(dest)
        .arg(url)
        .status()
        .map_err(|e| format!("failed to run curl: {e}"))?;
    if !status.success() {
        let _ = fs::remove_file(dest);
        return Err(format!("download failed: {url}"));
    }
    Ok(())
}

fn fetch_verified_catalog(
    origin: &str,
    expected_pubkey: &str,
    user_root: &Path,
) -> Result<(RegistryCatalog, u64), String> {
    let base = origin.trim_end_matches('/');
    let catalog_bytes = curl_bytes(&format!("{base}/catalog.json"))?;
    let sig_bytes = curl_bytes(&format!("{base}/catalog.json.sig"))?;
    let sig_json = String::from_utf8(sig_bytes).map_err(|_| "catalog.json.sig is not UTF-8")?;
    let min_ts = read_min_verified_ts(user_root);
    let verified = verify_catalog_signature(&catalog_bytes, &sig_json, expected_pubkey, min_ts)?;
    let catalog: RegistryCatalog =
        serde_json::from_slice(&catalog_bytes).map_err(|e| format!("invalid catalog.json: {e}"))?;
    if catalog.schema_version != 1 {
        return Err(format!("unsupported catalog schema_version {}", catalog.schema_version));
    }
    write_min_verified_ts(user_root, verified.created_at);
    Ok((catalog, verified.created_at))
}

pub fn registry_command(
    args: &[String],
    engine: &mut Engine,
    user_root: &Path,
) -> Result<String, String> {
    let usage = "usage: unsigned-keyboard registry list [--origin <url>] [--kind <kind>] | install <pack-id> [--origin <url>]";
    let mut origin = DEFAULT_REGISTRY_BASE.to_string();
    let mut pubkey = UNSIGNED_REGISTRY_PUBKEY.to_string();
    let mut kind_filter: Option<String> = None;
    let mut positional: Vec<&str> = Vec::new();
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--origin" if i + 1 < args.len() => {
                origin = args[i + 1].clone();
                i += 2;
            }
            "--pubkey" if i + 1 < args.len() => {
                pubkey = args[i + 1].clone();
                i += 2;
            }
            "--kind" if i + 1 < args.len() => {
                kind_filter = Some(args[i + 1].clone());
                i += 2;
            }
            other => {
                positional.push(other);
                i += 1;
            }
        }
    }

    match positional.as_slice() {
        ["list"] => {
            let (catalog, created_at) = fetch_verified_catalog(&origin, &pubkey, user_root)?;
            let mut out = format!(
                "Verified Nostr kind 30078 catalog (created_at={created_at}, packs={}):\n",
                catalog.packs.len()
            );
            for p in &catalog.packs {
                if kind_filter.as_deref().is_some_and(|k| k != p.kind) {
                    continue;
                }
                let langs = if p.languages.is_empty() {
                    "-".to_string()
                } else {
                    p.languages.join(",")
                };
                out.push_str(&format!(
                    "{}\t{}\t{}\t{}\t{}B\t{}\t{}\n",
                    p.id, p.version, p.kind, langs, p.size, p.license, p.name
                ));
            }
            Ok(out)
        }
        ["install", target_id] => {
            let (catalog, _) = fetch_verified_catalog(&origin, &pubkey, user_root)?;
            let pack = catalog
                .packs
                .iter()
                .find(|p| p.id == *target_id)
                .ok_or_else(|| format!("pack '{target_id}' not found in verified catalog"))?;

            let base = origin.trim_end_matches('/');
            let is_model = pack.kind == "speech_to_text" || pack.kind == "translation";
            if is_model {
                let target_dir = models_dir(user_root).join(&pack.kind);
                fs::create_dir_all(&target_dir).map_err(|e| e.to_string())?;
                let tmp = target_dir.join(format!("{}.part", pack.id));
                let dest = target_dir.join(format!("{}.zip", pack.id));
                curl_to_file(&format!("{base}/objects/{}.zip", pack.sha256), &tmp)?;
                let meta = fs::metadata(&tmp).map_err(|e| e.to_string())?;
                if meta.len() != pack.size {
                    let _ = fs::remove_file(&tmp);
                    return Err(format!("size mismatch: got {}, expected {}", meta.len(), pack.size));
                }
                let file_bytes = fs::read(&tmp).map_err(|e| e.to_string())?;
                if sha256_hex(&file_bytes) != pack.sha256 {
                    let _ = fs::remove_file(&tmp);
                    return Err("SHA-256 mismatch on downloaded model pack".into());
                }
                // Validate model format with unsigned-resource-format before committing.
                let f = fs::File::open(&tmp).map_err(|e| e.to_string())?;
                if pack.kind == "speech_to_text" {
                    speech::open_speech_pack(f).map_err(|e| {
                        let _ = fs::remove_file(&tmp);
                        format!("invalid speech model pack: {e}")
                    })?;
                } else {
                    translation::open_translation_pack(f).map_err(|e| {
                        let _ = fs::remove_file(&tmp);
                        format!("invalid translation model pack: {e}")
                    })?;
                }
                fs::rename(&tmp, &dest).map_err(|e| e.to_string())?;
                return Ok(format!(
                    "Installed verified {} model {} {} ({} bytes) -> {}\n",
                    pack.kind,
                    pack.id,
                    pack.version,
                    pack.size,
                    dest.display()
                ));
            }

            // Typing/layout/dictionary/theme pack: install all entries listed in `install` closure.
            let to_fetch: Vec<&RegistryPackEntry> = if pack.install.is_empty() {
                vec![pack]
            } else {
                pack.install
                    .iter()
                    .filter_map(|r| catalog.packs.iter().find(|p| p.id == r.id && p.version == r.version))
                    .collect()
            };
            let packs_dir = user_root.join("packs");
            fs::create_dir_all(&packs_dir).map_err(|e| e.to_string())?;
            let mut installed_ids = Vec::new();
            for entry in to_fetch {
                let bytes = curl_bytes(&format!("{base}/objects/{}.zip", entry.sha256))?;
                if bytes.len() as u64 != entry.size || sha256_hex(&bytes) != entry.sha256 {
                    return Err(format!("integrity mismatch for {}", entry.id));
                }
                let ids: Vec<String> = serde_json::from_str(&engine.import(&bytes, true)?).unwrap();
                for id in ids {
                    if let Some(saved) = engine.imported_bytes(&id) {
                        fs::write(packs_dir.join(format!("{id}.zip")), saved).map_err(|e| e.to_string())?;
                        installed_ids.push(id);
                    }
                }
            }
            Ok(format!("Installed verified packs: {}\n", installed_ids.join(", ")))
        }
        _ => Err(usage.into()),
    }
}

#[derive(Debug, Clone)]
pub struct InstalledModel {
    pub id: String,
    pub kind: String,
    pub version: String,
    pub name: String,
    pub path: PathBuf,
    pub size: u64,
}

pub fn list_installed_models(user_root: &Path) -> Vec<InstalledModel> {
    let mut found = Vec::new();
    for kind in ["speech_to_text", "translation"] {
        let dir = models_dir(user_root).join(kind);
        let Ok(entries) = fs::read_dir(&dir) else { continue };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().and_then(|e| e.to_str()) != Some("zip") {
                continue;
            }
            let size = fs::metadata(&path).map(|m| m.len()).unwrap_or(0);
            let Ok(file) = fs::File::open(&path) else { continue };
            if kind == "speech_to_text" {
                if let Ok(sp) = speech::open_speech_pack(file) {
                    found.push(InstalledModel {
                        id: sp.manifest.id,
                        kind: kind.into(),
                        version: sp.manifest.version,
                        name: sp.manifest.name,
                        path,
                        size,
                    });
                }
            } else if let Ok(tr) = translation::open_translation_pack(file) {
                found.push(InstalledModel {
                    id: tr.manifest.id,
                    kind: kind.into(),
                    version: tr.manifest.version,
                    name: tr.manifest.name,
                    path,
                    size,
                });
            }
        }
    }
    found.sort_by(|a, b| a.id.cmp(&b.id));
    found
}

pub fn models_command(args: &[String], user_root: &Path) -> Result<String, String> {
    match args.first().map(String::as_str) {
        None | Some("list") => {
            let models = list_installed_models(user_root);
            if models.is_empty() {
                return Ok("No offline models installed. Run `unsigned-keyboard registry list --kind speech_to_text` or `--kind translation` to browse signed models.\n".into());
            }
            let mut out = String::new();
            for m in models {
                out.push_str(&format!(
                    "{}\t{}\t{}\t{} MiB\t{}\n",
                    m.id,
                    m.kind,
                    m.version,
                    m.size / (1024 * 1024),
                    m.name
                ));
            }
            Ok(out)
        }
        Some("remove") if args.len() == 2 => {
            let target = &args[1];
            let models = list_installed_models(user_root);
            let m = models
                .iter()
                .find(|m| m.id == *target)
                .ok_or_else(|| format!("model '{target}' is not installed"))?;
            fs::remove_file(&m.path).map_err(|e| e.to_string())?;
            Ok(format!("Removed model {}\n", m.id))
        }
        _ => Err("usage: unsigned-keyboard models [list | remove <id>]".into()),
    }
}

pub fn translate_cli_command(args: &[String], user_root: &Path) -> Result<String, String> {
    let mut from = String::new();
    let mut to = String::new();
    let mut text_parts: Vec<&str> = Vec::new();
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--from" if i + 1 < args.len() => {
                from = args[i + 1].clone();
                i += 2;
            }
            "--to" if i + 1 < args.len() => {
                to = args[i + 1].clone();
                i += 2;
            }
            other => {
                text_parts.push(other);
                i += 1;
            }
        }
    }
    let text = text_parts.join(" ");
    if from.is_empty() || to.is_empty() || text.trim().is_empty() {
        return Err("usage: unsigned-keyboard translate --from <en|hi|bn|as> --to <en|hi|bn|as> <text>".into());
    }
    let prepared = transliterator::translation::prepare(&text, &from, &to).map_err(|e| e.to_string())?;
    let models: Vec<_> = list_installed_models(user_root)
        .into_iter()
        .filter(|m| m.kind == "translation")
        .collect();
    if models.is_empty() {
        return Err("No offline translation model installed. Install one with `unsigned-keyboard registry list --kind translation` and `unsigned-keyboard registry install <id>`.".into());
    }
    let model = &models[0];
    let prepared_json = serde_json::to_string(&prepared).map_err(|e| e.to_string())?;
    if command_exists("unsigned-translate-runner") {
        let out = Command::new("unsigned-translate-runner")
            .arg(&model.path)
            .arg(&prepared_json)
            .output()
            .map_err(|e| format!("failed to run unsigned-translate-runner: {e}"))?;
        if !out.status.success() {
            return Err(String::from_utf8_lossy(&out.stderr).trim().to_string());
        }
        let raw_outputs: Vec<String> =
            serde_json::from_slice(&out.stdout).map_err(|e| format!("bad runner output: {e}"))?;
        let finished = transliterator::translation::finish(&prepared, &raw_outputs).map_err(|e| e.to_string())?;
        return Ok(format!("{finished}\n"));
    }
    Ok(format!(
        "Verified model {} ({}) ready for {} -> {}.\nPrepared {} IndicTrans2 segment(s): {}\nInstall `unsigned-translate-runner` (CTranslate2 runtime) to execute inference directly.\n",
        model.id,
        model.path.display(),
        from,
        to,
        prepared.segments.len(),
        prepared_json
    ))
}

pub fn transcribe_cli_command(args: &[String], user_root: &Path) -> Result<String, String> {
    let Some(wav_path) = args.first() else {
        return Err("usage: unsigned-keyboard transcribe <audio.wav> [--lang <en|hi|bn|as>]".into());
    };
    if !Path::new(wav_path).is_file() {
        return Err(format!("audio file not found: {wav_path}"));
    }
    let models: Vec<_> = list_installed_models(user_root)
        .into_iter()
        .filter(|m| m.kind == "speech_to_text")
        .collect();
    if models.is_empty() {
        return Err("No offline voice model installed. Install one with `unsigned-keyboard registry list --kind speech_to_text` and `unsigned-keyboard registry install <id>`.".into());
    }
    let model = &models[0];
    if command_exists("whisper-cli") {
        let extract_dir = user_root.join("cache").join(&model.id);
        fs::create_dir_all(&extract_dir).map_err(|e| e.to_string())?;
        let model_bin = extract_dir.join("model.bin");
        if !model_bin.is_file() {
            let f = fs::File::open(&model.path).map_err(|e| e.to_string())?;
            let sp = speech::open_speech_pack(f).map_err(|e| e.to_string())?;
            let raw = fs::read(&model.path).map_err(|e| e.to_string())?;
            let start = sp.model_offset as usize;
            let end = start + sp.model_size as usize;
            fs::write(&model_bin, &raw[start..end]).map_err(|e| e.to_string())?;
        }
        let out = Command::new("whisper-cli")
            .args(["-m"])
            .arg(&model_bin)
            .args(["-f", wav_path, "--no-timestamps"])
            .output()
            .map_err(|e| format!("failed to run whisper-cli: {e}"))?;
        if !out.status.success() {
            return Err(String::from_utf8_lossy(&out.stderr).trim().to_string());
        }
        return Ok(String::from_utf8_lossy(&out.stdout).to_string());
    }
    Ok(format!(
        "Verified Whisper model {} ({}) ready for {}.\nInstall `whisper-cli` (whisper.cpp) on PATH to run local transcription.\n",
        model.id,
        model.path.display(),
        wav_path
    ))
}
