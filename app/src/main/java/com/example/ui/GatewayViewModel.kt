package com.example.ui

import android.Manifest
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.OtpGatewayApp
import com.example.data.local.GatewayConfig
import com.example.data.local.MessageCounts
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.local.SmsMessageType
import com.example.data.local.SmsSourceQueue
import com.example.util.SmsMessageCategoryResolver
import com.example.data.local.SupabaseKeySecurity
import com.example.service.GatewayWatchdogJobService
import com.example.service.OtpGatewayService
import com.example.sms.SimSlotInfo
import com.example.util.DeviceReadinessState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LogFilter(val labelArabic: String) {
    ALL("الكل"),
    OTP("رموز التحقق"),
    REWARDS("المكافآت"),
    MARKETING("الحملات والتجديد"),
    SENT("المرسلة"),
    PENDING("المعلقة"),
    FAILED("الفاشلة")
}

data class PermissionStatusState(
    val hasSendSms: Boolean = false,
    val hasReadPhoneState: Boolean = false,
    val hasPostNotifications: Boolean = true,
    val isBatteryOptimizationIgnored: Boolean = false
) {
    val allCoreGranted: Boolean
        get() = hasSendSms && hasReadPhoneState && hasPostNotifications
}

data class GatewayUiState(
    val config: GatewayConfig = GatewayConfig(),
    val apiKeyMaskedInput: String = "",
    val hasStoredApiKey: Boolean = false,
    val hasStoredGatewayToken: Boolean = false,
    val hasStoredRewardToken: Boolean = false,
    val counts: MessageCounts = MessageCounts(),
    val messages: List<OtpMessageEntity> = emptyList(),
    val filteredMessages: List<OtpMessageEntity> = emptyList(),
    val selectedFilter: LogFilter = LogFilter.ALL,
    val searchQuery: String = "",
    val isServiceRunning: Boolean = false,
    val isSyncing: Boolean = false,
    val sims: List<SimSlotInfo> = emptyList(),
    val permissions: PermissionStatusState = PermissionStatusState(),
    val readiness: DeviceReadinessState = DeviceReadinessState(),
    val isTestingConnection: Boolean = false,
    val connectionTestMessage: String? = null,
    val connectionTestSuccess: Boolean? = null,
    val isTestingRewardConnection: Boolean = false,
    val rewardTestMessage: String? = null,
    val rewardTestSuccess: Boolean? = null,
    val isSendingTestSms: Boolean = false
)

class GatewayViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as OtpGatewayApp
    private val dao = app.database.otpMessageDao()
    private val preferences = app.preferences
    private val secretStorage = app.secretStorage
    private val supabaseClient = app.supabaseClient
    private val simCardManager = app.simCardManager
    private val engine = app.engine

    private val _selectedFilter = MutableStateFlow(LogFilter.ALL)
    private val _searchQuery = MutableStateFlow("")
    private val _sims = MutableStateFlow<List<SimSlotInfo>>(emptyList())
    private val _permissions = MutableStateFlow(PermissionStatusState())
    private val _readiness = MutableStateFlow(DeviceReadinessState())
    private val _hasStoredApiKey = MutableStateFlow(secretStorage.hasApiKey())
    private val _hasStoredGatewayToken = MutableStateFlow(secretStorage.hasGatewayFunctionToken())
    private val _hasStoredRewardToken = MutableStateFlow(secretStorage.hasRewardGatewayToken())
    private val _isTestingConnection = MutableStateFlow(false)
    private val _connectionTestMessage = MutableStateFlow<String?>(null)
    private val _connectionTestSuccess = MutableStateFlow<Boolean?>(null)
    private val _isTestingRewardConnection = MutableStateFlow(false)
    private val _rewardTestMessage = MutableStateFlow<String?>(null)
    private val _rewardTestSuccess = MutableStateFlow<Boolean?>(null)
    private val _isSendingTestSms = MutableStateFlow(false)

    private val _snackbarEvents = MutableSharedFlow<String>()
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    val uiState: StateFlow<GatewayUiState> = combine(
        preferences.configFlow,
        dao.observeCounts(),
        dao.observeAllMessages(),
        _selectedFilter,
        _searchQuery,
        OtpGatewayService.isRunning,
        engine.isSyncing,
        _sims,
        _permissions,
        _hasStoredApiKey,
        _isTestingConnection,
        _connectionTestMessage,
        _connectionTestSuccess,
        _isSendingTestSms
    ) { values ->
        val config = values[0] as GatewayConfig
        val counts = values[1] as MessageCounts
        @Suppress("UNCHECKED_CAST")
        val allMessages = values[2] as List<OtpMessageEntity>
        val filter = values[3] as LogFilter
        val query = values[4] as String
        val serviceRunning = values[5] as Boolean
        val syncing = values[6] as Boolean
        @Suppress("UNCHECKED_CAST")
        val simList = values[7] as List<SimSlotInfo>
        val permState = values[8] as PermissionStatusState
        val hasApiKey = values[9] as Boolean
        val testingConn = values[10] as Boolean
        val connMsg = values[11] as String?
        val connSuccess = values[12] as Boolean?
        val sendingTest = values[13] as Boolean

        val filtered = allMessages.filter { msg ->
            val matchesFilter = when (filter) {
                LogFilter.ALL -> true
                LogFilter.OTP -> msg.messageType == SmsMessageType.OTP.name
                LogFilter.REWARDS -> msg.sourceQueue == SmsSourceQueue.REWARD_SMS_REQUESTS.name ||
                    msg.messageType in SmsMessageCategoryResolver.REWARD_QUEUE_TYPES
                LogFilter.MARKETING -> msg.messageType == SmsMessageType.RENEWAL.name || msg.messageType == SmsMessageType.CAMPAIGN.name
                LogFilter.SENT -> msg.status == OtpStatus.SENT
                LogFilter.PENDING -> msg.status == OtpStatus.PENDING ||
                    msg.status == OtpStatus.SENDING ||
                    msg.status == OtpStatus.RETRY_WAIT
                LogFilter.FAILED -> msg.status == OtpStatus.FAILED
            }
            val q = query.trim()
            val matchesQuery = q.isEmpty() ||
                msg.phoneNormalized.contains(q, ignoreCase = true) ||
                msg.phoneRaw.contains(q, ignoreCase = true) ||
                msg.otpCode.contains(q, ignoreCase = true) ||
                (msg.recipientName?.contains(q, ignoreCase = true) == true) ||
                (msg.externalMessageId?.contains(q, ignoreCase = true) == true) ||
                msg.messageBody.contains(q, ignoreCase = true)
            matchesFilter && matchesQuery
        }

        GatewayUiState(
            config = config,
            hasStoredApiKey = hasApiKey,
            hasStoredGatewayToken = _hasStoredGatewayToken.value,
            hasStoredRewardToken = _hasStoredRewardToken.value,
            counts = counts,
            messages = allMessages,
            filteredMessages = filtered,
            selectedFilter = filter,
            searchQuery = query,
            isServiceRunning = serviceRunning,
            isSyncing = syncing,
            sims = simList,
            permissions = permState,
            readiness = _readiness.value,
            isTestingConnection = testingConn,
            connectionTestMessage = connMsg,
            connectionTestSuccess = connSuccess,
            isTestingRewardConnection = _isTestingRewardConnection.value,
            rewardTestMessage = _rewardTestMessage.value,
            rewardTestSuccess = _rewardTestSuccess.value,
            isSendingTestSms = sendingTest
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = GatewayUiState()
    )

    private var networkCallbackRegistered = false
    private var environmentReceiverRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshEnvironment()
        }

        override fun onLost(network: Network) {
            refreshEnvironment()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            refreshEnvironment()
        }
    }

    private val environmentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshEnvironment()
        }
    }

    init {
        refreshEnvironment()
        registerEnvironmentMonitors()
    }

    private fun registerEnvironmentMonitors() {
        val ctx = getApplication<Application>()
        if (!networkCallbackRegistered) {
            runCatching {
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                val req = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm?.registerNetworkCallback(req, networkCallback)
                networkCallbackRegistered = cm != null
            }
        }
        if (!environmentReceiverRegistered) {
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
                    addAction("android.intent.action.SIM_STATE_CHANGED")
                    addAction("android.telephony.action.DEFAULT_SUBSCRIPTION_CHANGED")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ctx.registerReceiver(environmentReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    ctx.registerReceiver(environmentReceiver, filter)
                }
                environmentReceiverRegistered = true
            }
        }
    }

    override fun onCleared() {
        val ctx = getApplication<Application>()
        if (networkCallbackRegistered) {
            runCatching {
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                cm?.unregisterNetworkCallback(networkCallback)
            }
            networkCallbackRegistered = false
        }
        if (environmentReceiverRegistered) {
            runCatching { ctx.unregisterReceiver(environmentReceiver) }
            environmentReceiverRegistered = false
        }
        super.onCleared()
    }

    fun refreshEnvironment() {
        val ctx = getApplication<Application>()
        val hasSms = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        val hasPhone = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryIgnored = pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: false

        _permissions.value = PermissionStatusState(
            hasSendSms = hasSms,
            hasReadPhoneState = hasPhone,
            hasPostNotifications = hasNotif,
            isBatteryOptimizationIgnored = batteryIgnored
        )
        _readiness.value = app.readinessChecker.check()
        _sims.value = simCardManager.getActiveSims().sims
        _hasStoredApiKey.value = secretStorage.hasApiKey()
        _hasStoredGatewayToken.value = secretStorage.hasGatewayFunctionToken()
        _hasStoredRewardToken.value = secretStorage.hasRewardGatewayToken()
    }

    fun refreshSecretFlags() {
        _hasStoredApiKey.value = secretStorage.hasApiKey()
        _hasStoredGatewayToken.value = secretStorage.hasGatewayFunctionToken()
        _hasStoredRewardToken.value = secretStorage.hasRewardGatewayToken()
    }

    fun getStoredApiKey(): String = secretStorage.getSupabaseApiKey()

    fun getStoredGatewayToken(): String = secretStorage.getGatewayFunctionToken()

    fun getStoredRewardToken(): String = secretStorage.getRewardGatewayToken()

    fun toggleGateway() {
        viewModelScope.launch {
            refreshEnvironment()
            val state = uiState.value
            val willEnable = !state.config.gatewayEnabled
            if (willEnable) {
                if (!state.permissions.hasSendSms) {
                    _snackbarEvents.emit("يجب منح صلاحية إرسال الرسائل (SEND_SMS) لتشغيل البوابة")
                    return@launch
                }
                if (state.config.supabaseUrl.isBlank() || !secretStorage.hasApiKey()) {
                    _snackbarEvents.emit("يرجى ضبط رابط ومفتاح Supabase في الإعدادات أولاً")
                    return@launch
                }
                preferences.setGatewayEnabled(true)
                GatewayWatchdogJobService.schedule(app)
                OtpGatewayService.start(app)
                if (state.config.useEdgeFunctionForSubscribers && !secretStorage.hasGatewayFunctionToken()) {
                    _snackbarEvents.emit("تنبيه: شُغِّلت البوابة لكن SMS_GATEWAY_TOKEN غير محفوظ — أدخله في الإعدادات لمنع خطأ 401 / 42501 عند قراءة otp_requests.")
                } else {
                    _snackbarEvents.emit("تم تشغيل بوابة إرسال رموز التحقق")
                }
            } else {
                preferences.setGatewayEnabled(false)
                GatewayWatchdogJobService.cancel(app)
                OtpGatewayService.stop(app)
                _snackbarEvents.emit("تم إيقاف البوابة")
            }
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            val state = uiState.value
            if (state.isServiceRunning) {
                OtpGatewayService.syncNow(app)
            } else {
                val summary = engine.runCycle()
                val msg = when {
                    summary.error != null -> summary.error
                    summary.fetchedCount > 0 || summary.dispatchedCount > 0 ->
                        "تم جلب ${summary.fetchedCount} طلب وإرسال ${summary.dispatchedCount} رسالة"
                    !summary.warning.isNullOrBlank() -> summary.warning
                    else -> "اكتملت المزامنة: لا توجد طلبات معلقة حالياً"
                }
                _snackbarEvents.emit(msg)
            }
        }
    }

    fun selectSim(subscriptionId: Int) {
        viewModelScope.launch {
            preferences.setSelectedSubscriptionId(subscriptionId)
            val label = simCardManager.resolveSimLabel(subscriptionId)
            _snackbarEvents.emit("تم تحديد شريحة الإرسال: $label")
        }
    }

    fun saveSettings(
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
        gatewayTokenInput: String = ""
    ) {
        viewModelScope.launch {
            if (apiKey.isNotBlank() && SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
                _snackbarEvents.emit(SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE)
                return@launch
            }
            val cleanGatewayToken = gatewayTokenInput.trim()
            if (cleanGatewayToken.isNotBlank() && SupabaseKeySecurity.isServiceRoleKey(cleanGatewayToken)) {
                _snackbarEvents.emit(SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE)
                return@launch
            }
            preferences.updateConnectionSettings(
                supabaseUrl = supabaseUrl,
                tableName = tableName,
                phoneColumn = phoneColumn,
                codeColumn = codeColumn,
                messageColumn = messageColumn,
                statusColumn = statusColumn,
                pollIntervalSeconds = pollIntervalSeconds,
                maxRetries = maxRetries,
                smsTemplate = smsTemplate,
                autoStartOnBoot = autoStartOnBoot
            )
            if (apiKey.isNotBlank()) {
                secretStorage.saveSupabaseApiKey(apiKey)
            }
            if (cleanGatewayToken.isNotBlank()) {
                secretStorage.saveGatewayFunctionToken(cleanGatewayToken)
            }
            _hasStoredApiKey.value = secretStorage.hasApiKey()
            _hasStoredGatewayToken.value = secretStorage.hasGatewayFunctionToken()
            val savedTokenNote = if (_hasStoredGatewayToken.value) {
                " ورمز SMS_GATEWAY_TOKEN"
            } else {
                " (تنبيه: لم يُحفظ SMS_GATEWAY_TOKEN بعد)"
            }
            _snackbarEvents.emit("تم حفظ الإعدادات وتشفير مفتاح anon$savedTokenNote بنجاح")
        }
    }

    fun testConnection(
        supabaseUrl: String,
        apiKeyInput: String,
        tableName: String,
        phoneColumn: String,
        codeColumn: String,
        messageColumn: String,
        statusColumn: String,
        gatewayTokenInput: String = ""
    ) {
        viewModelScope.launch {
            _isTestingConnection.value = true
            _connectionTestMessage.value = null
            _connectionTestSuccess.value = null

            val effectiveKey = apiKeyInput.trim().ifBlank { secretStorage.getSupabaseApiKey() }
            val tempConfig = uiState.value.config.copy(
                supabaseUrl = supabaseUrl.trim().trimEnd('/'),
                tableName = tableName.trim().ifBlank { "otp_requests" },
                phoneColumn = phoneColumn.trim().ifBlank { "phone" },
                codeColumn = codeColumn.trim().ifBlank { "otp_code" },
                messageColumn = messageColumn.trim().ifBlank { "message" },
                statusColumn = statusColumn.trim().ifBlank { "status" }
            )

            val effectiveGatewayToken = gatewayTokenInput.trim().ifBlank {
                secretStorage.getGatewayFunctionToken()
            }
            val result = supabaseClient.testConnection(
                config = tempConfig,
                apiKey = effectiveKey,
                gatewayToken = effectiveGatewayToken
            )
            _isTestingConnection.value = false
            if (result.isSuccess) {
                _connectionTestSuccess.value = true
                _connectionTestMessage.value = result.getOrNull()
            } else {
                _connectionTestSuccess.value = false
                _connectionTestMessage.value = result.exceptionOrNull()?.message
                    ?: "تعذر الاتصال بخادم Supabase"
            }
        }
    }

    fun saveRewardGatewaySettings(
        enabled: Boolean,
        functionName: String,
        rewardTokenInput: String
    ) {
        viewModelScope.launch {
            if (rewardTokenInput.isNotBlank() && SupabaseKeySecurity.isServiceRoleKey(rewardTokenInput)) {
                _snackbarEvents.emit(SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE)
                return@launch
            }
            preferences.updateRewardGatewaySettings(enabled = enabled, functionName = functionName)
            if (rewardTokenInput.isNotBlank()) {
                secretStorage.saveRewardGatewayToken(rewardTokenInput)
            }
            _hasStoredRewardToken.value = secretStorage.hasRewardGatewayToken()
            _snackbarEvents.emit("تم حفظ إعدادات بوابة المكافآت وتشفير الرمز بنجاح")
        }
    }

    fun testRewardGatewayConnection(
        supabaseUrl: String,
        apiKeyInput: String,
        functionName: String,
        rewardTokenInput: String
    ) {
        viewModelScope.launch {
            _isTestingRewardConnection.value = true
            _rewardTestMessage.value = null
            _rewardTestSuccess.value = null

            val effectiveKey = apiKeyInput.trim().ifBlank { secretStorage.getSupabaseApiKey() }
            val effectiveToken = rewardTokenInput.trim().ifBlank { secretStorage.getRewardGatewayToken() }
            val tempConfig = uiState.value.config.copy(
                supabaseUrl = supabaseUrl.trim().trimEnd('/'),
                rewardFunctionName = functionName.trim().ifBlank { GatewayConfig.DEFAULT_REWARD_FUNCTION_NAME }
            )

            val result = app.rewardGatewayClient.testConnection(
                config = tempConfig,
                anonApiKey = effectiveKey,
                rewardToken = effectiveToken
            )
            _isTestingRewardConnection.value = false
            if (result.isSuccess) {
                _rewardTestSuccess.value = true
                _rewardTestMessage.value = result.getOrNull()
            } else {
                _rewardTestSuccess.value = false
                _rewardTestMessage.value = result.exceptionOrNull()?.message
                    ?: "تعذر الاتصال بدالة reward-sms-gateway"
            }
        }
    }

    fun sendRealTestSms(rawPhone: String, code: String) {
        viewModelScope.launch {
            _isSendingTestSms.value = true
            val result = engine.sendTestSms(rawPhone, code)
            _isSendingTestSms.value = false
            if (result.isSuccess) {
                _snackbarEvents.emit(result.getOrNull() ?: "تم تسليم الرسالة للشريحة")
            } else {
                _snackbarEvents.emit(result.exceptionOrNull()?.message ?: "فشل إرسال الرسالة التجريبية")
            }
        }
    }

    fun retryMessage(id: String, allowUncertainRetry: Boolean = false) {
        viewModelScope.launch {
            val queued = engine.retryMessage(id, allowUncertainRetry = allowUncertainRetry)
            if (queued) {
                if (uiState.value.isServiceRunning) {
                    OtpGatewayService.syncNow(app)
                } else {
                    engine.runCycle()
                }
                _snackbarEvents.emit("تمت إعادة جدولة الرسالة للإرسال بمحاولة جديدة مستقلة")
            } else {
                _snackbarEvents.emit("تم إيقاف إعادة الإرسال لحماية المستخدم من تكرار رمز التحقق")
            }
        }
    }

    fun deleteMessage(id: String) {
        viewModelScope.launch {
            dao.deleteById(id)
        }
    }

    fun clearSentLogs() {
        viewModelScope.launch {
            dao.clearSentLogs()
            _snackbarEvents.emit("تم مسح سجل الرسائل المرسلة")
        }
    }

    fun setFilter(filter: LogFilter) {
        _selectedFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    companion object {
        val SUPABASE_SQL_SCHEMA = """
            -- جدول طلبات الإرسال الموحد (OTP + رسائل المكافآت)
            -- لا يعدّل تطبيق SMS Gateway الاشتراكات أو المكافآت مطلقاً
            CREATE TABLE IF NOT EXISTS public.otp_requests (
              id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
              phone text NOT NULL,
              otp_code text,
              message text,
              request_type text NOT NULL DEFAULT 'otp', -- 'otp' أو 'reward'
              recipient_name text,
              reward_type text,
              reward_value text,
              reward_reason text,
              reward_details text,
              source_app text DEFAULT 'smart_worker',
              is_authorized boolean NOT NULL DEFAULT false, -- fail-closed: يجب أن يضبط SMS Hook القيمة true صراحةً لطلبات OTP الموثوقة
              status text NOT NULL DEFAULT 'pending',
              retry_count integer NOT NULL DEFAULT 0,
              error_message text,
              gateway_id text,
              sim_info text,
              attempt_id text,
              is_uncertain boolean NOT NULL DEFAULT false,
              idempotency_key text,
              created_at timestamptz NOT NULL DEFAULT now(),
              sent_at timestamptz
            );

            CREATE INDEX IF NOT EXISTS idx_otp_requests_status_created
              ON public.otp_requests (status, created_at ASC);

            CREATE UNIQUE INDEX IF NOT EXISTS idx_otp_requests_idempotency_key
              ON public.otp_requests (idempotency_key)
              WHERE idempotency_key IS NOT NULL;
        """.trimIndent()
    }
}
