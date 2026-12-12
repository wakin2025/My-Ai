package com.wakin.myai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// ---------------------------------------------------------------
// 1. Deep Research (Web Search + Full Structured Report)
// ---------------------------------------------------------------
object DeepResearchHelper {
    fun research(ctx: Context, key: String, topic: String): String {
        for (model in ModelManager.getModels(ctx, think = true)) {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.connectTimeout = 20000
                conn.readTimeout = 55000
                conn.doOutput = true

                val prompt = "Do deep web research on this topic and write a clear, well-structured report in Bangla " +
                    "(with headings: মূল বিষয়, গুরুত্বপূর্ণ তথ্য, বিস্তারিত, উপসংহার). Topic: $topic"
                val body = JSONObject()
                    .put(
                        "contents",
                        JSONArray().put(
                            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                        )
                    )
                    .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))

                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                if (conn.responseCode !in 200..299) continue
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val parts = JSONObject(resp)
                    .optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                val sb = StringBuilder()
                for (i in 0 until parts.length()) {
                    val t = parts.getJSONObject(i).optString("text", "")
                    if (t.isNotEmpty()) sb.append(t).append("\n")
                }
                val ans = sb.toString().trim()
                if (ans.isNotEmpty()) {
                    ModelManager.markWorking(ctx, model, think = true)
                    return ans
                }
            } catch (e: Exception) {
            }
        }
        return ""
    }
}

// ---------------------------------------------------------------
// 2. Projects & Custom Persona Store
// ---------------------------------------------------------------
object ProjectStore {
    private const val PREFS = "myai_projects"
    private const val KEY_ACTIVE = "active"
    private const val KEY_CUSTOM = "custom_list"

    private val DEFAULTS = linkedMapOf(
        "General" to "",
        "Study" to "You are a patient Bangla & English tutor. Explain concepts step-by-step with easy examples.",
        "Coding" to "You are an expert Android/Kotlin & software engineer. Give clean, bug-free code and short explanations.",
        "Office" to "You are a formal professional assistant for office work, emails, reports, and tender checklists."
    )

    fun activeName(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ACTIVE, "General") ?: "General"

    fun setActive(ctx: Context, name: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ACTIVE, name).apply()
    }

    fun allProjects(ctx: Context): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        map.putAll(DEFAULTS)
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CUSTOM, "{}") ?: "{}"
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k, "")
            }
        } catch (e: Exception) {
        }
        return map
    }

    fun addCustom(ctx: Context, name: String, instruction: String) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CUSTOM, "{}") ?: "{}"
        val obj = try { JSONObject(raw) } catch (e: Exception) { JSONObject() }
        obj.put(name, instruction)
        prefs.edit().putString(KEY_CUSTOM, obj.toString()).putString(KEY_ACTIVE, name).apply()
    }

    fun activeInstruction(ctx: Context): String {
        val name = activeName(ctx)
        return allProjects(ctx)[name] ?: ""
    }
}

// ---------------------------------------------------------------
// 3. Canvas Workspace State (Last long text/code)
// ---------------------------------------------------------------
object CanvasHelper {
    @Volatile var lastTitle = "Nabo_Workspace"
    @Volatile var lastContent = ""

    fun update(title: String, content: String) {
        if (content.isNotBlank()) {
            lastTitle = title.ifBlank { "Nabo_Workspace" }
            lastContent = content
        }
    }
}