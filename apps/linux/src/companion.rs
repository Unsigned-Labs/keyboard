//! Linux companion CLI: desktop/IME diagnostics (`doctor`), automatic IBus setup
//! (`setup`), signed Nostr kind-30078 registry browsing & verified pack/model downloads
//! (`registry`), and offline voice/translation model management (`models`, `translate`, `transcribe`).

use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use serde::{Deserialize, Serialize};
use transliterator::format::registry_sig::{
    sha256_hex, verify_catalog_signature, UNSIGNED_REGISTRY_PUBKEY,
};
use transliterator::format::container::write_zip;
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

fn detect_system_fcitx5_libdir() -> &'static str {
    for candidate in [
        "/usr/lib/x86_64-linux-gnu/fcitx5",
        "/usr/lib/aarch64-linux-gnu/fcitx5",
        "/usr/lib64/fcitx5",
        "/usr/lib/fcitx5",
    ] {
        if Path::new(candidate).is_dir() {
            return candidate;
        }
    }
    if Path::new("/usr/lib/x86_64-linux-gnu").is_dir() {
        "/usr/lib/x86_64-linux-gnu/fcitx5"
    } else if Path::new("/usr/lib64").is_dir() {
        "/usr/lib64/fcitx5"
    } else {
        "/usr/lib/fcitx5"
    }
}

fn find_fcitx5_addon_so(home: Option<&Path>) -> Option<PathBuf> {
    let mut candidates = Vec::new();
    if let Some(h) = home {
        candidates.push(h.join(".local/lib/fcitx5/libunsigned-fcitx5.so"));
    }
    candidates.push(PathBuf::from("/usr/lib/x86_64-linux-gnu/fcitx5/libunsigned-fcitx5.so"));
    candidates.push(PathBuf::from("/usr/lib/aarch64-linux-gnu/fcitx5/libunsigned-fcitx5.so"));
    candidates.push(PathBuf::from("/usr/lib64/fcitx5/libunsigned-fcitx5.so"));
    candidates.push(PathBuf::from("/usr/lib/fcitx5/libunsigned-fcitx5.so"));
    candidates.into_iter().find(|p| p.is_file())
}

fn fcitx5_addon_conf_exists(home: Option<&Path>) -> bool {
    if let Some(h) = home {
        if h.join(".local/share/fcitx5/addon/unsigned.conf").is_file() {
            return true;
        }
    }
    Path::new("/usr/share/fcitx5/addon/unsigned.conf").is_file()
}

fn environ_has_fcitx_addon_dir(environ_bytes: &[u8], lib_dir: &Path) -> bool {
    environ_bytes.split(|&b| b == 0).any(|entry| {
        let Ok(s) = std::str::from_utf8(entry) else {
            return false;
        };
        s.strip_prefix("FCITX_ADDON_DIRS=")
            .is_some_and(|val| val.split(':').any(|dir| Path::new(dir) == lib_dir))
    })
}

fn running_fcitx5_has_addon_dir(lib_dir: &Path) -> bool {
    let Ok(output) = Command::new("pgrep").args(["-x", "fcitx5"]).output() else {
        return false;
    };
    if !output.status.success() {
        return false;
    }
    let stdout = String::from_utf8_lossy(&output.stdout);
    let mut found_any = false;
    for line in stdout.lines() {
        let pid = line.trim();
        if pid.is_empty() {
            continue;
        }
        found_any = true;
        let Ok(bytes) = fs::read(format!("/proc/{pid}/environ")) else {
            return false;
        };
        if !environ_has_fcitx_addon_dir(&bytes, lib_dir) {
            return false;
        }
    }
    found_any
}

fn has_fcitx_addon_dirs_configured(home: Option<&Path>) -> bool {
    if let Ok(val) = std::env::var("FCITX_ADDON_DIRS") {
        if val.contains(".local/lib/fcitx5") {
            return true;
        }
    }
    if let Some(h) = home {
        let env_file = h.join(".config/environment.d/unsigned-keyboard.conf");
        if let Ok(text) = fs::read_to_string(env_file) {
            if text.contains("FCITX_ADDON_DIRS=") {
                return true;
            }
        }
    }
    false
}

fn hyprland_autostart_configured(home: Option<&Path>) -> bool {
    let Some(h) = home else { return false };
    if h.join(".config/hypr/unsigned-keyboard.conf").is_file() {
        return true;
    }
    if let Ok(text) = fs::read_to_string(h.join(".config/hypr/hyprland.conf")) {
        if text.contains("fcitx5") || text.contains("unsigned-keyboard.conf") {
            return true;
        }
    }
    false
}

fn ibus_component_exists(home: Option<&Path>) -> bool {
    if let Some(h) = home {
        if h.join(".local/share/ibus/component/unsigned.xml").is_file() {
            return true;
        }
    }
    Path::new("/usr/share/ibus/component/unsigned.xml").is_file()
}

