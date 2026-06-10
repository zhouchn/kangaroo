package com.github.zch.kangaroo.actions

import com.github.zch.kangaroo.core.LeapSessionManager
import com.github.zch.kangaroo.core.SearchDirection
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project

/**
 * Leap 到目标后把选区扩展到目标位置（可与 IdeaVim Visual 模式映射，先选起点再触发本动作选终点）。
 */
class LeapExtendSelectionAction : AnAction() {

    companion object {
        private val log = Logger.getInstance(LeapExtendSelectionAction::class.java)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project: Project = e.project ?: return
        val editor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR) as? EditorEx ?: return
        val selectionStart = editor.selectionModel.selectionStart
        LeapSessionManager.instance.startInlineSession(
            project = project,
            editor = editor,
            direction = SearchDirection.BOTH,
            allEditors = null,
            minPatternLength = 2,
            onConfirm = { chosen ->
                val ed = chosen.target.editor
                if (ed != editor) return@startInlineSession
                try {
                    val start = minOf(selectionStart, chosen.target.offset)
                    val end = maxOf(selectionStart, chosen.target.offset)
                    ed.selectionModel.setSelection(start, end)
                    ed.caretModel.moveToOffset(chosen.target.offset)
                    ed.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.RELATIVE)
                } catch (t: Throwable) {
                    log.error("Leap Extend selection failed: selectionStart=$selectionStart, targetOffset=${chosen.target.offset}", t)
                }
            }
        )
    }
}
