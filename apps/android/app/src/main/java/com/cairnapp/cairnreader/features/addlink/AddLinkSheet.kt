package com.cairnapp.cairnreader.features.addlink

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.DiscoveredFeed
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.ReadService
import kotlinx.coroutines.launch

/**
 * The add-link sheet: a URL to save to Reads or a feed to subscribe to. Show it while the presenting
 * screen wants it, until [onDismiss]; [onAdded] runs when something was added, before the sheet goes, so
 * the presenting list can refresh. Online only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddLinkSheet(
    read: ReadService, mode: AddLinkModel.Mode, connectivity: Connectivity, onAdded: () -> Unit, onDismiss: () -> Unit,
) {
    // A store of its own: the model ends with the sheet, not with the screen under it.
    val model = viewModel(rememberViewModelStoreOwner()) { AddLinkModel(read, mode) }
    val isOnline by connectivity.isOnline.collectAsStateWithLifecycle()
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val context = LocalContext.current

    val success = model.successMessage
    LaunchedEffect(success) {
        if (success == null) return@LaunchedEffect
        onAdded()
        // A toast, not a snackbar: the presenting screens' snackbars are under the sheet.
        Toast.makeText(context, success, Toast.LENGTH_LONG).show()
        sheetState.hide()
        onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = { if (model.canDismiss) onDismiss() },
        sheetState = sheetState,
        sheetGesturesEnabled = model.canDismiss,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = model.canDismiss, shouldDismissOnClickOutside = model.canDismiss,
        ),
    ) { AddLinkForm(model, isOnline) }

    model.feedChoices?.let { feeds ->
        FeedChoices(feeds, onPick = { model.url = it.url }, onDismiss = { model.feedChoices = null })
    }
}

@Composable
private fun AddLinkForm(model: AddLinkModel, isOnline: Boolean) {
    val enabled = isOnline && !model.isAdding
    val isFeedMode = model.mode == AddLinkModel.Mode.FEED
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(if (isFeedMode) R.string.add_feed_title else R.string.add_link),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        URLField(model, isOnline, enabled)
        if (model.isFeed) Destination(model.list, onChange = { model.list = it }, enabled)
        if (model.showsAdd) {
            Button(
                onClick = { model.viewModelScope.launch { model.addURL() } },
                Modifier.fillMaxWidth(),
                enabled = isOnline && model.canAdd,
            ) { Text(model.addTitle) }
        }
        if (model.showsFindFeed) {
            OutlinedButton(
                onClick = { model.viewModelScope.launch { model.findFeed() } },
                Modifier.fillMaxWidth(),
                enabled = isOnline && model.canFindFeed,
            ) {
                Text(stringResource(R.string.find_feed))
                if (model.isDiscovering) {
                    CircularProgressIndicator(Modifier.padding(start = 8.dp).size(16.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun URLField(model: AddLinkModel, isOnline: Boolean, enabled: Boolean) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val isFeedMode = model.mode == AddLinkModel.Mode.FEED
    val note = when {
        !isOnline -> stringResource(R.string.add_link_offline)
        else -> model.error ?: model.summary
    }
    OutlinedTextField(
        model.url,
        { model.url = it },
        Modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(if (isFeedMode) R.string.add_feed_label else R.string.add_link_label)) },
        trailingIcon = {
            TextButton(
                onClick = {
                    model.viewModelScope.launch {
                        val clip = clipboard.getClipEntry()?.clipData ?: return@launch
                        if (clip.itemCount > 0) model.url = clip.getItemAt(0).coerceToText(context).toString()
                    }
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.paste)) }
        },
        supportingText = note?.let { { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
        isError = isOnline && model.error != null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { model.viewModelScope.launch { model.submit() } }),
    )
}

/** Where a detected feed's new items go. */
@Composable
private fun Destination(list: ContentList, onChange: (ContentList) -> Unit, enabled: Boolean) {
    Text(stringResource(R.string.destination_question), style = MaterialTheme.typography.titleSmall)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        ContentList.entries.forEachIndexed { index, choice ->
            SegmentedButton(
                selected = choice == list,
                onClick = { onChange(choice) },
                SegmentedButtonDefaults.itemShape(index, ContentList.entries.size),
                enabled = enabled,
            ) { Text(stringResource(if (choice == ContentList.FEED) R.string.feed else R.string.reads)) }
        }
    }
    Text(
        stringResource(R.string.destination_note),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun FeedChoices(feeds: List<DiscoveredFeed>, onPick: (DiscoveredFeed) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(R.string.multiple_feeds)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.select_feed), Modifier.padding(bottom = 8.dp))
                for (feed in feeds) {
                    Text(
                        feed.title.ifEmpty { feed.url },
                        Modifier.fillMaxWidth()
                            .clickable(role = Role.Button) {
                                onDismiss()
                                onPick(feed)
                            }
                            .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        },
    )
}
