package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.OtpGatewayApp
import com.example.data.local.CampaignCategory
import com.example.data.local.CampaignSummaryRow
import com.example.data.local.GatewayConfig
import com.example.data.local.OptOutEntity
import com.example.data.local.OtpMessageEntity
import com.example.data.remote.SubscriberInfo
import com.example.data.remote.SubscriberStats
import com.example.data.remote.SubscriptionStatus
import com.example.service.OtpGatewayService
import com.example.sms.SimSlotInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class SubscriberStatusFilter(val labelArabic: String) {
    ALL("الكل"),
    ACTIVE("نشط"),
    EXPIRING_SOON("قريب الانتهاء"),
    EXPIRED("منتهي")
}

enum class ExpiryWindowFilter(val labelArabic: String, val maxDays: Int?) {
    ANY("كل المدد", null),
    DAYS_3("خلال 3 أيام", 3),
    DAYS_7("خلال 7 أيام", 7),
    DAYS_15("خلال 15 يوماً", 15)
}

enum class CampaignAudience(val labelArabic: String) {
    ALL("جميع المشتركين"),
    ACTIVE_ONLY("المشتركين النشطين فقط"),
    EXPIRING_SOON("قريبو الانتهاء"),
    EXPIRED_ONLY("المنتهية باقاتهم"),
    CUSTOM("مجموعة محددة")
}

data class AudienceEstimate(
    val matchingCount: Int = 0,
    val validDeliverableCount: Int = 0,
    val optedOutCount: Int = 0,
    val invalidOrDuplicateCount: Int = 0
)

