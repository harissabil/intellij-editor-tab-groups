package com.github.harissabil.editortabgroups.platform

import com.github.harissabil.editortabgroups.core.TabGroupColor
import com.github.harissabil.editortabgroups.ui.GroupChip
import com.github.harissabil.editortabgroups.ui.GroupColors
import com.github.harissabil.editortabgroups.ui.OverflowBadge
import com.github.harissabil.editortabgroups.ui.paintSmooth
import com.intellij.openapi.ui.AbstractPainter
import com.intellij.ui.ColorUtil
import com.intellij.util.ui.JBUI
import java.awt.Component
import java.awt.Graphics2D
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.SwingUtilities

internal data class GroupDecoration(val chip: GroupChip, val memberLabels: List<Component>, val badge: OverflowBadge? = null)

/** Paints the line under each group, and the drop marker while a group is dragged, on the glass pane. */
internal class GroupDecorationPainter(private val tabsComponent: JComponent) : AbstractPainter() {
    var decorations: List<GroupDecoration> = emptyList()
        set(value) {
            field = value
            setNeedsRepaint(true)
        }

    /** The group that takes in the dragged tab if it is dropped now. */
    var drop: GroupDrop? = null
        set(value) {
            if (field == value) return
            field = value
            setNeedsRepaint(true)
            tabsComponent.repaint()
        }

    /** In tab strip coordinates. */
    var dropMarker: Pair<Rectangle, TabGroupColor>? = null
        set(value) {
            field = value
            setNeedsRepaint(true)
        }

    override fun needsRepaint(): Boolean = decorations.isNotEmpty() || dropMarker != null

    override fun executePaint(component: Component, g: Graphics2D) {
        if (!tabsComponent.isShowing) return
        val clip = SwingUtilities.convertRectangle(tabsComponent, tabsComponent.visibleRect, component)
        g.paintSmooth { g2 ->
            g2.clip(clip)
            for (d in decorations) paint(component, g2, d)
            drop?.let { paint(component, g2, it) }
            dropMarker?.let { (rect, color) ->
                val r = SwingUtilities.convertRectangle(tabsComponent, rect, component)
                g2.color = GroupColors.chip(color)
                g2.fillRoundRect(r.x, r.y, r.width, r.height, r.width, r.width)
            }
        }
    }

    private fun paint(target: Component, g: Graphics2D, d: GroupDrop) {
        val r = SwingUtilities.convertRectangle(tabsComponent, d.area, target)
        val inset = JBUI.scale(2)
        val arc = JBUI.scale(10)
        g.color = ColorUtil.withAlpha(GroupColors.chip(d.color), 0.3)
        g.fillRoundRect(r.x, r.y + inset, r.width, r.height - inset * 2, arc, arc)
        if (d.line == null) return
        val x = SwingUtilities.convertPoint(tabsComponent, d.line, 0, target).x
        g.color = GroupColors.chip(d.color)
        g.fillRoundRect(x - inset / 2, r.y + inset * 2, inset, r.height - inset * 4, inset, inset)
    }

    private fun paint(target: Component, g: Graphics2D, d: GroupDecoration) {
        val chip = d.chip
        val members = d.memberLabels.mapNotNull { (it as? JComponent)?.let { label -> visibleArea(label, target) } }
        if (members.isEmpty()) return
        val start = visibleArea(chip, target)
            ?.let { SwingUtilities.convertRectangle(chip, chip.pillBounds(), target).x }
        var left = start ?: Int.MAX_VALUE
        var right = Int.MIN_VALUE
        var bottom = Int.MIN_VALUE
        for (r in members) {
            if (start == null) left = minOf(left, r.x)
            right = maxOf(right, r.x + r.width)
            bottom = maxOf(bottom, r.y + r.height)
        }
        d.badge?.let { visibleArea(it, target) }?.let { right = maxOf(right, it.x + it.width) }
        val thickness = JBUI.scale(2)
        val y = bottom - thickness - JBUI.scale(1)
        g.color = GroupColors.chip(chip.color)
        g.fillRoundRect(left, y, right - left - JBUI.scale(4), thickness, thickness, thickness)
    }

    // Bounds alone are not enough: tabs that overflow the strip have zero size, and scrolled ones are clipped.
    private fun visibleArea(c: JComponent, target: Component): Rectangle? {
        if (!c.isShowing) return null
        val visible = c.visibleRect
        if (visible.isEmpty) return null
        return SwingUtilities.convertRectangle(c, visible, target)
    }
}
