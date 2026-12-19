package com.wakin.myai

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object YouTubeStudioHelper {

    private const val TTS_MODEL = "gemini-3.1-flash-tts-preview"
    private val IMAGE_MODELS = listOf(
        "gemini-2.5-flash-image",
        "gemini-2.0-flash-exp-image-generation"
    )

    @Volatile private var lastImageError = ""

    data class StudioResult(
        val replyText: String,
        val noteText: String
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
        val aspectHint = if (isShorts) "vertical 9:16 portrait 3D animation" else "horizontal 16:9 widescreen 3D animation"
        val durationHint = if (isShorts) "45-55 seconds high-retention viral YouTube Shorts / Reel" else "3-5 minutes high-retention viral YouTube video"

        // ধাপ ১: ইউটিউব থেকে টপ ৫ ট্রেন্ড রিসার্চ
        onProgress?.invoke(6, "YouTube থেকে টপ ৫ ট্রেন্ড রিসার্চ করছি...", 75)
        waitForNetwork(ctx, 6, onProgress)
        val primaryKey = ApiKeyManager.getPrimaryKey(ctx)
        val ytResearch = if (primaryKey.isNotEmpty()) {
            try {
                LiveSearchHelper.search(
                    ctx,
                    primaryKey,
                    "top 5 viral YouTube ${if (isShorts) "Shorts" else "videos"} trending story hooks about $topic"
                ).take(1000)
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
You are Nabo's Master Viral YouTube Strategist, Character Designer & 3D Animation Director.
Topic requested by user: "$topic"
Format: $durationHint
Target Language: $language
Unique Creative Seed: ${System.currentTimeMillis() % 100000}

LIVE YOUTUBE TREND RESEARCH DATA:
${ytResearch.ifBlank { "Use your own deep YouTube viral trend knowledge for this topic." }}

$avoidBlock

YOUR 3-STEP BRAIN MISSION:
1. TOP 5 ANALYSIS: Identify the Top 5 viral YouTube angles for "$topic" and why viewers love/like/comment/subscribe.
2. CHARACTER BIBLE (CRITICAL): Design 1 to 2 distinct, memorable main characters with FIXED visual traits (exact outfit colors, hairstyle/hat, accessories, Roblox blocky 3D / Pixar 3D style). Every single scene prompt MUST use these EXACT characters so they look consistent across the entire video!
3. ORIGINAL 8-SCENE FAST-CUT STORY + MOTION PROMPTS: Write a 100% FRESH, thrilling/funny/emotional original story with a 3-second hook, 8 fast-cut visual scenes, and a comment-triggering subscribe CTA at the end. Also write ready-to-use Kling/Veo/Hailuo video animation motion prompts!
- Write top5_analysis, title, hook, script, voiceover, description, and music_recommendation strictly in $language (NO markdown stars *).
- Write character_bible, character_sheet_prompt, scene_prompts, and video_motion_prompts in clear vivid English.

Return ONLY ONE valid JSON object (no markdown, no backticks):
{
  "top5_analysis": "Short crisp numbered 1-5 summary in $language of Top 5 viral YouTube angles",
  "character_bible": "Exact fixed English visual description of the main character(s) (style, outfit, colors, face, props)",
  "character_sheet_prompt": "Character reference turnaround sheet showing the exact main character(s) clearly on a clean studio background, $aspectHint, ultra detailed 3D render, no text",
  "title": "High-CTR viral clickable title in $language",
  "hook": "First 3-second strong curiosity hook in $language",
  "script": "8-scene story script [Scene 1]..[Scene 8] with ending comment/subscribe CTA in $language",
  "voiceover": "Clean expressive storytelling narration in $language including hook and subscribe CTA (NO brackets, NO labels, NO emojis, NO stars)",
  "description": "SEO-friendly YouTube description in $language",
  "hashtags": "#shorts #viral #story ...",
  "tags": "comma separated 12 high-ranking SEO tags",
  "music_recommendation": "Copyright-free music vibe, 2-3 search keywords for YouTube Create / Audio Library, volume (12-15%), and 2 sound effects in $language",
  "scene_prompts": [
    "Scene 1 English image prompt featuring the EXACT character(s) from character_bible ($aspectHint, dramatic lighting, vibrant 3D, no text)",
    "Scene 2 English image prompt ($aspectHint, no text)",
    "Scene 3 English image prompt ($aspectHint, no text)",
    "Scene 4 English image prompt ($aspectHint, no text)",
    "Scene 5 English image prompt ($aspectHint, no text)",
    "Scene 6 English image prompt ($aspectHint, no text)",
    "Scene 7 English image prompt ($aspectHint, no text)",
    "Scene 8 climax/ending English image prompt ($aspectHint, no text)"
  ],
  "video_motion_prompts": [
    "Shot 1 Kling/Veo/Hailuo motion prompt: camera movement + character action",
    "Shot 2 motion prompt",
    "Shot 3 motion prompt",
    "Shot 4 motion prompt",
    "Shot 5 motion prompt",
    "Shot 6 motion prompt",
    "Shot 7 motion prompt",
    "Shot 8 motion prompt"
  ]
}
""".trimIndent()

        // ধাপ ২: Character Bible + ৮-সিন গল্প তৈরি
        onProgress?.invoke(14, "ক্যারেক্টার ও ৮-সিন গল্প তৈরি করছি...", 66)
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
        val charSheetPrompt = data.optString("character_sheet_prompt", "").trim()
        val title = data.optString("title", topic).replace("*", "").trim()
        val hook = data.optString("hook", "").replace("*", "").trim()
        savePastStory(ctx, title, hook)

        val script = data.optString("script", "").trim()
        val voiceover = data.optString("voiceover", script).replace("*", "").trim()
        val desc = data.optString("description", "").trim()
        val hashtags = data.optString("hashtags", "").trim()
        val tags = data.optString("tags", "").trim()
        val musicAdvice = data.optString("music_recommendation", "").replace("*", "").trim()
        val sceneArr = data.optJSONArray("scene_prompts") ?: JSONArray()
        val motionArr = data.optJSONArray("video_motion_prompts") ?: JSONArray()

        val safeBase = topic.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "YT_Story" }.take(20)
        val stamp = (System.currentTimeMillis() % 10000).toString()

        onProgress?.invoke(22, "স্ক্রিপ্ট ও অ্যানিমেশন প্রম্পট সেভ করছি...", 56)
        val fullDoc = buildString {
            if (top5Analysis.isNotEmpty()) append("YOUTUBE TOP 5 TREND ANALYSIS:\n").append(top5Analysis).append("\n\n")
            if (charBible.isNotEmpty()) append("CHARACTER BIBLE (CONSISTENT LOOK):\n").append(charBible).append("\n\n")
            append("TITLE:\n").append(title).append("\n\n")
            append("3-SECOND HOOK:\n").append(hook).append("\n\n")
            append("8-SCENE STORY SCRIPT:\n").append(script).append("\n\n")
            append("VOICEOVER TEXT:\n").append(voiceover).append("\n\n")
            if (motionArr.length() > 0) {
                append("KLING / VEO / HAILUO ANIMATION PROMPTS (STEP 3):\n")
                for (i in 0 until motionArr.length()) {
                    append("${i + 1}. ").append(motionArr.optString(i)).append("\n")
                }
                append("\n")
            }
            append("VIRAL MUSIC & SOUND RECOMMENDATION:\n").append(musicAdvice).append("\n\n")
            append("DESCRIPTION:\n").append(desc).append("\n\n")
            append("HASHTAGS:\n").append(hashtags).append("\n\n")
            append("TAGS:\n").append(tags).append("\n")
        }
        val scriptPath = saveDownloadFile(ctx, "${safeBase}_Script_$stamp.txt", "text/plain", fullDoc.toByteArray(Charsets.UTF_8))
        CanvasHelper.update("YT_$safeBase", fullDoc)

        // ধাপ ৩: ভয়েসওভার অডিও তৈরি
        onProgress?.invoke(30, "ভয়েসওভার অডিও বানাচ্ছি...", 48)
        waitForNetwork(ctx, 30, onProgress)
        val voiceName = ctx.getSharedPreferences("myai", Context.MODE_PRIVATE).getString("voice", "Aoede") ?: "Aoede"
        val pcm = generateVoiceoverPcm(ctx, voiceName, voiceover.take(1200))
        val audioPath = if (pcm != null) {
            val wav = pcmToWav(pcm, 24000)
            saveDownloadFile(ctx, "${safeBase}_Voice_$stamp.wav", "audio/wav", wav)
        } else ""

        // ধাপ ৪: Character Reference Sheet + ৮টি ক্যারেক্টার-কনসিস্টেন্ট সিন ছবি তৈরি
        val allPrompts = ArrayList<Pair<String, String>>()
        if (charSheetPrompt.isNotEmpty()) {
            allPrompts.add("ক্যারেক্টার শিট" to "$charSheetPrompt. Characters: $charBible")
        }
        val maxScenes = minOf(sceneArr.length(), 8)
        for (i in 0 until maxScenes) {
            val sp = sceneArr.optString(i, "").trim()
            if (sp.isNotEmpty()) {
                val combined = if (charBible.isNotEmpty()) "$sp. Consistent character appearance: $charBible" else sp
                allPrompts.add("সিন ${i + 1}" to combined)
            }
        }
        if (allPrompts.isEmpty()) {
            allPrompts.add("সিন 1" to "$topic colorful 3D character cinematic scene $aspectHint")
            allPrompts.add("সিন 2" to "$topic exciting 3D character action climax $aspectHint")
        }

        val sceneBitmaps = ArrayList<Bitmap>()
        var imgCount = 0
        val totalImgs = allPrompts.size.coerceAtLeast(1)
        for ((idx, item) in allPrompts.withIndex()) {
            val pct = 38 + ((idx * 48) / totalImgs)
            val eta = ((totalImgs - idx) * 5 + 6).coerceAtLeast(6)
            onProgress?.invoke(pct, "${item.first} বানাচ্ছি...", eta)
            waitForNetwork(ctx, pct, onProgress)
            val bmp = generateImageSmart(ctx, item.second, isShorts, "${safeBase}_${stamp}_$idx")
            if (bmp != null) {
                imgCount++
                if (item.first != "ক্যারেক্টার শিট" || totalImgs == 1) {
                    sceneBitmaps.add(bmp)
                }
            }
        }

        if (sceneBitmaps.isEmpty()) {
            sceneBitmaps.add(createFallbackCard(isShorts))
        }

        // ধাপ ৫: ৮-সিন প্রো-মোশন + হলুদ ক্যাপশনসহ ওয়াটারমার্ক-ফ্রি MP4 ভিডিও রেন্ডার
        onProgress?.invoke(88, "প্রো-ক্যাপশনসহ MP4 বানাচ্ছি...", 6)
        val videoPath = VideoMakerHelper.createMp4(
            ctx = ctx,
            bitmaps = sceneBitmaps,
            pcmAudio = pcm,
            captionText = voiceover,
            isShorts = isShorts,
            fileNameBase = "${safeBase}_$stamp",
            onProgress = onProgress
        )

        onProgress?.invoke(99, "সব ফাইল গুছিয়ে নিচ্ছি...", 1)

        val summaryReply = buildString {
            append("ইউটিউব টপ ৫ অ্যানালাইসিস + ফিক্সড ক্যারেক্টার দিয়ে তোমার প্রো শর্টস ভিডিও রেডি!\n\n")
            if (top5Analysis.isNotEmpty()) append("টপ ৫ অ্যানালাইসিস:\n$top5Analysis\n\n")
            append("টাইটেল: $title\n\n")
            append("হুক: $hook\n\n")
            if (videoPath.isNotEmpty()) {
                append("রেডি MP4 ভিডিও (ওয়াটারমার্ক-ফ্রি + ক্যাপশনসহ): $videoPath\n")
            }
            append("স্ক্রিপ্ট + Kling/Veo অ্যানিমেশন প্রম্পট: $scriptPath\n")
            if (audioPath.isNotEmpty()) append("ভয়েসওভার অডিও: $audioPath\n")
            append("ছবি ও ক্যারেক্টার শিট: $imgCount টি ছবি Pictures/Nabo ফোল্ডারে সেভ হয়েছে।\n")
            if (imgCount == 0 && lastImageError.isNotEmpty()) {
                append("(ছবি না আসার কারণ: $lastImageError)\n")
            }
            append("\n")
            if (musicAdvice.isNotEmpty()) {
                append("ভাইরাল হওয়ার জন্য যে মিউজিক/সাউন্ড দেবে:\n$musicAdvice\n\n")
            }
            append("টিপ: গ্যালারি (Movies/Nabo) থেকে MP4 নিয়ে YouTube Create-এ হালকা মিউজিক দিয়ে আপলোড করো, অথবা ফুল 3D অ্যানিমেশনের জন্য Pictures/Nabo-র ক্যারেক্টার শিট + স্ক্রিপ্টের Motion Prompts Kling/Hailuo-তে দাও!")
        }

        val note = if (videoPath.isNotEmpty()) "MP4 Ready ($imgCount imgs): $videoPath" else "YT Pack Ready ($imgCount imgs)"
        return StudioResult(summaryReply, note)
    }

    // ১) সরাসরি Gemini Image API (সব Key ঘুরে), ২) না হলে ফ্রি Pollinations AI
    private fun generateImageSmart(
        ctx: Context,
        prompt: String,
        isShorts: Boolean,
        fileBase: String
    ): Bitmap? {
        val keys = ApiKeyManager.getKeys(ctx)
        for (model in IMAGE_MODELS) {
            for (k in keys) {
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
                        .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                        .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("IMAGE").put("TEXT")))
                    conn.outputStream.use { it.write(body.toString().toByteArray()) }

                    val code = conn.responseCode
                    if (code in 200..299) {
                        val resp = conn.inputStream.bufferedReader().use { it.readText() }
                        val parts = JSONObject(resp)
                            .optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                val p = parts.getJSONObject(i)
                                val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data")
                                val b64 = inline?.optString("data", "") ?: ""
                                if (b64.isNotEmpty()) {
                                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                    if (bmp != null) {
                                        savePictureToGallery(ctx, bmp, "${fileBase}.jpg")
                                        return bmp
                                    }
                                }
                            }
                        }
                    } else {
                        if (code == 429) ApiKeyManager.markRateLimited(k, model)
                        lastImageError = "Gemini $model HTTP $code"
                        NaboDiagnostics.logError(ctx, "YTImage", lastImageError)
                    }
                } catch (e: Exception) {
                    lastImageError = "${model}: ${e.javaClass.simpleName}"
                }
            }
        }

        // ব্যাকআপ: ফ্রি Pollinations AI
        val w = if (isShorts) 720 else 1280
        val h = if (isShorts) 1280 else 720
        val encoded = try { URLEncoder.encode(prompt.take(300), "UTF-8").replace("+", "%20") } catch (_: Exception) { "3d%20character%20story" }
        val seed = (System.currentTimeMillis() % 99999).toInt()
        for (attempt in 1..2) {
            try {
                val url = URL("[https://image.pollinations.ai/prompt/$encoded?width=$w&height=$h&nologo=true&seed=$](https://image.pollinations.ai/prompt/$encoded?width=$w&height=$h&nologo=true&seed=$){seed + attempt}")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                conn.connectTimeout = 20000
                conn.readTimeout = 45000
                val code = conn.responseCode
                if (code in 200..299) {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        savePictureToGallery(ctx, bmp, "${fileBase}.jpg")
                        return bmp
                    }
                } else {
                    lastImageError = "Pollinations HTTP $code"
                }
            } catch (e: Exception) {
                lastImageError = "Pollinations: ${e.javaClass.simpleName}"
            }
            try { Thread.sleep(1500L) } catch (_: Exception) {}
        }
        return null
    }

    private fun createFallbackCard(isShorts: Boolean): Bitmap {
        val w = if (isShorts) 720 else 1280
        val h = if (isShorts) 1280 else 720
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                Color.parseColor("#1E1B4B"), Color.parseColor("#3B0764"),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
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

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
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
        writeShortLE(1)
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(2)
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