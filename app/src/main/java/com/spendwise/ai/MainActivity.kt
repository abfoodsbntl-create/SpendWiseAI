package com.spendwise.ai


import android.net.Uri
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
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
    private val currency = NumberFormat.getCurrencyInstance(Locale("en", "IN")).apply { maximumFractionDigits = 2 }
    private val entries = mutableListOf<Entry>()
    private var budget = 25000.0
    private var currentTab = "Home"
    private var accessToken: String? = null
    private var userId: String? = null
    private var signInDialog: AlertDialog? = null
    private val oauthRedirectUri ="spendwise://login-callback"
    private val refreshToken: String?
    get() = prefs.getString("refresh_token", null)

    private lateinit var body: LinearLayout
    private lateinit var status: TextView

    
    override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    accessToken = prefs.getString("access_token", null)
    userId = prefs.getString("user_id", null)
    budget = prefs.getFloat(
        "monthly_budget",
        25000f
    ).toDouble()
    loadLocalEntries()
    render()
    handleOAuthCallback(intent)

    if (accessToken != null && userId != null) {
        restoreSession()
    }
}

    override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleOAuthCallback(intent)
}

    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun loadLocalEntries() {
        entries.clear()
        val raw = prefs.getString(storageKey(), "[]") ?: "[]"
        runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                entries.add(Entry(
                    item.getString("id"), item.getString("title"), item.getDouble("amount"),
                    item.optString("category", "Other"), item.optString("kind", "EXPENSE"),
                    item.optLong("date", System.currentTimeMillis()), item.optString("receipt_number", ""),
                    item.optDouble("subtotal").takeUnless { item.isNull("subtotal") },
                    item.optDouble("tax_amount").takeUnless { item.isNull("tax_amount") },
                    item.optString("payment_method", ""), item.optString("currency", "INR"),
                    item.optString("description", ""), item.optString("receipt_fingerprint", "")
                ))
            }
        }
    }

    private fun storageKey() = "entries_${userId ?: "local"}"

    private fun saveLocalEntries() {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().put("id", entry.id).put("title", entry.title).put("amount", entry.amount)
                .put("category", entry.category).put("kind", entry.kind).put("date", entry.date)
                .put("receipt_number", entry.receiptNumber).put("subtotal", entry.subtotal)
                .put("tax_amount", entry.taxAmount).put("payment_method", entry.paymentMethod)
                .put("currency", entry.currency).put("description", entry.description)
                .put("receipt_fingerprint", entry.receiptFingerprint))
        }
        prefs.edit().putString(storageKey(), array.toString()).putFloat("monthly_budget", budget.toFloat()).apply()
    }

    private fun render() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(page) }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(24)) }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(6), dp(8), dp(6), dp(8)); setBackgroundColor(Color.WHITE) }
        listOf("Home", "Activity", "Budgets", "Insights").forEach { tab ->
            val item = TextView(this).apply {
                text = when (tab) { "Home" -> "⌂\nHome"; "Activity" -> "≡\nActivity"; "Budgets" -> "◷\nBudgets"; else -> "▥\nInsights" }
                gravity = Gravity.CENTER; textSize = 12f; setTextColor(if (currentTab == tab) green else muted); setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnClickListener { currentTab = tab; render() }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)
        when (currentTab) {
            "Activity" -> showActivity()
            "Budgets" -> showBudgets()
            "Insights" -> showInsights()
            else -> showDashboard()
        }
    }

    private fun showDashboard() {
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val mark = TextView(this).apply { text = "₹"; gravity = Gravity.CENTER; textSize = 25f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; background = shape(green, 16); layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)) }
        header.addView(mark)
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        brand.addView(label("SpendWise", 20f, ink, true)); brand.addView(label("YOUR MONEY, IN FOCUS", 10f, muted, true))
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        val account = TextView(this).apply { text = if (userId == null) "Sign in" else "☻"; textSize = 14f; setTextColor(green); setPadding(dp(12), dp(10), dp(12), dp(10)); background = shape(Color.WHITE, 20); setOnClickListener { accountDialog() } }
        header.addView(account)
        body.addView(header)
        body.addView(label("Good ${greeting()},", 15f, muted).also { it.setPadding(0, dp(24), 0, dp(3)) })
        body.addView(label("Your finances, made clear", 23f, ink, true))

        val monthSpend = monthTotal("EXPENSE")
        val balance = monthTotal("INCOME") - monthSpend
        val balanceCard = card(green, 24).apply { setPadding(dp(21), dp(20), dp(21), dp(18)) }
        balanceCard.addView(label("TOTAL BALANCE THIS MONTH", 11f, Color.rgb(204, 230, 219), true))
        balanceCard.addView(label(currency.format(balance), 32f, Color.WHITE, true).apply { setPadding(0, dp(7), 0, dp(18)) })
        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stats.addView(statCell("Income", monthTotal("INCOME"), "↗"), LinearLayout.LayoutParams(0, -2, 1f))
        stats.addView(statCell("Expenses", monthSpend, "↘"), LinearLayout.LayoutParams(0, -2, 1f))
        stats.addView(statCell("Savings", maxOf(0.0, balance), "◉"), LinearLayout.LayoutParams(0, -2, 1f))
        balanceCard.addView(stats)
        body.addView(balanceCard, marginParams(top = 20))

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(actionButton("＋  Expense") { chooseExpenseEntry() }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { rightMargin = dp(7) })
        actionRow.addView(actionButton("↗  Income") { entryDialog("INCOME") }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { leftMargin = dp(7) })
        body.addView(actionRow, marginParams(top = 14))
        body.addView(actionButton("▣  Scan a bill", outlined = true) { chooseBill() }, marginParams(top = 10))

        sectionTitle("Spending this month", "See analytics") { currentTab = "Insights"; render() }
        val spent = monthSpend
        val budgetProgress = (spent / budget).coerceIn(0.0, 1.0).toFloat()
        val budgetCard = card(Color.WHITE, 20).apply { setPadding(dp(16), dp(15), dp(16), dp(15)) }
        val budgetHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        budgetHeader.addView(label("Monthly budget", 15f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        budgetHeader.addView(label("${(budgetProgress * 100).toInt()}%", 13f, green, true))
        budgetCard.addView(budgetHeader)
        budgetCard.addView(label("${currency.format(spent)} of ${currency.format(budget)}", 13f, muted).apply { setPadding(0, dp(6), 0, dp(11)) })
        budgetCard.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = (budgetProgress * 100).toInt(); progressTintList = android.content.res.ColorStateList.valueOf(green); progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(231, 238, 233)) }, LinearLayout.LayoutParams(-1, dp(7)))
        body.addView(budgetCard, marginParams(top = 12))

        sectionTitle("Recent activity", "View all") { currentTab = "Activity"; render() }
        val recent = entries.sortedByDescending { it.date }.take(4)
        if (recent.isEmpty()) body.addView(emptyState("Your transactions will show up here."), marginParams(top = 10))
        else recent.forEach { body.addView(entryRow(it), marginParams(top = 8)) }
        status = label(if (userId == null) "Offline-ready · Sign in to enable cloud sync" else "Cloud sync enabled · data is saved on this device", 11f, muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, 0) }
        body.addView(status)
    }

    private fun showActivity() {
        pageHeading("Activity", "Your income and spending, together")
        body.addView(actionButton("＋  Add expense") { chooseExpenseEntry() }, marginParams(top = 16))
        body.addView(actionButton("↗  Add income", outlined = true) { entryDialog("INCOME") }, marginParams(top = 8))
        if (entries.isEmpty()) body.addView(emptyState("No activity yet. Add your first transaction."), marginParams(top = 18))
        entries.sortedByDescending { it.date }.forEach { body.addView(entryRow(it), marginParams(top = 9)) }
    }

    private fun showBudgets() {
        pageHeading("Budgets", "Set a monthly limit and stay on track")
        val spent = monthTotal("EXPENSE")
        val card = card(Color.WHITE, 22).apply { setPadding(dp(18), dp(20), dp(18), dp(20)) }
        card.addView(label("MONTHLY SPENDING LIMIT", 11f, muted, true))
        card.addView(label(currency.format(budget), 30f, ink, true).apply { setPadding(0, dp(7), 0, dp(5)) })
        card.addView(label("${currency.format(spent)} spent · ${currency.format(maxOf(0.0, budget - spent))} remaining", 13f, muted))
        card.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = (spent / budget * 100).toInt().coerceIn(0, 100); progressTintList = android.content.res.ColorStateList.valueOf(if (spent > budget) Color.rgb(210, 91, 75) else green) }, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(14) })
        body.addView(card, marginParams(top = 18))
        body.addView(actionButton("✎  Edit monthly budget", outlined = true) { editBudget() }, marginParams(top = 12))
        sectionTitle("Category breakdown", null, null)
        val expenses = entries.filter { it.kind == "EXPENSE" && isThisMonth(it.date) }.groupBy { it.category }.mapValues { (_, rows) -> rows.sumOf { it.amount } }.toList().sortedByDescending { it.second }
        if (expenses.isEmpty()) body.addView(emptyState("Add expenses to see category budgets."), marginParams(top = 10))
        expenses.forEach { (category, amount) ->
            val row = card(Color.WHITE, 16).apply { setPadding(dp(15), dp(13), dp(15), dp(13)) }
            row.addView(label(category, 15f, ink, true)); row.addView(label(currency.format(amount), 13f, muted).apply { setPadding(0, dp(4), 0, 0) })
            body.addView(row, marginParams(top = 8))
        }
    }

    private fun showInsights() {
        pageHeading("Insights", "A clearer view of your money")
        val income = monthTotal("INCOME"); val spend = monthTotal("EXPENSE")
        val totals = card(Color.WHITE, 20).apply { setPadding(dp(17), dp(15), dp(17), dp(15)) }
        totals.addView(label("THIS MONTH", 11f, muted, true))
        totals.addView(label("${currency.format(income)} income  ·  ${currency.format(spend)} spent", 16f, ink, true).apply { setPadding(0, dp(8), 0, 0) })
        body.addView(totals, marginParams(top = 17))
        body.addView(label("Daily spending", 16f, ink, true).apply { setPadding(0, dp(22), 0, dp(8)) })
        val daily = (0..6).map { offset ->
            val day = System.currentTimeMillis() - (6 - offset) * 24L * 60 * 60 * 1000
            entries.filter { it.kind == "EXPENSE" && sameDay(it.date, day) }.sumOf { it.amount }.toFloat()
        }
        body.addView(BarChart(this, daily), LinearLayout.LayoutParams(-1, dp(180)))
        sectionTitle("Spending by category", null, null)
        val grouped = entries.filter { it.kind == "EXPENSE" && isThisMonth(it.date) }.groupBy { it.category }.mapValues { (_, rows) -> rows.sumOf { it.amount } }.toList().sortedByDescending { it.second }
        if (grouped.isEmpty()) body.addView(emptyState("Your spending insights will appear after your first expense."), marginParams(top = 10))
        grouped.forEach { (name, amount) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(13), dp(14), dp(13)); background = shape(Color.WHITE, 16) }
            row.addView(label("●", 15f, categoryColor(name)))
            row.addView(label(name, 14f, ink, true).apply { setPadding(dp(9), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label(currency.format(amount), 14f, ink, true))
            body.addView(row, marginParams(top = 7))
        }
    }

    private fun pageHeading(title: String, subtitle: String) {
        body.addView(label("₹  SpendWise", 13f, green, true))
        body.addView(label(title, 27f, ink, true).apply { setPadding(0, dp(22), 0, dp(4)) })
        body.addView(label(subtitle, 14f, muted))
    }

    private fun statCell(title: String, amount: Double, icon: String): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, dp(4), 0) }
        box.addView(label("$icon  $title", 11f, Color.rgb(204, 230, 219)))
        box.addView(label(currency.format(amount), 14f, Color.WHITE, true).apply { setPadding(0, dp(5), 0, 0) })
        return box
    }

    private fun sectionTitle(title: String, action: String?, click: (() -> Unit)?) {
        val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(21), 0, dp(1)) }
        line.addView(label(title, 17f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (action != null) line.addView(TextView(this).apply { text = action; textSize = 12f; setTextColor(green); setOnClickListener { click?.invoke() } })
        body.addView(line)
    }

    private fun chooseExpenseEntry() {
        AlertDialog.Builder(this).setTitle("Add an expense")
            .setItems(arrayOf("Enter details manually", "Scan or speak an expense")) { _, choice ->
                if (choice == 0) entryDialog("EXPENSE") else launchScanner()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun launchScanner() {
        try {
            startActivityForResult(Intent(this, CaptureActivity::class.java), SCANNER_REQUEST)
        } catch (error: Exception) {
            toast("Couldn't open expense scanner: ${error.localizedMessage ?: "try again"}")
        }
    }

    private fun entryDialog(kind: String, suggestedTitle: String = "", suggestedAmount: Double? = null, suggestedCategory: String = "Other") {
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(10), dp(22), 0) }
        val titleInput = EditText(this).apply { hint = if (kind == "INCOME") "Source (e.g. Salary)" else "What was it for?"; setText(suggestedTitle); setSingleLine(true) }
        val amountInput = EditText(this).apply { hint = "Amount in ₹"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; if (suggestedAmount != null) setText("%.2f".format(Locale.US, suggestedAmount)) }
        form.addView(titleInput); form.addView(amountInput)
        val picker = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, categories); isEnabled = kind == "EXPENSE" }
        picker.setSelection(categories.indexOf(suggestedCategory).takeIf { it >= 0 } ?: categories.lastIndex)
        form.addView(picker)
        AlertDialog.Builder(this).setTitle(if (kind == "INCOME") "Add income" else "Add expense").setView(form)
            .setPositiveButton("Save") { _, _ ->
                val amount = amountInput.text.toString().toDoubleOrNull()
                if (amount == null || amount <= 0.0) { toast("Enter a valid amount"); return@setPositiveButton }
                addEntry(titleInput.text.toString().trim().ifBlank { if (kind == "INCOME") "Income" else "Expense" }, amount, if (kind == "INCOME") "Income" else categories[picker.selectedItemPosition], kind)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun addEntry(
        title: String,
        amount: Double,
        category: String,
        kind: String,
        date: Long = System.currentTimeMillis(),
        receiptNumber: String = "",
        subtotal: Double? = null,
        taxAmount: Double? = null,
        paymentMethod: String = "",
        currency: String = "INR",
        description: String = "",
        receiptFingerprint: String = ""
    ) {
        val item = Entry(UUID.randomUUID().toString(), title, amount, category, kind, date, receiptNumber, subtotal,
            taxAmount, paymentMethod, currency, description, receiptFingerprint)
        entries.add(item)
        saveLocalEntries()
        render()
        if (userId != null) syncCloud()
        toast("Saved on this device${if (userId == null) " · sign in to sync" else " · syncing"}")
    }

    private fun editBudget() {
        val input = EditText(this).apply { hint = "Monthly budget in ₹"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; setText("${budget.toInt()}") }
        AlertDialog.Builder(this).setTitle("Monthly budget").setView(input).setPositiveButton("Save") { _, _ ->
            val value = input.text.toString().toDoubleOrNull()
            if (value == null || value <= 0) toast("Enter a valid budget") else { budget = value; saveLocalEntries(); render() }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun chooseBill() {
        launchScanner()
    }

    @Deprecated("Uses the document picker for compatibility with the current app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SCANNER_REQUEST || resultCode != RESULT_OK || data == null) return
        val title = data.getStringExtra(CaptureActivity.EXTRA_TITLE)?.trim().orEmpty().ifBlank { "Expense" }
        val amount = data.getDoubleExtra(CaptureActivity.EXTRA_AMOUNT, 0.0)
        val category = data.getStringExtra(CaptureActivity.EXTRA_CATEGORY).orEmpty().ifBlank { "Other" }
        val date = data.getLongExtra(CaptureActivity.EXTRA_DATE, System.currentTimeMillis())
        val fingerprint = data.getStringExtra(CaptureActivity.EXTRA_FINGERPRINT).orEmpty()
        val receiptNumber = data.getStringExtra(CaptureActivity.EXTRA_RECEIPT_NUMBER).orEmpty()
        val subtotal = data.getDoubleExtra(CaptureActivity.EXTRA_SUBTOTAL, 0.0).takeIf { it > 0 }
        val taxAmount = data.getDoubleExtra(CaptureActivity.EXTRA_TAX, 0.0).takeIf { it > 0 }
        val paymentMethod = data.getStringExtra(CaptureActivity.EXTRA_PAYMENT).orEmpty()
        val entryCurrency = data.getStringExtra(CaptureActivity.EXTRA_CURRENCY).orEmpty().ifBlank { "INR" }
        val description = data.getStringExtra(CaptureActivity.EXTRA_DESCRIPTION).orEmpty()
        val addScannedEntry = {
            addEntry(
                title = title,
                amount = amount,
                category = category,
                kind = "EXPENSE",
                date = date,
                receiptNumber = receiptNumber,
                subtotal = subtotal,
                taxAmount = taxAmount,
                paymentMethod = paymentMethod,
                currency = entryCurrency,
                description = description,
                receiptFingerprint = fingerprint
            )
        }
        if (amount <= 0.0) {
            toast("The scanner returned an invalid amount. Please add the expense manually.")
            return
        }
        if (fingerprint.isNotBlank() && entries.any { it.receiptFingerprint == fingerprint }) {
            AlertDialog.Builder(this).setTitle("Receipt already added")
                .setMessage("This receipt appears in your activity already. Do you want to add it again?")
                .setPositiveButton("Add anyway") { _, _ -> addScannedEntry() }
                .setNegativeButton("Cancel", null).show()
        } else addScannedEntry()
    }

    
private fun generateCodeVerifier(): String {
    val bytes = ByteArray(32)
    SecureRandom().nextBytes(bytes)

    return Base64.encodeToString(
        bytes,
        Base64.URL_SAFE or
            Base64.NO_PADDING or
            Base64.NO_WRAP
    )
}

private fun generateCodeChallenge(verifier: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(verifier.toByteArray(Charsets.US_ASCII))

    return Base64.encodeToString(
        hash,
        Base64.URL_SAFE or
            Base64.NO_PADDING or
            Base64.NO_WRAP
    )
}

private fun signInWithGoogle() {
    try {
        val config = supabaseConfig()
            ?: throw IllegalStateException(
                "Supabase configuration missing"
            )

        val verifier = generateCodeVerifier()
        val challenge = generateCodeChallenge(verifier)

        prefs.edit()
            .putString("oauth_code_verifier", verifier)
            .apply()

        val authUrl = Uri.parse(
            "${config.first}/auth/v1/authorize"
        ).buildUpon()
            .appendQueryParameter("provider", "google")
            .appendQueryParameter(
                "redirect_to",
                oauthRedirectUri
            )
            .appendQueryParameter(
                "code_challenge",
                challenge
            )
            .appendQueryParameter(
                "code_challenge_method",
                "s256"
            )
            .build()

        startActivity(
            Intent(Intent.ACTION_VIEW, authUrl)
        )

    } catch (e: Exception) {
        toast(e.message ?: "Google sign-in unavailable")
    }
}

private fun handleOAuthCallback(intent: Intent?) {
    val uri = intent?.data ?: return

    if (
        uri.scheme != "spendwise" ||
        uri.host != "login-callback"
    ) return

    val error = uri.getQueryParameter("error_description")
        ?: uri.getQueryParameter("error")

    if (error != null) {
        toast("Google sign-in failed: $error")
        return
    }

    val code = uri.getQueryParameter("code")

    if (code.isNullOrBlank()) {
        toast("Authorization code missing")
        return
    }

    val verifier = prefs.getString(
        "oauth_code_verifier",
        null
    )

    if (verifier.isNullOrBlank()) {
        toast("Login expired. Please try again.")
        return
    }

    exchangeOAuthCode(code, verifier)
}

private fun exchangeOAuthCode(
    code: String,
    verifier: String
) {
    worker.execute {
        try {
            val config = supabaseConfig()
                ?: throw IllegalStateException(
                    "Supabase configuration missing"
                )

            val response = request(
                "${config.first}/auth/v1/token?grant_type=pkce",
                "POST",
                config.second,
                null,
                JSONObject()
                    .put("auth_code", code)
                    .put("code_verifier", verifier)
                    .toString()
            )

            val session = JSONObject(response)

            saveSession(session)

            runOnUiThread {
                prefs.edit()
                    .remove("oauth_code_verifier")
                    .apply()

                signInDialog?.dismiss()
                signInDialog = null

                loadLocalEntries()
                render()

                toast("Google sign-in successful")
                syncCloud()
            }

        } catch (e: Exception) {
            runOnUiThread {
                toast(
                    e.message ?: "Google authentication failed"
                )
            }
        }
    }
}

    private fun saveSession(session: JSONObject) {
    val token = session.optString("access_token")
    val refresh = session.optString("refresh_token")
    val id = session.optJSONObject("user")
        ?.optString("id")

    require(token.isNotBlank()) {
        "Access token missing"
    }

    require(refresh.isNotBlank()) {
        "Refresh token missing"
    }

    require(!id.isNullOrBlank()) {
        "User ID missing"
    }

    val expiresIn = session.optLong("expires_in", 3600L)

    accessToken = token
    userId = id

    prefs.edit()
        .putString("access_token", token)
        .putString("refresh_token", refresh)
        .putString("user_id", id)
        .putLong(
            "token_expires_at",
            System.currentTimeMillis() + expiresIn * 1000L
        )
        .apply()
}
    
private fun restoreSession() {
    worker.execute {
        try {
            val token = refreshSessionIfNeeded()

            if (token != null) {
                syncCloud()
            } else {
                runOnUiThread {
                    toast("Please sign in again to enable cloud sync")
                }
            }
        } catch (e: Exception) {
            runOnUiThread {
                toast("Cloud session unavailable. Local data is safe.")
            }
        }
    }
}

    private fun refreshSessionIfNeeded(): String? {
    val currentToken = accessToken ?: return null
    val refresh = refreshToken ?: return currentToken

    val expiresAt = prefs.getLong("token_expires_at", 0L)

    if (expiresAt > System.currentTimeMillis() + 60_000L) {
        return currentToken
    }

    val config = supabaseConfig() ?: return null

    val response = request(
        "${config.first}/auth/v1/token?grant_type=refresh_token",
        "POST",
        config.second,
        null,
        JSONObject()
            .put("refresh_token", refresh)
            .toString()
    )

    val session = JSONObject(response)

    saveSession(session)

    return accessToken
}


    private fun accountDialog() {
    if (userId != null) {
        AlertDialog.Builder(this)
            .setTitle("Cloud account")
            .setMessage(
                "Signed in. Your transactions sync when online."
            )
            .setPositiveButton("Sync now") { _, _ ->
                syncCloud()
            }
            .setNeutralButton("Sign out") { _, _ ->
                accessToken = null
                userId = null

                prefs.edit()
                    .remove("access_token")
                    .remove("refresh_token")
                    .remove("user_id")
                    .remove("token_expires_at")
                    .apply()

                loadLocalEntries()
                render()
            }
            .setNegativeButton("Close", null)
            .show()

        return
    }

    val form = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(22), dp(10), dp(22), 0)
    }

    form.addView(
        actionButton(
            "G   Continue with Google",
            outlined = true
        ) {
            signInWithGoogle()
        },
        LinearLayout.LayoutParams(-1, dp(48))
    )

    form.addView(
        label("Or continue with email", 13f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(15), 0, dp(10))
        }
    )

    val email = EditText(this).apply {
        hint = "Email address"
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        setSingleLine(true)
    }

    val password = EditText(this).apply {
        hint = "Password"
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_PASSWORD
        transformationMethod =
            android.text.method.PasswordTransformationMethod.getInstance()
        setSingleLine(true)
    }

    form.addView(email)
    form.addView(password)

    val dialog = AlertDialog.Builder(this)
        .setTitle("Sign in to SpendWise")
        .setMessage("Access your finances securely.")
        .setView(form)
        .setPositiveButton("Sign in", null)
        .setNeutralButton("Create account", null)
        .setNegativeButton("Cancel", null)
        .create()

    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener {
                authenticate(
                    email.text.toString().trim(),
                    password.text.toString(),
                    false
                )
            }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            .setOnClickListener {
                authenticate(
                    email.text.toString().trim(),
                    password.text.toString(),
                    true
                )
            }
    }

    signInDialog = dialog
    dialog.show()
}


   
    private fun authenticate(
    email: String,
    password: String,
    signup: Boolean
) {
    if (email.isBlank() || password.length < 6) {
        toast("Enter a valid email and password of at least 6 characters")
        return
    }

    worker.execute {
        try {
            val config = supabaseConfig()
                ?: throw IllegalStateException(
                    "Supabase configuration missing"
                )

            val endpoint = if (signup) {
                "/auth/v1/signup"
            } else {
                "/auth/v1/token?grant_type=password"
            }

            val response = request(
                config.first + endpoint,
                "POST",
                config.second,
                null,
                JSONObject()
                    .put("email", email)
                    .put("password", password)
                    .toString()
            )

            val session = JSONObject(response)

            val token = session.optString("access_token")
            val id = session.optJSONObject("user")
                ?.optString("id")

            if (token.isBlank() || id.isNullOrBlank()) {
                runOnUiThread {
                    toast(
                        if (signup) {
                            "Account created. Verify your email, then sign in."
                        } else {
                            "Sign-in response incomplete"
                        }
                    )
                }
                return@execute
            }

            saveSession(session)

            runOnUiThread {
                signInDialog?.dismiss()
                signInDialog = null

                loadLocalEntries()
                render()

                toast("Signed in successfully")
                syncCloud()
            }

        } catch (e: Exception) {
            runOnUiThread {
                toast(e.message ?: "Authentication failed")
            }
        }
    }
}


    private fun syncCloud() {
        val id = userId ?: return
        worker.execute {
        try {
        val token = refreshSessionIfNeeded()
            ?: throw IllegalStateException(
                "Please sign in again"
            )
                val config = supabaseConfig() ?: throw IllegalStateException("Supabase is not configured")
                val base = config.first + "/rest/v1/finance_entries"
                val local = synchronized(entries) { entries.toList() }
                local.forEach { entry ->
                    val payload = JSONObject()
                    .put("id", entry.id)
                    .put("user_id", id)
                    .put("title", entry.title)
                    .put("amount", entry.amount)
                        .put("category", entry.category).put("kind", entry.kind).put("created_at", isoDate(entry.date))
                        .put("receipt_number", entry.receiptNumber).put("subtotal", entry.subtotal)
                        .put("tax_amount", entry.taxAmount).put("payment_method", entry.paymentMethod)
                        .put("currency", entry.currency).put("description", entry.description)
                        .put("receipt_fingerprint", entry.receiptFingerprint)
                    request("$base?on_conflict=id", "POST", config.second, token, payload.toString(), "resolution=merge-duplicates,return=minimal")
                }
                val response = request("$base?select=id,title,amount,category,kind,created_at,receipt_number,subtotal,tax_amount,payment_method,currency,description,receipt_fingerprint&user_id=eq.$id&order=created_at.desc", "GET", config.second, token)
                val remote = JSONArray(response)
                val merged = synchronized(entries) { entries.associateBy { it.id }.toMutableMap() }
                for (i in 0 until remote.length()) {
                    val row = remote.getJSONObject(i)
                    val parsedDate = runCatching { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).parse(row.optString("created_at").take(19))?.time }.getOrNull() ?: System.currentTimeMillis()
                    merged[row.getString("id")] = Entry(
                        row.getString("id"), row.optString("title", "Transaction"), row.optDouble("amount"),
                        row.optString("category", "Other"), row.optString("kind", "EXPENSE"), parsedDate,
                        row.optString("receipt_number", ""), row.optDouble("subtotal").takeUnless { row.isNull("subtotal") },
                        row.optDouble("tax_amount").takeUnless { row.isNull("tax_amount") },
                        row.optString("payment_method", ""), row.optString("currency", "INR"),
                        row.optString("description", ""), row.optString("receipt_fingerprint", "")
                    )
                }
                synchronized(entries) { entries.clear(); entries.addAll(merged.values) }
                runOnUiThread { saveLocalEntries(); if (currentTab == "Home") render(); toast("Cloud sync complete") }
            } catch (error: Exception) {
                runOnUiThread { toast("Sync postponed · saved locally. ${error.message?.take(100) ?: "Check connection"}") }
            }
        }
    }

    private fun supabaseConfig(): Pair<String, String>? {
        val url = BuildConfig.SUPABASE_URL.trim().trimEnd('/')
        val key = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
        if (url.isBlank() || key.isBlank()) return null
        return url to key
    }

    private fun request(url: String, method: String, key: String, token: String?, body: String? = null, prefer: String? = null): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 12_000; connection.readTimeout = 15_000
        connection.setRequestProperty("apikey", key)
        connection.setRequestProperty("Authorization", "Bearer ${token ?: key}")
        connection.setRequestProperty("Accept", "application/json")
        if (body != null) { connection.doOutput = true; connection.setRequestProperty("Content-Type", "application/json"); if (prefer != null) connection.setRequestProperty("Prefer", prefer); connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) } }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        connection.disconnect()
        if (code !in 200..299) throw IllegalStateException("Supabase error $code: ${runCatching { JSONObject(text).optString("message", JSONObject(text).optString("msg", "request failed")) }.getOrDefault(text.take(150))}")
        return text
    }

    private fun entryRow(entry: Entry): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12)); background = shape(Color.WHITE, 18) }
        val icon = TextView(this).apply { text = if (entry.kind == "INCOME") "↗" else categoryIcon(entry.category); gravity = Gravity.CENTER; textSize = 18f; setTextColor(categoryColor(entry.category)); background = shape(Color.rgb(241, 246, 242), 14); layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)) }
        row.addView(icon)
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(11), 0, dp(5), 0) }
        details.addView(label(entry.title, 14f, ink, true)); details.addView(label("${entry.category} · ${SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(entry.date))}", 11f, muted).apply { setPadding(0, dp(3), 0, 0) })
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(label("${if (entry.kind == "INCOME") "+" else "−"}${currency.format(entry.amount)}", 14f, if (entry.kind == "INCOME") green else ink, true))
        row.setOnLongClickListener { AlertDialog.Builder(this).setMessage("Delete ${entry.title}?").setPositiveButton("Delete") { _, _ -> entries.removeAll { it.id == entry.id }; saveLocalEntries(); render() }.setNegativeButton("Cancel", null).show(); true }
        return row
    }

    private fun emptyState(message: String) = card(Color.WHITE, 18).apply { setPadding(dp(17), dp(20), dp(17), dp(20)); addView(label(message, 14f, muted)) }
    private fun actionButton(text: String, outlined: Boolean = false, action: () -> Unit) = TextView(this).apply { this.text = text; gravity = Gravity.CENTER; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(if (outlined) green else Color.WHITE); background = shape(if (outlined) Color.WHITE else green, 16, if (outlined) Color.rgb(225, 233, 227) else null); setOnClickListener { action() } }
    private fun card(color: Int, radius: Int) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = shape(color, radius) }
    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply { this.text = text; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD }
    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke != null) setStroke(dp(1), stroke) }
    private fun marginParams(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun greeting() = when (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) { in 5..11 -> "morning"; in 12..16 -> "afternoon"; else -> "evening" }
    private fun monthTotal(kind: String) = entries.filter { it.kind == kind && isThisMonth(it.date) }.sumOf { it.amount }
    private fun isThisMonth(time: Long): Boolean { val now = java.util.Calendar.getInstance(); val date = java.util.Calendar.getInstance().apply { timeInMillis = time }; return now.get(java.util.Calendar.YEAR) == date.get(java.util.Calendar.YEAR) && now.get(java.util.Calendar.MONTH) == date.get(java.util.Calendar.MONTH) }
    private fun sameDay(a: Long, b: Long) = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(a)) == SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(b))
    private fun isoDate(time: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date(time))
    private fun categoryIcon(name: String) = when (name) { "Food" -> "☕"; "Transport" -> "↗"; "Shopping" -> "◇"; "Bills" -> "▤"; "Health" -> "+"; "Entertainment" -> "♫"; else -> "₹" }
    private fun categoryColor(name: String) = when (name) { "Food" -> Color.rgb(217, 139, 50); "Transport" -> Color.rgb(70, 125, 180); "Shopping" -> Color.rgb(153, 101, 175); "Bills" -> Color.rgb(190, 105, 80); "Health" -> Color.rgb(66, 153, 120); else -> green }

    private companion object {
        const val SCANNER_REQUEST = 101
    }

    private inner class BarChart(context: android.content.Context, private val values: List<Float>) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val max = (values.maxOrNull() ?: 0f).coerceAtLeast(1f)
            val gap = dp(12).toFloat(); val barWidth = (width - gap * 8) / 7f
            values.forEachIndexed { index, value ->
                val left = gap + index * (barWidth + gap); val height = ((height - dp(34)) * (value / max)).coerceAtLeast(dp(5).toFloat())
                paint.color = if (index == values.lastIndex) green else Color.rgb(196, 220, 207)
                canvas.drawRoundRect(left, height - dp(5), left + barWidth, height, dp(7).toFloat(), dp(7).toFloat(), paint)
                paint.color = muted; paint.textSize = dp(10).toFloat(); paint.textAlign = Paint.Align.CENTER
                canvas.drawText(listOf("M", "T", "W", "T", "F", "S", "S")[index], left + barWidth / 2, this.height - dp(4).toFloat(), paint)
            }
        }
    }
}
