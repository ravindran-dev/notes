// SPDX-License-Identifier: MIT
//! Full-duplex TCP NDJSON sync server (:47821) + UDP LAN auto-discovery (:47822)
//! + HTTP REST fallback + live theme broadcast.
use crate::store::{Note, Store, atomic_write, data_dir, now_ms};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream, UdpSocket};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

pub const DISCOVERY_PORT: u16 = 47822;

struct Peer {
    device_id: String,
    name: String,
    stream: TcpStream,
}

pub struct SyncHub {
    pub store: Arc<Mutex<Store>>,
    pub status: Arc<Mutex<String>>,
    peers: Arc<Mutex<Vec<Peer>>>,
    last_notify: Arc<Mutex<HashMap<String, i64>>>,
    pub active_theme: Arc<Mutex<Value>>,
    pub dirty_ui: Arc<AtomicBool>,
    pub stop_flag: Arc<AtomicBool>,
    port: u16,
}

impl SyncHub {
    pub fn new(store: Store, initial_theme: Value) -> Arc<Self> {
        let port = store.prefs.sync_port;
        Arc::new(Self {
            store: Arc::new(Mutex::new(store)),
            status: Arc::new(Mutex::new("Off".into())),
            peers: Arc::new(Mutex::new(Vec::new())),
            last_notify: Arc::new(Mutex::new(HashMap::new())),
            active_theme: Arc::new(Mutex::new(initial_theme)),
            dirty_ui: Arc::new(AtomicBool::new(false)),
            stop_flag: Arc::new(AtomicBool::new(false)),
            port,
        })
    }

    pub fn is_live(&self) -> bool {
        !self.peers.lock().unwrap().is_empty()
    }

    pub fn start(self: &Arc<Self>, port: u16) {
        self.stop_flag.store(false, Ordering::SeqCst);
        let addr = format!("0.0.0.0:{port}");
        let Ok(listener) = TcpListener::bind(&addr) else {
            // If the background daemon already owns the port, keep its status intact.
            let msg = if let Ok(raw) = std::fs::read_to_string(data_dir().join("sync-status.json"))
                && let Ok(v) = serde_json::from_str::<Value>(&raw)
                && v.get("listening").and_then(Value::as_bool) == Some(true)
            {
                v.get("status")
                    .and_then(Value::as_str)
                    .unwrap_or("Sync daemon active")
                    .to_string()
            } else {
                format!("Port {port} busy")
            };
            *self.status.lock().unwrap() = msg;
            return;
        };
        *self.status.lock().unwrap() = format!("Ready on port {port}");
        self.write_status_file(true, port);

        // TCP accept loop (supports both persistent full-duplex NDJSON and HTTP REST)
        let hub = self.clone();
        thread::spawn(move || {
            let _ = listener.set_nonblocking(true);
            while !hub.stop_flag.load(Ordering::SeqCst) {
                match listener.accept() {
                    Ok((stream, _)) => {
                        let _ = stream.set_nodelay(true);
                        let _ = stream.set_nonblocking(false);
                        let h = hub.clone();
                        thread::spawn(move || h.handle_client(stream));
                    }
                    Err(ref e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(20));
                    }
                    Err(_) => thread::sleep(Duration::from_millis(80)),
                }
            }
        });

