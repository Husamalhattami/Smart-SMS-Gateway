package com.example

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.GatewayPreferences
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.local.SmsMessageType
import com.example.data.local.SmsSourceQueue
import com.example.data.remote.RewardSmsGatewayClient
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.ui.components.SmsStatusTone
import com.example.ui.components.maskOtpInVerbatimBody
import com.example.ui.components.resolveSmsStatusPresentation
import com.example.ui.components.resolveUnifiedMessageCardData
import com.example.util.DeviceReadinessState
import com.example.util.SmsMessageCategoryResolver
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

private class SpecSecretStorage : SecretStorage {
    private var apiKey = "test-anon-key"
    private var fnToken = ""
    private var rewardToken = "reward-secret-token-1234567890"

    override fun saveSupabaseApiKey(apiKey: String) { this.apiKey = apiKey }
    override fun getSupabaseApiKey(): String = apiKey
    override fun hasApiKey(): Boolean = apiKey.isNotBlank()
    override fun clearApiKey() { apiKey = "" }

    override fun saveGatewayFunctionToken(token: String) { fnToken = token }
    override fun getGatewayFunctionToken(): String = fnToken
    override fun hasGatewayFunctionToken(): Boolean = fnToken.isNotBlank()
    override fun clearGatewayFunctionToken() { fnToken = "" }

    override fun saveRewardGatewayToken(token: String) { rewardToken = token }
    override fun getRewardGatewayToken(): String = rewardToken
    override fun hasRewardGatewayToken(): Boolean = rewardToken.isNotBlank()
    override fun clearRewardGatewayToken() { rewardToken = "" }
}

private data class SpecRecordedCall(
    val method: String,
    val url: String,
    val body: String
)

private class SpecMockInterceptor : Interceptor {
    var otpPendingJson = "[]"
    var rewardPendingJson = "[]"
    var failRewardFetchWithIo = false
    var failRewardReportWith500 = false
    var rewardClaimCount = 0
    val calls = mutableListOf<SpecRecordedCall>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        val method = req.method
        val buf = Buffer()
        req.body?.writeTo(buf)
        val reqBody = buf.readUtf8()
        calls.add(SpecRecordedCall(method, url, reqBody))

        if (failRewardFetchWithIo && url.contains("/functions/v1/reward-sms-gateway") &&
            reqBody.contains("\"action\":\"fetch_pending_rewards\"")
        ) {
            throw IOException("Network unreachable while contacting Supabase")
        }

        val (code, body) = when {
            url.contains("/functions/v1/reward-sms-gateway") -> when {
                reqBody.contains("\"action\":\"fetch_pending_rewards\"") -> {
                    200 to """{"requests":$rewardPendingJson}"""
                }
                reqBody.contains("\"action\":\"claim_reward_request\"") -> {
                    rewardClaimCount++
                    rewardPendingJson = "[]"
                    200 to """{"claimed":true}"""
                }
                reqBody.contains("\"action\":\"report_reward_status\"") -> {
                    if (failRewardReportWith500) {
                        500 to """{"error":"DATABASE_TIMEOUT"}"""
                    } else {
                        200 to """{"updated":true}"""
                    }
                }
                else -> 400 to """{"code":"UNKNOWN_ACTION"}"""
            }
            url.contains("/rest/v1/otp_requests") && method == "GET" -> 200 to otpPendingJson
            url.contains("/rest/v1/otp_requests") && method == "PATCH" && url.contains("status=eq.pending") -> {
                otpPendingJson = "[]"
                200 to """[{"id":"otp-1","status":"processing"}]"""
            }
            url.contains("/rest/v1/otp_requests") && method == "PATCH" -> 200 to """[{"id":"otp-1"}]"""
            else -> 404 to """{"code":"NOT_FOUND"}"""
        }

        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnifiedMessageSpecRobolectricTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences
    private lateinit var interceptor: SpecMockInterceptor
    private lateinit var engine: OtpGatewayEngine
    private val fakeClock = AtomicLong(1_730_000_000_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(context).grantPermissions(
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE
        )
        Shadows.shadowOf(context.packageManager)
            .setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        Shadows.shadowOf(context.packageManager)
            .setSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING, true)
        Shadows.shadowOf(context.getSystemService(TelephonyManager::class.java))?.apply {
            setIsSmsCapable(true)
            setDeviceSmsCapable(true)
        }
        configureReadyRobolectricSim(context)

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = GatewayPreferences(context)
        interceptor = SpecMockInterceptor()
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()

        engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = SpecSecretStorage(),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            readinessProvider = { DeviceReadinessState() },
            rewardGatewayClient = RewardSmsGatewayClient(okHttp),
            clock = { fakeClock.get() },
            batchPaceDelayMs = 0L
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun configureQueues() {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 10,
            maxRetries = 3,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )
        prefs.updateRewardGatewaySettings(
            enabled = true,
            functionName = "reward-sms-gateway"
        )
    }

    // Scenario 1: OTP category & masked code inside verbatim message body
    @Test
    fun `scenario 01 - otp message displays exact category and masks code safely`() = runTest {
        configureQueues()
        interceptor.otpPendingJson = """
            [{
              "id": "otp-1",
              "phone": "771234567",
              "otp_code": "584291",
              "message": "رمز التحقق الخاص بحساب العامل الذكي هو: 584291 لا تشاركه مع أحد.",
              "source_app": "smart_worker",
              "is_authorized": true,
              "status": "pending"
            }]
        """.trimIndent()

        engine.runCycle()
        val entity = db.otpMessageDao().getByRemoteId("otp-1")!!
        val card = resolveUnifiedMessageCardData(entity)

        assertEquals("OTP", card.categoryCode)
        assertEquals("رمز تحقق", card.categoryLabel)
        assertEquals("رمز التحقق الخاص بحساب العامل الذكي هو: 584291 لا تشاركه مع أحد.", card.fullMessageBody)
        val masked = maskOtpInVerbatimBody(card.fullMessageBody, entity.otpCode)
        assertFalse(masked.contains("584291"))
        assertTrue(masked.contains("****91"))
    }

    // Scenarios 2, 3, 4, 5, plus SECURITY and ADMIN exact categories
    @Test
    fun `scenarios 02 to 05 - resolves exact Arabic labels for invitation referral admin reward subscription security and admin`() = runTest {
        configureQueues()
        val cases = listOf(
            Triple("inv-1", "INVITATION", "دعوة"),
            Triple("ref-1", "REFERRAL", "مكافأة إحالة"),
            Triple("adm-rwd-1", "ADMIN_REWARD", "مكافأة إدارية"),
            Triple("sub-1", "SUBSCRIPTION", "اشتراك"),
            Triple("sec-1", "SECURITY", "تنبيه أمني"),
            Triple("adm-1", "ADMIN", "رسالة إدارية")
        )

        cases.forEachIndexed { idx, (id, typeToken, expectedArabic) ->
            val phone = "77000000${idx + 1}"
            val verbatim = "رسالة اختبار رسمية رقم ${idx + 1} بنصها الأصلي دون تغيير."
            interceptor.rewardPendingJson = """
                [{
                  "id": "$id",
                  "request_id": "req-$id",
                  "phone": "$phone",
                  "recipient_name": "مستخدم $idx",
                  "message_type": "$typeToken",
                  "message_body": "$verbatim",
                  "source_app": "smart_worker_account",
                  "is_authorized": true,
                  "status": "PENDING",
                  "retry_count": 0,
                  "max_retries": 2
                }]
            """.trimIndent()

            engine.runCycle()
            val entity = db.otpMessageDao().getByRemoteId("reward:$id")!!
            val card = resolveUnifiedMessageCardData(entity)

            assertEquals(typeToken, entity.messageType)
            assertEquals(typeToken, card.categoryCode)
            assertEquals(expectedArabic, card.categoryLabel)
            assertEquals(verbatim, card.fullMessageBody)
        }
    }

    // Scenario 5b: Keyword inference for "تفعيل اشتراك" when raw message_type is omitted
    @Test
    fun `scenario 05b - subscription activation inferred accurately from Arabic text`() = runTest {
        configureQueues()
        val body = "تم تفعيل اشتراكك السنوي في تطبيق حساب العامل الذكي بنجاح."
        interceptor.rewardPendingJson = """
            [{
              "id": "sub-kw-1",
              "request_id": "req-sub-kw-1",
              "phone": "775551234",
              "recipient_name": "محمد سالم",
              "message_body": "$body",
              "source_app": "SMART_WORKER_ACCOUNT",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 2
            }]
        """.trimIndent()

        engine.runCycle()
        val entity = db.otpMessageDao().getByRemoteId("reward:sub-kw-1")!!
        val card = resolveUnifiedMessageCardData(entity)
        assertEquals(SmsMessageType.SUBSCRIPTION.name, entity.messageType)
        assertEquals("SUBSCRIPTION", card.categoryCode)
        assertEquals("اشتراك", card.categoryLabel)
        assertEquals(body, card.fullMessageBody)
    }

    // Scenario 6: Long multi-paragraph Arabic message preserved verbatim with zero truncation
    @Test
    fun `scenario 06 - long Arabic message preserved verbatim without truncation or rephrasing`() = runTest {
        configureQueues()
        val longBody = buildString {
            append("مرحبًا أحمد صالح،\n\n")
            append("يسعدنا إبلاغك بتفعيل مكافأة إحالة جديدة في حسابك بعد التحقق من انضمام 5 عملاء عبر رابطك الشخصي.\n")
            append("تفاصيل العملية:\n")
            append("- قيمة المكافأة: 2,500 ريال يمني\n")
            append("- الرمز المرجعي: REF-2026-9981\n")
            append("- صلاحية الاستخدام: 90 يومًا من تاريخ اليوم\n\n")
            append("ملاحظة مهمة: ")
            append("هذا النص الطويل يُستخدم للتحقق من عدم قص أي حرف أو إعادة صياغة أي عبارة أثناء الاستقبال والحفظ والعرض داخل بطاقة الرسالة الكاملة في بوابة الرسائل الذكية حتى لو تجاوز الطول 500 حرف بالكامل. ")
            append("شكرًا لاستخدامك تطبيق حساب العامل الذكي!")
        }
        assertTrue(longBody.length > 450)

        val escapedJsonBody = longBody.replace("\n", "\\n")
        interceptor.rewardPendingJson = """
            [{
              "id": "long-1",
              "request_id": "req-long-1",
              "phone": "773334455",
              "recipient_name": "أحمد صالح",
              "message_type": "REFERRAL",
              "message_body": "$escapedJsonBody",
              "source_app": "smart_worker_account",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 2
            }]
        """.trimIndent()

        engine.runCycle()
        val entity = db.otpMessageDao().getByRemoteId("reward:long-1")!!
        val card = resolveUnifiedMessageCardData(entity)

        assertEquals(longBody, entity.messageBody)
        assertEquals(longBody, card.fullMessageBody)
    }

    // Scenario 7: Invalid phone number preserves full text and clear error
    @Test
    fun `scenario 07 - invalid phone is rejected cleanly while preserving full verbatim message text`() = runTest {
        configureQueues()
        val text = "مكافأة إدارية خاصة بمناسبة التميز الشهري."
        interceptor.rewardPendingJson = """
            [{
              "id": "bad-phone-1",
              "request_id": "req-bad-phone-1",
              "phone": "123",
              "recipient_name": "خالد حسن",
              "message_type": "ADMIN_REWARD",
              "message_body": "$text",
              "source_app": "smart_worker_account",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 2
            }]
        """.trimIndent()

        engine.runCycle()
        val entity = db.otpMessageDao().getByRemoteId("reward:bad-phone-1")!!
        val card = resolveUnifiedMessageCardData(entity)

        assertEquals(OtpStatus.FAILED, entity.status)
        assertEquals(text, card.fullMessageBody)
        assertEquals("ADMIN_REWARD", card.categoryCode)
        assertEquals("مكافأة إدارية", card.categoryLabel)
        assertEquals("رقم هاتف غير صالح", card.failureCategory)
        assertEquals("FAILED", card.statusPresentation.statusCode)
        assertEquals("فشل الإرسال", card.statusPresentation.labelArabic)
    }

    // Scenario 8: Email address instead of phone number must never be sent
    @Test
    fun `scenario 08 - email address as phone is blocked and preserves full message text`() = runTest {
        configureQueues()
        val text = "دعوة للانضمام إلى منصة حساب العامل الذكي."
        interceptor.rewardPendingJson = """
            [{
              "id": "email-1",
              "request_id": "req-email-1",
              "phone": "worker@example.com",
              "recipient_name": "سمير عبدالله",
              "message_type": "INVITATION",
              "message_body": "$text",
              "source_app": "smart_worker_account",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 2
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(0, summary.dispatchedCount)

        val entity = db.otpMessageDao().getByRemoteId("reward:email-1")!!
        val card = resolveUnifiedMessageCardData(entity)

        assertEquals(OtpStatus.FAILED, entity.status)
        assertFalse(entity.smsDispatched)
        assertEquals(text, card.fullMessageBody)
        assertEquals("رقم هاتف غير صالح", card.failureCategory)
        assertNotNull(card.failureReason)
    }

    // Scenario 9: SIM no credit / carrier failure stops auto-retry on reward and reports clearly
    @Test
    fun `scenario 09 - sim carrier failure or no credit stops reward retries and surfaces clear category`() = runTest {
        configureQueues()
        val text = "تم إضافة مكافأة إحالة إلى محفظتك."
        interceptor.rewardPendingJson = """
            [{
              "id": "nocredit-1",
              "request_id": "req-nocredit-1",
              "phone": "774445566",
              "recipient_name": "طارق ناصر",
              "message_type": "REFERRAL",
              "message_body": "$text",
              "source_app": "smart_worker_account",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 3
            }]
        """.trimIndent()

        engine.runCycle()
        val queued = db.otpMessageDao().getByRemoteId("reward:nocredit-1")!!
        engine.handleSentBroadcast(
            messageId = queued.id,
            resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
            errorCode = 50,
            isLastPart = true
        )

        val failed = db.otpMessageDao().getByRemoteId("reward:nocredit-1")!!
        val card = resolveUnifiedMessageCardData(failed)

        assertEquals(OtpStatus.FAILED, failed.status)
        assertEquals(text, card.fullMessageBody)
        assertTrue(card.failureCategory?.contains("رصيد") == true || card.failureCategory?.contains("شركة الاتصالات") == true)
        assertNotNull(card.failureReason)
    }

    // Scenario 10: Supabase fetch & status sync failures are surfaced, never swallowed
    @Test
    fun `scenario 10 - supabase fetch and status sync failures are surfaced and not swallowed`() = runTest {
        configureQueues()
        interceptor.failRewardFetchWithIo = true
        val fetchSummary = engine.runCycle()
        val surfacedMessage = fetchSummary.error ?: fetchSummary.warning
        assertNotNull(surfacedMessage)
        assertTrue(surfacedMessage!!.contains("Supabase") || surfacedMessage.contains("المكافآت") || surfacedMessage.contains("الاتصال"))

        interceptor.failRewardFetchWithIo = false
        interceptor.rewardPendingJson = """
            [{
              "id": "sync-fail-1",
              "request_id": "req-sync-fail-1",
              "phone": "776667788",
              "recipient_name": "علي مهدي",
              "message_type": "SECURITY",
              "message_body": "تنبيه أمني: تم تسجيل الدخول من جهاز جديد.",
              "source_app": "smart_worker_account",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 2
            }]
        """.trimIndent()
        engine.runCycle()
        val entity = db.otpMessageDao().getByRemoteId("reward:sync-fail-1")!!

        interceptor.failRewardReportWith500 = true
        engine.handleSentBroadcast(entity.id, Activity.RESULT_OK, -1, true)
        val afterSyncFailure = db.otpMessageDao().getByRemoteId("reward:sync-fail-1")!!
        assertFalse(afterSyncFailure.syncedToSupabase)
    }

    // Scenario 11: Duplicate requests (already SENT or already FAILED non-retryable) never re-claimed/re-sent
    @Test
    fun `scenario 11 - duplicate failed non-retryable and sent rewards are never reclaimed or resent`() = runTest {
        configureQueues()
        interceptor.rewardPendingJson = """
            [{
              "id": "dup-1",
              "request_id": "req-dup-1",
              "phone": "777778899",
              "recipient_name": "ياسر فؤاد",
              "message_type": "ADMIN",
              "message_body": "رسالة إدارية هامة للمتابعة.",
              "source_app": "smart_worker_account",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 2
            }]
        """.trimIndent()
        engine.runCycle()
        assertEquals(1, interceptor.rewardClaimCount)

        val first = db.otpMessageDao().getByRemoteId("reward:dup-1")!!
        engine.handleSentBroadcast(first.id, SmsManager.RESULT_ERROR_GENERIC_FAILURE, 28, true)
        assertEquals(OtpStatus.FAILED, db.otpMessageDao().getByRemoteId("reward:dup-1")!!.status)

        // Same request arrives again after app restart/update as RETRY
        interceptor.rewardPendingJson = """
            [{
              "id": "dup-1",
              "request_id": "req-dup-1",
              "phone": "777778899",
              "recipient_name": "ياسر فؤاد",
              "message_type": "ADMIN",
              "message_body": "رسالة إدارية هامة للمتابعة.",
              "source_app": "smart_worker_account",
              "is_authorized": true,
              "status": "RETRY",
              "retry_count": 1,
              "max_retries": 2
            }]
        """.trimIndent()
        val retrySummary = engine.runCycle()
        assertEquals(0, retrySummary.dispatchedCount)
        assertEquals(1, interceptor.rewardClaimCount)
    }

    // Scenario 12: All 10 card fields present on UnifiedMessageCardData even when FAILED
    @Test
    fun `scenario 12 - message card exposes all 10 required fields even on failed message`() {
        val fullText = "تنبيه أمني: رُصدت محاولة تسجيل دخول غير مصرح بها إلى حسابك اليوم."
        val entity = OtpMessageEntity(
            id = "local-card-12",
            remoteId = "reward:card-12",
            phoneRaw = "+967771112233",
            phoneNormalized = "+967771112233",
            otpCode = "",
            messageBody = fullText,
            status = OtpStatus.FAILED,
            retryCount = 1,
            maxRetries = 2,
            lastError = "فشل الإرسال من شركة الاتصالات — قد يكون الرصيد غير كافٍ (GENERIC_FAILURE)",
            createdAt = 1_730_000_000_000L,
            attemptStartedAt = 1_730_000_005_000L,
            messageType = SmsMessageType.SECURITY.name,
            recipientName = "عمر الحمادي",
            sourceQueue = SmsSourceQueue.REWARD_SMS_REQUESTS.name,
            externalMessageId = "gw-rwd-card-12"
        )

        val card = resolveUnifiedMessageCardData(entity)

        // 1. اسم المستلم
        assertEquals("عمر الحمادي", card.recipientName)
        // 2. رقم الهاتف
        assertEquals("+967771112233", card.phoneDisplay)
        // 3. نوع الرسالة
        assertEquals("SECURITY", card.categoryCode)
        assertEquals("تنبيه أمني", card.categoryLabel)
        // 4. نص الرسالة كاملًا
        assertEquals(fullText, card.fullMessageBody)
        // 5. وقت إنشاء الطلب
        assertTrue(card.createdAtFormatted.isNotBlank())
        // 6. وقت محاولة الإرسال
        assertTrue(card.attemptAtFormatted.isNotBlank() && card.attemptAtFormatted != "لم تبدأ بعد")
        // 7. حالة الإرسال
        assertEquals("FAILED", card.statusPresentation.statusCode)
        assertEquals("فشل الإرسال", card.statusPresentation.labelArabic)
        // 8. سبب الفشل إن وجد
        assertEquals(entity.lastError, card.failureReason)
        assertNotNull(card.failureCategory)
        // 9. عدد المحاولات
        assertEquals("1/2", card.attemptsLabel)
        // 10. معرّف التتبع الداخلي
        assertEquals("gw-rwd-card-12", card.internalTrackingId)
    }

    // Scenario 13: Exact real statuses and Supabase sync lifecycle
    @Test
    fun `scenario 13 - real send status codes and Arabic labels map accurately across lifecycle`() = runTest {
        assertEquals("PENDING", resolveSmsStatusPresentation(OtpStatus.PENDING, null, null).statusCode)
        assertEquals("بانتظار الإرسال", resolveSmsStatusPresentation(OtpStatus.PENDING, null, null).labelArabic)

        assertEquals("PROCESSING", resolveSmsStatusPresentation(OtpStatus.SENDING, null, null).statusCode)
        assertEquals("جارٍ الإرسال", resolveSmsStatusPresentation(OtpStatus.SENDING, null, null).labelArabic)

        val retryUi = resolveSmsStatusPresentation(OtpStatus.RETRY_WAIT, null, "NO_SERVICE")
        assertEquals("RETRY", retryUi.statusCode)
        assertEquals("بانتظار محاولة أخرى مسموح بها", retryUi.labelArabic)
        assertEquals(SmsStatusTone.WAITING, retryUi.tone)

        val sentUi = resolveSmsStatusPresentation(OtpStatus.SENT, null, null)
        assertEquals("SENT", sentUi.statusCode)
        assertEquals("تم الإرسال بنجاح من الهاتف إلى شركة الاتصالات", sentUi.labelArabic)
        assertEquals(SmsStatusTone.SUCCESS, sentUi.tone)

        val deliveredUi = resolveSmsStatusPresentation(OtpStatus.SENT, 1_730_000_010_000L, null)
        assertEquals("SENT", deliveredUi.statusCode)
        assertEquals("تم التسليم إلى هاتف المستلم", deliveredUi.labelArabic)

        val failedUi = resolveSmsStatusPresentation(OtpStatus.FAILED, null, "GENERIC_FAILURE")
        assertEquals("FAILED", failedUi.statusCode)
        assertEquals("فشل الإرسال", failedUi.labelArabic)
        assertEquals(SmsStatusTone.ERROR, failedUi.tone)
        assertEquals("REWARD", SmsMessageCategoryResolver.resolvePresentation("REWARD").code)
    }
}
