package com.github.zch.kangaroo.actions

import com.github.zch.kangaroo.core.LeapSessionManager
import com.github.zch.kangaroo.core.SearchDirection
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project

class LeapCrossWindowAction : KangarooActionBase() {
    override fun actionPerformed(e: AnActionEvent) {
        val project: Project = e.project ?: return
        val baseEditor = e.getData(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR) as? EditorEx ?: return

        // 收集当前项目中所有“可见”的编辑器（简单过滤 isShowing）
        val allEditors = EditorFactory.getInstance().allEditors
            .filterIsInstance<EditorEx>()
            .filter { it.project == project && it.contentComponent.isShowing }

        LeapSessionManager.instance.startInlineSession(
            project = project,
            editor = baseEditor,
            direction = SearchDirection.BOTH,
            allEditors = allEditors
        )
    }
}

