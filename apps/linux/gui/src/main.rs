mod theme;

use eframe::egui;
use serde::Deserialize;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::mpsc::{self, Receiver, Sender};
use std::thread;
use theme::{Palette, ThemeMode};

const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Tab {
    Home,
    Languages,
    Typing,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Framework {
    Auto,
    Fcitx5,
    IBus,
    Both,
}

impl Framework {
    fn as_arg(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::Fcitx5 => "fcitx5",
            Self::IBus => "ibus",
            Self::Both => "both",
        }
    }

    fn label(self) -> &'static str {
        match self {
            Self::Auto => "Automatic (Recommended)",
            Self::Fcitx5 => "Fcitx5 (Wayland / Hyprland / KDE)",
            Self::IBus => "IBus (GNOME / X11)",
            Self::Both => "Both (Fcitx5 + IBus)",
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
struct DoctorStatus {
    ready: bool,
    headline: String,
    summary: String,
    can_auto_setup: bool,
    missing_packages_cmd: Option<String>,
    has_conflict: bool,
    conflict_message: Option<String>,
    active_framework: String,
    desktop: String,
    #[allow(dead_code)]
    distro: String,
    packs_count: usize,
    models_count: usize,
    #[allow(dead_code)]
    next_steps: Vec<String>,
    technical_report: String,
}

impl DoctorStatus {
    fn fallback(raw: String) -> Self {
        Self {
            ready: false,
            headline: "Could not check keyboard status".to_string(),
            summary: "Open Technical details below to inspect the diagnostic log.".to_string(),
            can_auto_setup: true,
            missing_packages_cmd: None,
            has_conflict: false,
            conflict_message: None,
            active_framework: "Unknown".to_string(),
            desktop: "Unknown".to_string(),
            distro: "Linux".to_string(),
            packs_count: 0,
            models_count: 0,
            next_steps: Vec::new(),
            technical_report: raw,
        }
    }
}

#[derive(Debug, Clone)]
struct PackRow {
    id: String,
    version: String,
    name: String,
    flags: Vec<String>,
    problem: Option<String>,
}

impl PackRow {
    fn is_off(&self) -> bool {
        self.flags.iter().any(|f| f == "off")
    }

    fn is_removed(&self) -> bool {
        self.flags.iter().any(|f| f == "removed")
    }
}

#[derive(Debug, Clone, Deserialize)]
struct SettingsState {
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

impl Default for SettingsState {
    fn default() -> Self {
        Self {
            autocorrect: true,
            next_word: true,
            incognito: false,
        }
    }
}

enum TaskResult {
    Doctor(DoctorStatus),
    Setup { ok: bool, output: String },
    Packs { rows: Vec<PackRow>, raw: String },
    PackAction {
        id: String,
        action: String,
        ok: bool,
        output: String,
    },
    SettingsLoaded(SettingsState),
    SettingUpdated { ok: bool, message: String },
    ClearedLearned { message: String },
}

fn is_executable(path: &Path) -> bool {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        path.is_file()
            && std::fs::metadata(path)
                .map(|m| m.permissions().mode() & 0o111 != 0)
                .unwrap_or(false)
    }
    #[cfg(not(unix))]
    {
        path.is_file()
    }
}

fn find_cli_binary() -> PathBuf {
    if let Ok(env_bin) = std::env::var("UNSIGNED_KEYBOARD_BIN") {
        let p = PathBuf::from(env_bin);
        if is_executable(&p) {
            return p;
        }
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            for name in ["unsigned-keyboard", "ibus-engine-unsigned"] {
                let sibling = dir.join(name);
                if is_executable(&sibling) {
                    return sibling;
                }
            }
        }
    }
    if let Some(home) = std::env::var_os("HOME").map(PathBuf::from) {
        for name in ["unsigned-keyboard", "ibus-engine-unsigned"] {
            let local = home.join(".local/bin").join(name);
            if is_executable(&local) {
                return local;
            }
        }
    }
    for candidate in [
        "/usr/local/bin/unsigned-keyboard",
        "/usr/bin/unsigned-keyboard",
        "/usr/local/bin/ibus-engine-unsigned",
        "/usr/bin/ibus-engine-unsigned",
    ] {
        let p = PathBuf::from(candidate);
        if is_executable(&p) {
            return p;
        }
    }
    PathBuf::from("unsigned-keyboard")
}

struct CliOutput {
    ok: bool,
    stdout: String,
    stderr: String,
}

impl CliOutput {
    /// Returns stdout on success (falling back to stderr only if stdout is empty),
    /// and surfaces stderr (or stdout if stderr is empty) on failure.
    fn display_output(&self) -> String {
        if self.ok {
            if self.stdout.trim().is_empty() && !self.stderr.trim().is_empty() {
                self.stderr.clone()
            } else {
                self.stdout.clone()
            }
        } else if !self.stderr.trim().is_empty() {
            self.stderr.clone()
        } else {
            self.stdout.clone()
        }
    }
}

fn run_cli(cli: &Path, args: &[&str]) -> CliOutput {
    match Command::new(cli).args(args).output() {
        Ok(out) => CliOutput {
            ok: out.status.success(),
            stdout: String::from_utf8_lossy(&out.stdout).into_owned(),
            stderr: String::from_utf8_lossy(&out.stderr).into_owned(),
        },
        Err(e) => CliOutput {
            ok: false,
            stdout: String::new(),
            stderr: format!("Failed to run {}: {e}", cli.display()),
        },
    }
}

fn command_on_path(name: &str) -> bool {
    let Some(path_var) = std::env::var_os("PATH") else {
        return false;
    };
    std::env::split_paths(&path_var).any(|dir| is_executable(&dir.join(name)))
}

fn launch_detached(program: &str, args: &[&str]) -> bool {
    Command::new(program)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .is_ok()
}

fn open_keyboard_settings(active_framework: &str, desktop: &str) -> Result<&'static str, &'static str> {
    let fw_lc = active_framework.to_ascii_lowercase();
    let desktop_lc = desktop.to_ascii_lowercase();

    if fw_lc.contains("fcitx") {
        for cmd in ["fcitx5-configtool", "fcitx5-config-qt"] {
            if command_on_path(cmd) && launch_detached(cmd, &[]) {
                return Ok("Opened Fcitx5 keyboard settings.");
            }
        }
    }

    if desktop_lc.contains("gnome") && command_on_path("gnome-control-center") {
        if launch_detached("gnome-control-center", &["keyboard"]) {
            return Ok("Opened GNOME Keyboard Settings.");
        }
    }

    if desktop_lc.contains("kde") || desktop_lc.contains("plasma") {
        for cmd in ["systemsettings", "systemsettings5"] {
            if command_on_path(cmd) && launch_detached(cmd, &["kcm_fcitx5"]) {
                return Ok("Opened KDE Keyboard Settings.");
            }
        }
    }

    if command_on_path("fcitx5-configtool") && launch_detached("fcitx5-configtool", &[]) {
        return Ok("Opened Fcitx5 keyboard settings.");
    }
    if command_on_path("ibus-setup") && launch_detached("ibus-setup", &[]) {
        return Ok("Opened IBus preferences.");
    }

    Err("Could not find a desktop keyboard settings app (fcitx5-configtool or ibus-setup).")
}

fn parse_packs(text: &str) -> Vec<PackRow> {
    let mut rows = Vec::new();
    for raw_line in text.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        let mut problem = None;
        let main_part = if let Some(idx) = line.rfind("  (") {
            if line.ends_with(')') {
                problem = Some(line[idx + 3..line.len() - 1].to_string());
                &line[..idx]
            } else {
                line
            }
        } else {
            line
        };
        let parts: Vec<&str> = main_part
            .split("  ")
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .collect();
        if parts.is_empty() {
            continue;
        }
        let id = parts[0].to_string();
        let version = parts.get(1).copied().unwrap_or("-").to_string();
        let name = parts.get(2).copied().unwrap_or(&id).to_string();
        let flags = parts
            .get(3)
            .map(|f| {
                f.split(',')
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(ToString::to_string)
                    .collect()
            })
            .unwrap_or_default();
        rows.push(PackRow {
            id,
            version,
            name,
            flags,
            problem,
        });
    }
    rows
}

