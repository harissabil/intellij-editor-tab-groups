package com.github.harissabil.editortabgroups.platform

import com.github.harissabil.editortabgroups.core.TabGroupColor
import com.github.harissabil.editortabgroups.ui.GroupChip
import com.github.harissabil.editortabgroups.ui.GroupTabList
import com.github.harissabil.editortabgroups.ui.OverflowBadge
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeGlassPaneUtil
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.JBTabsEx
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabsListener
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Point
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.SwingUtilities

private val LOG = logger<TabStripAdapter>()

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
    /** The carrier tab shows only the chip. */
    val compact: Boolean,
    val overflow: Int,
)

/**
 * Everything that depends on the inner workings of the editor tab strip.
 *
 * - Collapsed tabs are hidden with [TabInfo.isHidden], which keeps their editors open.
 * - Tab labels are expected to use a [BorderLayout]. The chip takes the free side slot.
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
    private var painter: GroupDecorationPainter? = null
    private var rendered = false
    private var members: Map<String, Set<VirtualFile>> = emptyMap()

    private val animator = WidthAnimator { tabs.component }
    private val compactLabels = CompactLabels(animator)
    private val tabList = GroupTabList(::itemsOf, chipCallbacks::openMember)
    val tabDrag = TabDrag({ tabs }, { members }, chips, { painter }, ::detach)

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

    // JBTabs has no selection after a hidden tab is opened, but the window does.
    fun selectedFile(): VirtualFile? = window.selectedFile

    fun chip(groupId: String): GroupChip? = chips[groupId]?.takeIf { it.isShowing }

    fun reorder(order: List<VirtualFile>) {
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
        // JBTabs can bring hidden tabs back in any order.
        val visible = visibleFiles()
        if (visible != view.order.filter(visible.toSet()::contains)) sortVisible(view.order)
        if (selectedInfo != null && tabs.selectedInfo !== selectedInfo) {
            tabs.select(selectedInfo, false)
        }

        members = view.chips.associate { it.groupId to it.members }
        renderChips(view.chips, all, animate)
        tabList.closeIfOutdated()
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

    /** Like [tabAt], but the empty space after the last tab counts as its right half. */
    fun dropTargetAt(screenPoint: Point): Pair<VirtualFile, Boolean>? {
        tabAt(screenPoint)?.let { return it }
        val last = tabs.tabs.lastOrNull { !it.isHidden } ?: return null
        val label = tabs.getTabLabel(last)?.takeIf { it.isShowing } ?: return null
        val p = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, label) }
        val strip = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, tabs.component) }
        if (p.x < label.width || p.y !in 0 until label.height || strip.x >= tabs.component.width) return null
        return fileOf(last)?.let { it to false }
    }

    private fun renderChips(views: List<ChipView>, all: List<TabInfo>, animate: Boolean) {
        tabDrag.removeSpacer()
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
            chip.fillsTab = view.compact
            compactLabels.update(label, chip, view.compact, animate)
            label.revalidate()
        }
    }

    // The badge sits in the tab after the group. The chip shows the count when there is no room for it.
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
            val mouse = ChipMouse(chips.values, chipCallbacks, tabList, tabDrag)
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
    fun showDropMarker(file: VirtualFile, leftEdge: Boolean, color: TabGroupColor) {
        val info = tabs.tabs.firstOrNull { fileOf(it) == file } ?: return clearDropMarker()
        val label = tabs.getTabLabel(info) ?: return clearDropMarker()
        val r = SwingUtilities.convertRectangle(label.parent, label.bounds, tabs.component)
        val width = JBUI.scale(2)
        val x = if (leftEdge) r.x else r.x + r.width - width
        painter?.dropMarker = Rectangle(x, r.y + JBUI.scale(4), width, r.height - JBUI.scale(8)) to color
    }

    fun clearDropMarker() {
        painter?.dropMarker = null
    }

    private fun itemsOf(chip: GroupChip): List<GroupTabList.Item> {
        val files = members[chip.groupId].orEmpty()
        val selected = selectedFile()
        return tabs.tabs.mapNotNull { info ->
            fileOf(info)?.takeIf { it in files }?.let { GroupTabList.Item(it, info, it == selected) }
        }
    }

    private fun detach(component: JComponent) {
        val label = component.parent as? JComponent ?: return
        label.remove(component)
        if (component is GroupChip) compactLabels.release(label)
        label.revalidate()
        label.repaint()
    }

    private fun animateHidden(info: TabInfo, hide: Boolean) {
        val label = tabs.getTabLabel(info) as? JComponent
        if (label == null || !label.isShowing && !info.isHidden) {
            if (info.isHidden != hide) info.isHidden = hide
            return
        }
        val closing = animator.isClosing(label)
        if (hide) {
            if (!info.isHidden && !closing) animator.animate(label, 0) { info.isHidden = true }
        } else if (info.isHidden) {
            info.isHidden = false
            animator.animate(label, animator.naturalWidth(label), from = 0)
        } else if (closing) {
            animator.animate(label, animator.naturalWidth(label))
        }
    }

    override fun dispose() {
        tabList.close()
        animator.finishAll()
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
