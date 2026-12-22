package com.github.harissabil.editortabgroups.platform

import com.github.harissabil.editortabgroups.core.TabGroupColor
import com.github.harissabil.editortabgroups.platform.TabStripAdapter.Companion.fileOf
import com.github.harissabil.editortabgroups.ui.GroupChip
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Point
import java.awt.Rectangle
import javax.swing.Box
import javax.swing.JComponent
import javax.swing.SwingUtilities

internal enum class DropPlace { FIRST, LAST }

/** Where a dragged tab joins a group. Without a [place], it keeps the position the IDE gave it. */
internal data class GroupDrop(
    val groupId: String,
    val place: DropPlace?,
    /** In tab strip coordinates, like [line]. */
    val area: Rectangle,
    val line: Int?,
    val color: TabGroupColor,
)

/** [target] is the group that takes the tab in, [left] the tab's own group if it was dragged out of it. */
internal class TabDrop(
    val file: VirtualFile,
    val target: GroupDrop?,
    val left: String? = null,
    val leftInFront: Boolean = false,
)

/** The dragged tab's group as it was when the drag began, because the tabs shift during the drag. */
private class OwnGroup(
    val groupId: String,
    val rows: List<Rectangle>,
    /** Right edge of the group's label if the dragged tab carries it. */
    val labelEnd: Int?,
    val first: Boolean,
    val last: Boolean,
    val color: TabGroupColor,
)

