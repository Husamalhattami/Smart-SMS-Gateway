package com.example.sms

import android.app.Activity
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.OtpMessageDao
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.remote.SupabaseClient
import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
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

data class CycleSummary(
    val fetchedCount: Int = 0,
    val dispatchedCount: Int = 0,
    val syncedStatusesCount: Int = 0,
    val error: String? = null
)

class OtpGatewayEngine(
    private val dao: OtpMessageDao,
    private val preferences: GatewayPreferences,
    private val secretStorage: SecretStorage,
    private val supabaseClient: SupabaseClient,
    private val smsDispatcher: SmsDispatcher,
    private val simCardManager: SimCardManager,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val cycleMutex = Mutex()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    suspend fun runCycle(): CycleSummary = cycleMutex.withLock {
        _isSyncing.value = true
        try {
            val now = clock()
            val config = preferences.configFlow.first()
            val apiKey = secretStorage.getSupabaseApiKey()
            val deviceId = preferences.getOrCreateDeviceId()

            // 1. Recover stale SENDING messages (timeout > 45s without broadcast)
            recoverStaleSending(now)

            // 2. Push any unsynced local outcomes to Supabase
            val syncedBack = syncUnsyncedStatuses(config, apiKey)

            // 3. Pull pending requests from Supabase if configured
            var fetched = 0
            var fetchError: String? = null
            if (config.supabaseUrl.isNotBlank() && apiKey.isNotBlank()) {
                val remoteResult = supabaseClient.fetchPendingRequests(config, apiKey)
                if (remoteResult.isSuccess) {
                    val requests = remoteResult.getOrNull().orEmpty()
                    for (req in requests) {
                        // Local deduplication check BEFORE claiming remotely
                        val existing = dao.getByRemoteId(req.remoteId)
                        if (existing != null) continue

                        val claimed = supabaseClient.claimRequest(
                            config = config,
                            apiKey = apiKey,
                            remoteId = req.remoteId,
                            deviceId = deviceId
                        ).getOrDefault(false)

                        if (!claimed) continue

                        fetched++
                        enqueueRemoteRequest(req, config, now)
                    }
                    preferences.recordSyncResult(now, null)
                } else {
                    fetchError = remoteResult.exceptionOrNull()?.message
                    preferences.recordSyncResult(now, fetchError)
                }
            }

            // 4. Dispatch due local messages (PENDING or RETRY_WAIT whose backoff elapsed)
            val dispatched = processDueQueue(config, now)

            // 5. Sync again if any immediate validation/permission errors occurred
            val extraSynced = syncUnsyncedStatuses(config, apiKey)

            CycleSummary(
                fetchedCount = fetched,
                dispatchedCount = dispatched,
                syncedStatusesCount = syncedBack + extraSynced,
                error = fetchError
            )
        } finally {
            _isSyncing.value = false
        }
    }

    private suspend fun enqueueRemoteRequest(
        req: com.example.data.remote.RemoteOtpRequest,
        config: GatewayConfig,
        now: Long
    ) {
        if (req.otpCode.isBlank()) {
            dao.insertIfAbsent(
                OtpMessageEntity(
                    id = "remote-${req.remoteId}",
                    remoteId = req.remoteId,
                    phoneRaw = req.phoneRaw,
                    phoneNormalized = req.phoneRaw,
                    otpCode = "",
                    messageBody = "",
                    status = OtpStatus.FAILED,
                    maxRetries = config.maxRetries,
                    lastError = "رمز التحقق فارغ في قاعدة البيانات",
                    syncedToSupabase = false,
                    createdAt = now,
                    updatedAt = now
                )
            )
            return
        }

        val messageBody = PhoneNumberNormalizer.buildMessageBody(
            template = config.smsTemplate,
            otpCode = req.otpCode,
            customMessage = req.customMessage
        )

        when (val normalized = PhoneNumberNormalizer.normalize(req.phoneRaw)) {
            is PhoneNormalizationResult.Invalid -> {
                dao.insertIfAbsent(
                    OtpMessageEntity(
                        id = "remote-${req.remoteId}",
                        remoteId = req.remoteId,
                        phoneRaw = req.phoneRaw,
                        phoneNormalized = req.phoneRaw,
                        otpCode = req.otpCode,
                        messageBody = messageBody,
                        status = OtpStatus.FAILED,
                        maxRetries = config.maxRetries,
                        lastError = normalized.reasonArabic,
                        syncedToSupabase = false,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
            is PhoneNormalizationResult.Valid -> {
                dao.insertIfAbsent(
                    OtpMessageEntity(
                        id = "remote-${req.remoteId}",
                        remoteId = req.remoteId,
                        phoneRaw = req.phoneRaw,
                        phoneNormalized = normalized.e164,
                        otpCode = req.otpCode,
                        messageBody = messageBody,
                        status = OtpStatus.PENDING,
                        maxRetries = config.maxRetries,
                        simSubscriptionId = config.selectedSubscriptionId,
                        simLabel = simCardManager.resolveSimLabel(config.selectedSubscriptionId),
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
        }
    }

    private suspend fun processDueQueue(config: GatewayConfig, now: Long): Int {
        val due = dao.getDueMessages(now)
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

        var count = 0
        for (item in due) {
            // Double-guard against duplicate dispatch
            val fresh = dao.getById(item.id) ?: continue
            if (fresh.status == OtpStatus.SENT || fresh.status == OtpStatus.SENDING) continue
            if (fresh.smsDispatched && fresh.status == OtpStatus.PENDING) continue

            val subId = config.selectedSubscriptionId
            val simLabel = simCardManager.resolveSimLabel(subId)

            dao.update(
                fresh.copy(
                    status = OtpStatus.SENDING,
                    smsDispatched = true,
                    simSubscriptionId = subId,
                    simLabel = simLabel,
                    updatedAt = now
                )
            )

            when (
                val dispatchResult = smsDispatcher.sendSms(
                    localMessageId = fresh.id,
                    destinationE164 = fresh.phoneNormalized,
                    body = fresh.messageBody,
                    subscriptionId = subId
                )
            ) {
                is ImmediateDispatchResult.DispatchedToModem -> {
                    count++
                }
                is ImmediateDispatchResult.FailedImmediately -> {
                    applyFailure(
                        entity = fresh.copy(simSubscriptionId = subId, simLabel = simLabel),
                        reason = dispatchResult.reasonArabic,
                        isPermanent = dispatchResult.isPermanent,
                        now = now
                    )
                }
            }
        }
        return count
    }

    suspend fun handleSentBroadcast(
        messageId: String,
        resultCode: Int,
        errorCode: Int,
        isLastPart: Boolean
    ) {
        val entity = dao.getById(messageId) ?: return
        val now = clock()
        if (resultCode == Activity.RESULT_OK) {
            if (!isLastPart && entity.status == OtpStatus.SENDING) {
                return
            }
            dao.update(
                entity.copy(
                    status = OtpStatus.SENT,
                    lastError = null,
                    sentAt = now,
                    updatedAt = now,
                    nextRetryAt = null,
                    syncedToSupabase = false
                )
            )
        } else {
            val reason = SmsStatusReceiver.mapResultCodeToArabicError(resultCode, errorCode)
            val permanent = SmsStatusReceiver.isPermanentFailure(resultCode)
            applyFailure(entity, reason, permanent, now)
        }

        // Immediately sync outcome to Supabase
        val config = preferences.configFlow.first()
        val apiKey = secretStorage.getSupabaseApiKey()
        syncUnsyncedStatuses(config, apiKey)
    }

    suspend fun handleDeliveredBroadcast(messageId: String, resultCode: Int) {
        if (resultCode != Activity.RESULT_OK) return
        val entity = dao.getById(messageId) ?: return
        dao.update(
            entity.copy(
                deliveredAt = clock(),
                updatedAt = clock()
            )
        )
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
        val body = PhoneNumberNormalizer.buildMessageBody(
            template = config.smsTemplate,
            otpCode = testCode.ifBlank { "482910" }
        )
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
            updatedAt = now
        )
        dao.insertIfAbsent(entity)

        return when (
            val result = smsDispatcher.sendSms(
                localMessageId = id,
                destinationE164 = validPhone,
                body = body,
                subscriptionId = config.selectedSubscriptionId
            )
        ) {
            is ImmediateDispatchResult.DispatchedToModem -> {
                Result.success("تم إرسال طلب الرسالة التجريبية إلى $validPhone عبر $simLabel")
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

    suspend fun retryMessage(messageId: String) {
        val entity = dao.getById(messageId) ?: return
        val now = clock()
        dao.update(
            entity.copy(
                status = OtpStatus.PENDING,
                retryCount = 0,
                smsDispatched = false,
                lastError = null,
                nextRetryAt = null,
                updatedAt = now,
                syncedToSupabase = false
            )
        )
    }

    private suspend fun recoverStaleSending(now: Long) {
        val staleBefore = now - SENDING_TIMEOUT_MS
        val staleList = dao.getStaleSendingMessages(staleBefore)
        for (item in staleList) {
            applyFailure(
                entity = item,
                reason = "انتهت مهلة تأكيد الإرسال من الشريحة",
                isPermanent = false,
                now = now
            )
        }
    }

    private suspend fun applyFailure(
        entity: OtpMessageEntity,
        reason: String,
        isPermanent: Boolean,
        now: Long
    ) {
        val nextRetryCount = entity.retryCount + 1
        val canRetry = !isPermanent && nextRetryCount <= entity.maxRetries
        if (canRetry) {
            val delayMs = computeBackoffMillis(nextRetryCount)
            dao.update(
                entity.copy(
                    status = OtpStatus.RETRY_WAIT,
                    retryCount = nextRetryCount,
                    lastError = reason,
                    smsDispatched = false,
                    nextRetryAt = now + delayMs,
                    updatedAt = now,
                    syncedToSupabase = false
                )
            )
        } else {
            dao.update(
                entity.copy(
                    status = OtpStatus.FAILED,
                    retryCount = nextRetryCount.coerceAtMost(entity.maxRetries),
                    lastError = reason,
                    nextRetryAt = null,
                    updatedAt = now,
                    syncedToSupabase = false
                )
            )
        }
    }

    private suspend fun syncUnsyncedStatuses(config: GatewayConfig, apiKey: String): Int {
        if (config.supabaseUrl.isBlank() || apiKey.isBlank()) return 0
        val unsynced = dao.getUnsyncedStatusMessages()
        var synced = 0
        for (item in unsynced) {
            val remoteId = item.remoteId ?: continue
            val remoteStatus = when (item.status) {
                OtpStatus.SENT -> "sent"
                OtpStatus.FAILED -> "failed"
                OtpStatus.RETRY_WAIT -> "retrying"
                else -> continue
            }
            val sentIso = item.sentAt?.let { formatIso8601(it) }
            val result = supabaseClient.reportStatus(
                config = config,
                apiKey = apiKey,
                remoteId = remoteId,
                remoteStatus = remoteStatus,
                errorMessage = item.lastError,
                retryCount = item.retryCount,
                simLabel = item.simLabel,
                sentAtIso = sentIso
            )
            if (result.isSuccess) {
                dao.update(item.copy(syncedToSupabase = true))
                synced++
            }
        }
        return synced
    }

    companion object {
        private const val SENDING_TIMEOUT_MS = 45_000L

        fun computeBackoffMillis(attempt: Int): Long {
            return when (attempt) {
                1 -> 30_000L       // 30 seconds
                2 -> 120_000L      // 2 minutes
                else -> 300_000L   // 5 minutes
            }
        }

        private fun formatIso8601(millis: Long): String {
            val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            return sdf.format(Date(millis))
        }
    }
}
