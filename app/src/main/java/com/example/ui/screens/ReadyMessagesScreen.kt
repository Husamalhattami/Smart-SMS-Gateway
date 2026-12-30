package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.remote.MessageTemplatesClient
import com.example.data.remote.SubscriberInfo
import com.example.data.templates.ReadyMessageCatalog
import com.example.data.templates.ReadyMessageTemplate
import com.example.data.templates.ReadyTemplateCategory
import com.example.ui.ReadyMessagesUiState
import com.example.ui.ReadyRecipientMode
import com.example.ui.ReadySendPhase
import com.example.ui.ReadySendStatus
import com.example.ui.theme.GatewayAmber
import com.example.ui.theme.GatewayBlue
import com.example.ui.theme.GatewayCoral
import com.example.ui.theme.GatewayPurple
import com.example.ui.theme.GatewayPurpleBright
import com.example.ui.theme.GatewayTeal
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.NavyBorder
import com.example.ui.theme.NavyCard
import com.example.ui.theme.NavySurfaceInner
import com.example.util.PhoneNormalizationResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ReadyMessagesScreen(
    state: ReadyMessagesUiState,
    subscribers: List<SubscriberInfo>,
    onCategorySelected: (ReadyTemplateCategory) -> Unit,
    onSearchChanged: (String) -> Unit,
    onTemplateSelected: (ReadyMessageTemplate) -> Unit,
    onVariableChanged: (String, String) -> Unit,
    onMessageTextChanged: (String) -> Unit,
    onResetMessageText: () -> Unit,
    onRecipientModeChanged: (ReadyRecipientMode) -> Unit,
    onSubscriberSelected: (SubscriberInfo) -> Unit,
    onClearSubscriber: () -> Unit,
    onManualNameChanged: (String) -> Unit,
    onManualPhoneChanged: (String) -> Unit,
    onRequestSendSmsPermission: () -> Unit,
    onRequestSend: () -> Unit,
    onDismissConfirmDialog: () -> Unit,
    onConfirmSend: () -> Unit,
    onDismissStatusBanner: () -> Unit,
    onRefreshTemplates: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val cardColor = if (isDark) NavyCard else MaterialTheme.colorScheme.surface
    val innerColor = if (isDark) NavySurfaceInner else MaterialTheme.colorScheme.surfaceVariant
    val borderColor = if (isDark) NavyBorder else MaterialTheme.colorScheme.outline
    var showSubscriberPicker by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                ReadyMessagesHeaderCard(
                    simLabel = state.selectedSimLabel,
                    templateCount = state.allTemplates.size,
                    isLoading = state.isLoadingTemplates,
                    onRefresh = onRefreshTemplates,
                    cardColor = cardColor,
                    innerColor = innerColor,
                    borderColor = borderColor
                )
            }

            state.latestSendStatus?.let { status ->
                item {
                    ReadySendStatusBanner(
                        status = status,
                        cardColor = cardColor,
                        borderColor = borderColor,
                        onDismiss = onDismissStatusBanner
                    )
                }
            }

            if (!state.hasSendSmsPermission) {
                item {
                    PermissionMissingBanner(
                        onGrantClick = onRequestSendSmsPermission
                    )
                }
            }

            // Search box
            item {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onSearchChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("templates_search_input"),
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = "ابحث في قوالب الرسائل…",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "بحث",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    trailingIcon = {
                        if (state.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChanged("") }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "مسح البحث"
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = innerColor,
                        unfocusedContainerColor = innerColor,
                        focusedBorderColor = GatewayPurpleBright,
                        unfocusedBorderColor = borderColor
                    )
                )
            }

            // Category chips
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(ReadyTemplateCategory.entries) { category ->
                        val selected = state.selectedCategory == category
                        CategoryFilterPill(
                            label = category.labelArabic,
                            selected = selected,
                            containerColor = cardColor,
                            borderColor = borderColor,
                            onClick = { onCategorySelected(category) },
                            testTag = "template_category_${category.name.lowercase()}"
                        )
                    }
                }
            }

            // Templates section header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "مكتبة القوالب (${state.templates.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        color = innerColor,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, borderColor)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "معتمدة من Supabase (للقراءة فقط)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (state.isLoadingTemplates) {
                item {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("templates_loading_banner"),
                        color = cardColor,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, borderColor)
                    ) {
                        Row(
                            modifier = Modifier.padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = GatewayPurpleBright
                            )
                            Text(
                                text = "جاري تحميل القوالب المعتمدة من Supabase…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            } else if (state.templatesError != null) {
                item {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("templates_error_banner"),
                        color = GatewayCoral.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, GatewayCoral.copy(alpha = 0.5f))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = GatewayCoral,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "تعذر تحميل القوالب المعتمدة",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = GatewayCoral
                                    )
                                    Text(
                                        text = state.templatesError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "تم إيقاف الإرسال احترازياً ولن يتم استخدام أي قوالب محلية بديلة.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = onRefreshTemplates,
                                modifier = Modifier.testTag("retry_templates_button"),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, GatewayCoral.copy(alpha = 0.6f))
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    tint = GatewayCoral,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("إعادة المحاولة", color = GatewayCoral, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            } else if (state.templates.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = cardColor,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, borderColor)
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = "لا توجد قوالب مطابقة للبحث",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "جرّب تغيير كلمة البحث أو اختيار تصنيف آخر.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(state.templates, key = { it.id }) { template ->
                    TemplateCatalogCard(
                        template = template,
                        selected = state.selectedTemplate?.id == template.id,
                        cardColor = cardColor,
                        borderColor = borderColor,
                        onClick = { onTemplateSelected(template) }
                    )
                }
            }

            // Selected template preview & dynamic variables card
            item {
                TemplateEditorCard(
                    state = state,
                    cardColor = cardColor,
                    innerColor = innerColor,
                    borderColor = borderColor,
                    onVariableChanged = onVariableChanged,
                    onMessageTextChanged = onMessageTextChanged,
                    onResetMessageText = onResetMessageText
                )
            }

            // Single recipient selector card
            item {
                SingleRecipientCard(
                    state = state,
                    subscribersCount = subscribers.size,
                    cardColor = cardColor,
                    innerColor = innerColor,
                    borderColor = borderColor,
                    onRecipientModeChanged = onRecipientModeChanged,
                    onOpenSubscriberPicker = { showSubscriberPicker = true },
                    onClearSubscriber = onClearSubscriber,
                    onManualNameChanged = onManualNameChanged,
                    onManualPhoneChanged = onManualPhoneChanged
                )
            }

            // Validation error
            state.validationError?.let { error ->
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = GatewayCoral.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, GatewayCoral.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = GatewayCoral,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // Primary Send button
            item {
                Button(
                    onClick = onRequestSend,
                    enabled = state.canInitiateSend,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("send_ready_message_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GatewayPurple,
                        contentColor = Color.White,
                        disabledContainerColor = borderColor,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) {
                    if (state.isSending) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "جاري الإرسال…",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "إرسال الرسالة",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "يتم إرسال رسالة واحدة فقط لكل عملية عبر الشريحة المختارة دون خلطها برسائل OTP.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            // Recent session manual sends
            if (state.recentHistory.isNotEmpty()) {
                item {
                    RecentManualHistoryCard(
                        history = state.recentHistory.take(5),
                        cardColor = cardColor,
                        innerColor = innerColor,
                        borderColor = borderColor
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }

    if (showSubscriberPicker) {
        SingleSubscriberPickerDialog(
            subscribers = subscribers,
            selectedId = state.selectedSubscriber?.id,
            cardColor = cardColor,
            innerColor = innerColor,
            borderColor = borderColor,
            onDismiss = { showSubscriberPicker = false },
            onSelect = { subscriber ->
                onSubscriberSelected(subscriber)
                showSubscriberPicker = false
            }
        )
    }

    if (state.showConfirmDialog) {
        ConfirmReadyMessageDialog(
            state = state,
            onDismiss = onDismissConfirmDialog,
            onConfirm = onConfirmSend
        )
    }
}

@Composable
private fun ReadyMessagesHeaderCard(
    simLabel: String,
    templateCount: Int,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    cardColor: Color,
    innerColor: Color,
    borderColor: Color
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = cardColor,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        color = GatewayPurple.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, GatewayPurple.copy(alpha = 0.4f)),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = null,
                                tint = GatewayPurpleBright,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "الرسائل الجاهزة",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isLoading) {
                                "جاري جلب القوالب من قاعدة البيانات…"
                            } else {
                                "$templateCount قالباً معتمداً من قاعدة البيانات"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !isLoading,
                    modifier = Modifier.testTag("refresh_templates_button")
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = GatewayPurpleBright
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "تحديث القوالب من قاعدة البيانات",
                            tint = GatewayPurpleBright
                        )
                    }
                }
            }
            Surface(
                color = innerColor,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, borderColor)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SimCard,
                        contentDescription = null,
                        tint = GatewayTeal,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "الشريحة النشطة: $simLabel",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryFilterPill(
    label: String,
    selected: Boolean,
    containerColor: Color,
    borderColor: Color,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = if (selected) GatewayPurple else containerColor,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, if (selected) GatewayPurpleBright else borderColor)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            maxLines = 1
        )
    }
}

