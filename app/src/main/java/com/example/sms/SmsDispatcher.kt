package com.example.sms

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat

sealed class ImmediateDispatchResult {
    data object DispatchedToModem : ImmediateDispatchResult()
    data class FailedImmediately(val reasonArabic: String, val isPermanent: Boolean) : ImmediateDispatchResult()
}

interface SmsDispatcher {
    fun hasSendSmsPermission(): Boolean
    fun sendSms(
        localMessageId: String,
        destinationE164: String,
        body: String,
        subscriptionId: Int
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
        subscriptionId: Int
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

        if (body.isBlank()) {
            return ImmediateDispatchResult.FailedImmediately(
                reasonArabic = "نص رسالة التحقق فارغ",
                isPermanent = true
            )
        }

        return try {
            val smsManager = resolveSmsManager(subscriptionId)
            val isBasicAscii = body.all { it.code < 128 }
            val singleSegmentMax = if (isBasicAscii) 160 else 70
            val parts = if (body.length <= singleSegmentMax) {
                arrayListOf(body)
            } else {
                divideMessageSafely(smsManager, body, isBasicAscii)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

            val requestBase = localMessageId.hashCode()

            if (parts.size <= 1) {
                val sentIntent = PendingIntent.getBroadcast(
                    context,
                    requestBase,
                    Intent(context, SmsStatusReceiver::class.java).apply {
                        action = SmsStatusReceiver.ACTION_SMS_SENT
                        putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, localMessageId)
                    },
                    flags
                )
                val deliveredIntent = PendingIntent.getBroadcast(
                    context,
                    requestBase + 1,
                    Intent(context, SmsStatusReceiver::class.java).apply {
                        action = SmsStatusReceiver.ACTION_SMS_DELIVERED
                        putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, localMessageId)
                    },
                    flags
                )
                smsManager.sendTextMessage(
                    destinationE164,
                    null,
                    body,
                    sentIntent,
                    deliveredIntent
                )
            } else {
                val sentIntents = ArrayList<PendingIntent>(parts.size)
                val deliveredIntents = ArrayList<PendingIntent>(parts.size)
                parts.forEachIndexed { index, _ ->
                    val isLastPart = index == parts.lastIndex
                    sentIntents.add(
                        PendingIntent.getBroadcast(
                            context,
                            requestBase + (index * 2),
                            Intent(context, SmsStatusReceiver::class.java).apply {
                                action = SmsStatusReceiver.ACTION_SMS_SENT
                                putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, localMessageId)
                                putExtra(SmsStatusReceiver.EXTRA_IS_LAST_PART, isLastPart)
                            },
                            flags
                        )
                    )
                    deliveredIntents.add(
                        PendingIntent.getBroadcast(
                            context,
                            requestBase + (index * 2) + 1,
                            Intent(context, SmsStatusReceiver::class.java).apply {
                                action = SmsStatusReceiver.ACTION_SMS_DELIVERED
                                putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, localMessageId)
                            },
                            flags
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

    @Suppress("DEPRECATION")
    private fun resolveSmsManager(subscriptionId: Int): SmsManager {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java)
                ?: SmsManager.getDefault()
            if (subscriptionId != -1) base.createForSubscriptionId(subscriptionId) else base
        } else {
            if (subscriptionId != -1) {
                SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            } else {
                SmsManager.getDefault()
            }
        }
    }
}
