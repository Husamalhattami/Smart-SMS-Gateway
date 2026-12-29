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
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.local.SmsSourceQueue
import com.example.data.remote.RewardSmsGatewayClient
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

private class PassthroughSecretStorage : SecretStorage {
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

private class PassthroughMockInterceptor : Interceptor {
    var otpPendingJson = "[]"
    var rewardPendingJson = "[]"

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        val method = req.method
        val reqBody = okio.Buffer().also { req.body?.writeTo(it) }.readUtf8()

        val (code, body) = when {
            url.contains("/functions/v1/reward-sms-gateway") -> when {
                reqBody.contains("\"action\":\"fetch_pending_rewards\"") ->
                    200 to """{"requests":$rewardPendingJson}"""
                reqBody.contains("\"action\":\"claim_reward_request\"") -> {
                    rewardPendingJson = "[]"
                    200 to """{"claimed":true}"""
                }
                reqBody.contains("\"action\":\"report_reward_status\"") ->
                    200 to """{"updated":true}"""
                else -> 400 to """{"code":"UNKNOWN_ACTION"}"""
            }
            url.contains("/rest/v1/otp_requests") && method == "GET" -> 200 to otpPendingJson
            url.contains("/rest/v1/otp_requests") && method == "PATCH" -> {
                if (url.contains("status=eq.pending")) {
                    otpPendingJson = "[]"
                    200 to """[{"id":"claimed","status":"processing"}]"""
                } else {
                    200 to """[{"id":"updated","status":"synced"}]"""
                }
            }
            else -> 200 to "[]"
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
@Config(sdk = [34])
class OtpCentralTemplatePassthroughTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences
    private lateinit var interceptor: PassthroughMockInterceptor
    private lateinit var engine: OtpGatewayEngine
    private val fakeClock = AtomicLong(1_735_000_000_000L)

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
        interceptor = PassthroughMockInterceptor()
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = PassthroughSecretStorage(),
            supabaseClient = SupabaseClient(okHttp),
            rewardGatewayClient = RewardSmsGatewayClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun configureGateway(rewardEnabled: Boolean = false) {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 10,
            maxRetries = 1,
            smsTemplate = "نص محلي قديم: {code}",
            autoStartOnBoot = true
        )
        prefs.updateRewardGatewaySettings(
            enabled = rewardEnabled,
            functionName = GatewayConfig.DEFAULT_REWARD_FUNCTION_NAME
        )
    }

    private fun lastSmsDispatchedText(): String {
        val smsManager = context.getSystemService(SmsManager::class.java)
            ?: @Suppress("DEPRECATION") SmsManager.getDefault()
        val shadow = Shadows.shadowOf(smsManager)
        val multipart = shadow.lastSentMultipartTextMessageParams
        if (multipart != null) {
            return multipart.parts.joinToString(separator = "")
        }
        val single = shadow.lastSentTextMessageParams
        assertNotNull("Expected an SMS to be dispatched", single)
        return single.text
    }

    @Test
    fun `forwards 3-line central template otp message verbatim without altering text`() = runTest {
        configureGateway()
        val exactCentralText =
            "حساب العامل الذكي\nرمز التحقق الخاص بك هو: 509504\nيرجى عدم مشاركة هذا الرمز مع أي شخص حفاظًا على أمان حسابك."

        interceptor.otpPendingJson = """
            [{
                "id": "otp-central-1",
                "phone": "771234567",
                "otp_code": "509504",
                "message": "حساب العامل الذكي\nرمز التحقق الخاص بك هو: 509504\nيرجى عدم مشاركة هذا الرمز مع أي شخص حفاظًا على أمان حسابك.",
                "source_app": "smart_worker_account",
                "is_authorized": true,
                "status": "pending"
            }]
        """.trimIndent()

        val cycle = engine.runCycle()
        assertEquals(1, cycle.fetchedCount)
        assertEquals(1, cycle.dispatchedCount)

        val stored = db.otpMessageDao().getByRemoteId("otp-central-1")
        assertNotNull(stored)
        assertEquals(exactCentralText, stored!!.messageBody)
        assertEquals(SmsSourceQueue.OTP_REQUESTS.name, stored.sourceQueue)
        assertEquals(exactCentralText, lastSmsDispatchedText())
    }

    @Test
    fun `reads message_body fallback column without prepending app name`() = runTest {
        configureGateway()
        val upstreamText = "كود الدخول المؤقت: 882190\nلا تشارك الرمز مع أي جهة."

        interceptor.otpPendingJson = """
            [{
                "id": "otp-body-col-1",
                "phone": "771234568",
                "otp_code": "882190",
                "message_body": "كود الدخول المؤقت: 882190\nلا تشارك الرمز مع أي جهة.",
                "source_app": "SMART_WORKER_ACCOUNT",
                "is_authorized": true,
                "status": "pending"
            }]
        """.trimIndent()

        val cycle = engine.runCycle()
        assertEquals(1, cycle.dispatchedCount)

        val stored = db.otpMessageDao().getByRemoteId("otp-body-col-1")
        assertNotNull(stored)
        assertEquals(upstreamText, stored!!.messageBody)
        assertEquals(upstreamText, lastSmsDispatchedText())
        assertTrue(!stored.messageBody.contains("حساب العامل الذكي"))
        assertTrue(!stored.messageBody.contains("نص محلي قديم"))
    }

