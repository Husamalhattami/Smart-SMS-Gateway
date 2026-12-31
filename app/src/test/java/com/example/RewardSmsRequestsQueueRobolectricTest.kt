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
import com.example.data.local.GatewayConfig
import com.example.data.local.GatewayPreferences
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.local.SmsMessageType
import com.example.data.local.SmsSourceQueue
import com.example.data.remote.RewardSmsGatewayClient
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.util.DeviceReadinessState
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
import java.util.concurrent.atomic.AtomicLong

private class QueueSecretStorage(
    private var apiKey: String = "test-anon-key",
    private var fnToken: String = "",
    private var rewardToken: String = "reward-secret-token-1234567890"
) : SecretStorage {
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

private data class QueueCall(
    val method: String,
    val url: String,
    val token: String?,
    val body: String
)

private class DualQueueMockInterceptor : Interceptor {
    var otpPendingJson = "[]"
    var rewardPendingJson = "[]"
    var claimRewardSucceeds = true
    val calls = mutableListOf<QueueCall>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url.toString()
        val method = req.method
        val buf = Buffer()
        req.body?.writeTo(buf)
        val reqBody = buf.readUtf8()
        calls.add(QueueCall(method, url, req.header("x-gateway-token"), reqBody))

        val (code, body) = when {
            url.contains("/functions/v1/reward-sms-gateway") -> {
                when {
                    reqBody.contains("\"action\":\"fetch_pending_rewards\"") -> {
                        200 to """{"requests":$rewardPendingJson}"""
                    }
                    reqBody.contains("\"action\":\"claim_reward_request\"") -> {
                        rewardPendingJson = "[]"
                        200 to """{"claimed":$claimRewardSucceeds}"""
                    }
                    reqBody.contains("\"action\":\"report_reward_status\"") -> {
                        200 to """{"updated":true}"""
                    }
                    else -> 400 to """{"code":"UNKNOWN_ACTION"}"""
                }
            }
            url.contains("/rest/v1/otp_requests") && method == "GET" -> 200 to otpPendingJson
            url.contains("/rest/v1/otp_requests") && method == "PATCH" && url.contains("status=eq.pending") -> {
                otpPendingJson = "[]"
                200 to """[{"id":"1","status":"processing"}]"""
            }
            url.contains("/rest/v1/otp_requests") && method == "PATCH" -> 200 to """[{"id":"1"}]"""
            else -> 404 to """{"code":"NOT_FOUND"}"""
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
class RewardSmsRequestsQueueRobolectricTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var prefs: GatewayPreferences
    private lateinit var interceptor: DualQueueMockInterceptor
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
        interceptor = DualQueueMockInterceptor()
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()

        engine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = QueueSecretStorage(),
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

    private suspend fun configureBothQueues() {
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

    @Test
    fun `otp row id 1 and reward row id 1 do not collide and sync to separate endpoints with expected status casing`() = runTest {
        configureBothQueues()
        interceptor.otpPendingJson = """[{"id":"1","phone":"771111111","otp_code":"112233","message":"رمز التحقق: 112233","status":"pending"}]"""
        interceptor.rewardPendingJson = """
            [{
              "id": "1",
              "request_id": "req-abc-001",
              "phone": "772222222",
              "recipient_name": "سعيد علي",
              "reward_type": "رصيد",
              "reward_value": "1000 ريال",
              "reward_reason": "أفضل أداء",
              "reward_details": "تُستخدم داخل التطبيق",
              "message": "مبروك سعيد علي، تم منحك مكافأة رصيد بقيمة 1000 ريال.",
              "source_app": "smart_worker",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 3
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(2, summary.fetchedCount)
        assertEquals(2, summary.dispatchedCount)

        val otpEntity = db.otpMessageDao().getByRemoteId("1")
        val rewardEntity = db.otpMessageDao().getByRemoteId("reward:1")
        assertNotNull(otpEntity)
        assertNotNull(rewardEntity)
        assertEquals(SmsSourceQueue.OTP_REQUESTS.name, otpEntity!!.sourceQueue)
        assertEquals(SmsSourceQueue.REWARD_SMS_REQUESTS.name, rewardEntity!!.sourceQueue)
        assertEquals(SmsMessageType.REWARD.name, rewardEntity.messageType)
        assertEquals("gw-rwd-req-abc-001", rewardEntity.externalMessageId)

        engine.handleSentBroadcast(otpEntity.id, Activity.RESULT_OK, -1, true)
        engine.handleSentBroadcast(rewardEntity.id, Activity.RESULT_OK, -1, true)

        assertTrue(interceptor.calls.any {
            it.url.contains("/rest/v1/otp_requests") && it.body.contains("\"sent\"")
        })
        assertTrue(interceptor.calls.any {
            it.url.contains("/functions/v1/reward-sms-gateway") &&
                it.token == "reward-secret-token-1234567890" &&
                it.body.contains("\"status\":\"SENT\"") &&
                it.body.contains("\"externalMessageId\":\"gw-rwd-req-abc-001\"") &&
                it.body.contains("\"sentAtIso\"")
        })

        // A RETRY row arriving for an already-SENT authorized reward must NEVER be claimed or re-sent
        interceptor.rewardPendingJson = """
            [{
              "id": "1",
              "request_id": "req-abc-001",
              "phone": "772222222",
              "reward_type": "رصيد",
              "reward_value": "1000 ريال",
              "source_app": "smart_worker",
              "is_authorized": true,
              "status": "RETRY",
              "retry_count": 1,
              "max_retries": 3
            }]
        """.trimIndent()
        val dedupCycle = engine.runCycle()
        assertEquals(0, dedupCycle.fetchedCount)
        assertEquals(0, dedupCycle.dispatchedCount)
    }

    @Test
    fun `reward queue rejects unauthorized request without claiming or reporting remotely`() = runTest {
        configureBothQueues()
        interceptor.rewardPendingJson = """
            [{
              "id": "99",
              "phone": "773333333",
              "recipient_name": "مستخدم",
              "reward_type": "رصيد",
              "reward_value": "5000",
              "source_app": "evil_app",
              "is_authorized": false,
              "status": "PENDING"
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(0, summary.fetchedCount)
        assertEquals(0, summary.dispatchedCount)

        val rejected = db.otpMessageDao().getByRemoteId("reward:99")!!
        assertEquals(OtpStatus.FAILED, rejected.status)
        assertTrue(rejected.syncedToSupabase)
        assertFalse(interceptor.calls.any { it.body.contains("\"claim_reward_request\"") })
        assertFalse(interceptor.calls.any { it.body.contains("\"report_reward_status\"") })
        assertFalse(engine.retryMessage(rejected.id))
    }

    @Test
    fun `reward queue treats missing or null is_authorized as unauthorized (fail-closed)`() = runTest {
        configureBothQueues()
        interceptor.rewardPendingJson = """
            [
              {
                "id": "101",
                "phone": "774444444",
                "reward_type": "رصيد",
                "reward_value": "1000",
                "status": "PENDING"
              },
              {
                "id": "102",
                "phone": "775555555",
                "reward_type": "رصيد",
                "reward_value": "2000",
                "is_authorized": null,
                "status": "PENDING"
              }
            ]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(0, summary.fetchedCount)
        assertEquals(0, summary.dispatchedCount)

        val r101 = db.otpMessageDao().getByRemoteId("reward:101")!!
        val r102 = db.otpMessageDao().getByRemoteId("reward:102")!!
        assertEquals(OtpStatus.FAILED, r101.status)
        assertEquals(OtpStatus.FAILED, r102.status)
        assertTrue(r101.syncedToSupabase)
        assertTrue(r102.syncedToSupabase)
        assertFalse(interceptor.calls.any { it.body.contains("\"claim_reward_request\"") })
        assertFalse(interceptor.calls.any { it.body.contains("\"report_reward_status\"") })
        assertFalse(engine.retryMessage(r101.id))
        assertFalse(engine.retryMessage(r102.id))
    }

    @Test
    fun `reward queue skips row when atomic claim returns claimed false to prevent duplicate send`() = runTest {
        configureBothQueues()
        interceptor.claimRewardSucceeds = false
        interceptor.rewardPendingJson = """
            [{
              "id": "55",
              "request_id": "req-lock-55",
              "phone": "776666666",
              "recipient_name": "سالم",
              "reward_type": "رصيد",
              "reward_value": "500 ريال",
              "source_app": "smart_worker",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 3
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(0, summary.fetchedCount)
        assertEquals(0, summary.dispatchedCount)
        assertNull(db.otpMessageDao().getByRemoteId("reward:55"))
        assertTrue(interceptor.calls.any { it.body.contains("\"claim_reward_request\"") })
        assertFalse(interceptor.calls.any { it.body.contains("\"report_reward_status\"") })
    }

    @Test
    fun `reward queue skips retry-exhausted row even when unseen locally`() = runTest {
        configureBothQueues()
        interceptor.rewardPendingJson = """
            [{
              "id": "77",
              "request_id": "req-exhausted-77",
              "phone": "777777777",
              "reward_type": "رصيد",
              "reward_value": "500 ريال",
              "source_app": "smart_worker",
              "is_authorized": true,
              "status": "RETRY",
              "retry_count": 3,
              "max_retries": 3
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(0, summary.fetchedCount)
        assertEquals(0, summary.dispatchedCount)
        assertNull(db.otpMessageDao().getByRemoteId("reward:77"))
        assertFalse(interceptor.calls.any { it.body.contains("\"claim_reward_request\"") })
        assertFalse(interceptor.calls.any { it.body.contains("\"report_reward_status\"") })
    }

    @Test
    fun `reward gateway client refuses service_role key`() {
        val client = RewardSmsGatewayClient()
        val err = client.validateConfig(
            config = GatewayConfig(supabaseUrl = "https://demo.supabase.co"),
            anonApiKey = "sb_secret_123456",
            rewardToken = "reward-secret-token-1234567890"
        )
        assertNotNull(err)
        assertFalse(err!!.isBlank())
        val errToken = client.validateConfig(
            config = GatewayConfig(supabaseUrl = "https://demo.supabase.co"),
            anonApiKey = "anon-public-key",
            rewardToken = "sb_secret_987654"
        )
        assertNotNull(errToken)
    }

    @Test
    fun `room MIGRATION_2_3 preserves existing OTP rows and adds reward queue columns`() {
        val dbName = "test_migration_2_3.db"
        context.deleteDatabase(dbName)
        val callback = object : SupportSQLiteOpenHelper.Callback(2) {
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
                        nextRetryAt INTEGER,
                        messageType TEXT NOT NULL,
                        campaignId TEXT,
                        recipientName TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_otp_messages_remoteId ON otp_messages (remoteId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_otp_messages_status_nextRetryAt ON otp_messages (status, nextRetryAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_otp_messages_createdAt ON otp_messages (createdAt)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_otp_messages_campaignId_phoneNormalized ON otp_messages (campaignId, phoneNormalized)")
                db.execSQL(
                    """
                    INSERT INTO otp_messages (
                        id, remoteId, phoneRaw, phoneNormalized, otpCode, messageBody, status,
                        retryCount, maxRetries, simSubscriptionId, smsDispatched, isTestMessage,
                        syncedToSupabase, createdAt, updatedAt, messageType
                    ) VALUES (
                        'remote-legacy-1', 'legacy-1', '771234567', '+967771234567', '445566', 'رمزك 445566', 'SENT',
                        0, 3, -1, 1, 0, 1, 1000, 1000, 'OTP'
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS campaigns (
                        id TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL,
                        messageBody TEXT NOT NULL,
                        category TEXT NOT NULL,
                        targetAudienceLabel TEXT NOT NULL,
                        totalRecipients INTEGER NOT NULL,
                        skippedOptOutCount INTEGER NOT NULL,
                        skippedDuplicateOrInvalidCount INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sms_opt_outs (
                        phoneNormalized TEXT NOT NULL PRIMARY KEY,
                        subscriberName TEXT NOT NULL,
                        reason TEXT,
                        optedOutAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
        }

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(callback)
                .build()
        )
        helper.writableDatabase.close()

        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        val cursor = migrated.openHelper.readableDatabase.query("SELECT id, sourceQueue, externalMessageId FROM otp_messages WHERE id = 'remote-legacy-1'")
        assertTrue(cursor.moveToFirst())
        assertEquals("remote-legacy-1", cursor.getString(0))
        assertEquals(SmsSourceQueue.OTP_REQUESTS.name, cursor.getString(1))
        assertTrue(cursor.isNull(2))
        cursor.close()
        migrated.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `accepts SMART_WORKER_ACCOUNT after normalization and rejects empty or blank source_app fail-closed`() = runTest {
        val client = RewardSmsGatewayClient()
        assertTrue(
            "smart_worker_account must be in ALLOWED_SOURCE_APPS",
            "smart_worker_account" in SupabaseClient.ALLOWED_SOURCE_APPS
        )

        val accepted = client.parseRewardRow(
            row = mapOf(
                "id" to "r-acc-1",
                "phone" to "771234567",
                "message" to "مبروك مكافأتك!",
                "source_app" to "  \"SMART_WORKER_ACCOUNT\u200B\"  ",
                "is_authorized" to true
            ),
            defaultMaxRetries = 3
        )!!
        assertTrue("SMART_WORKER_ACCOUNT must be accepted after normalizeSourceApp", accepted.authorized)
        assertTrue(accepted.sourceAllowed)
        assertTrue(accepted.authFlagAllowed)
        assertEquals("SMART_WORKER_ACCOUNT", accepted.sourceApp)

        val missingSource = client.parseRewardRow(
            row = mapOf(
                "id" to "r-miss-1",
                "phone" to "771234567",
                "message" to "مبروك!",
                "is_authorized" to true
            ),
            defaultMaxRetries = 3
        )!!
        assertFalse("Missing source_app must be rejected fail-closed", missingSource.authorized)
        assertFalse(missingSource.sourceAllowed)
        assertTrue(missingSource.authFlagAllowed)

        val blankSource = client.parseRewardRow(
            row = mapOf(
                "id" to "r-blank-1",
                "phone" to "771234567",
                "message" to "مبروك!",
                "source_app" to "   \u200B  ",
                "is_authorized" to true
            ),
            defaultMaxRetries = 3
        )!!
        assertFalse("Blank source_app must be rejected fail-closed", blankSource.authorized)
        assertFalse(blankSource.sourceAllowed)
    }

    @Test
    fun `rejected reward preserves original DB messageBody and reports clear unauthorized cause`() = runTest {
        configureBothQueues()
        interceptor.rewardPendingJson = """
            [
              {
                "id": "rej-src-1",
                "phone": "771234567",
                "recipient_name": "خالد",
                "message": "تهانينا خالد! حصلت على مكافأة شهرية بقيمة 2000 ريال.",
                "source_app": "unknown_app",
                "is_authorized": true,
                "status": "PENDING"
              },
              {
                "id": "rej-auth-2",
                "phone": "772223334",
                "recipient_name": "أحمد",
                "message": "رسالة مكافأة غير مصرحة",
                "source_app": "SMART_WORKER_ACCOUNT",
                "is_authorized": false,
                "status": "PENDING"
              }
            ]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(0, summary.fetchedCount)
        assertEquals(0, summary.dispatchedCount)

        val r1 = db.otpMessageDao().getByRemoteId("reward:rej-src-1")!!
        assertEquals(OtpStatus.FAILED, r1.status)
        assertEquals("تهانينا خالد! حصلت على مكافأة شهرية بقيمة 2000 ريال.", r1.messageBody)
        assertTrue("Expected unauthorized source message: ${r1.lastError}", r1.lastError.orEmpty().contains("مصدر غير مصرح"))
        assertTrue(r1.lastError.orEmpty().contains("unknown_app"))

        val r2 = db.otpMessageDao().getByRemoteId("reward:rej-auth-2")!!
        assertEquals(OtpStatus.FAILED, r2.status)
        assertEquals("رسالة مكافأة غير مصرحة", r2.messageBody)
        assertTrue(r2.lastError.orEmpty().contains("مصدر غير مصرح"))
        assertTrue(r2.lastError.orEmpty().contains("is_authorized=false"))
    }

    @Test
    fun `authorized SMART_WORKER_ACCOUNT reward preserves original DB message text`() = runTest {
        configureBothQueues()
        interceptor.rewardPendingJson = """
            [{
              "id": "ok-swa-1",
              "request_id": "swa-req-1",
              "phone": "771234567",
              "recipient_name": "علي",
              "reward_type": "نقاط",
              "reward_value": "500",
              "message": "نص المكافأة الأصلي من قاعدة البيانات",
              "source_app": "SMART_WORKER_ACCOUNT",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 3
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(1, summary.fetchedCount)
        assertEquals(1, summary.dispatchedCount)

        val saved = db.otpMessageDao().getByRemoteId("reward:ok-swa-1")!!
        assertEquals(OtpStatus.SENDING, saved.status)
        assertEquals("نص المكافأة الأصلي من قاعدة البيانات", saved.messageBody)
    }

    @Test
    fun `reward with email instead of phone is never sent and preserves messageBody with invalid phone reason`() = runTest {
        configureBothQueues()
        interceptor.rewardPendingJson = """
            [{
              "id": "email-1",
              "phone": "worker@example.com",
              "recipient_name": "سالم",
              "message": "مكافأة خاصة لك",
              "source_app": "SMART_WORKER_ACCOUNT",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 3
            }]
        """.trimIndent()

        val summary = engine.runCycle()
        assertEquals(1, summary.fetchedCount)
        assertEquals(0, summary.dispatchedCount)

        val saved = db.otpMessageDao().getByRemoteId("reward:email-1")!!
        assertEquals(OtpStatus.FAILED, saved.status)
        assertEquals("مكافأة خاصة لك", saved.messageBody)
        assertTrue(saved.lastError.orEmpty().contains("رقم هاتف غير صالح"))
        assertTrue(saved.lastError.orEmpty().contains("البريد الإلكتروني"))
    }

    @Test
    fun `reward carrier failure such as GENERIC_FAILURE or LIMIT_EXCEEDED does not auto-retry`() = runTest {
        configureBothQueues()
        interceptor.rewardPendingJson = """
            [{
              "id": "credit-1",
              "phone": "771234567",
              "message": "مبروك المكافأة",
              "source_app": "SMART_WORKER_ACCOUNT",
              "is_authorized": true,
              "status": "PENDING",
              "retry_count": 0,
              "max_retries": 3
            }]
        """.trimIndent()

        engine.runCycle()
        val saved = db.otpMessageDao().getByRemoteId("reward:credit-1")!!
        assertEquals(OtpStatus.SENDING, saved.status)

        engine.handleSentBroadcast(
            messageId = saved.id,
            resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
            errorCode = 111,
            isLastPart = true,
            attemptId = saved.attemptId,
            requireMatchingAttemptId = true
        )

        val failed = db.otpMessageDao().getByRemoteId("reward:credit-1")!!
        assertEquals(OtpStatus.FAILED, failed.status)
        assertEquals(null, failed.nextRetryAt)
        assertTrue("Expected carrier failure label: ${failed.lastError}", failed.lastError.orEmpty().contains("فشل إرسال من شركة الاتصالات"))
        assertTrue(failed.lastError.orEmpty().contains("رصيد"))

        // Next cycle must NOT re-dispatch
        val next = engine.runCycle()
        assertEquals(0, next.dispatchedCount)
    }

    @Test
    fun `reward fetch failure surfaces Supabase connection error cleanly without affecting OTP`() = runTest {
        configureBothQueues()
        val failingOkHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val (code, body) = when {
                url.contains("/functions/v1/reward-sms-gateway") ->
                    503 to """{"code":"DB_DOWN","message":"Service unavailable"}"""
                url.contains("/rest/v1/otp_requests") ->
                    200 to "[]"
                else -> 404 to "{}"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("ERR")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val failEngine = OtpGatewayEngine(
            dao = db.otpMessageDao(),
            preferences = prefs,
            secretStorage = QueueSecretStorage(),
            supabaseClient = SupabaseClient(failingOkHttp),
            smsDispatcher = AndroidSmsDispatcher(context),
            simCardManager = SimCardManager(context),
            readinessProvider = { DeviceReadinessState() },
            rewardGatewayClient = RewardSmsGatewayClient(failingOkHttp),
            clock = { fakeClock.get() },
            batchPaceDelayMs = 0L
        )

        val summary = failEngine.runCycle()
        assertNotNull(summary.error)
        assertTrue("Expected Supabase error wording: ${summary.error}", summary.error!!.contains("Supabase"))
    }
}
