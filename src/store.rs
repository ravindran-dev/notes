// SPDX-License-Identifier: MIT
//! Zero-data-loss v2 JSON note store with atomic writes, rolling backups,
//! soft tombstones, CRDT-style checklist merging, and conflict copy preservation.
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::net::UdpSocket;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

static ID_SEQ: AtomicU64 = AtomicU64::new(1);

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub fn new_id(prefix: &str) -> String {
    let seq = ID_SEQ.fetch_add(1, Ordering::Relaxed);
    format!("{prefix}-{}-{}-{seq}", now_ms(), std::process::id())
}

pub fn today_iso() -> String {
    unsafe {
        let mut t: libc::time_t = 0;
        libc::time(&mut t);
        let mut tm: libc::tm = std::mem::zeroed();
        libc::localtime_r(&t, &mut tm);
        format!("{:04}-{:02}-{:02}", tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday)
    }
}

pub fn date_offset(base: &str, days: i32) -> String {
    let (y, m, d) = parse_iso(base).unwrap_or_else(|| parse_iso(&today_iso()).unwrap());
    unsafe {
        let mut tm: libc::tm = std::mem::zeroed();
        tm.tm_year = y - 1900;
        tm.tm_mon = m as i32 - 1;
        tm.tm_mday = d as i32 + days;
        tm.tm_hour = 12;
        tm.tm_isdst = -1;
        libc::mktime(&mut tm);
        format!("{:04}-{:02}-{:02}", tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday)
    }
}

pub fn parse_iso(s: &str) -> Option<(i32, u32, u32)> {
    let mut parts = s.trim().split('-');
    let y: i32 = parts.next()?.parse().ok()?;
    let m: u32 = parts.next()?.parse().ok()?;
    let d: u32 = parts.next()?.parse().ok()?;
    if (1..=12).contains(&m) && (1..=31).contains(&d) {
        Some((y, m, d))
    } else {
        None
    }
}

pub fn normalize_date(s: &str) -> String {
    match parse_iso(s) {
        Some((y, m, d)) => format!("{y:04}-{m:02}-{d:02}"),
        None => today_iso(),
    }
}

pub fn weekday_mon0(y: i32, m: u32, d: u32) -> usize {
    unsafe {
        let mut tm: libc::tm = std::mem::zeroed();
        tm.tm_year = y - 1900;
        tm.tm_mon = m as i32 - 1;
        tm.tm_mday = d as i32;
        tm.tm_hour = 12;
        tm.tm_isdst = -1;
        libc::mktime(&mut tm);
        ((tm.tm_wday + 6) % 7) as usize
    }
}

pub fn days_in_month(y: i32, m: u32) -> u32 {
    let leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0;
    match m {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if leap => 29,
        _ => 28,
    }
}

pub fn month_name(m: u32) -> &'static str {
    match m {
        1 => "January",
        2 => "February",
        3 => "March",
        4 => "April",
        5 => "May",
        6 => "June",
        7 => "July",
        8 => "August",
        9 => "September",
        10 => "October",
        11 => "November",
        _ => "December",
    }
}

pub fn short_date(iso: &str) -> String {
    if iso == today_iso() {
        return "Today".into();
    }
    if let Some((_, m, d)) = parse_iso(iso) {
        let mon = &month_name(m)[..3];
        return format!("{mon} {d}");
    }
    iso.into()
}

pub fn long_date(iso: &str) -> String {
    if iso == today_iso() {
        return "Today's notes.".into();
    }
    if let Some((y, m, d)) = parse_iso(iso) {
        return format!("{} {d}, {y}.", month_name(m));
    }
    iso.into()
}

