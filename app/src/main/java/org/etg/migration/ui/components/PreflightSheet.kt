package org.etg.migration.ui.components

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import org.etg.migration.R
import org.etg.migration.data.PermissionHelper
import org.etg.migration.data.adb.AdbBridge
import org.etg.migration.data.shizuku.RootBridge
import org.etg.migration.data.shizuku.ShizukuBridge
import org.etg.migration.model.ExportCategory
import org.etg.migration.ui.EtgUiState
import org.etg.migration.ui.EtgViewModel
import org.etg.migration.ui.screens.uiMeta
import org.etg.migration.ui.theme.EtgButton
import org.etg.migration.ui.theme.EtgButtonSize
import org.etg.migration.ui.theme.EtgButtonStyle
import org.etg.migration.ui.theme.EtgDimens
import org.etg.migration.ui.theme.EtgDivider
import org.etg.migration.ui.theme.EtgInsetPanel
import org.etg.migration.ui.theme.EtgPasswordField
import org.etg.migration.ui.theme.PasswordRepeatField
import org.etg.migration.ui.theme.EtgProgressBar
import org.etg.migration.ui.theme.EtgSwitchRow
import org.etg.migration.ui.theme.EtgTone
import org.etg.migration.ui.theme.FormatUtils
import org.etg.migration.ui.theme.IconBadge
import org.etg.migration.ui.theme.LocalGrapheneColors
import org.etg.migration.ui.theme.StatusPill

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreflightSheet(
    state: EtgUiState,
    viewModel: EtgViewModel,
    onContinue: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val g = LocalGrapheneColors.current
    val cfg = state.exportConfig
    val selected = ExportCategory.entries.filter { it in cfg.selectedCategories }

    var tick by remember { mutableIntStateOf(0) }
    var askedPerms by remember { mutableStateOf(emptySet<String>()) }
    var autoStarted by remember { mutableStateOf(false) }
    var wifiAutoRead by remember { mutableStateOf(false) }

    val missingByCat = remember(tick, state.scanInfos, state.hasAllFilesAccess, cfg.selectedCategories, cfg.includeVideos) {
        selected.associateWith { PermissionHelper.missingRuntimeFor(context, it, cfg.includeVideos) }
            .filterValues { it.isNotEmpty() }
    }
    val runtimeMissing = missingByCat.values.flatten().distinct()
    val requiredMissingCats = missingByCat.filterValues { perms -> perms.any { !PermissionHelper.isOptionalPermission(it) } }.keys
    val notificationsMissing = remember(tick) { !PermissionHelper.hasNotifications(context) }
    val allFilesCats = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !state.hasAllFilesAccess) {
        selected.filter { PermissionHelper.needsAllFilesAccess(it) }
    } else emptyList()
    val blockedPerms = runtimeMissing.filter { perm ->
        perm in askedPerms && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
    }
    val privNeeded = ExportCategory.SYSTEM_SETTINGS in selected || ExportCategory.WIFI_NETWORKS in selected
    val privOk = state.hasSystemAccess
    val passwordInvalid = cfg.encryptArchive && cfg.encryptionPassword.length < 4
    val passwordMismatch = cfg.encryptArchive && cfg.encryptionPassword != state.passwordRepeat
    val accessMissing = requiredMissingCats.isNotEmpty() || allFilesCats.isNotEmpty()

    fun autoPrivileged() {
        if (!privNeeded || privOk) return
        viewModel.requestPrivilegedIfAllowed()
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        askedPerms = askedPerms + result.keys
        tick++
        viewModel.refreshSystemCapabilities()
        viewModel.refreshAllScans()
        autoPrivileged()
    }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        tick++
        viewModel.refreshSystemCapabilities()
        viewModel.refreshAllScans()
    }

    fun requestRuntime() {
        val perms = (runtimeMissing + if (notificationsMissing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(android.Manifest.permission.POST_NOTIFICATIONS)
        } else emptyList()).distinct()
        if (perms.isNotEmpty()) permLauncher.launch(perms.toTypedArray()) else autoPrivileged()
    }

    fun openAllFiles() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).setData("package:${context.packageName}".toUri())
                )
            }.onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
        }
    }

    fun openAppInfo() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData("package:${context.packageName}".toUri())
            )
        }
    }

    fun requestSmsRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
                runCatching { roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_SMS)) }
            }
        } else {
            runCatching {
                roleLauncher.launch(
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

    LaunchedEffect(privOk) {
        if (privOk && !wifiAutoRead && ExportCategory.WIFI_NETWORKS in selected && cfg.manualWifiEntries.isEmpty()) {
            wifiAutoRead = true
            viewModel.readWifiWithAccess()
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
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
                Text(stringResource(R.string.pf_title), style = MaterialTheme.typography.titleLarge, color = g.textPrimary)
                Text(stringResource(R.string.pf_subtitle), style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
            }

            SectionLabel(stringResource(R.string.pf_section_access))

            val permCats = missingByCat.keys.toList()
            CheckRow(
                iconRes = R.drawable.ic_shield,
                ok = if (runtimeMissing.isEmpty()) true else if (requiredMissingCats.isEmpty()) null else false,
                title = stringResource(R.string.pf_perm_title),
                desc = if (runtimeMissing.isEmpty()) {
                    stringResource(R.string.pf_perm_ok)
                } else {
                    stringResource(R.string.pf_perm_missing, permCats.map { stringResource(it.uiMeta().titleRes) }.joinToString(", "))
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
                                onClick = { openAppInfo() },
                                tone = EtgTone.NEUTRAL,
                                style = EtgButtonStyle.OUTLINE,
                                size = EtgButtonSize.SMALL,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            if (allFilesCats.isNotEmpty()) {
                CheckRow(
                    iconRes = R.drawable.ic_folder,
                    ok = false,
                    title = stringResource(R.string.pf_files_title),
                    desc = stringResource(R.string.pf_files_desc, allFilesCats.map { stringResource(it.uiMeta().titleRes) }.joinToString(", "))
                ) {
                    EtgButton(
                        text = stringResource(R.string.pf_files_open),
                        onClick = { openAllFiles() },
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            if (notificationsMissing) {
                CheckRow(
                    iconRes = R.drawable.ic_download,
                    ok = null,
                    title = stringResource(R.string.pf_notif_title),
                    desc = stringResource(R.string.pf_notif_desc)
                ) {
                    EtgButton(
                        text = stringResource(R.string.pf_notif_allow),
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                permLauncher.launch(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS))
                            }
                        },
                        tone = EtgTone.NEUTRAL,
                        style = EtgButtonStyle.OUTLINE,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            if (privNeeded && state.shizukuStatus != ShizukuBridge.Status.UNSUPPORTED_ANDROID || privNeeded && state.rootStatus != RootBridge.Status.NOT_ROOTED) {
                PrivilegedRow(state = state, viewModel = viewModel, context = context)
            }

            if (ExportCategory.WIFI_NETWORKS in selected) {
                CheckRow(
                    iconRes = R.drawable.ic_wifi,
                    ok = if (cfg.manualWifiEntries.isNotEmpty()) true else null,
                    title = stringResource(R.string.pf_wifi_title),
                    desc = stringResource(R.string.pf_wifi_count, cfg.manualWifiEntries.size)
                ) {
                    if (state.shizukuBusy) EtgProgressBar(fraction = null)
                    if (privOk) {
                        EtgButton(
                            text = stringResource(R.string.pf_wifi_read),
                            onClick = { viewModel.readWifiWithAccess() },
                            enabled = !state.shizukuBusy,
                            tone = EtgTone.NEUTRAL,
                            style = EtgButtonStyle.OUTLINE,
                            size = EtgButtonSize.SMALL
                        )
                    }
                }
            }

            SectionLabel(stringResource(R.string.pf_section_options))

            EtgInsetPanel(spacing = 10.dp) {
                if (ExportCategory.MESSAGES_SMS_MMS in selected) {
                    EtgSwitchRow(
                        title = stringResource(R.string.pf_blocked_q),
                        checked = cfg.includeBlockedNumbers,
                        onCheckedChange = { viewModel.setIncludeBlockedNumbers(it) }
                    )
                    if (cfg.includeBlockedNumbers) {
                        if (state.isDefaultSmsApp) {
                            StatusPill(text = stringResource(R.string.blocked_ready), color = g.verifiedEmerald, showDot = true)
                        } else {
                            Text(stringResource(R.string.pf_blocked_need_default), style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
                            EtgButton(
                                text = stringResource(R.string.blocked_make_default),
                                onClick = { requestSmsRole() },
                                iconRes = R.drawable.ic_sms,
                                style = EtgButtonStyle.TONAL,
                                size = EtgButtonSize.SMALL
                            )
                        }
                    }
                    EtgDivider()
                }
                if (ExportCategory.PHOTOS_VIDEOS in selected) {
                    EtgSwitchRow(
                        title = stringResource(R.string.pf_videos_q),
                        checked = cfg.includeVideos,
                        onCheckedChange = { viewModel.setIncludeVideos(it) }
                    )
                    EtgDivider()
                }
                if (ExportCategory.APPS_AND_APKS in selected) {
                    EtgSwitchRow(
                        title = stringResource(R.string.pf_apks_q),
                        subtitle = stringResource(R.string.pf_apks_desc),
                        checked = cfg.includeApks,
                        onCheckedChange = { viewModel.setIncludeApks(it) }
                    )
                    EtgDivider()
                }
                EtgSwitchRow(
                    title = stringResource(R.string.pf_encrypt_q),
                    subtitle = "AES-256-GCM",
                    checked = cfg.encryptArchive,
                    onCheckedChange = { viewModel.setEncryptArchive(it) }
                )
                if (cfg.encryptArchive) {
                    EtgPasswordField(
                        value = cfg.encryptionPassword,
                        onValueChange = { viewModel.setEncryptionPassword(it) },
                        label = stringResource(R.string.export_password_label),
                        isError = passwordInvalid && cfg.encryptionPassword.isNotEmpty()
                    )
                    if (passwordInvalid) {
                        Text(stringResource(R.string.pf_encrypt_short), style = MaterialTheme.typography.bodySmall, color = g.warningAmber)
                    } else {
                        PasswordRepeatField(
                            password = cfg.encryptionPassword,
                            repeat = state.passwordRepeat,
                            onRepeatChange = { viewModel.setPasswordRepeat(it) }
                        )
                    }
                }
            }

            val total = selected.sumOf { state.scanInfos[it]?.estimatedBytes ?: 0L }
            Text(
                stringResource(R.string.export_selected_summary, selected.size, ExportCategory.entries.size, FormatUtils.formatBytes(total)),
                style = MaterialTheme.typography.bodySmall,
                color = g.textTertiary,
                modifier = Modifier.padding(start = 4.dp)
            )

            when {
                selected.isEmpty() -> Unit
                accessMissing -> {
                    Text(stringResource(R.string.pf_fix_first), style = MaterialTheme.typography.bodySmall, color = g.warningAmber)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        EtgButton(
                            text = stringResource(R.string.pf_skip_missing),
                            onClick = {
                                viewModel.deselectCategories(requiredMissingCats + allFilesCats)
                            },
                            tone = EtgTone.NEUTRAL,
                            style = EtgButtonStyle.OUTLINE,
                            modifier = Modifier.weight(1f)
                        )
                        EtgButton(
                            text = stringResource(R.string.pf_perm_grant),
                            onClick = { if (requiredMissingCats.isNotEmpty()) requestRuntime() else openAllFiles() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                else -> EtgButton(
                    text = stringResource(R.string.pf_continue),
                    onClick = onContinue,
                    enabled = !passwordInvalid && !passwordMismatch,
                    iconRes = if (cfg.encryptArchive) R.drawable.ic_lock else R.drawable.ic_upload,
                    size = EtgButtonSize.LARGE,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
internal fun PrivilegedRow(
    state: EtgUiState,
    viewModel: EtgViewModel,
    context: Context,
    descRes: Int = R.string.pf_priv_desc
) {
    val g = LocalGrapheneColors.current
    val privOk = state.hasSystemAccess
    val rootName = state.rootManagerLabel ?: "root"
    val desc = when {
        state.shizukuStatus == ShizukuBridge.Status.READY -> stringResource(R.string.pf_priv_shizuku_ok)
        state.adb.ready -> stringResource(R.string.adb_ok)
        state.rootStatus == RootBridge.Status.GRANTED -> stringResource(R.string.pf_priv_root_ok, rootName)
        state.shizukuStatus == ShizukuBridge.Status.NO_PERMISSION -> stringResource(R.string.pf_priv_shizuku_waiting)
        state.shizukuStatus == ShizukuBridge.Status.NOT_RUNNING -> stringResource(R.string.pf_priv_shizuku_stopped)
        state.rootStatus == RootBridge.Status.NOT_GRANTED -> stringResource(R.string.pf_priv_root_found, rootName)
        else -> stringResource(R.string.pf_priv_none)
    }
    CheckRow(
        iconRes = R.drawable.ic_key,
        ok = if (privOk) true else null,
        title = stringResource(R.string.pf_priv_title),
        desc = desc
    ) {
        if (state.adb.ready) {
            EtgButton(
                text = stringResource(R.string.adb_release),
                onClick = { viewModel.releaseAdb() },
                tone = EtgTone.NEUTRAL,
                style = EtgButtonStyle.OUTLINE,
                size = EtgButtonSize.SMALL
            )
        }
        if (!privOk) {
            Text(stringResource(descRes), style = MaterialTheme.typography.bodySmall, color = g.textTertiary)
            if (state.privilegedBusy) EtgProgressBar(fraction = null)
            if (AdbBridge.isSupported) {
                EtgButton(
                    text = stringResource(R.string.adb_connect),
                    onClick = { viewModel.openAdbGuide() },
                    iconRes = R.drawable.ic_wireless,
                    style = EtgButtonStyle.TONAL,
                    size = EtgButtonSize.SMALL,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                when (state.shizukuStatus) {
                    ShizukuBridge.Status.NO_PERMISSION -> EtgButton(
                        text = stringResource(R.string.pf_priv_shizuku_allow),
                        onClick = { viewModel.requestShizukuAccess() },
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL,
                        modifier = Modifier.weight(1f)
                    )
                    ShizukuBridge.Status.NOT_RUNNING -> EtgButton(
                        text = stringResource(R.string.pf_priv_shizuku_start),
                        onClick = { runCatching { context.startActivity(ShizukuBridge.launchIntent(context)) } },
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL,
                        modifier = Modifier.weight(1f)
                    )
                    else -> Unit
                }
                if (state.rootStatus == RootBridge.Status.NOT_GRANTED) {
                    EtgButton(
                        text = stringResource(R.string.pf_priv_root_ask),
                        onClick = { viewModel.requestRootAccess() },
                        enabled = !state.privilegedBusy,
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

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = LocalGrapheneColors.current.textTertiary,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp)
    )
}

@Composable
internal fun CheckRow(
    @DrawableRes iconRes: Int,
    ok: Boolean?,
    title: String,
    desc: String,
    content: @Composable ColumnScope.() -> Unit = {}
) {
    val g = LocalGrapheneColors.current
    val tint = when (ok) {
        true -> g.verifiedEmerald
        false -> g.warningAmber
        null -> g.accentCyan
    }
    EtgInsetPanel(spacing = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(iconRes = iconRes, tint = tint, containerSize = 36.dp, iconSize = 18.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = g.textPrimary)
                Text(desc, style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
            }
            if (ok == true) {
                Spacer(Modifier.width(8.dp))
                StatusPill(text = "OK", color = g.verifiedEmerald, showDot = true)
            }
        }
        content()
    }
}
