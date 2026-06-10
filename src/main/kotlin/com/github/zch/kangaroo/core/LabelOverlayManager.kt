package com.github.zch.kangaroo.core

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.ui.JBColor
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JComponent

/**
 * 标签渲染的实现方式是**强约束**，改动前务必先读这段：
 *
 * 标签**必须**通过挂在 [Editor.getContentComponent] 上的透明叠加组件 [LabelOverlay]、
 * 用 Graphics2D 在文字「之上」绘制。这是经实测唯一能把标签正确盖在原字符之上、又不挤动代码的方式。
 *
 * **禁止**改回以下两种方式（均已实测不可行，回退即是回归）：
 * - `RangeHighlighter` + `CustomHighlighterRenderer`：平台设计上画在文字「下层」（背景层），
 *   无法遮住原字符，会导致标签与原字符叠印、看不清；且没有任何开关能让它画到文字之上。
 *   参见 https://intellij-support.jetbrains.com/hc/en-us/community/posts/115000549984-Painting-over-the-Editor
 * - inline inlay（`EditorCustomElementRenderer` / `inlayModel.addInlineElement`）：会占位，
 *   把后续代码横向挤开并触发整行重排，破坏阅读时的代码排版。
 *
 * 注意：[applyDim]（背景压暗）反而**应当**留在文字下层，因此它继续用 `RangeHighlighter`，与上面的约束不冲突。
 */
class LabelOverlayManager {

    // 标签改为「在 contentComponent 之上叠加的透明组件」绘制（见类注释的强约束 + LabelOverlay 注释）。
    private val overlays = mutableMapOf<Editor, LabelOverlay>()
    private val dimHighlighters = mutableMapOf<Editor, RangeHighlighter>()

