package com.spendwise.ai

import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ExpenseExtraction(
    val merchant: String = "",
    val amount: Double? = null,
    val category: String = "Other",
    val receiptNumber: String = "",
    val transactionDate: Long? = null,
    val subtotal: Double? = null,
    val taxAmount: Double? = null,
    val paymentMethod: String = "",
    val currency: String = "INR",
    val description: String = "",
    val fingerprint: String = ""
)

/** On-device parsing kept separate from OCR so extraction strategies can be replaced. */
object ExpenseExtractionService {
    private val moneyPattern = Regex("""(?:₹|INR|Rs\.?)?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE)

    fun fromReceipt(text: String): ExpenseExtraction {
        val lines = text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        val totalLine = lines.lastOrNull { it.contains(Regex("(?i)grand\\s+total|total\\s+amount|amount\\s+due|net\\s+amount|\\btotal\\b")) }
        val merchant = lines.take(8).firstOrNull {
            it.length in 3..60 && it.any(Char::isLetter) &&
                !it.contains(Regex("(?i)tax invoice|receipt|bill no|invoice no|date|gstin|www\\.|phone|tel:"))
        }.orEmpty()
        val subtotal = amountOn(lines, Regex("(?i)sub\\s*total|taxable\\s+value"))
        val taxLines = lines.filter { it.contains(Regex("(?i)\\b(?:cgst|sgst|igst|gst|tax)\\b")) }
        val tax = taxLines.mapNotNull(::amount).takeIf { it.isNotEmpty() }?.sum()?.takeIf(::isValidAmount)
        val receiptNumber = lines.firstNotNullOfOrNull { line ->
            Regex("(?i)(?:invoice|receipt|bill)\\s*(?:no\\.?|number|#)\\s*[:#-]?\\s*([a-z0-9/-]{3,30})")
                .find(line)?.groupValues?.getOrNull(1)
        }.orEmpty()
        val paymentMethod = when {
            lines.any { it.contains(Regex("(?i)upi|phonepe|google\\s*pay|paytm")) } -> "UPI"
            lines.any { it.contains(Regex("(?i)credit\\s*card")) } -> "Credit card"
            lines.any { it.contains(Regex("(?i)debit\\s*card")) } -> "Debit card"
            lines.any { it.contains(Regex("(?i)cash")) } -> "Cash"
            else -> ""
        }
        val normalized = text.lowercase(Locale.ROOT)
        val category = when {
            listOf("restaurant", "cafe", "food", "grocery", "groceries", "basket", "supermarket", "swiggy", "zomato").any(normalized::contains) -> "Food"
            listOf("petrol", "fuel", "uber", "ola", "transport", "parking").any(normalized::contains) -> "Transport"
            listOf("electricity", "water bill", "internet", "broadband", "gas bill").any(normalized::contains) -> "Bills"
            listOf("pharmacy", "hospital", "clinic", "medical").any(normalized::contains) -> "Health"
            listOf("cinema", "movie", "entertainment").any(normalized::contains) -> "Entertainment"
            listOf("clothing", "apparel", "retail", "shopping").any(normalized::contains) -> "Shopping"
            else -> "Other"
        }
        return ExpenseExtraction(
            merchant = merchant,
            amount = totalLine?.let(::amount)?.takeIf(::isValidAmount)
                ?: lines.asReversed().take(8).firstNotNullOfOrNull { amount(it)?.takeIf(::isValidAmount) },
            category = category,
            receiptNumber = receiptNumber,
            transactionDate = extractDate(lines),
            subtotal = subtotal,
            taxAmount = tax,
            paymentMethod = paymentMethod,
            currency = if (text.contains(Regex("(?i)USD|US\\$|\\$"))) "USD" else "INR",
            description = lines.take(3).joinToString(" · ").take(240),
            fingerprint = fingerprint(text)
        )
    }

    fun fromSpeech(text: String): ExpenseExtraction {
        val normalized = text.lowercase(Locale.ROOT)
        val amount = moneyPattern.find(text)?.groupValues?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()
        val category = when {
            listOf("food", "restaurant", "lunch", "dinner", "coffee", "grocer", "grocery").any(normalized::contains) -> "Food"
            listOf("petrol", "fuel", "cab", "taxi", "bus", "train", "transport").any(normalized::contains) -> "Transport"
            listOf("electricity", "bill", "internet", "rent").any(normalized::contains) -> "Bills"
            listOf("doctor", "medicine", "health", "pharmacy").any(normalized::contains) -> "Health"
            listOf("movie", "music", "entertainment").any(normalized::contains) -> "Entertainment"
            listOf("shopping", "clothes", "store").any(normalized::contains) -> "Shopping"
            else -> "Other"
        }
        val description = text.trim().trimEnd('.', '!', '?')
        val merchant = Regex(
            """\b(?:on|for)\s+(.+?)(?:\s+(?:today|yesterday|on\s+\d{1,2}[/.-]\d{1,2}(?:[/.-]\d{2,4})?))?$""",
            RegexOption.IGNORE_CASE
        ).find(description)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val date = when {
            normalized.contains("yesterday") -> System.currentTimeMillis() - 24L * 60 * 60 * 1000
            normalized.contains("today") -> System.currentTimeMillis()
            Regex("""\b\d{1,2}[/.-]\d{1,2}(?:[/.-]\d{2,4})?\b""").containsMatchIn(text) -> extractDate(listOf(text))
            else -> null
        }
        return ExpenseExtraction(
            merchant = merchant.ifBlank { category },
            amount = amount?.takeIf(::isValidAmount),
            category = category,
            transactionDate = date,
            currency = "INR",
            description = description.take(240)
        )
    }

    private fun amountOn(lines: List<String>, label: Regex): Double? =
        lines.lastOrNull(label::containsMatchIn)?.let(::amount)?.takeIf(::isValidAmount)

    private fun amount(line: String): Double? =
        moneyPattern.findAll(line).lastOrNull()?.groupValues?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()

    private fun isValidAmount(value: Double) = value > 0 && value < 10_000_000

    private fun extractDate(lines: List<String>): Long? {
        val pattern = Regex("""\b(\d{1,2})[/.-](\d{1,2})[/.-](\d{2,4})\b|\b(20\d{2})-(\d{1,2})-(\d{1,2})\b""")
        for (line in lines) {
            val match = pattern.find(line) ?: continue
            val date = if (match.groupValues[4].isNotEmpty()) {
                "${match.groupValues[4]}-${match.groupValues[5]}-${match.groupValues[6]}"
            } else {
                val year = match.groupValues[3].toIntOrNull() ?: continue
                val fullYear = if (year < 100) 2000 + year else year
                "%02d/%02d/%04d".format(Locale.US, match.groupValues[1].toInt(), match.groupValues[2].toInt(), fullYear)
            }
            val formats = if (date.contains('-') && date.startsWith("20")) arrayOf("yyyy-MM-dd") else arrayOf("dd/MM/yyyy", "MM/dd/yyyy")
            for (format in formats) {
                val parsed = runCatching {
                    SimpleDateFormat(format, Locale.US).apply { isLenient = false }.parse(date)?.time
                }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        return null
    }

    private fun fingerprint(text: String): String {
        val normalized = text.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")
        if (normalized.isBlank()) return ""
        return MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
