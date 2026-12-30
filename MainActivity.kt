package com.moseur.nexusai

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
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
    private val resumeTick = mutableIntStateOf(0)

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

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
    }

    private fun speakLocal(text: String, lang: VoiceLang, pitch: Float, speed: Float) {
        if (!ttsReady || text.isBlank()) return
        tts?.language = Locale.forLanguageTag(lang.localeTag)
        tts?.setPitch(pitch)
        tts?.setSpeechRate(speed)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "moseur_ui_${System.currentTimeMillis()}")
    }

    private fun stopSpeaking() {
        tts?.stop()
    }

    private fun startHandsFreeService() {
        val intent = Intent(this, VoiceForegroundService::class.java).apply {
            action = VoiceForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopHandsFreeService() {
        val intent = Intent(this, VoiceForegroundService::class.java).apply {
            action = VoiceForegroundService.ACTION_STOP
        }
        startService(intent)
    }

    private fun listenOnce(
        lang: VoiceLang,
        onListening: (Boolean) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            onError("Speech recognition unavailable on this device.")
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
                    onError("শুনতে পাইনি (code $error)। আবার চেষ্টা করুন।")
                }

                override fun onResults(results: Bundle?) {
                    onListening(false)
                    val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (heard.isNotBlank()) onResult(heard) else onError("কোনো কথা শোনা যায়নি।")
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

    private fun isAccessibilityEnabled(): Boolean {
        if (NexusAccessibilityService.instance != null) return true
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty()
        return enabled.contains("$packageName/") || enabled.contains("NexusAccessibilityService")
    }

    private fun isNotificationListenerEnabled(): Boolean {
        return NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    }

    private fun isBatteryUnrestricted(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private suspend fun askOnlineAi(endpointUrl: String, message: String, lang: VoiceLang): String =
        withContext(Dispatchers.IO) {
            if (!endpointUrl.startsWith("https://")) {
                return@withContext when (lang) {
                    VoiceLang.BENGALI -> "বুঝতে পারিনি। বলুন: টর্চ চালু করো, ব্যাটারি কত, হোমে যাও, ব্যাক করো, অথবা WhatsApp খোলো।"
                    VoiceLang.HINDI -> "समझ नहीं आया। बोलें: टॉर्च चालू करो, बैटरी कितनी है, होम जाओ, या WhatsApp खोलो।"
                    VoiceLang.ENGLISH -> "Command not matched. Try: torch on, battery, go home, back, read message, or open WhatsApp."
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
                    JSONObject(resp.body?.string().orEmpty()).optString("reply", "Empty AI response.")
                }
            } catch (_: Exception) {
                "Offline right now. Local phone commands still work."
            }
        }

    @Composable
    private fun MoseurVoiceScreen() {
        val context = LocalContext.current
        val prefs = remember { context.getSharedPreferences("moseur_voice_prefs", MODE_PRIVATE) }
        val scope = rememberCoroutineScope()

        val tick = resumeTick.intValue
        val hasMic = remember(tick) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }
        val hasNotif = remember(tick) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else true
        }
        val hasContacts = remember(tick) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        }
        val hasCall = remember(tick) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        }
        val hasAccessibility = remember(tick) { isAccessibilityEnabled() }
        val hasNotifAccess = remember(tick) { isNotificationListenerEnabled() }
        val batteryOk = remember(tick) { isBatteryUnrestricted() }

        val serviceRunning by VoiceHub.isServiceRunning.collectAsState()
        val hubListening by VoiceHub.isListening.collectAsState()
        val userSaid by VoiceHub.lastHeard.collectAsState()
        val aiReply by VoiceHub.lastReply.collectAsState()
        val selectedLang by VoiceHub.selectedLang.collectAsState()
        val wakeWordOnly by VoiceHub.wakeWordOnly.collectAsState()
        val autoReadWa by VoiceHub.autoReadWhatsApp.collectAsState()
        val waSender by VoiceHub.lastWhatsAppSender.collectAsState()
        val waText by VoiceHub.lastWhatsAppText.collectAsState()

        var localListening by remember { mutableStateOf(false) }
        var pitch by remember { mutableFloatStateOf(prefs.getFloat("pitch", 0.78f)) }
        var speed by remember { mutableFloatStateOf(prefs.getFloat("speed", 0.94f)) }
        var backendUrl by remember { mutableStateOf(prefs.getString("backend_url", "").orEmpty()) }
        var showSettings by remember { mutableStateOf(false) }

        val isListeningNow = hubListening || localListening

        val startSingleVoice: () -> Unit = {
            if (serviceRunning) stopHandsFreeService()
            listenOnce(
                lang = selectedLang,
                onListening = { localListening = it },
                onResult = { heard ->
                    VoiceHub.lastHeard.value = heard
                    val parsed = commandEngine.parseCommand(heard, selectedLang)
                    if (parsed.handledLocally) {
                        val outcome = parsed.action?.invoke() ?: parsed.spokenReply
                        VoiceHub.lastReply.value = outcome
                        speakLocal(outcome, selectedLang, pitch, speed)
                    } else {
                        scope.launch {
                            VoiceHub.lastReply.value = "Thinking..."
                            val reply = askOnlineAi(backendUrl, heard, selectedLang)
                            VoiceHub.lastReply.value = reply
                            speakLocal(reply, selectedLang, pitch, speed)
                        }
                    }
                },
                onError = { err -> VoiceHub.lastReply.value = err }
            )
        }

        val multiPermLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { resumeTick.intValue++ }

        val micForHandsFreeLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            resumeTick.intValue++
            if (granted) startHandsFreeService()
            else VoiceHub.lastReply.value = "মাইক্রোফোন পারমিশন ছাড়া Hands-Free চলবে না।"
        }

        val micForSingleLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            resumeTick.intValue++
            if (granted) startSingleVoice()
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
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("MOSEUR AI", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text(
                        when {
                            serviceRunning && isListeningNow -> "Hands-Free Listening..."
                            serviceRunning -> "Hands-Free Active (Background)"
                            isListeningNow -> "Listening..."
                            else -> "Tap Hands-Free ON or Mic"
                        },
                        fontSize = 12.sp,
                        color = if (serviceRunning) Color(0xFF22D3EE) else Color(0xFF94A3B8)
                    )
                }
                IconButton(onClick = { showSettings = true }) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = Color(0xFFCBD5E1))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceLang.entries.forEach { lang ->
                    FilterChip(
                        selected = lang == selectedLang,
                        onClick = { VoiceHub.selectedLang.value = lang },
                        label = { Text(lang.label) }
                    )
                }
            }

            VoiceOrb(isListening = isListeningNow, isActive = serviceRunning)

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0C1226))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("You: $userSaid", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    Text(aiReply, color = Color(0xFFF8FAFC), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Try: টর্চ চালু করো · ব্যাটারি কত · হোমে যাও · ব্যাক করো · নিচে স্ক্রল · স্ক্রিনশট · WhatsApp খোলো · মেসেজ পড়ো",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(70.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(Color(0xFF06B6D4), Color(0xFF7C3AED))))
                        .clickable {
                            stopSpeaking()
                            if (hasMic) startSingleVoice()
                            else micForSingleLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Speak",
                        tint = Color.White,
                        modifier = Modifier.size(32.dp)
                    )
                }

                Button(
                    onClick = {
                        stopSpeaking()
                        stopHandsFreeService()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF1E2949),
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop", tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Stop Voice", color = Color.White)
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0C1226))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ToggleRow(
                        title = "Hands-Free Background Mode",
                        subtitle = "ট্যাপ ছাড়াই ব্যাকগ্রাউন্ডে শুনবে (নোটিফিকেশন দেখাবে)",
                        checked = serviceRunning,
                        onCheckedChange = { enable ->
                            if (enable) {
                                if (hasMic) startHandsFreeService()
                                else micForHandsFreeLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                stopHandsFreeService()
                            }
                        }
                    )
                    ToggleRow(
                        title = "Auto-Read WhatsApp Messages",
                        subtitle = "নতুন মেসেজ এলে নিজেই পড়ে শোনাবে",
                        checked = autoReadWa,
                        onCheckedChange = { VoiceHub.autoReadWhatsApp.value = it }
                    )
                    ToggleRow(
                        title = "Wake Word Only (\"হ্যালো মোসার\")",
                        subtitle = "ON করলে শুধু মোসার বললেই কাজ করবে",
                        checked = wakeWordOnly,
                        onCheckedChange = { VoiceHub.wakeWordOnly.value = it }
                    )
                }
            }

            if (waText.isNotBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0E1B2B))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("WhatsApp: $waSender", color = Color(0xFF22D3EE), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(waText, color = Color(0xFFE2E8F0), fontSize = 13.sp, maxLines = 2)
                        }
                        TextButton(onClick = { speakLocal("$waSender লিখেছে: $waText", selectedLang, pitch, speed) }) {
                            Text("Read")
                        }
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0C1226))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Permissions (ফুল কন্ট্রোলের জন্য ON করুন)", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

                    if (!hasMic || !hasNotif || !hasContacts || !hasCall) {
                        Button(
                            onClick = {
                                val reqs = buildList {
                                    add(Manifest.permission.RECORD_AUDIO)
                                    add(Manifest.permission.READ_CONTACTS)
                                    add(Manifest.permission.CALL_PHONE)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }.toTypedArray()
                                multiPermLauncher.launch(reqs)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF06B6D4),
                                contentColor = Color(0xFF050814)
                            )
                        ) {
                            Text("Allow Mic, Contacts, Call & Notification", fontWeight = FontWeight.SemiBold)
                        }
                    }

                    PermissionRow("Microphone", hasMic) {
                        micForSingleLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    PermissionRow("Contacts & Call", hasContacts && hasCall) {
                        multiPermLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE))
                    }
                    PermissionRow("Accessibility (হোম, ব্যাক, স্ক্রল, সেন্ড)", hasAccessibility) {
                        try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (_: Exception) { }
                    }
                    PermissionRow("Notification Access (WhatsApp পড়া ও রিপ্লাই)", hasNotifAccess) {
                        try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) { }
                    }
                    PermissionRow("Battery Unrestricted (ব্যাকগ্রাউন্ডে চলতে)", batteryOk) {
                        try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { }
                    }

                    Text(
                        "Android 13–15-এ Accessibility/Notification বন্ধ দেখালে: Phone Settings → Apps → MOSEUR AI → ⋮ → Allow restricted settings দিন।",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    @Composable
    private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, color = Color(0xFF94A3B8), fontSize = 11.sp)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }

    @Composable
    private fun PermissionRow(label: String, granted: Boolean, onTap: () -> Unit) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (granted) Color(0xFF22C55E) else Color(0xFFF59E0B),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(label, color = Color(0xFFE2E8F0), fontSize = 12.sp)
            }
            if (!granted) {
                OutlinedButton(onClick = onTap) {
                    Text("Enable", fontSize = 11.sp, color = Color(0xFF22D3EE))
                }
            } else {
                Text("ON", color = Color(0xFF22C55E), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    @Composable
    private fun VoiceOrb(isListening: Boolean, isActive: Boolean) {
        val transition = rememberInfiniteTransition(label = "orb")
        val rot by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(if (isListening) 3000 else if (isActive) 6500 else 12000, easing = LinearEasing)),
            label = "rot"
        )
        val pulse by transition.animateFloat(
            initialValue = 0.92f,
            targetValue = if (isListening) 1.12f else 0.98f,
            animationSpec = infiniteRepeatable(tween(if (isListening) 550 else 2000), RepeatMode.Reverse),
            label = "pulse"
        )

        Canvas(modifier = Modifier.size(136.dp)) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension * 0.34f * pulse

            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0xFF06B6D4).copy(alpha = if (isActive) 0.45f else 0.30f), Color.Transparent),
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
