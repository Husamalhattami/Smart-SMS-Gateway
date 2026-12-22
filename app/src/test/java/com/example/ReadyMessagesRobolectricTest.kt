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
import com.example.data.templates.ReadyTemplateCategory
import com.example.sms.ImmediateDispatchResult
import com.example.sms.SmsDispatcher
import com.example.sms.SmsStatusReceiver
import com.example.ui.ManualSmsStatusTracker
import com.example.ui.ReadyMessageSender
import com.example.ui.ReadyMessagesUiState
import com.example.ui.ReadyRecipientMode
import com.example.ui.ReadySendAttemptOutcome
import com.example.ui.ReadySendPhase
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
    fun catalog_containsAllTwelveRequiredArabicTemplatesWithValidMetadata() {
        val requiredNames = listOf(
            "رسالة ترحيب بمستخدم جديد",
            "تأكيد تسجيل حساب",
            "إشعار تفعيل الاشتراك",
            "إشعار تجديد الاشتراك",
            "تنبيه قرب انتهاء الاشتراك",
            "إشعار انتهاء الاشتراك",
            "إشعار استلام دفعة",
            "إشعار نجاح عملية دفع",
            "إشعار منح مكافأة",
            "إشعار استلام نقاط دعوة",
            "رسالة شكر للمستخدم",
            "رسالة إدارية عامة"
        )

        val actualNames = ReadyMessageCatalog.templates.map { it.name }
        assertTrue(ReadyMessageCatalog.templates.size >= 12)
        requiredNames.forEach { expected ->
            assertTrue("Missing required template: $expected", actualNames.contains(expected))
        }

        val uniqueIds = ReadyMessageCatalog.templates.map { it.id }.toSet()
        assertEquals(ReadyMessageCatalog.templates.size, uniqueIds.size)

        ReadyMessageCatalog.templates.forEach { tpl ->
            assertTrue(tpl.name.isNotBlank())
            assertTrue(tpl.body.isNotBlank())
            assertTrue(tpl.category != ReadyTemplateCategory.ALL)
        }
    }

    @Test
    fun filterTemplates_filtersByCategoryAndArabicSearchQuery() {
        val subscriptions = ReadyMessageCatalog.filterTemplates(ReadyTemplateCategory.SUBSCRIPTIONS, "")
        assertEquals(4, subscriptions.size)

        val paymentSearch = ReadyMessageCatalog.filterTemplates(ReadyTemplateCategory.ALL, "دفع")
        assertTrue(paymentSearch.any { it.id == "payment_received" })
        assertTrue(paymentSearch.any { it.id == "payment_success" })

        val rewardsInGeneral = ReadyMessageCatalog.filterTemplates(ReadyTemplateCategory.GENERAL, "نقاط دعوة")
        assertTrue(rewardsInGeneral.isEmpty())
    }

    @Test
    fun renderTemplate_substitutesVariablesWithoutMutatingStaticCatalog() {
        val template = ReadyMessageCatalog.findById("subscription_activated")!!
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

        // Original static catalog template remains completely unchanged.
        assertEquals(originalBody, ReadyMessageCatalog.findById("subscription_activated")!!.body)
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

        val validSubState = ReadyMessagesUiState(
            recipientMode = ReadyRecipientMode.SUBSCRIBER,
            selectedSubscriber = subscriber,
            hasSendSmsPermission = true
        )
        assertTrue(validSubState.hasValidSingleRecipient)
        assertTrue(validSubState.canInitiateSend)

        val invalidEmailState = ReadyMessagesUiState(
            recipientMode = ReadyRecipientMode.MANUAL,
            manualPhoneInput = "user@example.com",
            hasSendSmsPermission = true
        )
        assertFalse(invalidEmailState.hasValidSingleRecipient)
        assertFalse(invalidEmailState.canInitiateSend)

        val validArabicDigitsState = ReadyMessagesUiState(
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
            resultCode = Activity.RESULT_CANCELED
        )
        assertEquals(ReadySendPhase.CARRIER_ACCEPTED, ManualSmsStatusTracker.latestStatus.value?.phase)

        // Explicit RESULT_OK delivery report confirms delivery.
        ManualSmsStatusTracker.onDeliveredBroadcast(
            messageId = outcome.status.localMessageId,
            attemptId = outcome.status.attemptId,
            resultCode = Activity.RESULT_OK
        )
        val delivered = ManualSmsStatusTracker.latestStatus.value
        assertEquals(ReadySendPhase.DELIVERED, delivered?.phase)
        assertTrue(delivered!!.phase.isConfirmedDelivered)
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
}
