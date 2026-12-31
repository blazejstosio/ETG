package org.etg.migration.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.etg.migration.R
import org.etg.migration.data.PermissionHelper
import org.etg.migration.data.backup.AutoBackupFolder
import org.etg.migration.data.exporter.ExportEstimator
import org.etg.migration.model.AutoBackupConfig
import org.etg.migration.model.AutoBackupMode
import org.etg.migration.model.AutoBackupProblem
import org.etg.migration.model.ExportCategory
import org.etg.migration.ui.EtgUiState
import org.etg.migration.ui.EtgViewModel
import org.etg.migration.ui.screens.messageRes
import org.etg.migration.ui.screens.uiMeta
import org.etg.migration.ui.theme.EtgBanner
import org.etg.migration.ui.theme.EtgButton
import org.etg.migration.ui.theme.EtgButtonSize
import org.etg.migration.ui.theme.EtgButtonStyle
import org.etg.migration.ui.theme.EtgCard
import org.etg.migration.ui.theme.EtgCardHeader
import org.etg.migration.ui.theme.EtgCheckbox
import org.etg.migration.ui.theme.EtgDialog
import org.etg.migration.ui.theme.EtgDimens
import org.etg.migration.ui.theme.EtgDivider
import org.etg.migration.ui.theme.EtgInsetPanel
import org.etg.migration.ui.theme.EtgPasswordField
import org.etg.migration.ui.theme.PasswordRepeatField
import org.etg.migration.ui.theme.EtgSwitchRow
import org.etg.migration.ui.theme.EtgTone
import org.etg.migration.ui.theme.FormatUtils
import org.etg.migration.ui.theme.LocalGrapheneColors
import org.etg.migration.ui.theme.NumericStyle
import org.etg.migration.ui.theme.PasswordStrengthBar
import org.etg.migration.ui.theme.SegmentedPillSelector

private const val MIN_PASSWORD = 4

