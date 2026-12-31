// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Controls
import QtQuick.Layouts

Rectangle {
    id: card
    required property var design
    required property var note
    property bool compact: false
    property string newCheckText: ""

    signal editRequested(var note)
    signal popoutRequested(string id)
    signal deleteRequested(string id)
    signal duplicateRequested(string id)
    signal pinToggled(string id)
    signal archiveToggled(string id)
    signal copyRequested(string id)
    signal checkToggled(string noteId, string itemId)
    signal checkAdded(string noteId, string text)
    signal checkRemoved(string noteId, string itemId)
    signal conflictRestore(string noteId, string conflictId)
    signal conflictSplit(string noteId, string conflictId)
    signal conflictDismiss(string noteId, string conflictId)

    readonly property string colorKey: note.color || "default"
    readonly property color tintAccent: design.swatchColor(colorKey)
    readonly property bool isDefaultColor: colorKey === "default"
    readonly property bool isPinned: note.pinned === true
    readonly property bool isArchived: note.archived === true
    readonly property var activeChecks: (note.checklist || []).filter(item => item.deleted !== true)
    readonly property int doneCount: activeChecks.filter(item => item.done === true).length
    readonly property var conflicts: note.conflicts || []

    radius: 16
    color: isDefaultColor ? design.surface : Qt.tint(design.surface, Qt.alpha(tintAccent, design.isLight ? 0.12 : 0.08))
    border.width: hoverArea.containsMouse || isPinned ? 1.5 : 1
    border.color: hoverArea.containsMouse ? Qt.alpha(tintAccent, isDefaultColor ? 0.55 : 0.72)
        : isPinned ? Qt.alpha(tintAccent, 0.55)
        : isDefaultColor ? design.hairline : Qt.alpha(tintAccent, 0.34)
    implicitHeight: bodyCol.implicitHeight + 28

    Behavior on border.color { ColorAnimation { duration: design.transitionMs } }

    // Left semantic accent ribbon for colored sticky notes
    Rectangle {
        visible: !card.isDefaultColor
        width: 4
        radius: 2
        anchors.left: parent.left
        anchors.leftMargin: 6
        anchors.top: parent.top
        anchors.topMargin: 14
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 14
        color: card.tintAccent
        opacity: 0.9
    }

    MouseArea {
        id: hoverArea
        anchors.fill: parent
        hoverEnabled: true
        acceptedButtons: Qt.NoButton
    }

    ColumnLayout {
        id: bodyCol
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.top: parent.top
        anchors.leftMargin: card.isDefaultColor ? 16 : 20
        anchors.rightMargin: 14
        anchors.topMargin: 14
        spacing: 10

        // Header row: heading/date meta + pin indicator
        RowLayout {
            Layout.fillWidth: true
            spacing: 6

            Rectangle {
                radius: 7
                color: card.isDefaultColor ? design.raised : Qt.alpha(card.tintAccent, 0.16)
                border.width: 1
                border.color: card.isDefaultColor ? design.hairline : Qt.alpha(card.tintAccent, 0.32)
                implicitHeight: 22
                implicitWidth: tagLabel.implicitWidth + 12
                Label {
                    id: tagLabel
                    anchors.centerIn: parent
                    text: "#" + (card.note.heading || "General")
                    textFormat: Text.PlainText
                    font.family: design.font.family
                    font.pixelSize: 11
                    font.weight: Font.DemiBold
                    color: card.isDefaultColor ? design.muted : design.readableOn(card.tintAccent, card.color)
                }
            }

            Label {
                text: design.shortDate(card.note.date || "")
                font.family: design.font.family
                font.pixelSize: 11
                color: design.muted
                Layout.fillWidth: true
                elide: Text.ElideRight
            }

            DmonIcon {
                visible: card.isPinned
                glyph: "pin"
                ink: design.accentInk
                Layout.preferredWidth: 14
                Layout.preferredHeight: 14
            }
        }

        // Title
        Label {
            visible: String(card.note.title || "").length > 0
            Layout.fillWidth: true
            text: card.note.title || ""
            textFormat: Text.PlainText
            wrapMode: Text.Wrap
            font.family: design.font.family
            font.pixelSize: 15
            font.weight: Font.Bold
            color: design.foreground
            MouseArea {
                anchors.fill: parent
                cursorShape: Qt.PointingHandCursor
                onClicked: card.editRequested(card.note)
            }
        }

        // Body
        Label {
            visible: String(card.note.body || "").length > 0
            Layout.fillWidth: true
            text: card.note.body || ""
            textFormat: Text.PlainText
            wrapMode: Text.Wrap
            lineHeight: 1.35
            font.family: design.font.family
            font.pixelSize: 13
            color: design.secondaryText
            maximumLineCount: card.compact ? 6 : 14
            elide: Text.ElideRight
            MouseArea {
                anchors.fill: parent
                cursorShape: Qt.PointingHandCursor
                onClicked: card.editRequested(card.note)
            }
        }

        // Checklist section
        ColumnLayout {
            visible: card.activeChecks.length > 0
            Layout.fillWidth: true
            spacing: 5

            // Progress bar
            RowLayout {
                Layout.fillWidth: true
                spacing: 8
                Rectangle {
                    Layout.fillWidth: true
                    height: 4
                    radius: 2
                    color: design.raised
                    Rectangle {
                        width: card.activeChecks.length > 0 ? parent.width * (card.doneCount / card.activeChecks.length) : 0
                        height: parent.height
                        radius: 2
                        color: design.accent
                        Behavior on width { NumberAnimation { duration: design.transitionMs } }
                    }
                }
                Label {
                    text: card.doneCount + "/" + card.activeChecks.length
                    font.family: design.font.family
                    font.pixelSize: 11
                    font.weight: Font.DemiBold
                    color: card.doneCount === card.activeChecks.length ? design.accentInk : design.muted
                }
            }

            Repeater {
                model: card.activeChecks
                delegate: RowLayout {
                    required property var modelData
                    Layout.fillWidth: true
                    spacing: 8

                    Rectangle {
                        width: 16; height: 16; radius: 5
                        color: modelData.done ? design.accent : "transparent"
                        border.width: 1.3
                        border.color: modelData.done ? design.accent : design.line
                        DmonIcon {
                            visible: modelData.done === true
                            anchors.centerIn: parent
                            width: 11; height: 11
                            glyph: "check"
                            ink: design.accentText
                        }
                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: card.checkToggled(card.note.id, modelData.id)
                        }
                    }

                    Label {
                        Layout.fillWidth: true
                        text: modelData.text || ""
                        textFormat: Text.PlainText
                        wrapMode: Text.Wrap
                        font.family: design.font.family
                        font.pixelSize: 12
                        font.strikeout: modelData.done === true
                        color: modelData.done ? design.muted : design.foreground
                        MouseArea {
                            anchors.fill: parent
                            cursorShape: Qt.PointingHandCursor
                            onClicked: card.checkToggled(card.note.id, modelData.id)
                        }
                    }

                    DmonButton {
                        visible: hoverArea.containsMouse
                        design: card.design
                        variant: "icon"
                        glyph: "close"
                        text: "Remove item"
                        implicitWidth: 20; implicitHeight: 20
                        onClicked: card.checkRemoved(card.note.id, modelData.id)
                    }
                }
            }

            // Inline add checklist item
            RowLayout {
                Layout.fillWidth: true
                spacing: 6
                visible: hoverArea.containsMouse || addCheckField.activeFocus
                DmonField {
                    id: addCheckField
                    design: card.design
                    Layout.fillWidth: true
                    implicitHeight: 28
                    font.pixelSize: 12
                    placeholderText: "+ Add checklist item…"
                    onAccepted: {
                        if (text.trim().length > 0) {
                            card.checkAdded(card.note.id, text.trim())
                            text = ""
                        }
                    }
                }
            }
        }

        // Conflict preservation banner (Zero-data-loss guarantee)
        Repeater {
            model: card.conflicts
            delegate: Rectangle {
                required property var modelData
                Layout.fillWidth: true
                radius: 10
                color: Qt.alpha(design.warning, 0.12)
                border.width: 1
                border.color: Qt.alpha(design.warning, 0.45)
                implicitHeight: cCol.implicitHeight + 16
                ColumnLayout {
                    id: cCol
                    anchors.fill: parent
                    anchors.margins: 8
                    spacing: 4
                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 6
                        DmonIcon { glyph: "alert"; ink: design.warningInk; Layout.preferredWidth: 14; Layout.preferredHeight: 14 }
                        Label {
                            text: "Conflict copy preserved"
                            font.family: design.font.family
                            font.pixelSize: 11
                            font.weight: Font.Bold
                            color: design.warningInk
                            Layout.fillWidth: true
                        }
                    }
                    Label {
                        Layout.fillWidth: true
                        text: (modelData.title ? modelData.title + " — " : "") + (modelData.body || "")
                        textFormat: Text.PlainText
                        wrapMode: Text.Wrap
                        maximumLineCount: 2
                        elide: Text.ElideRight
                        font.family: design.font.family
                        font.pixelSize: 11
                        color: design.foreground
                    }
                    RowLayout {
                        spacing: 6
                        DmonButton {
                            design: card.design; variant: "outline"; text: "Restore"; implicitHeight: 24
                            onClicked: card.conflictRestore(card.note.id, modelData.id)
                        }
                        DmonButton {
                            design: card.design; variant: "outline"; text: "Split"; implicitHeight: 24
                            onClicked: card.conflictSplit(card.note.id, modelData.id)
                        }
                        DmonButton {
                            design: card.design; variant: "quiet"; text: "Dismiss"; implicitHeight: 24
                            onClicked: card.conflictDismiss(card.note.id, modelData.id)
                        }
                    }
                }
            }
        }

        // Action bar
        RowLayout {
            Layout.fillWidth: true
            Layout.topMargin: 2
            spacing: 2
            opacity: hoverArea.containsMouse ? 1.0 : 0.42
            Behavior on opacity { NumberAnimation { duration: design.transitionMs } }

            DmonButton { design: card.design; variant: "icon"; glyph: "edit"; text: "Edit"; onClicked: card.editRequested(card.note) }
            DmonButton { design: card.design; variant: "icon"; glyph: "pin"; selected: card.isPinned; text: card.isPinned ? "Unpin" : "Pin"; onClicked: card.pinToggled(card.note.id) }
            DmonButton { design: card.design; variant: "icon"; glyph: "popout"; text: "Float sticky note"; onClicked: card.popoutRequested(card.note.id) }
            DmonButton { design: card.design; variant: "icon"; glyph: "copy"; text: "Copy text"; onClicked: card.copyRequested(card.note.id) }
            DmonButton { design: card.design; variant: "icon"; glyph: "duplicate"; text: "Duplicate"; onClicked: card.duplicateRequested(card.note.id) }
            DmonButton { design: card.design; variant: "icon"; glyph: card.isArchived ? "restore" : "archive"; text: card.isArchived ? "Unarchive" : "Archive"; onClicked: card.archiveToggled(card.note.id) }
            Item { Layout.fillWidth: true }
            DmonButton { design: card.design; variant: "icon"; glyph: "trash"; danger: true; text: "Delete"; onClicked: card.deleteRequested(card.note.id) }
        }
    }
}