struct UnsignedGuiApp {
    cli_bin: PathBuf,
    theme_mode: ThemeMode,
    tab: Tab,
    tx: Sender<TaskResult>,
    rx: Receiver<TaskResult>,
    busy_count: usize,
    status_msg: String,

    doctor: Option<DoctorStatus>,
    copied_install_cmd: bool,
    copied_diagnostics: bool,

    framework: Framework,
    setup_output: String,
    setup_succeeded: Option<bool>,

    packs: Vec<PackRow>,
    packs_raw: String,
    pack_search: String,
    pending_force_disable: Option<(String, String)>,

    settings: SettingsState,
    confirm_clear_learned: bool,
}

impl UnsignedGuiApp {
    fn new(cc: &eframe::CreationContext<'_>) -> Self {
        let (tx, rx) = mpsc::channel();
        let cli_bin = find_cli_binary();
        let theme_mode = ThemeMode::Dark;
        theme::apply_visuals(&cc.egui_ctx, theme_mode);
        let mut app = Self {
            cli_bin,
            theme_mode,
            tab: Tab::Home,
            tx,
            rx,
            busy_count: 0,
            status_msg: "Checking keyboard status...".to_string(),
            doctor: None,
            copied_install_cmd: false,
            copied_diagnostics: false,
            framework: Framework::Auto,
            setup_output: String::new(),
            setup_succeeded: None,
            packs: Vec::new(),
            packs_raw: String::new(),
            pack_search: String::new(),
            pending_force_disable: None,
            settings: SettingsState::default(),
            confirm_clear_learned: false,
        };
        let ctx = cc.egui_ctx.clone();
        app.refresh_doctor(&ctx);
        app.refresh_packs(&ctx);
        app.refresh_settings(&ctx);
        app
    }

