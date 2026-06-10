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
        fun labelAlphabetSanitized(): String = labelAlphabet.filter { it.isLetterOrDigit() || it == ';' }.ifEmpty { "asdfghjkl;qwertyuiopzxcvbnm" }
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
