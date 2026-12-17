package com.example

import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumberNormalizerTest {

    @Test
    fun `normalizes local yemeni mobile numbers to +967`() {
        val inputs = listOf(
            "771234567",
            "0771234567",
            "+967 771 234 567",
            "00967771234567",
            "9670771234567",
            "٧٧١٢٣٤٥٦٧"
        )
        for (input in inputs) {
            val res = PhoneNumberNormalizer.normalize(input)
            assertTrue("Expected valid for $input", res is PhoneNormalizationResult.Valid)
            val valid = res as PhoneNormalizationResult.Valid
            assertEquals("+967771234567", valid.e164)
            assertTrue(valid.isYemeni)
        }
    }

    @Test
    fun `normalizes all yemeni mobile carrier prefixes`() {
        val prefixes = listOf("70", "71", "73", "77", "78")
        for (p in prefixes) {
            val res = PhoneNumberNormalizer.normalize("${p}1234567") as PhoneNormalizationResult.Valid
            assertEquals("+967${p}1234567", res.e164)
            assertTrue(res.isYemeni)
        }
    }

    @Test
    fun `normalizes international numbers with + and 00 prefixes`() {
        val ksa = PhoneNumberNormalizer.normalize("+966 50 123 4567") as PhoneNormalizationResult.Valid
        assertEquals("+966501234567", ksa.e164)
        assertFalse(ksa.isYemeni)

        val egypt = PhoneNumberNormalizer.normalize("00201012345678") as PhoneNormalizationResult.Valid
        assertEquals("+201012345678", egypt.e164)
        assertFalse(egypt.isYemeni)

        val us = PhoneNumberNormalizer.normalize("+1-415-555-2671") as PhoneNormalizationResult.Valid
        assertEquals("+14155552671", us.e164)
        assertFalse(us.isYemeni)
    }

    @Test
    fun `rejects invalid phone numbers`() {
        val badInputs = listOf("", "   ", "123", "abc", "+01234567", "77123")
        for (input in badInputs) {
            val res = PhoneNumberNormalizer.normalize(input)
            assertTrue("Expected invalid for '$input'", res is PhoneNormalizationResult.Invalid)
        }
    }

    @Test
    fun `builds otp message from template`() {
        val msg = PhoneNumberNormalizer.buildMessageBody(
            template = "رمزك في حساب العامل الذكي هو: {code}",
            otpCode = "918273"
        )
        assertEquals("رمزك في حساب العامل الذكي هو: 918273", msg)
    }
}
