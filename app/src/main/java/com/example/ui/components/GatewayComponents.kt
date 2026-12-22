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
import androidx.compose.material.icons.filled.Check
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
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.WifiOff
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
import androidx.compose.ui.text.style.TextAlign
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
import com.example.ui.theme.GatewayAmber
import com.example.ui.theme.GatewayBlue
import com.example.ui.theme.GatewayCoral
import com.example.ui.theme.GatewayPurple
import com.example.ui.theme.GatewayTeal
import com.example.ui.theme.GatewayTealLight
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.NavySlateMuted
import com.example.ui.theme.ObsidianInk
import com.example.ui.theme.SignalEmerald
import com.example.util.DeviceReadinessState
import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
import com.example.util.SmsMessageCategoryResolver
import androidx.compose.foundation.layout.heightIn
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
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1300),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    val (statusTitle, statusSubtitle, statusColor) = when {
        !readiness.isOnline -> Triple(
            "غير متصل",
            "لا يوجد اتصال بالإنترنت حالياً",
            GatewayAmber
        )
        !isConfigured -> Triple(
            "بانتظار الإعداد",
            "أكمل ربط Supabase لبدء الاستقبال",
            GatewayAmber
        )
        !readiness.canDispatchSms -> Triple(
            "غير جاهز",
            readiness.smsUnavailableReasonArabic ?: "الشريحة غير جاهزة للإرسال",
            GatewayAmber
        )
        !lastSyncError.isNullOrBlank() -> Triple(
            "خطأ اتصال",
            lastSyncError,
            GatewayCoral
        )
        isRunning && !lastSyncWarning.isNullOrBlank() -> Triple(
            "متصل مع تنبيه",
            lastSyncWarning,
            GatewayAmber
        )
        isRunning -> Triple(
            "متصل",
            "البوابة تعمل بشكل طبيعي وتستقبل الطلبات",
            GatewayTeal
        )
        isEnabled -> Triple(
            "بانتظار الخدمة",
            "البوابة مفعّلة وجاهزة للتشغيل",
            GatewayAmber
        )
        else -> Triple(
            "متوقف",
            "البوابة متوقفة حالياً — اضغط للتشغيل",
            MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    val channelLabel = when (lastOtpChannel) {
        "otp-sms-gateway" -> "otp-sms-gateway"
        "get-subscribers" -> "get-subscribers"
        "rest_anon" -> "anon REST"
        else -> null
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "حالة البوابة",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Shield Emblem matching reference card #1
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(72.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(
                                statusColor.copy(
                                    alpha = if (isRunning) 0.14f * pulseAlpha else 0.12f
                                )
                            )
                    )
                    Icon(
                        imageVector = if (isRunning) Icons.Default.VerifiedUser else Icons.Default.Shield,
                        contentDescription = statusTitle,
                        tint = statusColor,
                        modifier = Modifier.size(46.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = statusTitle,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = statusColor
                    )
                    Text(
                        text = statusSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!lastSyncError.isNullOrBlank()) {
                            GatewayCoral
                        } else if (isRunning && lastSyncWarning.isNullOrBlank() && readiness.isOnline && readiness.canDispatchSms && isConfigured) {
                            GatewayTealLight
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (lastSyncAt > 0L) {
                        val timeStr = remember(lastSyncAt) {
                            SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(Date(lastSyncAt))
                        }
                        Text(
                            text = "آخر تحديث: $timeStr",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "آخر تحديث: لم تتم المزامنة بعد",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Compact real metadata chips (active channel + anti-duplication shield)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = GatewayTeal,
                            modifier = Modifier.size(13.dp)
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = "attempt_id",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 10.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (channelLabel != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = channelLabel,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 10.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Primary action buttons (Purple when stopped to match mockup, Coral when running)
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
                        containerColor = if (isRunning) GatewayCoral else GatewayPurple,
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

                OutlinedButton(
                    onClick = onSyncNow,
                    enabled = !isSyncing,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("sync_now_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = "مزامنة الآن",
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("مزامنة", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
fun SimStatusCard(
    simLabel: String,
    simNumber: String?,
    carrierName: String?,
    readiness: DeviceReadinessState,
    hasPhoneStatePermission: Boolean,
    modifier: Modifier = Modifier
) {
    val isReady = readiness.canDispatchSms
    val statusText = when {
        readiness.isAirplaneModeOn -> "وضع الطيران مفعّل"
        !readiness.hasSendSmsPermission -> "بانتظار صلاحية SEND_SMS"
        !readiness.isSmsCapable -> "الجهاز لا يدعم SMS"
        !readiness.hasActiveSim -> "لا توجد شريحة نشطة"
        else -> "متصل بالشبكة"
    }
    val statusColor = if (isReady) GatewayTeal else GatewayAmber

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "حالة الشريحة",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Blue/teal shield SIM badge matching mockup #1
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(GatewayBlue.copy(alpha = 0.14f))
                ) {
                    Icon(
                        imageVector = Icons.Default.SimCard,
                        contentDescription = "الشريحة النشطة",
                        tint = GatewayBlue,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = simLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor
                    )
                    if (!carrierName.isNullOrBlank() && !simLabel.contains(carrierName)) {
                        Text(
                            text = carrierName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (!hasPhoneStatePermission) {
                        Text(
                            text = "امنح صلاحية الهاتف لعرض تفاصيل الشريحة",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (isReady) Icons.Default.SignalCellularAlt else Icons.Default.WifiOff,
                        contentDescription = statusText,
                        tint = statusColor,
                        modifier = Modifier.size(28.dp)
                    )
                    if (!simNumber.isNullOrBlank()) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = simNumber,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 11.sp
                                ),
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
fun StatsBentoRow(
    counts: MessageCounts,
    modifier: Modifier = Modifier
) {
    val total = counts.sentCount + counts.pendingCount + counts.failedCount
    val successRate = if (counts.sentCount + counts.failedCount > 0) {
        counts.sentCount.toFloat() / (counts.sentCount + counts.failedCount).toFloat()
    } else 1f

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "إحصائيات الرسائل",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            // 4 inner stat tiles matching reference mockup card #1
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatCard(
                    title = "الإجمالي",
                    value = total,
                    accentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    title = "المرسلة",
                    value = counts.sentCount,
                    accentColor = GatewayTeal,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("stat_sent_card")
                )
                StatCard(
                    title = "المعلقة",
                    value = counts.pendingCount,
                    accentColor = GatewayAmber,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("stat_pending_card")
                )
                StatCard(
                    title = "الفاشلة",
                    value = counts.failedCount,
                    accentColor = GatewayCoral,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("stat_failed_card")
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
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
                            tint = GatewayTeal,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = if (total > 0) "نسبة نجاح الإرسال • حماية التكرار مفعّلة" else "حماية منع تكرار OTP مفعّلة (120 ثانية)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (total > 0) {
                        Text(
                            text = "${(successRate * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = JetBrainsMonoFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = GatewayTeal
                        )
                    }
                }
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { successRate },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = GatewayTeal,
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
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                textAlign = TextAlign.Center
            )
            Text(
                text = value.toString(),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold
                ),
                color = accentColor,
                maxLines = 1
            )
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
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.dp, GatewayAmber.copy(alpha = 0.5f)),
        shape = RoundedCornerShape(20.dp)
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

    val cardData = remember(message) {
        resolveUnifiedMessageCardData(message)
    }
    val statusPresentation = cardData.statusPresentation
    val statusLabel = statusPresentation.labelArabic
    val statusColor = when (statusPresentation.tone) {
        SmsStatusTone.SUCCESS -> GatewayTeal
        SmsStatusTone.ACTIVE -> GatewayPurple
        SmsStatusTone.WAITING -> GatewayAmber
        SmsStatusTone.ERROR -> GatewayCoral
    }
    val statusIcon = when (statusPresentation.tone) {
        SmsStatusTone.SUCCESS -> Icons.Default.Check
        SmsStatusTone.ACTIVE -> Icons.Default.Sync
        SmsStatusTone.WAITING -> Icons.Default.Schedule
        SmsStatusTone.ERROR -> Icons.Default.Close
    }

    val animatedBadgeColor by animateColorAsState(targetValue = statusColor, label = "badge_color")
    val formattedDeliveredAt = remember(message.deliveredAt) {
        message.deliveredAt?.let { SimpleDateFormat("yyyy/MM/dd hh:mm:ss a", Locale.getDefault()).format(Date(it)) }
    }
    val rawPhoneForDisplay = cardData.phoneDisplay
    val displayedPhone = remember(rawPhoneForDisplay, showPhone) {
        if (showPhone) rawPhoneForDisplay else PhoneNumberNormalizer.maskPhoneNumber(rawPhoneForDisplay)
    }
    val isOtpMessage = cardData.categoryCode == "OTP"
    val displayedBody = remember(cardData.fullMessageBody, message.otpCode, isOtpMessage, showCode) {
        when {
            cardData.fullMessageBody.isBlank() -> "(لا يوجد نص رسالة محفوظ في هذا السجل)"
            isOtpMessage && !showCode && message.otpCode.isNotBlank() ->
                maskOtpInVerbatimBody(cardData.fullMessageBody, message.otpCode)
            else -> cardData.fullMessageBody
        }
    }
    val categoryColor = when (cardData.categoryCode) {
        "OTP" -> GatewayTeal
        "INVITATION" -> GatewayBlue
        "REFERRAL" -> GatewayTealLight
        "ADMIN_REWARD" -> GatewayPurple
        "SUBSCRIPTION" -> GatewayAmber
        "SECURITY" -> GatewayCoral
        "ADMIN" -> GatewayPurple
        else -> GatewayTeal
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header: 1. اسم المستلم, 2. رقم الهاتف, 3. نوع الرسالة, 7. حالة الإرسال (circular badge like mockup #4)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "المستلم: ${cardData.recipientName}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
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

                Spacer(modifier = Modifier.width(8.dp))

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            color = categoryColor.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, categoryColor.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = cardData.categoryLabel,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = categoryColor,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        // Circular status badge matching mockup #4
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(animatedBadgeColor.copy(alpha = 0.18f))
                        ) {
                            Icon(
                                imageVector = statusIcon,
                                contentDescription = statusLabel,
                                tint = animatedBadgeColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    Surface(
                        color = animatedBadgeColor.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, animatedBadgeColor.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = statusLabel,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = animatedBadgeColor,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = statusPresentation.statusCode,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontSize = 10.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

                // OTP masked code chip (when applicable)
                if (isOtpMessage && message.otpCode.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clickable { showCode = !showCode }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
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
                                    contentDescription = if (showCode) "إخفاء الرمز ونص التحقق" else "إظهار الرمز ونص التحقق",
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
                }

                // 4. نص الرسالة كاملًا (verbatim, zero truncation even when failed/rejected)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "نص الرسالة كاملًا",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = displayedBody,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (cardData.fullMessageBody.isBlank()) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }

                // 5. وقت إنشاء الطلب, 6. وقت محاولة الإرسال, 9. عدد المحاولات, 10. معرّف التتبع الداخلي
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MessageMetaRow(label = "وقت إنشاء الطلب", value = cardData.createdAtFormatted)
                        MessageMetaRow(label = "وقت محاولة الإرسال", value = cardData.attemptAtFormatted)
                        if (formattedDeliveredAt != null) {
                            MessageMetaRow(label = "وقت التسليم للمستلم", value = formattedDeliveredAt)
                        }
                        MessageMetaRow(label = "عدد المحاولات", value = cardData.attemptsLabel)
                        MessageMetaRow(
                            label = "معرّف التتبع الداخلي",
                            value = cardData.internalTrackingId,
                            isMonospace = true
                        )
                        Text(
                            text = "ملاحظة: معرّف بوابة داخلي وليس معرّف شركة الاتصالات",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                        )
                    }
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

                // 8. سبب الفشل إن وجد
                if (!cardData.failureReason.isNullOrBlank()) {
                    val isWaitingState = message.status == OtpStatus.PENDING ||
                        message.status == OtpStatus.RETRY_WAIT ||
                        message.isUncertainOutcome
                    val bannerColor = if (isWaitingState) GatewayAmber else GatewayCoral
                    val errorCategory = cardData.failureCategory
                    Surface(
                        color = bannerColor.copy(alpha = 0.11f),
                        border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.35f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = errorCategory ?: "سبب الفشل",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = bannerColor
                            )
                            Text(
                                text = cardData.failureReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = bannerColor
                            )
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

@Composable
private fun MessageMetaRow(
    label: String,
    value: String,
    isMonospace: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(8.dp))
        if (isMonospace) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Medium
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        } else {
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

internal data class UnifiedMessageCardData(
    val recipientName: String,
    val phoneDisplay: String,
    val categoryCode: String,
    val categoryLabel: String,
    val fullMessageBody: String,
    val createdAtFormatted: String,
    val attemptAtFormatted: String,
    val statusPresentation: SmsStatusPresentation,
    val failureCategory: String?,
    val failureReason: String?,
    val retryCount: Int,
    val maxRetries: Int,
    val attemptsLabel: String,
    val internalTrackingId: String
)

internal fun resolveUnifiedMessageCardData(message: OtpMessageEntity): UnifiedMessageCardData {
    val category = SmsMessageCategoryResolver.resolvePresentation(
        messageType = message.messageType,
        messageBody = message.messageBody
    )
    val dateFormatter = SimpleDateFormat("yyyy/MM/dd hh:mm:ss a", Locale("ar"))
    val createdAtFormatted = dateFormatter.format(Date(message.createdAt))
    val attemptTimestamp = message.attemptStartedAt ?: message.sentAt
    val attemptAtFormatted = attemptTimestamp?.let { dateFormatter.format(Date(it)) } ?: "لم تبدأ بعد"
    val statusPresentation = resolveSmsStatusPresentation(
        status = message.status,
        deliveredAt = message.deliveredAt,
        lastError = message.lastError,
        isUncertainOutcome = message.isUncertainOutcome
    )
    val phoneDisplay = message.phoneNormalized.ifBlank { message.phoneRaw }
    val trackingId = message.externalMessageId?.takeIf { it.isNotBlank() } ?: message.id
    val failureReason = message.lastError?.takeIf { it.isNotBlank() }
    val failureCategory = resolveFailureCategory(failureReason)

    return UnifiedMessageCardData(
        recipientName = message.recipientName?.takeIf { it.isNotBlank() } ?: "غير محدد",
        phoneDisplay = phoneDisplay,
        categoryCode = category.code,
        categoryLabel = category.labelArabic,
        fullMessageBody = message.messageBody,
        createdAtFormatted = createdAtFormatted,
        attemptAtFormatted = attemptAtFormatted,
        statusPresentation = statusPresentation,
        failureCategory = failureCategory,
        failureReason = failureReason,
        retryCount = message.retryCount,
        maxRetries = message.maxRetries,
        attemptsLabel = "${message.retryCount}/${message.maxRetries}",
        internalTrackingId = trackingId
    )
}

internal fun resolveFailureCategory(lastError: String?): String? {
    if (lastError.isNullOrBlank()) return null
    return when {
        lastError.contains("غير مصرح") || lastError.contains("غير موثوق") -> "مصدر غير مصرح"
        lastError.contains("البريد الإلكتروني") || lastError.contains("رقم هاتف غير صالح") || lastError.contains("رقم الهاتف") ->
            "رقم هاتف غير صالح"
        lastError.contains("الرصيد") || lastError.contains("رصيد") || lastError.contains("no credit", ignoreCase = true) ||
            lastError.contains("insufficient balance", ignoreCase = true) || lastError.contains("LIMIT_EXCEEDED") ->
            "فشل إرسال من شركة الاتصالات (رصيد غير كافٍ أو حد مرفوض)"
        lastError.contains("شركة الاتصالات") || lastError.contains("GENERIC_FAILURE") ||
            lastError.contains("NETWORK_REJECT") || lastError.contains("NO_SERVICE") ||
            lastError.contains("RADIO_OFF") -> "فشل إرسال من شركة الاتصالات"
        lastError.contains("Supabase", ignoreCase = true) || lastError.contains("الإنترنت") ->
            "فشل الاتصال بـ Supabase"
        else -> null
    }
}

internal fun maskOtpInVerbatimBody(body: String, otpCode: String): String {
    if (otpCode.isBlank()) return body
    val masked = PhoneNumberNormalizer.maskCode(otpCode)
    return body.replace(otpCode, masked)
}

enum class SmsStatusTone {
    SUCCESS,
    ACTIVE,
    WAITING,
    ERROR
}

data class SmsStatusPresentation(
    val statusCode: String,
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
            SmsStatusPresentation("SENT", "تم التسليم إلى هاتف المستلم", SmsStatusTone.SUCCESS)
        } else {
            SmsStatusPresentation("SENT", "تم الإرسال بنجاح من الهاتف إلى شركة الاتصالات", SmsStatusTone.SUCCESS)
        }
        OtpStatus.SENDING -> SmsStatusPresentation("PROCESSING", "جارٍ الإرسال", SmsStatusTone.ACTIVE)
        OtpStatus.RETRY_WAIT -> SmsStatusPresentation(
            "RETRY",
            "بانتظار محاولة أخرى مسموح بها",
            SmsStatusTone.WAITING
        )
        OtpStatus.PENDING -> SmsStatusPresentation(
            "PENDING",
            "بانتظار الإرسال",
            if (waitingForNetwork) SmsStatusTone.WAITING else SmsStatusTone.ACTIVE
        )
        OtpStatus.FAILED -> if (isUncertainOutcome) {
            SmsStatusPresentation("FAILED", "نتيجة غير مؤكدة — أُوقفت الإعادة", SmsStatusTone.WAITING)
        } else {
            SmsStatusPresentation("FAILED", "فشل الإرسال", SmsStatusTone.ERROR)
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
