package com.example.sms

import android.app.Activity
import com.example.data.local.CampaignCategory
import com.example.data.local.CampaignDao
import com.example.data.local.CampaignEntity
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.OptOutDao
import com.example.data.local.OtpMessageDao
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.local.SmsMessageType
import com.example.data.local.SmsSourceQueue
import com.example.data.remote.GatewayHealthState
import com.example.data.remote.MessageTemplatesClient
import com.example.data.remote.RemoteDispatchClaimResult
import com.example.data.remote.RemoteRewardSmsRequest
import com.example.data.remote.RewardSmsGatewayClient
import com.example.data.remote.SubscriberInfo
import com.example.data.remote.SubscriptionDateParser
import com.example.data.remote.SupabaseClient
import com.example.data.templates.ApprovedTemplateKeys
import com.example.data.templates.ReadyMessageCatalog
import com.example.util.DeviceReadinessState
import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
import com.example.util.SmsMessageCategoryResolver
import com.example.util.ReadinessProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class CycleSummary(
    val fetchedCount: Int = 0,
    val dispatchedCount: Int = 0,
    val syncedStatusesCount: Int = 0,
    val error: String? = null,
    val warning: String? = null,
    val skippedClaimCount: Int = 0,
    val alreadyProcessedCount: Int = 0,
    val droppedMalformedCount: Int = 0,
    val usedDirectAnonRest: Boolean = false,
    val otpChannel: String? = null
)

data class CampaignDispatchSummary(
    val campaignId: String,
    val queuedCount: Int,
    val skippedOptOutCount: Int,
    val skippedInvalidOrDuplicateCount: Int,
    val dispatchedNowCount: Int,
    val usedCrossDeviceLock: Boolean = false
)

private class MultiPartAttemptState(val totalParts: Int) {
    val succeededParts: MutableSet<Int> = mutableSetOf()
    val failedParts: MutableSet<Int> = mutableSetOf()
}

