package com.github.harissabil.editortabgroups.ui

import com.github.harissabil.editortabgroups.TabGroupsBundle
import com.github.harissabil.editortabgroups.core.TabGroup
import com.github.harissabil.editortabgroups.platform.TabGroupsService
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

internal data class TabContext(val project: Project, val window: EditorWindow, val file: VirtualFile?) {
    val service: TabGroupsService get() = TabGroupsService.getInstance(project)
    val group: TabGroup? get() = file?.let { service.groupOf(window, it) }
    val isPinned: Boolean get() = file != null && window.isFilePinned(file)

    companion object {
        /** The clicked tab, or the selected one when the action is run from elsewhere. */
        fun of(e: AnActionEvent): TabContext? {
            val project = e.project ?: return null
            val window = e.getData(EditorWindow.DATA_KEY)
                ?: FileEditorManagerEx.getInstanceEx(project).currentWindow
                ?: return null
            val file = e.getData(CommonDataKeys.VIRTUAL_FILE)?.takeIf { it in window.fileList } ?: window.selectedFile
            return TabContext(project, window, file)
        }
    }
}

internal fun groupName(group: TabGroup): String = group.label.ifEmpty { TabGroupsBundle.message("group.name.default") }

private fun showEditor(ctx: TabContext, groupId: String, createMode: Boolean) =
    GroupEditorPopup.show(ctx.project, ctx.window, groupId, ctx.service.chip(ctx.window, groupId), createMode)

private fun createGroup(ctx: TabContext, file: VirtualFile) {
    val id = ctx.service.createGroup(ctx.window, listOf(file)) ?: return
    ApplicationManager.getApplication()
        .invokeLater({ showEditor(ctx, id, createMode = true) }, ModalityState.nonModal(), ctx.project.disposed)
}

class AddTabToNewGroupAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val ctx = TabContext.of(e)
        e.presentation.isEnabledAndVisible =
            ctx?.file != null && !ctx.isPinned && ctx.service.groups(ctx.window).isEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val ctx = TabContext.of(e) ?: return
        createGroup(ctx, ctx.file ?: return)
    }
}

class AddTabToGroupMenu : ActionGroup(), DumbAware {
    init {
        isPopup = true
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val ctx = TabContext.of(e)
        e.presentation.isEnabledAndVisible =
            ctx?.file != null && !ctx.isPinned && ctx.service.groups(ctx.window).isNotEmpty()
    }

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        val ctx = e?.let(TabContext::of) ?: return emptyArray()
        val file = ctx.file ?: return emptyArray()
        val others = ctx.service.groups(ctx.window) - setOfNotNull(ctx.group)
        val newGroup = DumbAwareAction.create(TabGroupsBundle.message("action.new.group")) { createGroup(ctx, file) }
        val joins = others.map { group ->
            object : DumbAwareAction(groupName(group), null, GroupColors.icon(group.color)) {
                override fun actionPerformed(e: AnActionEvent) =
                    ctx.service.addToGroup(ctx.window, group.id, listOf(file))
            }
        }
        if (joins.isEmpty()) return arrayOf(newGroup)
        return arrayOf(newGroup, Separator.getInstance(), *joins.toTypedArray())
    }
}

/** An action on the group of the current tab. */
abstract class CurrentGroupAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = TabContext.of(e)?.group != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val ctx = TabContext.of(e) ?: return
        perform(ctx, ctx.group ?: return)
    }

    internal abstract fun perform(ctx: TabContext, group: TabGroup)
}

class RemoveTabFromGroupAction : CurrentGroupAction() {
    override fun perform(ctx: TabContext, group: TabGroup) =
        ctx.service.removeFromGroup(ctx.window, listOfNotNull(ctx.file))
}

class ToggleTabGroupAction : CurrentGroupAction() {
    override fun perform(ctx: TabContext, group: TabGroup) = ctx.service.toggleCollapsed(ctx.window, group.id)
}

class ManageTabGroupAction : CurrentGroupAction() {
    override fun perform(ctx: TabContext, group: TabGroup) = showEditor(ctx, group.id, createMode = false)
}

class ReopenSavedGroupMenu : ActionGroup(), DumbAware {
    init {
        isPopup = true
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val ctx = TabContext.of(e)
        e.presentation.isEnabledAndVisible = ctx != null && ctx.service.savedGroups().isNotEmpty()
    }

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        val ctx = e?.let(TabContext::of) ?: return emptyArray()
        val saved = ctx.service.savedGroups()
        val reopen = saved.map { s ->
            object : DumbAwareAction(
                TabGroupsBundle.message("action.saved.group", groupName(s.group), s.group.files.size),
                null,
                GroupColors.icon(s.group.color),
            ) {
                override fun actionPerformed(e: AnActionEvent) = ctx.service.reopenSaved(ctx.window, s.group.id)
            }
        }
        val forget = object : ActionGroup(TabGroupsBundle.message("action.forget.saved"), true),
            DumbAware {
            override fun getChildren(e: AnActionEvent?): Array<AnAction> = saved.map { s ->
                object : DumbAwareAction(groupName(s.group), null, GroupColors.icon(s.group.color)) {
                    override fun actionPerformed(e: AnActionEvent) = ctx.service.forgetSaved(s.group.id)
                }
            }.toTypedArray()
        }
        return arrayOf(*reopen.toTypedArray(), Separator.getInstance(), forget)
    }
}
