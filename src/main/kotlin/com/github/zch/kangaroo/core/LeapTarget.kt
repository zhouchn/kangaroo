package com.github.zch.kangaroo.core

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition

data class LeapTarget(
    val editor: Editor,
    val offset: Int,
    val logicalPosition: LogicalPosition,
    val distanceScore: Int
)

