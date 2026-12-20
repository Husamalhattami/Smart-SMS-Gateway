package com.example.util

sealed class PhoneNormalizationResult {
    data class Valid(val e164: String, val isYemeni: Boolean) : PhoneNormalizationResult()
    data class Invalid(val reasonArabic: String) : PhoneNormalizationResult()
}

object PhoneNumberNormalizer {

    private val arabicIndicDigits = mapOf(
        '٠' to '0', '١' to '1', '٢' to '2', '٣' to '3', '٤' to '4',
        '٥' to '5', '٦' to '6', '٧' to '7', '٨' to '8', '٩' to '9',
        '۰' to '0', '۱' to '1', '۲' to '2', '۳' to '3', '۴' to '4',
        '۵' to '5', '۶' to '6', '۷' to '7', '۸' to '8', '۹' to '9'
    )

    fun normalize(rawInput: String): PhoneNormalizationResult {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) {
            return PhoneNormalizationResult.Invalid("رقم الهاتف فارغ")
        }

        // Never treat an email address as a phone number
        if (trimmed.contains('@')) {
            return PhoneNormalizationResult.Invalid("لا يمكن استخدام البريد الإلكتروني كرقم هاتف")
        }

        // Reject values that contain alphabetic letters (e.g. usernames or malformed emails)
        if (trimmed.any { it.isLetter() && it !in arabicIndicDigits }) {
            return PhoneNormalizationResult.Invalid("رقم الهاتف يحتوي على أحرف غير صالحة")
        }

