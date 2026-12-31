package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.remote.GatewayHealthState
import com.example.ui.GatewayUiState
import com.example.ui.components.GatewayHeroBanner
import com.example.ui.components.OtpMessageCard
import com.example.ui.components.PermissionsReadinessCard
import com.example.ui.components.SimStatusCard
import com.example.ui.components.StatsBentoRow
import com.example.ui.theme.GatewayAmber
import com.example.ui.theme.GatewayPurple
import com.example.ui.theme.GatewayTeal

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
    onRefreshGatewayHealth: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val activeSim = state.sims
        .firstOrNull { it.subscriptionId == state.config.selectedSubscriptionId }
        ?: state.sims.firstOrNull()
    val activeSimLabel = activeSim?.formattedTitle
        ?: if (state.config.selectedSubscriptionId == -1) {
            if (state.permissions.hasReadPhoneState) "لا توجد شريحة نشطة" else "بانتظار صلاحية الشريحة"
        } else {
            "شريحة #${state.config.selectedSubscriptionId}"
        }

    val recentMessages = state.messages.take(5)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. حالة البوابة (matches reference card #1)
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

                // 2. حالة الشريحة (matches reference card #2 — strictly real data, no fake balance)
                SimStatusCard(
                    simLabel = activeSimLabel,
                    simNumber = activeSim?.number?.takeIf { it.isNotBlank() },
                    carrierName = activeSim?.carrierName?.takeIf { it.isNotBlank() },
                    readiness = state.readiness,
                    hasPhoneStatePermission = state.permissions.hasReadPhoneState
                )

                // 3. إحصائيات الرسائل (matches reference 4-tile card #3)
                StatsBentoRow(counts = state.counts)

                // 4. صحة طابور الخادم (otp_gateway_health RPC — polled every 60s)
                if (state.config.supabaseUrl.isNotBlank() && state.hasStoredApiKey) {
                    GatewayServerHealthCard(
                        health = state.gatewayHealth,
                        onRefresh = onRefreshGatewayHealth
                    )
                }

                // Conditional readiness / offline warning
                val readinessIssue = state.readiness.offlineReasonArabic
                    ?: state.readiness.smsUnavailableReasonArabic
                if (readinessIssue != null && state.permissions.hasSendSms) {
                    Surface(
                        color = GatewayAmber.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, GatewayAmber.copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.WifiOff,
                                contentDescription = null,
                                tint = GatewayAmber,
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

                // Conditional permissions & battery readiness card
                PermissionsReadinessCard(
                    permissions = state.permissions,
                    onRequestSendSms = onRequestSendSms,
                    onRequestPhoneState = onRequestPhoneState,
                    onRequestNotifications = onRequestNotifications,
                    onRequestBatteryExemption = onRequestBatteryExemption
                )

                // Conditional Supabase setup prompt
                if (state.config.supabaseUrl.isBlank() || !state.hasStoredApiKey) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, GatewayPurple.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "إعداد الاتصال بقاعدة البيانات",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "أدخل رابط Supabase ومفتاح API لبدء استقبال رموز التحقق.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            OutlinedButton(
                                onClick = onOpenSettings,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("go_to_settings_button"),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, GatewayPurple.copy(alpha = 0.7f))
                            ) {
                                Text("الإعدادات")
                            }
                        }
                    }
                }

                // Quick Real SMS Test Card
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                color = GatewayPurple.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.size(42.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Send,
                                        contentDescription = null,
                                        tint = GatewayPurple,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column {
                                Text(
                                    text = "التحقق من الشريحة",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "أرسل رمزاً تجريبياً حقيقياً للتأكد من جاهزية الإرسال",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onOpenTestSmsDialog,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("open_test_sms_button"),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = GatewayPurple,
                                contentColor = Color.White
                            )
                        ) {
                            Text("اختبار إرسال")
                        }
                    }
                }

                // Recent Activity Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = GatewayTeal.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.size(28.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Sms,
                                    contentDescription = null,
                                    tint = GatewayTeal,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Text(
                            text = "أحدث عمليات الإرسال",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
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
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f))
                ) {
                    Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            color = GatewayTeal.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.size(56.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Sms,
                                    contentDescription = null,
                                    tint = GatewayTeal,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                        Text(
                            text = "لا توجد رسائل في السجل حتى الآن",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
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

@Composable
private fun GatewayServerHealthCard(
    health: GatewayHealthState,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("gateway_server_health_card"),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        color = GatewayTeal.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.MonitorHeart,
                                contentDescription = null,
                                tint = GatewayTeal,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "صحة طابور الخادم",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (health.isAvailable) "تحديث تلقائي كل 60 ثانية" else (health.errorArabic ?: "بانتظار أول قراءة"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("refresh_gateway_health_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "تحديث صحة طابور الخادم",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HealthMetricTile(
                    label = "معلّق",
                    value = if (health.isAvailable) health.pendingCount.toString() else "—",
                    accentColor = GatewayAmber,
                    modifier = Modifier.weight(1f)
                )
                HealthMetricTile(
                    label = "قيد المعالجة",
                    value = if (health.isAvailable) health.processingCount.toString() else "—",
                    accentColor = GatewayPurple,
                    modifier = Modifier.weight(1f)
                )
                HealthMetricTile(
                    label = "عالق",
                    value = if (health.isAvailable) health.stuckProcessingCount.toString() else "—",
                    accentColor = if (health.stuckProcessingCount > 0) MaterialTheme.colorScheme.error else GatewayTeal,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun HealthMetricTile(
    label: String,
    value: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = accentColor.copy(alpha = 0.1f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.3f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = accentColor
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
