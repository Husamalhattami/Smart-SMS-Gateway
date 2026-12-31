package com.example

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.CampaignCategory
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.OptOutEntity
import com.example.data.local.SecretStorage
import com.example.data.local.SupabaseKeySecurity
import com.example.data.remote.SubscriberInfo
import com.example.data.remote.SubscriptionStatus
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.ui.CampaignAudience
import com.example.ui.ExpiryWindowFilter
import com.example.ui.SubscriberStatusFilter
import com.example.ui.SubscribersViewModel
import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import org.robolectric.shadows.ShadowSmsManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private class TestSecretStorage(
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

private class ThreeTableMockInterceptor(
    private val profilesJson: () -> String = { "[]" },
    private val subscriptionsJson: () -> String = { "[]" },
    private val plansJson: () -> String = { "[]" },
    private val optOutsCodeAndJson: () -> Pair<Int, String> = { 404 to """{"code":"PGRST205","message":"table not found"}""" },
    private val dispatchesHandler: (method: String, body: String) -> Pair<Int, String> = { _, _ -> 404 to """{"code":"PGRST205"}""" },
    private val forcedErrorForTable: Map<String, Pair<Int, String>> = emptyMap()
) : Interceptor {
    val recordedRequests = mutableListOf<Pair<String, String>>() // method to path

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val path = req.url.encodedPath
        val method = req.method
        recordedRequests.add(method to path)

        for ((tbl, errPair) in forcedErrorForTable) {
            if (path.endsWith("/$tbl")) {
                return buildResponse(req, errPair.first, errPair.second)
            }
        }

        val (code, body) = when {
            path.endsWith("/profiles") -> 200 to profilesJson()
            path.endsWith("/subscriptions") -> 200 to subscriptionsJson()
            path.endsWith("/subscription_plans") -> 200 to plansJson()
            path.endsWith("/sms_opt_outs") -> optOutsCodeAndJson()
            path.endsWith("/sms_campaign_dispatches") -> {
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                dispatchesHandler(method, buf.readUtf8())
            }
            else -> 404 to """{"code":"PGRST205","message":"Could not find the table"}"""
        }

        return buildResponse(req, code, body)
    }

    private fun buildResponse(req: okhttp3.Request, code: Int, body: String): Response {
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubscribersAndCampaignsRobolectricTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences
    private lateinit var engine: OtpGatewayEngine
    private val fakeClock = AtomicLong(1_750_000_000_000L)
    private lateinit var interceptor: ThreeTableMockInterceptor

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

        interceptor = ThreeTableMockInterceptor()
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val supabaseClient = SupabaseClient(okHttp)

        engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = TestSecretStorage("valid-key"),
            supabaseClient = supabaseClient,
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            campaignDao = db.campaignDao(),
            optOutDao = db.optOutDao(),
            clock = { fakeClock.get() },
            batchPaceDelayMs = 0L
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `default preferences target profiles, subscriptions, subscription_plans and display_name`() = runTest {
        val defaultCfg = GatewayConfig()
        assertEquals("profiles", defaultCfg.profilesTableName)
        assertEquals("subscriptions", defaultCfg.subscriptionsTableName)
        assertEquals("subscription_plans", defaultCfg.plansTableName)
        assertEquals("display_name", defaultCfg.subNameColumn)
        assertEquals("get-subscribers", defaultCfg.edgeFunctionName)
        assertTrue(defaultCfg.useEdgeFunctionForSubscribers)

        val stored = prefs.configFlow.first()
        assertEquals("profiles", stored.profilesTableName)
        assertEquals("subscriptions", stored.subscriptionsTableName)
        assertEquals("subscription_plans", stored.plansTableName)
        assertEquals("display_name", stored.subNameColumn)
        assertEquals("get-subscribers", stored.edgeFunctionName)
        assertTrue(stored.useEdgeFunctionForSubscribers)
    }

    @Test
    fun `fetchSubscribers defaults to secure Edge Function POST and never hits rest profiles`() = runTest {
        var capturedHeaderToken: String? = null
        var capturedBody = ""
        val recordedPaths = mutableListOf<String>()

        val edgeInterceptor = Interceptor { chain ->
            val req = chain.request()
            recordedPaths.add("${req.method} ${req.url.encodedPath}")
            capturedHeaderToken = req.header("x-gateway-token")
            val buf = okio.Buffer()
            req.body?.writeTo(buf)
            capturedBody = buf.readUtf8()

            val responseJson = """
                {
                  "profiles": [
                    { "id": "u1", "display_name": "أحمد علي", "phone": "771112233", "phone_verified": true },
                    { "id": "u2", "display_name": "خالد سالم", "phone": "733445566" }
                  ],
                  "subscriptions": [
                    { "id": "s1", "user_id": "u1", "plan_id": "p1", "status": "active", "starts_at": "2026-01-01T00:00:00Z", "ends_at": "2027-01-01T00:00:00Z" }
                  ],
                  "plans": [
                    { "id": "p1", "name": "الذهبية" }
                  ],
                  "remoteOptOuts": ["+967733445566"],
                  "crossDeviceCoordinatorReady": true
                }
            """.trimIndent()

            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType()))
                .build()
        }

        val client = SupabaseClient(OkHttpClient.Builder().addInterceptor(edgeInterceptor).build())
        val config = GatewayConfig(supabaseUrl = "https://worker-app.supabase.co")

        val res = client.fetchSubscribers(
            config = config,
            apiKey = "anon-public-key",
            gatewayToken = "gw-secret-token-987654321"
        )

        assertTrue("Expected Edge Function fetch success, got ${res.exceptionOrNull()}", res.isSuccess)
        assertEquals(listOf("POST /functions/v1/get-subscribers"), recordedPaths)
        assertTrue(recordedPaths.none { it.contains("/rest/v1/profiles") })
        assertEquals("gw-secret-token-987654321", capturedHeaderToken)
        assertTrue(capturedBody.contains("\"action\":\"list\""))

        val fetch = res.getOrThrow()
        assertEquals(2, fetch.subscribers.size)
        assertTrue(fetch.crossDeviceCoordinatorReady)
        val u1 = fetch.subscribers.first { it.id == "u1" }
        assertEquals("أحمد علي", u1.name)
        assertEquals("الذهبية", u1.planName)
        assertTrue(u1.canReceiveSms)
        val u2 = fetch.subscribers.first { it.id == "u2" }
        assertTrue(u2.remoteOptOut)
        assertFalse(u2.canReceiveSms)
    }

    @Test
    fun `service_role key is strictly detected and rejected inside Android app`() = runTest {
        val header = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
        val serviceRolePayload = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"iss":"supabase","role":"service_role"}""".toByteArray())
        val anonPayload = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"iss":"supabase","role":"anon"}""".toByteArray())

        val mockServiceJwt = "$header.$serviceRolePayload.sig"
        val mockAnonJwt = "$header.$anonPayload.sig"

        assertTrue(SupabaseKeySecurity.isServiceRoleKey(mockServiceJwt))
        assertTrue(SupabaseKeySecurity.isServiceRoleKey("sb_secret_abc123"))
        assertFalse(SupabaseKeySecurity.isServiceRoleKey(mockAnonJwt))

        val client = SupabaseClient()
        val cfg = GatewayConfig(supabaseUrl = "https://worker-app.supabase.co")

        val subRes = client.fetchSubscribers(cfg, mockServiceJwt, "gw-token-1234567890")
        assertTrue(subRes.isFailure)
        assertTrue(subRes.exceptionOrNull()?.message.orEmpty().contains("service_role"))

        val tokenRes = client.fetchSubscribers(cfg, mockAnonJwt, mockServiceJwt)
        assertTrue(tokenRes.isFailure)
        assertTrue(tokenRes.exceptionOrNull()?.message.orEmpty().contains("service_role"))

        val otpRes = client.fetchPendingRequests(cfg, mockServiceJwt)
        assertTrue(otpRes.isFailure)
        assertTrue(otpRes.exceptionOrNull()?.message.orEmpty().contains("service_role"))
    }

    @Test
    fun `error mapping gives clean Arabic guidance without exposing raw 42501 or HTTP codes`() {
        val client = SupabaseClient()
        val permErr = client.mapHttpError(
            401,
            """{"code":"42501","message":"permission denied for table profiles","hint":"GRANT SELECT ON public.profiles TO anon;"}""",
            "profiles"
        )
        assertFalse("Should NOT expose raw 42501 in '$permErr'", permErr.contains("42501"))
        assertFalse("Should NOT expose SQL hint in '$permErr'", permErr.contains("GRANT SELECT"))
        assertTrue("Expected subscribers permission guidance in '$permErr'", permErr.contains("بيانات المشتركين"))
        assertFalse("Should NOT claim invalid API key for 42501", permErr.contains("مفتاح API غير صحيح"))

        val notDeployed = client.mapEdgeFunctionError(404, """{"code":"NOT_FOUND"}""", "get-subscribers")
        assertTrue(notDeployed.contains("get-subscribers"))
        assertFalse(notDeployed.contains("404"))

        val badToken = client.mapEdgeFunctionError(401, """{"code":"INVALID_GATEWAY_TOKEN"}""", "get-subscribers")
        assertTrue(badToken.contains("SMS_GATEWAY_TOKEN"))
        assertFalse(badToken.contains("401"))

        val missingSecret = client.mapEdgeFunctionError(500, """{"code":"GATEWAY_TOKEN_NOT_CONFIGURED"}""", "get-subscribers")
        assertTrue(missingSecret.contains("إعدادات رمز البوابة"))
        assertFalse(missingSecret.contains("500"))
    }

    @Test
    fun `fetchSubscribers joins 3 real tables, uses display_name, deduplicates multiple subscriptions, and never uses email as phone`() = runTest {
        val now = System.currentTimeMillis()
        val dayMs = TimeUnit.DAYS.toMillis(1)
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val startIso = isoFmt.format(Date(now - 60 * dayMs))
        val oldExpiredEnd = isoFmt.format(Date(now - 15 * dayMs))
        val activeEnd = isoFmt.format(Date(now + 28 * dayMs))
        val expiringEnd = isoFmt.format(Date(now + 4 * dayMs))
        val futureCancelledEnd = isoFmt.format(Date(now + 90 * dayMs))

        val profilesJson = """
            [
              { "id": "u1", "display_name": "أحمد علي", "phone": "771112233", "phone_verified": true },
              { "id": "u2", "display_name": "سالم محمد", "email": "salem773344556@gmail.com" },
              { "id": "u3", "display_name": "فهد صالح", "phone": "711223344", "phone_verified": false },
              { "id": "u4", "display_name": "ماجد يحيى", "phone": "+967733556677" }
            ]
        """.trimIndent()

        val plansJson = """
            [
              { "id": "p-basic", "name": "الباقة الأساسية" },
              { "id": "p-gold", "name": "الباقة الذهبية" }
            ]
        """.trimIndent()

        val subscriptionsJson = """
            [
              { "id": "sub-1-old", "user_id": "u1", "plan_id": "p-basic", "status": "expired", "starts_at": "$startIso", "ends_at": "$oldExpiredEnd" },
              { "id": "sub-1-active", "user_id": "u1", "plan_id": "p-gold", "status": "active", "starts_at": "$startIso", "ends_at": "$activeEnd" },
              { "id": "sub-2-cancel", "user_id": "u2", "plan_id": "p-gold", "status": "cancelled", "starts_at": "$startIso", "ends_at": "$futureCancelledEnd" },
              { "id": "sub-2-expiring", "user_id": "u2", "plan_id": "p-basic", "status": "active", "starts_at": "$startIso", "ends_at": "$expiringEnd" },
              { "id": "sub-3-expired", "user_id": "u3", "plan_id": "p-basic", "status": "expired", "starts_at": "$startIso", "ends_at": "$oldExpiredEnd" }
            ]
        """.trimIndent()

        val mockInterceptor = ThreeTableMockInterceptor(
            profilesJson = { profilesJson },
            subscriptionsJson = { subscriptionsJson },
            plansJson = { plansJson },
            optOutsCodeAndJson = { 200 to """[{"phone_normalized":"+967733556677"}]""" },
            dispatchesHandler = { _, _ -> 200 to "[]" }
        )

        val client = SupabaseClient(OkHttpClient.Builder().addInterceptor(mockInterceptor).build())
        val config = GatewayConfig(
            supabaseUrl = "https://worker-app.supabase.co",
            useEdgeFunctionForSubscribers = false
        )

        val result = client.fetchSubscribers(config, "anon-key", nowMillis = now)
        assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
        val fetch = result.getOrThrow()

        // Must NEVER query legacy "subscribers" table
        assertTrue(mockInterceptor.recordedRequests.none { it.second.endsWith("/subscribers") })
        // Core queries must be strictly GET
        assertTrue(mockInterceptor.recordedRequests.all { it.first == "GET" })
        assertTrue(fetch.crossDeviceCoordinatorReady)
        assertEquals(4, fetch.profilesCount)
        assertEquals(5, fetch.subscriptionsCount)
        assertEquals(2, fetch.plansCount)

        // Each profile appears strictly ONCE
        assertEquals(4, fetch.subscribers.size)

        // u1: picked active gold plan over old expired basic plan
        val u1 = fetch.subscribers.first { it.id == "u1" }
        assertEquals("أحمد علي", u1.name)
        assertEquals("+967771112233", u1.phoneNormalized)
        assertEquals("الباقة الذهبية", u1.planName)
        assertEquals(SubscriptionStatus.ACTIVE, u1.status)
        assertEquals(2, u1.subscriptionCount)
        assertTrue(u1.canReceiveSms)

        // u2: email MUST NOT be treated as phone; expiring active sub MUST beat cancelled future sub!
        val u2 = fetch.subscribers.first { it.id == "u2" }
        assertEquals("سالم محمد", u2.name)
        assertNull(u2.phoneNormalized)
        assertFalse(u2.canReceiveSms)
        assertEquals("الباقة الأساسية", u2.planName)
        assertEquals(SubscriptionStatus.EXPIRING_SOON, u2.status)
        assertEquals(2, u2.subscriptionCount)

        // u3: unverified phone MUST be blocked from SMS
        val u3 = fetch.subscribers.first { it.id == "u3" }
        assertEquals("+967711223344", u3.phoneNormalized)
        assertFalse(u3.phoneVerified)
        assertFalse(u3.canReceiveSms)
        assertEquals(SubscriptionStatus.EXPIRED, u3.status)

        // u4: no subscription row & opted out via remote sms_opt_outs table
        val u4 = fetch.subscribers.first { it.id == "u4" }
        assertEquals(SubscriptionStatus.NO_SUBSCRIPTION, u4.status)
        assertTrue(u4.remoteOptOut)
        assertFalse(u4.canReceiveSms)
    }

    @Test
    fun `phone normalizer strictly rejects emails containing digits`() {
        val emailRes = PhoneNumberNormalizer.normalize("user771234567@gmail.com")
        assertTrue(emailRes is PhoneNormalizationResult.Invalid)

        val alphaRes = PhoneNumberNormalizer.normalize("abc771234567")
        assertTrue(alphaRes is PhoneNormalizationResult.Invalid)

        val client = SupabaseClient()
        val cfgErr = client.validateSubscribersConfig(
            GatewayConfig(
                supabaseUrl = "https://worker-app.supabase.co",
                subPhoneColumn = "email"
            )
        )
        assertNotNull(cfgErr)
    }

    @Test
    fun `supabase client reports clear Arabic errors for 400, 401, 403, and 404 without leaking raw DB codes`() = runTest {
        val cases = listOf(
            Triple(400, """{"code":"42703","message":"column foo does not exist"}""", "تعذر معالجة"),
            Triple(401, """{"message":"Invalid API key"}""", "صلاحية الاتصال"),
            Triple(403, """{"code":"42501","message":"permission denied"}""", "صلاحية"),
            Triple(404, """{"code":"PGRST205","message":"table not found"}""", "غير متاحة")
        )

        for ((code, body, expectedArabicHint) in cases) {
            val errInterceptor = ThreeTableMockInterceptor(
                forcedErrorForTable = mapOf("subscriptions" to (code to body))
            )
            val client = SupabaseClient(OkHttpClient.Builder().addInterceptor(errInterceptor).build())
            val res = client.fetchSubscribers(
                GatewayConfig(
                    supabaseUrl = "https://worker-app.supabase.co",
                    useEdgeFunctionForSubscribers = false
                ),
                "key"
            )
            assertTrue(res.isFailure)
            val msg = res.exceptionOrNull()?.message.orEmpty()
            assertTrue("Expected '$expectedArabicHint' in '$msg'", msg.contains(expectedArabicHint))
            assertFalse("Raw 42703 must not leak in '$msg'", msg.contains("42703"))
            assertFalse("Raw 42501 must not leak in '$msg'", msg.contains("42501"))
            assertFalse("Raw PGRST205 must not leak in '$msg'", msg.contains("PGRST205"))
        }
    }

    @Test
    fun `campaign blocks unverified phones, emails, opted-out users, and honors cross-device atomic claims`() = runTest {
        // Pretend Supabase already has an opt-out for +967772222222 and already claimed +967774444444 on another device
        val claimedPhones = mutableSetOf("+967774444444")
        val coordInterceptor = ThreeTableMockInterceptor(
            optOutsCodeAndJson = { 200 to """[{"phone_normalized":"+967772222222"}]""" },
            dispatchesHandler = { method, body ->
                if (method == "POST") {
                    val match = Regex("\"phone_normalized\"\\s*:\\s*\"([^\"]+)\"").find(body)
                    val phone = match?.groupValues?.get(1).orEmpty()
                    if (claimedPhones.add(phone)) {
                        201 to """[{"phone_normalized":"$phone"}]"""
                    } else {
                        200 to "[]" // already claimed by another device
                    }
                } else {
                    200 to "[]"
                }
            }
        )

        val coordEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = TestSecretStorage("valid-key"),
            supabaseClient = SupabaseClient(OkHttpClient.Builder().addInterceptor(coordInterceptor).build()),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            campaignDao = db.campaignDao(),
            optOutDao = db.optOutDao(),
            clock = { fakeClock.get() },
            batchPaceDelayMs = 0L
        )

        prefs.updateConnectionSettings(
            supabaseUrl = "https://worker-app.supabase.co",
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
        prefs.updateSubscribersSettings(
            profilesTableName = "profiles",
            subscriptionsTableName = "subscriptions",
            plansTableName = "subscription_plans",
            nameColumn = "display_name",
            phoneColumn = "phone",
            planColumn = "name",
            startDateColumn = "starts_at",
            endDateColumn = "ends_at",
            statusColumn = "status",
            optOutColumn = "marketing_opt_out",
            renewalTemplate = GatewayConfig.DEFAULT_RENEWAL_TEMPLATE,
            edgeFunctionName = "get-subscribers",
            useEdgeFunctionForSubscribers = false
        )

        val subscribers = listOf(
            // Valid & confirmed -> SHOULD SEND
            SubscriberInfo(
                id = "s1", name = "طارق", phoneRaw = "771111111", phoneNormalized = "+967771111111",
                planName = "الذهبية", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = 5,
                status = SubscriptionStatus.EXPIRING_SOON, phoneVerified = true, phoneVerificationKnown = true
            ),
            // Remotely opted out via sms_opt_outs -> MUST SKIP
            SubscriberInfo(
                id = "s2", name = "سعيد", phoneRaw = "772222222", phoneNormalized = "+967772222222",
                planName = "أساسي", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = 10,
                status = SubscriptionStatus.EXPIRING_SOON
            ),
            // Email disguised as phone -> MUST SKIP
            SubscriberInfo(
                id = "s3", name = "بريد", phoneRaw = "test773333333@gmail.com", phoneNormalized = null,
                planName = "أساسي", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = 10,
                status = SubscriptionStatus.ACTIVE
            ),
            // Already claimed on another device -> MUST SKIP
            SubscriberInfo(
                id = "s4", name = "جهاز آخر", phoneRaw = "774444444", phoneNormalized = "+967774444444",
                planName = "أساسي", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = 10,
                status = SubscriptionStatus.ACTIVE
            ),
            // Explicitly unverified phone -> MUST SKIP
            SubscriberInfo(
                id = "s5", name = "غير مؤكد", phoneRaw = "775555555", phoneNormalized = "+967775555555",
                planName = "أساسي", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = 10,
                status = SubscriptionStatus.ACTIVE, phoneVerified = false, phoneVerificationKnown = true
            )
        )

        val res = coordEngine.enqueueAndDispatchCampaign(
            title = "عرض موحد",
            category = CampaignCategory.OFFER,
            messageTemplate = "مرحباً {name}، عرض خاص على {plan}",
            targetAudienceLabel = CampaignAudience.ALL.labelArabic,
            subscribers = subscribers,
            respectOptOut = true,
            customCampaignKey = "offer-2026"
        )

        assertTrue(res.isSuccess)
        val summary = res.getOrThrow()
        assertEquals("camp-offer-2026", summary.campaignId)
        assertEquals(1, summary.queuedCount)
        assertEquals(1, summary.skippedOptOutCount)
        assertEquals(3, summary.skippedInvalidOrDuplicateCount)
        assertEquals(1, summary.dispatchedNowCount)
        assertTrue(summary.usedCrossDeviceLock)

        val shadowSms: ShadowSmsManager = shadowSmsManagerForSub(context)
        val lastSent = shadowSms.lastSentTextMessageParams
        assertNotNull(lastSent)
        assertEquals("+967771111111", lastSent.destinationAddress)

        // Simulate delivery broadcast
        val msg = db.otpMessageDao().observeMessagesByCampaign(summary.campaignId).first().first()
        coordEngine.handleSentBroadcast(
            messageId = msg.id,
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true
        )
        assertEquals(1, db.campaignDao().observeCampaignSummaries().first().first().sentCount)
        prefs.updateSubscribersSettings(
            profilesTableName = "profiles",
            subscriptionsTableName = "subscriptions",
            plansTableName = "subscription_plans",
            nameColumn = "display_name",
            phoneColumn = "phone",
            planColumn = "name",
            startDateColumn = "starts_at",
            endDateColumn = "ends_at",
            statusColumn = "status",
            optOutColumn = "marketing_opt_out",
            renewalTemplate = GatewayConfig.DEFAULT_RENEWAL_TEMPLATE,
            edgeFunctionName = "get-subscribers",
            useEdgeFunctionForSubscribers = true
        )
    }

    @Test
    fun `filterSubscribers supports name, phone, status, and 3-7-15 day expiry windows`() {
        val list = listOf(
            SubscriberInfo(
                id = "1", name = "عمر الحميري", phoneRaw = "770001111", phoneNormalized = "+967770001111",
                planName = "سنوي", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = 2,
                status = SubscriptionStatus.EXPIRING_SOON
            ),
            SubscriberInfo(
                id = "2", name = "خالد عبده", phoneRaw = "770002222", phoneNormalized = "+967770002222",
                planName = "شهري", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = 6,
                status = SubscriptionStatus.EXPIRING_SOON
            ),
            SubscriberInfo(
                id = "3", name = "نايف سعيد", phoneRaw = "770003333", phoneNormalized = "+967770003333",
                planName = "سنوي", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = 40,
                status = SubscriptionStatus.ACTIVE
            ),
            SubscriberInfo(
                id = "4", name = "ياسر عبدالله", phoneRaw = "770004444", phoneNormalized = "+967770004444",
                planName = "شهري", startDateMillis = null, endDateMillis = null,
                startDateFormatted = "-", endDateFormatted = "-", daysRemaining = -2,
                status = SubscriptionStatus.EXPIRED
            )
        )

        assertEquals(
            listOf("1"),
            SubscribersViewModel.filterSubscribers(list, SubscriberStatusFilter.ALL, ExpiryWindowFilter.DAYS_3, "").map { it.id }
        )
        assertEquals(
            listOf("1", "2"),
            SubscribersViewModel.filterSubscribers(list, SubscriberStatusFilter.ALL, ExpiryWindowFilter.DAYS_7, "").map { it.id }
        )
        assertEquals(
            listOf("3"),
            SubscribersViewModel.filterSubscribers(list, SubscriberStatusFilter.ALL, ExpiryWindowFilter.ANY, "770003333").map { it.id }
        )
        assertEquals(
            listOf("4"),
            SubscribersViewModel.filterSubscribers(list, SubscriberStatusFilter.EXPIRED, ExpiryWindowFilter.ANY, "").map { it.id }
        )
    }

    @Test
    fun `database migration 1 to 2 preserves existing otp rows and creates campaign tables`() {
        val dbName = "migration_test_db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS otp_messages (
                                id TEXT NOT NULL PRIMARY KEY,
                                remoteId TEXT,
                                phoneRaw TEXT NOT NULL,
                                phoneNormalized TEXT NOT NULL,
                                otpCode TEXT NOT NULL,
                                messageBody TEXT NOT NULL,
                                status TEXT NOT NULL,
                                retryCount INTEGER NOT NULL,
                                maxRetries INTEGER NOT NULL,
                                lastError TEXT,
                                simSubscriptionId INTEGER NOT NULL,
                                simLabel TEXT,
                                smsDispatched INTEGER NOT NULL,
                                isTestMessage INTEGER NOT NULL,
                                syncedToSupabase INTEGER NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL,
                                sentAt INTEGER,
                                deliveredAt INTEGER,
                                nextRetryAt INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_otp_messages_remoteId ON otp_messages(remoteId)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_otp_messages_status_nextRetryAt ON otp_messages(status, nextRetryAt)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_otp_messages_createdAt ON otp_messages(createdAt)")
                        db.execSQL(
                            """
                            INSERT INTO otp_messages VALUES (
                                'old-1', 'rem-1', '771234567', '+967771234567', '123456', 'msg',
                                'SENT', 0, 3, NULL, -1, 'SIM 1', 1, 0, 1, 1000, 1005, 1005, NULL, NULL
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        runTest {
            val existing = migratedDb.otpMessageDao().getById("old-1")
            assertNotNull(existing)
            assertEquals("OTP", existing!!.messageType)

            migratedDb.optOutDao().upsert(OptOutEntity("+967771110000", "أحمد"))
            assertEquals(1, migratedDb.optOutDao().observeAll().first().size)
        }
        migratedDb.close()
        context.deleteDatabase(dbName)
    }
}
