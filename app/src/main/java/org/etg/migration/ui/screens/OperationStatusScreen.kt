package org.etg.migration.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.input.nestedscroll.nestedScroll
import org.etg.migration.ui.components.KeepFlingInList
import org.etg.migration.ui.components.maskSecret
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import org.etg.migration.model.ExportCategory
import org.etg.migration.service.MovedDetail
import org.etg.migration.ui.theme.EtgTextField
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.etg.migration.R
import org.etg.migration.model.IssueReason
import org.etg.migration.model.TransferIssue
import org.etg.migration.service.FailureCause
import org.etg.migration.service.OperationCenter
import org.etg.migration.service.OperationKind
import org.etg.migration.service.OperationOutcome
import org.etg.migration.service.OperationRun
import org.etg.migration.service.SpeedSample
import org.etg.migration.ui.components.issueDisplayName
import org.etg.migration.ui.components.issueReasonText
import org.etg.migration.ui.theme.EtgButton
import org.etg.migration.ui.theme.EtgButtonSize
import org.etg.migration.ui.theme.EtgButtonStyle
import org.etg.migration.ui.theme.EtgCard
import org.etg.migration.ui.theme.EtgDimens
import org.etg.migration.ui.theme.EtgDivider
import org.etg.migration.ui.theme.EtgIconButton
import org.etg.migration.ui.theme.EtgInsetPanel
import org.etg.migration.ui.theme.EtgProgressBar
import org.etg.migration.ui.theme.EtgStatTile
import org.etg.migration.ui.theme.EtgTone
import org.etg.migration.ui.theme.FormatUtils
import org.etg.migration.ui.theme.IconBadge
import org.etg.migration.ui.theme.LocalGrapheneColors
import org.etg.migration.ui.theme.MonoTechnicalStyle
import org.etg.migration.ui.theme.NumericStyle
import org.etg.migration.ui.theme.StatusPill

