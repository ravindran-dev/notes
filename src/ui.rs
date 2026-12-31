// SPDX-License-Identifier: MIT
//! Native Dmon-styled GTK3 desktop UI with live theme-reactive Cairo logo,
//! month mini-calendar, quick capture, checklists, conflict preservation,
//! floating sticky pop-out windows, and live full-duplex sync settings.
use crate::store::{
    CheckItem, Note, Store, date_offset, days_in_month, local_lan_ip, long_date, month_name,
    new_id, now_ms, parse_iso, random_pin, short_date, today_iso, weekday_mon0,
};
use crate::sync::SyncHub;
use crate::theme::{self, Theme};
use gtk::prelude::*;
use gtk::{gdk, glib};
use std::cell::{Cell, RefCell};
use std::collections::BTreeMap;
use std::rc::Rc;
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;

#[derive(Clone, PartialEq)]
enum ViewMode {
    Date,
    All,
    Pinned,
    Conflicts,
    Archive,
    Heading(String),
    Settings,
}

struct App {
    hub: Arc<SyncHub>,
    window: gtk::ApplicationWindow,
    css: gtk::CssProvider,
    theme: RefCell<Theme>,
    mode: RefCell<ViewMode>,
    selected_date: RefCell<String>,
    heading_filter: RefCell<String>,
    search: RefCell<String>,
    cal_year: Cell<i32>,
    cal_month: Cell<u32>,
    last_deleted: RefCell<Option<Note>>,
    toast_text: RefCell<String>,
    toast_timer: RefCell<Option<glib::SourceId>>,

    logo_area: gtk::DrawingArea,
    cal_box: gtk::Box,
    nav_box: gtk::Box,
    sync_pill: gtk::Box,
    sync_dot: gtk::Box,
    sync_label: gtk::Label,
    content_box: gtk::Box,
    last_cols: Cell<usize>,
    toast_bar: gtk::Box,
    toast_label: gtk::Label,
    undo_btn: gtk::Button,
}

impl App {
    fn apply_theme(self: &Rc<Self>) {
        let choice = self.hub.store.lock().unwrap().prefs.theme_choice.clone();
        let t = theme::resolve_theme(&choice);
        let prev_id = self.theme.borrow().id.clone();
        let changed = prev_id != t.id;
        *self.theme.borrow_mut() = t.clone();
        let _ = self.css.load_from_data(t.to_css().as_bytes());
        self.logo_area.queue_draw();
        if changed {
            self.hub.broadcast_theme(t.raw.clone());
        }
    }

    fn show_toast(self: &Rc<Self>, msg: &str, with_undo: bool) {
        if let Some(id) = self.toast_timer.borrow_mut().take() {
            id.remove();
        }
        *self.toast_text.borrow_mut() = msg.to_string();
        self.toast_label.set_text(msg);
        self.undo_btn.set_visible(with_undo);
        self.toast_bar.set_visible(true);
        let weak = Rc::downgrade(self);
        let timer = glib::timeout_add_local_once(Duration::from_secs(5), move || {
            if let Some(app) = weak.upgrade() {
                app.toast_timer.borrow_mut().take();
                app.toast_bar.set_visible(false);
            }
        });
        *self.toast_timer.borrow_mut() = Some(timer);
    }

    fn refresh_all(self: &Rc<Self>) {
        self.render_calendar();
        self.render_nav();
        self.render_sync_pill();
        self.render_content();
    }

    fn render_sync_pill(self: &Rc<Self>) {
        let status = self.hub.status.lock().unwrap().clone();
        let live = self.hub.is_live();
        self.sync_label.set_text(&status);
        let ctx = self.sync_pill.style_context();
        let dctx = self.sync_dot.style_context();
        if live {
            ctx.add_class("live");
            dctx.add_class("live");
        } else {
            ctx.remove_class("live");
            dctx.remove_class("live");
        }
    }

    fn render_calendar(self: &Rc<Self>) {
        clear(&self.cal_box);
        let y = self.cal_year.get();
        let m = self.cal_month.get();
        let today = today_iso();
        let selected = self.selected_date.borrow().clone();
        let is_date_mode = matches!(*self.mode.borrow(), ViewMode::Date);
        let counts = self.hub.store.lock().unwrap().date_counts();

        let head = hbox(4);
        let title = label(&format!("{} {y}", &month_name(m)[..3]), &["heading-title"], 0.0);
        head.pack_start(&title, true, true, 2);
        let prev = btn("‹", &["icon-btn"]);
        let next = btn("›", &["icon-btn"]);
        {
            let app = self.clone();
            prev.connect_clicked(move |_| {
                let (cy, cm) = (app.cal_year.get(), app.cal_month.get());
                if cm == 1 {
                    app.cal_year.set(cy - 1);
                    app.cal_month.set(12);
                } else {
                    app.cal_month.set(cm - 1);
                }
                app.render_calendar();
            });
        }
        {
            let app = self.clone();
            next.connect_clicked(move |_| {
                let (cy, cm) = (app.cal_year.get(), app.cal_month.get());
                if cm == 12 {
                    app.cal_year.set(cy + 1);
                    app.cal_month.set(1);
                } else {
                    app.cal_month.set(cm + 1);
                }
                app.render_calendar();
            });
        }
        head.pack_end(&next, false, false, 0);
        head.pack_end(&prev, false, false, 0);
        self.cal_box.pack_start(&head, false, false, 0);

        let grid = gtk::Grid::new();
        grid.set_row_spacing(2);
        grid.set_column_spacing(2);
        grid.set_column_homogeneous(true);
        for (i, d) in ["M", "T", "W", "T", "F", "S", "S"].iter().enumerate() {
            let l = label(d, &["muted"], 0.5);
            grid.attach(&l, i as i32, 0, 1, 1);
        }

        let start = weekday_mon0(y, m, 1);
        let days = days_in_month(y, m);
        for day in 1..=days {
            let idx = start + (day as usize - 1);
            let row = (idx / 7) as i32 + 1;
            let col = (idx % 7) as i32;
            let iso = format!("{y:04}-{m:02}-{day:02}");
            let has = counts.get(&iso).copied().unwrap_or(0) > 0;
            let b = btn(&format!("{day}"), &["cal-day"]);
            if iso == today {
                b.style_context().add_class("today");
            }
            if is_date_mode && iso == selected {
                b.style_context().add_class("selected");
            }
            if has {
                b.style_context().add_class("has-notes");
            }
            let app = self.clone();
            b.connect_clicked(move |_| {
                *app.selected_date.borrow_mut() = iso.clone();
                *app.heading_filter.borrow_mut() = String::new();
                *app.mode.borrow_mut() = ViewMode::Date;
                app.refresh_all();
            });
            grid.attach(&b, col, row, 1, 1);
        }
        self.cal_box.pack_start(&grid, false, false, 0);
        self.cal_box.show_all();
    }

