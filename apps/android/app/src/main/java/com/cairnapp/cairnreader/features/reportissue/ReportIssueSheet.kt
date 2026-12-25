package com.cairnapp.cairnreader.features.reportissue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.services.ReadService
import kotlinx.coroutines.launch

/**
 * The sheet for reporting a badly extracted article: the reasons, an optional comment, Cancel and
 * Send. Each presentation has a new model, prefilled from the earlier report.
 *
 * [onSent] runs after the report was accepted and the sheet has gone; [onDismiss] whenever it has gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportIssueSheet(read: ReadService, contentID: String, onSent: () -> Unit, onDismiss: () -> Unit) {
    val model = viewModel(rememberViewModelStoreOwner()) {
        // Loaded here, not by the sheet: a rotation would load again over what the user has entered.
        ReportIssueModel(read, contentID).apply { viewModelScope.launch { load() } }
    }
    val state = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()

    LaunchedEffect(model.isSent) {
        if (model.isSent) {
            state.hide()
            onDismiss()
            onSent()
        }
    }

    ModalBottomSheet(
        onDismiss,
        sheetState = state,
        // It stays while sending: the answer would have nowhere to show.
        sheetGesturesEnabled = !model.isSending,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !model.isSending, shouldDismissOnClickOutside = !model.isSending,
        ),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.report_issue),
                Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            for ((category, label) in ReportIssueModel.REASONS) {
                val isSelected = category in model.selected
                val isEnabled = !model.isLoading && !model.isSending
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(isSelected, isEnabled, Role.Checkbox) { model.toggle(category) }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(isSelected, onCheckedChange = null, enabled = isEnabled)
                    Text(label)
                }
            }
            OutlinedTextField(
                model.comment,
                onValueChange = { model.comment = it },
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                enabled = !model.isSending,
                label = { Text(stringResource(R.string.report_details)) },
                supportingText = {
                    Text(
                        "${model.comment.length}/${ReportIssueModel.COMMENT_LIMIT}",
                        Modifier.fillMaxWidth(),
                        textAlign = TextAlign.End,
                    )
                },
                minLines = 4,
            )
            model.error?.let {
                Text(
                    it,
                    Modifier.padding(horizontal = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                Modifier.align(Alignment.End).padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { scope.launch { state.hide() }.invokeOnCompletion { onDismiss() } },
                    enabled = !model.isSending,
                ) {
                    Text(stringResource(R.string.report_cancel))
                }
                if (model.isSending || model.isLoading) {
                    CircularProgressIndicator(Modifier.size(32.dp))
                } else {
                    Button(onClick = { model.viewModelScope.launch { model.send() } }, enabled = model.canSend) {
                        Text(stringResource(R.string.report_send))
                    }
                }
            }
        }
    }
}
