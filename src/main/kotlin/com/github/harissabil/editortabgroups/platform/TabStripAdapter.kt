package com.github.harissabil.editortabgroups.platform

import com.github.harissabil.editortabgroups.core.TabGroupColor
import com.github.harissabil.editortabgroups.ui.GroupChip
import com.github.harissabil.editortabgroups.ui.OverflowBadge
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.Weighted
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeGlassPaneUtil
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBList
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.JBTabsEx
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabsListener
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.Collections
import java.util.IdentityHashMap
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.abs
import kotlin.math.roundToInt

private val LOG = logger<TabStripAdapter>()

private const val ANIMATION_MS = 220

private const val HOVER_DELAY_MS = 400

// Default of the ide.editor.tabs.fadeout.width registry key.
private const val FADEOUT_WIDTH = 10

internal data class StripView(
    val order: List<VirtualFile>,
    val hidden: Set<VirtualFile>,
    val chips: List<ChipView>,
)

internal data class ChipView(
    val groupId: String,
    val label: String,
    val color: TabGroupColor,
    val collapsed: Boolean,
    val carrier: VirtualFile,
    val members: Set<VirtualFile>,
    /** The carrier shows only the chip. */
    val compact: Boolean,
    val overflow: Int,
)

/**
 * All access to editor tab strip internals goes through this class.
 *
 * Tested with IntelliJ IDEA 2026.1.4 (IU-261.26222.65) and Android Studio 2026.1.4 (AI-261.26222.65.2614).
 *
 * - Collapsing uses [TabInfo.isHidden], which the platform otherwise only uses during tab drag-out.
 *   Hidden tabs keep their editors open.
 * - The tab label returned by [JBTabs.getTabLabel] is assumed to be a [BorderLayout] container. The chip
 *   goes into its WEST slot (EAST when the close button is on the left).
 * - The group line is painted on the glass pane.
 */
