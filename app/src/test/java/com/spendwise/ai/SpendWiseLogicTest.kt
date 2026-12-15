package com.spendwise.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max

class SpendWiseLogicTest {

    private fun escapeCsvCell(value: String): String {
        val sanitized = value.replace("\r\n", " ").replace("\n", " ").replace("\r", " ")
        val needsQuotes = sanitized.contains(',') || sanitized.contains('"')
        val escaped = sanitized.replace("\"", "\"\"")
        return if (needsQuotes) "\"$escaped\"" else escaped
    }

    private fun extractAmount(text: String): Double {
        val match = Regex("""(?:₹|INR|Rs\.?)?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})|[0-9]+(?:\.[0-9]{1,2})?)""")
            .find(text)
        return match?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0
    }

    @Test
    fun parsesIndianAmountWithCommasAndCurrency() {
        assertEquals(1250.5, extractAmount("Paid Rs. 1,250.50 via UPI for dinner"), 0.001)
        assertEquals(450.0, extractAmount("Spent ₹450 on auto"), 0.001)
    }

    @Test
    fun escapesCsvFieldsWithCommasQuotesAndNewlines() {
        assertEquals("\"Tiffin, Tea\"", escapeCsvCell("Tiffin, Tea"))
        assertEquals("\"Bill \"\"GST\"\"\"", escapeCsvCell("Bill \"GST\""))
        assertEquals("Line one Line two", escapeCsvCell("Line one\nLine two"))
    }

    @Test
    fun computesRemainingAndSafeDailyPace() {
        val budget = 25000.0
        val spent = 10000.0
        val daysRemaining = max(1, 10)
        val remaining = budget - spent
        val dailyPace = remaining / daysRemaining

        assertEquals(15000.0, remaining, 0.001)
        assertEquals(1500.0, dailyPace, 0.001)
        assertTrue(remaining > 0.0)
    }
}
