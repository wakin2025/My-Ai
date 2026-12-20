package com.wakin.myai

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object YouTubeStudioHelper {

    private const val TTS_MODEL = "gemini-3.1-flash-tts-preview"

    data class StudioResult(
        val replyText: String,
        val noteText: String
    )

    private data class AudioData(
        val pcm: ByteArray,
        val sampleRate: Int,
        val channels: Int
    )

    fun open3DCartoonApp(ctx: Context, appName: String) {
        val pkg = if (appName.lowercase().contains("mjoc")) {
            "com.makejokeof.mjoc2"
        } else {
            "com.plotagon.plotagon"
        }
        try {
            val launch = ctx.packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
            } else {
                val store = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
                store.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(store)
            }
        } catch (_: Exception) {}
    }

    private fun is3DCartoonRequest(topic: String): Boolean {
        val t = topic.lowercase()
        val keywords = listOf(
            "3d", "cartoon", "কার্টুন", "plotagon", "mjoc", "prisma",
            "funny", "comedy", "ফানি", "কমেডি", "হাসির", "roblox", "রুবলক্স"
        )
        return keywords.any { t.contains(it) }
    }

    private fun getPastStories(ctx: Context): List<String> {
        return try {
            val s = ctx.getSharedPreferences("nabo_yt_hist", Context.MODE_PRIVATE)
                .getString("stories", "[]") ?: "[]"
            val arr = JSONArray(s)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun savePastStory(ctx: Context, title: String, hook: String) {
        try {
            val prefs = ctx.getSharedPreferences("nabo_yt_hist", Context.MODE_PRIVATE)
            val arr = try { JSONArray(prefs.getString("stories", "[]")) } catch (_: Exception) { JSONArray() }
            arr.put("${title.take(60)} —${hook.take(60)}")
            val trimmed = JSONArray()
            val start = maxOf(0, arr.length() - 25)
            for (i in start until arr.length()) trimmed.put(arr.getString(i))
            prefs.edit().putString("stories", trimmed.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun isNetworkOnline(ctx: Context): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun waitForNetwork(
        ctx: Context,
        currentPct: Int,
        onProgress: ((Int, String, Int) -> Unit)?
    ) {
        var waited = 0
        while (!isNetworkOnline(ctx) && waited < 60) {
            onProgress?.invoke(currentPct, "নেটওয়ার্কের জন্য অপেক্ষা করছি...", 60)
            try { Thread.sleep(3000L) } catch (_: Exception) { break }
            waited++
        }
    }

    fun analyzeChannelOrVideo(
        ctx: Context,
        target: String,
        screenContext: String = ""
    ): StudioResult {
        val pairs = ApiKeyManager.getActivePairs(ctx, think = false)
        if (pairs.isEmpty()) {
            return StudioResult("আগে Settings থেকে Gemini API Key সেভ করো।", "")
        }

        val cleanTarget = target.trim()
        val primaryKey = ApiKeyManager.getPrimaryKey(ctx)

        val webInfo = if (cleanTarget.isNotEmpty() && primaryKey.isNotEmpty()) {
            try {
                LiveSearchHelper.search(ctx, primaryKey, "YouTube channel $cleanTarget videos views subscribers niche")
            } catch (_: Exception) {
                ""
            }
        } else ""

        val prompt = """
You are an expert YouTube Growth Strategist & Analytics Auditor helping Wakin grow his YouTube channel fast and reach monetization safely.

Target Channel / Video / Question: "${cleanTarget.ifEmpty { "User's current YT Studio screen" }}"
Live Phone Screen Data: "${screenContext.take(700)}"
Live Web Search Data: "${webInfo.take(900)}"

Write a clear, practical, motivating audit in natural Bangla (no markdown stars *):
1. কোথায় ভুল হচ্ছে (Diagnosis)
2. দ্রুত ভিউ ও সাবস্ক্রাইবার বাড়ানোর ৩টি ফিক্স (Actionable Fixes)
3. পরের ৩টি ভাইরাল ভিডিও আইডিয়া (Next 3 Topics)
""".trimIndent()

        var report = ""
        for ((k, model) in pairs) {
            try {
                val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$model:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", k)
                conn.connectTimeout = 15000
                conn.readTimeout = 45000
                conn.doOutput = true

                val body = JSONObject()
                    .put("generationConfig", JSONObject().put("temperature", 0.65).put("maxOutputTokens", 2048))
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
                        report = txt
                        break
                    }
                } else if (code == 429) {
                    ApiKeyManager.markRateLimited(k, model)
                }
            } catch (_: Exception) {}
        }

        if (report.isEmpty()) {
            return StudioResult("এখন চ্যানেল অ্যানালাইসিস করা যায়নি, একটু পর আবার চেষ্টা করো।", "")
        }

        val stamp = (System.currentTimeMillis() % 10000).toString()
        val path = saveDownloadFile(ctx, "YT_Audit_$stamp.txt", "text/plain", report.toByteArray(Charsets.UTF_8))
        CanvasHelper.update("YT_Audit", report)
        return StudioResult(report, "YT Audit Saved: $path")
    }

    fun createVideoPack(
        ctx: Context,
        topic: String,
        format: String = "shorts",
        language: String = "Bangla",
        onProgress: ((Int, String, Int) -> Unit)? = null
    ): StudioResult {
        val pairs = ApiKeyManager.getActivePairs(ctx, think = false)
        if (pairs.isEmpty()) {
            return StudioResult("আগে Settings থেকে Gemini API Key সেভ করো।", "")
        }

        val isShorts = format.lowercase().contains("short") || format.lowercase().contains("reel")
        val is3DMode = is3DCartoonRequest(topic)
        val durationHint = if (isShorts) "35-45 seconds high-retention viral YouTube Short" else "2-3 minutes viral YouTube video"

        onProgress?.invoke(8, "YouTube টপ ৫ ট্রেন্ড রিসার্চ করছি...", 30)
        waitForNetwork(ctx, 8, onProgress)
        val primaryKey = ApiKeyManager.getPrimaryKey(ctx)
        val ytResearch = if (primaryKey.isNotEmpty()) {
            try {
                val q = if (is3DMode) {
                    "top 5 viral YouTube Shorts funny 3D cartoon animation story hooks about $topic"
                } else {
                    "top 5 viral YouTube Shorts motivational psychology hooks about $topic"
                }
                LiveSearchHelper.search(ctx, primaryKey, q).take(800)
            } catch (_: Exception) { "" }
        } else ""

        val pastList = getPastStories(ctx)
        val avoidBlock = if (pastList.isNotEmpty()) {
            "ALREADY CREATED (DO NOT REPEAT):\n" + pastList.joinToString("\n") { "- $it" }
        } else "None yet."

        val modeDirective = if (is3DMode) {
            """
MODE: NABO 3D ENGINE AUTO-RENDER + PLOTAGON / MJOC2 DIRECTOR GUIDE.
Also fill "cartoon_3d_guide" with best free app (Plotagon Story or MJOC2), characters, scene/location, and line-by-line dialogue with expressions.
            """.trimIndent()
        } else {
            """
MODE: NABO 3D ENGINE MOTIVATIONAL STORY AUTO-RENDER.
Set "cartoon_3d_guide" to "".
            """.trimIndent()
        }

        val prompt = """
You are Nabo's Master 3D Animation Director & Viral YouTube Growth Hacker.
Topic: "$topic"
Format: $durationHint
Target Language: $language
Unique Seed: ${System.currentTimeMillis() % 100000}

$modeDirective

LIVE YOUTUBE TREND DATA:
${ytResearch.ifBlank { "Use your deep viral YouTube psychology & storytelling knowledge." }}

$avoidBlock

AVAILABLE 3D ACTIONS: IDLE, WALK, RUN, JUMP, WAVE, CHEER
AVAILABLE 3D EXPRESSIONS: HAPPY, ANGRY, SHOCKED, LAUGH
AVAILABLE 3D SKY THEMES: DAY, SUNSET, NIGHT, NEON
AVAILABLE 3D WORLD THEMES: FOREST, MOUNTAIN, CITY, ARENA

Write top5_analysis, title, hook, voiceover, cartoon_3d_guide, description, music_recommendation, and viral_growth_plan strictly in $language (NO markdown stars *).
For scenes_3d: generate 4 to 6 scenes with short title, durationSec (4.0 to 7.0), skyTheme, theme, action, expression, yawStart, yawEnd, shirtHex, and hatHex (e.g. #2563EB, #EF4444, #10B981, #F59E0B).

Return ONLY ONE valid JSON object (no markdown, no backticks):
{
  "top5_analysis": "Crisp numbered 1-5 summary in $language of Top 5 viral YouTube angles",
  "title": "High-CTR clickable title in $language",
  "hook": "First 3-second scroll-stopping hook in $language",
  "voiceover": "Clean, punchy, emotional storytelling narration in $language including hook and ending comment/subscribe CTA (NO brackets, NO labels, NO emojis, NO stars)",
  "cartoon_3d_guide": "Complete Plotagon/MJOC2 character setup + scene + line-by-line dialogue in $language (or empty string)",
  "description": "SEO-friendly YouTube description in $language",
  "hashtags": "#shorts #3danimation #viral #story",
  "tags": "comma separated 12 SEO tags",
  "music_recommendation": "Copyright-free background music vibe, 2-3 YouTube Shorts Add Sound keywords, and volume (12-15%) in $language",
  "viral_growth_plan": "Best Bangladesh upload time, exact pinned comment to boost comments, and 2 tips to grow subscribers fast in $language",
  "scenes_3d": [
    {"title": "Scene 1", "durationSec": 5.5, "skyTheme": "DAY", "theme": "FOREST", "action": "WALK", "expression": "HAPPY", "yawStart": -25.0, "yawEnd": 15.0, "shirtHex": "#2563EB", "hatHex": "#EF4444"},
    {"title": "Scene 2", "durationSec": 6.0, "skyTheme": "SUNSET", "theme": "MOUNTAIN", "action": "RUN", "expression": "SHOCKED", "yawStart": -15.0, "yawEnd": 25.0, "shirtHex": "#EF4444", "hatHex": "#F59E0B"},
    {"title": "Scene 3", "durationSec": 5.5, "skyTheme": "NEON", "theme": "CITY", "action": "JUMP", "expression": "LAUGH", "yawStart": 20.0, "yawEnd": -20.0, "shirtHex": "#10B981", "hatHex": "#2563EB"},
    {"title": "Scene 4", "durationSec": 6.0, "skyTheme": "DAY", "theme": "ARENA", "action": "CHEER", "expression": "HAPPY", "yawStart": -10.0, "yawEnd": 18.0, "shirtHex": "#F59E0B", "hatHex": "#10B981"}
  ]
}
""".trimIndent()

        val stepMsg = if (is3DMode) "3D কার্টুন স্ক্রিপ্ট ও ডায়ালগ তৈরি করছি..." else "3D অ্যানিমেশন স্ক্রিপ্ট তৈরি করছি..."
        onProgress?.invoke(18, stepMsg, 24)
        var pack: JSONObject? = null
        for (retry in 1..3) {
            waitForNetwork(ctx, 18, onProgress)
            for ((k, model) in ApiKeyManager.getActivePairs(ctx, think = false)) {
                try {
                    val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$model:generateContent")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("x-goog-api-key", k)
                    conn.connectTimeout = 15000
                    conn.readTimeout = 45000
                    conn.doOutput = true

                    val body = JSONObject()
                        .put("generationConfig", JSONObject().put("temperature", 0.82).put("maxOutputTokens", 3200))
                        .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                    conn.outputStream.use { it.write(body.toString().toByteArray()) }

                    val code = conn.responseCode
                    if (code in 200..299) {
                        val resp = conn.inputStream.bufferedReader().use { it.readText() }
                        var txt = JSONObject(resp)
                            .optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")?.optJSONObject(0)
                            ?.optString("text", "")?.trim() ?: ""
                        txt = txt.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                        val s = txt.indexOf('{')
                        val e = txt.lastIndexOf('}')
                        if (s >= 0 && e > s) {
                            ModelManager.markWorking(ctx, model, think = false)
                            pack = JSONObject(txt.substring(s, e + 1))
                            break
                        }
                    } else if (code == 429) {
                        ApiKeyManager.markRateLimited(k, model)
                    }
                } catch (_: Exception) {}
            }
            if (pack != null) break
            try { Thread.sleep(2000L) } catch (_: Exception) {}
        }

        val data = pack ?: return StudioResult("নেটওয়ার্ক বা API সমস্যার কারণে স্ক্রিপ্ট তৈরি হয়নি, একটু পর আবার চেষ্টা করো।", "")

        val top5Analysis = data.optString("top5_analysis", "").replace("*", "").trim()
        val title = data.optString("title", topic).replace("*", "").trim()
        val hook = data.optString("hook", "").replace("*", "").trim()
        savePastStory(ctx, title, hook)

        val voiceover = data.optString("voiceover", "").replace("*", "").trim()
        val cartoon3DGuide = data.optString("cartoon_3d_guide", "").replace("*", "").trim()
        val desc = data.optString("description", "").trim()
        val hashtags = data.optString("hashtags", "").trim()
        val tags = data.optString("tags", "").trim()
        val musicAdvice = data.optString("music_recommendation", "").replace("*", "").trim()
        val growthPlan = data.optString("viral_growth_plan", "").replace("*", "").trim()

        val scenes3D = parseScenes3D(data.optJSONArray("scenes_3d"))

        val safeBase = topic.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "YT_3D" }.take(20)
        val stamp = (System.currentTimeMillis() % 10000).toString()

        onProgress?.invoke(26, "স্ক্রিপ্ট ও ভাইরাল প্ল্যান সেভ করছি...", 18)
        val fullDoc = buildString {
            if (top5Analysis.isNotEmpty()) append("YOUTUBE TOP 5 ANALYSIS:\n").append(top5Analysis).append("\n\n")
            append("TITLE:\n").append(title).append("\n\n")
            append("HOOK:\n").append(hook).append("\n\n")
            if (cartoon3DGuide.isNotEmpty()) {
                append("3D CARTOON DIRECTOR GUIDE (PLOTAGON / MJOC2):\n").append(cartoon3DGuide).append("\n\n")
            }
            append("VOICEOVER:\n").append(voiceover).append("\n\n")
            if (growthPlan.isNotEmpty()) append("VIRAL GROWTH PLAN:\n").append(growthPlan).append("\n\n")
            append("MUSIC RECOMMENDATION:\n").append(musicAdvice).append("\n\n")
            append("DESCRIPTION:\n").append(desc).append("\n\n")
            append("HASHTAGS:\n").append(hashtags).append("\n\n")
            append("TAGS:\n").append(tags).append("\n")
        }
        val scriptPath = saveDownloadFile(ctx, "${safeBase}_Script_$stamp.txt", "text/plain", fullDoc.toByteArray(Charsets.UTF_8))
        CanvasHelper.update("YT_$safeBase", fullDoc)

        onProgress?.invoke(34, "ভয়েসওভার অডিও বানাচ্ছি...", 14)
        waitForNetwork(ctx, 34, onProgress)
        val voiceName = ctx.getSharedPreferences("myai", Context.MODE_PRIVATE).getString("voice", "Aoede") ?: "Aoede"
        val geminiPcm = generateVoiceoverPcm(ctx, voiceName, voiceover.take(1200))
        val audioData: AudioData? = if (geminiPcm != null && geminiPcm.size > 1000) {
            AudioData(geminiPcm, 24000, 1)
        } else {
            onProgress?.invoke(38, "ব্যাকআপ বাংলা ভয়েস তৈরি করছি...", 12)
            generateOfflineTtsAudio(ctx, voiceover.take(1200), language)
        }

        val audioPath = if (audioData != null) {
            val wav = pcmToWav(audioData.pcm, audioData.sampleRate, audioData.channels)
            saveDownloadFile(ctx, "${safeBase}_Voice_$stamp.wav", "audio/wav", wav)
        } else ""

        onProgress?.invoke(44, "Nabo 3D Engine দিয়ে ভিডিও রেন্ডার করছি...", 10)
        val videoPath = Nabo3DEngine.renderMp4(
            ctx = ctx,
            scenes = scenes3D,
            pcmAudio = audioData?.pcm,
            captionText = voiceover,
            isShorts = isShorts,
            fileNameBase = "${safeBase}_$stamp",
            sampleRate = audioData?.sampleRate ?: 24000,
            channelCount = audioData?.channels ?: 1,
            onProgress = onProgress
        )

        onProgress?.invoke(99, "সব ফাইল রেডি!", 1)

        val summaryReply = buildString {
            append("Nabo 3D Engine দিয়ে তোমার 3D ভিডিও + ভয়েসওভার + ক্যাপশন রেডি!\n\n")
            if (top5Analysis.isNotEmpty()) append("টপ ৫ অ্যানালাইসিস:\n$top5Analysis\n\n")
            append("টাইটেল: $title\n\n")
            append("হুক: $hook\n\n")
            if (cartoon3DGuide.isNotEmpty()) {
                append("3D কার্টুন গাইড (Plotagon Story / MJOC2-তে বসাও):\n$cartoon3DGuide\n\n")
            }
            if (videoPath.isNotEmpty()) {
                append("রেডি 3D MP4 ভিডিও (০% ওয়াটারমার্ক): $videoPath\n")
            }
            append("স্ক্রিপ্ট ও SEO: $scriptPath\n")
            if (audioPath.isNotEmpty()) append("ভয়েসওভার অডিও: $audioPath\n\n")
            if (growthPlan.isNotEmpty()) {
                append("লাইক, কমেন্ট ও সাবস্ক্রাইবার বাড়ানোর প্ল্যান:\n$growthPlan\n\n")
            }
            if (musicAdvice.isNotEmpty()) {
                append("ভাইরাল মিউজিক সাজেশন:\n$musicAdvice\n\n")
            }
            append("টিপ: গ্যালারির Movies/Nabo থেকে 3D MP4 নিয়ে YouTube Shorts-এ আপলোড করার সময় Add Sound থেকে ব্যাকগ্রাউন্ড মিউজিক ১২-১৫% ভলিউমে বসিয়ে দাও!")
        }

        return StudioResult(summaryReply, "Nabo 3D Ready: $videoPath")
    }

    private fun parseScenes3D(arr: JSONArray?): List<Nabo3DEngine.Scene3D> {
        if (arr == null || arr.length() == 0) return Nabo3DEngine.defaultStoryScenes()
        val list = ArrayList<Nabo3DEngine.Scene3D>()
        for (i in 0 until minOf(arr.length(), 6)) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("title", "Scene ${i + 1}").trim()
            val dur = obj.optDouble("durationSec", 5.5).toFloat().coerceIn(3.5f, 10.0f)
            val action = obj.optString("action", "WALK").uppercase()
            val expression = obj.optString("expression", "HAPPY").uppercase()
            val theme = obj.optString("theme", "FOREST").uppercase()
            val yawStart = obj.optDouble("yawStart", -22.0).toFloat().coerceIn(-55f, 55f)
            val yawEnd = obj.optDouble("yawEnd", 22.0).toFloat().coerceIn(-55f, 55f)
            val shirtColor = parseColorSafe(obj.optString("shirtHex", "#2563EB"), Color.parseColor("#2563EB"))
            val hatColor = parseColorSafe(obj.optString("hatHex", "#EF4444"), Color.parseColor("#EF4444"))

            val (skyTop, skyBottom) = when (obj.optString("skyTheme", "DAY").uppercase()) {
                "SUNSET" -> Color.parseColor("#F97316") to Color.parseColor("#FDE68A")
                "NIGHT" -> Color.parseColor("#0F172A") to Color.parseColor("#312E81")
                "NEON" -> Color.parseColor("#4C1D95") to Color.parseColor("#06B6D4")
                else -> Color.parseColor("#0EA5E9") to Color.parseColor("#E0F2FE")
            }

            val (groundTop, groundBottom) = when (theme) {
                "CITY" -> Color.parseColor("#334155") to Color.parseColor("#1E293B")
                "ARENA" -> Color.parseColor("#7C2D12") to Color.parseColor("#451A03")
                "MOUNTAIN" -> Color.parseColor("#4D7C0F") to Color.parseColor("#365314")
                else -> Color.parseColor("#166534") to Color.parseColor("#14532D")
            }

            val chars = listOf(
                Nabo3DEngine.CharacterRig(
                    name = "Hero",
                    pos = Nabo3DEngine.Vec3(-0.7f, 0f, 0f),
                    action = action,
                    expression = expression,
                    isSpeaking = true,
                    shirtColor = shirtColor,
                    hatColor = hatColor
                ),
                Nabo3DEngine.CharacterRig(
                    name = "Buddy",
                    pos = Nabo3DEngine.Vec3(1.6f, 0f, -0.8f),
                    action = if (action == "RUN") "JUMP" else "WAVE",
                    expression = "HAPPY",
                    isSpeaking = false,
                    shirtColor = Color.parseColor("#10B981"),
                    hatColor = Color.parseColor("#F59E0B")
                )
            )

            list.add(
                Nabo3DEngine.Scene3D(
                    title = title,
                    durationSec = dur,
                    skyTop = skyTop,
                    skyBottom = skyBottom,
                    groundTop = groundTop,
                    groundBottom = groundBottom,
                    cameraStart = Nabo3DEngine.Camera3D(yawDeg = yawStart, pitchDeg = 16f, distance = 10.2f),
                    cameraEnd = Nabo3DEngine.Camera3D(yawDeg = yawEnd, pitchDeg = 18f, distance = 8.0f),
                    characters = chars,
                    props = Nabo3DEngine.propsForTheme(theme)
                )
            )
        }
        return if (list.isEmpty()) Nabo3DEngine.defaultStoryScenes() else list
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            val clean = if (hex.startsWith("#")) hex else "#$hex"
            Color.parseColor(clean)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun generateOfflineTtsAudio(ctx: Context, text: String, language: String): AudioData? {
        if (text.isBlank()) return null
        val outFile = File(ctx.cacheDir, "nabo_tts_${System.currentTimeMillis()}.wav")
        val initLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(1)
        var ttsRef: TextToSpeech? = null
        var ok = false

        Handler(Looper.getMainLooper()).post {
            ttsRef = TextToSpeech(ctx.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val t = ttsRef
                    val loc = when {
                        language.lowercase().contains("english") -> Locale.US
                        language.lowercase().contains("hindi") -> Locale("hi", "IN")
                        else -> Locale("bn", "BD")
                    }
                    t?.language = loc
                    t?.setSpeechRate(1.02f)
                    t?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { ok = true; doneLatch.countDown() }
                        override fun onError(utteranceId: String?) { doneLatch.countDown() }
                    })
                    t?.synthesizeToFile(text, null, outFile, "nabo_yt_tts")
                } else {
                    doneLatch.countDown()
                }
                initLatch.countDown()
            }
        }

        try {
            initLatch.await(8, TimeUnit.SECONDS)
            doneLatch.await(35, TimeUnit.SECONDS)
        } catch (_: Exception) {}

        Handler(Looper.getMainLooper()).post {
            try { ttsRef?.stop(); ttsRef?.shutdown() } catch (_: Exception) {}
        }

        val parsed = if (ok && outFile.exists() && outFile.length() > 1000L) parseWav(outFile) else null
        try { outFile.delete() } catch (_: Exception) {}
        return parsed
    }

    private fun parseWav(file: File): AudioData? {
        return try {
            val bytes = file.readBytes()
            if (bytes.size < 44) return null
            val channels = (bytes[22].toInt() and 0xFF) or ((bytes[23].toInt() and 0xFF) shl 8)
            val rate = (bytes[24].toInt() and 0xFF) or
                ((bytes[25].toInt() and 0xFF) shl 8) or
                ((bytes[26].toInt() and 0xFF) shl 16) or
                ((bytes[27].toInt() and 0xFF) shl 24)
            var pos = 12
            while (pos + 8 < bytes.size) {
                val id = String(bytes, pos, 4)
                val size = (bytes[pos + 4].toInt() and 0xFF) or
                    ((bytes[pos + 5].toInt() and 0xFF) shl 8) or
                    ((bytes[pos + 6].toInt() and 0xFF) shl 16) or
                    ((bytes[pos + 7].toInt() and 0xFF) shl 24)
                if (id == "data") {
                    val start = pos + 8
                    val end = minOf(bytes.size, start + size)
                    if (end > start) return AudioData(bytes.copyOfRange(start, end), rate, channels)
                    break
                }
                pos += 8 + size
            }
            AudioData(bytes.copyOfRange(44, bytes.size), rate, channels)
        } catch (_: Exception) {
            null
        }
    }

    private fun generateVoiceoverPcm(ctx: Context, voiceName: String, text: String): ByteArray? {
        if (text.isBlank()) return null
        val keys = ApiKeyManager.getKeys(ctx)
        val prompt = "Read this YouTube story narration with deep, engaging, expressive human emotion and natural pacing. " +
            "Say ONLY the following text: $text"
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                        )
                    )
            )
            .toString().toByteArray()

        for (k in keys) {
            try {
                val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$TTS_MODEL:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", k)
                conn.connectTimeout = 15000
                conn.readTimeout = 50000
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
                if (conn.responseCode in 200..299) {
                    val resp = conn.inputStream.bufferedReader().use { it.readText() }
                    val data = JSONObject(resp)
                        .optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optJSONObject("inlineData")
                        ?.optString("data")
                    if (!data.isNullOrEmpty()) return Base64.decode(data, Base64.DEFAULT)
                } else if (conn.responseCode == 429) {
                    ApiKeyManager.markRateLimited(k, TTS_MODEL)
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int, channels: Int = 1): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
        out.write("RIFF".toByteArray())
        writeIntLE(totalDataLen)
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray())
        writeIntLE(16)
        writeShortLE(1)
        writeShortLE(channels)
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(blockAlign)
        writeShortLE(16)
        out.write("data".toByteArray())
        writeIntLE(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }

    private fun saveDownloadFile(ctx: Context, fileName: String, mime: String, bytes: ByteArray): String {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Nabo_YouTube")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    return "Downloads/Nabo_YouTube/$fileName"
                }
            }
            try {
                @Suppress("DEPRECATION")
                val pubDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Nabo_YouTube")
                if (pubDir.exists() || pubDir.mkdirs()) {
                    val f = File(pubDir, fileName)
                    FileOutputStream(f).use { it.write(bytes) }
                    MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf(mime), null)
                    return "Downloads/Nabo_YouTube/$fileName"
                }
            } catch (_: Exception) {}

            val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir
            val f = File(dir, fileName)
            FileOutputStream(f).use { it.write(bytes) }
            f.absolutePath
        } catch (_: Exception) {
            ""
        }
    }
}