    companion object {
        @JvmStatic
        internal val log = Logger.getInstance(LabelOverlayManager::class.java)

        private fun isDarkScheme(scheme: EditorColorsScheme): Boolean {
            val bg = scheme.defaultBackground
            return (bg.red + bg.green + bg.blue) / 3 < 128
        }

        private fun dimColorForScheme(scheme: EditorColorsScheme): Pair<Color, Color> {
            return if (isDarkScheme(scheme)) {
                Color(160, 160, 160) to Color(140, 140, 140)
            } else {
                Color(100, 100, 100) to Color(90, 90, 90)
            }
        }

        /**
         * 标签文字颜色（无背景块，纯字体颜色）：按主题取高饱和色，与背景拉开对比。
         * - 深色主题：黄绿（leap 同款），当前/下一个更亮，其余略降一档；
         * - 浅色主题：洋红/红，白底上够艳够深才醒目。
         * highlighted 表示「当前/下一个目标」，用更突出的色值区分。
         */
        private fun labelColorForScheme(scheme: EditorColorsScheme, highlighted: Boolean): Color {
            return if (isDarkScheme(scheme)) {
                if (highlighted) Color(0xCC, 0xFF, 0x88) else Color(0x9F, 0xD0, 0x6A)
            } else {
                if (highlighted) Color(0xD7, 0x00, 0x5F) else Color(0xA0, 0x20, 0x4A)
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

            val docLength = editor.document.textLength
            val hi = highlightedIndex.coerceIn(0, (allLabeledTargets.size - 1).coerceAtLeast(0))
            val positioned = ArrayList<PositionedLabel>(allLabeledTargets.size)
            for ((globalIdx, lt) in allLabeledTargets.withIndex()) {
                if (lt.target.editor != editor) continue
                val off = lt.target.offset.coerceIn(0, docLength)
                positioned += PositionedLabel(off, lt.label, globalIdx == hi)
            }
            if (positioned.isEmpty()) {
                dimHighlighters.remove(editor)?.dispose()
                return
            }

            // 叠加组件挂到编辑器内容区，绘制时在文字之上、且随文本一起滚动。
            val contentComponent = editor.contentComponent
            val overlay = LabelOverlay(editor)
            overlay.labels = positioned
            contentComponent.add(overlay)
            overlay.setBounds(0, 0, contentComponent.width, contentComponent.height)
            overlays[editor] = overlay
            overlay.repaint()
        } catch (t: Throwable) {
            log.error("showLabels failed: labeledCount=${allLabeledTargets.size}, direction=$direction", t)
        }
    }

    fun clear(editor: Editor) {
        dimHighlighters.remove(editor)?.dispose()
        overlays.remove(editor)?.let { overlay ->
            val contentComponent = editor.contentComponent
            contentComponent.remove(overlay)
            // 标签只可能画在当前可见视口内，故只重绘可见区域即可擦掉残留像素，
            // 避免按 overlay 的整文档尺寸 bounds 触发整页重绘（大文件下开销显著）。
            val visible = editor.scrollingModel.visibleArea
            contentComponent.repaint(visible.x, visible.y, visible.width, visible.height)
        }
    }

    fun clearAll(editors: Collection<Editor>) {
        editors.forEach { clear(it) }
    }

    /** 单个标签的位置信息：文档偏移、字符、是否为「当前/下一个」高亮项。 */
    private class PositionedLabel(
        val offset: Int,
        val label: Char,
        val highlighted: Boolean
    )

    /**
     * 标签叠加层：作为 editor.contentComponent 的子组件，在文字「之上」用 Graphics2D 绘制纯彩色字母标签。
     *
     * 为什么不用 RangeHighlighter + CustomHighlighterRenderer：后者按平台设计是画在文字「下层」的
     * （所以背景高亮能透出文字），无法遮住原字符，导致标签与原字符叠印、看不清。
     * 为什么不用 inline inlay：inlay 会占位、把后续代码横向挤开并触发整行重排。
     *
     * 作为 contentComponent 的子组件，坐标系与编辑器内容一致（offsetToXY 直接可用），
     * 且会随文本一起滚动，无需手动同步滚动偏移。绘制时先用编辑器正常背景色擦掉原字符格，
     * 再画 Bold 彩色字母，靠 backdrop 压暗正文 + 单个高饱和字母实现 hop/leap 式的极简观感。
     */
    private class LabelOverlay(private val editor: Editor) : JComponent() {

        var labels: List<PositionedLabel> = emptyList()

        init {
            isOpaque = false
            isFocusable = false
        }

        // 不参与鼠标命中，事件穿透到下方编辑器，避免会话期间遮挡点击。
        override fun contains(x: Int, y: Int): Boolean = false

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as? Graphics2D ?: return
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val scheme = editor.colorsScheme
                val font = scheme.getFont(EditorFontType.BOLD)
                val fm = editor.contentComponent.getFontMetrics(font)
                val lineHeight = editor.lineHeight
                val bg = scheme.defaultBackground
                // 光标所在行通常另有 caret-row 高亮底色。擦除若只填 defaultBackground，
                // 会在该行标签周围露出一块与本行其余背景不一致的色差矩形，故需叠加同款 caret-row 色。
                val caretRowColor = if (editor.settings.isCaretRowShown)
                    scheme.getColor(EditorColors.CARET_ROW_COLOR) else null
                val caretVisualLine = editor.caretModel.visualPosition.line
                val clip = g2.clipBounds
                g2.font = font

                for (pl in labels) {
                    val visualPos = editor.offsetToVisualPosition(pl.offset)
                    val point = editor.visualPositionToXY(visualPos)
                    // 裁剪优化：跳过不在当前重绘区域内的标签。
                    if (clip != null && (point.y + lineHeight < clip.y || point.y > clip.y + clip.height)) continue

                    val text = pl.label.toString()
                    val textWidth = fm.stringWidth(text)
                    // 擦除宽度用编辑器自身可视坐标测量该字符格真实宽度（HiDPI 下比 FontMetrics 更准），
                    // 再与 label 字宽取大，保证既盖住原字符也盖住字母本身。
                    val nextColX = editor.visualPositionToXY(
                        VisualPosition(visualPos.line, visualPos.column + 1)
                    ).x
                    val cellWidth = (nextColX - point.x).coerceAtLeast(0)
                    val eraseWidth = maxOf(cellWidth, textWidth)

                    // 用编辑器正常背景色擦掉底层字符——不是高亮色块，肉眼与周围底色一致。
                    g2.color = bg
                    g2.fillRect(point.x, point.y, eraseWidth, lineHeight)
                    // 标签落在光标行时，再叠一层 caret-row 高亮色，与该行其余背景保持一致。
                    if (caretRowColor != null && visualPos.line == caretVisualLine) {
                        g2.color = caretRowColor
                        g2.fillRect(point.x, point.y, eraseWidth, lineHeight)
                    }

                    // 纯彩色 label 字母（无背景块，按主题分色 + Bold）。
                    g2.color = labelColorForScheme(scheme, pl.highlighted)
                    val textY = point.y + (lineHeight + fm.ascent - fm.descent) / 2
                    g2.drawString(text, point.x, textY)
                }
            } catch (t: Throwable) {
                LabelOverlayManager.log.error("LabelOverlay.paint failed", t)
            } finally {
                g2.dispose()
            }
        }
    }
}