    fn spawn_task<F>(&mut self, ctx: &egui::Context, label: &str, f: F)
    where
        F: FnOnce(PathBuf) -> TaskResult + Send + 'static,
    {
        self.busy_count += 1;
        self.status_msg = label.to_string();
        let tx = self.tx.clone();
        let cli = self.cli_bin.clone();
        let ctx = ctx.clone();
        thread::spawn(move || {
            let res = f(cli);
            let _ = tx.send(res);
            ctx.request_repaint();
        });
    }

    fn refresh_doctor(&mut self, ctx: &egui::Context) {
        self.spawn_task(ctx, "Checking keyboard status...", |cli| {
            let res = run_cli(&cli, &["doctor", "--json"]);
            let status = serde_json::from_str::<DoctorStatus>(&res.stdout)
                .unwrap_or_else(|_| DoctorStatus::fallback(res.display_output()));
            TaskResult::Doctor(status)
        });
    }

    fn refresh_packs(&mut self, ctx: &egui::Context) {
        self.spawn_task(ctx, "Loading languages...", |cli| {
            let res = run_cli(&cli, &["packs", "list"]);
            let rows = parse_packs(&res.stdout);
            let raw = if res.ok {
                res.stdout
            } else {
                res.display_output()
            };
            TaskResult::Packs { rows, raw }
        });
    }

    fn refresh_settings(&mut self, ctx: &egui::Context) {
        self.spawn_task(ctx, "Loading preferences...", |cli| {
            let res = run_cli(&cli, &["settings", "show"]);
            let parsed = serde_json::from_str::<SettingsState>(&res.stdout).unwrap_or_default();
            TaskResult::SettingsLoaded(parsed)
        });
    }

    fn run_setup_with(&mut self, ctx: &egui::Context, fw: Framework) {
        let fw_arg = fw.as_arg();
        self.copied_install_cmd = false;
        self.spawn_task(ctx, "Setting up Keyboard by Unsigned...", move |cli| {
            let res = run_cli(&cli, &["setup", "--framework", fw_arg]);
            TaskResult::Setup {
                ok: res.ok,
                output: res.display_output(),
            }
        });
    }

    fn run_pack_action(&mut self, ctx: &egui::Context, id: String, action: &'static str, force: bool) {
        let id_clone = id.clone();
        let action_str = action.to_string();
        self.spawn_task(
            ctx,
            &format!("Updating {id}..."),
            move |cli| {
                let res = if force {
                    run_cli(&cli, &["packs", action, &id_clone, "--yes"])
                } else {
                    run_cli(&cli, &["packs", action, &id_clone])
                };
                TaskResult::PackAction {
                    id: id_clone,
                    action: action_str,
                    ok: res.ok,
                    output: res.display_output(),
                }
            },
        );
    }

    fn update_setting(&mut self, ctx: &egui::Context, key: &'static str, value: bool) {
        let val_str = if value { "on" } else { "off" };
        self.spawn_task(ctx, "Saving preference...", move |cli| {
            let res = run_cli(&cli, &["settings", "set", key, val_str]);
            TaskResult::SettingUpdated {
                ok: res.ok,
                message: if res.ok {
                    "Preference saved.".to_string()
                } else {
                    res.display_output().trim().to_string()
                },
            }
        });
    }

    fn clear_learned(&mut self, ctx: &egui::Context) {
        self.spawn_task(ctx, "Clearing learned words...", |cli| {
            let res = run_cli(&cli, &["settings", "clear-learned"]);
            TaskResult::ClearedLearned {
                message: if res.ok {
                    "Learned words cleared.".to_string()
                } else {
                    res.display_output().trim().to_string()
                },
            }
        });
    }

