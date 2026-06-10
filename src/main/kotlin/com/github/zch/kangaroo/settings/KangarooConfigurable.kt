package com.github.zch.kangaroo.settings

import com.github.zch.kangaroo.KangarooBundle
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.text.AbstractDocument
import javax.swing.text.AttributeSet
import javax.swing.text.BadLocationException
import javax.swing.text.DocumentFilter

class KangarooConfigurable : SearchableConfigurable {

    private var labelAlphabetField: JBTextField? = null
    private var maxTargetsField: JBTextField? = null
    private var maxLabeledField: JBTextField? = null
    private var ignoreCaseCheckbox: JBCheckBox? = null
    private var enableFuzzyCheckbox: JBCheckBox? = null
    private var showInEditorPopupMenuCheckbox: JBCheckBox? = null
    private var previewLabel: JBLabel? = null

    override fun getId(): String = "com.github.zch.kangaroo.settings"
    override fun getDisplayName(): String = "Kangaroo (Leap)"

    private fun labelPreview(text: String): String {
        val s = text.filter { it.isLetterOrDigit() || it == ';' }.ifEmpty { KangarooSettings.State().labelAlphabet }
        return KangarooBundle.message("settings.preview") + " " + s.toList().joinToString(" ")
    }

    /** 创建仅允许数字的窄文本框，与 IDEA 设置页数值项风格一致 */
    private fun newNumericField(initialValue: String, columns: Int): JBTextField {
        val field = JBTextField(initialValue, columns)
        (field.document as? AbstractDocument)?.documentFilter = object : DocumentFilter() {
            override fun replace(fb: FilterBypass?, offset: Int, length: Int, text: String?, attrs: AttributeSet?) {
                val s = (text ?: "").filter { it.isDigit() }
                if (s.isEmpty() && length == 0 && (field.text?.length ?: 0) == 0) return
                super.replace(fb, offset, length, s, attrs)
            }
            override fun insertString(fb: FilterBypass?, offset: Int, string: String?, attrs: AttributeSet?) {
                replace(fb, offset, 0, string, attrs)
            }
        }
        return field
    }

    private fun parseMaxTargets(): Int = maxTargetsField?.text?.toIntOrNull()?.coerceIn(50, 500) ?: KangarooSettings.getInstance().state.maxTargetsCoerced()
    private fun parseMaxLabeled(): Int = maxLabeledField?.text?.toIntOrNull()?.coerceIn(10, 64) ?: KangarooSettings.getInstance().state.maxLabeledCoerced()

    override fun createComponent(): JComponent {
        val settings = KangarooSettings.getInstance().state
        labelAlphabetField = JBTextField(settings.labelAlphabet, 40)
        maxTargetsField = newNumericField(settings.maxTargets.coerceIn(50, 500).toString(), 8)
        maxLabeledField = newNumericField(settings.maxLabeled.toString(), 5)
        ignoreCaseCheckbox = JBCheckBox(KangarooBundle.message("settings.ignoreCase"), settings.ignoreCase)
        enableFuzzyCheckbox = JBCheckBox(KangarooBundle.message("settings.enableFuzzy"), settings.enableFuzzy)
        showInEditorPopupMenuCheckbox = JBCheckBox(
            KangarooBundle.message("settings.showInEditorPopupMenu"),
            settings.showInEditorPopupMenu
        )
        previewLabel = JBLabel(labelPreview(settings.labelAlphabet)).apply {
            foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            border = JBUI.Borders.emptyLeft(JBUI.scale(4))
        }
        labelAlphabetField!!.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) { updatePreview() }
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) { updatePreview() }
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) { updatePreview() }
        })
        val defaults = KangarooSettings.State()
        val resetButton = JButton(KangarooBundle.message("settings.resetDefault")).apply {
            addActionListener {
                labelAlphabetField?.text = defaults.labelAlphabet
                maxTargetsField?.text = defaults.maxTargets.coerceIn(50, 500).toString()
                maxLabeledField?.text = defaults.maxLabeled.toString()
                ignoreCaseCheckbox?.isSelected = defaults.ignoreCase
                enableFuzzyCheckbox?.isSelected = defaults.enableFuzzy
                showInEditorPopupMenuCheckbox?.isSelected = defaults.showInEditorPopupMenu
                updatePreview()
            }
        }

        val formGap = JBUI.scale(12)
        val panel = FormBuilder.createFormBuilder()
            .addComponent(
                JBLabel(KangarooBundle.message("settings.keymapHint")).apply {
                    foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
                },
                1
            )
            .addVerticalGap(formGap)
            .addLabeledComponent(JBLabel(KangarooBundle.message("settings.labelAlphabet")), labelAlphabetField!!, 1, false)
            .addLabeledComponent(JBLabel(""), previewLabel!!, 1, false)
            .addVerticalGap(formGap)
            .addLabeledComponent(JBLabel(KangarooBundle.message("settings.maxTargets")), maxTargetsField!!, 1, false)
            .addLabeledComponent(JBLabel(KangarooBundle.message("settings.maxLabeled")), maxLabeledField!!, 1, false)
            .addVerticalGap(formGap)
            .addComponent(ignoreCaseCheckbox!!, 1)
            .addComponent(enableFuzzyCheckbox!!, 1)
            .addComponent(showInEditorPopupMenuCheckbox!!, 1)
            .addVerticalGap(formGap)
            .addComponent(resetButton, 1)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        panel.border = JBUI.Borders.empty(JBUI.scale(10), JBUI.scale(15))
        return JPanel(BorderLayout()).apply { add(panel, BorderLayout.NORTH) }
    }

    private fun updatePreview() {
        previewLabel?.text = labelPreview(labelAlphabetField?.text ?: "")
    }

    override fun isModified(): Boolean {
        val s = KangarooSettings.getInstance().state
        return labelAlphabetField?.text != s.labelAlphabet ||
            parseMaxTargets() != s.maxTargetsCoerced() ||
            parseMaxLabeled() != s.maxLabeledCoerced() ||
            ignoreCaseCheckbox?.isSelected != s.ignoreCase ||
            enableFuzzyCheckbox?.isSelected != s.enableFuzzy ||
            showInEditorPopupMenuCheckbox?.isSelected != s.showInEditorPopupMenu
    }

    override fun apply() {
        val st = KangarooSettings.getInstance().state
        st.labelAlphabet = labelAlphabetField?.text ?: st.labelAlphabet
        st.maxTargets = parseMaxTargets()
        st.maxLabeled = parseMaxLabeled()
        st.ignoreCase = ignoreCaseCheckbox?.isSelected ?: st.ignoreCase
        st.enableFuzzy = enableFuzzyCheckbox?.isSelected ?: st.enableFuzzy
        st.showInEditorPopupMenu = showInEditorPopupMenuCheckbox?.isSelected ?: st.showInEditorPopupMenu
        maxTargetsField?.text = st.maxTargetsCoerced().toString()
        maxLabeledField?.text = st.maxLabeledCoerced().toString()
    }

    override fun reset() {
        val s = KangarooSettings.getInstance().state
        labelAlphabetField?.text = s.labelAlphabet
        maxTargetsField?.text = s.maxTargetsCoerced().toString()
        maxLabeledField?.text = s.maxLabeledCoerced().toString()
        ignoreCaseCheckbox?.isSelected = s.ignoreCase
        enableFuzzyCheckbox?.isSelected = s.enableFuzzy
        showInEditorPopupMenuCheckbox?.isSelected = s.showInEditorPopupMenu
        updatePreview()
    }
}
