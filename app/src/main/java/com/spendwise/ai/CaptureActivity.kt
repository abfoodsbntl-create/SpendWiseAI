package com.spendwise.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.provider.MediaStore
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Voice and receipt capture companion screen. It is intentionally foreground-only. */
class CaptureActivity : Activity() {
    private var recognizer: SpeechRecognizer? = null
    private var capturedImage: Bitmap? = null
    private lateinit var status: TextView
    private lateinit var imagePreview: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Voice & receipt capture"
        showHome()
    }

    override fun onDestroy() {
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        capturedImage = null
        super.onDestroy()
    }

    private fun showHome() {
        val content = column()
        content.addView(text("Quick expense capture", 24f, true))
        content.addView(text("Use your voice or photograph a receipt. Nothing is saved until you review and confirm the draft.", 15f))
        content.addView(button("🎙  Speak an expense") { explainThenRequest(Manifest.permission.RECORD_AUDIO) { startListening() } })
        content.addView(button("📷  Capture a receipt") { explainThenRequest(Manifest.permission.CAMERA) { openCamera() } })
        status = text("Microphone and camera are used only after you tap a button. Speech recognition is handled by the device speech service; this feature does not save audio or upload images.", 13f)
        content.addView(status)
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun explainThenRequest(permission: String, onGranted: () -> Unit) {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            onGranted()
            return
        }
        val microphone = permission == Manifest.permission.RECORD_AUDIO
        AlertDialog.Builder(this)
            .setTitle(if (microphone) "Allow voice entry?" else "Allow receipt capture?")
            .setMessage(if (microphone) "Microphone access is needed only while you actively dictate an expense. Android's selected speech recognition service converts speech to text; this app does not retain recordings." else "Camera access is needed only after you request a receipt photo. The captured image is processed on this device and is not uploaded by this feature.")
            .setPositiveButton("Continue") { _, _ -> requestPermissions(arrayOf(permission), if (microphone) AUDIO_REQUEST else CAMERA_REQUEST) }
            .setNegativeButton("Not now", null)
            .show()
    }

    @Deprecated("Uses the platform runtime permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (requestCode == AUDIO_REQUEST) startListening() else if (requestCode == CAMERA_REQUEST) openCamera()
        } else {
            val permission = if (requestCode == AUDIO_REQUEST) Manifest.permission.RECORD_AUDIO else Manifest.permission.CAMERA
            val permanentlyDenied = !shouldShowRequestPermissionRationale(permission)
            AlertDialog.Builder(this).setTitle("Permission not granted")
                .setMessage("${if (requestCode == AUDIO_REQUEST) "Voice entry" else "Receipt capture"} needs permission to work. You can continue adding expenses manually${if (permanentlyDenied) ", or enable permission in Android app settings" else ""}.")
                .setPositiveButton("OK", null).show()
        }
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Speech recognition is not available on this device")
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { service ->
            service.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { status.text = "Listening… Tap Stop when finished." }
                override fun onBeginningOfSpeech() { status.text = "Listening to your expense…" }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { status.text = "Finishing speech recognition…" }
                override fun onError(error: Int) { status.text = "Listening stopped."; toast("Couldn't recognize speech. Please try again or enter it manually.") }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    status.text = "Listening stopped. Review the draft below."
                    if (spoken.isBlank()) toast("No speech was recognized") else showExpenseDraft(parseExpense(spoken), spoken)
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Say: I spent 500 rupees on food")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            service.startListening(intent)
        }
        status.text = "Listening… Tap Stop when finished."
        // A visible stop control is shown while the recognizer is active.
        showListeningControls()
    }

    private fun showListeningControls() {
        val root = column()
        root.addView(text("Voice expense entry", 24f, true))
        status = text("Listening…", 15f)
        root.addView(status)
        root.addView(button("■  Stop listening") { recognizer?.stopListening(); status.text = "Stopped. Waiting for the recognized text…" })
        root.addView(button("Cancel") { recognizer?.cancel(); showHome() })
        setContentView(root)
    }

    private data class Draft(val title: String, val amount: Double?, val category: String)

    private fun parseExpense(spoken: String): Draft {
        val normalized = spoken.lowercase(Locale.ROOT)
        val amountText = Regex("(?:₹|inr\\s*)?([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*(?:rupees?|rs\\.?|inr)?", RegexOption.IGNORE_CASE)
            .find(normalized)?.groupValues?.getOrNull(1)
        val amount = amountText?.replace(",", "")?.toDoubleOrNull()
        val category = when {
            listOf("food", "restaurant", "lunch", "dinner", "coffee", "groceries").any(normalized::contains) -> "Food"
            listOf("taxi", "cab", "bus", "train", "fuel", "transport").any(normalized::contains) -> "Transport"
            listOf("shopping", "clothes", "store").any(normalized::contains) -> "Shopping"
            listOf("electricity", "bill", "internet", "rent").any(normalized::contains) -> "Bills"
            listOf("doctor", "medicine", "health").any(normalized::contains) -> "Health"
            listOf("movie", "music", "entertainment").any(normalized::contains) -> "Entertainment"
            else -> "Other"
        }
        val title = Regex("\\b(?:on|for)\\s+(.+)$", RegexOption.IGNORE_CASE).find(spoken)?.groupValues?.getOrNull(1)
            ?.replace(Regex("[.!?]$"), "")?.trim()?.takeIf(String::isNotBlank) ?: category
        return Draft(title, amount, category)
    }

    private fun openCamera() {
        // Delegate capture to the system camera. No camera session runs in the background.
        try {
            startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE), CAMERA_CAPTURE)
        } catch (_: Exception) {
            toast("No camera app is available")
        }
    }

    @Deprecated("Uses the platform camera intent for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != CAMERA_CAPTURE || resultCode != RESULT_OK) return
        val bitmap = data?.extras?.get("data") as? Bitmap
        if (bitmap == null) {
            toast("The camera did not return a receipt image")
            return
        }
        capturedImage = bitmap
        imagePreview.setImageBitmap(bitmap)
        status.text = "Receipt captured. Reading text on this device…"
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                val recognized = result.text
                val amount = extractAmount(recognized)
                val merchant = recognized.lineSequence().map(String::trim).firstOrNull { it.length in 3..45 && it.any(Char::isLetter) } ?: "Scanned receipt"
                showExpenseDraft(Draft(merchant, amount, "Other"), recognized)
            }
            .addOnFailureListener { toast("Couldn't read the receipt. You can still enter the details manually."); showExpenseDraft(Draft("Scanned receipt", null, "Other"), "") }
    }

    private fun showExpenseDraft(draft: Draft, sourceText: String) {
        val content = column()
        content.addView(text("Review expense draft", 24f, true))
        content.addView(text("Check and edit these details before saving. Source: ${sourceText.take(180).ifBlank { "receipt image" }}", 13f))
        imagePreview = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; capturedImage?.let(::setImageBitmap) }
        if (capturedImage != null) content.addView(imagePreview, LinearLayout.LayoutParams(-1, dp(190)))
        val title = EditText(this).apply { hint = "What was it for?"; setText(draft.title); setSingleLine(true) }
        val amount = EditText(this).apply { hint = "Amount in ₹"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; draft.amount?.let { setText(it.toString()) } }
        content.addView(title); content.addView(amount)
        content.addView(button("Save expense") {
            val value = amount.text.toString().replace(",", "").toDoubleOrNull()
            if (value == null || value <= 0) toast("Enter a valid amount")
            else { saveLocalExpense(title.text.toString().trim().ifBlank { "Expense" }, value, draft.category); capturedImage = null; toast("Expense saved on this device"); showHome() }
        })
        content.addView(button("Cancel") { capturedImage = null; showHome() })
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun extractAmount(text: String): Double? {
        val totalLine = text.lines().lastOrNull { it.contains(Regex("(?i)total|amount due|grand total|net amount")) }
        val amountPattern = Regex("(?:₹|INR\\s*)?([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE)
        val candidate = totalLine?.let { amountPattern.findAll(it).lastOrNull()?.groupValues?.get(1) }
            ?: text.lines().asReversed().take(6).firstNotNullOfOrNull { amountPattern.findAll(it).lastOrNull()?.groupValues?.get(1) }
        return candidate?.replace(",", "")?.toDoubleOrNull()?.takeIf { it > 0 && it < 10_000_000 }
    }

    /** Keep the same JSON shape as MainActivity's offline/local entry store. */
    private fun saveLocalExpense(title: String, amount: Double, category: String) {
        val prefs = getSharedPreferences("spendwise", MODE_PRIVATE)
        val key = "entries_local"
        val existing = runCatching { JSONArray(prefs.getString(key, "[]") ?: "[]") }.getOrDefault(JSONArray())
        existing.put(JSONObject().put("id", UUID.randomUUID().toString()).put("title", title).put("amount", amount)
            .put("category", category).put("kind", "EXPENSE").put("date", System.currentTimeMillis()))
        prefs.edit().putString(key, existing.toString()).apply()
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(24), dp(20), dp(24))
        setBackgroundColor(android.graphics.Color.rgb(246, 248, 246))
    }
    private fun text(value: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(android.graphics.Color.rgb(28, 43, 39)); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(8), 0, dp(8))
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value; gravity = Gravity.CENTER; setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()

    companion object {
        private const val AUDIO_REQUEST = 201
        private const val CAMERA_REQUEST = 202
        private const val CAMERA_CAPTURE = 203
    }
}
