package com.moonreader.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.PopupProperties
import com.moonreader.app.data.net.TagKind
import kotlinx.coroutines.delay

/**
 * A text field that suggests existing AO3 tags as you type (like the site's own fields).
 * With [multiple], the value is a comma-separated list and suggestions apply to the last entry.
 */
@Composable
fun TagField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    kind: TagKind = TagKind.ANY,
    multiple: Boolean = true,
    supportingText: String? = null,
) {
    val c = appContainer()
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var focused by remember { mutableStateOf(false) }
    var lastPicked by remember { mutableStateOf<String?>(null) }

    // keep in sync when the value is changed from outside (e.g. "Reset")
    LaunchedEffect(value) {
        if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    }

    val term = (if (multiple) value.substringAfterLast(',') else value).trim()
    LaunchedEffect(term, focused) {
        if (!focused || term.length < 2 || term == lastPicked) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(300) // debounce typing
        suggestions = c.ao3.autocomplete(kind, term).take(10)
    }

    Box(modifier) {
        OutlinedTextField(
            value = field,
            onValueChange = {
                field = it
                onValueChange(it.text)
            },
            label = { Text(label) },
            singleLine = true,
            supportingText = supportingText?.let { { Text(it) } },
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        )
        DropdownMenu(
            expanded = focused && suggestions.isNotEmpty(),
            onDismissRequest = { suggestions = emptyList() },
            properties = PopupProperties(focusable = false),
        ) {
            suggestions.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s) },
                    onClick = {
                        val newText = if (multiple) {
                            val before = value.substringBeforeLast(',', "").trim()
                            (if (before.isEmpty()) "" else "$before, ") + s + ", "
                        } else s
                        lastPicked = s
                        field = TextFieldValue(newText, TextRange(newText.length))
                        onValueChange(newText)
                        suggestions = emptyList()
                    },
                )
            }
        }
    }
}
