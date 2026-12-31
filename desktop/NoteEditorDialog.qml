// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Controls
import QtQuick.Layouts

Dialog {
    id: editor
    required property var design
    required property var headings
    required property string todayDate

    property string noteId: ""
    property string noteDate: ""
    property string noteHeading: "General"
    property string noteColor: "default"
    property bool notePinned: false
    property var checklistItems: []
    property bool isNew: noteId.length === 0

    signal saveNote(string id, string date, string heading, string title, string body, string color, bool pinned, var checklist)

    modal: true
    anchors.centerIn: Overlay.overlay
    width: Math.min(580, (Overlay.overlay ? Overlay.overlay.width : 700) - 48)
    padding: 22

    background: Rectangle {
        radius: 18
        color: editor.design.surface
        border.width: 1.5
        border.color: editor.design.line
    }
    Overlay.modal: Rectangle {
        color: Qt.alpha("#000000", 0.56)
    }

    function openNew(date, heading) {
        noteId = ""
        noteDate = date || todayDate
        noteHeading = heading || (headings.length ? headings[0] : "General")
        noteColor = "default"
        notePinned = false
        checklistItems = []
        titleField.text = ""
        bodyArea.text = ""
        dateField.text = noteDate
        newHeadingField.text = ""
        newCheckField.text = ""
        headingCombo.currentIndex = Math.max(0, headings.indexOf(noteHeading))
        open()
        titleField.forceActiveFocus()
    }

    function openExisting(note) {
        noteId = note.id || ""
        noteDate = note.date || todayDate
        noteHeading = note.heading || "General"
        noteColor = note.color || "default"
        notePinned = note.pinned === true
        checklistItems = (note.checklist || []).map(c => Object.assign({}, c))
        titleField.text = note.title || ""
        bodyArea.text = note.body || ""
        dateField.text = noteDate
        newHeadingField.text = ""
        newCheckField.text = ""
        headingCombo.currentIndex = Math.max(0, headings.indexOf(noteHeading))
        open()
        bodyArea.forceActiveFocus()
    }

    function commitSave() {
        const chosenHeading = newHeadingField.text.trim().length > 0
            ? newHeadingField.text.trim()
            : (headingCombo.currentText || noteHeading || "General")
        const chosenDate = dateField.text.trim().length === 10 ? dateField.text.trim() : todayDate
        saveNote(noteId, chosenDate, chosenHeading, titleField.text, bodyArea.text, noteColor, notePinned, checklistItems)
        close()
    }

    contentItem: ColumnLayout {
        spacing: 12

        RowLayout {
            Layout.fillWidth: true
            Label {
                text: editor.isNew ? "New sticky note" : "Edit sticky note"
                font.family: editor.design.font.family
                font.pixelSize: 17
                font.weight: Font.Bold
                color: editor.design.foreground
                Layout.fillWidth: true
            }
            DmonButton {
                design: editor.design
                variant: "icon"
                glyph: "pin"
                selected: editor.notePinned
                text: editor.notePinned ? "Unpin note" : "Pin note"
                onClicked: editor.notePinned = !editor.notePinned
            }
            DmonButton {
                design: editor.design
                variant: "icon"
                glyph: "close"
                text: "Close"
                onClicked: editor.close()
            }
        }

        // Date + Heading controls
        RowLayout {
            Layout.fillWidth: true
            spacing: 8
            DmonField {
                id: dateField
                design: editor.design
                Layout.preferredWidth: 138
                placeholderText: "YYYY-MM-DD"
            }
            DmonButton {
                design: editor.design
                variant: "outline"
                text: "Today"
                onClicked: dateField.text = editor.todayDate
            }
            ComboBox {
                id: headingCombo
                Layout.fillWidth: true
                model: editor.headings
                implicitHeight: 38
                font: editor.design.font
                background: Rectangle {
                    radius: 10
                    color: editor.design.sidebar
                    border.width: 1
                    border.color: headingCombo.activeFocus ? editor.design.accentInk : editor.design.line
                }
                contentItem: Label {
                    leftPadding: 12
                    rightPadding: 28
                    text: headingCombo.displayText
                    font: editor.design.font
                    color: editor.design.foreground
                    verticalAlignment: Text.AlignVCenter
                    elide: Text.ElideRight
                }
                popup: Popup {
                    y: headingCombo.height + 4
                    width: headingCombo.width
                    padding: 4
                    background: Rectangle {
                        radius: 10
                        color: editor.design.elevated
                        border.width: 1
                        border.color: editor.design.line
                    }
                    contentItem: ListView {
                        clip: true
                        implicitHeight: Math.min(220, contentHeight)
                        model: headingCombo.popup.visible ? headingCombo.delegateModel : null
                    }
                }
                delegate: ItemDelegate {
                    width: headingCombo.width - 8
                    contentItem: Label {
                        text: modelData
                        font: editor.design.font
                        color: highlighted ? editor.design.accentInk : editor.design.foreground
                    }
                    background: Rectangle {
                        radius: 7
                        color: highlighted ? editor.design.selectedSurface : "transparent"
                    }
                }
            }
        }

        DmonField {
            id: newHeadingField
            design: editor.design
            Layout.fillWidth: true
            placeholderText: "Or type a new heading name (optional)…"
        }

        // Color swatch strip
        RowLayout {
            Layout.fillWidth: true
            spacing: 8
            Label {
                text: "Tint"
                font.family: editor.design.font.family
                font.pixelSize: 12
                color: editor.design.muted
            }
            Repeater {
                model: ["default", "lime", "blue", "amber", "mint", "rose", "violet", "cyan"]
                delegate: Rectangle {
                    required property string modelData
                    width: 24; height: 24; radius: 12
                    color: modelData === "default" ? editor.design.raised : editor.design.swatchColor(modelData)
                    border.width: editor.noteColor === modelData ? 2.5 : 1
                    border.color: editor.noteColor === modelData ? editor.design.foreground : editor.design.line
                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: editor.noteColor = modelData
                    }
                }
            }
            Item { Layout.fillWidth: true }
        }

        DmonField {
            id: titleField
            design: editor.design
            Layout.fillWidth: true
            placeholderText: "Note title…"
            font.pixelSize: 14
            font.weight: Font.Bold
        }

        Rectangle {
            Layout.fillWidth: true
            Layout.preferredHeight: 150
            radius: 10
            color: editor.design.sidebar
            border.width: bodyArea.activeFocus ? 1.5 : 1
            border.color: bodyArea.activeFocus ? editor.design.accentInk : editor.design.line
            ScrollView {
                anchors.fill: parent
                anchors.margins: 4
                TextArea {
                    id: bodyArea
                    wrapMode: TextArea.Wrap
                    placeholderText: "Write your note…"
                    placeholderTextColor: editor.design.muted
                    color: editor.design.foreground
                    selectionColor: editor.design.accent
                    selectedTextColor: editor.design.accentText
                    font: editor.design.font
                    background: null
                }
            }
        }

        // Checklist builder
        ColumnLayout {
            Layout.fillWidth: true
            spacing: 6
            Label {
                text: "Checklist items"
                font.family: editor.design.font.family
                font.pixelSize: 12
                color: editor.design.muted
            }
            Repeater {
                model: editor.checklistItems.filter(c => c.deleted !== true)
                delegate: RowLayout {
                    required property var modelData
                    Layout.fillWidth: true
                    spacing: 8
                    Rectangle {
                        width: 16; height: 16; radius: 5
                        color: modelData.done ? editor.design.accent : "transparent"
                        border.width: 1.3
                        border.color: modelData.done ? editor.design.accent : editor.design.line
                        DmonIcon {
                            visible: modelData.done === true
                            anchors.centerIn: parent
                            width: 11; height: 11
                            glyph: "check"
                            ink: editor.design.accentText
                        }
                        MouseArea {
                            anchors.fill: parent
                            onClicked: {
                                editor.checklistItems = editor.checklistItems.map(c =>
                                    c.id === modelData.id ? Object.assign({}, c, {done: !c.done, updatedAt: Date.now()}) : c)
                            }
                        }
                    }
                    Label {
                        Layout.fillWidth: true
                        text: modelData.text
                        textFormat: Text.PlainText
                        color: modelData.done ? editor.design.muted : editor.design.foreground
                        font.family: editor.design.font.family
                        font.pixelSize: 12
                        font.strikeout: modelData.done === true
                    }
                    DmonButton {
                        design: editor.design; variant: "icon"; glyph: "close"; text: "Remove"
                        implicitWidth: 22; implicitHeight: 22
                        onClicked: {
                            editor.checklistItems = editor.checklistItems.map(c =>
                                c.id === modelData.id ? Object.assign({}, c, {deleted: true, updatedAt: Date.now()}) : c)
                        }
                    }
                }
            }
            RowLayout {
                Layout.fillWidth: true
                spacing: 6
                DmonField {
                    id: newCheckField
                    design: editor.design
                    Layout.fillWidth: true
                    implicitHeight: 34
                    placeholderText: "Add checklist item and press Enter…"
                    onAccepted: {
                        const t = text.trim()
                        if (t.length > 0) {
                            editor.checklistItems = editor.checklistItems.concat([{
                                id: "chk-" + Date.now() + "-" + Math.floor(Math.random() * 100000),
                                text: t, done: false, updatedAt: Date.now(), deleted: false
                            }])
                            text = ""
                        }
                    }
                }
                DmonButton {
                    design: editor.design
                    variant: "outline"
                    text: "Add"
                    onClicked: newCheckField.accepted()
                }
            }
        }

        RowLayout {
            Layout.fillWidth: true
            Layout.topMargin: 6
            spacing: 8
            Item { Layout.fillWidth: true }
            DmonButton { design: editor.design; variant: "outline"; text: "Cancel"; onClicked: editor.close() }
            DmonButton { design: editor.design; prominent: true; glyph: "check"; text: editor.isNew ? "Save note" : "Update note"; onClicked: editor.commitSave() }
        }
    }
}
