package com.spendwise.ai

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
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
import java.io.File
import java.io.FileOutputStream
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

    private val currencyFormatter = NumberFormat.getCurrencyInstance(Locale("en", "IN")).apply {
        maximumFractionDigits = 2
    }
    private val dateFormatter = SimpleDateFormat("dd MMM yyyy", Locale("en", "IN"))
    private val csvTimestampFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private val entries = mutableListOf<Entry>()
    private var budget = 25000.0
    private var activeScreen = "Overview"
    private var selectedCategory = "All"
    private var accessToken: String? = null
    private var userId: String? = null
    private var activeDialog: AlertDialog? = null
    private var pendingCameraFile: File? = null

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
                val capturedFile = pendingCameraFile
                if (capturedFile != null && capturedFile.exists() && capturedFile.length() > 0L) {
                    runOcrOnReceiptUri(Uri.fromFile(capturedFile), sourceLabel = capturedFile.name)
                    return
                }
                @Suppress("DEPRECATION")
                val thumbBitmap = data?.extras?.get("data") as? Bitmap
                if (thumbBitmap != null) {
                    val savedFile = saveBitmapToCache(thumbBitmap)
                    if (savedFile != null) {
                        runOcrOnReceiptUri(Uri.fromFile(savedFile), sourceLabel = savedFile.name)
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

        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            putExtra(MediaStore.EXTRA_OUTPUT, Uri.fromFile(photoFile))
        }

        try {
            startActivityForResult(intent, REQ_CAPTURE_RECEIPT)
        } catch (_: Exception) {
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
                    updateStatus("Exported ${entries.size} rows to${csvFile.name}")
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_SUBJECT, "SpendWise AI Entries CSV")
                        putExtra(Intent.EXTRA_TEXT, "Exported ${entries.size} SpendWise AI entries (${csvFile.absolutePath})")
                        putExtra(Intent.EXTRA_STREAM, Uri.fromFile(csvFile))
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

    private fun parseReceiptText(rawText: String, sourceUri: String): Entry {
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val merchantLine = lines.firstOrNull { line ->
            line.any { it.isLetter() } &&
                !line.contains("invoice", ignoreCase = true) &&
                !line.contains("receipt", ignoreCase = true) &&
                !line.contains("gst", ignoreCase = true)
        } ?: "Scanned Receipt"

        val numberRegex = Regex(