    fn render_nav(self: &Rc<Self>) {
        clear(&self.nav_box);
        let mode = self.mode.borrow().clone();
        let today = today_iso();
        let sel_date = self.selected_date.borrow().clone();
        let (headings, today_count, conflict_count, counts_by_h) = {
            let s = self.hub.store.lock().unwrap();
            let tc = s.date_counts().get(&today).copied().unwrap_or(0);
            let cc: usize = s.notes.iter().map(|n| n.conflicts.len()).sum();
            let mut ch: BTreeMap<String, usize> = BTreeMap::new();
            for n in &s.notes {
                if !n.archived {
                    *ch.entry(n.heading.to_lowercase()).or_insert(0) += 1;
                }
            }
            (s.headings.clone(), tc, cc, ch)
        };

        let add_nav = |text: &str, active: bool, cb: Box<dyn Fn()>| {
            let b = btn(text, &["nav"]);
            b.set_halign(gtk::Align::Fill);
            if let Some(child) = b.child().and_then(|c| c.downcast::<gtk::Label>().ok()) {
                child.set_xalign(0.0);
            }
            if active {
                b.style_context().add_class("active");
            }
            b.connect_clicked(move |_| cb());
            self.nav_box.pack_start(&b, false, false, 0);
        };

        let app = self.clone();
        let today_lbl = if today_count > 0 { format!("Today  ({today_count})") } else { "Today".into() };
        add_nav(&today_lbl, mode == ViewMode::Date && sel_date == today, Box::new(move || {
            let t = today_iso();
            if let Some((y, m, _)) = parse_iso(&t) {
                app.cal_year.set(y);
                app.cal_month.set(m);
            }
            *app.selected_date.borrow_mut() = t;
            *app.heading_filter.borrow_mut() = String::new();
            *app.mode.borrow_mut() = ViewMode::Date;
            app.refresh_all();
        }));
        let app = self.clone();
        add_nav("All dates", mode == ViewMode::All, Box::new(move || {
            *app.heading_filter.borrow_mut() = String::new();
            *app.mode.borrow_mut() = ViewMode::All;
            app.refresh_all();
        }));
        let app = self.clone();
        add_nav("Pinned", mode == ViewMode::Pinned, Box::new(move || {
            *app.heading_filter.borrow_mut() = String::new();
            *app.mode.borrow_mut() = ViewMode::Pinned;
            app.refresh_all();
        }));
        if conflict_count > 0 || mode == ViewMode::Conflicts {
            let app = self.clone();
            add_nav(&format!("Conflicts  ({conflict_count})"), mode == ViewMode::Conflicts, Box::new(move || {
                *app.mode.borrow_mut() = ViewMode::Conflicts;
                app.refresh_all();
            }));
        }
        let app = self.clone();
        add_nav("Archive", mode == ViewMode::Archive, Box::new(move || {
            *app.mode.borrow_mut() = ViewMode::Archive;
            app.refresh_all();
        }));

        let sep = gtk::Separator::new(gtk::Orientation::Horizontal);
        sep.set_margin_top(8);
        sep.set_margin_bottom(6);
        self.nav_box.pack_start(&sep, false, false, 0);

        let h_head = hbox(4);
        h_head.pack_start(&label("HEADINGS", &["section-label"], 0.0), true, true, 6);
        let add_h = btn("+", &["icon-btn"]);
        {
            let app = self.clone();
            add_h.connect_clicked(move |_| app.open_heading_dialog(None));
        }
        h_head.pack_end(&add_h, false, false, 0);
        self.nav_box.pack_start(&h_head, false, false, 0);

        for h in headings {
            let row = hbox(2);
            let cnt = counts_by_h.get(&h.to_lowercase()).copied().unwrap_or(0);
            let caption = if cnt > 0 { format!("# {h}  ({cnt})") } else { format!("# {h}") };
            let b = btn(&caption, &["nav"]);
            if let Some(child) = b.child().and_then(|c| c.downcast::<gtk::Label>().ok()) {
                child.set_xalign(0.0);
            }
            if mode == ViewMode::Heading(h.clone()) {
                b.style_context().add_class("active");
            }
            {
                let (app, h_name) = (self.clone(), h.clone());
                b.connect_clicked(move |_| {
                    *app.heading_filter.borrow_mut() = String::new();
                    *app.mode.borrow_mut() = ViewMode::Heading(h_name.clone());
                    app.refresh_all();
                });
            }
            let edit_h = btn("✎", &["icon-btn"]);
            {
                let (app, h_name) = (self.clone(), h.clone());
                edit_h.connect_clicked(move |_| app.open_heading_dialog(Some(h_name.clone())));
            }
            row.pack_start(&b, true, true, 0);
            row.pack_end(&edit_h, false, false, 0);
            self.nav_box.pack_start(&row, false, false, 0);
        }

        let sep2 = gtk::Separator::new(gtk::Orientation::Horizontal);
        sep2.set_margin_top(8);
        sep2.set_margin_bottom(6);
        self.nav_box.pack_start(&sep2, false, false, 0);

        let app = self.clone();
        add_nav("Settings & Sync", mode == ViewMode::Settings, Box::new(move || {
            *app.mode.borrow_mut() = ViewMode::Settings;
            app.refresh_all();
        }));
        self.nav_box.show_all();
    }

