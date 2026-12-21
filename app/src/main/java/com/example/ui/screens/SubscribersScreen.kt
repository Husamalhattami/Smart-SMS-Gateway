package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.remote.SubscriberInfo
import com.example.data.remote.SubscriberStats
import com.example.data.remote.SubscriptionDateParser
import com.example.data.remote.SubscriptionStatus
import com.example.ui.ExpiryWindowFilter
import com.example.ui.SubscriberStatusFilter
import com.example.ui.SubscribersUiState
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.EmeraldVibrant
import com.example.ui.theme.JetBrainsMonoFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SubscribersScreen(
    state: SubscribersUiState,
    onRefresh: () -> Unit,
    onSearchChanged: (String) -> Unit,
    onStatusFilterChanged: (SubscriberStatusFilter) -> Unit,
    onWindowFilterChanged: (ExpiryWindowFilter) -> Unit,
    onToggleSelect: (String) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleOptOut: (SubscriberInfo) -> Unit,
    onSendSingleRenewal: (SubscriberInfo, String) -> Unit,
    onSendBatchRenewal: (String) -> Unit,
    onOpenCampaignForSelected: (Set<String>) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var singleRenewalTarget by remember { mutableStateOf<SubscriberInfo?>(null) }
    var showBatchRenewalDialog by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = if (state.selectedIds.isNotEmpty()) 96.dp else 20.dp
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 680.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Header + Refresh
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                modifier = Modifier.size(40.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = CobaltPrimary.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, CobaltPrimary.copy(alpha = 0.25f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.People,
                                        contentDescription = null,
                                        tint = CobaltPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "مشتركو حساب العامل الذكي",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (state.lastFetchedAt > 0L) {
                                    val t = remember(state.lastFetchedAt) {
                                        SimpleDateFormat("hh:mm a", Locale("ar")).format(Date(state.lastFetchedAt))
                                    }
                                    Text(
                                        text = "آخر جلب ($t): ${state.profilesCount} ملف • ${state.subscriptionsCount} اشتراك • ${state.plansCount} باقة",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        FilledTonalButton(
                            onClick = onRefresh,
                            enabled = !state.isLoadingSubscribers,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("refresh_subscribers_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            if (state.isLoadingSubscribers) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("تحديث")
                        }
                    }

                    // Subscriber Statistics Panel
                    SubscriberStatsGrid(stats = state.stats)

                    // Error / Setup Banner if Supabase fetch failed or unconfigured
                    if (state.subscribersError != null) {
                        val parts = state.subscribersError.split("\nالتفاصيل: ", limit = 2)
                        val summaryText = parts[0]
                        val detailText = parts.getOrNull(1)
                        Surface(
                            color = CrimsonError.copy(alpha = 0.09f),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, CrimsonError.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = CrimsonError,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = summaryText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = CrimsonError
                                        )
                                        if (!detailText.isNullOrBlank()) {
                                            Surface(
                                                color = CrimsonError.copy(alpha = 0.08f),
                                                shape = RoundedCornerShape(8.dp)
                                            ) {
                                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                    Text(
                                                        text = detailText,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                                        style = MaterialTheme.typography.labelSmall.copy(
                                                            fontFamily = JetBrainsMonoFamily
                                                        ),
                                                        color = CrimsonError
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                TextButton(
                                    onClick = onOpenSettings,
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("الإعدادات")
                                }
                            }
                        }
                    } else if (
                        state.config.supabaseUrl.isBlank() ||
                        !state.hasStoredApiKey ||
                        (state.config.useEdgeFunctionForSubscribers && !state.hasStoredGatewayToken)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (state.config.supabaseUrl.isBlank() || !state.hasStoredApiKey) {
                                        "اربط قاعدة بيانات Supabase أولاً لجلب المشتركين الحقيقيين."
                                    } else {
                                        "أدخل رمز بوابة المشتركين (SMS_GATEWAY_TOKEN) في الإعدادات لتفعيل الجلب الآمن عبر Edge Function."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = onOpenSettings,
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("الإعدادات")
                                }
                            }
                        }
                    } else if (state.lastFetchedAt > 0L && !state.crossDeviceCoordinatorReady) {
                        Surface(
                            color = AmberWarning.copy(alpha = 0.09f),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.3f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "منع التكرار وحظر التسويق يعملان محلياً. لمزامنتهما عبر أكثر من جهاز، أنشئ جداول التنسيق الاختيارية من الإعدادات.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = onOpenSettings,
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("مخطط SQL")
                                }
                            }
                        }
                    }

                    // Search Bar
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchChanged,
                        placeholder = { Text("ابحث بالاسم أو رقم الهاتف أو الباقة...") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (state.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { onSearchChanged("") }) {
                                    Icon(Icons.Default.Clear, contentDescription = "مسح")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("subscriber_search_input")
                    )

                    // Status Filter Chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SubscriberStatusFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = state.statusFilter == filter,
                                onClick = { onStatusFilterChanged(filter) },
                                label = { Text(filter.labelArabic) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CobaltPrimary.copy(alpha = 0.14f),
                                    selectedLabelColor = CobaltPrimary,
                                    selectedLeadingIconColor = CobaltPrimary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = state.statusFilter == filter,
                                    selectedBorderColor = CobaltPrimary.copy(alpha = 0.5f),
                                    borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("sub_status_filter_${filter.name.lowercase()}")
                            )
                        }
                    }

                    // Expiry Window Filter Chips (3 / 7 / 15 days)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Event,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        ExpiryWindowFilter.entries.forEach { win ->
                            FilterChip(
                                selected = state.expiryWindowFilter == win,
                                onClick = { onWindowFilterChanged(win) },
                                label = { Text(win.labelArabic) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CobaltPrimary.copy(alpha = 0.14f),
                                    selectedLabelColor = CobaltPrimary,
                                    selectedLeadingIconColor = CobaltPrimary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = state.expiryWindowFilter == win,
                                    selectedBorderColor = CobaltPrimary.copy(alpha = 0.5f),
                                    borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("sub_window_filter_${win.name.lowercase()}")
                            )
                        }
                    }

                    // Multi-select bar
                    if (state.filteredSubscribers.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "النتائج: ${state.filteredSubscribers.size}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(
                                    onClick = onSelectAllVisible,
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Icon(Icons.Default.DoneAll, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("تحديد الكل")
                                }
                                if (state.selectedIds.isNotEmpty()) {
                                    TextButton(
                                        onClick = onClearSelection,
                                        modifier = Modifier.height(48.dp)
                                    ) {
                                        Text("إلغاء التحديد (${state.selectedIds.size})")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.filteredSubscribers.isEmpty() && !state.isLoadingSubscribers) {
                item {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 680.dp),
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
                    ) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                modifier = Modifier.size(56.dp),
                                shape = CircleShape,
                                color = CobaltPrimary.copy(alpha = 0.1f)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.People,
                                        contentDescription = null,
                                        tint = CobaltPrimary,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                            Text(
                                text = if (state.subscribers.isEmpty()) {
                                    "لا توجد بيانات مشتركين محمّلة بعد"
                                } else {
                                    "لا يوجد مشتركون مطابقون للبحث أو الفلتر"
                                },
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "اضغط على «تحديث» لجلب البيانات الحقيقية من جدول المشتركين في Supabase.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(state.filteredSubscribers, key = { it.id }) { sub ->
                    SubscriberCard(
                        subscriber = sub,
                        selected = sub.id in state.selectedIds,
                        onToggleSelect = { onToggleSelect(sub.id) },
                        onSendRenewalClick = { singleRenewalTarget = sub },
                        onToggleOptOut = { onToggleOptOut(sub) },
                        modifier = Modifier.widthIn(max = 680.dp)
                    )
                }
            }
        }

        // Batch Actions Bar when >=1 subscriber is selected
        if (state.selectedIds.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp)
                    .widthIn(max = 680.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(18.dp),
                shadowElevation = 8.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { showBatchRenewalDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("batch_renewal_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Sms, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("تجديد (${state.selectedIds.size})")
                    }
                    OutlinedButton(
                        onClick = { onOpenCampaignForSelected(state.selectedIds) },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("batch_campaign_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Campaign, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("حملة (${state.selectedIds.size})")
                    }
                }
            }
        }
    }

    singleRenewalTarget?.let { target ->
        RenewalMessageDialog(
            title = "إرسال تنبيه تجديد إلى ${target.name}",
            subtitle = target.phoneNormalized ?: target.phoneRaw,
            initialTemplate = state.config.renewalTemplate,
            sampleSubscriber = target,
            recipientCount = 1,
            optedOutCount = if (target.isOptedOut) 1 else 0,
            isSending = state.isSending,
            onDismiss = { singleRenewalTarget = null },
            onConfirmSend = { messageBody ->
                onSendSingleRenewal(target, messageBody)
                singleRenewalTarget = null
            }
        )
    }

    if (showBatchRenewalDialog) {
        val selectedList = state.subscribers.filter { it.id in state.selectedIds }
        val optedOutCount = selectedList.count { it.isOptedOut }
        RenewalMessageDialog(
            title = "إرسال تنبيه تجديد جماعي",
            subtitle = "سيتم الإرسال إلى ${selectedList.size - optedOutCount} مشترك",
            initialTemplate = state.config.renewalTemplate,
            sampleSubscriber = selectedList.firstOrNull(),
            recipientCount = selectedList.size - optedOutCount,
            optedOutCount = optedOutCount,
            isSending = state.isSending,
            onDismiss = { showBatchRenewalDialog = false },
            onConfirmSend = { messageBody ->
                onSendBatchRenewal(messageBody)
                showBatchRenewalDialog = false
            }
        )
    }
}

