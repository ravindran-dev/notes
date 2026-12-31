// SPDX-License-Identifier: MIT
package org.dmon.notes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonParser
import kotlinx.coroutines.launch
import org.dmon.notes.R
import org.dmon.notes.data.*
import org.dmon.notes.sync.DuplexSyncClient
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.UUID

private enum class Tab(val label: String, val icon: ImageVector) {
    TODAY("Today", Icons.Outlined.Today),
    DATES("Dates", Icons.Outlined.CalendarMonth),
    HEADINGS("Headings", Icons.Outlined.Tag),
    SETTINGS("Settings", Icons.Outlined.Settings)
}

@Composable
fun StickyNotesApp(store: NoteStore, syncClient: DuplexSyncClient) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val themes = remember { ThemeManager.loadThemes(context) }
    var activeThemeId by remember { mutableStateOf(store.themeId) }
    val palette = themes.firstOrNull { it.id == activeThemeId } ?: themes.first()

    val payload by store.payload.collectAsState()
    val syncState by syncClient.state.collectAsState()

    var currentTab by remember { mutableStateOf(Tab.TODAY) }
    var selectedDate by remember { mutableStateOf(store.todayIso()) }
    var activeHeadingFilter by remember { mutableStateOf("") }
    var quickText by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var editingNote by remember { mutableStateOf<Note?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var lastDeleted by remember { mutableStateOf<Note?>(null) }
    val snackbarHost = remember { SnackbarHostState() }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(store.toJsonString().toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                scope.launch { snackbarHost.showSnackbar("Exported JSON backup") }
            }.onFailure {
                scope.launch { snackbarHost.showSnackbar("Export failed") }
            }
        }
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val stats = store.mergePayload(store.parseJson(JsonParser.parseString(raw).asJsonObject))
                scope.launch { snackbarHost.showSnackbar("Merged +${stats.added} added, ${stats.updated} updated") }
            }.onFailure {
                scope.launch { snackbarHost.showSnackbar("Invalid JSON file") }
            }
        }
    }

    val exportMdLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(store.exportMarkdown().toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                scope.launch { snackbarHost.showSnackbar("Exported Markdown") }
            }
        }
    }

    val colorScheme = if (palette.isLight) {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.bg0,
            surface = palette.surface,
            onBackground = palette.fg,
            onSurface = palette.fg
        )
    } else {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.bg0,
            surface = palette.surface,
            onBackground = palette.fg,
            onSurface = palette.fg
        )
    }

    MaterialTheme(colorScheme = colorScheme) {
        Scaffold(
            containerColor = palette.bg0,
            snackbarHost = {
                SnackbarHost(snackbarHost) { data ->
                    Snackbar(
                        containerColor = palette.elevated,
                        contentColor = palette.fg,
                        actionColor = palette.accentInk,
                        snackbarData = data
                    )
                }
            },
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DmonNotesLogo(palette = palette, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Dmon Notes",
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = palette.fg,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = if (syncState.connected) palette.accent.copy(alpha = 0.14f) else palette.surface,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(
                            1.dp,
                            if (syncState.connected) palette.accent.copy(alpha = 0.55f) else palette.border
                        ),
                        modifier = Modifier.clickable { currentTab = Tab.SETTINGS }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (syncState.connected) palette.accent else palette.fg3)
                            )
                            Text(
                                text = if (syncState.connected) "Live" else "Local",
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (syncState.connected) palette.accentInk else palette.fg2
                            )
                        }
                    }
                }
            },
            bottomBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Surface(
                        color = palette.bg1,
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            Tab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(if (selected) palette.elevated else Color.Transparent)
                                        .border(
                                            width = if (selected) 1.dp else 0.dp,
                                            color = if (selected) palette.accent.copy(alpha = 0.45f) else Color.Transparent,
                                            shape = RoundedCornerShape(18.dp)
                                        )
                                        .clickable { currentTab = tab }
                                        .padding(vertical = 8.dp)
                                ) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label,
                                        tint = if (selected) palette.accentInk else palette.fg3,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = tab.label,
                                        fontFamily = JetBrainsMonoFamily,
                                        fontSize = 10.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) palette.accentInk else palette.fg3
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            val onDelete: (Note) -> Unit = { n ->
                val deleted = store.deleteNote(n.id)
                if (deleted != null) {
                    lastDeleted = deleted
                    scope.launch {
                        val res = snackbarHost.showSnackbar("Note deleted", actionLabel = "Undo")
                        if (res == SnackbarResult.ActionPerformed) {
                            lastDeleted?.let { store.restoreNote(it) }
                        }
                    }
                }
            }
            val onCopy: (Note) -> Unit = { n ->
                val text = buildString {
                    if (n.title.isNotBlank()) appendLine(n.title)
                    appendLine("${n.date} · #${n.heading}")
                    if (n.body.isNotBlank()) appendLine("\n${n.body}")
                    n.checklist.filterNot { it.deleted }.forEach {
                        appendLine("- [${if (it.done) "x" else " "}] ${it.text}")
                    }
                }.trim()
                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("Dmon Note", text))
                scope.launch { snackbarHost.showSnackbar("Copied note") }
            }
            val onShare: (Note) -> Unit = { n ->
                val text = "${n.title}\n${n.date} · #${n.heading}\n\n${n.body}".trim()
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                context.startActivity(Intent.createChooser(intent, "Share note"))
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (currentTab) {
                    Tab.TODAY -> {
                        val today = store.todayIso()
                        val todayNotes = payload.notes.filter {
                            !it.archived &&
                                it.date == today &&
                                (activeHeadingFilter.isEmpty() || it.heading.equals(activeHeadingFilter, true)) &&
                                (searchQuery.isBlank() ||
                                    it.title.contains(searchQuery, true) ||
                                    it.body.contains(searchQuery, true) ||
                                    it.heading.contains(searchQuery, true))
                        }
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                Text(
                                    text = "Today's notes.",
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 26.sp,
                                    color = palette.fg
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "${todayNotes.size} note${if (todayNotes.size == 1) "" else "s"} · ${syncState.statusText}",
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 12.5.sp,
                                    color = if (syncState.connected) palette.accentInk else palette.fg3
                                )
                            }

                            // Signature lime-bordered Quick Capture Card (matching Dmon-Plus phone-home.webp!)
                            item {
                                QuickCaptureCard(
                                    palette = palette,
                                    text = quickText,
                                    onTextChange = { quickText = it },
                                    onSave = {
                                        if (quickText.isNotBlank()) {
                                            store.quickCapture(today, activeHeadingFilter.ifEmpty { "General" }, quickText)
                                            quickText = ""
                                        }
                                    },
                                    onOpenFullEditor = {
                                        editingNote = Note(date = today, heading = activeHeadingFilter.ifEmpty { "General" })
                                        showEditor = true
                                    }
                                )
                            }

                            // Heading chips
                            item {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChipPill(palette, "All", activeHeadingFilter.isEmpty()) { activeHeadingFilter = "" }
                                    payload.headings.forEach { h ->
                                        FilterChipPill(palette, "#$h", activeHeadingFilter.equals(h, true)) {
                                            activeHeadingFilter = if (activeHeadingFilter.equals(h, true)) "" else h
                                        }
                                    }
                                }
                            }

                            if (todayNotes.isEmpty()) {
                                item { EmptyNotesCard(palette, "No sticky notes for today yet.") }
                            } else {
                                items(todayNotes, key = { it.id }) { note ->
                                    StickyNoteCard(
                                        palette = palette,
                                        note = note,
                                        onEdit = { editingNote = note; showEditor = true },
                                        onPin = { store.togglePin(note.id) },
                                        onCopy = { onCopy(note) },
                                        onShare = { onShare(note) },
                                        onDelete = { onDelete(note) },
                                        onToggleCheck = { itemId -> store.toggleCheckItem(note.id, itemId) },
                                        onConflictRestore = { cid -> store.resolveConflictRestore(note.id, cid) },
                                        onConflictSplit = { cid -> store.resolveConflictSplit(note.id, cid) },
                                        onConflictDismiss = { cid -> store.resolveConflictDismiss(note.id, cid) }
                                    )
                                }
                            }
                            item { Spacer(Modifier.height(12.dp)) }
                        }
                    }

                    Tab.DATES -> {
                        val dateCounts = payload.notes.filterNot { it.archived }.groupingBy { it.date }.eachCount()
                        val dateNotes = payload.notes.filter { !it.archived && it.date == selectedDate }
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                Text(
                                    text = formatLongDate(selectedDate, store.todayIso()),
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 24.sp,
                                    color = palette.fg
                                )
                            }
                            item {
                                CalendarCard(
                                    palette = palette,
                                    selectedDate = selectedDate,
                                    todayDate = store.todayIso(),
                                    counts = dateCounts,
                                    onPick = { selectedDate = it }
                                )
                            }
                            item {
                                QuickCaptureCard(
                                    palette = palette,
                                    text = quickText,
                                    placeholder = "Add note for $selectedDate…",
                                    onTextChange = { quickText = it },
                                    onSave = {
                                        if (quickText.isNotBlank()) {
                                            store.quickCapture(selectedDate, "General", quickText)
                                            quickText = ""
                                        }
                                    },
                                    onOpenFullEditor = {
                                        editingNote = Note(date = selectedDate, heading = "General")
                                        showEditor = true
                                    }
                                )
                            }
                            if (dateNotes.isEmpty()) {
                                item { EmptyNotesCard(palette, "No notes saved on $selectedDate.") }
                            } else {
                                items(dateNotes, key = { it.id }) { note ->
                                    StickyNoteCard(
                                        palette = palette,
                                        note = note,
                                        onEdit = { editingNote = note; showEditor = true },
                                        onPin = { store.togglePin(note.id) },
                                        onCopy = { onCopy(note) },
                                        onShare = { onShare(note) },
                                        onDelete = { onDelete(note) },
                                        onToggleCheck = { itemId -> store.toggleCheckItem(note.id, itemId) },
                                        onConflictRestore = { cid -> store.resolveConflictRestore(note.id, cid) },
                                        onConflictSplit = { cid -> store.resolveConflictSplit(note.id, cid) },
                                        onConflictDismiss = { cid -> store.resolveConflictDismiss(note.id, cid) }
                                    )
                                }
                            }
                            item { Spacer(Modifier.height(12.dp)) }
                        }
                    }

                    Tab.HEADINGS -> {
                        var newHeading by remember { mutableStateOf("") }
                        val filtered = payload.notes.filter {
                            !it.archived && (activeHeadingFilter.isEmpty() || it.heading.equals(activeHeadingFilter, true))
                        }
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                Text(
                                    text = if (activeHeadingFilter.isEmpty()) "Headings." else "#$activeHeadingFilter.",
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 26.sp,
                                    color = palette.fg
                                )
                            }
                            item {
                                Surface(
                                    color = palette.surface,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, palette.border),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        BasicTextField(
                                            value = newHeading,
                                            onValueChange = { newHeading = it },
                                            textStyle = TextStyle(color = palette.fg, fontFamily = JetBrainsMonoFamily, fontSize = 13.sp),
                                            cursorBrush = SolidColor(palette.accent),
                                            modifier = Modifier.weight(1f),
                                            decorationBox = { inner ->
                                                if (newHeading.isEmpty()) Text("New heading name…", color = palette.fg3, fontFamily = JetBrainsMonoFamily, fontSize = 13.sp)
                                                inner()
                                            }
                                        )
                                        Button(
                                            onClick = {
                                                if (newHeading.isNotBlank()) {
                                                    store.addHeading(newHeading.trim())
                                                    newHeading = ""
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                        ) {
                                            Text("Add", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                            item {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChipPill(palette, "All (${payload.notes.count { !it.archived }})", activeHeadingFilter.isEmpty()) {
                                        activeHeadingFilter = ""
                                    }
                                    payload.headings.forEach { h ->
                                        val cnt = payload.notes.count { !it.archived && it.heading.equals(h, true) }
                                        FilterChipPill(palette, "#$h ($cnt)", activeHeadingFilter.equals(h, true)) {
                                            activeHeadingFilter = if (activeHeadingFilter.equals(h, true)) "" else h
                                        }
                                    }
                                }
                            }
                            if (filtered.isEmpty()) {
                                item { EmptyNotesCard(palette, "No notes under this heading yet.") }
                            } else {
                                items(filtered, key = { it.id }) { note ->
                                    StickyNoteCard(
                                        palette = palette,
                                        note = note,
                                        onEdit = { editingNote = note; showEditor = true },
                                        onPin = { store.togglePin(note.id) },
                                        onCopy = { onCopy(note) },
                                        onShare = { onShare(note) },
                                        onDelete = { onDelete(note) },
                                        onToggleCheck = { itemId -> store.toggleCheckItem(note.id, itemId) },
                                        onConflictRestore = { cid -> store.resolveConflictRestore(note.id, cid) },
                                        onConflictSplit = { cid -> store.resolveConflictSplit(note.id, cid) },
                                        onConflictDismiss = { cid -> store.resolveConflictDismiss(note.id, cid) }
                                    )
                                }
                            }
                            item { Spacer(Modifier.height(12.dp)) }
                        }
                    }

                    Tab.SETTINGS -> {
                        var hostInput by remember { mutableStateOf(store.syncHost) }
                        var portInput by remember { mutableStateOf(store.syncPort.toString()) }
                        var pinInput by remember { mutableStateOf(store.syncPin) }

                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            item {
                                Text(
                                    text = "Settings & Sync.",
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 26.sp,
                                    color = palette.fg
                                )
                            }

                            // Full-Duplex Sync card
                            item {
                                Surface(
                                    color = palette.surface,
                                    shape = RoundedCornerShape(18.dp),
                                    border = BorderStroke(1.2.dp, if (syncState.connected) palette.accent.copy(alpha = 0.6f) else palette.border),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Icon(Icons.Outlined.Sync, contentDescription = null, tint = palette.accentInk)
                                            Text("Full-Duplex Live Sync", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.fg)
                                        }
                                        Text(
                                            text = "Direct Wi-Fi socket with instant two-way push, offline merge, and conflict copy preservation. Zero cloud, zero data loss.",
                                            fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, color = palette.fg3
                                        )
                                        Text(
                                            text = "Status: ${syncState.statusText}",
                                            fontFamily = JetBrainsMonoFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp,
                                            color = if (syncState.connected) palette.accentInk else palette.fg2
                                        )
                                        if (syncState.error.isNotBlank()) {
                                            Text(syncState.error, fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.errorInk)
                                        }

                                        if (syncState.discovered.isNotEmpty()) {
                                            Text("Nearby Dmon laptops:", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg3)
                                            syncState.discovered.forEach { d ->
                                                Surface(
                                                    color = palette.elevated,
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable {
                                                            hostInput = d.host
                                                            portInput = d.port.toString()
                                                        }
                                                ) {
                                                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        Icon(Icons.Outlined.Laptop, null, tint = palette.accentInk, modifier = Modifier.size(18.dp))
                                                        Spacer(Modifier.width(8.dp))
                                                        Text("${d.deviceName} (${d.host}:${d.port})", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg)
                                                    }
                                                }
                                            }
                                        }

                                        DmonTextField(palette, hostInput, { hostInput = it }, "Laptop IP (e.g. 192.168.1.10)")
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Box(Modifier.weight(1f)) { DmonTextField(palette, portInput, { portInput = it }, "Port (47821)") }
                                            Box(Modifier.weight(1.2f)) { DmonTextField(palette, pinInput, { pinInput = it }, "6-digit PIN") }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = {
                                                    if (syncState.connected) syncClient.disconnect()
                                                    else syncClient.connect(hostInput, portInput.toIntOrNull() ?: 47821, pinInput)
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                                                shape = RoundedCornerShape(12.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text(if (syncState.connected) "Disconnect" else "Connect Live", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    if (syncState.connected) syncClient.requestResync()
                                                    else syncClient.startDiscovery()
                                                },
                                                border = BorderStroke(1.dp, palette.border),
                                                shape = RoundedCornerShape(12.dp)
                                            ) {
                                                Text(if (syncState.connected) "Resync" else "Discover", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg)
                                            }
                                        }
                                    }
                                }
                            }

                            // Dmon Theme Picker
                            item {
                                Surface(
                                    color = palette.surface,
                                    shape = RoundedCornerShape(18.dp),
                                    border = BorderStroke(1.dp, palette.border),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("Dmon Theme", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.fg)
                                        themes.chunked(3).forEach { row ->
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                                row.forEach { t ->
                                                    val selected = t.id == activeThemeId
                                                    Surface(
                                                        color = t.surface,
                                                        shape = RoundedCornerShape(12.dp),
                                                        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) t.accent else t.border),
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clickable {
                                                                activeThemeId = t.id
                                                                store.themeId = t.id
                                                            }
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                        ) {
                                                            Box(Modifier.size(10.dp).clip(CircleShape).background(t.accent))
                                                            Text(
                                                                t.id.replaceFirstChar { it.uppercase() },
                                                                fontFamily = JetBrainsMonoFamily,
                                                                fontSize = 10.5.sp,
                                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                                color = t.fg,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Backup & Export
                            item {
                                Surface(
                                    color = palette.surface,
                                    shape = RoundedCornerShape(18.dp),
                                    border = BorderStroke(1.dp, palette.border),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("Backup & Export", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.fg)
                                        Text("Auto-saved with rolling backup + 7-day daily history.", fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, color = palette.fg3)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(
                                                onClick = { exportJsonLauncher.launch("dmon-notes-backup.json") },
                                                border = BorderStroke(1.dp, palette.border),
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.weight(1f)
                                            ) { Text("Export", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg) }
                                            OutlinedButton(
                                                onClick = { importJsonLauncher.launch(arrayOf("application/json")) },
                                                border = BorderStroke(1.dp, palette.border),
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.weight(1f)
                                            ) { Text("Import", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg) }
                                            OutlinedButton(
                                                onClick = { exportMdLauncher.launch("dmon-notes.md") },
                                                border = BorderStroke(1.dp, palette.border),
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.weight(1f)
                                            ) { Text(".md", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg) }
                                        }
                                    }
                                }
                            }
                            item { Spacer(Modifier.height(12.dp)) }
                        }
                    }
                }
            }
        }

        if (showEditor) {
            NoteEditorDialog(
                palette = palette,
                headings = payload.headings,
                initial = editingNote ?: Note(date = selectedDate, heading = "General"),
                onDismiss = { showEditor = false },
                onSave = { n ->
                    if (n.id.isBlank()) {
                        store.addNote(n.date, n.heading, n.title, n.body, n.color, n.pinned, n.checklist)
                    } else {
                        store.updateNote(n)
                    }
                    showEditor = false
                }
            )
        }
    }
}

