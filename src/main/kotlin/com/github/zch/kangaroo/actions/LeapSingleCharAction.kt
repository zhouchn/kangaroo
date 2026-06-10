package com.github.zch.kangaroo.actions

import com.github.zch.kangaroo.core.LeapSessionManager
import com.github.zch.kangaroo.core.SearchDirection
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project

/**
 * 单字符模式：输入 1 个字符就开始匹配并打标签，第二个按键直接作为标签选择。
 */
class LeapSingleCharAction : KangarooActionBase() {
    override fun actionPerformed(e: AnActionEvent) {
        val project: Project = e.project ?: return
        val editor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR) as? EditorEx ?: return
        LeapSessionManager.instance.startInlineSession(
            project = project,
            editor = editor,
            direction = SearchDirection.BOTH,
            minPatternLength = 1
        )
    }
}

