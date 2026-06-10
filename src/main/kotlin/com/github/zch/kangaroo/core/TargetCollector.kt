package com.github.zch.kangaroo.core

import com.github.zch.kangaroo.settings.KangarooSettings
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition

enum class SearchDirection {
    BOTH,
    FORWARD,
    BACKWARD
}

class TargetCollector {

    companion object {
        private val log = Logger.getInstance(TargetCollector::class.java)

        private fun isWordChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_'
    }

    fun collectVisibleTargets(
        editor: Editor,
        pattern: String,
        direction: SearchDirection = SearchDirection.BOTH
    ): List<LeapTarget> {
        if (pattern.isEmpty()) return emptyList()
        val document = editor.document
        val caretOffset = editor.caretModel.offset
        val caretPos = editor.caretModel.logicalPosition

        val visibleArea = editor.scrollingModel.visibleArea
        val top = editor.xyToLogicalPosition(visibleArea.location).line
        val bottom = editor.xyToLogicalPosition(
            visibleArea.location.apply { y += visibleArea.height }
        ).line

        val state = try {
            KangarooSettings.getInstance().state
        } catch (t: Throwable) {
            log.warn("KangarooSettings unavailable while reading settings, falling back to defaults", t)
            null
        }
        val ignoreCase = state?.ignoreCase == true
        val enableFuzzy = state?.enableFuzzy == true

        val patternToUse = if (ignoreCase) pattern.lowercase() else pattern
        val first = patternToUse[0]
        val second = if (patternToUse.length > 1) patternToUse[1] else null

        val result = mutableListOf<LeapTarget>()

        val startLine = top.coerceAtLeast(0)
        val endLine = bottom.coerceAtMost(document.lineCount - 1)

        val maxTargets = try {
            KangarooSettings.getInstance().state.maxTargetsCoerced()
        } catch (t: Throwable) {
            log.warn("KangarooSettings unavailable, using maxTargets=500", t)
            500
        }
        val foldingModel = editor.foldingModel
        for (line in startLine..endLine) {
            if (result.size >= maxTargets) break
            val lineStart = document.getLineStartOffset(line)
            // 跳过折叠内部的逻辑行：该行在屏上不可见，不参与匹配
            val collapsedAtLine = foldingModel.getCollapsedRegionAtOffset(lineStart)
            if (collapsedAtLine != null && collapsedAtLine.startOffset < lineStart) continue
            val lineEnd = document.getLineEndOffset(line)
            val rawText = document.charsSequence.subSequence(lineStart, lineEnd)
            val text = if (ignoreCase) rawText.toString().lowercase() else rawText
            var i = 0
            val lastIndex = if (second != null) text.length - 1 else text.length
            while (i < lastIndex) {
                var matched = false
                var fuzzy = false
                if (second != null) {
                    // 优先尝试严格连续匹配
                    if (text[i] == first && text[i + 1] == second) {
                        matched = true
                    } else if (enableFuzzy && text[i] == first) {
                        // 简化版 fuzzy：在同一“单词”内向后查找第二个字符
                        var j = i + 1
                        while (j < text.length && isWordChar(text[j])) {
                            if (text[j] == second) {
                                matched = true
                                fuzzy = true
                                break
                            }
                            j++
                        }
                    }
                } else {
                    // 单字符模式仍然保持原样
                    if (text[i] == first) {
                        matched = true
                    }
                }

                if (matched) {
                    val offset = lineStart + i

                    // 根据方向过滤：只向前/只向后/双向
                    when (direction) {
                        SearchDirection.FORWARD -> if (offset <= caretOffset) {
                            i++
                            continue
                        }
                        SearchDirection.BACKWARD -> if (offset >= caretOffset) {
                            i++
                            continue
                        }
                        SearchDirection.BOTH -> { /* 不过滤 */ }
                    }

                    val lp = LogicalPosition(line, i)
                    var distance = kotlin.math.abs(lp.line - caretPos.line) * 100 + kotlin.math.abs(lp.column - caretPos.column)
                    // fuzzy 命中在排序时略微靠后（加一个常量罚分），保持连续命中优先。
                    if (fuzzy) {
                        distance += 50
                    }
                    result.add(
                        LeapTarget(
                            editor = editor,
                            offset = offset,
                            logicalPosition = lp,
                            distanceScore = distance
                        )
                    )
                }
                i++
            }
        }

        val sorted = result.sortedBy { it.distanceScore }
        if (log.isDebugEnabled) log.debug("collectVisibleTargets: pattern=\"$pattern\", direction=$direction, lineRange=$startLine..$endLine, result=${sorted.size}")
        return sorted
    }
}

