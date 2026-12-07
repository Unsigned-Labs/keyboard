use eframe::egui::{self, Color32, CornerRadius, Margin, RichText, Sense, Stroke, Vec2};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ThemeMode {
    Dark,
    Light,
}

#[derive(Debug, Clone, Copy)]
pub struct Palette {
    pub canvas: Color32,
    pub surface: Color32,
    pub surface_subtle: Color32,
    pub dialog_surface: Color32,
    #[allow(dead_code)]
    pub icon_tile: Color32,
    pub border: Color32,
    pub border_strong: Color32,
    pub border_badge: Color32,
    pub ink: Color32,
    pub ink_muted: Color32,
    pub switch_off_stroke: Color32,
    pub inverted_bg: Color32,
    pub inverted_ink: Color32,
    pub inverted_muted: Color32,
    pub ripple: Color32,
    pub inverted_ripple: Color32,
}

impl Palette {
    pub const DARK: Self = Self {
        canvas: Color32::from_rgb(0, 0, 0),
        surface: Color32::from_rgb(15, 15, 15),
        surface_subtle: Color32::from_rgb(26, 26, 26),
        dialog_surface: Color32::from_rgb(20, 20, 20),
        icon_tile: Color32::from_rgb(31, 31, 31),
        border: Color32::from_rgb(38, 38, 38),
        border_strong: Color32::from_rgb(51, 51, 51),
        border_badge: Color32::from_rgb(77, 77, 77),
        ink: Color32::from_rgb(255, 255, 255),
        ink_muted: Color32::from_rgb(166, 166, 166),
        switch_off_stroke: Color32::from_rgb(140, 140, 140),
        inverted_bg: Color32::from_rgb(255, 255, 255),
        inverted_ink: Color32::from_rgb(0, 0, 0),
        inverted_muted: Color32::from_rgb(64, 64, 64),
        ripple: Color32::from_rgba_premultiplied(38, 38, 38, 38),
        inverted_ripple: Color32::from_rgba_premultiplied(0, 0, 0, 34),
    };

    pub const LIGHT: Self = Self {
        canvas: Color32::from_rgb(255, 255, 255),
        surface: Color32::from_rgb(245, 245, 245),
        surface_subtle: Color32::from_rgb(235, 235, 235),
        dialog_surface: Color32::from_rgb(255, 255, 255),
        icon_tile: Color32::from_rgb(229, 229, 229),
        border: Color32::from_rgb(224, 224, 224),
        border_strong: Color32::from_rgb(204, 204, 204),
        border_badge: Color32::from_rgb(176, 176, 176),
        ink: Color32::from_rgb(0, 0, 0),
        ink_muted: Color32::from_rgb(89, 89, 89),
        switch_off_stroke: Color32::from_rgb(115, 115, 115),
        inverted_bg: Color32::from_rgb(0, 0, 0),
        inverted_ink: Color32::from_rgb(255, 255, 255),
        inverted_muted: Color32::from_rgb(196, 196, 196),
        ripple: Color32::from_rgba_premultiplied(0, 0, 0, 26),
        inverted_ripple: Color32::from_rgba_premultiplied(38, 38, 38, 38),
    };

    pub fn for_mode(mode: ThemeMode) -> Self {
        match mode {
            ThemeMode::Dark => Self::DARK,
            ThemeMode::Light => Self::LIGHT,
        }
    }
}

