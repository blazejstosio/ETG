package org.etg.migration

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import org.etg.migration.service.CrashReporter
import org.etg.migration.service.EtgNotifications
import org.etg.migration.service.OperationCenter
import org.etg.migration.service.OperationKind
import org.etg.migration.service.OperationOutcome
import org.etg.migration.service.OperationRun
import org.etg.migration.ui.components.AdbGuideSheet
import org.etg.migration.ui.screens.OperationStatusScreen
import org.etg.migration.ui.EtgTab
import org.etg.migration.ui.EtgViewModel
import org.etg.migration.ui.components.CrashReportDialog
import org.etg.migration.ui.components.OperationProgressDialog
import org.etg.migration.ui.screens.ExportScreen
import org.etg.migration.ui.screens.GuideAndSettingsScreen
import org.etg.migration.ui.screens.ImportScreen
import org.etg.migration.ui.screens.TransferScreen
import org.etg.migration.ui.theme.EtgLanguagePreference
import org.etg.migration.ui.theme.EtgTheme
import org.etg.migration.ui.theme.createLocalizedContext
import org.etg.migration.ui.theme.GrapheneLogoMark
import org.etg.migration.ui.theme.AndroidHeadMark
import org.etg.migration.ui.theme.AndroidMenuBar
import org.etg.migration.ui.theme.AndroidMenuBarActive
import org.etg.migration.ui.theme.LocalAndroidMode
import org.etg.migration.ui.theme.GrapheneMenuBar
import org.etg.migration.ui.theme.GrapheneMenuBarActive
import org.etg.migration.ui.theme.LocalGrapheneColors

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashReporter.install(this)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        handleIntent(intent)
        setContent {
            val vm: EtgViewModel = viewModel()
            val state by vm.uiState.collectAsStateWithLifecycle()

            EtgTheme(
                themePreference = state.themePref,
                languagePreference = state.langPref,
                androidMode = state.androidMode
            ) {
                EtgRootScreen(viewModel = vm, onMoveToBack = { moveTaskToBack(true) })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == EtgNotifications.ACTION_OPEN_STATUS) {
            OperationCenter.showStatus()
            EtgNotifications.cancelResult(this)
        } else if (intent?.action == EtgNotifications.ACTION_OPEN_AUTO_BACKUP) {
            intent.action = Intent.ACTION_MAIN
            ViewModelProvider(this)[EtgViewModel::class.java].openAutoBackup()
        }
    }
}

private data class NavDestination(
    val tab: EtgTab,
    @param:DrawableRes val iconRes: Int,
    @param:StringRes val labelRes: Int
)

private val NAV_DESTINATIONS = listOf(
    NavDestination(EtgTab.EXPORT, R.drawable.ic_upload, R.string.nav_export),
    NavDestination(EtgTab.IMPORT, R.drawable.ic_download, R.string.nav_import),
    NavDestination(EtgTab.TRANSFER, R.drawable.ic_swap, R.string.nav_transfer),
    NavDestination(EtgTab.GUIDE, R.drawable.ic_shield, R.string.nav_guide)
)

