// SPDX-License-Identifier: MIT
//! Command-line interface for `dmon-notes --cli`.
use crate::store::{Store, data_dir, today_iso};
use serde_json::{Value, json};
use std::fs;
use std::path::Path;

pub fn run(args: &[String]) -> i32 {
    if args.is_empty() || args[0] == "--help" || args[0] == "-h" {
        println!(
            "Usage: dmon-notes-cli <command> [options]\n\n\
             Commands:\n\
               today [--json]\n\
               list [--date YYYY-MM-DD] [--heading NAME] [--json]\n\
               add [--date D] [--heading H] [--title T] <text>\n\
               headings [--json]\n\
               export <file.json|file.md>\n\
               status [--json]"
        );
        return 0;
    }

    let cmd = args[0].as_str();
    let wants_json = args.iter().any(|a| a == "--json");
    let opt = |flag: &str| -> Option<String> {
        let i = args.iter().position(|a| a == flag)?;
        args.get(i + 1).cloned()
    };

    let mut store = Store::open();
    match cmd {
        "headings" => {
            if wants_json {
                println!("{}", serde_json::to_string(&store.headings).unwrap());
            } else {
                for h in &store.headings {
                    println!("{h}");
                }
            }
            0
        }
        "today" | "list" => {
            let date_filter = if cmd == "today" { Some(today_iso()) } else { opt("--date") };
            let heading_filter = opt("--heading");
            let items: Vec<_> = store
                .notes
                .iter()
                .filter(|n| {
                    !n.archived
                        && date_filter.as_deref().is_none_or(|d| n.date == d)
                        && heading_filter.as_deref().is_none_or(|h| n.heading.eq_ignore_ascii_case(h))
                })
                .collect();
            if wants_json {
                println!("{}", serde_json::to_string(&items).unwrap());
            } else if items.is_empty() {
                println!("No notes found.");
            } else {
                for n in items {
                    let star = if n.pinned { "* " } else { "- " };
                    let text = if n.title.is_empty() { &n.body } else { &n.title };
                    println!("{star}[{} · #{}] {text}", n.date, n.heading);
                }
            }
            0
        }
        "add" => {
            let date = opt("--date").unwrap_or_else(today_iso);
            let heading = opt("--heading").unwrap_or_else(|| "General".into());
            let title = opt("--title");
            let mut parts = Vec::new();
            let mut i = 1;
            while i < args.len() {
                match args[i].as_str() {
                    "--date" | "--heading" | "--title" => i += 2,
                    "--json" => i += 1,
                    s => {
                        parts.push(s);
                        i += 1;
                    }
                }
            }
            let text = parts.join(" ");
            let note = if let Some(t) = title {
                store.add_note(&date, &heading, &t, &text, "default", false, Vec::new())
            } else {
                match store.quick_capture(&date, &heading, &text) {
                    Some(n) => n,
                    None => {
                        eprintln!("Error: note text is required.");
                        return 1;
                    }
                }
            };
            if wants_json {
                println!("{}", serde_json::to_string(&note).unwrap());
            } else {
                println!("Added note {}", note.id);
            }
            0
        }
        "export" => {
            let Some(target) = args.get(1) else {
                eprintln!("Error: destination path required.");
                return 1;
            };
            let path = Path::new(target);
            let res = if target.ends_with(".md") {
                store.export_markdown(path)
            } else {
                store.export_json(path)
            };
            match res {
                Ok(()) => {
                    println!("Exported to {target}");
                    0
                }
                Err(e) => {
                    eprintln!("Export failed: {e}");
                    1
                }
            }
        }
        "status" => {
            let today_count = store.date_counts().get(&today_iso()).copied().unwrap_or(0);
            let live: Value = fs::read_to_string(data_dir().join("sync-status.json"))
                .ok()
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or(Value::Null);
            if wants_json {
                println!(
                    "{}",
                    json!({
                        "dataPath": store.data_path,
                        "noteCount": store.notes.len(),
                        "headingCount": store.headings.len(),
                        "todayCount": today_count,
                        "syncEnabled": store.prefs.sync_enabled,
                        "syncPort": store.prefs.sync_port,
                        "live": live,
                    })
                );
            } else {
                println!("Notes: {} ({today_count} today)\nStore: {}", store.notes.len(), store.data_path.display());
            }
            0
        }
        _ => {
            eprintln!("Unknown command: {cmd}");
            1
        }
    }
}
