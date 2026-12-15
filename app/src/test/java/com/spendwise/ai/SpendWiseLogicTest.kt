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

    private fun extractNumberFromLine(line: String): Double? {
        val match = Regex("""([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})|[0-9]+(?:\.[0-9]{1,2})?)""")
            .find(line)
        return match?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
    }

    private fun parseNaturalLanguageEntry(text: String): TestEntry {
        val amountMatch = Regex("""(?:₹|INR|Rs\.?)?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})|[0-9]+(?:\.[0-9]{1,2})?)""")
            .find(text)
        val amount = amountMatch?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0

        val isIncome = text.contains("salary", true) ||
            text.contains("credited", true) ||
            text.contains("received", true) ||
            text.contains("income", true) ||
            text.contains("refund", true)

        val paymentMethod = when {
            text.contains("upi", true) ||
                text.contains("gpay", true) ||
                text.contains("phonepe", true) ||
                text.contains("paytm", true) -> "UPI"
            text.contains("card", true) ||
                text.contains("credit", true) ||
                text.contains("debit", true) -> "Card"
            text.contains("cash", true) -> "Cash"
            else -> "UPI"
        }

        val category = when {
            isIncome -> "Other"
            text.contains("food", true) ||
                text.contains("lunch", true) ||
                text.contains("dinner", true) ||
                text.contains("breakfast", true) ||
                text.contains("coffee", true) ||
                text.contains("biryani", true) ||
                text.contains("cafe", true) ||
                text.contains("tiffin", true) -> "Food"
            text.contains("petrol", true) ||
                text.contains("diesel", true) ||
                text.contains("fuel", true) ||
                text.contains("auto", true) ||
                text.contains("bus", true) ||
                text.contains("cab", true) ||
                text.contains("uber", true) ||
                text.contains("ola", true) -> "Transport"
            text.contains("bill", true) ||
                text.contains("electricity", true) ||
                text.contains("power", true) ||
                text.contains("wifi", true) ||
                text.contains("internet", true) ||
                text.contains("recharge", true) -> "Bills"
            text.contains("medicine", true) ||
                text.contains("pharmacy", true) ||
                text.contains("doctor", true) ||
                text.contains("hospital", true) ||
                text.contains("health", true) -> "Health"
            text.contains("movie", true) ||
                text.contains("game", true) ||
                text.contains("ott", true) ||
                text.contains("ticket", true) -> "Entertainment"
            text.contains("shop", true) ||
                text.contains("clothes", true) ||
                text.contains("amazon", true) ||
                text.contains("flipkart", true) ||
                text.contains("grocery", true) -> "Shopping"
            else -> "Other".takeIf { it in categories } ?: "Other"
        }

        val cleanTitle = text
            .replace(Regex("""(?i)\b(paid|spent|received|credited|via|using|for|on|rs\.?|inr|₹)\b"""), " ")
            .replace(Regex("""[0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?"""), " ")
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

    private fun parseReceiptText(rawText: String, sourceUri: String): TestEntry {
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val merchantLine = lines.firstOrNull { line ->
            line.any { it.isLetter() } &&
                !line.contains("invoice", ignoreCase = true) &&
                !line.contains("receipt", ignoreCase = true) &&
                !line.contains("gst", ignoreCase = true) &&
                !line.contains("subtotal", ignoreCase = true)
        } ?: "Scanned Receipt"

        val receiptNumber = lines.firstNotNullOfOrNull { line ->
            Regex("""(?i)\b(?:inv(?:oice)?|bill|receipt|rcpt|txn|ref)(?:\s*(?:no\.?|num|number|#))?[\s:.-]*([A-Z0-9/-]{3,24})\b""")
                .find(line)
                ?.groupValues
                ?.get(1)
        }.orEmpty()

        val subtotal = lines.firstNotNullOfOrNull { line ->
            if (line.contains("subtotal", ignoreCase = true) || line.contains("sub total", ignoreCase = true)) {
                extractNumberFromLine(line)
            } else {
                null
            }
        }

        val taxMatches = lines.mapNotNull { line ->
            val isTaxLine = line.contains("gst", ignoreCase = true) ||
                line.contains("cgst", ignoreCase = true) ||
                line.contains("sgst", ignoreCase = true) ||
                line.contains("igst", ignoreCase = true) ||
                line.contains("tax", ignoreCase = true)
            if (isTaxLine && !line.contains("gstin", ignoreCase = true)) {
                extractNumberFromLine(line)
            } else {
                null
            }
        }
        val taxAmount = if (taxMatches.isNotEmpty()) taxMatches.sum() else null

        val numberRegex = Regex(
            """(?:₹|INR|Rs\.?|Total|Grand Total|Amount)?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})|[0-9]+(?:\.[0-9]{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        val candidates = mutableListOf<Double>()

        lines.reversed().forEach { line ->
            val looksLikeTotal = line.contains("total", ignoreCase = true) ||
                line.contains("grand", ignoreCase = true) ||
                line.contains("amount", ignoreCase = true) ||
                line.contains("₹") ||
                line.contains("rs", ignoreCase = true)
            numberRegex.findAll(line).forEach { match ->
                val cleaned = match.groupValues[1].replace(",", "").toDoubleOrNull()
                if (cleaned != null && cleaned > 0.0) {
                    if (looksLikeTotal) candidates.add(0, cleaned) else candidates.add(cleaned)
                }
            }
        }

        val amount = candidates.firstOrNull()
            ?: if (subtotal != null || taxAmount != null) (subtotal ?: 0.0) + (taxAmount ?: 0.0) else 0.0

        val guessedCategory = when {
            rawText.contains("food", ignoreCase = true) ||
                rawText.contains("cafe", ignoreCase = true) ||
                rawText.contains("restaurant", ignoreCase = true) ||
                rawText.contains("tiffin", ignoreCase = true) ||
                rawText.contains("biryani", ignoreCase = true) -> "Food"
            rawText.contains("fuel", ignoreCase = true) ||
                rawText.contains("petrol", ignoreCase = true) ||
                rawText.contains("diesel", ignoreCase = true) ||
                rawText.contains("uber", ignoreCase = true) ||
                rawText.contains("ola", ignoreCase = true) -> "Transport"
            rawText.contains("pharmacy", ignoreCase = true) ||
                rawText.contains("hospital", ignoreCase = true) ||
                rawText.contains("medical", ignoreCase = true) -> "Health"
            rawText.contains("bill", ignoreCase = true) ||
                rawText.contains("electricity", ignoreCase = true) ||
                rawText.contains("recharge", ignoreCase = true) ||
                rawText.contains("gst", ignoreCase = true) -> "Bills"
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

    private fun filterEntries(
        items: List<TestEntry>,
        category: String = "All",
        kind: String = "All",
        payment: String = "All",
        query: String = ""
    ): List<TestEntry> {
        val needle = query.trim().lowercase(Locale.US)
        return items.filter { item ->
            val matchesCategory = category == "All" || item.category.equals(category, ignoreCase = true)
            val matchesKind = when (kind) {
                "Expense" -> item.kind.equals("expense", ignoreCase = true)
                "Income" -> item.kind.equals("income", ignoreCase = true)
                else -> true
            }
            val matchesPayment = payment == "All" || item.paymentMethod.equals(payment, ignoreCase = true)
            val matchesSearch = needle.isEmpty() ||
                item.title.lowercase(Locale.US).contains(needle) ||
                item.category.lowercase(Locale.US).contains(needle) ||
                item.paymentMethod.lowercase(Locale.US).contains(needle) ||
                item.receiptNumber.lowercase(Locale.US).contains(needle) ||
                item.description.lowercase(Locale.US).contains(needle)

            matchesCategory && matchesKind && matchesPayment && matchesSearch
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
    fun filtersEntriesByCategoryKindPaymentAndSearchQuery() {
        val sample = listOf(
            TestEntry("1", "Benne Dose", 120.0, "Food", "expense", receiptNumber = "INV-1", paymentMethod = "UPI"),
            TestEntry("2", "Petrol Pump", 650.0, "Transport", "expense", receiptNumber = "INV-2", paymentMethod = "Card"),
            TestEntry("3", "Freelance Payout", 12000.0, "Other", "income", paymentMethod = "UPI")
        )

        val foodUpi = filterEntries(sample, category = "Food", kind = "Expense", payment = "UPI")
        assertEquals(1, foodUpi.size)
        assertEquals("1", foodUpi.first().id)

        val byInvoice = filterEntries(sample, query = "inv-2")
        assertEquals(1, byInvoice.size)
        assertEquals("Petrol Pump", byInvoice.first().title)

        val incomeOnly = filterEntries(sample, kind = "Income")
        assertEquals(1, incomeOnly.size)
        assertEquals("3", incomeOnly.first().id)
    }

    @Test
    fun escapesCsvCellsProperly() {
        assertEquals("PlainText", escapeCsvCell("PlainText"))
        assertEquals("\"Idly, Sambar\"", escapeCsvCell("Idly, Sambar"))
        assertEquals("\"Quote \"\"Test\"\"\"", escapeCsvCell("Quote \"Test\""))
        assertEquals("Row 1 Row 2 Row 3", escapeCsvCell("Row 1\r\nRow 2\nRow 3"))
    }
}