@Composable
private fun EtgRootScreen(viewModel: EtgViewModel, onMoveToBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val run by OperationCenter.run.collectAsStateWithLifecycle()
    val statusVisible by OperationCenter.statusVisible.collectAsStateWithLifecycle()
    val currentRun = run

    BackHandler(enabled = currentRun?.isRunning == true && !statusVisible) { onMoveToBack() }
    val g = LocalGrapheneColors.current
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onResumeRefresh()
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                viewModel.onPauseHook()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.statusBannerMessage) {
        val msg = state.statusBannerMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBannerMessage()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(g.background)
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = RoundedCornerShape(14.dp),
                        containerColor = if (g.isDark) g.surfaceHigh else g.textPrimary,
                        contentColor = if (g.isDark) g.textPrimary else g.surface,
                        actionColor = g.accentCyan
                    )
                }
            },
            topBar = {
                EtgTopBar(
                    langPref = state.langPref,
                    onToggleLanguage = { next -> viewModel.setLangPref(next) },
                    onToggleAndroidMode = { viewModel.toggleAndroidMode() }
                )
            },
            bottomBar = {
                EtgBottomBar(
                    selected = state.selectedTab,
                    onSelect = { viewModel.selectTab(it) }
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (currentRun != null && !statusVisible && (currentRun.isRunning || !currentRun.acknowledged)) {
                        RunBanner(run = currentRun, onClick = { viewModel.showOperationStatus() })
                    }
                    AnimatedContent(
                        modifier = Modifier.weight(1f),
                        targetState = state.selectedTab,
                        transitionSpec = {
                            (fadeIn(tween(220, delayMillis = 40)) +
                                slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 28 }) togetherWith
                                fadeOut(tween(120))
                        },
                        label = "tabTransition"
                    ) { tab ->
                        when (tab) {
                            EtgTab.EXPORT -> ExportScreen(state = state, viewModel = viewModel)
                            EtgTab.IMPORT -> ImportScreen(state = state, viewModel = viewModel)
                            EtgTab.TRANSFER -> TransferScreen(state = state, viewModel = viewModel)
                            EtgTab.GUIDE -> GuideAndSettingsScreen(state = state, viewModel = viewModel)
                        }
                    }
                }
            }
        }

        if (currentRun != null && statusVisible) {
            OperationStatusScreen(
                run = currentRun,
                isDefaultSmsApp = state.isDefaultSmsApp,
                onHide = { viewModel.hideOperationStatus() },
                onCancel = { viewModel.cancelActiveOperation() },
                onRetry = { viewModel.retryFromReport() },
                movedDetail = state.movedDetail,
                onOpenCategory = { viewModel.openMovedDetail(it) },
                onCloseDetail = { viewModel.closeMovedDetail() },
                adbConnected = state.adb.ready,
                onReleaseAdb = { viewModel.releaseAdb() }
            )
        }
        if (state.showAdbGuide) AdbGuideSheet(state = state, viewModel = viewModel)
    }

    val crashContext = LocalContext.current
    var crashReport by remember {
        mutableStateOf(CrashReporter.pending(crashContext, createLocalizedContext(crashContext, state.langPref)))
    }
    crashReport?.let { report ->
        CrashReportDialog(
            report = report,
            onClose = {
                CrashReporter.clear(crashContext, report)
                crashReport = null
            }
        )
    }

    val issueSession = state.issueSession
    if (issueSession == null) {
        if (currentRun?.isRunning != true) {
            OperationProgressDialog(
                progress = state.progress,
                onCancel = { viewModel.cancelActiveOperation() }
            )
        }
    } else {
        org.etg.migration.ui.components.IssueDialog(
            session = issueSession,
            onSkip = viewModel::skipIssue,
            onRetry = viewModel::retryIssue,
            onClose = viewModel::dismissIssues
        )
    }
}

@Composable
private fun RunBanner(run: OperationRun, onClick: () -> Unit) {
    val g = LocalGrapheneColors.current
    val kind = stringResource(
        when (run.kind) {
            OperationKind.EXPORT_FILE -> R.string.st_kind_export_file
            OperationKind.EXPORT_USB -> R.string.st_kind_export_usb
            OperationKind.AUTO_BACKUP -> R.string.st_kind_auto_backup
            OperationKind.RESTORE -> R.string.st_kind_restore
            OperationKind.RESTORE_FINISH -> R.string.st_kind_restore_finish
        }
    )
    val (text, color) = when (run.outcome) {
        OperationOutcome.RUNNING -> (run.percent()?.let { stringResource(R.string.st_banner_running, kind, it) } ?: kind) to g.accentCyan
        OperationOutcome.SUCCESS -> stringResource(R.string.st_banner_done, kind + " – " + stringResource(R.string.st_done)) to g.verifiedEmerald
        OperationOutcome.PARTIAL -> stringResource(R.string.st_banner_done, kind + " – " + stringResource(if (run.onlySkipped) R.string.st_partial_skipped else R.string.st_partial)) to
            if (run.onlySkipped) g.accentCyan else g.warningAmber
        OperationOutcome.FAILED -> stringResource(R.string.st_banner_done, kind + " – " + stringResource(R.string.st_failed)) to g.errorRed
        OperationOutcome.CANCELLED -> stringResource(R.string.st_banner_done, kind + " – " + stringResource(R.string.st_cancelled)) to g.textSecondary
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .background(color.copy(alpha = if (g.isDark) 0.14f else 0.1f))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = g.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (run.isRunning) {
            org.etg.migration.ui.theme.EtgProgressBar(fraction = run.percent()?.let { it / 100f }, height = 4.dp)
        }
    }
}

