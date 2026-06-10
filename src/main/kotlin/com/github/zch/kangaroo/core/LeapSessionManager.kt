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
                if (state == State.IDLE) return@invokeLater
                val actionManager = EditorActionManager.getInstance()
                val typedAction = actionManager.typedAction
                if (originalTypedHandler == null) {
                    // 仅在首次会话时缓存原始 handler，后续会话复用，避免多层嵌套包装
                    originalTypedHandler = typedAction.handler
                }
                // 在 AWT dispatcher 之外保留 TypedActionHandler 包装：
                // - 作为兜底：当事件没有经过 KeyEventDispatcher（例如某些特殊输入法场景）时仍能拦截；
                // - 只对当前 baseEditor 生效，其它编辑器继续走原始 handler。
                typedAction.setupHandler(object : TypedActionHandler {
                    override fun execute(editorArg: Editor, charTyped: Char, dataContext: DataContext) {
                        val currentEditor = this@LeapSessionManager.baseEditor
                        if (currentEditor != null && editorArg == currentEditor && state != State.IDLE) {
                            handleTypedChar(charTyped)
                        } else {
                            originalTypedHandler?.execute(editorArg, charTyped, dataContext)
                        }
                    }
                })
                // 包装 Enter：在编辑器插入换行前拦截，用于「重复上次 pattern」或在 AWAIT_LABEL 阶段消费 Enter，防止插入多余换行。
            val origEnter = actionManager.getActionHandler(IdeActions.ACTION_EDITOR_ENTER)
            if (originalEnterHandler == null) {
                originalEnterHandler = origEnter
            }
            actionManager.setActionHandler(IdeActions.ACTION_EDITOR_ENTER, object : EditorActionHandler() {
                override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext) {
                    if (state == State.IDLE || baseEditor == null) {
                        originalEnterHandler?.execute(editor, caret, dataContext)
                        return
                    }
                    if (editor != baseEditor && editor !in editors) {
                        originalEnterHandler?.execute(editor, caret, dataContext)
                        return
                    }
                    when (state) {
                        State.AWAIT_PATTERN -> if (pattern.isEmpty() && lastPattern.isNotEmpty()) {
                            pattern.setLength(0)
                            pattern.append(lastPattern)
                            applyPattern(lastPattern)
                        } else {
                            originalEnterHandler?.execute(editor, caret, dataContext)
                        }
                        State.AWAIT_LABEL -> { /* 消费 Enter，不插入换行 */ }
                        else -> originalEnterHandler?.execute(editor, caret, dataContext)
                    }
                }
            })
            } catch (t: Throwable) {
                log.error("LeapSessionManager: failed to install TypedAction/Enter handler", t)
                cancelCurrentSession()
            }
        }
    }

    private fun handleTypedChar(ch: Char) {
        val currentEditor = baseEditor ?: return
        val currentProject = project ?: return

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
        // showLabels 与状态栏更新需要在 EDT 上执行，
        // 并且要与可能的会话取消（Esc / 关闭编辑器）解耦，所以使用 invokeLater。
        ApplicationManager.getApplication().invokeLater {
            // 若在等待调度期间会话已被取消或编辑器被释放，则直接放弃这次 UI 更新，避免在失效会话上绘制 inlay。
            if (state == State.IDLE || baseEditor == null) return@invokeLater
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
        originalTypedHandler = null
        originalEnterHandler = null
        val projectToClear = project
        if (handlerToRestore != null || enterHandlerToRestore != null) {
            ApplicationManager.getApplication().invokeLater {
                val actionManager = EditorActionManager.getInstance()
                handlerToRestore?.let { actionManager.typedAction.setupHandler(it) }
                enterHandlerToRestore?.let { actionManager.setActionHandler(IdeActions.ACTION_EDITOR_ENTER, it) }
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