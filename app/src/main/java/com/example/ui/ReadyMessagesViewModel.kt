package com.example.ui

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.OtpGatewayApp
import com.example.data.remote.SubscriberInfo
import com.example.data.templates.ReadyMessageCatalog
import com.example.data.templates.ReadyMessageTemplate
import com.example.data.templates.ReadyTemplateCategory
import com.example.sms.ImmediateDispatchResult
import com.example.sms.SmsDispatcher
import com.example.sms.SmsStatusReceiver
import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

enum class ReadyRecipientMode(val labelArabic: String) {
    SUBSCRIBER("من المشتركين"),
    MANUAL("إدخال يدوي")
}

enum class ReadySendPhase(val labelArabic: String, val isConfirmedDelivered: Boolean = false) {
    IDLE("جاهز للإرسال"),
    SUBMITTING("جاري تسليم الرسالة للشريحة…"),
    MODEM_ACCEPTED("قُبلت في المودم (لم يتأكد التسليم بعد)"),
    CARRIER_ACCEPTED("قُبلت من الشبكة (بانتظار تقرير التسليم)"),
    DELIVERY_INCOMPLETE("لم يكتمل تسليم جميع الأجزاء"),
    DELIVERED("تم التسليم للمستلم", isConfirmedDelivered = true),
    FAILED("فشل الإرسال")
}

data class ReadySendStatus(
    val localMessageId: String,
    val attemptId: String,
    val recipientName: String,
    val recipientPhone: String,
    val templateName: String,
    val messageText: String,
    val phase: ReadySendPhase,
    val detailArabic: String,
    val subscriptionId: Int,
    val timestampMillis: Long,
    val isPermanentFailure: Boolean = false,
    val totalParts: Int = 1,
    val sentOkParts: Set<Int> = emptySet(),
    val sentFailedParts: Set<Int> = emptySet(),
    val deliveredOkParts: Set<Int> = emptySet(),
    val deliveredFailedParts: Set<Int> = emptySet()
)

/**
 * Isolated in-memory status tracker for one-off ready-made SMS messages.
 * Completely separate from OTP tables, otp_requests, and OtpGatewayEngine.
 */
object ManualSmsStatusTracker {
    const val ID_PREFIX = "manual:"
    private const val MAX_RECENT = 10
    private val stateLock = Any()

    private val _latestStatus = MutableStateFlow<ReadySendStatus?>(null)
    val latestStatus: StateFlow<ReadySendStatus?> = _latestStatus.asStateFlow()

    private val _recentHistory = MutableStateFlow<List<ReadySendStatus>>(emptyList())
    val recentHistory: StateFlow<List<ReadySendStatus>> = _recentHistory.asStateFlow()

    fun isManualMessageId(messageId: String?): Boolean {
        return !messageId.isNullOrBlank() && messageId.startsWith(ID_PREFIX)
    }

    fun register(status: ReadySendStatus) {
        synchronized(stateLock) {
            _latestStatus.value = status
            _recentHistory.update { current ->
                (listOf(status) + current.filterNot { it.localMessageId == status.localMessageId })
                    .take(MAX_RECENT)
            }
        }
    }