    fn poll_tasks(&mut self, ctx: &egui::Context) {
        let mut need_refresh_doctor = false;
        let mut need_refresh_packs = false;
        let mut need_refresh_settings = false;

        while let Ok(res) = self.rx.try_recv() {
            self.busy_count = self.busy_count.saturating_sub(1);
            match res {
                TaskResult::Doctor(status) => {
                    self.doctor = Some(status);
                    self.status_msg = "Up to date".to_string();
                }
                TaskResult::Setup { ok, output } => {
                    self.setup_succeeded = Some(ok);
                    self.setup_output = output;
                    self.status_msg = if ok {
                        "Keyboard setup complete.".to_string()
                    } else {
                        "Setup finished with issues — see details below.".to_string()
                    };
                    need_refresh_doctor = true;
                }
                TaskResult::Packs { rows, raw } => {
                    self.packs = rows;
                    self.packs_raw = raw;
                    self.status_msg = format!("{} language(s) installed", self.packs.len());
                }
                TaskResult::PackAction {
                    id,
                    action,
                    ok,
                    output,
                } => {
                    if ok {
                        self.status_msg = format!("Updated {id}.");
                        need_refresh_packs = true;
                        need_refresh_doctor = true;
                    } else if action == "disable" && output.contains("--yes") {
                        self.pending_force_disable = Some((id, output.trim().to_string()));
                        self.status_msg = "Confirmation needed.".to_string();
                    } else {
                        self.status_msg = output.trim().to_string();
                    }
                }
                TaskResult::SettingsLoaded(st) => {
                    self.settings = st;
                    self.status_msg = "Ready".to_string();
                }
                TaskResult::SettingUpdated { ok, message } => {
                    self.status_msg = message;
                    if !ok {
                        need_refresh_settings = true;
                    }
                }
                TaskResult::ClearedLearned { message } => {
                    self.status_msg = message;
                }
            }
        }

        if need_refresh_doctor {
            self.refresh_doctor(ctx);
        }
        if need_refresh_packs {
            self.refresh_packs(ctx);
        }
        if need_refresh_settings {
            self.refresh_settings(ctx);
        }
    }

    fn ui_home(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, p: Palette) {
        let is_busy = self.busy_count > 0;

        egui::ScrollArea::vertical().show(ui, |ui| {
            // 1. Inverted Hero Status Card
            if let Some(status) = self.doctor.clone() {
                theme::hero_card(ui, p, |ui| {
                    ui.horizontal(|ui| {
                        theme::hero_status_icon(ui, status.ready, status.has_conflict, p);
                        ui.add_space(10.0);
                        ui.vertical(|ui| {
                            ui.label(
                                egui::RichText::new(&status.headline)
                                    .size(20.0)
                                    .strong()
                                    .color(p.inverted_ink),
                            );
                            ui.add_space(2.0);
                            ui.label(
                                egui::RichText::new(&status.summary)
                                    .size(13.5)
                                    .color(p.inverted_muted),
                            );
                        });
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::TOP), |ui| {
                            if theme::hero_outlined_button(ui, "Refresh", !is_busy, p).clicked() {
                                self.refresh_doctor(ctx);
                            }
                        });
                    });

                    if let Some(conflict) = &status.conflict_message {
                        if conflict != &status.summary {
                            ui.add_space(10.0);
                            ui.label(
                                egui::RichText::new(conflict)
                                    .size(13.5)
                                    .strong()
                                    .color(p.inverted_ink),
                            );
                        }
                    }

                    // Case A: Missing system package (one-time distro install)
                    if let Some(install_cmd) = &status.missing_packages_cmd {
                        ui.add_space(14.0);
                        ui.label(
                            egui::RichText::new("Run this once in your terminal to install the system keyboard service:")
                                .size(13.0)
                                .strong()
                                .color(p.inverted_ink),
                        );
                        ui.add_space(6.0);
                        theme::code_box(ui, install_cmd, true, p);
                        ui.add_space(10.0);
                        ui.horizontal(|ui| {
                            let copy_label = if self.copied_install_cmd {
                                "Copied!"
                            } else {
                                "Copy Command"
                            };
                            if theme::hero_primary_button(ui, copy_label, true, false, p).clicked() {
                                ctx.copy_text(install_cmd.clone());
                                self.copied_install_cmd = true;
                                self.status_msg = "Install command copied to clipboard.".to_string();
                            }
                            if theme::hero_outlined_button(ui, "I've Installed It — Check Again", !is_busy, p)
                                .clicked()
                            {
                                self.copied_install_cmd = false;
                                self.refresh_doctor(ctx);
                            }
                        });
                    }

                    // Case B: One-click automatic setup
                    if status.can_auto_setup && status.missing_packages_cmd.is_none() {
                        ui.add_space(14.0);
                        ui.horizontal(|ui| {
                            if theme::hero_primary_button(ui, "Set Up Keyboard", !is_busy, false, p).clicked() {
                                self.run_setup_with(ctx, Framework::Auto);
                            }
                            ui.add_space(6.0);
                            ui.label(
                                egui::RichText::new(
                                    "Configures your desktop and starts the keyboard automatically.",
                                )
                                .size(13.0)
                                .color(p.inverted_muted),
                            );
                        });
                    }

                    // Case C: Ready to type
                    if status.ready {
                        ui.add_space(14.0);
                        ui.horizontal(|ui| {
                            if theme::hero_primary_button(ui, "Open Keyboard Settings", true, false, p)
                                .clicked()
                            {
                                match open_keyboard_settings(&status.active_framework, &status.desktop) {
                                    Ok(msg) => self.status_msg = msg.to_string(),
                                    Err(err) => self.status_msg = err.to_string(),
                                }
                            }
                            if theme::hero_outlined_button(ui, "Manage Languages", true, p).clicked() {
                                self.tab = Tab::Languages;
                            }
                        });
                    }
                });

                // Setup feedback card (only after user clicked Set Up Keyboard)
                if let Some(ok) = self.setup_succeeded {
                    ui.add_space(16.0);
                    let header = if ok {
                        "Setup completed — view details"
                    } else {
                        "Setup encountered an issue — view details"
                    };
                    theme::section_card(ui, p, |ui| {
                        theme::card_row(ui, |ui| {
                            egui::CollapsingHeader::new(
                                egui::RichText::new(header).size(14.0).strong().color(p.ink),
                            )
                            .default_open(!ok)
                            .show(ui, |ui| {
                                ui.add_space(6.0);
                                theme::code_box(ui, &self.setup_output, false, p);
                            });
                        });
                    });
                }

                // 2. Quick Controls (Android Home quick toggle tiles)
                ui.add_space(28.0);
                theme::section_header(ui, "Quick Controls", p);
                let tile_gap = 10.0;
                let tile_w = ((ui.available_width() - tile_gap * 2.0) / 3.0).max(120.0);
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = tile_gap;
                    if theme::quick_tile(ui, "Autocorrect", self.settings.autocorrect, !is_busy, tile_w, p)
                        .clicked()
                    {
                        let next = !self.settings.autocorrect;
                        self.settings.autocorrect = next;
                        self.update_setting(ctx, "autocorrect", next);
                    }
                    if theme::quick_tile(ui, "Next Word", self.settings.next_word, !is_busy, tile_w, p)
                        .clicked()
                    {
                        let next = !self.settings.next_word;
                        self.settings.next_word = next;
                        self.update_setting(ctx, "next_word", next);
                    }
                    if theme::quick_tile(ui, "Private Mode", self.settings.incognito, !is_busy, tile_w, p)
                        .clicked()
                    {
                        let next = !self.settings.incognito;
                        self.settings.incognito = next;
                        self.update_setting(ctx, "incognito", next);
                    }
                });