class OtpGatewayEngine(
    private val dao: OtpMessageDao,
    private val preferences: GatewayPreferences,
    private val secretStorage: SecretStorage,
    private val supabaseClient: SupabaseClient,
    private val smsDispatcher: SmsDispatcher,
    private val simCardManager: SimCardManager,
    private val campaignDao: CampaignDao? = null,
    private val optOutDao: OptOutDao? = null,
    private val readinessProvider: ReadinessProvider = ReadinessProvider { DeviceReadinessState() },
    private val rewardGatewayClient: RewardSmsGatewayClient = RewardSmsGatewayClient(),
    private val messageTemplatesClient: MessageTemplatesClient = MessageTemplatesClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val batchPaceDelayMs: Long = 350L
) {
    private val cycleMutex = Mutex()
    private val sentPartTrackers = ConcurrentHashMap<String, MultiPartAttemptState>()
    private val deliveredPartTrackers = ConcurrentHashMap<String, MultiPartAttemptState>()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _gatewayHealth = MutableStateFlow(GatewayHealthState())
    val gatewayHealth: StateFlow<GatewayHealthState> = _gatewayHealth.asStateFlow()

    private data class ResolvedTemplateMessage(
        val text: String,
        val templateKey: String,
        val templateVersion: Int?
    )

    suspend fun refreshGatewayHealth(): GatewayHealthState {
        val config = preferences.configFlow.first()
        val apiKey = secretStorage.getSupabaseApiKey()
        val gatewayToken = secretStorage.getGatewayFunctionToken()
        val health = supabaseClient.fetchGatewayHealth(
            config = config,
            apiKey = apiKey,
            gatewayToken = gatewayToken,
            checkedAtMillis = clock()
        )
        _gatewayHealth.value = health
        return health
    }

    /**
     * Safe recovery executed on service start/restart even if polling is paused:
     * recovers stale SENDING (>30s) and expired claimed PENDING OTP rows without auto-resending,
     * then syncs all unsynced outcomes (SENT/FAILED/RETRY_WAIT) back to Supabase.
     */
    suspend fun recoverAndSyncOnStartup() = cycleMutex.withLock {
        val now = clock()
        recoverStaleSending(now)
        val config = preferences.configFlow.first()
        val apiKey = secretStorage.getSupabaseApiKey()
        val readiness = readinessProvider.check()
        if (readiness.isOnline && config.supabaseUrl.isNotBlank() && apiKey.isNotBlank()) {
            val gatewayToken = secretStorage.getGatewayFunctionToken()
            val rewardToken = secretStorage.getRewardGatewayToken()
            val deviceId = preferences.getOrCreateDeviceId()
            syncUnsyncedStatusesWithError(config, apiKey, gatewayToken, rewardToken, deviceId)
        }
    }

    suspend fun runCycle(): CycleSummary = cycleMutex.withLock {
        _isSyncing.value = true
        try {
            val now = clock()
            val config = preferences.configFlow.first()
            val apiKey = secretStorage.getSupabaseApiKey()
            val gatewayToken = secretStorage.getGatewayFunctionToken()
            val rewardToken = secretStorage.getRewardGatewayToken()
            val deviceId = preferences.getOrCreateDeviceId()
            val readiness = readinessProvider.check()

            // 1. Recover stale SENDING messages (timeout > 30s without broadcast)
            recoverStaleSending(now)

            var syncedBack = 0
            var fetched = 0
            var dispatchedImmediate = 0
            val deferredInCycle = mutableSetOf<String>()
            var skippedClaims = 0
            var alreadyProcessed = 0
            var droppedMalformed = 0
            var usedDirectAnonRest = false
            var otpChannel: String? = null
            var fetchError: String? = null
            var fetchWarning: String? = null

            if (!readiness.isOnline) {
                fetchError = readiness.offlineReasonArabic
                if (config.supabaseUrl.isNotBlank() && apiKey.isNotBlank()) {
                    preferences.recordSyncResult(now, fetchError)
                }
            } else {
                // 2. Push any unsynced local outcomes to their respective Supabase queues
                val syncResult = syncUnsyncedStatusesWithError(config, apiKey, gatewayToken, rewardToken, deviceId)
                syncedBack = syncResult.first
                val otpSyncError: String? = syncResult.second

                // 3. Pull pending OTP requests from otp_requests and dispatch EACH immediately.
                // Never claim OTP rows into 'processing' if SEND_SMS permission or SIM readiness is missing,
                // so requests remain safely in 'pending' instead of getting stranded without sending.
                if (config.supabaseUrl.isBlank() || apiKey.isBlank()) {
                    fetchError = "إعدادات اتصال Supabase (الرابط أو مفتاح anon) غير مكتملة"
                    preferences.recordSyncResult(now, fetchError)
                } else if (!smsDispatcher.hasSendSmsPermission()) {
                    fetchError = "تم إيقاف سحب طلبات OTP مؤقتاً: صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة"
                    preferences.recordSyncResult(now, fetchError)
                } else if (!readiness.canDispatchSms) {
                    fetchError = readiness.smsUnavailableReasonArabic
                        ?: "تم إيقاف سحب طلبات OTP مؤقتاً: الهاتف أو شريحة SIM غير جاهزة للإرسال حالياً"
                    preferences.recordSyncResult(now, fetchError)
                } else {
                    val remoteResult = supabaseClient.fetchPendingRequestsWithMeta(
                        config = config,
                        apiKey = apiKey,
                        gatewayToken = gatewayToken
                    )
                    if (remoteResult.isSuccess) {
                        val meta = remoteResult.getOrThrow()
                        val requests = meta.requests
                        otpChannel = meta.channel
                        usedDirectAnonRest = meta.usedDirectAnonRest
                        droppedMalformed = meta.droppedMalformedCount
                        fetchWarning = meta.warning

                        var claimError: String? = null
                        for (req in requests) {
                            val existing = dao.getByRemoteId(req.remoteId)
                            if (existing != null) {
                                alreadyProcessed++
                                continue
                            }

                            val claimRes = supabaseClient.claimRequest(
                                config = config,
                                apiKey = apiKey,
                                remoteId = req.remoteId,
                                deviceId = deviceId,
                                gatewayToken = gatewayToken,
                                expectedPendingStatus = req.rawStatus
                            )
                            if (claimRes.isFailure) {
                                claimError = claimRes.exceptionOrNull()?.message
                                    ?: "تعذر حجز طلب التحقق (${req.remoteId}) في ${config.tableName}"
                                continue
                            }

                            if (!claimRes.getOrDefault(false)) {
                                skippedClaims++
                                continue
                            }

                            fetched++
                            val insertedId = enqueueRemoteRequest(req, config, now)
                            // Dispatch immediately to SIM modem without waiting for other rows or reward queue
                            if (insertedId != null && !req.isRewardRequest) {
                                if (dispatchSingleIfReady(insertedId, config, now, readiness)) {
                                    dispatchedImmediate++
                                } else {
                                    deferredInCycle.add(insertedId)
                                }
                            }
                        }

                        // Surface silent claim returning HTTP 200 [] (0 rows updated — e.g. RLS blocking UPDATE or status mismatch)
                        if (claimError == null && fetched == 0 && skippedClaims > 0) {
                            claimError = "تم العثور على $skippedClaims طلب معلق في «${config.tableName}» لكن تعذر حجزه (أعاد الخادم 0 صفوف محدّثة): تحقق من صلاحية UPDATE أو دالة ${config.otpFunctionName} أو أن الطلب لم يُحجز من جهاز آخر."
                        }

                        val cycleErr = claimError ?: otpSyncError
                        if (cycleErr != null && fetchError == null) {
                            fetchError = cycleErr
                        }
                        preferences.recordSyncResult(
                            timestamp = now,
                            error = cycleErr,
                            warning = fetchWarning,
                            otpChannel = otpChannel
                        )
                    } else {
                        fetchError = remoteResult.exceptionOrNull()?.message ?: otpSyncError
                        preferences.recordSyncResult(now, fetchError)
                    }
                }

                // 3b. Pull independent reward SMS requests from public.reward_sms_requests
                // Never claim reward rows into PROCESSING if SEND_SMS permission or SIM readiness is missing,
                // so requests remain safely queued instead of getting stranded without sending.
                if (config.rewardGatewayEnabled &&
                    config.supabaseUrl.isNotBlank() &&
                    apiKey.isNotBlank() &&
                    rewardToken.isNotBlank() &&
                    smsDispatcher.hasSendSmsPermission() &&
                    readiness.canDispatchSms
                ) {
                    val rewardResult = rewardGatewayClient.fetchPendingRewards(
                        config = config,
                        anonApiKey = apiKey,
                        rewardToken = rewardToken
                    )
                    if (rewardResult.isSuccess) {
                        val rewardRows = rewardResult.getOrNull().orEmpty()
                        for (req in rewardRows) {
                            val namespacedId = "reward:${req.id}"
                            val existing = dao.getByRemoteId(namespacedId)

                            // Never claim or dispatch unauthorized requests (fail-closed)
                            if (!req.authorized) {
                                if (existing == null) {
                                    val previewBody = buildStoredRewardPreviewBody(req)
                                    val resolvedType = SmsMessageCategoryResolver.resolveType(
                                        req.rawMessageType,
                                        req.rewardType,
                                        previewBody
                                    )
                                    dao.insertIfAbsent(
                                        OtpMessageEntity(
                                            id = "reward-${req.id}",
                                            remoteId = namespacedId,
                                            remoteRequestId = req.id,
                                            externalMessageId = req.internalTrackingId,
                                            sourceQueue = SmsSourceQueue.REWARD_SMS_REQUESTS.name,
                                            phoneRaw = req.phoneRaw,
                                            phoneNormalized = req.phoneRaw,
                                            otpCode = "-",
                                            messageBody = previewBody,
                                            status = OtpStatus.FAILED,
                                            retryCount = req.remoteRetryCount,
                                            maxRetries = req.maxRetries,
                                            lastError = buildRewardUnauthorizedReason(req),
                                            syncedToSupabase = true,
                                            createdAt = now,
                                            updatedAt = now,
                                            messageType = resolvedType,
                                            recipientName = PhoneNumberNormalizer.sanitizeField(req.recipientName, 40)
                                                .takeIf { it.isNotBlank() }
                                        )
                                    )
                                }
                                continue
                            }

                            // Never claim or re-send exhausted retry requests
                            if (req.maxRetries > 0 && req.remoteRetryCount >= req.maxRetries) {
                                continue
                            }

                            // Never re-send already SENT, SENDING, queued PENDING, or non-retryable FAILED reward rows
                            val existingNonRetryableFailure = existing != null &&
                                existing.status == OtpStatus.FAILED &&
                                (existing.lastError?.let { err ->
                                    err.contains("غير مصرح") ||
                                        err.contains("رقم هاتف غير صالح") ||
                                        err.contains("شركة الاتصالات") ||
                                        err.contains("رصيد")
                                } == true)
                            if (existing != null && (
                                    existing.status == OtpStatus.SENT ||
                                        existing.status == OtpStatus.SENDING ||
                                        existing.status == OtpStatus.PENDING ||
                                        existingNonRetryableFailure
                                    )
                            ) {
                                continue
                            }

                            val claimed = rewardGatewayClient.claimRewardRequest(
                                config = config,
                                anonApiKey = apiKey,
                                rewardToken = rewardToken,
                                remoteRowId = req.id,
                                deviceId = deviceId
                            ).getOrDefault(false)

                            if (!claimed) continue

                            fetched++
                            enqueueRemoteRewardRequest(req, existing, config, now)
                        }
                    } else if (fetchError == null) {
                        val rawRewardErr = rewardResult.exceptionOrNull()?.message
                            ?: "تعذر جلب طلبات المكافآت"
                        fetchError = if (rawRewardErr.contains("Supabase", ignoreCase = true)) {
                            rawRewardErr
                        } else {
                            "فشل الاتصال بـ Supabase (بوابة المكافآت): $rawRewardErr"
                        }
                        preferences.recordSyncResult(
                            timestamp = now,
                            error = fetchError,
                            warning = fetchWarning,
                            otpChannel = otpChannel
                        )
                    }
                }
            }

            // 4. Dispatch remaining due local messages (OTP retries + Reward + Renewal + Campaign)
            val dispatched = dispatchedImmediate + processDueQueue(config, now, readiness, deferredInCycle)

            // 5. Sync again if online and any immediate validation/authorization errors occurred
            val extraSyncResult = if (readiness.isOnline) {
                syncUnsyncedStatusesWithError(config, apiKey, gatewayToken, rewardToken, deviceId)
            } else {
                0 to null
            }
            val extraSynced = extraSyncResult.first
            val extraSyncError = extraSyncResult.second
            if (extraSyncError != null && fetchError == null) {
                fetchError = extraSyncError
                preferences.recordSyncResult(now, extraSyncError, fetchWarning, otpChannel)
            }

            CycleSummary(
                fetchedCount = fetched,
                dispatchedCount = dispatched,
                syncedStatusesCount = syncedBack + extraSynced,
                error = fetchError,
                warning = fetchWarning,
                skippedClaimCount = skippedClaims,
                alreadyProcessedCount = alreadyProcessed,
                droppedMalformedCount = droppedMalformed,
                usedDirectAnonRest = usedDirectAnonRest,
                otpChannel = otpChannel
            )
        } finally {
            _isSyncing.value = false
        }
    }

    /**
     * Enqueues and dispatches a marketing campaign or batch renewal via the real SIM SMS gateway.
     * - Strictly requires a valid, non-email, confirmed phone number.
     * - Merges remote Supabase `sms_opt_outs`, profile/subscription opt-out flags, and local opt-out table.
     * - Uses atomic remote claim (`sms_campaign_dispatches`) when available to prevent duplicate sends across devices,
     *   and always enforces local Room unique index `(campaignId, phoneNormalized)`.
     */
    suspend fun enqueueAndDispatchCampaign(
        title: String,
        category: CampaignCategory,
        messageTemplate: String,
        targetAudienceLabel: String,
        subscribers: List<SubscriberInfo>,
        respectOptOut: Boolean = true,
        customCampaignKey: String? = null
    ): Result<CampaignDispatchSummary> = cycleMutex.withLock {
        if (title.isBlank()) {
            return@withLock Result.failure(IllegalArgumentException("يرجى إدخال عنوان الحملة"))
        }
        if (messageTemplate.isBlank()) {
            return@withLock Result.failure(IllegalArgumentException("يرجى كتابة نص الرسالة"))
        }
        if (!smsDispatcher.hasSendSmsPermission()) {
            return@withLock Result.failure(SecurityException("صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة"))
        }

        val now = clock()
        val config = preferences.configFlow.first()
        val apiKey = secretStorage.getSupabaseApiKey()
        val gatewayToken = secretStorage.getGatewayFunctionToken()
        val deviceId = preferences.getOrCreateDeviceId()
        val campaignId = customCampaignKey?.trim()?.takeIf { it.isNotBlank() }
            ?.replace(Regex("[^a-zA-Z0-9_-]"), "-")
            ?.let { "camp-$it" }
            ?: "camp-${UUID.randomUUID()}"

        val localOptOuts = optOutDao?.getAllOptedOutPhones()?.toSet().orEmpty()
        val remoteOptOutsPair = if (config.supabaseUrl.isNotBlank() && apiKey.isNotBlank()) {
            supabaseClient.fetchRemoteOptOuts(config, apiKey, gatewayToken)
        } else {
            false to emptySet()
        }
        val remoteOptOuts = remoteOptOutsPair.second
        val seenPhones = mutableSetOf<String>()
        val simLabel = simCardManager.resolveSimLabel(config.selectedSubscriptionId)

        var queuedCount = 0
        var skippedOptOut = 0
        var skippedInvalidOrDup = 0
        var usedCrossDeviceLock = false
        var crossDeviceUnavailable = false

        val msgType = if (category == CampaignCategory.RENEWAL) {
            SmsMessageType.RENEWAL.name
        } else {
            SmsMessageType.CAMPAIGN.name
        }

        for (sub in subscribers) {
            // Never send to emails or unverified phone numbers
            if (sub.phoneRaw.contains('@') || (sub.phoneVerificationKnown && !sub.phoneVerified)) {
                skippedInvalidOrDup++
                continue
            }

            val normalizedPhone = sub.phoneNormalized ?: when (val norm = PhoneNumberNormalizer.normalize(sub.phoneRaw)) {
                is PhoneNormalizationResult.Valid -> norm.e164
                is PhoneNormalizationResult.Invalid -> null
            }

            if (normalizedPhone == null) {
                skippedInvalidOrDup++
                continue
            }

            val optedOut = sub.remoteOptOut || sub.localOptOut ||
                normalizedPhone in localOptOuts ||
                normalizedPhone in remoteOptOuts
            if (respectOptOut && optedOut) {
                skippedOptOut++
                continue
            }

            // Enforce single message per phone within the same campaign locally
            if (!seenPhones.add(normalizedPhone) || dao.existsInCampaign(campaignId, normalizedPhone)) {
                skippedInvalidOrDup++
                continue
            }

            // Enforce cross-device deduplication via Supabase when coordination table is configured
            if (!crossDeviceUnavailable && config.supabaseUrl.isNotBlank() && apiKey.isNotBlank()) {
                val dispatchKey = "$campaignId:$normalizedPhone"
                when (
                    supabaseClient.claimCampaignDispatchRemotely(
                        config = config,
                        apiKey = apiKey,
                        dispatchKey = dispatchKey,
                        campaignId = campaignId,
                        phoneNormalized = normalizedPhone,
                        subscriberId = sub.id,
                        gatewayId = deviceId,
                        gatewayToken = gatewayToken
                    )
                ) {
                    RemoteDispatchClaimResult.Claimed -> {
                        usedCrossDeviceLock = true
                    }
                    RemoteDispatchClaimResult.AlreadyClaimed -> {
                        usedCrossDeviceLock = true
                        skippedInvalidOrDup++
                        continue
                    }
                    RemoteDispatchClaimResult.TableNotConfigured -> {
                        crossDeviceUnavailable = true
                    }
                    is RemoteDispatchClaimResult.Error -> {
                        // Fail closed when remote coordinator exists but cannot confirm uniqueness
                        skippedInvalidOrDup++
                        continue
                    }
                }
            }

            val renderedBody = SubscriptionDateParser.renderSubscriberMessage(messageTemplate, sub)
            val entity = OtpMessageEntity(
                id = "${campaignId}-${normalizedPhone}",
                remoteId = null,
                phoneRaw = sub.phoneRaw,
                phoneNormalized = normalizedPhone,
                otpCode = "-",
                messageBody = renderedBody,
                status = OtpStatus.PENDING,
                maxRetries = config.maxRetries,
                simSubscriptionId = config.selectedSubscriptionId,
                simLabel = simLabel,
                syncedToSupabase = true,
                createdAt = now,
                updatedAt = now,
                messageType = msgType,
                campaignId = campaignId,
                recipientName = sub.name
            )
            val insertedRow = dao.insertIfAbsent(entity)
            if (insertedRow != -1L) {
                queuedCount++
            } else {
                skippedInvalidOrDup++
            }
        }

        if (queuedCount == 0) {
            return@withLock Result.failure(
                IllegalStateException(
                    when {
                        skippedOptOut > 0 -> "جميع المشتركين المحددين ألغوا استقبال الرسائل التسويقية أو أرقامهم غير صالحة"
                        else -> "لا يوجد مستلمون بأرقام صالحة ومؤكدة لإرسال الحملة"
                    }
                )
            )
        }

        campaignDao?.insert(
            CampaignEntity(
                id = campaignId,
                title = title.trim(),
                messageBody = messageTemplate.trim(),
                category = category.name,
                targetAudienceLabel = targetAudienceLabel,
                totalRecipients = queuedCount,
                skippedOptOutCount = skippedOptOut,
                skippedDuplicateOrInvalidCount = skippedInvalidOrDup,
                createdAt = now
            )
        )

        val dispatchedNow = processDueQueue(config, now)

        Result.success(
            CampaignDispatchSummary(
                campaignId = campaignId,
                queuedCount = queuedCount,
                skippedOptOutCount = skippedOptOut,
                skippedInvalidOrDuplicateCount = skippedInvalidOrDup,
                dispatchedNowCount = dispatchedNow,
                usedCrossDeviceLock = usedCrossDeviceLock
            )
        )
    }

    suspend fun sendSingleRenewalSms(
        subscriber: SubscriberInfo,
        messageTemplate: String
    ): Result<String> = cycleMutex.withLock {
        if (!smsDispatcher.hasSendSmsPermission()) {
            return@withLock Result.failure(SecurityException("صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة"))
        }

        if (subscriber.phoneRaw.contains('@')) {
            return@withLock Result.failure(
                IllegalArgumentException("لا يمكن إرسال SMS إلى بريد إلكتروني؛ يرجى التأكد من رقم الهاتف")
            )
        }

        if (subscriber.phoneVerificationKnown && !subscriber.phoneVerified) {
            return@withLock Result.failure(
                IllegalStateException("لا يمكن الإرسال: رقم هاتف المشترك (${subscriber.name}) غير مؤكد")
            )
        }

        val normalizedPhone = subscriber.phoneNormalized
            ?: when (val norm = PhoneNumberNormalizer.normalize(subscriber.phoneRaw)) {
                is PhoneNormalizationResult.Valid -> norm.e164
                is PhoneNormalizationResult.Invalid -> {
                    return@withLock Result.failure(IllegalArgumentException(norm.reasonArabic))
                }
            }

        val config = preferences.configFlow.first()
        val apiKey = secretStorage.getSupabaseApiKey()
        val gatewayToken = secretStorage.getGatewayFunctionToken()
        val localOptOuts = optOutDao?.getAllOptedOutPhones()?.toSet().orEmpty()
        val remoteOptOuts = if (config.supabaseUrl.isNotBlank() && apiKey.isNotBlank()) {
            supabaseClient.fetchRemoteOptOuts(config, apiKey, gatewayToken).second
        } else {
            emptySet()
        }
        if (subscriber.isOptedOut || normalizedPhone in localOptOuts || normalizedPhone in remoteOptOuts) {
            return@withLock Result.failure(
                IllegalStateException("هذا المشترك (${subscriber.name}) طلب عدم استقبال الرسائل")
            )
        }

        val now = clock()
        val simLabel = simCardManager.resolveSimLabel(config.selectedSubscriptionId)
        val renderedBody = SubscriptionDateParser.renderSubscriberMessage(messageTemplate, subscriber)
        val id = "renewal-${UUID.randomUUID()}"
        val attemptId = UUID.randomUUID().toString()

        val entity = OtpMessageEntity(
            id = id,
            remoteId = null,
            phoneRaw = subscriber.phoneRaw,
            phoneNormalized = normalizedPhone,
            otpCode = "-",
            messageBody = renderedBody,
            status = OtpStatus.SENDING,
            maxRetries = config.maxRetries,
            simSubscriptionId = config.selectedSubscriptionId,
            simLabel = simLabel,
            smsDispatched = true,
            syncedToSupabase = true,
            createdAt = now,
            updatedAt = now,
            messageType = SmsMessageType.RENEWAL.name,
            campaignId = null,
            recipientName = subscriber.name,
            attemptId = attemptId,
            attemptStartedAt = now,
            isUncertainOutcome = false
        )
        dao.insertIfAbsent(entity)

        return@withLock when (
            val result = smsDispatcher.sendSms(
                localMessageId = id,
                destinationE164 = normalizedPhone,
                body = renderedBody,
                subscriptionId = config.selectedSubscriptionId,
                attemptId = attemptId
            )
        ) {
            is ImmediateDispatchResult.DispatchedToModem -> {
                Result.success("تم إرسال رسالة التجديد إلى ${subscriber.name} ($normalizedPhone)")
            }
            is ImmediateDispatchResult.SimNotReady -> {
                dao.update(
                    entity.copy(
                        status = OtpStatus.PENDING,
                        smsDispatched = false,
                        lastError = result.reasonArabic,
                        updatedAt = clock()
                    )
                )
                Result.failure(IllegalStateException(result.reasonArabic))
            }
            is ImmediateDispatchResult.FailedImmediately -> {
                dao.update(
                    entity.copy(
                        status = OtpStatus.FAILED,
                        lastError = result.reasonArabic,
                        updatedAt = clock()
                    )
                )
                Result.failure(IllegalStateException(result.reasonArabic))
            }
        }
    }

    private suspend fun enqueueRemoteRequest(
        req: com.example.data.remote.RemoteOtpRequest,
        config: GatewayConfig,
        now: Long
    ): String? {
        val isReward = req.isRewardRequest
        val messageType = if (isReward) SmsMessageType.REWARD.name else SmsMessageType.OTP.name
        val cleanRecipientName = PhoneNumberNormalizer.sanitizeField(req.recipientName, 40)
            .takeIf { it.isNotBlank() }

        // 1. Strict source authorization check: never dispatch unauthorized requests
        if (!req.authorized) {
            val rejectionReason = when {
                !req.sourceAppAllowed && !req.authFlagAllowed ->
                    "تم رفض الطلب: المصدر غير مصرح به (${req.sourceApp ?: "غير محدد"}) كما أن is_authorized=${req.rawAuthFlag ?: "false"}"
                !req.sourceAppAllowed ->
                    "تم رفض الطلب: اسم المصدر غير مصرح به أو غير مسجل في القائمة المعتمدة (${req.sourceApp ?: "غير محدد"})"
                else ->
                    "تم رفض الطلب: الحقل is_authorized=${req.rawAuthFlag ?: "false"} غير مصرح به رغم أن المصدر (${req.sourceApp ?: "غير محدد"}) معتمد — تأكد من ضبط is_authorized = true لطلبات OTP في قاعدة البيانات أو SMS Hook"
            }
            dao.insertIfAbsent(
                OtpMessageEntity(
                    id = "remote-${req.remoteId}",
                    remoteId = req.remoteId,
                    sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                    phoneRaw = req.phoneRaw,
                    phoneNormalized = req.phoneRaw,
                    otpCode = if (isReward) "-" else "",
                    messageBody = "",
                    status = OtpStatus.FAILED,
                    maxRetries = config.maxRetries,
                    lastError = rejectionReason,
                    syncedToSupabase = false,
                    createdAt = now,
                    updatedAt = now,
                    messageType = messageType,
                    recipientName = cleanRecipientName
                )
            )
            return null
        }

        // 2. Build message body according to type (Reward vs OTP)
        val rawOriginalMessage = req.customMessage
            ?.replace("\r\n", "\n")
            ?.replace("\r", "\n")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        var resolvedTemplateKey: String? = req.templateKey?.trim()?.takeIf { it.isNotEmpty() }
        var resolvedTemplateVersion: Int? = req.templateVersion
        val messageBody = if (isReward) {
            if (!rawOriginalMessage.isNullOrBlank()) {
                val rewardVars = buildRewardVariableMap(
                    recipientName = cleanRecipientName,
                    rewardType = req.rewardType,
                    rewardValue = req.rewardValue,
                    rewardReason = req.rewardReason,
                    rewardDetails = req.rewardDetails
                )
                ReadyMessageCatalog.renderTemplate(rawOriginalMessage, rewardVars)
            } else {
                val resolvedKey = ApprovedTemplateKeys.resolveRewardTemplateKey(
                    explicitTemplateKey = req.templateKey,
                    rewardType = req.rewardType,
                    messageType = req.requestType
                )
                val resolved = resolveCentralTemplateMessage(
                    config = config,
                    templateKey = resolvedKey,
                    variables = buildRewardVariableMap(
                        recipientName = cleanRecipientName,
                        rewardType = req.rewardType,
                        rewardValue = req.rewardValue,
                        rewardReason = req.rewardReason,
                        rewardDetails = req.rewardDetails
                    ),
                    missingKeyReason = "نص رسالة المكافأة مفقود في قاعدة البيانات ولا يوجد template_key معتمد مطابق — أُلغي الإرسال لمنع استخدام قالب محلي غير معتمد."
                )
                resolved.getOrElse { err ->
                    dao.insertIfAbsent(
                        OtpMessageEntity(
                            id = "remote-${req.remoteId}",
                            remoteId = req.remoteId,
                            sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                            phoneRaw = req.phoneRaw,
                            phoneNormalized = req.phoneRaw,
                            otpCode = "-",
                            messageBody = EMPTY_REWARD_BODY_FALLBACK,
                            status = OtpStatus.FAILED,
                            maxRetries = config.maxRetries,
                            lastError = err.message ?: "تعذر تجهيز نص رسالة المكافأة من القالب المركزي.",
                            syncedToSupabase = false,
                            createdAt = now,
                            updatedAt = now,
                            messageType = SmsMessageType.REWARD.name,
                            recipientName = cleanRecipientName,
                            templateKey = resolvedKey,
                            templateVersion = resolvedTemplateVersion
                        )
                    )
                    return null
                }.let { tmpl ->
                    resolvedTemplateKey = tmpl.templateKey
                    resolvedTemplateVersion = tmpl.templateVersion ?: resolvedTemplateVersion
                    tmpl.text
                }
            }
        } else {
            if (req.otpCode.isBlank()) {
                dao.insertIfAbsent(
                    OtpMessageEntity(
                        id = "remote-${req.remoteId}",
                        remoteId = req.remoteId,
                        sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                        phoneRaw = req.phoneRaw,
                        phoneNormalized = req.phoneRaw,
                        otpCode = "",
                        messageBody = "",
                        status = OtpStatus.FAILED,
                        maxRetries = config.maxRetries,
                        lastError = "رمز التحقق فارغ في قاعدة البيانات",
                        syncedToSupabase = false,
                        createdAt = now,
                        updatedAt = now,
                        messageType = SmsMessageType.OTP.name,
                        templateKey = resolvedTemplateKey,
                        templateVersion = resolvedTemplateVersion
                    )
                )
                return null
            }
            val otpVars = buildMap {
                put("OTP_CODE", req.otpCode)
                put("code", req.otpCode)
                req.expiryMinutes?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    put("EXPIRY_MINUTES", it)
                    put("expiry_minutes", it)
                }
            }
            if (!rawOriginalMessage.isNullOrBlank()) {
                // Keep approved DB OTP text strictly single-segment verbatim — never append signatures.
                ReadyMessageCatalog.renderTemplate(rawOriginalMessage, otpVars)
            } else {
                // Fail-closed: fetch one of the 3 approved DB OTP keys (OTP_ACTIVATION, OTP_PASSWORD_RESET, OTP_PHONE_VERIFICATION)
                val resolvedKey = ApprovedTemplateKeys.resolveOtpTemplateKey(
                    explicitTemplateKey = req.templateKey,
                    purposeOrEvent = req.purpose ?: req.requestType
                )
                val resolved = resolveCentralTemplateMessage(
                    config = config,
                    templateKey = resolvedKey,
                    variables = otpVars,
                    missingKeyReason = "نص رسالة التحقق مفقود في public.otp_requests ولم يُحدَّد template_key معتمد (OTP_ACTIVATION / OTP_PASSWORD_RESET / OTP_PHONE_VERIFICATION) — أُلغي الإرسال دون استخدام قالب محلي بديل."
                )
                resolved.getOrElse { err ->
                    dao.insertIfAbsent(
                        OtpMessageEntity(
                            id = "remote-${req.remoteId}",
                            remoteId = req.remoteId,
                            sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                            phoneRaw = req.phoneRaw,
                            phoneNormalized = req.phoneRaw,
                            otpCode = req.otpCode,
                            messageBody = "",
                            status = OtpStatus.FAILED,
                            maxRetries = config.maxRetries,
                            lastError = err.message ?: "تعذر تجهيز نص رسالة التحقق من القالب المركزي.",
                            syncedToSupabase = false,
                            createdAt = now,
                            updatedAt = now,
                            messageType = SmsMessageType.OTP.name,
                            templateKey = resolvedKey,
                            templateVersion = resolvedTemplateVersion
                        )
                    )
                    return null
                }.let { tmpl ->
                    resolvedTemplateKey = tmpl.templateKey
                    resolvedTemplateVersion = tmpl.templateVersion ?: resolvedTemplateVersion
                    tmpl.text
                }
            }
        }

        return when (val normalized = PhoneNumberNormalizer.normalize(req.phoneRaw)) {
            is PhoneNormalizationResult.Invalid -> {
                dao.insertIfAbsent(
                    OtpMessageEntity(
                        id = "remote-${req.remoteId}",
                        remoteId = req.remoteId,
                        sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                        phoneRaw = req.phoneRaw,
                        phoneNormalized = req.phoneRaw,
                        otpCode = if (isReward) "-" else req.otpCode,
                        messageBody = messageBody,
                        status = OtpStatus.FAILED,
                        maxRetries = config.maxRetries,
                        lastError = normalized.reasonArabic,
                        syncedToSupabase = false,
                        createdAt = now,
                        updatedAt = now,
                        messageType = messageType,
                        recipientName = cleanRecipientName
                    )
                )
                null
            }
            is PhoneNormalizationResult.Valid -> {
                val localId = "remote-${req.remoteId}"
                // Guard against duplicate identical OTP code sent/queued/retrying/uncertain within 120s
                if (!isReward) {
                    val dup = dao.findRecentDuplicateOtp(
                        phoneNormalized = normalized.e164,
                        otpCode = req.otpCode,
                        sinceMillis = now - OTP_DUPLICATE_WINDOW_MS
                    )
                    if (dup != null && dup.id != localId) {
                        val dupReason = when {
                            dup.isUncertainOutcome ->
                                "تم منع تكرار نفس رمز التحقق خلال 120 ثانية — توجد محاولة سابقة نتيجتها غير مؤكدة"
                            dup.status == OtpStatus.RETRY_WAIT ->
                                "تم منع تكرار نفس رمز التحقق خلال 120 ثانية — يوجد طلب سابق بانتظار إعادة المحاولة (RETRY_WAIT)"
                            else ->
                                "تم منع تكرار إرسال نفس رمز التحقق خلال 120 ثانية لنفس الرقم"
                        }
                        dao.insertIfAbsent(
                            OtpMessageEntity(
                                id = localId,
                                remoteId = req.remoteId,
                                sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                                phoneRaw = req.phoneRaw,
                                phoneNormalized = normalized.e164,
                                otpCode = req.otpCode,
                                messageBody = messageBody,
                                status = OtpStatus.FAILED,
                                maxRetries = config.maxRetries,
                                lastError = dupReason,
                                syncedToSupabase = false,
                                createdAt = now,
                                updatedAt = now,
                                messageType = messageType,
                                recipientName = cleanRecipientName,
                                isUncertainOutcome = dup.isUncertainOutcome
                            )
                        )
                        return null
                    }
                }
                val rowId = dao.insertIfAbsent(
                    OtpMessageEntity(
                        id = localId,
                        remoteId = req.remoteId,
                        sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                        phoneRaw = req.phoneRaw,
                        phoneNormalized = normalized.e164,
                        otpCode = if (isReward) "-" else req.otpCode,
                        messageBody = messageBody,
                        status = OtpStatus.PENDING,
                        maxRetries = config.maxRetries,
                        simSubscriptionId = config.selectedSubscriptionId,
                        simLabel = simCardManager.resolveSimLabel(config.selectedSubscriptionId),
                        createdAt = now,
                        updatedAt = now,
                        messageType = messageType,
                        recipientName = cleanRecipientName,
                        templateKey = resolvedTemplateKey,
                        templateVersion = resolvedTemplateVersion
                    )
                )
                if (rowId != -1L) localId else null
            }
        }
    }

    private suspend fun enqueueRemoteRewardRequest(
        req: RemoteRewardSmsRequest,
        existing: OtpMessageEntity?,
        config: GatewayConfig,
        now: Long
    ) {
        val localId = existing?.id ?: "reward-${req.id}"
        val namespacedRemoteId = "reward:${req.id}"
        val trackingId = existing?.externalMessageId ?: req.internalTrackingId
        val cleanRecipientName = PhoneNumberNormalizer.sanitizeField(req.recipientName, 40)
            .takeIf { it.isNotBlank() }
        val effectiveRetries = maxOf(existing?.retryCount ?: 0, req.remoteRetryCount)
        val effectiveMaxRetries = req.maxRetries.coerceIn(0, 10)

        suspend fun saveOrUpdate(entity: OtpMessageEntity) {
            if (existing == null) dao.insertIfAbsent(entity) else dao.update(entity)
        }

        val previewForType = buildStoredRewardPreviewBody(req)
        val resolvedMessageType = SmsMessageCategoryResolver.resolveType(
            req.rawMessageType,
            req.rewardType,
            previewForType
        )

        if (!req.authorized) {
            saveOrUpdate(
                OtpMessageEntity(
                    id = localId,
                    remoteId = namespacedRemoteId,
                    remoteRequestId = req.id,
                    externalMessageId = trackingId,
                    sourceQueue = SmsSourceQueue.REWARD_SMS_REQUESTS.name,
                    phoneRaw = req.phoneRaw,
                    phoneNormalized = req.phoneRaw,
                    otpCode = "-",
                    messageBody = previewForType,
                    status = OtpStatus.FAILED,
                    retryCount = effectiveRetries,
                    maxRetries = effectiveMaxRetries,
                    lastError = buildRewardUnauthorizedReason(req),
                    syncedToSupabase = false,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                    messageType = resolvedMessageType,
                    recipientName = cleanRecipientName
                )
            )
            return
        }

        // Preserve exact original message text from the database without rephrasing or prepending headers.
        // When message body is absent, strictly resolve one of the 6 approved Supabase reward template keys.
        val rawOriginalMessage = req.customMessage
            ?.replace("\r\n", "\n")
            ?.replace("\r", "\n")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val rewardVars = buildRewardVariableMap(
            recipientName = cleanRecipientName,
            rewardType = req.rewardType,
            rewardValue = req.rewardValue,
            rewardReason = req.rewardReason,
            rewardDetails = req.rewardDetails
        )
        var resolvedRewardTemplateKey: String? = req.templateKey?.trim()?.takeIf { it.isNotEmpty() }
        var resolvedRewardTemplateVersion: Int? = req.templateVersion
        val builtBody = if (!rawOriginalMessage.isNullOrBlank()) {
            ReadyMessageCatalog.renderTemplate(rawOriginalMessage, rewardVars)
        } else {
            val resolvedKey = ApprovedTemplateKeys.resolveRewardTemplateKey(
                explicitTemplateKey = req.templateKey,
                rewardType = req.rewardType,
                messageType = resolvedMessageType
            )
            val resolved = resolveCentralTemplateMessage(
                config = config,
                templateKey = resolvedKey,
                variables = rewardVars,
                missingKeyReason = "نص رسالة المكافأة مفقود في reward_sms_requests ولا يوجد قالب معتمد مطابق في public.message_templates — أُلغي الإرسال لمنع استخدام قالب محلي غير معتمد."
            )
            resolved.getOrElse { err ->
                saveOrUpdate(
                    OtpMessageEntity(
                        id = localId,
                        remoteId = namespacedRemoteId,
                        remoteRequestId = req.id,
                        externalMessageId = trackingId,
                        sourceQueue = SmsSourceQueue.REWARD_SMS_REQUESTS.name,
                        phoneRaw = req.phoneRaw,
                        phoneNormalized = req.phoneRaw,
                        otpCode = "-",
                        messageBody = EMPTY_REWARD_BODY_FALLBACK,
                        status = OtpStatus.FAILED,
                        retryCount = effectiveRetries,
                        maxRetries = effectiveMaxRetries,
                        lastError = err.message ?: "تعذر تجهيز نص رسالة المكافأة من القالب المركزي.",
                        syncedToSupabase = false,
                        createdAt = existing?.createdAt ?: now,
                        updatedAt = now,
                        messageType = resolvedMessageType,
                        recipientName = cleanRecipientName,
                        templateKey = resolvedKey,
                        templateVersion = resolvedRewardTemplateVersion
                    )
                )
                return
            }.let { tmpl ->
                resolvedRewardTemplateKey = tmpl.templateKey
                resolvedRewardTemplateVersion = tmpl.templateVersion ?: resolvedRewardTemplateVersion
                tmpl.text
            }
        }

        when (val normalized = PhoneNumberNormalizer.normalize(req.phoneRaw)) {
            is PhoneNormalizationResult.Invalid -> {
                saveOrUpdate(
                    OtpMessageEntity(
                        id = localId,
                        remoteId = namespacedRemoteId,
                        remoteRequestId = req.id,
                        externalMessageId = trackingId,
                        sourceQueue = SmsSourceQueue.REWARD_SMS_REQUESTS.name,
                        phoneRaw = req.phoneRaw,
                        phoneNormalized = req.phoneRaw,
                        otpCode = "-",
                        messageBody = builtBody,
                        status = OtpStatus.FAILED,
                        retryCount = effectiveRetries,
                        maxRetries = effectiveMaxRetries,
                        lastError = "رقم هاتف غير صالح: ${normalized.reasonArabic}",
                        syncedToSupabase = false,
                        createdAt = existing?.createdAt ?: now,
                        updatedAt = now,
                        messageType = resolvedMessageType,
                        recipientName = cleanRecipientName,
                        templateKey = resolvedRewardTemplateKey,
                        templateVersion = resolvedRewardTemplateVersion
                    )
                )
            }
            is PhoneNormalizationResult.Valid -> {
                saveOrUpdate(
                    OtpMessageEntity(
                        id = localId,
                        remoteId = namespacedRemoteId,
                        remoteRequestId = req.id,
                        externalMessageId = trackingId,
                        sourceQueue = SmsSourceQueue.REWARD_SMS_REQUESTS.name,
                        phoneRaw = req.phoneRaw,
                        phoneNormalized = normalized.e164,
                        otpCode = "-",
                        messageBody = builtBody,
                        status = OtpStatus.PENDING,
                        retryCount = effectiveRetries,
                        maxRetries = effectiveMaxRetries,
                        simSubscriptionId = config.selectedSubscriptionId,
                        simLabel = simCardManager.resolveSimLabel(config.selectedSubscriptionId),
                        smsDispatched = false,
                        syncedToSupabase = false,
                        createdAt = existing?.createdAt ?: now,
                        updatedAt = now,
                        nextRetryAt = null,
                        lastError = null,
                        messageType = resolvedMessageType,
                        recipientName = cleanRecipientName,
                        templateKey = resolvedRewardTemplateKey,
                        templateVersion = resolvedRewardTemplateVersion
                    )
                )
            }
        }
    }

    private suspend fun dispatchSingleIfReady(
        localMessageId: String,
        config: GatewayConfig,
        now: Long,
        readiness: DeviceReadinessState
    ): Boolean {
        val fresh = dao.getById(localMessageId) ?: return false
        if (fresh.status == OtpStatus.SENT || fresh.status == OtpStatus.SENDING) return false
        if (fresh.smsDispatched && fresh.status == OtpStatus.PENDING) return false
        val isRewardQueueRow = fresh.sourceQueue == SmsSourceQueue.REWARD_SMS_REQUESTS.name ||
            fresh.messageType in SmsMessageCategoryResolver.REWARD_QUEUE_TYPES
        if (isRewardQueueRow && fresh.phoneNormalized.contains('@')) {
            dao.update(
                fresh.copy(
                    status = OtpStatus.FAILED,
                    lastError = "رقم هاتف غير صالح: لا يمكن استخدام البريد الإلكتروني كرقم هاتف",
                    nextRetryAt = null,
                    updatedAt = now,
                    syncedToSupabase = fresh.remoteId == null
                )
            )
            return false
        }

        if (!smsDispatcher.hasSendSmsPermission()) {
            val reason = "صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة"
            dao.update(
                fresh.copy(
                    status = OtpStatus.PENDING,
                    smsDispatched = false,
                    lastError = reason,
                    updatedAt = now
                )
            )
            if (fresh.remoteId != null && fresh.messageType == SmsMessageType.OTP.name) {
                revertRemoteClaimToPending(fresh, config, reason)
            }
            return false
        }
        if (!readiness.canDispatchSms) {
            val pauseReason = readiness.smsUnavailableReasonArabic
                ?: "لا توجد شريحة SIM جاهزة للإرسال حالياً — أُبقي الطلب معلقاً"
            dao.update(
                fresh.copy(
                    status = OtpStatus.PENDING,
                    smsDispatched = false,
                    lastError = pauseReason,
                    isUncertainOutcome = false,
                    updatedAt = now
                )
            )
            if (fresh.remoteId != null && fresh.messageType == SmsMessageType.OTP.name) {
                revertRemoteClaimToPending(fresh, config, pauseReason)
            }
            return false
        }

        val resolvedSubId = smsDispatcher.resolveReadySubscriptionId(config.selectedSubscriptionId)
        val effectiveSubId = resolvedSubId ?: config.selectedSubscriptionId
        val simLabel = simCardManager.resolveSimLabel(effectiveSubId)
        val attemptId = UUID.randomUUID().toString()
        val sendingEntity = fresh.copy(
            status = OtpStatus.SENDING,
            smsDispatched = true,
            lastError = null,
            simSubscriptionId = effectiveSubId,
            simLabel = simLabel,
            attemptId = attemptId,
            attemptStartedAt = now,
            isUncertainOutcome = false,
            updatedAt = now
        )

        dao.update(sendingEntity)

        return when (
            val dispatchResult = smsDispatcher.sendSms(
                localMessageId = fresh.id,
                destinationE164 = fresh.phoneNormalized,
                body = fresh.messageBody,
                subscriptionId = effectiveSubId,
                attemptId = attemptId
            )
        ) {
            is ImmediateDispatchResult.DispatchedToModem -> true
            is ImmediateDispatchResult.SimNotReady -> {
                dao.update(
                    sendingEntity.copy(
                        status = OtpStatus.PENDING,
                        smsDispatched = false,
                        lastError = dispatchResult.reasonArabic,
                        isUncertainOutcome = false,
                        attemptId = null,
                        attemptStartedAt = null,
                        updatedAt = now
                    )
                )
                if (sendingEntity.remoteId != null && sendingEntity.messageType == SmsMessageType.OTP.name) {
                    revertRemoteClaimToPending(sendingEntity, config, dispatchResult.reasonArabic)
                }
                false
            }
            is ImmediateDispatchResult.FailedImmediately -> {
                val isOtp = sendingEntity.messageType == SmsMessageType.OTP.name
                val definitiveUnsent = dispatchResult.isPermanent ||
                    SmsStatusReceiver.isDefinitiveImmediateUnsentReason(dispatchResult.reasonArabic)
                if (isOtp && !definitiveUnsent) {
                    applyUncertainFailure(
                        entity = sendingEntity,
                        reason = "${dispatchResult.reasonArabic} — أُوقفت إعادة الإرسال التلقائي لمنع تكرار رمز التحقق.",
                        now = now
                    )
                } else {
                    applyFailure(
                        entity = sendingEntity,
                        reason = dispatchResult.reasonArabic,
                        isPermanent = dispatchResult.isPermanent,
                        now = now
                    )
                }
                false
            }
        }
    }

    private suspend fun revertRemoteClaimToPending(
        entity: OtpMessageEntity,
        config: GatewayConfig,
        reason: String
    ) {
        val remoteId = entity.remoteId ?: return
        val apiKey = secretStorage.getSupabaseApiKey()
        if (config.supabaseUrl.isBlank() || apiKey.isBlank()) return
        val gatewayToken = secretStorage.getGatewayFunctionToken()
        val deviceId = preferences.getOrCreateDeviceId()
        supabaseClient.reportStatus(
            config = config,
            apiKey = apiKey,
            remoteId = remoteId,
            remoteStatus = "pending",
            errorMessage = reason,
            retryCount = entity.retryCount,
            simLabel = entity.simLabel,
            sentAtIso = null,
            gatewayToken = gatewayToken,
            attemptId = null,
            isUncertain = false,
            gatewayId = deviceId.ifBlank { null },
            templateKey = entity.templateKey,
            templateVersion = entity.templateVersion,
            providerMessageId = entity.providerMessageId
        )
    }

    private suspend fun processDueQueue(
        config: GatewayConfig,
        now: Long,
        readiness: DeviceReadinessState = readinessProvider.check(),
        skipIds: Set<String> = emptySet()
    ): Int {
        val due = dao.getDueMessages(now, limit = 25)
        if (due.isEmpty()) return 0

        if (!smsDispatcher.hasSendSmsPermission()) {
            for (item in due) {
                dao.update(
                    item.copy(
                        lastError = "صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة",
                        updatedAt = now
                    )
                )
            }
            return 0
        }

        if (!readiness.canDispatchSms) {
            val pauseReason = readiness.smsUnavailableReasonArabic
                ?: "الهاتف غير جاهز للإرسال عبر الشريحة حالياً"
            for (item in due) {
                dao.update(
                    item.copy(
                        lastError = pauseReason,
                        updatedAt = now
                    )
                )
            }
            return 0
        }

        var count = 0
        for ((index, item) in due.withIndex()) {
            if (item.id in skipIds) continue
            val fresh = dao.getById(item.id) ?: continue
            if (fresh.status == OtpStatus.SENT || fresh.status == OtpStatus.SENDING) continue
            if (fresh.smsDispatched && fresh.status == OtpStatus.PENDING) continue

            // Zero artificial pacing delay for OTP messages; keep modest pacing for bulk marketing/renewal
            val needsPacing = index > 0 && batchPaceDelayMs > 0L && fresh.messageType != SmsMessageType.OTP.name
            if (needsPacing) {
                delay(batchPaceDelayMs)
            }

            if (dispatchSingleIfReady(fresh.id, config, now, readiness)) {
                count++
            }
        }
        return count
    }

    suspend fun handleSentBroadcast(
        messageId: String,
        resultCode: Int,
        errorCode: Int,
        isLastPart: Boolean,
        attemptId: String? = null,
        requireMatchingAttemptId: Boolean = false,
        partIndex: Int = 0,
        totalParts: Int = 1
    ) {
        val entity = dao.getById(messageId) ?: return
        // Strictly ignore stale or mismatched broadcasts from older dispatch attempts
        if (!isAttemptMatching(entity.attemptId, attemptId, requireMatchingAttemptId)) {
            return
        }
        val trackerKey = entity.attemptId?.takeIf { it.isNotBlank() } ?: messageId
        val safeTotalParts = totalParts.coerceAtLeast(1)
        val safePartIndex = partIndex.coerceIn(0, safeTotalParts - 1)
        val now = clock()
        if (resultCode == Activity.RESULT_OK) {
            val isTimeoutUncertain = entity.status == OtpStatus.FAILED &&
                entity.isUncertainOutcome &&
                !entity.attemptId.isNullOrBlank() &&
                entity.attemptId == attemptId &&
                (entity.lastError?.contains("خلال المهلة") == true ||
                    entity.lastError?.contains("انتهت مهلة") == true)
            val timedOutRetry = entity.status == OtpStatus.RETRY_WAIT &&
                entity.lastError?.contains("انتهت مهلة") == true
            // Never overwrite an explicit carrier/part failure with a late RESULT_OK from another part
            if (entity.status != OtpStatus.SENDING && !timedOutRetry && !isTimeoutUncertain) {
                return
            }
            if (safeTotalParts > 1) {
                val tracker = sentPartTrackers.computeIfAbsent(trackerKey) {
                    MultiPartAttemptState(safeTotalParts)
                }
                val allSucceeded = synchronized(tracker) {
                    if (tracker.failedParts.isNotEmpty()) {
                        return@synchronized false
                    }
                    tracker.succeededParts.add(safePartIndex)
                    tracker.succeededParts.size >= tracker.totalParts
                }
                if (!allSucceeded) {
                    return
                }
                sentPartTrackers.remove(trackerKey)
            } else if (!isLastPart && entity.status == OtpStatus.SENDING) {
                return
            }
            dao.update(
                entity.copy(
                    status = OtpStatus.SENT,
                    lastError = null,
                    isUncertainOutcome = false,
                    sentAt = now,
                    updatedAt = now,
                    nextRetryAt = null,
                    syncedToSupabase = entity.remoteId == null
                )
            )
        } else {
            // Never downgrade an already accepted/delivered SMS due to a duplicate broadcast
            if (entity.status == OtpStatus.SENT) return
            if (safeTotalParts > 1) {
                val tracker = sentPartTrackers.computeIfAbsent(trackerKey) {
                    MultiPartAttemptState(safeTotalParts)
                }
                synchronized(tracker) {
                    tracker.failedParts.add(safePartIndex)
                }
            }
            val partSuffix = if (safeTotalParts > 1) {
                " [الجزء ${safePartIndex + 1} من $safeTotalParts]"
            } else {
                ""
            }
            val reason = SmsStatusReceiver.mapResultCodeToArabicError(resultCode, errorCode) + partSuffix
            val permanent = SmsStatusReceiver.isPermanentFailure(resultCode)
            val isOtp = entity.messageType == SmsMessageType.OTP.name
            val isReward = entity.sourceQueue == SmsSourceQueue.REWARD_SMS_REQUESTS.name ||
                entity.messageType in SmsMessageCategoryResolver.REWARD_QUEUE_TYPES
            val definitiveUnsent = SmsStatusReceiver.isDefinitiveUnsentFailure(resultCode)
            if (isOtp && !permanent && !definitiveUnsent) {
                applyUncertainFailure(
                    entity = entity,
                    reason = "$reason — نتيجة غير مؤكدة، تم إيقاف إعادة الإرسال التلقائي لمنع تكرار رمز التحقق.",
                    now = now
                )
            } else if (isReward && (permanent || isNonRetryableRewardCarrierFailure(resultCode, reason))) {
                applyFailure(
                    entity = entity,
                    reason = "فشل إرسال من شركة الاتصالات: $reason — يُرجى التحقق من رصيد الشريحة أو باقة الرسائل. تم إيقاف إعادة المحاولة التلقائية.",
                    isPermanent = true,
                    now = now
                )
            } else {
                applyFailure(entity, reason, permanent, now)
            }
        }

        if (entity.remoteId != null) {
            val config = preferences.configFlow.first()
            val apiKey = secretStorage.getSupabaseApiKey()
            val gatewayToken = secretStorage.getGatewayFunctionToken()
            val rewardToken = secretStorage.getRewardGatewayToken()
            val deviceId = preferences.getOrCreateDeviceId()
            syncUnsyncedStatuses(config, apiKey, gatewayToken, rewardToken, deviceId)
        } else if (entity.campaignId != null) {
            val config = preferences.configFlow.first()
            val apiKey = secretStorage.getSupabaseApiKey()
            val updated = dao.getById(messageId)
            val remoteStatus = when (updated?.status) {
                OtpStatus.SENT -> "sent"
                OtpStatus.FAILED -> "failed"
                OtpStatus.RETRY_WAIT -> "retrying"
                else -> null
            }
            if (remoteStatus != null && config.supabaseUrl.isNotBlank() && apiKey.isNotBlank()) {
                supabaseClient.updateCampaignDispatchStatusRemotely(
                    config = config,
                    apiKey = apiKey,
                    dispatchKey = "${entity.campaignId}:${entity.phoneNormalized}",
                    status = remoteStatus,
                    errorMessage = updated?.lastError,
                    gatewayToken = secretStorage.getGatewayFunctionToken()
                )
            }
        }
    }

    suspend fun handleDeliveredBroadcast(
        messageId: String,
        resultCode: Int,
        attemptId: String? = null,
        requireMatchingAttemptId: Boolean = false,
        partIndex: Int = 0,
        totalParts: Int = 1,
        isLastPart: Boolean = true
    ) {
        if (resultCode != Activity.RESULT_OK) return
        val entity = dao.getById(messageId) ?: return
        if (!isAttemptMatching(entity.attemptId, attemptId, requireMatchingAttemptId)) {
            return
        }
        val safeTotalParts = totalParts.coerceAtLeast(1)
        val safePartIndex = partIndex.coerceIn(0, safeTotalParts - 1)
        if (safeTotalParts > 1) {
            val trackerKey = entity.attemptId?.takeIf { it.isNotBlank() } ?: messageId
            val tracker = deliveredPartTrackers.computeIfAbsent(trackerKey) {
                MultiPartAttemptState(safeTotalParts)
            }
            val allDelivered = synchronized(tracker) {
                tracker.succeededParts.add(safePartIndex)
                tracker.succeededParts.size >= tracker.totalParts
            }
            if (!allDelivered) return
            deliveredPartTrackers.remove(trackerKey)
        } else if (!isLastPart) {
            return
        }
        val now = clock()
        val shouldUpgradeToSent = entity.status == OtpStatus.FAILED ||
            entity.status == OtpStatus.SENDING ||
            entity.status == OtpStatus.RETRY_WAIT
        val updatedEntity = if (shouldUpgradeToSent) {
            // Reconcile late ACTION_SMS_DELIVERED for the same attempt_id:
            // upgrade uncertain/failed status to SENT and mark unsynced so Supabase updates to 'sent'.
            entity.copy(
                status = OtpStatus.SENT,
                sentAt = entity.sentAt ?: now,
                deliveredAt = now,
                lastError = null,
                isUncertainOutcome = false,
                nextRetryAt = null,
                syncedToSupabase = entity.remoteId == null,
                updatedAt = now
            )
        } else {
            entity.copy(
                deliveredAt = now,
                isUncertainOutcome = false,
                updatedAt = now
            )
        }
        dao.update(updatedEntity)

        if (shouldUpgradeToSent && updatedEntity.remoteId != null) {
            val config = preferences.configFlow.first()
            val apiKey = secretStorage.getSupabaseApiKey()
            val gatewayToken = secretStorage.getGatewayFunctionToken()
            val rewardToken = secretStorage.getRewardGatewayToken()
            val deviceId = preferences.getOrCreateDeviceId()
            syncUnsyncedStatuses(config, apiKey, gatewayToken, rewardToken, deviceId)
        }
    }

    private fun isAttemptMatching(
        currentAttemptId: String?,
        incomingAttemptId: String?,
        requireMatchingAttemptId: Boolean
    ): Boolean {
        if (currentAttemptId.isNullOrBlank()) return true
        if (incomingAttemptId.isNullOrBlank()) return !requireMatchingAttemptId
        return currentAttemptId == incomingAttemptId
    }

    suspend fun sendTestSms(
        rawPhone: String,
        testCode: String = "482910"
    ): Result<String> {
        val now = clock()
        val config = preferences.configFlow.first()
        val normalized = PhoneNumberNormalizer.normalize(rawPhone)
        if (normalized is PhoneNormalizationResult.Invalid) {
            return Result.failure(IllegalArgumentException(normalized.reasonArabic))
        }
        val validPhone = (normalized as PhoneNormalizationResult.Valid).e164

        if (!smsDispatcher.hasSendSmsPermission()) {
            return Result.failure(SecurityException("يرجى منح صلاحية SEND_SMS أولاً"))
        }

        val id = "test-${UUID.randomUUID()}"
        val attemptId = UUID.randomUUID().toString()
        val body = PhoneNumberNormalizer.buildMessageBody(
            template = config.smsTemplate,
            otpCode = testCode.ifBlank { "482910" }
        )
        if (body.isBlank()) {
            return Result.failure(
                IllegalStateException(
                    "لا يوجد قالب OTP محمّل أو مخصّص. يجب اعتماد قالب من جدول public.message_templates في Supabase قبل الإرسال التجريبي."
                )
            )
        }
        val simLabel = simCardManager.resolveSimLabel(config.selectedSubscriptionId)

        val entity = OtpMessageEntity(
            id = id,
            remoteId = null,
            phoneRaw = rawPhone,
            phoneNormalized = validPhone,
            otpCode = testCode.ifBlank { "482910" },
            messageBody = body,
            status = OtpStatus.SENDING,
            maxRetries = config.maxRetries,
            simSubscriptionId = config.selectedSubscriptionId,
            simLabel = simLabel,
            smsDispatched = true,
            isTestMessage = true,
            syncedToSupabase = true,
            createdAt = now,
            updatedAt = now,
            attemptId = attemptId,
            attemptStartedAt = now,
            isUncertainOutcome = false
        )
        dao.insertIfAbsent(entity)

        return when (
            val result = smsDispatcher.sendSms(
                localMessageId = id,
                destinationE164 = validPhone,
                body = body,
                subscriptionId = config.selectedSubscriptionId,
                attemptId = attemptId
            )
        ) {
            is ImmediateDispatchResult.DispatchedToModem -> {
                Result.success("تم إرسال طلب الرسالة التجريبية إلى $validPhone عبر $simLabel")
            }
            is ImmediateDispatchResult.SimNotReady -> {
                dao.update(
                    entity.copy(
                        status = OtpStatus.PENDING,
                        smsDispatched = false,
                        lastError = result.reasonArabic,
                        updatedAt = clock()
                    )
                )
                Result.failure(IllegalStateException(result.reasonArabic))
            }
            is ImmediateDispatchResult.FailedImmediately -> {
                dao.update(
                    entity.copy(
                        status = OtpStatus.FAILED,
                        lastError = result.reasonArabic,
                        updatedAt = clock()
                    )
                )
                Result.failure(IllegalStateException(result.reasonArabic))
            }
        }
    }

    /**
     * Safely re-queues a FAILED message while preserving its unique `id`/`remoteId`.
     * Strictly refuses SENT, SENDING, RETRY_WAIT, unauthorized rows, and uncertain-outcome OTPs
     * unless the operator explicitly confirms [allowUncertainRetry] = true.
     */
    suspend fun retryMessage(messageId: String, allowUncertainRetry: Boolean = false): Boolean {
        val entity = dao.getById(messageId) ?: return false
        if (entity.status == OtpStatus.SENT ||
            entity.status == OtpStatus.SENDING ||
            entity.status == OtpStatus.RETRY_WAIT
        ) {
            return false
        }
        if (entity.lastError?.contains("غير مصرح") == true) {
            return false
        }
        if (entity.isUncertainOutcome && !allowUncertainRetry) {
            return false
        }
        val now = clock()
        dao.update(
            entity.copy(
                status = OtpStatus.PENDING,
                retryCount = 0,
                smsDispatched = false,
                lastError = null,
                nextRetryAt = null,
                attemptId = null,
                attemptStartedAt = null,
                isUncertainOutcome = false,
                updatedAt = now,
                syncedToSupabase = entity.remoteId == null
            )
        )
        return true
    }

    private suspend fun recoverStaleSending(now: Long) {
        val staleBefore = now - SENDING_TIMEOUT_MS
        val staleList = dao.getStaleSendingMessages(staleBefore)
        for (item in staleList) {
            val trackerKey = item.attemptId?.takeIf { it.isNotBlank() } ?: item.id
            val tracker = sentPartTrackers.remove(trackerKey)
            if (item.messageType == SmsMessageType.OTP.name) {
                val partialNote = if (tracker != null && tracker.succeededParts.isNotEmpty()) {
                    " (تم تأكيد ${tracker.succeededParts.size} من أصل ${tracker.totalParts} أجزاء فقط قبل انتهاء المهلة)"
                } else {
                    ""
                }
                // Prioritize anti-duplication: never auto-retry an OTP whose outcome is uncertain
                applyUncertainFailure(
                    entity = item,
                    reason = "تعذر تأكيد نتيجة الإرسال خلال المهلة (30 ثانية)$partialNote — تم إيقاف إعادة الإرسال التلقائي لمنع تكرار رمز التحقق. قد تكون الرسالة قد أُرسلت بالفعل عبر الشريحة.",
                    now = now
                )
            } else {
                applyFailure(
                    entity = item,
                    reason = "انتهت مهلة تأكيد الإرسال من الشريحة",
                    isPermanent = false,
                    now = now
                )
            }
        }

        // Safely expire stale claimed PENDING OTP rows (e.g., stuck after crash/missing SIM) without resending
        val expiredBefore = now - OTP_STALE_PENDING_TIMEOUT_MS
        val expiredPendingOtps = dao.getStalePendingRemoteOtpMessages(expiredBefore)
        for (item in expiredPendingOtps) {
            dao.update(
                item.copy(
                    status = OtpStatus.FAILED,
                    lastError = "انتهت صلاحية انتظار طلب رمز التحقق قبل الإرسال (أكثر من 5 دقائق) — أُلغي الإرسال لمنع إرسال رمز منتهي أو مكرر.",
                    isUncertainOutcome = false,
                    nextRetryAt = null,
                    updatedAt = now,
                    syncedToSupabase = false
                )
            )
        }
    }

    private suspend fun applyUncertainFailure(
        entity: OtpMessageEntity,
        reason: String,
        now: Long
    ) {
        dao.update(
            entity.copy(
                status = OtpStatus.FAILED,
                lastError = reason,
                isUncertainOutcome = true,
                nextRetryAt = null,
                updatedAt = now,
                syncedToSupabase = entity.remoteId == null
            )
        )
    }

    private suspend fun applyFailure(
        entity: OtpMessageEntity,
        reason: String,
        isPermanent: Boolean,
        now: Long
    ) {
        val nextRetryCount = entity.retryCount + 1
        // Cap automatic definitive-unsent retries for OTP to at most 1 retry (2 total attempts)
        val effectiveMaxRetries = if (entity.messageType == SmsMessageType.OTP.name) {
            minOf(entity.maxRetries, 1)
        } else {
            entity.maxRetries
        }
        val canRetry = !isPermanent && nextRetryCount <= effectiveMaxRetries
        if (canRetry) {
            val delayMs = computeBackoffMillis(nextRetryCount)
            dao.update(
                entity.copy(
                    status = OtpStatus.RETRY_WAIT,
                    retryCount = nextRetryCount,
                    lastError = reason,
                    isUncertainOutcome = false,
                    smsDispatched = false,
                    nextRetryAt = now + delayMs,
                    updatedAt = now,
                    syncedToSupabase = entity.remoteId == null
                )
            )
        } else {
            dao.update(
                entity.copy(
                    status = OtpStatus.FAILED,
                    retryCount = nextRetryCount.coerceAtMost(effectiveMaxRetries),
                    lastError = reason,
                    isUncertainOutcome = false,
                    nextRetryAt = null,
                    updatedAt = now,
                    syncedToSupabase = entity.remoteId == null
                )
            )
        }
    }

    private suspend fun syncUnsyncedStatuses(
        config: GatewayConfig,
        apiKey: String,
        gatewayToken: String = "",
        rewardToken: String = "",
        deviceId: String = ""
    ): Int {
        return syncUnsyncedStatusesWithError(config, apiKey, gatewayToken, rewardToken, deviceId).first
    }

    private suspend fun syncUnsyncedStatusesWithError(
        config: GatewayConfig,
        apiKey: String,
        gatewayToken: String = "",
        rewardToken: String = "",
        deviceId: String = ""
    ): Pair<Int, String?> {
        if (config.supabaseUrl.isBlank() || apiKey.isBlank()) return 0 to null
        val unsynced = dao.getUnsyncedStatusMessages()
        var synced = 0
        var lastOtpError: String? = null
        var lastRewardSyncError: String? = null
        for (item in unsynced) {
            val remoteId = item.remoteId ?: continue
            val sentIso = item.sentAt?.let { formatIso8601(it) }

            if (item.sourceQueue == SmsSourceQueue.REWARD_SMS_REQUESTS.name) {
                if (rewardToken.isBlank()) continue
                val remoteRowId = item.remoteRequestId ?: remoteId.removePrefix("reward:")
                val rewardStatus = when (item.status) {
                    OtpStatus.SENT -> "SENT"
                    OtpStatus.FAILED -> "FAILED"
                    OtpStatus.RETRY_WAIT -> "RETRY"
                    else -> continue
                }
                val nextRetryIso = item.nextRetryAt?.let { formatIso8601(it) }
                val res = rewardGatewayClient.reportRewardStatus(
                    config = config,
                    anonApiKey = apiKey,
                    rewardToken = rewardToken,
                    remoteRowId = remoteRowId,
                    status = rewardStatus,
                    retryCount = item.retryCount,
                    errorMessage = item.lastError,
                    externalMessageId = item.externalMessageId,
                    gatewayId = deviceId.ifBlank { null },
                    simLabel = item.simLabel,
                    sentAtIso = sentIso,
                    nextRetryAtIso = nextRetryIso,
                    templateKey = item.templateKey,
                    templateVersion = item.templateVersion,
                    providerMessageId = item.providerMessageId
                )
                if (res.isSuccess) {
                    dao.update(item.copy(syncedToSupabase = true))
                    synced++
                } else {
                    val rawErr = res.exceptionOrNull()?.message
                        ?: "تعذر تحديث حالة طلب المكافأة ($remoteRowId)"
                    lastRewardSyncError = if (rawErr.contains("Supabase", ignoreCase = true)) {
                        rawErr
                    } else {
                        "فشل الاتصال بـ Supabase (تحديث حالة المكافأة): $rawErr"
                    }
                }
                continue
            }

            // Default: otp_requests flow (now surfaces update failures instead of swallowing them)
            val remoteStatus = when (item.status) {
                OtpStatus.SENT -> "sent"
                OtpStatus.FAILED -> "failed"
                OtpStatus.RETRY_WAIT -> "retrying"
                else -> continue
            }
            val result = supabaseClient.reportStatus(
                config = config,
                apiKey = apiKey,
                remoteId = remoteId,
                remoteStatus = remoteStatus,
                errorMessage = item.lastError,
                retryCount = item.retryCount,
                simLabel = item.simLabel,
                sentAtIso = sentIso,
                gatewayToken = gatewayToken,
                attemptId = item.attemptId,
                isUncertain = item.isUncertainOutcome,
                gatewayId = deviceId.ifBlank { null },
                templateKey = item.templateKey,
                templateVersion = item.templateVersion,
                providerMessageId = item.providerMessageId
            )
            if (result.isSuccess) {
                dao.update(item.copy(syncedToSupabase = true))
                synced++
            } else {
                lastOtpError = result.exceptionOrNull()?.message
                    ?: "تعذر تحديث حالة الطلب ($remoteId) في ${config.tableName}"
            }
        }
        return synced to (lastOtpError ?: lastRewardSyncError)
    }

    companion object {
        const val SENDING_TIMEOUT_MS = 30_000L
        const val OTP_STALE_PENDING_TIMEOUT_MS = 5 * 60_000L
        const val OTP_DUPLICATE_WINDOW_MS = 120_000L
        const val EMPTY_REWARD_BODY_FALLBACK = "(لا يوجد نص رسالة محفوظ في قاعدة البيانات)"

        internal fun buildStoredRewardPreviewBody(req: RemoteRewardSmsRequest): String {
            return req.customMessage
                ?.replace("\r\n", "\n")
                ?.replace("\r", "\n")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: EMPTY_REWARD_BODY_FALLBACK
        }

        internal fun buildRewardUnauthorizedReason(req: RemoteRewardSmsRequest): String {
            val src = req.sourceApp ?: "فارغ/غير محدد"
            return if (!req.sourceAllowed) {
                "مصدر غير مصرح: تم رفض طلب المكافأة لأن المصدر غير موثوق ($src)"
            } else {
                "مصدر غير مصرح: تم رفض طلب المكافأة لأن is_authorized=false أو null (المصدر: $src)"
            }
        }

        internal fun isNonRetryableRewardCarrierFailure(resultCode: Int, reasonArabic: String): Boolean {
            if (resultCode == android.telephony.SmsManager.RESULT_ERROR_GENERIC_FAILURE ||
                resultCode == android.telephony.SmsManager.RESULT_RIL_NETWORK_REJECT ||
                resultCode == android.telephony.SmsManager.RESULT_RIL_OPERATION_NOT_ALLOWED ||
                resultCode == android.telephony.SmsManager.RESULT_RIL_ACCESS_BARRED ||
                resultCode == android.telephony.SmsManager.RESULT_ERROR_LIMIT_EXCEEDED ||
                resultCode == android.telephony.SmsManager.RESULT_RIL_SIM_ABSENT
            ) {
                return true
            }
            val lower = reasonArabic.lowercase(Locale.ROOT)
            return lower.contains("رصيد") ||
                lower.contains("credit") ||
                lower.contains("insufficient") ||
                lower.contains("balance")
        }

        fun computeBackoffMillis(attempt: Int): Long {
            return when (attempt) {
                1 -> 5_000L
                2 -> 15_000L
                else -> 30_000L
            }
        }

        private fun formatIso8601(millis: Long): String {
            val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            return sdf.format(Date(millis))
        }
    }

    private fun buildRewardVariableMap(
        recipientName: String?,
        rewardType: String?,
        rewardValue: String?,
        rewardReason: String?,
        rewardDetails: String?
    ): Map<String, String> = buildMap {
        recipientName?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("NAME", it); put("USER_NAME", it); put("RECIPIENT_NAME", it); put("name", it)
        }
        rewardType?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("REWARD_TYPE", it); put("reward_type", it)
        }
        rewardValue?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("REWARD_VALUE", it); put("reward_value", it)
            put("POINTS", it); put("points", it)
            put("DAYS", it); put("days", it)
            put("PLAN", it); put("plan", it)
            put("AMOUNT", it); put("amount", it)
        }
        rewardReason?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("REASON", it); put("reason", it)
        }
        rewardDetails?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("DETAILS", it); put("details", it)
        }
    }

    private suspend fun resolveCentralTemplateMessage(
        config: GatewayConfig,
        templateKey: String?,
        variables: Map<String, String>,
        missingKeyReason: String
    ): Result<ResolvedTemplateMessage> {
        if (templateKey.isNullOrBlank()) {
            return Result.failure(IllegalStateException(missingKeyReason))
        }
        val apiKey = secretStorage.getSupabaseApiKey()
        val fetched = messageTemplatesClient.fetchTemplateByKey(config, apiKey, templateKey)
            .getOrElse { return Result.failure(it) }

        if (!fetched.isSmsAllowed) {
            val ch = fetched.channel.ifBlank { "غير محددة" }
            return Result.failure(
                IllegalStateException(
                    "القالب المعتمد (${fetched.templateKey}) مخصّص لقناة غير مدعومة عبر SMS ($ch) — تم منع الإرسال."
                )
            )
        }

        val readyTemplate = fetched.toReadyMessageTemplate()
        val validation = ReadyMessageCatalog.renderAndValidate(readyTemplate, variables)
        if (validation.missingRequiredVars.isNotEmpty()) {
            val missing = validation.missingRequiredVars.joinToString("، ")
            return Result.failure(
                IllegalStateException(
                    "تعذر إرسال القالب (${fetched.templateKey}): متغيرات مطلوبة ناقصة ($missing)."
                )
            )
        }
        if (validation.remainingPlaceholders.isNotEmpty()) {
            val remaining = validation.remainingPlaceholders.joinToString("، ") { "{$it}" }
            return Result.failure(
                IllegalStateException(
                    "تعذر إرسال القالب (${fetched.templateKey}): بقيت متغيرات غير معبأة في نص الرسالة ($remaining)."
                )
            )
        }
        val finalText = PhoneNumberNormalizer.normalizeMessageFormatting(validation.renderedText)
        if (finalText.isBlank()) {
            return Result.failure(
                IllegalStateException("نص القالب (${fetched.templateKey}) فارغ بعد تجهيز المتغيرات.")
            )
        }
        return Result.success(
            ResolvedTemplateMessage(
                text = finalText,
                templateKey = fetched.templateKey,
                templateVersion = fetched.templateVersion
            )
        )
    }
}