    fun onSentBroadcast(
        messageId: String,
        attemptId: String?,
        resultCode: Int,
        errorCode: Int,
        partIndex: Int = 0,
        totalParts: Int = 1,
        isLastPart: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        if (!isManualMessageId(messageId) || attemptId.isNullOrBlank()) return
        synchronized(stateLock) {
            updateMatchingAttempt(messageId, attemptId) { existing ->
                val safeTotal = maxOf(existing.totalParts, totalParts.coerceAtLeast(1))
                val safePartIndex = partIndex.takeIf { it in 0 until safeTotal }
                    ?: return@updateMatchingAttempt existing

                val updatedSentOk = if (resultCode == Activity.RESULT_OK) {
                    existing.sentOkParts + safePartIndex
                } else {
                    existing.sentOkParts - safePartIndex
                }
                val updatedSentFailed = if (resultCode == Activity.RESULT_OK) {
                    // Never erase an explicit failure if a different part already failed;
                    // only remove this part if somehow retried cleanly under the same attempt.
                    existing.sentFailedParts - safePartIndex
                } else {
                    existing.sentFailedParts + safePartIndex
                }

                if (resultCode == Activity.RESULT_OK) {
                    val (nextPhase, nextDetail) = when {
                        updatedSentFailed.isNotEmpty() -> {
                            ReadySendPhase.FAILED to
                                "فشل إرسال ${updatedSentFailed.size} من $safeTotal أجزاء (قُبل ${updatedSentOk.size} جزء فقط) — لم تُرسل الرسالة كاملةً."
                        }
                        existing.deliveredFailedParts.isNotEmpty() -> {
                            val nextP = if (safeTotal > 1) ReadySendPhase.DELIVERY_INCOMPLETE else ReadySendPhase.CARRIER_ACCEPTED
                            nextP to "تم تسليم ${existing.deliveredOkParts.size} من $safeTotal أجزاء، ولم يتأكد تسليم ${existing.deliveredFailedParts.size} جزء."
                        }
                        existing.deliveredOkParts.size >= safeTotal && !(safeTotal == 1 && !isLastPart) -> {
                            val msg = if (safeTotal > 1) {
                                "تم تأكيد وصول وتسليم جميع أجزاء الرسالة ($safeTotal/$safeTotal) إلى هاتف المستلم بنجاح."
                            } else {
                                "تم تأكيد وصول الرسالة وتسليمها إلى هاتف المستلم بنجاح."
                            }
                            ReadySendPhase.DELIVERED to msg
                        }
                        updatedSentOk.size >= safeTotal && !(safeTotal == 1 && !isLastPart) -> {
                            val msg = if (safeTotal > 1) {
                                "قبلت شبكة الاتصالات جميع أجزاء الرسالة ($safeTotal/$safeTotal)، لكن لم يصل تأكيد التسليم لجميع الأجزاء إلى هاتف المستلم بعد."
                            } else {
                                "قبلت شبكة الاتصالات الرسالة بنجاح (RESULT_OK)، لكن لم يصل تقرير تأكيد التسليم إلى هاتف المستلم بعد."
                            }
                            ReadySendPhase.CARRIER_ACCEPTED to msg
                        }
                        else -> {
                            val msg = if (safeTotal > 1) {
                                "تم قبول ${updatedSentOk.size} من $safeTotal أجزاء من شبكة الاتصالات، جاري استكمال بقية الأجزاء…"
                            } else if (isLastPart) {
                                "قبلت شبكة الاتصالات الرسالة بنجاح، بانتظار تأكيد التسليم."
                            } else {
                                "تم قبول جزء من الرسالة من شبكة الاتصالات، جاري استكمال بقية الأجزاء…"
                            }
                            ReadySendPhase.MODEM_ACCEPTED to msg
                        }
                    }

                    existing.copy(
                        phase = nextPhase,
                        detailArabic = nextDetail,
                        totalParts = safeTotal,
                        sentOkParts = updatedSentOk,
                        sentFailedParts = updatedSentFailed,
                        timestampMillis = nowMillis
                    )
                } else {
                    val reason = SmsStatusReceiver.mapResultCodeToArabicError(resultCode, errorCode)
                    val detail = if (safeTotal > 1) {
                        "فشل إرسال الجزء ${safePartIndex + 1} من $safeTotal (قُبل ${updatedSentOk.size}، فشل ${updatedSentFailed.size}) — لم تصل الرسالة كاملةً. $reason"
                    } else {
                        reason
                    }
                    existing.copy(
                        phase = ReadySendPhase.FAILED,
                        detailArabic = detail,
                        isPermanentFailure = existing.isPermanentFailure || SmsStatusReceiver.isPermanentFailure(resultCode),
                        totalParts = safeTotal,
                        sentOkParts = updatedSentOk,
                        sentFailedParts = updatedSentFailed,
                        timestampMillis = nowMillis
                    )
                }
            }
        }
    }