#[derive(Debug, Clone)]
pub(crate) struct DoctorEnv {
    pub distro: String,
    pub session: String,
    pub desktop: String,
    pub has_fcitx5: bool,
    pub fcitx5_running: bool,
    pub has_fcitx5_addon: bool,
    pub fcitx5_addon_is_user_local: bool,
    pub fcitx_addon_dirs_ok: bool,
    pub hyprland_configured: bool,
    pub has_ibus: bool,
    pub ibus_running: bool,
    pub has_ibus_component: bool,
    pub has_py_gi: bool,
    pub has_curl: bool,
    pub has_gui: bool,
    pub gtk_im_module: String,
    pub qt_im_module: String,
    pub xmodifiers: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct DoctorStatus {
    pub ready: bool,
    pub headline: String,
    pub summary: String,
    pub can_auto_setup: bool,
    pub missing_packages_cmd: Option<String>,
    pub has_conflict: bool,
    pub conflict_message: Option<String>,
    pub active_framework: String,
    pub desktop: String,
    pub distro: String,
    pub packs_count: usize,
    pub models_count: usize,
    pub next_steps: Vec<String>,
    pub technical_report: String,
}

fn fcitx5_install_cmd(distro_lc: &str) -> &'static str {
    if distro_lc.contains("arch")
        || distro_lc.contains("cachyos")
        || distro_lc.contains("endeavouros")
        || distro_lc.contains("manjaro")
    {
        "sudo pacman -S fcitx5 fcitx5-gtk fcitx5-qt fcitx5-configtool"
    } else if distro_lc.contains("fedora") {
        "sudo dnf install fcitx5 fcitx5-gtk fcitx5-qt fcitx5-configtool"
    } else {
        "sudo apt install fcitx5 fcitx5-frontend-gtk3 fcitx5-frontend-qt5 fcitx5-config-qt"
    }
}

fn ibus_py_gi_install_cmd(distro_lc: &str) -> &'static str {
    if distro_lc.contains("arch")
        || distro_lc.contains("cachyos")
        || distro_lc.contains("endeavouros")
        || distro_lc.contains("manjaro")
    {
        "sudo pacman -S python-gobject"
    } else if distro_lc.contains("fedora") {
        "sudo dnf install python3-gobject"
    } else {
        "sudo apt install python3-gi"
    }
}

