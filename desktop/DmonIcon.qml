// SPDX-License-Identifier: MIT
import QtQuick

Canvas {
    id: icon
    property string glyph: ""
    property color ink: "white"
    implicitWidth: 20
    implicitHeight: 20
    onGlyphChanged: requestPaint()
    onInkChanged: requestPaint()
    onWidthChanged: requestPaint()
    onHeightChanged: requestPaint()

    onPaint: {
        const g = getContext("2d")
        g.reset()
        g.clearRect(0, 0, width, height)
        g.scale(width / 24, height / 24)
        g.strokeStyle = ink
        g.lineWidth = 1.65
        g.lineCap = "round"
        g.lineJoin = "round"
        const shapes = {
            note: "M5 4h14a2 2 0 0 1 2 2v9l-6 5H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z M15 15h6 M15 15v5 M7 9h10 M7 13h6",
            pin: "M12 17v5 M9 3h6l-1 6 3 3v2H7v-2l3-3-1-6z",
            calendar: "M4 6a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z M8 2v4 M16 2v4 M4 10h16",
            today: "M4 6a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z M8 2v4 M16 2v4 M4 10h16 M12 14h.01",
            hash: "M5 9h14 M5 15h14 M10 4L8 20 M16 4l-2 16",
            grid: "M4 4h7v7H4z M13 4h7v7h-7z M4 13h7v7H4z M13 13h7v7h-7z",
            list: "M4 6h16 M4 12h16 M4 18h10",
            plus: "M12 5v14 M5 12h14",
            search: "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14z M20 20l-4.2-4.2",
            check: "M5 12l4 4L19 6",
            checkCircle: "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0z M8 12l3 3 5-6",
            popout: "M14 4h6v6 M20 4l-9 9 M18 14v4a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4",
            copy: "M9 9h10v11H9z M5 15H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h10a1 1 0 0 1 1 1v1",
            trash: "M4 7h16 M9 7V4h6v3 M6 7l1 13h10l1-13 M10 11v6 M14 11v6",
            archive: "M3 5h18v4H3z M5 9v10a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V9 M10 13h4",
            restore: "M4 12a8 8 0 1 0 2.3-5.6L4 9 M4 4v5h5",
            edit: "M4 20h4L18.5 9.5a2.1 2.1 0 0 0-3-3L5 17v3z M13.5 6.5l4 4",
            duplicate: "M8 8h12v12H8z M4 16V4h12",
            sync: "M20 7a8 8 0 0 0-14-2L4 7 M4 3v4h4 M4 17a8 8 0 0 0 14 2l2-2 M20 21v-4h-4",
            export: "M12 3v12 M7 10l5 5 5-5 M5 19h14",
            upload: "M12 16V4 M7 9l5-5 5 5 M5 20h14",
            settings: "M10 4h4l.7 2 2 .9 2.2-.6 1.7 2.8-1.5 1.6v2.6l1.5 1.6-1.7 2.8-2.2-.6-2 .9-.7 2h-4l-.7-2-2-.9-2.2.6-1.7-2.8 1.5-1.6v-2.6L3.4 9.1l1.7-2.8 2.2.6 2-.9z M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0z",
            alert: "M12 3l9 16H3z M12 10v4 M12 17h.01",
            lock: "M7 11V8a5 5 0 0 1 10 0v3 M6 11h12q1 0 1 1v7q0 1-1 1H6q-1 0-1-1v-7q0-1 1-1z",
            chevronLeft: "M15 6l-6 6 6 6",
            chevronRight: "M9 6l6 6-6 6",
            chevronDown: "M6 9l6 6 6-6",
            folder: "M3 19V6a1 1 0 0 1 1-1h5l2 2h9a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1z",
            minimize: "M6 15h12",
            maximize: "M6 6h12v12H6z",
            close: "M7 7l10 10 M17 7L7 17",
            wifi: "M3 9a14 14 0 0 1 18 0 M6 12a9 9 0 0 1 12 0 M9 15a4.5 4.5 0 0 1 6 0 M12 19h.01"
        }
        if (shapes[glyph]) {
            g.path = shapes[glyph]
            g.stroke()
        }
    }
}
