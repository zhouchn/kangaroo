package com.github.zch.kangaroo.actions

import com.github.zch.kangaroo.settings.KangarooSettings
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys

/**
 * 统一处理动作在不同位置的可见性：
 * - 在编辑器右键菜单(EditorPopup)中，受设置项 showInEditorPopupMenu 控制；
 * - 其他位置（如 Tools 菜单、Keymap）始终可见。
 */
abstract class KangarooActionBase : AnAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val hasEditor = e.getData(CommonDataKeys.EDITOR) != null
        e.presentation.isEnabled = hasEditor

        val showInPopup = runCatching { KangarooSettings.getInstance().state.showInEditorPopupMenu }
            .getOrDefault(false)
        e.presentation.isVisible = if (e.place == ActionPlaces.EDITOR_POPUP) showInPopup else true
    }
}