                // 3. How to Type Card
                ui.add_space(28.0);
                theme::section_header(ui, "How to Type", p);
                theme::section_card(ui, p, |ui| {
                    let steps = [
                        ("1", "Press Ctrl+Space (or Super+Space) in any app to switch to Keyboard by Unsigned."),
                        ("2", "English is built in. Add an Indian language with `unsigned-keyboard registry install <pack-id>`, then type it phonetically: 'namaste' suggests 'नमस्ते' in Hindi."),
                        ("3", "Press Space or 1–5 to pick a suggestion, or Esc to keep the original text."),
                    ];
                    for (idx, (num, text)) in steps.iter().enumerate() {
                        if idx > 0 {
                            theme::card_divider(ui, p);
                        }
                        theme::card_row(ui, |ui| {
                            ui.horizontal(|ui| {
                                theme::kv_badge(ui, num, p);
                                ui.add_space(6.0);
                                ui.label(egui::RichText::new(*text).size(14.0).color(p.ink));
                            });
                        });
                    }
                });

                // 4. System Overview Card
                ui.add_space(28.0);
                theme::section_header(ui, "System", p);
                theme::section_card(ui, p, |ui| {
                    theme::kv_row(ui, "Desktop", &status.desktop, p);
                    theme::card_divider(ui, p);
                    theme::kv_row(ui, "Keyboard Service", &status.active_framework, p);
                    theme::card_divider(ui, p);
                    theme::kv_row(ui, "Languages", &status.packs_count.to_string(), p);
                    theme::card_divider(ui, p);
                    theme::kv_row(ui, "Offline Models", &status.models_count.to_string(), p);
                });

