package com.cairnapp.cairnreader.features.articlelist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import com.cairnapp.cairnreader.R

/**
 * The search field of Reads, Feed and Bookmarks, in the place of the screen's app bar: the list under
 * it shows the results as they come. Material's own search bar opens its results in a window of its
 * own instead, over the tabs and the reader.
 */
@Composable
fun HeaderSearch(
    query: TextFieldState, prompt: String, onClose: () -> Unit, scrollBehavior: TopAppBarScrollBehavior,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    // Not on returning to results, e.g. from the reader: the keyboard would cover them.
    LaunchedEffect(Unit) { if (query.text.isEmpty()) focusRequester.requestFocus() }

    TopAppBar(
        title = {
            // A bare field: Material's has padding that does not fit the bar at large font sizes.
            BasicTextField(
                query,
                Modifier.fillMaxWidth().focusRequester(focusRequester).semantics { contentDescription = prompt },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                    imeAction = ImeAction.Search,
                ),
                onKeyboardAction = { keyboard?.hide() },
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorator = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.text.isEmpty()) {
                            Text(
                                prompt,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                        field()
                    }
                },
            )
        },
        navigationIcon = {
            IconButton(onClose) {
                Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.close_search))
            }
        },
        actions = {
            if (query.text.isNotEmpty()) {
                IconButton(
                    onClick = {
                        query.clearText()
                        focusRequester.requestFocus()
                    },
                ) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
                }
            }
        },
        scrollBehavior = scrollBehavior,
    )
}
