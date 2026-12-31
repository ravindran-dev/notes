// SPDX-License-Identifier: MIT
package org.dmon.notes.data

data class ChecklistItem(
    val id: String = "",
    val text: String = "",
    val done: Boolean = false,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false
)

data class ConflictCopy(
    val id: String = "",
    val hash: String = "",
    val title: String = "",
    val body: String = "",
    val savedAt: Long = 0L,
    val device: String = ""
)

data class Note(
    val id: String = "",
    val date: String = "",
    val heading: String = "General",
    val title: String = "",
    val body: String = "",
    val color: String = "default",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val checklist: List<ChecklistItem> = emptyList(),
    val conflicts: List<ConflictCopy> = emptyList(),
    val rev: Long = 1L,
    val updatedBy: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

data class Tombstone(
    val at: Long = 0L,
    val rev: Long = 0L,
    val by: String = ""
)

data class NotesPayload(
    val version: Int = 2,
    val deviceId: String = "",
    val deviceName: String = "",
    val updatedAt: Long = 0L,
    val headings: List<String> = listOf("General", "Work", "Ideas", "Errands"),
    val notes: List<Note> = emptyList(),
    val tombstones: Map<String, Tombstone> = emptyMap()
)

data class MergeStats(
    val added: Int = 0,
    val updated: Int = 0,
    val deleted: Int = 0,
    val conflicts: Int = 0,
    val total: Int = 0
)

data class DiscoveredHost(
    val host: String,
    val port: Int,
    val deviceId: String,
    val deviceName: String
)
