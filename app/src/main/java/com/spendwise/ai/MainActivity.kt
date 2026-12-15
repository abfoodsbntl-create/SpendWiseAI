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

    override fun onDestroy() {
        worker.shutdown()
