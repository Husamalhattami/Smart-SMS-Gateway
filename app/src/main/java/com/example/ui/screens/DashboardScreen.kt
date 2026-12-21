package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.GatewayUiState
import com.example.ui.components.GatewayHeroBanner
import com.example.ui.components.OtpMessageCard
import com.example.ui.components.PermissionsReadinessCard
import com.example.ui.components.StatsBentoRow
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.text.font.FontWeight
import com.example.ui.theme.AmberWarning

@Composable
fun DashboardScreen(
    state: GatewayUiState,
    onToggleGateway: () -> Unit,
    onSyncNow: () -> Unit,
    onOpenTestSmsDialog: () -> Unit,
    onOpenAllLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestSendSms: () -> Unit,
    onRequestPhoneState: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onRetryMessage: (id: String, allowUncertainRetry: Boolean) -> Unit,
    onDeleteMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeSimLabel = state.sims
        .firstOrNull { it.subscriptionId == state.config.selectedSubscriptionId }
        ?.formattedTitle
        ?: if (state.config.selectedSubscriptionId == -1) "الشريحة الافتراضية" else "شريحة #${state.config.selectedSubscriptionId}"

    val recentMessages = state.messages.take(5)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                GatewayHeroBanner(
                    isRunning = state.isServiceRunning,
                    isEnabled = state.config.gatewayEnabled,
                    isSyncing = state.isSyncing,
                    simLabel = activeSimLabel,
                    lastSyncAt = state.config.lastSyncAt,
                    lastSyncError = state.config.lastSyncError,
                    onToggleGateway = onToggleGateway,
                    onSyncNow = onSyncNow,
                    readiness = state.readiness,
                    isConfigured = state.config.supabaseUrl.isNotBlank() && state.hasStoredApiKey,
                    lastSyncWarning = state.config.lastSyncWarning,
                    lastOtpChannel = state.config.lastOtpChannel
                )

                val readinessIssue = state.readiness.offlineReasonArabic
                    ?: state.readiness.smsUnavailableReasonArabic
                if (readinessIssue != null && state.permissions.hasSendSms) {
                    Surface(
                        color = AmberWarning.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.WifiOff,
                                contentDescription = null,
                                tint = AmberWarning,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = readinessIssue,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                PermissionsReadinessCard(
                    permissions = state.permissions,
                    onRequestSendSms = onRequestSendSms,
                    onRequestPhoneState = onRequestPhoneState,
                    onRequestNotifications = onRequestNotifications,
                    onRequestBatteryExemption = onRequestBatteryExemption
                )

                if (state.config.supabaseUrl.isBlank() || !state.hasStoredApiKey) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        ),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "إعداد الاتصال بقاعدة البيانات",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = "أدخل رابط Supabase ومفتاح API لبدء استقبال رموز التحقق.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onOpenSettings,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("go_to_settings_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("الإعدادات")
                            }
                        }
                    }
                }

                StatsBentoRow(counts = state.counts)

                // Quick Real SMS Test Bar
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Send,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column {
                                Text(
                                    text = "التحقق من الشريحة",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "أرسل رمزاً تجريبياً حقيقياً للتأكد من جاهزية الإرسال",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onOpenTestSmsDialog,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("open_test_sms_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("اختبار إرسال")
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.size(26.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Sms,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                        Text(
                            text = "أحدث عمليات الإرسال",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (state.messages.isNotEmpty()) {
                        TextButton(
                            onClick = onOpenAllLogs,
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("عرض السجل الكامل")
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        if (recentMessages.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 680.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
                ) {
                    Column(
                        modifier = Modifier.padding(30.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.size(56.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Sms,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                        Text(
                            text = "لا توجد رسائل في السجل حتى الآن",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "بمجرد تشغيل البوابة أو إرسال رسالة تجريبية ستظهر هنا حالة كل رمز تحقق فورياً.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(recentMessages, key = { it.id }) { msg ->
                OtpMessageCard(
                    message = msg,
                    onRetry = onRetryMessage,
                    onDelete = onDeleteMessage,
                    modifier = Modifier.widthIn(max = 680.dp)
                )
            }
        }
    }
}