@Composable
private fun QuickCaptureCard(
    palette: DmonPalette,
    text: String,
    placeholder: String = "> Write sticky… (#Heading, or [ ] task)",
    onTextChange: (String) -> Unit,
    onSave: () -> Unit,
    onOpenFullEditor: () -> Unit
) {
    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.6.dp, palette.accent),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.accent)
                    .clickable { onOpenFullEditor() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Outlined.NoteAdd, null, tint = palette.onAccent, modifier = Modifier.size(20.dp))
                Text(
                    "New sticky note",
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = palette.onAccent
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.bg1)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    textStyle = TextStyle(color = palette.fg, fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (text.isEmpty()) Text(placeholder, color = palette.fg3, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                        inner()
                    }
                )
                if (text.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Save",
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = palette.accentInk,
                        modifier = Modifier.clickable { onSave() }
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterChipPill(palette: DmonPalette, label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) palette.accent.copy(alpha = 0.16f) else palette.surface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (selected) palette.accentInk else palette.border),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(
            text = label,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) palette.accentInk else palette.fg2,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun StickyNoteCard(
    palette: DmonPalette,
    note: Note,
    onEdit: () -> Unit,
    onPin: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onToggleCheck: (String) -> Unit,
    onConflictRestore: (String) -> Unit,
    onConflictSplit: (String) -> Unit,
    onConflictDismiss: (String) -> Unit
) {
    val isDefault = note.color == "default"
    val tint = palette.swatch(note.color)
    val activeChecks = note.checklist.filterNot { it.deleted }

    Surface(
        color = if (isDefault) palette.surface else tint.copy(alpha = if (palette.isLight) 0.12f else 0.08f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(if (note.pinned) 1.5.dp else 1.dp, if (note.pinned) tint.copy(alpha = 0.65f) else if (isDefault) palette.border else tint.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onEdit() }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    color = if (isDefault) palette.elevated else tint.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(7.dp)
                ) {
                    Text(
                        "#${note.heading}",
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDefault) palette.fg2 else palette.readable(tint),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Text(note.date, fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp, color = palette.fg3, modifier = Modifier.weight(1f))
                if (note.pinned) Icon(Icons.Outlined.PushPin, "Pinned", tint = palette.accentInk, modifier = Modifier.size(15.dp))
            }
            if (note.title.isNotBlank()) {
                Text(note.title, fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = palette.fg)
            }
            if (note.body.isNotBlank()) {
                Text(note.body, fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.fg2, lineHeight = 18.sp)
            }
            if (activeChecks.isNotEmpty()) {
                val done = activeChecks.count { it.done }
                LinearProgressIndicator(
                    progress = { done.toFloat() / activeChecks.size },
                    color = palette.accent,
                    trackColor = palette.elevated,
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                )
                activeChecks.forEach { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleCheck(item.id) }
                            .padding(vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = if (item.done) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                            contentDescription = null,
                            tint = if (item.done) palette.accentInk else palette.fg3,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            item.text,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.sp,
                            color = if (item.done) palette.fg3 else palette.fg,
                            textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None
                        )
                    }
                }
            }
            note.conflicts.forEach { cf ->
                Surface(
                    color = palette.warning.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, palette.warning.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Conflict copy preserved", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 11.sp, color = palette.warningInk)
                        Text("${cf.title} ${cf.body}".trim(), fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Restore", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.accentInk, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onConflictRestore(cf.id) })
                            Text("Split", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg, modifier = Modifier.clickable { onConflictSplit(cf.id) })
                            Text("Dismiss", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg3, modifier = Modifier.clickable { onConflictDismiss(cf.id) })
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.PushPin, "Pin", tint = if (note.pinned) palette.accentInk else palette.fg3, modifier = Modifier.size(18.dp).clickable { onPin() })
                    Icon(Icons.Outlined.ContentCopy, "Copy", tint = palette.fg3, modifier = Modifier.size(18.dp).clickable { onCopy() })
                    Icon(Icons.Outlined.Share, "Share", tint = palette.fg3, modifier = Modifier.size(18.dp).clickable { onShare() })
                }
                Icon(Icons.Outlined.DeleteOutline, "Delete", tint = palette.errorInk, modifier = Modifier.size(18.dp).clickable { onDelete() })
            }
        }
    }
}

