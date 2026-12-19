package com.wakin.myai

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object YouTubeStudioHelper {

    private const val TTS_MODEL = "gemini-3.1-flash-tts-preview"

    @Volatile private var lastImageError = ""

    data class StudioResult(
        val replyText: String,
        val noteText: String
    )

    private data class AudioData(
        val pcm: ByteArray,
        val sampleRate: Int,
        val channels: Int
    )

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
You are an expert YouTube Growth Strategist & Analytics Auditor helping Wakin grow his YouTube channel fast and reach monetization (1,000 subscribers + 4,000 watch hours or 10M Shorts views) safely.

Target Channel / Video / Question: "${cleanTarget.ifEmpty { "User's current YT Studio screen" }}"
Live Phone Screen Data (if YT Studio is open): "${screenContext.take(700)}"
Live Web Search Data: "${webInfo.take(900)}"

Analyze the available data carefully and write a clear, practical, motivating audit in natural Bangla (no markdown stars * or messy symbols):
1. কোথায় ভুল হচ্ছে (Diagnosis)
2. দ্রুত ভিউ ও সাবস্ক্রাইবার বাড়ানোর ৩টি ফিক্স (Actionable Fixes)
3. পরের ৩টি ভাইরাল ভিডিও আইডিয়া (Next 3 Topics)

Keep it sharp, honest, and directly actionable.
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

        val note = "YT Audit Saved: $path (Canvas-e dekha jabe)"
        return StudioResult(report, note)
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

        lastImageError = ""
        val isShorts = format.lowercase().contains("short") || format.lowercase().contains("reel")
        val aspectHint = if (isShorts) "vertical 9:16 portrait Pixar Disney 3D cartoon animation" else "horizontal 16:9 widescreen Pixar Disney 3D cartoon animation"
        val durationHint = if (isShorts) "45-55 seconds high-retention viral YouTube Shorts cartoon story" else "3-5 minutes viral YouTube cartoon story"

        onProgress?.invoke(6, "YouTube থেকে টপ ৫ ট্রেন্ড রিসার্চ করছি...", 120)
        waitForNetwork(ctx, 6, onProgress)
        val primaryKey = ApiKeyManager.getPrimaryKey(ctx)
        val ytResearch = if (primaryKey.isNotEmpty()) {
            try {
                LiveSearchHelper.search(
                    ctx,
                    primaryKey,
                    "top 5 viral YouTube ${if (isShorts) "Shorts" else "videos"} trending cartoon story hooks about $topic"
                ).take(900)
            } catch (_: Exception) {
                ""
            }
        } else ""

        val pastList = getPastStories(ctx)
        val avoidBlock = if (pastList.isNotEmpty()) {
            "ALREADY CREATED STORIES (STRICTLY DO NOT REPEAT THESE PLOTS, TITLES, OR TWISTS):\n" +
                pastList.joinToString("\n") { "- $it" }
        } else "None yet."

        val prompt = """
You are Nabo's Master Viral YouTube Strategist, Pixar-style 3D Cartoon Director & Growth Hacker.
Topic requested by user: "$topic"
Format: $durationHint
Target Language: $language
Unique Creative Seed: ${System.currentTimeMillis() % 100000}

LIVE YOUTUBE TREND RESEARCH DATA:
${ytResearch.ifBlank { "Use your own deep YouTube viral trend knowledge for this topic." }}

$avoidBlock

YOUR 3-STEP BRAIN MISSION:
1. TOP 5 ANALYSIS: Identify the Top 5 viral YouTube angles for "$topic" and why kids, teens, and general audiences love, like, comment, and subscribe to them.
2. CARTOON CHARACTER BIBLE (CRITICAL): Design 1 to 2 adorable, super-expressive 3D Pixar/Disney/Roblox cartoon characters with FIXED visual traits (exact outfit colors, cute big expressive eyes, vibrant colors). Every single scene prompt MUST look like a real 3D animated cartoon movie frame with the character DOING ACTION (running, jumping, surprised, celebrating) in the EXACT background location mentioned in the narration!
3. ORIGINAL 8-SCENE FAST-CUT CARTOON STORY + GROWTH PLAN: Write a 100% FRESH, super-entertaining story with a 3-second hook, 8 lively action scenes, and a fun comment-triggering subscribe CTA at the end. Also write a smart viral_growth_plan (best Bangladesh upload time, exact pinned comment to boost comments, and retention trick).
- Write top5_analysis, title, hook, script, voiceover, description, music_recommendation, and viral_growth_plan strictly in $language (NO markdown stars *).
- Write character_bible and scene_prompts in simple, vivid English (NO special symbols).

Return ONLY ONE valid JSON object (no markdown, no backticks):
{
  "top5_analysis": "Short crisp numbered 1-5 summary in $language of Top 5 viral YouTube angles",
  "character_bible": "Short fixed English visual description of the 3D cartoon character(s)",
  "title": "High-CTR viral clickable title in $language",
  "hook": "First 3-second strong curiosity hook in $language",
  "script": "8-scene story script [Scene 1]..[Scene 8] with ending comment/subscribe CTA in $language",
  "voiceover": "Clean expressive storytelling narration in $language including hook and subscribe CTA (NO brackets, NO labels, NO emojis, NO stars)",
  "description": "SEO-friendly YouTube description in $language",
  "hashtags": "#shorts #cartoon #viral #story ...",
  "tags": "comma separated 12 high-ranking SEO tags",
  "music_recommendation": "Copyright-free cartoon/story music vibe, 2-3 search keywords for YouTube Shorts Audio Library, volume (12-15%), and 2 sound effects in $language",
  "viral_growth_plan": "Nabo's smart growth advice in $language: best upload time in Bangladesh, exact pinned comment text to spark replies, and 2 tips to get maximum likes and subscribers",
  "scene_prompts": [
    "Scene 1 vivid 3D Pixar cartoon frame showing character in action and exact background ($aspectHint, bright colorful lighting, expressive face, no text)",
    "Scene 2 vivid 3D Pixar cartoon action frame ($aspectHint, no text)",
    "Scene 3 vivid 3D Pixar cartoon action frame ($aspectHint, no text)",
    "Scene 4 vivid 3D Pixar cartoon action frame ($aspectHint, no text)",
    "Scene 5 vivid 3D Pixar cartoon action frame ($aspectHint, no text)",
    "Scene 6 vivid 3D Pixar cartoon action frame ($aspectHint, no text)",
    "Scene 7 vivid 3D Pixar cartoon action frame ($aspectHint, no text)",
    "Scene 8 climax/happy ending 3D Pixar cartoon frame ($aspectHint, no text)"
  ]
}
""".trimIndent()

        onProgress?.invoke(14, "কার্টুন ক্যারেক্টার ও ৮-সিন গল্প লিখছি...", 110)
        var pack: JSONObject? = null
        for (retry in 1..3) {
            waitForNetwork(ctx, 14, onProgress)
            for ((k, model) in ApiKeyManager.getActivePairs(ctx, think = false)) {
                try {
                    val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$model:generateContent")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("x-goog-api-key", k)
                    conn.connectTimeout = 15000
                    conn.readTimeout = 50000
                    conn.doOutput = true

                    val body = JSONObject()
                        .put("generationConfig", JSONObject().put("temperature", 0.85).put("maxOutputTokens", 3200))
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
            try { Thread.sleep(2500L) } catch (_: Exception) {}
        }

        val data = pack ?: return StudioResult("নেটওয়ার্ক বা API সমস্যার কারণে গল্পটা তৈরি করা যায়নি, একটু পর আবার চেষ্টা করো।", "")

        val top5Analysis = data.optString("top5_analysis", "").replace("*", "").trim()
        val charBible = data.optString("character_bible", "").trim()
        val title = data.optString("title", topic).replace("*", "").trim()
        val hook = data.optString("hook", "").replace("*", "").trim()
        savePastStory(ctx, title, hook)

        val script = data.optString("script", "").trim()
        val voiceover = data.optString("voiceover", script).replace("*", "").trim()
        val desc = data.optString("description", "").trim()
        val hashtags = data.optString("hashtags", "").trim()
        val tags = data.optString("tags", "").trim()
        val musicAdvice = data.optString("music_recommendation", "").replace("*", "").trim()
        val growthPlan = data.optString("viral_growth_plan", "").replace("*", "").trim()
        val sceneArr = data.optJSONArray("scene_prompts") ?: JSONArray()

        val safeBase = topic.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "YT_Story" }.take(20)
        val stamp = (System.currentTimeMillis() % 10000).toString()

        onProgress?.invoke(20, "স্ক্রিপ্ট ও ভাইরাল প্ল্যান সেভ করছি...", 100)
        val fullDoc = buildString {
            if (top5Analysis.isNotEmpty()) append("YOUTUBE TOP 5 TREND ANALYSIS:\n").append(top5Analysis).append("\n\n")
            if (charBible.isNotEmpty()) append("CARTOON CHARACTER BIBLE:\n").append(charBible).append("\n\n")
            append("TITLE:\n").append(title).append("\n\n")
            append("3-SECOND HOOK:\n").append(hook).append("\n\n")
            append("8-SCENE STORY SCRIPT:\n").append(script).append("\n\n")
            append("VOICEOVER TEXT:\n").append(voiceover).append("\n\n")
            if (growthPlan.isNotEmpty()) append("VIRAL GROWTH PLAN:\n").append(growthPlan).append("\n\n")
            append("VIRAL MUSIC & SOUND RECOMMENDATION:\n").append(musicAdvice).append("\n\n")
            append("DESCRIPTION:\n").append(desc).append("\n\n")
            append("HASHTAGS:\n").append(hashtags).append("\n\n")
            append("TAGS:\n").append(tags).append("\n")
        }
        val scriptPath = saveDownloadFile(ctx, "${safeBase}_Script_$stamp.txt", "text/plain", fullDoc.toByteArray(Charsets.UTF_8))
        CanvasHelper.update("YT_$safeBase", fullDoc)

        // ধাপ ৩: ১০০% গ্যারান্টিড ভয়েসওভার (Gemini TTS -> ব্যাকআপ ফোনের নিজস্ব Bangla TTS)
        onProgress?.invoke(26, "ভয়েসওভার অডিও বানাচ্ছি...", 92)
        waitForNetwork(ctx, 26, onProgress)
        val voiceName = ctx.getSharedPreferences("myai", Context.MODE_PRIVATE).getString("voice", "Aoede") ?: "Aoede"
        val geminiPcm = generateVoiceoverPcm(ctx, voiceName, voiceover.take(1200))
        val audioData: AudioData? = if (geminiPcm != null && geminiPcm.size > 1000) {
            AudioData(geminiPcm, 24000, 1)
        } else {
            onProgress?.invoke(28, "ব্যাকআপ বাংলা ভয়েস তৈরি করছি...", 88)
            generateOfflineTtsAudio(ctx, voiceover.take(1200), language)
        }

        val audioPath = if (audioData != null) {
            val wav = pcmToWav(audioData.pcm, audioData.sampleRate, audioData.channels)
            saveDownloadFile(ctx, "${safeBase}_Voice_$stamp.wav", "audio/wav", wav)
        } else ""

        // ধাপ ৪: সব ৮টি 3D কার্টুন সিন ছবি একসাথে (Parallel) AI Horde থেকে তৈরি
        val allPrompts = ArrayList<String>()
        val maxScenes = minOf(sceneArr.length(), 8)
        for (i in 0 until maxScenes) {
            val sp = sceneArr.optString(i, "").trim()
            if (sp.isNotEmpty()) {
                val combined = if (charBible.isNotEmpty()) "$sp, $charBible" else sp
                allPrompts.add(combined)
            }
        }
        if (allPrompts.isEmpty()) {
            allPrompts.add("$topic colorful 3D Pixar cartoon character funny scene")
            allPrompts.add("$topic colorful 3D Pixar cartoon character action scene")
            allPrompts.add("$topic colorful 3D Pixar cartoon character happy ending")
        }

        val generatedList = generateAllImagesParallel(
            ctx = ctx,
            prompts = allPrompts,
            isShorts = isShorts,
            fileBase = "${safeBase}_$stamp",
            onProgress = onProgress
        )

        val sceneBitmaps = ArrayList<Bitmap>()
        var aiImgCount = 0
        for ((idx, bmp) in generatedList.withIndex()) {
            if (bmp != null) {
                aiImgCount++
                sceneBitmaps.add(bmp)
            }
        }
        // কোনো সিন মিস হলে আগের আসল AI ছবি রিইউজ করবে, আর একদমই না পেলে রঙিন কার্টুন কার্ড
        if (sceneBitmaps.isEmpty()) {
            for (i in 0 until allPrompts.size) {
                sceneBitmaps.add(createStylizedCharacterScene(isShorts, i))
            }
        }

        // ধাপ ৫: স্মুথ ফেড + মোশন + ভয়েস + হলুদ ক্যাপশনসহ MP4 রেন্ডার
        onProgress?.invoke(88, "প্রো-কার্টুন MP4 বানাচ্ছি...", 6)
        val videoPath = VideoMakerHelper.createMp4(
            ctx = ctx,
            bitmaps = sceneBitmaps,
            pcmAudio = audioData?.pcm,
            captionText = voiceover,
            isShorts = isShorts,
            fileNameBase = "${safeBase}_$stamp",
            sampleRate = audioData?.sampleRate ?: 24000,
            channelCount = audioData?.channels ?: 1,
            onProgress = onProgress
        )

        onProgress?.invoke(99, "সব ফাইল গুছিয়ে নিচ্ছি...", 1)

        val summaryReply = buildString {
            append("ইউটিউব টপ ৫ অ্যানালাইসিস + 3D কার্টুন ক্যারেক্টার ও ভয়েসসহ তোমার ভিডিও রেডি!\n\n")
            if (top5Analysis.isNotEmpty()) append("টপ ৫ অ্যানালাইসিস:\n$top5Analysis\n\n")
            append("টাইটেল: $title\n\n")
            append("হুক: $hook\n\n")
            if (videoPath.isNotEmpty()) {
                append("রেডি MP4 ভিডিও (ওয়াটারমার্ক-ফ্রি + ভয়েস + ক্যাপশনসহ): $videoPath\n")
            }
            append("স্ক্রিপ্ট ও SEO: $scriptPath\n")
            if (audioPath.isNotEmpty()) append("ভয়েসওভার অডিও: $audioPath\n")
            append("ছবি: $aiImgCount টি আসল 3D কার্টুন ছবি তৈরি হয়েছে।\n")
            if (aiImgCount == 0 && lastImageError.isNotEmpty()) {
                append("(AI ইমেজ নোট: $lastImageError)\n")
            }
            append("\n")
            if (growthPlan.isNotEmpty()) {
                append("লাইক, কমেন্ট ও সাবস্ক্রাইবার বাড়ানোর নাবোর প্ল্যান:\n$growthPlan\n\n")
            }
            if (musicAdvice.isNotEmpty()) {
                append("ভাইরাল হওয়ার জন্য যে মিউজিক/সাউন্ড দেবে:\n$musicAdvice\n\n")
            }
            append("টিপ: ভিডিওটা সরাসরি YouTube Shorts-এ আপলোড করার সময় Add Sound থেকে কপিরাইট-ফ্রি মিউজিক ১২-১৫% ভলিউমে বসিয়ে দাও!")
        }

        val note = if (videoPath.isNotEmpty()) "MP4 Ready ($aiImgCount AI imgs): $videoPath" else "YT Pack Ready"
        return StudioResult(summaryReply, note)
    }

    // একসাথে সব সিন AI Horde-এ সাবমিট করে Parallel ডাউনলোড
    private fun generateAllImagesParallel(
        ctx: Context,
        prompts: List<String>,
        isShorts: Boolean,
        fileBase: String,
        onProgress: ((Int, String, Int) -> Unit)?
    ): List<Bitmap?> {
        val total = prompts.size
        val results = arrayOfNulls<Bitmap>(total)
        val jobIds = arrayOfNulls<String>(total)
        val cleanPrompts = prompts.map { p ->
            p.replace(Regex("[^a-zA-Z0-9 ,.-]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(210)
                .ifBlank { "cute 3D Pixar cartoon character colorful adventure scene, bright lighting" }
        }

        // ১) সবগুলো জব একসাথে সাবমিট
        onProgress?.invoke(34, "$total টি 3D কার্টুন সিন রিকোয়েস্ট পাঠাচ্ছি...", 95)
        for (i in 0 until total) {
            jobIds[i] = submitAiHordeJob(cleanPrompts[i], isShorts)
            try { Thread.sleep(350L) } catch (_: Exception) {}
        }

        // ২) সব জব একসাথে পোল করা (সর্বোচ্চ ২.৫ মিনিট)
        var doneCount = 0
        for (round in 1..30) {
            if (doneCount >= total) break
            var pendingJobs = 0
            for (i in 0 until total) {
                val jid = jobIds[i] ?: continue
                if (results[i] != null) continue
                pendingJobs++
                val bmp = checkAiHordeJob(jid)
                if (bmp != null) {
                    results[i] = bmp
                    jobIds[i] = null
                    doneCount++
                    savePictureToGallery(ctx, bmp, "${fileBase}_$i.jpg")
                    val pct = 38 + ((doneCount * 46) / total)
                    onProgress?.invoke(pct, "3D কার্টুন ছবি রেডি: $doneCount/$total", ((total - doneCount) * 8).coerceAtLeast(8))
                }
            }
            if (pendingJobs == 0) break
            try { Thread.sleep(5000L) } catch (_: Exception) { break }
        }

        // ৩) যেগুলো বাকি থাকবে সেগুলোর জন্য ফ্রি Pollinations ব্যাকআপ
        val w = if (isShorts) 576 else 1024
        val h = if (isShorts) 1024 else 576
        for (i in 0 until total) {
            if (results[i] != null) continue
            try {
                val encoded = URLEncoder.encode(cleanPrompts[i], "UTF-8").replace("+", "%20")
                val seed = (System.currentTimeMillis() % 99999).toInt() + i
                val url = URL("https", "image.pollinations.ai", "/prompt/$encoded?width=$w&height=$h&nologo=true&seed=$seed")
                val bytes = downloadBytesSafe(url.toString())
                if (bytes != null && bytes.size > 2000) {
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        results[i] = bmp
                        savePictureToGallery(ctx, bmp, "${fileBase}_$i.jpg")
                    }
                }
            } catch (_: Exception) {}
        }

        return results.toList()
    }

    private fun submitAiHordeJob(prompt: String, isShorts: Boolean): String? {
        return try {
            val w = if (isShorts) 512 else 768
            val h = if (isShorts) 768 else 512
            val reqBody = JSONObject()
                .put("prompt", "$prompt, Pixar Disney 3D cartoon animation style, vibrant colors, cute expressive character, high quality")
                .put("nsfw", false)
                .put("censor_nsfw", true)
                .put("r2", true)
                .put(
                    "params",
                    JSONObject()
                        .put("width", w)
                        .put("height", h)
                        .put("steps", 18)
                        .put("n", 1)
                )

            val postUrl = URL("https", "aihorde.net", "/api/v2/generate/async")
            val postConn = postUrl.openConnection() as HttpURLConnection
            postConn.requestMethod = "POST"
            postConn.setRequestProperty("Content-Type", "application/json")
            postConn.setRequestProperty("apikey", "0000000000")
            postConn.setRequestProperty("Client-Agent", "NaboApp:1.0:wakin")
            postConn.connectTimeout = 15000
            postConn.readTimeout = 20000
            postConn.doOutput = true
            postConn.outputStream.use { it.write(reqBody.toString().toByteArray()) }

            if (postConn.responseCode in 200..299) {
                val postResp = postConn.inputStream.bufferedReader().use { it.readText() }
                JSONObject(postResp).optString("id", "").trim().ifEmpty { null }
            } else {
                lastImageError = "Horde HTTP ${postConn.responseCode}"
                null
            }
        } catch (e: Exception) {
            lastImageError = "Horde: ${e.javaClass.simpleName}"
            null
        }
    }

    private fun checkAiHordeJob(jobId: String): Bitmap? {
        return try {
            val stUrl = URL("https", "aihorde.net", "/api/v2/generate/status/$jobId")
            val stConn = stUrl.openConnection() as HttpURLConnection
            stConn.requestMethod = "GET"
            stConn.setRequestProperty("Client-Agent", "NaboApp:1.0:wakin")
            stConn.connectTimeout = 10000
            stConn.readTimeout = 15000
            if (stConn.responseCode in 200..299) {
                val stResp = stConn.inputStream.bufferedReader().use { it.readText() }
                val stJson = JSONObject(stResp)
                if (stJson.optBoolean("done", false)) {
                    val gens = stJson.optJSONArray("generations")
                    val imgData = gens?.optJSONObject(0)?.optString("img", "") ?: ""
                    if (imgData.isNotEmpty()) {
                        val imgBytes = if (imgData.startsWith("http")) {
                            downloadBytesSafe(imgData)
                        } else {
                            Base64.decode(imgData, Base64.DEFAULT)
                        }
                        if (imgBytes != null && imgBytes.size > 1000) {
                            return BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.size)
                        }
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    // ব্যাকআপ ভয়েস: Android Native TextToSpeech দিয়ে WAV অডিও তৈরি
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
                    if (end > start) {
                        return AudioData(bytes.copyOfRange(start, end), rate, channels)
                    }
                    break
                }
                pos += 8 + size
            }
            AudioData(bytes.copyOfRange(44, bytes.size), rate, channels)
        } catch (_: Exception) {
            null
        }
    }

    private fun downloadBytesSafe(startUrl: String): ByteArray? {
        var current = startUrl.trim()
        for (hop in 0..4) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            conn.connectTimeout = 20000
            conn.readTimeout = 45000
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: return null
                current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
                conn.disconnect()
                continue
            }
            if (code in 200..299) {
                return conn.inputStream.use { it.readBytes() }
            }
            return null
        }
        return null
    }

    private fun createStylizedCharacterScene(isShorts: Boolean, sceneIdx: Int): Bitmap {
        val w = if (isShorts) 720 else 1280
        val h = if (isShorts) 1280 else 720
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val bgPairs = listOf(
            intArrayOf(Color.parseColor("#0EA5E9"), Color.parseColor("#1E3A8A")),
            intArrayOf(Color.parseColor("#F97316"), Color.parseColor("#7C2D12")),
            intArrayOf(Color.parseColor("#10B981"), Color.parseColor("#064E3B")),
            intArrayOf(Color.parseColor("#EC4899"), Color.parseColor("#581C87")),
            intArrayOf(Color.parseColor("#EAB308"), Color.parseColor("#713F12")),
            intArrayOf(Color.parseColor("#8B5CF6"), Color.parseColor("#312E81")),
            intArrayOf(Color.parseColor("#EF4444"), Color.parseColor("#7F1D1D")),
            intArrayOf(Color.parseColor("#14B8A6"), Color.parseColor("#134E4A"))
        )
        val pair = bgPairs[sceneIdx % bgPairs.size]
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), pair[0], pair[1], Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33000000") }
        c.drawRect(0f, h * 0.68f, w.toFloat(), h.toFloat(), groundPaint)

        val cx = w * 0.5f
        val cy = h * 0.44f
        val skin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FACC15") }
        val shirt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2563EB") }
        val pants = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#16A34A") }
        val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#111827") }

        c.drawRoundRect(RectF(cx - 58f, cy - 170f, cx + 58f, cy - 60f), 26f, 26f, skin)
        c.drawCircle(cx - 22f, cy - 122f, 9f, dark)
        c.drawCircle(cx + 22f, cy - 122f, 9f, dark)
        c.drawRoundRect(RectF(cx - 24f, cy - 92f, cx + 24f, cy - 82f), 6f, 6f, dark)
        c.drawRoundRect(RectF(cx - 72f, cy - 52f, cx + 72f, cy + 98f), 18f, 18f, shirt)
        c.drawRoundRect(RectF(cx - 126f, cy - 48f, cx - 80f, cy + 80f), 16f, 16f, skin)
        c.drawRoundRect(RectF(cx + 80f, cy - 48f, cx + 126f, cy + 80f), 16f, 16f, skin)
        c.drawRoundRect(RectF(cx - 68f, cy + 106f, cx - 6f, cy + 246f), 14f, 14f, pants)
        c.drawRoundRect(RectF(cx + 6f, cy + 106f, cx + 68f, cy + 246f), 14f, 14f, pants)

        return bmp
    }

    private fun savePictureToGallery(ctx: Context, bmp: Bitmap, fileName: String) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Nabo")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use {
                        bmp.compress(Bitmap.CompressFormat.JPEG, 90, it)
                    }
                    return
                }
            }
            @Suppress("DEPRECATION")
            val pubDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Nabo")
            if (pubDir.exists() || pubDir.mkdirs()) {
                val f = File(pubDir, fileName)
                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf("image/jpeg"), null)
            }
        } catch (_: Exception) {}
    }

    private fun generateVoiceoverPcm(ctx: Context, voiceName: String, text: String): ByteArray? {
        if (text.isBlank()) return null
        val keys = ApiKeyManager.getKeys(ctx)
        val prompt = "Read this YouTube story narration with expressive, engaging, lively human storytelling emotion and natural pacing. " +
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