/** Watches the mouse while the IDE drags a tab, to tell which group the tab is dropped on. */
internal class TabDrag(
    private val strip: () -> JBTabs,
    private val members: () -> Map<String, Set<VirtualFile>>,
    private val chips: Map<String, GroupChip>,
    private val painter: () -> GroupDecorationPainter?,
    private val detach: (JComponent) -> Unit,
) {
    private val tabs: JBTabs get() = strip()

    private var file: VirtualFile? = null
    private var own: OwnGroup? = null
    private var start = Point()
    private var dragging = false
    private var drop: TabDrop? = null

    /** Takes the place of the group label in the tab that is dragged. */
    private var spacer: JComponent? = null

    fun pressed(screenPoint: Point) {
        drop = null
        file = tabAt(screenPoint)
        own = file?.let(::ownGroup)
        start = screenPoint
        dragging = false
    }

    fun moved(screenPoint: Point) {
        val dragged = file ?: return
        if (!dragging && start.distance(screenPoint) > JBUI.scale(6)) {
            dragging = true
            own?.let { leaveBehind(dragged, it) }
        }
        // The IDE shifts the tabs after this event.
        if (dragging) SwingUtilities.invokeLater {
            if (file == dragged) painter()?.drop = dropAt(screenPoint, dragged, own).target
        }
    }

    /** Returns true if a tab was dragged. */
    fun released(screenPoint: Point): Boolean {
        val dragged = file ?: return false
        if (dragging) drop = dropAt(screenPoint, dragged, own)
        painter()?.drop = null
        file = null
        return dragging
    }

    /** The last drop of the tab [file], once. */
    fun take(file: String): TabDrop? = drop?.takeIf { it.file.url == file }?.also { drop = null }

    val droppedFile: VirtualFile? get() = drop?.file

    fun forget() {
        drop = null
    }

    private fun ownGroup(file: VirtualFile): OwnGroup? {
        val (groupId, files) = members().entries.firstOrNull { file in it.value } ?: return null
        val chip = chips[groupId]?.takeIf { !it.collapsed } ?: return null
        val infos = tabs.tabs.filter { !it.isHidden && fileOf(it) in files }
        val bounds = infos.mapNotNull(::boundsOf)
        if (bounds.size < 2) return null
        val carried = infos.firstOrNull { fileOf(it) == file }?.let(tabs::getTabLabel) === chip.parent
        val pill = SwingUtilities.convertRectangle(chip, chip.pillBounds(), tabs.component)
        return OwnGroup(
            groupId,
            rowsOf(bounds),
            labelEnd = if (carried) pill.x + pill.width else null,
            first = fileOf(infos.first()) == file,
            last = fileOf(infos.last()) == file,
            color = chip.color,
        )
    }

    /** Leaves the group's label and line with its other tabs while [dragged] moves, until the next sync. */
    private fun leaveBehind(dragged: VirtualFile, own: OwnGroup) {
        val draggedLabel = tabs.tabs.firstOrNull { fileOf(it) == dragged }?.let(tabs::getTabLabel) ?: return
        val chip = chips[own.groupId] ?: return
        painter()?.let { p ->
            p.decorations = p.decorations.map { d ->
                if (d.chip === chip) d.copy(memberLabels = d.memberLabels.filter { it !== draggedLabel }) else d
            }
        }
        if (chip.parent !== draggedLabel) return
        val next = tabs.tabs
            .firstOrNull { !it.isHidden && fileOf(it) != dragged && fileOf(it) in members()[own.groupId].orEmpty() }
            ?.let(tabs::getTabLabel) as? JComponent ?: return
        val layout = next.layout as? BorderLayout ?: return
        if (layout.getLayoutComponent(BorderLayout.WEST) != null) return
        val width = chip.width
        detach(chip)
        next.add(chip, BorderLayout.WEST)
        next.revalidate()
        // The IDE keeps the distance between the pointer and the left edge of the tab, so the tab must not shrink.
        spacer = Box.createHorizontalStrut(width) as JComponent
        (draggedLabel as JComponent).add(spacer, BorderLayout.WEST)
        draggedLabel.revalidate()
        tabs.component.revalidate()
        tabs.component.repaint()
    }

    private fun dropAt(screenPoint: Point, dragged: VirtualFile, own: OwnGroup?): TabDrop {
        val target = groupAt(screenPoint, dragged)
        if (own == null || target != null && target.groupId != own.groupId) return TabDrop(dragged, target)
        val p = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, tabs.component) }
        val row = own.rows.firstOrNull { p in it }
        val pastLabel = own.labelEnd != null && row === own.rows.first() && p.x <= own.labelEnd
        if (target != null && !pastLabel) return TabDrop(dragged, target)

        val infos = tabs.tabs.filter { !it.isHidden && fileOf(it) != dragged }
        val others = infos.filter { fileOf(it) in members()[own.groupId].orEmpty() }.mapNotNull(::boundsOf)
        val inFront = pastLabel ||
            others.firstOrNull()?.let { p.y < it.y || p.y < it.y + it.height && p.x < it.x } ?: true
        val overOtherTab = infos.any { boundsOf(it)?.contains(p) == true }
        // Dragged off the strip, the tab leaves a gap that shows where it lands.
        val gap = tabs.tabs.none { fileOf(it) == dragged && !it.isHidden }
        val crossed = if (inFront) !own.first else gap && !own.last
        val beyondEnd = !inFront && !own.last &&
            others.lastOrNull()?.let { p.y >= it.y && p.x > it.x + it.width } == true
        if (row == null || pastLabel || overOtherTab || crossed || beyondEnd) {
            return TabDrop(dragged, null, own.groupId, inFront)
        }
        val area = others.filter { it.y == row.y }.fold(row, Rectangle::union)
        return TabDrop(dragged, GroupDrop(own.groupId, null, area, null, own.color))
    }

    /** The expanded group whose label and tabs, without [dragged], lie under [screenPoint]. */
    private fun groupAt(screenPoint: Point, dragged: VirtualFile): GroupDrop? {
        val component = tabs.component
        if (!component.isShowing) return null
        val p = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, component) }
        for ((groupId, files) in members()) {
            val chip = chips[groupId]?.takeIf { !it.collapsed } ?: continue
            val infos = tabs.tabs.filter { !it.isHidden && fileOf(it) in files && fileOf(it) != dragged }
            val bounds = infos.mapNotNull(::boundsOf)
            val area = rowsOf(bounds).firstOrNull { p in it } ?: continue
            val pill = chip.takeIf { it.isShowing && infos.any { info -> tabs.getTabLabel(info) === it.parent } }
                ?.let { SwingUtilities.convertRectangle(it, it.pillBounds(), component) }
                ?.takeIf { it.y in area.y..area.y + area.height }
            val last = bounds.last()
            val place = when {
                pill != null && p.x <= pill.x + pill.width -> DropPlace.FIRST
                p in last && p.x >= last.centerX -> DropPlace.LAST
                else -> null
            }
            val line = when (place) {
                DropPlace.FIRST -> pill!!.x + pill.width + JBUI.scale(2)
                DropPlace.LAST -> last.x + last.width - JBUI.scale(2)
                null -> null
            }
            return GroupDrop(groupId, place, area, line, chip.color)
        }
        return null
    }

    fun removeSpacer() {
        spacer?.let(detach)
        spacer = null
    }

    private fun boundsOf(info: TabInfo): Rectangle? = tabs.getTabLabel(info)?.takeIf { it.isShowing && it.width > 0 }
        ?.let { SwingUtilities.convertRectangle(it.parent, it.bounds, tabs.component) }

    private fun rowsOf(bounds: List<Rectangle>): List<Rectangle> =
        bounds.groupBy { it.y }.values.map { it.reduce(Rectangle::union) }

    private fun tabAt(screenPoint: Point): VirtualFile? = tabs.tabs.firstOrNull { info ->
        val label = tabs.getTabLabel(info)
        !info.isHidden && label != null && label.isShowing &&
            Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, label) }.let(label::contains)
    }?.let(::fileOf)
}
