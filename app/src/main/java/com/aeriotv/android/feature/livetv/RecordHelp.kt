package com.aeriotv.android.feature.livetv

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Phone / tablet guide: a "How to record" row that lists every way to record.
 * Press-and-hold is invisible otherwise. [canRecordLater] is server DVR; without
 * it only a program that is airing now can be recorded, to this device.
 */
@Composable
fun RecordHelpRow(canRecordLater: Boolean, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { open = true }
            .heightIn(min = 36.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.FiberManualRecord,
            contentDescription = null,
            tint = Color(0xFFFF4757),
            modifier = Modifier.size(12.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "How to record",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("How to record") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RecordHelpItem(
                    "A show that is on now",
                    "Press and hold it in the guide, then choose Record from Now. You don't need to open the channel.",
                )
                RecordHelpItem(
                    "A future show",
                    if (canRecordLater) {
                        "Scroll the guide to the show, press and hold it, then choose Record."
                    } else {
                        "This playlist can't schedule ahead. Record the show once it is on."
                    },
                )
                RecordHelpItem(
                    "From the channel list",
                    "Press and hold a channel, then choose Record from Now.",
                )
                RecordHelpItem(
                    "While watching",
                    "Show the player controls and tap Record.",
                )
                RecordHelpItem(
                    "Your recordings",
                    "Find, stop or delete them on the DVR tab.",
                )
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Got it") } },
    )
}

@Composable
private fun RecordHelpItem(title: String, body: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}
