package com.example

import android.app.Activity
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AndroidKeystoreSecretStorage
import com.example.data.local.AppDatabase
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.local.SmsMessageType
import com.example.data.local.SmsSourceQueue
import com.example.data.remote.MessageTemplatesClient
import com.example.data.remote.SupabaseClient
import com.example.service.OtpGatewayService
import com.example.sms.ImmediateDispatchResult
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.sms.SmsDispatcher
import com.example.util.PhoneNumberNormalizer
import kotlinx.coroutines.flow.first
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AuditFixesG0ToG6Test {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences
    private val fakeClock = AtomicLong(1_760_000_000_000L)

    private class MemorySecretStorage(
        private var apiKey: String = "sb_publishable_test",
        private var gwToken: String = "gw_token_1234567890"
    ) : SecretStorage {
        override fun saveSupabaseApiKey(apiKey: String) { this.apiKey = apiKey }
        override fun getSupabaseApiKey(): String = apiKey
        override fun hasApiKey(): Boolean = apiKey.isNotBlank()
        override fun clearApiKey() { apiKey = "" }
        override fun saveGatewayFunctionToken(token: String) { this.gwToken = token }
        override fun getGatewayFunctionToken(): String = gwToken
        override fun hasGatewayFunctionToken(): Boolean = gwToken.isNotBlank()
        override fun clearGatewayFunctionToken() { gwToken = "" }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = GatewayPreferences(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun g0_simNotReady_keepsRowPendingAndRevertsRemoteClaimInsteadOfFailing() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://worker-app.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 5,
            maxRetries = 1,
            smsTemplate = "",
            autoStartOnBoot = false
        )

        val reportedBodies = mutableListOf<String>()
        val okHttp = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val bodyStr = Buffer().also { req.body?.writeTo(it) }.readUtf8()
            val responseJson = when {
                bodyStr.contains("fetch_pending_otp") ->
                    """{"requests":[{"id":"req-sim-1","phone":"771234567","otp_code":"482910","message":"🔐 حساب العامل الذكي: رمز التفعيل 482910 — لا تشاركه مع أحد.","status":"pending","is_authorized":true,"source_app":"smart_worker_account","template_key":"OTP_ACTIVATION","template_version":4}]}"""
                bodyStr.contains("claim_otp") ->
                    """{"claimed":true,"status":"processing"}"""
                bodyStr.contains("report_otp_status") -> {
                    reportedBodies.add(bodyStr)
                    """{"updated":true}"""
                }
                else -> "{}"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType()))
                .build()
        }).build()

        val simNotReadyDispatcher = object : SmsDispatcher {
            override fun hasSendSmsPermission(): Boolean = true
            override fun resolveReadySubscriptionId(requestedSubId: Int): Int? = null
            override fun sendSms(
                localMessageId: String,
                destinationE164: String,
                body: String,
                subscriptionId: Int,
                attemptId: String
            ): ImmediateDispatchResult = ImmediateDispatchResult.SimNotReady(
                "لا توجد شريحة SIM نشطة وجاهزة للإرسال حالياً"
            )
        }

        val engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = MemorySecretStorage(),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = simNotReadyDispatcher,
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val summary = engine.runCycle()
        assertEquals(1, summary.fetchedCount)
        assertEquals(0, summary.dispatchedCount)

        val row = db.otpMessageDao().getByRemoteId("req-sim-1")
        assertNotNull(row)
        assertEquals("Row must stay PENDING when SIM is not ready", OtpStatus.PENDING, row!!.status)
        assertFalse("smsDispatched must remain false when SIM is not ready", row.smsDispatched)
        assertEquals("OTP_ACTIVATION", row.templateKey)
        assertEquals(4, row.templateVersion)
        assertTrue(
            "Engine must revert claimed remote row back to pending",
            reportedBodies.any { it.contains("\"remoteStatus\":\"pending\"") }
        )
    }

    @Test
    fun g0_deliveredBroadcastAfterUncertainFailure_upgradesRowToSentAndSyncsSupabase() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://worker-app.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 5,
            maxRetries = 1,
            smsTemplate = "",
            autoStartOnBoot = false
        )

        val reportedBodies = mutableListOf<String>()
        val okHttp = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val bodyStr = Buffer().also { req.body?.writeTo(it) }.readUtf8()
            if (bodyStr.contains("report_otp_status")) {
                reportedBodies.add(bodyStr)
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"updated":true}""".toResponseBody("application/json".toMediaType()))
                .build()
        }).build()

        val attemptId = "attempt-g0-xyz"
        val entity = OtpMessageEntity(
            id = "remote-101",
            remoteId = "101",
            sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
            phoneRaw = "771234567",
            phoneNormalized = "+967771234567",
            otpCode = "998877",
            messageBody = "🔐 حساب العامل الذكي: رمز التفعيل 998877 — لا تشاركه مع أحد.",
            status = OtpStatus.FAILED,
            lastError = "GENERIC_FAILURE — نتيجة غير مؤكدة",
            isUncertainOutcome = true,
            smsDispatched = true,
            syncedToSupabase = true,
            attemptId = attemptId,
            templateKey = "OTP_ACTIVATION",
            templateVersion = 4,
            messageType = SmsMessageType.OTP.name
        )
        db.otpMessageDao().insertIfAbsent(entity)

        val engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = MemorySecretStorage(),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = object : SmsDispatcher {
                override fun hasSendSmsPermission(): Boolean = true
                override fun sendSms(
                    localMessageId: String,
                    destinationE164: String,
                    body: String,
                    subscriptionId: Int,
                    attemptId: String
                ): ImmediateDispatchResult = ImmediateDispatchResult.DispatchedToModem
            },
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        engine.handleDeliveredBroadcast(
            messageId = "remote-101",
            resultCode = Activity.RESULT_OK,
            attemptId = attemptId,
            requireMatchingAttemptId = true
        )

        val updated = db.otpMessageDao().getById("remote-101")!!
        assertEquals(OtpStatus.SENT, updated.status)
        assertNotNull("sentAt must be populated", updated.sentAt)
        assertNotNull("deliveredAt must be populated", updated.deliveredAt)
        assertFalse("isUncertainOutcome must be cleared", updated.isUncertainOutcome)
        assertNull("lastError must be cleared", updated.lastError)
        assertTrue("Row must sync back to Supabase as sent", updated.syncedToSupabase)
        assertTrue(
            "report_otp_status must send 'sent' with template_key, template_version, and attempt_id",
            reportedBodies.any {
                it.contains("\"remoteStatus\":\"sent\"") &&
                    it.contains("\"attemptId\":\"$attemptId\"") &&
                    it.contains("\"templateKey\":\"OTP_ACTIVATION\"") &&
                    it.contains("\"templateVersion\":4")
            }
        )
    }

    @Test
    fun g3_errorMessagesHideRawServerCodesAcrossAllClients() {
        val supa = SupabaseClient()
        val pgrst202 = supa.mapHttpError(404, """{"code":"PGRST202","message":"Could not find the function"}""", "otp_gateway_health")
        assertFalse(pgrst202.contains("PGRST202"))
        val p42501 = supa.mapHttpError(403, """{"code":"42501","message":"permission denied"}""", "otp_requests")
        assertFalse(p42501.contains("42501"))
        val p42703 = supa.mapHttpError(400, """{"code":"42703","message":"column x does not exist"}""", "otp_requests")
        assertFalse(p42703.contains("42703"))
        val edgeErr = supa.mapEdgeFunctionError(403, """{"code":"42501","message":"permission denied"}""", "otp-sms-gateway")
        assertFalse(edgeErr.contains("42501"))
    }

    @Test
    fun g4_gatewayHealthParsesRpcCountsAndUses60SecondInterval() = runTest {
        assertEquals(60_000L, OtpGatewayService.HEALTH_POLL_INTERVAL_MS)
        val okHttp = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            assertTrue(req.url.encodedPath.endsWith("/rest/v1/rpc/otp_gateway_health"))
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"pending":5,"processing":2,"stuck_processing":1}""".toResponseBody("application/json".toMediaType()))
                .build()
        }).build()

        val client = SupabaseClient(okHttp)
        val health = client.fetchGatewayHealth(
            config = GatewayConfig(supabaseUrl = "https://worker-app.supabase.co"),
            apiKey = "sb_publishable_test",
            checkedAtMillis = 123456L
        )
        assertTrue(health.isAvailable)
        assertEquals(5, health.pendingCount)
        assertEquals(2, health.processingCount)
        assertEquals(1, health.stuckProcessingCount)
        assertEquals(123456L, health.checkedAtMillis)
    }

    @Test
    fun g5_corruptedEncryptedPrefsAreClearedOnDecryptFailure() {
        val prefs = context.getSharedPreferences("otp_gateway_secure_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("supabase_api_key_enc", "not-valid-ciphertext")
            .putString("supabase_api_key_iv", "not-valid-iv")
            .commit()

        val storage = AndroidKeystoreSecretStorage(context)
        val value = storage.getSupabaseApiKey()
        assertEquals("", value)
        assertFalse("Corrupted ciphertext must be cleared", prefs.contains("supabase_api_key_enc"))
        assertFalse("Corrupted IV must be cleared", prefs.contains("supabase_api_key_iv"))
        assertFalse(storage.hasApiKey())
    }

    @Test
    fun g6_allApprovedV4OtpTemplatesFitSingleUcs2Segment() {
        val code = "482910"
        val v4Templates = listOf(
            "🔐 حساب العامل الذكي: رمز التفعيل $code — لا تشاركه مع أحد.",
            "📲 حساب العامل الذكي: رمز التوثيق $code — لا تشاركه مع أحد.",
            "🔑 حساب العامل الذكي: استعادة كلمة المرور $code — لمرة واحدة."
        )
        for (msg in v4Templates) {
            val formatted = PhoneNumberNormalizer.normalizeMessageFormatting(msg)
            assertEquals("Formatter must not append any signature or newline", msg, formatted)
            assertTrue(
                "Expected single UCS-2 segment (<=70 UTF-16 code units), got ${formatted.length} for: $formatted",
                formatted.length <= 70
            )
        }
    }

    @Test
    fun g2_messageTemplatesClientParsesTemplateVersion() {
        val client = MessageTemplatesClient()
        val parsed = client.parseRow(
            mapOf(
                "template_key" to "OTP_ACTIVATION",
                "title_ar" to "تفعيل الحساب",
                "category" to "otp",
                "body_template" to "🔐 حساب العامل الذكي: رمز التفعيل {OTP_CODE} — لا تشاركه مع أحد.",
                "required_vars" to listOf("OTP_CODE"),
                "optional_vars" to listOf("EXPIRY_MINUTES"),
                "channel" to "SMS",
                "is_active" to true,
                "template_version" to 4
            )
        )
        assertNotNull(parsed)
        assertEquals("OTP_ACTIVATION", parsed!!.templateKey)
        assertEquals(4, parsed.templateVersion)
    }
}
