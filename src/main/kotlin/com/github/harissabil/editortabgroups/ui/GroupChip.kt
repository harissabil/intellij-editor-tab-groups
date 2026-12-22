package com.github.harissabil.editortabgroups.ui

import com.github.harissabil.editortabgroups.TabGroupsBundle
import com.github.harissabil.editortabgroups.core.TabGroupColor
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.ui.JBUI
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.JComponent

/** Group label in the tab strip. The strip adapter handles its mouse input. */
internal class GroupChip(val groupId: String) : JComponent() {
    interface Callbacks {
        fun toggle(chip: GroupChip)
        fun showMenu(chip: GroupChip)
        fun dragMoved(chip: GroupChip, screenPoint: Point)
        fun dragFinished(chip: GroupChip, screenPoint: Point?)
        fun openMember(chip: GroupChip, file: VirtualFile)
    }

    var label: String = ""
        set(value) {
            if (field != value) {
                field = value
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
    var collapsed: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateTooltip()
            }
        }

    /** The tab shows nothing but this chip, so all of it reacts like the chip. */
    var fillsTab = false

    var overflow: Int = 0
        set(value) {
            if (field != value) {
                field = value
                revalidate()
                repaint()
            }
        }

    init {
        isOpaque = false
        font = JBUI.Fonts.label().asBold()
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        updateTooltip()
    }

    private fun updateTooltip() {
        val name = label.ifEmpty { TabGroupsBundle.message("group.name.default") }
        toolTipText = TabGroupsBundle.message("chip.tooltip.expanded", name)
    }

    private fun text(): String = when {
        overflow > 0 && label.isEmpty() -> "+$overflow"
        overflow > 0 -> "$label  +$overflow"
        else -> label
    }

    private fun pillHeight(): Int = getFontMetrics(font).height + JBUI.scale(6)

    private fun gap(): Int = JBUI.scale(6)

    override fun getPreferredSize(): Dimension {
        val fm = getFontMetrics(font)
        val h = pillHeight()
        val textWidth = fm.stringWidth(text())
        val w = if (textWidth == 0) h else minOf(textWidth + JBUI.scale(16), JBUI.scale(170))
        return Dimension(w + gap(), h)
    }

    fun pillBounds(): Rectangle {
        val h = minOf(pillHeight(), height)
        return Rectangle(0, (height - h) / 2, width - gap(), h)
    }

    override fun paintComponent(g: Graphics) = g.paintSmooth { g2 ->
        UISettings.setupAntialiasing(g2)
        val r = pillBounds()
        val arc = JBUI.scale(10)
        g2.color = GroupColors.chip(color)
        g2.fillRoundRect(r.x, r.y, r.width, r.height, arc, arc)

        val fm = g2.getFontMetrics(font)
        val text = fit(text(), fm, r.width - JBUI.scale(12))
        g2.color = GroupColors.chipText(color)
        g2.font = font
        g2.drawString(text, r.x + (r.width - fm.stringWidth(text)) / 2, r.y + (r.height - fm.height) / 2 + fm.ascent)
    }

    private fun fit(text: String, fm: FontMetrics, maxWidth: Int): String {
        if (fm.stringWidth(text) <= maxWidth) return text
        var end = text.length
        while (end > 0 && fm.stringWidth(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }

    // Without a registered tooltip, the tab's own one would show here.
    override fun getToolTipText(event: MouseEvent?): String? {
        if (collapsed) return null
        updateTooltip()
        return super.getToolTipText(event)
    }
}
