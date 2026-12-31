// SPDX-License-Identifier: MIT
//! Dmon theme loader, contrast-safe CSS generator, and live Cairo logo renderer.
use serde_json::Value;
use std::collections::BTreeMap;
use std::fs;
use std::path::PathBuf;

#[derive(Clone, Debug)]
pub struct Theme {
    pub id: String,
    pub name: String,
    pub mode: String,
    pub bg0: String,
    pub bg1: String,
    pub surface: String,
    pub elevated: String,
    pub border: String,
    pub fg: String,
    pub fg2: String,
    pub fg3: String,
    pub accent: String,
    pub on_accent: String,
    pub success: String,
    pub warning: String,
    pub error: String,
    pub info: String,
    pub magenta: String,
    pub cyan: String,
    pub raw: Value,
}

impl Theme {
    pub fn is_light(&self) -> bool {
        self.mode == "light"
    }

    pub fn from_value(v: &Value) -> Option<Self> {
        let colors = v.get("colors")?.as_object()?;
        let get = |k: &str, fb: &str| {
            colors
                .get(k)
                .and_then(Value::as_str)
                .unwrap_or(fb)
                .to_string()
        };
        let id = v.get("id").and_then(Value::as_str).unwrap_or("void").to_string();
        let name = v.get("name").and_then(Value::as_str).unwrap_or(&id).to_string();
        let mode = v.get("mode").and_then(Value::as_str).unwrap_or("dark").to_string();
        Some(Self {
            id,
            name,
            mode,
            bg0: get("bg0", "#090B0E"),
            bg1: get("bg1", "#101419"),
            surface: get("surface", "#181D24"),
            elevated: get("elevated", "#222831"),
            border: get("border", "#2A323C"),
            fg: get("fg", "#F4F6F8"),
            fg2: get("fg2", "#A4ADB8"),
            fg3: get("fg3", "#9AA1AA"),
            accent: get("accent", "#B8F53D"),
            on_accent: get("on_accent", "#0B1003"),
            success: get("success", "#48D597"),
            warning: get("warning", "#F5C451"),
            error: get("error", "#F87171"),
            info: get("info", "#79AAFF"),
            magenta: get("magenta", "#C49BFF"),
            cyan: get("cyan", "#5FD7E6"),
            raw: v.clone(),
        })
    }

    #[allow(dead_code)]
    pub fn swatch(&self, key: &str) -> &str {
        match key {
            "lime" => &self.accent,
            "blue" => &self.info,
            "amber" => &self.warning,
            "mint" => &self.success,
            "rose" => &self.error,
            "violet" => &self.magenta,
            "cyan" => &self.cyan,
            _ => &self.accent,
        }
    }

