package org.etg.migration.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.etg.migration.R
import org.etg.migration.data.PermissionHelper
import org.etg.migration.data.adb.AdbBridge
import org.etg.migration.data.adb.AdbPhase
import org.etg.migration.data.adb.AdbProblem
import org.etg.migration.data.shizuku.ShizukuBridge
import org.etg.migration.ui.EtgUiState
import org.etg.migration.ui.EtgViewModel
import org.etg.migration.ui.theme.EtgButton
import org.etg.migration.ui.theme.EtgButtonSize
import org.etg.migration.ui.theme.EtgButtonStyle
import org.etg.migration.ui.theme.EtgDimens
import org.etg.migration.ui.theme.EtgProgressBar
import org.etg.migration.ui.theme.EtgTone
import org.etg.migration.ui.theme.LocalGrapheneColors

fun AdbProblem.messageRes(): Int = when (this) {
    AdbProblem.WRONG_CODE -> R.string.adb_p_code
    AdbProblem.NOT_FOUND -> R.string.adb_p_not_found
    AdbProblem.PAIR_AGAIN -> R.string.adb_p_pair_again
    AdbProblem.NOT_SYSTEM -> R.string.adb_p_not_system
}

private fun openWirelessDebugging(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") })
    runCatching { context.startActivity(intent) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdbGuideSheet(state: EtgUiState, viewModel: EtgViewModel) {
    val context = LocalContext.current
    val g = LocalGrapheneColors.current
    val adb = state.adb

    var developerFlag by remember { mutableStateOf(AdbBridge.developerOptionsOn(context)) }
    var debuggingFlag by remember { mutableStateOf(AdbBridge.wirelessDebuggingOn(context)) }
    val debuggingPort by remember { AdbBridge.debuggingPorts(context) }.collectAsState(initial = null)
    val debuggingOn = if (adb.ready || debuggingPort != null) true else debuggingFlag
    val developerOn = if (debuggingOn == true) true else developerFlag
    var notificationsOn by remember { mutableStateOf(PermissionHelper.hasNotifications(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            developerFlag = AdbBridge.developerOptionsOn(context)
            debuggingFlag = AdbBridge.wirelessDebuggingOn(context)
            notificationsOn = PermissionHelper.hasNotifications(context)
            delay(1_000)
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsOn = granted
        if (!granted) runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            )
        }
    }

    fun startPairing() {
        viewModel.startAdbPairing()
        openWirelessDebugging(context)
    }

    ModalBottomSheet(
        onDismissRequest = { viewModel.closeAdbGuide() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = g.surface,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = EtgDimens.screenGutter)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.pf_priv_title), style = MaterialTheme.typography.titleLarge, color = g.textPrimary)
                Text(stringResource(R.string.adb_subtitle), style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
            }

            if (adb.ready) {
                CheckRow(
                    iconRes = R.drawable.ic_key,
                    ok = true,
                    title = stringResource(R.string.adb_status_ready),
                    desc = stringResource(R.string.adb_release_hint)
                ) {
                    EtgButton(
                        text = stringResource(R.string.adb_release),
                        onClick = { viewModel.releaseAdb() },
                        tone = EtgTone.NEUTRAL,
                        style = EtgButtonStyle.OUTLINE,
                        size = EtgButtonSize.SMALL
                    )
                }
                EtgButton(
                    text = stringResource(R.string.action_close),
                    onClick = { viewModel.closeAdbGuide() },
                    modifier = Modifier.fillMaxWidth()
                )
                return@Column
            }

            CheckRow(
                iconRes = R.drawable.ic_tune,
                ok = developerOn,
                title = stringResource(R.string.adb_step_dev),
                desc = stringResource(
                    when (developerOn) {
                        true -> R.string.adb_on
                        false -> R.string.adb_step_dev_desc
                        null -> R.string.adb_step_dev_unknown
                    }
                )
            ) {
                if (developerOn != true) EtgButton(
                    text = stringResource(R.string.adb_open_about),
                    onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) } },
                    style = EtgButtonStyle.TONAL,
                    size = EtgButtonSize.SMALL
                )
            }

            CheckRow(
                iconRes = R.drawable.ic_wireless,
                ok = if (debuggingOn == true) true else if (developerOn == false) null else false,
                title = stringResource(R.string.adb_step_wireless),
                desc = stringResource(if (debuggingOn == true) R.string.adb_on else R.string.adb_step_wireless_desc)
            ) {
                if (developerOn != false && debuggingOn != true) EtgButton(
                    text = stringResource(R.string.adb_open_dev),
                    onClick = { openWirelessDebugging(context) },
                    style = EtgButtonStyle.TONAL,
                    size = EtgButtonSize.SMALL
                )
            }

            val needsPairing = !adb.paired || adb.problem == AdbProblem.PAIR_AGAIN
            CheckRow(
                iconRes = R.drawable.ic_key,
                ok = if (!needsPairing) true else if (debuggingOn == true) false else null,
                title = stringResource(R.string.adb_step_pair),
                desc = stringResource(if (needsPairing) R.string.adb_step_pair_desc else R.string.adb_paired)
            ) {
                val status = when (adb.phase) {
                    AdbPhase.SEARCHING -> R.string.adb_searching
                    AdbPhase.WAITING_CODE -> R.string.adb_waiting_code
                    AdbPhase.PAIRING, AdbPhase.CONNECTING -> R.string.adb_connecting
                    else -> null
                }
                if (status != null) {
                    Text(stringResource(status), style = MaterialTheme.typography.bodySmall, color = g.textPrimary)
                    EtgProgressBar(fraction = null)
                }
                adb.problem?.let {
                    Text(stringResource(it.messageRes()), style = MaterialTheme.typography.bodySmall, color = g.warningAmber)
                }
                if (needsPairing && !notificationsOn) {
                    Text(stringResource(R.string.adb_notifications), style = MaterialTheme.typography.bodySmall, color = g.warningAmber)
                    EtgButton(
                        text = stringResource(R.string.pf_files_open),
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                } else if (needsPairing) {
                    EtgButton(
                        text = stringResource(R.string.adb_start_pairing),
                        onClick = { startPairing() },
                        enabled = debuggingOn != false && adb.phase != AdbPhase.PAIRING && adb.phase != AdbPhase.CONNECTING,
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                } else {
                    EtgButton(
                        text = stringResource(R.string.adb_connect),
                        onClick = { viewModel.connectAdb() },
                        enabled = debuggingOn != false && status == null,
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            Text(stringResource(R.string.adb_release_hint), style = MaterialTheme.typography.bodySmall, color = g.textTertiary)
            EtgButton(
                text = stringResource(R.string.adb_use_shizuku),
                onClick = { runCatching { context.startActivity(ShizukuBridge.launchIntent(context)) } },
                tone = EtgTone.NEUTRAL,
                style = EtgButtonStyle.OUTLINE,
                size = EtgButtonSize.SMALL
            )
        }
    }
}