    fun onDeliveredBroadcast(
        messageId: String,
        attemptId: String?,
        resultCode: Int,
        partIndex: Int = 0,
        totalParts: Int = 1,
        isLastPart: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        if (!isManualMessageId(messageId) || attemptId.isNullOrBlank()) return
        synchronized(stateLock) {
            updateMatchingAttempt(messageId, attemptId) { existing ->
                val safeTotal = maxOf(existing.totalParts, totalParts.coerceAtLeast(1))
                val safePartIndex = partIndex.takeIf { it in 0 until safeTotal }
                    ?: return@updateMatchingAttempt existing

                val updatedDeliveredOk = if (resultCode == Activity.RESULT_OK) {
                    if (safePartIndex in existing.deliveredFailedParts) {
                        existing.deliveredOkParts
                    } else {
                        existing.deliveredOkParts + safePartIndex
                    }
                } else {
                    existing.deliveredOkParts - safePartIndex
                }
                val updatedDeliveredFailed = if (resultCode == Activity.RESULT_OK) {
                    existing.deliveredFailedParts
                } else {
                    existing.deliveredFailedParts + safePartIndex
                }

                val (nextPhase, nextDetail) = when {
                    existing.sentFailedParts.isNotEmpty() || existing.phase == ReadySendPhase.FAILED -> {
                        val failedInfo = if (safeTotal > 1) {
                            "تعذّر اكتمال تسليم الرسالة: فشل إرسال ${existing.sentFailedParts.size} من $safeTotal أجزاء، وتأكد تسليم ${updatedDeliveredOk.size} جزء فقط."
                        } else {
                            existing.detailArabic
                        }
                        ReadySendPhase.FAILED to failedInfo
                    }

                    updatedDeliveredFailed.isNotEmpty() -> {
                        if (safeTotal > 1) {
                            val partLabel = if (resultCode != Activity.RESULT_OK) {
                                "فشل أو لم يتأكد تسليم الجزء ${safePartIndex + 1} من $safeTotal"
                            } else {
                                "لم يتأكد تسليم جميع أجزاء الرسالة ($safeTotal)"
                            }
                            ReadySendPhase.DELIVERY_INCOMPLETE to
                                "$partLabel (سُلّم ${updatedDeliveredOk.size}، فشل/غير مؤكد ${updatedDeliveredFailed.size}) — لا يمكن اعتبار الرسالة كاملة واصلة."
                        } else if (resultCode == Activity.RESULT_CANCELED || existing.phase == ReadySendPhase.CARRIER_ACCEPTED) {
                            ReadySendPhase.CARRIER_ACCEPTED to
                                "لم يتم تأكيد تسليم الرسالة إلى هاتف المستلم من قِبل الشبكة (قد تكون الشبكة لا تدعم تقارير التسليم)."
                        } else {
                            ReadySendPhase.DELIVERY_INCOMPLETE to
                                "فشل أو لم يتأكد تسليم الرسالة إلى هاتف المستلم (رمز التقرير: $resultCode)."
                        }
                    }

                    updatedDeliveredOk.size >= safeTotal && !(safeTotal == 1 && !isLastPart) -> {
                        val msg = if (safeTotal > 1) {
                            "تم تأكيد وصول وتسليم جميع أجزاء الرسالة ($safeTotal/$safeTotal) إلى هاتف المستلم بنجاح."
                        } else {
                            "تم تأكيد وصول الرسالة وتسليمها إلى هاتف المستلم بنجاح."
                        }
                        ReadySendPhase.DELIVERED to msg
                    }

                    else -> {
                        val fallbackPhase = when (existing.phase) {
                            ReadySendPhase.CARRIER_ACCEPTED -> ReadySendPhase.CARRIER_ACCEPTED
                            else -> ReadySendPhase.MODEM_ACCEPTED
                        }
                        val progressNote = if (isLastPart && safeTotal > 1) {
                            "وصل تقرير الجزء الأخير، لكن تأكد تسليم ${updatedDeliveredOk.size} من $safeTotal أجزاء فقط — بانتظار تأكيد بقية الأجزاء."
                        } else {
                            "تم تأكيد تسليم ${updatedDeliveredOk.size} من $safeTotal أجزاء فقط — بانتظار تأكيد بقية الأجزاء."
                        }
                        fallbackPhase to progressNote
                    }
                }

                existing.copy(
                    phase = nextPhase,
                    detailArabic = nextDetail,
                    totalParts = safeTotal,
                    deliveredOkParts = updatedDeliveredOk,
                    deliveredFailedParts = updatedDeliveredFailed,
                    timestampMillis = nowMillis
                )
            }
        }
    }

    private fun updateMatchingAttempt(
        messageId: String,
        attemptId: String,
        transform: (ReadySendStatus) -> ReadySendStatus
    ) {
        val matchesAttempt: (ReadySendStatus) -> Boolean = { item ->
            item.localMessageId == messageId &&
                item.attemptId.isNotBlank() &&
                item.attemptId == attemptId
        }

        _recentHistory.update { list ->
            list.map { item -> if (matchesAttempt(item)) transform(item) else item }
        }
        _latestStatus.update { current ->
            if (current != null && matchesAttempt(current)) transform(current) else current
        }
    }

    fun dismissLatest() {
        synchronized(stateLock) {
            _latestStatus.value = null
        }
    }

    fun clearAll() {
        synchronized(stateLock) {
            _latestStatus.value = null
            _recentHistory.value = emptyList()
        }
    }
}

sealed class ReadySendAttemptOutcome {
    data class SubmittedToModem(val status: ReadySendStatus) : ReadySendAttemptOutcome()
    data class Blocked(val reasonArabic: String) : ReadySendAttemptOutcome()
    data class FailedImmediately(val status: ReadySendStatus) : ReadySendAttemptOutcome()
}

/**
 * Pure, testable single-message dispatcher for ready-made templates.
 * Enforces permission checks, PhoneNumberNormalizer validation, selected SIM routing,
 * and strict duplicate-send prevention without touching OTP queues or Room tables.
 */
