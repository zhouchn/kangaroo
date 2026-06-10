package com.github.zch.kangaroo.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage

@Service(Service.Level.APP)
@State(name = "KangarooSettings", storages = [Storage("kangaroo.xml")])
class KangarooSettings : PersistentStateComponent<KangarooSettings.State> {

    data class State(
        var labelAlphabet: String = "asdfghjkl;qwertyuiopzxcvbnm",
        var maxTargets: Int = 500,
        var maxLabeled: Int = 32,
        var ignoreCase: Boolean = false,
        var enableFuzzy: Boolean = false,
        var showInEditorPopupMenu: Boolean = false
    ) {
        // 过滤非法字符并去重：重复字符会让 assignLabels 给不同目标分配相同标签，导致按键只能跳到第一个、其余无法到达。
        fun labelAlphabetSanitized(): String =
            labelAlphabet.filter { it.isLetterOrDigit() || it == ';' }
                .toCharArray().distinct().joinToString("")
                .ifEmpty { "asdfghjkl;qwertyuiopzxcvbnm" }
        fun maxTargetsCoerced(): Int = maxTargets.coerceIn(50, 500)
        fun maxLabeledCoerced(): Int = maxLabeled.coerceIn(10, 64)
    }

    private var state = State()

    override fun getState(): State = state
    override fun loadState(state: State) {
        this.state = state
    }

    companion object {
        fun getInstance(): KangarooSettings = com.intellij.openapi.application.ApplicationManager.getApplication().getService(KangarooSettings::class.java)
    }
}
