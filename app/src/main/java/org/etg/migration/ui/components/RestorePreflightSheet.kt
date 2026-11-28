package org.etg.migration.ui.components

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import org.etg.migration.R
import org.etg.migration.data.PermissionHelper
import org.etg.migration.data.shizuku.RootBridge
import org.etg.migration.data.shizuku.ShizukuBridge
import org.etg.migration.model.ExportCategory
import org.etg.migration.service.OperationCenter
import org.etg.migration.ui.EtgUiState
import org.etg.migration.ui.EtgViewModel
import org.etg.migration.ui.screens.uiMeta
import org.etg.migration.ui.theme.EtgButton
import org.etg.migration.ui.theme.EtgButtonSize
import org.etg.migration.ui.theme.EtgButtonStyle
import org.etg.migration.ui.theme.EtgDimens
import org.etg.migration.ui.theme.EtgTone
import org.etg.migration.ui.theme.LocalGrapheneColors

private fun runtimeForRestore(category: ExportCategory): List<String> = when (category) {
    ExportCategory.CONTACTS -> listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
    ExportCategory.CALENDAR -> listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    ExportCategory.CALL_LOG -> listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)
    ExportCategory.PHOTOS_VIDEOS, ExportCategory.AUDIO_RINGTONES, ExportCategory.DOCUMENTS_DOWNLOADS ->
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE) else emptyList()
    else -> emptyList()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestorePreflightSheet(
    state: EtgUiState,
    viewModel: EtgViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val g = LocalGrapheneColors.current
    val finish = state.restoreFinishMode
    val run = OperationCenter.run.value
    val result = state.importResult

    val categories: List<ExportCategory> = if (finish) {
        buildSet {
            run?.categories?.filter { it.pending > 0 || it.failed > 0 }?.forEach { add(it.category) }
            run?.issues?.mapNotNull { it.category }?.forEach { add(it) }
            if (!result?.wifiNetworksToSave.isNullOrEmpty()) add(ExportCategory.WIFI_NETWORKS)
            if (!result?.extractedApkEntries.isNullOrEmpty()) add(ExportCategory.APPS_AND_APKS)
        }.toList()
    } else {
        ExportCategory.entries.filter { it in state.importSelectedCategories }
    }

    var tick by remember { mutableIntStateOf(0) }
    var askedPerms by remember { mutableStateOf(emptySet<String>()) }
    var autoStarted by remember { mutableStateOf(false) }

    val missingByCat = remember(tick, categories, state.isDefaultSmsApp) {
        categories.associateWith { cat -> runtimeForRestore(cat).filter { !PermissionHelper.hasPermission(context, it) } }
            .filterValues { it.isNotEmpty() }
    }
    val runtimeMissing = missingByCat.values.flatten().distinct()
    val notificationsMissing = remember(tick) { !PermissionHelper.hasNotifications(context) }
    val blockedPerms = runtimeMissing.filter {
        it in askedPerms && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
    }
    val needsSms = ExportCategory.MESSAGES_SMS_MMS in categories && !state.isDefaultSmsApp
    val needsSettings = ExportCategory.SYSTEM_SETTINGS in categories
    val needsPriv = needsSettings || ExportCategory.WIFI_NETWORKS in categories || ExportCategory.APPS_AND_APKS in categories
    val shizukuOk = state.shizukuStatus == ShizukuBridge.Status.READY
    val rootOk = state.rootStatus == RootBridge.Status.GRANTED
    val privOk = shizukuOk || rootOk
    val needsInstallPermission = ExportCategory.APPS_AND_APKS in categories && !privOk && !state.canInstallApks
    val allFilesCats = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !state.hasAllFilesAccess) {
        categories.filter { it == ExportCategory.CHAT_BACKUPS || it == ExportCategory.VAULT_KEYS_2FA }
    } else emptyList()

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        askedPerms = askedPerms + r.keys
        tick++
        viewModel.refreshSystemCapabilities()
        if (needsPriv && !privOk) viewModel.requestPrivilegedIfAllowed()
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        tick++
        viewModel.refreshSystemCapabilities()
    }

    fun requestRuntime() {
        val perms = (runtimeMissing + if (notificationsMissing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else emptyList()).distinct()
        if (perms.isNotEmpty()) permLauncher.launch(perms.toTypedArray())
        else if (needsPriv && !privOk) viewModel.requestPrivilegedIfAllowed()
    }

    fun openSettings(action: String, withPackage: Boolean = true) {
        runCatching {
            val intent = Intent(action)
            if (withPackage) intent.data = "package:${context.packageName}".toUri()
            settingsLauncher.launch(intent)
        }
    }

    fun requestSmsRole() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = context.getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
                    settingsLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_SMS))
                }
            } else {
                settingsLauncher.launch(
                    Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                        .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
                )
            }
        }
    }

    LaunchedEffect(Unit) {
        if (autoStarted) return@LaunchedEffect
        autoStarted = true
        requestRuntime()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = g.surface,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 8.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(g.borderStrong)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .nestedScroll(KeepFlingInList)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = EtgDimens.screenGutter)
                .padding(bottom = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(start = 4.dp)) {
                Text(
                    stringResource(if (finish) R.string.rp_title_finish else R.string.rp_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = g.textPrimary
                )
                Text(
                    if (finish) {
                        stringResource(
                            R.string.rp_finish_summary,
                            result?.wifiNetworksToSave?.size ?: 0,
                            result?.extractedApkEntries?.size ?: 0,
                            run?.issues?.count { it.settingId.isNotBlank() } ?: 0
                        )
                    } else stringResource(R.string.rp_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = g.textSecondary
                )
            }

            SectionLabel(stringResource(R.string.pf_section_access))

            if (needsPriv) {
                PrivilegedRow(
                    state = state,
                    viewModel = viewModel,
                    privOk = privOk,
                    rootOk = rootOk,
                    shizukuOk = shizukuOk,
                    context = context,
                    descRes = R.string.rp_priv_desc
                )
            }

            if (missingByCat.isNotEmpty() || !finish) {
                CheckRow(
                    iconRes = R.drawable.ic_shield,
                    ok = runtimeMissing.isEmpty(),
                    title = stringResource(R.string.pf_perm_title),
                    desc = if (runtimeMissing.isEmpty()) {
                        stringResource(R.string.pf_perm_ok)
                    } else {
                        stringResource(R.string.pf_perm_missing, missingByCat.keys.map { stringResource(it.uiMeta().titleRes) }.joinToString(", "))
                    }
                ) {
                    if (runtimeMissing.isNotEmpty()) {
                        if (blockedPerms.isNotEmpty()) {
                            Text(stringResource(R.string.pf_perm_blocked_hint), style = MaterialTheme.typography.bodySmall, color = g.warningAmber)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            EtgButton(
                                text = stringResource(R.string.pf_perm_grant),
                                onClick = { requestRuntime() },
                                style = EtgButtonStyle.TONAL,
                                size = EtgButtonSize.SMALL,
                                modifier = Modifier.weight(1f)
                            )
                            if (blockedPerms.isNotEmpty()) {
                                EtgButton(
                                    text = stringResource(R.string.pf_open_app_settings),
                                    onClick = { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) },
                                    tone = EtgTone.NEUTRAL,
                                    style = EtgButtonStyle.OUTLINE,
                                    size = EtgButtonSize.SMALL,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            if (needsSettings && !state.canWriteSettings) {
                CheckRow(
                    iconRes = R.drawable.ic_tune,
                    ok = if (privOk) null else false,
                    title = stringResource(R.string.rp_write_settings_title),
                    desc = stringResource(if (privOk) R.string.rp_write_settings_optional else R.string.rp_write_settings_desc)
                ) {
                    EtgButton(
                        text = stringResource(R.string.pf_files_open),
                        onClick = { openSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS) },
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            if (needsSms) {
                CheckRow(
                    iconRes = R.drawable.ic_sms,
                    ok = false,
                    title = stringResource(R.string.rp_sms_title),
                    desc = stringResource(R.string.rp_sms_desc)
                ) {
                    EtgButton(
                        text = stringResource(R.string.blocked_make_default),
                        onClick = { requestSmsRole() },
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            if (needsInstallPermission) {
                CheckRow(
                    iconRes = R.drawable.ic_apps,
                    ok = false,
                    title = stringResource(R.string.rp_install_title),
                    desc = stringResource(R.string.rp_install_desc)
                ) {
                    EtgButton(
                        text = stringResource(R.string.pf_files_open),
                        onClick = { openSettings(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) },
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            if (allFilesCats.isNotEmpty()) {
                CheckRow(
                    iconRes = R.drawable.ic_folder,
                    ok = null,
                    title = stringResource(R.string.pf_files_title),
                    desc = stringResource(R.string.pf_files_desc, allFilesCats.map { stringResource(it.uiMeta().titleRes) }.joinToString(", "))
                ) {
                    EtgButton(
                        text = stringResource(R.string.pf_files_open),
                        onClick = { openSettings(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION) },
                        tone = EtgTone.NEUTRAL,
                        style = EtgButtonStyle.OUTLINE,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            if (needsPriv && !privOk) {
                Text(stringResource(R.string.rp_without_priv), style = MaterialTheme.typography.bodySmall, color = g.warningAmber)
            }

            val requiredMissing = missingByCat.filterValues { perms -> perms.any { !PermissionHelper.isOptionalPermission(it) } }.keys
            if (!finish && requiredMissing.isNotEmpty()) {
                Text(stringResource(R.string.pf_fix_first), style = MaterialTheme.typography.bodySmall, color = g.warningAmber)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    EtgButton(
                        text = stringResource(R.string.pf_skip_missing),
                        onClick = { viewModel.deselectImportCategories(requiredMissing) },
                        tone = EtgTone.NEUTRAL,
                        style = EtgButtonStyle.OUTLINE,
                        modifier = Modifier.weight(1f)
                    )
                    EtgButton(
                        text = stringResource(R.string.pf_perm_grant),
                        onClick = { requestRuntime() },
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                EtgButton(
                    text = stringResource(if (finish) R.string.rp_finish_button else R.string.rp_start_button),
                    onClick = { if (finish) viewModel.finishPendingRestore() else viewModel.runRestore() },
                    enabled = finish || categories.isNotEmpty(),
                    iconRes = R.drawable.ic_download,
                    size = EtgButtonSize.LARGE,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