pub(crate) fn evaluate_doctor(env: &DoctorEnv, packs_count: usize, models_count: usize) -> DoctorStatus {
    let distro_lc = env.distro.to_ascii_lowercase();
    let desktop_lc = env.desktop.to_ascii_lowercase();
    let is_hyprland = desktop_lc.contains("hyprland");
    let is_wayland = env.session.eq_ignore_ascii_case("wayland") || is_hyprland;
    let gtk_lc = env.gtk_im_module.to_ascii_lowercase();
    let qt_lc = env.qt_im_module.to_ascii_lowercase();
    let xmod_lc = env.xmodifiers.to_ascii_lowercase();

    let mut has_conflict = false;
    let mut conflict_message: Option<String> = None;
    if env.fcitx5_running && env.ibus_running {
        has_conflict = true;
        conflict_message = Some("Both Fcitx5 and IBus are running at the same time, which can stop typing from working. Keep one enabled (Fcitx5 is recommended here) and disable the other.".into());
    } else if env.fcitx5_running && !env.ibus_running && (gtk_lc.contains("ibus") || qt_lc.contains("ibus") || xmod_lc.contains("ibus")) {
        has_conflict = true;
        conflict_message = Some("Your desktop still has old IBus settings while Fcitx5 is running. Remove old IBus environment settings and log out and back in.".into());
    } else if env.ibus_running && !env.fcitx5_running && (gtk_lc.contains("fcitx") || qt_lc.contains("fcitx") || xmod_lc.contains("fcitx")) {
        has_conflict = true;
        conflict_message = Some("Your desktop still has old Fcitx5 settings while IBus is running. Remove old Fcitx5 environment settings and log out and back in.".into());
    }

    let mut missing_packages_cmd: Option<String> = None;
    let mut can_auto_setup = false;
    let mut next_steps: Vec<String> = Vec::new();

    if let Some(msg) = &conflict_message {
        next_steps.push(msg.clone());
    }

    let prefer_fcitx5 = env.fcitx5_running
        || (env.has_fcitx5
            && !env.ibus_running
            && (is_hyprland
                || desktop_lc.contains("kde")
                || desktop_lc.contains("sway")
                || !env.has_ibus));

    if !env.has_fcitx5 && !env.has_ibus {
        let cmd = fcitx5_install_cmd(&distro_lc).to_string();
        next_steps.push("Install the system keyboard service (Fcitx5) using your system package manager.".into());
        next_steps.push("Then click 'Set Up Keyboard' to finish enabling Unsigned Keyboard.".into());
        missing_packages_cmd = Some(cmd);
    } else if is_hyprland && !env.has_fcitx5 {
        let cmd = fcitx5_install_cmd(&distro_lc).to_string();
        next_steps.push("Install Fcitx5 using your system package manager (recommended for your desktop).".into());
        next_steps.push("Then click 'Set Up Keyboard' to finish enabling Unsigned Keyboard.".into());
        missing_packages_cmd = Some(cmd);
    } else if prefer_fcitx5 {
        let needs_fcitx_setup = !env.has_fcitx5_addon
            || (env.fcitx5_addon_is_user_local && !env.fcitx_addon_dirs_ok)
            || (is_hyprland && !env.hyprland_configured)
            || (!env.fcitx5_running && !env.ibus_running && (is_hyprland || is_wayland));
        if needs_fcitx_setup {
            can_auto_setup = true;
            next_steps.push("Click 'Set Up Keyboard' to enable and start Unsigned Keyboard automatically.".into());
        }
    } else if env.has_ibus || env.ibus_running {
        if !env.has_py_gi {
            let cmd = ibus_py_gi_install_cmd(&distro_lc).to_string();
            next_steps.push("Install the missing IBus helper package using your system package manager.".into());
            missing_packages_cmd = Some(cmd);
        } else if !env.has_ibus_component {
            can_auto_setup = true;
            next_steps.push("Click 'Set Up Keyboard' to register Unsigned Keyboard with IBus automatically.".into());
        }
    }

    if packs_count == 0 {
        next_steps.push("No language packs found. Re-run the installer to restore bundled languages.".into());
    }

    let active_framework = if env.fcitx5_running {
        "Fcitx5".to_string()
    } else if env.ibus_running {
        "IBus".to_string()
    } else if env.has_fcitx5 {
        "Fcitx5 (not started)".to_string()
    } else if env.has_ibus {
        "IBus (not started)".to_string()
    } else {
        "None".to_string()
    };

    let ready = next_steps.is_empty();
    let (headline, summary) = if ready {
        (
            "Ready to type".to_string(),
            "Unsigned Keyboard is enabled. Switch languages with Ctrl+Space (or Super+Space), or add your languages in Keyboard Settings.".to_string(),
        )
    } else if has_conflict {
        (
            "Keyboard conflict detected".to_string(),
            conflict_message.clone().unwrap_or_default(),
        )
    } else if missing_packages_cmd.is_some() {
        (
            "One system package needed".to_string(),
            "Install the keyboard service below, then click Set Up Keyboard.".to_string(),
        )
    } else if can_auto_setup {
        (
            "Finish automatic setup".to_string(),
            "Unsigned Keyboard can configure your desktop and start the keyboard service automatically.".to_string(),
        )
    } else {
        (
            "Setup incomplete".to_string(),
            next_steps.first().cloned().unwrap_or_default(),
        )
    };

    let mut report = String::new();
    report.push_str("Unsigned Keyboard · Linux Diagnostics\n");
    report.push_str("-------------------------------------\n");
    report.push_str(&format!("Distro:            {}\n", env.distro));
    report.push_str(&format!("Desktop:           {} (session: {})\n", env.desktop, env.session));
    report.push_str(&format!(
        "Fcitx5:            {} ({})\n",
        if env.has_fcitx5 { "installed" } else { "not found" },
        if env.fcitx5_running { "running" } else { "not running" }
    ));
    report.push_str(&format!(
        "Fcitx5 addon:      {}\n",
        if env.has_fcitx5_addon { "installed" } else { "not installed" }
    ));
    report.push_str(&format!(
        "IBus:              {} ({})\n",
        if env.has_ibus { "installed" } else { "not found" },
        if env.ibus_running { "running" } else { "not running" }
    ));
    report.push_str(&format!(
        "IBus component:    {}\n",
        if env.has_ibus_component { "installed" } else { "not installed" }
    ));
    report.push_str(&format!(
        "Python3 GI (IBus): {}\n",
        if env.has_py_gi { "OK" } else { "missing" }
    ));
    report.push_str(&format!(
        "Desktop GUI:       {}\n",
        if env.has_gui { "installed" } else { "not found" }
    ));
    report.push_str(&format!(
        "curl (registry):   {}\n",
        if env.has_curl { "OK" } else { "missing" }
    ));
    report.push_str(&format!("Active packs:      {packs_count}\n"));
    report.push_str(&format!("Offline models:    {models_count}\n"));

    if !next_steps.is_empty() {
        report.push_str("\nNext steps:\n");
        for step in &next_steps {
            report.push_str(&format!("  - {step}\n"));
        }
    } else {
        report.push_str("\nStatus: Ready. Switch languages with Ctrl+Space (or Super+Space).\n");
    }

    DoctorStatus {
        ready,
        headline,
        summary,
        can_auto_setup,
        missing_packages_cmd,
        has_conflict,
        conflict_message,
        active_framework,
        desktop: env.desktop.clone(),
        distro: env.distro.clone(),
        packs_count,
        models_count,
        next_steps,
        technical_report: report,
    }
}

