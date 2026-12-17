package com.example.sms

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import com.example.OtpGatewayApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SmsStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val messageId = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: return
        val action = intent.action ?: return
        val resultCode = resultCode
        val isLastPart = intent.getBooleanExtra(EXTRA_IS_LAST_PART, true)
        val errorCode = intent.getIntExtra("errorCode", -1)

        val pendingResult = goAsync()
        val app = context.applicationContext as? OtpGatewayApp

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (app != null) {
                    when (action) {
                        ACTION_SMS_SENT -> {
                            app.engine.handleSentBroadcast(
                                messageId = messageId,
                                resultCode = resultCode,
                                errorCode = errorCode,
                                isLastPart = isLastPart
                            )
                        }
                        ACTION_SMS_DELIVERED -> {
                            app.engine.handleDeliveredBroadcast(
                                messageId = messageId,
                                resultCode = resultCode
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
        const val EXTRA_IS_LAST_PART = "extra_is_last_part"

        fun mapResultCodeToArabicError(resultCode: Int, errorCode: Int): String {
            val base = when (resultCode) {
                SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "فشل عام من شبكة الاتصال أو الشريحة"
                SmsManager.RESULT_ERROR_RADIO_OFF -> "وضع الطيران مفعل أو إشارة الشريحة مغلقة"
                SmsManager.RESULT_ERROR_NULL_PDU -> "خطأ في حزمة الرسالة (PDU فارغ)"
                SmsManager.RESULT_ERROR_NO_SERVICE -> "لا توجد تغطية شبكة للهاتف"
                SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "تم تجاوز حد الرسائل المسموح به في Android"
                SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED,
                SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED -> "الرقم القصير محظور من النظام"
                SmsManager.RESULT_RIL_SMS_SEND_FAIL_RETRY -> "فشل مؤقت من مودم الشبكة، يُنصح بإعادة المحاولة"
                SmsManager.RESULT_RIL_NETWORK_REJECT -> "رفضت شبكة الاتصالات إرسال الرسالة"
                SmsManager.RESULT_RIL_INVALID_STATE -> "حالة الشريحة غير جاهزة للإرسال"
                Activity.RESULT_CANCELED -> "تم إلغاء عملية الإرسال من النظام"
                else -> "فشل الإرسال (رمز النظام: $resultCode)"
            }
            return if (errorCode != -1 && errorCode != 0) "$base [كود الشبكة: $errorCode]" else base
        }

        fun isPermanentFailure(resultCode: Int): Boolean {
            return resultCode == SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED ||
                resultCode == SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED ||
                resultCode == SmsManager.RESULT_ERROR_NULL_PDU
        }
    }
}