    @Test
    fun `config messageColumn takes precedence over fallback columns`() {
        val client = SupabaseClient()
        val config = GatewayConfig(messageColumn = "message")
        val parsed = client.parseRemoteRequestRow(
            row = mapOf(
                "id" to "prec-1",
                "phone" to "771234567",
                "otp_code" to "112233",
                "message" to "النص المعتمد: 112233",
                "message_body" to "نص بديل آخر",
                "body" to "نص ثالث"
            ),
            config = config
        )
        assertNotNull(parsed)
        assertEquals("النص المعتمد: 112233", parsed!!.customMessage)
    }

    @Test
    fun `legacy reward row inside otp_requests preserves verbatim customMessage`() = runTest {
        configureGateway()
        val verbatimReward = "مكافأتك جاهزة بقيمة 50 نقطة بدون ترويسة إضافية"

        interceptor.otpPendingJson = """
            [{
                "id": "legacy-rew-1",
                "phone": "771234569",
                "request_type": "reward",
                "message": "$verbatimReward",
                "source_app": "smart_worker_account",
                "is_authorized": true,
                "status": "pending"
            }]
        """.trimIndent()

        val cycle = engine.runCycle()
        assertEquals(1, cycle.dispatchedCount)
        val stored = db.otpMessageDao().getByRemoteId("legacy-rew-1")
        assertNotNull(stored)
        assertEquals(verbatimReward, stored!!.messageBody)
        assertEquals(verbatimReward, lastSmsDispatchedText())
    }

    @Test
    fun `keeps OTP and reward queues strictly separated and preserves failed otp duplicate guard`() = runTest {
        configureGateway(rewardEnabled = true)
        val otpText = "رمزك السري: 445566"
        val rewardText = "تهانينا! حصلت على مكافأة إحالة."

        interceptor.otpPendingJson = """
            [{
                "id": "sep-otp-1",
                "phone": "771234570",
                "otp_code": "445566",
                "message": "$otpText",
                "source_app": "smart_worker_account",
                "is_authorized": true,
                "status": "pending"
            }]
        """.trimIndent()
        interceptor.rewardPendingJson = """
            [{
                "id": "sep-rew-1",
                "phone": "771234571",
                "message_type": "REFERRAL",
                "message": "$rewardText",
                "source_app": "smart_worker_account",
                "is_authorized": true,
                "status": "pending"
            }]
        """.trimIndent()

        val firstCycle = engine.runCycle()
        assertEquals(2, firstCycle.dispatchedCount)

        val otpRow = db.otpMessageDao().getByRemoteId("sep-otp-1")!!
        val rewardRow = db.otpMessageDao().getByRemoteId("reward:sep-rew-1")!!
        assertEquals(SmsSourceQueue.OTP_REQUESTS.name, otpRow.sourceQueue)
        assertEquals(SmsSourceQueue.REWARD_SMS_REQUESTS.name, rewardRow.sourceQueue)
        assertEquals(otpText, otpRow.messageBody)
        assertEquals(rewardText, rewardRow.messageBody)

        // Ambiguous failure marks OTP uncertain (0 auto-retry) and blocks duplicate send within 120s
        engine.handleSentBroadcast(
            messageId = otpRow.id,
            resultCode = Activity.RESULT_CANCELED,
            errorCode = -1,
            isLastPart = true
        )
        val failedOtp = db.otpMessageDao().getById(otpRow.id)!!
        assertEquals(OtpStatus.FAILED, failedOtp.status)
        assertTrue(failedOtp.isUncertainOutcome)
        assertTrue(failedOtp.lastError.orEmpty().isNotBlank())

        interceptor.otpPendingJson = """
            [{
                "id": "sep-otp-dup-2",
                "phone": "771234570",
                "otp_code": "445566",
                "message": "$otpText",
                "source_app": "smart_worker_account",
                "is_authorized": true,
                "status": "pending"
            }]
        """.trimIndent()
        val dupCycle = engine.runCycle()
        assertEquals(0, dupCycle.dispatchedCount)
        val blockedDup = db.otpMessageDao().getByRemoteId("sep-otp-dup-2")!!
        assertEquals(OtpStatus.FAILED, blockedDup.status)
        assertTrue(blockedDup.lastError.orEmpty().contains("120"))
        assertEquals(SmsSourceQueue.OTP_REQUESTS.name, blockedDup.sourceQueue)
    }
}