    fn render_content(self: &Rc<Self>) {
        clear(&self.content_box);
        let mode = self.mode.borrow().clone();
        if mode == ViewMode::Settings {
            self.render_settings();
            self.content_box.show_all();
            return;
        }

        let sel_date = self.selected_date.borrow().clone();
        let h_filter = self.heading_filter.borrow().clone();
        let q = self.search.borrow().trim().to_lowercase();
        let (all_notes, headings) = {
            let s = self.hub.store.lock().unwrap();
            (s.notes.clone(), s.headings.clone())
        };
        let filtered: Vec<Note> = all_notes
            .into_iter()
            .filter(|n| {
                if mode == ViewMode::Archive {
                    if !n.archived {
                        return false;
                    }
                } else if n.archived {
                    return false;
                }
                match &mode {
                    ViewMode::Date if n.date != sel_date => return false,
                    ViewMode::Pinned if !n.pinned => return false,
                    ViewMode::Conflicts if n.conflicts.is_empty() => return false,
                    ViewMode::Heading(h) if !n.heading.eq_ignore_ascii_case(h) => return false,
                    _ => {}
                }
                if !h_filter.is_empty() && !n.heading.eq_ignore_ascii_case(&h_filter) {
                    return false;
                }
                if !q.is_empty() {
                    let hay = format!(
                        "{} {} {} {} {}",
                        n.title,
                        n.body,
                        n.heading,
                        n.date,
                        n.checklist.iter().map(|c| c.text.as_str()).collect::<Vec<_>>().join(" ")
                    )
                    .to_lowercase();
                    if !hay.contains(&q) {
                        return false;
                    }
                }
                true
            })
            .collect();

        // Editorial header
        let title_str = match &mode {
            ViewMode::Date => long_date(&sel_date),
            ViewMode::All => "All notes.".into(),
            ViewMode::Pinned => "Pinned notes.".into(),
            ViewMode::Conflicts => "Conflicts.".into(),
            ViewMode::Archive => "Archive.".into(),
            ViewMode::Heading(h) => format!("#{h}."),
            ViewMode::Settings => "Settings & Sync.".into(),
        };
        let head = hbox(10);
        head.pack_start(&label(&title_str, &["page-title"], 0.0), true, true, 0);
        if mode == ViewMode::Date {
            let prev = btn("‹ Prev", &[]);
            let next = btn("Next ›", &[]);
            {
                let app = self.clone();
                prev.connect_clicked(move |_| {
                    let d = date_offset(&app.selected_date.borrow(), -1);
                    if let Some((y, m, _)) = parse_iso(&d) {
                        app.cal_year.set(y);
                        app.cal_month.set(m);
                    }
                    *app.selected_date.borrow_mut() = d;
                    app.refresh_all();
                });
            }
            {
                let app = self.clone();
                next.connect_clicked(move |_| {
                    let d = date_offset(&app.selected_date.borrow(), 1);
                    if let Some((y, m, _)) = parse_iso(&d) {
                        app.cal_year.set(y);
                        app.cal_month.set(m);
                    }
                    *app.selected_date.borrow_mut() = d;
                    app.refresh_all();
                });
            }
            head.pack_end(&next, false, false, 0);
            head.pack_end(&prev, false, false, 0);
        }
        self.content_box.pack_start(&head, false, false, 0);

        let sync_status = self.hub.status.lock().unwrap().clone();
        let sub = format!(
            "{} note{} · {sync_status}",
            filtered.len(),
            if filtered.len() == 1 { "" } else { "s" }
        );
        self.content_box.pack_start(&label(&sub, &["page-sub"], 0.0), false, false, 0);

        // Quick capture bar
        if mode != ViewMode::Archive && mode != ViewMode::Conflicts {
            let qbox = hbox(8);
            qbox.style_context().add_class("quick-box");
            qbox.pack_start(&label(">", &["accent-text"], 0.5), false, false, 4);
            let entry = gtk::Entry::new();
            entry.set_placeholder_text(Some("Quick sticky… (#Heading note, or [ ] task)"));
            let save_btn = btn("Save", &["primary"]);
            qbox.pack_start(&entry, true, true, 0);
            qbox.pack_end(&save_btn, false, false, 0);
            let def_h = match &mode {
                ViewMode::Heading(h) => h.clone(),
                _ if !h_filter.is_empty() => h_filter.clone(),
                _ => "General".into(),
            };
            let submit = {
                let (app, entry, def_h, d) = (self.clone(), entry.clone(), def_h, sel_date.clone());
                Rc::new(move || {
                    let txt = entry.text().to_string();
                    if txt.trim().is_empty() {
                        return;
                    }
                    let created = app.hub.store.lock().unwrap().quick_capture(&d, &def_h, &txt);
                    if let Some(n) = created {
                        app.hub.broadcast_patch(&n);
                        entry.set_text("");
                        app.refresh_all();
                        app.show_toast("Sticky note saved & synced", false);
                    }
                })
            };
            {
                let s = submit.clone();
                entry.connect_activate(move |_| s());
            }
            {
                let s = submit;
                save_btn.connect_clicked(move |_| s());
            }
            self.content_box.pack_start(&qbox, false, false, 6);
        }

        // Heading filter chips
        if !matches!(mode, ViewMode::Heading(_)) {
            let chip_bar = hbox(6);
            let all_chip = btn("All headings", &["chip"]);
            if h_filter.is_empty() {
                all_chip.style_context().add_class("active");
            }
            {
                let app = self.clone();
                all_chip.connect_clicked(move |_| {
                    *app.heading_filter.borrow_mut() = String::new();
                    app.render_content();
                });
            }
            chip_bar.pack_start(&all_chip, false, false, 0);
            for h in &headings {
                let c = btn(&format!("#{h}"), &["chip"]);
                if h_filter.eq_ignore_ascii_case(h) {
                    c.style_context().add_class("active");
                }
                let (app, h_name) = (self.clone(), h.clone());
                c.connect_clicked(move |_| {
                    let cur = app.heading_filter.borrow().clone();
                    *app.heading_filter.borrow_mut() = if cur.eq_ignore_ascii_case(&h_name) {
                        String::new()
                    } else {
                        h_name.clone()
                    };
                    app.render_content();
                });
                chip_bar.pack_start(&c, false, false, 0);
            }
            let chip_scroll = gtk::ScrolledWindow::new(None::<&gtk::Adjustment>, None::<&gtk::Adjustment>);
            chip_scroll.set_policy(gtk::PolicyType::Automatic, gtk::PolicyType::Never);
            chip_scroll.set_propagate_natural_width(false);
            chip_scroll.set_min_content_width(120);
            chip_scroll.add(&chip_bar);
            self.content_box.pack_start(&chip_scroll, false, false, 0);
        }

        if filtered.is_empty() {
            let empty = vbox(8);
            empty.style_context().add_class("surface-card");
            empty.set_margin_top(8);
            let msg = if mode == ViewMode::Archive {
                "Archive is empty."
            } else {
                "No sticky notes here yet."
            };
            empty.pack_start(&label(msg, &["secondary"], 0.5), false, false, 16);
            self.content_box.pack_start(&empty, false, false, 0);
            self.content_box.show_all();
            return;
        }

        // Group by heading
        let mut order: Vec<String> = Vec::new();
        let mut groups: BTreeMap<String, Vec<Note>> = BTreeMap::new();
        for n in filtered {
            if !groups.contains_key(&n.heading) {
                order.push(n.heading.clone());
            }
            groups.entry(n.heading.clone()).or_default().push(n);
        }

        for h in order {
            let items = groups.remove(&h).unwrap_or_default();
            if !matches!(mode, ViewMode::Heading(_)) {
                let ghead = hbox(8);
                ghead.set_margin_top(6);
                ghead.pack_start(&label(&format!("# {h}  ({})", items.len()), &["heading-title"], 0.0), false, false, 0);
                let rule = gtk::Box::new(gtk::Orientation::Horizontal, 0);
                rule.style_context().add_class("section-rule");
                rule.set_valign(gtk::Align::Center);
                rule.set_hexpand(true);
                ghead.pack_start(&rule, true, true, 0);
                let add_under = btn("+", &["icon-btn"]);
                {
                    let (app, h_name, d) = (self.clone(), h.clone(), sel_date.clone());
                    add_under.connect_clicked(move |_| {
                        app.open_editor(Note {
                            id: String::new(),
                            date: d.clone(),
                            heading: h_name.clone(),
                            title: String::new(),
                            body: String::new(),
                            color: "default".into(),
                            pinned: false,
                            archived: false,
                            checklist: Vec::new(),
                            conflicts: Vec::new(),
                            rev: 1,
                            updated_by: String::new(),
                            created_at: 0,
                            updated_at: 0,
                        });
                    });
                }
                ghead.pack_end(&add_under, false, false, 0);
                self.content_box.pack_start(&ghead, false, false, 0);
            }

            let grid = gtk::Grid::new();
            grid.set_column_homogeneous(true);
            grid.set_column_spacing(10);
            grid.set_row_spacing(10);
            let cols = self.last_cols.get().max(1);
            let count = items.len();
            for (idx, note) in items.into_iter().enumerate() {
                let card = self.build_card(note);
                card.set_hexpand(true);
                card.set_vexpand(true);
                card.set_valign(gtk::Align::Fill);
                grid.attach(&card, (idx % cols) as i32, (idx / cols) as i32, 1, 1);
            }
            if cols == 2 && count % cols == 1 {
                let spacer = gtk::Box::new(gtk::Orientation::Horizontal, 0);
                spacer.set_hexpand(true);
                grid.attach(&spacer, 1, (count / cols) as i32, 1, 1);
            }
            self.content_box.pack_start(&grid, false, false, 0);
        }

        self.content_box.show_all();
    }

