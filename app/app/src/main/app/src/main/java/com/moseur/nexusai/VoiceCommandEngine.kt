package com.moseur.nexusai

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class VoiceLang(val code: String, val label: String, val localeTag: String) {
    BENGALI("bn", "বাংলা", "bn-BD"),
    ENGLISH("en", "EN", "en-US"),
    HINDI("hi", "हिन्दी", "hi-IN")
}

data class CommandResult(
    val handledLocally: Boolean,
    val spokenReply: String,
    val needsConfirmation: Boolean = false,
    val confirmationLabel: String = "Confirm",
    val action: (() -> String)? = null
)

class VoiceCommandEngine(private val context: Context) {

    private var torchOn = false

    fun parseCommand(rawText: String, lang: VoiceLang): CommandResult {
        val text = rawText.lowercase(Locale.ROOT).trim()

        // Flashlight ON / OFF
        if (hasAny(text, "flashlight on", "torch on", "light on", "টর্চ চালু", "টর্চ অন", "লাইট অন", "torch chalu", "light jalo", "torch jala", "फ्लैशलाइट चालू", "टॉर्च चालू")) {
            return CommandResult(
                handledLocally = true,
                spokenReply = pick(lang, "টর্চ চালু করছি।", "Turning on the flashlight.", "फ्लैशलाइट चालू कर रहा हूँ।"),
                action = { setTorch(true, lang) }
            )
        }
        if (hasAny(text, "flashlight off", "torch off", "light off", "টর্চ বন্ধ", "টর্চ অফ", "লাইট অফ", "torch bondho", "light bondho", "फ्लैशलाइट बंद", "टॉर्च बंद")) {
            return CommandResult(
                handledLocally = true,
                spokenReply = pick(lang, "টর্চ বন্ধ করছি।", "Turning off the flashlight.", "फ्लैशलाइट बंद कर रहा हूँ।"),
                action = { setTorch(false, lang) }
            )
        }

        // Battery
        if (hasAny(text, "battery", "charge", "ব্যাটারি", "চার্জ", "बैटरी")) {
            return CommandResult(handledLocally = true, spokenReply = getBatteryReply(lang))
        }

        // Time
        if (hasAny(text, "time", "কয়টা বাজে", "সময়", "samay", "somoy", "koyta baje", "समय", "कितने बजे")) {
            val now = SimpleDateFormat("hh:mm a", Locale.US).format(Date())
            return CommandResult(
                handledLocally = true,
                spokenReply = pick(lang, "এখন সময় $now।", "The current time is $now.", "अभी समय $now है।")
            )
        }

        // Volume
        if (hasAny(text, "volume up", "louder", "ভলিউম বাড়াও", "সাউন্ড বাড়াও", "volume barhao", "sound barhao", "आवाज़ बढ़ाओ")) {
            return CommandResult(handledLocally = true, spokenReply = adjustVolume(AudioManager.ADJUST_RAISE, lang))
        }
        if (hasAny(text, "volume down", "quieter", "ভলিউম কমাও", "সাউন্ড কমাও", "volume komao", "sound komao", "आवाज़ कम करो")) {
            return CommandResult(handledLocally = true, spokenReply = adjustVolume(AudioManager.ADJUST_LOWER, lang))
        }
        if (hasAny(text, "mute", "silent", "মিউট", "সাইলেন্ট", "म्यूट")) {
            return CommandResult(handledLocally = true, spokenReply = adjustVolume(AudioManager.ADJUST_MUTE, lang))
        }

        // Alarm / Timer
        if (hasAny(text, "alarm", "অ্যালার্ম", "अलार्म")) {
            val (hour, minute) = extractTime(text)
            return CommandResult(
                handledLocally = true,
                spokenReply = pick(
                    lang,
                    "$hour:$minute-এ অ্যালার্ম সেট করার জন্য ক্লক অ্যাপ খুলছি।",
                    "Opening Clock app to set an alarm for $hour:$minute.",
                    "$hour:$minute के लिए अलार्म सेट करने के लिए क्लॉक ऐप खोल रहा हूँ।"
                ),
                action = { openAlarm(hour, minute, lang) }
            )
        }
        if (hasAny(text, "timer", "টাইমার", "टाइमर")) {
            val mins = Regex("(\\d+)").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 5
            return CommandResult(
                handledLocally = true,
                spokenReply = pick(lang, "$mins মিনিটের টাইমার চালু করছি।", "Starting a $mins minute timer.", "$mins मिनट का टाइमर शुरू कर रहा हूँ।"),
                action = { openTimer(mins * 60, lang) }
            )
        }

        // Settings
        if (hasAny(text, "wifi", "wi-fi", "ওয়াইফাই", "वाईफाई")) {
            return openSettingsCommand(Settings.ACTION_WIFI_SETTINGS, pick(lang, "ওয়াই-ফাই সেটিংস খুলছি।", "Opening Wi-Fi settings.", "वाई-फाई सेटिंग्स खोल रहा हूँ।"), lang)
        }
        if (hasAny(text, "bluetooth", "ব্লুটুথ", "ब्लूटूथ")) {
            return openSettingsCommand(Settings.ACTION_BLUETOOTH_SETTINGS, pick(lang, "ব্লুটুথ সেটিংস খুলছি।", "Opening Bluetooth settings.", "ब्लूटूथ सेटिंग्स खोल रहा हूँ।"), lang)
        }
        if (hasAny(text, "settings", "সেটিংস", "सेटिंग्स")) {
            return openSettingsCommand(Settings.ACTION_SETTINGS, pick(lang, "ফোনের সেটিংস খুলছি।", "Opening device settings.", "फ़ोन सेटिंग्स खोल रहा हूँ।"), lang)
        }

        // Installed apps (with confirmation)
        val appTargets = listOf(
            Triple(listOf("whatsapp", "হোয়াটসঅ্যাপ", "व्हाट्सएप"), "com.whatsapp", "WhatsApp"),
            Triple(listOf("youtube", "ইউটিউব", "यूट्यूब"), "com.google.android.youtube", "YouTube"),
            Triple(listOf("telegram", "টেলিগ্রাম", "टेलीग्राम"), "org.telegram.messenger", "Telegram"),
            Triple(listOf("chrome", "ক্রোম", "क्रोम"), "com.android.chrome", "Chrome")
        )
        for ((keywords, pkg, name) in appTargets) {
            if (keywords.any { text.contains(it) }) {
                return CommandResult(
                    handledLocally = true,
                    spokenReply = pick(lang, "$name খুলবো?", "Should I open $name?", "क्या मैं $name खोलूँ?"),
                    needsConfirmation = true,
                    confirmationLabel = "Open $name",
                    action = { launchApp(pkg, name, lang) }
                )
            }
        }

        if (hasAny(text, "camera", "ক্যামেরা", "कैमरा")) {
            return CommandResult(
                handledLocally = true,
                spokenReply = pick(lang, "ক্যামেরা খুলছি।", "Opening the camera.", "कैमरा खोल रहा हूँ।"),
                action = {
                    try {
                        context.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        pick(lang, "ক্যামেরা খোলা হয়েছে।", "Camera opened.", "कैमरा खुल गया।")
                    } catch (_: Exception) {
                        pick(lang, "ক্যামেরা খোলা যায়নি।", "Could not open camera.", "कैमरा नहीं खुल सका।")
                    }
                }
            )
        }

        if (hasAny(text, "call", "dialer", "phone", "কল", "ডায়াল", "कॉल")) {
            return CommandResult(
                handledLocally = true,
                spokenReply = pick(lang, "ফোন ডায়ালার খুলছি।", "Opening the phone dialer.", "फ़ोन डायलर खोल रहा हूँ।"),
                action = {
                    context.startActivity(Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    pick(lang, "ডায়ালার খোলা হয়েছে।", "Dialer opened.", "डायलर खुल गया।")
                }
            )
        }

        return CommandResult(handledLocally = false, spokenReply = "")
    }

    private fun setTorch(enable: Boolean, lang: VoiceLang): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull { camId ->
                cm.getCameraCharacteristics(camId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return pick(lang, "এই ফোনে ফ্ল্যাশলাইট পাওয়া যায়নি।", "No flashlight found on this device.", "इस फ़ोन में फ्लैशलाइट नहीं मिली।")
            cm.setTorchMode(id, enable)
            torchOn = enable
            if (enable) pick(lang, "টর্চ চালু হয়েছে।", "Flashlight is now on.", "फ्लैशलाइट चालू हो गई।")
            else pick(lang, "টর্চ বন্ধ হয়েছে।", "Flashlight is now off.", "फ्लैशलाइट बंद हो गई।")
        } catch (_: Exception) {
            pick(lang, "টর্চ নিয়ন্ত্রণ করা যায়নি।", "Unable to control flashlight.", "फ्लैशलाइट नियंत्रित नहीं हो सकी।")
        }
    }

    private fun getBatteryReply(lang: VoiceLang): String {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        return when (lang) {
            VoiceLang.BENGALI -> "আপনার ব্যাটারি এখন $pct শতাংশ${if (charging) " এবং চার্জ হচ্ছে।" else "।"}"
            VoiceLang.HINDI -> "आपकी बैटरी $pct प्रतिशत है${if (charging) " और चार्ज हो रही है।" else "।"}"
            VoiceLang.ENGLISH -> "Battery is at $pct percent${if (charging) " and charging." else "."}"
        }
    }

    private fun adjustVolume(direction: Int, lang: VoiceLang): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        return when (direction) {
            AudioManager.ADJUST_RAISE -> pick(lang, "ভলিউম বাড়ানো হয়েছে।", "Volume increased.", "आवाज़ बढ़ा दी गई।")
            AudioManager.ADJUST_LOWER -> pick(lang, "ভলিউম কমানো হয়েছে।", "Volume decreased.", "आवाज़ कम कर दी गई।")
            else -> pick(lang, "ভলিউম মিউট করা হয়েছে।", "Volume muted.", "आवाज़ म्यूट कर दी गई।")
        }
    }

