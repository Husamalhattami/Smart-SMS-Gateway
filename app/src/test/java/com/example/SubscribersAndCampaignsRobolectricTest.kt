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
import com.example.data.local.OtpStatus
import com.example.data.local.SecretStorage
import com.example.data.remote.SubscriberInfo
import com.example.data.remote.SubscriptionDateParser
import com.example.data.remote.SubscriptionStatus
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.ui.CampaignAudience
import com.example.ui.ExpiryWindowFilter
import com.example.ui.SubscriberStatusFilter
import com.example.ui.SubscribersViewModel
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSmsManager
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private class TestSecretStorage(private var key: String = "test-service-key") : SecretStorage {
    override fun saveSupabaseApiKey(apiKey: String) { key = apiKey }
    override fun getSupabaseApiKey(): String = key
    override fun hasApiKey(): Boolean = key.isNotBlank()
    override fun clearApiKey() { key = "" }
}

private class ReadOnlySubscriberInterceptor(
    private val responseJson: () -> String
) : Interceptor {
    val recordedMethods = mutableListOf<String>()
    val recordedUrls = mutableListOf<String>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        recordedMethods.add(req.method)
        recordedUrls.add(req.url.toString())

        val body = if (req.method == "GET") responseJson() else "[]"
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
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
    private lateinit var interceptor: ReadOnlySubscriberInterceptor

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

        interceptor = ReadOnlySubscriberInterceptor { "[]" }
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
    fun `fetchSubscribers performs strictly GET requests and computes statuses and daysRemaining`() = runTest {
        val now = System.currentTimeMillis()
        val dayMs = TimeUnit.DAYS.toMillis(1)
        val isoFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val activeEnd = isoFmt.format(java.util.Date(now + 25 * dayMs))
        val expiringEnd = isoFmt.format(java.util.Date(now + 4 * dayMs))
        val expiredEnd = isoFmt.format(java.util.Date(now - 3 * dayMs))
        val startIso = isoFmt.format(java.util.Date(now - 30 * dayMs))

        val payload = """
            [
              {
                "id": "u1",
                "full_name": "أحمد علي",
                "phone": "771112233",
                "plans": { "name": "الباقة الذهبية" },
                "subscription_start": "$startIso",
                "subscription_end": "$activeEnd",
                "marketing_opt_out": false
              },
              {
                "id": "u2",
                "full_name": "سالم محمد",
                "phone": "+967733445566",
                "plan_name": "الباقة الشهرية",
                "subscription_start": "$startIso",
                "subscription_end": "$expiringEnd",
                "marketing_opt_out": false
              },
              {
                "id": "u3",
                "full_name": "فهد صالح",
                "phone": "711223344",
                "plan_name": "الباقة الأساسية",
                "subscription_start": "$startIso",
                "subscription_end": "$expiredEnd",
                "marketing_opt_out": true
              }
            ]
        """.trimIndent()

        val readOnlyInterceptor = ReadOnlySubscriberInterceptor { payload }
        val client = SupabaseClient(OkHttpClient.Builder().addInterceptor(readOnlyInterceptor).build())
        val config = GatewayConfig(
            supabaseUrl = "https://worker-app.supabase.co",
            subscribersTableName = "subscribers",
            subSelectQuery = "*,plans(name)"
        )

        val result = client.fetchSubscribers(config, "secret-key")
        assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
        val subs = result.getOrThrow()
        assertEquals(3, subs.size)

        // Strictly read-only GET requests
        assertTrue(readOnlyInterceptor.recordedMethods.all { it == "GET" })

        val active = subs.first { it.id == "u1" }
        assertEquals("أحمد علي", active.name)
        assertEquals("+967771112233", active.phoneNormalized)
        assertEquals("الباقة الذهبية", active.planName)
        assertEquals(SubscriptionStatus.ACTIVE, active.status)
        assertTrue(!active.remoteOptOut)

        val expiring = subs.first { it.id == "u2" }
        assertEquals(SubscriptionStatus.EXPIRING_SOON, expiring.status)
        assertTrue((expiring.daysRemaining ?: 99) in 3..5)

        val expired = subs.first { it.id == "u3" }
        assertEquals(SubscriptionStatus.EXPIRED, expired.status)
        assertTrue(expired.remoteOptOut)
    }

    @Test
    fun `filterSubscribers supports name, phone, status, and 3-7-15 day expiry windows`() {
        val list = listOf(
            SubscriberInfo(
                id = "1",
                name = "عمر الحميري",
                phoneRaw = "770001111",
                phoneNormalized = "+967770001111",
                planName = "سنوي",
                startDateMillis = null,
                endDateMillis = null,
                startDateFormatted = "-",
                endDateFormatted = "-",
                daysRemaining = 2,
                status = SubscriptionStatus.EXPIRING_SOON
            ),
            SubscriberInfo(
                id = "2",
                name = "خالد عبده",
                phoneRaw = "770002222",
                phoneNormalized = "+967770002222",
                planName = "شهري",
                startDateMillis = null,
                endDateMillis = null,
                startDateFormatted = "-",
                endDateFormatted = "-",
                daysRemaining = 6,
                status = SubscriptionStatus.EXPIRING_SOON
            ),
            SubscriberInfo(
                id = "3",
                name = "نايف سعيد",
                phoneRaw = "770003333",
                phoneNormalized = "+967770003333",
                planName = "سنوي",
                startDateMillis = null,
                endDateMillis = null,
                startDateFormatted = "-",
                endDateFormatted = "-",
                daysRemaining = 40,
                status = SubscriptionStatus.ACTIVE
            ),
            SubscriberInfo(
                id = "4",
                name = "ياسر عبدالله",
                phoneRaw = "770004444",
                phoneNormalized = "+967770004444",
                planName = "شهري",
                startDateMillis = null,
                endDateMillis = null,
                startDateFormatted = "-",
                endDateFormatted = "-",
                daysRemaining = -2,
                status = SubscriptionStatus.EXPIRED
            )
        )

        val within3 = SubscribersViewModel.filterSubscribers(
            list, SubscriberStatusFilter.ALL, ExpiryWindowFilter.DAYS_3, ""
        )
        assertEquals(listOf("1"), within3.map { it.id })

        val within7 = SubscribersViewModel.filterSubscribers(
            list, SubscriberStatusFilter.ALL, ExpiryWindowFilter.DAYS_7, ""
        )
        assertEquals(listOf("1", "2"), within7.map { it.id })

        val byPhone = SubscribersViewModel.filterSubscribers(
            list, SubscriberStatusFilter.ALL, ExpiryWindowFilter.ANY, "770003333"
        )
        assertEquals(listOf("3"), byPhone.map { it.id })

        val expiredOnly = SubscribersViewModel.filterSubscribers(
            list, SubscriberStatusFilter.EXPIRED, ExpiryWindowFilter.ANY, ""
        )
        assertEquals(listOf("4"), expiredOnly.map { it.id })
    }

    @Test
    fun `enqueueAndDispatchCampaign deduplicates phones, respects opt-outs, and dispatches via SmsManager`() = runTest {
        // Local opt-out for 772222222
        db.optOutDao().upsert(
            OptOutEntity(
                phoneNormalized = "+967772222222",
                subscriberName = "مشترك محظور محلياً"
            )
        )

        val subscribers = listOf(
            SubscriberInfo(
                id = "s1",
                name = "طارق",
                phoneRaw = "771111111",
                phoneNormalized = "+967771111111",
                planName = "الباقة الاحترافية",
                startDateMillis = null,
                endDateMillis = null,
                startDateFormatted = "-",
                endDateFormatted = "2026/05/01",
                daysRemaining = 5,
                status = SubscriptionStatus.EXPIRING_SOON,
                remoteOptOut = false
            ),
            // Duplicate normalized phone of s1 -> MUST NOT send twice in same campaign
            SubscriberInfo(
                id = "s1-dup",
                name = "طارق مكرر",
                phoneRaw = "00967771111111",
                phoneNormalized = "+967771111111",
                planName = "الباقة الاحترافية",
                startDateMillis = null,
                endDateMillis = null,
                startDateFormatted = "-",
                endDateFormatted = "2026/05/01",
                daysRemaining = 5,
                status = SubscriptionStatus.EXPIRING_SOON,
                remoteOptOut = false
            ),
            // Locally opted-out -> MUST skip
            SubscriberInfo(
                id = "s2",
                name = "سعيد",
                phoneRaw = "772222222",
                phoneNormalized = "+967772222222",
                planName = "أساسي",
                startDateMillis = null,
                endDateMillis = null,
                startDateFormatted = "-",
                endDateFormatted = "-",
                daysRemaining = 10,
                status = SubscriptionStatus.EXPIRING_SOON,
                remoteOptOut = false
            ),
            // Remotely opted-out -> MUST skip
            SubscriberInfo(
                id = "s3",
                name = "ماجد",
                phoneRaw = "773333333",
                phoneNormalized = "+967773333333",
                planName = "سنوي",
                startDateMillis = null,
                endDateMillis = null,
                startDateFormatted = "-",
                endDateFormatted = "-",
                daysRemaining = 20,
                status = SubscriptionStatus.ACTIVE,
                remoteOptOut = true
            )
        )

        val res = engine.enqueueAndDispatchCampaign(
            title = "عرض تجديد الصيف",
            category = CampaignCategory.OFFER,
            messageTemplate = "مرحباً {name}، خصم خاص على {plan}",
            targetAudienceLabel = CampaignAudience.ALL.labelArabic,
            subscribers = subscribers,
            respectOptOut = true
        )

        assertTrue(res.isSuccess)
        val summary = res.getOrThrow()
        assertEquals(1, summary.queuedCount)
        assertEquals(2, summary.skippedOptOutCount)
        assertEquals(1, summary.skippedInvalidOrDuplicateCount)
        assertEquals(1, summary.dispatchedNowCount)

        val smsManager = context.getSystemService(SmsManager::class.java)
            ?: @Suppress("DEPRECATION") SmsManager.getDefault()
        val shadowSms: ShadowSmsManager = Shadows.shadowOf(smsManager)
        val lastSent = shadowSms.lastSentTextMessageParams
        assertNotNull(lastSent)
        assertEquals("+967771111111", lastSent.destinationAddress)
        assertEquals("مرحباً طارق، خصم خاص على الباقة الاحترافية", lastSent.text)

        val campaignLogs = db.otpMessageDao().observeMessagesByCampaign(summary.campaignId).first()
        assertEquals(1, campaignLogs.size)
        val msg = campaignLogs.first()
        assertEquals("طارق", msg.recipientName)

        // Simulate delivery broadcast
        engine.handleSentBroadcast(
            messageId = msg.id,
            resultCode = Activity.RESULT_OK,
            errorCode = -1,
            isLastPart = true
        )

        val campaignSummaries = db.campaignDao().observeCampaignSummaries().first()
        assertEquals(1, campaignSummaries.size)
        assertEquals(1, campaignSummaries.first().sentCount)
        assertEquals(0, campaignSummaries.first().failedCount)
        assertTrue(interceptor.recordedMethods.isEmpty())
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
            .addMigrations(AppDatabase.MIGRATION_1_2)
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
