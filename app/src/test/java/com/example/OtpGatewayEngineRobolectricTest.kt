package com.example

import android.Manifest
import android.app.Activity
import android.app.Application
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.OtpMessageEntity
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.local.SmsMessageType
import com.example.data.remote.RewardSmsGatewayClient
import com.example.data.remote.SupabaseClient
import com.example.service.OtpGatewayService
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.ImmediateDispatchResult
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.sms.SmsDispatcher
import com.example.sms.SmsStatusReceiver
import com.example.ui.components.SmsStatusTone
import com.example.ui.components.resolveSmsStatusPresentation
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSmsManager
import java.util.concurrent.atomic.AtomicLong

private class FakeSecretStorage(
    private var key: String = "test-anon-key",
    private var fnToken: String = ""
) : SecretStorage {
    override fun saveSupabaseApiKey(apiKey: String) { key = apiKey }
    override fun getSupabaseApiKey(): String = key
    override fun hasApiKey(): Boolean = key.isNotBlank()
    override fun clearApiKey() { key = "" }

    override fun saveGatewayFunctionToken(token: String) { fnToken = token }
    override fun getGatewayFunctionToken(): String = fnToken
    override fun hasGatewayFunctionToken(): Boolean = fnToken.isNotBlank()
    override fun clearGatewayFunctionToken() { fnToken = "" }
}

private class FakeSupabaseInterceptor : Interceptor {
    var pendingRowsJson = """[{"id":"req-101","phone":"771234567","otp_code":"654321","message":"رمز التحقق: 654321","status":"pending"}]"""
    var claimedCount = 0
    val statusUpdates = mutableListOf<String>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        val method = req.method

        val (code, body) = when {
            method == "GET" && url.contains("status=eq.pending") -> {
                200 to pendingRowsJson
            }
            method == "PATCH" && url.contains("status=eq.pending") -> {
                claimedCount++
                pendingRowsJson = "[]"
                200 to """[{"id":"req-101","status":"processing"}]"""
            }
            method == "PATCH" -> {
                val buf = Buffer()
                req.body?.writeTo(buf)
                statusUpdates.add(buf.readUtf8())
                200 to """[{"id":"req-101"}]"""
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
class OtpGatewayEngineRobolectricTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences
    private lateinit var interceptor: FakeSupabaseInterceptor
    private lateinit var engine: OtpGatewayEngine
    private val fakeClock = AtomicLong(1_700_000_000_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(context).grantPermissions(
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE
        )
        Shadows.shadowOf(context.packageManager)
            .setSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY, true)
        Shadows.shadowOf(context.packageManager)
            .setSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY_MESSAGING, true)
        Shadows.shadowOf(context.getSystemService(android.telephony.TelephonyManager::class.java))?.apply {
            setIsSmsCapable(true)
            setDeviceSmsCapable(true)
        }
        configureReadyRobolectricSim(context)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = GatewayPreferences(context)
        interceptor = FakeSupabaseInterceptor()
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val supabaseClient = SupabaseClient(okHttp)

        engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage("valid-test-key"),
            supabaseClient = supabaseClient,
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `fetches pending otp, dispatches via SmsManager without duplicates, and reports sent`() = runTest {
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

        val cycle1 = engine.runCycle()
        val inserted = db.otpMessageDao().getByRemoteId("req-101")
        assertEquals("fetch failed: ${cycle1.error}", 1, cycle1.fetchedCount)
        assertEquals("dispatch failed: ${inserted?.lastError}", 1, cycle1.dispatchedCount)

        // Verify Android SmsManager received the real normalized Yemeni destination and Arabic body
        val shadowSms: ShadowSmsManager = shadowSmsManagerForSub(context)
        val lastSent = shadowSms.lastSentTextMessageParams
        assertNotNull(lastSent)
        assertEquals("+967771234567", lastSent.destinationAddress)
        assertTrue(lastSent.text.contains("654321"))

        // Second cycle even if Supabase returned the same row again must NOT send twice
        interceptor.pendingRowsJson = """[{"id":"req-101","phone":"771234567","otp_code":"654321","message":"رمز التحقق: 654321","status":"pending"}]"""
        val cycle2 = engine.runCycle()
        assertEquals(0, cycle2.fetchedCount)
        assertEquals(0, cycle2.dispatchedCount)

        // Simulate SmsManager broadcast RESULT_OK
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true
        )

        val entity = db.otpMessageDao().getByRemoteId("req-101")
        assertNotNull(entity)
        assertEquals(OtpStatus.SENT, entity!!.status)
        assertTrue(entity.syncedToSupabase)
        assertTrue(interceptor.statusUpdates.any { it.contains("\"sent\"") })
    }

    @Test
    fun `retries failed sms with backoff and marks permanent failure after max retries`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 10,
            maxRetries = 1,
            smsTemplate = "رمزك: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()