internal class TabStripAdapter(
    val window: EditorWindow,
    private val events: Events,
    private val chipCallbacks: GroupChip.Callbacks,
) : Disposable {
    interface Events {
        fun selectionChanged(strip: TabStripAdapter)
        fun tabsMoved(strip: TabStripAdapter)
        fun tabRemoved(strip: TabStripAdapter, file: VirtualFile)
    }

    private val tabs: JBTabs get() = window.tabbedPane.tabs

    private val chips = HashMap<String, GroupChip>()
    private val badges = HashMap<String, OverflowBadge>()
    // Label parts changed for a compact chip: true = hidden, false = the title area squeezed to zero width.
    private val compacted = IdentityHashMap<Component, Boolean>()
    private val compactLabels: MutableSet<Component> = Collections.newSetFromMap(IdentityHashMap())
    private var painter: GroupDecorationPainter? = null

    private val animations = IdentityHashMap<JComponent, WidthAnimation>()
    private val timer = Timer(1000 / 60) { stepAnimations() }
    private var rendered = false

    private var chipViews: Map<String, ChipView> = emptyMap()
    private var hoverChip: GroupChip? = null
    private val hoverTimer = Timer(HOVER_DELAY_MS) { showMemberList() }.apply { isRepeats = false }
    private val mouseOutTimer = Timer(100) { closeIfMouseOut() }
    private var memberPopup: JBPopup? = null
    private var memberPopupChip: GroupChip? = null

    init {
        tabs.addListener(object : TabsListener {
            override fun selectionChanged(oldSelection: TabInfo?, newSelection: TabInfo?) =
                events.selectionChanged(this@TabStripAdapter)

            override fun tabsMoved() = events.tabsMoved(this@TabStripAdapter)

            override fun tabRemoved(tabToRemove: TabInfo) {
                fileOf(tabToRemove)?.let { events.tabRemoved(this@TabStripAdapter, it) }
            }
        }, this)
    }

    val isAlive: Boolean get() = !window.isDisposed

    fun files(): List<VirtualFile> = tabs.tabs.mapNotNull(::fileOf)

    fun visibleFiles(): List<VirtualFile> = tabs.tabs.filter { !it.isHidden }.mapNotNull(::fileOf)

    fun pinnedFiles(): Set<VirtualFile> = tabs.tabs.filter { it.isPinned }.mapNotNull(::fileOf).toSet()

    // JBTabs has no selection when a hidden tab was opened from elsewhere; the window still knows it.
    fun selectedFile(): VirtualFile? = window.selectedFile

    fun chip(groupId: String): GroupChip? = chips[groupId]?.takeIf { it.isShowing }

    fun reorder(order: List<VirtualFile>) {
        // sortVisible leaves hidden tabs out
        val hidden = tabs.tabs.filter { it.isHidden }
        hidden.forEach { it.isHidden = false }
        sortVisible(order)
        hidden.forEach { it.isHidden = true }
    }

    private fun sortVisible(order: List<VirtualFile>) {
        val sorter = tabs as? JBTabsEx ?: run {
            LOG.warn("Editor tabs are not JBTabsEx (${tabs.javaClass.name}), cannot reorder")
            return
        }
        val position = order.withIndex().associate { it.value to it.index }
        sorter.sortTabs(compareBy { fileOf(it)?.let(position::get) ?: Int.MAX_VALUE })
    }

    fun render(view: StripView) {
        val all = tabs.tabs
        val selected = selectedFile()
        val selectedInfo = all.firstOrNull { fileOf(it) == selected }
        val animate = rendered && tabs.component.isShowing
        rendered = true

        for (info in all) {
            val hide = info !== selectedInfo && fileOf(info) in view.hidden
            if (animate) animateHidden(info, hide) else if (info.isHidden != hide) info.isHidden = hide
        }
        // The strip remembers one index per hidden tab, taken as each was hidden, so tabs shown again can
        // come back in any order.
        val visible = visibleFiles()
        if (visible != view.order.filter(visible.toSet()::contains)) sortVisible(view.order)
        if (selectedInfo != null && tabs.selectedInfo !== selectedInfo) {
            tabs.select(selectedInfo, false)
        }

        chipViews = view.chips.associateBy { it.groupId }
        memberPopupChip?.let { if (chipViews[it.groupId]?.collapsed != true) closeMemberList() }
        renderChips(view.chips, all, animate)
        renderBadges(view.chips, all)
        renderDecorations(view.chips, all)

        tabs.component.revalidate()
        tabs.component.repaint()
    }

    fun tabAt(screenPoint: Point): Pair<VirtualFile, Boolean>? {
        for (info in tabs.tabs) {
            if (info.isHidden) continue
            val label = tabs.getTabLabel(info) ?: continue
            if (!label.isShowing) continue
            val p = Point(screenPoint)
            SwingUtilities.convertPointFromScreen(p, label)
            if (p.x in 0 until label.width && p.y in 0 until label.height) {
                val file = fileOf(info) ?: return null
                return file to (p.x < label.width / 2)
            }
        }
        return null
    }

    private fun renderChips(views: List<ChipView>, all: List<TabInfo>, animate: Boolean) {
        val wanted = views.associateBy { it.groupId }
        for ((id, chip) in chips.toList()) {
            if (id !in wanted) {
                detach(chip)
                chips.remove(id)
            }
        }
        for (view in views) {
            val info = all.firstOrNull { fileOf(it) == view.carrier } ?: continue
            val label = tabs.getTabLabel(info) as? JComponent ?: continue
            val layout = label.layout as? BorderLayout
            if (layout == null) {
                LOG.warn("Tab label layout is ${label.layout?.javaClass?.name}, expected BorderLayout")
                continue
            }
            val chip = chips.getOrPut(view.groupId) { GroupChip(view.groupId) }
            chip.label = view.label
            chip.color = view.color
            chip.collapsed = view.collapsed
            chip.overflow = view.overflow
            if (chip.parent !== label) {
                detach(chip)
                val westFree = layout.getLayoutComponent(BorderLayout.WEST) == null
                val slot = if (westFree) BorderLayout.WEST else BorderLayout.EAST
                if (layout.getLayoutComponent(slot) != null) {
                    LOG.warn("No free slot in tab label for the group chip")
                    continue
                }
                label.add(chip, slot)
            }
            setCompact(label, layout, chip, view.compact, animate)
            label.revalidate()
        }
    }

    private fun setCompact(
        label: JComponent,
        layout: BorderLayout,
        chip: GroupChip,
        compact: Boolean,
        animate: Boolean,
    ) {
        val others = listOf(BorderLayout.CENTER, BorderLayout.EAST, BorderLayout.WEST)
            .mapNotNull(layout::getLayoutComponent)
            .filter { it !== chip }
        val center = layout.getLayoutComponent(BorderLayout.CENTER)
        val east = layout.getLayoutComponent(BorderLayout.EAST).takeIf { it !== chip }
        // The title area is squeezed rather than hidden: the label paints a fade-out over a hidden or
        // too narrow title area, which would cover the chip (TabLabel.paintFadeout).
        fun hideOthers(width: Int? = null) {
            for (c in others) {
                if (compacted.containsKey(c)) continue
                if (c === center && c is JComponent) {
                    c.preferredSize = Dimension(0, c.preferredSize.height)
                    compacted[c] = false
                } else if (c.isVisible) {
                    c.isVisible = false
                    compacted[c] = true
                }
            }
            // The tab's hover background reaches to the close button, and a hidden one is not laid out.
            east?.setLocation((width ?: naturalWidth(label)) - label.insets.right - east.width, east.y)
        }
        fun showOthers() {
            for (c in others) compacted.remove(c)?.let { hidden -> restore(c, hidden) }
        }
        if (compact == label in compactLabels) {
            if (compact && label !in animations) hideOthers()
            return
        }
        if (compact) compactLabels.add(label) else compactLabels.remove(label)
        if (!animate) {
            if (animations.remove(label) != null) label.preferredSize = null
            return if (compact) hideOthers() else showOthers()
        }
        val from = currentWidth(label)
        showOthers()
        val full = naturalWidth(label)
        val besideTitle = full - (center?.preferredSize?.width ?: 0)
        hideOthers(from)
        val target = if (compact) naturalWidth(label) else full
        // Without room for the title, its fade-out and the close button would be painted over the chip.
        val resize = { width: Int -> if (width - besideTitle < JBUI.scale(FADEOUT_WIDTH)) hideOthers(width) else showOthers() }
        animateWidth(label, target, from, resize) { if (compact) hideOthers() else showOthers() }
    }

    // Firefox shows "+N" right after the group. It goes into the WEST slot of the next visible tab;
    // when there is none or the slot is taken, the chip shows the count instead.
    private fun renderBadges(views: List<ChipView>, all: List<TabInfo>) {
        val placed = HashSet<String>()
        for (view in views) {
            if (view.overflow <= 0) continue
            val chip = chips[view.groupId] ?: continue
            val lastMember = all.indexOfLast { !it.isHidden && fileOf(it) in view.members }
            val next = all.drop(lastMember + 1).firstOrNull { !it.isHidden } ?: continue
            val label = tabs.getTabLabel(next) as? JComponent ?: continue
            val layout = label.layout as? BorderLayout ?: continue
            val badge = badges.getOrPut(view.groupId) { OverflowBadge(view.groupId) { chipCallbacks.toggle(chip) } }
            badge.count = view.overflow
            badge.color = view.color
            if (badge.parent !== label) {
                detach(badge)
                if (layout.getLayoutComponent(BorderLayout.WEST) != null) continue
                label.add(badge, BorderLayout.WEST)
                label.revalidate()
            }
            chip.overflow = 0
            placed.add(view.groupId)
        }
        for ((id, badge) in badges.toList()) {
            if (id !in placed) {
                detach(badge)
                badges.remove(id)
            }
        }
    }

    private fun renderDecorations(views: List<ChipView>, all: List<TabInfo>) {
        val component = tabs.component
        if (painter == null) {
            if (!component.isShowing) return
            val glassPane = IdeGlassPaneUtil.find(component)
            painter = GroupDecorationPainter(component).also { glassPane.addPainter(component, it, this) }
            val mouse = ChipMouse()
            glassPane.addMousePreprocessor(mouse, this)
            glassPane.addMouseMotionPreprocessor(mouse, this)
        }
        painter?.decorations = views.mapNotNull { view ->
            val chip = chips[view.groupId]?.takeIf { it.parent != null } ?: return@mapNotNull null
            val labels = all
                .filter { !it.isHidden && fileOf(it) in view.members && !(view.compact && fileOf(it) == view.carrier) }
                .mapNotNull(tabs::getTabLabel)
            GroupDecoration(chip, labels, badges[view.groupId]?.takeIf { it.parent != null })
        }
    }

    /** Shows where a dragged group would land: at the left or right edge of the tab under [screenPoint]. */
    fun showDropMarker(screenPoint: Point, excluded: Set<VirtualFile>, color: TabGroupColor) {
        val (file, leftHalf) = tabAt(screenPoint) ?: return clearDropMarker()
        if (file in excluded) return clearDropMarker()
        val info = tabs.tabs.firstOrNull { fileOf(it) == file } ?: return clearDropMarker()
        val label = tabs.getTabLabel(info) ?: return clearDropMarker()
        val r = SwingUtilities.convertRectangle(label.parent, label.bounds, tabs.component)
        val width = JBUI.scale(2)
        val x = if (leftHalf) r.x else r.x + r.width - width
        painter?.dropMarker = Rectangle(x, r.y + JBUI.scale(4), width, r.height - JBUI.scale(8)) to color
    }

    fun clearDropMarker() {
        painter?.dropMarker = null
    }

    // Runs before IntelliJ's tab drag (MouseDragHelper, weight 2) and consumes events on chips, so pressing
    // a chip never drags its tab.
    private inner class ChipMouse : MouseAdapter(), Weighted {
        private var pressed: GroupChip? = null
        private var pressPoint: Point? = null
        private var dragging = false

        override fun getWeight(): Double = 1.0

        // Only the part of a chip Swing shows counts: overflowing tabs are laid out with zero size.
        private fun chipAt(e: MouseEvent): GroupChip? = chips.values.firstOrNull { chip ->
            chip.isShowing && Point(e.locationOnScreen).let {
                SwingUtilities.convertPointFromScreen(it, chip)
                chip.visibleRect.contains(it)
            }
        }

        override fun mouseMoved(e: MouseEvent) {
            val chip = chipAt(e)?.takeIf { it.collapsed }
            if (chip === hoverChip) return
            hoverChip = chip
            if (chip == null || chip === memberPopupChip) hoverTimer.stop() else hoverTimer.restart()
        }

        override fun mousePressed(e: MouseEvent) {
            val chip = chipAt(e) ?: return
            closeMemberList()
            e.consume()
            if (e.isPopupTrigger) return chipCallbacks.showMenu(chip)
            if (!SwingUtilities.isLeftMouseButton(e)) return
            pressed = chip
            pressPoint = e.locationOnScreen
            dragging = false
        }

        override fun mouseDragged(e: MouseEvent) {
            val chip = pressed ?: return
            e.consume()
            val start = pressPoint ?: return
            val p = e.locationOnScreen
            if (!dragging && (abs(p.x - start.x) > JBUI.scale(6) || abs(p.y - start.y) > JBUI.scale(6))) {
                dragging = true
                chip.cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
            }
            if (dragging) chipCallbacks.dragMoved(chip, p)
        }

        override fun mouseReleased(e: MouseEvent) {
            val chip = pressed
            if (chip == null) {
                chipAt(e)?.let {
                    e.consume()
                    if (e.isPopupTrigger) chipCallbacks.showMenu(it)
                }
                return
            }
            e.consume()
            pressed = null
            chip.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            when {
                dragging -> chipCallbacks.dragFinished(chip, e.locationOnScreen)
                chipAt(e) === chip -> chipCallbacks.toggle(chip)
            }
            dragging = false
        }

        override fun mouseClicked(e: MouseEvent) {
            if (chipAt(e) != null) e.consume()
        }
    }

    private fun restore(c: Component, hidden: Boolean) {
        if (hidden) c.isVisible = true else (c as? JComponent)?.preferredSize = null
    }

    private fun detach(component: JComponent) {
        val parent: Container = component.parent ?: return
        parent.remove(component)
        if (component is GroupChip) {
            compactLabels.remove(parent)
            if (animations[parent]?.resize != null) {
                animations.remove(parent)
                (parent as JComponent).preferredSize = null
            }
            for (c in parent.components) compacted.remove(c)?.let { hidden -> restore(c, hidden) }
        }
        parent.revalidate()
        parent.repaint()
    }

    // Tabs are animated by forcing the tab label's preferred width, which the tab layout uses for its
    // size, from the current width to the target, then clearing it again.

    private class WidthAnimation(
        val from: Int,
        val to: Int,
        val start: Long,
        val resize: ((Int) -> Unit)?,
        val onDone: () -> Unit,
    ) {
        var current = from
    }

    private fun animateHidden(info: TabInfo, hide: Boolean) {
        val label = tabs.getTabLabel(info) as? JComponent
        if (label == null || !label.isShowing && !info.isHidden) {
            if (info.isHidden != hide) info.isHidden = hide
            return
        }
        val running = animations[label]
        if (hide) {
            if (!info.isHidden && running?.to != 0) animateWidth(label, 0) { info.isHidden = true }
        } else if (info.isHidden) {
            info.isHidden = false
            animateWidth(label, naturalWidth(label), from = 0) {}
        } else if (running?.to == 0) {
            animateWidth(label, naturalWidth(label)) {}
        }
    }

    private fun animateWidth(
        label: JComponent,
        to: Int,
        from: Int = currentWidth(label),
        resize: ((Int) -> Unit)? = null,
        onDone: () -> Unit,
    ) {
        animations[label] = WidthAnimation(from, to, System.currentTimeMillis(), resize, onDone)
        resize?.invoke(from)
        setWidth(label, from)
        if (!timer.isRunning) timer.start()
    }

    private fun currentWidth(label: JComponent): Int =
        animations[label]?.current ?: label.width.takeIf { it > 0 } ?: naturalWidth(label)

    private fun naturalWidth(c: JComponent): Int {
        val forced = if (c.isPreferredSizeSet) c.preferredSize else null
        c.preferredSize = null
        val width = c.preferredSize.width
        if (forced != null) c.preferredSize = forced
        return width
    }

    private fun setWidth(label: JComponent, width: Int) {
        label.preferredSize = Dimension(width, label.preferredSize.height)
    }

    private fun stepAnimations() {
        val now = System.currentTimeMillis()
        for ((label, a) in animations.toList()) {
            val t = ((now - a.start).toFloat() / ANIMATION_MS).coerceIn(0f, 1f)
            val eased = if (t < 0.5f) 4 * t * t * t else 1 - (-2 * t + 2).let { it * it * it } / 2
            a.current = (a.from + (a.to - a.from) * eased).roundToInt()
            if (t >= 1f) {
                animations.remove(label)
                label.preferredSize = null
                a.onDone()
            } else {
                a.resize?.invoke(a.current)
                setWidth(label, a.current)
            }
            label.revalidate()
        }
        // lay out now rather than on the next revalidation pass, so every frame shows
        val component = tabs.component
        component.revalidate()
        component.validate()
        component.repaint()
        if (animations.isEmpty()) timer.stop()
    }

    // Like Firefox: resting on a collapsed group's chip lists its tabs, and picking one opens it.

    private class MemberItem(val file: VirtualFile, val info: TabInfo, val current: Boolean)

    // Rendered like the editor's own list of hidden tabs: the tab's colored title, and every icon but the
    // open tab's dimmed as in the tab bar. Rows are roomier, like the browser's group panel.
    private class MemberRenderer : JPanel(BorderLayout()), ListCellRenderer<MemberItem> {
        // SimpleColoredComponent pads itself; the row's padding lives on the panel instead.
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
            list: JList<out MemberItem>,
            value: MemberItem,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean,
        ): Component {
            hovered = isSelected
            tabColor = value.info.tabColor
            title.clear()
            val icon = value.info.icon
            title.icon = if (icon == null || value.current) icon
            else IconLoader.getTransparentIcon(icon, JBUI.CurrentTheme.EditorTabs.unselectedAlpha())
            value.info.coloredText.appendToComponent(title)
            return this
        }

        override fun paintComponent(g: Graphics) {
            val color = if (hovered) JBUI.CurrentTheme.List.Selection.background(true) else tabColor ?: return
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = color
                val arc = JBUI.scale(8)
                g2.fillRoundRect(0, JBUI.scale(1), width, height - JBUI.scale(2), arc, arc)
            } finally {
                g2.dispose()
            }
        }
    }

    private fun showMemberList() {
        val chip = hoverChip ?: return
        val view = chipViews[chip.groupId] ?: return
        val pointer = MouseInfo.getPointerInfo()?.location ?: return
        if (!view.collapsed || !chip.isShowing || screenBounds(chip)?.contains(pointer) != true) return
        val selected = selectedFile()
        val items = tabs.tabs.mapNotNull { info ->
            fileOf(info)?.takeIf { it in view.members }?.let { MemberItem(it, info, it == selected) }
        }
        if (items.isEmpty()) return
        closeMemberList()

        val list = JBList(items)
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.cellRenderer = MemberRenderer()
        list.fixedCellHeight = JBUI.scale(30)
        list.isOpaque = false
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val index = list.locationToIndex(e.point)
                if (index >= 0 && list.getCellBounds(index, index).contains(e.point)) list.selectedIndex = index
                else list.clearSelection()
            }

            override fun mouseExited(e: MouseEvent) = list.clearSelection()

            override fun mouseReleased(e: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(e)) return
                val index = list.locationToIndex(e.point).takeIf { it >= 0 } ?: return
                closeMemberList()
                chipCallbacks.openMember(chip, items[index].file)
            }
        }
        list.addMouseListener(mouse)
        list.addMouseMotionListener(mouse)
        val content = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4)
            background = JBUI.CurrentTheme.Popup.BACKGROUND
            add(list)
        }

        val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(content, null)
            .setRequestFocus(false)
            .setFocusable(false)
            .setCancelOnClickOutside(true)
            .createPopup()
        popup.addListener(object : JBPopupListener {
            override fun onClosed(event: LightweightWindowEvent) {
                if (memberPopup === popup) {
                    memberPopup = null
                    memberPopupChip = null
                    mouseOutTimer.stop()
                }
            }
        })
        memberPopup = popup
        memberPopupChip = chip
        val anchor = chip.parent as? JComponent ?: chip
        popup.show(RelativePoint(anchor, Point(0, anchor.height)))
        mouseOutTimer.restart()
    }

    // The chip, the list and the gap between them count as inside.
    private fun closeIfMouseOut() {
        val chip = memberPopupChip ?: return mouseOutTimer.stop()
        val popup = memberPopup ?: return mouseOutTimer.stop()
        val pointer = MouseInfo.getPointerInfo()?.location ?: return
        val area = listOfNotNull(screenBounds(chip), screenBounds(popup.content)).reduceOrNull(Rectangle::union)
        if (area == null || !area.contains(pointer)) closeMemberList()
    }

    private fun closeMemberList() {
        hoverTimer.stop()
        mouseOutTimer.stop()
        memberPopup?.cancel()
        memberPopup = null
        memberPopupChip = null
    }

    private fun screenBounds(c: Component): Rectangle? =
        if (c.isShowing) Rectangle(c.locationOnScreen, c.size) else null

    override fun dispose() {
        closeMemberList()
        timer.stop()
        for ((label, a) in animations) {
            label.preferredSize = null
            a.onDone()
        }
        animations.clear()
        painter?.decorations = emptyList()
        chips.values.forEach(::detach)
        chips.clear()
        badges.values.forEach(::detach)
        badges.clear()
        if (!isAlive) return
        for (info in tabs.tabs) {
            if (info.isHidden) info.isHidden = false
        }
    }

    companion object {
        fun fileOf(info: TabInfo): VirtualFile? = info.`object` as? VirtualFile
    }
}
