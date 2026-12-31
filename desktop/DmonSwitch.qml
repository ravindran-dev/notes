// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Controls

Switch {
    id: control
    required property var design
    implicitHeight: 40
    padding: 0
    spacing: 12
    indicator: Rectangle {
        x: control.width - width
        anchors.verticalCenter: parent.verticalCenter
        width: 40; height: 24; radius: 12
        color: control.checked ? control.design.accent : control.design.raised
        border.width: 1
        border.color: control.checked ? control.design.accent : control.design.muted
        Rectangle {
            width: 16; height: 16; radius: 8
            anchors.verticalCenter: parent.verticalCenter
            x: control.checked ? parent.width - width - 4 : 4
            color: control.checked ? control.design.accentText : control.design.muted
            Behavior on x { NumberAnimation { duration: control.design.transitionMs } }
        }
    }
    contentItem: Text {
        rightPadding: control.indicator.width + control.spacing
        verticalAlignment: Text.AlignVCenter
        text: control.text
        textFormat: Text.PlainText
        wrapMode: Text.Wrap
        font: control.font
        color: control.design.foreground
    }
}
