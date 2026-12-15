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

    private fun showAiCoachDialog() {
        val expenses = entries.filter { it.kind.equals("
