package com.github.harissabil.editortabgroups.ui

import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints

internal inline fun Graphics.paintSmooth(paint: (Graphics2D) -> Unit) {
    val g2 = create() as Graphics2D
    try {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        paint(g2)
    } finally {
        g2.dispose()
    }
}
