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
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.util.DeviceReadinessState
import com.example.util.PhoneNumberNormalizer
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
import org.robolectric.shadows.ShadowSmsManager
import java.util.concurrent.atomic.AtomicLong

private class RewardFakeSecretStorage(
    private var apiKey: String = "test-anon-key",
    private var fnToken: String = ""
) : SecretStorage {
    override fun saveSupabaseApiKey(apiKey: String) { this.apiKey = apiKey }
    override fun getSupabaseApiKey(): String = apiKey
    override fun hasApiKey(): Boolean = apiKey.isNotBlank()
    override fun clearApiKey() { apiKey = "" }

    override fun saveGatewayFunctionToken(token: String) { fnToken = token }
    override fun getGatewayFunctionToken(): String = fnToken
    override fun hasGatewayFunctionToken(): Boolean = fnToken.isNotBlank()
    override fun clearGatewayFunctionToken() { fnToken = "" }
}

private data class RecordedHttpCall(
    val method: String,
    val url: String,
    val gatewayTokenHeader: String?,
    val body: String
)

private class RewardMockSupabaseInterceptor : Interceptor {
    var pendingRowsJson = "[]"
    var useEdgeFunctionMode = false
    var edgeRequestsJson = "[]"
    val calls = mutableListOf<RecordedHttpCall>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        val method = req.method
        val buf = Buffer()
        req.body?.writeTo(buf)
        val reqBody = buf.readUtf8()
        val tokenHeader = req.header("x-gateway-token")
        calls.add(RecordedHttpCall(method, url, tokenHeader, reqBody))

