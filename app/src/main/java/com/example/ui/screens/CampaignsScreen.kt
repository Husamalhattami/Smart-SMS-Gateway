package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Preview
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.local.CampaignCategory
import com.example.data.local.CampaignSummaryRow
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.remote.SubscriptionDateParser
import com.example.ui.CampaignAudience
import com.example.ui.SubscribersUiState
import com.example.ui.SubscribersViewModel
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.EmeraldVibrant
import com.example.ui.theme.JetBrainsMonoFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CampaignsScreen(
    state: SubscribersUiState,
    preselectedSubscriberIds: Set<String>,
    onConsumePreselection: () -> Unit,
    onLaunchCampaign: (
        title: String,
        category: CampaignCategory,
        messageBody: String,
        audience: CampaignAudience,
        customIds: Set<String>,
        campaignKey: String?
    ) -> Unit,
    onOpenCampaignDetails: (String) -> Unit,
    onCloseCampaignDetails: () -> Unit,
    onRetryMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var subTab by remember { mutableIntStateOf(0) } // 0 = Compose, 1 = History & Logs
    var title by remember { mutableStateOf("") }
    var campaignKey by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(CampaignCategory.OFFER) }
    var audience by remember { mutableStateOf(CampaignAudience.ACTIVE_ONLY) }
    var messageBody by remember { mutableStateOf("") }
    var customSelectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showCustomPickerDialog by remember { mutableStateOf(false) }
    var showPreviewConfirmDialog by remember { mutableStateOf(false) }

    LaunchedEffect(preselectedSubscriberIds) {
        if (preselectedSubscriberIds.isNotEmpty()) {
            subTab = 0
            audience = CampaignAudience.CUSTOM
            customSelectedIds = preselectedSubscriberIds
            onConsumePreselection()
        }
    }

    val audienceEstimate = remember(state.subscribers, audience, customSelectedIds) {
        SubscribersViewModel.estimateAudience(state.subscribers, audience, customSelectedIds)
    }

    val activeSimLabel = state.sims
        .firstOrNull { it.subscriptionId == state.config.selectedSubscriptionId }
        ?.formattedTitle ?: "الشريحة الافتراضية"

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                .padding(top = 12.dp, bottom = 8.dp)
        ) {
            SegmentedButton(
                selected = subTab == 0,
                onClick = { subTab = 0 },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                modifier = Modifier.testTag("campaigns_compose_tab"),
                icon = { Icon(Icons.Default.Campaign, contentDescription = null, modifier = Modifier.size(18.dp)) }
            ) {
                Text("إنشاء حملة جديدة")
            }
            SegmentedButton(
                selected = subTab == 1,
                onClick = { subTab = 1 },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                modifier = Modifier.testTag("campaigns_history_tab"),
                icon = { Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(18.dp)) }
            ) {
                Text("الحملات والسجل (${state.campaigns.size})")
            }
        }

        if (subTab == 0) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.size(36.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    color = CobaltPrimary.copy(alpha = 0.12f)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.Campaign,
                                            contentDescription = null,
                                            tint = CobaltPrimary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "تفاصيل الحملة التسويقية",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            OutlinedTextField(
                                value = title,
                                onValueChange = { title = it },
                                label = { Text("عنوان الحملة (للتوثيق في السجل)") },
                                placeholder = { Text("مثال: عرض خصم 20% على الباقة السنوية") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("campaign_title_input")
                            )

                            OutlinedTextField(
                                value = campaignKey,
                                onValueChange = { campaignKey = it },
                                label = { Text("معرّف الحملة الموحد (اختياري لمنع التكرار عبر الأجهزة)") },
                                placeholder = { Text("مثال: summer-offer-2026") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Text(
                                text = "نوع الحملة",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CampaignCategory.entries.forEach { cat ->
                                    FilterChip(
                                        selected = category == cat,
                                        onClick = { category = cat },
                                        label = { Text(cat.labelArabic) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = CobaltPrimary.copy(alpha = 0.14f),
                                            selectedLabelColor = CobaltPrimary
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = category == cat,
                                            selectedBorderColor = CobaltPrimary.copy(alpha = 0.5f),
                                            borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                                        ),
                                        modifier = Modifier.height(48.dp)
                                    )
                                }
                            }

                            Text(
                                text = "الفئة المستهدفة",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CampaignAudience.entries.forEach { aud ->
                                    FilterChip(
                                        selected = audience == aud,
                                        onClick = {
                                            audience = aud
                                            if (aud == CampaignAudience.CUSTOM) {
                                                showCustomPickerDialog = true
                                            }
                                        },
                                        label = { Text(aud.labelArabic) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = CobaltPrimary.copy(alpha = 0.14f),
                                            selectedLabelColor = CobaltPrimary
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = audience == aud,
                                            selectedBorderColor = CobaltPrimary.copy(alpha = 0.5f),
                                            borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                                        ),
                                        modifier = Modifier.height(48.dp)
                                    )
                                }
                            }

                            if (audience == CampaignAudience.CUSTOM) {
                                OutlinedButton(
                                    onClick = { showCustomPickerDialog = true },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.People, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("اختيار المشتركين يدوياً (${customSelectedIds.size} محدد)")
                                }
                            }

                            OutlinedTextField(
                                value = messageBody,
                                onValueChange = { messageBody = it },
                                label = { Text("نص الرسالة التسويقية") },
                                placeholder = { Text("مرحباً {name}، استمتع بخصم خاص على باقات حساب العامل الذكي...") },
                                minLines = 4,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("campaign_message_input")
                            )

                            // Quick placeholder insertion chips
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "متغيرات:",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                listOf(
                                    "{name}" to "الاسم",
                                    "{plan}" to "الباقة",
                                    "{end_date}" to "تاريخ الانتهاء",
                                    "{days}" to "الأيام المتبقية"
                                ).forEach { (token, label) ->
                                    OutlinedButton(
                                        onClick = { messageBody = "$messageBody $token".trimStart() },
                                        modifier = Modifier.height(48.dp),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text("+ $label", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }

                            val charCount = messageBody.length
                            val segmentNote = if (messageBody.all { it.code < 128 }) {
                                "${(charCount / 160) + 1} رسالة (إنجليزي)"
                            } else {
                                "${(charCount / 70) + 1} رسالة (عربي — 70 حرف لكل جزء)"
                            }
                            Text(
                                text = "عدد الأحرف: $charCount ($segmentNote)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Audience Estimate Summary Card
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "ملخص المستلمين المتوقعين",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "إجمالي المطابقين للفئة: ${audienceEstimate.matchingCount} • المستلمون الفعليون: ${audienceEstimate.validDeliverableCount}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (audienceEstimate.optedOutCount > 0) {
                                Text(
                                    text = "تم استبعاد ${audienceEstimate.optedOutCount} مشترك احتراماً لطلبهم عدم استقبال الرسائل التسويقية.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmberWarning
                                )
                            }
                            if (audienceEstimate.invalidOrDuplicateCount > 0) {
                                Text(
                                    text = "تم استبعاد ${audienceEstimate.invalidOrDuplicateCount} سجل (رقم غير صالح أو مكرر).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Button(
                                onClick = { showPreviewConfirmDialog = true },
                                enabled = title.isNotBlank() &&
                                    messageBody.isNotBlank() &&
                                    audienceEstimate.validDeliverableCount > 0 &&
                                    !state.isSending,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("campaign_preview_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Default.Preview, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("معاينة وتأكيد الإرسال (${audienceEstimate.validDeliverableCount})")
                            }
                        }
                    }
                }
            }
        } else {
            // History & Recipient Logs Tab
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (state.campaigns.isEmpty() && state.marketingLogs.isEmpty()) {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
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
                                            Icons.Default.History,
                                            contentDescription = null,
                                            tint = CobaltPrimary,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                }
                                Text("لا توجد حملات أو رسائل تجديد مرسلة بعد", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "ستظهر هنا كل الحملات التسويقية وتنبيهات التجديد مع عدد المستلمين وحالة كل رسالة.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    if (state.campaigns.isNotEmpty()) {
                        item {
                            Text(
                                text = "الحملات السابقة (${state.campaigns.size})",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        items(state.campaigns, key = { it.id }) { camp ->
                            CampaignHistoryCard(
                                campaign = camp,
                                onViewRecipients = { onOpenCampaignDetails(camp.id) }
                            )
                        }
                    }

                    if (state.marketingLogs.isNotEmpty()) {
                        item {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "سجل الرسائل التفصيلي (${state.marketingLogs.size})",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        items(state.marketingLogs, key = { it.id }) { log ->
                            CampaignRecipientLogCard(
                                log = log,
                                onRetry = onRetryMessage
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCustomPickerDialog) {
        CustomSubscriberPickerDialog(
            subscribers = state.subscribers,
            initialSelected = customSelectedIds,
            onDismiss = { showCustomPickerDialog = false },
            onConfirm = { picked ->
                customSelectedIds = picked
                showCustomPickerDialog = false
            }
        )
    }

    if (showPreviewConfirmDialog) {
        val targets = SubscribersViewModel.resolveAudienceSubscribers(
            state.subscribers, audience, customSelectedIds
        )
        val sampleSub = targets.firstOrNull { !it.isOptedOut && it.phoneNormalized != null }
        val sampleRendered = if (sampleSub != null) {
            SubscriptionDateParser.renderSubscriberMessage(messageBody, sampleSub)
        } else messageBody

        AlertDialog(
            onDismissRequest = { showPreviewConfirmDialog = false },
            title = { Text("تأكيد بدء الحملة", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("عنوان الحملة: $title", style = MaterialTheme.typography.titleSmall)
                    Text("الشريحة المستخدمة: $activeSimLabel", style = MaterialTheme.typography.bodySmall)
                    Text(
                        text = "سيتم إرسال الرسالة إلى ${audienceEstimate.validDeliverableCount} مشترك دون تكرار.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("معاينة نص الرسالة:", style = MaterialTheme.typography.labelSmall)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(sampleRendered, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onLaunchCampaign(
                            title,
                            category,
                            messageBody,
                            audience,
                            customSelectedIds,
                            campaignKey.takeIf { it.isNotBlank() }
                        )
                        showPreviewConfirmDialog = false
                        title = ""
                        campaignKey = ""
                        messageBody = ""
                        subTab = 1
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("confirm_launch_campaign_button")
                ) {
                    Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("تأكيد وإرسال")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showPreviewConfirmDialog = false },
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("تعديل")
                }
            }
        )
    }

    if (state.selectedCampaignId != null) {
        val campaignTitle = state.campaigns.firstOrNull { it.id == state.selectedCampaignId }?.title
            ?: "تفاصيل الحملة"
        AlertDialog(
            onDismissRequest = onCloseCampaignDetails,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(campaignTitle, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = onCloseCampaignDetails) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }
            },
            text = {
                LazyColumn(
                    modifier = Modifier.height(340.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.selectedCampaignLogs, key = { it.id }) { log ->
                        CampaignRecipientLogCard(log = log, onRetry = onRetryMessage)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onCloseCampaignDetails, modifier = Modifier.height(48.dp)) {
                    Text("إغلاق")
                }
            }
        )
    }
}

@Composable
private fun CampaignHistoryCard(
    campaign: CampaignSummaryRow,
    onViewRecipients: () -> Unit
) {
    val categoryLabel = runCatching {
        CampaignCategory.valueOf(campaign.category).labelArabic
    }.getOrDefault(campaign.category)
    val dateStr = remember(campaign.createdAt) {
        SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale("ar")).format(Date(campaign.createdAt))
    }
    val progress = if (campaign.totalRecipients > 0) {
        campaign.sentCount.toFloat() / campaign.totalRecipients.toFloat()
    } else 0f

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = campaign.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = categoryLabel,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            Text(
                text = campaign.messageBody,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = EmeraldVibrant,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "المستلمون: ${campaign.totalRecipients} • ناجح: ${campaign.sentCount} • فاشل: ${campaign.failedCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = dateStr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OutlinedButton(
                onClick = onViewRecipients,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("عرض المستلمين (${campaign.totalRecipients})")
            }
        }
    }
}

@Composable
private fun CampaignRecipientLogCard(
    log: OtpMessageEntity,
    onRetry: (String) -> Unit
) {
    val (statusLabel, statusColor) = when (log.status) {
        OtpStatus.SENT -> "ناجح" to EmeraldVibrant
        OtpStatus.FAILED -> "فاشل" to CrimsonError
        OtpStatus.PENDING, OtpStatus.SENDING, OtpStatus.RETRY_WAIT -> "قيد الإرسال" to AmberWarning
    }
    val timeStr = remember(log.createdAt) {
        SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale("ar")).format(Date(log.createdAt))
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(statusColor)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = log.recipientName ?: "مستلم",
                        style = MaterialTheme.typography.titleSmall
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = log.phoneNormalized,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    color = statusColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(50)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (log.status == OtpStatus.SENT) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = statusColor, modifier = Modifier.size(14.dp))
                        }
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Text(
                text = log.messageBody,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = timeStr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (log.status == OtpStatus.FAILED) {
                    TextButton(
                        onClick = { onRetry(log.id) },
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("إعادة الإرسال")
                    }
                }
            }

            if (!log.lastError.isNullOrBlank()) {
                Text(
                    text = log.lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = CrimsonError
                )
            }
            }
        }
    }
}

@Composable
private fun CustomSubscriberPickerDialog(
    subscribers: List<com.example.data.remote.SubscriberInfo>,
    initialSelected: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    var picked by remember { mutableStateOf(initialSelected) }
    var search by remember { mutableStateOf("") }
    val list = remember(subscribers, search) {
        if (search.isBlank()) subscribers
        else subscribers.filter {
            it.name.contains(search, true) || it.phoneRaw.contains(search, true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("اختر المشتركين (${picked.size})", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("بحث بالاسم أو الهاتف...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(modifier = Modifier.height(280.dp)) {
                    items(list, key = { it.id }) { sub ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = sub.id in picked,
                                enabled = sub.canReceiveSms,
                                onCheckedChange = { checked ->
                                    picked = if (checked) picked + sub.id else picked - sub.id
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sub.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "${sub.phoneNormalized ?: sub.phoneRaw.ifBlank { "بدون رقم" }} • ${sub.planName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                sub.smsBlockReason?.let { reason ->
                                    Text(
                                        text = reason,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (sub.isOptedOut) AmberWarning else CrimsonError
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(picked) }, modifier = Modifier.height(48.dp)) {
                Text("اعتماد (${picked.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("إلغاء")
            }
        }
    )
}
