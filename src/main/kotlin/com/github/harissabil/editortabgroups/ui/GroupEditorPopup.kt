package com.github.harissabil.editortabgroups.ui

import com.github.harissabil.editortabgroups.TabGroupsBundle
import com.github.harissabil.editortabgroups.core.TabGroupColor
import com.github.harissabil.editortabgroups.platform.TabGroupsService
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.GridLayout
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent

/** The group panel. In create mode, Escape ungroups the new group again. */
internal object GroupEditorPopup {
    private val deleteForeground = JBColor(0xC94F4F, 0xE88080)

    fun show(project: Project, window: EditorWindow, groupId: String, anchor: JComponent?, createMode: Boolean) {
        val service = TabGroupsService.getInstance(project)
        val group = service.groups(window).firstOrNull { it.id == groupId } ?: return
        var popup: JBPopup? = null
        var cancelCreation = false
        fun close() = popup?.closeOk(null)

        val panel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(14, 12, 10, 12)
        }

        fun add(c: JComponent) {
            c.alignmentX = JComponent.LEFT_ALIGNMENT
            panel.add(c)
        }

        fun addAction(text: String, foreground: Color? = null, action: () -> Unit) = add(MenuRow(text, foreground) {
            close()
            action()
        })

        if (createMode) {
            add(JBLabel(TabGroupsBundle.message("editor.title.create")).apply {
                font = JBUI.Fonts.label().asBold()
                border = JBUI.Borders.emptyBottom(10)
            })
        }

        val dots = JPanel(GridLayout(1, TabGroupColor.entries.size, 0, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.emptyBottom(12)
        }
        TabGroupColor.entries.forEach { color ->
            dots.add(ColorDot(color, color == group.color) {
                service.setColor(window, groupId, color)
                dots.components.filterIsInstance<ColorDot>().forEach {
                    it.selected = it.color == color
                    it.repaint()
                }
            })
        }
        add(dots)

        val nameField = JBTextField(group.label).apply {
            emptyText.text = TabGroupsBundle.message("editor.name.placeholder")
            document.addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) = service.rename(window, groupId, text.trim())
            })
        }
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(10, 0, 10, 0)
            add(nameField)
        })

        if (createMode) {
            add(JPanel(BorderLayout()).apply {
                isOpaque = false
                border = JBUI.Borders.emptyTop(2)
                val done = JButton(TabGroupsBundle.message("editor.done"))
                done.addActionListener { close() }
                add(done, BorderLayout.EAST)
            })
        } else {
            val paths = group.files.mapNotNull { VirtualFileManager.getInstance().findFileByUrl(it)?.path }
            if (paths.isNotEmpty()) {
                addAction(TabGroupsBundle.message("editor.action.copy.paths", paths.size)) {
                    val text = paths.joinToString("\n") { FileUtil.toSystemDependentName(it) }
                    CopyPasteManager.getInstance().setContents(StringSelection(text))
                }
            }
            addAction(TabGroupsBundle.message("editor.action.save")) { service.saveAndCloseGroup(window, groupId) }
            addAction(TabGroupsBundle.message("editor.action.ungroup")) { service.ungroup(window, groupId) }
            addAction(TabGroupsBundle.message("editor.action.delete"), deleteForeground) {
                service.deleteGroup(window, groupId)
            }
        }

        fun onKey(key: Int, action: () -> Unit) = panel.registerKeyboardAction(
            { action() },
            KeyStroke.getKeyStroke(key, 0),
            JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT,
        )
        onKey(KeyEvent.VK_ENTER) { close() }
        onKey(KeyEvent.VK_ESCAPE) {
            cancelCreation = createMode
            popup?.cancel()
        }

        popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(panel, nameField)
            .setRequestFocus(true)
            .setFocusable(true)
            .setCancelOnClickOutside(true)
            .setCancelKeyEnabled(false)
            .setMovable(false)
            .setResizable(false)
            .setCancelCallback {
                if (cancelCreation) service.ungroup(window, groupId)
                true
            }
            .createPopup()
        if (anchor != null && anchor.isShowing) {
            popup.showUnderneathOf(anchor)
        } else {
            popup.showCenteredInCurrentWindow(project)
        }
    }

    private class MenuRow(text: String, foreground: Color?, private val onClick: () -> Unit) :
        JBLabel(text) {
        private var hovered = false

        init {
            border = JBUI.Borders.empty(6, 7)
            if (foreground != null) this.foreground = foreground
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent) {
                    hovered = true
                    repaint()
                }

                override fun mouseExited(e: MouseEvent) {
                    hovered = false
                    repaint()
                }

                override fun mouseReleased(e: MouseEvent) {
                    if (contains(e.point)) onClick()
                }
            })
        }

        override fun paintComponent(g: Graphics) {
            if (hovered) {
                g.paintSmooth {
                    it.color = UIUtil.getListSelectionBackground(false)
                    it.fillRoundRect(0, 0, width, height, JBUI.scale(6), JBUI.scale(6))
                }
            }
            super.paintComponent(g)
        }
    }

    private class ColorDot(val color: TabGroupColor, var selected: Boolean, private val onPick: () -> Unit) :
        JComponent() {
        init {
            toolTipText = GroupColors.displayName(color)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseReleased(e: MouseEvent) {
                    if (contains(e.point)) onPick()
                }
            })
        }

        override fun getPreferredSize() = Dimension(JBUI.scale(30), JBUI.scale(32))

        override fun paintComponent(g: Graphics) = g.paintSmooth { g2 ->
            g2.color = GroupColors.chip(color)
            val dot = JBUI.scale(16)
            g2.fillOval((width - dot) / 2, (height - dot) / 2, dot, dot)
            if (selected) {
                val ring = dot + JBUI.scale(8)
                g2.stroke = BasicStroke(JBUI.scale(2).toFloat())
                g2.drawOval((width - ring) / 2, (height - ring) / 2, ring, ring)
            }
        }
    }
}
