package com.spendwise.ai

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private data class Entry(
    val id: String,
    val title: String,
    val amount: Double,
    val category: String,
    val kind: String,
    val date: Long,
    val receiptNumber: String = "",
    val subtotal: Double? = null,
    val taxAmount: Double? = null,
    val paymentMethod: String = "",
    val currency: String = "INR",
    val description: String = "",
    val receiptFingerprint: String = ""
)

class MainActivity : Activity() {
    companion object {
        private const val REQ_PICK_RECEIPT = 1004
    }

    private val prefs by lazy { getSharedPreferences("spendwise", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private val categories = listOf("Food", "Transport", "Shopping", "Bills", "Health", "Entertainment", "Other")

    private val green = Color.rgb(19, 105, 78)
    private val softGreen = Color.rgb(225, 242, 235)
    private val ink = Color.rgb(28, 43, 39)
    private val muted = Color.rgb(111, 126, 120)
    private val page = Color.rgb(245, 248, 246)
    private val cardBg = Color.WHITE
    private val danger = Color.rgb(176, 42, 42)
    private val borderColor = Color.rgb(222, 230, 226)

    private val currencyFormatter = NumberFormat.getCurrencyInstance(Locale("en", "IN")).apply {
        maximumFractionDigits = 2
    }
    private val dateFormatter = SimpleDateFormat("dd MMM yyyy", Locale("en", "IN"))

    private val entries = mutableListOf<Entry>()
    private var budget = 25000.0
    private var activeScreen = "Overview" // "Overview" or "Analytics"
    private var selectedCategory = "All"
    private var accessToken: String? = null
    private var userId: String? = null
    private var activeDialog: AlertDialog? = null

    private val oauthRedirectUri = "spendwise://login-callback"
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accessToken = prefs.getString("access_token", null)
        userId = prefs.getString("user_id", null)
        budget = prefs.getFloat("monthly_budget", 25000f).toDouble()

        loadLocalEntries()
        render()
        handleOAuthCallback(intent)

        if (accessToken != null && userId != null) {
            restoreSession()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent ?: return
        setIntent(intent)
        handleOAuthCallback(intent)
    }

    @Deprecated("Deprecated in Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_RECEIPT && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            runOcrOnReceiptUri(uri)
        }
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun saveLocalEntries() {
        val array = JSONArray()
        entries.forEach { e ->
            array.put(JSONObject().apply {
                put("id", e.id)
                put("title", e.title)
                put("amount", e.amount)
                put("category", e.category)
                put("kind", e.kind)
                put("date", e.date)
                put("receiptNumber", e.receiptNumber)
                put("subtotal", e.subtotal ?: JSONObject.NULL)
                put("taxAmount", e.taxAmount ?: JSONObject.NULL)
                put("paymentMethod", e.paymentMethod)
                put("currency", e.currency)
                put("description", e.description)
                put("receiptFingerprint", e.receiptFingerprint)
            })
        }
        prefs.edit().putString("entries_json", array.toString()).apply()
    }

    private fun loadLocalEntries() {
        entries.clear()
        val raw = prefs.getString("entries_json", null) ?: return
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                entries.add(
                    Entry(
                        id = obj.optString("id"),
                        title = obj.optString("title"),
                        amount = obj.optDouble("amount", 0.0),
                        category = obj.optString("category", "Other").takeIf { it in categories } ?: "Other",
                        kind = obj.optString("kind", "expense"),
                        date = obj.optLong("date", 0L),
                        receiptNumber = obj.optString("receiptNumber", ""),
                        subtotal = if (obj.has("subtotal") && !obj.isNull("subtotal")) obj.optDouble("subtotal") else null,
                        taxAmount = if (obj.has("taxAmount") && !obj.isNull("taxAmount")) obj.optDouble("taxAmount") else null,
                        paymentMethod = obj.optString("paymentMethod", ""),
                        currency = obj.optString("currency", "INR"),
                        description = obj.optString("description", ""),
                        receiptFingerprint = obj.optString("receiptFingerprint", "")
                    )
                )
            }
        } catch (_: Exception) {
            // Keep UI usable if local cache is malformed
        }
    }

