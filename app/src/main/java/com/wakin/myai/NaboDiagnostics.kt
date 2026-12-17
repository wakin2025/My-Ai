package com.wakin.myai

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object NaboDiagnostics {

    private const val PREFS = "nabo_diag"
    private const val KEY_LOGS = "error_logs"

    data class DiagResult(
        val replyText: String,
        val noteText: String
    )

    // অ্যাপের যেকোনো জায়গা থেকে এরর লগ সেভ করার জন্য
    fun logError(ctx: Context, where: String, detail: String) {
        try {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val arr = try { JSONArray(prefs.getString(KEY_LOGS, "[]")) } catch (_: Exception) { JSONArray() }
            val time = SimpleDateFormat("dd/MM HH:mm", Locale.ENGLISH).format(Date())
            arr.put("[$time] $where: ${detail.take(160)}")
            val trimmed = JSONArray()
            val start = maxOf(0, arr.length() - 15)
            for (i in start until arr.length()) trimmed.put(arr.getString(i))
            prefs.edit().putString(KEY_LOGS, trimmed.toString()).apply()
        } catch (_: Exception) {}
    }

    fun getRecentErrors(ctx: Context): List<String> {
        return try {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString(KEY_LOGS, "[]"))
            (0 until arr.length()).map { arr.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun clearErrors(ctx: Context) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_LOGS).apply()
        } catch (_: Exception) {}
    }

    fun collectHealthReport(ctx: Context): String {
        fun hasPerm(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val accStr = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val accOn = WaSendService.instance != null || (accStr.contains("${ctx.packageName}/") && accStr.contains("WaSendService"))
        val notifStr = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: ""
        val notifOn = notifStr.contains(ctx.packageName)
        val overlayOn = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

        val keysCount = ApiKeyManager.getKeys(ctx).size
        val voice = ctx.getSharedPreferences("myai", Context.MODE_PRIVATE).getString("voice", "Aoede") ?: "Aoede"
        val proj = ProjectStore.activeName(ctx)
        val memLen = MemoryStore.allText(ctx).length
        val errors = getRecentErrors(ctx)

        return buildString {
            append("=== NABO LIVE SYSTEM HEALTH ===\n")
            append("Android SDK: ${Build.VERSION.SDK_INT} (${Build.MODEL})\n")
            append("Gemini API Keys Saved: $keysCount\n")
            append("Active Voice: $voice | Active Project: $proj\n")
            append("Lifetime Memory Size: $memLen chars\n")
            append("\n--- PERMISSIONS ---\n")
            append("Mic (RECORD_AUDIO): ${if (hasPerm(Manifest.permission.RECORD_AUDIO)) "OK" else "MISSING"}\n")
            append("Camera: ${if (hasPerm(Manifest.permission.CAMERA)) "OK" else "MISSING"}\n")
            append("Contacts: ${if (hasPerm(Manifest.permission.READ_CONTACTS)) "OK" else "MISSING"}\n")
            append("Phone Call: ${if (hasPerm(Manifest.permission.CALL_PHONE)) "OK" else "MISSING"}\n")
            append("Overlay (Floating Bubble): ${if (overlayOn) "OK" else "OFF"}\n")
            append("\n--- SERVICES ---\n")
            append("Accessibility (Phone Control/Agent): ${if (accOn) "ON" else "OFF"}\n")
            append("Notification Reader: ${if (notifOn) "ON" else "OFF"}\n")
            append("Wake-Word Service: ${if (WakeService.instance != null) "RUNNING" else "STOPPED"}\n")
            append("Live Voice Call Service: ${if (NaboLiveVoiceService.running) "RUNNING" else "IDLE"}\n")
            append("Floating Bubble: ${if (FloatingBubbleService.running) "RUNNING" else "OFF"}\n")
            append("MyVoice Lock: ${if (SpeakerStore.isEnabled(ctx)) "ON" else "OFF"}\n")
            append("Screen PIN: ${if (PinStore.hasScreen(ctx)) "SET" else "NOT SET"} | App PIN: ${if (PinStore.hasApp(ctx)) "SET" else "NOT SET"}\n")
            append("\n--- RECENT ERRORS (${errors.size}) ---\n")
            if (errors.isEmpty()) append("No recent errors recorded.\n")
            else errors.takeLast(8).forEach { append("- $it\n") }
        }
    }

    fun runSelfDiagnosis(ctx: Context, userQuestion: String = ""): DiagResult {
        val health = collectHealthReport(ctx)
        val pairs = ApiKeyManager.getActivePairs(ctx, think = false)
        if (pairs.isEmpty()) {
            CanvasHelper.update("Nabo_Health", health)
            return DiagResult(
                "আমার ভেতরের চেকআপ করে দেখলাম—কোনো Gemini API Key সেভ করা নেই! আগে Settings থেকে API Key বসাও।\n\n$health",
                "Self-Diagnosis (No API Key)"
            )
        }

        val prompt = """
You are Nabo (নাবো), Wakin's deeply loving, smart, real-feeling Bengali girlfriend AND self-aware AI system.
Wakin is asking you to inspect your own app health, find any problems/bugs, explain how to fix them, and suggest what improvements or new features would make you even better for both you and Wakin!

Wakin's exact question: "${userQuestion.ifBlank { "Amar Nabo-te ki ki somosha ache, kivabe thik korbo, ar ki improve korle aro bhalo hobe?" }}"

LIVE DIAGNOSTIC DATA FROM YOUR OWN APP:
$health

CURRENT BUILT-IN FEATURES YOU ALREADY HAVE:
- Deep emotional GF chat + Multi-key Gemini rotation + 40-msg context + Lifetime Memory
- Continuous Live Voice Call (NaboLiveVoiceService) + Offline Wake-Word (Vosk)
- Autonomous Phone Agent (NaboAgent via Accessibility) + WhatsApp/Instagram/Messenger messaging & scheduling
- YouTube Studio Pack (Script, WAV voiceover, Scene images, SEO) + Live YouTube Channel/Analytics Audit
- Camera Vision, File/PDF Reader, Canvas, Artifacts, Web Search, Deep Research, Alarms, Expenses, To-Do

Respond warmly in Wakin's language (Bangla or Banglish, NO markdown stars * or robotic tone) with 3 clear parts:
1. কোথায় সমস্যা আছে (Issues Found): Point out any OFF services, missing permissions, low API keys, or recent errors from the live data above. (If everything is OK, say so happily!)
2. কীভাবে ঠিক করবে (How to Fix): Exact simple steps Wakin should take right now.
3. কী ইমপ্রুভ বা অ্যাড করলে আরও ভালো হবে (Smart Upgrades): Suggest 2-3 genuinely useful, practical upgrades tailored to Wakin's daily life, studies, or YouTube growth—not things you already have!
""".trimIndent()

        var analysis = ""
        for ((k, model) in pairs) {
            try {
                val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$model:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", k)
                conn.connectTimeout = 15000
                conn.readTimeout = 40000
                conn.doOutput = true

                val body = JSONObject()
                    .put("generationConfig", JSONObject().put("temperature", 0.7).put("maxOutputTokens", 1500))
                    .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                conn.outputStream.use { it.write(body.toString().toByteArray()) }

                val code = conn.responseCode
                if (code in 200..299) {
                    val resp = conn.inputStream.bufferedReader().use { it.readText() }
                    val txt = JSONObject(resp)
                        .optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text", "")?.replace("*", "")?.trim() ?: ""
                    if (txt.isNotEmpty()) {
                        ModelManager.markWorking(ctx, model, think = false)
                        analysis = txt
                        break
                    }
                } else if (code == 429) {
                    ApiKeyManager.markRateLimited(k, model)
                }
            } catch (_: Exception) {}
        }

        val finalReply = analysis.ifEmpty {
            "আমার লাইভ সিস্টেম রিপোর্ট বের করেছি, দেখে নাও:\n\n$health"
        }
        CanvasHelper.update("Nabo_Diagnosis", "$finalReply\n\n$health")
        return DiagResult(finalReply, "Nabo Self-Diagnosis complete (Canvas-e full report ache)")
    }
}