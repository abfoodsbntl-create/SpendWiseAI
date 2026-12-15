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
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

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
    private val prefs by lazy { getSharedPreferences("spendwise", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private val categories = listOf("Food", "Transport", "Shopping", "Bills", "Health", "Entertainment", "Other")
    private val green = Color.rgb(19, 105, 78)
    private val ink = Color.rgb(28, 43, 39)
    private val muted = Color.rgb(111, 126, 120)
    private val page = Color.rgb(246, 248, 246)
    private val cardBg = Color.WHITE
    private val currencyFormatter = NumberFormat.getCurrencyInstance(Locale("en", "IN")).apply {
        maximumFractionDigits = 2
    }
    private val dateFormatter = SimpleDateFormat("dd MMM yyyy", Locale("en", "IN"))
    private val entries = mutableListOf<Entry>()
    private var budget = 25000.0
    private var currentTab = "Home"
    private var accessToken: String? = null
    private var userId: String? = null
    private var activeDialog: AlertDialog? = null

    private val oauthRedirectUri = "spendwise://login-callback"

    private val refreshToken: String?
        get() = prefs.getString("refresh_token", null)

    private lateinit var body: LinearLayout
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

    private fun showAddEntryDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }

        val titleInput = EditText(this).apply {
            hint = "Title (e.g., Lunch, Fuel, Groceries)"
        }

        val amountInput = EditText(this).apply {
            hint = "Amount (INR)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }

        val categorySpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, categories)
        }

        val kindSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("expense", "income"))
        }

        val paymentInput = EditText(this).apply {
            hint = "Payment method (e.g., UPI, Cash, Card)"
        }

        form.addView(titleInput)
        form.addView(amountInput)
        form.addView(categorySpinner)
        form.addView(kindSpinner)
        form.addView(paymentInput)

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("New Entry")
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                val amount = amountInput.text.toString().trim().toDoubleOrNull() ?: return@setPositiveButton
                if (amount <= 0.0) return@setPositiveButton

                val title = titleInput.text.toString().trim().ifBlank {
                    categorySpinner.selectedItem.toString()
                }
                val entry = Entry(
                    id = UUID.randomUUID().toString(),
                    title = title,
                    amount = amount,
                    category = categorySpinner.selectedItem.toString(),
                    kind = kindSpinner.selectedItem.toString(),
                    date = System.currentTimeMillis(),
                    paymentMethod = paymentInput.text.toString().trim().ifBlank { "UPI" }
                )
                entries.add(0, entry)
                saveLocalEntries()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showEditBudgetDialog() {
        val input = EditText(this).apply {
            hint = "Monthly Budget (INR)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(budget.toInt().toString())
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(input)
        }

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("Set Monthly Budget")
            .setView(wrapper)
            .setPositiveButton("Update") { _, _ ->
                val newBudget = input.text.toString().trim().toDoubleOrNull() ?: return@setPositiveButton
                if (newBudget > 0.0) {
                    budget = newBudget
                    prefs.edit().putFloat("monthly_budget", budget.toFloat()).apply()
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun handleOAuthCallback(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        val uriText = uri.toString()
        if (!uriText.startsWith(oauthRedirectUri) && uri.path != "/auth/callback") return

        val error = uri.getQueryParameter("error")
        if (error != null) {
            updateStatus("Sign-in failed: $error")
            return
        }

        val code = uri.getQueryParameter("code") ?: return
        val verifier = prefs.getString("pkce_code_verifier", null)
        if (verifier.isNullOrBlank()) {
            updateStatus("Missing PKCE code verifier")
            return
        }

        val supabaseUrl = readBuildConfigString("SUPABASE_URL")
        val supabaseKey = readBuildConfigString("SUPABASE_PUBLISHABLE_KEY")
        if (supabaseUrl.isBlank() || supabaseKey.isBlank()) {
            updateStatus("Missing SUPABASE_URL or SUPABASE_PUBLISHABLE_KEY in BuildConfig")
            return
        }

        updateStatus("Exchanging auth code...")
        worker.execute {
            val result = exchangeSupabaseCode(supabaseUrl, supabaseKey, code, verifier)
            runOnUiThread {
                result.onSuccess { tokenJson ->
                    val newAccessToken = tokenJson.optString("access_token", "")
                    val newRefreshToken = tokenJson.optString("refresh_token", "")
                    val resolvedUserId = tokenJson.optJSONObject("user")?.optString("id")
                        ?: tokenJson.optString("user_id", userId ?: "user")

                    if (newAccessToken.isNotBlank()) {
                        accessToken = newAccessToken
                        userId = resolvedUserId
                        prefs.edit()
                            .putString("access_token", newAccessToken)
                            .putString("user_id", resolvedUserId)
                            .remove("pkce_code_verifier")
                            .apply()
                        if (newRefreshToken.isNotBlank()) {
                            prefs.edit().putString("refresh_token", newRefreshToken).apply()
                        }
                        render()
                    } else {
                        updateStatus("Token response missing access_token")
                    }
                }.onFailure { err ->
                    updateStatus("Auth error: ${err.message ?: "unknown"}")
                }
            }
        }
    }

    private fun exchangeSupabaseCode(
        supabaseUrl: String,
        publishableKey: String,
        code: String,
        codeVerifier: String
    ): Result<JSONObject> {
        return try {
            val endpoint = "${supabaseUrl.trimEnd('/')}/auth/v1/token?grant_type=pkce"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("apikey", publishableKey)
            }

            val payload = JSONObject().apply {
                put("auth_code", code)
                put("code_verifier", codeVerifier)
            }.toString()

            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(payload)
                    writer.flush()
                }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                val bodyText = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                if (conn.responseCode !in 200..299) {
                    return Result.failure(Exception("HTTP ${conn.responseCode}: $bodyText"))
                }
                Result.success(JSONObject(bodyText))
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun readBuildConfigString(fieldName: String): String {
        return try {
            val cls = Class.forName("${packageName}.BuildConfig")
            cls.getField(fieldName).get(null) as? String ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun restoreSession() {
        updateStatus("Session active · Budget: ${currencyFormatter.format(budget)}")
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
            setPadding(32, 44, 32, 48)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = "SpendWise AI"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val addButton = Button(this).apply {
            text = "+ Add Entry"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(green)
                cornerRadius = 20f
            }
            setPadding(28, 12, 28, 12)
            setOnClickListener { showAddEntryDialog() }
        }

        headerRow.addView(titleView)
        headerRow.addView(addButton)

        status = TextView(this).apply {
            val authLabel = if (accessToken != null) "Signed in" else "Local mode"
            text = "$authLabel · Tap budget card to edit"
            textSize = 13f
            setTextColor(muted)
            setPadding(0, 10, 0, 20)
        }

        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
        }

        body.addView(buildBudgetSummaryCard())
        body.addView(buildEntriesSection())

        root.addView(headerRow)
        root.addView(status)
        root.addView(body)
        scroll.addView(root)
        setContentView(scroll)
    }

    private fun buildBudgetSummaryCard(): LinearLayout {
        val totalSpent = entries
            .filter { it.kind.equals("expense", ignoreCase = true) }
            .sumOf { it.amount }
        val totalIncome = entries
            .filter { it.kind.equals("income", ignoreCase = true) }
            .sumOf { it.amount }
        val remaining = budget - totalSpent

        val cardBackground = GradientDrawable().apply {
            setColor(cardBg)
            cornerRadius = 24f
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground
            setPadding(28, 24, 28, 24)
            setOnClickListener { showEditBudgetDialog() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 24
            }

            addView(TextView(this@MainActivity).apply {
                text = "Monthly Budget (tap to edit)"
                textSize = 13f
                setTextColor(muted)
            })

            addView(TextView(this@MainActivity).apply {
                text = currencyFormatter.format(budget)
                textSize = 26f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ink)
                setPadding(0, 4, 0, 14)
            })

            addView(TextView(this@MainActivity).apply {
                text = "Spent: ${currencyFormatter.format(totalSpent)}   ·   Income: ${currencyFormatter.format(totalIncome)}"
                textSize = 14f
                setTextColor(ink)
            })

            addView(TextView(this@MainActivity).apply {
                val label = if (remaining >= 0) {
                    "Remaining: ${currencyFormatter.format(remaining)}"
                } else {
                    "Over budget by: ${currencyFormatter.format(kotlin.math.abs(remaining))}"
                }
                text = label
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (remaining >= 0) green else Color.rgb(176, 42, 42))
                setPadding(0, 6, 0, 0)
            })
        }
    }

    private fun buildEntriesSection(): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(TextView(this).apply {
            text = "Transactions (${entries.size})"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ink)
            setPadding(0, 0, 0, 12)
        })

        if (entries.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(cardBg)
                    cornerRadius = 20f
                }
                setPadding(28, 28, 28, 28)
                addView(TextView(this@MainActivity).apply {
                    text = "No transactions yet"
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ink)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "Tap + Add Entry at the top right to record your first expense or income."
                    textSize = 13f
                    setTextColor(muted)
                    setPadding(0, 6, 0, 0)
                })
            }
            container.addView(emptyCard)
            return container
        }

        entries.forEach { item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(cardBg)
                    cornerRadius = 20f
                }
                setPadding(24, 18, 24, 18)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 14
                }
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

            val formattedDate = if (item.date > 0L) dateFormatter.format(Date(item.date)) else ""
            val metaParts = listOfNotNull(
                item.category.takeIf { it.isNotBlank() },
                item.paymentMethod.takeIf { it.isNotBlank() },
                formattedDate.takeIf { it.isNotBlank() }
            )

            leftCol.addView(TextView(this).apply {
                text = metaParts.joinToString(" · ")
                textSize = 12f
                setTextColor(muted)
                setPadding(0, 2, 0, 0)
            })

            val isIncome = item.kind.equals("income", ignoreCase = true)
            val amountView = TextView(this).apply {
                text = if (isIncome) {
                    "+${currencyFormatter.format(item.amount)}"
                } else {
                    "-${currencyFormatter.format(item.amount)}"
                }
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (isIncome) green else ink)
            }

            row.addView(leftCol)
            row.addView(amountView)
            container.addView(row)
        }

        return container
    }

    private fun updateStatus(message: String) {
        if (::status.isInitialized) {
            status.text = message
        }
    }
}