    private fun launchReceiptPicker() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        startActivityForResult(Intent.createChooser(intent, "Select Bill or Receipt"), REQ_PICK_RECEIPT)
    }

    private fun runOcrOnReceiptUri(uri: Uri) {
        updateStatus("Scanning receipt image...")
        worker.execute {
            try {
                // Uses ML Kit TextRecognition via reflection if included in Gradle;
                // falls back gracefully to manual entry pre-filled with image URI.
                val extractedText = recognizeTextWithMlKitIfAvailable(uri)
                val parsed = parseReceiptText(extractedText, uri.toString())
                runOnUiThread {
                    if (extractedText.isNotBlank()) {
                        updateStatus("OCR extracted total ${currencyFormatter.format(parsed.amount)}")
                    } else {
                        updateStatus("Image attached · Enter amount or paste bill text")
                    }
                    showEntryDialog(prefill = parsed)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateStatus("OCR note: ${e.message ?: "enter details manually"}")
                    showEntryDialog(
                        prefill = Entry(
                            id = UUID.randomUUID().toString(),
                            title = "Scanned Bill",
                            amount = 0.0,
                            category = "Bills",
                            kind = "expense",
                            date = System.currentTimeMillis(),
                            paymentMethod = "UPI",
                            description = "Source: $uri"
                        )
                    )
                }
            }
        }
    }

    private fun recognizeTextWithMlKitIfAvailable(uri: Uri): String {
        return try {
            val inputImageClass = Class.forName("com.google.mlkit.vision.common.InputImage")
            val fromFilePath = inputImageClass.getMethod(
                "fromFilePath",
                android.content.Context::class.java,
                Uri::class.java
            )
            val inputImage = fromFilePath.invoke(null, this, uri)

            val textRecognitionClass = Class.forName("com.google.mlkit.vision.text.TextRecognition")
            val textRecognizerOptionsClass = Class.forName("com.google.mlkit.vision.text.latin.TextRecognizerOptions")
            val defaultOptions = textRecognizerOptionsClass.getField("DEFAULT_OPTIONS").get(null)
            val getClient = textRecognitionClass.getMethod(
                "getClient",
                Class.forName("com.google.mlkit.vision.text.TextRecognizerOptionsInterface")
            )
            val recognizer = getClient.invoke(null, defaultOptions)
            val processMethod = recognizer.javaClass.getMethod("process", inputImageClass)
            val task = processMethod.invoke(recognizer, inputImage)

            val tasksClass = Class.forName("com.google.android.gms.tasks.Tasks")
            val awaitMethod = tasksClass.getMethod("await", Class.forName("com.google.android.gms.tasks.Task"))
            val visionText = awaitMethod.invoke(null, task)
            val textField = visionText.javaClass.getMethod("getText").invoke(visionText)
            (textField as? String).orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseReceiptText(rawText: String, sourceUri: String): Entry {
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val merchantLine = lines.firstOrNull { line ->
            line.any { it.isLetter() } &&
                !line.contains("invoice", ignoreCase = true) &&
                !line.contains("receipt", ignoreCase = true) &&
                !line.contains("gst", ignoreCase = true)
        } ?: "Scanned Receipt"

        val numberRegex = Regex("""(?:₹|INR|Rs\.?|Total|Grand Total|Amount)?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})|[0-9]+(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE)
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

        val amount = candidates.firstOrNull() ?: 0.0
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

        val fingerprint = UUID.nameUUIDFromBytes("$sourceUri|$amount|${rawText.take(120)}".toByteArray()).toString()

        return Entry(
            id = UUID.randomUUID().toString(),
            title = merchantLine.take(40),
            amount = amount,
            category = guessedCategory,
            kind = "expense",
            date = System.currentTimeMillis(),
            paymentMethod = if (rawText.contains("upi", ignoreCase = true)) "UPI" else "Receipt OCR",
            description = rawText.take(300),
            receiptFingerprint = fingerprint
        )
    }

    private fun showEntryDialog(prefill: Entry? = null) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 28, 48, 12)
        }

        val titleInput = EditText(this).apply {
            hint = "Title (e.g., Lunch, Fuel, Electricity Bill)"
            setText(prefill?.title.orEmpty())
        }

        val amountInput = EditText(this).apply {
            hint = "Amount in INR"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (prefill != null && prefill.amount > 0.0) {
                setText(prefill.amount.toString())
            }
        }

        val categorySpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, categories)
            val idx = categories.indexOf(prefill?.category).takeIf { it >= 0 } ?: 0
            setSelection(idx)
        }

        val kindOptions = listOf("expense", "income")
        val kindSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, kindOptions)
            val idx = kindOptions.indexOf(prefill?.kind?.lowercase(Locale.ROOT)).takeIf { it >= 0 } ?: 0
            setSelection(idx)
        }

        val paymentInput = EditText(this).apply {
            hint = "Payment method (UPI, Cash, Card)"
            setText(prefill?.paymentMethod.orEmpty())
        }

        val notesInput = EditText(this).apply {
            hint = "Notes / OCR text (optional)"
            setText(prefill?.description.orEmpty())
        }

        form.addView(titleInput)
        form.addView(amountInput)
        form.addView(categorySpinner)
        form.addView(kindSpinner)
        form.addView(paymentInput)
        form.addView(notesInput)

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle(if (prefill != null) "Review Scanned Entry" else "New Entry")
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                val amount = amountInput.text.toString().trim().toDoubleOrNull()
                if (amount == null || amount <= 0.0) {
                    updateStatus("Enter a valid amount greater than 0")
                    return@setPositiveButton
                }

                val title = titleInput.text.toString().trim().ifBlank {
                    categorySpinner.selectedItem.toString()
                }
                val entry = Entry(
                    id = prefill?.id ?: UUID.randomUUID().toString(),
                    title = title,
                    amount = amount,
                    category = categorySpinner.selectedItem.toString(),
                    kind = kindSpinner.selectedItem.toString(),
                    date = prefill?.date ?: System.currentTimeMillis(),
                    paymentMethod = paymentInput.text.toString().trim().ifBlank { "UPI" },
                    description = notesInput.text.toString().trim(),
                    receiptFingerprint = prefill?.receiptFingerprint.orEmpty()
                )
                entries.add(0, entry)
                saveLocalEntries()
                render()
                updateStatus("Saved ${currencyFormatter.format(amount)} under ${entry.category}")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showEditBudgetDialog() {
        val currentText = if (budget % 1.0 == 0.0) budget.toLong().toString() else budget.toString()
        val input = EditText(this).apply {
            hint = "Enter monthly budget in INR"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(currentText)
            setSelection(text.length)
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(input)
        }

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("Monthly Budget")
            .setMessage("Current budget: ${currencyFormatter.format(budget)}")
            .setView(wrapper)
            .setPositiveButton("Save") { _, _ ->
                val newBudget = input.text.toString().trim().toDoubleOrNull()
                if (newBudget == null || newBudget <= 0.0) {
                    updateStatus("Enter a budget greater than 0")
                    return@setPositiveButton
                }
                budget = newBudget
                prefs.edit().putFloat("monthly_budget", budget.toFloat()).apply()
                render()
                updateStatus("Budget updated to ${currencyFormatter.format(budget)}")
            }
            .setNeutralButton("Reset (₹25,000)") { _, _ ->
                budget = 25000.0
                prefs.edit().putFloat("monthly_budget", budget.toFloat()).apply()
                render()
                updateStatus("Budget reset to ${currencyFormatter.format(budget)}")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDeleteEntry(entry: Entry) {
        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("Delete Entry?")
            .setMessage("${entry.title} · ${currencyFormatter.format(entry.amount)}")
            .setPositiveButton("Delete") { _, _ ->
                entries.removeAll { it.id == entry.id }
                saveLocalEntries()
                render()
                updateStatus("Deleted ${entry.title}")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun render() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(page)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 44, 32, 56)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        titleCol.addView(TextView(this).apply {
            text = "SpendWise AI"
            textSize = 23f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
        })

        titleCol.addView(TextView(this).apply {
            text = "${entries.size} entries · Budget ${currencyFormatter.format(budget)}"
            textSize = 12f
            setTextColor(muted)
            setPadding(0, 2, 0, 0)
        })

        val budgetBtn = pillButton("Budget", outlined = true) { showEditBudgetDialog() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = 10 }
        }

        val addBtn = pillButton("+ Add", outlined = false) { showEntryDialog() }

        headerRow.addView(titleCol)
        headerRow.addView(budgetBtn)
        headerRow.addView(addBtn)

        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 18, 0, 12)
        }

        val scanBtn = pillButton("Scan Doc (OCR)", outlined = false) { launchReceiptPicker() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = 12
            }
        }

        val screenToggleBtn = pillButton(
            if (activeScreen == "Overview") "View Analytics" else "View Overview",
            outlined = true
        ) {
            activeScreen = if (activeScreen == "Overview") "Analytics" else "Overview"
            render()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        actionBar.addView(scanBtn)
        actionBar.addView(screenToggleBtn)

        status = TextView(this).apply {
            text = "Ready · Tap any transaction to delete"
            textSize = 12f
            setTextColor(muted)
            setPadding(0, 4, 0, 18)
        }

        root.addView(headerRow)
        root.addView(actionBar)
        root.addView(status)

        if (activeScreen == "Analytics") {
            root.addView(buildAnalyticsSection())
        } else {
            root.addView(buildBudgetCard())
            root.addView(buildCategoryFilterBar())
            root.addView(buildEntriesList())
        }

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun buildBudgetCard(): LinearLayout {
        val totalSpent = entries.filter { it.kind.equals("expense", true) }.sumOf { it.amount }
        val totalIncome = entries.filter { it.kind.equals("income", true) }.sumOf { it.amount }
        val remaining = budget - totalSpent
        val ratio = if (budget > 0.0) min(1.0, totalSpent / budget) else 0.0
        val pct = (ratio * 100).toInt()

        return cardContainer(paddingV = 24, paddingH = 26, bottomMargin = 20).apply {
            setOnClickListener { showEditBudgetDialog() }

            addView(TextView(this@MainActivity).apply {
                text = "MONTHLY BUDGET · $pct% USED"
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(muted)
            })

            addView(TextView(this@MainActivity).apply {
                text = currencyFormatter.format(budget)
                textSize = 28f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ink)
                setPadding(0, 4, 0, 12)
            })

            val bar = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = pct
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    22
                ).apply { bottomMargin = 14 }
            }
            addView(bar)

            addView(TextView(this@MainActivity).apply {
                text = "Spent: ${currencyFormatter.format(totalSpent)}   ·   Income: ${currencyFormatter.format(totalIncome)}"
                textSize = 13f
                setTextColor(ink)
            })

            addView(TextView(this@MainActivity).apply {
                val msg = if (remaining >= 0) {
                    "Remaining: ${currencyFormatter.format(remaining)}"
                } else {
                    "Exceeded by: ${currencyFormatter.format(abs(remaining))}"
                }
                text = msg
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (remaining >= 0) green else danger)
                setPadding(0, 6, 0, 0)
            })
        }
    }

    private fun buildCategoryFilterBar(): HorizontalScrollView {
        val chips = listOf("All") + categories
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 16)
        }

        chips.forEach { cat ->
            val active = selectedCategory == cat
            val chip = Button(this).apply {
                text = cat
                textSize = 12f
                isAllCaps = false
                setTextColor(if (active) Color.WHITE else ink)
                background = GradientDrawable().apply {
                    setColor(if (active) green else cardBg)
                    cornerRadius = 32f
                    if (!active) setStroke(2, borderColor)
                }
                setPadding(24, 10, 24, 10)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = 10 }
                setOnClickListener {
                    selectedCategory = cat
                    render()
                }
            }
            row.addView(chip)
        }

        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun buildEntriesList(): LinearLayout {
        val filtered = if (selectedCategory == "All") {
            entries
        } else {
            entries.filter { it.category.equals(selectedCategory, ignoreCase = true) }
        }

        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        container.addView(TextView(this).apply {
            text = "Transactions (${filtered.size})"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
            setPadding(0, 0, 0, 12)
        })

        if (filtered.isEmpty()) {
            container.addView(cardContainer(paddingV = 26, paddingH = 26, bottomMargin = 14).apply {
                addView(TextView(this@MainActivity).apply {
                    text = if (selectedCategory == "All") "No entries yet" else "No entries in $selectedCategory"
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ink)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "Tap + Add to enter a transaction or Scan Doc (OCR) to read a receipt."
                    textSize = 13f
                    setTextColor(muted)
                    setPadding(0, 6, 0, 0)
                })
            })
            return container
        }

        filtered.forEach { item ->
            val row = cardContainer(paddingV = 18, paddingH = 22, bottomMargin = 12).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { confirmDeleteEntry(item) }
            }

            val leftCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            leftCol.addView(TextView(this).apply {
                text = item.title.ifBlank { item.category }
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ink)
            })

            val dateText = if (item.date > 0L) dateFormatter.format(Date(item.date)) else ""
            val meta = listOfNotNull(
                item.category.takeIf { it.isNotBlank() },
                item.paymentMethod.takeIf { it.isNotBlank() },
                dateText.takeIf { it.isNotBlank() }
            ).joinToString(" · ")

            leftCol.addView(TextView(this).apply {
                text = meta
                textSize = 12f
                setTextColor(muted)
                setPadding(0, 3, 0, 0)
            })

            val isIncome = item.kind.equals("income", ignoreCase = true)
            val amtView = TextView(this).apply {
                text = if (isIncome) "+${currencyFormatter.format(item.amount)}" else "-${currencyFormatter.format(item.amount)}"
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (isIncome) green else ink)
            }

            row.addView(leftCol)
            row.addView(amtView)
            container.addView(row)
        }

        return container
    }

    private fun buildAnalyticsSection(): LinearLayout {
        val expenses = entries.filter { it.kind.equals("expense", ignoreCase = true) }
        val totalExpense = expenses.sumOf { it.amount }
        val ocrCount = entries.count { it.receiptFingerprint.isNotBlank() || it.paymentMethod.equals("Receipt OCR", true) }
        val avgExpense = if (expenses.isNotEmpty()) totalExpense / expenses.size else 0.0

        val byCategory = categories.map { cat ->
            val sum = expenses.filter { it.category.equals(cat, ignoreCase = true) }.sumOf { it.amount }
            cat to sum
        }.sortedByDescending { it.second }

        val maxCatSpend = max(1.0, byCategory.firstOrNull()?.second ?: 1.0)

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL

            addView(cardContainer(paddingV = 22, paddingH = 24, bottomMargin = 18).apply {
                addView(TextView(this@MainActivity).apply {
                    text = "USAGE & SPEND ANALYTICS"
                    textSize = 11f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(muted)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "Total Logged: ${entries.size} · OCR Scans: $ocrCount"
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ink)
                    setPadding(0, 8, 0, 6)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "Average Expense: ${currencyFormatter.format(avgExpense)}"
                    textSize = 14f
                    setTextColor(green)
                    setTypeface(typeface, Typeface.BOLD)
                })
            })

            addView(TextView(this@MainActivity).apply {
                text = "Spend by Category"
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ink)
                setPadding(0, 0, 0, 12)
            })

            byCategory.forEach { (cat, sum) ->
                val pct = if (totalExpense > 0.0) ((sum / totalExpense) * 100).toInt() else 0
                val barPct = ((sum / maxCatSpend) * 100).toInt()

                addView(cardContainer(paddingV = 16, paddingH = 20, bottomMargin = 12).apply {
                    val topRow = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topRow.addView(TextView(this@MainActivity).apply {
                        text = cat
                        textSize = 14f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(ink)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    topRow.addView(TextView(this@MainActivity).apply {
                        text = "${currencyFormatter.format(sum)} ($pct%)"
                        textSize = 13f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(if (sum > 0.0) green else muted)
                    })
                    addView(topRow)

                    addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = barPct
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            16
                        ).apply { topMargin = 8 }
                    })
                })
            }
        }
    }

    private fun cardContainer(paddingV: Int, paddingH: Int, bottomMargin: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = 22f
                setStroke(2, borderColor)
            }
            setPadding(paddingH, paddingV, paddingH, paddingV)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                this.bottomMargin = bottomMargin
            }
        }
    }

    private fun pillButton(label: String, outlined: Boolean, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            setTextColor(if (outlined) green else Color.WHITE)
            background = GradientDrawable().apply {
                setColor(if (outlined) softGreen else green)
                cornerRadius = 22f
                if (outlined) setStroke(2, green)
            }
            setPadding(24, 12, 24, 12)
            setOnClickListener { onClick() }
        }
    }

    private fun handleOAuthCallback(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (uri.toString().startsWith(oauthRedirectUri) || uri.path == "/auth/callback") {
            val code = uri.getQueryParameter("code")
            if (code != null) {
                updateStatus("Auth callback received")
            }
        }
    }

    private fun restoreSession() {
        updateStatus("Session active · ${entries.size} entries saved")
    }

    private fun updateStatus(message: String) {
        if (::status.isInitialized) {
            status.text = message
        }
    }
}