    fn build_card(self: &Rc<Self>, note: Note) -> gtk::Box {
        let card = vbox(8);
        card.style_context().add_class("sticky-card");
        if note.pinned {
            card.style_context().add_class("pinned");
        }
        if note.color != "default" {
            card.style_context().add_class(&format!("tint-{}", note.color));
        }

        let top = hbox(6);
        let tag = label(&format!("#{}", note.heading), &["tag-pill"], 0.0);
        top.pack_start(&tag, false, false, 0);
        top.pack_start(&label(&short_date(&note.date), &["muted"], 0.0), true, true, 0);
        if note.pinned {
            top.pack_end(&label("★", &["accent-text"], 0.5), false, false, 0);
        }
        card.pack_start(&top, false, false, 0);

        if !note.title.is_empty() {
            let t = label(&note.title, &["note-title"], 0.0);
            t.set_line_wrap(true);
            t.set_line_wrap_mode(gtk::pango::WrapMode::WordChar);
            t.set_max_width_chars(1);
            t.set_hexpand(true);
            card.pack_start(&t, false, false, 0);
        }
        if !note.body.is_empty() {
            let b = label(&note.body, &["note-body"], 0.0);
            b.set_line_wrap(true);
            b.set_line_wrap_mode(gtk::pango::WrapMode::WordChar);
            b.set_max_width_chars(1);
            b.set_hexpand(true);
            card.pack_start(&b, false, false, 0);
        }

        let checks: Vec<_> = note.checklist.iter().filter(|c| !c.deleted).cloned().collect();
        if !checks.is_empty() {
            let done = checks.iter().filter(|c| c.done).count();
            let prog = gtk::ProgressBar::new();
            prog.set_fraction(done as f64 / checks.len() as f64);
            let prow = hbox(8);
            prow.pack_start(&prog, true, true, 0);
            prow.pack_end(&label(&format!("{done}/{}", checks.len()), &["muted"], 1.0), false, false, 0);
            card.pack_start(&prow, false, false, 0);
            for c in checks {
                let cb = gtk::CheckButton::with_label(&c.text);
                cb.set_active(c.done);
                if let Some(lbl) = cb.child().and_then(|w| w.downcast::<gtk::Label>().ok()) {
                    lbl.set_line_wrap(true);
                    lbl.set_line_wrap_mode(gtk::pango::WrapMode::WordChar);
                    lbl.set_max_width_chars(1);
                    lbl.set_xalign(0.0);
                }
                let (app, nid, cid) = (self.clone(), note.id.clone(), c.id.clone());
                cb.connect_toggled(move |w| {
                    let is_done = w.is_active();
                    let updated = {
                        let mut s = app.hub.store.lock().unwrap();
                        if let Some(mut n) = s.notes.iter().find(|x| x.id == nid).cloned() {
                            for it in &mut n.checklist {
                                if it.id == cid {
                                    it.done = is_done;
                                    it.updated_at = now_ms();
                                }
                            }
                            Some(s.update_note(n))
                        } else {
                            None
                        }
                    };
                    if let Some(n) = updated {
                        app.hub.broadcast_patch(&n);
                        app.refresh_all();
                    }
                });
                card.pack_start(&cb, false, false, 0);
            }
        }

        for cf in &note.conflicts {
            let cbox = vbox(4);
            cbox.style_context().add_class("conflict-box");
            cbox.pack_start(&label("Conflict copy preserved", &["warn-text"], 0.0), false, false, 0);
            let preview = format!("{} {}", cf.title, cf.body).trim().to_string();
            let pl = label(&preview, &["muted"], 0.0);
            pl.set_line_wrap(true);
            cbox.pack_start(&pl, false, false, 0);
            let cacts = hbox(6);
            let restore = btn("Restore", &["chip"]);
            let dismiss = btn("Dismiss", &["chip"]);
            {
                let (app, nid, cf_copy) = (self.clone(), note.id.clone(), cf.clone());
                restore.connect_clicked(move |_| {
                    let updated = {
                        let mut s = app.hub.store.lock().unwrap();
                        s.notes.iter().find(|x| x.id == nid).cloned().map(|mut n| {
                            n.title = cf_copy.title.clone();
                            n.body = cf_copy.body.clone();
                            n.conflicts.retain(|x| x.id != cf_copy.id);
                            s.update_note(n)
                        })
                    };
                    if let Some(n) = updated {
                        app.hub.broadcast_patch(&n);
                        app.refresh_all();
                    }
                });
            }
            {
                let (app, nid, cid) = (self.clone(), note.id.clone(), cf.id.clone());
                dismiss.connect_clicked(move |_| {
                    let updated = {
                        let mut s = app.hub.store.lock().unwrap();
                        s.notes.iter().find(|x| x.id == nid).cloned().map(|mut n| {
                            n.conflicts.retain(|x| x.id != cid);
                            s.update_note(n)
                        })
                    };
                    if let Some(n) = updated {
                        app.hub.broadcast_patch(&n);
                        app.refresh_all();
                    }
                });
            }
            cacts.pack_start(&restore, false, false, 0);
            cacts.pack_start(&dismiss, false, false, 0);
            cbox.pack_start(&cacts, false, false, 0);
            card.pack_start(&cbox, false, false, 0);
        }

        // Compact crisp icon action bar so cards NEVER overflow horizontally!
        let actions = hbox(2);
        let edit = btn("\u{F03EB}", &["icon-btn"]);
        edit.set_tooltip_text(Some("Edit note"));
        let pin = btn("\u{F0403}", if note.pinned { &["icon-btn", "pinned-on"] } else { &["icon-btn"] });
        pin.set_tooltip_text(Some(if note.pinned { "Unpin" } else { "Pin" }));
        let popout = btn("\u{F03CC}", &["icon-btn"]);
        popout.set_tooltip_text(Some("Float sticky note"));
        let copy = btn("\u{F018F}", &["icon-btn"]);
        copy.set_tooltip_text(Some("Copy text"));
        let arch = btn(if note.archived { "\u{F091B}" } else { "\u{F003C}" }, &["icon-btn"]);
        arch.set_tooltip_text(Some(if note.archived { "Restore" } else { "Archive" }));
        let del = btn("\u{F01B4}", &["icon-btn", "danger"]);
        del.set_tooltip_text(Some("Delete"));
        {
            let (app, n) = (self.clone(), note.clone());
            edit.connect_clicked(move |_| app.open_editor(n.clone()));
        }
        {
            let (app, nid) = (self.clone(), note.id.clone());
            pin.connect_clicked(move |_| {
                let updated = {
                    let mut s = app.hub.store.lock().unwrap();
                    s.notes.iter().find(|x| x.id == nid).cloned().map(|mut n| {
                        n.pinned = !n.pinned;
                        s.update_note(n)
                    })
                };
                if let Some(n) = updated {
                    app.hub.broadcast_patch(&n);
                    app.refresh_all();
                }
            });
        }
        {
            let (app, nid) = (self.clone(), note.id.clone());
            popout.connect_clicked(move |_| app.open_popout(&nid));
        }
        {
            let (app, nid) = (self.clone(), note.id.clone());
            copy.connect_clicked(move |_| {
                let text = app.hub.store.lock().unwrap().format_plain(&nid);
                let cb = gtk::Clipboard::get(&gdk::SELECTION_CLIPBOARD);
                cb.set_text(&text);
                app.show_toast("Copied note to clipboard", false);
            });
        }
        {
            let (app, nid) = (self.clone(), note.id.clone());
            arch.connect_clicked(move |_| {
                let updated = {
                    let mut s = app.hub.store.lock().unwrap();
                    s.notes.iter().find(|x| x.id == nid).cloned().map(|mut n| {
                        n.archived = !n.archived;
                        s.update_note(n)
                    })
                };
                if let Some(n) = updated {
                    app.hub.broadcast_patch(&n);
                    app.refresh_all();
                }
            });
        }
        {
            let (app, nid) = (self.clone(), note.id.clone());
            del.connect_clicked(move |_| {
                let removed = app.hub.store.lock().unwrap().delete_note(&nid);
                if let Some((n, tomb)) = removed {
                    app.hub.broadcast_delete(&nid, tomb.at, &tomb.by, tomb.rev);
                    *app.last_deleted.borrow_mut() = Some(n);
                    app.refresh_all();
                    app.show_toast("Note deleted", true);
                }
            });
        }
        actions.pack_start(&edit, false, false, 0);
        actions.pack_start(&pin, false, false, 0);
        actions.pack_start(&popout, false, false, 0);
        actions.pack_start(&copy, false, false, 0);
        actions.pack_start(&arch, false, false, 0);
        actions.pack_end(&del, false, false, 0);
        // Pin action bar cleanly to the bottom so cards in the same row align perfectly
        actions.set_valign(gtk::Align::End);
        card.pack_end(&actions, false, false, 0);
        card
    }

