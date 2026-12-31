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
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.local.SmsMessageType
import com.example.data.local.SmsSourceQueue
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.ImmediateDispatchResult
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.sms.SmsDispatcher
import com.example.util.DeviceReadinessState
import com.example.util.ReadinessProvider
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private class RecoverySecretStorage(
    private var apiKey: String = "test-anon-key",
    private var fnToken: String = "gateway-secret-token-123456"
) : SecretStorage {
    override fun saveSupabaseApiKey(apiKey: String) { this.apiKey = apiKey }
    override fun getSupabaseApiKey(): String = apiKey
    override fun hasApiKey(): Boolean = apiKey.isNotBlank()
    override fun clearApiKey() { apiKey = "" }

    override fun saveGatewayFunctionToken(token: String) { fnToken = token }
    override fun getGatewayFunctionToken(): String = fnToken
    override fun hasGatewayFunctionToken(): Boolean = fnToken.isNotBlank()
    override fun clearGatewayFunctionToken() { fnToken = "" }

    override fun saveRewardGatewayToken(token: String) {}
    override fun getRewardGatewayToken(): String = ""
    override fun hasRewardGatewayToken(): Boolean = false
    override fun clearRewardGatewayToken() {}
}

private class RecoveryEdgeInterceptor : Interceptor {
    var pendingJson = "[]"
    var claimCount = AtomicInteger(0)
    var fetchCount = AtomicInteger(0)
    val reportedPayloads = mutableListOf<String>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        val reqBody = Buffer().also { req.body?.writeTo(it) }.readUtf8()