        val (code, body) = when {
            useEdgeFunctionMode && url.contains("/functions/v1/otp-sms-gateway") -> {
                404 to """{"code":"NOT_FOUND","message":"Function not found"}"""
            }
            useEdgeFunctionMode && url.contains("/functions/v1/get-subscribers") -> {
                when {
                    reqBody.contains("\"action\":\"fetch_pending_requests\"") -> {
                        val out = """{"requests":$edgeRequestsJson}"""
                        200 to out
                    }
                    reqBody.contains("\"action\":\"claim_request\"") -> {
                        edgeRequestsJson = "[]"
                        200 to """{"claimed":true}"""
                    }
                    reqBody.contains("\"action\":\"report_status\"") -> {
                        200 to """{"updated":true}"""
                    }
                    else -> 200 to "{}"
                }
            }
            method == "GET" && url.contains("status=eq.pending") -> {
                200 to pendingRowsJson
            }
            method == "PATCH" && url.contains("status=eq.pending") -> {
                pendingRowsJson = "[]"
                200 to """[{"id":"reward-1","status":"processing"}]"""
            }
            method == "PATCH" -> {
                200 to """[{"id":"reward-1"}]"""
            }
            else -> 200 to "[]"
        }

        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RewardGatewayRobolectricTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences
    private lateinit var interceptor: RewardMockSupabaseInterceptor
    private lateinit var secretStorage: RewardFakeSecretStorage
    private lateinit var engine: OtpGatewayEngine
    private var readinessState = DeviceReadinessState()
    private val fakeClock = AtomicLong(1_700_000_000_000L)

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

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = GatewayPreferences(context)
        interceptor = RewardMockSupabaseInterceptor()
        secretStorage = RewardFakeSecretStorage(apiKey = "valid-anon-key", fnToken = "")
        readinessState = DeviceReadinessState()

        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = secretStorage,
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            readinessProvider = { readinessState },
            clock = { fakeClock.get() },
            batchPaceDelayMs = 0L
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun configureSupabase() {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 10,
            maxRetries = 3,
            smsTemplate = "رمز التحقق لحساب العامل الذكي: {code}",
            autoStartOnBoot = true
        )
    }

    @Test
    fun `reward request with blank otp_code formats all required details and dispatches via SmsManager`() = runTest {
        configureSupabase()
        interceptor.pendingRowsJson = """
            [{
              "id": "reward-100",
              "phone": "771234567",
              "otp_code": "",
              "status": "pending",
              "request_type": "reward",
              "recipient_name": "أحمد محمد",
              "reward_type": "رصيد مجاني",
              "reward_value": "500 ريال",
              "reward_reason": "تجديد الاشتراك مبكراً",
              "reward_details": "صالح لمدة 30 يوماً داخل التطبيق",
              "source_app": "smart_worker",
              "is_authorized": true,
              "message": "حساب العامل الذكي\nمرحباً أحمد محمد، تم منحك رصيد مجاني بقيمة 500 ريال\nالسبب: تجديد الاشتراك مبكراً\nصالح لمدة 30 يوماً داخل التطبيق"
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        val saved = db.otpMessageDao().getByRemoteId("reward-100")
        assertEquals(1, summary.fetchedCount)
        assertEquals("dispatch failed: ${saved?.lastError}", 1, summary.dispatchedCount)

        assertNotNull(saved)
        assertEquals(SmsMessageType.REWARD.name, saved!!.messageType)
        assertEquals("أحمد محمد", saved.recipientName)
        assertEquals("-", saved.otpCode)
        assertEquals("+967771234567", saved.phoneNormalized)
        assertEquals(OtpStatus.SENDING, saved.status)

        val body = saved.messageBody
        assertTrue("Missing app name in: $body", body.contains("حساب العامل الذكي"))
        assertTrue("Missing recipient name in: $body", body.contains("أحمد محمد"))
        assertTrue("Missing reward type in: $body", body.contains("رصيد مجاني"))
        assertTrue("Missing reward value in: $body", body.contains("500 ريال"))
        assertTrue("Missing reward reason in: $body", body.contains("تجديد الاشتراك مبكراً"))
        assertTrue("Missing reward details in: $body", body.contains("صالح لمدة 30 يوماً"))

        val smsManager = context.getSystemService(SmsManager::class.java)
            ?: @Suppress("DEPRECATION") SmsManager.getDefault()
        val shadowSms: ShadowSmsManager = Shadows.shadowOf(smsManager)
        val singleParams = shadowSms.lastSentTextMessageParams
        val multiParams = shadowSms.lastSentMultipartTextMessageParams
        val destination = singleParams?.destinationAddress ?: multiParams?.destinationAddress
        val dispatchedText = singleParams?.text ?: multiParams?.parts?.joinToString("")
        assertEquals("+967771234567", destination)
        assertEquals(body, dispatchedText)
    }

    @Test
    fun `unauthorized request and untrusted source_app are rejected without calling SmsManager`() = runTest {
        configureSupabase()
        interceptor.pendingRowsJson = """
            [
              {
                "id": "reward-unauth-flag",
                "phone": "771234567",
                "otp_code": "",
                "status": "pending",
                "request_type": "reward",
                "recipient_name": "سالم",
                "reward_type": "نقاط",
                "reward_value": "100",
                "source_app": "smart_worker",
                "is_authorized": false
              },
              {
                "id": "reward-evil-source",
                "phone": "771234568",
                "otp_code": "",
                "status": "pending",
                "request_type": "reward",
                "recipient_name": "خالد",
                "reward_type": "نقاط",
                "reward_value": "9999",
                "source_app": "unknown_evil_app",
                "is_authorized": true
              }
            ]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(2, summary.fetchedCount)
        assertEquals(0, summary.dispatchedCount)

        val unauth1 = db.otpMessageDao().getByRemoteId("reward-unauth-flag")!!
        val unauth2 = db.otpMessageDao().getByRemoteId("reward-evil-source")!!
        assertEquals(OtpStatus.FAILED, unauth1.status)
        assertEquals(OtpStatus.FAILED, unauth2.status)
        assertTrue(unauth1.lastError.orEmpty().contains("غير مصرح"))
        assertTrue(unauth2.lastError.orEmpty().contains("unknown_evil_app"))
        assertTrue(unauth1.syncedToSupabase)
        assertTrue(unauth2.syncedToSupabase)
        assertTrue(interceptor.calls.any { it.method == "PATCH" && it.body.contains("\"failed\"") })
    }

    @Test
    fun `prevents duplicate sends and blocks retrying SENT or SENDING while allowing FAILED retry with same remoteId`() = runTest {
        configureSupabase()
        interceptor.pendingRowsJson = """
            [{
              "id": "reward-dup-1",
              "phone": "771234567",
              "status": "pending",
              "request_type": "reward",
              "recipient_name": "ياسر",
              "reward_type": "خصم",
              "reward_value": "20%",
              "reward_reason": "إحالة صديق",
              "message": "مبروك ياسر، تم منحك خصم 20% لإحالة صديق.",
              "source_app": "smart_worker"
            }]
        """.trimIndent()

        engine.runCycle()

        // Duplicate row returned again from Supabase must be ignored
        interceptor.pendingRowsJson = """
            [{
              "id": "reward-dup-1",
              "phone": "771234567",
              "status": "pending",
              "request_type": "reward",
              "recipient_name": "ياسر",
              "reward_type": "خصم",
              "reward_value": "20%",
              "message": "مبروك ياسر، تم منحك خصم 20% لإحالة صديق.",
              "source_app": "smart_worker"
            }]
        """.trimIndent()
        val secondCycle = engine.runCycle()
        assertEquals(0, secondCycle.fetchedCount)
        assertEquals(0, secondCycle.dispatchedCount)

        // While SENDING, retry must be refused
        assertFalse(engine.retryMessage("remote-reward-dup-1"))

        // Mark SENT -> retry must still be refused
        engine.handleSentBroadcast("remote-reward-dup-1", Activity.RESULT_OK, -1, true)
        assertEquals(OtpStatus.SENT, db.otpMessageDao().getByRemoteId("reward-dup-1")!!.status)
        assertFalse(engine.retryMessage("remote-reward-dup-1"))

        // Insert a FAILED reward message and verify retry preserves exact id & remoteId
        val failedId = "remote-reward-failed-9"
        db.otpMessageDao().insertIfAbsent(
            OtpMessageEntity(
                id = failedId,
                remoteId = "reward-failed-9",
                phoneRaw = "770001122",
                phoneNormalized = "+967770001122",
                otpCode = "-",
                messageBody = PhoneNumberNormalizer.buildRewardMessageBody(
                    recipientName = "علي",
                    rewardType = "نقاط",
                    rewardValue = "50",
                    rewardReason = "اختبار",
                    rewardDetails = "تفاصيل",
                    customMessage = "مبروك علي، تم منحك 50 نقطة."
                ),
                status = OtpStatus.FAILED,
                maxRetries = 3,
                lastError = "خطأ شبكة",
                syncedToSupabase = true,
                createdAt = fakeClock.get(),
                updatedAt = fakeClock.get(),
                messageType = SmsMessageType.REWARD.name,
                recipientName = "علي"
            )
        )

        assertTrue(engine.retryMessage(failedId))
        val requeued = db.otpMessageDao().getById(failedId)!!
        assertEquals("reward-failed-9", requeued.remoteId)
        assertEquals(OtpStatus.PENDING, requeued.status)
        assertFalse(requeued.smsDispatched)

        val retryCycle = engine.runCycle()
        assertEquals(1, retryCycle.dispatchedCount)
        assertEquals(OtpStatus.SENDING, db.otpMessageDao().getById(failedId)!!.status)
    }

    @Test
    fun `offline state skips http requests and airplane or no-sim pauses dispatch without burning retries`() = runTest {
        configureSupabase()
        // Seed one local pending message
        db.otpMessageDao().insertIfAbsent(
            OtpMessageEntity(
                id = "remote-local-offline",
                remoteId = "local-offline",
                phoneRaw = "771112233",
                phoneNormalized = "+967771112233",
                otpCode = "-",
                messageBody = "حساب العامل الذكي\nعزيزي محمد، مكافأة اختبار",
                status = OtpStatus.PENDING,
                maxRetries = 2,
                createdAt = fakeClock.get(),
                updatedAt = fakeClock.get(),
                messageType = SmsMessageType.REWARD.name
            )
        )

        // 1. Offline + Airplane mode ON
        readinessState = DeviceReadinessState(
            isOnline = false,
            isAirplaneModeOn = true,
            isSmsCapable = true,
            hasActiveSim = true,
            hasSendSmsPermission = true
        )
        val offlineCycle = engine.runCycle()
        assertEquals(0, interceptor.calls.size)
        assertEquals(0, offlineCycle.dispatchedCount)
        assertTrue(offlineCycle.error.orEmpty().contains("لا يوجد اتصال بالإنترنت"))

        val paused1 = db.otpMessageDao().getById("remote-local-offline")!!
        assertEquals(OtpStatus.PENDING, paused1.status)
        assertEquals(0, paused1.retryCount)
        assertTrue(paused1.lastError.orEmpty().contains("وضع الطيران"))

        // 2. Online + No SIM ready
        readinessState = DeviceReadinessState(
            isOnline = true,
            isAirplaneModeOn = false,
            isSmsCapable = true,
            hasActiveSim = false,
            hasSendSmsPermission = true
        )
        val noSimCycle = engine.runCycle()
        assertEquals(0, noSimCycle.dispatchedCount)
        val paused2 = db.otpMessageDao().getById("remote-local-offline")!!
        assertEquals(OtpStatus.PENDING, paused2.status)
        assertEquals(0, paused2.retryCount)
        assertTrue(paused2.lastError.orEmpty().contains("SIM"))
    }

    @Test
    fun `edge function queue routing sends x-gateway-token for fetch claim and report`() = runTest {
        configureSupabase()
        secretStorage.saveGatewayFunctionToken("super-secure-gateway-token-123456")
        interceptor.useEdgeFunctionMode = true
        interceptor.edgeRequestsJson = """
            [{
              "id": "edge-reward-1",
              "phone": "771234567",
              "otp_code": "",
              "status": "pending",
              "request_type": "reward",
              "recipient_name": "مازن",
              "reward_type": "أيام مجانية",
              "reward_value": "7 أيام",
              "reward_reason": "إنجاز متميز",
              "reward_details": "تُضاف تلقائياً من حساب العامل الذكي",
              "message": "مبروك مازن، تم منحك 7 أيام مجانية لإنجاز متميز.",
              "source_app": "smart_worker"
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals("error=${summary.error}, calls=${interceptor.calls}", 1, summary.fetchedCount)
        assertEquals(1, summary.dispatchedCount)

        engine.handleSentBroadcast("remote-edge-reward-1", Activity.RESULT_OK, -1, true)

        val fnCalls = interceptor.calls.filter { it.url.contains("/functions/v1/get-subscribers") }
        assertTrue("Expected edge function calls, got ${interceptor.calls}", fnCalls.size >= 3)
        assertTrue(fnCalls.all { it.gatewayTokenHeader == "super-secure-gateway-token-123456" })
        assertTrue(fnCalls.any { it.body.contains("\"action\":\"fetch_pending_requests\"") })
        assertTrue(fnCalls.any { it.body.contains("\"action\":\"claim_request\"") })
        assertTrue(fnCalls.any { it.body.contains("\"action\":\"report_status\"") && it.body.contains("\"sent\"") })
    }

    @Test
    fun `maskPhoneNumber hides middle digits while keeping prefix and suffix`() {
        assertEquals("+96777****567", PhoneNumberNormalizer.maskPhoneNumber("+967771234567"))
        assertEquals("771***567", PhoneNumberNormalizer.maskPhoneNumber("771234567"))
        assertEquals("*****", PhoneNumberNormalizer.maskPhoneNumber("1234"))
    }
}