    fn render_settings(self: &Rc<Self>) {
        self.content_box.pack_start(&label("Settings & Sync.", &["page-title"], 0.0), false, false, 0);
        self.content_box.pack_start(&label("Dmon theme, full-duplex LAN sync, and zero-data-loss backups.", &["page-sub"], 0.0), false, false, 0);

        let (port, pin, enabled, choice, data_path) = {
            let s = self.hub.store.lock().unwrap();
            (s.prefs.sync_port, s.prefs.sync_pin.clone(), s.prefs.sync_enabled, s.prefs.theme_choice.clone(), s.data_path.display().to_string())
        };
        let ip = local_lan_ip();
        let status = self.hub.status.lock().unwrap().clone();

        // Sync card
        let sc = vbox(10);
        sc.style_context().add_class("surface-card");
        let sh = hbox(8);
        sh.pack_start(&label("Full-Duplex Live Sync (Phone <-> Laptop)", &["heading-title"], 0.0), true, true, 0);
        let sw = gtk::Switch::new();
        sw.set_active(enabled);
        {
            let app = self.clone();
            sw.connect_state_set(move |_, on| {
                let p = {
                    let mut s = app.hub.store.lock().unwrap();
                    s.prefs.sync_enabled = on;
                    s.save_prefs();
                    s.prefs.sync_port
                };
                if on {
                    app.hub.start(p);
                } else {
                    app.hub.stop();
                }
                app.render_sync_pill();
                glib::Propagation::Proceed
            });
        }
        sh.pack_end(&sw, false, false, 0);
        sc.pack_start(&sh, false, false, 0);

        let ip_row = hbox(8);
        ip_row.pack_start(&label(&format!("Laptop IP: {ip}   Port: {port}"), &["secondary"], 0.0), true, true, 0);
        let copy_ip = btn("Copy IP", &[]);
        {
            let (app, ip_str) = (self.clone(), ip.clone());
            copy_ip.connect_clicked(move |_| {
                let cb = gtk::Clipboard::get(&gdk::SELECTION_CLIPBOARD);
                cb.set_text(&ip_str);
                app.show_toast("Address copied", false);
            });
        }
        ip_row.pack_end(&copy_ip, false, false, 0);
        sc.pack_start(&ip_row, false, false, 0);

        let pin_row = hbox(8);
        pin_row.pack_start(&label(&format!("Pairing PIN: {pin}"), &["accent-text"], 0.0), true, true, 0);
        let copy_pin = btn("Copy PIN", &[]);
        let new_pin = btn("New PIN", &[]);
        {
            let (app, p) = (self.clone(), pin.clone());
            copy_pin.connect_clicked(move |_| {
                let cb = gtk::Clipboard::get(&gdk::SELECTION_CLIPBOARD);
                cb.set_text(&p);
                app.show_toast("PIN copied", false);
            });
        }
        {
            let app = self.clone();
            new_pin.connect_clicked(move |_| {
                {
                    let mut s = app.hub.store.lock().unwrap();
                    s.prefs.sync_pin = random_pin();
                    s.save_prefs();
                }
                app.render_content();
                app.show_toast("Generated new pairing PIN", false);
            });
        }
        pin_row.pack_end(&new_pin, false, false, 0);
        pin_row.pack_end(&copy_pin, false, false, 0);
        sc.pack_start(&pin_row, false, false, 0);

        let st_row = hbox(8);
        st_row.pack_start(&label(&format!("Status: {status}"), &["muted"], 0.0), true, true, 0);
        let resync = btn("Resync now", &[]);
        {
            let app = self.clone();
            resync.connect_clicked(move |_| {
                app.hub.broadcast_snapshot();
                app.show_toast("Full resync pushed to connected phones", false);
            });
        }
        st_row.pack_end(&resync, false, false, 0);
        sc.pack_start(&st_row, false, false, 0);
        self.content_box.pack_start(&sc, false, false, 0);

        // Theme card
        let tc = vbox(10);
        tc.style_context().add_class("surface-card");
        tc.pack_start(&label("Dmon Theme", &["heading-title"], 0.0), false, false, 0);
        let follow = btn("Follow Dmon desktop", &["chip"]);
        if choice == "dmon" {
            follow.style_context().add_class("active");
        }
        {
            let app = self.clone();
            follow.connect_clicked(move |_| {
                app.hub.store.lock().unwrap().prefs.theme_choice = "dmon".into();
                app.hub.store.lock().unwrap().save_prefs();
                app.apply_theme();
                app.render_content();
            });
        }
        tc.pack_start(&follow, false, false, 0);

        let grid = gtk::Grid::new();
        grid.set_column_spacing(8);
        grid.set_row_spacing(8);
        grid.set_column_homogeneous(true);
        for (i, t) in theme::bundled_themes().iter().enumerate() {
            let b = btn(&t.name.replace("Dmon ", ""), &["chip"]);
            if choice == t.id {
                b.style_context().add_class("active");
            }
            let (app, id) = (self.clone(), t.id.clone());
            b.connect_clicked(move |_| {
                {
                    let mut s = app.hub.store.lock().unwrap();
                    s.prefs.theme_choice = id.clone();
                    s.save_prefs();
                }
                app.apply_theme();
                app.render_content();
            });
            grid.attach(&b, (i % 4) as i32, (i / 4) as i32, 1, 1);
        }
        tc.pack_start(&grid, false, false, 0);
        self.content_box.pack_start(&tc, false, false, 0);

        // Backup card
        let bc = vbox(10);
        bc.style_context().add_class("surface-card");
        bc.pack_start(&label("Backup & Export", &["heading-title"], 0.0), false, false, 0);
        bc.pack_start(&label(&format!("Store: {data_path} (rolling .bak + 7-day backups)"), &["muted"], 0.0), false, false, 0);
        let brow = hbox(8);
        let exp_json = btn("Export JSON", &[]);
        let exp_md = btn("Export Markdown", &[]);
        {
            let app = self.clone();
            exp_json.connect_clicked(move |_| {
                let d = gtk::FileChooserNative::new(Some("Export Dmon Notes JSON"), Some(&app.window), gtk::FileChooserAction::Save, Some("Export"), None);
                d.set_current_name("dmon-notes-backup.json");
                if d.run() == gtk::ResponseType::Accept
                    && let Some(path) = d.filename()
                {
                    let ok = app.hub.store.lock().unwrap().export_json(&path).is_ok();
                    app.show_toast(if ok { "Exported backup JSON" } else { "Export failed" }, false);
                }
            });
        }
        {
            let app = self.clone();
            exp_md.connect_clicked(move |_| {
                let d = gtk::FileChooserNative::new(Some("Export Markdown"), Some(&app.window), gtk::FileChooserAction::Save, Some("Export"), None);
                d.set_current_name("dmon-notes.md");
                if d.run() == gtk::ResponseType::Accept
                    && let Some(path) = d.filename()
                {
                    let ok = app.hub.store.lock().unwrap().export_markdown(&path).is_ok();
                    app.show_toast(if ok { "Exported Markdown" } else { "Export failed" }, false);
                }
            });
        }
        brow.pack_start(&exp_json, false, false, 0);
        brow.pack_start(&exp_md, false, false, 0);
        bc.pack_start(&brow, false, false, 0);
        self.content_box.pack_start(&bc, false, false, 0);
    }