class ReadyMessageSender(
    private val smsDispatcher: SmsDispatcher,
    private val timeProvider: () -> Long = System::currentTimeMillis,
    private val duplicateCooldownMillis: Long = DEFAULT_DUPLICATE_COOLDOWN_MS
) {
    private val sendingInFlight = AtomicBoolean(false)

    @Volatile
    private var lastSubmittedFingerprint: String? = null

    @Volatile
    private var lastSubmittedAtMillis: Long = 0L

    fun sendSingleMessage(
        rawPhone: String,
        recipientName: String,
        templateName: String,
        messageBody: String,
        subscriptionId: Int
    ): ReadySendAttemptOutcome {
        if (!smsDispatcher.hasSendSmsPermission()) {
            return ReadySendAttemptOutcome.Blocked(
                "صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة. يرجى منح الصلاحية أولاً."
            )
        }

        val phoneResult = PhoneNumberNormalizer.normalize(rawPhone)
        val destinationE164 = when (phoneResult) {
            is PhoneNormalizationResult.Valid -> phoneResult.e164
            is PhoneNormalizationResult.Invalid -> {
                return ReadySendAttemptOutcome.Blocked(phoneResult.reasonArabic)
            }
        }

        val normalizedBody = PhoneNumberNormalizer.normalizeMessageFormatting(messageBody)
        if (normalizedBody.isBlank()) {
            return ReadySendAttemptOutcome.Blocked("نص الرسالة فارغ. يرجى اختيار قالب أو كتابة نص الرسالة.")
        }

        val unfilledPlaceholders = findUnprocessedPlaceholders(normalizedBody)
        if (unfilledPlaceholders.isNotEmpty()) {
            return ReadySendAttemptOutcome.Blocked(
                formatMissingVariablesErrorArabic(unfilledPlaceholders)
            )
        }

        if (!sendingInFlight.compareAndSet(false, true)) {
            return ReadySendAttemptOutcome.Blocked(
                "توجد رسالة قيد الإرسال حالياً. يرجى الانتظار لحظة لمنع التكرار."
            )
        }

        val now = timeProvider()
        val fingerprint = "$destinationE164\u0000$normalizedBody"
        return try {
            val prevFingerprint = lastSubmittedFingerprint
            if (prevFingerprint == fingerprint &&
                (now - lastSubmittedAtMillis) in 0 until duplicateCooldownMillis
            ) {
                return ReadySendAttemptOutcome.Blocked(
                    "تم إرسال نفس الرسالة إلى هذا الرقم للتو. يرجى الانتظار بضع ثوانٍ لمنع الإرسال المكرر."
                )
            }

            val localMessageId = "${ManualSmsStatusTracker.ID_PREFIX}${UUID.randomUUID()}"
            val attemptId = UUID.randomUUID().toString()
            val cleanRecipientName = recipientName.trim().ifBlank { destinationE164 }

            val submittingStatus = ReadySendStatus(
                localMessageId = localMessageId,
                attemptId = attemptId,
                recipientName = cleanRecipientName,
                recipientPhone = destinationE164,
                templateName = templateName,
                messageText = normalizedBody,
                phase = ReadySendPhase.SUBMITTING,
                detailArabic = "جاري تمرير الرسالة إلى مودم الشريحة المختارة…",
                subscriptionId = subscriptionId,
                timestampMillis = now
            )
            ManualSmsStatusTracker.register(submittingStatus)

            when (
                val result = smsDispatcher.sendSms(
                    localMessageId = localMessageId,
                    destinationE164 = destinationE164,
                    body = normalizedBody,
                    subscriptionId = subscriptionId,
                    attemptId = attemptId
                )
            ) {
                is ImmediateDispatchResult.DispatchedToModem -> {
                    lastSubmittedFingerprint = fingerprint
                    lastSubmittedAtMillis = now
                    val accepted = submittingStatus.copy(
                        phase = ReadySendPhase.MODEM_ACCEPTED,
                        detailArabic = "تم قبول طلب الإرسال من مودم الهاتف — لم يُؤكد الإرسال عبر الشبكة أو وصول الرسالة للمستلم بعد.",
                        timestampMillis = timeProvider()
                    )
                    ManualSmsStatusTracker.register(accepted)
                    ReadySendAttemptOutcome.SubmittedToModem(accepted)
                }

                is ImmediateDispatchResult.SimNotReady -> {
                    // Nothing was handed to the modem; keep the tracker clean and allow immediate retry once SIM is ready.
                    if (lastSubmittedFingerprint == fingerprint) {
                        lastSubmittedFingerprint = null
                    }
                    ManualSmsStatusTracker.dismissLatest()
                    ReadySendAttemptOutcome.Blocked(result.reasonArabic)
                }

                is ImmediateDispatchResult.FailedImmediately -> {
                    // Allow immediate retry after fixing the root cause.
                    if (lastSubmittedFingerprint == fingerprint) {
                        lastSubmittedFingerprint = null
                    }
                    val failed = submittingStatus.copy(
                        phase = ReadySendPhase.FAILED,
                        detailArabic = result.reasonArabic,
                        isPermanentFailure = result.isPermanent,
                        timestampMillis = timeProvider()
                    )
                    ManualSmsStatusTracker.register(failed)
                    ReadySendAttemptOutcome.FailedImmediately(failed)
                }
            }
        } finally {
            sendingInFlight.set(false)
        }
    }

    companion object {
        const val DEFAULT_DUPLICATE_COOLDOWN_MS = 10_000L
    }
}

