// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Controls

Button {
    id: button
    required property var design
    property string glyph: ""
    property string detail: ""
    property string variant: "standard"
    property string badge: ""
    property bool selected: false
    property bool prominent: false
    property bool alignLeft: false
    property bool danger: false
    readonly property bool navigation: variant === "nav"
    readonly property bool iconOnly: variant === "icon"
    readonly property int glyphSize: navigation ? 16 : iconOnly ? 15 : 15
    readonly property color primaryInk: !enabled ? design.muted
        : prominent ? design.accentText
        : danger ? design.dangerInk
        : navigation && !selected ? design.muted
        : design.foreground
    readonly property color iconInk: !enabled ? design.muted
        : prominent ? design.accentText
        : danger ? design.dangerInk
        : selected ? design.accentInk
        : design.muted

    implicitHeight: navigation ? 36 : iconOnly ? 30 : 36
    implicitWidth: iconOnly ? 30 : contentItem.implicitWidth + leftPadding + rightPadding
    leftPadding: iconOnly ? 6 : 12
    rightPadding: leftPadding
    topPadding: 4
    bottomPadding: 4
    focusPolicy: Qt.StrongFocus
    Accessible.name: text
    ToolTip.visible: iconOnly && hovered && text.length > 0
    ToolTip.delay: 420
    ToolTip.text: text

    contentItem: Item {
        implicitWidth: button.iconOnly ? 16 : label.implicitWidth + label.x + (badgeText.visible ? badgeText.implicitWidth + 10 : 0)
        implicitHeight: Math.max(label.implicitHeight, button.glyphSize)

        DmonIcon {
            id: glyphIcon
            visible: button.glyph.length > 0
            glyph: button.glyph
            ink: button.iconInk
            width: button.glyphSize
            height: width
            x: button.iconOnly ? (parent.width - width) / 2 : 0
            anchors.verticalCenter: parent.verticalCenter
        }
        Text {
            id: label
            visible: !button.iconOnly
            x: glyphIcon.visible ? button.glyphSize + (button.navigation ? 10 : 8) : 0
            width: parent.width - x - (badgeText.visible ? badgeText.implicitWidth + 8 : 0)
            anchors.verticalCenter: parent.verticalCenter
            text: button.text
            textFormat: Text.PlainText
            horizontalAlignment: button.alignLeft ? Text.AlignLeft : Text.AlignHCenter
            elide: Text.ElideRight
            font.family: button.design.font.family
            font.pixelSize: button.navigation ? 13 : 13
            font.weight: button.selected || button.prominent ? Font.DemiBold : Font.Medium
            color: button.primaryInk
        }
        Text {
            id: badgeText
            visible: button.badge.length > 0
            anchors.right: parent.right
            anchors.verticalCenter: parent.verticalCenter
            text: button.badge
            textFormat: Text.PlainText
            font.family: button.design.font.family
            font.pixelSize: 12
            font.weight: Font.DemiBold
            color: button.selected ? button.design.accentInk : button.design.muted
        }
    }
    background: Rectangle {
        radius: button.iconOnly ? 8 : 10
        color: button.prominent && button.enabled ? button.design.accent
            : button.down ? button.design.raised
            : button.hovered || button.selected ? (button.selected ? button.design.selectedSurface : button.design.raised)
            : button.navigation || button.iconOnly || button.variant === "outline" || button.variant === "quiet" ? "transparent"
            : button.design.actionSurface
        border.width: button.visualFocus || button.variant === "outline" || (button.selected && button.navigation) ? 1 : 0
        border.color: button.visualFocus ? button.design.accentInk
            : button.selected && button.navigation ? button.design.hairline
            : button.hovered ? button.design.line : button.design.hairline
        Behavior on color { ColorAnimation { duration: button.design.transitionMs } }
    }
}