@Composable
fun OperationStatusScreen(
    run: OperationRun,
    isDefaultSmsApp: Boolean,
    onHide: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    movedDetail: MovedDetail? = null,
    onOpenCategory: (ExportCategory) -> Unit = {},
    onCloseDetail: () -> Unit = {},
    adbConnected: Boolean = false,
    onReleaseAdb: () -> Unit = {}
) {
    val g = LocalGrapheneColors.current
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(run.isRunning) {
        while (run.isRunning) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
        now = System.currentTimeMillis()
    }
    BackHandler(onBack = onHide)

    val (headline, tone, icon) = when (run.outcome) {
        OperationOutcome.RUNNING -> Triple(stringResource(R.string.st_running), EtgTone.ACCENT, if (run.isExport) R.drawable.ic_upload else R.drawable.ic_download)
        OperationOutcome.SUCCESS -> Triple(stringResource(R.string.st_done), EtgTone.SUCCESS, R.drawable.ic_shield)
        OperationOutcome.PARTIAL -> if (run.onlySkipped) Triple(stringResource(R.string.st_partial_skipped), EtgTone.ACCENT, R.drawable.ic_shield)
        else Triple(stringResource(R.string.st_partial), EtgTone.WARNING, R.drawable.ic_shield)
        OperationOutcome.FAILED -> Triple(stringResource(R.string.st_failed), EtgTone.DANGER, R.drawable.ic_shield)
        OperationOutcome.CANCELLED -> Triple(stringResource(R.string.st_cancelled), EtgTone.NEUTRAL, R.drawable.ic_shield)
    }
    val toneColor = when (tone) {
        EtgTone.SUCCESS -> g.verifiedEmerald
        EtgTone.WARNING -> g.warningAmber
        EtgTone.DANGER -> g.errorRed
        EtgTone.NEUTRAL -> g.textSecondary
        else -> g.accentCyan
    }
    val kindLabel = stringResource(
        when (run.kind) {
            OperationKind.EXPORT_FILE -> R.string.st_kind_export_file
            OperationKind.EXPORT_USB -> R.string.st_kind_export_usb
            OperationKind.AUTO_BACKUP -> R.string.st_kind_auto_backup
            OperationKind.RESTORE -> R.string.st_kind_restore
            OperationKind.RESTORE_FINISH -> R.string.st_kind_restore_finish
        }
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(g.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = EtgDimens.screenGutter, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EtgIconButton(iconRes = R.drawable.ic_chevron_down, onClick = onHide, size = 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(kindLabel, style = MaterialTheme.typography.titleMedium, color = g.textPrimary)
                    Text(
                        run.destination,
                        style = MonoTechnicalStyle,
                        color = g.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = EtgDimens.screenGutter)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                EtgCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(iconRes = icon, tint = toneColor, containerSize = 48.dp, iconSize = 24.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(headline, style = MaterialTheme.typography.headlineSmall, color = g.textPrimary)
                            if (run.outcome == OperationOutcome.FAILED) {
                                Text(
                                    stringResource(failureTitleRes(run.failureCause)),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = g.errorRed
                                )
                            }
                        }
                        val pct = run.percent()
                        if (run.isRunning && pct != null) {
                            Text("$pct%", style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"), color = g.textPrimary)
                        }
                    }
                    if (run.isRunning) RunningDetails(run, now)
                }

                if (run.outcome == OperationOutcome.FAILED) FailurePanel(run)

                if (!run.isRunning && run.outcome != OperationOutcome.FAILED && run.outcome != OperationOutcome.CANCELLED) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        EtgStatTile(run.totalItems.toString(), stringResource(R.string.st_items), Modifier.weight(1f))
                        EtgStatTile(FormatUtils.formatBytes(run.totalBytes), stringResource(R.string.st_size), Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        EtgStatTile(FormatUtils.formatEta(run.durationMs(now) / 1000L), stringResource(R.string.st_elapsed), Modifier.weight(1f))
                        EtgStatTile(
                            if (run.averageSpeed() > 0L) FormatUtils.formatSpeed(run.averageSpeed()) else "–",
                            stringResource(R.string.st_avg_speed),
                            Modifier.weight(1f)
                        )
                    }
                }

                SpeedChartCard(run)

                if (run.isExport && !run.isRunning && isDefaultSmsApp) {
                    EtgInsetPanel(borderColor = g.warningAmber.copy(alpha = 0.5f)) {
                        Text(stringResource(R.string.st_sms_reminder), style = MaterialTheme.typography.bodySmall, color = g.textPrimary)
                        EtgButton(
                            text = stringResource(R.string.blocked_restore_default),
                            onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } },
                            iconRes = R.drawable.ic_sms,
                            style = EtgButtonStyle.TONAL,
                            tone = EtgTone.WARNING,
                            size = EtgButtonSize.SMALL
                        )
                    }
                }

                if (!run.isRunning && adbConnected) {
                    EtgInsetPanel {
                        Text(stringResource(R.string.adb_still_connected), style = MaterialTheme.typography.bodySmall, color = g.textPrimary)
                        EtgButton(
                            text = stringResource(R.string.adb_release),
                            onClick = onReleaseAdb,
                            iconRes = R.drawable.ic_lock,
                            style = EtgButtonStyle.TONAL,
                            size = EtgButtonSize.SMALL
                        )
                    }
                }

                if (run.categories.isNotEmpty()) MovedPanel(run, onOpenCategory)

                if (run.issues.isNotEmpty() && !run.isRunning) FailedItemsPanel(run.issues, run.onlySkipped)

                if (!run.isRunning) LogsPanel(run, startExpanded = run.outcome == OperationOutcome.FAILED)
            }

            if (movedDetail != null) {
                MovedDetailSheet(run = run, detail = movedDetail, onDismiss = onCloseDetail)
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = EtgDimens.screenGutter, vertical = 12.dp)
            ) {
                if (run.isRunning) {
                    EtgButton(
                        text = stringResource(R.string.st_hide),
                        onClick = onHide,
                        tone = EtgTone.NEUTRAL,
                        style = EtgButtonStyle.OUTLINE,
                        modifier = Modifier.weight(1f)
                    )
                    EtgButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = onCancel,
                        tone = EtgTone.DANGER,
                        style = EtgButtonStyle.TONAL,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    if (run.outcome != OperationOutcome.SUCCESS) {
                        EtgButton(
                            text = stringResource(if (run.isExport) R.string.st_retry else R.string.st_finish_restore),
                            onClick = onRetry,
                            tone = EtgTone.NEUTRAL,
                            style = EtgButtonStyle.OUTLINE,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    EtgButton(
                        text = stringResource(R.string.action_close),
                        onClick = onHide,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun RunningDetails(run: OperationRun, now: Long) {
    val g = LocalGrapheneColors.current
    val p = run.progress
    val fraction = run.percent()?.let { it / 100f }
    val category = p.currentCategory?.let { stringResource(it.uiMeta().titleRes) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            category ?: stringResource(R.string.nt_preparing),
            style = MaterialTheme.typography.titleMedium,
            color = g.textPrimary
        )
        if (p.currentItemLabel.isNotBlank() && category != null) {
            Text(p.currentItemLabel, style = MonoTechnicalStyle, color = g.textTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    EtgProgressBar(fraction = fraction, height = 10.dp)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            if (p.totalBytes > 0L) "${FormatUtils.formatBytes(p.processedBytes)} / ${FormatUtils.formatBytes(p.totalBytes)}"
            else if (p.totalItems > 0) "${p.processedItems} / ${p.totalItems}" else "",
            style = NumericStyle,
            color = g.textSecondary
        )
        Text(
            if (p.speedBytesPerSec > 0L) FormatUtils.formatSpeed(p.speedBytesPerSec) else "",
            style = NumericStyle,
            color = g.accentCyan
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            stringResource(R.string.st_elapsed) + ": " + FormatUtils.formatEta(run.durationMs(now) / 1000L),
            style = MaterialTheme.typography.bodySmall,
            color = g.textTertiary
        )
        if (p.etaSeconds >= 0L) {
            Text(
                stringResource(R.string.st_eta) + ": " + FormatUtils.formatEta(p.etaSeconds),
                style = MaterialTheme.typography.bodySmall,
                color = g.textTertiary
            )
        }
    }
}

@Composable
private fun SpeedChartCard(run: OperationRun) {
    val g = LocalGrapheneColors.current
    val speeds = remember(run.samples) { instantSpeeds(run.samples) }
    EtgCard(spacing = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (run.isExport) R.string.st_speed_title else R.string.st_speed_title_restore),
                style = MaterialTheme.typography.titleSmall,
                color = g.textPrimary,
                modifier = Modifier.weight(1f)
            )
            if (speeds.size >= 2) {
                val peak = speeds.maxOf { it.second }
                Text(
                    stringResource(R.string.st_speed_peak, FormatUtils.formatSpeed(peak), FormatUtils.formatSpeed(run.averageSpeed().coerceAtLeast(0L))),
                    style = NumericStyle.copy(fontSize = 12.sp),
                    color = g.textSecondary
                )
            }
        }
        if (speeds.size < 2) {
            Text(stringResource(R.string.st_speed_none), style = MaterialTheme.typography.bodySmall, color = g.textTertiary)
        } else {
            SpeedChart(speeds, run.averageSpeed(), Modifier.fillMaxWidth().height(140.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("0:00", style = NumericStyle.copy(fontSize = 11.sp), color = g.textTertiary)
                Text(FormatUtils.formatEta(speeds.last().first / 1000L), style = NumericStyle.copy(fontSize = 11.sp), color = g.textTertiary)
            }
        }
    }
}

private fun instantSpeeds(samples: List<SpeedSample>): List<Pair<Long, Long>> {
    if (samples.size < 2) return emptyList()
    val out = ArrayList<Pair<Long, Long>>(samples.size)
    for (i in 1 until samples.size) {
        val dt = samples[i].elapsedMs - samples[i - 1].elapsedMs
        if (dt <= 0L) continue
        val db = (samples[i].bytes - samples[i - 1].bytes).coerceAtLeast(0L)
        out += samples[i].elapsedMs to (db * 1000L / dt)
    }
    if (out.size < 3) return out
    return out.mapIndexed { i, (t, _) ->
        val from = maxOf(0, i - 1)
        val to = minOf(out.size - 1, i + 1)
        t to (from..to).map { out[it].second }.average().toLong()
    }
}

@Composable
private fun SpeedChart(points: List<Pair<Long, Long>>, average: Long, modifier: Modifier) {
    val g = LocalGrapheneColors.current
    val line = g.accentCyan
    val grid = g.border
    val avgColor = g.verifiedEmerald
    Canvas(modifier = modifier) {
        val maxT = points.last().first.coerceAtLeast(1L).toFloat()
        val maxV = (points.maxOf { it.second } * 1.15f).coerceAtLeast(1f)
        for (i in 1..3) {
            val y = size.height * i / 4f
            drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        fun pos(t: Long, v: Long) = Offset(size.width * (t / maxT), size.height - size.height * (v / maxV))
        val path = Path()
        val fill = Path()
        points.forEachIndexed { i, (t, v) ->
            val o = pos(t, v)
            if (i == 0) {
                path.moveTo(o.x, o.y)
                fill.moveTo(o.x, size.height)
                fill.lineTo(o.x, o.y)
            } else {
                path.lineTo(o.x, o.y)
                fill.lineTo(o.x, o.y)
            }
        }
        fill.lineTo(pos(points.last().first, 0).x, size.height)
        fill.close()
        drawPath(fill, Brush.verticalGradient(listOf(line.copy(alpha = 0.32f), Color.Transparent)))
        drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (average > 0L) {
            val y = size.height - size.height * (average / maxV)
            drawLine(
                avgColor,
                Offset(0f, y),
                Offset(size.width, y),
                strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))
            )
        }
    }
}

@Composable
private fun MovedPanel(run: OperationRun, onOpenCategory: (ExportCategory) -> Unit) {
    val g = LocalGrapheneColors.current
    EtgCard(spacing = 6.dp) {
        Text(stringResource(R.string.st_moved_title), style = MaterialTheme.typography.titleSmall, color = g.textPrimary)
        if (!run.isRunning) {
            Text(stringResource(R.string.mv_tap_hint), style = MaterialTheme.typography.bodySmall, color = g.textTertiary)
        }
        run.categories.forEach { c ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !run.isRunning, role = Role.Button) { onOpenCategory(c.category) }
                    .padding(vertical = 8.dp, horizontal = 4.dp)
            ) {
                Icon(
                    painter = painterResource(c.category.uiMeta().iconRes),
                    contentDescription = null,
                    tint = if (c.failed > 0) g.warningAmber else g.accentCyan,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(c.category.uiMeta().titleRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = g.textPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (c.failed > 0) {
                    StatusPill(text = "−${c.failed}", color = g.warningAmber)
                    Spacer(Modifier.width(6.dp))
                }
                if (c.pending > 0) {
                    StatusPill(text = stringResource(R.string.st_pending, c.pending), color = g.warningAmber)
                    Spacer(Modifier.width(6.dp))
                }
                Text(c.count.toString(), style = NumericStyle, color = g.textSecondary)
                if (!run.isRunning) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_down),
                        contentDescription = null,
                        tint = g.textTertiary,
                        modifier = Modifier
                            .size(18.dp)
                            .rotate(-90f)
                    )
                }
            }
        }
        if (run.blockedNumbers > 0) {
            EtgDivider()
            Row {
                Text(stringResource(R.string.st_blocked_count), style = MaterialTheme.typography.bodyMedium, color = g.textPrimary, modifier = Modifier.weight(1f))
                Text(run.blockedNumbers.toString(), style = NumericStyle, color = g.textSecondary)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MovedDetailSheet(run: OperationRun, detail: MovedDetail, onDismiss: () -> Unit) {
    val g = LocalGrapheneColors.current
    val meta = detail.category.uiMeta()
    var query by remember(detail.category) { mutableStateOf("") }
    val failedHere = run.issues.filter { it.category == detail.category }
    val shown = remember(detail.items, query) {
        if (query.isBlank()) detail.items
        else detail.items.filter { it.title.contains(query, ignoreCase = true) || it.subtitle.contains(query, ignoreCase = true) }
    }
    val totalBytes = detail.items.sumOf { it.bytes }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = g.surface,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(horizontal = EtgDimens.screenGutter),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(iconRes = meta.iconRes, tint = g.accentCyan, containerSize = 40.dp, iconSize = 20.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(meta.titleRes), style = MaterialTheme.typography.titleLarge, color = g.textPrimary)
                    if (!detail.loading) {
                        Text(
                            if (totalBytes > 0L) "${detail.items.size} · ${FormatUtils.formatBytes(totalBytes)}" else detail.items.size.toString(),
                            style = NumericStyle,
                            color = g.textSecondary
                        )
                    }
                }
            }
            detail.summary.forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
            }
            if (failedHere.isNotEmpty()) {
                EtgInsetPanel(borderColor = g.warningAmber.copy(alpha = 0.5f), spacing = 4.dp) {
                    Text(stringResource(R.string.mv_failed_here, failedHere.size), style = MaterialTheme.typography.labelLarge, color = g.warningAmber)
                    failedHere.take(8).forEach {
                        Text("• " + issueDisplayName(it), style = MaterialTheme.typography.bodySmall, color = g.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (failedHere.size > 8) {
                        Text(stringResource(R.string.issue_and_more, failedHere.size - 8), style = MaterialTheme.typography.bodySmall, color = g.textTertiary)
                    }
                }
            }
            if (detail.loading) {
                EtgProgressBar(fraction = null)
            } else if (detail.items.isEmpty()) {
                Text(stringResource(R.string.mv_empty), style = MaterialTheme.typography.bodyMedium, color = g.textTertiary)
            } else {
                if (detail.items.size > 12) {
                    EtgTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = stringResource(R.string.mv_search),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (shown.isEmpty()) {
                    Text(stringResource(R.string.mv_no_results), style = MaterialTheme.typography.bodyMedium, color = g.textTertiary)
                }
                val revealed = remember(detail.category) { mutableStateMapOf<Int, Boolean>() }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .nestedScroll(KeepFlingInList),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(shown.size) { i ->
                        val item = shown[i]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(item.title, style = MaterialTheme.typography.bodyMedium, color = g.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (item.subtitle.isNotBlank()) {
                                    Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = g.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (item.secret.isNotEmpty()) {
                                    val show = revealed[i] == true
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            if (show) item.secret else maskSecret(item.secret),
                                            style = MonoTechnicalStyle,
                                            color = if (show) g.textPrimary else g.textSecondary,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        EtgIconButton(
                                            iconRes = if (show) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                                            onClick = { revealed[i] = !show },
                                            contentDescription = stringResource(if (show) R.string.pw_hide else R.string.pw_show),
                                            size = 30.dp
                                        )
                                    }
                                }
                            }
                            val trailing = when {
                                item.bytes > 0L -> FormatUtils.formatBytes(item.bytes)
                                item.count > 0 && detail.category == ExportCategory.MESSAGES_SMS_MMS ->
                                    pluralStringResource(R.plurals.mv_messages, item.count, item.count)
                                item.count > 0 && detail.category == ExportCategory.CALL_LOG ->
                                    pluralStringResource(R.plurals.mv_calls, item.count, item.count)
                                item.count > 0 -> item.count.toString()
                                else -> ""
                            }
                            if (trailing.isNotBlank()) {
                                Spacer(Modifier.width(10.dp))
                                Text(trailing, style = NumericStyle.copy(fontSize = 12.sp), color = g.textSecondary)
                            }
                        }
                        if (i < shown.size - 1) EtgDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun FailedItemsPanel(issues: List<TransferIssue>, onlySkipped: Boolean) {
    val g = LocalGrapheneColors.current
    val color = if (onlySkipped) g.accentCyan else g.warningAmber
    EtgCard(spacing = 10.dp, borderColor = color.copy(alpha = 0.45f)) {
        Text(
            stringResource(if (onlySkipped) R.string.st_skipped_title else R.string.st_failed_title, issues.size),
            style = MaterialTheme.typography.titleSmall,
            color = color
        )
        issues.groupBy { it.category }.forEach { (category, items) ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (category != null) stringResource(category.uiMeta().titleRes) else stringResource(R.string.issue_archive),
                    style = MaterialTheme.typography.labelLarge,
                    color = g.accentCyan
                )
                items.take(20).forEach { issue ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("• " + issueDisplayName(issue), style = MaterialTheme.typography.bodySmall, color = g.textPrimary, maxLines = 2)
                        Text(issueReasonText(issue), style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
                        Text(
                            stringResource(R.string.st_how_fix) + ": " + stringResource(fixHint(issue.reason)),
                            style = MaterialTheme.typography.bodySmall,
                            color = g.textTertiary
                        )
                    }
                }
                if (items.size > 20) {
                    Text(stringResource(R.string.issue_and_more, items.size - 20), style = MaterialTheme.typography.bodySmall, color = g.textTertiary)
                }
            }
        }
        if (issues.any { it.reason == IssueReason.SOUND_MISSING }) {
            val context = LocalContext.current
            EtgButton(
                text = stringResource(R.string.st_open_sound_settings),
                onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) } },
                iconRes = R.drawable.ic_audio,
                style = EtgButtonStyle.TONAL,
                tone = EtgTone.WARNING,
                size = EtgButtonSize.SMALL
            )
        }
    }
}

