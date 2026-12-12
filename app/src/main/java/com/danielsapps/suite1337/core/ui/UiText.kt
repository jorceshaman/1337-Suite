package com.danielsapps.suite1337.core.ui

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * Localization-safe UI text abstraction.
 *
 * Prefer [StringResource] and [PluralResource] for all static, templated, and quantity-based UI
 * copy. Reserve [DynamicString] strictly for user-provided filenames, paths, and dynamic schemas.
 */
@Immutable
sealed interface UiText {

    @Immutable
    class StringResource(
        @param:StringRes @get:StringRes val id: Int,
        vararg val args: Any
    ) : UiText {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is StringResource) return false
            return id == other.id && args.contentDeepEquals(other.args)
        }

        override fun hashCode(): Int = 31 * id + args.contentDeepHashCode()

        override fun toString(): String = "StringResource(id=$id, args=${args.contentDeepToString()})"
    }

    @Immutable
    class PluralResource(
        @param:PluralsRes @get:PluralsRes val id: Int,
        val count: Int,
        vararg val args: Any
    ) : UiText {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PluralResource) return false
            return id == other.id && count == other.count && args.contentDeepEquals(other.args)
        }

        override fun hashCode(): Int {
            var result = id
            result = 31 * result + count
            result = 31 * result + args.contentDeepHashCode()
            return result
        }

        override fun toString(): String =
            "PluralResource(id=$id, count=$count, args=${args.contentDeepToString()})"
    }

    /** Strictly for user filenames, storage paths, or dynamic server/model schemas. */
    @Immutable
    data class DynamicString(val value: String) : UiText

    @Composable
    fun asString(): String = when (this) {
        is DynamicString -> value
        is StringResource -> {
            if (args.isEmpty()) {
                stringResource(id)
            } else {
                val resolved = Array<Any>(args.size) { index ->
                    val arg = args[index]
                    if (arg is UiText) arg.asString() else arg
                }
                stringResource(id, *resolved)
            }
        }
        is PluralResource -> {
            if (args.isEmpty()) {
                pluralStringResource(id, count, count)
            } else {
                val resolved = Array<Any>(args.size) { index ->
                    val arg = args[index]
                    if (arg is UiText) arg.asString() else arg
                }
                pluralStringResource(id, count, *resolved)
            }
        }
    }

    fun asString(context: Context): String = when (this) {
        is DynamicString -> value
        is StringResource -> {
            if (args.isEmpty()) {
                context.resources.getString(id)
            } else {
                val resolved = Array<Any>(args.size) { index ->
                    val arg = args[index]
                    if (arg is UiText) arg.asString(context) else arg
                }
                context.resources.getString(id, *resolved)
            }
        }
        is PluralResource -> {
            if (args.isEmpty()) {
                context.resources.getQuantityString(id, count, count)
            } else {
                val resolved = Array<Any>(args.size) { index ->
                    val arg = args[index]
                    if (arg is UiText) arg.asString(context) else arg
                }
                context.resources.getQuantityString(id, count, *resolved)
            }
        }
    }
}