        // UDP LAN discovery responder + fast beacon (1s when idle, 4s when live)
        let hub_udp = self.clone();
        thread::spawn(move || {
            let Ok(udp) = UdpSocket::bind(("0.0.0.0", DISCOVERY_PORT)) else {
                return;
            };
            let _ = udp.set_broadcast(true);
            let _ = udp.set_read_timeout(Some(Duration::from_millis(250)));
            let mut last_beacon = 0i64;
            let mut buf = [0u8; 1024];
            while !hub_udp.stop_flag.load(Ordering::SeqCst) {
                let (dev_id, dev_name) = {
                    let s = hub_udp.store.lock().unwrap();
                    (s.prefs.device_id.clone(), s.device_name.clone())
                };
                let beacon = json!({
                    "app": "dmon-notes",
                    "protocol": 2,
                    "port": port,
                    "deviceId": dev_id,
                    "deviceName": dev_name
                })
                .to_string();
                let now = now_ms();
                let interval = if hub_udp.is_live() { 4000 } else { 1000 };
                if now - last_beacon > interval {
                    last_beacon = now;
                    let _ = udp.send_to(beacon.as_bytes(), ("255.255.255.255", DISCOVERY_PORT));
                    // Also unicast directly to default gateway(s): when connected to a phone
                    // hotspot, the gateway IP IS the phone (bypasses broadcast filtering).
                    for gw in default_gateways() {
                        let _ = udp.send_to(beacon.as_bytes(), (gw.as_str(), DISCOVERY_PORT));
                    }
                }
                if let Ok((n, src)) = udp.recv_from(&mut buf)
                    && String::from_utf8_lossy(&buf[..n]).contains("DMON_NOTES_DISCOVER")
                {
                    let _ = udp.send_to(beacon.as_bytes(), src);
                }
            }
        });
    }

    pub fn stop(&self) {
        self.stop_flag.store(true, Ordering::SeqCst);
        let mut peers = self.peers.lock().unwrap();
        for p in peers.drain(..) {
            let _ = p.stream.shutdown(Shutdown::Both);
        }
        *self.status.lock().unwrap() = "Off".into();
        self.write_status_file(false, self.port);
    }

    pub fn write_status_file(&self, listening: bool, port: u16) {
        let status = self.status.lock().unwrap().clone();
        let duplex = self.is_live();
        let obj = json!({
            "listening": listening,
            "port": port,
            "duplex": duplex,
            "status": status,
            "updatedAt": now_ms(),
        });
        let _ = atomic_write(&data_dir().join("sync-status.json"), &obj.to_string());
    }

    fn update_status(&self) {
        let names: Vec<String> = self.peers.lock().unwrap().iter().map(|p| p.name.clone()).collect();
        let port = self.store.lock().unwrap().prefs.sync_port;
        let label = if names.is_empty() {
            if self.stop_flag.load(Ordering::SeqCst) {
                "Off".into()
            } else {
                format!("Ready on port {port}")
            }
        } else {
            format!("Live · {}", names.join(", "))
        };
        *self.status.lock().unwrap() = label;
        self.write_status_file(!self.stop_flag.load(Ordering::SeqCst), port);
        self.dirty_ui.store(true, Ordering::SeqCst);
    }

    pub fn broadcast(&self, msg: &Value) {
        let frame = format!("{msg}\n");
        let mut peers = self.peers.lock().unwrap();
        peers.retain_mut(|p| p.stream.write_all(frame.as_bytes()).and_then(|()| p.stream.flush()).is_ok());
    }

    pub fn broadcast_patch(&self, note: &Note) {
        self.broadcast(&json!({
            "type": "patch",
            "msgId": crate::store::new_id("msg"),
            "note": note,
        }));
    }

    pub fn broadcast_delete(&self, id: &str, at: i64, by: &str, rev: i64) {
        self.broadcast(&json!({
            "type": "delete",
            "msgId": crate::store::new_id("msg"),
            "id": id,
            "deletedAt": at,
            "deletedBy": by,
            "deletedRev": rev,
        }));
    }

    pub fn broadcast_headings(&self, headings: &[String]) {
        self.broadcast(&json!({
            "type": "headings",
            "msgId": crate::store::new_id("msg"),
            "headings": headings,
        }));
    }

    pub fn broadcast_snapshot(&self) {
        let snap = self.store.lock().unwrap().to_json();
        self.broadcast(&json!({
            "type": "snapshot",
            "msgId": crate::store::new_id("msg"),
            "data": snap,
        }));
    }

    pub fn broadcast_theme(&self, theme_raw: Value) {
        *self.active_theme.lock().unwrap() = theme_raw.clone();
        self.broadcast(&json!({
            "type": "theme",
            "theme": theme_raw,
        }));
    }

    fn handle_client(self: &Arc<Self>, mut stream: TcpStream) {
        // Generous 90s read timeout prevents flapping during Android Wi-Fi power-save / Doze.
        let _ = stream.set_read_timeout(Some(Duration::from_secs(90)));
        let mut first = [0u8; 1];
        if stream.peek(&mut first).is_err() {
            return;
        }
        if first[0] == b'G' || first[0] == b'P' {
            self.handle_http(&mut stream);
            return;
        }
        self.handle_duplex(stream);
    }

    fn handle_duplex(self: &Arc<Self>, stream: TcpStream) {
        let Ok(mut writer) = stream.try_clone() else { return };
        let mut reader = BufReader::new(stream);
        let mut line = String::new();
        let mut authed = false;
        let mut peer_id = String::new();
        let mut peer_name = String::new();

        loop {
            line.clear();
            let Ok(n) = reader.read_line(&mut line) else { break };
            if n == 0 {
                break;
            }
            let Ok(msg) = serde_json::from_str::<Value>(line.trim()) else {
                let _ = writeln!(writer, "{}", json!({"type":"error","message":"Invalid JSON"}));
                continue;
            };
            let kind = msg.get("type").and_then(Value::as_str).unwrap_or("");
            let msg_id = msg.get("msgId").and_then(Value::as_str).unwrap_or("");

            match kind {
                "hello" => {
                    let pin = msg.get("pin").and_then(Value::as_str).unwrap_or("").trim();
                    let (expected, dev_id, dev_name, snap) = {
                        let s = self.store.lock().unwrap();
                        (s.prefs.sync_pin.clone(), s.prefs.device_id.clone(), s.device_name.clone(), s.to_json())
                    };
                    if pin.is_empty() || pin != expected {
                        let _ = writeln!(writer, "{}", json!({"type":"error","code":"auth","message":"Invalid pairing PIN"}));
                        let _ = writer.flush();
                        break;
                    }
                    authed = true;
                    peer_id = msg.get("deviceId").and_then(Value::as_str).unwrap_or("").to_string();
                    peer_name = msg.get("deviceName").and_then(Value::as_str).unwrap_or("Android Phone").to_string();
                    let theme_val = self.active_theme.lock().unwrap().clone();
                    let welcome = json!({
                        "type": "welcome",
                        "protocol": 2,
                        "deviceId": dev_id,
                        "deviceName": dev_name,
                        "snapshot": snap,
                        "theme": theme_val,
                    });
                    let _ = writeln!(writer, "{welcome}");
                    let _ = writer.flush();
                    if let Ok(cloned) = writer.try_clone() {
                        let mut peers = self.peers.lock().unwrap();
                        let was_connected = !peer_id.is_empty() && peers.iter().any(|p| p.device_id == peer_id);
                        if !peer_id.is_empty() {
                            peers.retain(|p| p.device_id != peer_id);
                        }
                        peers.push(Peer { device_id: peer_id.clone(), name: peer_name.clone(), stream: cloned });
                        drop(peers);
                        self.update_status();
                        // Debounce connect notification (at most once per 45s per device) to avoid flap spam.
                        if !was_connected && self.should_notify(&format!("conn:{peer_id}"), 45_000) {
                            notify("Dmon Notes", &format!("Phone connected · {peer_name}"));
                        }
                    }
                    if let Some(inc) = msg.get("snapshot")
                        && inc.is_object()
                    {
                        self.store.lock().unwrap().merge_payload(inc);
                        self.dirty_ui.store(true, Ordering::SeqCst);
                        self.broadcast_snapshot();
                    }
                }
                "ping" => {
                    let _ = writeln!(writer, "{}", json!({"type":"pong"}));
                    let _ = writer.flush();
                }
                "pong" | "ack" => {}
                "snapshot" if authed => {
                    if let Some(data) = msg.get("data") {
                        let stats = self.store.lock().unwrap().merge_payload(data);
                        self.dirty_ui.store(true, Ordering::SeqCst);
                        if !msg_id.is_empty() {
                            let _ = writeln!(writer, "{}", json!({"type":"ack","msgId":msg_id,"stats":{"added":stats.added,"updated":stats.updated,"deleted":stats.deleted,"total":stats.total}}));
                            let _ = writer.flush();
                        }
                        self.broadcast_snapshot();
                    }
                }
                "patch" if authed => {
                    if let Some(nv) = msg.get("note")
                        && let Ok(note) = serde_json::from_value::<Note>(nv.clone())
                    {
                        let (merged, cf) = self.store.lock().unwrap().merge_single(note);
                        self.dirty_ui.store(true, Ordering::SeqCst);
                        if !msg_id.is_empty() {
                            let _ = writeln!(writer, "{}", json!({"type":"ack","msgId":msg_id}));
                            let _ = writer.flush();
                        }
                        if cf || !merged.conflicts.is_empty() {
                            self.broadcast_patch(&merged);
                        }
                    }
                }
                "delete" if authed => {
                    let id = msg.get("id").and_then(Value::as_str).unwrap_or("");
                    let at = msg.get("deletedAt").and_then(Value::as_i64).unwrap_or(now_ms());
                    let by = msg.get("deletedBy").and_then(Value::as_str).unwrap_or("");
                    let rev = msg.get("deletedRev").and_then(Value::as_i64).unwrap_or(0);
                    self.store.lock().unwrap().apply_remote_delete(id, at, by, rev);
                    self.dirty_ui.store(true, Ordering::SeqCst);
                    if !msg_id.is_empty() {
                        let _ = writeln!(writer, "{}", json!({"type":"ack","msgId":msg_id}));
                        let _ = writer.flush();
                    }
                }
                "headings" if authed => {
                    if let Some(arr) = msg.get("headings").and_then(Value::as_array) {
                        let mut s = self.store.lock().unwrap();
                        for v in arr {
                            if let Some(h) = v.as_str() {
                                s.add_heading(h);
                            }
                        }
                        self.dirty_ui.store(true, Ordering::SeqCst);
                    }
                    if !msg_id.is_empty() {
                        let _ = writeln!(writer, "{}", json!({"type":"ack","msgId":msg_id}));
                        let _ = writer.flush();
                    }
                }
                _ if !authed => {
                    let _ = writeln!(writer, "{}", json!({"type":"error","code":"auth","message":"Not authenticated"}));
                    break;
                }
                _ => {}
            }
        }

        if authed {
            let mut peers = self.peers.lock().unwrap();
            let before = peers.len();
            peers.retain(|p| {
                let same_dev = !peer_id.is_empty() && p.device_id == peer_id;
                let same_addr = p.stream.peer_addr().ok() == writer.peer_addr().ok();
                !(same_dev && same_addr) && (p.name != peer_name || !same_addr)
            });
            let still_connected = !peer_id.is_empty() && peers.iter().any(|p| p.device_id == peer_id);
            let removed = peers.len() < before;
            drop(peers);
            self.update_status();
            // Wait 6s before notifying disconnect; if the phone roams/reconnects silently, stay quiet.
            if removed && !still_connected {
                let hub_d = self.clone();
                let pid = peer_id.clone();
                let pname = peer_name.clone();
                thread::spawn(move || {
                    thread::sleep(Duration::from_secs(6));
                    let reconnected = !pid.is_empty()
                        && hub_d.peers.lock().unwrap().iter().any(|p| p.device_id == pid);
                    if !reconnected && hub_d.should_notify(&format!("disc:{pid}"), 45_000) {
                        notify("Dmon Notes", &format!("Phone disconnected · {pname}"));
                    }
                });
            }
        }
    }

    fn should_notify(&self, key: &str, cooldown_ms: i64) -> bool {
        let now = now_ms();
        let mut map = self.last_notify.lock().unwrap();
        if let Some(prev) = map.get(key)
            && now - *prev < cooldown_ms
        {
            return false;
        }
        map.insert(key.to_string(), now);
        true
    }

    fn handle_http(self: &Arc<Self>, stream: &mut TcpStream) {
        let mut buf = vec![0u8; 64 * 1024];
        let Ok(n) = stream.read(&mut buf) else { return };
        let req = String::from_utf8_lossy(&buf[..n]);
        let Some((head, body)) = req.split_once("\r\n\r\n") else { return };
        let mut lines = head.lines();
        let req_line = lines.next().unwrap_or("");
        let mut parts = req_line.split_whitespace();
        let method = parts.next().unwrap_or("");
        let path = parts.next().unwrap_or("");
        let mut pin = "";
        for line in lines {
            if let Some((k, v)) = line.split_once(':')
                && k.trim().eq_ignore_ascii_case("x-dmon-pin")
            {
                pin = v.trim();
            }
        }

        if path == "/api/ping" && method == "GET" {
            let (id, name) = {
                let s = self.store.lock().unwrap();
                (s.prefs.device_id.clone(), s.device_name.clone())
            };
            send_http(stream, 200, "OK", &json!({"app":"dmon-notes","protocol":2,"duplex":true,"deviceId":id,"deviceName":name,"pinRequired":true}).to_string());
            return;
        }
        let expected = self.store.lock().unwrap().prefs.sync_pin.clone();
        if pin != expected {
            send_http(stream, 401, "Unauthorized", r#"{"error":"Invalid PIN"}"#);
            return;
        }
        if path == "/api/notes" && method == "GET" {
            let snap = self.store.lock().unwrap().to_json().to_string();
            send_http(stream, 200, "OK", &snap);
        } else if path == "/api/sync" && method == "POST" {
            if let Ok(v) = serde_json::from_str::<Value>(body) {
                self.store.lock().unwrap().merge_payload(&v);
                self.dirty_ui.store(true, Ordering::SeqCst);
                let snap = self.store.lock().unwrap().to_json().to_string();
                send_http(stream, 200, "OK", &snap);
            } else {
                send_http(stream, 400, "Bad Request", r#"{"error":"Invalid JSON"}"#);
            }
        } else {
            send_http(stream, 404, "Not Found", r#"{"error":"Not found"}"#);
        }
    }
}

fn default_gateways() -> Vec<String> {
    let Ok(text) = std::fs::read_to_string("/proc/net/route") else {
        return Vec::new();
    };
    let mut gws = Vec::new();
    for line in text.lines().skip(1) {
        let mut cols = line.split_whitespace();
        let _iface = cols.next();
        let dest = cols.next().unwrap_or("");
        let gw_hex = cols.next().unwrap_or("");
        if dest != "00000000" || gw_hex.len() != 8 || gw_hex == "00000000" {
            continue;
        }
        if let Ok(raw) = u32::from_str_radix(gw_hex, 16) {
            let b = raw.to_ne_bytes();
            let ip = format!("{}.{}.{}.{}", b[0], b[1], b[2], b[3]);
            if !gws.contains(&ip) {
                gws.push(ip);
            }
        }
    }
    gws
}

fn notify(title: &str, body: &str) {
    let t = title.to_string();
    let b = body.to_string();
    thread::spawn(move || {
        let _ = Command::new("notify-send")
            .args(["-a", "Dmon Notes", "-i", "org.dmon.Notes", "-t", "3500", &t, &b])
            .status();
    });
}

fn send_http(stream: &mut TcpStream, code: u16, status: &str, body: &str) {
    let resp = format!(
        "HTTP/1.1 {code} {status}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len()
    );
    let _ = stream.write_all(resp.as_bytes());
}
