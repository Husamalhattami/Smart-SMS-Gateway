package com.example.sms

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.util.PhoneNumberNormalizer

sealed class ImmediateDispatchResult {
    data object DispatchedToModem : ImmediateDispatchResult()
    data class SimNotReady(val reasonArabic: String) : ImmediateDispatchResult()
    data class FailedImmediately(val reasonArabic: String, val isPermanent: Boolean) : ImmediateDispatchResult()
}

interface SmsDispatcher {
    fun hasSendSmsPermission(): Boolean
    fun resolveReadySubscriptionId(requestedSubId: Int): Int? =
        requestedSubId.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
    fun sendSms(
        localMessageId: String,
        destinationE164: String,
        body: String,
        subscriptionId: Int,
        attemptId: String = ""
    ): ImmediateDispatchResult
}

class AndroidSmsDispatcher(private val context: Context) : SmsDispatcher {

    override fun hasSendSmsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun sendSms(
        localMessageId: String,
        destinationE164: String,
        body: String,
        subscriptionId: Int,
        attemptId: String
    ): ImmediateDispatchResult {
        if (!hasSendSmsPermission()) {
            return ImmediateDispatchResult.FailedImmediately(
                reasonArabic = "صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة",
                isPermanent = false
            )
        }

        if (destinationE164.isBlank()) {
            return ImmediateDispatchResult.FailedImmediately(
                reasonArabic = "رقم الهاتف الوجهة فارغ",
                isPermanent = true
            )
        }

        val formattedBody = PhoneNumberNormalizer.normalizeMessageFormatting(body)
        if (formattedBody.isBlank()) {
            return ImmediateDispatchResult.FailedImmediately(
                reasonArabic = "نص رسالة التحقق فارغ",
                isPermanent = true
            )
        }

        return try {
            val activeSubId = resolveReadySubscriptionId(subscriptionId)
                ?: return ImmediateDispatchResult.SimNotReady(
                    reasonArabic = "لا توجد شريحة SIM نشطة وجاهزة ومتصلة بالشبكة للإرسال حالياً — أُبقي الطلب معلقاً"
                )
            val smsManager = resolveSmsManagerForActiveSubscription(activeSubId)
                ?: return ImmediateDispatchResult.SimNotReady(
                    reasonArabic = "تعذر تهيئة مدير الرسائل للشريحة النشطة حالياً — أُبقي الطلب معلقاً"
                )
            val isBasicAscii = formattedBody.all { it.code < 128 }
            val singleSegmentMax = if (isBasicAscii) 160 else 70
            val parts = if (formattedBody.length <= singleSegmentMax) {
                arrayListOf(formattedBody)
            } else {
                divideMessageSafely(smsManager, formattedBody, isBasicAscii)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

            if (parts.size <= 1) {
                val sentIntent = buildStatusPendingIntent(
                    localMessageId = localMessageId,
                    attemptId = attemptId,
                    action = SmsStatusReceiver.ACTION_SMS_SENT,
                    partIndex = 0,
                    totalParts = 1,
                    isLastPart = true,
                    flags = flags
                )
                val deliveredIntent = buildStatusPendingIntent(
                    localMessageId = localMessageId,
                    attemptId = attemptId,
                    action = SmsStatusReceiver.ACTION_SMS_DELIVERED,
                    partIndex = 0,
                    totalParts = 1,
                    isLastPart = true,
                    flags = flags
                )
                smsManager.sendTextMessage(
                    destinationE164,
                    null,
                    formattedBody,
                    sentIntent,
                    deliveredIntent
                )
            } else {
                val sentIntents = ArrayList<PendingIntent>(parts.size)
                val deliveredIntents = ArrayList<PendingIntent>(parts.size)
                parts.forEachIndexed { index, _ ->
                    val isLastPart = index == parts.lastIndex
                    sentIntents.add(
                        buildStatusPendingIntent(
                            localMessageId = localMessageId,
                            attemptId = attemptId,
                            action = SmsStatusReceiver.ACTION_SMS_SENT,
                            partIndex = index,
                            totalParts = parts.size,
                            isLastPart = isLastPart,
                            flags = flags
                        )
                    )
                    deliveredIntents.add(
                        buildStatusPendingIntent(
                            localMessageId = localMessageId,
                            attemptId = attemptId,
                            action = SmsStatusReceiver.ACTION_SMS_DELIVERED,
                            partIndex = index,
                            totalParts = parts.size,
                            isLastPart = isLastPart,
                            flags = flags
                        )
                    )
                }
                smsManager.sendMultipartTextMessage(
                    destinationE164,
                    null,
                    parts,
                    sentIntents,
                    deliveredIntents
                )
            }
            ImmediateDispatchResult.DispatchedToModem
        } catch (se: SecurityException) {
            ImmediateDispatchResult.FailedImmediately(
                reasonArabic = "رفض النظام صلاحية الإرسال: ${se.message ?: "SEND_SMS"}",
                isPermanent = false
            )
        } catch (iae: IllegalArgumentException) {
            ImmediateDispatchResult.FailedImmediately(
                reasonArabic = "بيانات الإرسال غير صالحة: ${iae.message ?: "رقم أو نص خاطئ"}",
                isPermanent = true
            )
        } catch (uoe: UnsupportedOperationException) {
            ImmediateDispatchResult.FailedImmediately(
                reasonArabic = "هذا الجهاز لا يدعم إرسال رسائل SMS عبر الشريحة",
                isPermanent = true
            )
        } catch (e: Exception) {
            ImmediateDispatchResult.FailedImmediately(
                reasonArabic = "تعذر تسليم الرسالة لمودم الهاتف: ${e.message ?: "خطأ غير متوقع"}",
                isPermanent = false
            )
        }
    }

    private fun buildStatusPendingIntent(
        localMessageId: String,
        attemptId: String,
        action: String,
        partIndex: Int,
        totalParts: Int,
        isLastPart: Boolean,
        flags: Int
    ): PendingIntent {
        val kind = if (action == SmsStatusReceiver.ACTION_SMS_SENT) "sent" else "delivered"
        val safeAttemptSegment = attemptId.ifBlank { "default" }
        val uniqueUri = Uri.Builder()
            .scheme("sms-gateway")
            .authority("status")
            .appendPath(localMessageId)
            .appendPath(safeAttemptSegment)
            .appendPath(kind)
            .appendPath(partIndex.toString())
            .build()
        val intent = Intent(context, SmsStatusReceiver::class.java).apply {
            this.action = action
            data = uniqueUri
            putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, localMessageId)
            putExtra(SmsStatusReceiver.EXTRA_ATTEMPT_ID, attemptId)
            putExtra(SmsStatusReceiver.EXTRA_IS_LAST_PART, isLastPart)
            putExtra(SmsStatusReceiver.EXTRA_PART_INDEX, partIndex)
            putExtra(SmsStatusReceiver.EXTRA_TOTAL_PARTS, totalParts)
        }
        val requestCode = (uniqueUri.toString().hashCode() and 0x7FFFFFFF)
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    private fun divideMessageSafely(
        smsManager: SmsManager,
        body: String,
        isBasicAscii: Boolean
    ): ArrayList<String> {
        val platformParts = runCatching { smsManager.divideMessage(body) }.getOrNull()
        if (!platformParts.isNullOrEmpty()) return platformParts
        val chunkSize = if (isBasicAscii) 153 else 67
        val chunks = ArrayList<String>()
        var idx = 0
        while (idx < body.length) {
            val end = (idx + chunkSize).coerceAtMost(body.length)
            chunks.add(body.substring(idx, end))
            idx = end
        }
        return chunks
    }

    override fun resolveReadySubscriptionId(requestedSubId: Int): Int? {
        val hasPhoneState = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhoneState) {
            return null
        }

        val subMgr = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE)
            as? SubscriptionManager ?: return null
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE)
            as? TelephonyManager ?: return null

        val activeList = runCatching { subMgr.activeSubscriptionInfoList.orEmpty() }
            .getOrDefault(emptyList())
        if (activeList.isEmpty()) return null

        val orderedCandidates = buildList {
            if (requestedSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && requestedSubId >= 0) {
                activeList.firstOrNull { it.subscriptionId == requestedSubId }?.let(::add)
            }
            addAll(activeList.filter { info -> none { it.subscriptionId == info.subscriptionId } })
        }

        for (candidate in orderedCandidates) {
            val subId = candidate.subscriptionId
            val ready = runCatching {
                val subTm = tm.createForSubscriptionId(subId)
                subTm.simState == TelephonyManager.SIM_STATE_READY &&
                    !subTm.networkOperator.isNullOrBlank()
            }.getOrDefault(false)
            if (ready) return subId
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun resolveSmsManagerForActiveSubscription(activeSubId: Int): SmsManager? {
        if (activeSubId == SubscriptionManager.INVALID_SUBSCRIPTION_ID || activeSubId < 0) {
            return null
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
                ?.createForSubscriptionId(activeSubId)
        } else {
            SmsManager.getSmsManagerForSubscriptionId(activeSubId)
        }
    }
}
