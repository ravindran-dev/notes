// SPDX-License-Identifier: MIT
package org.dmon.notes.data

import android.content.Context
import android.os.Build
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs

class NoteStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("dmon_notes_prefs", Context.MODE_PRIVATE)
    private val dataDir = File(appContext.filesDir, "dmon-notes").apply { mkdirs() }
    private val dataFile = File(dataDir, "notes.json")
    private val backupFile = File(dataDir, "notes.json.bak")
    private val backupDir = File(dataDir, "backups").apply { mkdirs() }
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val lock = Any()

    val deviceId: String = prefs.getString("deviceId", null)
        ?: ("mob-" + UUID.randomUUID().toString().take(12)).also {
            prefs.edit().putString("deviceId", it).apply()
        }
    val deviceName: String = (Build.MODEL ?: "Android Phone").trim().ifEmpty { "Android Phone" }

    var themeId: String
        get() = prefs.getString("themeId", "void") ?: "void"
        set(value) = prefs.edit().putString("themeId", value).apply()

    var matchPcTheme: Boolean
        get() = prefs.getBoolean("matchPcTheme", true)
        set(value) = prefs.edit().putBoolean("matchPcTheme", value).apply()

    var syncedThemeJson: String
        get() = prefs.getString("syncedThemeJson", "") ?: ""
        set(value) = prefs.edit().putString("syncedThemeJson", value).apply()

    var syncHost: String
        get() = prefs.getString("syncHost", "") ?: ""
        set(value) = prefs.edit().putString("syncHost", value.trim()).apply()

    var syncPort: Int
        get() = prefs.getInt("syncPort", 47821)
        set(value) = prefs.edit().putInt("syncPort", value.coerceIn(1024, 65535)).apply()

    var syncPin: String
        get() = prefs.getString("syncPin", "") ?: ""
        set(value) = prefs.edit().putString("syncPin", value.trim()).apply()

    var autoConnect: Boolean
        get() = prefs.getBoolean("autoConnect", true)
        set(value) = prefs.edit().putBoolean("autoConnect", value).apply()

    var pairedDeviceId: String
        get() = prefs.getString("pairedDeviceId", "") ?: ""
        set(value) = prefs.edit().putString("pairedDeviceId", value.trim()).apply()

    var hasPendingSync: Boolean
        get() = prefs.getBoolean("hasPendingSync", false)
        set(value) = prefs.edit().putBoolean("hasPendingSync", value).apply()

    private val _payload = MutableStateFlow(NotesPayload(deviceId = deviceId, deviceName = deviceName))
    val payload: StateFlow<NotesPayload> = _payload.asStateFlow()

    // Listeners notified on LOCAL edits so DuplexSyncClient pushes live to laptop immediately!
    var onLocalUpsert: ((Note) -> Unit)? = null
    var onLocalDelete: ((String, Long, String, Long) -> Unit)? = null
    var onLocalHeadings: ((List<String>) -> Unit)? = null

    init {
        load()
    }

    fun todayIso(): String = LocalDate.now().toString()

    private fun normalizeDate(date: String): String {
        return try {
            LocalDate.parse(date.trim()).toString()
        } catch (_: Throwable) {
            todayIso()
        }
    }

    private fun contentHash(note: Note): String {
        val raw = note.title.trim() + "\u001f" + note.body
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    private fun sortNotes(list: List<Note>): List<Note> {
        return list.sortedWith(
            compareByDescending<Note> { it.pinned }
                .thenByDescending { it.date }
                .thenByDescending { it.updatedAt }
        )
    }

    private fun load() {
        synchronized(lock) {
            if (!dataFile.exists()) {
                seedDefaults()
                return
            }
            val parsed = parseFile(dataFile) ?: parseFile(backupFile)
            if (parsed != null) {
                _payload.value = parsed.copy(
                    deviceId = deviceId,
                    deviceName = deviceName,
                    headings = parsed.headings.ifEmpty { listOf("General") },
                    notes = sortNotes(parsed.notes)
                )
            } else {
                seedDefaults()
            }
        }
    }

    private fun parseFile(file: File): NotesPayload? {
        if (!file.exists()) return null
        return try {
            parseJson(JsonParser.parseString(file.readText()).asJsonObject)
        } catch (_: Throwable) {
            null
        }
    }

    fun parseJson(root: JsonObject): NotesPayload {
        val headings = mutableListOf<String>()
        root.getAsJsonArray("headings")?.forEach { el ->
            val h = el.asString.trim()
            if (h.isNotEmpty() && headings.none { it.equals(h, true) }) headings.add(h)
        }
        val notes = mutableListOf<Note>()
        root.getAsJsonArray("notes")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val nObj = el.asJsonObject
            val checks = mutableListOf<ChecklistItem>()
            nObj.getAsJsonArray("checklist")?.forEach { cEl ->
                if (!cEl.isJsonObject) return@forEach
                val c = cEl.asJsonObject
                checks.add(
                    ChecklistItem(
                        id = c.get("id")?.asString ?: UUID.randomUUID().toString(),
                        text = c.get("text")?.asString ?: "",
                        done = c.get("done")?.asBoolean ?: false,
                        updatedAt = c.get("updatedAt")?.asLong ?: 0L,
                        deleted = c.get("deleted")?.asBoolean ?: false
                    )
                )
            }
            val conflicts = mutableListOf<ConflictCopy>()
            nObj.getAsJsonArray("conflicts")?.forEach { cfEl ->
                if (!cfEl.isJsonObject) return@forEach
                val cf = cfEl.asJsonObject
                conflicts.add(
                    ConflictCopy(
                        id = cf.get("id")?.asString ?: UUID.randomUUID().toString(),
                        hash = cf.get("hash")?.asString ?: "",
                        title = cf.get("title")?.asString ?: "",
                        body = cf.get("body")?.asString ?: "",
                        savedAt = cf.get("savedAt")?.asLong ?: 0L,
                        device = cf.get("device")?.asString ?: ""
                    )
                )
            }
            val h = (nObj.get("heading")?.asString ?: "General").trim().ifEmpty { "General" }
            if (headings.none { it.equals(h, true) }) headings.add(h)
            notes.add(
                Note(
                    id = nObj.get("id")?.asString ?: UUID.randomUUID().toString(),
                    date = normalizeDate(nObj.get("date")?.asString ?: todayIso()),
                    heading = h,
                    title = nObj.get("title")?.asString ?: "",
                    body = nObj.get("body")?.asString ?: "",
                    color = nObj.get("color")?.asString ?: "default",
                    pinned = nObj.get("pinned")?.asBoolean ?: false,
                    archived = nObj.get("archived")?.asBoolean ?: false,
                    checklist = checks,
                    conflicts = conflicts,
                    rev = nObj.get("rev")?.asLong ?: 1L,
                    updatedBy = nObj.get("updatedBy")?.asString ?: "",
                    createdAt = nObj.get("createdAt")?.asLong ?: 0L,
                    updatedAt = nObj.get("updatedAt")?.asLong ?: 0L
                )
            )
        }
        val tombs = mutableMapOf<String, Tombstone>()
        root.getAsJsonObject("tombstones")?.entrySet()?.forEach { (k, v) ->
            if (v.isJsonObject) {
                val o = v.asJsonObject
                tombs[k] = Tombstone(
                    at = o.get("at")?.asLong ?: 0L,
                    rev = o.get("rev")?.asLong ?: 0L,
                    by = o.get("by")?.asString ?: ""
                )
            } else if (v.isJsonPrimitive) {
                tombs[k] = Tombstone(at = v.asLong)
            }
        }
        if (headings.isEmpty()) headings.add("General")
        return NotesPayload(
            version = 2,
            deviceId = deviceId,
            deviceName = deviceName,
            updatedAt = root.get("updatedAt")?.asLong ?: System.currentTimeMillis(),
            headings = headings,
            notes = sortNotes(notes),
            tombstones = tombs
        )
    }

    fun toJsonObject(): JsonObject = gson.toJsonTree(_payload.value).asJsonObject
    fun toJsonString(): String = gson.toJson(_payload.value)

    private fun save(p: NotesPayload, createBackup: Boolean = false) {
        if (createBackup && dataFile.exists()) {
            try {
                dataFile.copyTo(backupFile, overwrite = true)
                val daily = File(backupDir, "notes-${todayIso()}.json")
                if (!daily.exists()) dataFile.copyTo(daily)
                val old = backupDir.listFiles { f -> f.name.startsWith("notes-") }?.sortedBy { it.name } ?: emptyList()
                if (old.size > 7) old.take(old.size - 7).forEach { it.delete() }
            } catch (_: Throwable) {
            }
        }
        val updated = p.copy(
            version = 2,
            deviceId = deviceId,
            deviceName = deviceName,
            updatedAt = System.currentTimeMillis(),
            notes = sortNotes(p.notes)
        )
        val tmp = File(dataDir, ".notes.json.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(gson.toJson(updated).toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(dataFile)) {
            tmp.copyTo(dataFile, overwrite = true)
            tmp.delete()
        }
        _payload.value = updated
    }

    private fun seedDefaults() {
        val ts = System.currentTimeMillis()
        val today = todayIso()
        val note1 = Note(
            id = UUID.randomUUID().toString(),
            date = today,
            heading = "General",
            title = "Welcome to Dmon Notes",
            body = "Store sticky notes by date and heading. Connect to your Dmon laptop in Settings for instant full-duplex sync with zero data loss.",
            color = "lime",
            pinned = true,
            rev = 1L,
            updatedBy = deviceId,
            createdAt = ts,
            updatedAt = ts
        )
        val note2 = Note(
            id = UUID.randomUUID().toString(),
            date = today,
            heading = "Work",
            title = "Quick checklist",
            body = "Check items off right from your phone or laptop.",
            color = "blue",
            checklist = listOf(
                ChecklistItem(UUID.randomUUID().toString(), "Pair with Dmon laptop over Wi-Fi", false, ts, false),
                ChecklistItem(UUID.randomUUID().toString(), "Pick your favorite Dmon theme", false, ts, false)
            ),
            rev = 1L,
            updatedBy = deviceId,
            createdAt = ts,
            updatedAt = ts
        )
        save(
            NotesPayload(
                headings = listOf("General", "Work", "Ideas", "Errands"),
                notes = listOf(note1, note2)
            )
        )
    }

    private fun mergeChecklists(local: List<ChecklistItem>, remote: List<ChecklistItem>): List<ChecklistItem> {
        val map = LinkedHashMap<String, ChecklistItem>()
        for (item in local) map[item.id] = item
        for (item in remote) {
            val cur = map[item.id]
            if (cur == null || item.updatedAt > cur.updatedAt) {
                map[item.id] = item
            }
        }
        return map.values.toList()
    }

    private fun mergePair(local: Note, remote: Note): Pair<Note, Boolean> {
        if (local.updatedAt == remote.updatedAt && local.rev == remote.rev && contentHash(local) == contentHash(remote)) {
            return local.copy(checklist = mergeChecklists(local.checklist, remote.checklist)) to false
        }
        val localHash = contentHash(local)
        val remoteHash = contentHash(remote)
        val differentAuthors = local.updatedBy.isNotEmpty() && remote.updatedBy.isNotEmpty() && local.updatedBy != remote.updatedBy
        val concurrent = localHash != remoteHash && differentAuthors &&
            (local.rev == remote.rev || abs(local.updatedAt - remote.updatedAt) < 5 * 60 * 1000L)

        val remoteWins = (remote.rev > local.rev) ||
            (remote.rev == local.rev && remote.updatedAt > local.updatedAt) ||
            (remote.rev == local.rev && remote.updatedAt == local.updatedAt && remote.updatedBy > local.updatedBy)

        val conflicts = LinkedHashMap<String, ConflictCopy>()
        local.conflicts.forEach { conflicts[it.id] = it }
        remote.conflicts.forEach { conflicts[it.id] = it }

        val winner = if (remoteWins) remote else local
        val loser = if (remoteWins) local else remote
        var createdConflict = false

        if (concurrent) {
            val loserHash = contentHash(loser)
            if (conflicts.values.none { it.hash == loserHash } && (loser.title.isNotEmpty() || loser.body.isNotEmpty())) {
                val copy = ConflictCopy(
                    id = UUID.randomUUID().toString(),
                    hash = loserHash,
                    title = loser.title,
                    body = loser.body,
                    savedAt = loser.updatedAt,
                    device = loser.updatedBy
                )
                conflicts[copy.id] = copy
                createdConflict = true
            }
        }
        return winner.copy(
            date = normalizeDate(winner.date),
            checklist = mergeChecklists(local.checklist, remote.checklist),
            conflicts = conflicts.values.toList(),
            rev = maxOf(local.rev, remote.rev)
        ) to createdConflict
    }

    fun mergePayload(incoming: NotesPayload): MergeStats = synchronized(lock) {
        val cur = _payload.value
        val headings = cur.headings.toMutableList()
        incoming.headings.forEach { h ->
            if (h.isNotBlank() && headings.none { it.equals(h, true) }) headings.add(h.trim())
        }
        val tombs = cur.tombstones.toMutableMap()
        incoming.tombstones.forEach { (id, t) ->
            val old = tombs[id]
            if (old == null || t.at > old.at) tombs[id] = t
        }
        val noteMap = cur.notes.associateBy { it.id }.toMutableMap()
        var added = 0
        var updated = 0
        var conflicts = 0
        for (inc in incoming.notes) {
            val t = tombs[inc.id]
            if (t != null && t.at > inc.updatedAt) continue
            if (headings.none { it.equals(inc.heading, true) }) headings.add(inc.heading)
            val existing = noteMap[inc.id]
            if (existing == null) {
                noteMap[inc.id] = inc
                tombs.remove(inc.id)
                added++
            } else {
                val (merged, madeConflict) = mergePair(existing, inc)
                if (merged != existing) {
                    noteMap[inc.id] = merged
                    tombs.remove(inc.id)
                    updated++
                    if (madeConflict) conflicts++
                }
            }
        }
        var deleted = 0
        for ((id, t) in tombs) {
            val n = noteMap[id]
            if (n != null && t.at > n.updatedAt) {
                noteMap.remove(id)
                deleted++
            }
        }
        save(cur.copy(headings = headings, notes = noteMap.values.toList(), tombstones = tombs), createBackup = added + updated + deleted > 0)
        MergeStats(added, updated, deleted, conflicts, noteMap.size)
    }

    fun mergeRemoteNote(incoming: Note): Boolean = synchronized(lock) {
        val cur = _payload.value
        val t = cur.tombstones[incoming.id]
        if (t != null && t.at > incoming.updatedAt) return false
        val headings = cur.headings.toMutableList()
        if (headings.none { it.equals(incoming.heading, true) }) headings.add(incoming.heading)
        val notes = cur.notes.toMutableList()
        val idx = notes.indexOfFirst { it.id == incoming.id }
        var madeConflict = false
        if (idx < 0) {
            notes.add(0, incoming)
        } else {
            val (merged, cf) = mergePair(notes[idx], incoming)
            madeConflict = cf
            notes[idx] = merged
        }
        val tombs = cur.tombstones.toMutableMap().apply { remove(incoming.id) }
        save(cur.copy(headings = headings, notes = notes, tombstones = tombs), createBackup = madeConflict)
        madeConflict
    }

    fun applyRemoteDelete(id: String, deletedAt: Long, deletedBy: String, deletedRev: Long) = synchronized(lock) {
        val cur = _payload.value
        val tombs = cur.tombstones.toMutableMap()
        val old = tombs[id]
        if (old == null || deletedAt >= old.at) {
            tombs[id] = Tombstone(deletedAt, deletedRev, deletedBy)
        }
        val notes = cur.notes.filterNot { it.id == id && deletedAt > it.updatedAt }
        save(cur.copy(notes = notes, tombstones = tombs), createBackup = notes.size != cur.notes.size)
    }

    fun applyRemoteHeadings(incoming: List<String>) = synchronized(lock) {
        val cur = _payload.value
        val headings = cur.headings.toMutableList()
        var changed = false
        incoming.forEach { h ->
            val clean = h.trim()
            if (clean.isNotEmpty() && headings.none { it.equals(clean, true) }) {
                headings.add(clean)
                changed = true
            }
        }
        if (changed) save(cur.copy(headings = headings))
    }

    fun addNote(
        date: String,
        heading: String,
        title: String,
        body: String,
        color: String = "default",
        pinned: Boolean = false,
        checklist: List<ChecklistItem> = emptyList()
    ): Note {
        val note = synchronized(lock) {
            val cur = _payload.value
            val cleanH = heading.trim().ifEmpty { "General" }
            val headings = cur.headings.toMutableList()
            val resolvedH = headings.firstOrNull { it.equals(cleanH, true) } ?: cleanH.also {
                headings.add(it)
            }
            val ts = System.currentTimeMillis()
            val n = Note(
                id = UUID.randomUUID().toString(),
                date = normalizeDate(date),
                heading = resolvedH,
                title = title.trim(),
                body = body,
                color = color,
                pinned = pinned,
                checklist = checklist,
                rev = 1L,
                updatedBy = deviceId,
                createdAt = ts,
                updatedAt = ts
            )
            val newHeadingAdded = headings.size != cur.headings.size
            save(cur.copy(headings = headings, notes = listOf(n) + cur.notes))
            if (newHeadingAdded) onLocalHeadings?.invoke(headings)
            n
        }
        onLocalUpsert?.invoke(note)
        return note
    }

    fun quickCapture(date: String, defaultHeading: String, raw: String): Note? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        var heading = defaultHeading.ifBlank { "General" }
        if (text.startsWith("#")) {
            val sp = text.indexOf(' ')
            if (sp > 1) {
                heading = text.substring(1, sp).trim()
                text = text.substring(sp + 1).trim()
            }
        }
        if (text.isEmpty()) return null
        val ts = System.currentTimeMillis()
        if (text.startsWith("- [ ] ") || text.startsWith("[ ] ")) {
            val item = text.removePrefix("- ").removePrefix("[ ] ").trim()
            return addNote(
                date, heading, item, "",
                checklist = listOf(ChecklistItem(UUID.randomUUID().toString(), item, false, ts, false))
            )
        }
        val title = if (text.length <= 54) text else text.take(48).trim() + "..."
        val body = if (text.length <= 54) "" else text
        return addNote(date, heading, title, body)
    }

    fun updateNote(updated: Note) {
        val saved = synchronized(lock) {
            val cur = _payload.value
            val headings = cur.headings.toMutableList()
            val cleanH = updated.heading.trim().ifEmpty { "General" }
            if (headings.none { it.equals(cleanH, true) }) headings.add(cleanH)
            val next = updated.copy(
                date = normalizeDate(updated.date),
                heading = cleanH,
                rev = updated.rev + 1L,
                updatedBy = deviceId,
                updatedAt = System.currentTimeMillis()
            )
            val notes = cur.notes.map { if (it.id == next.id) next else it }
            save(cur.copy(headings = headings, notes = notes))
            next
        }
        onLocalUpsert?.invoke(saved)
    }

    fun deleteNote(id: String): Note? {
        val pair = synchronized(lock) {
            val cur = _payload.value
            val target = cur.notes.firstOrNull { it.id == id } ?: return null
            val ts = System.currentTimeMillis()
            val rev = target.rev + 1L
            val tombs = cur.tombstones.toMutableMap().apply { put(id, Tombstone(ts, rev, deviceId)) }
            save(cur.copy(notes = cur.notes.filterNot { it.id == id }, tombstones = tombs), createBackup = true)
            Triple(target, ts, rev)
        }
        onLocalDelete?.invoke(id, pair.second, deviceId, pair.third)
        return pair.first
    }

    fun restoreNote(note: Note) {
        val saved = synchronized(lock) {
            val cur = _payload.value
            val tombs = cur.tombstones.toMutableMap().apply { remove(note.id) }
            val next = note.copy(rev = note.rev + 1L, updatedBy = deviceId, updatedAt = System.currentTimeMillis())
            save(cur.copy(notes = listOf(next) + cur.notes.filterNot { it.id == next.id }, tombstones = tombs))
            next
        }
        onLocalUpsert?.invoke(saved)
    }

    fun togglePin(id: String) {
        val n = _payload.value.notes.firstOrNull { it.id == id } ?: return
        updateNote(n.copy(pinned = !n.pinned))
    }

    fun toggleArchive(id: String) {
        val n = _payload.value.notes.firstOrNull { it.id == id } ?: return
        updateNote(n.copy(archived = !n.archived))
    }

    fun toggleCheckItem(noteId: String, itemId: String) {
        val n = _payload.value.notes.firstOrNull { it.id == noteId } ?: return
        val ts = System.currentTimeMillis()
        val checks = n.checklist.map { if (it.id == itemId) it.copy(done = !it.done, updatedAt = ts) else it }
        updateNote(n.copy(checklist = checks))
    }

    fun addCheckItem(noteId: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val n = _payload.value.notes.firstOrNull { it.id == noteId } ?: return
        val item = ChecklistItem(UUID.randomUUID().toString(), clean, false, System.currentTimeMillis(), false)
        updateNote(n.copy(checklist = n.checklist + item))
    }

    fun resolveConflictRestore(noteId: String, conflictId: String) {
        val n = _payload.value.notes.firstOrNull { it.id == noteId } ?: return
        val c = n.conflicts.firstOrNull { it.id == conflictId } ?: return
        updateNote(n.copy(title = c.title, body = c.body, conflicts = n.conflicts.filterNot { it.id == conflictId }))
    }

    fun resolveConflictSplit(noteId: String, conflictId: String) {
        val n = _payload.value.notes.firstOrNull { it.id == noteId } ?: return
        val c = n.conflicts.firstOrNull { it.id == conflictId } ?: return
        addNote(n.date, n.heading, (c.title.ifBlank { "Conflict copy" }) + " (conflict)", c.body, "amber")
        updateNote(n.copy(conflicts = n.conflicts.filterNot { it.id == conflictId }))
    }

    fun resolveConflictDismiss(noteId: String, conflictId: String) {
        val n = _payload.value.notes.firstOrNull { it.id == noteId } ?: return
        updateNote(n.copy(conflicts = n.conflicts.filterNot { it.id == conflictId }))
    }

    fun addHeading(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val headings = synchronized(lock) {
            val cur = _payload.value
            if (cur.headings.any { it.equals(clean, true) }) return
            val next = cur.headings + clean
            save(cur.copy(headings = next))
            next
        }
        onLocalHeadings?.invoke(headings)
    }

    fun renameHeading(oldName: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val changedNotes = synchronized(lock) {
            val cur = _payload.value
            val headings = cur.headings.map { if (it.equals(oldName, true)) clean else it }.distinctBy { it.lowercase() }
            val ts = System.currentTimeMillis()
            val updatedList = mutableListOf<Note>()
            val notes = cur.notes.map { n ->
                if (n.heading.equals(oldName, true)) {
                    val u = n.copy(heading = clean, rev = n.rev + 1L, updatedBy = deviceId, updatedAt = ts)
                    updatedList.add(u)
                    u
                } else n
            }
            save(cur.copy(headings = headings, notes = notes), createBackup = true)
            onLocalHeadings?.invoke(headings)
            updatedList
        }
        changedNotes.forEach { onLocalUpsert?.invoke(it) }
    }

    fun exportMarkdown(): String {
        val sb = StringBuilder("# Dmon Notes\n\n")
        val grouped = _payload.value.notes.filterNot { it.archived }.groupBy { it.date }.toSortedMap(reverseOrder())
        for ((date, dayNotes) in grouped) {
            sb.append("## ").append(date).append("\n\n")
            for ((heading, hNotes) in dayNotes.groupBy { it.heading }) {
                sb.append("### ").append(heading).append("\n\n")
                for (n in hNotes) {
                    if (n.title.isNotBlank()) sb.append("#### ").append(if (n.pinned) "★ " else "").append(n.title).append("\n\n")
                    if (n.body.isNotBlank()) sb.append(n.body.trim()).append("\n\n")
                    n.checklist.filterNot { it.deleted }.forEach { c ->
                        sb.append("- [").append(if (c.done) "x" else " ").append("] ").append(c.text).append("\n")
                    }
                    if (n.checklist.any { !it.deleted }) sb.append("\n")
                }
            }
        }
        return sb.toString()
    }
}
