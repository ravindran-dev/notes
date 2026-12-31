// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Controls
import QtQuick.Dialogs
import QtQuick.Layouts

ApplicationWindow {
    id: window
    width: 1080
    height: 760
    minimumWidth: 740
    minimumHeight: 540
    visible: true
    flags: Qt.Window | Qt.FramelessWindowHint
    title: "Dmon Notes"
    color: design.background

    SystemPalette { id: systemColors }

    QtObject {
        id: design
        readonly property var colors: store.theme.colors || ({})
        readonly property bool isLight: (store.theme.mode || "dark") === "light"
        readonly property color background: colors.bg0 || "#090B0E"
        readonly property color sidebar: colors.bg1 || "#101419"
        readonly property color surface: colors.surface || "#181D24"
        readonly property color actionSurface: colors.action || Qt.tint(surface, Qt.alpha(raised, 0.28))
        readonly property color raised: colors.elevated || "#222831"
        readonly property color line: colors.border || "#2A323C"
        readonly property color foreground: colors.fg || "#F4F6F8"
        readonly property color secondaryText: colors.fg2 || "#A4ADB8"
        readonly property color muted: colors.fg3 || "#9AA1AA"
        readonly property color accent: colors.accent || "#B8F53D"
        readonly property color accentText: colors.on_accent || "#0B1003"
        readonly property color danger: colors.error || "#F87171"
        readonly property color warning: colors.warning || "#F5C451"
        readonly property color info: colors.info || "#79AAFF"
        readonly property color success: colors.success || "#48D597"
        readonly property color magenta: colors.magenta || "#C49BFF"
        readonly property color cyan: colors.cyan || "#5FD7E6"
        readonly property color hairline: Qt.tint(surface, Qt.alpha(line, 0.62))
        readonly property color selectedSurface: Qt.tint(raised, Qt.alpha(accent, 0.11))
        readonly property color accentInk: readable(colors.accent_ink || accent)
        readonly property color dangerInk: readable(colors.error_ink || danger)
        readonly property color warningInk: readable(colors.warning_ink || warning)
        readonly property color successInk: readable(colors.success_ink || success)

        function luminance(shade: color): real {
            const part = value => value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4)
            return 0.2126 * part(shade.r) + 0.7152 * part(shade.g) + 0.0722 * part(shade.b)
        }
        function readable(shade: color): color {
            const behind = luminance(Qt.tint(raised, Qt.alpha(accent, 0.14)))
            for (let step = 0; step <= 20; ++step) {
                const ink = Qt.tint(shade, Qt.alpha(foreground, step / 20))
                const front = luminance(ink)
                if ((Math.max(front, behind) + 0.05) / (Math.min(front, behind) + 0.05) >= 4.5) return ink
            }
            return foreground
        }
        function swatchColor(key: string): color {
            switch (key) {
            case "lime": return accent
            case "blue": return info
            case "amber": return warning
            case "mint": return success
            case "rose": return danger
            case "violet": return magenta
            case "cyan": return cyan
            default: return accent
            }
        }
        function readableOn(shade: color, key: string): color {
            return readable(shade)
        }
        function shortDate(iso: string): string {
            if (!iso) return ""
            if (iso === store.todayDate) return "Today"
            const parts = iso.split("-")
            if (parts.length !== 3) return iso
            const dt = new Date(Number(parts[0]), Number(parts[1]) - 1, Number(parts[2]))
            return Qt.formatDate(dt, "MMM d")
        }
        function longDate(iso: string): string {
            if (!iso) return "All dates"
            if (iso === store.todayDate) return "Today's notes."
            const parts = iso.split("-")
            if (parts.length !== 3) return iso
            const dt = new Date(Number(parts[0]), Number(parts[1]) - 1, Number(parts[2]))
            return Qt.formatDate(dt, "MMMM d, yyyy") + "."
        }
        readonly property string family: store.theme.font || ["JetBrainsMono Nerd Font", "JetBrains Mono"]
            .find(name => Qt.fontFamilies().includes(name)) || Qt.application.font.family
        readonly property font font: Qt.font({family: family, pixelSize: 13})
        readonly property int inset: window.width >= 900 ? 28 : 18
        readonly property int radius: 18
        readonly property int transitionMs: 145
    }

    readonly property alias designTokens: design

    property string mode: "date" // "date" | "all" | "pinned" | "conflicts" | "archive" | "heading" | "settings"
    property string selectedDate: startDate && startDate.length === 10 ? startDate : store.todayDate
    property string selectedHeading: ""
    property string headingFilter: ""
    property string searchQuery: ""
    property bool groupByHeading: true
    property var lastDeleted: null
    property string toastText: ""
    property bool toastError: false
    property bool showUndo: false
    property var popoutWindows: ({})

    palette.window: design.background
    palette.base: design.sidebar
    palette.button: design.surface
    palette.windowText: design.foreground
    palette.text: design.foreground
    palette.highlight: design.accent
    palette.highlightedText: design.accentText
    font: design.font

    function showToast(msg, isError, withUndo) {
        toastText = msg
        toastError = isError === true
        showUndo = withUndo === true
        toastTimer.restart()
    }

    function shiftDate(iso, days) {
        const p = iso.split("-")
        const dt = new Date(Number(p[0]), Number(p[1]) - 1, Number(p[2]) + days)
        return String(dt.getFullYear()).padStart(4, "0") + "-"
            + String(dt.getMonth() + 1).padStart(2, "0") + "-"
            + String(dt.getDate()).padStart(2, "0")
    }

    function headingCount(h) {
        let c = 0
        for (const n of store.notes) {
            if (!n.archived && (n.heading || "").toLowerCase() === h.toLowerCase()) c++
        }
        return c
    }

    function filteredNotes() {
        const q = searchQuery.trim().toLowerCase()
        return store.notes.filter(n => {
            if (mode === "archive") {
                if (!n.archived) return false
            } else {
                if (n.archived) return false
            }
            if (mode === "date" && n.date !== selectedDate) return false
            if (mode === "pinned" && !n.pinned) return false
            if (mode === "conflicts" && !(n.conflicts && n.conflicts.length > 0)) return false
            if (mode === "heading" && (n.heading || "").toLowerCase() !== selectedHeading.toLowerCase()) return false
            if (headingFilter && (n.heading || "").toLowerCase() !== headingFilter.toLowerCase()) return false
            if (q.length > 0) {
                const hay = [n.title || "", n.body || "", n.heading || "", n.date || "",
                    (n.checklist || []).map(c => c.text || "").join(" ")].join(" ").toLowerCase()
                if (!hay.includes(q)) return false
            }
            return true
        })
    }

    function groupedNotes(list) {
        const groups = {}
        const order = []
        for (const n of list) {
            const h = n.heading || "General"
            if (!groups[h]) {
                groups[h] = []
                order.push(h)
            }
            groups[h].push(n)
        }
        return order.map(h => ({heading: h, items: groups[h]}))
    }

    function pageTitle() {
        if (mode === "settings") return "Settings & Sync."
        if (mode === "all") return "All notes."
        if (mode === "pinned") return "Pinned notes."
        if (mode === "conflicts") return "Conflicts."
        if (mode === "archive") return "Archive."
        if (mode === "heading") return "#" + selectedHeading + "."
        return design.longDate(selectedDate)
    }

    function pageSubtitle() {
        if (mode === "settings") return "Dmon theme, full-duplex LAN sync, and zero-data-loss backups."
        const count = filteredNotes().length
        const base = count + (count === 1 ? " note" : " notes")
        const sync = store.duplexConnected ? "Live duplex sync active"
            : store.syncEnabled ? "Sync ready · " + store.syncStatus : "Local storage"
        return base + " · " + sync
    }

    function openPopout(noteId) {
        if (popoutWindows[noteId]) {
            popoutWindows[noteId].show()
            popoutWindows[noteId].raise()
            return
        }
        const comp = Qt.createComponent("qrc:/desktop/PopoutNote.qml")
        if (comp.status === Component.Ready) {
            const win = comp.createObject(null, {design: window.designTokens, store: store, noteId: noteId})
            if (win) {
                const map = Object.assign({}, popoutWindows)
                map[noteId] = win
                popoutWindows = map
                win.closing.connect(() => {
                    const next = Object.assign({}, popoutWindows)
                    delete next[noteId]
                    popoutWindows = next
                })
            }
        }
    }

    Shortcut { sequence: "Ctrl+K"; onActivated: searchField.forceActiveFocus() }
    Shortcut { sequence: "Ctrl+F"; onActivated: searchField.forceActiveFocus() }
    Shortcut { sequence: "Ctrl+N"; onActivated: editorDialog.openNew(window.selectedDate, window.mode === "heading" ? window.selectedHeading : (window.headingFilter || "General")) }

    Connections {
        target: store
        function onToastRequested(msg, isError) { window.showToast(msg, isError, false) }
        function onPopoutRequested(id) { window.openPopout(id) }
    }
    Connections {
        target: typeof appBridge !== "undefined" ? appBridge : null
        function onQuickFocusRequested() {
            if (window.mode === "settings") window.mode = "date"
            quickInput.forceActiveFocus()
        }
    }
    Component.onCompleted: {
        miniCal.jumpToDate(selectedDate)
        if (startQuick) quickInput.forceActiveFocus()
    }

    Timer { id: toastTimer; interval: 6000; onTriggered: { window.toastText = ""; window.showUndo = false } }

    NoteEditorDialog {
        id: editorDialog
        design: window.designTokens
        headings: store.headings
        todayDate: store.todayDate
        onSaveNote: (id, date, heading, title, body, color, pinned, checklist) => {
            if (!id) {
                const newId = store.addNote(date, heading, title, body, color, checklist)
                if (pinned) store.togglePin(newId)
                window.showToast("Saved sticky note to " + design.shortDate(date) + " · #" + heading, false, false)
            } else {
                store.updateNote(id, {
                    date: date, heading: heading, title: title,
                    body: body, color: color, pinned: pinned, checklist: checklist
                })
                window.showToast("Note updated", false, false)
            }
        }
    }

    Dialog {
        id: headingDialog
        modal: true
        anchors.centerIn: Overlay.overlay
        width: 360
        padding: 20
        property string editingOld: ""
        background: Rectangle { radius: 16; color: design.surface; border.width: 1.5; border.color: design.line }
        contentItem: ColumnLayout {
            spacing: 12
            Label {
                text: headingDialog.editingOld ? "Rename heading" : "New heading"
                font.family: design.font.family; font.pixelSize: 15; font.weight: Font.Bold; color: design.foreground
            }
            DmonField {
                id: headingInput
                design: window.designTokens
                Layout.fillWidth: true
                placeholderText: "e.g. Work, Journal, Trips…"
                onAccepted: saveHeadingBtn.clicked()
            }
            RowLayout {
                Layout.fillWidth: true
                spacing: 8
                DmonButton {
                    visible: headingDialog.editingOld.length > 0 && store.headings.length > 1
                    design: window.designTokens; variant: "outline"; danger: true; text: "Delete"
                    onClicked: {
                        store.deleteHeading(headingDialog.editingOld, "General")
                        if (window.selectedHeading === headingDialog.editingOld) window.mode = "date"
                        headingDialog.close()
                    }
                }
                Item { Layout.fillWidth: true }
                DmonButton { design: window.designTokens; variant: "outline"; text: "Cancel"; onClicked: headingDialog.close() }
                DmonButton {
                    id: saveHeadingBtn
                    design: window.designTokens; prominent: true; text: "Save"
                    onClicked: {
                        const name = headingInput.text.trim()
                        if (!name) return
                        if (headingDialog.editingOld) {
                            store.renameHeading(headingDialog.editingOld, name)
                            if (window.selectedHeading === headingDialog.editingOld) window.selectedHeading = name
                        } else {
                            store.addHeading(name)
                        }
                        headingDialog.close()
                    }
                }
            }
        }
    }

    FileDialog {
        id: exportJsonDialog
        fileMode: FileDialog.SaveFile
        defaultSuffix: "json"
        nameFilters: ["Dmon Notes JSON (*.json)"]
        onAccepted: {
            const ok = store.exportJson(selectedFile)
            window.showToast(ok ? "Exported backup JSON" : "Export failed", !ok, false)
        }
    }
    FileDialog {
        id: importJsonDialog
        fileMode: FileDialog.OpenFile
        nameFilters: ["Dmon Notes JSON (*.json)"]
        onAccepted: {
            const res = store.importJson(selectedFile)
            if (res.error) window.showToast(res.error, true, false)
            else window.showToast("Merged: +" + res.added + " added, " + res.updated + " updated", false, false)
        }
    }
    FileDialog {
        id: exportMdDialog
        fileMode: FileDialog.SaveFile
        defaultSuffix: "md"
        nameFilters: ["Markdown (*.md)"]
        onAccepted: {
            const ok = store.exportMarkdown(selectedFile, "", "")
            window.showToast(ok ? "Exported Markdown" : "Export failed", !ok, false)
        }
    }

    // Subtle outer hairline frame
    Rectangle {
        anchors.fill: parent
        color: "transparent"
        border.width: 1
        border.color: design.hairline
        z: 100
    }

    RowLayout {
        anchors.fill: parent
        spacing: 0

        // LEFT SIDEBAR
        Rectangle {
            Layout.preferredWidth: 256
            Layout.fillHeight: true
            color: design.sidebar

            Rectangle {
                anchors.right: parent.right
                width: 1
                height: parent.height
                color: design.hairline
            }

            ColumnLayout {
                anchors.fill: parent
                anchors.margins: 14
                spacing: 12

                // Brand header (drag handle)
                RowLayout {
                    Layout.fillWidth: true
                    spacing: 10
                    Image {
                        source: "qrc:/branding/dmon-notes.svg"
                        Layout.preferredWidth: 28
                        Layout.preferredHeight: 28
                        fillMode: Image.PreserveAspectFit
                    }
                    Label {
                        text: "Dmon Notes"
                        font.family: design.font.family
                        font.pixelSize: 15
                        font.weight: Font.Bold
                        color: design.foreground
                        Layout.fillWidth: true
                    }
                    DragHandler { target: null; onActiveChanged: if (active) window.startSystemMove() }
                }

                // Month mini calendar
                MiniCalendar {
                    id: miniCal
                    Layout.fillWidth: true
                    design: window.designTokens
                    selectedDate: window.mode === "date" ? window.selectedDate : ""
                    todayDate: store.todayDate
                    dateCounts: store.dateCounts
                    onDatePicked: iso => {
                        window.selectedDate = iso
                        window.headingFilter = ""
                        window.mode = "date"
                    }
                }

                ScrollView {
                    Layout.fillWidth: true
                    Layout.fillHeight: true
                    clip: true
                    contentWidth: availableWidth

                    ColumnLayout {
                        width: parent.width
                        spacing: 3

                        DmonButton {
                            design: window.designTokens; Layout.fillWidth: true; alignLeft: true; variant: "nav"
                            glyph: "today"; text: "Today"; badge: String(store.dateCounts[store.todayDate] || "")
                            selected: window.mode === "date" && window.selectedDate === store.todayDate
                            onClicked: { window.selectedDate = store.todayDate; window.headingFilter = ""; window.mode = "date"; miniCal.jumpToDate(store.todayDate) }
                        }
                        DmonButton {
                            design: window.designTokens; Layout.fillWidth: true; alignLeft: true; variant: "nav"
                            glyph: "grid"; text: "All dates"
                            selected: window.mode === "all"
                            onClicked: { window.headingFilter = ""; window.mode = "all" }
                        }
                        DmonButton {
                            design: window.designTokens; Layout.fillWidth: true; alignLeft: true; variant: "nav"
                            glyph: "pin"; text: "Pinned"
                            selected: window.mode === "pinned"
                            onClicked: { window.headingFilter = ""; window.mode = "pinned" }
                        }
                        DmonButton {
                            visible: store.conflictCount > 0 || window.mode === "conflicts"
                            design: window.designTokens; Layout.fillWidth: true; alignLeft: true; variant: "nav"
                            glyph: "alert"; text: "Conflicts"; badge: String(store.conflictCount)
                            selected: window.mode === "conflicts"
                            onClicked: { window.headingFilter = ""; window.mode = "conflicts" }
                        }
                        DmonButton {
                            design: window.designTokens; Layout.fillWidth: true; alignLeft: true; variant: "nav"
                            glyph: "archive"; text: "Archive"
                            selected: window.mode === "archive"
                            onClicked: { window.headingFilter = ""; window.mode = "archive" }
                        }

                        // Divider
                        Rectangle {
                            Layout.fillWidth: true
                            Layout.topMargin: 8; Layout.bottomMargin: 6
                            implicitHeight: 1
                            color: design.hairline
                        }

                        // Headings header
                        RowLayout {
                            Layout.fillWidth: true
                            Layout.leftMargin: 8
                            Label {
                                text: "HEADINGS"
                                font.family: design.font.family
                                font.pixelSize: 11
                                font.weight: Font.Bold
                                font.letterSpacing: 1
                                color: design.muted
                                Layout.fillWidth: true
                            }
                            DmonButton {
                                design: window.designTokens; variant: "icon"; glyph: "plus"; text: "Add heading"
                                implicitWidth: 24; implicitHeight: 24
                                onClicked: {
                                    headingDialog.editingOld = ""
                                    headingInput.text = ""
                                    headingDialog.open()
                                    headingInput.forceActiveFocus()
                                }
                            }
                        }

                        Repeater {
                            model: store.headings
                            delegate: RowLayout {
                                required property string modelData
                                Layout.fillWidth: true
                                spacing: 2
                                DmonButton {
                                    design: window.designTokens; Layout.fillWidth: true; alignLeft: true; variant: "nav"
                                    glyph: "hash"; text: modelData
                                    badge: { const c = window.headingCount(modelData); return c > 0 ? String(c) : "" }
                                    selected: window.mode === "heading" && window.selectedHeading === modelData
                                    onClicked: {
                                        window.selectedHeading = modelData
                                        window.headingFilter = ""
                                        window.mode = "heading"
                                    }
                                    onPressAndHold: {
                                        headingDialog.editingOld = modelData
                                        headingInput.text = modelData
                                        headingDialog.open()
                                        headingInput.forceActiveFocus()
                                    }
                                }
                                DmonButton {
                                    design: window.designTokens; variant: "icon"; glyph: "edit"; text: "Rename heading"
                                    implicitWidth: 24; implicitHeight: 24
                                    opacity: 0.45
                                    onClicked: {
                                        headingDialog.editingOld = modelData
                                        headingInput.text = modelData
                                        headingDialog.open()
                                        headingInput.forceActiveFocus()
                                    }
                                }
                            }
                        }

                        Rectangle {
                            Layout.fillWidth: true
                            Layout.topMargin: 8; Layout.bottomMargin: 6
                            implicitHeight: 1
                            color: design.hairline
                        }

                        DmonButton {
                            design: window.designTokens; Layout.fillWidth: true; alignLeft: true; variant: "nav"
                            glyph: "settings"; text: "Settings & Sync"
                            selected: window.mode === "settings"
                            onClicked: window.mode = "settings"
                        }
                    }
                }

                // Live sync status pill at bottom of sidebar
                Rectangle {
                    Layout.fillWidth: true
                    radius: 10
                    color: store.duplexConnected ? Qt.alpha(design.accent, 0.12) : design.surface
                    border.width: 1
                    border.color: store.duplexConnected ? Qt.alpha(design.accent, 0.45) : design.hairline
                    implicitHeight: 36
                    RowLayout {
                        anchors.fill: parent
                        anchors.leftMargin: 10; anchors.rightMargin: 10
                        spacing: 8
                        Rectangle {
                            width: 8; height: 8; radius: 4
                            color: store.duplexConnected ? design.accent
                                : store.syncEnabled ? design.info : design.muted
                        }
                        Label {
                            text: store.syncStatus
                            font.family: design.font.family
                            font.pixelSize: 11
                            color: store.duplexConnected ? design.accentInk : design.muted
                            Layout.fillWidth: true
                            elide: Text.ElideRight
                        }
                    }
                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: window.mode = "settings"
                    }
                }
            }
        }

        // MAIN AREA
        ColumnLayout {
            Layout.fillWidth: true
            Layout.fillHeight: true
            spacing: 0

            // Frameless top bar
            Item {
                Layout.fillWidth: true
                Layout.preferredHeight: 48
                DragHandler { target: null; onActiveChanged: if (active) window.startSystemMove() }
                TapHandler { onDoubleTapped: window.visibility === Window.Maximized ? window.showNormal() : window.showMaximized() }

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: design.inset
                    anchors.rightMargin: 14
                    spacing: 8

                    DmonField {
                        id: searchField
                        design: window.designTokens
                        visible: window.mode !== "settings"
                        Layout.preferredWidth: Math.min(300, window.width * 0.30)
                        implicitHeight: 32
                        font.pixelSize: 12
                        placeholderText: "Search notes… (Ctrl+K)"
                        onTextChanged: window.searchQuery = text
                    }

                    Item { Layout.fillWidth: true }

                    DmonButton {
                        visible: window.mode !== "settings"
                        design: window.designTokens
                        prominent: true
                        glyph: "plus"
                        text: "New note"
                        implicitHeight: 32
                        onClicked: editorDialog.openNew(
                            window.selectedDate,
                            window.mode === "heading" ? window.selectedHeading : (window.headingFilter || "General"))
                    }

                    DmonButton { design: window.designTokens; text: "Minimize"; glyph: "minimize"; variant: "icon"; onClicked: window.showMinimized() }
                    DmonButton { design: window.designTokens; text: "Maximize"; glyph: "maximize"; variant: "icon"; onClicked: window.visibility === Window.Maximized ? window.showNormal() : window.showMaximized() }
                    DmonButton { design: window.designTokens; text: "Close"; glyph: "close"; variant: "icon"; onClicked: window.close() }
                }
            }

            // Content scroll area
            ScrollView {
                id: mainScroll
                Layout.fillWidth: true
                Layout.fillHeight: true
                Layout.leftMargin: design.inset
                Layout.rightMargin: design.inset
                contentWidth: availableWidth
                clip: true

                ColumnLayout {
                    width: mainScroll.availableWidth
                    spacing: 16

                    // Big Dmon-Plus editorial header
                    ColumnLayout {
                        Layout.fillWidth: true
                        Layout.topMargin: 4
                        spacing: 4

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 10
                            Label {
                                Layout.fillWidth: true
                                text: window.pageTitle()
                                textFormat: Text.PlainText
                                font.family: design.font.family
                                font.pixelSize: window.width >= 900 ? 28 : 22
                                font.weight: Font.Bold
                                font.letterSpacing: -0.6
                                color: design.foreground
                            }
                            // Quick date steppers when viewing a date
                            RowLayout {
                                visible: window.mode === "date"
                                spacing: 4
                                DmonButton {
                                    design: window.designTokens; variant: "outline"; glyph: "chevronLeft"; text: "Prev"
                                    implicitHeight: 30
                                    onClicked: {
                                        window.selectedDate = window.shiftDate(window.selectedDate, -1)
                                        miniCal.jumpToDate(window.selectedDate)
                                    }
                                }
                                DmonButton {
                                    design: window.designTokens; variant: "outline"; text: "Today"
                                    implicitHeight: 30
                                    visible: window.selectedDate !== store.todayDate
                                    onClicked: {
                                        window.selectedDate = store.todayDate
                                        miniCal.jumpToDate(window.selectedDate)
                                    }
                                }
                                DmonButton {
                                    design: window.designTokens; variant: "outline"; glyph: "chevronRight"; text: "Next"
                                    implicitHeight: 30
                                    onClicked: {
                                        window.selectedDate = window.shiftDate(window.selectedDate, 1)
                                        miniCal.jumpToDate(window.selectedDate)
                                    }
                                }
                            }
                        }

                        Label {
                            text: window.pageSubtitle()
                            font.family: design.font.family
                            font.pixelSize: 13
                            color: design.muted
                        }
                    }

                    // ==================== NOTES VIEW ====================
                    ColumnLayout {
                        visible: window.mode !== "settings"
                        Layout.fillWidth: true
                        spacing: 16

                        // Signature Dmon-Plus Quick Capture Command Box
                        Rectangle {
                            visible: window.mode !== "archive" && window.mode !== "conflicts"
                            Layout.fillWidth: true
                            radius: 16
                            color: design.surface
                            border.width: quickInput.activeFocus ? 1.8 : 1.2
                            border.color: quickInput.activeFocus ? design.accent : design.hairline
                            implicitHeight: 54

                            RowLayout {
                                anchors.fill: parent
                                anchors.leftMargin: 16; anchors.rightMargin: 10
                                spacing: 10
                                Label {
                                    text: ">"
                                    font.family: design.font.family
                                    font.pixelSize: 16
                                    font.weight: Font.Bold
                                    color: design.accentInk
                                }
                                TextField {
                                    id: quickInput
                                    Layout.fillWidth: true
                                    placeholderText: window.mode === "heading"
                                        ? "Quick sticky under #" + window.selectedHeading + "… (prefix [ ] for task)"
                                        : "Quick sticky for " + design.shortDate(window.selectedDate) + "… (#Heading note, or [ ] task)"
                                    placeholderTextColor: design.muted
                                    color: design.foreground
                                    font.family: design.font.family
                                    font.pixelSize: 14
                                    background: null
                                    onAccepted: {
                                        const defH = window.mode === "heading" ? window.selectedHeading
                                            : (window.headingFilter || "General")
                                        const id = store.quickCapture(window.selectedDate, defH, text)
                                        if (id) {
                                            text = ""
                                            window.showToast("Sticky note saved & synced", false, false)
                                        }
                                    }
                                }
                                DmonButton {
                                    design: window.designTokens
                                    prominent: quickInput.text.trim().length > 0
                                    variant: quickInput.text.trim().length > 0 ? "standard" : "outline"
                                    text: "Save"
                                    implicitHeight: 34
                                    onClicked: quickInput.accepted()
                                }
                            }
                        }

                        // Filter chips + Group toggle
                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 8
                            visible: window.mode !== "heading"
                            ScrollView {
                                Layout.fillWidth: true
                                contentWidth: chipRow.implicitWidth
                                ScrollBar.horizontal.policy: ScrollBar.AsNeeded
                                ScrollBar.vertical.policy: ScrollBar.AlwaysOff
                                Row {
                                    id: chipRow
                                    spacing: 6
                                    DmonButton {
                                        design: window.designTokens
                                        variant: "outline"
                                        selected: window.headingFilter === ""
                                        text: "All headings"
                                        implicitHeight: 30
                                        onClicked: window.headingFilter = ""
                                    }
                                    Repeater {
                                        model: store.headings
                                        delegate: DmonButton {
                                            required property string modelData
                                            design: window.designTokens
                                            variant: "outline"
                                            selected: window.headingFilter === modelData
                                            text: "#" + modelData
                                            implicitHeight: 30
                                            onClicked: window.headingFilter = (window.headingFilter === modelData ? "" : modelData)
                                        }
                                    }
                                }
                            }
                            DmonButton {
                                design: window.designTokens
                                variant: "icon"
                                glyph: window.groupByHeading ? "list" : "grid"
                                text: window.groupByHeading ? "Switch to flat grid" : "Group by heading"
                                onClicked: window.groupByHeading = !window.groupByHeading
                            }
                        }

                        // Empty state
                        Rectangle {
                            visible: window.filteredNotes().length === 0
                            Layout.fillWidth: true
                            radius: 16
                            color: design.surface
                            border.width: 1
                            border.color: design.hairline
                            implicitHeight: 150
                            ColumnLayout {
                                anchors.centerIn: parent
                                spacing: 8
                                DmonIcon {
                                    Layout.alignment: Qt.AlignHCenter
                                    glyph: "note"; ink: design.muted
                                    Layout.preferredWidth: 28; Layout.preferredHeight: 28
                                }
                                Label {
                                    Layout.alignment: Qt.AlignHCenter
                                    text: window.searchQuery ? "No notes match \"" + window.searchQuery + "\""
                                        : window.mode === "archive" ? "Archive is empty."
                                        : "No sticky notes here yet."
                                    font.family: design.font.family; font.pixelSize: 14; color: design.muted
                                }
                                DmonButton {
                                    Layout.alignment: Qt.AlignHCenter
                                    visible: window.mode !== "archive" && window.mode !== "conflicts"
                                    design: window.designTokens; variant: "outline"; glyph: "plus"; text: "Create one"
                                    onClicked: editorDialog.openNew(window.selectedDate, window.mode === "heading" ? window.selectedHeading : "General")
                                }
                            }
                        }

                        // Grouped by heading view
                        Repeater {
                            model: window.groupByHeading && window.mode !== "heading"
                                ? window.groupedNotes(window.filteredNotes())
                                : (window.filteredNotes().length > 0 ? [{heading: "", items: window.filteredNotes()}] : [])

                            delegate: ColumnLayout {
                                required property var modelData
                                Layout.fillWidth: true
                                spacing: 10

                                RowLayout {
                                    visible: modelData.heading.length > 0
                                    Layout.fillWidth: true
                                    Layout.topMargin: 4
                                    spacing: 8
                                    DmonIcon { glyph: "hash"; ink: design.accentInk; Layout.preferredWidth: 15; Layout.preferredHeight: 15 }
                                    Label {
                                        text: modelData.heading
                                        font.family: design.font.family
                                        font.pixelSize: 14
                                        font.weight: Font.Bold
                                        color: design.foreground
                                    }
                                    Label {
                                        text: "(" + modelData.items.length + ")"
                                        font.family: design.font.family
                                        font.pixelSize: 12
                                        color: design.muted
                                    }
                                    Rectangle { Layout.fillWidth: true; height: 1; color: design.hairline }
                                    DmonButton {
                                        design: window.designTokens; variant: "icon"; glyph: "plus"; text: "Add under #" + modelData.heading
                                        implicitWidth: 26; implicitHeight: 26
                                        onClicked: editorDialog.openNew(window.selectedDate, modelData.heading)
                                    }
                                }

                                GridLayout {
                                    Layout.fillWidth: true
                                    columns: mainScroll.availableWidth >= 820 ? 3 : mainScroll.availableWidth >= 520 ? 2 : 1
                                    columnSpacing: 12
                                    rowSpacing: 12

                                    Repeater {
                                        model: modelData.items
                                        delegate: StickyCard {
                                            required property var modelData
                                            Layout.fillWidth: true
                                            Layout.alignment: Qt.AlignTop
                                            design: window.designTokens
                                            note: modelData
                                            onEditRequested: n => editorDialog.openExisting(n)
                                            onPopoutRequested: id => window.openPopout(id)
                                            onPinToggled: id => store.togglePin(id)
                                            onArchiveToggled: id => {
                                                store.toggleArchive(id)
                                                window.showToast(modelData.archived ? "Restored from archive" : "Archived note", false, false)
                                            }
                                            onDuplicateRequested: id => {
                                                store.duplicateNote(id)
                                                window.showToast("Note duplicated", false, false)
                                            }
                                            onCopyRequested: id => {
                                                store.copyText(store.formatNotePlain(id))
                                                window.showToast("Copied to clipboard", false, false)
                                            }
                                            onDeleteRequested: id => {
                                                window.lastDeleted = store.deleteNote(id)
                                                window.showToast("Note deleted", false, true)
                                            }
                                            onCheckToggled: (noteId, itemId) => store.toggleCheckItem(noteId, itemId)
                                            onCheckAdded: (noteId, text) => store.addCheckItem(noteId, text)
                                            onCheckRemoved: (noteId, itemId) => store.removeCheckItem(noteId, itemId)
                                            onConflictRestore: (noteId, cid) => {
                                                store.resolveConflictRestore(noteId, cid)
                                                window.showToast("Restored conflict copy", false, false)
                                            }
                                            onConflictSplit: (noteId, cid) => {
                                                store.resolveConflictSplit(noteId, cid)
                                                window.showToast("Saved conflict copy as a new note", false, false)
                                            }
                                            onConflictDismiss: (noteId, cid) => store.resolveConflictDismiss(noteId, cid)
                                        }
                                    }
                                }
                            }
                        }

                        Item { Layout.preferredHeight: 28 }
                    }

                    // ==================== SETTINGS & SYNC VIEW ====================
                    ColumnLayout {
                        visible: window.mode === "settings"
                        Layout.fillWidth: true
                        spacing: 16

                        // Full-duplex LAN Sync card
                        Rectangle {
                            Layout.fillWidth: true
                            radius: 16
                            color: design.surface
                            border.width: 1
                            border.color: store.duplexConnected ? Qt.alpha(design.accent, 0.55) : design.hairline
                            implicitHeight: syncCol.implicitHeight + 36

                            ColumnLayout {
                                id: syncCol
                                anchors.fill: parent
                                anchors.margins: 18
                                spacing: 12

                                RowLayout {
                                    Layout.fillWidth: true
                                    spacing: 10
                                    DmonIcon { glyph: "sync"; ink: design.accentInk; Layout.preferredWidth: 20; Layout.preferredHeight: 20 }
                                    Label {
                                        text: "Full-Duplex Live Sync (Phone <-> Laptop)"
                                        font.family: design.font.family; font.pixelSize: 15; font.weight: Font.Bold; color: design.foreground
                                        Layout.fillWidth: true
                                    }
                                    DmonSwitch {
                                        design: window.designTokens
                                        text: ""
                                        checked: store.syncEnabled
                                        onToggled: store.setSyncEnabled(checked)
                                    }
                                }

                                Label {
                                    Layout.fillWidth: true
                                    wrapMode: Text.Wrap
                                    font.family: design.font.family; font.pixelSize: 12; color: design.muted
                                    text: "Direct peer-to-peer Wi-Fi connection with auto-discovery, live bidirectional push, soft tombstones, rolling backups, and conflict copy preservation. Zero cloud, zero data loss."
                                }

                                GridLayout {
                                    Layout.fillWidth: true
                                    columns: 2
                                    columnSpacing: 16
                                    rowSpacing: 8

                                    Label { text: "Server address"; font.family: design.font.family; font.pixelSize: 12; color: design.muted }
                                    RowLayout {
                                        spacing: 8
                                        Label {
                                            text: store.localAddresses.join("  ·  ")
                                            font.family: design.font.family; font.pixelSize: 13; font.weight: Font.Bold; color: design.foreground
                                        }
                                        DmonButton {
                                            design: window.designTokens; variant: "icon"; glyph: "copy"; text: "Copy address"
                                            implicitWidth: 26; implicitHeight: 26
                                            onClicked: { store.copyText(store.localAddresses[0] || ""); window.showToast("Address copied", false, false) }
                                        }
                                    }

                                    Label { text: "Pairing PIN"; font.family: design.font.family; font.pixelSize: 12; color: design.muted }
                                    RowLayout {
                                        spacing: 8
                                        Label {
                                            text: store.syncPin
                                            font.family: design.font.family; font.pixelSize: 18; font.weight: Font.Bold; font.letterSpacing: 3; color: design.accentInk
                                        }
                                        DmonButton {
                                            design: window.designTokens; variant: "outline"; text: "Copy"
                                            implicitHeight: 28
                                            onClicked: { store.copyText(store.syncPin); window.showToast("PIN copied", false, false) }
                                        }
                                        DmonButton {
                                            design: window.designTokens; variant: "outline"; text: "New PIN"
                                            implicitHeight: 28
                                            onClicked: { store.regenerateSyncPin(); window.showToast("Generated new pairing PIN", false, false) }
                                        }
                                    }

                                    Label { text: "Status"; font.family: design.font.family; font.pixelSize: 12; color: design.muted }
                                    RowLayout {
                                        spacing: 8
                                        Label {
                                            text: store.syncStatus
                                            font.family: design.font.family; font.pixelSize: 13; font.weight: Font.DemiBold
                                            color: store.duplexConnected ? design.accentInk : design.foreground
                                        }
                                        DmonButton {
                                            visible: store.duplexConnected
                                            design: window.designTokens; variant: "outline"; glyph: "sync"; text: "Resync now"
                                            implicitHeight: 28
                                            onClicked: { store.requestFullResync(); window.showToast("Full state resync pushed", false, false) }
                                        }
                                    }
                                }
                            }
                        }

                        // Theme card
                        Rectangle {
                            Layout.fillWidth: true
                            radius: 16
                            color: design.surface
                            border.width: 1
                            border.color: design.hairline
                            implicitHeight: themeCol.implicitHeight + 36

                            ColumnLayout {
                                id: themeCol
                                anchors.fill: parent
                                anchors.margins: 18
                                spacing: 12

                                Label {
                                    text: "Dmon Theme"
                                    font.family: design.font.family; font.pixelSize: 15; font.weight: Font.Bold; color: design.foreground
                                }
                                Flow {
                                    Layout.fillWidth: true
                                    spacing: 8
                                    DmonButton {
                                        design: window.designTokens
                                        variant: "outline"
                                        selected: store.themeChoice === "dmon"
                                        text: "Follow Dmon desktop"
                                        onClicked: store.setThemeChoice("dmon")
                                    }
                                    Repeater {
                                        model: store.availableThemes
                                        delegate: Rectangle {
                                            required property var modelData
                                            readonly property bool isActive: store.themeChoice === modelData.id
                                            width: 118; height: 42; radius: 10
                                            color: modelData.colors.surface || design.raised
                                            border.width: isActive ? 2 : 1
                                            border.color: isActive ? (modelData.colors.accent || design.accent) : (modelData.colors.border || design.line)
                                            RowLayout {
                                                anchors.fill: parent
                                                anchors.leftMargin: 10; anchors.rightMargin: 10
                                                spacing: 8
                                                Rectangle {
                                                    width: 12; height: 12; radius: 6
                                                    color: modelData.colors.accent || design.accent
                                                }
                                                Label {
                                                    text: modelData.id.charAt(0).toUpperCase() + modelData.id.slice(1)
                                                    font.family: design.font.family; font.pixelSize: 12; font.weight: isActive ? Font.Bold : Font.Medium
                                                    color: modelData.colors.fg || design.foreground
                                                    Layout.fillWidth: true
                                                    elide: Text.ElideRight
                                                }
                                            }
                                            MouseArea {
                                                anchors.fill: parent
                                                cursorShape: Qt.PointingHandCursor
                                                onClicked: store.setThemeChoice(modelData.id)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Backup & Export card
                        Rectangle {
                            Layout.fillWidth: true
                            radius: 16
                            color: design.surface
                            border.width: 1
                            border.color: design.hairline
                            implicitHeight: bakCol.implicitHeight + 36

                            ColumnLayout {
                                id: bakCol
                                anchors.fill: parent
                                anchors.margins: 18
                                spacing: 12

                                Label {
                                    text: "Backup & Export"
                                    font.family: design.font.family; font.pixelSize: 15; font.weight: Font.Bold; color: design.foreground
                                }
                                Label {
                                    Layout.fillWidth: true
                                    wrapMode: Text.Wrap
                                    font.family: design.font.family; font.pixelSize: 12; color: design.muted
                                    text: "Store: " + store.dataPath + " (auto-backed up daily, 7-day history)"
                                }
                                RowLayout {
                                    spacing: 8
                                    DmonButton { design: window.designTokens; variant: "outline"; glyph: "export"; text: "Export JSON"; onClicked: exportJsonDialog.open() }
                                    DmonButton { design: window.designTokens; variant: "outline"; glyph: "upload"; text: "Import & merge JSON"; onClicked: importJsonDialog.open() }
                                    DmonButton { design: window.designTokens; variant: "outline"; glyph: "note"; text: "Export Markdown"; onClicked: exportMdDialog.open() }
                                }
                            }
                        }
                        Item { Layout.preferredHeight: 28 }
                    }
                }
            }
        }
    }

    // Undo / Toast Banner
    Rectangle {
        visible: window.toastText.length > 0
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 20
        radius: 12
        color: design.elevated
        border.width: 1.5
        border.color: window.toastError ? design.dangerInk : design.accentInk
        implicitHeight: 42
        implicitWidth: toastRow.implicitWidth + 28
        z: 90

        RowLayout {
            id: toastRow
            anchors.centerIn: parent
            spacing: 12
            Label {
                text: window.toastText
                font.family: design.font.family
                font.pixelSize: 13
                color: design.foreground
            }
            DmonButton {
                visible: window.showUndo && window.lastDeleted !== null
                design: window.designTokens
                prominent: true
                text: "Undo"
                implicitHeight: 28
                onClicked: {
                    store.restoreNote(window.lastDeleted)
                    window.lastDeleted = null
                    window.toastText = ""
                    window.showUndo = false
                }
            }
        }
    }
}