    pub fn to_css(&self) -> String {
        let mut s = String::with_capacity(4096);
        let defs = format!(
            "@define-color bg0 {bg0};\n\
             @define-color bg1 {bg1};\n\
             @define-color surface {surface};\n\
             @define-color elevated {elevated};\n\
             @define-color border {border};\n\
             @define-color fg {fg};\n\
             @define-color fg2 {fg2};\n\
             @define-color fg3 {fg3};\n\
             @define-color accent {accent};\n\
             @define-color on_accent {on_accent};\n\
             @define-color success {success};\n\
             @define-color warning {warning};\n\
             @define-color error {error};\n\
             @define-color info {info};\n\
             @define-color magenta {magenta};\n\
             @define-color cyan {cyan};\n",
            bg0 = self.bg0,
            bg1 = self.bg1,
            surface = self.surface,
            elevated = self.elevated,
            border = self.border,
            fg = self.fg,
            fg2 = self.fg2,
            fg3 = self.fg3,
            accent = self.accent,
            on_accent = self.on_accent,
            success = self.success,
            warning = self.warning,
            error = self.error,
            info = self.info,
            magenta = self.magenta,
            cyan = self.cyan,
        );
        s.push_str(&defs);
        s.push_str(
            r#"
* { font-family: "JetBrainsMono Nerd Font", "JetBrains Mono", monospace; }
window, .notes-window { background-color: @bg0; color: @fg; }
.sidebar { background-color: @bg1; border-right: 1px solid @border; padding: 12px; }
.brand-title { font-size: 14.5px; font-weight: 700; color: @fg; }
.page-title { font-size: 24px; font-weight: 700; color: @fg; }
.page-sub { font-size: 12px; color: @fg3; }
.section-label { font-size: 10px; font-weight: 700; color: @fg3; letter-spacing: 1px; }
.heading-title { font-size: 13.5px; font-weight: 700; color: @fg; }
.muted { color: @fg3; font-size: 11px; }
.secondary { color: @fg2; font-size: 12px; }
.accent-text { color: @accent; font-weight: 700; }
.danger-text { color: @error; }
.warn-text { color: @warning; font-weight: 700; }
.section-rule { background-color: @border; min-height: 1px; }
.status-dot { background-color: @info; border-radius: 999px; min-width: 7px; min-height: 7px; }
.status-dot.live { background-color: @accent; }

.cal-card, .surface-card {
  background-color: @surface;
  border: 1px solid @border;
  border-radius: 14px;
  padding: 10px;
}
.sticky-card {
  background-color: @surface;
  border: 1px solid @border;
  border-radius: 14px;
  padding: 12px 14px 8px 14px;
}
.sticky-card:hover { border-color: alpha(@accent, 0.55); }
.sticky-card.pinned { border: 1.2px solid alpha(@accent, 0.55); }
.sticky-card.tint-lime { border-color: alpha(@accent, 0.42); background-color: mix(@surface, @accent, 0.06); }
.sticky-card.tint-blue { border-color: alpha(@info, 0.42); background-color: mix(@surface, @info, 0.07); }
.sticky-card.tint-amber { border-color: alpha(@warning, 0.42); background-color: mix(@surface, @warning, 0.07); }
.sticky-card.tint-mint { border-color: alpha(@success, 0.42); background-color: mix(@surface, @success, 0.07); }
.sticky-card.tint-rose { border-color: alpha(@error, 0.42); background-color: mix(@surface, @error, 0.07); }
.sticky-card.tint-violet { border-color: alpha(@magenta, 0.42); background-color: mix(@surface, @magenta, 0.07); }
.sticky-card.tint-cyan { border-color: alpha(@cyan, 0.42); background-color: mix(@surface, @cyan, 0.07); }

.note-title { font-size: 13.5px; font-weight: 700; color: @fg; }
.note-body { font-size: 12px; color: @fg2; }
.tag-pill {
  background-color: @elevated;
  border: 1px solid @border;
  border-radius: 6px;
  padding: 2px 7px;
  font-size: 10px;
  font-weight: 700;
  color: @fg2;
}
.conflict-box {
  background-color: alpha(@warning, 0.14);
  border: 1px solid alpha(@warning, 0.50);
  border-radius: 10px;
  padding: 8px;
}

.quick-box {
  background-color: @surface;
  border: 1.5px solid alpha(@accent, 0.72);
  border-radius: 12px;
  padding: 5px 8px;
}
entry, textview, textview text {
  background-color: @bg1;
  color: @fg;
  border: 1px solid @border;
  border-radius: 9px;
  padding: 5px 10px;
  font-size: 12.5px;
}
entry:focus { border-color: @accent; }
.quick-box entry { background-color: transparent; border: none; font-size: 12.5px; }
textview { padding: 4px; }

button {
  background-image: none;
  background-color: @surface;
  color: @fg;
  border: 1px solid @border;
  border-radius: 9px;
  padding: 5px 11px;
  font-size: 11.5px;
  font-weight: 600;
  box-shadow: none;
  text-shadow: none;
}
button:hover { background-color: @elevated; border-color: alpha(@accent, 0.55); }
button.primary {
  background-color: @accent;
  color: @on_accent;
  border-color: @accent;
  font-weight: 700;
}
button.primary:hover { background-color: alpha(@accent, 0.9); }
button.nav {
  background-color: transparent;
  border-color: transparent;
  color: @fg2;
  padding: 5px 9px;
}
button.nav:hover { background-color: @elevated; color: @fg; }
button.nav.active {
  background-color: @elevated;
  border-color: alpha(@accent, 0.45);
  color: @accent;
  font-weight: 700;
}
button.chip {
  padding: 4px 10px;
  font-size: 11px;
  border-radius: 9px;
}
button.chip.active {
  background-color: alpha(@accent, 0.16);
  border-color: @accent;
  color: @accent;
}
button.icon-btn {
  background-color: transparent;
  border-color: transparent;
  color: @fg3;
  padding: 3px 5px;
  min-width: 26px;
  min-height: 26px;
  font-size: 13px;
}
button.icon-btn:hover { background-color: @elevated; color: @fg; }
button.icon-btn.pinned-on { color: @accent; background-color: alpha(@accent, 0.12); }
button.danger:hover { color: @error; border-color: alpha(@error, 0.45); background-color: alpha(@error, 0.10); }
button.cal-day {
  background-color: transparent;
  border: 1px solid transparent;
  border-radius: 7px;
  padding: 1px;
  min-width: 24px;
  min-height: 24px;
  font-size: 10.5px;
  color: @fg;
}
button.cal-day:hover { background-color: @elevated; }
button.cal-day.today { border-color: @accent; color: @accent; font-weight: 700; }
button.cal-day.selected { background-color: @accent; color: @on_accent; font-weight: 700; }
button.cal-day.has-notes { text-decoration: underline; font-weight: 700; }

.sync-pill {
  background-color: @surface;
  border: 1px solid @border;
  border-radius: 10px;
  padding: 7px 10px;
}
.sync-pill.live {
  background-color: alpha(@accent, 0.13);
  border-color: alpha(@accent, 0.55);
}
.toast-bar {
  background-color: @elevated;
  border: 1.5px solid @accent;
  border-radius: 12px;
  padding: 8px 14px;
  color: @fg;
}
.toast-bar label { color: @fg; }
.popout-window {
  background-color: @surface;
  border: 1.5px solid @accent;
}
progressbar trough {
  background-color: @elevated;
  border-radius: 3px;
  min-height: 4px;
}
progressbar progress {
  background-color: @accent;
  border-radius: 3px;
  min-height: 4px;
}
checkbutton check {
  background-color: transparent;
  border: 1.3px solid @border;
  border-radius: 5px;
}
checkbutton check:checked {
  background-color: @accent;
  border-color: @accent;
  color: @on_accent;
}
switch { background-color: @elevated; border-radius: 999px; border: 1px solid @border; }
switch:checked { background-color: @accent; border-color: @accent; }
switch slider { background-color: @fg; border-radius: 999px; min-width: 16px; min-height: 16px; margin: 2px; }
switch:checked slider { background-color: @on_accent; }
"#,
        );
        s
    }
}