private fun failureTitleRes(cause: FailureCause?): Int = when (cause) {
    FailureCause.USB_REMOVED -> R.string.fail_usb_t
    FailureCause.NO_SPACE -> R.string.fail_space_t
    FailureCause.NO_PERMISSION -> R.string.fail_perm_t
    FailureCause.DESTINATION_GONE -> R.string.fail_dest_t
    else -> R.string.fail_unknown_t
}

private fun fixHint(reason: IssueReason): Int = when (reason) {
    IssueReason.NOT_FOUND -> R.string.fix_not_found
    IssueReason.NO_PERMISSION -> R.string.fix_no_permission
    IssueReason.IO_ERROR, IssueReason.READ_INTERRUPTED -> R.string.fix_io
    IssueReason.CORRUPTED -> R.string.fix_corrupted
    IssueReason.WRITE_FAILED -> R.string.fix_write
    IssueReason.NEEDS_SHIZUKU, IssueReason.NEEDS_WRITE_SETTINGS -> R.string.fix_shizuku
    IssueReason.APP_NOT_INSTALLED -> R.string.fix_app_missing
    IssueReason.SOUND_MISSING -> R.string.fix_sound
    else -> R.string.fix_generic
}

@Composable
private fun FailurePanel(run: OperationRun) {
    val g = LocalGrapheneColors.current
    val (desc, fix) = when (run.failureCause) {
        FailureCause.USB_REMOVED -> R.string.fail_usb_d to R.string.fail_usb_fix
        FailureCause.NO_SPACE -> R.string.fail_space_d to R.string.fail_space_fix
        FailureCause.NO_PERMISSION -> R.string.fail_perm_d to R.string.fail_perm_fix
        FailureCause.DESTINATION_GONE -> R.string.fail_dest_d to R.string.fail_dest_fix
        else -> R.string.fail_unknown_d to R.string.fail_unknown_fix
    }
    EtgCard(spacing = 10.dp, borderColor = g.errorRed.copy(alpha = 0.45f)) {
        Text(stringResource(R.string.st_what_happened), style = MaterialTheme.typography.titleSmall, color = g.textPrimary)
        Text(stringResource(desc), style = MaterialTheme.typography.bodyMedium, color = g.textPrimary)
        if (!run.errorMessage.isNullOrBlank()) {
            Text(run.errorMessage, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = g.textTertiary, maxLines = 4)
        }
        EtgDivider()
        Text(stringResource(R.string.st_how_fix), style = MaterialTheme.typography.titleSmall, color = g.textPrimary)
        Text(stringResource(fix), style = MaterialTheme.typography.bodyMedium, color = g.textSecondary)
    }
}