pub(crate) fn format_doctor_report(env: &DoctorEnv, packs_count: usize, models_count: usize) -> String {
    evaluate_doctor(env, packs_count, models_count).technical_report
}

fn probe_doctor_env() -> DoctorEnv {
    let home = std::env::var_os("HOME").map(PathBuf::from);
    let addon_so = find_fcitx5_addon_so(home.as_deref());
    let addon_is_user_local = addon_so
        .as_ref()
        .zip(home.as_ref())
        .is_some_and(|(p, h)| p.starts_with(h.join(".local/lib/fcitx5")));
    let has_gui = command_exists("unsigned-keyboard-gui")
        || home.as_ref().is_some_and(|h| h.join(".local/bin/unsigned-keyboard-gui").is_file())
        || Path::new("/usr/local/bin/unsigned-keyboard-gui").is_file()
        || Path::new("/usr/bin/unsigned-keyboard-gui").is_file();
    let fcitx5_running = process_running("fcitx5");
    let fcitx_addon_dirs_ok = has_fcitx_addon_dirs_configured(home.as_deref())
        && (!fcitx5_running
            || !addon_is_user_local
            || home
                .as_ref()
                .is_some_and(|h| running_fcitx5_has_addon_dir(&h.join(".local/lib/fcitx5"))));
    DoctorEnv {
        distro: detect_distro(),
        session: std::env::var("XDG_SESSION_TYPE").unwrap_or_else(|_| "unknown".into()),
        desktop: std::env::var("XDG_CURRENT_DESKTOP").unwrap_or_else(|_| "unknown".into()),
        has_fcitx5: command_exists("fcitx5"),
        fcitx5_running,
        has_fcitx5_addon: addon_so.is_some() && fcitx5_addon_conf_exists(home.as_deref()),
        fcitx5_addon_is_user_local: addon_is_user_local,
        fcitx_addon_dirs_ok,
        hyprland_configured: hyprland_autostart_configured(home.as_deref()),
        has_ibus: command_exists("ibus"),
        ibus_running: process_running("ibus-daemon"),
        has_ibus_component: ibus_component_exists(home.as_deref()),
        has_py_gi: python_has_gi_ibus(),
        has_curl: command_exists("curl"),
        has_gui,
        gtk_im_module: std::env::var("GTK_IM_MODULE").unwrap_or_default(),
        qt_im_module: std::env::var("QT_IM_MODULE").unwrap_or_default(),
        xmodifiers: std::env::var("XMODIFIERS").unwrap_or_default(),
    }
}

pub fn doctor_report(engine: &Engine, user_root: &Path) -> String {
    let env = probe_doctor_env();
    let packs_count = engine.store().list().len();
    let models_count = list_installed_models(user_root).len();
    format_doctor_report(&env, packs_count, models_count)
}

pub fn doctor_json(engine: &Engine, user_root: &Path) -> String {
    let env = probe_doctor_env();
    let packs_count = engine.store().list().len();
    let models_count = list_installed_models(user_root).len();
    let status = evaluate_doctor(&env, packs_count, models_count);
    serde_json::to_string_pretty(&status).unwrap_or_else(|_| "{}".into())
}

