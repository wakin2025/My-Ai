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

    private fun isCartoonStoryRequest(topic: String): Boolean {
        val t = topic.lowercase()
        val keywords = listOf(
            "3d", "2d", "cartoon", "কার্টুন", "plotagon", "mjoc", "prisma",
            "funny", "comedy", "ফানি", "কমেডি", "হাসির", "roblox", "রুবলক্স", "গল্প"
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
            arr.put("${title.take(60)} — ${hook.take(60)}")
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
            } catch (_: Exception) { "" }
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
        val mode = if (isCartoonStoryRequest(topic)) Nabo2DCartoonEngine.StyleMode.CARTOON_2D else Nabo2DCartoonEngine.StyleMode.STICK
        val durationHint = if (isShorts) "35-45 seconds high-retention viral YouTube Short" else "2-3 minutes viral YouTube video"

        onProgress?.invoke(8, "YouTube টপ ৫ ট্রেন্ড রিসার্চ করছি...", 28)
        waitForNetwork(ctx, 8, onProgress)
        val primaryKey = ApiKeyManager.getPrimaryKey(ctx)
        val ytResearch = if (primaryKey.isNotEmpty()) {
            try {
                LiveSearchHelper.search(ctx, primaryKey, "top 5 viral YouTube Shorts animation story hooks about $topic").take(800)
            } catch (_: Exception) { "" }
        } else ""

        val pastList = getPastStories(ctx)
        val avoidBlock = if (pastList.isNotEmpty()) {
            "ALREADY CREATED (DO NOT REPEAT):\n" + pastList.joinToString("\n") { "- $it" }
        } else "None yet."

        val prompt = """
You are Nabo's Viral 2D Animation Director & YouTube Growth Hacker.
Topic: "$topic"
Mode: ${mode.name}
Format: $durationHint
Target Language: $language
Unique Seed: ${System.currentTimeMillis() % 100000}

LIVE YOUTUBE TREND DATA:
${ytResearch.ifBlank { "Use your deep viral YouTube psychology & storytelling knowledge." }}

$avoidBlock

Write top5_analysis, title, hook, voiceover, description, music_recommendation, and viral_growth_plan strictly in $language (NO markdown stars *).
For scenes_2d: 4 to 6 scenes with title, durationSec, action (WALK, RUN, JUMP, WAVE, CHEER, PUSH_BOULDER, SCALE_BALANCE, BATTERY_CHARGE, VS_COMPARE, LIGHTBULB_IDEA, CLOCK_TIME, CROWN_WIN), expression (HAPPY, ANGRY, SHOCKED, LAUGH), theme (FOREST, MOUNTAIN, CITY, ARENA), leftLabel, rightLabel, shirtHex, hatHex.

Return ONLY ONE valid JSON object (no markdown, no backticks):
{
  "top5_analysis": "Crisp numbered 1-5 summary in $language",
  "title": "High-CTR viral title in $language",
  "hook": "First 3-second scroll-stopping hook in $language",
  "voiceover": "Clean expressive narration in $language including hook and ending comment/subscribe CTA (NO brackets, NO emojis, NO stars)",
  "description": "SEO-friendly YouTube description in $language",
  "hashtags": "#shorts #2danimation #viral #story",
  "tags": "comma separated 12 SEO tags",
  "music_recommendation": "Copyright-free background music vibe, Add Sound keywords, and volume (12-15%) in $language",
  "viral_growth_plan": "Best Bangladesh upload time, pinned comment, and 2 tips for likes & subscribers in $language",
  "scenes_2d": [
    {"title": "Scene 1", "durationSec": 5.5, "action": "WALK", "expression": "HAPPY", "theme": "FOREST", "leftLabel": "LAZY", "rightLabel": "FOCUSED", "shirtHex": "#2563EB", "hatHex": "#EF4444"}
  ]
}
""".trimIndent()

        onProgress?.invoke(18, "2D অ্যানিমেশন স্ক্রিপ্ট তৈরি করছি...", 22)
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
                        .put("generationConfig", JSONObject().put("temperature", 0.82).put("maxOutputTokens", 3000))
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
        val desc = data.optString("description", "").trim()
        val hashtags = data.optString("hashtags", "").trim()
        val tags = data.optString("tags", "").trim()
        val musicAdvice = data.optString("music_recommendation", "").replace("*", "").trim()
        val growthPlan = data.optString("viral_growth_plan", "").replace("*", "").trim()

        val scenes2D = parseScenes2D(data.optJSONArray("scenes_2d"), mode)

        val safeBase = topic.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "YT_2D" }.take(20)
        val stamp = (System.currentTimeMillis() % 10000).toString()

        onProgress?.invoke(26, "স্ক্রিপ্ট ও ভাইরাল প্ল্যান সেভ করছি...", 16)
        val fullDoc = buildString {
            if (top5Analysis.isNotEmpty()) append("YOUTUBE TOP 5 ANALYSIS:\n").append(top5Analysis).append("\n\n")
            append("TITLE:\n").append(title).append("\n\n")
            append("HOOK:\n").append(hook).append("\n\n")
            append("VOICEOVER:\n").append(voiceover).append("\n\n")
            if (growthPlan.isNotEmpty()) append("VIRAL GROWTH PLAN:\n").append(growthPlan).append("\n\n")
            append("MUSIC RECOMMENDATION:\n").append(musicAdvice).append("\n\n")
            append("DESCRIPTION:\n").append(desc).append("\n\n")
            append("HASHTAGS:\n").append(hashtags).append("\n\n")
            append("TAGS:\n").append(tags).append("\n")
        }
        val scriptPath = saveDownloadFile(ctx, "${safeBase}_Script_$stamp.txt", "text/plain", fullDoc.toByteArray(Charsets.UTF_8))
        CanvasHelper.update("YT_$safeBase", fullDoc)

        onProgress?.invoke(34, "ভয়েসওভার অডিও বানাচ্ছি...", 13)
        waitForNetwork(ctx, 34, onProgress)
        val voiceName = ctx.getSharedPreferences("myai", Context.MODE_PRIVATE).getString("voice", "Aoede") ?: "Aoede"
        val geminiPcm = generateVoiceoverPcm(ctx, voiceName, voiceover.take(1200))
        val audioData: AudioData? = if (geminiPcm != null && geminiPcm.size > 1000) {
            AudioData(geminiPcm, 24000, 1)
        } else {
            onProgress?.invoke(38, "ব্যাকআপ বাংলা ভয়েস তৈরি করছি...", 11)
            generateOfflineTtsAudio(ctx, voiceover.take(1200), language)
        }

        val audioPath = if (audioData != null) {
            val wav = pcmToWav(audioData.pcm, audioData.sampleRate, audioData.channels)
            saveDownloadFile(ctx, "${safeBase}_Voice_$stamp.wav", "audio/wav", wav)
        } else ""

        onProgress?.invoke(44, "Nabo 2D Engine দিয়ে ভিডিও রেন্ডার করছি...", 9)
        val videoPath = Nabo2DCartoonEngine.renderMp4(
            ctx = ctx,
            mode = mode,
            scenes = scenes2D,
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
            append("Nabo 2D Engine (${mode.name}) দিয়ে তোমার ভিডিও + ভয়েসওভার + ক্যাপশন রেডি!\n\n")
            if (top5Analysis.isNotEmpty()) append("টপ ৫ অ্যানালাইসিস:\n$top5Analysis\n\n")
            append("টাইটেল: $title\n\n")
            append("হুক: $hook\n\n")
            if (videoPath.isNotEmpty()) append("রেডি 2D MP4 ভিডিও (০% ওয়াটারমার্ক): $videoPath\n")
            append("স্ক্রিপ্ট ও SEO: $scriptPath\n")
            if (audioPath.isNotEmpty()) append("ভয়েসওভার অডিও: $audioPath\n\n")
            if (growthPlan.isNotEmpty()) append("লাইক, কমেন্ট ও সাবস্ক্রাইবার বাড়ানোর প্ল্যান:\n$growthPlan\n\n")
            if (musicAdvice.isNotEmpty()) append("ভাইরাল মিউজিক সাজেশন:\n$musicAdvice\n\n")
            append("টিপ: Movies/Nabo থেকে MP4 নিয়ে YouTube Shorts-এ আপলোড করার সময় Add Sound থেকে ব্যাকগ্রাউন্ড মিউজিক ১২-১৫% ভলিউমে বসিয়ে দাও!")
        }

        return StudioResult(summaryReply, "Nabo 2D Ready: $videoPath")
    }

    private fun parseScenes2D(arr: JSONArray?, mode: Nabo2DCartoonEngine.StyleMode): List<Nabo2DCartoonEngine.Scene2D> {
        if (arr == null || arr.length() == 0) return Nabo2DCartoonEngine.defaultScenes(mode)
        val out = ArrayList<Nabo2DCartoonEngine.Scene2D>()
        for (i in 0 until minOf(arr.length(), 6)) {
            val obj = arr.optJSONObject(i) ?: continue
            out.add(
                Nabo2DCartoonEngine.Scene2D(
                    title = obj.optString("title", "Scene ${i + 1}").trim(),
                    durationSec = obj.optDouble("durationSec", 5.5).toFloat().coerceIn(3.5f, 10.0f),
                    action = obj.optString("action", "WALK").uppercase(),
                    expression = obj.optString("expression", "HAPPY").uppercase(),
                    theme = obj.optString("theme", "FOREST").uppercase(),
                    leftLabel = obj.optString("leftLabel", "LAZY").trim(),
                    rightLabel = obj.optString("rightLabel", "FOCUSED").trim(),
                    shirtColor = parseColorSafe(obj.optString("shirtHex", "#2563EB"), Color.parseColor("#2563EB")),
                    hatColor = parseColorSafe(obj.optString("hatHex", "#EF4444"), Color.parseColor("#EF4444"))
                )
            )
        }
        return if (out.isEmpty()) Nabo2DCartoonEngine.defaultScenes(mode) else out
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(if (hex.startsWith("#")) hex else "#$hex")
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