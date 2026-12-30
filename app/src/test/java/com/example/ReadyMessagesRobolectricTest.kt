package com.example

import android.app.Activity
import android.content.Intent
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.remote.SubscriberInfo
import com.example.data.remote.SubscriptionStatus
import com.example.data.templates.ReadyMessageCatalog
import com.example.data.templates.ReadyMessageTemplate
import com.example.data.templates.ReadyTemplateCategory
import com.example.sms.ImmediateDispatchResult
import com.example.sms.SmsDispatcher
import com.example.sms.SmsStatusReceiver
import com.example.ui.ManualSmsStatusTracker
import com.example.ui.ReadyMessageSender
import com.example.ui.ReadyMessagesUiState
import com.example.ui.ReadyMessagesViewModel
import com.example.ui.ReadyRecipientMode
import com.example.ui.ReadySendAttemptOutcome
import com.example.ui.ReadySendPhase
import com.example.ui.ReadySendStatus
import com.example.ui.formatMissingVariablesErrorArabic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private data class FakeSentCall(
    val localMessageId: String,
    val destinationE164: String,
    val body: String,
    val subscriptionId: Int,
    val attemptId: String
)

private class FakeReadySmsDispatcher(
    var permissionGranted: Boolean = true,
    var nextResult: ImmediateDispatchResult = ImmediateDispatchResult.DispatchedToModem
) : SmsDispatcher {
    val calls = mutableListOf<FakeSentCall>()

    override fun hasSendSmsPermission(): Boolean = permissionGranted

    override fun sendSms(
        localMessageId: String,
        destinationE164: String,
        body: String,
        subscriptionId: Int,
        attemptId: String
    ): ImmediateDispatchResult {
        calls.add(FakeSentCall(localMessageId, destinationE164, body, subscriptionId, attemptId))
        return nextResult
    }
}

@RunWith(RobolectricTestRunner::class)
class ReadyMessagesRobolectricTest {

    private lateinit var dispatcher: FakeReadySmsDispatcher
    private var fakeClockMillis = 1_700_000_000_000L

    @Before
    fun setUp() {
        ManualSmsStatusTracker.clearAll()
        dispatcher = FakeReadySmsDispatcher()
        fakeClockMillis = 1_700_000_000_000L
    }

    @After
    fun tearDown() {
        ManualSmsStatusTracker.clearAll()
    }

    @Test
    fun catalog_hasNoHardcodedLocalTemplatesBundled() {
        assertTrue(
            "All hardcoded local templates must be removed; Supabase public.message_templates is the sole source.",
            ReadyMessageCatalog.templates.isEmpty()
        )
    }

    private fun sampleDbTemplates(): List<ReadyMessageTemplate> = listOf(
        ReadyMessageTemplate(
            id = "db_subscription_activated",
            name = "إشعار تفعيل الاشتراك",
            category = ReadyTemplateCategory.SUBSCRIPTIONS,
            body = "مرحباً {name}، تم تفعيل اشتراكك في {plan} حتى {date}.",
            requiredVars = listOf("name", "plan", "date"),
            channel = "sms",
            isActive = true
        ),
        ReadyMessageTemplate(
            id = "db_payment_received",
            name = "إشعار استلام دفعة",
            category = ReadyTemplateCategory.PAYMENTS,
            body = "مرحباً {name}، تم استلام مبلغ {amount} بتاريخ {date}.",
            requiredVars = listOf("name", "amount", "date"),
            channel = "sms",
            isActive = true
        ),
        ReadyMessageTemplate(
            id = "db_payment_success",
            name = "إشعار نجاح عملية دفع",
            category = ReadyTemplateCategory.PAYMENTS,
            body = "شكراً {name}، نجحت عملية الدفع.",
            requiredVars = listOf("name"),
            channel = "sms",
            isActive = true
        ),
        ReadyMessageTemplate(
            id = "db_reward_points",
            name = "إشعار نقاط دعوة",
            category = ReadyTemplateCategory.REWARDS,
            body = "مبروك {name}، حصلت على {points} نقطة.",
            requiredVars = listOf("name", "points"),
            channel = "sms",
            isActive = true
        ),
        ReadyMessageTemplate(
            id = "db_push_only_notice",
            name = "إشعار داخل التطبيق فقط",
            category = ReadyTemplateCategory.GENERAL,
            body = "تنبيه خاص بالتطبيق فقط.",
            channel = "push",
            isActive = true
        )
    )