@Composable
private fun EtgTopBar(
    langPref: EtgLanguagePreference,
    onToggleLanguage: (EtgLanguagePreference) -> Unit,
    onToggleAndroidMode: () -> Boolean
) {
    val g = LocalGrapheneColors.current
    val androidMode = LocalAndroidMode.current
    val context = LocalContext.current
    val androidOn = stringResource(R.string.egg_android_on)
    val androidOff = stringResource(R.string.egg_android_off)
    var logoTaps by remember { mutableIntStateOf(0) }
    var lastLogoTap by remember { mutableLongStateOf(0L) }
    val nextLang = when (langPref) {
        EtgLanguagePreference.PL -> EtgLanguagePreference.EN
        EtgLanguagePreference.EN -> EtgLanguagePreference.PL
        EtgLanguagePreference.SYSTEM -> EtgLanguagePreference.PL
    }
    val langBadge = when (langPref) {
        EtgLanguagePreference.PL -> "PL"
        EtgLanguagePreference.EN -> "EN"
        EtgLanguagePreference.SYSTEM -> "AUTO"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (androidMode) AndroidMenuBar else GrapheneMenuBar)
            .statusBarsPadding()
            .height(56.dp)
            .padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val logoModifier = Modifier.pointerInput(androidOn, androidOff) {
            detectTapGestures {
                val now = SystemClock.elapsedRealtime()
                logoTaps = if (now - lastLogoTap <= 1500L) logoTaps + 1 else 1
                lastLogoTap = now
                if (logoTaps >= 5) {
                    logoTaps = 0
                    val on = onToggleAndroidMode()
                    Toast.makeText(context, if (on) androidOn else androidOff, Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (androidMode) {
            AndroidHeadMark(iconSize = 34.dp, modifier = logoModifier)
        } else {
            GrapheneLogoMark(iconSize = 34.dp, color = Color.White, modifier = logoModifier)
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = stringResource(R.string.app_full_name),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button) { onToggleLanguage(nextLang) }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(text = langBadge, style = MaterialTheme.typography.labelLarge, color = if (androidMode) AndroidMenuBarActive else GrapheneMenuBarActive)
        }
    }
}

@Composable
private fun EtgBottomBar(
    selected: EtgTab,
    onSelect: (EtgTab) -> Unit
) {
    val g = LocalGrapheneColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(g.surface.copy(alpha = if (g.isDark) 0.96f else 0.98f))
    ) {
        HorizontalDivider(thickness = 1.dp, color = g.border)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(72.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            NAV_DESTINATIONS.forEach { dest ->
                BottomBarItem(
                    destination = dest,
                    selected = dest.tab == selected,
                    onClick = { onSelect(dest.tab) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun BottomBarItem(
    destination: NavDestination,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val g = LocalGrapheneColors.current
    val indicatorAlpha by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "navInd")
    val iconColor by animateColorAsState(if (selected) g.accentCyan else g.textTertiary, tween(200), label = "navIcon")
    val labelColor by animateColorAsState(if (selected) g.textPrimary else g.textTertiary, tween(200), label = "navLabel")
    val indicatorWidth by animateFloatAsState(if (selected) 1f else 0.6f, tween(260, easing = FastOutSlowInEasing), label = "navW")

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                role = Role.Tab,
                onClick = onClick
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .width(58.dp * indicatorWidth)
                    .height(32.dp)
                    .clip(CircleShape)
                    .background(g.accentContainer.copy(alpha = indicatorAlpha))
            )
            Icon(
                painter = painterResource(destination.iconRes),
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(21.dp)
            )
        }
        Text(
            text = stringResource(destination.labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