    fn open_heading_dialog(self: &Rc<Self>, editing: Option<String>) {
        let dialog = gtk::Dialog::with_buttons(
            Some(if editing.is_some() { "Rename heading" } else { "New heading" }),
            Some(&self.window),
            gtk::DialogFlags::MODAL,
            &[("Cancel", gtk::ResponseType::Cancel), ("Save", gtk::ResponseType::Accept)],
        );
        dialog.set_default_size(340, -1);
        let entry = gtk::Entry::new();
        entry.set_placeholder_text(Some("e.g. Work, Journal, Ideas…"));
        if let Some(ref old) = editing {
            entry.set_text(old);
        }
        let area = dialog.content_area();
        area.set_border_width(14);
        area.pack_start(&entry, false, false, 4);
        dialog.show_all();
        if dialog.run() == gtk::ResponseType::Accept {
            let name = entry.text().to_string();
            if !name.trim().is_empty() {
                if let Some(old) = editing {
                    let changed = self.hub.store.lock().unwrap().rename_heading(&old, &name);
                    for n in &changed {
                        self.hub.broadcast_patch(n);
                    }
                    if *self.mode.borrow() == ViewMode::Heading(old) {
                        *self.mode.borrow_mut() = ViewMode::Heading(name.trim().to_string());
                    }
                } else {
                    self.hub.store.lock().unwrap().add_heading(&name);
                }
                let hs = self.hub.store.lock().unwrap().headings.clone();
                self.hub.broadcast_headings(&hs);
                self.refresh_all();
            }
        }
        dialog.close();
    }

    fn open_editor(self: &Rc<Self>, initial: Note) {
        let is_new = initial.id.is_empty();
        let dialog = gtk::Dialog::with_buttons(
            Some(if is_new { "New sticky note" } else { "Edit sticky note" }),
            Some(&self.window),
            gtk::DialogFlags::MODAL,
            &[("Cancel", gtk::ResponseType::Cancel), ("Save", gtk::ResponseType::Accept)],
        );
        dialog.set_default_size(520, 460);
        let area = dialog.content_area();
        area.set_border_width(16);
        area.set_spacing(10);

        let row = hbox(8);
        let date_e = gtk::Entry::new();
        date_e.set_text(&initial.date);
        date_e.set_placeholder_text(Some("YYYY-MM-DD"));
        let head_e = gtk::Entry::new();
        head_e.set_text(&initial.heading);
        head_e.set_placeholder_text(Some("Heading"));
        row.pack_start(&date_e, false, false, 0);
        row.pack_start(&head_e, true, true, 0);
        area.pack_start(&row, false, false, 0);

        let color_combo = gtk::ComboBoxText::new();
        for c in ["default", "lime", "blue", "amber", "mint", "rose", "violet", "cyan"] {
            color_combo.append(Some(c), c);
        }
        color_combo.set_active_id(Some(&initial.color));
        let pin_cb = gtk::CheckButton::with_label("Pin this note");
        pin_cb.set_active(initial.pinned);
        let opt_row = hbox(10);
        opt_row.pack_start(&label("Tint:", &["muted"], 0.0), false, false, 0);
        opt_row.pack_start(&color_combo, false, false, 0);
        opt_row.pack_end(&pin_cb, false, false, 0);
        area.pack_start(&opt_row, false, false, 0);

        let title_e = gtk::Entry::new();
        title_e.set_text(&initial.title);
        title_e.set_placeholder_text(Some("Title…"));
        area.pack_start(&title_e, false, false, 0);

        let body_tv = gtk::TextView::new();
        body_tv.set_wrap_mode(gtk::WrapMode::WordChar);
        if let Some(buf) = body_tv.buffer() {
            buf.set_text(&initial.body);
        }
        let sc = gtk::ScrolledWindow::new(None::<&gtk::Adjustment>, None::<&gtk::Adjustment>);
        sc.set_min_content_height(150);
        sc.add(&body_tv);
        area.pack_start(&sc, true, true, 0);

        let check_e = gtk::Entry::new();
        check_e.set_placeholder_text(Some("Add checklist item (comma-separated optional)…"));
        area.pack_start(&check_e, false, false, 0);

        dialog.show_all();
        if dialog.run() == gtk::ResponseType::Accept {
            let body_txt = body_tv
                .buffer()
                .and_then(|b| b.text(&b.start_iter(), &b.end_iter(), false))
                .map(|s| s.to_string())
                .unwrap_or_default();
            let mut checks = initial.checklist.clone();
            let extra = check_e.text().to_string();
            for part in extra.split(',').map(str::trim).filter(|s| !s.is_empty()) {
                checks.push(CheckItem {
                    id: new_id("chk"),
                    text: part.to_string(),
                    done: false,
                    updated_at: now_ms(),
                    deleted: false,
                });
            }
            let color = color_combo.active_id().map(|s| s.to_string()).unwrap_or_else(|| "default".into());
            let saved = {
                let mut s = self.hub.store.lock().unwrap();
                if is_new {
                    s.add_note(
                        &date_e.text(),
                        &head_e.text(),
                        &title_e.text(),
                        &body_txt,
                        &color,
                        pin_cb.is_active(),
                        checks,
                    )
                } else {
                    s.update_note(Note {
                        date: date_e.text().to_string(),
                        heading: head_e.text().to_string(),
                        title: title_e.text().to_string(),
                        body: body_txt,
                        color,
                        pinned: pin_cb.is_active(),
                        checklist: checks,
                        ..initial
                    })
                }
            };
            self.hub.broadcast_patch(&saved);
            self.refresh_all();
            self.show_toast(if is_new { "Sticky note saved & synced" } else { "Note updated" }, false);
        }
        dialog.close();
    }