pub fn apply_visuals(ctx: &egui::Context, mode: ThemeMode) {
    let p = Palette::for_mode(mode);
    let mut visuals = match mode {
        ThemeMode::Dark => egui::Visuals::dark(),
        ThemeMode::Light => egui::Visuals::light(),
    };

    visuals.panel_fill = p.canvas;
    visuals.window_fill = p.dialog_surface;
    visuals.window_stroke = Stroke::new(1.0, p.border);
    visuals.window_corner_radius = CornerRadius::same(16);
    visuals.window_shadow = egui::Shadow::NONE;
    visuals.popup_shadow = egui::Shadow::NONE;
    visuals.extreme_bg_color = p.canvas;
    visuals.faint_bg_color = p.surface_subtle;
    visuals.override_text_color = Some(p.ink);
    visuals.hyperlink_color = p.ink;
    visuals.warn_fg_color = p.ink;
    visuals.error_fg_color = p.ink;

    visuals.selection.bg_fill = p.inverted_bg;
    visuals.selection.stroke = Stroke::new(1.0, p.inverted_ink);

    visuals.widgets.noninteractive.bg_fill = p.surface;
    visuals.widgets.noninteractive.weak_bg_fill = p.surface;
    visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0, p.border);
    visuals.widgets.noninteractive.fg_stroke = Stroke::new(1.0, p.ink);
    visuals.widgets.noninteractive.corner_radius = CornerRadius::same(10);

    visuals.widgets.inactive.bg_fill = p.surface;
    visuals.widgets.inactive.weak_bg_fill = p.surface;
    visuals.widgets.inactive.bg_stroke = Stroke::new(1.0, p.border_strong);
    visuals.widgets.inactive.fg_stroke = Stroke::new(1.0, p.ink);
    visuals.widgets.inactive.corner_radius = CornerRadius::same(10);

    visuals.widgets.hovered.bg_fill = p.surface_subtle;
    visuals.widgets.hovered.weak_bg_fill = p.surface_subtle;
    visuals.widgets.hovered.bg_stroke = Stroke::new(1.0, p.border_badge);
    visuals.widgets.hovered.fg_stroke = Stroke::new(1.0, p.ink);
    visuals.widgets.hovered.corner_radius = CornerRadius::same(10);
    visuals.widgets.hovered.expansion = 0.0;

    visuals.widgets.active.bg_fill = p.inverted_bg;
    visuals.widgets.active.weak_bg_fill = p.inverted_bg;
    visuals.widgets.active.bg_stroke = Stroke::new(1.0, p.inverted_bg);
    visuals.widgets.active.fg_stroke = Stroke::new(1.0, p.inverted_ink);
    visuals.widgets.active.corner_radius = CornerRadius::same(10);
    visuals.widgets.active.expansion = 0.0;

    visuals.widgets.open.bg_fill = p.surface_subtle;
    visuals.widgets.open.weak_bg_fill = p.surface_subtle;
    visuals.widgets.open.bg_stroke = Stroke::new(1.0, p.border_badge);
    visuals.widgets.open.fg_stroke = Stroke::new(1.0, p.ink);
    visuals.widgets.open.corner_radius = CornerRadius::same(10);

    let egui_theme = match mode {
        ThemeMode::Dark => egui::Theme::Dark,
        ThemeMode::Light => egui::Theme::Light,
    };
    ctx.set_theme(egui_theme);
    ctx.style_mut_of(egui_theme, |style| {
        style.visuals = visuals;
        style.spacing.item_spacing = egui::vec2(8.0, 8.0);
        style.spacing.button_padding = egui::vec2(14.0, 8.0);
        style.spacing.scroll.bar_width = 6.0;
    });
}

/// Monochrome rounded-square brand mark (`28x28`, `r=7`) for the top bar.
pub fn brand_mark(ui: &mut egui::Ui, p: Palette) {
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(28.0), Sense::hover());
    if !ui.is_rect_visible(rect) {
        return;
    }
    let painter = ui.painter();
    painter.rect_filled(rect, CornerRadius::same(7), p.inverted_bg);
    let c = rect.center();
    let stroke = Stroke::new(1.8, p.inverted_ink);
    let kb = egui::Rect::from_center_size(c, Vec2::new(16.0, 11.0));
    painter.rect_stroke(kb, CornerRadius::same(2), stroke, egui::StrokeKind::Inside);
    for dx in [-4.0_f32, 0.0, 4.0] {
        painter.circle_filled(egui::pos2(c.x + dx, c.y - 1.5), 1.0, p.inverted_ink);
    }
    painter.line_segment(
        [egui::pos2(c.x - 3.5, c.y + 2.2), egui::pos2(c.x + 3.5, c.y + 2.2)],
        Stroke::new(1.5, p.inverted_ink),
    );
}

/// Android `SettingsUi.kt` uppercase section header (`13pt` bold `inkMuted`, `4px` inset, `8px` bottom gap).
pub fn section_header(ui: &mut egui::Ui, title: &str, p: Palette) {
    ui.horizontal(|ui| {
        ui.add_space(4.0);
        ui.label(
            RichText::new(title.to_ascii_uppercase())
                .size(13.0)
                .strong()
                .color(p.ink_muted),
        );
    });
    ui.add_space(8.0);
}

