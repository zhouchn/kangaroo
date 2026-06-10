package com.github.zch.kangaroo.core

import com.github.zch.kangaroo.KangarooBundle
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.actionSystem.EditorActionManager
import com.intellij.openapi.editor.actionSystem.TypedActionHandler
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.WindowManager
import java.awt.Component
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent

class LeapSessionManager private constructor() {

    private var state: State = State.IDLE
    private var project: Project? = null
    private var baseEditor: Editor? = null
    private var editors: List<Editor> = emptyList()
    private var direction: SearchDirection = SearchDirection.BOTH
    private val pattern = StringBuilder()

    /**
     * 会话代际：每开启一个新会话自增一次。所有 invokeLater 延迟块在调度时捕获当时的代际，
     * 执行时与当前代际比对：若已被新会话顶替（代际不一致）则放弃。
     * 用于消除交错会话竞态——例如上一会话延迟安装的 handler 覆盖新会话、或旧快照标签被画到新会话上。
     * 仅在 EDT 上读写，无需同步。
     */
    private var generation: Int = 0

    private val targetCollector = TargetCollector()
    private val labelAllocator = LabelAllocator()
    private val overlayManager = LabelOverlayManager()

    private var keyEventDispatcher: KeyEventDispatcher? = null
    private var originalTypedHandler: TypedActionHandler? = null
    private var originalEnterHandler: EditorActionHandler? = null
    private var minPatternLength: Int = 2
    /** 选中目标后执行（若为 null 则仅跳转） */
    private var onConfirmAction: ((LabeledTarget) -> Unit)? = null

    private enum class State {
        IDLE,
        AWAIT_PATTERN,
        AWAIT_LABEL
    }

    fun startInlineSession(
        project: Project,
        editor: Editor,
        direction: SearchDirection,
        allEditors: List<Editor>? = null,
        minPatternLength: Int = 2,
        onConfirm: ((LabeledTarget) -> Unit)? = null
    ) {
        cancelCurrentSession()
        log.debug("startInlineSession: direction=$direction, editors=${(allEditors?.size ?: 1)}, minPatternLength=$minPatternLength, hasOnConfirm=${onConfirm != null}")

        this.project = project
        this.baseEditor = editor
        this.editors = allEditors ?: listOf(editor)
        this.direction = direction
        this.minPatternLength = minPatternLength
        this.onConfirmAction = onConfirm
        this.state = State.AWAIT_PATTERN
        this.pattern.setLength(0)
        // 标记本会话代际；下面延迟安装 handler 的 invokeLater 据此判断自己是否已被新会话顶替。
        val myGeneration = ++generation

        // 会话一开始就根据方向变暗对应区域，给出范围提示
        val caretOffset = editor.caretModel.offset
        val editorsSnapshot = if (this.editors.isEmpty()) listOf(editor) else this.editors
        editorsSnapshot.forEach { ed ->
            val offsetForEditor = if (ed == editor) caretOffset else null
            overlayManager.applyDim(ed, direction, offsetForEditor)
        }
        val repeatHint = if (lastPattern.isNotEmpty()) KangarooBundle.message("statusBar.repeatHint", lastPattern) else ""
        setStatusBar(project, KangarooBundle.message("statusBar.awaitPattern", minPatternLength, repeatHint))

        // 使用 AWT 层的 KeyEventDispatcher 提前捕获按键事件：
        // - 目的：在事件进入 IdeaVim / 编辑器之前就拿到字符与 ESC，保证在启用 IdeaVim 时 pattern 输入仍然可靠；
        // - 只在当前 Leap 会话激活且焦点在目标编辑器之一时生效，避免影响其它组件的键盘行为。
        val dispatcher = KeyEventDispatcher { e ->
            if (state == State.IDLE) return@KeyEventDispatcher false
            val curEditor = baseEditor ?: return@KeyEventDispatcher false
            val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return@KeyEventDispatcher false
            val editorsSnapshot = if (editors.isEmpty()) listOf(curEditor) else editors
            val focusInOurEditor = editorsSnapshot.any { ed ->
                var c: Component? = focusOwner
                while (c != null) {
                    if (c == ed.contentComponent) return@any true
                    c = c.parent
                }
                false
            }
            if (!focusInOurEditor) return@KeyEventDispatcher false

            when (e.id) {
                KeyEvent.KEY_TYPED -> {
                    val ch = e.keyChar
                    if (!Character.isISOControl(ch) && ch != KeyEvent.CHAR_UNDEFINED) {
                        handleTypedChar(ch)
                        true
                    } else {
                        false
                    }
                }
                KeyEvent.KEY_PRESSED -> {
                    when (e.keyCode) {
                        KeyEvent.VK_ESCAPE -> {
                            cancelCurrentSession()
                            true
                        }
                        else -> false
                    }
                }
                else -> false
            }
        }
        // 将 dispatcher 注册到全局 KeyboardFocusManager，生命周期由当前会话管理
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher)
        keyEventDispatcher = dispatcher

