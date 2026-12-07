package app.overbay.swiftfox.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.overbay.swiftfox.features.sync.SyncSelection

@Composable
internal fun SyncSetupDialog(
    initialSelection: SyncSelection,
    isQrPairing: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (SyncSelection) -> Unit
) {
    var bookmarks by rememberSaveable { mutableStateOf(initialSelection.bookmarks) }
    var history by rememberSaveable { mutableStateOf(initialSelection.history) }
    var tabs by rememberSaveable { mutableStateOf(initialSelection.tabs) }
    var zenSpaces by rememberSaveable { mutableStateOf(initialSelection.zenSpaces) }
    var swiftfox by rememberSaveable { mutableStateOf(initialSelection.swiftfox) }

    val selection = SyncSelection(
        bookmarks = bookmarks,
        history = history,
        tabs = tabs,
        zenSpaces = zenSpaces,
        swiftfox = swiftfox
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "Choose what to sync")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (isQrPairing) {
                        "Pick what to sync before pairing with your QR code. You can change these anytime in Sync settings."
                    } else {
                        "Pick what to sync before signing in to your Mozilla Account. You can change these anytime in Sync settings."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                SyncSwitchRow(
                    title = "Bookmarks",
                    subtitle = "Two-way folder & bookmark sync with Firefox / Zen",
                    checked = bookmarks,
                    onCheckedChange = { bookmarks = it }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                SyncSwitchRow(
                    title = "History",
                    subtitle = "Merge visited sites across devices (Private tabs excluded)",
                    checked = history,
                    onCheckedChange = { history = it }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                SyncSwitchRow(
                    title = "Open tabs",
                    subtitle = "Share your Swiftfox tabs and browse Desktop tabs",
                    checked = tabs,
                    onCheckedChange = { tabs = it }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                SyncSwitchRow(
                    title = "Zen Spaces & Essentials",
                    subtitle = "Sync encrypted Zen Spaces, Essentials, and pinned tabs",
                    checked = zenSpaces,
                    onCheckedChange = { zenSpaces = it }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                SyncSwitchRow(
                    title = "Swiftfox client sync",
                    subtitle = "Sync settings, pinned tabs, rules, scripts, filter lists & local Spaces with other Swiftfox clients",
                    checked = swiftfox,
                    onCheckedChange = { swiftfox = it }
                )

                if (!selection.anyEnabled) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    ) {
                        Text(
                            text = "Nothing selected — your account will connect without syncing data until you turn an item on.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selection) },
                shape = RoundedCornerShape(20.dp)
            ) {
                Text(text = if (isQrPairing) "Scan QR" else "Continue")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "Cancel")
            }
        }
    )
}
