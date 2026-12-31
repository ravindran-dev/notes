// SPDX-License-Identifier: MIT
package org.dmon.notes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.dmon.notes.data.*
import org.dmon.notes.sync.DuplexSyncClient
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.UUID

private enum class Tab(val label: String, val icon: ImageVector) {
    TODAY("Today", Icons.Rounded.Today),
    DATES("Dates", Icons.Rounded.CalendarMonth),
    HEADINGS("Headings", Icons.Rounded.Tag),
    SETTINGS("Settings", Icons.Rounded.Tune)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StickyNotesApp(store: NoteStore, syncClient: DuplexSyncClient) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val themes = remember { ThemeManager.loadThemes(context) }

    var activeThemeId by remember { mutableStateOf(store.themeId) }
    var matchPcTheme by remember { mutableStateOf(store.matchPcTheme) }

    val payload by store.payload.collectAsState()
    val syncState by syncClient.state.collectAsState()

    val syncedPalette = remember(syncState.syncedThemeJson) {
        if (syncState.syncedThemeJson.isNotBlank()) ThemeManager.fromJsonString(syncState.syncedThemeJson) else null
    }
    val palette = if (matchPcTheme && syncedPalette != null) {
        syncedPalette
    } else {
        themes.firstOrNull { it.id == activeThemeId } ?: themes.first()
    }

    var currentTab by remember { mutableStateOf(Tab.TODAY) }
    var selectedDate by remember { mutableStateOf(store.todayIso()) }
    var activeHeadingFilter by remember { mutableStateOf("") }
    var quickText by remember { mutableStateOf("") }
    var editingNote by remember { mutableStateOf<Note?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var lastDeleted by remember { mutableStateOf<Note?>(null) }
    val snackbarHost = remember { SnackbarHostState() }
    val keyboardOpen = WindowInsets.isImeVisible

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

    val onDelete: (Note) -> Unit = { n ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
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
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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

    MaterialTheme(colorScheme = colorScheme) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.bg0)
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHost,
                        modifier = Modifier.padding(bottom = if (keyboardOpen) 8.dp else 86.dp)
                    ) { data ->
                        Snackbar(
                            containerColor = palette.elevated,
                            contentColor = palette.fg,
                            actionColor = palette.accentInk,
                            shape = RoundedCornerShape(14.dp),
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
                        DmonNotesLogo(palette = palette, modifier = Modifier.size(34.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Dmon Notes",
                            fontFamily = JetBrainsMonoFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = palette.fg,
                            modifier = Modifier.weight(1f)
                        )
                        val pillBg by animateColorAsState(
                            if (syncState.connected) palette.accent.copy(alpha = 0.14f) else palette.surface,
                            label = "syncPillBg"
                        )
                        Surface(
                            color = pillBg,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(
                                1.dp,
                                if (syncState.connected) palette.accent.copy(alpha = 0.55f) else palette.border
                            ),
                            modifier = Modifier
                                .height(34.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentTab = Tab.SETTINGS
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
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
                }
            ) { innerPadding ->
                val bottomClearance = if (keyboardOpen) 16.dp else 98.dp
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = innerPadding.calculateTopPadding())
                        .imePadding()
                ) {
                    when (currentTab) {
                        Tab.TODAY -> {
                            val today = store.todayIso()
                            val todayNotes = payload.notes.filter {
                                !it.archived &&
                                    it.date == today &&
                                    (activeHeadingFilter.isEmpty() || it.heading.equals(activeHeadingFilter, true))
                            }
                            LazyColumn(
                                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = bottomClearance),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = "Today's notes.",
                                            fontFamily = JetBrainsMonoFamily,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 27.sp,
                                            letterSpacing = (-0.5).sp,
                                            color = palette.fg
                                        )
                                        Text(
                                            text = "${todayNotes.size} note${if (todayNotes.size == 1) "" else "s"} · ${syncState.statusText}",
                                            fontFamily = JetBrainsMonoFamily,
                                            fontSize = 12.5.sp,
                                            color = if (syncState.connected) palette.accentInk else palette.fg3
                                        )
                                    }
                                }

                                item {
                                    QuickCaptureCard(
                                        palette = palette,
                                        headings = payload.headings,
                                        text = quickText,
                                        onTextChange = { quickText = it },
                                        onSave = {
                                            if (quickText.isNotBlank()) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                store.quickCapture(today, activeHeadingFilter.ifEmpty { "General" }, quickText)
                                                quickText = ""
                                            }
                                        },
                                        onOpenFullEditor = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            editingNote = Note(date = today, heading = activeHeadingFilter.ifEmpty { "General" })
                                            showEditor = true
                                        }
                                    )
                                }

