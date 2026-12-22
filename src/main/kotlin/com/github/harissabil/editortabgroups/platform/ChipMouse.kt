package com.github.harissabil.editortabgroups.platform

import com.github.harissabil.editortabgroups.ui.GroupChip
import com.github.harissabil.editortabgroups.ui.GroupTabList
import com.intellij.openapi.util.Weighted
import com.intellij.util.ui.JBUI
import java.awt.Cursor
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.SwingUtilities
import kotlin.math.abs

/** Mouse input on group chips. It runs on the glass pane, before the tab strip sees the events. */
internal class ChipMouse(
    private val chips: Collection<GroupChip>,
    private val callbacks: GroupChip.Callbacks,
    private val tabList: GroupTabList,
    private val tabDrag: TabDrag,
) : MouseAdapter(), Weighted {
    private var pressed: GroupChip? = null
    private var pressPoint = Point()
    private var dragging = false

    // Runs before the IDE's MouseDragHelper (weight 2), so pressing a chip never drags its tab.
    override fun getWeight(): Double = 1.0

    private fun chipAt(e: MouseEvent): GroupChip? = chips.firstOrNull { chip ->
        val area = if (chip.fillsTab) chip.parent as? JComponent ?: chip else chip
        chip.isShowing && Point(e.locationOnScreen).let {
            SwingUtilities.convertPointFromScreen(it, area)
            area.visibleRect.contains(it)
        }
    }

    override fun mouseMoved(e: MouseEvent) = tabList.hover(chipAt(e)?.takeIf { it.collapsed })

    override fun mousePressed(e: MouseEvent) {
        val chip = chipAt(e) ?: return tabDrag.pressed(e.locationOnScreen)
        tabList.close()
        e.consume()
        if (e.isPopupTrigger) return callbacks.showMenu(chip)
        if (!SwingUtilities.isLeftMouseButton(e)) return
        pressed = chip
        pressPoint = e.locationOnScreen
        dragging = false
    }

    override fun mouseDragged(e: MouseEvent) {
        val chip = pressed ?: return tabDrag.moved(e.locationOnScreen)
        e.consume()
        val p = e.locationOnScreen
        val threshold = JBUI.scale(6)
        if (!dragging && (abs(p.x - pressPoint.x) > threshold || abs(p.y - pressPoint.y) > threshold)) {
            dragging = true
            chip.cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
        }
        if (dragging) callbacks.dragMoved(chip, p)
    }

    override fun mouseReleased(e: MouseEvent) {
        val chip = pressed
        if (chip == null) {
            // The IDE needs this event to finish the drag, also above a chip.
            if (tabDrag.released(e.locationOnScreen)) return
            val released = chipAt(e) ?: return
            e.consume()
            if (e.isPopupTrigger) callbacks.showMenu(released)
            return
        }
        e.consume()
        pressed = null
        chip.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        when {
            dragging -> callbacks.dragFinished(chip, e.locationOnScreen)
            chipAt(e) === chip -> callbacks.toggle(chip)
        }
        dragging = false
    }

    override fun mouseClicked(e: MouseEvent) {
        if (chipAt(e) != null) e.consume()
    }
}