    fn open_popout(self: &Rc<Self>, note_id: &str) {
        let Some(note) = self.hub.store.lock().unwrap().notes.iter().find(|n| n.id == note_id).cloned() else {
            return;
        };
        let win = gtk::Window::new(gtk::WindowType::Toplevel);
        win.set_title(&note.title);
        win.set_default_size(290, 290);
        win.set_keep_above(true);
        win.style_context().add_class("popout-window");
        let root = vbox(8);
        root.set_border_width(12);
        let head = hbox(6);
        head.pack_start(&label(&format!("#{} · {}", note.heading, short_date(&note.date)), &["accent-text"], 0.0), true, true, 0);
        let title_e = gtk::Entry::new();
        title_e.set_text(&note.title);
        let body_tv = gtk::TextView::new();
        body_tv.set_wrap_mode(gtk::WrapMode::WordChar);
        if let Some(buf) = body_tv.buffer() {
            buf.set_text(&note.body);
        }
        let save_b = btn("Save & sync", &["primary"]);
        {
            let (app, nid, te, tv) = (self.clone(), note.id.clone(), title_e.clone(), body_tv.clone());
            save_b.connect_clicked(move |_| {
                let body = tv.buffer().and_then(|b| b.text(&b.start_iter(), &b.end_iter(), false)).map(|s| s.to_string()).unwrap_or_default();
                let updated = {
                    let mut s = app.hub.store.lock().unwrap();
                    s.notes.iter().find(|x| x.id == nid).cloned().map(|mut n| {
                        n.title = te.text().to_string();
                        n.body = body;
                        s.update_note(n)
                    })
                };
                if let Some(n) = updated {
                    app.hub.broadcast_patch(&n);
                    app.refresh_all();
                }
            });
        }
        root.pack_start(&head, false, false, 0);
        root.pack_start(&title_e, false, false, 0);
        let sc = gtk::ScrolledWindow::new(None::<&gtk::Adjustment>, None::<&gtk::Adjustment>);
        sc.add(&body_tv);
        root.pack_start(&sc, true, true, 0);
        root.pack_start(&save_b, false, false, 0);
        win.add(&root);
        win.show_all();
    }
}