@Composable
private fun EmptyNotesCard(palette: DmonPalette, message: String) {
    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Outlined.StickyNote2, null, tint = palette.fg3, modifier = Modifier.size(28.dp))
            Text(message, fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.fg3)
        }
    }
}

@Composable
private fun CalendarCard(
    palette: DmonPalette,
    selectedDate: String,
    todayDate: String,
    counts: Map<String, Int>,
    onPick: (String) -> Unit
) {
    var month by remember { mutableStateOf(YearMonth.now()) }
    val firstDay = month.atDay(1)
    val leadingBlanks = firstDay.dayOfWeek.value - 1
    val days = month.lengthOfMonth()
    val cells = List(leadingBlanks) { 0 } + (1..days).toList()

    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),
                    fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = palette.fg,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.Outlined.ChevronLeft, "Prev", tint = palette.fg2, modifier = Modifier.size(24.dp).clickable { month = month.minusMonths(1) })
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Outlined.ChevronRight, "Next", tint = palette.fg2, modifier = Modifier.size(24.dp).clickable { month = month.plusMonths(1) })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("M", "T", "W", "T", "F", "S", "S").forEach { d ->
                    Text(d, fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg3, modifier = Modifier.weight(1f))
                }
            }
            cells.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth()) {
                    for (i in 0 until 7) {
                        val day = week.getOrElse(i) { 0 }
                        if (day == 0) {
                            Spacer(Modifier.weight(1f).height(36.dp))
                        } else {
                            val iso = month.atDay(day).toString()
                            val isSelected = iso == selectedDate
                            val isToday = iso == todayDate
                            val hasNotes = (counts[iso] ?: 0) > 0
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) palette.accent else Color.Transparent)
                                    .border(
                                        if (isToday && !isSelected) 1.dp else 0.dp,
                                        if (isToday && !isSelected) palette.accentInk else Color.Transparent,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { onPick(iso) }
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        "$day",
                                        fontFamily = JetBrainsMonoFamily,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) palette.onAccent else if (isToday) palette.accentInk else palette.fg
                                    )
                                    if (hasNotes) {
                                        Box(
                                            Modifier
                                                .size(4.dp)
                                                .clip(CircleShape)
                                                .background(if (isSelected) palette.onAccent else palette.accentInk)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DmonTextField(palette: DmonPalette, value: String, onValueChange: (String) -> Unit, placeholder: String, minLines: Int = 1) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        minLines = minLines,
        textStyle = TextStyle(color = palette.fg, fontFamily = JetBrainsMonoFamily, fontSize = 13.sp),
        cursorBrush = SolidColor(palette.accent),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.bg1)
            .border(1.dp, palette.border, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        decorationBox = { inner ->
            if (value.isEmpty()) Text(placeholder, color = palette.fg3, fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp)
            inner()
        }
    )
}

