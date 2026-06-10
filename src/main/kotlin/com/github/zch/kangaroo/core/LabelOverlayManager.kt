package com.github.zch.kangaroo.core

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Key
import com.intellij.ui.JBColor
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Rectangle

class LabelOverlayManager {

    private val highlighters = mutableMapOf<Editor, MutableList<RangeHighlighter>>()
    private val dimHighlighters = mutableMapOf<Editor, RangeHighlighter>()
    private val inlays = mutableMapOf<Editor, MutableList<Inlay<*>>>()

    companion object {
        @JvmStatic
        internal val log = Logger.getInstance(LabelOverlayManager::class.java)
        val KEY_HIGHLIGHTED_INDEX = Key.create<Int>("kangaroo.leap.highlightedIndex")

        private fun dimColorForScheme(scheme: EditorColorsScheme): Pair<Color, Color> {
            val bg = scheme.defaultBackground
            val isDark = bg != null && (bg.red + bg.green + bg.blue) / 3 < 128
            return if (isDark) {
                Color(160, 160, 160) to Color(140, 140, 140)
            } else {
                Color(100, 100, 100) to Color(90, 90, 90)
            }
        }

        /** 标签文字颜色：深色主题用亮黄，浅色主题用深橙/金，保证与背景对比度便于辨认 */
        private fun labelColorForScheme(scheme: EditorColorsScheme, highlighted: Boolean): Color {
            val bg = scheme.defaultBackground
            val isDark = bg != null && (bg.red + bg.green + bg.blue) / 3 < 128
            return when {
                highlighted && isDark -> Color(255, 255, 210)
                highlighted && !isDark -> Color(200, 125, 0)
                isDark -> Color(255, 238, 130)
                else -> Color(255, 150, 0)
            }
        }
    }

    fun applyDim(editor: Editor, direction: SearchDirection, caretOffset: Int?) {
        try {
            dimHighlighters.remove(editor)?.dispose()

            val markupModel = editor.markupModel
        val visibleArea = editor.scrollingModel.visibleArea
        val startLine = editor.xyToLogicalPosition(visibleArea.location).line.coerceAtLeast(0)
        val endLine = editor.xyToLogicalPosition(
            java.awt.Point(visibleArea.x, visibleArea.y + visibleArea.height)
        ).line.coerceAtMost(editor.document.lineCount - 1)

        val visibleStartOffset = editor.document.getLineStartOffset(startLine)
        val visibleEndOffset = editor.document.getLineEndOffset(endLine)

        // 根据方向决定需要变暗的范围：
        // - BOTH: 整个可见区域
        // - FORWARD: 从光标之后到可见区域末尾
        // - BACKWARD: 从可见区域开头到光标之前
        val (dimStartOffset, dimEndOffset) = when {
            caretOffset == null -> visibleStartOffset to visibleEndOffset
            direction == SearchDirection.FORWARD ->
                maxOf(caretOffset, visibleStartOffset) to visibleEndOffset
            direction == SearchDirection.BACKWARD ->
                visibleStartOffset to minOf(caretOffset, visibleEndOffset)
            else -> visibleStartOffset to visibleEndOffset
        }

        if (dimStartOffset < dimEndOffset) {
            val dimColor = dimColorForScheme(editor.colorsScheme)
            val dimAttributes = TextAttributes(
                JBColor(dimColor.first, dimColor.second),
                null,
                null,
                null,
                Font.PLAIN
            )

            val dimHighlighter = markupModel.addRangeHighlighter(
                dimStartOffset,
                dimEndOffset,
                HighlighterLayer.SELECTION - 2,
                dimAttributes,
                HighlighterTargetArea.EXACT_RANGE
            )
            dimHighlighters[editor] = dimHighlighter
        }
        } catch (t: Throwable) {
            log.error("applyDim failed: direction=$direction, caretOffset=$caretOffset", t)
        }
    }

    /**
     * @param allLabeledTargets 全局标签列表（跨窗口时同一列表）
     * @param highlightedIndex  用于绘制时高亮显示的第几个标签（通常传 0 表示第一个）
     */
    fun showLabels(
        editor: Editor,
        allLabeledTargets: List<LabeledTarget>,
        direction: SearchDirection,
        caretOffset: Int?,
        highlightedIndex: Int = 0
    ) {
        try {
            clear(editor)
            applyDim(editor, direction, caretOffset)

        editor.putUserData(KEY_HIGHLIGHTED_INDEX, highlightedIndex.coerceIn(0, (allLabeledTargets.size - 1).coerceAtLeast(0)))
        val listInlays = mutableListOf<Inlay<*>>()
        for ((globalIdx, lt) in allLabeledTargets.withIndex()) {
            if (lt.target.editor != editor) continue
            val inlay = editor.inlayModel.addInlineElement(lt.target.offset, true, LabelRenderer(lt.label, globalIdx))
            if (inlay != null) {
                listInlays += inlay
            } else {
                log.warn("showLabels: addInlineElement returned null at offset=${lt.target.offset}, label='${lt.label}'")
            }
        }
        if (listInlays.isEmpty()) {
            dimHighlighters.remove(editor)?.dispose()
            return
        }
        inlays[editor] = listInlays
        } catch (t: Throwable) {
            log.error("showLabels failed: labeledCount=${allLabeledTargets.size}, direction=$direction", t)
        }
    }

    fun clear(editor: Editor) {
        highlighters.remove(editor)?.forEach { it.dispose() }
        inlays.remove(editor)?.forEach { it.dispose() }
        dimHighlighters.remove(editor)?.dispose()
        editor.putUserData(KEY_HIGHLIGHTED_INDEX, null)
    }

    fun clearAll(editors: Collection<Editor>) {
        editors.forEach { clear(it) }
    }

    private class LabelRenderer(
        private val label: Char,
        private val index: Int
    ) : com.intellij.openapi.editor.EditorCustomElementRenderer {
        override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            val editor = inlay.editor
            val font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            val fm = editor.contentComponent.getFontMetrics(font)
            return fm.stringWidth(label.toString())
        }

        override fun paint(inlay: Inlay<*>, g: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
            try {
                val editor = inlay.editor
                val font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
                val fm = editor.contentComponent.getFontMetrics(font)
                val text = label.toString()
                val x = targetRegion.x
                val y = targetRegion.y
                val height = targetRegion.height
                val highlighted = editor.getUserData(KEY_HIGHLIGHTED_INDEX) == index
                g.color = labelColorForScheme(editor.colorsScheme, highlighted)
                val textY = y + (height + fm.ascent - fm.descent) / 2
                g.drawString(text, x, textY)
            } catch (t: Throwable) {
                LabelOverlayManager.log.error("LabelRenderer.paint failed: label='$label', index=$index", t)
            }
        }
    }
}

