package app.platelog.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp

/**
 * A text value such as a food or brand name. It wraps instead of scrolling sideways, so every character can be
 * reached by tapping, and the keyboard's Done key closes it (no line breaks).
 */
@Composable
internal fun TextBox(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value, { onChange(it.replace("\n", "")) }, modifier, maxLines = 4, shape = RoundedCornerShape(16.dp),
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
    )
}

/** Digits and a decimal point only, without leading zeros ("05" is 5, "0.5" stays). */
internal fun cleanNumber(v: String) = v.filter { it.isDigit() || it == '.' }.replace(Regex("^0+(?=\\d)"), "")

/** A search field with the keyboard's Search key and a button to clear it. */
@Composable
internal fun SearchBox(label: String, value: String, modifier: Modifier, onSearch: () -> Unit = {}, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value, onChange, modifier, singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text(label) },
        trailingIcon = if (value.isEmpty()) null else {
            { TextButton({ onChange("") }, Modifier.semantics { contentDescription = "Clear search" }) { Text("✕") } }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); onSearch() }),
    )
}