pub fn token_file_path() -> PathBuf {
    if let Ok(xdg) = std::env::var("XDG_CONFIG_HOME")
        && !xdg.is_empty()
    {
        return PathBuf::from(xdg).join("dmon/theme/tokens.json");
    }
    let home = std::env::var("HOME").unwrap_or_else(|_| "/tmp".into());
    PathBuf::from(home).join(".config/dmon/theme/tokens.json")
}

pub fn bundled_themes() -> Vec<Theme> {
    const ALL: [&str; 12] = [
        include_str!("../branding/themes/void.json"),
        include_str!("../branding/themes/amoled.json"),
        include_str!("../branding/themes/aurora.json"),
        include_str!("../branding/themes/carbon.json"),
        include_str!("../branding/themes/cyberpunk.json"),
        include_str!("../branding/themes/dune.json"),
        include_str!("../branding/themes/dusk.json"),
        include_str!("../branding/themes/ember.json"),
        include_str!("../branding/themes/frost.json"),
        include_str!("../branding/themes/clay.json"),
        include_str!("../branding/themes/minimal.json"),
        include_str!("../branding/themes/mono.json"),
    ];
    ALL.iter()
        .filter_map(|raw| serde_json::from_str::<Value>(raw).ok())
        .filter_map(|v| Theme::from_value(&v))
        .collect()
}

pub fn resolve_theme(choice: &str) -> Theme {
    let themes = bundled_themes();
    let map: BTreeMap<String, Theme> = themes.into_iter().map(|t| (t.id.clone(), t)).collect();
    if choice == "dmon"
        && let Ok(raw) = fs::read_to_string(token_file_path())
        && let Ok(v) = serde_json::from_str::<Value>(&raw)
        && let Some(t) = Theme::from_value(&v)
    {
        return t;
    }
    map.get(choice)
        .or_else(|| map.get("void"))
        .cloned()
        .unwrap()
}

fn hex_rgb(hex: &str) -> (f64, f64, f64) {
    let h = hex.trim_start_matches('#');
    if h.len() < 6 {
        return (0.1, 0.12, 0.15);
    }
    let r = u8::from_str_radix(&h[0..2], 16).unwrap_or(24) as f64 / 255.0;
    let g = u8::from_str_radix(&h[2..4], 16).unwrap_or(29) as f64 / 255.0;
    let b = u8::from_str_radix(&h[4..6], 16).unwrap_or(36) as f64 / 255.0;
    (r, g, b)
}