@Composable
private fun LogsPanel(run: OperationRun, startExpanded: Boolean) {
    val g = LocalGrapheneColors.current
    val context = LocalContext.current
    var expanded by remember(run.id) { mutableStateOf(startExpanded) }
    val copiedMsg = stringResource(R.string.copied_to_clipboard)
    EtgCard(spacing = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.st_logs), style = MaterialTheme.typography.titleSmall, color = g.textPrimary, modifier = Modifier.weight(1f))
            EtgButton(
                text = stringResource(if (expanded) R.string.st_hide_logs else R.string.st_show_logs),
                onClick = { expanded = !expanded },
                tone = EtgTone.NEUTRAL,
                style = EtgButtonStyle.OUTLINE,
                size = EtgButtonSize.SMALL
            )
        }
        if (expanded) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .background(g.surfaceContainer)
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp)
            ) {
                Text(OperationCenter.logText(run), style = MonoTechnicalStyle.copy(fontSize = 11.sp, lineHeight = 15.sp), color = g.textSecondary)
            }
        }
        EtgButton(
            text = stringResource(R.string.st_copy_logs),
            onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("ETG log", OperationCenter.logText(run)))
                Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
            },
            iconRes = R.drawable.ic_copy,
            style = EtgButtonStyle.TONAL,
            size = EtgButtonSize.SMALL
        )
    }
}