@Composable
private fun SubscriberStatsGrid(stats: SubscriberStats) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MiniStatPill(
            label = "الإجمالي",
            count = stats.total,
            icon = Icons.Default.People,
            accent = CobaltPrimary,
            modifier = Modifier.weight(1f)
        )
        MiniStatPill(
            label = "نشط",
            count = stats.active,
            icon = Icons.Default.CheckCircle,
            accent = EmeraldVibrant,
            modifier = Modifier.weight(1f)
        )
        MiniStatPill(
            label = "قريب",
            count = stats.expiringSoon,
            icon = Icons.Default.Schedule,
            accent = AmberWarning,
            modifier = Modifier.weight(1f)
        )
        MiniStatPill(
            label = "منتهي",
            count = stats.expired,
            icon = Icons.Default.ErrorOutline,
            accent = CrimsonError,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun MiniStatPill(
    label: String,
    count: Int,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(accent)
            )
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(icon, contentDescription = label, tint = accent, modifier = Modifier.size(18.dp))
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SubscriberCard(
    subscriber: SubscriberInfo,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onSendRenewalClick: () -> Unit,
    onToggleOptOut: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (statusColor, statusLabel) = when (subscriber.status) {
        SubscriptionStatus.ACTIVE -> EmeraldVibrant to "نشط"
        SubscriptionStatus.EXPIRING_SOON -> AmberWarning to "قريب الانتهاء"
        SubscriptionStatus.EXPIRED -> CrimsonError to "منتهي"
        SubscriptionStatus.NO_SUBSCRIPTION -> Color(0xFF64748B) to "بدون اشتراك"
    }

    val daysBadgeText = when {
        subscriber.status == SubscriptionStatus.NO_SUBSCRIPTION -> "لا يوجد اشتراك فعّال"
        subscriber.daysRemaining == null -> "المدة غير محددة"
        subscriber.daysRemaining == 0 -> "ينتهي اليوم"
        subscriber.daysRemaining > 0 -> "متبقي ${subscriber.daysRemaining} يوم"
        else -> "منتهي منذ ${-subscriber.daysRemaining} يوم"
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) CobaltPrimary else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelect() }
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = subscriber.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = subscriber.phoneNormalized ?: subscriber.phoneRaw.ifBlank { "بدون رقم" },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFamily
                            ),
                            color = if (subscriber.phoneNormalized != null) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                CrimsonError
                            }
                        )
                    }
                }

                Surface(
                    color = statusColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f))
                ) {
                    Text(
                        text = statusLabel,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = subscriber.planName,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Text(
                    text = daysBadgeText,
                    style = MaterialTheme.typography.labelLarge,
                    color = statusColor
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "بداية: ${subscriber.startDateFormatted}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "انتهاء: ${subscriber.endDateFormatted}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (subscriber.subscriptionCount > 1) {
                Text(
                    text = "تم اختيار أفضل اشتراك من أصل ${subscriber.subscriptionCount} اشتراكات لهذا الحساب",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            subscriber.smsBlockReason?.let { blockReason ->
                Surface(
                    color = (if (subscriber.isOptedOut) AmberWarning else CrimsonError).copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (subscriber.isOptedOut) Icons.Default.NotificationsOff else Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = if (subscriber.isOptedOut) AmberWarning else CrimsonError,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = blockReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (subscriber.isOptedOut) AmberWarning else CrimsonError
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onToggleOptOut,
                    enabled = subscriber.hasValidPhone,
                    modifier = Modifier.height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.NotificationsOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (subscriber.isOptedOut) "السماح بالرسائل" else "إيقاف التسويق",
                        style = MaterialTheme.typography.labelMedium
                    )
                }

                Button(
                    onClick = onSendRenewalClick,
                    enabled = subscriber.canReceiveSms,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("send_renewal_button_${subscriber.id}"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("رسالة تجديد", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun RenewalMessageDialog(
    title: String,
    subtitle: String,
    initialTemplate: String,
    sampleSubscriber: SubscriberInfo?,
    recipientCount: Int,
    optedOutCount: Int,
    isSending: Boolean,
    onDismiss: () -> Unit,
    onConfirmSend: (String) -> Unit
) {
    var template by remember { mutableStateOf(initialTemplate) }
    val preview = remember(template, sampleSubscriber) {
        if (sampleSubscriber != null) {
            SubscriptionDateParser.renderSubscriberMessage(template, sampleSubscriber)
        } else {
            template
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                if (optedOutCount > 0) {
                    Text(
                        text = "تنبيه: سيتم استبعاد $optedOutCount مشترك لطلبهم عدم استقبال الرسائل.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberWarning
                    )
                }
                OutlinedTextField(
                    value = template,
                    onValueChange = { template = it },
                    label = { Text("نص رسالة التجديد (يدعم {name} و {plan} و {days})") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = "معاينة: $preview",
                        modifier = Modifier.padding(10.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmSend(template) },
                enabled = !isSending && recipientCount > 0 && template.isNotBlank(),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("confirm_renewal_send_button")
            ) {
                Text("إرسال الآن عبر الشريحة")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("إلغاء")
            }
        }
    )
}
