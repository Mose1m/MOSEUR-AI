package com.moseur.nexusai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private lateinit var commandEngine: VoiceCommandEngine
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        commandEngine = VoiceCommandEngine(this)
        tts = TextToSpeech(this, this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF06B6D4),
                    secondary = Color(0xFF7C3AED),
                    background = Color(0xFF050814),
                    surface = Color(0xFF0C1226),
                    onBackground = Color(0xFFF1F5F9),
                    onSurface = Color(0xFFF1F5F9)
                )
            ) {
                MoseurVoiceScreen()
            }
        }
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
    }

    private fun speak(text: String, lang: VoiceLang, pitch: Float, speed: Float) {
        if (!ttsReady || text.isBlank()) return
        tts?.language = Locale.forLanguageTag(lang.localeTag)
        tts?.setPitch(pitch)
        tts?.setSpeechRate(speed)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "moseur_${System.currentTimeMillis()}")
    }

    private fun stopSpeaking() {
        tts?.stop()
    }

    private fun listenOnce(
        lang: VoiceLang,
        onListening: (Boolean) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            onError("Speech recognition service unavailable on this device.")
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = onListening(true)
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = onListening(false)
                override fun onError(error: Int) {
                    onListening(false)
                    onError("Could not hear clearly (code $error). Tap the mic and try again.")
                }
                override fun onResults(results: Bundle?) {
                    onListening(false)
                    val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (heard.isNotBlank()) onResult(heard) else onError("No speech detected.")
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.localeTag)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        recognizer?.startListening(intent)
    }

    private suspend fun askOnlineAi(endpointUrl: String, message: String, lang: VoiceLang): String =
        withContext(Dispatchers.IO) {
            if (!endpointUrl.startsWith("https://")) {
                return@withContext when (lang) {
                    VoiceLang.BENGALI -> "কমান্ডটি লোকাল কন্ট্রোলে নেই। AI উত্তর পেতে Settings-এ HTTPS ব্যাকএন্ড URL দিন।"
                    VoiceLang.HINDI -> "यह कमांड लोकल कंट्रोल में नहीं है। AI उत्तर के लिए Settings में HTTPS बैकएंड URL सेट करें।"
                    VoiceLang.ENGLISH -> "Not a local phone command. Add your HTTPS AI backend URL in Settings for full AI replies."
                }
            }
            try {
                val json = JSONObject()
                    .put("message", message)
                    .put("language", lang.code)
                    .put("model", "gemini-helium")
                val body = json.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
                val req = Request.Builder().url(endpointUrl).post(body).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext "AI server error (HTTP ${resp.code})."
                    val replyJson = JSONObject(resp.body?.string().orEmpty())
                    replyJson.optString("reply", "Empty AI response.")
                }
            } catch (e: Exception) {
                "Offline right now. Local phone commands still work."
            }
        }

    @Composable
    private fun MoseurVoiceScreen() {
        val context = LocalContext.current
        val prefs = remember { context.getSharedPreferences("moseur_voice_prefs", MODE_PRIVATE) }
        val scope = rememberCoroutineScope()

        var selectedLang by remember { mutableStateOf(VoiceLang.BENGALI) }
        var isListening by remember { mutableStateOf(false) }
        var userSaid by remember { mutableStateOf("Tap the mic and speak...") }
        var aiReply by remember { mutableStateOf("Ready to control your phone by voice.") }
        var pitch by remember { mutableFloatStateOf(prefs.getFloat("pitch", 0.78f)) }
        var speed by remember { mutableFloatStateOf(prefs.getFloat("speed", 0.94f)) }
        var backendUrl by remember { mutableStateOf(prefs.getString("backend_url", "").orEmpty()) }
        var showSettings by remember { mutableStateOf(false) }
        var pendingCmd by remember { mutableStateOf<CommandResult?>(null) }

        val startVoiceFlow: () -> Unit = {
            listenOnce(
                lang = selectedLang,
                onListening = { isListening = it },
                onResult = { heard ->
                    userSaid = heard
                    val parsed = commandEngine.parseCommand(heard, selectedLang)
                    if (parsed.handledLocally) {
                        if (parsed.needsConfirmation) {
                            aiReply = parsed.spokenReply
                            speak(parsed.spokenReply, selectedLang, pitch, speed)
                            pendingCmd = parsed
                        } else {
                            val outcome = parsed.action?.invoke() ?: parsed.spokenReply
                            aiReply = outcome
                            speak(outcome, selectedLang, pitch, speed)
                        }
                    } else {
                        scope.launch {
                            aiReply = "Thinking..."
                            val reply = askOnlineAi(backendUrl, heard, selectedLang)
                            aiReply = reply
                            speak(reply, selectedLang, pitch, speed)
                        }
                    }
                },
                onError = { err ->
                    aiReply = err
                }
            )
        }

        val micPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                startVoiceFlow()
            } else {
                aiReply = "Microphone permission is required for voice control."
            }
        }

        if (pendingCmd != null) {
            val cmd = pendingCmd!!
            AlertDialog(
                onDismissRequest = { pendingCmd = null },
                title = { Text("Confirm Action") },
                text = { Text(cmd.spokenReply) },
                confirmButton = {
                    TextButton(onClick = {
                        val outcome = cmd.action?.invoke() ?: "Done."
                        aiReply = outcome
                        speak(outcome, selectedLang, pitch, speed)
                        pendingCmd = null
                    }) { Text(cmd.confirmationLabel) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingCmd = null }) { Text("Cancel") }
                }
            )
        }

        if (showSettings) {
            AlertDialog(
                onDismissRequest = { showSettings = false },
                title = { Text("Voice & AI Settings") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Deep Male Pitch: ${String.format(Locale.US, "%.2f", pitch)}", fontSize = 13.sp)
                        Slider(value = pitch, onValueChange = { pitch = it }, valueRange = 0.55f..1.3f)
                        Text("Speech Speed: ${String.format(Locale.US, "%.2f", speed)}", fontSize = 13.sp)
                        Slider(value = speed, onValueChange = { speed = it }, valueRange = 0.65f..1.4f)
                        OutlinedTextField(
                            value = backendUrl,
                            onValueChange = { backendUrl = it.trim() },
                            label = { Text("HTTPS AI URL (optional)") },
                            singleLine = true
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        prefs.edit()
                            .putFloat("pitch", pitch)
                            .putFloat("speed", speed)
                            .putString("backend_url", backendUrl)
                            .apply()
                        showSettings = false
                    }) { Text("Save") }
                }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF050814))
                .padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("MOSEUR AI", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text(
                        if (isListening) "Listening..." else "Voice Phone Control",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                }
                IconButton(onClick = { showSettings = true }) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = Color(0xFF94A3B8))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceLang.entries.forEach { lang ->
                    FilterChip(
                        selected = lang == selectedLang,
                        onClick = { selectedLang = lang },
                        label = { Text(lang.label) }
                    )
                }
            }

            VoiceOrb(isListening = isListening)

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0C1226))
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("You: $userSaid", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    Text(aiReply, color = Color(0xFFF1F5F9), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Try: \"টর্চ চালু করো\" · \"ব্যাটারি কত\" · \"WhatsApp খোলো\" · \"Alarm 7 AM\" · \"Volume up\"",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(78.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF06B6D4), Color(0xFF7C3AED))
                            )
                        )
                        .clickable {
                            stopSpeaking()
                            val hasMic = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasMic) {
                                startVoiceFlow()
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Speak",
                        tint = Color.White,
                        modifier = Modifier.size(34.dp)
                    )
                }

                Button(
                    onClick = { stopSpeaking() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E2949))
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Stop Voice")
                }
            }

            Text(
                "No hidden recording · Speaks only when active",
                color = Color(0xFF475569),
                fontSize = 11.sp,
                textAlign = TextAlign.Center
            )
        }
    }

    @Composable
    private fun VoiceOrb(isListening: Boolean) {
        val transition = rememberInfiniteTransition(label = "orb")
        val rot by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(if (isListening) 3500 else 12000, easing = LinearEasing)),
            label = "rot"
        )
        val pulse by transition.animateFloat(
            initialValue = 0.9f,
            targetValue = if (isListening) 1.12f else 0.98f,
            animationSpec = infiniteRepeatable(tween(if (isListening) 600 else 2000), RepeatMode.Reverse),
            label = "pulse"
        )

        Canvas(modifier = Modifier.size(190.dp)) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension * 0.34f * pulse

            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0xFF06B6D4).copy(alpha = 0.35f), Color.Transparent),
                    center = c,
                    radius = r * 1.9f
                ),
                radius = r * 1.9f,
                center = c
            )

            rotate(rot, pivot = c) {
                drawArc(
                    color = Color(0xFF06B6D4),
                    startAngle = 0f,
                    sweepAngle = 210f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 1.25f, c.y - r * 1.25f),
                    size = Size(r * 2.5f, r * 2.5f),
                    style = Stroke(width = 4f, cap = StrokeCap.Round)
                )
            }

            rotate(-rot * 1.4f, pivot = c) {
                drawArc(
                    color = Color(0xFF7C3AED),
                    startAngle = 45f,
                    sweepAngle = 170f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 1.05f, c.y - r * 1.05f),
                    size = Size(r * 2.1f, r * 2.1f),
                    style = Stroke(width = 3.5f, cap = StrokeCap.Round)
                )
            }

            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0xFFE0F2FE), Color(0xFF06B6D4), Color(0xFF7C3AED), Color(0xFF070B1E)),
                    center = Offset(c.x - r * 0.25f, c.y - r * 0.25f),
                    radius = r * 1.15f
                ),
                radius = r * 0.72f,
                center = c
            )
        }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