                // 5. Technical details & manual framework override (collapsed by default)
                ui.add_space(28.0);
                theme::section_header(ui, "Troubleshooting", p);
                theme::section_card(ui, p, |ui| {
                    theme::card_row(ui, |ui| {
                        egui::CollapsingHeader::new(
                            egui::RichText::new("Technical details")
                                .size(15.0)
                                .strong()
                                .color(p.ink),
                        )
                        .default_open(false)
                        .show(ui, |ui| {
                            ui.add_space(10.0);
                            ui.label(
                                egui::RichText::new("Manual Input Service Setup")
                                    .size(14.5)
                                    .strong()
                                    .color(p.ink),
                            );
                            ui.add_space(3.0);
                            ui.label(
                                egui::RichText::new(
                                    "Normally automatic setup picks the right service for your desktop. Only change this if you specifically want Fcitx5 or IBus.",
                                )
                                .size(13.0)
                                .color(p.ink_muted),
                            );
                            ui.add_space(10.0);
                            ui.horizontal(|ui| {
                                egui::ComboBox::from_id_salt("adv_framework_select")
                                    .selected_text(self.framework.label())
                                    .width(270.0)
                                    .show_ui(ui, |ui| {
                                        for fw in [
                                            Framework::Auto,
                                            Framework::Fcitx5,
                                            Framework::IBus,
                                            Framework::Both,
                                        ] {
                                            ui.selectable_value(&mut self.framework, fw, fw.label());
                                        }
                                    });
                                if theme::secondary_button(ui, "Run Setup", !is_busy, p).clicked() {
                                    let fw = self.framework;
                                    self.run_setup_with(ctx, fw);
                                }
                            });

                            ui.add_space(16.0);
                            theme::card_divider(ui, p);
                            ui.add_space(12.0);

                            ui.horizontal(|ui| {
                                ui.label(
                                    egui::RichText::new("Diagnostic Details")
                                        .size(14.5)
                                        .strong()
                                        .color(p.ink),
                                );
                                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                    let copy_lbl = if self.copied_diagnostics {
                                        "Copied!"
                                    } else {
                                        "Copy Report"
                                    };
                                    if theme::secondary_button(ui, copy_lbl, true, p).clicked() {
                                        ctx.copy_text(status.technical_report.clone());
                                        self.copied_diagnostics = true;
                                        self.status_msg = "Diagnostics copied to clipboard.".to_string();
                                    }
                                });
                            });
                            ui.add_space(8.0);
                            theme::code_box(ui, &status.technical_report, false, p);
                        });
                    });
                });
                ui.add_space(16.0);
            } else {
                theme::section_card(ui, p, |ui| {
                    theme::card_row(ui, |ui| {
                        ui.horizontal(|ui| {
                            ui.spinner();
                            ui.add_space(6.0);
                            ui.label(
                                egui::RichText::new("Checking your keyboard setup...")
                                    .size(15.0)
                                    .color(p.ink),
                            );
                        });
                    });
                });
            }
        });
    }

    fn ui_languages(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, p: Palette) {
        let is_busy = self.busy_count > 0;

        ui.horizontal(|ui| {
            ui.label(egui::RichText::new("Languages").size(22.0).strong().color(p.ink));
            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                if theme::secondary_button(ui, "Refresh", !is_busy, p).clicked() {
                    self.refresh_packs(ctx);
                }
            });
        });
        ui.add_space(4.0);
        ui.label(
            egui::RichText::new("Choose which languages are active when you type with Keyboard by Unsigned.")
                .size(13.5)
                .color(p.ink_muted),
        );
        ui.add_space(14.0);

        ui.horizontal(|ui| {
            ui.add(
                egui::TextEdit::singleline(&mut self.pack_search)
                    .hint_text("Filter by language name or code...")
                    .desired_width(280.0)
                    .margin(egui::Margin::symmetric(12, 8)),
            );
            if !self.pack_search.is_empty() && theme::secondary_button(ui, "Clear", true, p).clicked() {
                self.pack_search.clear();
            }
        });

        if let Some((pack_id, reason)) = self.pending_force_disable.clone() {
            ui.add_space(16.0);
            egui::Frame::NONE
                .fill(p.surface)
                .stroke(egui::Stroke::new(1.5, p.ink))
                .corner_radius(egui::CornerRadius::same(16))
                .inner_margin(egui::Margin::same(16))
                .show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.label(
                        egui::RichText::new("Confirm disabling last language")
                            .size(15.5)
                            .strong()
                            .color(p.ink),
                    );
                    ui.add_space(4.0);
                    ui.label(egui::RichText::new(&reason).size(13.5).color(p.ink_muted));
                    ui.add_space(12.0);
                    ui.horizontal(|ui| {
                        if theme::primary_button(ui, "Disable Anyway", !is_busy, p).clicked() {
                            self.pending_force_disable = None;
                            self.run_pack_action(ctx, pack_id, "disable", true);
                        }
                        if theme::secondary_button(ui, "Cancel", true, p).clicked() {
                            self.pending_force_disable = None;
                        }
                    });
                });
        }

        let query = self.pack_search.trim().to_ascii_lowercase();
        let mut action_to_run: Option<(String, &'static str)> = None;
        let active_count = self
            .packs
            .iter()
            .filter(|pk| !pk.is_off() && !pk.is_removed())
            .count();

        ui.add_space(20.0);
        egui::ScrollArea::vertical().show(ui, |ui| {
            theme::section_header(ui, "Installed Packs", p);

            if self.packs.is_empty() {
                theme::section_card(ui, p, |ui| {
                    theme::card_row(ui, |ui| {
                        if self.packs_raw.trim().is_empty() {
                            ui.label(
                                egui::RichText::new("No language packs found.")
                                    .size(14.5)
                                    .color(p.ink_muted),
                            );
                        } else {
                            theme::code_box(ui, &self.packs_raw, false, p);
                        }
                    });
                });
                return;
            }

            let filtered: Vec<&PackRow> = self
                .packs
                .iter()
                .filter(|pack| {
                    query.is_empty()
                        || pack.name.to_ascii_lowercase().contains(&query)
                        || pack.id.to_ascii_lowercase().contains(&query)
                })
                .collect();

            theme::section_card(ui, p, |ui| {
                if filtered.is_empty() {
                    theme::card_row(ui, |ui| {
                        ui.label(
                            egui::RichText::new("No languages match your search.")
                                .size(14.5)
                                .color(p.ink_muted),
                        );
                    });
                    return;
                }

                for (idx, pack) in filtered.iter().enumerate() {
                    if idx > 0 {
                        theme::card_divider(ui, p);
                    }
                    let alpha = if pack.is_removed() { 0.4 } else { 1.0 };
                    theme::card_row(ui, |ui| {
                        ui.horizontal(|ui| {
                            ui.vertical(|ui| {
                                ui.horizontal(|ui| {
                                    ui.label(
                                        egui::RichText::new(&pack.name)
                                            .size(15.5)
                                            .strong()
                                            .color(p.ink.gamma_multiply(alpha)),
                                    );
                                    theme::kv_badge(ui, &pack.id, p);
                                    theme::kv_badge(ui, &format!("v{}", pack.version), p);
                                    if pack.is_removed() {
                                        theme::status_pill(ui, "Removed", false, p);
                                    } else if pack.is_off() {
                                        theme::status_pill(ui, "Off", false, p);
                                    } else {
                                        theme::status_pill(ui, "Active", true, p);
                                    }
                                });
                                if let Some(problem) = &pack.problem {
                                    ui.add_space(4.0);
                                    ui.label(
                                        egui::RichText::new(problem)
                                            .size(13.0)
                                            .color(p.ink_muted),
                                    );
                                }
                            });

                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                let enabled = !is_busy;
                                if pack.is_removed() {
                                    if theme::secondary_button(ui, "Restore", enabled, p).clicked() {
                                        action_to_run = Some((pack.id.clone(), "restore"));
                                    }
                                } else {
                                    let mut active = !pack.is_off();
                                    if theme::monochrome_switch(ui, &mut active, enabled, p).changed() {
                                        let act = if active { "enable" } else { "disable" };
                                        action_to_run = Some((pack.id.clone(), act));
                                    }
                                }
                            });
                        });
                    });
                }
            });

            theme::section_footer(
                ui,
                &format!("{active_count} of {} language packs active.", self.packs.len()),
                p,
            );
            ui.add_space(16.0);
        });

        if let Some((id, action)) = action_to_run {
            self.run_pack_action(ctx, id, action, false);
        }
    }

    fn ui_typing(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, p: Palette) {
        let enabled = self.busy_count == 0;

        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.label(egui::RichText::new("Typing Preferences").size(22.0).strong().color(p.ink));
            ui.add_space(4.0);
            ui.label(
                egui::RichText::new("Changes apply immediately across your desktop.")
                    .size(13.5)
                    .color(p.ink_muted),
            );

            ui.add_space(28.0);
            theme::section_header(ui, "Text Assistance", p);
            theme::section_card(ui, p, |ui| {
                let mut autocorrect = self.settings.autocorrect;
                if theme::toggle_row(
                    ui,
                    "Autocorrect",
                    "Automatically fix common typos when pressing Space.",
                    &mut autocorrect,
                    enabled,
                    p,
                ) {
                    self.settings.autocorrect = autocorrect;
                    self.update_setting(ctx, "autocorrect", autocorrect);
                }

                theme::card_divider(ui, p);

                let mut next_word = self.settings.next_word;
                if theme::toggle_row(
                    ui,
                    "Next-word suggestions",
                    "Predict the next word based on your typing context.",
                    &mut next_word,
                    enabled,
                    p,
                ) {
                    self.settings.next_word = next_word;
                    self.update_setting(ctx, "next_word", next_word);
                }
            });

            ui.add_space(28.0);
            theme::section_header(ui, "Privacy & Personal Dictionary", p);
            theme::section_card(ui, p, |ui| {
                let mut incognito = self.settings.incognito;
                if theme::toggle_row(
                    ui,
                    "Private mode (Incognito)",
                    "Pause learning new words and hide previously learned suggestions.",
                    &mut incognito,
                    enabled,
                    p,
                ) {
                    self.settings.incognito = incognito;
                    self.update_setting(ctx, "incognito", incognito);
                }

                theme::card_divider(ui, p);

                theme::card_row(ui, |ui| {
                    let alpha = if enabled { 1.0 } else { 0.4 };
                    ui.label(
                        egui::RichText::new("Personal Dictionary")
                            .size(16.0)
                            .strong()
                            .color(p.ink.gamma_multiply(alpha)),
                    );
                    ui.add_space(3.0);
                    ui.label(
                        egui::RichText::new(
                            "Remove all words Keyboard by Unsigned has learned on this computer.",
                        )
                        .size(13.5)
                        .color(p.ink_muted.gamma_multiply(alpha)),
                    );
                    ui.add_space(12.0);
                    if self.confirm_clear_learned {
                        ui.horizontal(|ui| {
                            ui.label(
                                egui::RichText::new("Delete all learned words?")
                                    .size(14.0)
                                    .strong()
                                    .color(p.ink),
                            );
                            ui.add_space(8.0);
                            if theme::primary_button(ui, "Yes, Clear All", enabled, p).clicked() {
                                self.confirm_clear_learned = false;
                                self.clear_learned(ctx);
                            }
                            if theme::secondary_button(ui, "Cancel", true, p).clicked() {
                                self.confirm_clear_learned = false;
                            }
                        });
                    } else if theme::secondary_button(ui, "Clear Learned Words", enabled, p).clicked() {
                        self.confirm_clear_learned = true;
                    }
                });
            });
            theme::section_footer(
                ui,
                "Private mode pauses learning without deleting existing learned words.",
                p,
            );
            ui.add_space(16.0);
        });
    }
}

