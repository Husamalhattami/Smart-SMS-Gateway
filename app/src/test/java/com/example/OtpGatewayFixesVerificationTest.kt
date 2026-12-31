package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.SecretStorage
import com.example.data.remote.RewardSmsGatewayClient
import com.example.data.remote.SupabaseClient
import com.example.data.templates.ReadyMessageCatalog
import com.example.data.templates.ReadyMessageTemplate
import com.example.data.templates.ReadyTemplateCategory
import com.example.service.OtpGatewayService
import com.example.sms.ImmediateDispatchResult
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.sms.SmsDispatcher
import com.example.ui.findUnprocessedPlaceholders
import com.example.util.DeviceReadinessChecker
import com.example.util.DeviceReadinessState
import com.example.util.PhoneNumberNormalizer
import com.example.util.ReadinessProvider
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OtpGatewayFixesVerificationTest {

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = GatewayPreferences(app)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun mapHttpError_42501_givesCleanArabicMessageWithoutRawErrorCodes() {
        val client = SupabaseClient()
        val body = """{"code":"42501","message":"permission denied for table otp_requests"}"""

        val otpErr = client.mapHttpError(401, body, "otp_requests")
        assertTrue(otpErr.contains("otp_requests"))
        assertTrue(otpErr.contains("SMS_GATEWAY_TOKEN"))
        assertFalse("Should not leak raw 42501 to users", otpErr.contains("42501"))
        assertFalse("Should not leak raw permission denied", otpErr.contains("permission denied"))
        assertFalse("Should not mention subscribers for otp_requests", otpErr.contains("بيانات المشتركين"))

        val profileErr = client.mapHttpError(401, body, "profiles")
        assertTrue(profileErr.contains("بيانات المشتركين"))
        assertFalse("Should not leak raw 42501 to users", profileErr.contains("42501"))
    }

    @Test
    fun reportStatus_includesGatewayIdInEdgePayloadAndRestFallback() = runTest {
        val capturedBodies = mutableListOf<String>()
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val bodyStr = Buffer().also { req.body?.writeTo(it) }.readUtf8()
            capturedBodies.add("$url|$bodyStr")
            val responseJson = if (url.contains("/functions/v1/")) {
                """{"service":"otp-sms-gateway","updated":true}"""
            } else {
                """[{"id":"42"}]"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType()))
                .build()
        }
        val client = SupabaseClient(OkHttpClient.Builder().addInterceptor(interceptor).build())
        val config = GatewayConfig(supabaseUrl = "https://example.supabase.co")

        val edgeRes = client.reportStatus(
            config = config,
            apiKey = "anon-key",
            remoteId = "42",
            remoteStatus = "sent",
            errorMessage = null,
            retryCount = 0,
            simLabel = "شريحة 1",
            sentAtIso = "2026-12-30T10:00:00Z",
            gatewayToken = "secret-gateway-token-1234",
            attemptId = "att-1",
            gatewayId = "gw-device-99"
        )
        assertTrue(edgeRes.isSuccess)
        assertTrue(capturedBodies.first().contains("\"gatewayId\":\"gw-device-99\""))

        val restRes = client.reportStatus(
            config = config.copy(useEdgeFunctionForSubscribers = false),
            apiKey = "anon-key",
            remoteId = "42",
            remoteStatus = "sent",
            errorMessage = null,
            retryCount = 0,
            simLabel = "شريحة 1",
            sentAtIso = "2026-12-30T10:00:00Z",
            gatewayToken = "",
            attemptId = "att-1",
            gatewayId = "gw-device-99"
        )
        assertTrue(restRes.isSuccess)
        assertTrue(capturedBodies.last().contains("\"gateway_id\":\"gw-device-99\""))
    }

    @Test
    fun runCycle_doesNotClaimRewardRequestsWhenSendSmsOrSimUnavailable() = runTest {
        val rewardCalls = AtomicInteger(0)
        val otpCalls = AtomicInteger(0)
        val interceptor = Interceptor { chain ->
            val url = chain.request().url.toString()
            when {
                url.contains("reward-sms-gateway") -> {
                    rewardCalls.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"requests":[]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
                else -> {
                    otpCalls.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"requests":[]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
        }
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        prefs.updateConnectionSettings(
            supabaseUrl = "https://example.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 1,
            smsTemplate = "",
            autoStartOnBoot = true
        )
        prefs.updateRewardGatewaySettings(enabled = true, functionName = "reward-sms-gateway")

        val fakeSecrets = object : SecretStorage {
            override fun saveSupabaseApiKey(apiKey: String) {}
            override fun getSupabaseApiKey(): String = "anon-key"
            override fun hasApiKey(): Boolean = true
            override fun clearApiKey() {}
            override fun saveGatewayFunctionToken(token: String) {}
            override fun getGatewayFunctionToken(): String = "otp-secret-token-123456"
            override fun hasGatewayFunctionToken(): Boolean = true
            override fun clearGatewayFunctionToken() {}
            override fun saveRewardGatewayToken(token: String) {}
            override fun getRewardGatewayToken(): String = "reward-secret-token-123456"
            override fun hasRewardGatewayToken(): Boolean = true
            override fun clearRewardGatewayToken() {}
        }

        val dispatcherNoPerm = object : SmsDispatcher {
            override fun hasSendSmsPermission(): Boolean = false
            override fun sendSms(
                localMessageId: String,
                destinationE164: String,
                body: String,
                subscriptionId: Int,
                attemptId: String
            ): ImmediateDispatchResult = ImmediateDispatchResult.DispatchedToModem
        }

        val engineNoPerm = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = fakeSecrets,
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = dispatcherNoPerm,
            simCardManager = SimCardManager(app),
            readinessProvider = ReadinessProvider {
                DeviceReadinessState(
                    isOnline = true,
                    hasSendSmsPermission = false,
                    hasActiveSim = true
                )
            },
            rewardGatewayClient = RewardSmsGatewayClient(okHttp)
        )
        engineNoPerm.runCycle()
        assertEquals(0, otpCalls.get())
        assertEquals(0, rewardCalls.get())

        val dispatcherWithPerm = object : SmsDispatcher {
            override fun hasSendSmsPermission(): Boolean = true
            override fun sendSms(
                localMessageId: String,
                destinationE164: String,
                body: String,
                subscriptionId: Int,
                attemptId: String
            ): ImmediateDispatchResult = ImmediateDispatchResult.DispatchedToModem
        }
        val engineNoSim = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = fakeSecrets,
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = dispatcherWithPerm,
            simCardManager = SimCardManager(app),
            readinessProvider = ReadinessProvider {
                DeviceReadinessState(
                    isOnline = true,
                    hasSendSmsPermission = true,
                    hasActiveSim = false
                )
            },
            rewardGatewayClient = RewardSmsGatewayClient(okHttp)
        )
        engineNoSim.runCycle()
        assertEquals(0, otpCalls.get())
        assertEquals(0, rewardCalls.get())
    }

    @Test
    fun runCycle_recordsRewardErrorWithoutErasingOtpChannel() = runTest {
        val interceptor = Interceptor { chain ->
            val url = chain.request().url.toString()
            if (url.contains("reward-sms-gateway")) {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(500)
                    .message("ERR")
                    .body("""{"code":"GATEWAY_TOKEN_NOT_CONFIGURED","message":"Missing"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"service":"otp-sms-gateway","requests":[]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        prefs.updateConnectionSettings(
            supabaseUrl = "https://example.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 3,
            maxRetries = 1,
            smsTemplate = "",
            autoStartOnBoot = true
        )
        prefs.updateRewardGatewaySettings(enabled = true, functionName = "reward-sms-gateway")

        val fakeSecrets = object : SecretStorage {
            override fun saveSupabaseApiKey(apiKey: String) {}
            override fun getSupabaseApiKey(): String = "anon-key"
            override fun hasApiKey(): Boolean = true
            override fun clearApiKey() {}
            override fun saveGatewayFunctionToken(token: String) {}
            override fun getGatewayFunctionToken(): String = "otp-secret-token-123456"
            override fun hasGatewayFunctionToken(): Boolean = true
            override fun clearGatewayFunctionToken() {}
            override fun saveRewardGatewayToken(token: String) {}
            override fun getRewardGatewayToken(): String = "reward-secret-token-123456"
            override fun hasRewardGatewayToken(): Boolean = true
            override fun clearRewardGatewayToken() {}
        }

        val engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = fakeSecrets,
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
            simCardManager = SimCardManager(app),
            readinessProvider = ReadinessProvider { DeviceReadinessState(isOnline = true, hasActiveSim = true) },
            rewardGatewayClient = RewardSmsGatewayClient(okHttp)
        )

        val summary = engine.runCycle()
        assertEquals("otp-sms-gateway", summary.otpChannel)
        assertNotNull(summary.error)
        val saved = prefs.configFlow.first()
        assertEquals("otp-sms-gateway", saved.lastOtpChannel)
        assertNotNull(saved.lastSyncError)
    }

    @Test
    fun alertNotification_postsAndClearsOnServiceResume() {
        val nm = app.getSystemService(NotificationManager::class.java)
        val shadowNm = Shadows.shadowOf(nm)

        OtpGatewayService.postAlertNotification(
            context = app,
            title = "توقفت بوابة رموز التحقق مؤقتاً",
            body = "تم الوصول إلى حد Android 15/16."
        )
        assertNotNull(shadowNm.getNotification(OtpGatewayService.ALERT_NOTIFICATION_ID))

        OtpGatewayService.clearAlertNotification(app)
        assertNull(shadowNm.getNotification(OtpGatewayService.ALERT_NOTIFICATION_ID))
    }

    @Test
    fun deviceReadinessChecker_doesNotTreatUnknownSimAsReadyWhenReadPhoneStateGranted() {
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE)
        Shadows.shadowOf(app.packageManager)
            .setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        val tm = app.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        Shadows.shadowOf(tm).setSimState(TelephonyManager.SIM_STATE_UNKNOWN)

        val checker = DeviceReadinessChecker(app)
        val state = checker.check()
        assertFalse(state.hasActiveSim)
        assertFalse(state.canDispatchSms)
    }

    @Test
    fun readyMessageCatalog_rendersConditionalMustacheBlocksAndDoubleBracesCleanly() {
        val templateBody = "⚠️ نحيطك علمًا بانتهاء صلاحية اشتراكك{{?PLAN_NAME}} في باقة ({{PLAN_NAME}}){{/PLAN_NAME}}.\n📅 تاريخ الانتهاء: {{END_DATE}}"
        val template = ReadyMessageTemplate(
            id = "SUB_EXPIRED",
            name = "انتهاء الاشتراك",
            category = ReadyTemplateCategory.SUBSCRIPTIONS,
            body = templateBody,
            requiredVars = listOf("END_DATE"),
            optionalVars = listOf("PLAN_NAME")
        )

        // Placeholder extraction must NOT leak ?PLAN_NAME or /PLAN_NAME
        assertEquals(listOf("PLAN_NAME", "END_DATE"), ReadyMessageCatalog.extractPlaceholders(templateBody))

        // With optional PLAN_NAME provided
        val withPlan = ReadyMessageCatalog.renderAndValidate(
            template = template,
            values = mapOf("PLAN_NAME" to "الشهريه", "END_DATE" to "2027/01/20")
        )
        assertTrue(withPlan.isValidForSend)
        assertEquals(
            "⚠️ نحيطك علمًا بانتهاء صلاحية اشتراكك في باقة (الشهريه).\n📅 تاريخ الانتهاء: 2027/01/20",
            withPlan.renderedText
        )
        assertTrue(findUnprocessedPlaceholders(withPlan.renderedText).isEmpty())

        // Without optional PLAN_NAME (block omitted cleanly)
        val withoutPlan = ReadyMessageCatalog.renderAndValidate(
            template = template,
            values = mapOf("END_DATE" to "2027/01/20")
        )
        assertTrue(withoutPlan.isValidForSend)
        assertEquals(
            "⚠️ نحيطك علمًا بانتهاء صلاحية اشتراكك.\n📅 تاريخ الانتهاء: 2027/01/20",
            withoutPlan.renderedText
        )
        assertTrue(findUnprocessedPlaceholders(withoutPlan.renderedText).isEmpty())
    }

    @Test
    fun buildMessageBody_replacesDoubleBraceOtpAndExpiryWithoutOuterBraces() {
        val rendered = PhoneNumberNormalizer.buildMessageBody(
            template = "",
            otpCode = "482910",
            customMessage = "رمز التحقق الخاص بك هو {{OTP_CODE}} وصالح لمدة {{EXPIRY_MINUTES}} دقائق",
            expiryMinutes = "5"
        )
        assertEquals("رمز التحقق الخاص بك هو 482910 وصالح لمدة 5 دقائق", rendered)
        assertFalse(rendered.contains("{"))
        assertFalse(rendered.contains("}"))
    }
}
