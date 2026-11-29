package com.wakin.myai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

object LifetimeChatStore {

    data class ChatMeta(val id: String, val title: String, val updatedAt: Long)

    private fun storeFile(ctx: Context): File = File(ctx.filesDir, "nabo_lifetime_chats.json")

    private fun readRoot(ctx: Context): JSONObject {
        val f = storeFile(ctx)
        if (!f.exists()) return JSONObject().put("activeId", "").put("chats", JSONArray())
        return try {
            JSONObject(f.readText())
        } catch (e: Exception) {
            JSONObject().put("activeId", "").put("chats", JSONArray())
        }
    }

    private fun writeRoot(ctx: Context, root: JSONObject) {
        try {
            storeFile(ctx).writeText(root.toString())
        } catch (_: Exception) {}
    }

    fun getActiveId(ctx: Context): String {
        val root = readRoot(ctx)
        val id = root.optString("activeId", "")
        if (id.isNotEmpty()) return id
        return createNewChat(ctx)
    }

    fun setActiveId(ctx: Context, id: String) {
        val root = readRoot(ctx)
        root.put("activeId", id)
        writeRoot(ctx, root)
    }

    fun createNewChat(ctx: Context): String {
        val root = readRoot(ctx)
        val chats = root.optJSONArray("chats") ?: JSONArray()
        val id = "chat_" + System.currentTimeMillis()
        val obj = JSONObject()
            .put("id", id)
            .put("title", "New Chat")
            .put("updatedAt", System.currentTimeMillis())
            .put("ui", JSONArray())
            .put("api", JSONArray())
        chats.put(obj)
        root.put("chats", chats)
        root.put("activeId", id)
        writeRoot(ctx, root)
        return id
    }

    fun listChats(ctx: Context, query: String = ""): List<ChatMeta> {
        val q = query.trim().lowercase(Locale.ROOT)
        val chats = readRoot(ctx).optJSONArray("chats") ?: return emptyList()
        val out = ArrayList<ChatMeta>()
        for (i in 0 until chats.length()) {
            val c = chats.optJSONObject(i) ?: continue
            val id = c.optString("id")
            val title = c.optString("title", "New Chat")
            val updated = c.optLong("updatedAt", 0L)
            if (q.isEmpty() || title.lowercase(Locale.ROOT).contains(q) || c.optJSONArray("ui").toString().lowercase(Locale.ROOT).contains(q)) {
                out.add(ChatMeta(id, title, updated))
            }
        }
        return out.sortedByDescending { it.updatedAt }
    }

    fun loadUi(ctx: Context, chatId: String): ArrayList<ChatHistoryStore.UiMsg> {
        val out = ArrayList<ChatHistoryStore.UiMsg>()
        val chats = readRoot(ctx).optJSONArray("chats") ?: return out
        for (i in 0 until chats.length()) {
            val c = chats.optJSONObject(i) ?: continue
            if (c.optString("id") == chatId) {
                val arr = c.optJSONArray("ui") ?: break
                for (j in 0 until arr.length()) {
                    val m = arr.optJSONObject(j) ?: continue
                    out.add(ChatHistoryStore.UiMsg(m.optString("r"), m.optString("t")))
                }
                break
            }
        }
        return out
    }

    fun loadApi(ctx: Context, chatId: String): JSONArray {
        val chats = readRoot(ctx).optJSONArray("chats") ?: return JSONArray()
        for (i in 0 until chats.length()) {
            val c = chats.optJSONObject(i) ?: continue
            if (c.optString("id") == chatId) {
                return c.optJSONArray("api") ?: JSONArray()
            }
        }
        return JSONArray()
    }

    fun saveChat(ctx: Context, chatId: String, ui: List<ChatHistoryStore.UiMsg>, api: JSONArray) {
        val root = readRoot(ctx)
        val chats = root.optJSONArray("chats") ?: JSONArray()

        val uiArr = JSONArray()
        var autoTitle = "New Chat"
        for (m in ui) {
            uiArr.put(JSONObject().put("r", m.role).put("t", m.text))
            if (autoTitle == "New Chat" && m.role == "user" && m.text.isNotBlank()) {
                autoTitle = m.text.replace("\n", " ").trim().take(36)
            }
        }

        val cleanApi = JSONArray()
        for (i in 0 until api.length()) {
            val msg = api.optJSONObject(i) ?: continue
            val parts = msg.optJSONArray("parts") ?: continue
            val newParts = JSONArray()
            for (j in 0 until parts.length()) {
                val p = parts.optJSONObject(j) ?: continue
                if (p.has("text")) newParts.put(JSONObject().put("text", p.optString("text")))
            }
            if (newParts.length() > 0) {
                cleanApi.put(JSONObject().put("role", msg.optString("role")).put("parts", newParts))
            }
        }

        var found = false
        for (i in 0 until chats.length()) {
            val c = chats.optJSONObject(i) ?: continue
            if (c.optString("id") == chatId) {
                val curTitle = c.optString("title", "New Chat")
                if (curTitle == "New Chat" && autoTitle != "New Chat") c.put("title", autoTitle)
                c.put("updatedAt", System.currentTimeMillis())
                c.put("ui", uiArr)
                c.put("api", cleanApi)
                found = true
                break
            }
        }
        if (!found) {
            chats.put(
                JSONObject()
                    .put("id", chatId)
                    .put("title", autoTitle)
                    .put("updatedAt", System.currentTimeMillis())
                    .put("ui", uiArr)
                    .put("api", cleanApi)
            )
        }
        root.put("chats", chats)
        root.put("activeId", chatId)
        writeRoot(ctx, root)
    }

    fun deleteChat(ctx: Context, chatId: String) {
        val root = readRoot(ctx)
        val chats = root.optJSONArray("chats") ?: return
        val kept = JSONArray()
        for (i in 0 until chats.length()) {
            val c = chats.optJSONObject(i) ?: continue
            if (c.optString("id") != chatId) kept.put(c)
        }
        root.put("chats", kept)
        if (root.optString("activeId") == chatId) {
            root.put("activeId", if (kept.length() > 0) kept.getJSONObject(kept.length() - 1).optString("id") else "")
        }
        writeRoot(ctx, root)
    }

    fun buildRecallContext(ctx: Context, currentChatId: String, userQuery: String): String {
        val chats = readRoot(ctx).optJSONArray("chats") ?: return ""
        val words = userQuery.lowercase(Locale.ROOT)
            .split(Regex("[\\s,?!.।]+"))
            .filter { it.length >= 3 }
            .distinct()

        val matched = ArrayList<String>()
        val recentOther = ArrayList<String>()

        for (i in chats.length() - 1 downTo 0) {
            val c = chats.optJSONObject(i) ?: continue
            if (c.optString("id") == currentChatId) continue
            val title = c.optString("title", "")
            val ui = c.optJSONArray("ui") ?: continue
            for (j in ui.length() - 1 downTo 0) {
                val m = ui.optJSONObject(j) ?: continue
                val role = m.optString("r")
                if (role != "user" && role != "ai") continue
                val txt = m.optString("t").trim()
                if (txt.isEmpty()) continue
                val low = txt.lowercase(Locale.ROOT)
                if (words.isNotEmpty() && words.any { low.contains(it) }) {
                    matched.add("[$title] $role:${txt.take(140)}")
                    if (matched.size >= 8) break
                } else if (recentOther.size < 4 && role == "user") {
                    recentOther.add("[$title] user:${txt.take(100)}")
                }
            }
            if (matched.size >= 8) break
        }

        val combined = (matched + recentOther).distinct().joinToString(" | ")
        return combined.take(1600)
    }
}