        // First failure -> enters RETRY_WAIT (retryCount = 1 <= maxRetries = 1)
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
            errorCode = 0,
            isLastPart = true
        )
        val afterFirstFail = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.RETRY_WAIT, afterFirstFail.status)
        assertEquals(1, afterFirstFail.retryCount)

        // Advance clock past 30s backoff and run cycle -> re-dispatches
        fakeClock.addAndGet(35_000L)
        val retryCycle = engine.runCycle()
        assertEquals(1, retryCycle.dispatchedCount)

        // Second failure -> exceeds maxRetries = 1 -> marks FAILED permanently
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
            errorCode = 0,
            isLastPart = true
        )
        val finalEntity = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.FAILED, finalEntity.status)
        assertTrue(finalEntity.syncedToSupabase)
        assertTrue(interceptor.statusUpdates.any { it.contains("\"failed\"") })
    }

    @Test
    fun `supabase client rejects insecure http and localhost urls`() {
        val client = SupabaseClient()
        val httpError = client.validateUrlAndIdentifier(
            GatewayConfig(supabaseUrl = "http://demo.supabase.co")
        )
        assertNotNull(httpError)

        val localError = client.validateUrlAndIdentifier(
            GatewayConfig(supabaseUrl = "https://127.0.0.1")
        )
        assertNotNull(localError)
    }

    @Test
    fun `reportStatus returning HTTP 200 empty array does not falsely mark syncedToSupabase`() = runTest {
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

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val body = when {
                req.method == "GET" && url.contains("status=eq.pending") ->
                    """[{"id":"rls-1","phone":"771234567","otp_code":"998877","message":"رمز التحقق: 998877","status":"pending"}]"""
                req.method == "PATCH" && url.contains("status=eq.pending") ->
                    """[{"id":"rls-1","status":"processing"}]"""
                // Simulate RLS silently filtering UPDATE -> HTTP 200 with []
                req.method == "PATCH" -> "[]"
                else -> "[]"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage("valid-test-key"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle1 = testEngine.runCycle()
        assertEquals(1, cycle1.fetchedCount)
        assertEquals(1, cycle1.dispatchedCount)

        testEngine.handleSentBroadcast("remote-rls-1", Activity.RESULT_OK, -1, true)
        val afterBroadcast = db.otpMessageDao().getByRemoteId("rls-1")!!
        assertEquals(OtpStatus.SENT, afterBroadcast.status)
        assertFalse("Must NOT mark synced when Supabase updates 0 rows", afterBroadcast.syncedToSupabase)

        val cycle2 = testEngine.runCycle()
        assertNotNull(cycle2.error)
        assertTrue(cycle2.error!!.contains("0 صفوف"))
        assertNotNull(prefs.configFlow.first().lastSyncError)
    }

    @Test
    fun `claimRequest error is surfaced in CycleSummary and lastSyncError instead of swallowed`() = runTest {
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

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val (code, body) = when {
                req.method == "GET" && url.contains("status=eq.pending") ->
                    200 to """[{"id":"deny-1","phone":"771234567","otp_code":"112233","message":"رمز التحقق: 112233","status":"pending"}]"""
                req.method == "PATCH" ->
                    403 to """{"code":"42501","message":"permission denied for table otp_requests"}"""
                else -> 200 to "[]"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Resp")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage("valid-test-key"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle = testEngine.runCycle()
        assertEquals(0, cycle.fetchedCount)
        assertNotNull("claim error must be surfaced", cycle.error)
        assertTrue(cycle.error!!.contains("صلاحية") || cycle.error!!.contains("SMS_GATEWAY_TOKEN"))
        assertFalse("Raw 42501 must not leak to user UI", cycle.error!!.contains("42501"))
        assertFalse("Raw 42501 must not leak to persisted error", prefs.configFlow.first().lastSyncError!!.contains("42501"))
    }

    @Test
    fun `otp pipeline falls back cleanly to direct REST when get-subscribers returns 404 or UNKNOWN_ACTION`() = runTest {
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

        var pending = true
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val (code, body) = when {
                url.contains("/functions/v1/otp-sms-gateway") ->
                    404 to """{"code":"NOT_FOUND","message":"Function not found"}"""
                url.contains("/functions/v1/get-subscribers") ->
                    404 to """{"code":"NOT_FOUND","message":"Function not found"}"""
                req.method == "GET" && url.contains("/rest/v1/otp_requests") && url.contains("status=eq.pending") ->
                    200 to if (pending) """[{"id":"fb-1","phone":"771234567","otp_code":"445566","message":"رمز التحقق: 445566","status":"pending"}]""" else "[]"
                req.method == "PATCH" && url.contains("/rest/v1/otp_requests") && url.contains("status=eq.pending") -> {
                    pending = false
                    200 to """[{"id":"fb-1","status":"processing"}]"""
                }
                req.method == "PATCH" && url.contains("/rest/v1/otp_requests") ->
                    200 to """[{"id":"fb-1","status":"sent"}]"""
                else -> 200 to "[]"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Resp")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage(key = "valid-test-key", fnToken = "gateway-token-1234567890"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle = testEngine.runCycle()
        assertEquals("expected fallback fetch to succeed: ${cycle.error}", 1, cycle.fetchedCount)
        assertEquals(1, cycle.dispatchedCount)

        testEngine.handleSentBroadcast("remote-fb-1", Activity.RESULT_OK, -1, true)
        val saved = db.otpMessageDao().getByRemoteId("fb-1")!!
        assertEquals(OtpStatus.SENT, saved.status)
        assertTrue(saved.syncedToSupabase)
    }

    @Test
    fun `otp pipeline handles uppercase PENDING and missing created_at or gateway_id columns`() = runTest {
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

        var claimedUpper = false
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val buf = Buffer()
            req.body?.writeTo(buf)
            val bodyStr = buf.readUtf8()
            val (code, body) = when {
                req.method == "GET" && url.contains("order=created_at.asc") ->
                    400 to """{"code":"42703","message":"column otp_requests.created_at does not exist"}"""
                req.method == "GET" && url.contains("status=eq.pending") ->
                    200 to "[]"
                req.method == "GET" && url.contains("status=eq.PENDING") ->
                    200 to if (!claimedUpper) """[{"id":"up-1","phone":"771234567","otp_code":"334455","message":"رمز التحقق: 334455","status":"PENDING"}]""" else "[]"
                req.method == "PATCH" && url.contains("status=eq.PENDING") && bodyStr.contains("gateway_id") ->
                    400 to """{"code":"42703","message":"column otp_requests.gateway_id does not exist"}"""
                req.method == "PATCH" && url.contains("status=eq.PENDING") -> {
                    claimedUpper = true
                    200 to """[{"id":"up-1","status":"processing"}]"""
                }
                else -> 200 to """[{"id":"up-1"}]"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Resp")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage("valid-test-key"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle = testEngine.runCycle()
        assertEquals("error=${cycle.error}", 1, cycle.fetchedCount)
        assertEquals(1, cycle.dispatchedCount)
        assertTrue(claimedUpper)
    }

    @Test
    fun `smart_worker with invisible chars quotes or uppercase is accepted while is_authorized false stays strictly rejected`() = runTest {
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

        val rowsJson = """
            [
              {
                "id": "sw-clean-1",
                "phone": "771234567",
                "otp_code": "111222",
                "message": "رمز التحقق: 111222",
                "status": "pending",
                "source_app": "\u200B\"SMART_WORKER\"\uFEFF\u00A0",
                "is_authorized": true
              },
              {
                "id": "sw-flag-false",
                "phone": "771234568",
                "otp_code": "333444",
                "message": "رمز التحقق: 333444",
                "status": "pending",
                "source_app": "smart_worker",
                "is_authorized": false
              },
              {
                "id": "sw-flag-f",
                "phone": "771234569",
                "otp_code": "555666",
                "message": "رمز التحقق: 555666",
                "status": "pending",
                "source_app": "smart_worker",
                "is_authorized": "f"
              },
              {
                "id": "evil-src-1",
                "phone": "771234570",
                "otp_code": "777888",
                "message": "رمز التحقق: 777888",
                "status": "pending",
                "source_app": "smart_worker_fake",
                "is_authorized": true
              }
            ]
        """.trimIndent()

        var fetched = false
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val body = when {
                req.method == "GET" && url.contains("status=eq.pending") && !fetched -> {
                    fetched = true
                    rowsJson
                }
                req.method == "GET" -> "[]"
                req.method == "PATCH" && url.contains("status=eq.pending") ->
                    """[{"id":"ok","status":"processing"}]"""
                else -> """[{"id":"ok"}]"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage("valid-test-key"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle = testEngine.runCycle()
        assertEquals(4, cycle.fetchedCount)
        assertEquals("Only normalized authorized smart_worker row may be dispatched", 1, cycle.dispatchedCount)

        val accepted = db.otpMessageDao().getByRemoteId("sw-clean-1")!!
        assertEquals(OtpStatus.SENDING, accepted.status)

        val rejectedFlag = db.otpMessageDao().getByRemoteId("sw-flag-false")!!
        assertEquals(OtpStatus.FAILED, rejectedFlag.status)
        assertTrue(rejectedFlag.lastError.orEmpty().contains("is_authorized=false"))
        assertTrue(rejectedFlag.lastError.orEmpty().contains("smart_worker"))
        assertTrue(rejectedFlag.lastError.orEmpty().contains("معتمد"))

        val rejectedF = db.otpMessageDao().getByRemoteId("sw-flag-f")!!
        assertEquals(OtpStatus.FAILED, rejectedF.status)
        assertTrue(rejectedF.lastError.orEmpty().contains("is_authorized=f"))

        val rejectedEvil = db.otpMessageDao().getByRemoteId("evil-src-1")!!
        assertEquals(OtpStatus.FAILED, rejectedEvil.status)
        assertTrue(rejectedEvil.lastError.orEmpty().contains("smart_worker_fake"))
        assertTrue(rejectedEvil.lastError.orEmpty().contains("غير مسجل"))
    }

    @Test
    fun `testConnection warns when pending rows have is_authorized false`() = runTest {
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val body = when {
                url.contains("status=eq.pending") ->
                    """[{"id":"p1","phone":"771234567","otp_code":"123456","message":"رمز التحقق: 123456","status":"pending","source_app":"smart_worker","is_authorized":false}]"""
                else -> """[{"id":"p1","status":"pending"}]"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val client = SupabaseClient(okHttp)
        val res = client.testConnection(
            config = GatewayConfig(supabaseUrl = "https://demo-project.supabase.co"),
            apiKey = "valid-test-key"
        )
        assertTrue(res.isSuccess)
        val msg = res.getOrThrow()
        assertTrue("Expected is_authorized=false warning in: $msg", msg.contains("is_authorized=false"))
    }

    @Test
    fun `dedicated otp-sms-gateway routes fetch claim and report with x-gateway-token and tracks channel`() = runTest {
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

        val calledBodies = mutableListOf<String>()
        val tokenHeaders = mutableListOf<String?>()
        var pending = true

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val buf = Buffer()
            req.body?.writeTo(buf)
            val bodyStr = buf.readUtf8()
            if (url.contains("/functions/v1/otp-sms-gateway")) {
                calledBodies.add(bodyStr)
                tokenHeaders.add(req.header("x-gateway-token"))
                val resp = when {
                    bodyStr.contains("\"fetch_pending_otp\"") -> {
                        if (pending) {
                            """{"service":"otp-sms-gateway","requests":[{"id":"otp-edge-1","phone":"771234567","otp_code":"556677","message":"رمز التحقق: 556677","status":"pending","source_app":"smart_worker","is_authorized":true}],"unauthorizedPendingCount":0,"untrustedSourceCount":0}"""
                        } else {
                            """{"service":"otp-sms-gateway","requests":[],"unauthorizedPendingCount":0,"untrustedSourceCount":0}"""
                        }
                    }
                    bodyStr.contains("\"claim_otp\"") -> {
                        pending = false
                        """{"service":"otp-sms-gateway","claimed":true,"id":"otp-edge-1","status":"processing"}"""
                    }
                    bodyStr.contains("\"report_otp_status\"") -> {
                        """{"service":"otp-sms-gateway","updated":true,"id":"otp-edge-1","status":"sent"}"""
                    }
                    else -> """{"ok":true}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(resp.toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(500)
                    .message("Unexpected fallback")
                    .body("""{"error":"Must not call REST or get-subscribers"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage(key = "valid-anon-key", fnToken = "otp-secret-token-12345678"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle = testEngine.runCycle()
        assertEquals("error=${cycle.error}", 1, cycle.fetchedCount)
        assertEquals(1, cycle.dispatchedCount)
        assertEquals("otp-sms-gateway", cycle.otpChannel)
        assertFalse(cycle.usedDirectAnonRest)
        assertEquals("otp-sms-gateway", prefs.configFlow.first().lastOtpChannel)

        testEngine.handleSentBroadcast("remote-otp-edge-1", Activity.RESULT_OK, -1, true)
        val saved = db.otpMessageDao().getByRemoteId("otp-edge-1")!!
        assertEquals(OtpStatus.SENT, saved.status)
        assertTrue(saved.syncedToSupabase)

        assertTrue(tokenHeaders.all { it == "otp-secret-token-12345678" })
        assertTrue(calledBodies.any { it.contains("\"fetch_pending_otp\"") })
        assertTrue(calledBodies.any { it.contains("\"claim_otp\"") })
        assertTrue(calledBodies.any { it.contains("\"report_otp_status\"") && it.contains("\"sent\"") })
    }

    @Test
    fun `otp-sms-gateway 401 does NOT fall back to anon REST`() = runTest {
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

        var restCalled = false
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            if (url.contains("/rest/v1/")) restCalled = true
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(401)
                .message("Unauthorized")
                .body("""{"code":"INVALID_GATEWAY_TOKEN","message":"Invalid x-gateway-token header."}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage(key = "valid-anon-key", fnToken = "wrong-token-12345678"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle = testEngine.runCycle()
        assertFalse("Must NOT fall back to anon REST on 401", restCalled)
        assertNotNull(cycle.error)
        assertFalse("Must NOT leak raw 401 HTTP code", cycle.error!!.contains("401"))
        assertTrue(cycle.error!!.contains("رمز"))
    }

    @Test
    fun `silent claimRequest returning HTTP 200 empty array is surfaced instead of clean success`() = runTest {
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

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val body = when {
                req.method == "GET" && url.contains("status=eq.pending") ->
                    """[{"id":"stuck-1","phone":"771234567","otp_code":"121212","message":"رمز التحقق: 121212","status":"pending","source_app":"smart_worker","is_authorized":true}]"""
                req.method == "PATCH" && url.contains("status=eq.pending") -> "[]"
                else -> "[]"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage(key = "valid-anon-key", fnToken = ""),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle = testEngine.runCycle()
        assertEquals(0, cycle.fetchedCount)
        assertEquals(1, cycle.skippedClaimCount)
        assertNotNull("Silent 0-row claim MUST surface an error", cycle.error)
        assertTrue(cycle.error!!.contains("0 صفوف"))
        assertNotNull(prefs.configFlow.first().lastSyncError)
    }

    @Test
    fun `anon REST returning HTTP 200 empty array surfaces explicit RLS warning in cycle and testConnection`() = runTest {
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

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("[]".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val client = SupabaseClient(okHttp)
        val connRes = client.testConnection(
            config = GatewayConfig(supabaseUrl = "https://demo-project.supabase.co"),
            apiKey = "valid-anon-key",
            gatewayToken = ""
        )
        assertTrue(connRes.isSuccess)
        assertTrue("Expected RLS warning in testConnection: ${connRes.getOrThrow()}", connRes.getOrThrow().contains("RLS"))

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage(key = "valid-anon-key", fnToken = ""),
            supabaseClient = client,
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val cycle = testEngine.runCycle()
        assertEquals(0, cycle.fetchedCount)
        assertTrue(cycle.usedDirectAnonRest)
        assertNotNull(cycle.warning)
        assertTrue(cycle.warning!!.contains("RLS"))
        assertTrue(prefs.configFlow.first().lastSyncWarning.orEmpty().contains("RLS"))
    }

    @Test
    fun `stale SENDING timeout after 30s transitions OTP to FAILED uncertain without auto-retry and reports failed to Supabase`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 10,
            maxRetries = 2,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        val cycle1 = engine.runCycle()
        assertEquals(1, cycle1.dispatchedCount)
        val sending = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.SENDING, sending.status)
        assertNotNull("Expected attemptId to be assigned on dispatch", sending.attemptId)

        // Advance clock past SENDING_TIMEOUT_MS (30_000L)
        fakeClock.addAndGet(31_000L)
        val cycle2 = engine.runCycle()
        assertTrue("Expected timeout status synced to Supabase", cycle2.syncedStatusesCount >= 1)
        val recovered = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.FAILED, recovered.status)
        assertTrue("Expected isUncertainOutcome=true on OTP timeout", recovered.isUncertainOutcome)
        assertEquals("OTP timeout must not auto-retry", 0, recovered.retryCount)
        assertTrue(recovered.lastError.orEmpty().contains("مهلة"))
        assertTrue(interceptor.statusUpdates.any { it.contains("\"failed\"") && it.contains("مهلة") })

        // Subsequent cycle must NOT re-dispatch the uncertain OTP
        val cycle3 = engine.runCycle()
        assertEquals(0, cycle3.dispatchedCount)
    }

    @Test
    fun `explicit null is_authorized is rejected fail-closed`() {
        val client = SupabaseClient()
        val parsed = client.parseRemoteRequestRow(
            row = mapOf(
                "id" to "null-auth-1",
                "phone" to "771234567",
                "otp_code" to "111222",
                "status" to "pending",
                "source_app" to "smart_worker",
                "is_authorized" to null
            ),
            config = GatewayConfig()
        )
        assertNotNull(parsed)
        assertFalse("Explicit null is_authorized must be rejected", parsed!!.authorized)
        assertFalse(parsed.authFlagAllowed)
    }

    @Test
    fun `dispatches otp immediately before reward queue and applies zero pacing delay between otps`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 3,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )
        prefs.updateRewardGatewaySettings(enabled = true, functionName = "reward-sms-gateway")

        val events = mutableListOf<String>()
        val dispatchTimes = mutableListOf<Long>()

        val recordingDispatcher = object : SmsDispatcher {
            override fun hasSendSmsPermission(): Boolean = true
            override fun sendSms(
                localMessageId: String,
                destinationE164: String,
                body: String,
                subscriptionId: Int,
                attemptId: String
            ): ImmediateDispatchResult {
                events.add("dispatch:$localMessageId")
                dispatchTimes.add(System.currentTimeMillis())
                return ImmediateDispatchResult.DispatchedToModem
            }
        }

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val (code, body) = when {
                url.contains("/functions/v1/reward-sms-gateway") -> {
                    events.add("reward_fetch")
                    500 to """{"error":"reward temporarily slow"}"""
                }
                req.method == "GET" && url.contains("status=eq.pending") -> {
                    200 to """[
                        {"id":"fast-1","phone":"771111111","otp_code":"111111","message":"رمز التحقق: 111111","status":"pending"},
                        {"id":"fast-2","phone":"772222222","otp_code":"222222","message":"رمز التحقق: 222222","status":"pending"}
                    ]"""
                }
                req.method == "PATCH" && url.contains("status=eq.pending") -> {
                    val id = if (url.contains("fast-1")) "fast-1" else "fast-2"
                    200 to """[{"id":"$id","status":"processing"}]"""
                }
                else -> 200 to "[]"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val fastSecret = object : SecretStorage {
            override fun saveSupabaseApiKey(apiKey: String) {}
            override fun getSupabaseApiKey(): String = "valid-anon-key"
            override fun hasApiKey(): Boolean = true
            override fun clearApiKey() {}
            override fun saveGatewayFunctionToken(token: String) {}
            override fun getGatewayFunctionToken(): String = ""
            override fun hasGatewayFunctionToken(): Boolean = false
            override fun clearGatewayFunctionToken() {}
            override fun saveRewardGatewayToken(token: String) {}
            override fun getRewardGatewayToken(): String = "reward-tok-123"
            override fun hasRewardGatewayToken(): Boolean = true
            override fun clearRewardGatewayToken() {}
        }

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = fastSecret,
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = recordingDispatcher,
            simCardManager = SimCardManager(context),
            rewardGatewayClient = RewardSmsGatewayClient(okHttp),
            clock = { fakeClock.get() },
            batchPaceDelayMs = 800L
        )

        val summary = testEngine.runCycle()
        assertEquals(2, summary.fetchedCount)
        assertEquals(2, summary.dispatchedCount)
        val firstDispatchIdx = events.indexOf("dispatch:remote-fast-1")
        val secondDispatchIdx = events.indexOf("dispatch:remote-fast-2")
        val rewardFetchIdx = events.indexOf("reward_fetch")
        assertTrue("OTP 1 must dispatch before reward queue fetch: $events", firstDispatchIdx in 0 until rewardFetchIdx)
        assertTrue("OTP 2 must dispatch before reward queue fetch: $events", secondDispatchIdx in 0 until rewardFetchIdx)
        assertTrue(
            "Consecutive OTP dispatches must not incur 800ms bulk pacing delay",
            (dispatchTimes[1] - dispatchTimes[0]) < 400L
        )
    }

    @Test
    fun `queue priority dispatches OTP before older campaign renewal and reward messages`() = runTest {
        val dao = db.otpMessageDao()
        val baseTime = 1_700_000_000_000L
        dao.insertIfAbsent(
            OtpMessageEntity(
                id = "camp-1", phoneRaw = "771000001", phoneNormalized = "+967771000001",
                otpCode = "-", messageBody = "عرض", status = OtpStatus.PENDING,
                createdAt = baseTime, updatedAt = baseTime, messageType = SmsMessageType.CAMPAIGN.name
            )
        )
        dao.insertIfAbsent(
            OtpMessageEntity(
                id = "ren-1", phoneRaw = "771000002", phoneNormalized = "+967771000002",
                otpCode = "-", messageBody = "تجديد", status = OtpStatus.PENDING,
                createdAt = baseTime + 10, updatedAt = baseTime + 10, messageType = SmsMessageType.RENEWAL.name
            )
        )
        dao.insertIfAbsent(
            OtpMessageEntity(
                id = "rew-1", phoneRaw = "771000003", phoneNormalized = "+967771000003",
                otpCode = "-", messageBody = "مكافأة", status = OtpStatus.PENDING,
                createdAt = baseTime + 20, updatedAt = baseTime + 20, messageType = SmsMessageType.REWARD.name
            )
        )
        dao.insertIfAbsent(
            OtpMessageEntity(
                id = "otp-1", phoneRaw = "771000004", phoneNormalized = "+967771000004",
                otpCode = "999111", messageBody = "رمزك 999111", status = OtpStatus.PENDING,
                createdAt = baseTime + 1000, updatedAt = baseTime + 1000, messageType = SmsMessageType.OTP.name
            )
        )

        val dueIds = dao.getDueMessages(baseTime + 2000).map { it.id }
        assertEquals(listOf("otp-1", "rew-1", "ren-1", "camp-1"), dueIds)
    }

    @Test
    fun `prevents duplicate identical otp for same phone within 60 seconds`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 3,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        var dispatchedCalls = 0
        val countingDispatcher = object : SmsDispatcher {
            override fun hasSendSmsPermission(): Boolean = true
            override fun sendSms(
                localMessageId: String,
                destinationE164: String,
                body: String,
                subscriptionId: Int,
                attemptId: String
            ): ImmediateDispatchResult {
                dispatchedCalls++
                return ImmediateDispatchResult.DispatchedToModem
            }
        }

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val body = when {
                req.method == "GET" && url.contains("status=eq.pending") ->
                    """[
                        {"id":"dup-a","phone":"771234567","otp_code":"654321","message":"رمز التحقق: 654321","status":"pending"},
                        {"id":"dup-b","phone":"0771234567","otp_code":"654321","message":"رمز التحقق: 654321","status":"pending"}
                    ]"""
                req.method == "PATCH" && url.contains("status=eq.pending") ->
                    """[{"id":"ok","status":"processing"}]"""
                else -> """[{"id":"ok"}]"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage("valid-test-key"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = countingDispatcher,
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val summary = testEngine.runCycle()
        assertEquals(2, summary.fetchedCount)
        assertEquals("Only the first identical OTP within 60s should dispatch", 1, dispatchedCalls)
        assertEquals(1, summary.dispatchedCount)

        val second = db.otpMessageDao().getByRemoteId("dup-b")!!
        assertEquals(OtpStatus.FAILED, second.status)
        assertTrue(second.lastError.orEmpty().contains("120 ثانية"))
    }

    @Test
    fun `multipart part failure is not overwritten by late RESULT_OK from another part`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 2,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()

        // Part 0 fails with NO_SERVICE -> enters RETRY_WAIT
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
            errorCode = 0,
            isLastPart = false
        )
        val afterPart0Fail = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.RETRY_WAIT, afterPart0Fail.status)

        // Late RESULT_OK from part 1 must NOT mark the message SENT
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true
        )
        val afterLateOk = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.RETRY_WAIT, afterLateOk.status)
    }

    @Test
    fun `delivered broadcast records deliveredAt and ui distinguishes carrier accepted vs handset delivered`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 2,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()

        val queuedUi = resolveSmsStatusPresentation(OtpStatus.PENDING, null, null)
        assertEquals("PENDING", queuedUi.statusCode)
        assertEquals("بانتظار الإرسال", queuedUi.labelArabic)

        val sendingUi = resolveSmsStatusPresentation(OtpStatus.SENDING, null, null)
        assertEquals("PROCESSING", sendingUi.statusCode)
        assertEquals("جارٍ الإرسال", sendingUi.labelArabic)

        val netWaitUi = resolveSmsStatusPresentation(
            OtpStatus.RETRY_WAIT,
            null,
            "لا توجد تغطية شبكة للهاتف حالياً (NO_SERVICE)"
        )
        assertEquals("RETRY", netWaitUi.statusCode)
        assertEquals("بانتظار محاولة أخرى مسموح بها", netWaitUi.labelArabic)
        assertEquals(SmsStatusTone.WAITING, netWaitUi.tone)

        engine.handleSentBroadcast("remote-req-101", Activity.RESULT_OK, -1, true)
        val carrierAccepted = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.SENT, carrierAccepted.status)
        assertNotNull(carrierAccepted.sentAt)
        val carrierUi = resolveSmsStatusPresentation(carrierAccepted.status, carrierAccepted.deliveredAt, null)
        assertEquals("SENT", carrierUi.statusCode)
        assertEquals("تم الإرسال بنجاح من الهاتف إلى شركة الاتصالات", carrierUi.labelArabic)

        fakeClock.addAndGet(2_500L)
        engine.handleDeliveredBroadcast("remote-req-101", Activity.RESULT_OK)
        val delivered = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.SENT, delivered.status)
        assertEquals(carrierAccepted.sentAt, delivered.sentAt)
        assertNotNull(delivered.deliveredAt)
        val deliveredUi = resolveSmsStatusPresentation(delivered.status, delivered.deliveredAt, null)
        assertEquals("SENT", deliveredUi.statusCode)
        assertEquals("تم التسليم إلى هاتف المستلم", deliveredUi.labelArabic)
    }

    @Test
    fun `maps Android SmsManager error codes to exact Arabic labels and classifies permanent failures`() {
        val generic = SmsStatusReceiver.mapResultCodeToArabicError(SmsManager.RESULT_ERROR_GENERIC_FAILURE, -1)
        assertTrue(generic.contains("SMS_SEND_FAILED"))

        val radioOff = SmsStatusReceiver.mapResultCodeToArabicError(SmsManager.RESULT_ERROR_RADIO_OFF, -1)
        assertTrue(radioOff.contains("RADIO_OFF"))

        val noService = SmsStatusReceiver.mapResultCodeToArabicError(SmsManager.RESULT_ERROR_NO_SERVICE, 38)
        assertTrue(noService.contains("NO_SERVICE") && noService.contains("38"))

        val limit = SmsStatusReceiver.mapResultCodeToArabicError(SmsManager.RESULT_ERROR_LIMIT_EXCEEDED, -1)
        assertTrue(limit.contains("LIMIT_EXCEEDED"))

        val fdn = SmsStatusReceiver.mapResultCodeToArabicError(SmsManager.RESULT_ERROR_FDN_CHECK_FAILURE, -1)
        assertTrue(fdn.contains("FDN_CHECK_FAILURE"))
        assertTrue(SmsStatusReceiver.isPermanentFailure(SmsManager.RESULT_ERROR_FDN_CHECK_FAILURE))
        assertFalse(SmsStatusReceiver.isPermanentFailure(SmsManager.RESULT_ERROR_NO_SERVICE))
    }

    @Test
    fun `stale SENDING timeout triggers at 30s without retry and smart service poll delay stays tight`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 2,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()
        assertEquals(OtpStatus.SENDING, db.otpMessageDao().getByRemoteId("req-101")!!.status)

        // At 21s, still within 30s timeout -> must stay SENDING
        fakeClock.addAndGet(21_000L)
        engine.runCycle()
        assertEquals(OtpStatus.SENDING, db.otpMessageDao().getByRemoteId("req-101")!!.status)

        // Past 30s timeout -> FAILED with isUncertainOutcome=true, 0 retries
        fakeClock.addAndGet(10_000L)
        engine.runCycle()
        val recovered = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.FAILED, recovered.status)
        assertTrue(recovered.isUncertainOutcome)
        assertEquals(0, recovered.retryCount)
        assertTrue(interceptor.statusUpdates.any { it.contains("\"failed\"") && it.contains("مهلة") })

        val now = 10_000L
        assertEquals(3_000L, OtpGatewayService.computeNextPollDelayMs(0, null, now, 3))
        assertEquals(1_000L, OtpGatewayService.computeNextPollDelayMs(2, null, now, 10))
        assertEquals(1_000L, OtpGatewayService.computeNextPollDelayMs(1, now + 5_000L, now, 10))
        assertEquals(400L, OtpGatewayService.computeNextPollDelayMs(1, now - 100L, now, 10))
        assertEquals(2_000L, OtpGatewayService.computeNextPollDelayMs(0, null, now, 1))
    }

    @Test
    fun `unique attempt_id is generated per dispatch and passed to dispatcher`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 1,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        val capturedAttemptIds = mutableListOf<String>()
        val capturingDispatcher = object : SmsDispatcher {
            override fun hasSendSmsPermission(): Boolean = true
            override fun sendSms(
                localMessageId: String,
                destinationE164: String,
                body: String,
                subscriptionId: Int,
                attemptId: String
            ): ImmediateDispatchResult {
                capturedAttemptIds.add(attemptId)
                return ImmediateDispatchResult.DispatchedToModem
            }
        }

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage("valid-test-key"),
            supabaseClient = SupabaseClient(OkHttpClient.Builder().addInterceptor(interceptor).build()),
            smsDispatcher = capturingDispatcher,
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        testEngine.runCycle()
        assertEquals(1, capturedAttemptIds.size)
        val firstAttempt = capturedAttemptIds[0]
        assertTrue("attempt_id must be non-blank", firstAttempt.isNotBlank())
        assertEquals(firstAttempt, db.otpMessageDao().getByRemoteId("req-101")!!.attemptId)

        // Definitive pre-send failure -> retry allowed once -> second attempt gets a new unique attempt_id
        testEngine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
            errorCode = 0,
            isLastPart = true,
            attemptId = firstAttempt,
            requireMatchingAttemptId = true
        )
        fakeClock.addAndGet(35_000L)
        testEngine.runCycle()

        assertEquals(2, capturedAttemptIds.size)
        val secondAttempt = capturedAttemptIds[1]
        assertTrue(secondAttempt.isNotBlank())
        assertFalse("Each dispatch attempt must use a distinct attempt_id", firstAttempt == secondAttempt)
        assertEquals(secondAttempt, db.otpMessageDao().getByRemoteId("req-101")!!.attemptId)
    }

    @Test
    fun `stale callback from old attempt_id is ignored when requireMatchingAttemptId is true`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 1,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()
        val activeAttempt = db.otpMessageDao().getByRemoteId("req-101")!!.attemptId!!

        // Stale RESULT_OK from an old attempt_id must NOT flip state to SENT
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true,
            attemptId = "old-attempt-xyz",
            requireMatchingAttemptId = true
        )
        assertEquals(OtpStatus.SENDING, db.otpMessageDao().getByRemoteId("req-101")!!.status)

        // Stale NO_SERVICE failure from an old attempt_id must NOT flip state to RETRY_WAIT
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
            errorCode = 0,
            isLastPart = true,
            attemptId = "old-attempt-xyz",
            requireMatchingAttemptId = true
        )
        assertEquals(OtpStatus.SENDING, db.otpMessageDao().getByRemoteId("req-101")!!.status)

        // Matching attempt_id callback DOES transition to SENT
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true,
            attemptId = activeAttempt,
            requireMatchingAttemptId = true
        )
        assertEquals(OtpStatus.SENT, db.otpMessageDao().getByRemoteId("req-101")!!.status)
    }

    @Test
    fun `missing attempt_id callback is rejected when entity has attempt_id and requireMatchingAttemptId is true`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 1,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()
        assertNotNull(db.otpMessageDao().getByRemoteId("req-101")!!.attemptId)

        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true,
            attemptId = null,
            requireMatchingAttemptId = true
        )
        assertEquals(OtpStatus.SENDING, db.otpMessageDao().getByRemoteId("req-101")!!.status)
    }

    @Test
    fun `same attempt late RESULT_OK upgrades uncertain timeout failure to SENT`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 1,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()
        val attemptId = db.otpMessageDao().getByRemoteId("req-101")!!.attemptId!!

        // Timeout marks message FAILED + isUncertainOutcome = true
        fakeClock.addAndGet(31_000L)
        engine.runCycle()
        val uncertain = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.FAILED, uncertain.status)
        assertTrue(uncertain.isUncertainOutcome)

        // Late RESULT_OK with SAME attempt_id upgrades it to SENT and clears isUncertainOutcome
        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true,
            attemptId = attemptId,
            requireMatchingAttemptId = true
        )
        val recovered = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.SENT, recovered.status)
        assertFalse(recovered.isUncertainOutcome)
        assertTrue(interceptor.statusUpdates.any { it.contains("\"sent\"") })
    }

    @Test
    fun `ambiguous OTP failures stop auto-retry and mark isUncertainOutcome`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 3,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()
        val attemptId = db.otpMessageDao().getByRemoteId("req-101")!!.attemptId!!

        engine.handleSentBroadcast(
            messageId = "remote-req-101",
            resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
            errorCode = 21,
            isLastPart = true,
            attemptId = attemptId,
            requireMatchingAttemptId = true
        )
        val failed = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.FAILED, failed.status)
        assertTrue("GENERIC_FAILURE on OTP must set isUncertainOutcome=true", failed.isUncertainOutcome)
        assertEquals("GENERIC_FAILURE on OTP must not auto-retry", 0, failed.retryCount)
    }

    @Test
    fun `duplicate OTP guard blocks identical request when earlier OTP is in RETRY_WAIT or uncertain FAILED`() = runTest {
        val dao = db.otpMessageDao()
        val now = fakeClock.get()

        // Case 1: earlier OTP is in RETRY_WAIT within 120s window
        dao.insertIfAbsent(
            OtpMessageEntity(
                id = "local-rw",
                remoteId = "rw-1",
                phoneRaw = "771234567",
                phoneNormalized = "+967771234567",
                otpCode = "112233",
                messageBody = "رمز: 112233",
                status = OtpStatus.RETRY_WAIT,
                createdAt = now - 30_000L,
                updatedAt = now - 30_000L,
                messageType = SmsMessageType.OTP.name
            )
        )
        val foundRetryWait = dao.findRecentDuplicateOtp("+967771234567", "112233", now - 120_000L)
        assertNotNull("RETRY_WAIT must block duplicate OTP within 120s", foundRetryWait)

        // Case 2: earlier OTP is FAILED with isUncertainOutcome = true within 120s window
        dao.insertIfAbsent(
            OtpMessageEntity(
                id = "local-unc",
                remoteId = "unc-1",
                phoneRaw = "772223334",
                phoneNormalized = "+967772223334",
                otpCode = "445566",
                messageBody = "رمز: 445566",
                status = OtpStatus.FAILED,
                isUncertainOutcome = true,
                createdAt = now - 40_000L,
                updatedAt = now - 40_000L,
                messageType = SmsMessageType.OTP.name
            )
        )
        val foundUncertain = dao.findRecentDuplicateOtp("+967772223334", "445566", now - 120_000L)
        assertNotNull("FAILED(isUncertainOutcome=true) must block duplicate OTP within 120s", foundUncertain)

        // Case 3: earlier OTP is definitive FAILED (isUncertainOutcome = false) -> allowed to replace
        dao.insertIfAbsent(
            OtpMessageEntity(
                id = "local-def",
                remoteId = "def-1",
                phoneRaw = "773334445",
                phoneNormalized = "+967773334445",
                otpCode = "778899",
                messageBody = "رمز: 778899",
                status = OtpStatus.FAILED,
                isUncertainOutcome = false,
                createdAt = now - 40_000L,
                updatedAt = now - 40_000L,
                messageType = SmsMessageType.OTP.name
            )
        )
        val foundDefinitive = dao.findRecentDuplicateOtp("+967773334445", "778899", now - 120_000L)
        assertEquals("Definitive unsent FAILED should not block a fresh OTP", null, foundDefinitive)
    }

    @Test
    fun `rapid repeated OTP requests dispatch only once`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 1,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        var dispatched = 0
        val countingDispatcher = object : SmsDispatcher {
            override fun hasSendSmsPermission(): Boolean = true
            override fun sendSms(
                localMessageId: String,
                destinationE164: String,
                body: String,
                subscriptionId: Int,
                attemptId: String
            ): ImmediateDispatchResult {
                dispatched++
                return ImmediateDispatchResult.DispatchedToModem
            }
        }

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val body = when {
                req.method == "GET" && url.contains("status=eq.pending") ->
                    """[
                        {"id":"tap-1","phone":"775556667","otp_code":"909090","message":"رمز التحقق: 909090","status":"pending"},
                        {"id":"tap-2","phone":"775556667","otp_code":"909090","message":"رمز التحقق: 909090","status":"pending"},
                        {"id":"tap-3","phone":"0775556667","otp_code":"909090","message":"رمز التحقق: 909090","status":"pending"}
                    ]"""
                req.method == "PATCH" && url.contains("status=eq.pending") ->
                    """[{"id":"ok","status":"processing"}]"""
                else -> """[{"id":"ok"}]"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val testEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = FakeSecretStorage("valid-test-key"),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = countingDispatcher,
            simCardManager = SimCardManager(context),
            clock = { fakeClock.get() }
        )

        val summary = testEngine.runCycle()
        assertEquals(3, summary.fetchedCount)
        assertEquals("Triple-tap rapid OTP requests must only dispatch once", 1, dispatched)
        assertEquals(1, summary.dispatchedCount)
    }

    @Test
    fun `manual retryMessage blocks uncertain OTP unless allowUncertainRetry is true`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 1,
            smsTemplate = "رمز التحقق: {code}",
            autoStartOnBoot = true
        )

        engine.runCycle()
        fakeClock.addAndGet(31_000L)
        engine.runCycle()

        val uncertain = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.FAILED, uncertain.status)
        assertTrue(uncertain.isUncertainOutcome)

        // Calling retryMessage without explicit confirmation MUST be blocked
        engine.retryMessage(uncertain.id, allowUncertainRetry = false)
        val stillBlocked = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.FAILED, stillBlocked.status)
        assertTrue(stillBlocked.isUncertainOutcome)

        // Calling retryMessage WITH explicit confirmation re-queues and clears old attempt state
        engine.retryMessage(uncertain.id, allowUncertainRetry = true)
        val requeued = db.otpMessageDao().getByRemoteId("req-101")!!
        assertEquals(OtpStatus.PENDING, requeued.status)
        assertFalse(requeued.isUncertainOutcome)
        assertEquals(null, requeued.attemptId)
        assertEquals(null, requeued.attemptStartedAt)
    }

    @Test
    fun `definitive unsent classification and uncertain status UI presentation match contract`() {
        assertTrue(SmsStatusReceiver.isDefinitiveUnsentFailure(SmsManager.RESULT_ERROR_NO_SERVICE))
        assertTrue(SmsStatusReceiver.isDefinitiveUnsentFailure(SmsManager.RESULT_ERROR_RADIO_OFF))
        assertFalse(SmsStatusReceiver.isDefinitiveUnsentFailure(SmsManager.RESULT_ERROR_GENERIC_FAILURE))
        assertFalse(SmsStatusReceiver.isDefinitiveUnsentFailure(Activity.RESULT_CANCELED))

        val uncertainUi = resolveSmsStatusPresentation(
            status = OtpStatus.FAILED,
            deliveredAt = null,
            lastError = "انتهت مهلة تأكيد الإرسال",
            isUncertainOutcome = true
        )
        assertEquals("نتيجة غير مؤكدة — أُوقفت الإعادة", uncertainUi.labelArabic)
        assertEquals(SmsStatusTone.WAITING, uncertainUi.tone)
    }
}
