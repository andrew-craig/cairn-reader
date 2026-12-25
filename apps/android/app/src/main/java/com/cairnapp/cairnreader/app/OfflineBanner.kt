package com.cairnapp.cairnreader.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cairnapp.cairnreader.R

/**
 * "You're offline", shown above everything while the device has no connection. The warning colour is on the
 * icon only: as text it is unreadable on the light background (2:1).
 */
@Composable
fun OfflineBanner(modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.ic_wifi_off),
            contentDescription = null,
            Modifier.size(16.dp),
            tint = CairnTheme.colors.warning,
        )
        Text(stringResource(R.string.offline), style = MaterialTheme.typography.bodyMedium)
    }
}
