package com.github.zch.kangaroo

import com.intellij.DynamicBundle
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.PropertyKey

private const val BUNDLE = "messages.KangarooBundle"

internal object KangarooBundle {

    private val instance = DynamicBundle(KangarooBundle::class.java, BUNDLE)

    @Nls
    fun message(
        @PropertyKey(resourceBundle = BUNDLE) key: String,
        vararg params: Any
    ): String = instance.getMessage(key, *params)
}
