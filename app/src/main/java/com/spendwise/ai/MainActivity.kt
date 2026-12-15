package com.spendwise.ai

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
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
        private const val REQ_CAPTURE_RECEIPT = 1005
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

    private val indiaLocale: Locale = Locale.Builder()
        .setLanguage("en")
        .setRegion("IN")
        .build()

    private val currencyFormatter = NumberFormat.getCurrencyInstance(indiaLocale).apply {
        maximumFractionDigits = 2
    }
    private val dateFormatter = SimpleDateFormat("dd MMM yyyy", indiaLocale)
    private val csvTimestampFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private val entries = mutableListOf<Entry>()
    private var budget = 25000.0
    private var activeScreen = "Overview"
    private var selectedCategory = "All"
    private var selectedKind = "All"
    private var selectedPayment = "All"
    private var searchQuery = ""
    private var accessToken: String? = null
    private var userId: String? = null
    private var activeDialog: AlertDialog? = null
    private var pendingCameraFile: File? = null
    private var pendingCameraUri: Uri? = null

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
        if (resultCode != RESULT_OK) return

        when (requestCode) {
            REQ_PICK_RECEIPT -> {
                val uri = data?.data ?: return
                runOcrOnReceiptUri(uri, sourceLabel = uri.toString())
            }
            REQ_CAPTURE_RECEIPT -> {
                val capturedUri = pendingCameraUri
                val capturedFile = pendingCameraFile
                if (capturedUri != null) {
                    revokeUriPermission(
                        capturedUri,
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                pendingCameraUri = null

                if (capturedFile != null && capturedFile.exists() && capturedFile.length() > 0L && capturedUri != null) {
                    runOcrOnReceiptUri(capturedUri, sourceLabel = capturedFile.name)
                    return
                }
                if (capturedUri != null) {
                    runOcrOnReceiptUri(capturedUri, sourceLabel = capturedFile?.name ?: "camera_capture.jpg")
                    return
                }

                @Suppress("DEPRECATION")
                val thumbBitmap = data?.extras?.get("data") as? Bitmap
                if (thumbBitmap != null) {
                    val savedFile = saveBitmapToCache(thumbBitmap)
                    if (savedFile != null) {
                        val thumbUri = FileProvider.getUriForFile(
                            this,
                            "${applicationContext.packageName}.capturefiles",
                            savedFile
                        )
                        runOcrOnReceiptUri(thumbUri, sourceLabel = savedFile.name)
                        return
                    }
                }
                updateStatus("Could not read captured photo; enter details manually")
                showEntryDialog(
                    prefill = Entry(
                        id = UUID.randomUUID().toString(),
                        title = "Captured Bill",
                        amount = 0.0,
                        category = "Bills",
                        kind = "expense",
                        date = System.currentTimeMillis(),
                        paymentMethod = "Camera OCR"
                    )
                )
            }
        }
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun applySafeInsets(
        view: View,
        extraTopPx: Int = 24,
        extraHorizontalPx: Int = 32,
        extraBottomPx: Int = 56
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.setOnApplyWindowInsetsListener { v, insets ->
                val sysBars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(
                    sysBars.left + extraHorizontalPx,
                    sysBars.top + extraTopPx,
                    sysBars.right + extraHorizontalPx,
                    sysBars.bottom + extraBottomPx
                )
                insets
            }
        } else {
            @Suppress("DEPRECATION")
            view.setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(
                    extraHorizontalPx,
                    insets.systemWindowInsetTop + extraTopPx,
                    extraHorizontalPx,
                    insets.systemWindowInsetBottom + extraBottomPx
                )
                insets
            }
        }
        view.requestApplyInsets()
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

    private fun showAiCoachDialog() {
        val expenses = entries.filter { it.kind.equals("expense", ignoreCase = true) }
        val totalSpent = expenses.sumOf { it.amount }
        val remaining = budget - totalSpent
        val avgExpense = if (expenses.isNotEmpty()) totalSpent / expenses.size else 0.0

        val topCategory = categories
            .map { cat -> cat to expenses.filter { it.category.equals(cat, true) }.sumOf { it.amount } }
            .maxByOrNull { it.second }

        val cal = Calendar.getInstance()
        val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val daysRemaining = max(1, daysInMonth - dayOfMonth + 1)
        val safeDailySpend = if (remaining > 0.0) remaining / daysRemaining else 0.0

        val adviceText = buildString {
            appendLine("Budget Health:")
            if (remaining >= 0.0) {
                appendLine("• Remaining: ${currencyFormatter.format(remaining)} across $daysRemaining days left this month.")
                appendLine("• Safe daily pace: ~${currencyFormatter.format(safeDailySpend)}/day.")
            } else {
                appendLine("• Over budget by ${currencyFormatter.format(abs(remaining))}.")
                appendLine("• Pause discretionary spend and prioritize essentials.")
            }
            appendLine()
            appendLine("Spend Patterns:")
            if (topCategory != null && topCategory.second > 0.0) {
                appendLine("• Top category: ${topCategory.first} (${currencyFormatter.format(topCategory.second)}).")
            } else {
                appendLine("• No category spend logged yet.")
            }
            appendLine("• Average expense: ${currencyFormatter.format(avgExpense)}.")
            appendLine()
            append("Tap 'Quick AI Add' below to log an entry from a single sentence.")
        }

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("SpendWise AI Assistant")
            .setMessage(adviceText)
            .setPositiveButton("Quick AI Add") { _, _ -> showQuickAiEntryDialog() }
            .setNeutralButton("Close", null)
            .show()
    }

    private fun showQuickAiEntryDialog() {
        val input = EditText(this).apply {
            hint = "e.g., Paid 320 via UPI for lunch at cafe"
            minLines = 2
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(input)
        }

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("Quick AI Entry")
            .setMessage("Describe your expense or income naturally:")
            .setView(wrapper)
            .setPositiveButton("Parse & Review") { _, _ ->
                val promptText = input.text.toString().trim()
                if (promptText.isBlank()) {
                    updateStatus("Enter a sentence to parse")
                    return@setPositiveButton
                }
                val draft = parseNaturalLanguageEntry(promptText)
                showEntryDialog(prefill = draft)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun parseNaturalLanguageEntry(text: String): Entry {
        val amountMatch = Regex("""(?:₹|INR|Rs\.?)?\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})|[0-9]+(?:\.[0-9]{1,2})?)""")
            .find(text)
        val amount = amountMatch?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0

        val isIncome = text.contains("salary", true) ||
            text.contains("credited", true) ||
            text.contains("received", true) ||
            text.contains("income", true) ||
            text.contains("refund", true)

        val paymentMethod = when {
            text.contains("upi", true) || text.contains("gpay", true) || text.contains("phonepe", true) || text.contains("paytm", true) -> "UPI"
            text.contains("card", true) || text.contains("credit", true) || text.contains("debit", true) -> "Card"
            text.contains("cash", true) -> "Cash"
            else -> "UPI"
        }

        val category = when {
            isIncome -> "Other"
            text.contains("food", true) || text.contains("lunch", true) || text.contains("dinner", true) ||
                text.contains("breakfast", true) || text.contains("coffee", true) || text.contains("biryani", true) ||
                text.contains("cafe", true) || text.contains("tiffin", true) -> "Food"
            text.contains("petrol", true) || text.contains("diesel", true) || text.contains("fuel", true) ||
                text.contains("auto", true) || text.contains("bus", true) || text.contains("cab", true) ||
                text.contains("uber", true) || text.contains("ola", true) -> "Transport"
            text.contains("bill", true) || text.contains("electricity", true) || text.contains("power", true) ||
                text.contains("wifi", true) || text.contains("internet", true) || text.contains("recharge", true) -> "Bills"
            text.contains("medicine", true) || text.contains("pharmacy", true) || text.contains("doctor", true) ||
                text.contains("hospital", true) || text.contains("health", true) -> "Health"
            text.contains("movie", true) || text.contains("game", true) || text.contains("ott", true) ||
                text.contains("ticket", true) -> "Entertainment"
            text.contains("shop", true) || text.contains("clothes", true) || text.contains("amazon", true) ||
                text.contains("flipkart", true) || text.contains("grocery", true) -> "Shopping"
            else -> "Other"
        }

        val cleanTitle = text
            .replace(Regex("""(?i)\b(paid|spent|received|credited|via|using|for|on|rs\.?|inr|₹)\b"""), " ")
            .replace(Regex("""[0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(36)
            .ifBlank { category }

        return Entry(
            id = UUID.randomUUID().toString(),
            title = cleanTitle,
            amount = amount,
            category = category,
            kind = if (isIncome) "income" else "expense",
            date = System.currentTimeMillis(),
            paymentMethod = paymentMethod,
            description = text
        )
    }

    private fun showScanDocOptionsDialog() {
        val options = arrayOf("Take Photo with Camera", "Choose Image from Gallery")
        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("Scan Doc (OCR)")
            .setItems(options) { _, which ->
                if (which == 0) {
                    launchCameraCapture()
                } else {
                    launchReceiptPicker()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun launchCameraCapture() {
        val scanDir = File(cacheDir, "receipt_scans").apply { mkdirs() }
        val photoFile = File(scanDir, "receipt_${System.currentTimeMillis()}.jpg")
        pendingCameraFile = photoFile

        val authority = "${applicationContext.packageName}.capturefiles"
        val photoUri = FileProvider.getUriForFile(this, authority, photoFile)
        pendingCameraUri = photoUri

        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val resolvedActivities = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        for (resolved in resolvedActivities) {
            val pkg = resolved.activityInfo.packageName
            grantUriPermission(
                pkg,
                photoUri,
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }

        try {
            startActivityForResult(intent, REQ_CAPTURE_RECEIPT)
        } catch (_: Exception) {
            revokeUriPermission(
                photoUri,
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            pendingCameraUri = null
            updateStatus("No camera app found; opening gallery instead")
            launchReceiptPicker()
        }
    }

    private fun saveBitmapToCache(bitmap: Bitmap): File? {
        return try {
            val scanDir = File(cacheDir, "receipt_scans").apply { mkdirs() }
            val file = File(scanDir, "receipt_thumb_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.flush()
            }
            file
        } catch (_: Exception) {
            null
        }
    }

    private fun launchReceiptPicker() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        startActivityForResult(Intent.createChooser(intent, "Select Bill or Receipt"), REQ_PICK_RECEIPT)
    }

    private fun exportEntriesToCsv() {
        if (entries.isEmpty()) {
            updateStatus("No entries to export")
            return
        }

        updateStatus("Exporting CSV...")
        worker.execute {
            try {
                val baseDir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: cacheDir
                val outDir = File(baseDir, "SpendWiseAI").apply { mkdirs() }
                val csvFile = File(outDir, "spendwise_entries.csv")

                val header = listOf(
                    "id",
                    "date",
                    "title",
                    "kind",
                    "category",
                    "amount",
                    "currency",
                    "payment_method",
                    "receipt_number",
                    "subtotal",
                    "tax_amount",
                    "description"
                ).joinToString(",")

                val rows = entries.map { e ->
                    val formattedDate = if (e.date > 0L) csvTimestampFormatter.format(Date(e.date)) else ""
                    listOf(
                        e.id,
                        formattedDate,
                        e.title,
                        e.kind,
                        e.category,
                        e.amount.toString(),
                        e.currency,
                        e.paymentMethod,
                        e.receiptNumber,
                        e.subtotal?.toString().orEmpty(),
                        e.taxAmount?.toString().orEmpty(),
                        e.description
                    ).joinToString(",") { cell -> escapeCsvCell(cell) }
                }

                val csvContent = (listOf(header) + rows).joinToString("\n")
                csvFile.writeText(csvContent, Charsets.UTF_8)

                runOnUiThread {
                    updateStatus("Exported ${entries.size} rows to ${csvFile.name}")
                    val shareUri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "${applicationContext.packageName}.capturefiles",
                        csvFile
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_SUBJECT, "SpendWise AI Entries CSV")
                        putExtra(Intent.EXTRA_TEXT, "Exported ${entries.size} SpendWise AI entries (${csvFile.name})")
                        putExtra(Intent.EXTRA_STREAM, shareUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        startActivity(Intent.createChooser(shareIntent, "Export / Share CSV"))
                    } catch (_: Exception) {
                        updateStatus("Saved CSV at ${csvFile.absolutePath}")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateStatus("CSV export failed: ${e.message ?: "error"}")
                }
            }
        }
    }

    private fun escapeCsvCell(value: String): String {
        val sanitized = value.replace("\r\n", " ").replace("\n", " ").replace("\r", " ")
        val needsQuotes = sanitized.contains(',') || sanitized.contains('"')
        val escaped = sanitized.replace("\"", "\"\"")
        return if (needsQuotes) "\"$escaped\"" else escaped
    }

    private fun runOcrOnReceiptUri(uri: Uri, sourceLabel: String) {
        updateStatus("Scanning receipt image...")
        worker.execute {
            try {
                val extractedText = recognizeTextWithMlKitIfAvailable(uri)
                val parsed = parseReceiptText(extractedText, sourceLabel)
                runOnUiThread {
                    if (extractedText.isNotBlank()) {
                        updateStatus("OCR extracted ${currencyFormatter.format(parsed.amount)}")
                    } else {
                        updateStatus("Image ready · Confirm amount or enter details")
                    }
                    showEntryDialog(prefill = parsed)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateStatus("OCR fallback: ${e.message ?: "enter details manually"}")
                    showEntryDialog(
                        prefill = Entry(
                            id = UUID.randomUUID().toString(),
                            title = "Scanned Bill",
                            amount = 0.0,
                            category = "Bills",
                            kind = "expense",
                            date = System.currentTimeMillis(),
                            paymentMethod = "Camera OCR",
                            description = "Source: $sourceLabel"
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

    private fun extractNumberFromLine(line: String): Double? {
        val match = Regex("""([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})|[0-9]+(?:\.[0-9]{1,2})?)""")
            .find(line)
        return match?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
    }

    private fun parseReceiptText(rawText: String, sourceUri: String): Entry {
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val merchantLine = lines.firstOrNull { line ->
            line.any { it.isLetter() } &&
                !line.contains("invoice", ignoreCase = true) &&
                !line.contains("receipt", ignoreCase = true) &&
                !line.contains("gst", ignoreCase = true) &&
                !line.contains("subtotal", ignoreCase = true)
        } ?: "Scanned Receipt"

        val receiptNumber = lines.firstNotNullOfOrNull { line ->
            val match = Regex(
                """(?i)\b(?:inv(?:oice)?|bill|receipt|rcpt|txn|ref)(?:\s*(?:no\.?|num|number|#))?[\s:.-]*([A-Za-z0-9/_-]{3,24})"""
            ).find(line)
            match?.groupValues?.get(1)?.trim('-', '.', ':')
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

        val normalizedSig = rawText.lowercase(Locale.ROOT)
            .replace(Regex("""[^a-z0-9.]+"""), " ")
            .trim()
            .take(180)
        val fingerprintSource = if (normalizedSig.isNotBlank()) {
            "${receiptNumber.uppercase(Locale.ROOT)}|${"%.2f".format(Locale.US, amount)}|$normalizedSig"
        } else {
            "$sourceUri|${"%.2f".format(Locale.US, amount)}"
        }
        val fingerprint = UUID.nameUUIDFromBytes(fingerprintSource.toByteArray()).toString()

        return Entry(
            id = UUID.randomUUID().toString(),
            title = merchantLine.take(40),
            amount = amount,
            category = guessedCategory,
            kind = "expense",
            date = System.currentTimeMillis(),
            receiptNumber = receiptNumber,
            subtotal = subtotal,
            taxAmount = taxAmount,
            paymentMethod = if (rawText.contains("upi", ignoreCase = true)) "UPI" else "Camera OCR",
            description = rawText.take(300),
            receiptFingerprint = fingerprint
        )
    }

    private fun showEntryActionsDialog(entry: Entry) {
        val details = buildString {
            append("${entry.title.ifBlank { entry.category }} · ${currencyFormatter.format(entry.amount)}")
            if (entry.receiptNumber.isNotBlank()) {
                append("\nReceipt: ${entry.receiptNumber}")
            }
            if (entry.subtotal != null || entry.taxAmount != null) {
                val subText = entry.subtotal?.let { "Subtotal ${currencyFormatter.format(it)}" }
                val taxText = entry.taxAmount?.let { "Tax ${currencyFormatter.format(it)}" }
                val breakdown = listOfNotNull(subText, taxText).joinToString(" · ")
                if (breakdown.isNotBlank()) append("\n$breakdown")
            }
        }

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("Transaction Options")
            .setMessage(details)
            .setPositiveButton("Edit") { _, _ ->
                showEntryDialog(prefill = entry, editingEntryId = entry.id)
            }
            .setNegativeButton("Delete") { _, _ ->
                confirmDeleteEntry(entry)
            }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun showEntryDialog(prefill: Entry? = null, editingEntryId: String? = null) {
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

        val dialogTitle = when {
            editingEntryId != null -> "Edit Entry"
            prefill != null -> "Review Entry"
            else -> "New Entry"
        }

        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle(dialogTitle)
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
                    id = editingEntryId ?: prefill?.id ?: UUID.randomUUID().toString(),
                    title = title,
                    amount = amount,
                    category = categorySpinner.selectedItem.toString(),
                    kind = kindSpinner.selectedItem.toString(),
                    date = prefill?.date ?: System.currentTimeMillis(),
                    receiptNumber = prefill?.receiptNumber.orEmpty(),
                    subtotal = prefill?.subtotal,
                    taxAmount = prefill?.taxAmount,
                    paymentMethod = paymentInput.text.toString().trim().ifBlank { "UPI" },
                    description = notesInput.text.toString().trim(),
                    receiptFingerprint = prefill?.receiptFingerprint.orEmpty()
                )

                val existingIndex = if (editingEntryId != null) {
                    entries.indexOfFirst { it.id == editingEntryId }
                } else {
                    -1
                }

                val duplicateEntry = entries.firstOrNull { existing ->
                    existing.id != editingEntryId && (
                        (entry.receiptFingerprint.isNotBlank() && existing.receiptFingerprint == entry.receiptFingerprint) ||
                            (entry.receiptNumber.isNotBlank() &&
                                existing.receiptNumber.equals(entry.receiptNumber, ignoreCase = true) &&
                                abs(existing.amount - entry.amount) < 0.01)
                        )
                }

                fun commitEntry() {
                    val existingExpenses = entries.filter {
                        it.id != editingEntryId && it.kind.equals("expense", true)
                    }
                    val avgExpense = if (existingExpenses.isNotEmpty()) {
                        existingExpenses.sumOf { it.amount } / existingExpenses.size
                    } else {
                        0.0
                    }
                    val anomalyNote = if (entry.kind == "expense" && avgExpense > 0.0 && amount > avgExpense * 2.5) {
                        " · AI Alert: Higher than usual (${currencyFormatter.format(avgExpense)} avg)"
                    } else {
                        ""
                    }

                    if (existingIndex >= 0) {
                        entries[existingIndex] = entry
                        saveLocalEntries()
                        render()
                        updateStatus("Updated ${entry.title} (${currencyFormatter.format(amount)})$anomalyNote")
                    } else {
                        entries.add(0, entry)
                        saveLocalEntries()
                        render()
                        updateStatus("Saved ${currencyFormatter.format(amount)} under ${entry.category}$anomalyNote")
                    }
                }

                if (duplicateEntry != null) {
                    activeDialog?.dismiss()
                    activeDialog = AlertDialog.Builder(this@MainActivity)
                        .setTitle("Possible Duplicate Receipt")
                        .setMessage(
                            "Matches '${duplicateEntry.title}' (${currencyFormatter.format(duplicateEntry.amount)}) " +
                                "on ${dateFormatter.format(Date(duplicateEntry.date))}. Save anyway?"
                        )
                        .setPositiveButton("Save Anyway") { _, _ -> commitEntry() }
                        .setNegativeButton("Discard", null)
                        .show()
                } else {
                    commitEntry()
                }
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
            setPadding(32, 64, 32, 56)
        }
        applySafeInsets(root)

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
            setPadding(0, 18, 0, 8)
        }

        val scanBtn = pillButton("Scan Doc (OCR)", outlined = false) { showScanDocOptionsDialog() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = 10
            }
        }

        val aiQuickBtn = pillButton("Quick AI Add", outlined = true) { showQuickAiEntryDialog() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val secondaryBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 8, 0, 10)
        }

        val aiCoachBtn = pillButton("AI Coach", outlined = false) { showAiCoachDialog() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = 10
            }
        }

        val screenToggleBtn = pillButton(
            if (activeScreen == "Overview") "Analytics" else "Overview",
            outlined = true
        ) {
            activeScreen = if (activeScreen == "Overview") "Analytics" else "Overview"
            render()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = 10
            }
        }

        val exportBtn = pillButton("CSV", outlined = true) { exportEntriesToCsv() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        actionBar.addView(scanBtn)
        actionBar.addView(aiQuickBtn)
        secondaryBar.addView(aiCoachBtn)
        secondaryBar.addView(screenToggleBtn)
        secondaryBar.addView(exportBtn)

        status = TextView(this).apply {
            text = "Ready · Tap any transaction to edit or delete"
            textSize = 12f
            setTextColor(muted)
            setPadding(0, 4, 0, 16)
        }

        root.addView(headerRow)
        root.addView(actionBar)
        root.addView(secondaryBar)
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
        val kindOptions = listOf("All", "Expense", "Income")
        val paymentOptions = listOf("All", "UPI", "Cash", "Card", "Camera OCR")

        val query = searchQuery.trim().lowercase(Locale.ROOT)
        val filtered = entries.filter { item ->
            val matchesCategory = selectedCategory == "All" ||
                item.category.equals(selectedCategory, ignoreCase = true)

            val matchesKind = when (selectedKind) {
                "Expense" -> item.kind.equals("expense", ignoreCase = true)
                "Income" -> item.kind.equals("income", ignoreCase = true)
                else -> true
            }

            val matchesPayment = selectedPayment == "All" ||
                item.paymentMethod.equals(selectedPayment, ignoreCase = true)

            val matchesSearch = query.isEmpty() ||
                item.title.lowercase(Locale.ROOT).contains(query) ||
                item.category.lowercase(Locale.ROOT).contains(query) ||
                item.paymentMethod.lowercase(Locale.ROOT).contains(query) ||
                item.receiptNumber.lowercase(Locale.ROOT).contains(query) ||
                item.description.lowercase(Locale.ROOT).contains(query)

            matchesCategory && matchesKind && matchesPayment && matchesSearch
        }

        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        container.addView(cardContainer(paddingV = 16, paddingH = 18, bottomMargin = 14).apply {
            val searchRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 10 }
            }

            val searchInput = EditText(this@MainActivity).apply {
                hint = "Search title, receipt #, notes..."
                textSize = 13f
                maxLines = 1
                inputType = InputType.TYPE_CLASS_TEXT
                setTextColor(ink)
                setText(searchQuery)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = 8
                }
            }

            val applySearchBtn = pillButton("Find", outlined = false) {
                searchQuery = searchInput.text.toString()
                render()
            }

            val clearBtn = pillButton("Reset", outlined = true) {
                searchQuery = ""
                selectedCategory = "All"
                selectedKind = "All"
                selectedPayment = "All"
                render()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = 6 }
            }

            searchRow.addView(searchInput)
            searchRow.addView(applySearchBtn)
            searchRow.addView(clearBtn)
            addView(searchRow)

            val dropdownRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val kindSpinner = Spinner(this@MainActivity).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    kindOptions
                )
                setSelection(kindOptions.indexOf(selectedKind).coerceAtLeast(0))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = 8
                }
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(
                        parent: AdapterView<*>?,
                        view: View?,
                        position: Int,
                        id: Long
                    ) {
                        val chosen = kindOptions[position]
                        if (chosen != selectedKind) {
                            selectedKind = chosen
                            render()
                        }
                    }

                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                }
            }

            val paymentSpinner = Spinner(this@MainActivity).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    paymentOptions
                )
                setSelection(paymentOptions.indexOf(selectedPayment).coerceAtLeast(0))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(
                        parent: AdapterView<*>?,
                        view: View?,
                        position: Int,
                        id: Long
                    ) {
                        val chosen = paymentOptions[position]
                        if (chosen != selectedPayment) {
                            selectedPayment = chosen
                            render()
                        }
                    }

                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                }
            }

            dropdownRow.addView(kindSpinner)
            dropdownRow.addView(paymentSpinner)
            addView(dropdownRow)
        })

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
                    text = if (entries.isEmpty()) "No entries yet" else "No matching entries"
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ink)
                })
                addView(TextView(this@MainActivity).apply {
                    text = if (entries.isEmpty()) {
                        "Tap + Add, Quick AI Add, or Scan Doc (OCR) to record your first entry."
                    } else {
                        "Adjust your search or category/kind/payment filters, or tap Reset."
                    }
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
                setOnClickListener { showEntryActionsDialog(item) }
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
                item.receiptNumber.takeIf { it.isNotBlank() }?.let { "#$it" },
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
        val ocrCount = entries.count { it.receiptFingerprint.isNotBlank() || it.paymentMethod.contains("OCR", true) }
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