/// Android `SettingsUi.kt` section footer (`13pt` `inkMuted`, `4px` inset, `8px` top gap).
pub fn section_footer(ui: &mut egui::Ui, text: &str, p: Palette) {
    ui.add_space(8.0);
    ui.horizontal_wrapped(|ui| {
        ui.add_space(4.0);
        ui.label(RichText::new(text).size(13.0).color(p.ink_muted));
    });
}

/// Android `SettingsUi.kt` grouped section card (`r=16`, `surface` fill, `1px` `border`).
pub fn section_card(ui: &mut egui::Ui, p: Palette, add_contents: impl FnOnce(&mut egui::Ui)) {
    egui::Frame::NONE
        .fill(p.surface)
        .stroke(Stroke::new(1.0, p.border))
        .corner_radius(CornerRadius::same(16))
        .inner_margin(Margin::ZERO)
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            add_contents(ui);
        });
}

/// Android inverted Hero Status Card (`r=20`, `invertedBg` fill, `18px` padding).
pub fn hero_card(ui: &mut egui::Ui, p: Palette, add_contents: impl FnOnce(&mut egui::Ui)) {
    egui::Frame::NONE
        .fill(p.inverted_bg)
        .stroke(Stroke::NONE)
        .corner_radius(CornerRadius::same(20))
        .inner_margin(Margin::same(18))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            add_contents(ui);
        });
}

/// Hero status badge circle (`36x36` in `invertedInk` with crisp glyph in `invertedBg`).
pub fn hero_status_icon(ui: &mut egui::Ui, ready: bool, conflict: bool, p: Palette) {
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(36.0), Sense::hover());
    if !ui.is_rect_visible(rect) {
        return;
    }
    let painter = ui.painter();
    let center = rect.center();
    painter.circle_filled(center, 18.0, p.inverted_ink);

    let stroke = Stroke::new(2.2, p.inverted_bg);
    if ready {
        let p1 = egui::pos2(center.x - 6.5, center.y + 0.5);
        let p2 = egui::pos2(center.x - 1.5, center.y + 5.5);
        let p3 = egui::pos2(center.x + 7.0, center.y - 5.0);
        painter.line_segment([p1, p2], stroke);
        painter.line_segment([p2, p3], stroke);
    } else if conflict {
        painter.line_segment(
            [
                egui::pos2(center.x, center.y - 6.5),
                egui::pos2(center.x, center.y + 1.5),
            ],
            stroke,
        );
        painter.circle_filled(egui::pos2(center.x, center.y + 6.0), 1.6, p.inverted_bg);
    } else {
        let kb = egui::Rect::from_center_size(center, Vec2::new(18.0, 12.0));
        painter.rect_stroke(
            kb,
            CornerRadius::same(2),
            Stroke::new(1.8, p.inverted_bg),
            egui::StrokeKind::Inside,
        );
        for dx in [-4.5_f32, 0.0, 4.5] {
            painter.circle_filled(egui::pos2(center.x + dx, center.y - 1.5), 1.1, p.inverted_bg);
        }
        painter.line_segment(
            [
                egui::pos2(center.x - 4.0, center.y + 2.5),
                egui::pos2(center.x + 4.0, center.y + 2.5),
            ],
            Stroke::new(1.6, p.inverted_bg),
        );
    }
}

/// Full-width `1px` horizontal card divider in `border`.
pub fn card_divider(ui: &mut egui::Ui, p: Palette) {
    let (rect, _) = ui.allocate_exact_size(egui::vec2(ui.available_width(), 1.0), Sense::hover());
    ui.painter()
        .hline(rect.x_range(), rect.center().y, Stroke::new(1.0, p.border));
}

/// Standard padded row inside a `section_card`.
pub fn card_row(ui: &mut egui::Ui, add_contents: impl FnOnce(&mut egui::Ui)) {
    egui::Frame::NONE
        .inner_margin(Margin::symmetric(16, 14))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            add_contents(ui);
        });
}

