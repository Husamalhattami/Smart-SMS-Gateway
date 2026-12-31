package com.example

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.GatewayViewModel
import com.example.ui.ReadyMessagesViewModel
import com.example.ui.SubscribersViewModel
import com.example.ui.components.CoordinationSqlGuideDialog
import com.example.ui.components.EdgeFunctionGuideDialog
import com.example.ui.components.RealTestSmsDialog
import com.example.ui.components.SupabaseSqlGuideDialog
import com.example.ui.screens.CampaignsScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.ReadyMessagesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SubscribersScreen
import androidx.compose.ui.graphics.luminance
import com.example.ui.theme.GatewayAmber
import com.example.ui.theme.GatewayPurpleBright
import com.example.ui.theme.GatewayTeal
import com.example.ui.theme.GatewayTealContainerDark
import com.example.ui.theme.NavyNavBar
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
    READY_MESSAGES("الجاهزة", Icons.Filled.Description, Icons.Outlined.Description, "tab_ready_messages"),
    LOGS("السجل", Icons.Filled.History, Icons.Outlined.History, "tab_logs"),
    SETTINGS("الإعدادات", Icons.Filled.Settings, Icons.Outlined.Settings, "tab_settings")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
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
    subscribersViewModel: SubscribersViewModel = viewModel(),
    readyMessagesViewModel: ReadyMessagesViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val subState by subscribersViewModel.uiState.collectAsStateWithLifecycle()
    val readyState by readyMessagesViewModel.uiState.collectAsStateWithLifecycle()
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
                readyMessagesViewModel.refreshEnvironment()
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

    LaunchedEffect(Unit) {
        readyMessagesViewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val sendSmsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshEnvironment()
        readyMessagesViewModel.refreshEnvironment()
    }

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
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                val (pillLabel, pillColor) = when {
                    state.isServiceRunning -> "متصل" to GatewayTeal
                    state.config.gatewayEnabled -> "معلّق" to GatewayAmber
                    else -> "متوقف" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Column {
                    TopAppBar(
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    color = if (isDark) GatewayTealContainerDark else MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, GatewayTeal.copy(alpha = 0.35f)),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.VerifiedUser,
                                            contentDescription = null,
                                            tint = GatewayTeal,
                                            modifier = Modifier.size(21.dp)
                                        )
                                    }
                                }
                                Column {
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(
                                            text = "Smart SMS Gateway",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = "بوابة التحقق الذكية • حماية OTP",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        },
                        actions = {
                            Surface(
                                modifier = Modifier.padding(end = 12.dp),
                                color = pillColor.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, pillColor.copy(alpha = 0.4f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(pillColor)
                                    )
                                    Text(
                                        text = pillLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = pillColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                            titleContentColor = MaterialTheme.colorScheme.onBackground
                        )
                    )
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                    )
                }
            },
            bottomBar = {
                if (!useNavigationRail) {
                    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    val navContainer = if (isDark) NavyNavBar else MaterialTheme.colorScheme.surface
                    val activeTint = if (isDark) GatewayPurpleBright else MaterialTheme.colorScheme.primary
                    Column {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                        )
                        NavigationBar(
                            containerColor = navContainer,
                            tonalElevation = 0.dp
                        ) {
                            AppTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    modifier = Modifier.testTag(tab.tag),
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = activeTint,
                                        selectedTextColor = activeTint,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    icon = {
                                        if (tab == AppTab.LOGS && state.counts.pendingCount > 0) {
                                            BadgedBox(
                                                badge = {
                                                    Badge(
                                                        containerColor = MaterialTheme.colorScheme.primary,
                                                        contentColor = Color.White
                                                    ) {
                                                        Text(state.counts.pendingCount.toString())
                                                    }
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
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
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
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    val navContainer = if (isDark) NavyNavBar else MaterialTheme.colorScheme.surface
                    val activeTint = if (isDark) GatewayPurpleBright else MaterialTheme.colorScheme.primary
                    NavigationRail(
                        containerColor = navContainer
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                modifier = Modifier.testTag(tab.tag),
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = activeTint,
                                    selectedTextColor = activeTint,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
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
                            onRetryMessage = { id, allowUncertain ->
                                viewModel.retryMessage(id, allowUncertainRetry = allowUncertain)
                            },
                            onDeleteMessage = viewModel::deleteMessage,
                            onRefreshGatewayHealth = viewModel::refreshGatewayHealth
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

                        AppTab.READY_MESSAGES -> ReadyMessagesScreen(
                            state = readyState,
                            subscribers = subState.subscribers,
                            onCategorySelected = readyMessagesViewModel::selectCategory,
                            onSearchChanged = readyMessagesViewModel::setSearchQuery,
                            onTemplateSelected = readyMessagesViewModel::selectTemplate,
                            onVariableChanged = readyMessagesViewModel::updateVariable,
                            onMessageTextChanged = readyMessagesViewModel::updateEditableMessage,
                            onResetMessageText = readyMessagesViewModel::resetMessageToTemplate,
                            onRecipientModeChanged = readyMessagesViewModel::setRecipientMode,
                            onSubscriberSelected = readyMessagesViewModel::selectSubscriber,
                            onClearSubscriber = readyMessagesViewModel::clearSelectedSubscriber,
                            onManualNameChanged = readyMessagesViewModel::setManualRecipientName,
                            onManualPhoneChanged = readyMessagesViewModel::setManualPhoneInput,
                            onRequestSendSmsPermission = { sendSmsLauncher.launch(Manifest.permission.SEND_SMS) },
                            onRequestSend = readyMessagesViewModel::requestSendConfirmation,
                            onDismissConfirmDialog = readyMessagesViewModel::dismissSendConfirmation,
                            onConfirmSend = readyMessagesViewModel::confirmAndSend,
                            onDismissStatusBanner = readyMessagesViewModel::dismissStatusBanner,
                            onRefreshTemplates = readyMessagesViewModel::refreshTemplatesFromSupabase
                        )

                        AppTab.LOGS -> LogsScreen(
                            state = state,
                            onFilterSelected = viewModel::setFilter,
                            onSearchChanged = viewModel::setSearchQuery,
                            onRetryMessage = { id, allowUncertain ->
                                viewModel.retryMessage(id, allowUncertainRetry = allowUncertain)
                            },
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
                            onSaveSettings = { url, key, table, phoneCol, codeCol, msgCol, statusCol, poll, retries, tpl, boot, gwToken ->
                                viewModel.saveSettings(url, key, table, phoneCol, codeCol, msgCol, statusCol, poll, retries, tpl, boot, gwToken)
                                subscribersViewModel.refreshSubscribers(silentIfUnconfigured = true)
                            },
                            onTestConnection = viewModel::testConnection,
                            onSaveSubscriberSettings = { profiles, subs, plans, nameCol, phoneCol, planCol, startCol, endCol, statusCol, optOutCol, renewalTpl, fnName, gwToken ->
                                subscribersViewModel.saveSubscriberSettings(
                                    profiles, subs, plans, nameCol, phoneCol, planCol, startCol, endCol, statusCol, optOutCol, renewalTpl, fnName, gwToken,
                                    onSaved = { viewModel.refreshSecretFlags() }
                                )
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
