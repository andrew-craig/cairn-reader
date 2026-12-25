package com.cairnapp.cairnreader.features.addlink

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.ReadService

@Composable
fun AddLinkSheet(
    read: ReadService, mode: AddLinkModel.Mode, connectivity: Connectivity, onAdded: () -> Unit, onDismiss: () -> Unit,
) {
    Text(stringResource(R.string.add_link))
}
