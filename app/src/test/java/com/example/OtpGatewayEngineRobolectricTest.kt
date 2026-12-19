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
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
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
import okio.Buffer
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
import org.robolectric.shadows.ShadowSmsManager
import java.util.concurrent.atomic.AtomicLong

private class FakeSecretStorage(
    private var key: String = "test-anon-key",
    private var fnToken: String = "test-gateway-token-123456"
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
    var pendingRowsJson = """[{"id":"req-101","phone":"771234567","otp_code":"654321","status":"pending"}]"""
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
        val smsManager = context.getSystemService(SmsManager::class.java)
            ?: @Suppress("DEPRECATION") SmsManager.getDefault()
        val shadowSms: ShadowSmsManager = Shadows.shadowOf(smsManager)
        val lastSent = shadowSms.lastSentTextMessageParams
        assertNotNull(lastSent)
        assertEquals("+967771234567", lastSent.destinationAddress)
        assertTrue(lastSent.text.contains("654321"))

        // Second cycle even if Supabase returned the same row again must NOT send twice
        interceptor.pendingRowsJson = """[{"id":"req-101","phone":"771234567","otp_code":"654321","status":"pending"}]"""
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
}
