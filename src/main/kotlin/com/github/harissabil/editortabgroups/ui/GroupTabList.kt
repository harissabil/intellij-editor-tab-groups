package com.github.harissabil.editortabgroups.ui

import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBList
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer

private const val HOVER_DELAY_MS = 400

/** Lists the tabs of a collapsed group while the mouse rests on its chip. */
internal class GroupTabList(
    private val itemsOf: (GroupChip) -> List<Item>,
    private val onPick: (GroupChip, VirtualFile) -> Unit,
) {
    class Item(val file: VirtualFile, val info: TabInfo, val selected: Boolean)

    private var hovered: GroupChip? = null
    private var owner: GroupChip? = null
    private var popup: JBPopup? = null

    private val openTimer = Timer(HOVER_DELAY_MS) { open() }.apply { isRepeats = false }
    private val closeTimer = Timer(100) { closeIfMouseOut() }

    fun hover(chip: GroupChip?) {
        if (chip === hovered) return
        hovered = chip
        if (chip == null || chip === owner) openTimer.stop() else openTimer.restart()
    }

    fun close() {
        openTimer.stop()
        closePopup()
    }

    private fun closePopup() {
        closeTimer.stop()
        popup?.cancel()
        popup = null
        owner = null
    }

    fun closeIfOutdated() {
        val chip = owner ?: return
        if (!chip.collapsed || chip.parent == null) closePopup()
    }

    private fun open() {
        val chip = hovered ?: return
        val pointer = MouseInfo.getPointerInfo()?.location ?: return
        if (!chip.collapsed || screenBounds(chip)?.contains(pointer) != true) return
        val items = itemsOf(chip)
        if (items.isEmpty()) return
        closePopup()

        val content = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4)
            background = JBUI.CurrentTheme.Popup.BACKGROUND
            add(createList(chip, items))
        }
        val opened = JBPopupFactory.getInstance().createComponentPopupBuilder(content, null)
            .setRequestFocus(false)
            .setFocusable(false)
            .setCancelOnClickOutside(true)
            .createPopup()
        opened.addListener(object : JBPopupListener {
            override fun onClosed(event: LightweightWindowEvent) {
                if (popup !== opened) return
                closeTimer.stop()
                popup = null
                owner = null
            }
        })
        popup = opened
        owner = chip
        opened.show(RelativePoint(chip.parent, Point(0, chip.parent.height)))
        closeTimer.restart()
    }

    private fun createList(chip: GroupChip, items: List<Item>) = JBList(items).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = ItemRenderer()
        fixedCellHeight = JBUI.scale(30)
        isOpaque = false
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val index = indexAt(e.point)
                if (index >= 0) selectedIndex = index else clearSelection()
            }

            override fun mouseExited(e: MouseEvent) = clearSelection()

            override fun mouseReleased(e: MouseEvent) {
                val index = indexAt(e.point)
                if (index < 0 || !SwingUtilities.isLeftMouseButton(e)) return
                close()
                onPick(chip, items[index].file)
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    private fun JList<*>.indexAt(point: Point): Int {
        val index = locationToIndex(point)
        return if (index >= 0 && getCellBounds(index, index).contains(point)) index else -1
    }

    private fun closeIfMouseOut() {
        val pointer = MouseInfo.getPointerInfo()?.location ?: return
        val area = listOfNotNull(owner, popup?.content).mapNotNull(::screenBounds).reduceOrNull(Rectangle::union)
        // The next group's list may be about to open.
        if (area == null || !area.contains(pointer)) closePopup()
    }

    private fun screenBounds(c: Component): Rectangle? =
        if (c.isShowing) Rectangle(c.locationOnScreen, c.size) else null

    // Matches the IDE's own list of hidden tabs, where only the open tab's icon is not dimmed.
    private class ItemRenderer : JPanel(BorderLayout()), ListCellRenderer<Item> {
        private val title = SimpleColoredComponent().apply {
            ipad = JBUI.emptyInsets()
            iconTextGap = JBUI.scale(8)
            isOpaque = false
        }
        private var hovered = false
        private var tabColor: Color? = null

        init {
            isOpaque = false
            border = JBUI.Borders.empty(0, 8, 0, 12)
            add(title)
        }

        override fun getListCellRendererComponent(
            list: JList<out Item>,
            value: Item,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean,
        ): Component {
            hovered = isSelected
            tabColor = value.info.tabColor
            title.clear()
            title.icon = value.info.icon?.let {
                if (value.selected) it
                else IconLoader.getTransparentIcon(it, JBUI.CurrentTheme.EditorTabs.unselectedAlpha())
            }
            value.info.coloredText.appendToComponent(title)
            return this
        }

        override fun paintComponent(g: Graphics) {
            val color = if (hovered) JBUI.CurrentTheme.List.Selection.background(true) else tabColor ?: return
            g.paintSmooth {
                it.color = color
                val arc = JBUI.scale(8)
                it.fillRoundRect(0, JBUI.scale(1), width, height - JBUI.scale(2), arc, arc)
            }
        }
    }
}
