package com.github.harissabil.editortabgroups.ui

import com.github.harissabil.editortabgroups.TabGroupsBundle
import com.github.harissabil.editortabgroups.core.TabGroupColor
import com.intellij.ide.ui.UISettings
import com.intellij.util.ui.JBUI
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.SwingUtilities

/** Counts the hidden tabs of a collapsed group whose selected tab is showing. */
internal class OverflowBadge(val groupId: String, private val onClick: () -> Unit) : JComponent() {
    var count: Int = 0
        set(value) {
            if (field != value) {
                field = value
                toolTipText = TabGroupsBundle.message("overflow.tooltip", value)
                revalidate()
                repaint()
            }
        }
    var color: TabGroupColor = TabGroupColor.BLUE
        set(value) {
            if (field != value) {
                field = value
                repaint()
            }
        }

    init {
        isOpaque = false
        font = JBUI.Fonts.label().asBold()
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = e.consume()

            override fun mouseReleased(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && contains(e.point)) onClick()
                e.consume()
            }
        })
    }

    private fun text() = "+$count"

    override fun getPreferredSize(): Dimension {
        val fm = getFontMetrics(font)
        return Dimension(fm.stringWidth(text()) + JBUI.scale(14), fm.height + JBUI.scale(6))
    }

    override fun paintComponent(g: Graphics) = g.paintSmooth { g2 ->
        UISettings.setupAntialiasing(g2)
        val fm = g2.getFontMetrics(font)
        g2.font = font
        g2.color = GroupColors.chip(color)
        val x = (width - JBUI.scale(6) - fm.stringWidth(text())) / 2
        g2.drawString(text(), x, (height - fm.height) / 2 + fm.ascent)
    }
}
