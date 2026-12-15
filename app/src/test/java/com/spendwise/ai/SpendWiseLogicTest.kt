package com.spendwise.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

class SpendWiseLogicTest {

    private data class TestEntry(
        val id: String,
        val title: String,
        val amount: Double,
        val category: String,
        val kind: String,
        val date: Long = 1_700_000_000_000L,
        val receiptNumber: String = "",
        val subtotal: Double? = null,
        val taxAmount: Double? = null,
        val paymentMethod: String = "",
        val currency: String = "INR",
        val description: String = "",
        val receiptFingerprint: String = ""
    )

    private val categories = listOf(
        "Food",
        "Transport",
        "Shopping",
        "Bills",
        "Health",
        "Entertainment",
        "Other"
    )

    private val numberPattern = Regex("""[0-9]+(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?""")

    private fun extractNumberFromLine(line: String): Double? {
        return numberPattern.find(line)?.value?.replace(",", "")?.toDoubleOrNull()
    }

    private fun parseNaturalLanguageEntry(text: String): TestEntry {
        val currencyMatch = Regex(
            """(?:₹|INR|Rs\.?)\s*([0-9]+(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?)""",
            RegexOption.IGNORE_CASE
        ).find(text)

        val amount = currencyMatch?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
            ?: extractNumberFromLine(text)
            ?: 0.0

        val isIncome = listOf("salary", "credited", "received", "income", "refund")
            .any { text.contains(it, ignoreCase = true) }

        val paymentMethod = when {
            listOf("upi", "gpay", "phonepe", "paytm").any { text.contains(it, ignoreCase = true) } -> "UPI"
            listOf("card", "credit", "debit").any { text.contains(it, ignoreCase = true) } -> "Card"
            text.contains("cash", ignoreCase = true) -> "Cash"
            else -> "UPI"
        }

        val category = when {
            isIncome -> "Other"
            listOf("food", "lunch", "dinner", "breakfast", "coffee", "biryani", "cafe", "tiffin")
                .any { text.contains(it, ignoreCase = true) } -> "Food"
            listOf("petrol", "diesel", "fuel", "auto", "bus", "cab", "uber", "ola")
                .any { text.contains(it, ignoreCase = true) } -> "Transport"
            listOf("bill", "electricity", "power", "wifi", "internet", "recharge")
                .any { text.contains(it, ignoreCase = true) } -> "Bills"
            listOf("medicine", "pharmacy", "doctor", "hospital", "health")
                .any { text.contains(it, ignoreCase = true) } -> "Health"
            listOf("movie", "game", "ott", "ticket")
                .any { text.contains(it, ignoreCase = true) } -> "Entertainment"
            listOf("shop", "clothes", "amazon", "flipkart", "grocery")
                .any { text.contains(it, ignoreCase = true) } -> "Shopping"
            else -> "Other".takeIf { it in categories } ?: "Other"
        }

        val cleanTitle = text
            .replace(Regex("""(?i)\b(paid|spent|received|credited|via|using|for|on|rs\.?|inr)\b"""), " ")
            .replace("₹", " ")
            .replace(numberPattern, " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(36)
            .ifBlank { category }

        return TestEntry(
            id = "test-id",
            title = cleanTitle,
            amount = amount,
            category = category,
            kind = if (isIncome) "income" else "expense",
            paymentMethod = paymentMethod,
            description = text
        )
    }

    private fun extractReceiptNumber(lines: List<String>): String {
        val labelRegex = Regex(
            """(?i)\b(?:inv(?:oice)?|bill|receipt|rcpt|txn|ref)(?:\s*(?:no\.?|num|number|#))?[\s:.-]*([A-Za-z0-9][A-Za-z0-9/_-]{2,23})"""
        )
        for (line in lines) {
            if (line.contains("gstin", ignoreCase = true)) continue
            val match = labelRegex.find(line)
            if (match != null) {
                val candidate = match.groupValues[1].trim('-', '.', ':', '#')
                if (candidate.length >= 3) {
                    return candidate
                }
            }
        }
        return ""
    }

    private fun parseReceiptText(rawText: String, sourceUri: String): TestEntry {
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val merchantLine = lines.firstOrNull { line ->
            line.any { it.isLetter() } &&
                !line.contains("invoice", ignoreCase = true) &&
                !line.contains("receipt", ignoreCase = true) &&
                !line.contains("gst", ignoreCase = true) &&
                !line.contains("subtotal", ignoreCase = true)
        } ?: "Scanned Receipt"

        val receiptNumber = extractReceiptNumber(lines)

        val subtotal = lines.firstNotNullOfOrNull { line ->
            if (line.contains("subtotal", ignoreCase = true) || line.contains("sub total", ignoreCase = true)) {
                extractNumberFromLine(line)
            } else {
                null
            }
        }

        val taxMatches = lines.mapNotNull { line ->
            val isTaxLine = listOf("gst", "cgst", "sgst", "igst", "tax")
                .any { line.contains(it, ignoreCase = true) }
            if (isTaxLine && !line.contains("gstin", ignoreCase = true)) {
                extractNumberFromLine(line)
            } else {
                null
            }
        }
        val taxAmount = if (taxMatches.isNotEmpty()) taxMatches.sum() else null

        val totalCandidates = mutableListOf<Double>()
        val fallbackCandidates = mutableListOf<Double>()
        lines.reversed().forEach { line ->
            val looksLikeTotal = listOf("total", "grand", "amount", "₹", "rs")
                .any { line.contains(it, ignoreCase = true) }
            numberPattern.findAll(line).forEach { match ->
                val cleaned = match.value.replace(",", "").toDoubleOrNull()
                if (cleaned != null && cleaned > 0.0) {
                    if (looksLikeTotal) totalCandidates.add(cleaned) else fallbackCandidates.add(cleaned)
                }
            }
        }

        val amount = totalCandidates.firstOrNull()
            ?: fallbackCandidates.firstOrNull()
            ?: if (subtotal != null || taxAmount != null) (subtotal ?: 0.0) + (taxAmount ?: 0.0) else 0.0

        val guessedCategory = when {
            listOf("food", "cafe", "restaurant", "tiffin", "biryani")
                .any { rawText.contains(it, ignoreCase = true) } -> "Food"
            listOf("fuel", "petrol", "diesel", "uber", "ola")
                .any { rawText.contains(it, ignoreCase = true) } -> "Transport"
            listOf("pharmacy", "hospital", "medical")
                .any { rawText.contains(it, ignoreCase = true) } -> "Health"
            listOf("bill", "electricity", "recharge", "gst")
                .any { rawText.contains(it, ignoreCase = true) } -> "Bills"
            else -> "Shopping"
        }

        val normalizedSig = rawText.lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9.]+"""), " ")
            .trim()
            .take(180)
        val fingerprintSource = if (normalizedSig.isNotBlank()) {
            "${receiptNumber.uppercase(Locale.US)}|${"%.2f".format(Locale.US, amount)}|$normalizedSig"
        } else {
            "$sourceUri|${"%.2f".format(Locale.US, amount)}"
        }
        val fingerprint = UUID.nameUUIDFromBytes(fingerprintSource.toByteArray()).toString()

        return TestEntry(
            id = "ocr-id",
            title = merchantLine.take(40),
            amount = amount,
            category = guessedCategory,
            kind = "expense",
            receiptNumber = receiptNumber,
            subtotal = subtotal,
            taxAmount = taxAmount,
            paymentMethod = if (rawText.contains("upi", ignoreCase = true)) "UPI" else "Camera OCR",
            description = rawText.take(300),
            receiptFingerprint = fingerprint
        )
    }

    private fun findDuplicate(
        existingEntries: List<TestEntry>,
        candidate: TestEntry,
        ignoreId: String? = null
    ): TestEntry? {
        return existingEntries.firstOrNull { existing ->
            existing.id != ignoreId && (
                (candidate.receiptFingerprint.isNotBlank() && existing.receiptFingerprint == candidate.receiptFingerprint) ||
                    (candidate.receiptNumber.isNotBlank() &&
                        existing.receiptNumber.equals(candidate.receiptNumber, ignoreCase = true) &&
                        abs(existing.amount - candidate.amount) < 0.01)
                )
        }
    }

    private fun escapeCsvCell(value: String): String {
        val sanitized = value.replace("\r\n", " ").replace("\n", " ").replace("\r", " ")
        val needsQuotes = sanitized.contains(',') || sanitized.contains('"')
        val escaped = sanitized.replace("\"", "\"\"")
        return if (needsQuotes) "\"$escaped\"" else escaped
    }

    @Test
    fun parsesNaturalLanguageExpenseAndIncome() {
        val expense = parseNaturalLanguageEntry("Paid Rs. 1,450.50 via UPI for dinner at cafe")
        assertEquals("expense", expense.kind)
        assertEquals(1450.50, expense.amount, 0.001)
        assertEquals("Food", expense.category)
        assertEquals("UPI", expense.paymentMethod)

        val income = parseNaturalLanguageEntry("Salary credited ₹55,000")
        assertEquals("income", income.kind)
        assertEquals(55000.0, income.amount, 0.001)
        assertEquals("Other", income.category)
    }

    @Test
    fun parsesReceiptNumberSubtotalGstAndTotal() {
        val receiptText = """
            Udupi Tiffin House
            GSTIN: 29ABCDE1234F1Z5
            Invoice No: INV-2026-089
            Subtotal: Rs. 400.00
            CGST: 10.00
            SGST: 10.00
            Grand Total: ₹420.00
            Paid via UPI
        """.trimIndent()

        val parsed = parseReceiptText(receiptText, "receipt_1.jpg")
        assertEquals("Udupi Tiffin House", parsed.title)
        assertEquals("INV-2026-089", parsed.receiptNumber)
        assertNotNull(parsed.subtotal)
        assertEquals(400.0, parsed.subtotal!!, 0.001)
        assertNotNull(parsed.taxAmount)
        assertEquals(20.0, parsed.taxAmount!!, 0.001)
        assertEquals(420.0, parsed.amount, 0.001)
        assertEquals("Food", parsed.category)
        assertEquals("UPI", parsed.paymentMethod)
        assertTrue(parsed.receiptFingerprint.isNotBlank())
    }

    @Test
    fun detectsDuplicateReceiptsByFingerprintOrInvoiceAndAmount() {
        val text = "Cafe Receipt #RCP-101\nSubtotal 200\nGST 10\nTotal 210"
        val first = parseReceiptText(text, "scan_a.jpg").copy(id = "e1")
        val second = parseReceiptText(text, "scan_b.jpg").copy(id = "e2")

        val dupByFingerprint = findDuplicate(listOf(first), second)
        assertNotNull(dupByFingerprint)
        assertEquals("e1", dupByFingerprint?.id)

        val editedSameInvoice = TestEntry(
            id = "e3",
            title = "Cafe",
            amount = 210.0,
            category = "Food",
            kind = "expense",
            receiptNumber = "RCP-101",
            receiptFingerprint = "different-hash"
        )
        val dupByInvoice = findDuplicate(listOf(first), editedSameInvoice)
        assertNotNull(dupByInvoice)
        assertEquals("e1", dupByInvoice?.id)

        val distinctEntry = editedSameInvoice.copy(id = "e4", receiptNumber = "RCP-102", amount = 500.0)
        assertNull(findDuplicate(listOf(first), distinctEntry))
        assertFalse(first.receiptFingerprint == distinctEntry.receiptFingerprint)
    }

    @Test
    fun escapesCsvCellsProperly() {
        assertEquals("PlainText", escapeCsvCell("PlainText"))
        assertEquals("\"Idly, Sambar\"", escapeCsvCell("Idly, Sambar"))
        assertEquals("\"Quote \"\"Test\"\"\"", escapeCsvCell("Quote \"Test\""))
        assertEquals("Row 1 Row 2 Row 3", escapeCsvCell("Row 1\r\nRow 2\nRow 3"))
    }
}
