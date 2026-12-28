package com.perkus.imagoedit.ui.common

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import com.perkus.imagoedit.ui.theme.BtnGreen
import com.perkus.imagoedit.ui.theme.BtnRed
import com.perkus.imagoedit.ui.theme.LinkBlue
import com.perkus.imagoedit.ui.theme.Yellow

private val styles = mapOf(
    "[BtnGreen]" to SpanStyle(color = BtnGreen),
    "[BtnRed]" to SpanStyle(color = BtnRed),
    "[Yellow]" to SpanStyle(color = Yellow),
    "[LinkBlue]" to SpanStyle(color = LinkBlue)
)
private val token = Regex("""\[[A-Za-z]+]|\[/]|%(\d+)[$]s|%%""")

@Composable
internal fun coloredStringResource(@StringRes id: Int, vararg args: String): AnnotatedString {
    val template = stringResource(id)
    return remember(template, *args) {
        buildAnnotatedString {
            var start = 0
            var depth = 0
            for (match in token.findAll(template)) {
                append(template, start, match.range.first)
                val value = match.value
                when {
                    value == "%%" -> append('%')
                    value.startsWith('%') -> {
                        val index = match.groupValues[1].toIntOrNull()
                        append(index?.let { args.getOrNull(it - 1) } ?: value)
                    }
                    value == "[/]" -> if (depth > 0) {
                        pop()
                        depth--
                    } else append(value)
                    else -> {
                        val style = styles[value]
                        if (style == null) append(value)
                        pushStyle(style ?: SpanStyle())
                        depth++
                    }
                }
                start = match.range.last + 1
            }
            append(template, start, template.length)
        }
    }
}