    @Test
    fun filterTemplates_filtersByCategoryAndArabicSearchQuery() {
        val source = sampleDbTemplates()
        val subscriptions = ReadyMessageCatalog.filterTemplates(ReadyTemplateCategory.SUBSCRIPTIONS, "", source)
        assertEquals(1, subscriptions.size)

        val paymentSearch = ReadyMessageCatalog.filterTemplates(ReadyTemplateCategory.ALL, "دفع", source)
        assertTrue(paymentSearch.any { it.id == "db_payment_received" })
        assertTrue(paymentSearch.any { it.id == "db_payment_success" })

        val rewardsInGeneral = ReadyMessageCatalog.filterTemplates(ReadyTemplateCategory.GENERAL, "نقاط دعوة", source)
        assertTrue(rewardsInGeneral.isEmpty())
    }

    @Test
    fun renderTemplate_substitutesVariablesWithoutMutatingSourceTemplate() {
        val source = sampleDbTemplates()
        val template = ReadyMessageCatalog.findById("db_subscription_activated", source)!!
        val originalBody = template.body

        val rendered = ReadyMessageCatalog.renderTemplate(
            body = template.body,
            values = mapOf(
                "name" to "أحمد علي",
                "plan" to "الباقة الذهبية",
                "date" to "2026-12-31"
            )
        )

        assertTrue(rendered.contains("أحمد علي"))
        assertTrue(rendered.contains("الباقة الذهبية"))
        assertTrue(rendered.contains("2026-12-31"))
        assertTrue(ReadyMessageCatalog.findUnfilledPlaceholders(rendered).isEmpty())

        assertEquals(originalBody, ReadyMessageCatalog.findById("db_subscription_activated", source)!!.body)
        assertTrue(originalBody.contains("{name}"))
    }

    @Test
    fun estimateSmsSegments_calculatesArabicAndAsciiCorrectly() {
        assertEquals(0, ReadyMessageCatalog.estimateSmsSegments(""))
        assertEquals(1, ReadyMessageCatalog.estimateSmsSegments("أهلاً بك"))
        assertEquals(2, ReadyMessageCatalog.estimateSmsSegments("أ".repeat(71)))
        assertEquals(1, ReadyMessageCatalog.estimateSmsSegments("A".repeat(160)))
        assertEquals(2, ReadyMessageCatalog.estimateSmsSegments("A".repeat(161)))
    }

    @Test
    fun singleRecipientState_validatesSubscriberAndManualPhoneNumbers() {
        val smsTemplate = sampleDbTemplates().first { it.isSmsAllowed }
        val pushTemplate = sampleDbTemplates().first { !it.isSmsAllowed }
        val subscriber = SubscriberInfo(
            id = "sub-1",
            name = "خالد سالم",
            phoneRaw = "0771234567",
            phoneNormalized = "+967771234567",
            planName = "الباقة الفضية",
            startDateMillis = null,
            endDateMillis = null,
            startDateFormatted = "2026-01-01",
            endDateFormatted = "2026-12-31",
            daysRemaining = 30,
            status = SubscriptionStatus.ACTIVE
        )

        val unfilledSubState = ReadyMessagesUiState(
            selectedTemplate = smsTemplate,
            recipientMode = ReadyRecipientMode.SUBSCRIBER,
            selectedSubscriber = subscriber,
            hasSendSmsPermission = true
        )
        assertTrue(unfilledSubState.hasValidSingleRecipient)
        assertFalse(unfilledSubState.canInitiateSend)

        val validSubState = unfilledSubState.copy(
            editableMessageText = "مرحباً خالد سالم، تم تفعيل اشتراكك!"
        )
        assertTrue(validSubState.hasValidSingleRecipient)
        assertTrue(validSubState.canInitiateSend)

        // Missing DB template must block send (fail-closed)
        assertFalse(validSubState.copy(selectedTemplate = null).canInitiateSend)
        // Non-SMS channel template must block send
        assertFalse(validSubState.copy(selectedTemplate = pushTemplate).canInitiateSend)

        val invalidEmailState = ReadyMessagesUiState(
            selectedTemplate = smsTemplate,
            recipientMode = ReadyRecipientMode.MANUAL,
            manualPhoneInput = "user@example.com",
            hasSendSmsPermission = true
        )
        assertFalse(invalidEmailState.hasValidSingleRecipient)
        assertFalse(invalidEmailState.canInitiateSend)

        val validArabicDigitsState = ReadyMessagesUiState(
            selectedTemplate = smsTemplate,
            recipientMode = ReadyRecipientMode.MANUAL,
            manualPhoneInput = "٠٧٧١٢٣٤٥٦٧",
            hasSendSmsPermission = true
        )
        assertTrue(validArabicDigitsState.hasValidSingleRecipient)
    }