fn content_hash(title: &str, body: &str) -> String {
    // Fast deterministic 64-bit FNV-1a hex digest for conflict deduplication
    let mut h: u64 = 0xcbf29ce484222325;
    for b in title.trim().bytes().chain(std::iter::once(0x1f)).chain(body.bytes()) {
        h ^= b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    format!("{h:016x}")
}

fn default_rev() -> i64 {
    1
}
fn default_heading() -> String {
    "General".into()
}
fn default_color() -> String {
    "default".into()
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct CheckItem {
    pub id: String,
    pub text: String,
    #[serde(default)]
    pub done: bool,
    #[serde(default, rename = "updatedAt")]
    pub updated_at: i64,
    #[serde(default)]
    pub deleted: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct ConflictCopy {
    pub id: String,
    #[serde(default)]
    pub hash: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub body: String,
    #[serde(default, rename = "savedAt")]
    pub saved_at: i64,
    #[serde(default)]
    pub device: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Note {
    pub id: String,
    pub date: String,
    #[serde(default = "default_heading")]
    pub heading: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub body: String,
    #[serde(default = "default_color")]
    pub color: String,
    #[serde(default)]
    pub pinned: bool,
    #[serde(default)]
    pub archived: bool,
    #[serde(default)]
    pub checklist: Vec<CheckItem>,
    #[serde(default)]
    pub conflicts: Vec<ConflictCopy>,
    #[serde(default = "default_rev")]
    pub rev: i64,
    #[serde(default, rename = "updatedBy")]
    pub updated_by: String,
    #[serde(default, rename = "createdAt")]
    pub created_at: i64,
    #[serde(default, rename = "updatedAt")]
    pub updated_at: i64,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Tombstone {
    #[serde(default)]
    pub at: i64,
    #[serde(default)]
    pub rev: i64,
    #[serde(default)]
    pub by: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Prefs {
    #[serde(default, rename = "deviceId")]
    pub device_id: String,
    #[serde(default = "default_theme_choice", rename = "themeChoice")]
    pub theme_choice: String,
    #[serde(default = "default_true", rename = "syncEnabled")]
    pub sync_enabled: bool,
    #[serde(default = "default_port", rename = "syncPort")]
    pub sync_port: u16,
    #[serde(default, rename = "syncPin")]
    pub sync_pin: String,
}

fn default_theme_choice() -> String {
    "dmon".into()
}
fn default_true() -> bool {
    true
}
fn default_port() -> u16 {
    47821
}

impl Default for Prefs {
    fn default() -> Self {
        Self {
            device_id: format!("desk-{}", &new_id("id")[3..15.min(new_id("id").len())]),
            theme_choice: "dmon".into(),
            sync_enabled: true,
            sync_port: 47821,
            sync_pin: random_pin(),
        }
    }
}

pub fn random_pin() -> String {
    let n = (now_ms() as u64 ^ (std::process::id() as u64).rotate_left(17)) % 900_000 + 100_000;
    format!("{n:06}")
}

pub fn hostname() -> String {
    let mut buf = [0u8; 128];
    let ok = unsafe { libc::gethostname(buf.as_mut_ptr() as *mut libc::c_char, buf.len()) };
    if ok == 0 {
        let len = buf.iter().position(|&b| b == 0).unwrap_or(buf.len());
        let s = String::from_utf8_lossy(&buf[..len]).trim().to_string();
        if !s.is_empty() {
            return s;
        }
    }
    "Dmon Desktop".into()
}

pub fn local_lan_ip() -> String {
    if let Ok(sock) = UdpSocket::bind("0.0.0.0:0")
        && sock.connect("192.168.1.1:80").is_ok()
        && let Ok(addr) = sock.local_addr()
        && !addr.ip().is_loopback()
    {
        return addr.ip().to_string();
    }
    "127.0.0.1".into()
}

pub fn data_dir() -> PathBuf {
    if let Ok(xdg) = std::env::var("XDG_DATA_HOME")
        && !xdg.is_empty()
    {
        return PathBuf::from(xdg).join("dmon-notes");
    }
    let home = std::env::var("HOME").unwrap_or_else(|_| "/tmp".into());
    PathBuf::from(home).join(".local/share/dmon-notes")
}

#[derive(Clone, Debug, Default)]
pub struct MergeStats {
    pub added: usize,
    pub updated: usize,
    pub deleted: usize,
    pub conflicts: usize,
    pub total: usize,
}

pub struct Store {
    pub data_path: PathBuf,
    pub prefs_path: PathBuf,
    pub backup_dir: PathBuf,
    pub device_name: String,
    pub prefs: Prefs,
    pub headings: Vec<String>,
    pub notes: Vec<Note>,
    pub tombstones: BTreeMap<String, Tombstone>,
    pub updated_at: i64,
}

impl Store {
    pub fn open() -> Self {
        let dir = data_dir();
        let _ = fs::create_dir_all(&dir);
        let data_path = dir.join("notes.json");
        let prefs_path = dir.join("prefs.json");
        let backup_dir = dir.join("backups");
        let prefs = load_prefs(&prefs_path);
        let mut store = Self {
            data_path,
            prefs_path,
            backup_dir,
            device_name: hostname(),
            prefs,
            headings: vec!["General".into(), "Work".into(), "Ideas".into(), "Errands".into()],
            notes: Vec::new(),
            tombstones: BTreeMap::new(),
            updated_at: now_ms(),
        };
        store.save_prefs();
        store.load();
        store
    }

    pub fn save_prefs(&self) {
        let _ = atomic_write(&self.prefs_path, &serde_json::to_string_pretty(&self.prefs).unwrap_or_default());
    }

    pub fn load(&mut self) {
        if !self.data_path.exists() {
            self.seed_defaults();
            return;
        }
        let parsed = fs::read_to_string(&self.data_path)
            .ok()
            .and_then(|s| serde_json::from_str::<Value>(&s).ok())
            .or_else(|| {
                let bak = self.data_path.with_extension("json.bak");
                fs::read_to_string(bak)
                    .ok()
                    .and_then(|s| serde_json::from_str::<Value>(&s).ok())
            });
        if let Some(val) = parsed {
            self.apply_payload_raw(&val);
        } else {
            self.seed_defaults();
        }
    }

    fn apply_payload_raw(&mut self, root: &Value) {
        self.updated_at = root.get("updatedAt").and_then(Value::as_i64).unwrap_or(now_ms());
        let mut hs = Vec::new();
        if let Some(arr) = root.get("headings").and_then(Value::as_array) {
            for v in arr {
                if let Some(s) = v.as_str() {
                    let clean = s.trim();
                    if !clean.is_empty() && !hs.iter().any(|x: &String| x.eq_ignore_ascii_case(clean)) {
                        hs.push(clean.to_string());
                    }
                }
            }
        }
        if hs.is_empty() {
            hs.push("General".into());
        }
        let mut notes = Vec::new();
        if let Some(arr) = root.get("notes").and_then(Value::as_array) {
            for v in arr {
                if let Ok(mut n) = serde_json::from_value::<Note>(v.clone()) {
                    if n.id.is_empty() {
                        n.id = new_id("note");
                    }
                    n.date = normalize_date(&n.date);
                    if n.heading.trim().is_empty() {
                        n.heading = "General".into();
                    }
                    if !hs.iter().any(|x| x.eq_ignore_ascii_case(&n.heading)) {
                        hs.push(n.heading.clone());
                    }
                    notes.push(n);
                }
            }
        }
        self.tombstones.clear();
        if let Some(obj) = root.get("tombstones").and_then(Value::as_object) {
            for (k, v) in obj {
                let t = if let Ok(tb) = serde_json::from_value::<Tombstone>(v.clone()) {
                    tb
                } else {
                    Tombstone { at: v.as_i64().unwrap_or(0), rev: 0, by: String::new() }
                };
                self.tombstones.insert(k.clone(), t);
            }
        }
        self.headings = hs;
        self.notes = notes;
        self.sort_notes();
    }

    fn seed_defaults(&mut self) {
        let ts = now_ms();
        let today = today_iso();
        let tomorrow = date_offset(&today, 1);
        self.headings = vec!["General".into(), "Work".into(), "Ideas".into(), "Errands".into()];
        self.notes = vec![
            Note {
                id: new_id("note"),
                date: today.clone(),
                heading: "General".into(),
                title: "Welcome to Dmon Notes".into(),
                body: "Organize sticky notes by date and heading.\n\nPowered by Rust with live full-duplex Wi-Fi sync to your Android phone.".into(),
                color: "lime".into(),
                pinned: true,
                archived: false,
                checklist: Vec::new(),
                conflicts: Vec::new(),
                rev: 1,
                updated_by: self.prefs.device_id.clone(),
                created_at: ts,
                updated_at: ts,
            },
            Note {
                id: new_id("note"),
                date: today,
                heading: "Work".into(),
                title: "Today's checklist".into(),
                body: "Track bite-sized tasks right inside a sticky note.".into(),
                color: "blue".into(),
                pinned: false,
                archived: false,
                checklist: vec![
                    CheckItem { id: new_id("chk"), text: "Review daily notes & headings".into(), done: true, updated_at: ts, deleted: false },
                    CheckItem { id: new_id("chk"), text: "Connect phone for live full-duplex sync".into(), done: false, updated_at: ts, deleted: false },
                ],
                conflicts: Vec::new(),
                rev: 1,
                updated_by: self.prefs.device_id.clone(),
                created_at: ts,
                updated_at: ts,
            },
            Note {
                id: new_id("note"),
                date: tomorrow,
                heading: "Ideas".into(),
                title: "Upcoming sketch".into(),
                body: "Notes filed for future dates stay tucked under their date in the calendar.".into(),
                color: "violet".into(),
                pinned: false,
                archived: false,
                checklist: Vec::new(),
                conflicts: Vec::new(),
                rev: 1,
                updated_by: self.prefs.device_id.clone(),
                created_at: ts,
                updated_at: ts,
            },
        ];
        self.save(false);
    }

    pub fn sort_notes(&mut self) {
        self.notes.sort_by(|a, b| {
            b.pinned
                .cmp(&a.pinned)
                .then_with(|| b.date.cmp(&a.date))
                .then_with(|| b.updated_at.cmp(&a.updated_at))
        });
    }

    pub fn to_json(&self) -> Value {
        json!({
            "version": 2,
            "deviceId": self.prefs.device_id,
            "deviceName": self.device_name,
            "updatedAt": self.updated_at,
            "headings": self.headings,
            "notes": self.notes,
            "tombstones": self.tombstones,
        })
    }

    fn backup(&self) {
        if !self.data_path.exists() {
            return;
        }
        let _ = fs::copy(&self.data_path, self.data_path.with_extension("json.bak"));
        let _ = fs::create_dir_all(&self.backup_dir);
        let daily = self.backup_dir.join(format!("notes-{}.json", today_iso()));
        if !daily.exists() {
            let _ = fs::copy(&self.data_path, daily);
        }
        if let Ok(entries) = fs::read_dir(&self.backup_dir) {
            let mut files: Vec<PathBuf> = entries
                .flatten()
                .map(|e| e.path())
                .filter(|p| p.file_name().and_then(|n| n.to_str()).is_some_and(|n| n.starts_with("notes-")))
                .collect();
            files.sort();
            while files.len() > 7 {
                let old = files.remove(0);
                let _ = fs::remove_file(old);
            }
        }
    }

    pub fn save(&mut self, with_backup: bool) {
        if with_backup {
            self.backup();
        }
        self.updated_at = now_ms();
        let body = serde_json::to_string_pretty(&self.to_json()).unwrap_or_default();
        let _ = atomic_write(&self.data_path, &body);
    }

    pub fn date_counts(&self) -> HashMap<String, usize> {
        let mut map = HashMap::new();
        for n in &self.notes {
            if !n.archived {
                *map.entry(n.date.clone()).or_insert(0) += 1;
            }
        }
        map
    }

    pub fn add_note(&mut self, date: &str, heading: &str, title: &str, body: &str, color: &str, pinned: bool, checklist: Vec<CheckItem>) -> Note {
        let h = heading.trim();
        let h = if h.is_empty() { "General" } else { h };
        let resolved_h = self
            .headings
            .iter()
            .find(|x| x.eq_ignore_ascii_case(h))
            .cloned()
            .unwrap_or_else(|| {
                self.headings.push(h.to_string());
                h.to_string()
            });
        let ts = now_ms();
        let n = Note {
            id: new_id("note"),
            date: normalize_date(date),
            heading: resolved_h,
            title: title.trim().to_string(),
            body: body.to_string(),
            color: if color.is_empty() { "default" } else { color }.to_string(),
            pinned,
            archived: false,
            checklist,
            conflicts: Vec::new(),
            rev: 1,
            updated_by: self.prefs.device_id.clone(),
            created_at: ts,
            updated_at: ts,
        };
        self.notes.insert(0, n.clone());
        self.tombstones.remove(&n.id);
        self.sort_notes();
        self.save(false);
        n
    }

    pub fn quick_capture(&mut self, date: &str, default_heading: &str, raw: &str) -> Option<Note> {
        let mut text = raw.trim().to_string();
        if text.is_empty() {
            return None;
        }
        let mut heading = if default_heading.trim().is_empty() {
            "General".to_string()
        } else {
            default_heading.trim().to_string()
        };
        if text.starts_with('#')
            && let Some(sp) = text.find(' ')
            && sp > 1
        {
            heading = text[1..sp].trim().to_string();
            text = text[sp + 1..].trim().to_string();
        }
        if text.is_empty() {
            return None;
        }
        let ts = now_ms();
        if let Some(item) = text.strip_prefix("- [ ] ").or_else(|| text.strip_prefix("[ ] ")) {
            let clean = item.trim();
            return Some(self.add_note(
                date,
                &heading,
                clean,
                "",
                "default",
                false,
                vec![CheckItem {
                    id: new_id("chk"),
                    text: clean.to_string(),
                    done: false,
                    updated_at: ts,
                    deleted: false,
                }],
            ));
        }
        let (title, body) = if let Some(nl) = text.find('\n') {
            (text[..nl].trim().to_string(), text[nl + 1..].trim().to_string())
        } else if text.chars().count() <= 54 {
            (text, String::new())
        } else {
            let head: String = text.chars().take(48).collect();
            (format!("{}...", head.trim()), text)
        };
        Some(self.add_note(date, &heading, &title, &body, "default", false, Vec::new()))
    }

    pub fn update_note(&mut self, mut note: Note) -> Note {
        note.date = normalize_date(&note.date);
        if note.heading.trim().is_empty() {
            note.heading = "General".into();
        }
        if !self.headings.iter().any(|h| h.eq_ignore_ascii_case(&note.heading)) {
            self.headings.push(note.heading.clone());
        }
        note.rev += 1;
        note.updated_by = self.prefs.device_id.clone();
        note.updated_at = now_ms();
        if let Some(slot) = self.notes.iter_mut().find(|n| n.id == note.id) {
            *slot = note.clone();
        } else {
            self.notes.insert(0, note.clone());
        }
        self.sort_notes();
        self.save(false);
        note
    }

    pub fn delete_note(&mut self, id: &str) -> Option<(Note, Tombstone)> {
        let pos = self.notes.iter().position(|n| n.id == id)?;
        let note = self.notes.remove(pos);
        let ts = now_ms();
        let tomb = Tombstone {
            at: ts,
            rev: note.rev + 1,
            by: self.prefs.device_id.clone(),
        };
        self.tombstones.insert(id.to_string(), tomb.clone());
        self.save(true);
        Some((note, tomb))
    }

    pub fn restore_note(&mut self, mut note: Note) -> Note {
        self.tombstones.remove(&note.id);
        note.rev += 1;
        note.updated_by = self.prefs.device_id.clone();
        note.updated_at = now_ms();
        self.notes.retain(|n| n.id != note.id);
        self.notes.insert(0, note.clone());
        self.sort_notes();
        self.save(false);
        note
    }

    pub fn add_heading(&mut self, name: &str) -> bool {
        let clean = name.trim();
        if clean.is_empty() || self.headings.iter().any(|h| h.eq_ignore_ascii_case(clean)) {
            return false;
        }
        self.headings.push(clean.to_string());
        self.save(false);
        true
    }

    pub fn rename_heading(&mut self, old: &str, new_name: &str) -> Vec<Note> {
        let clean = new_name.trim();
        if clean.is_empty() {
            return Vec::new();
        }
        for h in &mut self.headings {
            if h.eq_ignore_ascii_case(old) {
                *h = clean.to_string();
            }
        }
        let ts = now_ms();
        let mut changed = Vec::new();
        for n in &mut self.notes {
            if n.heading.eq_ignore_ascii_case(old) {
                n.heading = clean.to_string();
                n.rev += 1;
                n.updated_by = self.prefs.device_id.clone();
                n.updated_at = ts;
                changed.push(n.clone());
            }
        }
        self.save(true);
        changed
    }

    pub fn merge_checklists(local: &[CheckItem], remote: &[CheckItem]) -> Vec<CheckItem> {
        let mut order = Vec::new();
        let mut map: HashMap<String, CheckItem> = HashMap::new();
        for item in local.iter().chain(remote.iter()) {
            if item.id.is_empty() {
                continue;
            }
            if let Some(cur) = map.get(&item.id) {
                if item.updated_at > cur.updated_at {
                    map.insert(item.id.clone(), item.clone());
                }
            } else {
                order.push(item.id.clone());
                map.insert(item.id.clone(), item.clone());
            }
        }
        order.into_iter().filter_map(|id| map.remove(&id)).collect()
    }

    fn merge_pair(local: &Note, remote: &Note) -> (Note, bool) {
        let lh = content_hash(&local.title, &local.body);
        let rh = content_hash(&remote.title, &remote.body);
        if local.updated_at == remote.updated_at && local.rev == remote.rev && lh == rh {
            let mut out = local.clone();
            out.checklist = Self::merge_checklists(&local.checklist, &remote.checklist);
            return (out, false);
        }
        let diff_authors = !local.updated_by.is_empty()
            && !remote.updated_by.is_empty()
            && local.updated_by != remote.updated_by;
        let concurrent = lh != rh
            && diff_authors
            && (local.rev == remote.rev || (local.updated_at - remote.updated_at).abs() < 5 * 60 * 1000);
        let remote_wins = (remote.rev > local.rev)
            || (remote.rev == local.rev && remote.updated_at > local.updated_at)
            || (remote.rev == local.rev && remote.updated_at == local.updated_at && remote.updated_by > local.updated_by);

        let mut conflicts: BTreeMap<String, ConflictCopy> = BTreeMap::new();
        for cf in local.conflicts.iter().chain(remote.conflicts.iter()) {
            conflicts.insert(cf.id.clone(), cf.clone());
        }
        let (mut winner, loser) = if remote_wins {
            (remote.clone(), local)
        } else {
            (local.clone(), remote)
        };
        let mut made_conflict = false;
        if concurrent {
            let loser_hash = content_hash(&loser.title, &loser.body);
            if !conflicts.values().any(|c| c.hash == loser_hash) && (!loser.title.is_empty() || !loser.body.is_empty()) {
                let copy = ConflictCopy {
                    id: new_id("cf"),
                    hash: loser_hash,
                    title: loser.title.clone(),
                    body: loser.body.clone(),
                    saved_at: loser.updated_at,
                    device: loser.updated_by.clone(),
                };
                conflicts.insert(copy.id.clone(), copy);
                made_conflict = true;
            }
        }
        winner.date = normalize_date(&winner.date);
        winner.checklist = Self::merge_checklists(&local.checklist, &remote.checklist);
        winner.conflicts = conflicts.into_values().collect();
        winner.rev = local.rev.max(remote.rev);
        (winner, made_conflict)
    }

    pub fn merge_single(&mut self, incoming: Note) -> (Note, bool) {
        if let Some(t) = self.tombstones.get(&incoming.id)
            && t.at > incoming.updated_at
        {
            return (incoming, false);
        }
        if !self.headings.iter().any(|h| h.eq_ignore_ascii_case(&incoming.heading)) {
            self.headings.push(incoming.heading.clone());
        }
        let (res, cf) = if let Some(cur) = self.notes.iter_mut().find(|n| n.id == incoming.id) {
            let (merged, cf) = Self::merge_pair(cur, &incoming);
            *cur = merged.clone();
            (merged, cf)
        } else {
            self.notes.insert(0, incoming.clone());
            (incoming, false)
        };
        self.tombstones.remove(&res.id);
        self.sort_notes();
        self.save(true);
        (res, cf)
    }

    pub fn apply_remote_delete(&mut self, id: &str, at: i64, by: &str, rev: i64) -> bool {
        if id.is_empty() {
            return false;
        }
        let update_tomb = self.tombstones.get(id).is_none_or(|t| at >= t.at);
        if update_tomb {
            self.tombstones.insert(id.to_string(), Tombstone { at, rev, by: by.to_string() });
        }
        let before = self.notes.len();
        self.notes.retain(|n| !(n.id == id && at > n.updated_at));
        let removed = self.notes.len() != before;
        self.save(removed);
        removed
    }

    pub fn merge_payload(&mut self, incoming: &Value) -> MergeStats {
        let mut stats = MergeStats::default();
        if let Some(arr) = incoming.get("headings").and_then(Value::as_array) {
            for v in arr {
                if let Some(h) = v.as_str() {
                    let clean = h.trim();
                    if !clean.is_empty() && !self.headings.iter().any(|x| x.eq_ignore_ascii_case(clean)) {
                        self.headings.push(clean.to_string());
                    }
                }
            }
        }
        if let Some(obj) = incoming.get("tombstones").and_then(Value::as_object) {
            for (k, v) in obj {
                let tb = serde_json::from_value::<Tombstone>(v.clone()).unwrap_or(Tombstone {
                    at: v.as_i64().unwrap_or(0),
                    rev: 0,
                    by: String::new(),
                });
                if self.tombstones.get(k).is_none_or(|old| tb.at > old.at) {
                    self.tombstones.insert(k.clone(), tb);
                }
            }
        }
        let mut map: BTreeMap<String, Note> = self.notes.iter().cloned().map(|n| (n.id.clone(), n)).collect();
        if let Some(arr) = incoming.get("notes").and_then(Value::as_array) {
            for v in arr {
                let Ok(mut inc) = serde_json::from_value::<Note>(v.clone()) else { continue };
                if inc.id.is_empty() {
                    continue;
                }
                if self.tombstones.get(&inc.id).is_some_and(|t| t.at > inc.updated_at) {
                    continue;
                }
                inc.date = normalize_date(&inc.date);
                if inc.heading.trim().is_empty() {
                    inc.heading = "General".into();
                }
                if !self.headings.iter().any(|h| h.eq_ignore_ascii_case(&inc.heading)) {
                    self.headings.push(inc.heading.clone());
                }
                if let Some(existing) = map.get(&inc.id) {
                    let (merged, cf) = Self::merge_pair(existing, &inc);
                    if merged != *existing {
                        map.insert(inc.id.clone(), merged);
                        self.tombstones.remove(&inc.id);
                        stats.updated += 1;
                        if cf {
                            stats.conflicts += 1;
                        }
                    }
                } else {
                    self.tombstones.remove(&inc.id);
                    map.insert(inc.id.clone(), inc);
                    stats.added += 1;
                }
            }
        }
        let doomed: Vec<String> = self
            .tombstones
            .iter()
            .filter_map(|(id, t)| {
                map.get(id).and_then(|n| (t.at > n.updated_at).then(|| id.clone()))
            })
            .collect();
        for id in doomed {
            map.remove(&id);
            stats.deleted += 1;
        }
        self.notes = map.into_values().collect();
        self.sort_notes();
        stats.total = self.notes.len();
        self.save(stats.added + stats.updated + stats.deleted > 0);
        stats
    }

    pub fn format_plain(&self, id: &str) -> String {
        let Some(n) = self.notes.iter().find(|n| n.id == id) else { return String::new() };
        let mut out = String::new();
        if !n.title.trim().is_empty() {
            out.push_str(n.title.trim());
            out.push('\n');
        }
        out.push_str(&format!("{} · #{}\n", n.date, n.heading));
        if !n.body.trim().is_empty() {
            out.push_str(&format!("\n{}\n", n.body.trim()));
        }
        let checks: Vec<_> = n.checklist.iter().filter(|c| !c.deleted).collect();
        if !checks.is_empty() {
            out.push('\n');
            for c in checks {
                out.push_str(&format!("- [{}] {}\n", if c.done { "x" } else { " " }, c.text));
            }
        }
        out.trim().to_string()
    }

    pub fn export_markdown(&self, path: &Path) -> Result<(), String> {
        let mut grouped: BTreeMap<String, BTreeMap<String, Vec<&Note>>> = BTreeMap::new();
        for n in &self.notes {
            if n.archived {
                continue;
            }
            grouped
                .entry(n.date.clone())
                .or_default()
                .entry(n.heading.clone())
                .or_default()
                .push(n);
        }
        let mut out = String::from("# Dmon Notes\n\n");
        for (date, by_h) in grouped.iter().rev() {
            out.push_str(&format!("## {date}\n\n"));
            for (h, items) in by_h {
                out.push_str(&format!("### {h}\n\n"));
                for n in items {
                    if !n.title.is_empty() {
                        out.push_str(&format!("#### {}{}\n\n", if n.pinned { "★ " } else { "" }, n.title));
                    }
                    if !n.body.trim().is_empty() {
                        out.push_str(&format!("{}\n\n", n.body.trim()));
                    }
                    let mut wrote = false;
                    for c in n.checklist.iter().filter(|c| !c.deleted) {
                        out.push_str(&format!("- [{}] {}\n", if c.done { "x" } else { " " }, c.text));
                        wrote = true;
                    }
                    if wrote {
                        out.push('\n');
                    }
                }
            }
        }
        atomic_write(path, &out)
    }

    pub fn export_json(&self, path: &Path) -> Result<(), String> {
        let body = serde_json::to_string_pretty(&self.to_json()).map_err(|e| e.to_string())?;
        atomic_write(path, &body)
    }
}

fn load_prefs(path: &Path) -> Prefs {
    if let Ok(raw) = fs::read_to_string(path)
        && let Ok(mut p) = serde_json::from_str::<Prefs>(&raw)
    {
        if p.device_id.is_empty() {
            p.device_id = format!("desk-{}", &new_id("id")[3..15.min(new_id("id").len())]);
        }
        if p.sync_pin.is_empty() {
            p.sync_pin = random_pin();
        }
        return p;
    }
    Prefs::default()
}

pub fn atomic_write(path: &Path, content: &str) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, content).map_err(|e| e.to_string())?;
    fs::rename(&tmp, path).map_err(|e| e.to_string())
}
