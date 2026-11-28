package com.wakin.myai

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.WebView
import java.io.File
import java.io.FileOutputStream

// ---------------------------------------------------------------
// 1. Writing Styles (Claude-style Custom Styles)
// ---------------------------------------------------------------
object StyleStore {
    private const val PREFS = "myai_styles"
    private const val KEY_ACTIVE = "active_style"
    private const val KEY_CUSTOM = "custom_style"

    val PRESETS = linkedMapOf(
        "Normal" to "",
        "Natural" to "Write in a warm, natural, human-like tone. Avoid robotic phrasing.",
        "Formal" to "Write in a polished, formal, and professional tone suitable for official work.",
        "Concise" to "Be extremely brief, direct, and to the point. No fluff.",
        "Explanatory" to "Explain clearly step-by-step with simple examples so it is easy to understand."
    )

    fun activeName(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ACTIVE, "Normal") ?: "Normal"

    fun setActive(ctx: Context, name: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ACTIVE, name).apply()
    }

    fun setCustom(ctx: Context, instruction: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CUSTOM, instruction)
            .putString(KEY_ACTIVE, "Custom")
            .apply()
    }

    fun activeInstruction(ctx: Context): String {
        val name = activeName(ctx)
        if (name == "Custom") {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CUSTOM, "") ?: ""
        }
        return PRESETS[name] ?: ""
    }
}

// ---------------------------------------------------------------
// 2. Project Knowledge Base (Per-project saved notes/docs)
// ---------------------------------------------------------------
object ProjectKnowledgeStore {
    private const val PREFS = "myai_proj_knowledge"

    fun get(ctx: Context, projectName: String): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("k_$projectName", "") ?: ""

    fun save(ctx: Context, projectName: String, notes: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("k_$projectName", notes.trim())
            .apply()
    }
}

// ---------------------------------------------------------------
// 3. Artifacts (Live Interactive HTML/CSS/JS Preview)
// ---------------------------------------------------------------
object ArtifactHelper {
    @Volatile var lastTitle = "Nabo_Artifact"
    @Volatile var lastHtml = ""

    fun update(title: String, html: String) {
        if (html.isNotBlank()) {
            lastTitle = title.ifBlank { "Nabo_Artifact" }
            lastHtml = html
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun showPreview(ctx: Context, title: String, html: String, onSaved: (String) -> Unit) {
        val webView = WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        }
        AlertDialog.Builder(ctx)
            .setTitle("Artifact: $title")
            .setView(webView)
            .setPositiveButton("Save HTML") { _, _ ->
                val path = saveHtml(ctx, title, html)
                onSaved(path)
            }
            .setNeutralButton("Copy Code") { _, _ ->
                AppHelper.copyToClipboard(ctx, html)
                onSaved("Code copied")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun saveHtml(ctx: Context, rawTitle: String, html: String): String {
        val safe = rawTitle.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "Nabo_App" }.take(28)
        val fileName = "${safe}_${System.currentTimeMillis() % 10000}.html"
        val bytes = html.toByteArray(Charsets.UTF_8)
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/html")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Nabo")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    return "Downloads/Nabo/$fileName"
                }
            }
            val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir
            val f = File(dir, fileName)
            FileOutputStream(f).use { it.write(bytes) }
            f.absolutePath
        } catch (e: Exception) {
            fileName
        }
    }
}

// ---------------------------------------------------------------
// 4. Google Drive Quick Search / Open
// ---------------------------------------------------------------
object DriveHelper {
    fun openDrive(ctx: Context, query: String) {
        val url = if (query.isBlank()) {
            "https://drive.google.com/drive/my-drive"
        } else {
            "https://drive.google.com/drive/search?q=" + Uri.encode(query)
        }
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(i)
    }
}