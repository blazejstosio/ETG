package org.etg.migration.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.etg.migration.R
import org.etg.migration.data.backup.NtfyClient
import org.etg.migration.service.NtfyJobService
import org.etg.migration.ui.EtgUiState
import org.etg.migration.ui.EtgViewModel
import org.etg.migration.ui.theme.EtgButton
import org.etg.migration.ui.theme.EtgButtonSize
import org.etg.migration.ui.theme.EtgButtonStyle
import org.etg.migration.ui.theme.EtgInsetPanel
import org.etg.migration.ui.theme.EtgPasswordField
import org.etg.migration.ui.theme.EtgSwitchRow
import org.etg.migration.ui.theme.EtgTextField
import org.etg.migration.ui.theme.EtgTone
import org.etg.migration.ui.theme.LocalGrapheneColors

@Composable
internal fun NtfySection(state: EtgUiState, viewModel: EtgViewModel) {
    val config = state.autoBackup
    SheetSection(stringResource(R.string.ntfy_section)) {
        EtgInsetPanel {
            EtgSwitchRow(
                title = stringResource(R.string.ntfy_enable),
                checked = config.ntfy,
                onCheckedChange = { on ->
                    viewModel.updateAutoBackup {
                        it.copy(ntfy = on, ntfyTopic = if (on && it.ntfyTopic.isBlank()) NtfyClient.newTopic() else it.ntfyTopic)
                    }
                }
            )
            if (config.ntfy) NtfySettings(state, viewModel)
        }
        SheetHint(stringResource(if (config.ntfy) R.string.ntfy_privacy else R.string.ntfy_desc))
    }
}

@Composable
private fun NtfySettings(state: EtgUiState, viewModel: EtgViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(state.autoBackup.ntfyServer) }
    var topic by remember { mutableStateOf(state.autoBackup.ntfyTopic) }
    var sending by remember { mutableStateOf(false) }
    var code by remember(server, topic, state.ntfyHasToken) { mutableStateOf<Int?>(null) }
    val url = NtfyClient.serverUrl(server)
    val valid = url != null && NtfyClient.isTopic(topic)

    SheetHint(stringResource(R.string.ntfy_steps))
    EtgTextField(
        value = server,
        onValueChange = { text ->
            server = text
            viewModel.updateAutoBackup { it.copy(ntfyServer = text.trim()) }
        },
        label = stringResource(R.string.ntfy_server),
        keyboardType = KeyboardType.Uri,
        modifier = Modifier.fillMaxWidth()
    )
    if (url == null) SheetHint(stringResource(R.string.ntfy_bad_server), warning = true)
    EtgTextField(
        value = topic,
        onValueChange = { text ->
            topic = text.trim()
            viewModel.updateAutoBackup { it.copy(ntfyTopic = text.trim()) }
        },
        label = stringResource(R.string.ntfy_topic),
        monospace = true,
        modifier = Modifier.fillMaxWidth()
    )
    if (!NtfyClient.isTopic(topic)) SheetHint(stringResource(R.string.ntfy_bad_topic), warning = true)
    NtfyToken(state.ntfyHasToken) { viewModel.saveNtfyToken(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        EtgButton(
            text = stringResource(R.string.ntfy_copy),
            iconRes = R.drawable.ic_copy,
            onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("ntfy", "$url/$topic"))
            },
            enabled = valid,
            tone = EtgTone.NEUTRAL,
            style = EtgButtonStyle.OUTLINE,
            size = EtgButtonSize.SMALL,
            modifier = Modifier.weight(1f)
        )
        EtgButton(
            text = stringResource(R.string.ntfy_test),
            onClick = {
                sending = true
                scope.launch {
                    code = withContext(Dispatchers.IO) { NtfyJobService.send(context, NtfyJobService.testMessage(context)) }
                    sending = false
                }
            },
            enabled = valid && !sending,
            style = EtgButtonStyle.TONAL,
            size = EtgButtonSize.SMALL,
            modifier = Modifier.weight(1f)
        )
    }
    code?.let { result ->
        val text = when (result) {
            in 200..299 -> stringResource(R.string.ntfy_sent)
            NtfyClient.NO_CONNECTION -> stringResource(R.string.ntfy_no_connection)
            401, 403 -> stringResource(R.string.ntfy_denied)
            else -> stringResource(R.string.ntfy_error, result)
        }
        SheetHint(text, warning = result !in 200..299)
    }
}

@Composable
private fun NtfyToken(hasToken: Boolean, onSave: (String?) -> Unit) {
    var token by remember(hasToken) { mutableStateOf("") }
    if (hasToken) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ntfy_token_saved),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalGrapheneColors.current.verifiedEmerald,
                modifier = Modifier.weight(1f)
            )
            EtgButton(
                text = stringResource(R.string.ntfy_token_remove),
                onClick = { onSave(null) },
                tone = EtgTone.NEUTRAL,
                style = EtgButtonStyle.OUTLINE,
                size = EtgButtonSize.SMALL
            )
        }
    } else {
        EtgPasswordField(
            value = token,
            onValueChange = { token = it.trim() },
            label = stringResource(R.string.ntfy_token),
            modifier = Modifier.fillMaxWidth()
        )
        if (token.isNotEmpty()) {
            EtgButton(
                text = stringResource(R.string.ntfy_token_save),
                onClick = { onSave(token) },
                style = EtgButtonStyle.TONAL,
                size = EtgButtonSize.SMALL
            )
        }
    }
}
