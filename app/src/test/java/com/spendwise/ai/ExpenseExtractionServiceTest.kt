package com.spendwise.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ExpenseExtractionServiceTest {
    @Test
    fun extractsIndianReceiptTotalsGstAndInvoiceMetadata() {
        val receipt = """
            TAX INVOICE
            Green Basket Market
            Invoice No: GB-4821
            Date: 21/11/2026
            Subtotal ₹1,000.00
            CGST 9% ₹90.00
            SGST 9% ₹90.00
            UPI
            Grand Total ₹1,180.00
        """.trimIndent()

        val result = ExpenseExtractionService.fromReceipt(receipt)

        assertEquals("Green Basket Market", result.merchant)
        assertEquals(1180.0, result.amount!!, 0.001)
        assertEquals(1000.0, result.subtotal!!, 0.001)
        assertEquals(180.0, result.taxAmount!!, 0.001)
        assertEquals("GB-4821", result.receiptNumber)
        assertEquals("UPI", result.paymentMethod)
        assertEquals("INR", result.currency)
        assertEquals("Food", result.category)
        assertNotNull(result.transactionDate)
        assertEquals(64, result.fingerprint.length)
    }

    @Test
    fun parsesSpokenExpenseAndKeepsReviewableDescription() {
        val result = ExpenseExtractionService.fromSpeech("I spent 500 rupees on groceries today.")

        assertEquals(500.0, result.amount!!, 0.001)
        assertEquals("groceries", result.merchant)
        assertEquals("Food", result.category)
        assertEquals("I spent 500 rupees on groceries today", result.description)
    }

    @Test
    fun fingerprintsAreStableAndDifferentReceiptsRemainDistinct() {
        val first = ExpenseExtractionService.fromReceipt("Market\nTotal ₹500")
        val same = ExpenseExtractionService.fromReceipt("Market\nTotal 500")
        val other = ExpenseExtractionService.fromReceipt("Market\nTotal ₹501")

        assertEquals(first.fingerprint, same.fingerprint)
        assertNotEquals(first.fingerprint, other.fingerprint)
    }
}
