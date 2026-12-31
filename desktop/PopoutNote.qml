// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Controls
import QtQuick.Layouts

Window {
    id: popout
    required property var design
    required property var store
    required property string noteId

    property var note: store.noteById(noteId)
    readonly property color tintAccent: design.swatchColor(note.color || "default")
    readonly property bool isDefault: (note.color || "default") === "default"

    width: 300
    height: 310
    minimumWidth: 230
    minimumHeight: 200
    visible: true
    flags: Qt.Tool | Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint
    color: "transparent"
    title: note.title || "Sticky Note"

    Connections {
        target: popout.store
        function onNotesChanged() {
            const refreshed = popout.store.noteById(popout.noteId)
            if (!refreshed || !refreshed.id) {
                popout.close()
                return
            }
            popout.note = refreshed
            if (!bodyEditor.activeFocus && bodyEditor.text !== (refreshed.body || "")) {
                bodyEditor.text = refreshed.body || ""
            }
            if (!titleEditor.activeFocus && titleEditor.text !== (refreshed.title || "")) {
                titleEditor.text = refreshed.title || ""
            }
        }
    }

    Timer {
        id: saveTimer
        interval: 350
        onTriggered: {
            popout.store.updateNote(popout.noteId, {
                title: titleEditor.text,
                body: bodyEditor.text
            })
        }
    }

    Rectangle {
        anchors.fill: parent
        radius: 16
        color: popout.isDefault ? popout.design.surface : Qt.tint(popout.design.surface, Qt.alpha(popout.tintAccent, 0.14))
        border.width: 1.5
        border.color: popout.isDefault ? popout.design.accentInk : popout.tintAccent

        ColumnLayout {
            anchors.fill: parent
            anchors.margins: 12
            spacing: 8

            Item {
                Layout.fillWidth: true
                Layout.preferredHeight: 26
                DragHandler { target: null; onActiveChanged: if (active) popout.startSystemMove() }
                RowLayout {
                    anchors.fill: parent
                    spacing: 6
                    Label {
                        text: "#" + (popout.note.heading || "General") + " · " + popout.design.shortDate(popout.note.date || "")
                        font.family: popout.design.font.family
                        font.pixelSize: 11
                        font.weight: Font.DemiBold
                        color: popout.isDefault ? popout.design.accentInk : popout.design.readableOn(popout.tintAccent, popout.note.color)
                        Layout.fillWidth: true
                        elide: Text.ElideRight
                    }
                    DmonButton {
                        design: popout.design; variant: "icon"; glyph: "close"; text: "Close sticky"
                        implicitWidth: 24; implicitHeight: 24
                        onClicked: { saveTimer.stop(); popout.store.updateNote(popout.noteId, {title: titleEditor.text, body: bodyEditor.text}); popout.close() }
                    }
                }
            }

            TextField {
                id: titleEditor
                Layout.fillWidth: true
                text: popout.note.title || ""
                placeholderText: "Heading / title…"
                placeholderTextColor: popout.design.muted
                color: popout.design.foreground
                font.family: popout.design.font.family
                font.pixelSize: 14
                font.weight: Font.Bold
                background: null
                padding: 2
                onTextEdited: saveTimer.restart()
            }

            ScrollView {
                Layout.fillWidth: true
                Layout.fillHeight: true
                TextArea {
                    id: bodyEditor
                    text: popout.note.body || ""
                    wrapMode: TextArea.Wrap
                    placeholderText: "Write…"
                    placeholderTextColor: popout.design.muted
                    color: popout.design.secondaryText
                    font.family: popout.design.font.family
                    font.pixelSize: 12
                    background: null
                    padding: 2
                    onTextChanged: if (activeFocus) saveTimer.restart()
                }
            }

            RowLayout {
                Layout.fillWidth: true
                spacing: 6
                Repeater {
                    model: ["default", "lime", "blue", "amber", "mint", "rose", "violet"]
                    delegate: Rectangle {
                        required property string modelData
                        width: 12; height: 12; radius: 6
                        color: modelData === "default" ? popout.design.raised : popout.design.swatchColor(modelData)
                        border.width: (popout.note.color || "default") === modelData ? 1.5 : 0
                        border.color: popout.design.foreground
                        MouseArea {
                            anchors.fill: parent
                            onClicked: popout.store.setColor(popout.noteId, modelData)
                        }
                    }
                }
                Item { Layout.fillWidth: true }
                Label {
                    text: popout.store.duplexConnected ? "Live" : "Saved"
                    font.family: popout.design.font.family
                    font.pixelSize: 10
                    color: popout.store.duplexConnected ? popout.design.accentInk : popout.design.muted
                }
            }
        }
    }
}