fn configure_fcitx5(is_root: bool, wrapper_dir: &Path, user_root: &Path) -> Result<String, String> {
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| user_root.to_path_buf());
    let system_fcitx5_libdir = detect_system_fcitx5_libdir();
    let (lib_dir, addon_dir) = if is_root {
        (PathBuf::from(system_fcitx5_libdir), PathBuf::from("/usr/share/fcitx5/addon"))
    } else {
        (home.join(".local/lib/fcitx5"), home.join(".local/share/fcitx5/addon"))
    };
    fs::create_dir_all(&lib_dir).map_err(|e| format!("{}: {e}", lib_dir.display()))?;
    fs::create_dir_all(&addon_dir).map_err(|e| format!("{}: {e}", addon_dir.display()))?;

    let mut report = String::new();
    let dest_so = lib_dir.join("libunsigned-fcitx5.so");
    let candidate_sources = [
        wrapper_dir.join("libunsigned-fcitx5.so"),
        user_root.join("libexec/libunsigned-fcitx5.so"),
        PathBuf::from("/usr/libexec/libunsigned-fcitx5.so"),
        PathBuf::from("/usr/lib/fcitx5/libunsigned-fcitx5.so"),
        PathBuf::from("/usr/lib/x86_64-linux-gnu/fcitx5/libunsigned-fcitx5.so"),
    ];
    if let Some(src_so) = candidate_sources.iter().find(|p| p.is_file() && *p != &dest_so) {
        fs::copy(src_so, &dest_so).map_err(|e| format!("{}: {e}", dest_so.display()))?;
        report.push_str(&format!("Installed Fcitx5 addon library: {}\n", dest_so.display()));
    } else if dest_so.is_file() {
        report.push_str(&format!("Fcitx5 addon library present: {}\n", dest_so.display()));
    } else {
        report.push_str("Warning: libunsigned-fcitx5.so was not found in wrapper dir; build or reinstall with Fcitx5 addon support.\n");
    }

    let conf = format!(
        "[Addon]\nName=Unsigned Keyboard\nComment=Phonetic and Romanized Indian-language input method powered by Unsigned Keyboard\nCategory=InputMethod\nVersion={}\nLibrary=libunsigned-fcitx5\nType=SharedLibrary\nConfigurable=False\nOnDemand=False\n",
        env!("CARGO_PKG_VERSION")
    );
    let conf_path = addon_dir.join("unsigned.conf");
    fs::write(&conf_path, conf).map_err(|e| format!("{}: {e}", conf_path.display()))?;
    report.push_str(&format!("Configured Fcitx5 addon: {}\n", conf_path.display()));

    let addon_dirs_val = format!("{}:{}", lib_dir.display(), system_fcitx5_libdir);
    if !is_root {
        let env_dir = home.join(".config/environment.d");
        fs::create_dir_all(&env_dir).map_err(|e| format!("{}: {e}", env_dir.display()))?;
        let env_file = env_dir.join("unsigned-keyboard.conf");
        let env_content = format!(
            "# Unsigned Keyboard user-local Fcitx5 addon search path (preserves system addons)\nFCITX_ADDON_DIRS={addon_dirs_val}\n"
        );
        fs::write(&env_file, env_content).map_err(|e| format!("{}: {e}", env_file.display()))?;
        report.push_str(&format!("Configured Fcitx5 addon path: {}\n", env_file.display()));

        // Automatically configure Hyprland autostart & IM env via a managed drop-in
        let desktop_lc = std::env::var("XDG_CURRENT_DESKTOP").unwrap_or_default().to_ascii_lowercase();
        let hypr_dir = home.join(".config/hypr");
        let hypr_main = hypr_dir.join("hyprland.conf");
        if desktop_lc.contains("hyprland") || hypr_main.is_file() {
            if fs::create_dir_all(&hypr_dir).is_ok() {
                let dropin = hypr_dir.join("unsigned-keyboard.conf");
                let dropin_content = format!(
                    "# Managed by Unsigned Keyboard — safe to delete if you uninstall\nexec-once = fcitx5 -d\nenv = QT_IM_MODULE,fcitx\nenv = XMODIFIERS,@im=fcitx\nenv = SDL_IM_MODULE,fcitx\nenv = FCITX_ADDON_DIRS,{addon_dirs_val}\n"
                );
                if fs::write(&dropin, dropin_content).is_ok() {
                    report.push_str(&format!("Configured Hyprland autostart: {}\n", dropin.display()));
                    if let Ok(existing) = fs::read_to_string(&hypr_main) {
                        if !existing.contains("unsigned-keyboard.conf") {
                            let mut updated = existing;
                            if !updated.ends_with('\n') && !updated.is_empty() {
                                updated.push('\n');
                            }
                            updated.push_str("\n# Unsigned Keyboard\nsource = ~/.config/hypr/unsigned-keyboard.conf\n");
                            if fs::write(&hypr_main, updated).is_ok() {
                                report.push_str(&format!("Enabled in {}\n", hypr_main.display()));
                            }
                        }
                    }
                }
            }
        } else if command_exists("fcitx5") {
            // Ensure Fcitx5 starts automatically on login for non-Hyprland desktops
            let autostart_dir = home.join(".config/autostart");
            let desktop_a = autostart_dir.join("fcitx5.desktop");
            let desktop_b = autostart_dir.join("org.fcitx.Fcitx5.desktop");
            if !desktop_a.is_file() && !desktop_b.is_file() && fs::create_dir_all(&autostart_dir).is_ok() {
                let entry = "[Desktop Entry]\nType=Application\nName=Fcitx 5\nExec=fcitx5 -d\nX-GNOME-Autostart-enabled=true\n";
                if fs::write(&desktop_a, entry).is_ok() {
                    report.push_str(&format!("Enabled Fcitx5 autostart: {}\n", desktop_a.display()));
                }
            }
        }
    }

    let has_display = std::env::var_os("WAYLAND_DISPLAY").is_some() || std::env::var_os("DISPLAY").is_some();
    if process_running("fcitx5") {
        if !is_root && !running_fcitx5_has_addon_dir(&lib_dir) && has_display && command_exists("fcitx5") {
            let mut cmd = Command::new("fcitx5");
            cmd.args(["-d", "-r"])
                .env("FCITX_ADDON_DIRS", &addon_dirs_val)
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null());
            if cmd.spawn().is_ok() {
                report.push_str("Restarted Fcitx5 with Unsigned Keyboard addon path.\n");
            }
        } else if command_exists("fcitx5-remote") {
            let _ = Command::new("fcitx5-remote").arg("-r").status();
            report.push_str("Reloaded Fcitx5.\n");
        }
    } else if !is_root && has_display && command_exists("fcitx5") && !process_running("ibus-daemon") {
        let mut cmd = Command::new("fcitx5");
        cmd.arg("-d")
            .env("FCITX_ADDON_DIRS", &addon_dirs_val)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null());
        if cmd.spawn().is_ok() {
            report.push_str("Started Fcitx5 keyboard service.\n");
        }
    }
    report.push_str("Unsigned Keyboard is ready. Open Keyboard Settings to add your installed Unsigned languages, and switch languages with Ctrl+Space.\n");
    Ok(report)
}