@Composable
private fun NoteEditorDialog(
    palette: DmonPalette,
    headings: List<String>,
    initial: Note,
    onDismiss: () -> Unit,
    onSave: (Note) -> Unit
) {
    var title by remember { mutableStateOf(initial.title) }
    var body by remember { mutableStateOf(initial.body) }
    var date by remember { mutableStateOf(initial.date) }
    var heading by remember { mutableStateOf(initial.heading) }
    var color by remember { mutableStateOf(initial.color) }
    var pinned by remember { mutableStateOf(initial.pinned) }
    var checks by remember { mutableStateOf(initial.checklist) }
    var newCheck by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            color = palette.surface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.2.dp, palette.border),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (initial.id.isBlank()) "New sticky note" else "Edit sticky note",
                        fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = palette.fg,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.Outlined.PushPin, "Pin", tint = if (pinned) palette.accentInk else palette.fg3, modifier = Modifier.size(22.dp).clickable { pinned = !pinned })
                    Spacer(Modifier.width(12.dp))
                    Icon(Icons.Outlined.Close, "Close", tint = palette.fg2, modifier = Modifier.size(22.dp).clickable { onDismiss() })
                }
                DmonTextField(palette, date, { date = it }, "YYYY-MM-DD")
                DmonTextField(palette, heading, { heading = it }, "Heading (e.g. Work, Ideas)")
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    headings.forEach { h ->
                        FilterChipPill(palette, "#$h", heading.equals(h, true)) { heading = h }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("default", "lime", "blue", "amber", "mint", "rose", "violet", "cyan").forEach { key ->
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(if (key == "default") palette.elevated else palette.swatch(key))
                                .border(if (color == key) 2.dp else 1.dp, if (color == key) palette.fg else palette.border, CircleShape)
                                .clickable { color = key }
                        )
                    }
                }
                DmonTextField(palette, title, { title = it }, "Title…")
                DmonTextField(palette, body, { body = it }, "Write your note…", minLines = 5)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { DmonTextField(palette, newCheck, { newCheck = it }, "Add checklist item…") }
                    OutlinedButton(
                        onClick = {
                            if (newCheck.isNotBlank()) {
                                checks = checks + ChecklistItem(UUID.randomUUID().toString(), newCheck.trim(), false, System.currentTimeMillis(), false)
                                newCheck = ""
                            }
                        },
                        border = BorderStroke(1.dp, palette.border),
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("Add", fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, color = palette.fg) }
                }
                checks.filterNot { it.deleted }.forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            if (item.done) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                            null, tint = if (item.done) palette.accentInk else palette.fg3,
                            modifier = Modifier.size(18.dp).clickable {
                                checks = checks.map { if (it.id == item.id) it.copy(done = !it.done, updatedAt = System.currentTimeMillis()) else it }
                            }
                        )
                        Text(item.text, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg, modifier = Modifier.weight(1f))
                        Icon(Icons.Outlined.Close, null, tint = palette.fg3, modifier = Modifier.size(16.dp).clickable {
                            checks = checks.map { if (it.id == item.id) it.copy(deleted = true, updatedAt = System.currentTimeMillis()) else it }
                        })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = onDismiss, border = BorderStroke(1.dp, palette.border), shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                        Text("Cancel", fontFamily = JetBrainsMonoFamily, color = palette.fg)
                    }
                    Button(
                        onClick = { onSave(initial.copy(title = title, body = body, date = date, heading = heading, color = color, pinned = pinned, checklist = checks)) },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Save", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

@Composable
private fun DmonNotesLogo(palette: DmonPalette, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sx = size.width / 512f
        val sy = size.height / 512f
        val pageFill = if (palette.isLight) Color.White else Color(0xFFF4F6F8)
        val pageStack = if (palette.isLight) Color(0xFFE1E7ED) else Color(0xFFCFD7E0)
        val lineFill = if (palette.isLight) Color(0xFFC6CFD8) else Color(0xFFB9C3CE)

        drawRoundRect(palette.bg1, Offset.Zero, Size(512f * sx, 512f * sy), CornerRadius(108f * sx, 108f * sy))
        drawRoundRect(palette.border, Offset(5f * sx, 5f * sy), Size(502f * sx, 502f * sy), CornerRadius(104f * sx, 104f * sy), style = Stroke(10f * sx))
        drawRoundRect(palette.surface, Offset(122f * sx, 72f * sy), Size(286f * sx, 366f * sy), CornerRadius(40f * sx, 40f * sy))
        drawRoundRect(pageStack, Offset(138f * sx, 364f * sy), Size(262f * sx, 62f * sy), CornerRadius(24f * sx, 24f * sy))
        drawRoundRect(palette.elevated, Offset(126f * sx, 72f * sy), Size(72f * sx, 354f * sy), CornerRadius(34f * sx, 34f * sy))
        listOf(136f, 196f, 256f, 316f).forEach { ry ->
            drawLine(palette.border, Offset(118f * sx, ry * sy), Offset(192f * sx, ry * sy), strokeWidth = 14f * sx, cap = StrokeCap.Round)
        }
        drawRoundRect(palette.accent, Offset(188f * sx, 74f * sy), Size(10f * sx, 296f * sy), CornerRadius(5f * sx, 5f * sy))
        drawRoundRect(pageFill, Offset(198f * sx, 72f * sy), Size(208f * sx, 302f * sy), CornerRadius(32f * sx, 32f * sy))
        drawRect(pageFill, Offset(198f * sx, 72f * sy), Size(36f * sx, 302f * sy))
        drawRoundRect(palette.surface, Offset(228f * sx, 114f * sy), Size(118f * sx, 12f * sy), CornerRadius(6f * sx, 6f * sy))
        drawRoundRect(palette.accent, Offset(354f * sx, 114f * sy), Size(24f * sx, 12f * sy), CornerRadius(6f * sx, 6f * sy))
        listOf(148f, 148f, 134f, 148f, 142f, 148f, 116f, 84f).forEachIndexed { i, w ->
            drawRoundRect(lineFill, Offset(228f * sx, (148f + i * 24f) * sy), Size(w * sx, 8f * sy), CornerRadius(4f * sx, 4f * sy))
        }
        drawRoundRect(palette.surface, Offset(126f * sx, 374f * sy), Size(70f * sx, 56f * sy), CornerRadius(22f * sx, 22f * sy))
        val ribbon = Path().apply {
            moveTo(218f * sx, 374f * sy)
            lineTo(264f * sx, 374f * sy)
            lineTo(264f * sx, 466f * sy)
            lineTo(241f * sx, 446f * sy)
            lineTo(218f * sx, 466f * sy)
            close()
        }
        drawPath(ribbon, palette.accent)
    }
}

private fun formatLongDate(iso: String, today: String): String {
    if (iso == today) return "Today's notes."
    return runCatching {
        LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("MMM d, yyyy")) + "."
    }.getOrDefault(iso)
}