        val (code, body) = when {
            url.contains("/functions/v1/otp-sms-gateway") -> when {
                reqBody.contains("\"action\":\"fetch_pending_otp\"") -> {
                    fetchCount.incrementAndGet()
                    200 to """{"service":"otp-sms-gateway","requests":$pendingJson}"""
                }
                reqBody.contains("\"action\":\"claim_otp\"") -> {
                    claimCount.incrementAndGet()
                    pendingJson = "[]"
                    200 to """{"service":"otp-sms-gateway","claimed":true,"status":"processing"}"""
                }
                reqBody.contains("\"action\":\"report_otp_status\"") -> {
                    reportedPayloads.add(reqBody)
                    200 to """{"service":"otp-sms-gateway","updated":true}"""
                }
                else -> 400 to """{"code":"UNKNOWN_ACTION"}"""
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

private class CountingDispatcher(
    private val delegate: SmsDispatcher
) : SmsDispatcher {
    var sendCalls = AtomicInteger(0)
    var allowPermission = true

    override fun hasSendSmsPermission(): Boolean = allowPermission && delegate.hasSendSmsPermission()

    override fun resolveReadySubscriptionId(requestedSubId: Int): Int? =
        delegate.resolveReadySubscriptionId(requestedSubId)

    override fun sendSms(
        localMessageId: String,
        destinationE164: String,
        body: String,
        subscriptionId: Int,
        attemptId: String
    ): ImmediateDispatchResult {
        sendCalls.incrementAndGet()
        return delegate.sendSms(localMessageId, destinationE164, body, subscriptionId, attemptId)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OtpProcessingRecoveryRobolectricTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences
    private lateinit var interceptor: RecoveryEdgeInterceptor
    private lateinit var dispatcher: CountingDispatcher
    private val fakeClock = AtomicLong(1_735_500_000_000L)
    private var readinessState = DeviceReadinessState()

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
        interceptor = RecoveryEdgeInterceptor()
        dispatcher = CountingDispatcher(AndroidSmsDispatcher(context))
        readinessState = DeviceReadinessState()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildEngine(
        secretStorage: SecretStorage = RecoverySecretStorage(),
        client: SupabaseClient = SupabaseClient(
            OkHttpClient.Builder().addInterceptor(interceptor).build()
        )
    ): OtpGatewayEngine {
        return OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = secretStorage,
            supabaseClient = client,
            smsDispatcher = dispatcher,
            simCardManager = SimCardManager(context),
            readinessProvider = ReadinessProvider { readinessState },
            clock = { fakeClock.get() }
        )
    }

    private suspend fun configureGateway() {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 10,
            maxRetries = 1,
            smsTemplate = "رمز: {code}",
            autoStartOnBoot = true
        )
    }

    @Test
    fun `missing SEND_SMS permission does not claim OTP into processing`() = runTest {
        configureGateway()
        dispatcher.allowPermission = false
        interceptor.pendingJson = """[{"id":"37","phone":"771234567","otp_code":"509504","message":"رمز: 509504","source_app":"smart_worker_account","is_authorized":true,"status":"pending"}]"""

        val engine = buildEngine()
        val summary = engine.runCycle()

        assertEquals(0, interceptor.claimCount.get())
        assertEquals(0, dispatcher.sendCalls.get())
        assertNotNull(summary.error)
        assertTrue(summary.error!!.contains("SEND_SMS"))
    }

    @Test
    fun `missing SIM or airplane mode does not claim OTP into processing`() = runTest {
        configureGateway()
        readinessState = DeviceReadinessState(
            isOnline = true,
            isAirplaneModeOn = false,
            isSmsCapable = true,
            hasActiveSim = false,
            hasSendSmsPermission = true
        )
        interceptor.pendingJson = """[{"id":"37","phone":"771234567","otp_code":"509504","message":"رمز: 509504","source_app":"smart_worker_account","is_authorized":true,"status":"pending"}]"""

        val engine = buildEngine()
        val summary = engine.runCycle()

        assertEquals(0, interceptor.claimCount.get())
        assertEquals(0, dispatcher.sendCalls.get())
        assertNotNull(summary.error)
        assertTrue(summary.error!!.contains("شريحة SIM"))
    }

    @Test
    fun `successful OTP send reports sent and sent_at via report_otp_status`() = runTest {
        configureGateway()
        val otpMsg = "حساب العامل الذكي\nرمز التحقق الخاص بك هو: 509504\nيرجى عدم مشاركة هذا الرمز مع أي شخص حفاظًا على أمان حسابك."
        interceptor.pendingJson = """[{"id":"38","phone":"771234567","otp_code":"509504","message":"حساب العامل الذكي\nرمز التحقق الخاص بك هو: 509504\nيرجى عدم مشاركة هذا الرمز مع أي شخص حفاظًا على أمان حسابك.","source_app":"smart_worker_account","is_authorized":true,"status":"pending"}]"""

        val engine = buildEngine()
        val cycle = engine.runCycle()
        assertEquals(1, cycle.dispatchedCount)
        assertTrue("HTTP 200 claim must NOT report sent yet", interceptor.reportedPayloads.isEmpty())

        val row = db.otpMessageDao().getByRemoteId("38")!!
        assertEquals(OtpStatus.SENDING, row.status)
        assertEquals(otpMsg, row.messageBody)

        // Part 1 (isLastPart=true) arrives OUT OF ORDER before Part 0 -> MUST remain SENDING
        engine.handleSentBroadcast(
            messageId = row.id,
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true,
            attemptId = row.attemptId,
            requireMatchingAttemptId = true,
            partIndex = 1,
            totalParts = 2
        )
        assertEquals(OtpStatus.SENDING, db.otpMessageDao().getById(row.id)!!.status)
        assertTrue(interceptor.reportedPayloads.isEmpty())

        // Now Part 0 arrives RESULT_OK -> all 2 parts confirmed -> SENT + sentAtIso reported
        engine.handleSentBroadcast(
            messageId = row.id,
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = false,
            attemptId = row.attemptId,
            requireMatchingAttemptId = true,
            partIndex = 0,
            totalParts = 2
        )
        val sent = db.otpMessageDao().getById(row.id)!!
        assertEquals(OtpStatus.SENT, sent.status)
        assertNotNull(sent.sentAt)
        assertTrue(sent.syncedToSupabase)
        assertEquals(1, interceptor.reportedPayloads.size)
        assertTrue(interceptor.reportedPayloads[0].contains("\"remoteStatus\":\"sent\""))
        assertTrue(interceptor.reportedPayloads[0].contains("\"sentAtIso\":"))
    }

    @Test
    fun `multipart ambiguous failure on part 0 is NEVER overwritten by RESULT_OK on part 1`() = runTest {
        configureGateway()
        interceptor.pendingJson = """[{"id":"39","phone":"771234567","otp_code":"112233","message":"رمز التحقق طويل جدا لاختبار تعدد الأجزاء العربية في الرسالة النصية: 112233","source_app":"smart_worker_account","is_authorized":true,"status":"pending"}]"""

        val engine = buildEngine()
        engine.runCycle()
        val row = db.otpMessageDao().getByRemoteId("39")!!

        // Part 0 fails with ambiguous GENERIC_FAILURE -> FAILED uncertain (no auto-retry!)
        engine.handleSentBroadcast(
            messageId = row.id,
            resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
            errorCode = 10,
            isLastPart = false,
            attemptId = row.attemptId,
            requireMatchingAttemptId = true,
            partIndex = 0,
            totalParts = 2
        )
        val failed = db.otpMessageDao().getById(row.id)!!
        assertEquals(OtpStatus.FAILED, failed.status)
        assertTrue(failed.isUncertainOutcome)
        assertTrue(failed.lastError.orEmpty().contains("الجزء 1 من 2"))

        // Late RESULT_OK from Part 1 MUST NOT turn FAILED back into SENT!
        engine.handleSentBroadcast(
            messageId = row.id,
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true,
            attemptId = row.attemptId,
            requireMatchingAttemptId = true,
            partIndex = 1,
            totalParts = 2
        )
        val stillFailed = db.otpMessageDao().getById(row.id)!!
        assertEquals(OtpStatus.FAILED, stillFailed.status)
        assertTrue(stillFailed.isUncertainOutcome)
        assertTrue(interceptor.reportedPayloads.last().contains("\"remoteStatus\":\"failed\""))
        assertTrue(interceptor.reportedPayloads.last().contains("\"isUncertain\":true"))
    }

    @Test
    fun `lost second part times out on restart recovery and syncs uncertain failure without resend`() = runTest {
        configureGateway()
        interceptor.pendingJson = """[{"id":"40","phone":"771234567","otp_code":"445566","message":"رمز التحقق طويل جدا لاختبار فقدان جزء من رسالة عربية متعددة الأجزاء: 445566","source_app":"smart_worker_account","is_authorized":true,"status":"pending"}]"""

        val engine = buildEngine()
        engine.runCycle()
        assertEquals(1, dispatcher.sendCalls.get())
        val row = db.otpMessageDao().getByRemoteId("40")!!

        // Only Part 0 reports OK; Part 1 is lost forever
        engine.handleSentBroadcast(
            messageId = row.id,
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = false,
            attemptId = row.attemptId,
            requireMatchingAttemptId = true,
            partIndex = 0,
            totalParts = 2
        )
        assertEquals(OtpStatus.SENDING, db.otpMessageDao().getById(row.id)!!.status)

        // Advance clock past 30s timeout and simulate app/service restart
        fakeClock.addAndGet(35_000L)
        engine.recoverAndSyncOnStartup()

        val recovered = db.otpMessageDao().getById(row.id)!!
        assertEquals(OtpStatus.FAILED, recovered.status)
        assertTrue(recovered.isUncertainOutcome)
        assertTrue(recovered.syncedToSupabase)
        assertTrue(recovered.lastError.orEmpty().contains("1 من أصل 2"))
        assertEquals("Must NOT auto-resend uncertain OTP", 1, dispatcher.sendCalls.get())
        assertTrue(interceptor.reportedPayloads.last().contains("\"remoteStatus\":\"failed\""))
    }

    @Test
    fun `stale claimed PENDING OTPs like #36 and #37 expire safely on restart without sending`() = runTest {
        configureGateway()
        val now = fakeClock.get()
        // Simulate requests #36 and #37 claimed earlier and stuck PENDING in Room > 5 minutes
        db.otpMessageDao().insertIfAbsent(
            OtpMessageEntity(
                id = "remote-36",
                remoteId = "36",
                sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                phoneRaw = "771234567",
                phoneNormalized = "+967771234567",
                otpCode = "111222",
                messageBody = "رمز قديم: 111222",
                status = OtpStatus.PENDING,
                messageType = SmsMessageType.OTP.name,
                createdAt = now - 6 * 60_000L,
                updatedAt = now - 6 * 60_000L,
                syncedToSupabase = false
            )
        )
        db.otpMessageDao().insertIfAbsent(
            OtpMessageEntity(
                id = "remote-37",
                remoteId = "37",
                sourceQueue = SmsSourceQueue.OTP_REQUESTS.name,
                phoneRaw = "771234567",
                phoneNormalized = "+967771234567",
                otpCode = "333444",
                messageBody = "رمز قديم: 333444",
                status = OtpStatus.PENDING,
                messageType = SmsMessageType.OTP.name,
                createdAt = now - 6 * 60_000L,
                updatedAt = now - 6 * 60_000L,
                syncedToSupabase = false
            )
        )

        val engine = buildEngine()
        engine.recoverAndSyncOnStartup()

        assertEquals("Expired OTPs must NEVER be sent", 0, dispatcher.sendCalls.get())
        val r36 = db.otpMessageDao().getByRemoteId("36")!!
        val r37 = db.otpMessageDao().getByRemoteId("37")!!
        assertEquals(OtpStatus.FAILED, r36.status)
        assertEquals(OtpStatus.FAILED, r37.status)
        assertFalse(r36.isUncertainOutcome)
        assertTrue(r36.syncedToSupabase)
        assertTrue(r37.syncedToSupabase)
        assertEquals(2, interceptor.reportedPayloads.size)
        assertTrue(interceptor.reportedPayloads.all { it.contains("\"remoteStatus\":\"failed\"") && it.contains("انتهت صلاحية") })
    }

    @Test
    fun `reportStatus preserves sent_at and error_message when only attempt_id column is missing`() = runTest {
        val patchBodies = mutableListOf<String>()
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val bodyStr = Buffer().also { req.body?.writeTo(it) }.readUtf8()
            patchBodies.add(bodyStr)
            if (bodyStr.contains("attempt_id")) {
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("""{"code":"PGRST204","message":"Could not find the 'attempt_id' column of 'otp_requests'"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""[{"id":"99","status":"sent"}]""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val client = SupabaseClient(okHttp)
        val res = client.reportStatus(
            config = GatewayConfig(supabaseUrl = "https://demo-project.supabase.co", useEdgeFunctionForSubscribers = false),
            apiKey = "anon-key",
            remoteId = "99",
            remoteStatus = "sent",
            errorMessage = null,
            retryCount = 0,
            simLabel = "SIM 1",
            sentAtIso = "2026-12-30T12:00:00Z",
            attemptId = "att-123"
        )
        assertTrue(res.isSuccess)
        assertEquals(2, patchBodies.size)
        assertFalse(patchBodies[1].contains("attempt_id"))
        assertTrue("Fallback PATCH MUST retain sent_at!", patchBodies[1].contains("\"sent_at\":\"2026-12-30T12:00:00Z\""))
        assertTrue("Fallback PATCH MUST retain status!", patchBodies[1].contains("\"status\":\"sent\""))
    }
}
