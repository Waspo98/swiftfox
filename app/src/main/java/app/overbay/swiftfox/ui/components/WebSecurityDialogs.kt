package app.overbay.swiftfox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.overbay.swiftfox.engine.HttpAuthPrompt
import app.overbay.swiftfox.engine.JsDialogKind
import app.overbay.swiftfox.engine.JsDialogPrompt
import app.overbay.swiftfox.engine.SslErrorPrompt

@Composable
internal fun SslCertificateErrorDialog(
    prompt: SslErrorPrompt?,
    onGoBack: () -> Unit,
    onProceedAnyway: () -> Unit
) {
    if (prompt == null) return
    AlertDialog(
        onDismissRequest = onGoBack,
        title = { Text("Connection is not private") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = prompt.host.ifBlank { prompt.url },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error
                )
                Text(
                    text = prompt.reason,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "Attackers might be trying to intercept your connection, or this may be a local/self-signed service.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onGoBack,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Go back")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onProceedAnyway,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    text = "Proceed anyway",
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    )
}

@Composable
internal fun HttpBasicAuthDialog(
    prompt: HttpAuthPrompt?,
    onCancel: () -> Unit,
    onSubmit: (username: String, password: String) -> Unit
) {
    if (prompt == null) return
    var username by remember(prompt) { mutableStateOf("") }
    var password by remember(prompt) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Sign in") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val realmText = prompt.realm.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                Text(
                    text = "${prompt.host}$realmText requires a username and password.",
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(username, password) },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Sign in")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
internal fun WebJsDialog(
    prompt: JsDialogPrompt?,
    onConfirm: (inputText: String?, suppressFutureDialogs: Boolean) -> Unit,
    onCancel: (suppressFutureDialogs: Boolean) -> Unit
) {
    if (prompt == null) return
    var inputText by remember(prompt) { mutableStateOf(prompt.defaultValue) }
    var suppressMore by remember(prompt) { mutableStateOf(false) }

    val title = when (prompt.kind) {
        JsDialogKind.ALERT -> "${prompt.host.ifBlank { "Page" }} says"
        JsDialogKind.CONFIRM -> "Confirm on ${prompt.host.ifBlank { "page" }}"
        JsDialogKind.PROMPT -> "${prompt.host.ifBlank { "Page" }} asks"
        JsDialogKind.BEFORE_UNLOAD -> "Leave ${prompt.host.ifBlank { "page" }}?"
    }
    val confirmLabel = if (prompt.kind == JsDialogKind.BEFORE_UNLOAD) "Leave" else "OK"

    AlertDialog(
        onDismissRequest = { onCancel(suppressMore) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (prompt.message.isNotBlank()) {
                    Text(
                        text = prompt.message,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (prompt.kind == JsDialogKind.PROMPT) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                ) {
                    Checkbox(
                        checked = suppressMore,
                        onCheckedChange = { suppressMore = it }
                    )
                    Text(
                        text = "Prevent additional dialogs from this page",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val value = if (prompt.kind == JsDialogKind.PROMPT) inputText else null
                    onConfirm(value, suppressMore)
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = if (prompt.kind != JsDialogKind.ALERT) {
            {
                TextButton(
                    onClick = { onCancel(suppressMore) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(if (prompt.kind == JsDialogKind.BEFORE_UNLOAD) "Stay" else "Cancel")
                }
            }
        } else {
            null
        }
    )
}