/// Android `toggleRow` inside a `section_card`: left title/desc, right `MonochromeSwitchView`.
/// Stays visible in-place at `0.4` alpha when `enabled` is false.
pub fn toggle_row(
    ui: &mut egui::Ui,
    title: &str,
    description: &str,
    value: &mut bool,
    enabled: bool,
    p: Palette,
) -> bool {
    let mut changed = false;
    let alpha = if enabled { 1.0 } else { 0.4 };
    card_row(ui, |ui| {
        ui.horizontal(|ui| {
            let text_w = (ui.available_width() - 68.0).max(120.0);
            ui.allocate_ui_with_layout(
                Vec2::new(text_w, 0.0),
                egui::Layout::top_down(egui::Align::LEFT),
                |ui| {
                    ui.label(
                        RichText::new(title)
                            .size(16.0)
                            .strong()
                            .color(p.ink.gamma_multiply(alpha)),
                    );
                    ui.add_space(3.0);
                    ui.label(
                        RichText::new(description)
                            .size(13.5)
                            .color(p.ink_muted.gamma_multiply(alpha)),
                    );
                },
            );
            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                if monochrome_switch(ui, value, enabled, p).changed() {
                    changed = true;
                }
            });
        });
    });
    changed
}

/// Android `kvRow` inside a `section_card`: left label, right monospace `kv_badge`.
pub fn kv_row(ui: &mut egui::Ui, label: &str, value: &str, p: Palette) {
    egui::Frame::NONE
        .inner_margin(Margin::symmetric(16, 12))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                ui.label(RichText::new(label).size(15.0).color(p.ink));
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    kv_badge(ui, value, p);
                });
            });
        });
}

/// Header nav pill button (active: `invertedBg`/`invertedInk`, inactive: transparent/`inkMuted`).
pub fn nav_pill(ui: &mut egui::Ui, label: &str, selected: bool, p: Palette) -> egui::Response {
    let (fill, text_col) = if selected {
        (p.inverted_bg, p.inverted_ink)
    } else {
        (Color32::TRANSPARENT, p.ink_muted)
    };
    let btn = egui::Button::new(RichText::new(label).size(14.0).strong().color(text_col))
        .fill(fill)
        .stroke(Stroke::NONE)
        .corner_radius(CornerRadius::same(10))
        .min_size(Vec2::new(0.0, 32.0));
    ui.add(btn)
}

/// Compact Dark/Light segmented theme toggle for the top header.
pub fn theme_toggle(ui: &mut egui::Ui, mode: &mut ThemeMode, p: Palette) -> bool {
    let mut changed = false;
    egui::Frame::NONE
        .fill(p.canvas)
        .stroke(Stroke::new(1.0, p.border_strong))
        .corner_radius(CornerRadius::same(12))
        .inner_margin(Margin::same(3))
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 2.0;
                for (target, label) in [(ThemeMode::Dark, "Dark"), (ThemeMode::Light, "Light")] {
                    let active = *mode == target;
                    let (fill, col) = if active {
                        (p.inverted_bg, p.inverted_ink)
                    } else {
                        (Color32::TRANSPARENT, p.ink_muted)
                    };
                    let btn = egui::Button::new(RichText::new(label).size(12.5).strong().color(col))
                        .fill(fill)
                        .stroke(Stroke::NONE)
                        .corner_radius(CornerRadius::same(9))
                        .min_size(Vec2::new(48.0, 26.0));
                    if ui.add(btn).clicked() && !active {
                        *mode = target;
                        changed = true;
                    }
                }
            });
        });
    changed
}

/// Monochrome status pill (active uses polarity inversion; inactive uses muted outline).
pub fn status_pill(ui: &mut egui::Ui, label: &str, active: bool, p: Palette) {
    let (fill, stroke, text_col) = if active {
        (p.inverted_bg, Stroke::NONE, p.inverted_ink)
    } else {
        (Color32::TRANSPARENT, Stroke::new(1.0, p.border_badge), p.ink_muted)
    };
    egui::Frame::NONE
        .fill(fill)
        .stroke(stroke)
        .corner_radius(CornerRadius::same(6))
        .inner_margin(Margin::symmetric(7, 2))
        .show(ui, |ui| {
            ui.label(RichText::new(label).size(11.5).strong().color(text_col));
        });
}