data class ReadyMessagesUiState(
    val selectedCategory: ReadyTemplateCategory = ReadyTemplateCategory.ALL,
    val searchQuery: String = "",
    val allTemplates: List<ReadyMessageTemplate> = emptyList(),
    val templates: List<ReadyMessageTemplate> = emptyList(),
    val selectedTemplate: ReadyMessageTemplate? = null,
    val isLoadingTemplates: Boolean = false,
    val templatesError: String? = null,
    val variableValues: Map<String, String> = emptyMap(),
    val editableMessageText: String = "",
    val isMessageManuallyEdited: Boolean = false,
    val recipientMode: ReadyRecipientMode = ReadyRecipientMode.SUBSCRIBER,
    val selectedSubscriber: SubscriberInfo? = null,
    val manualRecipientName: String = "",
    val manualPhoneInput: String = "",
    val hasSendSmsPermission: Boolean = false,
    val selectedSubscriptionId: Int = -1,
    val selectedSimLabel: String = "الشريحة الافتراضية",
    val isSending: Boolean = false,
    val showConfirmDialog: Boolean = false,
    val latestSendStatus: ReadySendStatus? = null,
    val recentHistory: List<ReadySendStatus> = emptyList(),
    val validationError: String? = null
) {
    val unfilledPlaceholders: List<String>
        get() = findUnprocessedPlaceholders(editableMessageText)

    val missingVariablesArabicLabels: List<String>
        get() = unfilledPlaceholders.map { key ->
            val label = ReadyMessageCatalog.getVariableDefinition(key).labelArabic
            "$label ({$key})"
        }

    val missingVariablesErrorArabic: String?
        get() = unfilledPlaceholders
            .takeIf { it.isNotEmpty() }
            ?.let(::formatMissingVariablesErrorArabic)

    val smsSegmentCount: Int
        get() = ReadyMessageCatalog.estimateSmsSegments(editableMessageText)

    val resolvedRecipientPhoneRaw: String
        get() = when (recipientMode) {
            ReadyRecipientMode.SUBSCRIBER -> selectedSubscriber?.phoneNormalized ?: selectedSubscriber?.phoneRaw.orEmpty()
            ReadyRecipientMode.MANUAL -> manualPhoneInput
        }

    val resolvedRecipientPhoneResult: PhoneNormalizationResult?
        get() {
            val raw = resolvedRecipientPhoneRaw
            if (raw.isBlank()) return null
            return PhoneNumberNormalizer.normalize(raw)
        }

    val resolvedRecipientName: String
        get() = when (recipientMode) {
            ReadyRecipientMode.SUBSCRIBER -> selectedSubscriber?.name?.trim().orEmpty()
            ReadyRecipientMode.MANUAL -> manualRecipientName.trim()
        }

    val hasValidSingleRecipient: Boolean
        get() = resolvedRecipientPhoneResult is PhoneNormalizationResult.Valid

    val isSelectedTemplateSmsAllowed: Boolean
        get() = selectedTemplate?.isSmsAllowed == true

    val canInitiateSend: Boolean
        get() = !isSending &&
            hasSendSmsPermission &&
            hasValidSingleRecipient &&
            templatesError == null &&
            selectedTemplate != null &&
            selectedTemplate.isSmsAllowed &&
            PhoneNumberNormalizer.normalizeMessageFormatting(editableMessageText).isNotEmpty() &&
            unfilledPlaceholders.isEmpty()
}

private val unprocessedPlaceholderRegex = Regex("\\{([^{}\\r\\n]{1,40})\\}")

fun findUnprocessedPlaceholders(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val fromCatalog = ReadyMessageCatalog.findUnfilledPlaceholders(text)
    val extended = unprocessedPlaceholderRegex.findAll(text)
        .map { it.groupValues[1].trim() }
        .filter { it.isNotEmpty() }
        .toList()
    return (fromCatalog + extended).distinct()
}

fun formatMissingVariablesErrorArabic(placeholders: List<String>): String {
    val labels = placeholders.map { key ->
        val label = ReadyMessageCatalog.getVariableDefinition(key).labelArabic
        "$label ({$key})"
    }
    return "يرجى تعبئة المتغيرات الناقصة قبل الإرسال: ${labels.joinToString("، ")}. يمكنك تعبئتها في الحقول أعلاه أو حذفها من نص الرسالة."
}

private fun formatChannelBlockedErrorArabic(template: ReadyMessageTemplate): String {
    val ch = template.channel.trim().ifBlank { "غير محددة" }
    return "هذا القالب (${template.id}) مخصّص لقناة أخرى ($ch) ولا يُسمح بإرساله عبر SMS."
}

class ReadyMessagesViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as OtpGatewayApp
    private val sender = ReadyMessageSender(smsDispatcher = app.smsDispatcher)

    private val _uiState = MutableStateFlow(
        ReadyMessagesUiState(
            hasSendSmsPermission = app.smsDispatcher.hasSendSmsPermission()
        )
    )
    val uiState: StateFlow<ReadyMessagesUiState> = _uiState.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    @Volatile
    private var lastLoadedSupabaseUrl: String? = null

    init {
        viewModelScope.launch {
            app.preferences.configFlow.collect { config ->
                val label = app.simCardManager.resolveSimLabel(config.selectedSubscriptionId)
                _uiState.update {
                    it.copy(
                        selectedSubscriptionId = config.selectedSubscriptionId,
                        selectedSimLabel = label
                    )
                }
                val normalizedUrl = config.supabaseUrl.trim().trimEnd('/')
                if (lastLoadedSupabaseUrl == null ||
                    (normalizedUrl.isNotBlank() && normalizedUrl != lastLoadedSupabaseUrl)
                ) {
                    lastLoadedSupabaseUrl = normalizedUrl
                    refreshTemplatesFromSupabase()
                }
            }
        }

        viewModelScope.launch {
            ManualSmsStatusTracker.latestStatus.collect { status ->
                _uiState.update { it.copy(latestSendStatus = status) }
            }
        }

        viewModelScope.launch {
            ManualSmsStatusTracker.recentHistory.collect { history ->
                _uiState.update { it.copy(recentHistory = history) }
            }
        }
    }

    fun refreshTemplatesFromSupabase() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingTemplates = true,
                    templatesError = null
                )
            }

            val config = app.preferences.configFlow.first()
            val apiKey = app.secretStorage.getSupabaseApiKey()
            lastLoadedSupabaseUrl = config.supabaseUrl.trim().trimEnd('/')

            val result = app.messageTemplatesClient.fetchTemplates(config, apiKey)
            result.fold(
                onSuccess = { remoteTemplates ->
                    val mapped = remoteTemplates.map { it.toReadyMessageTemplate() }
                    _uiState.update { state ->
                        val filtered = ReadyMessageCatalog.filterTemplates(
                            category = state.selectedCategory,
                            query = state.searchQuery,
                            source = mapped
                        )
                        val prevId = state.selectedTemplate?.id
                        val nextSelected = mapped.firstOrNull { it.id == prevId }
                            ?: filtered.firstOrNull { it.isSmsAllowed }
                            ?: filtered.firstOrNull()
                            ?: mapped.firstOrNull { it.isSmsAllowed }
                            ?: mapped.firstOrNull()
                        val selectionChanged = nextSelected?.id != prevId
                        val nextText = when {
                            nextSelected == null -> ""
                            state.isMessageManuallyEdited && !selectionChanged -> state.editableMessageText
                            else -> ReadyMessageCatalog.renderTemplate(nextSelected.body, state.variableValues)
                        }
                        state.copy(
                            allTemplates = mapped,
                            templates = filtered,
                            selectedTemplate = nextSelected,
                            editableMessageText = nextText,
                            isMessageManuallyEdited = if (selectionChanged) false else state.isMessageManuallyEdited,
                            isLoadingTemplates = false,
                            templatesError = null,
                            validationError = null
                        )
                    }
                },
                onFailure = { err ->
                    val message = err.message?.takeIf { it.isNotBlank() }
                        ?: "تعذر تحميل القوالب من قاعدة البيانات Supabase."
                    _uiState.update { state ->
                        state.copy(
                            allTemplates = emptyList(),
                            templates = emptyList(),
                            selectedTemplate = null,
                            editableMessageText = "",
                            isMessageManuallyEdited = false,
                            isLoadingTemplates = false,
                            templatesError = message,
                            showConfirmDialog = false
                        )
                    }
                }
            )
        }
    }

    fun refreshEnvironment() {
        val hasPerm = app.smsDispatcher.hasSendSmsPermission()
        val label = app.simCardManager.resolveSimLabel(_uiState.value.selectedSubscriptionId)
        _uiState.update {
            it.copy(
                hasSendSmsPermission = hasPerm,
                selectedSimLabel = label
            )
        }
    }

    fun selectCategory(category: ReadyTemplateCategory) {
        _uiState.update { state ->
            state.copy(
                selectedCategory = category,
                templates = ReadyMessageCatalog.filterTemplates(
                    category = category,
                    query = state.searchQuery,
                    source = state.allTemplates
                )
            )
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                templates = ReadyMessageCatalog.filterTemplates(
                    category = state.selectedCategory,
                    query = query,
                    source = state.allTemplates
                )
            )
        }
    }

    fun selectTemplate(template: ReadyMessageTemplate) {
        _uiState.update { state ->
            val rendered = ReadyMessageCatalog.renderTemplate(template.body, state.variableValues)
            val channelError = if (!template.isSmsAllowed) {
                formatChannelBlockedErrorArabic(template)
            } else {
                null
            }
            state.copy(
                selectedTemplate = template,
                editableMessageText = rendered,
                isMessageManuallyEdited = false,
                validationError = channelError
            )
        }
    }

    fun updateVariable(key: String, value: String) {
        _uiState.update { state ->
            val updatedVars = state.variableValues.toMutableMap().apply {
                put(key, value)
            }
            val selected = state.selectedTemplate
            val nextText = if (state.isMessageManuallyEdited || selected == null) {
                state.editableMessageText
            } else {
                ReadyMessageCatalog.renderTemplate(selected.body, updatedVars)
            }
            state.copy(
                variableValues = updatedVars,
                editableMessageText = nextText,
                validationError = null
            )
        }
    }

    fun updateEditableMessage(text: String) {
        _uiState.update { state ->
            state.copy(
                editableMessageText = text,
                isMessageManuallyEdited = true,
                validationError = null
            )
        }
    }

    fun resetMessageToTemplate() {
        _uiState.update { state ->
            val selected = state.selectedTemplate
            val rendered = if (selected != null) {
                ReadyMessageCatalog.renderTemplate(selected.body, state.variableValues)
            } else {
                ""
            }
            state.copy(
                editableMessageText = rendered,
                isMessageManuallyEdited = false,
                validationError = null
            )
        }
    }

    fun setRecipientMode(mode: ReadyRecipientMode) {
        _uiState.update {
            it.copy(
                recipientMode = mode,
                validationError = null
            )
        }
    }

    fun selectSubscriber(subscriber: SubscriberInfo) {
        _uiState.update { state ->
            val prevSub = state.selectedSubscriber
            val canonicalNew = buildMap {
                subscriber.name.trim().takeIf { it.isNotEmpty() }?.let { put("name", it) }
                subscriber.planName.trim()
                    .takeIf { it.isNotEmpty() && it != "بدون باقة" && it != "—" }
                    ?.let { put("plan", it) }
                subscriber.endDateFormatted.trim()
                    .takeIf { it.isNotEmpty() && it != "—" && it != "غير محدد" }
                    ?.let { put("date", it); put("end_date", it) }
                subscriber.daysRemaining?.takeIf { it >= 0 }?.let { put("days", it.toString()) }
            }
            val canonicalPrev = buildMap {
                prevSub?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { put("name", it) }
                prevSub?.planName?.trim()?.takeIf { it.isNotEmpty() }?.let { put("plan", it) }
                prevSub?.endDateFormatted?.trim()?.takeIf { it.isNotEmpty() }?.let { put("date", it); put("end_date", it) }
                prevSub?.daysRemaining?.takeIf { it >= 0 }?.let { put("days", it.toString()) }
            }

            val selected = state.selectedTemplate
            val updatedVars = ReadyMessageCatalog.populateMatchingAliases(
                placeholders = selected?.placeholders.orEmpty(),
                canonicalValues = canonicalNew,
                existingValues = state.variableValues,
                previousCanonicalValues = canonicalPrev
            )

            val nextText = if (state.isMessageManuallyEdited || selected == null) {
                state.editableMessageText
            } else {
                ReadyMessageCatalog.renderTemplate(selected.body, updatedVars)
            }

            state.copy(
                recipientMode = ReadyRecipientMode.SUBSCRIBER,
                selectedSubscriber = subscriber,
                variableValues = updatedVars,
                editableMessageText = nextText,
                validationError = null
            )
        }
    }

    fun clearSelectedSubscriber() {
        _uiState.update { it.copy(selectedSubscriber = null, validationError = null) }
    }

    fun setManualRecipientName(name: String) {
        _uiState.update { state ->
            val selected = state.selectedTemplate
            val canonicalNew = name.trim().takeIf { it.isNotEmpty() }?.let { mapOf("name" to it) }.orEmpty()
            val canonicalPrev = state.manualRecipientName.trim().takeIf { it.isNotEmpty() }?.let { mapOf("name" to it) }.orEmpty()
            val updatedVars = ReadyMessageCatalog.populateMatchingAliases(
                placeholders = selected?.placeholders.orEmpty(),
                canonicalValues = canonicalNew,
                existingValues = state.variableValues,
                previousCanonicalValues = canonicalPrev
            )
            val nextText = if (state.isMessageManuallyEdited || selected == null) {
                state.editableMessageText
            } else {
                ReadyMessageCatalog.renderTemplate(selected.body, updatedVars)
            }
            state.copy(
                manualRecipientName = name,
                variableValues = updatedVars,
                editableMessageText = nextText,
                validationError = null
            )
        }
    }

    fun setManualPhoneInput(phone: String) {
        _uiState.update { it.copy(manualPhoneInput = phone, validationError = null) }
    }

    fun requestSendConfirmation() {
        val hasPerm = app.smsDispatcher.hasSendSmsPermission()
        val state = _uiState.value.copy(hasSendSmsPermission = hasPerm)
        _uiState.update { it.copy(hasSendSmsPermission = hasPerm) }

        if (state.isSending) return
        if (!hasPerm) {
            val msg = "صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة."
            _uiState.update { it.copy(validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        val selected = state.selectedTemplate
        if (selected == null || state.templatesError != null) {
            val msg = state.templatesError ?: "لم يتم اختيار قالب معتمد من قاعدة البيانات Supabase."
            _uiState.update { it.copy(validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        if (!selected.isSmsAllowed) {
            val msg = formatChannelBlockedErrorArabic(selected)
            _uiState.update { it.copy(validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        val phoneRaw = state.resolvedRecipientPhoneRaw
        if (phoneRaw.isBlank()) {
            val msg = "يرجى اختيار مشترك واحد أو إدخال رقم هاتف صحيح أولاً."
            _uiState.update { it.copy(validationError = msg) }
            return
        }
        val phoneResult = PhoneNumberNormalizer.normalize(phoneRaw)
        if (phoneResult is PhoneNormalizationResult.Invalid) {
            _uiState.update { it.copy(validationError = phoneResult.reasonArabic) }
            return
        }
        val normalizedBody = PhoneNumberNormalizer.normalizeMessageFormatting(state.editableMessageText)
        if (normalizedBody.isEmpty()) {
            val msg = "نص الرسالة فارغ. يرجى اختيار قالب أو كتابة نص الرسالة."
            _uiState.update { it.copy(validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        val missingVars = findUnprocessedPlaceholders(normalizedBody)
        if (missingVars.isNotEmpty()) {
            val msg = formatMissingVariablesErrorArabic(missingVars)
            _uiState.update { it.copy(validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }

        _uiState.update { it.copy(showConfirmDialog = true, validationError = null) }
    }

    fun dismissSendConfirmation() {
        _uiState.update { it.copy(showConfirmDialog = false) }
    }

    fun confirmAndSend() {
        val snapshot = _uiState.value
        if (snapshot.isSending) return

        val hasPerm = app.smsDispatcher.hasSendSmsPermission()
        if (!hasPerm) {
            val msg = "صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة."
            _uiState.update { it.copy(showConfirmDialog = false, hasSendSmsPermission = false, validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }

        val selected = snapshot.selectedTemplate
        if (selected == null || snapshot.templatesError != null) {
            val msg = snapshot.templatesError ?: "لم يتم اختيار قالب معتمد من قاعدة البيانات Supabase."
            _uiState.update { it.copy(showConfirmDialog = false, validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        if (!selected.isSmsAllowed) {
            val msg = formatChannelBlockedErrorArabic(selected)
            _uiState.update { it.copy(showConfirmDialog = false, validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }

        val phoneRaw = snapshot.resolvedRecipientPhoneRaw
        if (phoneRaw.isBlank()) {
            val msg = "يرجى اختيار مشترك واحد أو إدخال رقم هاتف صحيح أولاً."
            _uiState.update { it.copy(showConfirmDialog = false, validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        val phoneResult = PhoneNumberNormalizer.normalize(phoneRaw)
        if (phoneResult is PhoneNormalizationResult.Invalid) {
            _uiState.update { it.copy(showConfirmDialog = false, validationError = phoneResult.reasonArabic) }
            _snackbarEvents.tryEmit(phoneResult.reasonArabic)
            return
        }

        val normalizedBody = PhoneNumberNormalizer.normalizeMessageFormatting(snapshot.editableMessageText)
        if (normalizedBody.isEmpty()) {
            val msg = "نص الرسالة فارغ. يرجى اختيار قالب أو كتابة نص الرسالة."
            _uiState.update { it.copy(showConfirmDialog = false, validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }
        val missingVars = findUnprocessedPlaceholders(normalizedBody)
        if (missingVars.isNotEmpty()) {
            val msg = formatMissingVariablesErrorArabic(missingVars)
            _uiState.update { it.copy(showConfirmDialog = false, validationError = msg) }
            _snackbarEvents.tryEmit(msg)
            return
        }

        _uiState.update { it.copy(isSending = true, showConfirmDialog = false, validationError = null) }

        viewModelScope.launch {
            try {
                val outcome = sender.sendSingleMessage(
                    rawPhone = phoneRaw,
                    recipientName = snapshot.resolvedRecipientName,
                    templateName = "${selected.name} (${selected.id})",
                    messageBody = normalizedBody,
                    subscriptionId = snapshot.selectedSubscriptionId
                )

                when (outcome) {
                    is ReadySendAttemptOutcome.SubmittedToModem -> {
                        _snackbarEvents.tryEmit("تم تمرير الرسالة للمودم — بانتظار تأكيد الشبكة والتسليم")
                    }
                    is ReadySendAttemptOutcome.Blocked -> {
                        _uiState.update { it.copy(validationError = outcome.reasonArabic) }
                        _snackbarEvents.tryEmit(outcome.reasonArabic)
                    }
                    is ReadySendAttemptOutcome.FailedImmediately -> {
                        _uiState.update { it.copy(validationError = outcome.status.detailArabic) }
                        _snackbarEvents.tryEmit("فشل إرسال الرسالة: ${outcome.status.detailArabic}")
                    }
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isSending = false,
                        hasSendSmsPermission = app.smsDispatcher.hasSendSmsPermission()
                    )
                }
            }
        }
    }

    fun dismissStatusBanner() {
        ManualSmsStatusTracker.dismissLatest()
    }
}
