package com.moseur.nexusai

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

object VoiceHub {
    val isServiceRunning = MutableStateFlow(false)
    val isListening = MutableStateFlow(false)
    val isSpeaking = MutableStateFlow(false)
    val lastHeard = MutableStateFlow("Speak anytime when Hands-Free is ON...")
    val lastReply = MutableStateFlow("Turn ON Hands-Free Background Mode to control your phone without tapping.")
    val selectedLang = MutableStateFlow(VoiceLang.BENGALI)
    val wakeWordOnly = MutableStateFlow(false)
    val autoReadWhatsApp = MutableStateFlow(true)
    val lastWhatsAppSender = MutableStateFlow("")
    val lastWhatsAppText = MutableStateFlow("")

    @Volatile
    var activeSpeaker: ((String) -> Unit)? = null
}

class WhatsAppNotificationService : NotificationListenerService() {

    companion object {
        @Volatile
        private var latestReplyAction: Notification.Action? = null
        @Volatile
        private var latestTimestamp: Long = 0L

        fun replyToLatest(context: Context, messageText: String): Boolean {
            val action = latestReplyAction ?: return false
            val remoteInputs = action.remoteInputs ?: return false
            if (remoteInputs.isEmpty()) return false
            return try {
                val fillInIntent = Intent()
                val bundle = Bundle()
                for (ri in remoteInputs) {
                    bundle.putCharSequence(ri.resultKey, messageText)
                }
                RemoteInput.addResultsToIntent(remoteInputs, fillInIntent, bundle)
                action.actionIntent.send(context, 0, fillInIntent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val posted = sbn ?: return
        val pkg = posted.packageName ?: return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return

        val notification = posted.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()

        if (sender.isBlank() || body.isBlank()) return
        if (body.equals("Checking for new messages", ignoreCase = true)) return

        val replyAction = notification.actions?.firstOrNull { act ->
            act.remoteInputs?.isNotEmpty() == true
        }
        if (replyAction != null) {
            latestReplyAction = replyAction
        }

        val now = System.currentTimeMillis()
        val sameMsg = sender == VoiceHub.lastWhatsAppSender.value && body == VoiceHub.lastWhatsAppText.value
        if (sameMsg && now - latestTimestamp < 4000L) return
        latestTimestamp = now

        VoiceHub.lastWhatsAppSender.value = sender
        VoiceHub.lastWhatsAppText.value = body

        if (VoiceHub.autoReadWhatsApp.value) {
            val lang = VoiceHub.selectedLang.value
            val spoken = when (lang) {
                VoiceLang.BENGALI -> "$sender থেকে WhatsApp মেসেজ এসেছে: $body"
                VoiceLang.HINDI -> "$sender से WhatsApp मैसेज आया है: $body"
                VoiceLang.ENGLISH -> "New WhatsApp message from $sender: $body"
            }
            VoiceHub.lastReply.value = spoken
            VoiceHub.activeSpeaker?.invoke(spoken)
        }
    }
}

class NexusAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NexusAccessibilityService? = null

        @Volatile
        var pendingAutoSendWhatsApp: Boolean = false
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        if (!pendingAutoSendWhatsApp) return
        val pkg = ev.packageName?.toString().orEmpty()
        if (pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b") {
            handler.postDelayed({
                if (pendingAutoSendWhatsApp) {
                    val sent = tryClickWhatsAppSendButton()
                    if (sent) {
                        pendingAutoSendWhatsApp = false
                    }
                }
            }, 900L)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun lockScreen(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }

    fun takeScreenshotNow(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else {
            false
        }

    fun scrollScreen(down: Boolean): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val startY = if (down) dm.heightPixels * 0.72f else dm.heightPixels * 0.28f
        val endY = if (down) dm.heightPixels * 0.28f else dm.heightPixels * 0.72f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 320L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun clickByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(query)
        for (node in matches) {
            var current: AccessibilityNodeInfo? = node
            repeat(5) {
                if (current != null && current!!.isClickable) {
                    return current!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current?.parent
            }
        }
        return false
    }

    fun readScreenSummary(lang: VoiceLang): String {
        val root = rootInActiveWindow ?: return when (lang) {
            VoiceLang.BENGALI -> "স্ক্রিন পড়া যায়নি।"
            VoiceLang.HINDI -> "स्क्रीन नहीं पढ़ी जा सकी।"
            VoiceLang.ENGLISH -> "Could not read the current screen."
        }
        val snippets = ArrayList<String>()
        collectText(root, snippets, 10)
        if (snippets.isEmpty()) {
            return when (lang) {
                VoiceLang.BENGALI -> "এই স্ক্রিনে কোনো লেখা পাওয়া যায়নি।"
                VoiceLang.HINDI -> "इस स्क्रीन पर कोई टेक्स्ट नहीं मिला।"
                VoiceLang.ENGLISH -> "No readable text found on this screen."
            }
        }
        val joined = snippets.joinToString(". ")
        return when (lang) {
            VoiceLang.BENGALI -> "স্ক্রিনে দেখা যাচ্ছে: $joined"
            VoiceLang.HINDI -> "स्क्रीन पर दिख रहा है: $joined"
            VoiceLang.ENGLISH -> "On screen: $joined"
        }
    }

    private fun collectText(node: AccessibilityNodeInfo?, out: MutableList<String>, limit: Int) {
        if (node == null || out.size >= limit) return
        val txt = node.text?.toString()?.trim().orEmpty()
        if (txt.length in 2..80 && !out.contains(txt)) {
            out.add(txt)
        }
        for (i in 0 until node.childCount) {
            if (out.size >= limit) return
            collectText(node.getChild(i), out, limit)
        }
    }

    private fun tryClickWhatsAppSendButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val byId = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/send")
        for (n in byId) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        val byDesc = findClickableByContentDesc(root, listOf("send", "পাঠান"))
        return byDesc?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun findClickableByContentDesc(node: AccessibilityNodeInfo?, keywords: List<String>): AccessibilityNodeInfo? {
        if (node == null) return null
        val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (node.isClickable && keywords.any { desc.contains(it) }) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findClickableByContentDesc(node.getChild(i), keywords)
            if (found != null) return found
        }
        return null
    }
}

class VoiceForegroundService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "com.moseur.nexusai.START"
        const val ACTION_STOP = "com.moseur.nexusai.STOP"
        private const val CHANNEL_ID = "moseur_voice_channel"
        private const val NOTIF_ID = 1001
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var engine: VoiceCommandEngine
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var keepRunning = false
    private var awakeUntilMs = 0L

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    override fun onCreate() {
        super.onCreate()
        engine = VoiceCommandEngine(this)
        createNotificationChannel()
        tts = TextToSpeech(this, this)
        VoiceHub.activeSpeaker = { msg -> speakAndResume(msg) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            VoiceHub.lastReply.value = "Microphone permission is required for Hands-Free mode."
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification("Listening hands-free...")
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
        } catch (_: Exception) {
            VoiceHub.lastReply.value = "Could not start background microphone service on this phone."
            stopSelf()
            return START_NOT_STICKY
        }

        keepRunning = true
        VoiceHub.isServiceRunning.value = true
        scheduleListen(300L)
        return START_STICKY
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                VoiceHub.isSpeaking.value = true
            }

            override fun onDone(utteranceId: String?) {
                VoiceHub.isSpeaking.value = false
                if (keepRunning) scheduleListen(450L)
            }

            override fun onError(utteranceId: String?) {
                VoiceHub.isSpeaking.value = false
                if (keepRunning) scheduleListen(600L)
            }
        })
    }

    private fun scheduleListen(delayMs: Long) {
        mainHandler.removeCallbacks(listenRunnable)
        if (!keepRunning || VoiceHub.isSpeaking.value) return
        mainHandler.postDelayed(listenRunnable, delayMs)
    }

    private val listenRunnable = Runnable {
        if (!keepRunning || VoiceHub.isSpeaking.value) return@Runnable
        startListeningCycle()
    }

    private fun startListeningCycle() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            VoiceHub.lastReply.value = "Speech recognition service unavailable on this device."
            stopEverything()
            return
        }
        try {
            recognizer?.destroy()
            val lang = VoiceHub.selectedLang.value
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        VoiceHub.isListening.value = true
                    }

                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit

                    override fun onEndOfSpeech() {
                        VoiceHub.isListening.value = false
                    }

                    override fun onError(error: Int) {
                        VoiceHub.isListening.value = false
                        if (!keepRunning) return
                        when (error) {
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                                VoiceHub.lastReply.value = "Microphone permission missing."
                                stopEverything()
                            }
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> scheduleListen(1500L)
                            SpeechRecognizer.ERROR_AUDIO -> scheduleListen(1200L)
                            else -> scheduleListen(550L)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        VoiceHub.isListening.value = false
                        val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty().trim()
                        if (heard.isNotBlank()) {
                            handleSpokenText(heard)
                        } else if (keepRunning) {
                            scheduleListen(450L)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.localeTag)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            recognizer?.startListening(intent)
        } catch (_: Exception) {
            VoiceHub.isListening.value = false
            scheduleListen(1200L)
        }
    }

    private fun handleSpokenText(heard: String) {
        val lang = VoiceHub.selectedLang.value
        val now = System.currentTimeMillis()
        var commandText = heard

        if (VoiceHub.wakeWordOnly.value && now > awakeUntilMs) {
            val wakeMatch = stripWakeWord(heard)
            if (wakeMatch == null) {
                scheduleListen(450L)
                return
            }
            if (wakeMatch.isBlank()) {
                awakeUntilMs = now + 12_000L
                val ack = when (lang) {
                    VoiceLang.BENGALI -> "হ্যাঁ বলুন, আমি শুনছি।"
                    VoiceLang.HINDI -> "जी बोलिए, मैं सुन रहा हूँ।"
                    VoiceLang.ENGLISH -> "Yes, I am listening."
                }
                VoiceHub.lastHeard.value = heard
                VoiceHub.lastReply.value = ack
                speakAndResume(ack)
                return
            }
            commandText = wakeMatch
        }

        VoiceHub.lastHeard.value = commandText
        val parsed = engine.parseCommand(commandText, lang)
        if (parsed.handledLocally) {
            val outcome = parsed.action?.invoke() ?: parsed.spokenReply
            VoiceHub.lastReply.value = outcome
            speakAndResume(outcome)
        } else {
            val prefs = getSharedPreferences("moseur_voice_prefs", MODE_PRIVATE)
            val backendUrl = prefs.getString("backend_url", "").orEmpty()
            if (backendUrl.startsWith("https://")) {
                serviceScope.launch {
                    val reply = askOnlineAi(backendUrl, commandText, lang)
                    withContext(Dispatchers.Main) {
                        VoiceHub.lastReply.value = reply
                        speakAndResume(reply)
                    }
                }
            } else {
                val hint = when (lang) {
                    VoiceLang.BENGALI -> "বুঝতে পারিনি। বলুন: টর্চ চালু করো, ব্যাটারি কত, হোমে যাও, ব্যাক করো, অথবা WhatsApp খোলো।"
                    VoiceLang.HINDI -> "समझ नहीं आया। बोलें: टॉर्च चालू करो, बैटरी कितनी है, होम जाओ, या WhatsApp खोलो।"
                    VoiceLang.ENGLISH -> "Command not matched. Try: torch on, battery, go home, back, read message, or open WhatsApp."
                }
                VoiceHub.lastReply.value = hint
                speakAndResume(hint)
            }
        }
    }

    private fun stripWakeWord(text: String): String? {
        val lower = text.lowercase(Locale.ROOT)
        val triggers = listOf(
            "hello moseur", "hey moseur", "hi moseur", "moseur", "moser", "moshur",
            "হ্যালো মোসার", "হেই মোসার", "হ্যালো মসার", "মোসার", "মসার", "মোসুর", "মসুর",
            "हेलो मोसर", "मोसर"
        )
        for (t in triggers) {
            val idx = lower.indexOf(t)
            if (idx >= 0) {
                return text.substring(idx + t.length).trim()
            }
        }
        return null
    }

    private suspend fun askOnlineAi(endpointUrl: String, message: String, lang: VoiceLang): String =
        withContext(Dispatchers.IO) {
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
                "Offline right now. Local voice commands still work."
            }
        }

    private fun speakAndResume(text: String) {
        if (text.isBlank()) {
            if (keepRunning) scheduleListen(450L)
            return
        }
        mainHandler.post {
            recognizer?.stopListening()
            recognizer?.cancel()
            if (!ttsReady) {
                if (keepRunning) scheduleListen(600L)
                return@post
            }
            val prefs = getSharedPreferences("moseur_voice_prefs", MODE_PRIVATE)
            val pitch = prefs.getFloat("pitch", 0.78f)
            val speed = prefs.getFloat("speed", 0.94f)
            tts?.language = Locale.forLanguageTag(VoiceHub.selectedLang.value.localeTag)
            tts?.setPitch(pitch)
            tts?.setSpeechRate(speed)
            VoiceHub.isSpeaking.value = true
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "moseur_${System.currentTimeMillis()}")
        }
    }

    private fun stopEverything() {
        keepRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        VoiceHub.isListening.value = false
        VoiceHub.isSpeaking.value = false
        VoiceHub.isServiceRunning.value = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MOSEUR Hands-Free Voice",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows when MOSEUR AI is actively listening hands-free in the background."
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, VoiceForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MOSEUR AI Hands-Free Active")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            .build()
    }

    override fun onDestroy() {
        if (VoiceHub.activeSpeaker != null) {
            VoiceHub.activeSpeaker = null
        }
        keepRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        recognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        VoiceHub.isListening.value = false
        VoiceHub.isSpeaking.value = false
        VoiceHub.isServiceRunning.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
