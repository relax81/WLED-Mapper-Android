package com.wledmapper.app.text

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Text for the user that is only turned into a string when it is displayed. ViewModel and data layer
 * can therefore create messages without a context, and the text always uses the current language.
 */
sealed interface UiText {
    fun resolve(context: Context): String

    /** String resource; arguments may be [UiText] themselves. */
    data class Resource(@StringRes val id: Int, val args: List<Any>) : UiText {
        override fun resolve(context: Context): String {
            if (args.isEmpty()) return context.getString(id)
            val resolved = args.map { if (it is UiText) it.resolve(context) else it }
            return context.getString(id, *resolved.toTypedArray())
        }
    }

    /** Text that is not translated, e.g. a message from the network library. */
    data class Raw(val value: String) : UiText {
        override fun resolve(context: Context): String = value
    }
}

fun uiText(@StringRes id: Int, vararg args: Any): UiText = UiText.Resource(id, args.toList())

@Composable
fun UiText.asString(): String = resolve(LocalContext.current)

/** Implemented by exceptions that carry a translatable message. */
interface HasUiText {
    val uiText: UiText
}

/** Translatable message if available, otherwise the exception's own message or [fallback]. */
fun Throwable.toUiText(fallback: UiText = UiText.Raw(javaClass.simpleName)): UiText =
    (this as? HasUiText)?.uiText ?: message?.let { UiText.Raw(it) } ?: fallback