fn round_rect(cr: &cairo::Context, x: f64, y: f64, w: f64, h: f64, r: f64) {
    let d = std::f64::consts::PI / 180.0;
    cr.new_sub_path();
    cr.arc(x + w - r, y + r, r, -90.0 * d, 0.0);
    cr.arc(x + w - r, y + h - r, r, 0.0, 90.0 * d);
    cr.arc(x + r, y + h - r, r, 90.0 * d, 180.0 * d);
    cr.arc(x + r, y + r, r, 180.0 * d, 270.0 * d);
    cr.close_path();
}

/// Renders the live theme-reactive Dmon Notes notebook logo via Cairo.
pub fn draw_logo(cr: &cairo::Context, width: f64, height: f64, t: &Theme) {
    let _ = cr.save();
    cr.scale(width / 512.0, height / 512.0);
    let set = |hex: &str| {
        let (r, g, b) = hex_rgb(hex);
        cr.set_source_rgb(r, g, b);
    };

    // Squircle backdrop
    round_rect(cr, 0.0, 0.0, 512.0, 512.0, 108.0);
    set(&t.bg1);
    let _ = cr.fill_preserve();
    set(&t.border);
    cr.set_line_width(10.0);
    let _ = cr.stroke();

    // Back cover
    round_rect(cr, 122.0, 72.0, 286.0, 366.0, 40.0);
    set(&t.surface);
    let _ = cr.fill_preserve();
    set(&t.border);
    cr.set_line_width(6.0);
    let _ = cr.stroke();

    // Bottom page stack
    round_rect(cr, 138.0, 364.0, 262.0, 62.0, 24.0);
    set(if t.is_light() { "#E1E7ED" } else { "#CFD7E0" });
    let _ = cr.fill();

    // Spine
    round_rect(cr, 126.0, 72.0, 72.0, 354.0, 34.0);
    set(&t.elevated);
    let _ = cr.fill_preserve();
    set(&t.border);
    cr.set_line_width(4.0);
    let _ = cr.stroke();

    // Binding ribs
    set(&t.border);
    cr.set_line_width(14.0);
    cr.set_line_cap(cairo::LineCap::Round);
    for ry in [136.0, 196.0, 256.0, 316.0] {
        cr.move_to(118.0, ry);
        cr.line_to(192.0, ry);
        let _ = cr.stroke();
    }

    // Accent vertical seam
    round_rect(cr, 188.0, 74.0, 10.0, 296.0, 5.0);
    set(&t.accent);
    let _ = cr.fill();

    // Front page
    let page_hex = if t.is_light() { "#FFFFFF" } else { "#F4F6F8" };
    round_rect(cr, 198.0, 72.0, 208.0, 302.0, 32.0);
    set(page_hex);
    let _ = cr.fill();
    cr.rectangle(198.0, 72.0, 36.0, 302.0);
    let _ = cr.fill();

    // Title bar & accent pill
    round_rect(cr, 228.0, 114.0, 118.0, 12.0, 6.0);
    set(&t.surface);
    let _ = cr.fill();
    round_rect(cr, 354.0, 114.0, 24.0, 12.0, 6.0);
    set(&t.accent);
    let _ = cr.fill();

    // Ruled lines
    set(if t.is_light() { "#C6CFD8" } else { "#B9C3CE" });
    for (i, w) in [148.0, 148.0, 134.0, 148.0, 142.0, 148.0, 116.0, 84.0].iter().enumerate() {
        round_rect(cr, 228.0, 148.0 + (i as f64) * 24.0, *w, 8.0, 4.0);
        let _ = cr.fill();
    }

    // Bottom spine lip
    round_rect(cr, 126.0, 374.0, 70.0, 56.0, 22.0);
    set(&t.surface);
    let _ = cr.fill();

    // Theme-colored hanging bookmark ribbon
    cr.new_path();
    cr.move_to(218.0, 374.0);
    cr.line_to(264.0, 374.0);
    cr.line_to(264.0, 466.0);
    cr.line_to(241.0, 446.0);
    cr.line_to(218.0, 466.0);
    cr.close_path();
    set(&t.accent);
    let _ = cr.fill();

    let _ = cr.restore();
}
