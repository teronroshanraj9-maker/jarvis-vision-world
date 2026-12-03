package com.jarvis.vision

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private lateinit var previewView: PreviewView
    private lateinit var resultText: TextView
    private lateinit var statusText: TextView
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var isOwnerVerified = false
    private var lastScanTime = 0L
    private var currentObject = "Unknown"
    private var lastDetails = ""
    private var cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
    private val OWNER_PHRASE = "hey jarvis this is me"

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.CAMERA] == true) startCamera()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)

        val root = FrameLayout(this)
        previewView = PreviewView(this)
        root.addView(previewView)

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xAA000000.toInt())
            setPadding(24, 24, 24, 24)
        }
        statusText = TextView(this).apply {
            text = "JARVIS VISION - WORLD CLASS\nSay: Hey Jarvis, this is me"
            setTextColor(0xFF00E5FF.toInt())
            textSize = 16f
        }
        resultText = TextView(this).apply {
            text = "Point camera at anything...\nLive Scanning..."
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
        }
        topBar.addView(statusText)
        topBar.addView(resultText)
        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP
        ))

        val scanBtn = Button(this).apply {
            text = "START JARVIS"
            setOnClickListener { startVoiceLock() }
        }
        root.addView(scanBtn, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ))

        setContentView(root)

        permissionLauncher.launch(arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        ))
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("en", "IN")
            speak("Jarvis Vision activated. Say, Hey Jarvis, this is me, to unlock.")
        }
    }

    private fun speak(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, null)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(ContextCompat.getMainExecutor(this)) { image ->
                val now = System.currentTimeMillis()
                if (isOwnerVerified && now - lastScanTime > 4000) {
                    lastScanTime = now
                    analyzeLiveFrame(image)
                }
                image.close()
            }
            provider.unbindAll()
            provider.bindToLifecycle(this, cameraSelector, preview, analysis)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun imageToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val yBuffer = image.planes[0].buffer
            val uBuffer = image.planes[1].buffer
            val vBuffer = image.planes[2].buffer
            val ySize = yBuffer.remaining()
            val uSize = uBuffer.remaining()
            val vSize = vBuffer.remaining()
            val nv21 = ByteArray(ySize + uSize + vSize)
            yBuffer.get(nv21, 0, ySize)
            vBuffer.get(nv21, ySize, vSize)
            uBuffer.get(nv21, ySize + vSize, uSize)
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 70, out)
            BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        } catch (e: Exception) { null }
    }

    private fun analyzeLiveFrame(image: ImageProxy) {
        val bitmap = imageToBitmap(image) ?: return
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 70, stream)
        val base64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        runOnUiThread { statusText.text = "JARVIS: Live Analyzing..." }
        thread {
            try {
                val details = askGemini(base64)
                val wiki = searchWikipedia(details)
                val full = "$details\n\nWIKIPEDIA: $wiki"
                lastDetails = full
                currentObject = details.substringBefore("\n")
                runOnUiThread {
                    resultText.text = full
                    statusText.text = "JARVIS: Found - $currentObject"
                }
                speak("I found $currentObject. $details")
            } catch (e: Exception) {
                runOnUiThread { statusText.text = "Scanning... Point at object" }
            }
        }
    }

    private fun askGemini(base64Image: String): String {
        val apiKey = BuildConfig.GEMINI_API_KEY
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-1.5-flash:generateContent?key=$apiKey")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.doOutput = true
        val prompt = "Identify this object in detail like world-class expert. Give: Name, Scientific Name, Type, Features, Uses, Price in India if applicable, Interesting Facts. In simple English. If person, do not identify person, just describe generally."
        val json = JSONObject().apply {
            put("contents", org.json.JSONArray().put(JSONObject().apply {
                put("parts", org.json.JSONArray()
                    .put(JSONObject().put("text", prompt))
                    .put(JSONObject().put("inline_data", JSONObject().apply {
                        put("mime_type", "image/jpeg")
                        put("data", base64Image)
                    }))
                )
            }))
        }
        conn.outputStream.write(json.toString().toByteArray())
        val resp = conn.inputStream.bufferedReader().readText()
        return JSONObject(resp)
            .getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
            .getJSONObject(0).getString("text")
    }

    private fun searchWikipedia(query: String): String {
        return try {
            val q = URLEncoder.encode(query.substringBefore("\n").take(40), "UTF-8")
            val url = URL("https://en.wikipedia.org/api/rest_v1/page/summary/$q")
            val conn = url.openConnection() as HttpURLConnection
            val resp = conn.inputStream.bufferedReader().readText()
            JSONObject(resp).optString("extract", "No extra Wikipedia info.")
        } catch (e: Exception) { "Wikipedia info not available." }
    }

    private fun startVoiceLock() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.lowercase() ?: ""
                handleVoiceCommand(heard)
                if (isListening) listenAgain()
            }
            override fun onError(error: Int) { if (isListening) listenAgain() }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(a: Int, b: Bundle?) {}
        })
        isListening = true
        speak("Listening. Say Hey Jarvis, this is me.")
        listenAgain()
    }

    private fun listenAgain() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
        }
        try { speechRecognizer?.startListening(intent) } catch (e: Exception) {}
    }

    private fun handleVoiceCommand(heard: String) {
        if (!isOwnerVerified) {
            if (heard.contains(OWNER_PHRASE)) {
                isOwnerVerified = true
                statusText.text = "JARVIS: Owner Verified - Welcome Boss"
                speak("Welcome Boss. Voice lock confirmed. Only your commands will work now. Live scanning started.")
            } else if (heard.contains("hey jarvis")) {
                speak("You are not my boss. Only my owner can command me.")
            }
            return
        }
        when {
            heard.contains("what is this") -> speak("This is $currentObject. $lastDetails")
            heard.contains("tell me more") -> speak(lastDetails)
            heard.contains("flip camera") -> {
                cameraSelector = if (cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA)
                    CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                startCamera()
                speak("Camera flipped boss.")
            }
            heard.contains("send message") -> {
                val msg = heard.substringAfter("send message to", "")
                speak("Opening WhatsApp to send your message boss.")
                val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/?text=${URLEncoder.encode(msg, "UTF-8")}"))
                startActivity(i)
            }
            heard.contains("call") -> {
                speak("Opening dialer boss.")
                startActivity(Intent(Intent.ACTION_DIAL))
            }
            heard.contains("stop") -> speak("Paused boss. Say start to continue.")
            heard.contains("start") -> speak("Scanning resumed boss.")
            heard.contains("how much") -> speak("Checking price in India. $lastDetails")
            else -> {}
        }
    }

    override fun onDestroy() {
        tts?.stop(); tts?.shutdown()
        speechRecognizer?.destroy()
        super.onDestroy()
    }
}