@Composable
private fun TemplateCatalogCard(
    template: ReadyMessageTemplate,
    selected: Boolean,
    cardColor: Color,
    borderColor: Color,
    onClick: () -> Unit
) {
    val badgeColor = categoryAccentColor(template.category)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("template_card_${template.id}"),
        color = if (selected) GatewayPurple.copy(alpha = 0.14f) else cardColor,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) GatewayPurpleBright else borderColor
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        color = badgeColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = template.category.labelArabic,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Text(
                        text = template.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "محدد",
                        tint = GatewayPurpleBright,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                text = template.body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (template.placeholders.isNotEmpty()) {
                Text(
                    text = "المتغيرات: " + template.placeholders.joinToString(" • ") { "{$it}" },
                    style = MaterialTheme.typography.labelSmall,
                    color = GatewayTeal
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = template.id,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFamily
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                val channelColor = if (template.isSmsAllowed) GatewayTeal else GatewayCoral
                val channelLabel = "القناة: ${MessageTemplatesClient.channelBadgeArabic(template.channel)}"
                Surface(
                    color = channelColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, channelColor.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = channelLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = channelColor,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TemplateEditorCard(
    state: ReadyMessagesUiState,
    cardColor: Color,
    innerColor: Color,
    borderColor: Color,
    onVariableChanged: (String, String) -> Unit,
    onMessageTextChanged: (String) -> Unit,
    onResetMessageText: () -> Unit
) {
    val template = state.selectedTemplate
    if (template == null) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = cardColor,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, borderColor)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp)
                )
                Text(
                    text = if (state.isLoadingTemplates) {
                        "بانتظار تحميل القوالب من قاعدة البيانات…"
                    } else if (state.templatesError != null) {
                        "لا يوجد قالب متاح حالياً بسبب تعذر الاتصال بقاعدة البيانات"
                    } else {
                        "اختر قالباً معتمداً من القائمة أعلاه لمعاينته وتعبئة متغيراته"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }
    val badgeColor = categoryAccentColor(template.category)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = cardColor,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "معاينة وتخصيص الرسالة",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${template.name} (${template.id})",
                        style = MaterialTheme.typography.bodySmall,
                        color = badgeColor,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (state.isMessageManuallyEdited) {
                    TextButton(
                        onClick = onResetMessageText,
                        modifier = Modifier.testTag("reset_template_text_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("استعادة", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (!template.isSmsAllowed) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("channel_blocked_warning"),
                    color = GatewayCoral.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GatewayCoral.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = GatewayCoral,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "هذا القالب مخصّص لقناة أخرى (${template.channel.ifBlank { "غير محددة" }}) ولا يُسمح بإرساله عبر SMS.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Dynamic variable fields
            if (template.placeholders.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "حقول المتغيرات",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    template.placeholders.forEach { key ->
                        val def = ReadyMessageCatalog.getVariableDefinition(key)
                        val requirementTag = when {
                            template.isRequiredVariable(key) -> " • مطلوب"
                            template.isOptionalVariable(key) -> " • اختياري"
                            else -> ""
                        }
                        OutlinedTextField(
                            value = state.variableValues[key].orEmpty(),
                            onValueChange = { onVariableChanged(key, it) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("template_var_$key"),
                            singleLine = true,
                            label = { Text("${def.labelArabic} ({$key})$requirementTag") },
                            placeholder = { Text(def.hintArabic) },
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = innerColor,
                                unfocusedContainerColor = innerColor,
                                focusedBorderColor = GatewayTeal,
                                unfocusedBorderColor = borderColor
                            )
                        )
                    }
                }
            }

            // Editable one-time message text
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.EditNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (state.isMessageManuallyEdited) {
                                "نص مخصص لهذه العملية فقط"
                            } else {
                                "نص الرسالة (يمكن تعديله لمرة واحدة)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "${state.editableMessageText.length} حرف • ${state.smsSegmentCount} جزء",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = state.editableMessageText,
                    onValueChange = onMessageTextChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 104.dp)
                        .testTag("ready_message_body_input"),
                    minLines = 3,
                    maxLines = 8,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = innerColor,
                        unfocusedContainerColor = innerColor,
                        focusedBorderColor = GatewayPurpleBright,
                        unfocusedBorderColor = borderColor
                    )
                )

                if (state.isMessageManuallyEdited) {
                    Text(
                        text = "ملاحظة: التعديل هنا مؤقت لهذه الرسالة فقط ولا يغيّر القالب الأصلي في المكتبة.",
                        style = MaterialTheme.typography.labelSmall,
                        color = GatewayTeal
                    )
                }
            }

            if (state.unfilledPlaceholders.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("unfilled_variables_warning"),
                    color = GatewayAmber.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GatewayAmber.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = GatewayAmber,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "متغيرات ناقصة تمنع الإرسال:",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = GatewayAmber
                            )
                            Text(
                                text = state.missingVariablesArabicLabels.joinToString("، "),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "يرجى تعبئة هذه المتغيرات في الحقول أعلاه قبل الإرسال، أو حذفها من نص الرسالة.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleRecipientCard(
    state: ReadyMessagesUiState,
    subscribersCount: Int,
    cardColor: Color,
    innerColor: Color,
    borderColor: Color,
    onRecipientModeChanged: (ReadyRecipientMode) -> Unit,
    onOpenSubscriberPicker: () -> Unit,
    onClearSubscriber: () -> Unit,
    onManualNameChanged: (String) -> Unit,
    onManualPhoneChanged: (String) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = cardColor,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "المستلم (مستلم واحد فقط)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            // Segmented mode toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(innerColor, RoundedCornerShape(12.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ReadyRecipientMode.entries.forEach { mode ->
                    val selected = state.recipientMode == mode
                    val tag = if (mode == ReadyRecipientMode.SUBSCRIBER) {
                        "recipient_mode_subscriber"
                    } else {
                        "recipient_mode_manual"
                    }
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onRecipientModeChanged(mode) }
                            .testTag(tag),
                        color = if (selected) GatewayPurple else Color.Transparent,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = mode.labelArabic,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            when (state.recipientMode) {
                ReadyRecipientMode.SUBSCRIBER -> {
                    val selected = state.selectedSubscriber
                    if (selected == null) {
                        OutlinedButton(
                            onClick = onOpenSubscriberPicker,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .testTag("pick_subscriber_button"),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, borderColor)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PersonSearch,
                                contentDescription = null,
                                tint = GatewayPurpleBright
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (subscribersCount > 0) {
                                    "اختر مشتركاً واحداً من القائمة ($subscribersCount)"
                                } else {
                                    "قائمة المشتركين فارغة حالياً"
                                },
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    } else {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = innerColor,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, GatewayTeal.copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Surface(
                                        color = GatewayTeal.copy(alpha = 0.16f),
                                        shape = CircleShape,
                                        modifier = Modifier.size(38.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.Person,
                                                contentDescription = null,
                                                tint = GatewayTeal,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                    Column {
                                        Text(
                                            text = selected.name.ifBlank { "مشترك" },
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                            Text(
                                                text = selected.phoneNormalized ?: selected.phoneRaw,
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontFamily = JetBrainsMonoFamily
                                                ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (selected.planName.isNotBlank()) {
                                            Text(
                                                text = "الباقة: ${selected.planName}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = GatewayTeal
                                            )
                                        }
                                    }
                                }
                                Row {
                                    TextButton(
                                        onClick = onOpenSubscriberPicker,
                                        modifier = Modifier.testTag("change_subscriber_button")
                                    ) {
                                        Text("تغيير")
                                    }
                                    IconButton(onClick = onClearSubscriber) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "إزالة المستلم"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                ReadyRecipientMode.MANUAL -> {
                    OutlinedTextField(
                        value = state.manualRecipientName,
                        onValueChange = onManualNameChanged,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_name_input"),
                        singleLine = true,
                        label = { Text("اسم المستلم (اختياري)") },
                        leadingIcon = {
                            Icon(imageVector = Icons.Default.Person, contentDescription = null)
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = innerColor,
                            unfocusedContainerColor = innerColor,
                            focusedBorderColor = GatewayPurpleBright,
                            unfocusedBorderColor = borderColor
                        )
                    )
                    OutlinedTextField(
                        value = state.manualPhoneInput,
                        onValueChange = onManualPhoneChanged,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_phone_input"),
                        singleLine = true,
                        label = { Text("رقم الهاتف") },
                        placeholder = { Text("77xxxxxxx أو +96777xxxxxxx") },
                        leadingIcon = {
                            Icon(imageVector = Icons.Default.Phone, contentDescription = null)
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = JetBrainsMonoFamily
                        ),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = innerColor,
                            unfocusedContainerColor = innerColor,
                            focusedBorderColor = GatewayPurpleBright,
                            unfocusedBorderColor = borderColor
                        )
                    )
                    val phoneCheck = state.resolvedRecipientPhoneResult
                    if (phoneCheck != null) {
                        when (phoneCheck) {
                            is PhoneNormalizationResult.Valid -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = GatewayTeal,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(
                                            text = phoneCheck.e164,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFamily
                                            ),
                                            color = GatewayTeal
                                        )
                                    }
                                    Text(
                                        text = "رقم صالح",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GatewayTeal
                                    )
                                }
                            }
                            is PhoneNormalizationResult.Invalid -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = GatewayCoral,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = phoneCheck.reasonArabic,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GatewayCoral
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Clear summary before sending
            val validResult = state.resolvedRecipientPhoneResult as? PhoneNormalizationResult.Valid
            if (validResult != null) {
                HorizontalDivider(color = borderColor.copy(alpha = 0.7f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "سيتم الإرسال إلى: ${state.resolvedRecipientName.ifBlank { "مستلم محدد" }}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = validResult.e164,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFamily
                            ),
                            color = GatewayTeal
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionMissingBanner(onGrantClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = GatewayAmber.copy(alpha = 0.14f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, GatewayAmber.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = GatewayAmber
                )
                Text(
                    text = "صلاحية إرسال الرسائل (SEND_SMS) مطلوبة قبل الإرسال.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            TextButton(
                onClick = onGrantClick,
                modifier = Modifier.testTag("grant_sms_permission_ready_button")
            ) {
                Text("منح", color = GatewayAmber, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ReadySendStatusBanner(
    status: ReadySendStatus,
    cardColor: Color,
    borderColor: Color,
    onDismiss: () -> Unit
) {
    val (accent, icon) = when (status.phase) {
        ReadySendPhase.DELIVERED -> GatewayTeal to Icons.Default.CheckCircle
        ReadySendPhase.CARRIER_ACCEPTED -> GatewayBlue to Icons.Default.HourglassTop
        ReadySendPhase.MODEM_ACCEPTED -> GatewayAmber to Icons.Default.HourglassTop
        ReadySendPhase.DELIVERY_INCOMPLETE -> GatewayAmber to Icons.Default.WarningAmber
        ReadySendPhase.SUBMITTING -> GatewayPurpleBright to Icons.Default.HourglassTop
        ReadySendPhase.FAILED -> GatewayCoral to Icons.Default.ErrorOutline
        ReadySendPhase.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant to Icons.Default.Description
    }
    val timeStr = remember(status.timestampMillis) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(status.timestampMillis))
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ready_send_status_banner"),
        color = cardColor,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.2.dp, accent.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = status.phase.labelArabic,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = status.recipientName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = "${status.recipientPhone} • $timeStr",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFamily
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "إغلاق التنبيه",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = status.detailArabic,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (status.totalParts > 1) {
                Text(
                    text = "الأجزاء: سُلّم ${status.deliveredOkParts.size}/${status.totalParts} • قُبلت من الشبكة ${status.sentOkParts.size}/${status.totalParts}" +
                        if (status.sentFailedParts.isNotEmpty() || status.deliveredFailedParts.isNotEmpty()) {
                            " • فشل/غير مؤكد ${(status.sentFailedParts + status.deliveredFailedParts).size}"
                        } else {
                            ""
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.SemiBold
                )
            }
            HorizontalDivider(color = borderColor.copy(alpha = 0.5f))
            Text(
                text = status.messageText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RecentManualHistoryCard(
    history: List<ReadySendStatus>,
    cardColor: Color,
    innerColor: Color,
    borderColor: Color
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = cardColor,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "آخر الرسائل الجاهزة في هذه الجلسة (${history.size})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
            history.forEach { item ->
                val color = when (item.phase) {
                    ReadySendPhase.DELIVERED -> GatewayTeal
                    ReadySendPhase.CARRIER_ACCEPTED -> GatewayBlue
                    ReadySendPhase.MODEM_ACCEPTED, ReadySendPhase.SUBMITTING, ReadySendPhase.DELIVERY_INCOMPLETE -> GatewayAmber
                    ReadySendPhase.FAILED -> GatewayCoral
                    ReadySendPhase.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = innerColor,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, borderColor.copy(alpha = 0.7f))
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${item.recipientName} • ${item.templateName}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = item.recipientPhone,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFamily
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Surface(
                            color = color.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = item.phase.labelArabic,
                                style = MaterialTheme.typography.labelSmall,
                                color = color,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleSubscriberPickerDialog(
    subscribers: List<SubscriberInfo>,
    selectedId: String?,
    cardColor: Color,
    innerColor: Color,
    borderColor: Color,
    onDismiss: () -> Unit,
    onSelect: (SubscriberInfo) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(subscribers, query) {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) subscribers
        else subscribers.filter {
            it.name.lowercase().contains(clean) ||
                it.phoneRaw.lowercase().contains(clean) ||
                (it.phoneNormalized?.lowercase()?.contains(clean) == true) ||
                it.planName.lowercase().contains(clean)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = cardColor,
        title = {
            Text(
                text = "اختر مستلماً واحداً",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("subscriber_picker_search"),
                    singleLine = true,
                    placeholder = { Text("ابحث بالاسم أو الرقم…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = innerColor,
                        unfocusedContainerColor = innerColor,
                        focusedBorderColor = GatewayPurpleBright,
                        unfocusedBorderColor = borderColor
                    )
                )
                if (filtered.isEmpty()) {
                    Text(
                        text = "لا يوجد مشتركون مطابقون.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filtered, key = { it.id }) { sub ->
                            val isValid = sub.hasValidPhone
                            val isSelected = sub.id == selectedId
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = isValid) { onSelect(sub) }
                                    .testTag("subscriber_pick_item_${sub.id}"),
                                color = if (isSelected) GatewayPurple.copy(alpha = 0.16f) else innerColor,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) GatewayPurpleBright else borderColor
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = sub.name.ifBlank { "مشترك" },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isValid) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(
                                            text = sub.phoneNormalized ?: sub.phoneRaw.ifBlank { "بدون رقم" },
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFamily
                                            ),
                                            color = if (isValid) GatewayTeal else GatewayCoral
                                        )
                                    }
                                    if (!isValid) {
                                        Text(
                                            text = sub.smsBlockReason ?: "رقم غير صالح للإرسال",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = GatewayCoral
                                        )
                                    } else if (sub.planName.isNotBlank()) {
                                        Text(
                                            text = sub.planName,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("إغلاق")
            }
        }
    )
}

@Composable
private fun ConfirmReadyMessageDialog(
    state: ReadyMessagesUiState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val validPhone = (state.resolvedRecipientPhoneResult as? PhoneNormalizationResult.Valid)?.e164
        ?: state.resolvedRecipientPhoneRaw

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "تأكيد إرسال الرسالة",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ConfirmRow(
                    "القالب",
                    state.selectedTemplate?.let { "${it.name} (${it.id})" } ?: "غير محدد"
                )
                ConfirmRow("المستلم", state.resolvedRecipientName.ifBlank { "مستلم محدد" })
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "رقم الهاتف",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = validPhone,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = JetBrainsMonoFamily
                            ),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                ConfirmRow("الشريحة", state.selectedSimLabel)
                ConfirmRow("الأجزاء المقدّرة", "${state.smsSegmentCount} جزء")
                HorizontalDivider()
                Text(
                    text = "النص النهائي للرسالة:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = state.editableMessageText,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
                if (state.unfilledPlaceholders.isNotEmpty()) {
                    Text(
                        text = state.missingVariablesErrorArabic.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = GatewayCoral
                    )
                }
                Text(
                    text = "سيتم إرسال رسالة SMS واحدة فقط الآن عبر شريحة SIM المختارة.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !state.isSending &&
                    state.selectedTemplate != null &&
                    state.isSelectedTemplateSmsAllowed &&
                    state.unfilledPlaceholders.isEmpty() &&
                    com.example.util.PhoneNumberNormalizer.normalizeMessageFormatting(state.editableMessageText).isNotEmpty(),
                modifier = Modifier.testTag("confirm_send_ready_message_button"),
                colors = ButtonDefaults.buttonColors(containerColor = GatewayPurple)
            ) {
                Text("تأكيد الإرسال", color = Color.White, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
private fun ConfirmRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun categoryAccentColor(category: ReadyTemplateCategory): Color = when (category) {
    ReadyTemplateCategory.WELCOME -> GatewayTeal
    ReadyTemplateCategory.SUBSCRIPTIONS -> GatewayBlue
    ReadyTemplateCategory.PAYMENTS -> GatewayAmber
    ReadyTemplateCategory.REWARDS -> GatewayPurpleBright
    ReadyTemplateCategory.GENERAL -> GatewayCoral
    ReadyTemplateCategory.ALL -> GatewayPurpleBright
}