        // 这里不直接修改 EditorActionManager，而是通过 invokeLater 延迟到：
        // - EDT（事件派发线程）；
        // - 且不在任何 write-action 期间；
        // 这样可以规避 IntelliJ 对动作系统的约束（"Actions cannot be updated when write-action is running or pending"）。
        ApplicationManager.getApplication().invokeLater {
            try {
                // 会话已结束、或已被新会话顶替，则放弃这次安装，避免覆盖新会话缓存的原始 handler。
                if (state == State.IDLE || generation != myGeneration) return@invokeLater
                val actionManager = EditorActionManager.getInstance()
                val typedAction = actionManager.typedAction

                // 用标记类（KangarooTypedHandler / KangarooEnterHandler）识别"自己安装的包装"：
                // - 缓存原始 handler 时，若当前已是我们的包装，则取其内部 delegate，绝不把自己当原始 handler，
                //   从根本上杜绝多层嵌套与"复用首次缓存"带来的 invokeLater 顺序竞态；
                // - 恢复时也据此判断当前 handler 是否仍是我们的，避免覆盖其它插件后装的 handler。
                val currentTyped = typedAction.handler
                originalTypedHandler = (currentTyped as? KangarooTypedHandler)?.original ?: currentTyped
                // 包装作为 AWT dispatcher 之外的兜底（某些输入法场景事件不经 dispatcher），只对 baseEditor 生效。
                typedAction.setupHandler(KangarooTypedHandler(originalTypedHandler))

                // 包装 Enter：在编辑器插入换行前拦截，用于「重复上次 pattern」或在 AWAIT_LABEL 阶段消费 Enter，防止插入多余换行。
                val currentEnter = actionManager.getActionHandler(IdeActions.ACTION_EDITOR_ENTER)
                originalEnterHandler = (currentEnter as? KangarooEnterHandler)?.original ?: currentEnter
                actionManager.setActionHandler(
                    IdeActions.ACTION_EDITOR_ENTER,
                    KangarooEnterHandler(originalEnterHandler)
                )
            } catch (t: Throwable) {
                log.error("LeapSessionManager: failed to install TypedAction/Enter handler", t)
                cancelCurrentSession()
            }
        }
    }

    /** typed-action 包装：会话期间拦截 baseEditor 的字符输入，其余编辑器委托给原始 handler。 */
    private inner class KangarooTypedHandler(
        val original: TypedActionHandler?
    ) : TypedActionHandler {
        override fun execute(editorArg: Editor, charTyped: Char, dataContext: DataContext) {
            val currentEditor = this@LeapSessionManager.baseEditor
            if (currentEditor != null && editorArg == currentEditor && state != State.IDLE) {
                handleTypedChar(charTyped)
            } else {
                original?.execute(editorArg, charTyped, dataContext)
            }
        }
    }

    /** Enter 包装：会话期间在 baseEditor/参与编辑器内拦截回车，其余情况委托给原始 handler。 */
    private inner class KangarooEnterHandler(
        val original: EditorActionHandler?
    ) : EditorActionHandler() {
        override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext) {
            if (state == State.IDLE || baseEditor == null) {
                original?.execute(editor, caret, dataContext)
                return
            }
            if (editor != baseEditor && editor !in editors) {
                original?.execute(editor, caret, dataContext)
                return
            }
            when (state) {
                State.AWAIT_PATTERN -> if (pattern.isEmpty() && lastPattern.isNotEmpty()) {
                    // 与 handleTypedChar 同理：repeat 会同步扫描，需兜底避免异常逃逸导致全局 handler 残留。
                    try {
                        pattern.setLength(0)
                        pattern.append(lastPattern)
                        applyPattern(lastPattern)
                    } catch (t: Throwable) {
                        log.error("Enter-repeat failed, canceling session: lastPattern=\"$lastPattern\"", t)
                        cancelCurrentSession()
                    }
                } else {
                    original?.execute(editor, caret, dataContext)
                }
                State.AWAIT_LABEL -> { /* 消费 Enter，不插入换行 */ }
                else -> original?.execute(editor, caret, dataContext)
            }
        }
    }

    private fun handleTypedChar(ch: Char) {
        // 顶层兜底：handleTypedChar 由全局 KeyEventDispatcher / TypedActionHandler 触发，
        // 其中的同步扫描（applyPattern → collectVisibleTargets）可能在编辑器中途失效等情况下抛异常。
        // 若异常逃逸到 dispatcher，cancelCurrentSession 将不会执行，导致全局按键拦截器与全局
        // typed/Enter handler 永久残留、键盘被劫持。这里统一捕获并强制结束会话以恢复 IDE。
        try {
            handleTypedCharInternal(ch)
        } catch (t: Throwable) {
            log.error("handleTypedChar failed, canceling session to restore global handlers: char='$ch' (${ch.code}), state=$state", t)
            cancelCurrentSession()
        }
    }

    private fun handleTypedCharInternal(ch: Char) {
        val currentEditor = baseEditor ?: return

        // 过滤控制字符
        if (Character.isISOControl(ch) || ch == KeyEvent.CHAR_UNDEFINED) {
            return
        }

        when (state) {
            State.AWAIT_PATTERN -> {
                pattern.append(ch)
                if (pattern.length < minPatternLength) return
                applyPattern(pattern.toString())
            }

            State.AWAIT_LABEL -> {
                val labeled = currentEditor.getUserData(LABELED_TARGETS_KEY) ?: emptyList()
                if (labeled.isEmpty()) {
                    cancelCurrentSession()
                    return
                }
                val chosen = labeled.firstOrNull { it.label.equals(ch, ignoreCase = true) }
                if (chosen != null) confirmAndJump(chosen)
            }

            State.IDLE -> {
                log.warn("handleTypedChar called in IDLE state, char='$ch' (${ch.code}); canceling session")
                cancelCurrentSession()
            }
        }
    }

    private fun applyPattern(patternStr: String) {
        val currentEditor = baseEditor ?: return
        val currentProject = project ?: return
        val editorsSnapshot = if (editors.isEmpty()) listOf(currentEditor) else editors
        // 单次 pattern 应用只对当前快照中的编辑器集合进行扫描：
        // - 避免在扫描过程中编辑器列表动态变化导致 ConcurrentModification；
        // - 同时保证跨窗口模式下多个编辑器的一致视图。
        val targets = editorsSnapshot.flatMap { ed ->
            targetCollector.collectVisibleTargets(ed, patternStr, direction)
        }
        if (targets.isEmpty()) {
            log.info("applyPattern: no match for pattern=\"$patternStr\" (direction=$direction)")
            setStatusBar(currentProject, KangarooBundle.message("statusBar.noMatch", patternStr))
            cancelCurrentSession(clearStatusBar = false)
            return
        }
        log.info("applyPattern: pattern=\"$patternStr\", targets=${targets.size}, editors=${editorsSnapshot.size}")
        lastPattern = patternStr
        if (targets.size == 1) {
            log.debug("applyPattern: single match, jumping without labels")
            val single = labelAllocator.assignLabels(targets).singleOrNull() ?: run {
                cancelCurrentSession()
                return
            }
            confirmAndJump(single)
            return
        }
        // 此处只负责生成标签与目标集合，不直接操作 UI；
        // 具体的 inlay 绘制与状态栏更新放到后面的 invokeLater 中在 EDT 执行。
        val labeled = labelAllocator.assignLabels(targets)
        val caretOffset = currentEditor.caretModel.offset
        val editorsWithTargets = labeled.mapTo(hashSetOf()) { it.target.editor }
        val labeledCopy = labeled
        val projectCopy = currentProject
        val myGeneration = generation
        // showLabels 与状态栏更新需要在 EDT 上执行，
        // 并且要与可能的会话取消（Esc / 关闭编辑器）解耦，所以使用 invokeLater。
        ApplicationManager.getApplication().invokeLater {
            // 若在等待调度期间会话已被取消、编辑器被释放、或已被新会话顶替（代际不一致），
            // 则放弃这次 UI 更新，避免把本会话的旧快照标签画到另一个会话上、并改写其状态。
            if (state == State.IDLE || baseEditor == null || generation != myGeneration) return@invokeLater
            try {
                editorsSnapshot.forEach { ed ->
                    if (ed in editorsWithTargets) {
                        overlayManager.showLabels(ed, labeledCopy, direction, if (ed == currentEditor) caretOffset else null, 0)
                    }
                }
                baseEditor?.putUserData(LABELED_TARGETS_KEY, labeledCopy)
                state = State.AWAIT_LABEL
                val total = targets.size
                val shown = labeledCopy.size
                val rangeHint = if (total > shown) KangarooBundle.message("statusBar.rangeHint.totalAndShown", total, shown) else KangarooBundle.message("statusBar.rangeHint.totalOnly", total)
                setStatusBar(projectCopy, KangarooBundle.message("statusBar.multiTargets", rangeHint))
            } catch (t: Throwable) {
                log.error("applyPattern: showLabels failed, pattern=\"$patternStr\", labeled=${labeledCopy.size}", t)
                cancelCurrentSession()
            }
        }
    }

    private fun confirmAndJump(chosen: LabeledTarget) {
        log.debug("confirmAndJump: offset=${chosen.target.offset}, hasOnConfirm=${onConfirmAction != null}")
        val editorsSnapshot = if (editors.isEmpty()) listOfNotNull(baseEditor) else editors
        overlayManager.clearAll(editorsSnapshot)
        val action = onConfirmAction
        try {
            if (action != null) {
                action(chosen)
            } else {
                val targetEditor = chosen.target.editor
                val pos = chosen.target.logicalPosition
                targetEditor.caretModel.moveToLogicalPosition(pos)
                targetEditor.scrollingModel.scrollToCaret(ScrollType.RELATIVE)
                targetEditor.contentComponent.requestFocusInWindow()
            }
        } catch (t: Throwable) {
            log.error("confirmAndJump failed: offset=${chosen.target.offset}, editor=${chosen.target.editor}", t)
        } finally {
            cancelCurrentSession()
        }
    }

    private fun cancelCurrentSession(clearStatusBar: Boolean = true) {
        if (state != State.IDLE) log.debug("cancelCurrentSession: state=$state, clearStatusBar=$clearStatusBar")
        val currentEditor = baseEditor
        val editorsSnapshot = if (editors.isEmpty()) listOfNotNull(currentEditor) else editors
        if (editorsSnapshot.isNotEmpty()) {
            overlayManager.clearAll(editorsSnapshot)
        }
        currentEditor?.putUserData(LABELED_TARGETS_KEY, null)
        keyEventDispatcher?.let {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(it)
        }
        keyEventDispatcher = null
        val handlerToRestore = originalTypedHandler
        val enterHandlerToRestore = originalEnterHandler
        val hadInstalledHandlers = handlerToRestore != null || enterHandlerToRestore != null
        originalTypedHandler = null
        originalEnterHandler = null
        val projectToClear = project
        if (hadInstalledHandlers) {
            ApplicationManager.getApplication().invokeLater {
                val actionManager = EditorActionManager.getInstance()
                // 仅当当前仍是我们安装的包装时才还原，避免覆盖其它插件在会话期间后装的 handler。
                // 还原目标统一取包装内部的 original（真正的原始 handler），杜绝多层嵌套残留。
                val curTyped = actionManager.typedAction.handler
                if (curTyped is KangarooTypedHandler) {
                    (curTyped.original ?: handlerToRestore)?.let { actionManager.typedAction.setupHandler(it) }
                }
                val curEnter = actionManager.getActionHandler(IdeActions.ACTION_EDITOR_ENTER)
                if (curEnter is KangarooEnterHandler) {
                    (curEnter.original ?: enterHandlerToRestore)?.let {
                        actionManager.setActionHandler(IdeActions.ACTION_EDITOR_ENTER, it)
                    }
                }
            }
        }
        baseEditor = null
        editors = emptyList()
        if (clearStatusBar) setStatusBar(projectToClear, null)
        project = null
        state = State.IDLE
        pattern.setLength(0)
        onConfirmAction = null
    }

    /**
     * 会话进行中编辑器被释放（关闭标签页/拆分窗口等）时调用。
     * 此时若不结束会话，全局 KeyEventDispatcher 与包装的 typed/Enter handler 会永久残留、劫持全 IDE 键盘，
     * 且 baseEditor 持有已释放编辑器。由 [KangarooEditorLifecycleListener] 在 EDT 上转发到此。
     */
    fun onEditorReleased(released: Editor) {
        if (state != State.IDLE && (released == baseEditor || released in editors)) {
            log.debug("editor released during active session, canceling to restore global handlers")
            cancelCurrentSession()
        }
    }

    /**
     * 会话进行中所属项目正在关闭时调用，同样需要结束会话以恢复全局 handler。
     * 由 [KangarooProjectLifecycleListener] 在 EDT 上转发到此。
     */
    fun onProjectClosing(closing: Project) {
        if (state != State.IDLE && closing == project) {
            log.debug("project closing during active session, canceling to restore global handlers")
            cancelCurrentSession()
        }
    }

    private fun setStatusBar(project: Project?, text: String?) {
        if (project == null) return
        ApplicationManager.getApplication().invokeLater {
            val frame = WindowManager.getInstance().getIdeFrame(project) ?: return@invokeLater
            frame.statusBar?.setInfo(text ?: "")
        }
    }

    companion object {
        private val log = Logger.getInstance(LeapSessionManager::class.java)
        val instance: LeapSessionManager = LeapSessionManager()
        var lastPattern: String = ""

        private val LABELED_TARGETS_KEY =
            com.intellij.openapi.util.Key.create<List<LabeledTarget>>("kangaroo.leap.labeledTargets")
    }
}