        val asciiBuilder = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            val mapped = arabicIndicDigits[ch] ?: ch
            if (mapped.isDigit() || mapped == '+') {
                asciiBuilder.append(mapped)
            }
        }

        var cleaned = asciiBuilder.toString()
        if (cleaned.isEmpty()) {
            return PhoneNormalizationResult.Invalid("رقم الهاتف لا يحتوي على أرقام صالحة")
        }

        // Ensure '+' only appears at the very beginning if present
        if (cleaned.indexOf('+', startIndex = 1) != -1) {
            return PhoneNormalizationResult.Invalid("صيغة علامة + في رقم الهاتف غير صحيحة")
        }

        // Convert 00 international prefix to +
        if (cleaned.startsWith("00")) {
            cleaned = "+" + cleaned.substring(2)
        }

        // Handle Yemeni formats
        // 1) +967...
        if (cleaned.startsWith("+967")) {
            var localPart = cleaned.substring(4)
            if (localPart.startsWith("0")) {
                localPart = localPart.substring(1)
            }
            return validateYemeniLocal(localPart)
        }

        // 2) 967... (without +)
        if (cleaned.startsWith("967") && cleaned.length >= 11) {
            var localPart = cleaned.substring(3)
            if (localPart.startsWith("0")) {
                localPart = localPart.substring(1)
            }
            return validateYemeniLocal(localPart)
        }

        // 3) Local Yemeni mobile: 07XXXXXXXX (10 digits) or 7XXXXXXXX (9 digits)
        if (!cleaned.startsWith("+")) {
            if (cleaned.length == 10 && cleaned.startsWith("07")) {
                return validateYemeniLocal(cleaned.substring(1))
            }
            if (cleaned.length == 9 && cleaned.startsWith("7")) {
                return validateYemeniLocal(cleaned)
            }
            // Also support Yemeni local landline 01/02/03/04/05/06XXXXXX (8 digits)
            if (cleaned.length == 8 && cleaned.startsWith("0") && cleaned[1] in '1'..'6') {
                return PhoneNormalizationResult.Valid("+967${cleaned.substring(1)}", isYemeni = true)
            }
            return PhoneNormalizationResult.Invalid(
                "أدخل رقماً يمنياً صحيحاً (مثل 77xxxxxxx) أو رقماً دولياً يبدأ بـ +"
            )
        }

        // 4) Generic international E.164: +[country 1-3][number], total 7..15 digits
        val digitsOnly = cleaned.substring(1)
        if (!digitsOnly.all { it.isDigit() }) {
            return PhoneNormalizationResult.Invalid("رقم الهاتف يحتوي على رموز غير صالحة")
        }
        if (digitsOnly.startsWith("0")) {
            return PhoneNormalizationResult.Invalid("رمز الدولة بعد + لا يمكن أن يبدأ بصفر")
        }
        if (digitsOnly.length < 7 || digitsOnly.length > 15) {
            return PhoneNormalizationResult.Invalid("طول الرقم الدولي يجب أن يكون بين 7 و 15 خانة")
        }

        return PhoneNormalizationResult.Valid(cleaned, isYemeni = false)
    }

    private fun validateYemeniLocal(local: String): PhoneNormalizationResult {
        if (!local.all { it.isDigit() }) {
            return PhoneNormalizationResult.Invalid("الرقم اليمني يحتوي على أحرف غير صالحة")
        }
        // Yemeni mobile numbers are 9 digits starting with 7 (70, 71, 73, 77, 78)
        if (local.length == 9 && local.startsWith("7")) {
            val prefix = local.substring(0, 2)
            val knownMobilePrefixes = setOf("70", "71", "73", "77", "78")
            if (prefix in knownMobilePrefixes) {
                return PhoneNormalizationResult.Valid("+967$local", isYemeni = true)
            }
            // Still allow other 7x 9-digit numbers in case a new carrier prefix is issued
            return PhoneNormalizationResult.Valid("+967$local", isYemeni = true)
        }
        // Yemeni landline (7 digits starting with 1..6)
        if (local.length == 7 && local[0] in '1'..'6') {
            return PhoneNormalizationResult.Valid("+967$local", isYemeni = true)
        }
        return PhoneNormalizationResult.Invalid(
            "الرقم اليمني غير مكتمل؛ يجب أن يتكون رقم الجوال من 9 أرقام تبدأ بـ 7"
        )
    }

    fun normalizeMessageFormatting(raw: String): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace("\\r\\n", "\n")
            .replace("\\n", "\n")
            .replace("\\r", "\n")
            .replace("\\t", " ")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]"), "")
            .replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "")
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    fun buildMessageBody(template: String, otpCode: String, customMessage: String? = null): String {
        val raw = if (!customMessage.isNullOrBlank()) {
            if (customMessage.contains("{code}")) {
                customMessage.replace("{code}", otpCode)
            } else {
                customMessage
            }
        } else {
            val effectiveTemplate = template.ifBlank {
                "رمز التحقق الخاص بك في تطبيق حساب العامل الذكي هو: {code}"
            }
            if (effectiveTemplate.contains("{code}")) {
                effectiveTemplate.replace("{code}", otpCode)
            } else {
                "$effectiveTemplate: $otpCode"
            }
        }
        return normalizeMessageFormatting(raw)
    }

    fun buildRewardMessageBody(
        recipientName: String?,
        rewardType: String?,
        rewardValue: String?,
        rewardReason: String?,
        rewardDetails: String?,
        customMessage: String? = null
    ): String {
        val cleanName = sanitizeField(recipientName, 40)
        val cleanType = sanitizeField(rewardType, 40)
        val cleanValue = sanitizeField(rewardValue, 32)
        val cleanReason = sanitizeField(rewardReason, 80)
        val cleanDetails = sanitizeField(rewardDetails, 120)
        val cleanCustom = sanitizeField(customMessage, 320, preserveNewlines = true)

        if (cleanType.isBlank() && cleanValue.isBlank() && cleanCustom.isNotBlank()) {
            val header = if (cleanCustom.contains("حساب العامل الذكي")) "" else "تطبيق حساب العامل الذكي\n"
            return normalizeMessageFormatting("$header$cleanCustom")
        }

        val rewardLabel = listOfNotNull(
            cleanType.takeIf { it.isNotBlank() },
            cleanValue.takeIf { it.isNotBlank() }
        ).joinToString(" - ").ifBlank { "مكافأة" }

        return normalizeMessageFormatting(
            buildList {
                add("حساب العامل الذكي")
                if (cleanName.isNotBlank()) add("عزيزي $cleanName، تم منحك مكافأة: $rewardLabel")
                else add("تم منحك مكافأة: $rewardLabel")
                if (cleanReason.isNotBlank()) add("السبب: $cleanReason")
                if (cleanDetails.isNotBlank()) add("التفاصيل: $cleanDetails")
                else if (cleanCustom.isNotBlank()) add(cleanCustom)
            }.joinToString("\n")
        )
    }

    fun sanitizeField(raw: String?, maxLen: Int, preserveNewlines: Boolean = false): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = if (preserveNewlines) {
            normalizeMessageFormatting(raw)
        } else {
            raw.replace("\\r\\n", " ")
                .replace("\\n", " ")
                .replace("\\r", " ")
                .replace("\\t", " ")
                .replace(Regex("[\\r\\n\\t]+"), " ")
                .replace(Regex("[\\u0000-\\u001F\\u007F\\u200B-\\u200D\\uFEFF]"), "")
                .trim()
        }
        return if (cleaned.length > maxLen) cleaned.take(maxLen).trimEnd() else cleaned
    }

    fun maskCode(code: String): String {
        if (code.length <= 2) return "**"
        return "*".repeat(code.length - 2) + code.takeLast(2)
    }

    /**
     * Masks phone numbers in UI logs so personal numbers are protected unless explicitly revealed.
     * Example: +967771234567 -> +96777****567
     */
    fun maskPhoneNumber(phone: String): String {
        val trimmed = phone.trim()
        if (trimmed.length <= 5) return "*****"
        val prefixLen = if (trimmed.startsWith("+")) 6.coerceAtMost(trimmed.length - 3) else 3.coerceAtMost(trimmed.length - 3)
        val suffixLen = 3.coerceAtMost(trimmed.length - prefixLen)
        val maskedCount = (trimmed.length - prefixLen - suffixLen).coerceAtLeast(3)
        return trimmed.take(prefixLen) + "*".repeat(maskedCount) + trimmed.takeLast(suffixLen)
    }
}
