package com.example

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.GatewayViewModel
import com.example.ui.SubscribersViewModel
import com.example.ui.components.CoordinationSqlGuideDialog
import com.example.ui.components.EdgeFunctionGuideDialog
import com.example.ui.components.RealTestSmsDialog
import com.example.ui.components.SupabaseSqlGuideDialog
import com.example.ui.screens.CampaignsScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SubscribersScreen
import com.example.ui.theme.OtpGatewayTheme

enum class AppTab(
    val titleArabic: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
) {
    DASHBOARD("الرئيسية", Icons.Filled.Dashboard, Icons.Outlined.Dashboard, "tab_dashboard"),
    SUBSCRIBERS("المشتركون", Icons.Filled.People, Icons.Outlined.People, "tab_subscribers"),
    CAMPAIGNS("الحملات", Icons.Filled.Campaign, Icons.Outlined.Campaign, "tab_campaigns"),
    LOGS("السجل", Icons.Filled.History, Icons.Outlined.History, "tab_logs"),
    SETTINGS("الإعدادات", Icons.Filled.Settings, Icons.Outlined.Settings, "tab_settings")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OtpGatewayTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    OtpGatewayRootScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtpGatewayRootScreen(
    viewModel: GatewayViewModel = viewModel(),
    subscribersViewModel: SubscribersViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val subState by subscribersViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    var currentTab by rememberSaveable { mutableStateOf(AppTab.DASHBOARD) }
    var showTestSmsDialog by remember { mutableStateOf(false) }
    var showSqlGuideDialog by remember { mutableStateOf(false) }
    var showCoordSqlGuideDialog by remember { mutableStateOf(false) }
    var showEdgeFunctionGuideDialog by remember { mutableStateOf(false) }
    var preselectedCampaignIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    BackHandler(enabled = currentTab != AppTab.DASHBOARD) {
        currentTab = AppTab.DASHBOARD
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshEnvironment()
                subscribersViewModel.refreshSims()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(Unit) {
        subscribersViewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val sendSmsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshEnvironment() }

    val phoneStateLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshEnvironment() }

    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshEnvironment() }

    val requestBatteryExemption = {
        runCatching {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            context.startActivity(intent)
        }
        Unit
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "مرسل رموز التحقق SMS",
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    )
                )
            },
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                modifier = Modifier.testTag(tab.tag),
                                icon = {
                                    if (tab == AppTab.LOGS && state.counts.pendingCount > 0) {
                                        BadgedBox(
                                            badge = {
                                                Badge { Text(state.counts.pendingCount.toString()) }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = tab.titleArabic
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.titleArabic
                                        )
                                    }
                                },
                                label = {
                                    Text(
                                        text = tab.titleArabic,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                modifier = Modifier.testTag(tab.tag),
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.titleArabic
                                    )
                                },
                                label = { Text(tab.titleArabic, maxLines = 1) }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (currentTab) {
                        AppTab.DASHBOARD -> DashboardScreen(
                            state = state,
                            onToggleGateway = viewModel::toggleGateway,
                            onSyncNow = viewModel::syncNow,
                            onOpenTestSmsDialog = { showTestSmsDialog = true },
                            onOpenAllLogs = { currentTab = AppTab.LOGS },
                            onOpenSettings = { currentTab = AppTab.SETTINGS },
                            onRequestSendSms = { sendSmsLauncher.launch(Manifest.permission.SEND_SMS) },
                            onRequestPhoneState = { phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE) },
                            onRequestNotifications = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onRequestBatteryExemption = requestBatteryExemption,
                            onRetryMessage = viewModel::retryMessage,
                            onDeleteMessage = viewModel::deleteMessage
                        )

                        AppTab.SUBSCRIBERS -> SubscribersScreen(
                            state = subState,
                            onRefresh = { subscribersViewModel.refreshSubscribers(silentIfUnconfigured = false) },
                            onSearchChanged = subscribersViewModel::setSearchQuery,
                            onStatusFilterChanged = subscribersViewModel::setStatusFilter,
                            onWindowFilterChanged = subscribersViewModel::setExpiryWindowFilter,
                            onToggleSelect = subscribersViewModel::toggleSelectSubscriber,
                            onSelectAllVisible = subscribersViewModel::selectAllVisible,
                            onClearSelection = subscribersViewModel::clearSelection,
                            onToggleOptOut = subscribersViewModel::toggleOptOut,
                            onSendSingleRenewal = subscribersViewModel::sendSingleRenewal,
                            onSendBatchRenewal = subscribersViewModel::sendBatchRenewal,
                            onOpenCampaignForSelected = { ids ->
                                preselectedCampaignIds = ids
                                subscribersViewModel.clearSelection()
                                currentTab = AppTab.CAMPAIGNS
                            },
                            onOpenSettings = { currentTab = AppTab.SETTINGS }
                        )

                        AppTab.CAMPAIGNS -> CampaignsScreen(
                            state = subState,
                            preselectedSubscriberIds = preselectedCampaignIds,
                            onConsumePreselection = { preselectedCampaignIds = emptySet() },
                            onLaunchCampaign = { title, category, messageBody, audience, customIds, campaignKey ->
                                subscribersViewModel.launchCampaign(
                                    title = title,
                                    category = category,
                                    messageBody = messageBody,
                                    audience = audience,
                                    customSelectedIds = customIds,
                                    customCampaignKey = campaignKey
                                )
                            },
                            onOpenCampaignDetails = subscribersViewModel::openCampaignDetails,
                            onCloseCampaignDetails = subscribersViewModel::closeCampaignDetails,
                            onRetryMessage = subscribersViewModel::retryMessage
                        )

                        AppTab.LOGS -> LogsScreen(
                            state = state,
                            onFilterSelected = viewModel::setFilter,
                            onSearchChanged = viewModel::setSearchQuery,
                            onRetryMessage = viewModel::retryMessage,
                            onDeleteMessage = viewModel::deleteMessage,
                            onClearSentLogs = viewModel::clearSentLogs
                        )

                        AppTab.SETTINGS -> SettingsScreen(
                            state = state,
                            initialApiKey = remember { viewModel.getStoredApiKey() },
                            initialGatewayToken = remember { viewModel.getStoredGatewayToken() },
                            initialRewardToken = remember { viewModel.getStoredRewardToken() },
                            onSelectSim = viewModel::selectSim,
                            onRequestPhoneState = { phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE) },
                            onSaveSettings = { url, key, table, phoneCol, codeCol, msgCol, statusCol, poll, retries, tpl, boot ->
                                viewModel.saveSettings(url, key, table, phoneCol, codeCol, msgCol, statusCol, poll, retries, tpl, boot)
                                subscribersViewModel.refreshSubscribers(silentIfUnconfigured = true)
                            },
                            onTestConnection = viewModel::testConnection,
                            onSaveSubscriberSettings = { profiles, subs, plans, nameCol, phoneCol, planCol, startCol, endCol, statusCol, optOutCol, renewalTpl, fnName, gwToken ->
                                subscribersViewModel.saveSubscriberSettings(
                                    profiles, subs, plans, nameCol, phoneCol, planCol, startCol, endCol, statusCol, optOutCol, renewalTpl, fnName, gwToken
                                )
                                viewModel.refreshSecretFlags()
                            },
                            onSaveRewardSettings = viewModel::saveRewardGatewaySettings,
                            onTestRewardConnection = viewModel::testRewardGatewayConnection,
                            onOpenSqlGuide = { showSqlGuideDialog = true },
                            onOpenCoordinationSqlGuide = { showCoordSqlGuideDialog = true },
                            onOpenEdgeFunctionGuide = { showEdgeFunctionGuideDialog = true }
                        )
                    }
                }
            }
        }
    }

    if (showTestSmsDialog) {
        val simLabel = state.sims
            .firstOrNull { it.subscriptionId == state.config.selectedSubscriptionId }
            ?.formattedTitle ?: "الشريحة الافتراضية"

        RealTestSmsDialog(
            simLabel = simLabel,
            isSending = state.isSendingTestSms,
            onDismiss = { showTestSmsDialog = false },
            onSend = { phone, code ->
                viewModel.sendRealTestSms(phone, code)
                showTestSmsDialog = false
            }
        )
    }

    if (showSqlGuideDialog) {
        SupabaseSqlGuideDialog(onDismiss = { showSqlGuideDialog = false })
    }

    if (showCoordSqlGuideDialog) {
        CoordinationSqlGuideDialog(onDismiss = { showCoordSqlGuideDialog = false })
    }

    if (showEdgeFunctionGuideDialog) {
        EdgeFunctionGuideDialog(onDismiss = { showEdgeFunctionGuideDialog = false })
    }
}
