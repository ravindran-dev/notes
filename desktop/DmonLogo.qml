// SPDX-License-Identifier: MIT
import QtQuick

// Theme-reactive Dmon Notes notebook mark — recolors live with the active Dmon theme.
Canvas {
    id: logo
    required property var design
    implicitWidth: 32
    implicitHeight: 32

    readonly property color cBg: design.sidebar
    readonly property color cSurface: design.surface
    readonly property color cRaised: design.raised
    readonly property color cLine: design.line
    readonly property color cAccent: design.accent
    readonly property color cOnAccent: design.accentText
    readonly property color cFg: design.isLight ? "#FFFFFF" : "#F4F6F8"
    readonly property color cPageLine: design.isLight ? "#C6CFD8" : "#B9C3CE"
    readonly property color cPageStack: design.isLight ? "#E1E7ED" : "#CFD7E0"

    onCBgChanged: requestPaint()
    onCAccentChanged: requestPaint()
    onCSurfaceChanged: requestPaint()
    onWidthChanged: requestPaint()
    onHeightChanged: requestPaint()

    onPaint: {
        const g = getContext("2d")
        g.reset()
        g.clearRect(0, 0, width, height)
        g.scale(width / 512, height / 512)

        function roundRect(x, y, w, h, r) {
            g.beginPath()
            g.moveTo(x + r, y)
            g.arcTo(x + w, y, x + w, y + h, r)
            g.arcTo(x + w, y + h, x, y + h, r)
            g.arcTo(x, y + h, x, y, r)
            g.arcTo(x, y, x + w, y, r)
            g.closePath()
        }

        // Squircle backdrop
        roundRect(0, 0, 512, 512, 108)
        g.fillStyle = cBg
        g.fill()
        g.lineWidth = 10
        g.strokeStyle = cLine
        g.stroke()

        // Back cover
        roundRect(122, 72, 286, 366, 40)
        g.fillStyle = cSurface
        g.fill()
        g.lineWidth = 6
        g.strokeStyle = cLine
        g.stroke()

        // Bottom page stack
        roundRect(138, 364, 262, 62, 24)
        g.fillStyle = cPageStack
        g.fill()

        // Spine body
        roundRect(126, 72, 72, 354, 34)
        g.fillStyle = cRaised
        g.fill()
        g.lineWidth = 4
        g.strokeStyle = cLine
        g.stroke()

        // Spine ribs
        g.strokeStyle = cLine
        g.lineWidth = 14
        g.lineCap = "round"
        for (const ry of [136, 196, 256, 316]) {
            g.beginPath()
            g.moveTo(118, ry)
            g.lineTo(192, ry)
            g.stroke()
        }

        // Accent vertical seam
        roundRect(188, 74, 10, 296, 5)
        g.fillStyle = cAccent
        g.fill()

        // Front page
        roundRect(198, 72, 208, 302, 32)
        g.fillStyle = cFg
        g.fill()
        // Square off left edge of front page against spine seam
        g.fillRect(198, 72, 36, 302)

        // Header line + accent pill
        roundRect(228, 114, 118, 12, 6)
        g.fillStyle = cSurface
        g.fill()
        roundRect(354, 114, 24, 12, 6)
        g.fillStyle = cAccent
        g.fill()

        // Ruled page lines
        g.fillStyle = cPageLine
        const widths = [148, 148, 134, 148, 142, 148, 116, 84]
        for (let i = 0; i < widths.length; ++i) {
            roundRect(228, 148 + i * 24, widths[i], 8, 4)
            g.fill()
        }

        // Bottom spine lip
        roundRect(126, 374, 70, 56, 22)
        g.fillStyle = cSurface
        g.fill()

        // Theme-colored hanging bookmark ribbon
        g.beginPath()
        g.moveTo(218, 374)
        g.lineTo(264, 374)
        g.lineTo(264, 466)
        g.lineTo(241, 446)
        g.lineTo(218, 466)
        g.closePath()
        g.fillStyle = cAccent
        g.fill()
    }
}
