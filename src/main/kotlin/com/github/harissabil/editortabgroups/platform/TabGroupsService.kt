package com.github.harissabil.editortabgroups.platform

import com.github.harissabil.editortabgroups.core.SavedGroups
import com.github.harissabil.editortabgroups.core.SavedTabGroup
import com.github.harissabil.editortabgroups.core.StripMatcher
import com.github.harissabil.editortabgroups.core.StripSnapshot
import com.github.harissabil.editortabgroups.core.TabGroup
import com.github.harissabil.editortabgroups.core.TabGroupColor
import com.github.harissabil.editortabgroups.core.TabGroupModel
import com.github.harissabil.editortabgroups.ui.GroupChip
import com.github.harissabil.editortabgroups.ui.GroupEditorPopup
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.util.concurrency.annotations.RequiresEdt
import java.awt.AWTEvent
import java.awt.Point
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent
import javax.swing.Timer

private val LOG = logger<TabGroupsService>()

/**
 * Tab groups of a project, one [TabGroupModel] per editor window. EDT only.
 *
 * Editor windows have no identity across restarts, so [StripMatcher] finds them again by their files.
 * Groups that are still unmatched once the editors are restored become saved groups.
 */
@Service(Service.Level.PROJECT)
@State(name = "EditorTabGroups", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class TabGroupsService(private val project: Project) : PersistentStateComponent<TabGroupsState>, Disposable {
    private inner class Strip(val window: EditorWindow) {
        val model = TabGroupModel(usedElsewhere = ::usedColors)
        val adapter = TabStripAdapter(window, adapterEvents, ChipCallbacks(window))
        var order: List<String> = emptyList()
        var visible: List<String> = emptyList()
        val closed = ArrayList<String>()

        // Ends the wait for a dropped tab that is never opened again here.
        val dropTimer = Timer(DROP_TIMEOUT) {
            adapter.tabDrag.forget()
            queueSync()
        }.apply { isRepeats = false }
    }

    private val strips = LinkedHashMap<EditorWindow, Strip>()
    private val saved = SavedGroups()
    private val pending = ArrayList<StripSnapshot>()
    private var settled = false
    private var syncQueued = false

    // getState can be called off the EDT
    @Volatile
    private var stateSnapshot = TabGroupsState()

    // Changing the tab strip breaks a running tab drag, so syncing waits for the mouse release.
    private var mouseDown = false

    private val settleTimer = Timer(4000) { settle() }.apply { isRepeats = false }

    init {
        val connection = project.messageBus.connect(this)
        connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
                if (!settled) settleTimer.restart()
                queueSync()
            }

            override fun fileClosed(source: FileEditorManager, file: VirtualFile) = queueSync()
            override fun selectionChanged(event: FileEditorManagerEvent) = queueSync()
        })
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val renames = events.mapNotNull(::renameOf)
                if (renames.isNotEmpty()) runOnEdt { renames.forEach { (old, new) -> rekey(old, new) } }
            }
        })
        val mouseListener = AWTEventListener { e ->
            val down = (e as? MouseEvent)?.modifiersEx?.and(BUTTONS_DOWN) ?: 0
            val wasDown = mouseDown
            mouseDown = down != 0
            if (wasDown && !mouseDown) queueSync()
        }
        Toolkit.getDefaultToolkit().addAWTEventListener(
            mouseListener,
            AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK,
        )
        settleTimer.start()
        Disposer.register(this) {
            settleTimer.stop()
            Toolkit.getDefaultToolkit().removeAWTEventListener(mouseListener)
        }
    }

    fun groups(window: EditorWindow): List<TabGroup> = strip(window)?.model?.groups ?: emptyList()

    fun groupOf(window: EditorWindow, file: VirtualFile): TabGroup? = strip(window)?.model?.groupOf(file.url)

    fun savedGroups(): List<SavedTabGroup> = saved.all

    internal fun chip(window: EditorWindow, groupId: String): GroupChip? = strips[window]?.adapter?.chip(groupId)

    /** Returns the new group's id, or null if all [files] are pinned. */
    @RequiresEdt
    fun createGroup(window: EditorWindow, files: List<VirtualFile>): String? {
        val s = strip(window) ?: return null
        val group = s.model.createGroup(files.map { it.url }, pinnedKeys(s)) ?: return null
        sync()
        return group.id
    }

    @RequiresEdt
    fun addToGroup(window: EditorWindow, groupId: String, files: List<VirtualFile>) {
        val s = strip(window) ?: return
        s.model.addToGroup(groupId, files.map { it.url }, pinnedKeys(s))
        sync()
    }

    @RequiresEdt
    fun removeFromGroup(window: EditorWindow, files: List<VirtualFile>) {
        val s = strip(window) ?: return
        applyOrder(s, s.model.removeFromGroup(files.map { it.url }, currentOrder(s)))
        sync()
    }

    @RequiresEdt
    fun toggleCollapsed(window: EditorWindow, groupId: String) = edit(window) { it.toggleCollapsed(groupId) }

    @RequiresEdt
    fun setCollapsed(window: EditorWindow, groupId: String, collapsed: Boolean) =
        edit(window) { it.setCollapsed(groupId, collapsed) }

    @RequiresEdt
    fun rename(window: EditorWindow, groupId: String, label: String) = edit(window) { it.rename(groupId, label) }

    @RequiresEdt
    fun setColor(window: EditorWindow, groupId: String, color: TabGroupColor) =
        edit(window) { it.setColor(groupId, color) }

    @RequiresEdt
    fun ungroup(window: EditorWindow, groupId: String) = edit(window) { it.ungroup(groupId) }

    @RequiresEdt
    fun deleteGroup(window: EditorWindow, groupId: String) {
        val s = strip(window) ?: return
        close(window, s.model.deleteGroup(groupId))
        sync()
    }

    @RequiresEdt
    fun saveAndCloseGroup(window: EditorWindow, groupId: String) {
        val s = strip(window) ?: return
        val copy = s.model.saveAndClose(groupId) ?: return
        saved.add(copy)
        close(window, copy.group.files)
        sync()
    }

    @RequiresEdt
    fun reopenSaved(window: EditorWindow, groupId: String) {
        val s = strip(window) ?: return
        val copy = saved.take(groupId) ?: return
        val files = copy.group.files
            .mapNotNull { VirtualFileManager.getInstance().findFileByUrl(it) }
            .filter { it.isValid }
        if (files.isEmpty()) return
        s.model.restore(copy.copy(group = copy.group.copy(files = files.map { it.url })))
        val manager = FileEditorManagerEx.getInstanceEx(project)
        manager.currentWindow = window
        for (file in files) manager.openFile(file, false)
        manager.openFile(files.first(), true)
        sync()
    }

    @RequiresEdt
    fun forgetSaved(groupId: String) {
        saved.forget(groupId)
        stateSnapshot = buildState()
    }

    private fun strip(window: EditorWindow): Strip? {
        if (window !in strips) sync()
        return strips[window]
    }

    private inline fun edit(window: EditorWindow, change: (TabGroupModel) -> Unit) {
        val s = strip(window) ?: return
        change(s.model)
        sync()
    }

    private fun queueSync() {
        if (syncQueued) return
        syncQueued = true
        ApplicationManager.getApplication().invokeLater({ sync(force = false) }, ModalityState.any(), project.disposed)
    }

    @RequiresEdt
    fun sync() = sync(force = true)

    private fun sync(force: Boolean) {
        syncQueued = false
        if (project.isDisposed || !force && mouseDown) return
        val live = FileEditorManagerEx.getInstanceEx(project).windows.filter { !it.isDisposed }

        for ((window, s) in strips.toList()) {
            if (window !in live) {
                saved.addAll(s.model.closeAll())
                Disposer.dispose(s.adapter)
                strips.remove(window)
            }
        }
        for (window in live) {
            if (window !in strips) {
                val s = Strip(window)
                Disposer.register(this, s.adapter)
                strips[window] = s
            }
        }
        if (pending.isNotEmpty()) matchPending()
        strips.values.forEach(::syncStrip)
        stateSnapshot = buildState()
    }

    private fun syncStrip(s: Strip) {
        if (!s.adapter.isAlive) return
        if (s.closed.isNotEmpty()) {
            // A tab dragged out of the strip and dropped back is closed and reopened, not moved.
            val present = s.adapter.files().map { it.url }.toSet()
            val reopened = s.closed.filter { it in present }.distinct()
            // The IDE opens it again a moment later.
            val awaited = s.adapter.tabDrag.droppedFile?.url?.takeIf { it in s.closed && it !in present }
            saved.addAll(s.model.onFilesClosed(s.closed.filter { it !in present && it != awaited }))
            s.closed.clear()
            if (awaited != null) {
                s.closed.add(awaited)
                if (!s.dropTimer.isRunning) s.dropTimer.start()
            }
            if (reopened.isNotEmpty()) {
                val keys = currentOrder(s)
                val pinned = pinnedKeys(s)
                for (key in reopened) {
                    LOG.debug { "tab reopened by drag: $key" }
                    val target = tabDropped(s, key, keys, pinned)
                    if (target != keys) applyOrder(s, target)
                }
            }
        }
        val files = s.adapter.files()
        val byKey = files.associateBy { it.url }
        val pinned = pinnedKeys(s)
        pinned.forEach { if (s.model.groupOf(it) != null) s.model.onPinned(it) }

        val order = s.model.arrange(currentOrder(s), pinned)
        if (order != files.map { it.url }) {
            LOG.debug { "sync reorders strip: ${files.map { it.url }} -> $order" }
            s.adapter.reorder(order.mapNotNull(byKey::get))
        }

        val selected = s.adapter.selectedFile()?.url
        val chips = s.model.groups.mapNotNull { g ->
            val carrier = s.model.carrier(g.id, order) ?: return@mapNotNull null
            ChipView(
                groupId = g.id,
                label = g.label,
                color = g.color,
                collapsed = g.collapsed,
                carrier = byKey.getValue(carrier),
                members = g.files.mapNotNull(byKey::get).toSet(),
                compact = g.collapsed && carrier != selected,
                overflow = s.model.overflowCount(g.id, order, selected),
            )
        }
        val hidden = s.model.hiddenFiles(order, selected)
        s.adapter.render(StripView(order.mapNotNull(byKey::get), hidden.mapNotNull(byKey::get).toSet(), chips))
        s.order = order
        s.visible = order.filter { it !in hidden }
    }

    private fun tabDropped(s: Strip, file: String, order: List<String>, pinned: Set<String>): List<String> {
        val drop = s.adapter.tabDrag.take(file)
        val target = drop?.target
        if (file in pinned) return order
        if (drop?.left != null) return s.model.dragOut(drop.left, file, order, drop.leftInFront)
        val placed = if (target?.place == null) order
        else s.model.placeInGroup(target.groupId, file, order, first = target.place == DropPlace.FIRST)
        s.model.onTabMoved(file, placed, pinned, oldStrip = s.order, dropGroup = target?.groupId)
        return placed
    }

    private fun currentOrder(s: Strip): List<String> {
        val visible = s.adapter.visibleFiles().map { it.url }
        return TabGroupModel.withHidden(s.order, visible, s.adapter.files().map { it.url } - visible.toSet())
    }

    private fun applyOrder(s: Strip, order: List<String>) {
        s.order = order
        val byKey = s.adapter.files().associateBy { it.url }
        s.adapter.reorder(order.mapNotNull(byKey::get))
    }

    private fun matchPending() {
        val candidates = strips.values.filter { it.model.groups.isEmpty() && it.adapter.files().isNotEmpty() }
        if (candidates.isEmpty()) return
        val live = candidates.mapIndexed { i, s -> i.toString() to s.adapter.files().map { it.url } }
        val matches = StripMatcher.match(pending, live)
        for ((snapshotIndex, liveId) in matches) {
            candidates[liveId.toInt()].model.load(pending[snapshotIndex].groups)
        }
        val rest = pending.filterIndexed { i, _ -> i !in matches.keys }
        pending.clear()
        pending.addAll(rest)
    }

    private fun settle() {
        if (settled || project.isDisposed) return
        sync()
        settled = true
        val now = System.currentTimeMillis()
        for (snapshot in pending) saved.addAll(snapshot.groups.map { SavedTabGroup(it.copy(collapsed = false), now) })
        pending.clear()
        for (s in strips.values) {
            val open = s.adapter.files().map { it.url }.toSet()
            for (g in s.model.groups) {
                if (g.files.none { it in open }) {
                    s.model.ungroup(g.id)
                    saved.add(SavedTabGroup(g, now))
                }
            }
            s.model.retainFiles { it in open }
        }
        saved.retainFiles { VirtualFileManager.getInstance().findFileByUrl(it) != null }
        sync()
    }

    private fun close(window: EditorWindow, keys: List<String>) {
        val manager = FileEditorManagerEx.getInstanceEx(project)
        val byKey = strips[window]?.adapter?.files()?.associateBy { it.url } ?: return
        for (key in keys) byKey[key]?.let { manager.closeFile(it, window) }
    }

    private fun pinnedKeys(s: Strip): Set<String> = s.adapter.pinnedFiles().map { it.url }.toSet()

    private fun usedColors(): Set<TabGroupColor> =
        strips.values.flatMap { s -> s.model.groups.map { it.color } }.toSet()

    private val adapterEvents: TabStripAdapter.Events = object : TabStripAdapter.Events {
        override fun selectionChanged(strip: TabStripAdapter) = queueSync()

        override fun tabRemoved(strip: TabStripAdapter, file: VirtualFile) {
            LOG.debug { "tabRemoved: ${file.url}" }
            strips[strip.window]?.closed?.add(file.url)
            queueSync()
        }

        override fun tabsMoved(strip: TabStripAdapter) {
            val s = strips[strip.window] ?: return
            val pinned = pinnedKeys(s)
            val visibleNow = s.adapter.visibleFiles().map { it.url }
            // Pressing a tab selects it.
            val dragged = s.adapter.selectedFile()?.url
            val move = TabGroupModel.applyVisibleMove(s.order, s.visible, visibleNow, dragged)
            LOG.debug { "tabsMoved: before=${s.visible} after=$visibleNow dragged=$dragged move=$move" }
            // A tab dropped on the group next to it joins without changing places.
            val stayed = s.adapter.tabDrag.droppedFile?.url?.takeIf { it in s.order && it in visibleNow }?.let { s.order to it }
            val (order, moved) = move ?: stayed ?: run {
                sync()
                return
            }
            applyOrder(s, s.model.arrange(tabDropped(s, moved, order, pinned), pinned))
            sync()
        }
    }

    private inner class ChipCallbacks(private val window: EditorWindow) : GroupChip.Callbacks {
        override fun toggle(chip: GroupChip) = toggleCollapsed(window, chip.groupId)

        override fun showMenu(chip: GroupChip) =
            GroupEditorPopup.show(project, window, chip.groupId, chip, createMode = false)

        override fun dragMoved(chip: GroupChip, screenPoint: Point) {
            val s = strips[window] ?: return
            val group = s.model.group(chip.groupId) ?: return
            val order = dropOrder(s, group, screenPoint) ?: return s.adapter.clearDropMarker()
            val visible = s.adapter.visibleFiles().associateBy { it.url }
            val before = order.takeWhile { it !in group.files }.lastOrNull { it in visible }
            val after = order.takeLastWhile { it !in group.files }.firstOrNull { it in visible }
            val hovered = s.adapter.dropTargetAt(screenPoint)?.first?.url
            val leftEdge = after != null && (before == null || hovered == after)
            val file = visible[if (leftEdge) after else before] ?: return s.adapter.clearDropMarker()
            s.adapter.showDropMarker(file, leftEdge, group.color)
        }

        override fun dragFinished(chip: GroupChip, screenPoint: Point?) {
            strips[window]?.adapter?.clearDropMarker()
            if (screenPoint != null) dropGroup(window, chip.groupId, screenPoint)
        }

        override fun openMember(chip: GroupChip, file: VirtualFile) {
            if (project.isDisposed || window.isDisposed) return
            val manager = FileEditorManagerEx.getInstanceEx(project)
            manager.currentWindow = window
            manager.openFile(file, true)
        }
    }

    private fun dropGroup(window: EditorWindow, groupId: String, screenPoint: Point) {
        val s = strips[window] ?: return
        val group = s.model.group(groupId) ?: return
        applyOrder(s, dropOrder(s, group, screenPoint) ?: return)
        sync()
    }

    private fun dropOrder(s: Strip, group: TabGroup, screenPoint: Point): List<String>? {
        val (file, leftHalf) = s.adapter.dropTargetAt(screenPoint) ?: return null
        val key = file.url
        if (key in group.files) return null
        val order = s.order
        val before = if (leftHalf) key else order.drop(order.indexOf(key) + 1).firstOrNull { it !in group.files }
        return s.model.moveGroup(group.id, order, before, pinnedKeys(s))
    }

    private fun renameOf(event: VFileEvent): Pair<String, String>? {
        val protocol = event.fileSystem.protocol
        return when {
            event is VFilePropertyChangeEvent && event.isRename -> event.oldPath to event.newPath
            event is VFileMoveEvent -> event.oldPath to event.newPath
            else -> null
        }?.let { (old, new) ->
            VirtualFileManager.constructUrl(protocol, old) to VirtualFileManager.constructUrl(protocol, new)
        }
    }

    private fun rekey(oldUrl: String, newUrl: String) {
        fun mapped(key: String): String? = when {
            key == oldUrl -> newUrl
            key.startsWith("$oldUrl/") -> newUrl + key.removePrefix(oldUrl)
            else -> null
        }
        for (s in strips.values) {
            for (key in s.model.groups.flatMap { it.files }) mapped(key)?.let { s.model.renameFile(key, it) }
        }
        for (key in saved.all.flatMap { it.group.files }) mapped(key)?.let { saved.renameFile(key, it) }
        queueSync()
    }

    private fun runOnEdt(action: () -> Unit) {
        val app = ApplicationManager.getApplication()
        if (app.isDispatchThread) action() else app.invokeLater(action, ModalityState.any(), project.disposed)
    }

    override fun getState(): TabGroupsState = stateSnapshot

    private fun buildState(): TabGroupsState {
        val state = TabGroupsState()
        for (s in strips.values) {
            if (s.model.groups.isEmpty()) continue
            state.strips.add(StateMapper.toState(StripSnapshot(s.order, s.model.groups)))
        }
        pending.forEach { state.strips.add(StateMapper.toState(it)) }
        saved.all.forEach { state.saved.add(StateMapper.toState(it)) }
        return state
    }

    override fun loadState(state: TabGroupsState) {
        pending.clear()
        pending.addAll(state.strips.map(StateMapper::fromState).filter { it.groups.isNotEmpty() })
        saved.load(state.saved.mapNotNull(StateMapper::fromState))
        stateSnapshot = buildState()
    }

    override fun dispose() {
        strips.clear()
    }

    companion object {
        private const val DROP_TIMEOUT = 1000

        private const val BUTTONS_DOWN =
            MouseEvent.BUTTON1_DOWN_MASK or MouseEvent.BUTTON2_DOWN_MASK or MouseEvent.BUTTON3_DOWN_MASK

        fun getInstance(project: Project): TabGroupsService = project.service()
    }
}
