package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import com.example.data.local.MessageCounts
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.remote.SupabaseClient
import com.example.ui.GatewayViewModel
import com.example.ui.PermissionStatusState
import com.example.ui.theme.AmberBright
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CobaltDeep
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.EmeraldVibrant
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.ObsidianInk
import com.example.ui.theme.SignalEmerald
import com.example.util.DeviceReadinessState
import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GatewayHeroBanner(
    isRunning: Boolean,
    isEnabled: Boolean,
    isSyncing: Boolean,
    simLabel: String,
    lastSyncAt: Long,
    lastSyncError: String?,
    onToggleGateway: () -> Unit,
    onSyncNow: () -> Unit,
    readiness: DeviceReadinessState = DeviceReadinessState(),
    isConfigured: Boolean = true,
    lastSyncWarning: String? = null,
    lastOtpChannel: String? = null,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    val bannerBrush = Brush.linearGradient(
        colors = if (isRunning) {
            listOf(ObsidianInk, CobaltDeep, CobaltPrimary)
        } else {
            listOf(Color(0xFF0F172A), Color(0xFF1E293B), Color(0xFF334155))
        }
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        shadowElevation = 8.dp
    ) {
        Box(
            modifier = Modifier
                .background(bannerBrush)
                .drawBehind {
                    // Subtle architectural diagonal grid & concentric signal rings
                    val step = 34.dp.toPx()
                    var x = 0f
                    while (x < size.width) {
                        drawLine(
                            color = Color.White.copy(alpha = 0.035f),
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 1.dp.toPx()
                        )
                        x += step
                    }
                    drawCircle(
                        color = (if (isRunning) EmeraldVibrant else Color(0xFF60A5FA)).copy(alpha = 0.14f),
                        radius = size.minDimension * 0.55f,
                        center = Offset(size.width * 0.08f, size.height * 0.16f),
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.05f),
                        radius = size.minDimension * 0.92f,
                        center = Offset(size.width * 0.08f, size.height * 0.16f),
                        style = Stroke(width = 1.2.dp.toPx())
                    )
                }
                .padding(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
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
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isRunning) EmeraldVibrant.copy(alpha = 0.22f * pulseAlpha)
                                        else Color.White.copy(alpha = 0.10f)
                                    )
                            )
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isRunning) EmeraldVibrant.copy(alpha = pulseAlpha)
                                        else Color(0xFF94A3B8)
                                    )
                            )
                        }
                        Text(
                            text = when {
                                isRunning -> "البوابة نشطة وتستقبل الطلبات"
                                isEnabled -> "البوابة مفعّلة (بانتظار الخدمة)"
                                else -> "البوابة متوقفة حالياً"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        color = Color.White.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(50)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SimCard,
                                contentDescription = "الشريحة النشطة",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = simLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Compact connection state chip row
                val (connLabel, connDotColor) = when {
                    !readiness.isOnline -> "غير متصل بالإنترنت" to AmberWarning
                    !isConfigured -> "بانتظار إعداد Supabase" to Color(0xFFCBD5E1)
                    !readiness.canDispatchSms -> "الهاتف غير جاهز للإرسال" to AmberWarning
                    !lastSyncError.isNullOrBlank() -> "خطأ في الاتصال بالخادم" to Color(0xFFFCA5A5)
                    !lastSyncWarning.isNullOrBlank() -> "تحذير في قناة استقبال OTP" to AmberWarning
                    else -> "متصل وجاهز للإرسال" to EmeraldVibrant
                }
                val channelLabel = when (lastOtpChannel) {
                    "otp-sms-gateway" -> "القناة: otp-sms-gateway"
                    "get-subscribers" -> "القناة: get-subscribers"
                    "rest_anon" -> "القناة: anon REST"
                    else -> null
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(50)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(connDotColor)
                            )
                            Text(
                                text = connLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                    }
                    if (channelLabel != null) {
                        Surface(
                            color = Color.White.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = channelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.92f),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Surface(
                        color = EmeraldVibrant.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, EmeraldVibrant.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = Color(0xFFA7F3D0),
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "attempt_id",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 10.sp
                                ),
                                color = Color(0xFFD1FAE5)
                            )
                        }
                    }
                }

                if (lastSyncAt > 0L) {
                    val timeStr = remember(lastSyncAt) {
                        SimpleDateFormat("hh:mm:ss a", Locale("ar")).format(Date(lastSyncAt))
                    }
                    Text(
                        text = when {
                            !lastSyncError.isNullOrBlank() -> "آخر محاولة ($timeStr): $lastSyncError"
                            !lastSyncWarning.isNullOrBlank() -> "آخر مزامنة ($timeStr) — $lastSyncWarning"
                            else -> "آخر مزامنة ناجحة مع Supabase: $timeStr"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            !lastSyncError.isNullOrBlank() -> Color(0xFFFCA5A5)
                            !lastSyncWarning.isNullOrBlank() -> Color(0xFFFDE68A)
                            else -> Color.White.copy(alpha = 0.85f)
                        }
                    )
                } else {
                    Text(
                        text = "جاهز للربط التلقائي مع قاعدة بيانات حساب العامل الذكي",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.82f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onToggleGateway,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("toggle_gateway_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isRunning) CrimsonError else EmeraldVibrant,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isRunning) "إيقاف البوابة" else "تشغيل البوابة",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    FilledTonalButton(
                        onClick = onSyncNow,
                        enabled = !isSyncing,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("sync_now_button"),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Color.White.copy(alpha = 0.18f),
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = "مزامنة الآن",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("مزامنة", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
fun StatsBentoRow(
    counts: MessageCounts,
    modifier: Modifier = Modifier
) {
    val total = counts.sentCount + counts.pendingCount + counts.failedCount
    val successRate = if (counts.sentCount + counts.failedCount > 0) {
        counts.sentCount.toFloat() / (counts.sentCount + counts.failedCount).toFloat()
    } else 1f

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatCard(
                title = "المرسلة",
                value = counts.sentCount,
                icon = Icons.Default.CheckCircle,
                accentColor = SignalEmerald,
                containerColor = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .weight(1f)
                    .testTag("stat_sent_card")
            )
            StatCard(
                title = "المعلقة",
                value = counts.pendingCount,
                icon = Icons.Default.Schedule,
                accentColor = AmberWarning,
                containerColor = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .weight(1f)
                    .testTag("stat_pending_card")
            )
            StatCard(
                title = "الفاشلة",
                value = counts.failedCount,
                icon = Icons.Default.ErrorOutline,
                accentColor = CrimsonError,
                containerColor = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .weight(1f)
                    .testTag("stat_failed_card")
            )
        }

        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = SignalEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (total > 0) "نسبة نجاح الإرسال • حماية التكرار مفعّلة" else "حماية منع تكرار OTP مفعّلة (120 ثانية)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (total > 0) {
                        Text(
                            text = "${(successRate * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = JetBrainsMonoFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { successRate },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = SignalEmerald,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCard(
    title: String,
    value: Int,
    icon: ImageVector,
    accentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(accentColor)
            )
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = accentColor.copy(alpha = 0.13f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = title,
                            tint = accentColor,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Text(
                    text = value.toString(),
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun PermissionsReadinessCard(
    permissions: PermissionStatusState,
    onRequestSendSms: () -> Unit,
    onRequestPhoneState: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (permissions.allCoreGranted && permissions.isBatteryOptimizationIgnored) return

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = AmberWarning
                )
                Text(
                    text = "صلاحيات مطلوبة للعمل التلقائي",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (!permissions.hasSendSms) {
                PermissionActionRow(
                    icon = Icons.Default.Sms,
                    title = "إرسال رسائل SMS تلقائياً (SEND_SMS)",
                    buttonText = "منح",
                    tag = "grant_send_sms_button",
                    onClick = onRequestSendSms
                )
            }
            if (!permissions.hasReadPhoneState) {
                PermissionActionRow(
                    icon = Icons.Default.SimCard,
                    title = "قراءة شرائح الاتصال (READ_PHONE_STATE)",
                    buttonText = "منح",
                    tag = "grant_phone_state_button",
                    onClick = onRequestPhoneState
                )
            }
            if (!permissions.hasPostNotifications) {
                PermissionActionRow(
                    icon = Icons.Default.NotificationsActive,
                    title = "إظهار إشعار الخدمة المستمرة",
                    buttonText = "منح",
                    tag = "grant_notifications_button",
                    onClick = onRequestNotifications
                )
            }
            if (!permissions.isBatteryOptimizationIgnored) {
                PermissionActionRow(
                    icon = Icons.Default.BatteryChargingFull,
                    title = "استثناء تحسين البطارية للعمل في الخلفية",
                    buttonText = "تفعيل",
                    tag = "grant_battery_button",
                    onClick = onRequestBatteryExemption
                )
            }
        }
    }
}

@Composable
private fun PermissionActionRow(
    icon: ImageVector,
    title: String,
    buttonText: String,
    tag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier
                .height(48.dp)
                .testTag(tag),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(buttonText, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun OtpMessageCard(
    message: OtpMessageEntity,
    onRetry: (id: String, allowUncertainRetry: Boolean) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showCode by remember { mutableStateOf(false) }
    var showPhone by remember { mutableStateOf(false) }
    var showUncertainConfirm by remember { mutableStateOf(false) }

    val statusPresentation = remember(message.status, message.deliveredAt, message.lastError, message.isUncertainOutcome) {
        resolveSmsStatusPresentation(
            status = message.status,
            deliveredAt = message.deliveredAt,
            lastError = message.lastError,
            isUncertainOutcome = message.isUncertainOutcome
        )
    }
    val statusLabel = statusPresentation.labelArabic
    val statusColor = when (statusPresentation.tone) {
        SmsStatusTone.SUCCESS -> SignalEmerald
        SmsStatusTone.ACTIVE -> CobaltPrimary
        SmsStatusTone.WAITING -> AmberWarning
        SmsStatusTone.ERROR -> CrimsonError
    }

    val animatedBadgeColor by animateColorAsState(targetValue = statusColor, label = "badge_color")
    val formattedDate = remember(message.createdAt) {
        SimpleDateFormat("yyyy/MM/dd hh:mm:ss a", Locale("ar")).format(Date(message.createdAt))
    }
    val formattedSentAt = remember(message.sentAt) {
        message.sentAt?.let { SimpleDateFormat("hh:mm:ss a", Locale("ar")).format(Date(it)) }
    }
    val formattedDeliveredAt = remember(message.deliveredAt) {
        message.deliveredAt?.let { SimpleDateFormat("hh:mm:ss a", Locale("ar")).format(Date(it)) }
    }
    val normalizedDisplayBody = remember(message.messageBody) {
        PhoneNumberNormalizer.normalizeMessageFormatting(message.messageBody)
    }
    val displayedPhone = remember(message.phoneNormalized, showPhone) {
        if (showPhone) message.phoneNormalized else PhoneNumberNormalizer.maskPhoneNumber(message.phoneNormalized)
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            // 4dp vertical status accent stripe on leading edge
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(animatedBadgeColor)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        if (!message.recipientName.isNullOrBlank()) {
                            Text(
                                text = message.recipientName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = displayedPhone,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontFamily = JetBrainsMonoFamily,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(
                                onClick = { showPhone = !showPhone },
                                modifier = Modifier.testTag("toggle_phone_visibility")
                            ) {
                                Icon(
                                    imageVector = if (showPhone) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showPhone) "إخفاء رقم الهاتف" else "إظهار رقم الهاتف",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val (typeLabel, typeColor) = when (message.messageType) {
                            "REWARD" -> "مكافأة" to SignalEmerald
                            "RENEWAL" -> "تنبيه تجديد" to AmberWarning
                            "CAMPAIGN" -> "حملة تسويقية" to CobaltPrimary
                            else -> "رمز تحقق" to MaterialTheme.colorScheme.primary
                        }
                        Surface(
                            color = typeColor.copy(alpha = 0.11f),
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = typeLabel,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = typeColor,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Surface(
                            color = animatedBadgeColor.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, animatedBadgeColor.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = statusLabel,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = animatedBadgeColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                if (message.messageType == "OTP") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clickable { showCode = !showCode }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = if (showCode) message.otpCode else PhoneNumberNormalizer.maskCode(message.otpCode),
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontFamily = JetBrainsMonoFamily,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Icon(
                                        imageVector = if (showCode) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = "إظهار أو إخفاء الرمز",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (message.isTestMessage) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = "تجريبية",
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }

                        Text(
                            text = formattedDate,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = normalizedDisplayBody.ifBlank { "(لا يوجد نص رسالة محفوظ في هذا السجل)" },
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (normalizedDisplayBody.isBlank()) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = formattedDate,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!message.attemptId.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = "attempt_id: ${message.attemptId.take(12)}",
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 10.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val metaParts = buildList {
                        message.simLabel?.let { add(it) }
                        if (formattedSentAt != null) add("إرسال: $formattedSentAt")
                        if (formattedDeliveredAt != null) add("تسليم: $formattedDeliveredAt")
                        if (message.retryCount > 0) add("محاولات: ${message.retryCount}/${message.maxRetries}")
                        if (message.remoteId != null) {
                            add(if (message.syncedToSupabase) "متزامن مع Supabase" else "بانتظار مزامنة الحالة")
                        }
                    }.joinToString(" • ")

                    Text(
                        text = metaParts.ifBlank { "بانتظار التنفيذ عبر الشريحة" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (message.status == OtpStatus.FAILED) {
                            IconButton(
                                onClick = {
                                    if (message.isUncertainOutcome) {
                                        showUncertainConfirm = true
                                    } else {
                                        onRetry(message.id, false)
                                    }
                                },
                                modifier = Modifier.testTag("retry_message_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = if (message.isUncertainOutcome) {
                                        "إعادة محاولة مع تحذير التكرار"
                                    } else {
                                        "إعادة المحاولة"
                                    },
                                    tint = if (message.isUncertainOutcome) AmberWarning else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        IconButton(onClick = { onDelete(message.id) }) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = "حذف السجل",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                if (!message.externalMessageId.isNullOrBlank()) {
                    Text(
                        text = "معرّف التتبع الداخلي: ${message.externalMessageId} (معرّف بوابة داخلي وليس معرّف شركة الاتصالات)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!message.lastError.isNullOrBlank()) {
                    val isWaitingState = message.status == OtpStatus.PENDING ||
                        message.status == OtpStatus.RETRY_WAIT ||
                        message.isUncertainOutcome
                    val bannerColor = if (isWaitingState) AmberWarning else CrimsonError
                    val errorCategory = remember(message.lastError) {
                        val err = message.lastError
                        when {
                            err.contains("غير مصرح") || err.contains("غير موثوق") -> "مصدر غير مصرح"
                            err.contains("رقم هاتف غير صالح") || err.contains("البريد الإلكتروني") || err.contains("رقم الهاتف") -> "رقم هاتف غير صالح"
                            err.contains("شركة الاتصالات") || err.contains("رصيد") || err.contains("GENERIC_FAILURE") ||
                                err.contains("NETWORK_REJECT") || err.contains("LIMIT_EXCEEDED") || err.contains("NO_SERVICE") ||
                                err.contains("RADIO_OFF") -> "فشل إرسال من شركة الاتصالات"
                            err.contains("Supabase", ignoreCase = true) || err.contains("الإنترنت") -> "فشل الاتصال بـ Supabase"
                            else -> null
                        }
                    }
                    Surface(
                        color = bannerColor.copy(alpha = 0.09f),
                        border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.28f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (errorCategory != null) {
                                Text(
                                    text = errorCategory,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = bannerColor
                                )
                            }
                            Text(
                                text = message.lastError,
                                style = MaterialTheme.typography.bodySmall,
                                color = bannerColor
                            )
                        }
                    }
                }
            }
        }
    }

    if (showUncertainConfirm) {
        AlertDialog(
            onDismissRequest = { showUncertainConfirm = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = AmberBright
                )
            },
            title = {
                Text("تحذير من احتمال التكرار", style = MaterialTheme.typography.titleLarge)
            },
            text = {
                Text(
                    text = "نتيجة المحاولة السابقة غير مؤكدة من الشريحة/الشبكة. قد تكون الرسالة قد وصلت بالفعل إلى المستلم. هل تريد المتابعة وإرسال محاولة جديدة بـ attempt_id مستقل؟",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUncertainConfirm = false
                        onRetry(message.id, true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AmberWarning),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("نعم، إعادة الإرسال")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showUncertainConfirm = false },
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }
}

enum class SmsStatusTone {
    SUCCESS,
    ACTIVE,
    WAITING,
    ERROR
}

data class SmsStatusPresentation(
    val labelArabic: String,
    val tone: SmsStatusTone
)

internal fun resolveSmsStatusPresentation(
    status: OtpStatus,
    deliveredAt: Long?,
    lastError: String?,
    isUncertainOutcome: Boolean = false
): SmsStatusPresentation {
    val waitingForNetwork = isNetworkWaitReason(lastError)
    return when (status) {
        OtpStatus.SENT -> if (deliveredAt != null) {
            SmsStatusPresentation("تم التسليم إلى هاتف المستلم", SmsStatusTone.SUCCESS)
        } else {
            SmsStatusPresentation("تم تسليمها لشركة الاتصالات", SmsStatusTone.SUCCESS)
        }
        OtpStatus.SENDING -> SmsStatusPresentation("جارٍ الإرسال...", SmsStatusTone.ACTIVE)
        OtpStatus.RETRY_WAIT -> if (waitingForNetwork) {
            SmsStatusPresentation("انتظار الشبكة", SmsStatusTone.WAITING)
        } else {
            SmsStatusPresentation("إعادة محاولة الإرسال", SmsStatusTone.WAITING)
        }
        OtpStatus.PENDING -> if (waitingForNetwork) {
            SmsStatusPresentation("انتظار الشبكة", SmsStatusTone.WAITING)
        } else {
            SmsStatusPresentation("استلام الطلب", SmsStatusTone.ACTIVE)
        }
        OtpStatus.FAILED -> if (isUncertainOutcome) {
            SmsStatusPresentation("نتيجة غير مؤكدة — أُوقفت الإعادة", SmsStatusTone.WAITING)
        } else {
            SmsStatusPresentation("فشل الإرسال", SmsStatusTone.ERROR)
        }
    }
}

private fun isNetworkWaitReason(error: String?): Boolean {
    if (error.isNullOrBlank()) return false
    val markers = listOf(
        "لا توجد تغطية",
        "NO_SERVICE",
        "RADIO_OFF",
        "وضع الطيران",
        "الشبكة",
        "SIM",
        "RIL_RADIO_NOT_AVAILABLE",
        "NETWORK_ERR",
        "NETWORK_ERROR"
    )
    return markers.any { error.contains(it, ignoreCase = true) }
}

@Composable
fun RealTestSmsDialog(
    simLabel: String,
    isSending: Boolean,
    onDismiss: () -> Unit,
    onSend: (phone: String, code: String) -> Unit
) {
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("482910") }
    val normResult = remember(phone) { PhoneNumberNormalizer.normalize(phone) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Send, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("اختبار إرسال SMS حقيقي", style = MaterialTheme.typography.titleLarge)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "سيتم إرسال رسالة حقيقية مباشرة عبر الشريحة المختارة ($simLabel) بدون فتح تطبيق الرسائل.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("رقم الهاتف (يمني أو دولي)") },
                    placeholder = { Text("771234567 أو +967771234567") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("test_sms_phone_input")
                )

                if (phone.isNotBlank()) {
                    when (normResult) {
                        is PhoneNormalizationResult.Valid -> {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = "سيتم الإرسال إلى: ${normResult.e164}",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = JetBrainsMonoFamily
                                    ),
                                    color = EmeraldVibrant
                                )
                            }
                        }
                        is PhoneNormalizationResult.Invalid -> {
                            Text(
                                text = normResult.reasonArabic,
                                style = MaterialTheme.typography.bodySmall,
                                color = CrimsonError
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text("رمز التحقق التجريبي") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSend(phone, code) },
                enabled = !isSending && normResult is PhoneNormalizationResult.Valid,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("test_sms_send_button")
            ) {
                if (isSending) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Color.White,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text("إرسال الآن")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
fun SupabaseSqlGuideDialog(onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("مخطط جدول Supabase", style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "إغلاق")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "أنشئ هذا الجدول في Supabase SQL Editor ليقوم تطبيق «حساب العامل الذكي» بإدراج طلبات OTP بحالة pending، ويستلمها هذا التطبيق تلقائياً:",
                    style = MaterialTheme.typography.bodySmall
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = GatewayViewModel.SUPABASE_SQL_SCHEMA,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                Text(
                    text = "تنبيه أمني: لا تضع مفتاح service_role داخل تطبيق Android أبداً. استخدم مفتاح anon العام مع سياسات RLS محدودة لجدول otp_requests فقط، واستخدم دالة Edge Function الآمنة لقراءة المشتركين.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmberWarning
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    clipboard.setText(AnnotatedString(GatewayViewModel.SUPABASE_SQL_SCHEMA))
                    copied = true
                },
                modifier = Modifier.height(48.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (copied) "تم النسخ!" else "نسخ كود SQL")
            }
        }
    )
}

@Composable
fun CoordinationSqlGuideDialog(onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("جداول منع التكرار وإلغاء التسويق", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "إغلاق")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "أنشئ هذه الجداول الاختيارية في Supabase SQL Editor لمزامنة طلبات إلغاء الرسائل التسويقية ومنع إرسال نفس الحملة مرتين عند تشغيل التطبيق على أكثر من جهاز. هذه الجداول منفصلة تماماً ولا تعدّل أو تحذف بيانات profiles أو subscriptions أو subscription_plans:",
                    style = MaterialTheme.typography.bodySmall
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = SupabaseClient.COORDINATION_SQL_SCHEMA,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    clipboard.setText(AnnotatedString(SupabaseClient.COORDINATION_SQL_SCHEMA))
                    copied = true
                },
                modifier = Modifier.height(48.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (copied) "تم النسخ!" else "نسخ كود SQL")
            }
        }
    )
}

@Composable
fun EdgeFunctionGuideDialog(onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "نشر دالة get-subscribers الآمنة",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "إغلاق")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "لإصلاح خطأ (401 / 42501 permission denied for table profiles) دون منح anon صلاحية قراءة الجدول، انشر الدالة الموجودة في المجلد supabase/functions/get-subscribers باستخدام الأوامر التالية:",
                    style = MaterialTheme.typography.bodySmall
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = SupabaseClient.EDGE_FUNCTION_DEPLOY_COMMANDS,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFamily,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                Text(
                    text = "بعد النشر، أدخل نفس قيمة SMS_GATEWAY_TOKEN في حقل رمز البوابة داخل الإعدادات. يبقى مفتاح SUPABASE_SERVICE_ROLE_KEY داخل خادم Supabase فقط.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    clipboard.setText(AnnotatedString(SupabaseClient.EDGE_FUNCTION_DEPLOY_COMMANDS))
                    copied = true
                },
                modifier = Modifier.height(48.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (copied) "تم النسخ!" else "نسخ الأوامر")
            }
        }
    )
}

@Composable
fun AndroidLimitationsCard(modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "قيود Android للعمل في الخلفية وإرسال SMS",
                    style = MaterialTheme.typography.titleMedium
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
            LimitationBullet(
                title = "إشعار الخدمة الدائم (Foreground Service):",
                body = "يفرض Android إبقاء إشعار واضح في شريط الإشعارات طوال فترة عمل البوابة في الخلفية لمنع إيقافها."
            )
            LimitationBullet(
                title = "حفظ البطارية (Xiaomi / Samsung / Huawei):",
                body = "بعض الهواتف تغلق التطبيقات في الخلفية بعد دقائق؛ لذا يجب تفعيل «استثناء تحسين البطارية» وقفل التطبيق في شاشة المهام الأخيرة."
            )
            LimitationBullet(
                title = "قيود Android 15 على dataSync:",
                body = "يحدد Android 15 مدة خدمات المزامنة بـ 6 ساعات متواصلة يومياً، لذا يستخدم التطبيق JobScheduler لإعادة التشغيل والمزامنة الدورية."
            )
            LimitationBullet(
                title = "حدود إرسال SMS في النظام والشبكة:",
                body = "يفرض Android حداً افتراضياً (~30 رسالة كل 30 دقيقة) لحماية المستخدم، كما تفرض شركات الاتصالات حدوداً يومية على الشرائح الشخصية."
            )
            LimitationBullet(
                title = "سياسة Google Play:",
                body = "صلاحية SEND_SMS مخصصة للتطبيقات الشخصية/المؤسسية المباشرة، وقد يتطلب النشر العام على Google Play مراجعة خاصة أو استخدام APK مباشر لهاتف البوابة."
            )
        }
    }
}

@Composable
private fun LimitationBullet(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