fn configure_ibus(is_root: bool, bin_path: &Path, wrapper_dir: &Path, user_root: &Path) -> Result<String, String> {
    let mut report = String::new();
    let component_dir = if is_root {
        PathBuf::from("/usr/share/ibus/component")
    } else {
        let home = std::env::var_os("HOME")
            .map(PathBuf::from)
            .unwrap_or_else(|| user_root.to_path_buf());
        home.join(".local/share/ibus/component")
    };
    fs::create_dir_all(&component_dir).map_err(|e| format!("{}: {e}", component_dir.display()))?;
    let py = wrapper_dir.join("ibus-engine-unsigned.py");
    let xml = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<component>\n    <name>in.unsigned.IBus.Unsigned</name>\n    <description>Unsigned Keyboard Input Method Engine</description>\n    <exec>{} --ibus</exec>\n    <version>{}</version>\n    <author>Unsigned Labs</author>\n    <license>MIT</license>\n    <homepage>https://keyboard.unsigned.in</homepage>\n    <textdomain>ibus-unsigned</textdomain>\n    <engines exec=\"{} --ibus-xml\" />\n</component>\n",
        py.display(),
        env!("CARGO_PKG_VERSION"),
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
    Ok(report)
}

pub fn setup_framework(
    _methods: &[serde_json::Value],
    framework: &str,
    bin_path: &Path,
    wrapper_dir: &Path,
    user_root: &Path,
) -> Result<String, String> {
    let is_root = fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|s| {
            s.lines()
                .find(|l| l.starts_with("Uid:"))
                .and_then(|l| l.split_whitespace().nth(2))
                .map(|euid| euid == "0")
        })
        .unwrap_or(false);

    let desktop_lc = std::env::var("XDG_CURRENT_DESKTOP").unwrap_or_default().to_ascii_lowercase();
    let has_fcitx5 = command_exists("fcitx5");
    let fcitx5_running = process_running("fcitx5");
    let has_ibus = command_exists("ibus");
    let ibus_running = process_running("ibus-daemon");

    let resolved = match framework {
        "fcitx5" => "fcitx5",
        "ibus" => "ibus",
        "both" => "both",
        "auto" => {
            if fcitx5_running {
                "fcitx5"
            } else if ibus_running {
                "ibus"
            } else if (desktop_lc.contains("hyprland") || desktop_lc.contains("kde") || desktop_lc.contains("sway")) && has_fcitx5 {
                "fcitx5"
            } else if has_fcitx5 && !has_ibus {
                "fcitx5"
            } else if has_ibus {
                "ibus"
            } else if has_fcitx5 {
                "fcitx5"
            } else {
                return Err("Neither Fcitx5 nor IBus was found on this system. Install Fcitx5 (recommended) or IBus using your system package manager, then try setup again.".into());
            }
        }
        other => return Err(format!("unknown framework '{other}' (expected auto, fcitx5, ibus, or both)")),
    };

    let mut report = String::new();
    match resolved {
        "fcitx5" => {
            if !has_fcitx5 && !fcitx5_running {
                report.push_str("Note: fcitx5 binary is not installed yet; installing addon files anyway so it works once fcitx5 is installed.\n");
            }
            report.push_str(&configure_fcitx5(is_root, wrapper_dir, user_root)?);
        }
        "ibus" => {
            if !has_ibus && !ibus_running {
                report.push_str("Note: ibus binary is not installed yet; installing component XML anyway so it works once ibus is installed.\n");
            }
            report.push_str(&configure_ibus(is_root, bin_path, wrapper_dir, user_root)?);
        }
        "both" => {
            report.push_str(&configure_fcitx5(is_root, wrapper_dir, user_root)?);
            report.push_str(&configure_ibus(is_root, bin_path, wrapper_dir, user_root)?);
        }
        _ => unreachable!(),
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

/// The catalog entries `pack` installs: its `install` closure, or the pack alone.
fn install_closure<'a>(catalog: &'a RegistryCatalog, pack: &'a RegistryPackEntry) -> Result<Vec<&'a RegistryPackEntry>, String> {
    if pack.install.is_empty() {
        return Ok(vec![pack]);
    }
    pack.install
        .iter()
        .map(|r| {
            catalog
                .packs
                .iter()
                .find(|p| p.id == r.id && p.version == r.version)
                .ok_or_else(|| format!("catalog has no {} {} that {} needs", r.id, r.version, pack.id))
        })
        .collect()
}

/// Imports the downloaded packs as one set, so a way to type is checked together with the packs
/// it needs, in any order. Returns the ids to save.
fn import_together(engine: &mut Engine, packs: &[(String, Vec<u8>)]) -> Result<Vec<String>, String> {
    let files: Vec<(String, Vec<u8>)> = packs.iter().map(|(id, bytes)| (format!("{id}.zip"), bytes.clone())).collect();
    let set = write_zip(&files).map_err(|e| e.to_string())?;
    Ok(serde_json::from_str(&engine.import(&set, true)?).unwrap())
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

            // Typing/layout/dictionary/theme pack: install it with every pack in its `install` closure.
            let to_fetch = install_closure(&catalog, pack)?;
            let mut downloaded = Vec::new();
            for entry in to_fetch {
                let bytes = curl_bytes(&format!("{base}/objects/{}.zip", entry.sha256))?;
                if bytes.len() as u64 != entry.size || sha256_hex(&bytes) != entry.sha256 {
                    return Err(format!("integrity mismatch for {}", entry.id));
                }
                downloaded.push((entry.id.clone(), bytes));
            }
            let packs_dir = user_root.join("packs");
            fs::create_dir_all(&packs_dir).map_err(|e| e.to_string())?;
            let mut installed_ids = Vec::new();
            for id in import_together(engine, &downloaded)? {
                if let Some(saved) = engine.imported_bytes(&id) {
                    fs::write(packs_dir.join(format!("{id}.zip")), saved).map_err(|e| e.to_string())?;
                    installed_ids.push(id);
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

#[cfg(test)]
mod tests {
    use super::*;

    fn base_env() -> DoctorEnv {
        DoctorEnv {
            distro: "Arch Linux".into(),
            session: "wayland".into(),
            desktop: "Hyprland".into(),
            has_fcitx5: true,
            fcitx5_running: true,
            has_fcitx5_addon: true,
            fcitx5_addon_is_user_local: false,
            fcitx_addon_dirs_ok: true,
            hyprland_configured: true,
            has_ibus: false,
            ibus_running: false,
            has_ibus_component: false,
            has_py_gi: false,
            has_curl: true,
            has_gui: true,
            gtk_im_module: String::new(),
            qt_im_module: "fcitx".into(),
            xmodifiers: "@im=fcitx".into(),
        }
    }

    fn assert_no_cli_or_jargon(status: &DoctorStatus) {
        let forbidden = [
            "unsigned-keyboard setup",
            "--framework",
            "hyprland.conf",
            "FCITX_ADDON_DIRS",
            "QT_IM_MODULE",
            "GTK_IM_MODULE",
            "XMODIFIERS",
        ];
        let mut texts = vec![status.headline.as_str(), status.summary.as_str()];
        if let Some(msg) = &status.conflict_message {
            texts.push(msg.as_str());
        }
        for step in &status.next_steps {
            texts.push(step.as_str());
        }
        for text in texts {
            for term in forbidden {
                assert!(
                    !text.contains(term),
                    "user-facing doctor text must not contain '{term}': {text}"
                );
            }
        }
    }

    fn fixture_pack(id: &str) -> (String, Vec<u8>) {
        let dir = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../fixtures/packs").join(id);
        let manifest = fs::read(dir.join("pack.json")).unwrap();
        let listed: serde_json::Value = serde_json::from_slice(&manifest).unwrap();
        let mut files = vec![("pack.json".to_string(), manifest)];
        for file in listed["files"].as_array().into_iter().flatten() {
            let path = file["path"].as_str().unwrap();
            files.push((path.to_string(), fs::read(dir.join(path)).unwrap()));
        }
        (id.to_string(), write_zip(&files).unwrap())
    }

    #[test]
    fn installs_a_way_to_type_before_the_packs_it_needs() {
        let mut engine = Engine::new();
        let packs: Vec<(String, Vec<u8>)> = [
            "org.example.input.toy",
            "org.example.dictionary.toy",
            "org.example.layout.letters",
            "org.example.transliteration.toy",
        ]
        .into_iter()
        .map(fixture_pack)
        .collect();
        let mut ids = import_together(&mut engine, &packs).unwrap();
        ids.sort();
        assert_eq!(
            ids,
            [
                "org.example.dictionary.toy",
                "org.example.input.toy",
                "org.example.layout.letters",
                "org.example.transliteration.toy",
            ]
        );
        assert!(engine.imported_bytes("org.example.input.toy").is_some());
    }

    #[test]
    fn refuses_an_install_closure_the_catalog_lacks() {
        let catalog: RegistryCatalog = serde_json::from_value(serde_json::json!({
            "schema_version": 1,
            "packs": [{
                "id": "org.example.input.toy", "version": "1.0.0", "kind": "input_method", "name": "Toy",
                "size": 1, "sha256": "00", "license": "MIT",
                "install": [
                    {"id": "org.example.input.toy", "version": "1.0.0"},
                    {"id": "org.example.transliteration.toy", "version": "1.0.0"}
                ]
            }]
        }))
        .unwrap();
        let err = install_closure(&catalog, &catalog.packs[0]).unwrap_err();
        assert!(err.contains("org.example.transliteration.toy 1.0.0"), "{err}");
    }

    #[test]
    fn doctor_ready_when_fcitx5_configured_and_running() {
        let status = evaluate_doctor(&base_env(), 4, 0);
        assert!(status.ready);
        assert!(!status.can_auto_setup);
        assert!(!status.has_conflict);
        assert!(status.missing_packages_cmd.is_none());
        assert!(status.next_steps.is_empty());
        assert_eq!(status.active_framework, "Fcitx5");
        assert!(status.technical_report.contains("Unsigned Keyboard · Linux Diagnostics"));
        assert!(status.technical_report.contains("Active packs:      4"));
        assert_no_cli_or_jargon(&status);
    }

    #[test]
    fn doctor_detects_missing_ibus_component_and_allows_auto_setup() {
        let mut env = base_env();
        env.desktop = "GNOME".into();
        env.has_fcitx5 = false;
        env.fcitx5_running = false;
        env.has_fcitx5_addon = false;
        env.has_ibus = true;
        env.ibus_running = true;
        env.has_py_gi = true;
        env.has_ibus_component = false;
        env.qt_im_module.clear();
        env.xmodifiers.clear();

        let status = evaluate_doctor(&env, 3, 1);
        assert!(!status.ready);
        assert!(status.can_auto_setup);
        assert!(status.missing_packages_cmd.is_none());
        assert_eq!(status.active_framework, "IBus");
        assert!(status.technical_report.contains("IBus component:    not installed"));
        assert_no_cli_or_jargon(&status);

        env.has_ibus_component = true;
        let ready_status = evaluate_doctor(&env, 3, 1);
        assert!(ready_status.ready);
        assert!(!ready_status.can_auto_setup);
        assert!(ready_status.technical_report.contains("IBus component:    installed"));
        assert_no_cli_or_jargon(&ready_status);
    }

    #[test]
    fn doctor_respects_running_ibus_even_when_fcitx5_is_installed() {
        let mut env = base_env();
        env.desktop = "GNOME".into();
        env.has_fcitx5 = true;
        env.fcitx5_running = false;
        env.has_fcitx5_addon = false;
        env.has_ibus = true;
        env.ibus_running = true;
        env.has_py_gi = true;
        env.has_ibus_component = true;
        env.qt_im_module.clear();
        env.xmodifiers.clear();

        let status = evaluate_doctor(&env, 2, 0);
        assert!(status.ready);
        assert!(!status.can_auto_setup);
        assert_eq!(status.active_framework, "IBus");
        assert_no_cli_or_jargon(&status);
    }

    #[test]
    fn doctor_reports_missing_packages_and_conflicts_in_plain_language() {
        let mut none_env = base_env();
        none_env.has_fcitx5 = false;
        none_env.fcitx5_running = false;
        none_env.has_ibus = false;
        none_env.ibus_running = false;
        let none_status = evaluate_doctor(&none_env, 2, 0);
        assert!(!none_status.ready);
        assert!(none_status.missing_packages_cmd.as_deref().is_some_and(|c| c.contains("pacman")));
        assert_no_cli_or_jargon(&none_status);

        let mut conflict_env = base_env();
        conflict_env.ibus_running = true;
        conflict_env.has_ibus = true;
        let conflict_status = evaluate_doctor(&conflict_env, 2, 0);
        assert!(!conflict_status.ready);
        assert!(conflict_status.has_conflict);
        assert!(conflict_status.conflict_message.is_some());
        assert_no_cli_or_jargon(&conflict_status);
    }

    #[test]
    fn ibus_component_exists_detects_user_local_xml() {
        let tmp = std::env::temp_dir().join(format!("unsigned-ibus-comp-test-{}", std::process::id()));
        let comp_dir = tmp.join(".local/share/ibus/component");
        fs::create_dir_all(&comp_dir).unwrap();
        fs::write(comp_dir.join("unsigned.xml"), "<component/>").unwrap();
        assert!(ibus_component_exists(Some(&tmp)));
        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn environ_has_fcitx_addon_dir_matches_exact_entry() {
        let lib_dir = Path::new("/home/human/.local/lib/fcitx5");
        assert!(environ_has_fcitx_addon_dir(
            b"PATH=/usr/bin\0FCITX_ADDON_DIRS=/home/human/.local/lib/fcitx5:/usr/lib64/fcitx5\0",
            lib_dir,
        ));
        assert!(environ_has_fcitx_addon_dir(
            b"FCITX_ADDON_DIRS=/usr/lib64/fcitx5:/home/human/.local/lib/fcitx5/\0",
            lib_dir,
        ));
        assert!(!environ_has_fcitx_addon_dir(
            b"XDG_DATA_DIRS=/usr/share\0",
            lib_dir,
        ));
        assert!(!environ_has_fcitx_addon_dir(
            b"FCITX_ADDON_DIRS=/usr/lib64/fcitx5\0",
            lib_dir,
        ));
    }
}
