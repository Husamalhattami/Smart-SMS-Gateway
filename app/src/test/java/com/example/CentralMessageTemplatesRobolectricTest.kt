package com.example

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.remote.MessageTemplatesClient
import com.example.data.remote.RewardSmsGatewayClient
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.util.DeviceReadinessState
import kotlinx.coroutines.test.runTest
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
import java.net.UnknownHostException

private class TemplatesTestSecretStorage : SecretStorage {
    override fun saveSupabaseApiKey(apiKey: String) {}
    override fun getSupabaseApiKey(): String = "anon-public-key-test"
    override fun hasApiKey(): Boolean = true
    override fun clearApiKey() {}
    override fun saveGatewayFunctionToken(token: String) {}
    override fun getGatewayFunctionToken(): String = ""
    override fun hasGatewayFunctionToken(): Boolean = false
    override fun clearGatewayFunctionToken() {}
    override fun getRewardGatewayToken(): String = "reward-test-token"
    override fun hasRewardGatewayToken(): Boolean = true
}

@RunWith(RobolectricTestRunner::class)
class CentralMessageTemplatesRobolectricTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences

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
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun jsonResponse(request: okhttp3.Request, code: Int, json: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(json.toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Test
    fun `fetchTemplates parses all approved columns via anon RLS without x-gateway-token and filters inactive`() = runTest {
        var capturedGatewayToken: String? = null
        var capturedApiKey: String? = null
        var capturedUrl: String? = null

        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            capturedGatewayToken = req.header("x-gateway-token")
            capturedApiKey = req.header("apikey")
            capturedUrl = req.url.toString()
            val body = """
                [
                  {
                    "template_key": "otp_login",
                    "title_ar": "رمز الدخول",
                    "category": "auth",
                    "body_template": "رمز التحقق هو {code}",
                    "required_vars": ["code"],
                    "optional_vars": ["name"],
                    "channel": "sms",
                    "is_active": true
                  },
                  {
                    "template_key": "push_alert",
                    "title_ar": "تنبيه تطبيق",
                    "category": "general",
                    "body_template": "تنبيه {details}",
                    "required_vars": ["details"],
                    "optional_vars": [],
                    "channel": "push",
                    "is_active": true
                  },
                  {
                    "template_key": "old_inactive",
                    "title_ar": "معطل",
                    "category": "general",
                    "body_template": "قديم",
                    "required_vars": [],
                    "optional_vars": [],
                    "channel": "sms",
                    "is_active": false
                  }
                ]
            """.trimIndent()
            jsonResponse(req, 200, body)
        }.build()

        val client = MessageTemplatesClient(okHttp)
        val config = GatewayConfig(supabaseUrl = "https://demo-project.supabase.co")
        val result = client.fetchTemplates(config, "anon-key-123")

        assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
        assertNull("Must NOT send hardcoded x-gateway-token", capturedGatewayToken)
        assertEquals("anon-key-123", capturedApiKey)
        assertTrue(capturedUrl.orEmpty().contains("/rest/v1/message_templates"))

        val templates = result.getOrThrow()
        assertEquals(2, templates.size)

        val otp = templates.first { it.templateKey == "otp_login" }
        assertEquals("رمز الدخول", otp.titleAr)
        assertEquals(listOf("code"), otp.requiredVars)
        assertEquals(listOf("name"), otp.optionalVars)
        assertEquals("sms", otp.channel)
        assertTrue(otp.isSmsAllowed)

        val push = templates.first { it.templateKey == "push_alert" }
        assertFalse("push-only template must NOT be allowed over SMS", push.isSmsAllowed)
    }

    @Test
    fun `fetchTemplates retries without is_active when DB column missing`() = runTest {
        val urls = mutableListOf<String>()
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            urls.add(req.url.toString())
            if (urls.size == 1) {
                jsonResponse(req, 400, """{"code":"42703","message":"column message_templates.is_active does not exist"}""")
            } else {
                jsonResponse(
                    req,
                    200,
                    """[{"template_key":"k1","title_ar":"قالب","category":"general","body_template":"مرحباً {name}","required_vars":["name"],"optional_vars":[],"channel":"sms"}]"""
                )
            }
        }.build()

        val res = MessageTemplatesClient(okHttp).fetchTemplates(
            GatewayConfig(supabaseUrl = "https://demo-project.supabase.co"),
            "anon-key"
        )
        assertTrue(res.isSuccess)
        assertEquals(2, urls.size)
        assertTrue(urls[0].contains("is_active"))
        assertFalse(urls[1].contains("is_active"))
        assertEquals(1, res.getOrThrow().size)
    }

    @Test
    fun `isSmsChannel allows only sms compatible channels`() {
        assertTrue(MessageTemplatesClient.isSmsChannel("sms"))
        assertTrue(MessageTemplatesClient.isSmsChannel("SMS"))
        assertTrue(MessageTemplatesClient.isSmsChannel("all"))
        assertTrue(MessageTemplatesClient.isSmsChannel("both"))
        assertTrue(MessageTemplatesClient.isSmsChannel("push,sms"))

        assertFalse(MessageTemplatesClient.isSmsChannel(null))
        assertFalse(MessageTemplatesClient.isSmsChannel(""))
        assertFalse(MessageTemplatesClient.isSmsChannel("push"))
        assertFalse(MessageTemplatesClient.isSmsChannel("email"))
        assertFalse(MessageTemplatesClient.isSmsChannel("whatsapp"))
        assertFalse(MessageTemplatesClient.isSmsChannel("in_app"))
    }

    @Test
    fun `fetchTemplates returns clear Arabic errors for RLS 403, 404, offline, empty, and missing config`() = runTest {
        val cfg = GatewayConfig(supabaseUrl = "https://demo-project.supabase.co")

        val missingUrl = MessageTemplatesClient().fetchTemplates(GatewayConfig(supabaseUrl = ""), "key")
        assertTrue(missingUrl.isFailure)
        assertTrue(missingUrl.exceptionOrNull()!!.message!!.contains("رابط Supabase"))

        val missingKey = MessageTemplatesClient().fetchTemplates(cfg, "")
        assertTrue(missingKey.isFailure)
        assertTrue(missingKey.exceptionOrNull()!!.message!!.contains("anon"))

        val rlsClient = MessageTemplatesClient(OkHttpClient.Builder().addInterceptor { chain ->
            jsonResponse(chain.request(), 403, """{"message":"permission denied"}""")
        }.build())
        val rlsRes = rlsClient.fetchTemplates(cfg, "anon")
        assertTrue(rlsRes.isFailure)
        assertTrue(rlsRes.exceptionOrNull()!!.message!!.contains("RLS"))

        val notFoundClient = MessageTemplatesClient(OkHttpClient.Builder().addInterceptor { chain ->
            jsonResponse(chain.request(), 404, """{"message":"not found"}""")
        }.build())
        val notFoundRes = notFoundClient.fetchTemplates(cfg, "anon")
        assertTrue(notFoundRes.isFailure)
        assertTrue(notFoundRes.exceptionOrNull()!!.message!!.contains("404"))

        val emptyClient = MessageTemplatesClient(OkHttpClient.Builder().addInterceptor { chain ->
            jsonResponse(chain.request(), 200, "[]")
        }.build())
        val emptyRes = emptyClient.fetchTemplates(cfg, "anon")
        assertTrue(emptyRes.isFailure)
        assertTrue(emptyRes.exceptionOrNull()!!.message!!.contains("public.message_templates"))

        val offlineClient = MessageTemplatesClient(OkHttpClient.Builder().addInterceptor {
            throw UnknownHostException("demo-project.supabase.co")
        }.build())
        val offlineRes = offlineClient.fetchTemplates(cfg, "anon")
        assertTrue(offlineRes.isFailure)
        assertTrue(offlineRes.exceptionOrNull()!!.message!!.contains("الإنترنت"))
    }

    @Test
    fun `otp and reward fail closed with zero local fallback when DB message body is missing`() = runTest {
        prefs.updateConnectionSettings(
            supabaseUrl = "https://demo-project.supabase.co",
            tableName = "otp_requests",
            phoneColumn = "phone",
            codeColumn = "otp_code",
            messageColumn = "message",
            statusColumn = "status",
            pollIntervalSeconds = 10,
            maxRetries = 1,
            smsTemplate = "",
            autoStartOnBoot = true
        )
        prefs.updateRewardGatewaySettings(enabled = true, functionName = "reward-sms-gateway")

        var otpFetched = false
        var rewardFetched = false
        val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val reqBody = req.body?.let { b ->
                val buf = okio.Buffer()
                b.writeTo(buf)
                buf.readUtf8()
            }.orEmpty()
            when {
                url.contains("/rest/v1/otp_requests") && req.method == "GET" && !otpFetched -> {
                    otpFetched = true
                    jsonResponse(req, 200, """[{"id":"otp-no-msg","phone":"771111111","otp_code":"482910","status":"pending"}]""")
                }
                url.contains("/rest/v1/otp_requests") && req.method == "PATCH" -> {
                    jsonResponse(req, 200, """[{"id":"otp-no-msg","status":"processing"}]""")
                }
                url.contains("/functions/v1/reward-sms-gateway") && reqBody.contains("fetch_pending_rewards") && !rewardFetched -> {
                    rewardFetched = true
                    jsonResponse(
                        req,
                        200,
                        """{"requests":[{"id":"rwd-no-msg","request_id":"req-no-msg","phone":"772222222","recipient_name":"خالد","reward_type":"نقاط","reward_value":"50","source_app":"smart_worker","is_authorized":true,"status":"PENDING"}]}"""
                    )
                }
                url.contains("/functions/v1/reward-sms-gateway") && reqBody.contains("claim_reward_request") -> {
                    jsonResponse(req, 200, """{"claimed":true}""")
                }
                url.contains("/functions/v1/reward-sms-gateway") && reqBody.contains("report_reward_status") -> {
                    jsonResponse(req, 200, """{"updated":true}""")
                }
                else -> jsonResponse(req, 200, "[]")
            }
        }.build()

        val engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = TemplatesTestSecretStorage(),
            supabaseClient = SupabaseClient(okHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            readinessProvider = { DeviceReadinessState() },
            rewardGatewayClient = RewardSmsGatewayClient(okHttp),
            batchPaceDelayMs = 0L
        )

        val summary = engine.runCycle()
        assertEquals("Must NOT dispatch any SMS without DB message body", 0, summary.dispatchedCount)

        val otpRow = db.otpMessageDao().getByRemoteId("otp-no-msg")
        assertNotNull(otpRow)
        assertEquals(OtpStatus.FAILED, otpRow!!.status)
        assertFalse(otpRow.smsDispatched)
        assertTrue(otpRow.lastError.orEmpty().isNotBlank())

        val rewardRow = db.otpMessageDao().getByRemoteId("reward:rwd-no-msg")
        assertNotNull(rewardRow)
        assertEquals(OtpStatus.FAILED, rewardRow!!.status)
        assertFalse(rewardRow.smsDispatched)
        assertTrue(rewardRow.lastError.orEmpty().isNotBlank())
    }
}