@Composable
fun AutoBackupCard(config: AutoBackupConfig, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val g = LocalGrapheneColors.current
    val locale = LocalConfiguration.current.locales[0]
    EtgCard(
        modifier = modifier
            .clip(RoundedCornerShape(EtgDimens.cardRadius))
            .clickable(onClick = onOpen)
    ) {
        EtgCardHeader(
            iconRes = R.drawable.ic_schedule,
            tint = if (config.enabled) g.verifiedEmerald else g.textSecondary,
            title = stringResource(R.string.st_kind_auto_backup),
            subtitle = if (config.enabled && config.nextAtMs > 0L) {
                stringResource(R.string.ab_card_next, FormatUtils.formatMoment(config.nextAtMs, locale))
            } else stringResource(R.string.ab_card_off)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoBackupSheet(state: EtgUiState, viewModel: EtgViewModel) {
    val context = LocalContext.current
    val g = LocalGrapheneColors.current
    val locale = LocalConfiguration.current.locales[0]
    val config = state.autoBackup

    var problem by remember { mutableStateOf<AutoBackupProblem?>(null) }
    var checked by remember { mutableStateOf(false) }
    var notificationsOn by remember { mutableStateOf(true) }
    var backgroundAllowed by remember { mutableStateOf(true) }
    var pickFailed by remember { mutableStateOf(false) }
    var pickingTime by remember { mutableStateOf(false) }

    LaunchedEffect(config, state.autoBackupHasPassword) {
        while (true) {
            problem = withContext(Dispatchers.IO) { AutoBackupFolder.problem(context, config) }
            notificationsOn = PermissionHelper.hasNotifications(context)
            backgroundAllowed = mayRunInBackground(context)
            checked = true
            delay(2_000)
        }
    }

    val sizes by produceState<Map<ExportCategory, Long>?>(null, config.includeVideos, config.includeApks) {
        value = withContext(Dispatchers.IO) {
            ExportCategory.entries.associateWith {
                ExportEstimator.bytes(context, it, config.includeVideos, config.includeApks)
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.refreshAllScans()
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshSystemCapabilities()
    }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let { pickFailed = !viewModel.setAutoBackupFolder(it) }
    }

    fun askNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    ModalBottomSheet(
        onDismissRequest = { viewModel.closeAutoBackup() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = g.surface,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .nestedScroll(KeepFlingInList)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = EtgDimens.screenGutter)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.st_kind_auto_backup), style = MaterialTheme.typography.titleLarge, color = g.textPrimary)
                Text(stringResource(R.string.ab_subtitle), style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
            }

            EtgInsetPanel {
                EtgSwitchRow(
                    title = stringResource(R.string.ab_enable),
                    subtitle = if (config.enabled && config.nextAtMs > 0L) {
                        stringResource(R.string.ab_card_next, FormatUtils.formatMoment(config.nextAtMs, locale))
                    } else null,
                    checked = config.enabled,
                    onCheckedChange = { on ->
                        viewModel.updateAutoBackup { it.copy(enabled = on) }
                        if (on && !notificationsOn) askNotifications()
                    }
                )
                Text(
                    text = if (config.lastBackupAtMs > 0L) {
                        stringResource(R.string.ab_last_backup, FormatUtils.formatMoment(config.lastBackupAtMs, locale))
                    } else stringResource(R.string.ab_never),
                    style = MaterialTheme.typography.bodySmall,
                    color = g.textSecondary
                )
            }

            if (config.enabled && !notificationsOn) {
                EtgBanner(tone = EtgTone.WARNING, iconRes = R.drawable.ic_schedule, text = stringResource(R.string.ab_notif_off)) {
                    EtgButton(
                        text = stringResource(R.string.pf_notif_allow),
                        onClick = {
                            settingsLauncher.launch(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            )
                        },
                        tone = EtgTone.WARNING,
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            SheetSection(stringResource(R.string.ab_every)) {
                SegmentedPillSelector(
                    options = AutoBackupConfig.INTERVALS.map { days ->
                        days to if (days == 1) stringResource(R.string.ab_one_day) else stringResource(R.string.ab_n_days, days)
                    },
                    selected = config.intervalDays,
                    onSelect = { days -> viewModel.updateAutoBackup { it.copy(intervalDays = days) } }
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.ab_time),
                        style = MaterialTheme.typography.bodyMedium,
                        color = g.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    EtgButton(
                        text = "%02d:%02d".format(config.hour, config.minute),
                        onClick = { pickingTime = true },
                        style = EtgButtonStyle.TONAL,
                        size = EtgButtonSize.SMALL
                    )
                }
            }

            if (!backgroundAllowed) SheetHint(stringResource(R.string.ab_time_hint))

            SheetSection(stringResource(R.string.ab_mode)) {
                SegmentedPillSelector(
                    options = listOf(
                        AutoBackupMode.REMIND to stringResource(R.string.ab_mode_remind),
                        AutoBackupMode.AUTOMATIC to stringResource(R.string.ab_mode_auto)
                    ),
                    selected = config.mode,
                    onSelect = { mode -> viewModel.updateAutoBackup { it.copy(mode = mode) } }
                )
                SheetHint(stringResource(if (config.mode == AutoBackupMode.REMIND) R.string.ab_mode_remind_desc else R.string.ab_mode_auto_desc))
                if (config.mode == AutoBackupMode.AUTOMATIC && !backgroundAllowed) {
                    EtgBanner(tone = EtgTone.WARNING, iconRes = R.drawable.ic_shield, text = stringResource(R.string.ab_battery)) {
                        EtgButton(
                            text = stringResource(R.string.ab_battery_allow),
                            onClick = { runCatching { settingsLauncher.launch(batteryIntent(context)) } },
                            tone = EtgTone.WARNING,
                            style = EtgButtonStyle.TONAL,
                            size = EtgButtonSize.SMALL
                        )
                    }
                }
            }

            SheetSection(stringResource(R.string.ab_where)) {
                EtgInsetPanel {
                    Text(
                        text = config.folderLabel.ifBlank { stringResource(R.string.ab_no_folder) },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (config.folderLabel.isBlank()) g.textSecondary else g.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        EtgButton(
                            text = stringResource(R.string.ab_place_phone),
                            iconRes = R.drawable.ic_folder,
                            onClick = { runCatching { folderLauncher.launch(AutoBackupFolder.phonePickerIntent()) } },
                            style = if (config.treeUri.isNotBlank() && !config.onUsb) EtgButtonStyle.TONAL else EtgButtonStyle.OUTLINE,
                            size = EtgButtonSize.SMALL,
                            modifier = Modifier.weight(1f)
                        )
                        EtgButton(
                            text = stringResource(R.string.ab_place_usb),
                            iconRes = R.drawable.ic_usb,
                            onClick = { runCatching { folderLauncher.launch(AutoBackupFolder.usbPickerIntent(context)) } },
                            style = if (config.onUsb) EtgButtonStyle.TONAL else EtgButtonStyle.OUTLINE,
                            size = EtgButtonSize.SMALL,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (pickFailed) SheetHint(stringResource(R.string.ab_pick_failed), warning = true)
                if (config.treeUri.isNotBlank() && !config.onUsb) SheetHint(stringResource(R.string.ab_phone_warning), warning = true)
            }

            SheetSection(stringResource(R.string.ab_what)) {
                EtgInsetPanel(spacing = 0.dp) {
                    ExportCategory.entries.forEachIndexed { index, category ->
                        if (index > 0) EtgDivider()
                        CategoryRow(
                            category = category,
                            checked = category in config.categories,
                            bytes = sizes?.get(category)
                        ) {
                            viewModel.updateAutoBackup {
                                it.copy(categories = if (category in it.categories) it.categories - category else it.categories + category)
                            }
                        }
                    }
                }
                if (ExportCategory.PHOTOS_VIDEOS in config.categories) {
                    EtgSwitchRow(
                        title = stringResource(R.string.opt_include_videos),
                        checked = config.includeVideos,
                        onCheckedChange = { on -> viewModel.updateAutoBackup { it.copy(includeVideos = on) } }
                    )
                }
                if (ExportCategory.APPS_AND_APKS in config.categories) {
                    EtgSwitchRow(
                        title = stringResource(R.string.opt_include_apks),
                        checked = config.includeApks,
                        onCheckedChange = { on -> viewModel.updateAutoBackup { it.copy(includeApks = on) } }
                    )
                }
                sizes?.let { map ->
                    SheetHint(stringResource(R.string.ab_total, FormatUtils.formatBytes(config.categories.sumOf { map[it] ?: 0L })))
                }
                SheetHint(stringResource(R.string.ab_limits))
            }

            SheetSection(stringResource(R.string.export_encryption_title)) {
                EtgInsetPanel {
                    EtgSwitchRow(
                        title = stringResource(R.string.ab_encrypt),
                        checked = config.encrypt,
                        onCheckedChange = { on -> viewModel.updateAutoBackup { it.copy(encrypt = on) } }
                    )
                    if (config.encrypt) PasswordPanel(state.autoBackupHasPassword) { viewModel.saveAutoBackupPassword(it) }
                }
            }

            SheetSection(stringResource(R.string.ab_keep)) {
                SegmentedPillSelector(
                    options = AutoBackupConfig.KEEP_OPTIONS.map { count ->
                        count to if (count == 0) stringResource(R.string.ab_keep_all) else count.toString()
                    },
                    selected = config.keepCopies,
                    onSelect = { count -> viewModel.updateAutoBackup { it.copy(keepCopies = count) } }
                )
                SheetHint(stringResource(if (config.keepCopies == 0) R.string.ab_keep_all_desc else R.string.ab_keep_desc))
            }

            NtfySection(state, viewModel)

            problem?.let { p ->
                EtgBanner(
                    tone = EtgTone.WARNING,
                    iconRes = R.drawable.ic_shield,
                    text = stringResource(p.messageRes(), config.folderLabel)
                ) {
                    if (p == AutoBackupProblem.NO_PERMISSION || p == AutoBackupProblem.NO_FILE_ACCESS) {
                        EtgButton(
                            text = stringResource(if (p == AutoBackupProblem.NO_PERMISSION) R.string.action_grant_permission else R.string.action_grant_all_files),
                            onClick = {
                                if (p == AutoBackupProblem.NO_PERMISSION) {
                                    permissionLauncher.launch(AutoBackupFolder.missingPermissions(context, config).toTypedArray())
                                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    runCatching {
                                        settingsLauncher.launch(
                                            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri(context))
                                        )
                                    }
                                }
                            },
                            tone = EtgTone.WARNING,
                            style = EtgButtonStyle.TONAL,
                            size = EtgButtonSize.SMALL
                        )
                    }
                }
            }

            EtgButton(
                text = stringResource(R.string.ab_backup_now),
                iconRes = if (config.encrypt) R.drawable.ic_lock else R.drawable.ic_upload,
                onClick = { viewModel.runAutoBackupNow() },
                enabled = checked && problem == null,
                size = EtgButtonSize.LARGE,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    if (pickingTime) {
        val time = rememberTimePickerState(config.hour, config.minute, DateFormat.is24HourFormat(context))
        EtgDialog(onDismissRequest = { pickingTime = false }) {
            TimePicker(state = time, modifier = Modifier.align(Alignment.CenterHorizontally))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EtgButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { pickingTime = false },
                    tone = EtgTone.NEUTRAL,
                    style = EtgButtonStyle.OUTLINE,
                    modifier = Modifier.weight(1f)
                )
                EtgButton(
                    text = stringResource(R.string.action_ok),
                    onClick = {
                        viewModel.updateAutoBackup { it.copy(hour = time.hour, minute = time.minute) }
                        pickingTime = false
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
internal fun SheetSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = LocalGrapheneColors.current.textPrimary)
        content()
    }
}

@Composable
internal fun SheetHint(text: String, warning: Boolean = false) {
    val g = LocalGrapheneColors.current
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (warning) g.warningAmber else g.textSecondary)
}

@Composable
private fun CategoryRow(category: ExportCategory, checked: Boolean, bytes: Long?, onToggle: () -> Unit) {
    val g = LocalGrapheneColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        EtgCheckbox(checked = checked, onCheckedChange = { onToggle() })
        Text(
            stringResource(category.uiMeta().titleRes),
            style = MaterialTheme.typography.bodyMedium,
            color = g.textPrimary,
            modifier = Modifier.weight(1f)
        )
        if (bytes != null && bytes > 0L) Text(FormatUtils.formatBytes(bytes), style = NumericStyle, color = g.textTertiary)
    }
}

@Composable
private fun PasswordPanel(hasPassword: Boolean, onSave: (String) -> Boolean) {
    val g = LocalGrapheneColors.current
    var editing by remember(hasPassword) { mutableStateOf(!hasPassword) }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    if (editing) {
        EtgPasswordField(
            value = password,
            onValueChange = { password = it },
            label = stringResource(R.string.export_password_label),
            placeholder = stringResource(R.string.export_password_hint),
            modifier = Modifier.fillMaxWidth()
        )
        PasswordStrengthBar(password = password)
        PasswordRepeatField(password = password, repeat = repeat, onRepeatChange = { repeat = it })
        EtgButton(
            text = stringResource(R.string.ab_password_save),
            onClick = {
                if (onSave(password)) {
                    password = ""
                    repeat = ""
                    editing = false
                }
            },
            enabled = password.length >= MIN_PASSWORD && password == repeat,
            style = EtgButtonStyle.TONAL,
            size = EtgButtonSize.SMALL
        )
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ab_password_saved),
                style = MaterialTheme.typography.bodyMedium,
                color = g.verifiedEmerald,
                modifier = Modifier.weight(1f)
            )
            EtgButton(
                text = stringResource(R.string.ab_password_change),
                onClick = { editing = true },
                tone = EtgTone.NEUTRAL,
                style = EtgButtonStyle.OUTLINE,
                size = EtgButtonSize.SMALL
            )
        }
    }
    SheetHint(stringResource(R.string.ab_password_desc))
}

private fun packageUri(context: Context): Uri = "package:${context.packageName}".toUri()

private fun mayRunInBackground(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) ?: true

@SuppressLint("BatteryLife")
private fun batteryIntent(context: Context): Intent =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(context))