impl eframe::App for UnsignedGuiApp {
    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        self.poll_tasks(&ctx);
        let p = Palette::for_mode(self.theme_mode);

        egui::Panel::top("header")
            .show_separator_line(false)
            .frame(
                egui::Frame::NONE
                    .fill(p.surface)
                    .stroke(egui::Stroke::NONE)
                    .inner_margin(egui::Margin::symmetric(20, 12)),
            )
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    theme::brand_mark(ui, p);
                    ui.add_space(6.0);
                    ui.label(
                        egui::RichText::new("Keyboard by Unsigned")
                            .size(17.5)
                            .strong()
                            .color(p.ink),
                    );
                    ui.add_space(18.0);
                    ui.spacing_mut().item_spacing.x = 6.0;
                    if theme::nav_pill(ui, "Home", self.tab == Tab::Home, p).clicked() {
                        self.tab = Tab::Home;
                    }
                    if theme::nav_pill(ui, "Languages", self.tab == Tab::Languages, p).clicked() {
                        self.tab = Tab::Languages;
                    }
                    if theme::nav_pill(ui, "Typing", self.tab == Tab::Typing, p).clicked() {
                        self.tab = Tab::Typing;
                    }
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if theme::theme_toggle(ui, &mut self.theme_mode, p) {
                            theme::apply_visuals(&ctx, self.theme_mode);
                        }
                    });
                });
            });

        egui::Panel::bottom("status_bar")
            .show_separator_line(false)
            .frame(
                egui::Frame::NONE
                    .fill(p.surface)
                    .stroke(egui::Stroke::NONE)
                    .inner_margin(egui::Margin::symmetric(20, 8)),
            )
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    if self.busy_count > 0 {
                        ui.spinner();
                    }
                    ui.label(egui::RichText::new(&self.status_msg).size(12.5).color(p.ink_muted));
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        ui.label(
                            egui::RichText::new(format!("v{APP_VERSION}"))
                                .monospace()
                                .size(12.0)
                                .color(p.ink_muted),
                        );
                    });
                });
            });

        egui::CentralPanel::default()
            .frame(
                egui::Frame::NONE
                    .fill(p.canvas)
                    .inner_margin(egui::Margin::symmetric(20, 18)),
            )
            .show(ui, |ui| match self.tab {
                Tab::Home => self.ui_home(ui, &ctx, p),
                Tab::Languages => self.ui_languages(ui, &ctx, p),
                Tab::Typing => self.ui_typing(ui, &ctx, p),
            });
    }
}

fn main() -> eframe::Result<()> {
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("Keyboard by Unsigned")
            .with_inner_size([720.0, 560.0])
            .with_min_inner_size([560.0, 440.0]),
        ..Default::default()
    };
    eframe::run_native(
        "Keyboard by Unsigned",
        options,
        Box::new(|cc| Ok(Box::new(UnsignedGuiApp::new(cc)))),
    )
}
