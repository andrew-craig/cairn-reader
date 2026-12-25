package com.cairnapp.cairnreader.features.reportissue

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.services.ReadService

@Composable
fun ReportIssueSheet(read: ReadService, contentID: String, onSent: () -> Unit, onDismiss: () -> Unit) {
    Text(stringResource(R.string.report_issue))
}
