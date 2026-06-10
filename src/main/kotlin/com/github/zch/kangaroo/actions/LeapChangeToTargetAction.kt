package com.github.zch.kangaroo.actions

import com.github.zch.kangaroo.core.LeapSessionManager
import com.github.zch.kangaroo.core.SearchDirection
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project

/**
 * Leap 到目标后删除「光标到目标」之间的文本，并将光标移到删除起点（可再按 i 进入插入，模拟 c + motion）。
 */
class LeapChangeToTargetAction : AnAction() {

    companion object {
        private val log = Logger.getInstance(LeapChangeToTargetAction::class.java)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project: Project = e.project ?: return
        val editor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR) as? EditorEx ?: return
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
                    val startOffset = editor.caretModel.offset
                    val endOffset = chosen.target.offset
                    val start = minOf(startOffset, endOffset)
                    val end = maxOf(startOffset, endOffset)
                    runWriteAction { ed.document.deleteString(start, end) }
                    ed.caretModel.moveToOffset(start)
                    ed.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.RELATIVE)
                } catch (t: Throwable) {
                    log.error("Leap Change to target failed: targetOffset=${chosen.target.offset}", t)
                }
            }
        )
    }
}