/// Monospace selectable code/log container (`r=10` on surface, or `r=12` on inverted hero).
pub fn code_box(ui: &mut egui::Ui, text: &str, on_inverted: bool, p: Palette) {
    let (fill, stroke, radius, text_col) = if on_inverted {
        (
            p.inverted_bg,
            Stroke::new(1.5, p.inverted_ink),
            CornerRadius::same(12),
            p.inverted_ink,
        )
    } else {
        (
            p.canvas,
            Stroke::new(1.0, p.border_strong),
            CornerRadius::same(10),
            p.ink,
        )
    };
    egui::Frame::NONE
        .fill(fill)
        .stroke(stroke)
        .corner_radius(radius)
        .inner_margin(Margin::symmetric(12, 10))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.add(
                egui::Label::new(RichText::new(text).monospace().size(12.5).color(text_col))
                    .selectable(true)
                    .wrap(),
            );
        });
}

/// Android `MonochromeSwitchView` (`52x32` pill switch).
pub fn monochrome_switch(
    ui: &mut egui::Ui,
    on: &mut bool,
    enabled: bool,
    p: Palette,
) -> egui::Response {
    let desired_size = Vec2::new(52.0, 32.0);
    let sense = if enabled { Sense::click() } else { Sense::hover() };
    let (rect, mut response) = ui.allocate_exact_size(desired_size, sense);
    if enabled && response.clicked() {
        *on = !*on;
        response.mark_changed();
    }

    if ui.is_rect_visible(rect) {
        let painter = ui.painter();
        let alpha = if enabled { 1.0 } else { 0.4 };
        let track_rect = rect.shrink(1.0);
        let radius = track_rect.height() * 0.5;

        if *on {
            let fill = p.inverted_bg.gamma_multiply(alpha);
            painter.rect(track_rect, radius, fill, Stroke::new(2.0, fill), egui::StrokeKind::Inside);
            let knob_r = 11.0;
            let knob_center = egui::pos2(track_rect.right() - 3.0 - knob_r, track_rect.center().y);
            painter.circle_filled(knob_center, knob_r, p.inverted_ink.gamma_multiply(alpha));
        } else {
            let stroke_col = p.switch_off_stroke.gamma_multiply(alpha);
            painter.rect(
                track_rect,
                radius,
                p.canvas,
                Stroke::new(2.0, stroke_col),
                egui::StrokeKind::Inside,
            );
            let knob_r = 8.0;
            let knob_center = egui::pos2(track_rect.left() + 5.0 + knob_r, track_rect.center().y);
            painter.circle_filled(knob_center, knob_r, stroke_col);
        }

        if enabled && response.hovered() {
            let overlay = if *on { p.inverted_ripple } else { p.ripple };
            painter.rect_filled(track_rect, radius, overlay);
        }
    }

    response
}

/// Android primary CTA button (`r=14`, `invertedBg` fill, `invertedInk` bold).
pub fn primary_button(ui: &mut egui::Ui, label: &str, enabled: bool, p: Palette) -> egui::Response {
    let alpha = if enabled { 1.0 } else { 0.4 };
    let btn = egui::Button::new(
        RichText::new(label)
            .size(14.5)
            .strong()
            .color(p.inverted_ink.gamma_multiply(alpha)),
    )
    .fill(p.inverted_bg.gamma_multiply(alpha))
    .stroke(Stroke::NONE)
    .corner_radius(CornerRadius::same(14))
    .min_size(Vec2::new(0.0, 42.0));
    ui.add_enabled(enabled, btn)
}

/// Android secondary button (`r=14`, `surface` fill, `1px` `borderStrong`, `ink`).
pub fn secondary_button(ui: &mut egui::Ui, label: &str, enabled: bool, p: Palette) -> egui::Response {
    let alpha = if enabled { 1.0 } else { 0.4 };
    let btn = egui::Button::new(
        RichText::new(label)
            .size(13.5)
            .strong()
            .color(p.ink.gamma_multiply(alpha)),
    )
    .fill(p.surface)
    .stroke(Stroke::new(1.0, p.border_strong.gamma_multiply(alpha)))
    .corner_radius(CornerRadius::same(14))
    .min_size(Vec2::new(0.0, 38.0));
    ui.add_enabled(enabled, btn)
}