data class SubscribersUiState(
    val config: GatewayConfig = GatewayConfig(),
    val hasStoredApiKey: Boolean = false,
    val sims: List<SimSlotInfo> = emptyList(),
    val subscribers: List<SubscriberInfo> = emptyList(),
    val filteredSubscribers: List<SubscriberInfo> = emptyList(),
    val stats: SubscriberStats = SubscriberStats(),
    val statusFilter: SubscriberStatusFilter = SubscriberStatusFilter.ALL,
    val expiryWindowFilter: ExpiryWindowFilter = ExpiryWindowFilter.ANY,
    val searchQuery: String = "",
    val selectedIds: Set<String> = emptySet(),
    val isLoadingSubscribers: Boolean = false,
    val subscribersError: String? = null,
    val lastFetchedAt: Long = 0L,
    val campaigns: List<CampaignSummaryRow> = emptyList(),
    val marketingLogs: List<OtpMessageEntity> = emptyList(),
    val selectedCampaignId: String? = null,
    val selectedCampaignLogs: List<OtpMessageEntity> = emptyList(),
    val optOutList: List<OptOutEntity> = emptyList(),
    val isSending: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class SubscribersViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as OtpGatewayApp
    private val preferences = app.preferences
    private val secretStorage = app.secretStorage
    private val supabaseClient = app.supabaseClient
    private val simCardManager = app.simCardManager
    private val engine = app.engine
    private val otpDao = app.database.otpMessageDao()
    private val campaignDao = app.database.campaignDao()
    private val optOutDao = app.database.optOutDao()

    private val _rawSubscribers = MutableStateFlow<List<SubscriberInfo>>(emptyList())
    private val _statusFilter = MutableStateFlow(SubscriberStatusFilter.ALL)
    private val _expiryWindowFilter = MutableStateFlow(ExpiryWindowFilter.ANY)
    private val _searchQuery = MutableStateFlow("")
    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _isLoadingSubscribers = MutableStateFlow(false)
    private val _subscribersError = MutableStateFlow<String?>(null)
    private val _lastFetchedAt = MutableStateFlow(0L)
    private val _selectedCampaignId = MutableStateFlow<String?>(null)
    private val _isSending = MutableStateFlow(false)
    private val _sims = MutableStateFlow<List<SimSlotInfo>>(emptyList())

    private val _snackbarEvents = MutableSharedFlow<String>()
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private val selectedCampaignLogsFlow = _selectedCampaignId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else otpDao.observeMessagesByCampaign(id)
    }

    private data class CoreInputs(
        val config: GatewayConfig,
        val rawSubs: List<SubscriberInfo>,
        val optOuts: List<OptOutEntity>,
        val statusFilter: SubscriberStatusFilter,
        val windowFilter: ExpiryWindowFilter,
        val query: String,
        val selectedIds: Set<String>
    )

    private val coreFlow = combine(
        preferences.configFlow,
        _rawSubscribers,
        optOutDao.observeAll(),
        _statusFilter,
        _expiryWindowFilter,
        _searchQuery,
        _selectedIds
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        CoreInputs(
            config = values[0] as GatewayConfig,
            rawSubs = values[1] as List<SubscriberInfo>,
            optOuts = values[2] as List<OptOutEntity>,
            statusFilter = values[3] as SubscriberStatusFilter,
            windowFilter = values[4] as ExpiryWindowFilter,
            query = values[5] as String,
            selectedIds = values[6] as Set<String>
        )
    }

    val uiState: StateFlow<SubscribersUiState> = combine(
        coreFlow,
        _isLoadingSubscribers,
        _subscribersError,
        _lastFetchedAt,
        campaignDao.observeCampaignSummaries(),
        otpDao.observeMarketingAndRenewalMessages(),
        _selectedCampaignId,
        selectedCampaignLogsFlow,
        _isSending,
        _sims
    ) { values ->
        val core = values[0] as CoreInputs
        val loading = values[1] as Boolean
        val error = values[2] as String?
        val fetchedAt = values[3] as Long
        @Suppress("UNCHECKED_CAST")
        val campaigns = values[4] as List<CampaignSummaryRow>
        @Suppress("UNCHECKED_CAST")
        val marketingLogs = values[5] as List<OtpMessageEntity>
        val selectedCampId = values[6] as String?
        @Suppress("UNCHECKED_CAST")
        val selectedCampLogs = values[7] as List<OtpMessageEntity>
        val sending = values[8] as Boolean
        @Suppress("UNCHECKED_CAST")
        val sims = values[9] as List<SimSlotInfo>

        val localOptOutPhones = core.optOuts.map { it.phoneNormalized }.toSet()
        val enrichedSubs = core.rawSubs.map { sub ->
            val opted = sub.phoneNormalized != null && sub.phoneNormalized in localOptOutPhones
            sub.copy(localOptOut = opted)
        }

        val stats = SubscriberStats(
            total = enrichedSubs.size,
            active = enrichedSubs.count { it.status == SubscriptionStatus.ACTIVE },
            expiringSoon = enrichedSubs.count { it.status == SubscriptionStatus.EXPIRING_SOON },
            expired = enrichedSubs.count { it.status == SubscriptionStatus.EXPIRED }
        )

        val filtered = filterSubscribers(
            subscribers = enrichedSubs,
            statusFilter = core.statusFilter,
            windowFilter = core.windowFilter,
            query = core.query
        )

        SubscribersUiState(
            config = core.config,
            hasStoredApiKey = secretStorage.hasApiKey(),
            sims = sims,
            subscribers = enrichedSubs,
            filteredSubscribers = filtered,
            stats = stats,
            statusFilter = core.statusFilter,
            expiryWindowFilter = core.windowFilter,
            searchQuery = core.query,
            selectedIds = core.selectedIds,
            isLoadingSubscribers = loading,
            subscribersError = error,
            lastFetchedAt = fetchedAt,
            campaigns = campaigns,
            marketingLogs = marketingLogs,
            selectedCampaignId = selectedCampId,
            selectedCampaignLogs = selectedCampLogs,
            optOutList = core.optOuts,
            isSending = sending
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SubscribersUiState()
    )

    init {
        refreshSims()
        refreshSubscribers(silentIfUnconfigured = true)
    }

    fun refreshSims() {
        _sims.value = simCardManager.getActiveSims().sims
    }

    fun refreshSubscribers(silentIfUnconfigured: Boolean = false) {
        viewModelScope.launch {
            val config = preferences.configFlow.first()
            val apiKey = secretStorage.getSupabaseApiKey()
            if (config.supabaseUrl.isBlank() || apiKey.isBlank()) {
                if (!silentIfUnconfigured) {
                    _subscribersError.value = "يرجى ضبط رابط ومفتاح Supabase في تبويب الإعدادات أولاً"
                }
                return@launch
            }

            _isLoadingSubscribers.value = true
            _subscribersError.value = null
            val result = supabaseClient.fetchSubscribers(config, apiKey)
            _isLoadingSubscribers.value = false

            if (result.isSuccess) {
                val list = result.getOrNull().orEmpty()
                _rawSubscribers.value = list
                _lastFetchedAt.value = System.currentTimeMillis()
                if (!silentIfUnconfigured) {
                    _snackbarEvents.emit("تم تحديث بيانات ${list.size} مشترك من Supabase")
                }
            } else {
                _subscribersError.value = result.exceptionOrNull()?.message
                    ?: "تعذر جلب بيانات المشتركين من Supabase"
            }
        }
    }

    fun setStatusFilter(filter: SubscriberStatusFilter) {
        _statusFilter.value = filter
    }

    fun setExpiryWindowFilter(filter: ExpiryWindowFilter) {
        _expiryWindowFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleSelectSubscriber(id: String) {
        val current = _selectedIds.value.toMutableSet()
        if (!current.add(id)) current.remove(id)
        _selectedIds.value = current
    }

    fun selectAllVisible() {
        val visibleIds = uiState.value.filteredSubscribers.map { it.id }.toSet()
        _selectedIds.value = visibleIds
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
    }

    fun toggleOptOut(subscriber: SubscriberInfo) {
        viewModelScope.launch {
            val phone = subscriber.phoneNormalized
            if (phone == null) {
                _snackbarEvents.emit("لا يمكن تسجيل طلب عدم الإرسال: رقم الهاتف غير صالح")
                return@launch
            }
            if (subscriber.remoteOptOut) {
                _snackbarEvents.emit("المشترك أوقف الرسائل التسويقية من قاعدة البيانات مباشرة")
                return@launch
            }
            if (subscriber.localOptOut) {
                optOutDao.remove(phone)
                _snackbarEvents.emit("تمت إعادة تفعيل استقبال الرسائل لـ ${subscriber.name}")
            } else {
                optOutDao.upsert(
                    OptOutEntity(
                        phoneNormalized = phone,
                        subscriberName = subscriber.name,
                        reason = "طلب المشترك عدم استقبال الرسائل التسويقية"
                    )
                )
                _snackbarEvents.emit("تم حظر الرسائل التسويقية لـ ${subscriber.name} احتراماً لطلبه")
            }
        }
    }

    fun sendSingleRenewal(subscriber: SubscriberInfo, messageBody: String) {
        viewModelScope.launch {
            _isSending.value = true
            val res = engine.sendSingleRenewalSms(subscriber, messageBody)
            _isSending.value = false
            if (res.isSuccess) {
                _snackbarEvents.emit(res.getOrNull() ?: "تم إرسال رسالة التجديد")
            } else {
                _snackbarEvents.emit(res.exceptionOrNull()?.message ?: "تعذر إرسال الرسالة")
            }
        }
    }

    fun sendBatchRenewal(messageBody: String) {
        val selected = uiState.value.subscribers.filter { it.id in uiState.value.selectedIds }
        if (selected.isEmpty()) return
        launchCampaign(
            title = "تنبيه تجديد الاشتراك (${selected.size} مشترك)",
            category = CampaignCategory.RENEWAL,
            messageBody = messageBody,
            audience = CampaignAudience.CUSTOM,
            customSelectedIds = selected.map { it.id }.toSet(),
            clearSubsSelectionAfter = true
        )
    }

    fun launchCampaign(
        title: String,
        category: CampaignCategory,
        messageBody: String,
        audience: CampaignAudience,
        customSelectedIds: Set<String> = emptySet(),
        clearSubsSelectionAfter: Boolean = false
    ) {
        viewModelScope.launch {
            val state = uiState.value
            val targets = resolveAudienceSubscribers(state.subscribers, audience, customSelectedIds)
            if (targets.isEmpty()) {
                _snackbarEvents.emit("لا يوجد مشتركون ضمن الفئة المحددة")
                return@launch
            }

            _isSending.value = true
            val res = engine.enqueueAndDispatchCampaign(
                title = title,
                category = category,
                messageTemplate = messageBody,
                targetAudienceLabel = audience.labelArabic,
                subscribers = targets,
                respectOptOut = true
            )
            _isSending.value = false

            if (res.isSuccess) {
                val summary = res.getOrNull()!!
                if (clearSubsSelectionAfter) {
                    _selectedIds.value = emptySet()
                }
                if (state.config.gatewayEnabled && OtpGatewayService.isRunning.value) {
                    OtpGatewayService.syncNow(app)
                }
                val skippedText = if (summary.skippedOptOutCount > 0) {
                    " (تم استبعاد ${summary.skippedOptOutCount} لطلبهم عدم الاستقبال)"
                } else ""
                _snackbarEvents.emit(
                    "بدأت الحملة لـ ${summary.queuedCount} مستلم$skippedText"
                )
            } else {
                _snackbarEvents.emit(res.exceptionOrNull()?.message ?: "تعذر إطلاق الحملة")
            }
        }
    }

    fun openCampaignDetails(campaignId: String) {
        _selectedCampaignId.value = campaignId
    }

    fun closeCampaignDetails() {
        _selectedCampaignId.value = null
    }

    fun retryMessage(id: String) {
        viewModelScope.launch {
            engine.retryMessage(id)
            engine.runCycle()
            _snackbarEvents.emit("تمت إعادة جدولة الرسالة للإرسال")
        }
    }

    fun saveSubscriberSettings(
        subscribersTableName: String,
        nameColumn: String,
        phoneColumn: String,
        planColumn: String,
        startDateColumn: String,
        endDateColumn: String,
        optOutColumn: String,
        selectQuery: String,
        renewalTemplate: String
    ) {
        viewModelScope.launch {
            preferences.updateSubscribersSettings(
                subscribersTableName = subscribersTableName,
                nameColumn = nameColumn,
                phoneColumn = phoneColumn,
                planColumn = planColumn,
                startDateColumn = startDateColumn,
                endDateColumn = endDateColumn,
                optOutColumn = optOutColumn,
                selectQuery = selectQuery,
                renewalTemplate = renewalTemplate
            )
            _snackbarEvents.emit("تم حفظ إعدادات ربط المشتركين")
            refreshSubscribers(silentIfUnconfigured = false)
        }
    }

    companion object {
        fun filterSubscribers(
            subscribers: List<SubscriberInfo>,
            statusFilter: SubscriberStatusFilter,
            windowFilter: ExpiryWindowFilter,
            query: String
        ): List<SubscriberInfo> {
            val q = query.trim()
            return subscribers.filter { sub ->
                val matchesStatus = when (statusFilter) {
                    SubscriberStatusFilter.ALL -> true
                    SubscriberStatusFilter.ACTIVE -> sub.status == SubscriptionStatus.ACTIVE
                    SubscriberStatusFilter.EXPIRING_SOON -> sub.status == SubscriptionStatus.EXPIRING_SOON
                    SubscriberStatusFilter.EXPIRED -> sub.status == SubscriptionStatus.EXPIRED
                }
                val maxDays = windowFilter.maxDays
                val matchesWindow = if (maxDays == null) {
                    true
                } else {
                    val d = sub.daysRemaining
                    d != null && d in 0..maxDays
                }
                val matchesQuery = q.isEmpty() ||
                    sub.name.contains(q, ignoreCase = true) ||
                    sub.phoneRaw.contains(q, ignoreCase = true) ||
                    (sub.phoneNormalized?.contains(q, ignoreCase = true) == true) ||
                    sub.planName.contains(q, ignoreCase = true)

                matchesStatus && matchesWindow && matchesQuery
            }
        }

        fun resolveAudienceSubscribers(
            subscribers: List<SubscriberInfo>,
            audience: CampaignAudience,
            customIds: Set<String>
        ): List<SubscriberInfo> {
            return when (audience) {
                CampaignAudience.ALL -> subscribers
                CampaignAudience.ACTIVE_ONLY -> subscribers.filter { it.status == SubscriptionStatus.ACTIVE }
                CampaignAudience.EXPIRING_SOON -> subscribers.filter { it.status == SubscriptionStatus.EXPIRING_SOON }
                CampaignAudience.EXPIRED_ONLY -> subscribers.filter { it.status == SubscriptionStatus.EXPIRED }
                CampaignAudience.CUSTOM -> subscribers.filter { it.id in customIds }
            }
        }

        fun estimateAudience(
            subscribers: List<SubscriberInfo>,
            audience: CampaignAudience,
            customIds: Set<String>
        ): AudienceEstimate {
            val matching = resolveAudienceSubscribers(subscribers, audience, customIds)
            val seenPhones = mutableSetOf<String>()
            var deliverable = 0
            var optedOut = 0
            var invalidOrDup = 0
            for (sub in matching) {
                val phone = sub.phoneNormalized
                if (phone == null) {
                    invalidOrDup++
                    continue
                }
                if (sub.isOptedOut) {
                    optedOut++
                    continue
                }
                if (!seenPhones.add(phone)) {
                    invalidOrDup++
                    continue
                }
                deliverable++
            }
            return AudienceEstimate(
                matchingCount = matching.size,
                validDeliverableCount = deliverable,
                optedOutCount = optedOut,
                invalidOrDuplicateCount = invalidOrDup
            )
        }
    }
}