pub fn launch(start_date: Option<String>) {
    let app = gtk::Application::new(Some("org.dmon.Notes"), Default::default());
    app.connect_activate(move |gtk_app| {
        let store = Store::open();
        let initial_theme = theme::resolve_theme(&store.prefs.theme_choice);
        let sync_enabled = store.prefs.sync_enabled;
        let sync_port = store.prefs.sync_port;
        let hub = SyncHub::new(store, initial_theme.raw.clone());
        if sync_enabled {
            hub.start(sync_port);
        }

        let css = gtk::CssProvider::new();
        let _ = css.load_from_data(initial_theme.to_css().as_bytes());
        if let Some(screen) = gdk::Screen::default() {
            gtk::StyleContext::add_provider_for_screen(&screen, &css, gtk::STYLE_PROVIDER_PRIORITY_APPLICATION);
        }

        let window = gtk::ApplicationWindow::new(gtk_app);
        window.set_title("Dmon Notes");
        window.set_default_size(980, 720);
        window.set_size_request(480, 420);
        window.style_context().add_class("notes-window");
        let _ = window.set_icon_name(Some("org.dmon.Notes"));

        let root = hbox(0);

        // Sidebar
        let sidebar = vbox(10);
        sidebar.style_context().add_class("sidebar");
        sidebar.set_size_request(224, -1);

        let brand = hbox(10);
        let logo_area = gtk::DrawingArea::new();
        logo_area.set_size_request(30, 30);
        brand.pack_start(&logo_area, false, false, 0);
        brand.pack_start(&label("Dmon Notes", &["brand-title"], 0.0), true, true, 0);
        sidebar.pack_start(&brand, false, false, 0);

        let cal_box = vbox(6);
        cal_box.style_context().add_class("cal-card");
        sidebar.pack_start(&cal_box, false, false, 0);

        let nav_box = vbox(3);
        let nav_scroll = gtk::ScrolledWindow::new(None::<&gtk::Adjustment>, None::<&gtk::Adjustment>);
        nav_scroll.set_policy(gtk::PolicyType::Never, gtk::PolicyType::Automatic);
        nav_scroll.add(&nav_box);
        sidebar.pack_start(&nav_scroll, true, true, 0);

        let sync_pill = hbox(8);
        sync_pill.style_context().add_class("sync-pill");
        let sync_dot = gtk::Box::new(gtk::Orientation::Horizontal, 0);
        sync_dot.style_context().add_class("status-dot");
        sync_dot.set_valign(gtk::Align::Center);
        let sync_label = label("Starting…", &["muted"], 0.0);
        sync_label.set_ellipsize(gtk::pango::EllipsizeMode::End);
        sync_pill.pack_start(&sync_dot, false, false, 0);
        sync_pill.pack_start(&sync_label, true, true, 0);
        let sync_btn = gtk::EventBox::new();
        sync_btn.add(&sync_pill);
        sidebar.pack_start(&sync_btn, false, false, 0);

        // Main panel
        let main_col = vbox(0);
        main_col.set_hexpand(true);
        let top_bar = hbox(10);
        top_bar.set_border_width(14);
        let search_entry = gtk::SearchEntry::new();
        search_entry.set_placeholder_text(Some("Search notes…"));
        search_entry.set_width_chars(8);
        search_entry.set_hexpand(true);
        let new_btn = btn("+ New note", &["primary"]);
        top_bar.pack_start(&search_entry, true, true, 0);
        top_bar.pack_end(&new_btn, false, false, 0);
        main_col.pack_start(&top_bar, false, false, 0);

        let overlay = gtk::Overlay::new();
        let content_scroll = gtk::ScrolledWindow::new(None::<&gtk::Adjustment>, None::<&gtk::Adjustment>);
        content_scroll.set_policy(gtk::PolicyType::Never, gtk::PolicyType::Automatic);
        content_scroll.set_propagate_natural_width(false);
        content_scroll.set_min_content_width(220);
        content_scroll.set_hexpand(true);
        let content_box = vbox(12);
        content_box.set_hexpand(true);
        content_box.set_margin_start(18);
        content_box.set_margin_end(18);
        content_box.set_margin_bottom(28);
        content_scroll.add(&content_box);
        overlay.add(&content_scroll);

        // Toast bar
        let toast_bar = hbox(12);
        toast_bar.style_context().add_class("toast-bar");
        toast_bar.set_halign(gtk::Align::Center);
        toast_bar.set_valign(gtk::Align::End);
        toast_bar.set_margin_bottom(18);
        toast_bar.set_no_show_all(true);
        let toast_label = label("", &[], 0.0);
        let undo_btn = btn("Undo", &["primary"]);
        toast_bar.pack_start(&toast_label, false, false, 0);
        toast_bar.pack_end(&undo_btn, false, false, 0);
        toast_label.show();
        overlay.add_overlay(&toast_bar);

        main_col.pack_start(&overlay, true, true, 0);
        root.pack_start(&sidebar, false, false, 0);
        root.pack_start(&main_col, true, true, 0);
        window.add(&root);

        let init_date = start_date.clone().unwrap_or_else(today_iso);
        let (cy, cm, _) = parse_iso(&init_date).unwrap_or((2026, 12, 31));

        let state = Rc::new(App {
            hub,
            window: window.clone(),
            css,
            theme: RefCell::new(initial_theme),
            mode: RefCell::new(ViewMode::Date),
            selected_date: RefCell::new(init_date),
            heading_filter: RefCell::new(String::new()),
            search: RefCell::new(String::new()),
            cal_year: Cell::new(cy),
            cal_month: Cell::new(cm),
            last_deleted: RefCell::new(None),
            toast_text: RefCell::new(String::new()),
            toast_timer: RefCell::new(None),
            logo_area: logo_area.clone(),
            cal_box,
            nav_box,
            sync_pill,
            sync_dot,
            sync_label,
            content_box,
            last_cols: Cell::new(1),
            toast_bar,
            toast_label,
            undo_btn: undo_btn.clone(),
        });

        // Live theme-reactive logo draw callback
        {
            let app = state.clone();
            logo_area.connect_draw(move |w, cr| {
                let t = app.theme.borrow();
                theme::draw_logo(cr, w.allocated_width() as f64, w.allocated_height() as f64, &t);
                glib::Propagation::Proceed
            });
        }
        {
            let app = state.clone();
            sync_btn.connect_button_press_event(move |_, _| {
                *app.mode.borrow_mut() = ViewMode::Settings;
                app.refresh_all();
                glib::Propagation::Stop
            });
        }
        {
            let app = state.clone();
            search_entry.connect_search_changed(move |e| {
                *app.search.borrow_mut() = e.text().to_string();
                app.render_content();
            });
        }
        {
            let app = state.clone();
            new_btn.connect_clicked(move |_| {
                let d = app.selected_date.borrow().clone();
                let h = match &*app.mode.borrow() {
                    ViewMode::Heading(hh) => hh.clone(),
                    _ => "General".into(),
                };
                app.open_editor(Note {
                    id: String::new(),
                    date: d,
                    heading: h,
                    title: String::new(),
                    body: String::new(),
                    color: "default".into(),
                    pinned: false,
                    archived: false,
                    checklist: Vec::new(),
                    conflicts: Vec::new(),
                    rev: 1,
                    updated_by: String::new(),
                    created_at: 0,
                    updated_at: 0,
                });
            });
        }
        {
            let app = state.clone();
            undo_btn.connect_clicked(move |_| {
                let n = app.last_deleted.borrow_mut().take();
                if let Some(note) = n {
                    let restored = app.hub.store.lock().unwrap().restore_note(note);
                    app.hub.broadcast_patch(&restored);
                    app.toast_bar.set_visible(false);
                    app.refresh_all();
                }
            });
        }

        // Measure the real WINDOW width so GTK3 never clips content or buttons when tiled narrow!
        {
            let weak = Rc::downgrade(&state);
            window.connect_size_allocate(move |_, alloc| {
                let Some(app) = weak.upgrade() else { return };
                let want = if alloc.width() >= 900 { 2 } else { 1 };
                if app.last_cols.get() != want {
                    app.last_cols.set(want);
                    glib::idle_add_local_once({
                        let weak2 = Rc::downgrade(&app);
                        move || {
                            if let Some(a) = weak2.upgrade() {
                                a.render_content();
                            }
                        }
                    });
                }
            });
        }

        // Poll live sync updates & Dmon desktop theme token changes smoothly
        {
            let weak = Rc::downgrade(&state);
            glib::timeout_add_local(Duration::from_millis(800), move || {
                let Some(app) = weak.upgrade() else {
                    return glib::ControlFlow::Break;
                };
                if app.hub.dirty_ui.swap(false, Ordering::SeqCst) {
                    app.refresh_all();
                }
                let choice = app.hub.store.lock().unwrap().prefs.theme_choice.clone();
                if choice == "dmon" {
                    app.apply_theme();
                }
                glib::ControlFlow::Continue
            });
        }

        state.refresh_all();
        window.show_all();
    });
    app.run_with_args::<&str>(&[]);
}

fn hbox(spacing: i32) -> gtk::Box {
    gtk::Box::new(gtk::Orientation::Horizontal, spacing)
}

fn vbox(spacing: i32) -> gtk::Box {
    gtk::Box::new(gtk::Orientation::Vertical, spacing)
}

fn label(text: &str, classes: &[&str], xalign: f32) -> gtk::Label {
    let l = gtk::Label::new(Some(text));
    l.set_xalign(xalign);
    for c in classes {
        l.style_context().add_class(c);
    }
    l
}

fn btn(text: &str, classes: &[&str]) -> gtk::Button {
    let b = gtk::Button::with_label(text);
    for c in classes {
        b.style_context().add_class(c);
    }
    b
}

fn clear(container: &gtk::Box) {
    for child in container.children() {
        container.remove(&child);
    }
}
