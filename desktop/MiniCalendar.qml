// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Controls
import QtQuick.Layouts

Rectangle {
    id: cal
    required property var design
    property string selectedDate: ""
    property string todayDate: ""
    property var dateCounts: ({})
    signal datePicked(string isoDate)

    property int displayYear: new Date().getFullYear()
    property int displayMonth: new Date().getMonth() // 0..11

    radius: 14
    color: design.surface
    border.width: 1
    border.color: design.hairline
    implicitHeight: layout.implicitHeight + 20

    function isoOf(y, m, d) {
        return String(y).padStart(4, "0") + "-" + String(m + 1).padStart(2, "0") + "-" + String(d).padStart(2, "0")
    }
    function monthLabel() {
        return Qt.formatDate(new Date(displayYear, displayMonth, 1), "MMM yyyy")
    }
    function cells() {
        const first = new Date(displayYear, displayMonth, 1)
        const startWeekday = (first.getDay() + 6) % 7 // Mon=0..Sun=6
        const daysInMonth = new Date(displayYear, displayMonth + 1, 0).getDate()
        const arr = []
        for (let i = 0; i < startWeekday; ++i) arr.push(0)
        for (let d = 1; d <= daysInMonth; ++d) arr.push(d)
        while (arr.length % 7 !== 0) arr.push(0)
        return arr
    }
    function shiftMonth(delta) {
        const dt = new Date(displayYear, displayMonth + delta, 1)
        displayYear = dt.getFullYear()
        displayMonth = dt.getMonth()
    }
    function jumpToDate(iso) {
        if (!iso || iso.length < 10) return
        displayYear = Number(iso.slice(0, 4))
        displayMonth = Number(iso.slice(5, 7)) - 1
    }

    ColumnLayout {
        id: layout
        anchors.fill: parent
        anchors.margins: 10
        spacing: 6

        RowLayout {
            Layout.fillWidth: true
            spacing: 4
            Label {
                text: cal.monthLabel()
                font.family: cal.design.font.family
                font.pixelSize: 13
                font.weight: Font.Bold
                color: cal.design.foreground
                Layout.fillWidth: true
                leftPadding: 4
            }
            DmonButton {
                design: cal.design; variant: "icon"; glyph: "chevronLeft"; text: "Previous month"
                implicitWidth: 24; implicitHeight: 24
                onClicked: cal.shiftMonth(-1)
            }
            DmonButton {
                design: cal.design; variant: "icon"; glyph: "chevronRight"; text: "Next month"
                implicitWidth: 24; implicitHeight: 24
                onClicked: cal.shiftMonth(1)
            }
        }

        GridLayout {
            Layout.fillWidth: true
            columns: 7
            rowSpacing: 2
            columnSpacing: 2
            Repeater {
                model: ["M", "T", "W", "T", "F", "S", "S"]
                delegate: Label {
                    required property string modelData
                    Layout.fillWidth: true
                    horizontalAlignment: Text.AlignHCenter
                    text: modelData
                    font.family: cal.design.font.family
                    font.pixelSize: 10
                    color: cal.design.muted
                }
            }
            Repeater {
                model: cal.cells()
                delegate: Item {
                    required property int modelData
                    readonly property string iso: modelData > 0 ? cal.isoOf(cal.displayYear, cal.displayMonth, modelData) : ""
                    readonly property bool isSelected: iso.length > 0 && iso === cal.selectedDate
                    readonly property bool isToday: iso.length > 0 && iso === cal.todayDate
                    readonly property int count: iso.length > 0 ? Number(cal.dateCounts[iso] || 0) : 0
                    Layout.fillWidth: true
                    implicitHeight: 26

                    Rectangle {
                        anchors.centerIn: parent
                        width: 26; height: 26; radius: 8
                        visible: modelData > 0
                        color: isSelected ? cal.design.accent
                            : mouse.containsMouse ? cal.design.raised : "transparent"
                        border.width: isToday && !isSelected ? 1 : 0
                        border.color: cal.design.accentInk

                        Label {
                            anchors.centerIn: parent
                            anchors.verticalCenterOffset: count > 0 ? -2 : 0
                            text: modelData > 0 ? String(modelData) : ""
                            font.family: cal.design.font.family
                            font.pixelSize: 11
                            font.weight: isSelected || isToday ? Font.Bold : Font.Normal
                            color: isSelected ? cal.design.accentText
                                : isToday ? cal.design.accentInk : cal.design.foreground
                        }
                        Rectangle {
                            visible: count > 0
                            width: 4; height: 4; radius: 2
                            anchors.horizontalCenter: parent.horizontalCenter
                            anchors.bottom: parent.bottom
                            anchors.bottomMargin: 3
                            color: isSelected ? cal.design.accentText : cal.design.accentInk
                        }
                        MouseArea {
                            id: mouse
                            anchors.fill: parent
                            hoverEnabled: true
                            cursorShape: Qt.PointingHandCursor
                            onClicked: if (iso.length > 0) cal.datePicked(iso)
                        }
                    }
                }
            }
        }
    }
}
