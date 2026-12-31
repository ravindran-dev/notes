<div align="center">

<img src="branding/dmon-notes.svg" width="96" alt="Dmon Notes logo">

# Dmon Notes

**Sticky notes by date and heading — on Dmon Linux, Dmon Tools, and Android.**

Follows your live Dmon theme across desktop and phone, with **true full-duplex Wi-Fi sync** and **zero data loss**.

</div>

## Features

| Feature | Desktop | Dmon Tools | Android |
| --- | :---: | :---: | :---: |
| Date-organized notes + month calendar with dots | Yes | Today / All | Yes |
| Heading sections (create, rename, filter, group) | Yes | `#Heading` tags | Yes |
| Quick capture (`#Work note`, `[ ] task`) | Yes | Yes | Yes |
| Checklists with progress bar & soft tombstones | Yes | Toggle items | Yes |
| Semantic Dmon color tints & pinning | Yes | Pin / Unpin | Yes |
| Floating pop-out sticky note windows | Yes | Open app | — |
| Undo delete, Archive, Search (`Ctrl+K`), Copy / Share | Yes | Double-click delete | Yes |
| All 12 Dmon themes (+ follow live desktop tokens) | Yes | Follows live theme | Yes |
| Export / Import JSON & Markdown backup | Yes | Shared store | Yes |
| **Full-duplex real-time sync (no cloud)** | Host (`:47821`) | Shares live store | Client + Auto-discover |

## Zero-Data-Loss Full-Duplex Sync

Both Desktop and Android connect over a persistent **bidirectional TCP NDJSON socket** (`port 47821`) with **UDP LAN auto-discovery** (`port 47822`).

- **Instant two-way push**: every create, edit, pin, checklist toggle, heading update, or delete propagates immediately to the other device.
- **No silent overwrites**: concurrent edits from both devices on the same note are detected using revision counters, timestamps, and author IDs. The alternate version is preserved right inside the note as a **Conflict copy** with **Restore**, **Split**, and **Dismiss** actions.
- **Per-item checklist merging**: checking one task on the phone while adding another on the laptop keeps both.
- **Soft tombstones**: deletions propagate cleanly without resurrecting deleted notes or checklist items.
- **Atomic writes & rolling backups**: every merge saves atomically (`QSaveFile` / temp + `fsync` + rename), maintains a rolling `.bak` snapshot, and retains **7 daily backups** under `backups/`.
- **Offline safe**: edits made while disconnected stay on disk and reconcile automatically when the full-duplex link reconnects.

## Pairing Phone & Laptop

1. Open **Dmon Notes** on your laptop (or open **Dmon Tools → Sticky Notes → Open app**).
2. Go to **Settings & Sync** to view your laptop's LAN IP (`192.168.x.x:47821`) and **6-digit PIN**.
3. Open **Dmon Notes** on your Android phone, tap **Settings**, tap your auto-discovered laptop (or enter IP + port), enter the PIN, and tap **Connect Live**.
4. Both screens switch to **Live** — edits now sync instantaneously in both directions.

## Build & Install

### Desktop (C++20 / Qt 6 Quick)

```bash
cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build build -j 4
cmake --install build --prefix ~/.local
```

CLI usage:

```bash
dmon-notes --cli today
dmon-notes --cli add --heading Work "Finish review"
dmon-notes --cli list --date 2026-12-31 --json
dmon-notes --cli export notes-backup.md
dmon-notes --cli status --json
```

### Android (Kotlin / Jetpack Compose)

```bash
cd android
ANDROID_HOME="$HOME/Android/Sdk" ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Dmon Tools Integration

In the Dmon repository, `rust/dmon-popups/src/notespage.rs` and `rust/dmon-popups/src/toolspanel.rs` add the **Sticky Notes** row (with live note count and sync status) and embedded quick-notes page right inside **Dmon Tools**. It reads and writes the exact same `~/.local/share/dmon-notes/notes.json` file atomically, so `dmon-notes` detects changes immediately and pushes them to your phone.

## License

MIT — see [LICENSE](LICENSE).