    @Test
    fun sender_blocksSendWhenPermissionMissingOrPhoneInvalid() {
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })

        dispatcher.permissionGranted = false
        val denied = sender.sendSingleMessage(
            rawPhone = "0771234567",
            recipientName = "علي",
            templateName = "رسالة ترحيب",
            messageBody = "مرحباً علي",
            subscriptionId = 2
        )
        assertTrue(denied is ReadySendAttemptOutcome.Blocked)
        assertEquals(0, dispatcher.calls.size)

        dispatcher.permissionGranted = true
        val emailBlocked = sender.sendSingleMessage(
            rawPhone = "test@domain.com",
            recipientName = "علي",
            templateName = "رسالة ترحيب",
            messageBody = "مرحباً علي",
            subscriptionId = 2
        )
        assertTrue(emailBlocked is ReadySendAttemptOutcome.Blocked)
        assertEquals(0, dispatcher.calls.size)
    }

    @Test
    fun sender_forwardsSelectedSimAndPreventsRapidDuplicateSends() {
        val sender = ReadyMessageSender(
            smsDispatcher = dispatcher,
            timeProvider = { fakeClockMillis },
            duplicateCooldownMillis = 10_000L
        )

        val first = sender.sendSingleMessage(
            rawPhone = "0771234567",
            recipientName = "سارة",
            templateName = "إشعار تفعيل الاشتراك",
            messageBody = "مرحباً سارة، تم تفعيل اشتراكك.",
            subscriptionId = 7
        )
        assertTrue(first is ReadySendAttemptOutcome.SubmittedToModem)
        assertEquals(1, dispatcher.calls.size)
        assertEquals(7, dispatcher.calls.first().subscriptionId)
        assertEquals("+967771234567", dispatcher.calls.first().destinationE164)
        assertTrue(dispatcher.calls.first().localMessageId.startsWith(ManualSmsStatusTracker.ID_PREFIX))

        // Immediate duplicate tap within cooldown is blocked.
        fakeClockMillis += 3_000L
        val duplicate = sender.sendSingleMessage(
            rawPhone = "+967771234567",
            recipientName = "سارة",
            templateName = "إشعار تفعيل الاشتراك",
            messageBody = "مرحباً سارة، تم تفعيل اشتراكك.",
            subscriptionId = 7
        )
        assertTrue(duplicate is ReadySendAttemptOutcome.Blocked)
        assertEquals(1, dispatcher.calls.size)

        // After cooldown expires, sending is allowed again.
        fakeClockMillis += 11_000L
        val afterCooldown = sender.sendSingleMessage(
            rawPhone = "+967771234567",
            recipientName = "سارة",
            templateName = "إشعار تفعيل الاشتراك",
            messageBody = "مرحباً سارة، تم تفعيل اشتراكك.",
            subscriptionId = 7
        )
        assertTrue(afterCooldown is ReadySendAttemptOutcome.SubmittedToModem)
        assertEquals(2, dispatcher.calls.size)
    }

    @Test
    fun statusLifecycle_distinguishesModemAcceptanceCarrierAcceptanceAndDelivery() {
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })
        val outcome = sender.sendSingleMessage(
            rawPhone = "0731112233",
            recipientName = "ناصر",
            templateName = "رسالة شكر للمستخدم",
            messageBody = "شكراً لك يا ناصر",
            subscriptionId = 3
        ) as ReadySendAttemptOutcome.SubmittedToModem

        // Modem acceptance is NOT confirmed delivery!
        assertEquals(ReadySendPhase.MODEM_ACCEPTED, outcome.status.phase)
        assertFalse(outcome.status.phase.isConfirmedDelivered)

        // Non-final part accepted does not jump to carrier-accepted yet.
        ManualSmsStatusTracker.onSentBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = outcome.status.attemptId,
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = false
        )
        assertEquals(ReadySendPhase.MODEM_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)

        // Stale attemptId broadcast is ignored.
        ManualSmsStatusTracker.onSentBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = "stale-attempt-id",
            resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
            errorCode = -1,
            isLastPart = true
        )
        assertEquals(ReadySendPhase.MODEM_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)

        // Carrier acceptance (RESULT_OK) is STILL not confirmed recipient delivery!
        ManualSmsStatusTracker.onSentBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = outcome.status.attemptId,
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true
        )
        val afterSent = ManualSmsStatusTracker.latestStatus.value
        assertNotNull(afterSent)
        assertEquals(ReadySendPhase.CARRIER_ACCEPTED, afterSent!!.phase)
        assertFalse(afterSent.phase.isConfirmedDelivered)

        // Unconfirmed delivery report keeps CARRIER_ACCEPTED instead of falsely claiming delivered.
        ManualSmsStatusTracker.onDeliveredBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = outcome.status.attemptId,
            resultCode = Activity.RESULT_CANCELED,
            partIndex = 0,
            totalParts = 1,
            isLastPart = true
        )
        assertEquals(ReadySendPhase.CARRIER_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)
        assertFalse(ManualSmsStatusTracker.latestStatus.value!!.phase.isConfirmedDelivered)

        // Late RESULT_OK for a part already marked unconfirmed must NOT falsely flip to DELIVERED.
        ManualSmsStatusTracker.onDeliveredBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = outcome.status.attemptId,
            resultCode = Activity.RESULT_OK,
            partIndex = 0,
            totalParts = 1,
            isLastPart = true
        )
        assertEquals(ReadySendPhase.CARRIER_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)
        assertFalse(ManualSmsStatusTracker.latestStatus.value!!.phase.isConfirmedDelivered)
    }

    @Test
    fun immediateFailure_setsFailedPhaseAndAllowsImmediateRetry() {
        dispatcher.nextResult = ImmediateDispatchResult.FailedImmediately(
            reasonArabic = "وضع الطيران مفعّل",
            isPermanent = false
        )
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })

        val failed = sender.sendSingleMessage(
            rawPhone = "0771234567",
            recipientName = "محمد",
            templateName = "رسالة إدارية عامة",
            messageBody = "تنويه إداري مهم",
            subscriptionId = 1
        )
        assertTrue(failed is ReadySendAttemptOutcome.FailedImmediately)
        assertEquals(ReadySendPhase.FAILED, ManualSmsStatusTracker.latestStatus.value?.phase)

        // Immediately retrying after fixing the issue must NOT be blocked by cooldown.
        dispatcher.nextResult = ImmediateDispatchResult.DispatchedToModem
        val retried = sender.sendSingleMessage(
            rawPhone = "0771234567",
            recipientName = "محمد",
            templateName = "رسالة إدارية عامة",
            messageBody = "تنويه إداري مهم",
            subscriptionId = 1
        )
        assertTrue(retried is ReadySendAttemptOutcome.SubmittedToModem)
        assertEquals(2, dispatcher.calls.size)
    }

    @Test
    fun manualSmsBroadcast_doesNotMixIntoOtpDatabaseTable() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })
            val outcome = sender.sendSingleMessage(
                rawPhone = "0779998877",
                recipientName = "ياسر",
                templateName = "إشعار منح مكافأة",
                messageBody = "مبروك ياسر!",
                subscriptionId = 1
            ) as ReadySendAttemptOutcome.SubmittedToModem

            val receiver = SmsStatusReceiver()
            val intent = Intent(SmsStatusReceiver.ACTION_SMS_SENT).apply {
                putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, outcome.status.localMessageId)
                putExtra(SmsStatusReceiver.EXTRA_ATTEMPT_ID, outcome.status.attemptId)
                putExtra(SmsStatusReceiver.EXTRA_IS_LAST_PART, true)
            }
            context.sendOrderedBroadcast(
                intent,
                null,
                receiver,
                null,
                Activity.RESULT_OK,
                null,
                null
            )
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            // Wait briefly for Dispatchers.IO coroutine inside SmsStatusReceiver.
            val deadline = System.currentTimeMillis() + 3_000L
            while (ManualSmsStatusTracker.latestStatus.value?.phase != ReadySendPhase.CARRIER_ACCEPTED &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(25)
            }

            assertEquals(ReadySendPhase.CARRIER_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)
            assertEquals(0, db.otpMessageDao().observeAllMessages().first().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun singlePartDelivery_confirmsDeliveredOnlyWithMatchingAttemptId() {
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })
        val outcome = sender.sendSingleMessage(
            rawPhone = "0771234567",
            recipientName = "سعيد",
            templateName = "رسالة ترحيب بمستخدم جديد",
            messageBody = "أهلاً بك يا سعيد",
            subscriptionId = 1
        ) as ReadySendAttemptOutcome.SubmittedToModem

        // Missing or mismatched attemptId must be strictly ignored.
        ManualSmsStatusTracker.onDeliveredBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = "",
            resultCode = Activity.RESULT_OK,
            partIndex = 0,
            totalParts = 1,
            isLastPart = true
        )
        ManualSmsStatusTracker.onDeliveredBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = "wrong-attempt-id",
            resultCode = Activity.RESULT_OK,
            partIndex = 0,
            totalParts = 1,
            isLastPart = true
        )
        assertEquals(ReadySendPhase.MODEM_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)
        assertFalse(ManualSmsStatusTracker.latestStatus.value!!.phase.isConfirmedDelivered)

        // Matching single-part delivered broadcast marks DELIVERED.
        ManualSmsStatusTracker.onDeliveredBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = outcome.status.attemptId,
            resultCode = Activity.RESULT_OK,
            partIndex = 0,
            totalParts = 1,
            isLastPart = true
        )
        val finalStatus = ManualSmsStatusTracker.latestStatus.value!!
        assertEquals(ReadySendPhase.DELIVERED, finalStatus.phase)
        assertTrue(finalStatus.phase.isConfirmedDelivered)
        assertEquals(setOf(0), finalStatus.deliveredOkParts)
    }

    @Test
    fun multipartDelivery_outOfOrderAndDuplicateReports_waitForAllUniqueParts() {
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })
        val outcome = sender.sendSingleMessage(
            rawPhone = "0772223344",
            recipientName = "فهد",
            templateName = "إشعار تفعيل الاشتراك",
            messageBody = "رسالة طويلة جداً تتكون من ثلاثة أجزاء لاختبار تسليم جميع الأجزاء بشكل دقيق.",
            subscriptionId = 2
        ) as ReadySendAttemptOutcome.SubmittedToModem

        val msgId = outcome.status.localMessageId
        val attemptId = outcome.status.attemptId

        // Sent reports arrive out of order: part 2 (isLastPart=true), then part 0, then part 1.
        ManualSmsStatusTracker.onSentBroadcast(msgId, attemptId, Activity.RESULT_OK, -1, partIndex = 2, totalParts = 3, isLastPart = true)
        assertEquals(ReadySendPhase.MODEM_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)
        ManualSmsStatusTracker.onSentBroadcast(msgId, attemptId, Activity.RESULT_OK, -1, partIndex = 0, totalParts = 3, isLastPart = false)
        assertEquals(ReadySendPhase.MODEM_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)
        ManualSmsStatusTracker.onSentBroadcast(msgId, attemptId, Activity.RESULT_OK, -1, partIndex = 1, totalParts = 3, isLastPart = false)
        assertEquals(ReadySendPhase.CARRIER_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)

        // Delivery report for last part (index 2) arrives first -> MUST NOT mark DELIVERED.
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_OK, partIndex = 2, totalParts = 3, isLastPart = true)
        assertEquals(ReadySendPhase.CARRIER_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)
        assertFalse(ManualSmsStatusTracker.latestStatus.value!!.phase.isConfirmedDelivered)

        // Duplicate delivery reports for part 2 and part 0 -> still only 2 unique parts, NOT DELIVERED.
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_OK, partIndex = 2, totalParts = 3, isLastPart = true)
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_OK, partIndex = 0, totalParts = 3, isLastPart = false)
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_OK, partIndex = 0, totalParts = 3, isLastPart = false)
        assertEquals(setOf(0, 2), ManualSmsStatusTracker.latestStatus.value?.deliveredOkParts)
        assertFalse(ManualSmsStatusTracker.latestStatus.value!!.phase.isConfirmedDelivered)

        // Missing part 1 finally confirmed -> NOW all 3/3 parts confirmed -> DELIVERED.
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_OK, partIndex = 1, totalParts = 3, isLastPart = false)
        val delivered = ManualSmsStatusTracker.latestStatus.value!!
        assertEquals(ReadySendPhase.DELIVERED, delivered.phase)
        assertTrue(delivered.phase.isConfirmedDelivered)
        assertEquals(3, delivered.totalParts)
        assertEquals(setOf(0, 1, 2), delivered.deliveredOkParts)
    }

    @Test
    fun multipartDelivery_whenOnePartFailsDelivery_neverMarksDelivered() {
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })
        val outcome = sender.sendSingleMessage(
            rawPhone = "0773334455",
            recipientName = "طارق",
            templateName = "إشعار استلام دفعة",
            messageBody = "رسالة طويلة لاختبار فشل تسليم جزء واحد فقط من الرسالة متعددة الأجزاء.",
            subscriptionId = 1
        ) as ReadySendAttemptOutcome.SubmittedToModem

        val msgId = outcome.status.localMessageId
        val attemptId = outcome.status.attemptId

        ManualSmsStatusTracker.onSentBroadcast(msgId, attemptId, Activity.RESULT_OK, -1, partIndex = 0, totalParts = 2, isLastPart = false)
        ManualSmsStatusTracker.onSentBroadcast(msgId, attemptId, Activity.RESULT_OK, -1, partIndex = 1, totalParts = 2, isLastPart = true)

        // Part 0 delivered OK, part 1 failed delivery.
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_OK, partIndex = 0, totalParts = 2, isLastPart = false)
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_CANCELED, partIndex = 1, totalParts = 2, isLastPart = true)

        val incomplete = ManualSmsStatusTracker.latestStatus.value!!
        assertEquals(ReadySendPhase.DELIVERY_INCOMPLETE, incomplete.phase)
        assertFalse(incomplete.phase.isConfirmedDelivered)
        assertEquals(setOf(0), incomplete.deliveredOkParts)
        assertEquals(setOf(1), incomplete.deliveredFailedParts)
        assertTrue(incomplete.detailArabic.contains("لا يمكن اعتبار الرسالة كاملة واصلة"))

        // Even a late OK report for the failed part does not falsely mark DELIVERED.
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_OK, partIndex = 1, totalParts = 2, isLastPart = true)
        assertEquals(ReadySendPhase.DELIVERY_INCOMPLETE, ManualSmsStatusTracker.latestStatus.value?.phase)
    }

    @Test
    fun multipartSentFailure_blocksDeliveredEvenIfOtherPartDeliversOk() {
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })
        val outcome = sender.sendSingleMessage(
            rawPhone = "0774445566",
            recipientName = "عمر",
            templateName = "رسالة إدارية عامة",
            messageBody = "رسالة طويلة لاختبار فشل إرسال جزء عبر الشبكة.",
            subscriptionId = 1
        ) as ReadySendAttemptOutcome.SubmittedToModem

        val msgId = outcome.status.localMessageId
        val attemptId = outcome.status.attemptId

        ManualSmsStatusTracker.onSentBroadcast(msgId, attemptId, Activity.RESULT_OK, -1, partIndex = 0, totalParts = 2, isLastPart = false)
        ManualSmsStatusTracker.onSentBroadcast(
            msgId,
            attemptId,
            SmsManager.RESULT_ERROR_NO_SERVICE,
            -1,
            partIndex = 1,
            totalParts = 2,
            isLastPart = true
        )
        assertEquals(ReadySendPhase.FAILED, ManualSmsStatusTracker.latestStatus.value?.phase)
        assertTrue(ManualSmsStatusTracker.latestStatus.value!!.detailArabic.contains("لم تصل الرسالة كاملةً"))

        // Even if part 0 is confirmed delivered, overall status stays FAILED.
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, attemptId, Activity.RESULT_OK, partIndex = 0, totalParts = 2, isLastPart = false)
        assertEquals(ReadySendPhase.FAILED, ManualSmsStatusTracker.latestStatus.value?.phase)
        assertFalse(ManualSmsStatusTracker.latestStatus.value!!.phase.isConfirmedDelivered)
    }

    @Test
    fun receiverForwardsPartIndexAndTotalPartsForManualDeliveredBroadcast() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })
        val outcome = sender.sendSingleMessage(
            rawPhone = "0775556677",
            recipientName = "ماجد",
            templateName = "إشعار منح مكافأة",
            messageBody = "رسالة اختبار بث متعدد الأجزاء.",
            subscriptionId = 1
        ) as ReadySendAttemptOutcome.SubmittedToModem

        val msgId = outcome.status.localMessageId
        val attemptId = outcome.status.attemptId

        fun sendDelivered(partIndex: Int, totalParts: Int, isLastPart: Boolean, targetAttemptId: String) {
            val receiver = SmsStatusReceiver()
            val intent = Intent(SmsStatusReceiver.ACTION_SMS_DELIVERED).apply {
                putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, msgId)
                putExtra(SmsStatusReceiver.EXTRA_ATTEMPT_ID, targetAttemptId)
                putExtra(SmsStatusReceiver.EXTRA_PART_INDEX, partIndex)
                putExtra(SmsStatusReceiver.EXTRA_TOTAL_PARTS, totalParts)
                putExtra(SmsStatusReceiver.EXTRA_IS_LAST_PART, isLastPart)
            }
            context.sendOrderedBroadcast(intent, null, receiver, null, Activity.RESULT_OK, null, null)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        // Send only part 1 (last part) of 2 -> receiver MUST pass partIndex=1, totalParts=2 so it does NOT mark DELIVERED.
        sendDelivered(partIndex = 1, totalParts = 2, isLastPart = true, targetAttemptId = attemptId)
        val deadline1 = System.currentTimeMillis() + 3_000L
        while (ManualSmsStatusTracker.latestStatus.value?.deliveredOkParts?.contains(1) != true &&
            System.currentTimeMillis() < deadline1
        ) {
            Thread.sleep(25)
        }
        assertEquals(setOf(1), ManualSmsStatusTracker.latestStatus.value?.deliveredOkParts)
        assertEquals(2, ManualSmsStatusTracker.latestStatus.value?.totalParts)
        assertFalse(ManualSmsStatusTracker.latestStatus.value!!.phase.isConfirmedDelivered)

        // Wrong attemptId broadcast for part 0 must be ignored.
        sendDelivered(partIndex = 0, totalParts = 2, isLastPart = false, targetAttemptId = "stale-attempt")
        Thread.sleep(150)
        assertEquals(setOf(1), ManualSmsStatusTracker.latestStatus.value?.deliveredOkParts)
        assertFalse(ManualSmsStatusTracker.latestStatus.value!!.phase.isConfirmedDelivered)

        // Real part 0 broadcast arrives -> now both parts delivered -> DELIVERED.
        sendDelivered(partIndex = 0, totalParts = 2, isLastPart = false, targetAttemptId = attemptId)
        val deadline2 = System.currentTimeMillis() + 3_000L
        while (ManualSmsStatusTracker.latestStatus.value?.phase != ReadySendPhase.DELIVERED &&
            System.currentTimeMillis() < deadline2
        ) {
            Thread.sleep(25)
        }
        assertEquals(ReadySendPhase.DELIVERED, ManualSmsStatusTracker.latestStatus.value?.phase)
        assertEquals(setOf(0, 1), ManualSmsStatusTracker.latestStatus.value?.deliveredOkParts)
    }

    @Test
    fun separateAttemptsForSameMessageId_doNotMixDeliveryReports() {
        val msgId = "${ManualSmsStatusTracker.ID_PREFIX}shared-id"
        val oldAttempt = ReadySendStatus(
            localMessageId = msgId,
            attemptId = "attempt-old",
            recipientName = "رامي",
            recipientPhone = "+967771234567",
            templateName = "رسالة ترحيب",
            messageText = "نص قديم",
            phase = ReadySendPhase.MODEM_ACCEPTED,
            detailArabic = "قُبلت في المودم",
            subscriptionId = 1,
            timestampMillis = fakeClockMillis
        )
        val newAttempt = oldAttempt.copy(
            attemptId = "attempt-new",
            messageText = "نص جديد",
            timestampMillis = fakeClockMillis + 1_000L
        )

        ManualSmsStatusTracker.register(oldAttempt)
        ManualSmsStatusTracker.register(newAttempt)

        // Reports belonging to attempt-old must NOT affect attempt-new.
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, "attempt-old", Activity.RESULT_OK, partIndex = 0, totalParts = 2, isLastPart = false)
        ManualSmsStatusTracker.onDeliveredBroadcast(msgId, "attempt-old", Activity.RESULT_OK, partIndex = 1, totalParts = 2, isLastPart = true)

        val current = ManualSmsStatusTracker.latestStatus.value!!
        assertEquals("attempt-new", current.attemptId)
        assertEquals(ReadySendPhase.MODEM_ACCEPTED, current.phase)
        assertTrue(current.deliveredOkParts.isEmpty())
    }

    @Test
    fun unfilledVariables_blockCanInitiateSendAndShowArabicLabels() {
        val subscriber = SubscriberInfo(
            id = "sub-vars",
            name = "سالم أحمد",
            phoneRaw = "0771234567",
            phoneNormalized = "+967771234567",
            planName = "الذهبية",
            startDateMillis = null,
            endDateMillis = null,
            startDateFormatted = "2026-01-01",
            endDateFormatted = "2026-12-31",
            daysRemaining = 30,
            status = SubscriptionStatus.ACTIVE
        )

        val state = ReadyMessagesUiState(
            recipientMode = ReadyRecipientMode.SUBSCRIBER,
            selectedSubscriber = subscriber,
            hasSendSmsPermission = true,
            editableMessageText = "مرحباً {name}، باقتك {plan} بمبلغ {amount} حتى {date} ونقاطك {points}."
        )

        assertFalse(state.canInitiateSend)
        assertEquals(listOf("name", "plan", "amount", "date", "points"), state.unfilledPlaceholders)

        val err = state.missingVariablesErrorArabic!!
        assertTrue(err.contains("اسم المستلم"))
        assertTrue(err.contains("اسم الباقة / الخطة"))
        assertTrue(err.contains("المبلغ"))
        assertTrue(err.contains("التاريخ"))
        assertTrue(err.contains("عدد النقاط / قيمة المكافأة"))
        assertTrue(err.contains("تعبئة المتغيرات"))
    }

    @Test
    fun deletedPlaceholderFromMessageText_doesNotBlockSending() {
        val subscriber = SubscriberInfo(
            id = "sub-del",
            name = "علي",
            phoneRaw = "0771234567",
            phoneNormalized = "+967771234567",
            planName = "الذهبية",
            startDateMillis = null,
            endDateMillis = null,
            startDateFormatted = "2026-01-01",
            endDateFormatted = "2026-12-31",
            daysRemaining = 30,
            status = SubscriptionStatus.ACTIVE
        )

        // User removed {name}, {plan}, {date} directly from the message body.
        val editedBody = "مرحباً، تم تفعيل اشتراكك بنجاح. شكراً لتعاملك معنا."
        val state = ReadyMessagesUiState(
            selectedTemplate = sampleDbTemplates().first { it.isSmsAllowed },
            recipientMode = ReadyRecipientMode.SUBSCRIBER,
            selectedSubscriber = subscriber,
            hasSendSmsPermission = true,
            editableMessageText = editedBody,
            isMessageManuallyEdited = true
        )
        assertTrue(state.unfilledPlaceholders.isEmpty())
        assertTrue(state.canInitiateSend)

        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })
        val outcome = sender.sendSingleMessage(
            rawPhone = "0771234567",
            recipientName = "علي",
            templateName = "إشعار تفعيل الاشتراك",
            messageBody = editedBody,
            subscriptionId = 1
        )
        assertTrue(outcome is ReadySendAttemptOutcome.SubmittedToModem)
        assertEquals(1, dispatcher.calls.size)
    }

    @Test
    fun sender_blocksBlankInvisibleAndUnfilledPlaceholderMessages() {
        val sender = ReadyMessageSender(dispatcher, timeProvider = { fakeClockMillis })

        listOf(
            "",
            "   \n\t  ",
            "\u200B\uFEFF",
            "مرحباً {name}، أهلاً بك.",
            "مرحباً { name }، أهلاً بك.",
            "تم دفع {amount} بتاريخ {date}.",
            "لديك {points} في باقة {plan}.",
            "قيمة {الاسم} مطلوبة.",
            "متغير مخصص {unknown_key}.",
            "متغير بشرطة {order-id}."
        ).forEach { badBody ->
            val outcome = sender.sendSingleMessage(
                rawPhone = "0771234567",
                recipientName = "أحمد",
                templateName = "اختبار",
                messageBody = badBody,
                subscriptionId = 1
            )
            assertTrue("Expected blocked for body: '$badBody'", outcome is ReadySendAttemptOutcome.Blocked)
        }

        assertEquals(0, dispatcher.calls.size)

        val formattedError = formatMissingVariablesErrorArabic(listOf("name", "amount"))
        assertTrue(formattedError.contains("اسم المستلم ({name})"))
        assertTrue(formattedError.contains("المبلغ ({amount})"))
    }

    @Test
    fun viewModel_requestSendConfirmationAndConfirmAndSend_revalidateAndBlock() {
        val app = ApplicationProvider.getApplicationContext<OtpGatewayApp>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.SEND_SMS)

        val vm = ReadyMessagesViewModel(app)
        // Without a loaded DB template, send confirmation must fail closed.
        vm.setRecipientMode(ReadyRecipientMode.MANUAL)
        vm.setManualPhoneInput("0771234567")
        vm.requestSendConfirmation()
        assertFalse(vm.uiState.value.showConfirmDialog)
        assertTrue(vm.uiState.value.validationError != null)

        // Non-SMS channel template must also be blocked in both requestSendConfirmation and confirmAndSend.
        val pushTemplate = sampleDbTemplates().first { it.id == "db_push_only_notice" }
        vm.selectTemplate(pushTemplate)
        vm.requestSendConfirmation()
        assertFalse(vm.uiState.value.showConfirmDialog)
        assertTrue(vm.uiState.value.validationError!!.contains("SMS"))
        vm.confirmAndSend()
        assertFalse(vm.uiState.value.isSending)
        assertTrue(vm.uiState.value.validationError!!.contains("SMS"))

        val paymentTemplate = ReadyMessageCatalog.findById("db_payment_received", sampleDbTemplates())!!
        vm.selectTemplate(paymentTemplate)
        vm.setRecipientMode(ReadyRecipientMode.MANUAL)
        vm.setManualPhoneInput("0771234567")

        // Unfilled placeholders block requestSendConfirmation.
        vm.requestSendConfirmation()
        assertFalse(vm.uiState.value.showConfirmDialog)
        val reqErr = vm.uiState.value.validationError!!
        assertTrue(reqErr.contains("اسم المستلم"))
        assertTrue(reqErr.contains("المبلغ"))
        assertTrue(reqErr.contains("التاريخ"))

        // Calling confirmAndSend directly must ALSO re-validate and block!
        vm.confirmAndSend()
        assertFalse(vm.uiState.value.showConfirmDialog)
        assertFalse(vm.uiState.value.isSending)
        assertTrue(vm.uiState.value.validationError!!.contains("المبلغ"))

        // Empty/whitespace message must ALSO be blocked in both methods.
        vm.updateEditableMessage("   \u200B  ")
        vm.requestSendConfirmation()
        assertFalse(vm.uiState.value.showConfirmDialog)
        assertTrue(vm.uiState.value.validationError!!.contains("فارغ"))

        vm.confirmAndSend()
        assertFalse(vm.uiState.value.showConfirmDialog)
        assertTrue(vm.uiState.value.validationError!!.contains("فارغ"))

        // Removing placeholders manually allows opening the confirmation dialog (never actually sending).
        vm.updateEditableMessage("تم استلام دفعتك بنجاح، شكراً لتعاملك معنا.")
        vm.requestSendConfirmation()
        assertTrue(vm.uiState.value.showConfirmDialog)
        assertEquals(null, vm.uiState.value.validationError)
        vm.dismissSendConfirmation()
        assertFalse(vm.uiState.value.showConfirmDialog)
    }
}
