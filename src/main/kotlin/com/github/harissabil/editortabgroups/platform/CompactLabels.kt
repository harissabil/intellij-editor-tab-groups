package com.github.harissabil.editortabgroups.platform

import com.github.harissabil.editortabgroups.ui.GroupChip
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.util.Collections
import java.util.IdentityHashMap
import javax.swing.JComponent

// Default of the registry key ide.editor.tabs.fadeout.width.
private const val FADEOUT_WIDTH = 10

/** Shrinks the tab that carries a collapsed group's chip until only the chip shows. */
internal class CompactLabels(private val animator: WidthAnimator) {
    private enum class Change { HIDDEN, SQUEEZED }

    private val changes = IdentityHashMap<Component, Change>()
    private val compactLabels: MutableSet<JComponent> = Collections.newSetFromMap(IdentityHashMap())

    fun update(label: JComponent, chip: GroupChip, compact: Boolean, animate: Boolean) {
        val parts = Parts(label, chip)
        if (compact == label in compactLabels) {
            if (compact && !animator.isRunning(label)) parts.hide()
            return
        }
        if (compact) compactLabels.add(label) else compactLabels.remove(label)
        if (!animate) {
            animator.cancel(label)
            return parts.show(!compact)
        }

        val from = animator.currentWidth(label)
        parts.show()
        val full = animator.naturalWidth(label)
        val besideTitle = full - parts.titleWidth
        parts.hide(from)
        val target = if (compact) animator.naturalWidth(label) else full
        val resize = { width: Int ->
            val titleFits = width - besideTitle >= JBUI.scale(FADEOUT_WIDTH)
            if (titleFits) parts.show() else parts.hide(width)
        }
        animator.animate(label, target, from, resize) { parts.show(!compact) }
    }

    /** Restores [label] after its chip was removed. */
    fun release(label: JComponent) {
        compactLabels.remove(label)
        animator.cancelResize(label)
        label.components.forEach(::restore)
    }

    private fun restore(component: Component) {
        when (changes.remove(component)) {
            Change.HIDDEN -> component.isVisible = true
            Change.SQUEEZED -> component.preferredSize = null
            null -> Unit
        }
    }

    /** Everything in a tab label except the chip. */
    private inner class Parts(private val label: JComponent, chip: GroupChip) {
        private val layout = label.layout as BorderLayout
        private val title: Component? = layout.getLayoutComponent(BorderLayout.CENTER)
        private val east: Component? = layout.getLayoutComponent(BorderLayout.EAST).takeIf { it !== chip }
        private val west: Component? = layout.getLayoutComponent(BorderLayout.WEST).takeIf { it !== chip }

        val titleWidth: Int get() = title?.preferredSize?.width ?: 0

        fun show(show: Boolean = true) {
            if (show) listOfNotNull(title, east, west).forEach(::restore) else hide()
        }

        fun hide(width: Int = 0) {
            // The title is squeezed, not hidden. TabLabel.paintFadeout would draw over the chip otherwise.
            if (title != null && title !in changes) {
                title.preferredSize = Dimension(0, title.preferredSize.height)
                changes[title] = Change.SQUEEZED
            }
            for (side in listOfNotNull(east, west)) {
                if (side in changes || !side.isVisible) continue
                side.isVisible = false
                changes[side] = Change.HIDDEN
            }
            // The hover background ends at the close button, even at a hidden one.
            val labelWidth = if (width > 0) width else animator.naturalWidth(label)
            east?.setLocation(labelWidth - label.insets.right - east.width, east.y)
        }
    }
}
