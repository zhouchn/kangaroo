package com.github.zch.kangaroo.core

import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManagerListener

/**
 * 编辑器释放监听：会话进行中关闭编辑器（标签页/拆分）时，转发给会话管理器强制结束会话，
 * 避免全局 KeyEventDispatcher 与包装的 typed/Enter handler 残留、劫持全 IDE 键盘。
 * 经 plugin.xml 的 <applicationListeners> 以 EditorFactoryListener 主题注册，生命周期随应用。
 */
class KangarooEditorLifecycleListener : EditorFactoryListener {
    override fun editorReleased(event: EditorFactoryEvent) {
        LeapSessionManager.instance.onEditorReleased(event.editor)
    }
}

/**
 * 项目关闭监听：会话进行中所属项目关闭时，同样转发给会话管理器结束会话以恢复全局 handler。
 * 经 plugin.xml 的 <applicationListeners> 以 ProjectManagerListener 主题注册。
 */
class KangarooProjectLifecycleListener : ProjectManagerListener {
    override fun projectClosing(project: Project) {
        LeapSessionManager.instance.onProjectClosing(project)
    }
}
