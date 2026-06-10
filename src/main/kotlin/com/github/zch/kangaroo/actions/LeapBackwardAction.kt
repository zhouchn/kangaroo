package com.github.zch.kangaroo.actions

import com.github.zch.kangaroo.core.LeapSessionManager
import com.github.zch.kangaroo.core.SearchDirection
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project

class LeapBackwardAction : KangarooActionBase() {
    override fun actionPerformed(e: AnActionEvent) {
        val project: Project = e.project ?: return
        val editor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR) as? EditorEx ?: return
        LeapSessionManager.instance.startInlineSession(project, editor, SearchDirection.BACKWARD)
    }
}
