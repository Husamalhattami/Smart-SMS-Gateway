package com.example.util

import android.util.Log

/**
 * Safe Android logging wrapper that never throws in plain JVM unit tests
 * and never logs sensitive values (callers must sanitize messages).
 */
object SafeLog {
    fun w(tag: String, message: String, throwable: Throwable? = null) {
        try {
            if (throwable != null) {
                Log.w(tag, message, throwable)
            } else {
                Log.w(tag, message)
            }
        } catch (_: RuntimeException) {
            // Plain JVM unit test without Android Log stub
        }
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        try {
            if (throwable != null) {
                Log.e(tag, message, throwable)
            } else {
                Log.e(tag, message)
            }
        } catch (_: RuntimeException) {
            // Plain JVM unit test without Android Log stub
        }
    }
}
