package com.github.zch.kangaroo.core

import com.github.zch.kangaroo.settings.KangarooSettings
import com.intellij.openapi.diagnostic.Logger

data class LabeledTarget(
    val target: LeapTarget,
    val label: Char
)

class LabelAllocator {

    companion object {
        private val log = Logger.getInstance(LabelAllocator::class.java)
    }

    fun assignLabels(targets: List<LeapTarget>): List<LabeledTarget> {
        if (targets.isEmpty()) return emptyList()
        val state = try {
            KangarooSettings.getInstance().state
        } catch (t: Throwable) {
            log.warn("KangarooSettings unavailable, returning empty labels", t)
            return emptyList()
        }
        val chars = state.labelAlphabetSanitized().toCharArray()
        val maxLabeled = state.maxLabeledCoerced()
        val limit = minOf(maxLabeled, chars.size, targets.size)
        val labeled = ArrayList<LabeledTarget>(limit)
        for (i in 0 until limit) {
            labeled += LabeledTarget(targets[i], chars[i])
        }
        return labeled
    }
}