                                item {
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilterChipPill(palette, "All", activeHeadingFilter.isEmpty()) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            activeHeadingFilter = ""
                                        }
                                        payload.headings.forEach { h ->
                                            FilterChipPill(palette, "#$h", activeHeadingFilter.equals(h, true)) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                                            onPin = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                store.togglePin(note.id)
                                            },
                                            onCopy = { onCopy(note) },
                                            onShare = { onShare(note) },
                                            onDelete = { onDelete(note) },
                                            onToggleCheck = { itemId ->
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                store.toggleCheckItem(note.id, itemId)
                                            },
                                            onConflictRestore = { cid -> store.resolveConflictRestore(note.id, cid) },
                                            onConflictSplit = { cid -> store.resolveConflictSplit(note.id, cid) },
                                            onConflictDismiss = { cid -> store.resolveConflictDismiss(note.id, cid) }
                                        )
                                    }
                                }
                            }
                        }

                        Tab.DATES -> {
                            val dateCounts = payload.notes.filterNot { it.archived }.groupingBy { it.date }.eachCount()
                            val dateNotes = payload.notes.filter { !it.archived && it.date == selectedDate }
                            LazyColumn(
                                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = bottomClearance),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                item {
                                    Text(
                                        text = formatLongDate(selectedDate, store.todayIso()),
                                        fontFamily = JetBrainsMonoFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 25.sp,
                                        letterSpacing = (-0.5).sp,
                                        color = palette.fg
                                    )
                                }
                                item {
                                    CalendarCard(
                                        palette = palette,
                                        selectedDate = selectedDate,
                                        todayDate = store.todayIso(),
                                        counts = dateCounts,
                                        onPick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            selectedDate = it
                                        }
                                    )
                                }
                                item {
                                    QuickCaptureCard(
                                        palette = palette,
                                        headings = payload.headings,
                                        text = quickText,
                                        placeholder = "Add note for $selectedDate…",
                                        onTextChange = { quickText = it },
                                        onSave = {
                                            if (quickText.isNotBlank()) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                            }
                        }

                        Tab.HEADINGS -> {
                            var newHeading by remember { mutableStateOf("") }
                            val filtered = payload.notes.filter {
                                !it.archived && (activeHeadingFilter.isEmpty() || it.heading.equals(activeHeadingFilter, true))
                            }
                            LazyColumn(
                                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = bottomClearance),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                item {
                                    Text(
                                        text = if (activeHeadingFilter.isEmpty()) "Headings." else "#$activeHeadingFilter.",
                                        fontFamily = JetBrainsMonoFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 27.sp,
                                        letterSpacing = (-0.5).sp,
                                        color = palette.fg
                                    )
                                }
                                item {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Box(Modifier.weight(1f)) {
                                            DmonTextField(
                                                palette = palette,
                                                value = newHeading,
                                                onValueChange = { newHeading = it },
                                                placeholder = "New heading name…",
                                                imeAction = ImeAction.Done,
                                                onDone = {
                                                    if (newHeading.isNotBlank()) {
                                                        store.addHeading(newHeading.trim())
                                                        newHeading = ""
                                                    }
                                                }
                                            )
                                        }
                                        Button(
                                            onClick = {
                                                if (newHeading.isNotBlank()) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    store.addHeading(newHeading.trim())
                                                    newHeading = ""
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 18.dp),
                                            modifier = Modifier.height(46.dp)
                                        ) {
                                            Text("Add", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 13.sp)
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
                            }
                        }

                        Tab.SETTINGS -> {
                            var hostInput by remember { mutableStateOf(store.syncHost) }
                            var portInput by remember { mutableStateOf(store.syncPort.toString()) }
                            var pinInput by remember { mutableStateOf(store.syncPin) }

                            LazyColumn(
                                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = bottomClearance),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                item {
                                    Text(
                                        text = "Settings & Sync.",
                                        fontFamily = JetBrainsMonoFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 27.sp,
                                        letterSpacing = (-0.5).sp,
                                        color = palette.fg
                                    )
                                }

                                // Full-Duplex Sync card
                                item {
                                    Surface(
                                        color = palette.surface,
                                        shape = RoundedCornerShape(20.dp),
                                        border = BorderStroke(
                                            1.2.dp,
                                            if (syncState.connected) palette.accent.copy(alpha = 0.6f) else palette.border
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Icon(Icons.Rounded.Sync, contentDescription = null, tint = palette.accentInk, modifier = Modifier.size(22.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text("Full-Duplex Live Sync", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.fg, maxLines = 1)
                                                    Text(syncState.statusText, fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = if (syncState.connected) palette.accentInk else palette.fg3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                            LaunchedEffect(syncState.connected, syncState.peerName) {
                                                if (store.syncHost.isNotBlank()) hostInput = store.syncHost
                                                portInput = store.syncPort.toString()
                                            }
                                            if (syncState.error.isNotBlank()) {
                                                Text(syncState.error, fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, color = palette.errorInk)
                                            }
                                            if (syncState.discovered.isNotEmpty()) {
                                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text("Nearby Dmon laptops", fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg3)
                                                    syncState.discovered.forEach { d ->
                                                        Surface(
                                                            color = palette.elevated,
                                                            shape = RoundedCornerShape(12.dp),
                                                            border = BorderStroke(1.dp, palette.border),
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .clickable {
                                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                    hostInput = d.host
                                                                    portInput = d.port.toString()
                                                                }
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                                                verticalAlignment = Alignment.CenterVertically
                                                            ) {
                                                                Icon(Icons.Rounded.Laptop, null, tint = palette.accentInk, modifier = Modifier.size(18.dp))
                                                                Spacer(Modifier.width(10.dp))
                                                                Text("${d.deviceName} (${d.host}:${d.port})", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            DmonTextField(palette, hostInput, { hostInput = it }, "Laptop IP (e.g. 192.168.1.10)", keyboardType = KeyboardType.Uri)
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Box(Modifier.weight(1f)) { DmonTextField(palette, portInput, { portInput = it }, "Port", keyboardType = KeyboardType.Number) }
                                                Box(Modifier.weight(1.25f)) { DmonTextField(palette, pinInput, { pinInput = it }, "6-digit PIN", keyboardType = KeyboardType.Number) }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                Button(
                                                    onClick = {
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        if (syncState.connected) syncClient.disconnect()
                                                        else syncClient.connect(hostInput, portInput.toIntOrNull() ?: 47821, pinInput)
                                                    },
                                                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                                                    shape = RoundedCornerShape(14.dp),
                                                    modifier = Modifier.weight(1f).height(48.dp)
                                                ) {
                                                    Text(if (syncState.connected) "Disconnect" else "Connect Live", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                }
                                                OutlinedButton(
                                                    onClick = {
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        if (syncState.connected) syncClient.requestResync()
                                                        else syncClient.startDiscovery()
                                                    },
                                                    border = BorderStroke(1.dp, palette.border),
                                                    shape = RoundedCornerShape(14.dp),
                                                    modifier = Modifier.height(48.dp)
                                                ) {
                                                    Text(if (syncState.connected) "Resync" else "Discover", fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.fg)
                                                }
                                            }
                                        }
                                    }
                                }

                                // Dmon Theme Picker with Match my PC live sync
                                item {
                                    Surface(
                                        color = palette.surface,
                                        shape = RoundedCornerShape(20.dp),
                                        border = BorderStroke(1.dp, palette.border),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                                Column(Modifier.weight(1f)) {
                                                    Text("Match my PC theme", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = palette.fg)
                                                    Text(
                                                        if (matchPcTheme && syncedPalette != null) "Synced: ${syncedPalette.name}"
                                                        else if (matchPcTheme) "Waiting for desktop theme…"
                                                        else "Using manual phone theme",
                                                        fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, color = palette.fg3
                                                    )
                                                }
                                                Switch(
                                                    checked = matchPcTheme,
                                                    onCheckedChange = {
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        matchPcTheme = it
                                                        store.matchPcTheme = it
                                                    },
                                                    colors = SwitchDefaults.colors(
                                                        checkedThumbColor = palette.onAccent,
                                                        checkedTrackColor = palette.accent,
                                                        uncheckedThumbColor = palette.fg2,
                                                        uncheckedTrackColor = palette.elevated,
                                                        uncheckedBorderColor = palette.border
                                                    )
                                                )
                                            }
                                            HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                                            themes.chunked(3).forEach { row ->
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                                    row.forEach { t ->
                                                        val selected = !matchPcTheme && t.id == activeThemeId
                                                        Surface(
                                                            color = t.surface,
                                                            shape = RoundedCornerShape(12.dp),
                                                            border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) t.accent else t.border),
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .height(44.dp)
                                                                .clickable {
                                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                    matchPcTheme = false
                                                                    store.matchPcTheme = false
                                                                    activeThemeId = t.id
                                                                    store.themeId = t.id
                                                                }
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 6.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                            ) {
                                                                Box(Modifier.size(8.dp).clip(CircleShape).background(t.accent))
                                                                Text(
                                                                    t.id.replaceFirstChar { it.uppercase() },
                                                                    fontFamily = JetBrainsMonoFamily,
                                                                    fontSize = 10.sp,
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
                                        shape = RoundedCornerShape(20.dp),
                                        border = BorderStroke(1.dp, palette.border),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Text("Backup & Export", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.fg)
                                            Text("Auto-saved with rolling backup + 7-day history.", fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, color = palette.fg3)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                                OutlinedButton(
                                                    onClick = { exportJsonLauncher.launch("dmon-notes-backup.json") },
                                                    border = BorderStroke(1.dp, palette.border),
                                                    shape = RoundedCornerShape(12.dp),
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                    modifier = Modifier.weight(1f).height(44.dp)
                                                ) { Text("Export", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg, maxLines = 1, softWrap = false) }
                                                OutlinedButton(
                                                    onClick = { importJsonLauncher.launch(arrayOf("application/json")) },
                                                    border = BorderStroke(1.dp, palette.border),
                                                    shape = RoundedCornerShape(12.dp),
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                    modifier = Modifier.weight(1f).height(44.dp)
                                                ) { Text("Import", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg, maxLines = 1, softWrap = false) }
                                                OutlinedButton(
                                                    onClick = { exportMdLauncher.launch("dmon-notes.md") },
                                                    border = BorderStroke(1.dp, palette.border),
                                                    shape = RoundedCornerShape(12.dp),
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                    modifier = Modifier.weight(1f).height(44.dp)
                                                ) { Text("Markdown", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg, maxLines = 1, softWrap = false) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Hertix-style floating Liquid Glass Bottom Dock (hides smoothly when keyboard opens!)
            AnimatedVisibility(
                visible = !keyboardOpen,
                enter = slideInVertically(spring(dampingRatio = 0.78f, stiffness = 420f)) { it } + fadeIn(),
                exit = slideOutVertically(spring(stiffness = 500f)) { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                LiquidBottomDock(
                    palette = palette,
                    current = currentTab,
                    onSelect = { tab ->
                        if (tab != currentTab) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentTab = tab
                        }
                    }
                )
            }
        }

        if (showEditor) {
            NoteEditorDialog(
                palette = palette,
                headings = payload.headings,
                initial = editingNote ?: Note(date = selectedDate, heading = "General"),
                onDismiss = { showEditor = false },
                onSave = { n ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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

/**
 * Hertix-style floating liquid glass navigation dock:
 * - Spring-animated sliding pill indicator (dampingRatio 0.68f, stiffness 420f)
 * - Direct horizontal drag-to-scrub between tabs with haptic ticks
 * - Translucent frosted glass shell with specular top edge highlight
 */
@Composable
private fun LiquidBottomDock(
    palette: DmonPalette,
    current: Tab,
    onSelect: (Tab) -> Unit
) {
    val tabs = Tab.entries
    val selectedIndex = tabs.indexOf(current).coerceAtLeast(0)
    val density = LocalDensity.current

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        val dockShape = RoundedCornerShape(50)
        val glassBrush = Brush.verticalGradient(
            if (palette.isLight) {
                listOf(
                    Color.White.copy(alpha = 0.36f),
                    Color.White.copy(alpha = 0.16f)
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.13f),
                    Color.White.copy(alpha = 0.04f)
                )
            }
        )
        val specularBorder = Brush.verticalGradient(
            if (palette.isLight) {
                listOf(
                    Color.White.copy(alpha = 0.78f),
                    Color.Black.copy(alpha = 0.08f),
                    Color.White.copy(alpha = 0.38f)
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.34f),
                    Color.White.copy(alpha = 0.08f),
                    Color.White.copy(alpha = 0.18f)
                )
            }
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .shadow(
                    elevation = 10.dp,
                    shape = dockShape,
                    ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.10f else 0.25f),
                    spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.30f)
                )
                .clip(dockShape)
                .background(glassBrush)
                .border(1.dp, specularBorder, dockShape)
                .padding(4.dp)
                .pointerInput(Unit) {
                    var dragX = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragX = offset.x
                            val idx = ((dragX / size.width.toFloat()) * tabs.size).toInt().coerceIn(0, tabs.lastIndex)
                            onSelect(tabs[idx])
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragX = (dragX + dragAmount).coerceIn(0f, size.width.toFloat())
                            val idx = ((dragX / size.width.toFloat()) * tabs.size).toInt().coerceIn(0, tabs.lastIndex)
                            onSelect(tabs[idx])
                        }
                    )
                }
        ) {
            val spacing = 4.dp
            val slotWidth = (maxWidth - spacing * (tabs.size - 1)) / tabs.size
            val targetOffset = (slotWidth + spacing) * selectedIndex
            val pillOffset by animateDpAsState(
                targetValue = targetOffset,
                animationSpec = spring(dampingRatio = 0.68f, stiffness = 420f),
                label = "LiquidPillTravel"
            )

            // Pure transparent liquid glass selection capsule (Hertix style)
            Box(
                modifier = Modifier
                    .offset(x = pillOffset)
                    .width(slotWidth)
                    .fillMaxHeight()
                    .clip(dockShape)
                    .background(
                        Brush.verticalGradient(
                            if (palette.isLight) {
                                listOf(
                                    Color.Black.copy(alpha = 0.10f),
                                    Color.Black.copy(alpha = 0.04f)
                                )
                            } else {
                                listOf(
                                    Color.White.copy(alpha = 0.22f),
                                    Color.White.copy(alpha = 0.08f)
                                )
                            }
                        )
                    )
                    .border(
                        0.9.dp,
                        Brush.verticalGradient(
                            if (palette.isLight) {
                                listOf(
                                    Color.White.copy(alpha = 0.72f),
                                    Color.Black.copy(alpha = 0.10f)
                                )
                            } else {
                                listOf(
                                    Color.White.copy(alpha = 0.42f),
                                    Color.White.copy(alpha = 0.10f)
                                )
                            }
                        ),
                        dockShape
                    )
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEach { tab ->
                    val active = tab == current
                    val ink by animateColorAsState(
                        if (active) palette.accentInk else palette.fg2.copy(alpha = 0.72f),
                        animationSpec = spring(stiffness = 500f),
                        label = "tabInk"
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(dockShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onSelect(tab) }
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = ink,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 10.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = ink
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickCaptureCard(
    palette: DmonPalette,
    headings: List<String>,
    text: String,
    placeholder: String = "> Write sticky… (#Heading, or [ ] task)",
    onTextChange: (String) -> Unit,
    onSave: () -> Unit,
    onOpenFullEditor: () -> Unit
) {
    val keyboard = LocalSoftwareKeyboardController.current
    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.6.dp, palette.accent),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.accent)
                    .clickable { onOpenFullEditor() }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(Icons.AutoMirrored.Outlined.NoteAdd, null, tint = palette.onAccent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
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
                    .heightIn(min = 46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.bg1)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    textStyle = TextStyle(color = palette.fg, fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, lineHeight = 19.sp),
                    cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(onSend = {
                        if (text.isNotBlank()) {
                            onSave()
                            keyboard?.hide()
                        }
                    }),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (text.isEmpty()) Text(placeholder, color = palette.fg3, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
                        inner()
                    }
                )
                if (text.isNotBlank()) {
                    Button(
                        onClick = { onSave(); keyboard?.hide() },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("Save", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
            // Fast mobile shorthand chips
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    color = palette.elevated,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable {
                        onTextChange(if (text.startsWith("[ ] ")) text else "[ ] $text")
                    }
                ) {
                    Text("+ Task", fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp, color = palette.fg2, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                }
                headings.take(4).forEach { h ->
                    Surface(
                        color = palette.elevated,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.clickable {
                            val clean = text.replace(Regex("^#\\S+\\s*"), "")
                            onTextChange("#$h $clean")
                        }
                    ) {
                        Text("#$h", fontFamily = JetBrainsMonoFamily, fontSize = 10.5.sp, color = palette.accentInk, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                    }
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
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 13.dp)) {
            Text(
                text = label,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) palette.accentInk else palette.fg2
            )
        }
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
        color = if (isDefault) palette.surface else tint.copy(alpha = if (palette.isLight) 0.12f else 0.09f),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            if (note.pinned) 1.5.dp else 1.dp,
            if (note.pinned) tint.copy(alpha = 0.65f) else if (isDefault) palette.border else tint.copy(alpha = 0.35f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
            .clickable { onEdit() }
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    color = if (isDefault) palette.elevated else tint.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        "#${note.heading}",
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDefault) palette.fg2 else palette.readable(tint),
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
                Text(note.date, fontFamily = JetBrainsMonoFamily, fontSize = 11.sp, color = palette.fg3, modifier = Modifier.weight(1f))
                if (note.pinned) Icon(Icons.Rounded.PushPin, "Pinned", tint = palette.accentInk, modifier = Modifier.size(16.dp))
            }
            if (note.title.isNotBlank()) {
                Text(note.title, fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.fg)
            }
            if (note.body.isNotBlank()) {
                Text(note.body, fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.fg2, lineHeight = 19.sp)
            }
            if (activeChecks.isNotEmpty()) {
                val done = activeChecks.count { it.done }
                LinearProgressIndicator(
                    progress = { done.toFloat() / activeChecks.size },
                    color = palette.accent,
                    trackColor = palette.elevated,
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
                )
                activeChecks.forEach { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onToggleCheck(item.id) }
                            .padding(vertical = 5.dp)
                    ) {
                        Icon(
                            imageVector = if (item.done) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                            contentDescription = null,
                            tint = if (item.done) palette.accentInk else palette.fg3,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            item.text,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.5.sp,
                            color = if (item.done) palette.fg3 else palette.fg,
                            textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None
                        )
                    }
                }
            }
            note.conflicts.forEach { cf ->
                Surface(
                    color = palette.warning.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, palette.warning.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Conflict copy preserved", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 11.5.sp, color = palette.warningInk)
                        Text("${cf.title} ${cf.body}".trim(), fontFamily = JetBrainsMonoFamily, fontSize = 11.5.sp, color = palette.fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text("Restore", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.accentInk, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onConflictRestore(cf.id) })
                            Text("Split", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg, modifier = Modifier.clickable { onConflictSplit(cf.id) })
                            Text("Dismiss", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg3, modifier = Modifier.clickable { onConflictDismiss(cf.id) })
                        }
                    }
                }
            }
            // Uniform 40.dp touch targets for all card actions
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    CardActionIcon(Icons.Outlined.PushPin, "Pin", if (note.pinned) palette.accentInk else palette.fg3, onPin)
                    CardActionIcon(Icons.Outlined.ContentCopy, "Copy", palette.fg3, onCopy)
                    CardActionIcon(Icons.Outlined.Share, "Share", palette.fg3, onShare)
                }
                CardActionIcon(Icons.Outlined.DeleteOutline, "Delete", palette.errorInk, onDelete)
            }
        }
    }
}

@Composable
private fun CardActionIcon(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable { onClick() }
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(19.dp))
    }
}

@Composable
private fun EmptyNotesCard(palette: DmonPalette, message: String) {
    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.AutoMirrored.Outlined.StickyNote2, null, tint = palette.fg3, modifier = Modifier.size(30.dp))
            Text(message, fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.fg3, textAlign = TextAlign.Center)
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
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),
                    fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.fg,
                    modifier = Modifier.weight(1f).padding(start = 6.dp)
                )
                CardActionIcon(Icons.Rounded.ChevronLeft, "Previous month", palette.fg2) { month = month.minusMonths(1) }
                CardActionIcon(Icons.Rounded.ChevronRight, "Next month", palette.fg2) { month = month.plusMonths(1) }
            }
            Row(Modifier.fillMaxWidth()) {
                listOf("M", "T", "W", "T", "F", "S", "S").forEach { d ->
                    Text(
                        d,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.fg3,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            cells.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth()) {
                    for (i in 0 until 7) {
                        val day = week.getOrElse(i) { 0 }
                        if (day == 0) {
                            Spacer(Modifier.weight(1f).height(40.dp))
                        } else {
                            val iso = month.atDay(day).toString()
                            val isSelected = iso == selectedDate
                            val isToday = iso == todayDate
                            val hasNotes = (counts[iso] ?: 0) > 0
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .padding(2.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) palette.accent else Color.Transparent)
                                    .border(
                                        if (isToday && !isSelected) 1.2.dp else 0.dp,
                                        if (isToday && !isSelected) palette.accentInk else Color.Transparent,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { onPick(iso) }
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                    Text(
                                        "$day",
                                        fontFamily = JetBrainsMonoFamily,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                        textAlign = TextAlign.Center,
                                        color = if (isSelected) palette.onAccent else if (isToday) palette.accentInk else palette.fg
                                    )
                                    if (hasNotes) {
                                        Spacer(Modifier.height(1.dp))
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
private fun DmonTextField(
    palette: DmonPalette,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    minLines: Int = 1,
    imeAction: ImeAction = ImeAction.Default,
    keyboardType: KeyboardType = KeyboardType.Text,
    onDone: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        minLines = minLines,
        textStyle = TextStyle(color = palette.fg, fontFamily = JetBrainsMonoFamily, fontSize = 13.5.sp, lineHeight = 20.sp),
        cursorBrush = SolidColor(palette.accent),
        keyboardOptions = KeyboardOptions(
            capitalization = if (keyboardType == KeyboardType.Text) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
            keyboardType = keyboardType,
            imeAction = imeAction
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }, onSend = { onDone?.invoke() }),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.bg1)
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        decorationBox = { inner ->
            if (value.isEmpty()) Text(placeholder, color = palette.fg3, fontFamily = JetBrainsMonoFamily, fontSize = 13.sp)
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
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(120)
        focusRequester.requestFocus()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .imePadding()
                .navigationBarsPadding()
                .statusBarsPadding()
                .padding(14.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                color = palette.surface,
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.2.dp, palette.border),
                modifier = Modifier.fillMaxWidth()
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
                            fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = palette.fg,
                            modifier = Modifier.weight(1f)
                        )
                        CardActionIcon(Icons.Outlined.PushPin, "Pin", if (pinned) palette.accentInk else palette.fg3) { pinned = !pinned }
                        CardActionIcon(Icons.Rounded.Close, "Close", palette.fg2, onDismiss)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { DmonTextField(palette, date, { date = it }, "YYYY-MM-DD") }
                        Box(Modifier.weight(1f)) { DmonTextField(palette, heading, { heading = it }, "Heading") }
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        headings.forEach { h ->
                            FilterChipPill(palette, "#$h", heading.equals(h, true)) { heading = h }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf("default", "lime", "blue", "amber", "mint", "rose", "violet", "cyan").forEach { key ->
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(if (key == "default") palette.elevated else palette.swatch(key))
                                    .border(if (color == key) 2.5.dp else 1.dp, if (color == key) palette.fg else palette.border, CircleShape)
                                    .clickable { color = key }
                            )
                        }
                    }
                    DmonTextField(palette, title, { title = it }, "Title…", imeAction = ImeAction.Next, modifier = Modifier.focusRequester(focusRequester))
                    DmonTextField(palette, body, { body = it }, "Write your note…", minLines = 5)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            DmonTextField(
                                palette, newCheck, { newCheck = it }, "Add checklist item…",
                                imeAction = ImeAction.Done,
                                onDone = {
                                    if (newCheck.isNotBlank()) {
                                        checks = checks + ChecklistItem(UUID.randomUUID().toString(), newCheck.trim(), false, System.currentTimeMillis(), false)
                                        newCheck = ""
                                    }
                                }
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                if (newCheck.isNotBlank()) {
                                    checks = checks + ChecklistItem(UUID.randomUUID().toString(), newCheck.trim(), false, System.currentTimeMillis(), false)
                                    newCheck = ""
                                }
                            },
                            border = BorderStroke(1.dp, palette.border),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.height(46.dp)
                        ) { Text("Add", fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, color = palette.fg) }
                    }
                    checks.filterNot { it.deleted }.forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                if (item.done) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                                null, tint = if (item.done) palette.accentInk else palette.fg3,
                                modifier = Modifier.size(20.dp).clickable {
                                    checks = checks.map { if (it.id == item.id) it.copy(done = !it.done, updatedAt = System.currentTimeMillis()) else it }
                                }
                            )
                            Text(item.text, fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.fg, modifier = Modifier.weight(1f))
                            CardActionIcon(Icons.Rounded.Close, "Remove", palette.fg3) {
                                checks = checks.map { if (it.id == item.id) it.copy(deleted = true, updatedAt = System.currentTimeMillis()) else it }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        OutlinedButton(
                            onClick = onDismiss,
                            border = BorderStroke(1.dp, palette.border),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) { Text("Cancel", fontFamily = JetBrainsMonoFamily, fontSize = 13.sp, color = palette.fg) }
                        Button(
                            onClick = { onSave(initial.copy(title = title, body = body, date = date, heading = heading, color = color, pinned = pinned, checklist = checks)) },
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) { Text("Save", fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DmonNotesLogo(palette: DmonPalette, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sx = size.width / 420f
        val sy = size.height / 460f
        val pageFill = if (palette.isLight) Color.White else Color(0xFFF6F8FA)
        val pageStack = if (palette.isLight) Color(0xFFD9E1E9) else Color(0xFFCFD7E0)
        val lineFill = if (palette.isLight) Color(0xFFC2CCD6) else Color(0xFFB3BECA)
        val spineFill = if (palette.isLight) Color(0xFF2B3440) else palette.elevated
        val coverFill = if (palette.isLight) Color(0xFF1D242E) else palette.surface
        val strokeColor = if (palette.isLight) Color(0xFF394452) else palette.border

        // Background-free floating notebook
        val ox = -46f * sx
        val oy = -34f * sy
        drawRoundRect(coverFill, Offset(112f * sx + ox, 58f * sy + oy), Size(298f * sx, 378f * sy), CornerRadius(44f * sx, 44f * sy))
        drawRoundRect(strokeColor, Offset(112f * sx + ox, 58f * sy + oy), Size(298f * sx, 378f * sy), CornerRadius(44f * sx, 44f * sy), style = Stroke(8f * sx))
        drawRoundRect(pageStack, Offset(132f * sx + ox, 360f * sy + oy), Size(274f * sx, 64f * sy), CornerRadius(24f * sx, 24f * sy))
        drawRoundRect(spineFill, Offset(116f * sx + ox, 58f * sy + oy), Size(78f * sx, 374f * sy), CornerRadius(36f * sx, 36f * sy))
        listOf(130f, 192f, 254f, 316f).forEach { ry ->
            drawLine(strokeColor, Offset(108f * sx + ox, ry * sy + oy), Offset(192f * sx + ox, ry * sy + oy), strokeWidth = 14f * sx, cap = StrokeCap.Round)
        }
        drawRoundRect(palette.accent, Offset(186f * sx + ox, 60f * sy + oy), Size(12f * sx, 306f * sy), CornerRadius(6f * sx, 6f * sy))
        drawRoundRect(pageFill, Offset(196f * sx + ox, 58f * sy + oy), Size(214f * sx, 314f * sy), CornerRadius(34f * sx, 34f * sy))
        drawRect(pageFill, Offset(196f * sx + ox, 58f * sy + oy), Size(38f * sx, 314f * sy))
        drawRoundRect(if (palette.isLight) Color(0xFF181D24) else palette.surface, Offset(228f * sx + ox, 102f * sy + oy), Size(122f * sx, 13f * sy), CornerRadius(6.5f * sx, 6.5f * sy))
        drawRoundRect(palette.accent, Offset(358f * sx + ox, 102f * sy + oy), Size(26f * sx, 13f * sy), CornerRadius(6.5f * sx, 6.5f * sy))
        listOf(154f, 154f, 138f, 154f, 146f, 154f, 120f, 88f).forEachIndexed { i, w ->
            drawRoundRect(lineFill, Offset(228f * sx + ox, (140f + i * 26f) * sy + oy), Size(w * sx, 9f * sy), CornerRadius(4.5f * sx, 4.5f * sy))
        }
        drawRoundRect(coverFill, Offset(116f * sx + ox, 372f * sy + oy), Size(78f * sx, 60f * sy), CornerRadius(24f * sx, 24f * sy))
        val ribbon = Path().apply {
            moveTo(216f * sx + ox, 372f * sy + oy)
            lineTo(264f * sx + ox, 372f * sy + oy)
            lineTo(264f * sx + ox, 474f * sy + oy)
            lineTo(240f * sx + ox, 452f * sy + oy)
            lineTo(216f * sx + ox, 474f * sy + oy)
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
