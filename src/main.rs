// SPDX-License-Identifier: MIT
mod cli;
mod store;
mod sync;
mod theme;
mod ui;

use std::time::Duration;

fn run_daemon() {
    let store = store::Store::open();
    let port = store.prefs.sync_port;
    let choice = store.prefs.theme_choice.clone();
    let mut current_theme = theme::resolve_theme(&choice);
    let hub = sync::SyncHub::new(store, current_theme.raw.clone());
    hub.start(port);
    let mut last_notes_mtime = std::fs::metadata(store::data_dir().join("notes.json"))
        .and_then(|m| m.modified())
        .ok();
    loop {
        std::thread::sleep(Duration::from_secs(1));
        // Broadcast live Dmon theme changes to connected phones even without the GUI open.
        let choice = hub.store.lock().unwrap().prefs.theme_choice.clone();
        let next = theme::resolve_theme(&choice);
        if next.id != current_theme.id || next.raw != current_theme.raw {
            current_theme = next;
            hub.broadcast_theme(current_theme.raw.clone());
        }
        // Pick up notes edited in the GUI window and broadcast them live to phones.
        let mtime = std::fs::metadata(store::data_dir().join("notes.json"))
            .and_then(|m| m.modified())
            .ok();
        if mtime != last_notes_mtime {
            last_notes_mtime = mtime;
            if let Ok(raw) = std::fs::read_to_string(store::data_dir().join("notes.json"))
                && let Ok(val) = serde_json::from_str::<serde_json::Value>(&raw)
            {
                let stats = hub.store.lock().unwrap().merge_payload(&val);
                if stats.added + stats.updated + stats.deleted > 0 {
                    hub.broadcast_snapshot();
                }
            }
        }
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.first().map(String::as_str) {
        Some("--cli") => std::process::exit(cli::run(&args[1..])),
        Some("--daemon") => {
            run_daemon();
            return;
        }
        _ => {}
    }
    let mut start_date = None;
    let mut i = 0;
    while i < args.len() {
        if args[i] == "--date" && i + 1 < args.len() {
            start_date = Some(args[i + 1].clone());
            i += 2;
        } else {
            i += 1;
        }
    }
    ui::launch(start_date);
}
