// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Controls

TextField {
    id: field
    required property var design
    implicitHeight: 38
    leftPadding: 12
    rightPadding: 12
    color: design.foreground
    placeholderTextColor: design.muted
    selectionColor: design.accent
    selectedTextColor: design.accentText
    font: design.font
    background: Rectangle {
        radius: 10
        color: field.design.sidebar
        border.color: field.activeFocus ? field.design.accentInk : field.design.line
        border.width: field.activeFocus ? 1.5 : 1
    }
}
