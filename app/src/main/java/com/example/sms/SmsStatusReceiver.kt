package com.example.sms

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import com.example.OtpGatewayApp
import com.example.ui.ManualSmsStatusTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SmsStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val messageId = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: return
        val attemptId = intent.getStringExtra(EXTRA_ATTEMPT_ID)
        val action = intent.action ?: return
        val resultCode = resultCode
        val isLastPart = intent.getBooleanExtra(EXTRA_IS_LAST_PART, true)
        val partIndex = intent.getIntExtra(EXTRA_PART_INDEX, 0)
        val totalParts = intent.getIntExtra(EXTRA_TOTAL_PARTS, 1)
        val errorCode = when {
            intent.hasExtra("errorCode") -> intent.getIntExtra("errorCode", -1)
            intent.hasExtra("android.telephony.extra.ERROR_CODE") ->
                intent.getIntExtra("android.telephony.extra.ERROR_CODE", -1)
            else -> -1
        }

        val pendingResult = goAsync()
        val app = context.applicationContext as? OtpGatewayApp

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (ManualSmsStatusTracker.isManualMessageId(messageId)) {
                    when (action) {
                        ACTION_SMS_SENT -> ManualSmsStatusTracker.onSentBroadcast(
                            messageId = messageId,
                            attemptId = attemptId,
                            resultCode = resultCode,
                            errorCode = errorCode,
                            partIndex = partIndex,
                            totalParts = totalParts,
                            isLastPart = isLastPart
                        )
                        ACTION_SMS_DELIVERED -> ManualSmsStatusTracker.onDeliveredBroadcast(
                            messageId = messageId,
                            attemptId = attemptId,
                            resultCode = resultCode,
                            partIndex = partIndex,
                            totalParts = totalParts,
                            isLastPart = isLastPart
                        )
                    }
                } else if (app != null) {
                    when (action) {
                        ACTION_SMS_SENT -> {
                            app.engine.handleSentBroadcast(
                                messageId = messageId,
                                resultCode = resultCode,
                                errorCode = errorCode,
                                isLastPart = isLastPart,
                                attemptId = attemptId,
                                requireMatchingAttemptId = true,
                                partIndex = partIndex,
                                totalParts = totalParts
                            )
                        }
                        ACTION_SMS_DELIVERED -> {
                            app.engine.handleDeliveredBroadcast(
                                messageId = messageId,
                                resultCode = resultCode,
                                attemptId = attemptId,
                                requireMatchingAttemptId = true,
                                partIndex = partIndex,
                                totalParts = totalParts,
                                isLastPart = isLastPart
                            )
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_SMS_SENT = "com.example.action.SMS_SENT"
        const val ACTION_SMS_DELIVERED = "com.example.action.SMS_DELIVERED"
        const val EXTRA_MESSAGE_ID = "extra_message_id"
        const val EXTRA_ATTEMPT_ID = "extra_attempt_id"
        const val EXTRA_IS_LAST_PART = "extra_is_last_part"
        const val EXTRA_PART_INDEX = "extra_part_index"
        const val EXTRA_TOTAL_PARTS = "extra_total_parts"

        fun mapResultCodeToArabicError(resultCode: Int, errorCode: Int): String {
            val base = when (resultCode) {
                SmsManager.RESULT_ERROR_GENERIC_FAILURE ->
                    "فشل إرسال الرسالة من الشبكة أو الشريحة (SMS_SEND_FAILED / GENERIC_FAILURE)"
                SmsManager.RESULT_ERROR_RADIO_OFF ->
                    "وضع الطيران مفعّل أو إشارة الشريحة مغلقة (RADIO_OFF)"
                SmsManager.RESULT_ERROR_NULL_PDU ->
                    "خطأ في حزمة الرسالة PDU (NULL_PDU)"
                SmsManager.RESULT_ERROR_NO_SERVICE ->
                    "لا توجد تغطية شبكة للهاتف حالياً (NO_SERVICE)"
                SmsManager.RESULT_ERROR_LIMIT_EXCEEDED ->
                    "تم تجاوز الحد المسموح للرسائل في نظام Android (LIMIT_EXCEEDED)"
                SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED ->
                    "الرقم القصير غير مسموح به من النظام (SHORT_CODE_NOT_ALLOWED)"
                SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED ->
                    "الرقم القصير محظور دائماً من النظام (SHORT_CODE_NEVER_ALLOWED)"
                SmsManager.RESULT_ERROR_FDN_CHECK_FAILURE ->
                    "الرقم محظور بواسطة قائمة الأرقام الثابتة على الشريحة (FDN_CHECK_FAILURE)"
                SmsManager.RESULT_RIL_RADIO_NOT_AVAILABLE ->
                    "مودم الشبكة غير متاح مؤقتاً (RIL_RADIO_NOT_AVAILABLE)"
                SmsManager.RESULT_RIL_SMS_SEND_FAIL_RETRY ->
                    "فشل مؤقت من مودم الشبكة، يُعاد إرسالها تلقائياً (SMS_SEND_FAIL_RETRY)"
                SmsManager.RESULT_RIL_NETWORK_REJECT ->
                    "رفضت شبكة الاتصالات إرسال الرسالة (NETWORK_REJECT)"
                SmsManager.RESULT_RIL_INVALID_STATE ->
                    "حالة الشريحة غير جاهزة للإرسال (INVALID_STATE)"
                SmsManager.RESULT_RIL_INVALID_ARGUMENTS ->
                    "بيانات الإرسال أو الرقم غير مقبول من المودم (INVALID_ARGUMENTS)"
                SmsManager.RESULT_RIL_NO_MEMORY ->
                    "ذاكرة رسائل الشريحة أو المودم ممتلئة (NO_MEMORY)"
                SmsManager.RESULT_RIL_REQUEST_RATE_LIMITED ->
                    "الشبكة تحد مؤقتاً من سرعة إرسال الرسائل (RATE_LIMITED)"
                SmsManager.RESULT_RIL_INVALID_SMS_FORMAT ->
                    "تنسيق الرسالة غير صالح للشبكة (INVALID_SMS_FORMAT)"
                SmsManager.RESULT_RIL_SYSTEM_ERR ->
                    "خطأ داخلي في نظام الاتصال (RIL_SYSTEM_ERR)"
                SmsManager.RESULT_RIL_MODEM_ERR ->
                    "خطأ في مودم الشريحة (MODEM_ERR)"
                SmsManager.RESULT_RIL_NETWORK_ERR ->
                    "خطأ في اتصال شبكة الاتصالات (NETWORK_ERR)"
                SmsManager.RESULT_RIL_ENCODING_ERR ->
                    "خطأ في ترميز النص العربي للرسالة (ENCODING_ERR)"
                SmsManager.RESULT_RIL_INVALID_SMSC_ADDRESS ->
                    "رقم مركز الرسائل (SMSC) على الشريحة غير صحيح (INVALID_SMSC_ADDRESS)"
                SmsManager.RESULT_RIL_INTERNAL_ERR ->
                    "خطأ داخلي في خدمة الرسائل (INTERNAL_ERR)"
                SmsManager.RESULT_RIL_REQUEST_NOT_SUPPORTED ->
                    "هذه العملية غير مدعومة من الشبكة أو الشريحة (NOT_SUPPORTED)"
                SmsManager.RESULT_RIL_OPERATION_NOT_ALLOWED ->
                    "عملية الإرسال غير مسموح بها حالياً (OPERATION_NOT_ALLOWED)"
                SmsManager.RESULT_RIL_CANCELLED ->
                    "تم إلغاء الطلب من مودم النظام (CANCELLED)"
                SmsManager.RESULT_RIL_SIM_ABSENT ->
                    "شريحة SIM غير موجودة أو غير مقروءة (SIM_ABSENT)"
                SmsManager.RESULT_RIL_SIMULTANEOUS_SMS_AND_CALL_NOT_ALLOWED ->
                    "الشبكة لا تسمح بإرسال SMS أثناء مكالمة (SIMULTANEOUS_CALL)"
                SmsManager.RESULT_RIL_ACCESS_BARRED ->
                    "الوصول إلى شبكة الإرسال محظور مؤقتاً (ACCESS_BARRED)"
                SmsManager.RESULT_RIL_BLOCKED_DUE_TO_CALL ->
                    "تم تعليق الرسالة بسبب مكالمة جارية (BLOCKED_DUE_TO_CALL)"
                SmsManager.RESULT_NETWORK_ERROR ->
                    "خطأ في شبكة الاتصالات (NETWORK_ERROR)"
                SmsManager.RESULT_MODEM_ERROR ->
                    "خطأ في مودم الهاتف (MODEM_ERROR)"
                SmsManager.RESULT_INVALID_ARGUMENTS ->
                    "بيانات الرسالة أو الرقم غير صالحة (INVALID_ARGUMENTS)"
                SmsManager.RESULT_NO_MEMORY ->
                    "لا توجد ذاكرة كافية للإرسال (NO_MEMORY)"
                SmsManager.RESULT_SYSTEM_ERROR ->
                    "خطأ داخلي في النظام (SYSTEM_ERROR)"
                Activity.RESULT_CANCELED ->
                    "تم إلغاء عملية الإرسال من النظام (RESULT_CANCELED)"
                else ->
                    "فشل الإرسال من Android (SMS_SEND_FAILED — رمز النظام: $resultCode)"
            }
            return if (errorCode != -1 && errorCode != 0) "$base [كود الشبكة: $errorCode]" else base
        }

        fun isPermanentFailure(resultCode: Int): Boolean {
            return resultCode == SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED ||
                resultCode == SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED ||
                resultCode == SmsManager.RESULT_ERROR_NULL_PDU ||
                resultCode == SmsManager.RESULT_ERROR_FDN_CHECK_FAILURE ||
                resultCode == SmsManager.RESULT_RIL_INVALID_ARGUMENTS ||
                resultCode == SmsManager.RESULT_RIL_INVALID_SMS_FORMAT ||
                resultCode == SmsManager.RESULT_RIL_INVALID_SMSC_ADDRESS ||
                resultCode == SmsManager.RESULT_INVALID_ARGUMENTS
        }

        /**
         * Returns true ONLY when Android guarantees the SMS never left the handset radio/modem.
         * Ambiguous errors (GENERIC_FAILURE, RESULT_CANCELED, MODEM_ERR, NETWORK_ERR, etc.)
         * return false so OTP messages are NEVER automatically re-sent with duplicate risk.
         */
        fun isDefinitiveUnsentFailure(resultCode: Int): Boolean {
            return isPermanentFailure(resultCode) ||
                resultCode == SmsManager.RESULT_ERROR_RADIO_OFF ||
                resultCode == SmsManager.RESULT_ERROR_NO_SERVICE ||
                resultCode == SmsManager.RESULT_RIL_SIM_ABSENT ||
                resultCode == SmsManager.RESULT_RIL_RADIO_NOT_AVAILABLE ||
                resultCode == SmsManager.RESULT_ERROR_LIMIT_EXCEEDED
        }

        fun isDefinitiveImmediateUnsentReason(reasonArabic: String): Boolean {
            return reasonArabic.contains("SEND_SMS") ||
                reasonArabic.contains("فارغ") ||
                reasonArabic.contains("غير صالحة") ||
                reasonArabic.contains("لا يدعم إرسال")
        }
    }
}
