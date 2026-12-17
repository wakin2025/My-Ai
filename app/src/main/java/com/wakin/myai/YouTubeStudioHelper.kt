package com.wakin.myai

import android.content.ContentValues
import android.content.Context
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

object YouTubeStudioHelper {

    private const val TTS_MODEL = "gemini-3.1-flash-tts-preview"

    data class StudioResult(
        val replyText: String,
        val noteText: String
    )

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

        // চ্যানেলের নাম বা লিংক দিলে গুগল থেকে লাইভ ডেটা খুঁজবে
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
1. কোথায় ভুল হচ্ছে (Diagnosis): টাইটেল, থাম্বনেইল (CTR), প্রথম ৩ সেকেন্ডের হুক, বা রিটেনশনে ঠিক কী সমস্যা আছে।
2. দ্রুত ভিউ ও সাবস্ক্রাইবার বাড়ানোর ৩টি ফিক্স (Actionable Fixes): এখনই কোন ৩টি পরিবর্তন করলে ভিউ বাড়বে।
3. পরের ৩টি ভাইরাল ভিডিও আইডিয়া (Next 3 Topics): এই চ্যানেলের জন্য সেরা ৩টি টপিক ও ক্লিকেবল টাইটেল, যেগুলো দিয়ে পরের ভিডিও বানালে দ্রুত গ্রো করবে।

Keep it sharp, honest, and directly actionable. End by asking which of the 3 topics Wakin wants Nabo to turn into a full video pack right now.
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
        language: String = "Bangla"
    ): StudioResult {
        val pairs = ApiKeyManager.getActivePairs(ctx, think = false)
        if (pairs.isEmpty()) {
            return StudioResult("আগে Settings থেকে Gemini API Key সেভ করো।", "")
        }

        val isShorts = format.lowercase().contains("short") || format.lowercase().contains("reel")
        val aspectHint = if (isShorts) "vertical 9:16 portrait cinematic" else "horizontal 16:9 widescreen cinematic"
        val durationHint = if (isShorts) "45-55 seconds YouTube Shorts" else "3-5 minutes YouTube video"

        val prompt = """
You are an expert viral YouTube Content Director.
Create a complete, high-retention, monetization-safe original $durationHint pack on the topic: "$topic" in $language.

Return ONLY ONE valid JSON object (no markdown, no backticks) with these exact keys:
{
  "title": "Catchy clickable YouTube title in $language",
  "hook": "First 3-second strong curiosity hook in $language",
  "script": "Full engaging script with [Scene 1], [Scene 2], [Scene 3], [Scene 4] markers in $language",
  "voiceover": "Clean narration-only text in $language (NO brackets, NO scene labels, NO emojis, NO stars — ready for TTS reading)",
  "description": "SEO-friendly YouTube description in $language",
  "hashtags": "#shorts #viral ...",
  "tags": "comma separated 12 SEO tags",
  "thumbnail_prompt": "Detailed English image prompt for a high-CTR eye-catching YouTube thumbnail ($aspectHint, dramatic lighting, vibrant, no messy text)",
  "scene_prompts": [
    "Detailed English image prompt for Scene 1 ($aspectHint, ultra detailed, cinematic)",
    "Detailed English image prompt for Scene 2 ($aspectHint, ultra detailed, cinematic)",
    "Detailed English image prompt for Scene 3 ($aspectHint, ultra detailed, cinematic)",
    "Detailed English image prompt for Scene 4 ($aspectHint, ultra detailed, cinematic)"
  ]
}
""".trimIndent()

        var pack: JSONObject? = null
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
                    .put("generationConfig", JSONObject().put("temperature", 0.75).put("maxOutputTokens", 2048))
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

        val data = pack ?: return StudioResult("এখন ইউটিউব প্যাকটা তৈরি করা যায়নি, একটু পর আবার চেষ্টা করো।", "")

        val title = data.optString("title", topic).trim()
        val hook = data.optString("hook", "").trim()
        val script = data.optString("script", "").trim()
        val voiceover = data.optString("voiceover", script).replace("*", "").trim()
        val desc = data.optString("description", "").trim()
        val hashtags = data.optString("hashtags", "").trim()
        val tags = data.optString("tags", "").trim()
        val thumbPrompt = data.optString("thumbnail_prompt", "").trim()
        val sceneArr = data.optJSONArray("scene_prompts") ?: JSONArray()

        val safeBase = topic.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "YT_Video" }.take(24)
        val stamp = (System.currentTimeMillis() % 10000).toString()

        val fullDoc = buildString {
            append("TITLE:\n").append(title).append("\n\n")
            append("3-SECOND HOOK:\n").append(hook).append("\n\n")
            append("SCRIPT:\n").append(script).append("\n\n")
            append("VOICEOVER TEXT:\n").append(voiceover).append("\n\n")
            append("DESCRIPTION:\n").append(desc).append("\n\n")
            append("HASHTAGS:\n").append(hashtags).append("\n\n")
            append("TAGS:\n").append(tags).append("\n")
        }
        val scriptPath = saveDownloadFile(ctx, "${safeBase}_Script_$stamp.txt", "text/plain", fullDoc.toByteArray(Charsets.UTF_8))
        CanvasHelper.update("YT_$safeBase", fullDoc)

        val voiceName = ctx.getSharedPreferences("myai", Context.MODE_PRIVATE).getString("voice", "Aoede") ?: "Aoede"
        val pcm = generateVoiceoverPcm(ctx, voiceName, voiceover.take(1200))
        val audioPath = if (pcm != null) {
            val wav = pcmToWav(pcm, 24000)
            saveDownloadFile(ctx, "${safeBase}_Voice_$stamp.wav", "audio/wav", wav)
        } else ""

        val primaryKey = ApiKeyManager.getPrimaryKey(ctx)
        var imgCount = 0
        if (primaryKey.isNotEmpty()) {
            if (thumbPrompt.isNotEmpty()) {
                if (ImageGenHelper.generate(ctx, primaryKey, thumbPrompt) != null) imgCount++
            }
            val maxScenes = minOf(sceneArr.length(), 4)
            for (i in 0 until maxScenes) {
                val sp = sceneArr.optString(i, "").trim()
                if (sp.isNotEmpty()) {
                    if (ImageGenHelper.generate(ctx, primaryKey, sp) != null) imgCount++
                }
            }
        }

        val summaryReply = buildString {
            append("তোমার ইউটিউব ভিডিও প্যাক রেডি!\n\n")
            append("টাইটেল: $title\n\n")
            append("হুক: $hook\n\n")
            append("স্ক্রিপ্ট ও SEO: $scriptPath\n")
            if (audioPath.isNotEmpty()) append("ভয়েসওভার অডিও: $audioPath\n")
            else append("ভয়েসওভার: তৈরি করা যায়নি (স্ক্রিপ্ট সেভ আছে)\n")
            append("ছবি ও থাম্বনেইল: $imgCount টি ছবি Pictures/Nabo ফোল্ডারে সেভ হয়েছে।\n\n")
            append("এখন CapCut বা InShot-এ অডিও আর ছবিগুলো বসিয়ে এডিট করলেই ভিডিও রেডি!")
        }

        val note = "YT Studio Ready | Script + ${if (audioPath.isNotEmpty()) "WAV Voice + " else ""}$imgCount Images (Canvas-e edit kora jabe)"
        return StudioResult(summaryReply, note)
    }

    private fun generateVoiceoverPcm(ctx: Context, voiceName: String, text: String): ByteArray? {
        if (text.isBlank()) return null
        val keys = ApiKeyManager.getKeys(ctx)
        val prompt = "Read this YouTube narration with energetic, engaging, clear, human storytelling emotion and natural pacing. " +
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
            val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir
            val f = File(dir, fileName)
            FileOutputStream(f).use { it.write(bytes) }
            f.absolutePath
        } catch (_: Exception) {
            ""
        }
    }
}