/// Android Hero inner CTA (`r=12`, `invertedInk` fill, `invertedBg` bold) — used inside the inverted hero card.
pub fn hero_primary_button(
    ui: &mut egui::Ui,
    label: &str,
    enabled: bool,
    full_width: bool,
    p: Palette,
) -> egui::Response {
    let alpha = if enabled { 1.0 } else { 0.4 };
    let min_w = if full_width { ui.available_width() } else { 0.0 };
    let btn = egui::Button::new(
        RichText::new(label)
            .size(14.0)
            .strong()
            .color(p.inverted_bg.gamma_multiply(alpha)),
    )
    .fill(p.inverted_ink.gamma_multiply(alpha))
    .stroke(Stroke::NONE)
    .corner_radius(CornerRadius::same(12))
    .min_size(Vec2::new(min_w, 42.0));
    ui.add_enabled(enabled, btn)
}

/// Outlined button inside the inverted hero card (`r=12`, transparent fill, `1.5px` `invertedInk` stroke).
pub fn hero_outlined_button(
    ui: &mut egui::Ui,
    label: &str,
    enabled: bool,
    p: Palette,
) -> egui::Response {
    let alpha = if enabled { 1.0 } else { 0.4 };
    let btn = egui::Button::new(
        RichText::new(label)
            .size(13.5)
            .strong()
            .color(p.inverted_ink.gamma_multiply(alpha)),
    )
    .fill(Color32::TRANSPARENT)
    .stroke(Stroke::new(1.5, p.inverted_ink.gamma_multiply(alpha)))
    .corner_radius(CornerRadius::same(12))
    .min_size(Vec2::new(0.0, 42.0));
    ui.add_enabled(enabled, btn)
}

/// Android monospace KV value badge (`12.5pt` mono `ink`, `r=6`, `1px` `borderBadge`).
pub fn kv_badge(ui: &mut egui::Ui, value: &str, p: Palette) {
    egui::Frame::NONE
        .fill(Color32::TRANSPARENT)
        .stroke(Stroke::new(1.0, p.border_badge))
        .corner_radius(CornerRadius::same(6))
        .inner_margin(Margin::symmetric(8, 4))
        .show(ui, |ui| {
            ui.label(RichText::new(value).monospace().size(12.5).color(p.ink));
        });
}

/// Android `Home` quick toggle tile (`r=16`, `min_h=76`, ON: `invertedBg`, OFF: `surface` + `borderStrong`).
pub fn quick_tile(
    ui: &mut egui::Ui,
    title: &str,
    on: bool,
    enabled: bool,
    width: f32,
    p: Palette,
) -> egui::Response {
    let size = Vec2::new(width, 76.0);
    let sense = if enabled { Sense::click() } else { Sense::hover() };
    let (rect, response) = ui.allocate_exact_size(size, sense);

    if ui.is_rect_visible(rect) {
        let painter = ui.painter();
        let alpha = if enabled { 1.0 } else { 0.4 };
        let (fill, stroke, title_col, state_col) = if on {
            (
                p.inverted_bg.gamma_multiply(alpha),
                Stroke::new(1.0, p.inverted_bg.gamma_multiply(alpha)),
                p.inverted_ink.gamma_multiply(alpha),
                p.inverted_ink.gamma_multiply(alpha * 0.75),
            )
        } else {
            (
                p.surface,
                Stroke::new(1.0, p.border_strong.gamma_multiply(alpha)),
                p.ink.gamma_multiply(alpha),
                p.ink_muted.gamma_multiply(alpha),
            )
        };

        painter.rect(rect, CornerRadius::same(16), fill, stroke, egui::StrokeKind::Inside);
        if enabled && response.hovered() {
            let overlay = if on { p.inverted_ripple } else { p.ripple };
            painter.rect_filled(rect, CornerRadius::same(16), overlay);
        }

        let pad = 12.0;
        painter.text(
            egui::pos2(rect.left() + pad, rect.top() + pad),
            egui::Align2::LEFT_TOP,
            title,
            egui::FontId::proportional(14.0),
            title_col,
        );
        painter.text(
            egui::pos2(rect.left() + pad, rect.bottom() - pad),
            egui::Align2::LEFT_BOTTOM,
            if on { "On" } else { "Off" },
            egui::FontId::proportional(12.5),
            state_col,
        );
    }

    response
}
