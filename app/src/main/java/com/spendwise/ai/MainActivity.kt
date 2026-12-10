
package com.spendwise.ai

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.*
import android.text.InputType

class MainActivity : Activity() {

    private val green = Color.rgb(16, 105, 72)
    private val currency = "₹"
    private val expenses = mutableListOf<Pair<String, Double>>()
    private lateinit var totalText: TextView
    private lateinit var historyText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 35, 22, 20)
            setBackgroundColor(Color.rgb(247, 249, 247))
        }

        val title = TextView(this).apply {
            text = "SpendWise AI"
            textSize = 28f
            setTypeface(null, Typeface.BOLD)
            setTextColor(green)
        }
        root.addView(title)

        root.addView(TextView(this).apply {
            text = "Your smart expense companion"
            textSize = 14f
            setTextColor(Color.DKGRAY)
        })

        totalText = TextView(this).apply {
            text = "MONTHLY SPENDING\n₹0.00"
            textSize = 24f
            setTextColor(Color.WHITE)
            setPadding(22, 30, 22, 30)
            setBackgroundColor(green)
        }

        root.addView(totalText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 180
        ).apply { topMargin = 25 })

        val scan = Button(this).apply {
            text = "Upload Bill"
            setOnClickListener { openFilePicker() }
        }
        root.addView(scan, buttonParams())

        val add = Button(this).apply {
            text = "Add Expense"
            setOnClickListener { addExpense() }
        }
        root.addView(add, buttonParams())

        historyText = TextView(this).apply {
            text = "\nRecent Expenses\n\nNo expenses yet."
            textSize = 17f
            setTextColor(Color.DKGRAY)
        }
        root.addView(historyText)

        setContentView(root)
    }

    private fun buttonParams() =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 14 }

    private fun openFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "image/jpeg",
                    "image/png",
                    "image/heic",
                    "application/pdf"
                )
            )
        }
        startActivityForResult(intent, 100)
    }

    private fun addExpense() {
        val input = EditText(this).apply {
            hint = "Enter amount in INR"
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_FLAG_DECIMAL
        }

        AlertDialog.Builder(this)
            .setTitle("Add Expense")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val amount = input.text.toString().toDoubleOrNull()

                if (amount != null && amount > 0) {
                    expenses.add(Pair("Manual expense", amount))
                    refreshExpenses()
                } else {
                    Toast.makeText(
                        this,
                        "Enter a valid amount",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshExpenses() {
        val total = expenses.sumOf { it.second }
        totalText.text = "MONTHLY SPENDING\n$currency${"%.2f".format(total)}"

        historyText.text = buildString {
            append("\nRecent Expenses\n\n")
            expenses.asReversed().forEach {
                append("${it.first}  $currency${"%.2f".format(it.second)}\n")
            }
        }
    }
}
