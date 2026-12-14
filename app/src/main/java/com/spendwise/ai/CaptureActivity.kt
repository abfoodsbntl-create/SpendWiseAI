package com.spendwise.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/** Foreground-only capture screen. Results return to MainActivity for normal expense creation. */
class CaptureActivity : Activity() {
    private val categories = listOf("Food", "Transport", "Shopping", "Bills", "Health", "Entertainment", "Other")
    private val imageWorker = Executors.newSingleThreadExecutor()
    private var recognizer: SpeechRecognizer? = null
    private var capturedFile: File? = null
    private var capturedUri: Uri? = null
    private var imageFromCamera = false
    private lateinit var status: TextView
    private lateinit var imagePreview: ImageView
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        capturedFile = savedInstanceState?.getString(STATE_CAPTURE_FILE)?.let(::File)?.takeIf(File::exists)
        capturedUri = savedInstanceState?.getString(STATE_CAPTURE_URI)?.let { Uri.parse(it) }
        imageFromCamera = savedInstanceState?.getBoolean(STATE_IMAGE_FROM_CAMERA) ?: false
        title = "Smart expense scanner"
        showHome()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        capturedFile?.let { outState.putString(STATE_CAPTURE_FILE, it.absolutePath) }
        capturedUri?.let { outState.putString(STATE_CAPTURE_URI, it.toString()) }
        outState.putBoolean(STATE_IMAGE_FROM_CAMERA, imageFromCamera)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        capturedFile?.delete()
        imageWorker.shutdown()
        super.onDestroy()
    }

    private fun showHome() {
        val content = column()
        content.addView(text("Smart expense capture", 27f, true))
        content.addView(text("Scan a receipt or describe an expense. Review every detail before it is added to your activity.", 15f, color = muted))
        content.addView(sectionTitle("SCAN A RECEIPT", "On-device OCR"))
        content.addView(actionCard("▣", "Take a receipt photo", "Open your camera and capture a clear bill") {
            explainThenRequest(Manifest.permission.CAMERA) { openCamera() }
        })
        content.addView(actionCard("↥", "Upload a receipt image", "Choose a JPG, PNG, HEIC or WebP image") { chooseImage() })
        content.addView(sectionTitle("SPEAK AN EXPENSE", "Hands-free entry"))
        content.addView(actionCard("◉", "Describe your expense", "For example: “I spent 500 rupees on groceries today.”") {
            explainThenRequest(Manifest.permission.RECORD_AUDIO) { startListening() }
        })
        status = text("Camera and microphone access are requested only after you choose that feature. Receipt images are processed on this device; no audio is saved.", 13f, color = muted)
        content.addView(status, marginParams(16))
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(content) })
    }

    private fun explainThenRequest(permission: String, onGranted: () -> Unit) {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            onGranted()
            return
        }
        val microphone = permission == Manifest.permission.RECORD_AUDIO
        AlertDialog.Builder(this)
            .setTitle(if (microphone) "Allow voice entry?" else "Allow receipt camera?")
            .setMessage(
                if (microphone) "Microphone access is needed only while you actively dictate an expense. The selected speech service converts speech to text; this app does not save recordings."
                else "Camera access is needed only for the receipt photo you request. The image is processed on this device and is not uploaded."
            )
            .setPositiveButton("Continue") { _, _ ->
                requestPermissions(arrayOf(permission), if (microphone) AUDIO_REQUEST else CAMERA_REQUEST)
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    @Deprecated("Uses the platform runtime permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (requestCode == AUDIO_REQUEST) startListening() else if (requestCode == CAMERA_REQUEST) openCamera()
            return
        }
        val permission = if (requestCode == AUDIO_REQUEST) Manifest.permission.RECORD_AUDIO else Manifest.permission.CAMERA
        val permanentlyDenied = !shouldShowRequestPermissionRationale(permission)
        AlertDialog.Builder(this).setTitle("Permission not granted")
            .setMessage("${if (requestCode == AUDIO_REQUEST) "Voice entry" else "Camera capture"} needs permission. You can upload a receipt or enter expenses manually${if (permanentlyDenied) ", or enable permission in app settings" else ""}.")
            .setPositiveButton("OK", null).show()
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Speech recognition is not available on this device. You can still scan or upload a receipt.")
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
                override fun onError(error: Int) {
                    status.text = "Listening stopped. You can try again or choose another capture option."
                    toast("Couldn't recognize speech. Please try again or enter it manually.")
                    recognizer?.destroy()
                    recognizer = null
                    showHome()
                }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    recognizer?.destroy()
                    recognizer = null
                    if (spoken.isBlank()) {
                        toast("No speech was recognized")
                        showHome()
                    } else showExpenseDraft(ExpenseExtractionService.fromSpeech(spoken), spoken)
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Say: I spent 500 rupees on groceries today")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            service.startListening(intent)
        }
        showListeningControls()
    }

    private fun showListeningControls() {
        val root = column()
        root.addView(text("Voice expense entry", 25f, true))
        status = text("●  Listening…", 16f, color = green)
        root.addView(status)
        root.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }, marginParams(10))
        root.addView(button("■  Stop listening") {
            recognizer?.stopListening()
            status.text = "Stopped. Waiting for the recognized words…"
        }, marginParams(14))
        root.addView(button("Cancel") { recognizer?.cancel(); showHome() }, marginParams(8))
        setContentView(root)
    }

    private fun openCamera() {
        capturedFile?.delete()
        val folder = File(cacheDir, "receipts").apply { mkdirs() }
        capturedFile = File(folder, "${UUID.randomUUID()}.jpg")
        capturedUri = FileProvider.getUriForFile(this, "$packageName.capturefiles", capturedFile!!)
        val intent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(android.provider.MediaStore.EXTRA_OUTPUT, capturedUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            clipData = android.content.ClipData.newRawUri("Receipt image", capturedUri)
        }
        try {
            startActivityForResult(intent, CAMERA_CAPTURE)
        } catch (_: android.content.ActivityNotFoundException) {
            capturedFile?.delete()
            capturedFile = null
            capturedUri = null
            toast("No camera app is available. You can upload a receipt image instead.")
        } catch (error: Exception) {
            capturedFile?.delete()
            capturedFile = null
            capturedUri = null
            toast("Couldn't open the camera: ${error.localizedMessage ?: "try uploading a receipt"}")
        }
    }

    private fun chooseImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/jpeg", "image/png", "image/heic", "image/webp"))
        }
        try {
            startActivityForResult(intent, IMAGE_PICKER)
        } catch (_: Exception) {
            toast("No image picker is available")
        }
    }

    @Deprecated("Uses platform activities for compatibility with the current app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CAMERA_CAPTURE) {
            if (resultCode != RESULT_OK || capturedFile?.length()?.let { it > 0 } != true) {
                capturedFile?.delete()
                capturedFile = null
                capturedUri = null
                if (resultCode == RESULT_OK) toast("The camera did not return a receipt image")
                return
            }
            processImage(capturedUri ?: return, fromCamera = true)
            return
        }
        if (requestCode != IMAGE_PICKER || resultCode != RESULT_OK) return
        val uri = data?.data ?: run { toast("No image was selected"); return }
        if (contentResolver.getType(uri)?.startsWith("image/") != true) {
            toast("Choose an image file such as JPG, PNG, HEIC or WebP")
            return
        }
        processImage(uri, fromCamera = false)
    }

    private fun processImage(uri: Uri, fromCamera: Boolean) {
        val root = column()
        root.addView(text("Reading your receipt", 25f, true))
        root.addView(text("Extracting receipt details on this device. This may take a moment.", 14f, color = muted))
        progress = ProgressBar(this).apply { isIndeterminate = true }
        root.addView(progress, marginParams(14))
        status = text("Preparing image…", 13f, color = muted)
        root.addView(status)
        setContentView(root)
        if (fromCamera && (capturedFile?.length() ?: 0L) > MAX_IMAGE_BYTES) {
            capturedFile?.delete()
            capturedFile = null
            capturedUri = null
            toast("This image is over 20 MB. Try a lower-resolution camera setting.")
            showHome()
            return
        }
        if (!fromCamera) {
            capturedFile?.delete()
            capturedFile = null
            capturedUri = uri
            imageFromCamera = false
        } else {
            imageFromCamera = true
        }
        imageWorker.execute {
            var processingUri = uri
            if (!fromCamera) {
                var localImage: File? = null
                try {
                    val folder = File(cacheDir, "receipts").apply { mkdirs() }
                    val imageFile = File(folder, "${UUID.randomUUID()}.jpg")
                    localImage = imageFile
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(imageFile).use { output ->
                            val buffer = ByteArray(8192)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > MAX_IMAGE_BYTES) throw IOException("This image is over 20 MB. Choose a smaller image.")
                                output.write(buffer, 0, count)
                            }
                            if (total == 0L) throw IOException("The selected image is empty.")
                        }
                    } ?: throw IOException("Couldn't read the selected image.")
                    capturedFile = imageFile
                    runOnUiThread { capturedUri = uri }
                    processingUri = FileProvider.getUriForFile(this, "$packageName.capturefiles", imageFile)
                } catch (error: Exception) {
                    localImage?.delete()
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        toast(error.localizedMessage ?: "Couldn't read this image")
                        showHome()
                    }
                    return@execute
                }
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) recognizeImage(processingUri)
            }
        }
    }

    private fun recognizeImage(uri: Uri) {
        status.text = "Recognizing merchant, totals and GST…"
        imageWorker.execute {
            try {
                val image = InputImage.fromFilePath(this, uri)
                val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                try {
                    textRecognizer.process(image)
                        .addOnSuccessListener { result ->
                            textRecognizer.close()
                            if (isFinishing || isDestroyed) return@addOnSuccessListener
                            val text = result.text
                            if (text.isBlank()) {
                                toast("No readable text found. Try a clearer, well-lit image.")
                                showExpenseDraft(ExpenseExtraction(), "")
                            } else showExpenseDraft(ExpenseExtractionService.fromReceipt(text), text)
                        }
                        .addOnFailureListener { error ->
                            textRecognizer.close()
                            if (isFinishing || isDestroyed) return@addOnFailureListener
                            toast("Couldn't read this image: ${error.localizedMessage ?: "try another image"}")
                            showExpenseDraft(ExpenseExtraction(), "")
                        }
                } catch (error: Exception) {
                    textRecognizer.close()
                    throw error
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    toast("Couldn't open that image: ${error.localizedMessage ?: "choose another image"}")
                    showExpenseDraft(ExpenseExtraction(), "")
                }
            }
        }
    }

    private fun showExpenseDraft(draft: ExpenseExtraction, sourceText: String) {
        val content = column()
        content.addView(text("Review expense", 25f, true))
        content.addView(text("Verify the extracted details before adding this expense to your activity.", 14f, color = muted))
        if (sourceText.isBlank()) {
            content.addView(text("We couldn't read the image. Enter the details manually or try a clearer photo.", 14f, color = Color.rgb(174, 76, 57)))
        }
        if (capturedUri != null) {
            imagePreview = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; setImageURI(capturedUri) }
            content.addView(imagePreview, LinearLayout.LayoutParams(-1, dp(190)))
            content.addView(button(if (imageFromCamera) "Retake photo" else "Choose another image") {
                if (imageFromCamera) openCamera() else chooseImage()
            }, marginParams(4))
        }

        content.addView(fieldLabel("MERCHANT / WHAT WAS IT FOR"))
        val merchant = edit(draft.merchant, "Merchant or expense description")
        content.addView(merchant)
        content.addView(fieldLabel("TOTAL AMOUNT (₹)"))
        val amount = edit(draft.amount?.let { "%.2f".format(Locale.US, it) }.orEmpty(), "Amount in ₹", number = true)
        content.addView(amount)
        content.addView(fieldLabel("CATEGORY"))
        val category = Spinner(this).apply {
            adapter = ArrayAdapter(this@CaptureActivity, android.R.layout.simple_spinner_dropdown_item, categories)
            setSelection(categories.indexOf(draft.category).takeIf { it >= 0 } ?: categories.lastIndex)
        }
        content.addView(category)
        content.addView(fieldLabel("TRANSACTION DATE"))
        val dateText = EditText(this).apply {
            hint = "Select date"
            contentDescription = "Transaction date. Tap to choose a date."
            isFocusable = false
            setText(draft.transactionDate?.let { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(it)) }.orEmpty())
            setOnClickListener {
                val calendar = Calendar.getInstance().apply { draft.transactionDate?.let { timeInMillis = it } }
                DatePickerDialog(this@CaptureActivity, { _, year, month, day ->
                    setText("%02d/%02d/%04d".format(Locale.US, day, month + 1, year))
                }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH)).show()
            }
        }
        content.addView(dateText)

        content.addView(fieldLabel("RECEIPT / INVOICE NUMBER"))
        val receipt = edit(draft.receiptNumber, "Optional")
        content.addView(receipt)
        content.addView(fieldLabel("SUBTOTAL (₹)  ·  GST / TAX (₹)"))
        val taxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val subtotal = edit(draft.subtotal?.let { "%.2f".format(Locale.US, it) }.orEmpty(), "Subtotal", number = true)
        val tax = edit(draft.taxAmount?.let { "%.2f".format(Locale.US, it) }.orEmpty(), "Tax / GST", number = true)
        taxRow.addView(subtotal, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        taxRow.addView(tax, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
        content.addView(taxRow)
        content.addView(fieldLabel("PAYMENT METHOD  ·  CURRENCY"))
        val paymentRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val payment = edit(draft.paymentMethod, "e.g. UPI, cash")
        val currency = edit(draft.currency, "INR")
        paymentRow.addView(payment, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        paymentRow.addView(currency, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
        content.addView(paymentRow)
        content.addView(fieldLabel("DESCRIPTION"))
        val description = edit(draft.description, "Optional details").apply { minLines = 2; gravity = Gravity.TOP }
        content.addView(description)
        if (sourceText.isNotBlank()) {
            content.addView(text("Receipt text was recognized on-device. Review these suggestions carefully; OCR can make mistakes.", 12f, color = muted), marginParams(12))
        }
        content.addView(button("Confirm expense") {
            val value = amount.text.toString().replace(",", "").toDoubleOrNull()
            if (value == null || value <= 0.0) {
                toast("Enter a valid amount")
                return@button
            }
            val selectedDate = dateText.text.toString().takeIf(String::isNotBlank)?.let(::parseDate)
            if (dateText.text.isNotBlank() && selectedDate == null) {
                toast("Enter a valid transaction date")
                return@button
            }
            val result = Intent().apply {
                putExtra(EXTRA_TITLE, merchant.text.toString().trim().ifBlank { "Expense" })
                putExtra(EXTRA_AMOUNT, value)
                putExtra(EXTRA_CATEGORY, this@CaptureActivity.categories[category.selectedItemPosition])
                putExtra(EXTRA_DATE, selectedDate ?: draft.transactionDate ?: System.currentTimeMillis())
                putExtra(EXTRA_RECEIPT_NUMBER, receipt.text.toString().trim())
                putExtra(EXTRA_SUBTOTAL, subtotal.text.toString().toDoubleOrNull() ?: 0.0)
                putExtra(EXTRA_TAX, tax.text.toString().toDoubleOrNull() ?: 0.0)
                putExtra(EXTRA_PAYMENT, payment.text.toString().trim())
                putExtra(EXTRA_CURRENCY, currency.text.toString().trim().ifBlank { "INR" }.uppercase(Locale.ROOT))
                putExtra(EXTRA_DESCRIPTION, description.text.toString().trim())
                putExtra(EXTRA_FINGERPRINT, draft.fingerprint)
            }
            setResult(RESULT_OK, result)
            capturedFile?.delete()
            finish()
        }, marginParams(18))
        content.addView(button("Cancel") { setResult(RESULT_CANCELED); finish() }, marginParams(8))
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun parseDate(value: String): Long? {
        val formats = arrayOf("dd/MM/yyyy", "d/M/yyyy", "yyyy-MM-dd")
        return formats.firstNotNullOfOrNull { format ->
            runCatching { SimpleDateFormat(format, Locale.US).apply { isLenient = false }.parse(value)?.time }.getOrNull()
        }
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(24), dp(20), dp(28))
        setBackgroundColor(page)
    }

    private fun sectionTitle(title: String, supporting: String) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(20), 0, dp(9))
        addView(text(title, 12f, true, green), LinearLayout.LayoutParams(0, -2, 1f))
        addView(text(supporting, 11f, color = muted))
    }

    private fun actionCard(icon: String, title: String, subtitle: String, action: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(15), dp(16), dp(15), dp(16))
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.rgb(229, 236, 231))
        }
        val iconView = text(icon, 22f, true, green).apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(235, 244, 238))
                cornerRadius = dp(14).toFloat()
            }
        }
        addView(iconView, LinearLayout.LayoutParams(dp(48), dp(48)))
        val detail = LinearLayout(this@CaptureActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(text(title, 15f, true, ink))
            addView(text(subtitle, 12f, color = muted))
        }
        addView(detail, LinearLayout.LayoutParams(0, -2, 1f))
        addView(text("›", 24f, color = muted))
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
        layoutParams = marginParams(8)
    }

    private fun fieldLabel(value: String) = text(value, 11f, true, muted).apply { setPadding(0, dp(13), 0, dp(4)) }
    private fun edit(value: String, hintText: String, number: Boolean = false) = EditText(this).apply {
        hint = hintText
        setText(value)
        setSingleLine(true)
        if (number) inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
    }

    private fun text(value: String, size: Float, bold: Boolean = false, color: Int = ink) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(5), 0, dp(5))
    }

    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value
        gravity = Gravity.CENTER
        setOnClickListener { action() }
    }

    private fun marginParams(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()

    companion object {
        const val AUDIO_REQUEST = 201
        const val CAMERA_REQUEST = 202
        const val CAMERA_CAPTURE = 203
        const val IMAGE_PICKER = 204
        const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
        const val EXTRA_TITLE = "title"
        const val EXTRA_AMOUNT = "amount"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_DATE = "date"
        const val EXTRA_RECEIPT_NUMBER = "receipt_number"
        const val EXTRA_SUBTOTAL = "subtotal"
        const val EXTRA_TAX = "tax_amount"
        const val EXTRA_PAYMENT = "payment_method"
        const val EXTRA_CURRENCY = "currency"
        const val EXTRA_DESCRIPTION = "description"
        const val EXTRA_FINGERPRINT = "receipt_fingerprint"
        private const val STATE_CAPTURE_FILE = "state_capture_file"
        private const val STATE_CAPTURE_URI = "state_capture_uri"
        private const val STATE_IMAGE_FROM_CAMERA = "state_image_from_camera"
        val page = Color.rgb(246, 248, 246)
        val ink = Color.rgb(28, 43, 39)
        val muted = Color.rgb(111, 126, 120)
        val green = Color.rgb(19, 105, 78)
    }
}
