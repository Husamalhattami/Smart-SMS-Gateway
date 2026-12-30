package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.ui.GatewayUiState
import com.example.ui.components.AndroidLimitationsCard
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.CrimsonError
import com.example.ui.theme.EmeraldVibrant
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.util.PhoneNumberNormalizer
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    state: GatewayUiState,
    initialApiKey: String,
    initialGatewayToken: String = "",
    initialRewardToken: String = "",
    onSelectSim: (Int) -> Unit,
    onRequestPhoneState: () -> Unit,
    onSaveSettings: (
        supabaseUrl: String,
        apiKey: String,
        tableName: String,
        phoneColumn: String,
        codeColumn: String,
        messageColumn: String,
        statusColumn: String,
        pollIntervalSeconds: Int,
        maxRetries: Int,
        smsTemplate: String,
        autoStartOnBoot: Boolean,
        gatewayToken: String
    ) -> Unit,
    onTestConnection: (
        supabaseUrl: String,
        apiKey: String,
        tableName: String,
        phoneColumn: String,
        codeColumn: String,
        messageColumn: String,
        statusColumn: String,
        gatewayToken: String
    ) -> Unit,
    onSaveSubscriberSettings: (
        profilesTableName: String,
        subscriptionsTableName: String,
        plansTableName: String,
        nameColumn: String,
        phoneColumn: String,
        planColumn: String,
        startDateColumn: String,
        endDateColumn: String,
        statusColumn: String,
        optOutColumn: String,
        renewalTemplate: String,
        edgeFunctionName: String,
        gatewayToken: String
    ) -> Unit,
    onSaveRewardSettings: (
        enabled: Boolean,
        functionName: String,
        rewardToken: String
    ) -> Unit = { _, _, _ -> },
    onTestRewardConnection: (
        supabaseUrl: String,
        apiKey: String,
        functionName: String,
        rewardToken: String
    ) -> Unit = { _, _, _, _ -> },
    onOpenSqlGuide: () -> Unit,
    onOpenCoordinationSqlGuide: () -> Unit = {},
    onOpenEdgeFunctionGuide: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var supabaseUrl by remember { mutableStateOf(state.config.supabaseUrl) }
    var apiKey by remember { mutableStateOf(initialApiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var tableName by remember { mutableStateOf(state.config.tableName) }
    var phoneColumn by remember { mutableStateOf(state.config.phoneColumn) }
    var codeColumn by remember { mutableStateOf(state.config.codeColumn) }
    var messageColumn by remember { mutableStateOf(state.config.messageColumn) }
    var statusColumn by remember { mutableStateOf(state.config.statusColumn) }
    var pollSeconds by remember { mutableIntStateOf(state.config.pollIntervalSeconds) }
    var maxRetries by remember { mutableIntStateOf(state.config.maxRetries) }
    var smsTemplate by remember { mutableStateOf(state.config.smsTemplate) }
    var autoStartOnBoot by remember { mutableStateOf(state.config.autoStartOnBoot) }
    var showAdvancedColumns by remember { mutableStateOf(false) }

    var profilesTableName by remember { mutableStateOf(state.config.profilesTableName) }
    var subscriptionsTableName by remember { mutableStateOf(state.config.subscriptionsTableName) }
    var plansTableName by remember { mutableStateOf(state.config.plansTableName) }
    var subNameColumn by remember { mutableStateOf(state.config.subNameColumn) }
    var subPhoneColumn by remember { mutableStateOf(state.config.subPhoneColumn) }
    var subPlanColumn by remember { mutableStateOf(state.config.subPlanColumn) }
    var subStartDateColumn by remember { mutableStateOf(state.config.subStartDateColumn) }
    var subEndDateColumn by remember { mutableStateOf(state.config.subEndDateColumn) }
    var subStatusColumn by remember { mutableStateOf(state.config.subStatusColumn) }
    var subOptOutColumn by remember { mutableStateOf(state.config.subOptOutColumn) }
    var renewalTemplate by remember { mutableStateOf(state.config.renewalTemplate) }
    var edgeFunctionName by remember { mutableStateOf(state.config.edgeFunctionName) }
    var gatewayToken by remember { mutableStateOf(initialGatewayToken) }
    var showGatewayToken by remember { mutableStateOf(false) }
    var showSubColumns by remember { mutableStateOf(false) }

    var rewardGatewayEnabled by remember { mutableStateOf(state.config.rewardGatewayEnabled) }
    var rewardFunctionName by remember { mutableStateOf(state.config.rewardFunctionName) }
    var rewardToken by remember { mutableStateOf(initialRewardToken) }
    var showRewardToken by remember { mutableStateOf(false) }

    LaunchedEffect(state.config.supabaseUrl) {
        if (supabaseUrl.isBlank() && state.config.supabaseUrl.isNotBlank()) {
            supabaseUrl = state.config.supabaseUrl
        }
    }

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
                // 1. SIM Card Selection Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SettingsSectionHeader(
                            icon = Icons.Default.SimCard,
                            title = "اختيار شريحة الاتصال للإرسال",
                            subtitle = "تحديد شريحة SIM المستخدمة لإرسال OTP والرسائل",
                            tint = CobaltPrimary
                        )

                        if (!state.permissions.hasReadPhoneState) {
                            Text(
                                text = "لمنح التطبيق إمكانية عرض أسماء الشرائح (SIM 1 / SIM 2)، يرجى منح صلاحية قراءة حالة الهاتف.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = onRequestPhoneState,
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("منح صلاحية قراءة الشرائح")
                            }
                        } else {
                            SimOptionRow(
                                selected = state.config.selectedSubscriptionId == -1,
                                title = "الشريحة الافتراضية في النظام",
                                subtitle = "استخدام إعداد النظام التلقائي للرسائل",
                                onClick = { onSelectSim(-1) }
                            )
                            if (state.sims.isEmpty()) {
                                Text(
                                    text = "لم يتم العثور على شرائح SIM نشطة في هذا الجهاز.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                state.sims.forEach { sim ->
                                    SimOptionRow(
                                        selected = state.config.selectedSubscriptionId == sim.subscriptionId,
                                        title = sim.formattedTitle,
                                        subtitle = if (sim.number.isNotBlank()) sim.number else "معرف الشريحة: ${sim.subscriptionId}",
                                        onClick = { onSelectSim(sim.subscriptionId) }
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Supabase Connection Card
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
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsSectionHeader(
                                icon = Icons.Default.Storage,
                                title = "إعدادات اتصال Supabase",
                                subtitle = "ربط آمن بدون وضع service_role داخل التطبيق",
                                tint = CobaltPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onOpenSqlGuide,
                                modifier = Modifier.height(48.dp)
                            ) {
                                Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("مخطط SQL")
                            }
                        }

                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(
                                value = supabaseUrl,
                                onValueChange = { supabaseUrl = it },
                                label = { Text("Supabase Project URL") },
                                placeholder = { Text("https://xyzcompany.supabase.co") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("supabase_url_input")
                            )

                            OutlinedTextField(
                                value = apiKey,
                                onValueChange = { apiKey = it },
                                label = {
                                    Text(
                                        if (state.hasStoredApiKey && apiKey.isBlank())
                                            "Supabase anon Key (محفوظ ومشفّر)"
                                        else "Supabase anon Key (ممنوع service_role)"
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Key, contentDescription = null) },
                                trailingIcon = {
                                    IconButton(onClick = { showApiKey = !showApiKey }) {
                                        Icon(
                                            imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = "إظهار أو إخفاء المفتاح"
                                        )
                                    }
                                },
                                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("supabase_key_input")
                            )
                        }

                        OutlinedTextField(
                            value = tableName,
                            onValueChange = { tableName = it },
                            label = { Text("اسم جدول طلبات التحقق") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(
                                value = gatewayToken,
                                onValueChange = { gatewayToken = it },
                                label = {
                                    Text(
                                        if (state.hasStoredGatewayToken && gatewayToken.isBlank())
                                            "SMS_GATEWAY_TOKEN (محفوظ ومشفّر)"
                                        else "SMS_GATEWAY_TOKEN (مطلوب لـ otp-sms-gateway)"
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                                trailingIcon = {
                                    IconButton(onClick = { showGatewayToken = !showGatewayToken }) {
                                        Icon(
                                            imageVector = if (showGatewayToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = "إظهار أو إخفاء رمز البوابة"
                                        )
                                    }
                                },
                                visualTransformation = if (showGatewayToken) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("otp_gateway_token_input")
                            )
                        }

                        val usingDedicatedOtpEdge = state.hasStoredGatewayToken && state.config.useEdgeFunctionForSubscribers
                        Surface(
                            color = (if (usingDedicatedOtpEdge) EmeraldVibrant else AmberWarning).copy(alpha = 0.1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                1.dp,
                                (if (usingDedicatedOtpEdge) EmeraldVibrant else AmberWarning).copy(alpha = 0.35f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (usingDedicatedOtpEdge) Icons.Default.Lock else Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (usingDedicatedOtpEdge) EmeraldVibrant else AmberWarning,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = if (usingDedicatedOtpEdge) {
                                        "قناة استقبال OTP: دالة «${state.config.otpFunctionName}» المحمية بـ SMS_GATEWAY_TOKEN (مع توافق تلقائي مع ${state.config.edgeFunctionName})."
                                    } else {
                                        "تنبيه: لم يُحفظ SMS_GATEWAY_TOKEN بعد — أدخله في الحقل أعلاه واضغط «حفظ الإعدادات» ليستخدم التطبيق دالة ${state.config.otpFunctionName} الآمنة بدل anon REST (تفاديًا لخطأ 401 / 42501 أو حجب الصفوف)."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAdvancedColumns = !showAdvancedColumns }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "تخصيص أسماء الأعمدة",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Icon(
                                imageVector = if (showAdvancedColumns) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        AnimatedVisibility(visible = showAdvancedColumns) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = phoneColumn,
                                        onValueChange = { phoneColumn = it },
                                        label = { Text("عمود الهاتف") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = codeColumn,
                                        onValueChange = { codeColumn = it },
                                        label = { Text("عمود الرمز") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = statusColumn,
                                        onValueChange = { statusColumn = it },
                                        label = { Text("عمود الحالة") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = messageColumn,
                                        onValueChange = { messageColumn = it },
                                        label = { Text("عمود النص الاختياري") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        state.connectionTestMessage?.let { msg ->
                            val success = state.connectionTestSuccess == true
                            Surface(
                                color = (if (success) EmeraldVibrant else CrimsonError).copy(alpha = 0.1f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    1.dp,
                                    (if (success) EmeraldVibrant else CrimsonError).copy(alpha = 0.35f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (success) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = if (success) EmeraldVibrant else CrimsonError
                                    )
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (success) EmeraldVibrant else CrimsonError
                                    )
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                onTestConnection(
                                    supabaseUrl,
                                    apiKey,
                                    tableName,
                                    phoneColumn,
                                    codeColumn,
                                    messageColumn,
                                    statusColumn,
                                    gatewayToken
                                )
                            },
                            enabled = !state.isTestingConnection,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("test_supabase_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            if (state.isTestingConnection) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.WifiTethering, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("اختبار الاتصال بـ Supabase")
                        }
                    }
                }

                // 3. SMS Template & Retry Policy Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SettingsSectionHeader(
                            icon = Icons.Default.Shield,
                            title = "النص الاحتياطي وحماية منع التكرار",
                            subtitle = "المصدر المعتمد هو جدول public.message_templates وتُرسل الرسالة المستلمة كما هي دون تعديل",
                            tint = EmeraldVibrant
                        )

                        OutlinedTextField(
                            value = smsTemplate,
                            onValueChange = { smsTemplate = it },
                            label = { Text("نص احتياطي للرسائل التجريبية أو الطلبات دون نص فقط ({code})") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )

                        val previewText = remember(smsTemplate) {
                            PhoneNumberNormalizer.buildMessageBody(smsTemplate, "482910")
                        }
                        Text(
                            text = if (previewText.isBlank()) {
                                "لا يوجد نص محلي محفوظ — تُرسل رسائل OTP كما تصل من قاعدة البيانات (public.message_templates) فقط."
                            } else {
                                "معاينة: «$previewText» (${previewText.length} حرف — حد الرسالة العربية الواحدة 70 حرفاً)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("فترة فحص الطلبات الجديدة", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "$pollSeconds ثانية",
                                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = JetBrainsMonoFamily),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = pollSeconds.toFloat().coerceIn(2f, 60f),
                                onValueChange = { pollSeconds = it.roundToInt().coerceIn(2, 60) },
                                valueRange = 2f..60f,
                                steps = 57
                            )
                        }

                        Surface(
                            color = CobaltPrimary.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, CobaltPrimary.copy(alpha = 0.25f))
                        ) {
                            Text(
                                text = "سياسة منع التكرار لرموز OTP: عند انتهاء المهلة (30 ث) أو فشل غامض تتوقف إعادة المحاولة تلقائياً (0 إعادة) وتُسجّل الحالة كـ «نتيجة غير مؤكدة». أما عند الفشل المؤكد قبل مغادرة الهاتف (مثل انقطاع الشبكة) فيُسمح بإعادة واحدة كحد أقصى لرسائل OTP (إجمالي محاولتين). كل محاولة ترتبط بمعرّف attempt_id فريد لمنع تداخل التأكيدات.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(10.dp)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("الحد الأقصى لإعادة المحاولة (فشل مؤكد)", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "الافتراضي 1 • يُقيّد OTP تلقائياً عند 1 كحد أقصى",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(
                                    onClick = { if (maxRetries > 0) maxRetries-- },
                                    modifier = Modifier.height(48.dp)
                                ) { Text("-") }
                                Text(
                                    text = maxRetries.toString(),
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFamily)
                                )
                                OutlinedButton(
                                    onClick = { if (maxRetries < 10) maxRetries++ },
                                    modifier = Modifier.height(48.dp)
                                ) { Text("+") }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("استعادة البوابة تلقائياً بعد إعادة تشغيل الهاتف", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "إعادة تشغيل خدمة الإرسال فور إقلاع الجهاز",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = autoStartOnBoot,
                                onCheckedChange = { autoStartOnBoot = it }
                            )
                        }

                        Button(
                            onClick = {
                                onSaveSettings(
                                    supabaseUrl,
                                    apiKey,
                                    tableName,
                                    phoneColumn,
                                    codeColumn,
                                    messageColumn,
                                    statusColumn,
                                    pollSeconds,
                                    maxRetries,
                                    smsTemplate,
                                    autoStartOnBoot,
                                    gatewayToken
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("save_settings_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("حفظ الإعدادات", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                // 4. Subscribers & Smart Worker Account Integration Card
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
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsSectionHeader(
                                icon = Icons.Default.People,
                                title = "ربط مشتركي «حساب العامل الذكي»",
                                subtitle = "جلب آمن عبر Edge Function",
                                tint = CobaltPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onOpenCoordinationSqlGuide,
                                modifier = Modifier.height(48.dp)
                            ) {
                                Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("SQL المزامنة")
                            }
                        }

                        Surface(
                            color = EmeraldVibrant.copy(alpha = 0.1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, EmeraldVibrant.copy(alpha = 0.3f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = EmeraldVibrant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "اتصال آمن عبر Supabase Edge Function: يتم جلب المشتركين من profiles و subscriptions و subscription_plans على الخادم فقط دون منح anon صلاحية قراءة profiles ودون وضع service_role داخل التطبيق.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = onOpenEdgeFunctionGuide,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("open_edge_function_guide_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("دليل نشر Edge Function الآمنة")
                        }

                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(
                                value = edgeFunctionName,
                                onValueChange = { edgeFunctionName = it },
                                label = { Text("Edge Function Name (get-subscribers)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("edge_function_name_input")
                            )

                            OutlinedTextField(
                                value = gatewayToken,
                                onValueChange = { gatewayToken = it },
                                label = {
                                    Text(
                                        if (state.hasStoredGatewayToken && gatewayToken.isBlank())
                                            "SMS_GATEWAY_TOKEN (محفوظ ومشفّر)"
                                        else "SMS_GATEWAY_TOKEN (رمز الخادم)"
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                                trailingIcon = {
                                    IconButton(onClick = { showGatewayToken = !showGatewayToken }) {
                                        Icon(
                                            imageVector = if (showGatewayToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = "إظهار أو إخفاء رمز البوابة"
                                        )
                                    }
                                },
                                visualTransformation = if (showGatewayToken) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("gateway_function_token_input")
                            )
                        }

                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(
                                value = profilesTableName,
                                onValueChange = { profilesTableName = it },
                                label = { Text("جدول الملفات الشخصية (profiles)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profiles_table_input")
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = subscriptionsTableName,
                                    onValueChange = { subscriptionsTableName = it },
                                    label = { Text("جدول الاشتراكات (subscriptions)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("subscriptions_table_input")
                                )
                                OutlinedTextField(
                                    value = plansTableName,
                                    onValueChange = { plansTableName = it },
                                    label = { Text("جدول الباقات (subscription_plans)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("plans_table_input")
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showSubColumns = !showSubColumns }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "تخصيص أسماء الأعمدة في الجداول الثلاثة",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Icon(
                                imageVector = if (showSubColumns) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        AnimatedVisibility(visible = showSubColumns) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = subNameColumn,
                                        onValueChange = { subNameColumn = it },
                                        label = { Text("عمود الاسم (display_name)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = subPhoneColumn,
                                        onValueChange = { subPhoneColumn = it },
                                        label = { Text("عمود الهاتف (phone)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = subPlanColumn,
                                        onValueChange = { subPlanColumn = it },
                                        label = { Text("اسم الباقة (name)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = subStatusColumn,
                                        onValueChange = { subStatusColumn = it },
                                        label = { Text("حالة الاشتراك (status)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = subStartDateColumn,
                                        onValueChange = { subStartDateColumn = it },
                                        label = { Text("تاريخ البداية") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = subEndDateColumn,
                                        onValueChange = { subEndDateColumn = it },
                                        label = { Text("تاريخ الانتهاء") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                OutlinedTextField(
                                    value = subOptOutColumn,
                                    onValueChange = { subOptOutColumn = it },
                                    label = { Text("عمود إلغاء التسويق (اختياري)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        OutlinedTextField(
                            value = renewalTemplate,
                            onValueChange = { renewalTemplate = it },
                            label = { Text("نص رسالة تنبيه تجديد الاشتراك الافتراضي") },
                            minLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                onSaveSubscriberSettings(
                                    profilesTableName,
                                    subscriptionsTableName,
                                    plansTableName,
                                    subNameColumn,
                                    subPhoneColumn,
                                    subPlanColumn,
                                    subStartDateColumn,
                                    subEndDateColumn,
                                    subStatusColumn,
                                    subOptOutColumn,
                                    renewalTemplate,
                                    edgeFunctionName,
                                    gatewayToken
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("save_subscriber_settings_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("حفظ وتحديث المشتركين", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                // 5. Independent Reward SMS Queue Card (public.reward_sms_requests)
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
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsSectionHeader(
                                icon = Icons.Default.CardGiftcard,
                                title = "بوابة رسائل المكافآت المستقلة",
                                subtitle = "جدول public.reward_sms_requests (منفصل عن OTP)",
                                tint = EmeraldVibrant,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = rewardGatewayEnabled,
                                onCheckedChange = { rewardGatewayEnabled = it },
                                modifier = Modifier.testTag("reward_gateway_enabled_switch")
                            )
                        }

                        Surface(
                            color = EmeraldVibrant.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, EmeraldVibrant.copy(alpha = 0.25f))
                        ) {
                            Text(
                                text = "إرسال رسائل المكافآت وتحديث حالتها فقط (PENDING / RETRY ← SENT / FAILED) دون منح مكافآت أو تعديل الاشتراكات. معرّف external_message_id هو معرّف تتبع داخلي من البوابة وليس معرّف شركة الاتصالات.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(10.dp)
                            )
                        }

                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(
                                value = rewardFunctionName,
                                onValueChange = { rewardFunctionName = it },
                                label = { Text("Reward Edge Function (reward-sms-gateway)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("reward_function_name_input")
                            )

                            OutlinedTextField(
                                value = rewardToken,
                                onValueChange = { rewardToken = it },
                                label = {
                                    Text(
                                        if (state.hasStoredRewardToken && rewardToken.isBlank())
                                            "REWARD_SMS_GATEWAY_TOKEN (محفوظ ومشفّر)"
                                        else "REWARD_SMS_GATEWAY_TOKEN (رمز الخادم)"
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                                trailingIcon = {
                                    IconButton(onClick = { showRewardToken = !showRewardToken }) {
                                        Icon(
                                            imageVector = if (showRewardToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = "إظهار أو إخفاء رمز بوابة المكافآت"
                                        )
                                    }
                                },
                                visualTransformation = if (showRewardToken) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("reward_gateway_token_input")
                            )
                        }

                        state.rewardTestMessage?.let { msg ->
                            val success = state.rewardTestSuccess == true
                            Surface(
                                color = (if (success) EmeraldVibrant else CrimsonError).copy(alpha = 0.1f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, (if (success) EmeraldVibrant else CrimsonError).copy(alpha = 0.35f))
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (success) EmeraldVibrant else CrimsonError,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                onTestRewardConnection(supabaseUrl, apiKey, rewardFunctionName, rewardToken)
                            },
                            enabled = !state.isTestingRewardConnection,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("test_reward_gateway_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            if (state.isTestingRewardConnection) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.WifiTethering, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("اختبار اتصال بوابة المكافآت")
                        }

                        Button(
                            onClick = {
                                onSaveRewardSettings(rewardGatewayEnabled, rewardFunctionName, rewardToken)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("save_reward_gateway_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("حفظ إعدادات المكافآت", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                // 6. Transparent Android Background & SMS Limitations Card
                AndroidLimitationsCard()
            }
        }
    }
}

@Composable
private fun SimOptionRow(
    selected: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        },
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            modifier = Modifier.size(38.dp),
            shape = RoundedCornerShape(11.dp),
            color = tint.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, tint.copy(alpha = 0.25f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