    private fun openAlarm(hour: Int, minute: Int, lang: VoiceLang): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "MOSEUR Alarm")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            pick(lang, "ক্লক অ্যাপে অ্যালার্ম দেখে নিন।", "Check the Clock app to save your alarm.", "अलार्म सेव करने के लिए क्लॉक ऐप देखें।")
        } catch (_: Exception) {
            pick(lang, "অ্যালার্ম অ্যাপ খোলা যায়নি।", "Could not open Clock app.", "क्लॉक ऐप नहीं खुल सका।")
        }
    }

    private fun openTimer(seconds: Int, lang: VoiceLang): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, "MOSEUR Timer")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            pick(lang, "টাইমার চালু করার জন্য ক্লক অ্যাপ খোলা হয়েছে।", "Clock app opened for timer.", "टाइमर के लिए क्लॉक ऐप खुल गया।")
        } catch (_: Exception) {
            pick(lang, "টাইমার সেট করা যায়নি।", "Could not set timer.", "टाइमर सेट नहीं हो सका।")
        }
    }

    private fun openSettingsCommand(action: String, msg: String, lang: VoiceLang): CommandResult {
        return CommandResult(
            handledLocally = true,
            spokenReply = msg,
            action = {
                try {
                    context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    msg
                } catch (_: Exception) {
                    pick(lang, "সেটিংস খোলা যায়নি।", "Could not open settings.", "सेटिंग्स नहीं खुल सकीं।")
                }
            }
        )
    }

    private fun launchApp(packageName: String, name: String, lang: VoiceLang): String {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return pick(lang, "$name ইনস্টল করা নেই।", "$name is not installed on this phone.", "$name इस फ़ोन में इंस्टॉल नहीं है।")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return pick(lang, "$name খোলা হয়েছে।", "Opened $name.", "$name खुल गया।")
    }

    private fun extractTime(text: String): Pair<Int, Int> {
        val match = Regex("(\\d{1,2})(?::(\\d{2}))?").find(text)
        var hour = match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 23) ?: 7
        val minute = match?.groupValues?.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        if (text.contains("pm") && hour < 12) hour += 12
        if (text.contains("am") && hour == 12) hour = 0
        return hour to minute
    }

    private fun hasAny(text: String, vararg terms: String): Boolean = terms.any { text.contains(it) }

    private fun pick(lang: VoiceLang, bn: String, en: String, hi: String): String = when (lang) {
        VoiceLang.BENGALI -> bn
        VoiceLang.ENGLISH -> en
        VoiceLang.HINDI -> hi
    }
}
