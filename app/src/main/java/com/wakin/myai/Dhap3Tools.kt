package com.wakin.myai

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.CalendarContract
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

// ---------------------------------------------------------------
// 1. Live Google Search (Gemini Search Grounding)
// ---------------------------------------------------------------
object LiveSearchHelper {
    private val SEARCH_MODELS = listOf(
        "gemini-2.5-flash",
        "gemini-3.5-flash-lite",
        "gemini-3.1-flash-lite"
    )

    fun search(key: String, query: String): String {
        for (model in SEARCH_MODELS) {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.connectTimeout = 15000
                conn.readTimeout = 35000
                conn.doOutput = true

                val prompt = "Search Google and answer concisely in 2-3 simple Bangla sentences (no markdown or stars): $query"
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
                    if (t.isNotEmpty()) sb.append(t).append(" ")
                }
                val ans = sb.toString().replace("*", "").trim()
                if (ans.isNotEmpty()) return ans
            } catch (e: Exception) {
            }
        }
        return ""
    }
}

// ---------------------------------------------------------------
// 2. Image Generation & Gallery-te Save
// ---------------------------------------------------------------
object ImageGenHelper {
    class ImgResult(val bitmap: Bitmap, val savedName: String)

    private val IMG_MODELS = listOf(
        "gemini-2.5-flash-image",
        "gemini-2.0-flash-exp-image-generation"
    )

    fun generate(ctx: Context, key: String, prompt: String): ImgResult? {
        for (model in IMG_MODELS) {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.connectTimeout = 20000
                conn.readTimeout = 60000
                conn.doOutput = true

                val body = JSONObject()
                    .put(
                        "contents",
                        JSONArray().put(
                            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                        )
                    )
                    .put(
                        "generationConfig",
                        JSONObject().put("responseModalities", JSONArray().put("IMAGE").put("TEXT"))
                    )
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                if (conn.responseCode !in 200..299) continue
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val parts = JSONObject(resp)
                    .optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                for (i in 0 until parts.length()) {
                    val inline = parts.getJSONObject(i).optJSONObject("inlineData")
                        ?: parts.getJSONObject(i).optJSONObject("inline_data")
                    val b64 = inline?.optString("data")
                    if (!b64.isNullOrEmpty()) {
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                        val name = saveToGallery(ctx, bmp)
                        return ImgResult(bmp, name)
                    }
                }
            } catch (e: Exception) {
            }
        }
        return null
    }

    private fun saveToGallery(ctx: Context, bmp: Bitmap): String {
        val fileName = "Nabo_${System.currentTimeMillis()}.png"
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Nabo")
                }
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                return "Pictures/Nabo/$fileName"
            }
        } catch (e: Exception) {
        }
        return fileName
    }
}

// ---------------------------------------------------------------
// 3. PDF / TXT File Banano (Downloads/Nabo folder-e save kore)
// ---------------------------------------------------------------
object FileGenHelper {
    fun createFile(ctx: Context, rawTitle: String, content: String, format: String): String {
        val safeTitle = rawTitle.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "Nabo_Doc" }.take(30)
        val isPdf = format.lowercase() == "pdf"
        val ext = if (isPdf) "pdf" else "txt"
        val mime = if (isPdf) "application/pdf" else "text/plain"
        val fileName = "${safeTitle}_${System.currentTimeMillis() \% 10000}.$ext"

        val bytes = if (isPdf) buildPdfBytes(rawTitle, content) else content.toByteArray(Charsets.UTF_8)

        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Nabo")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    "Downloads/Nabo/$fileName"
                } else {
                    saveFallback(ctx, fileName, bytes)
                }
            } else {
                saveFallback(ctx, fileName, bytes)
            }
        } catch (e: Exception) {
            saveFallback(ctx, fileName, bytes)
        }
    }

    private fun saveFallback(ctx: Context, fileName: String, bytes: ByteArray): String {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir
        val f = File(dir, fileName)
        FileOutputStream(f).use { it.write(bytes) }
        return f.absolutePath
    }

    private fun buildPdfBytes(title: String, bodyText: String): ByteArray {
        val doc = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val margin = 45
        val contentWidth = pageWidth - margin * 2

        val titlePaint = TextPaint().apply {
            color = Color.rgb(25, 45, 85)
            textSize = 18f
            isFakeBoldText = true
            isAntiAlias = true
        }
        val bodyPaint = TextPaint().apply {
            color = Color.BLACK
            textSize = 12f
            isAntiAlias = true
        }

        val fullText = if (title.isNotBlank()) "$title\n\n$bodyText" else bodyText
        val layout = StaticLayout.Builder.obtain(fullText, 0, fullText.length, bodyPaint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(4f, 1.15f)
            .build()

        var pageNum = 1
        var lineIdx = 0
        val usableHeight = pageHeight - margin * 2

        while (lineIdx < layout.lineCount) {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum++).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            var y = margin.toFloat()
            if (pageNum == 2 && title.isNotBlank()) {
                canvas.drawText(title, margin.toFloat(), y + 16f, titlePaint)
                y += 34f
            }

            while (lineIdx < layout.lineCount) {
                val lineHeight = (layout.getLineBottom(lineIdx) - layout.getLineTop(lineIdx)).toFloat()
                if (y + lineHeight > margin + usableHeight && y > margin + 40) break
                val start = layout.getLineStart(lineIdx)
                val end = layout.getLineEnd(lineIdx)
                val lineStr = fullText.substring(start, end).trimEnd('\n')
                canvas.drawText(lineStr, margin.toFloat(), y + bodyPaint.textSize, bodyPaint)
                y += lineHeight
                lineIdx++
            }
            doc.finishPage(page)
        }

        val out = java.io.ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }
}

// ---------------------------------------------------------------
// 4. Google Apps Integration (Calendar, Gmail, Maps)
// ---------------------------------------------------------------
object GoogleAppsHelper {
    fun addCalendarEvent(ctx: Context, title: String, hour: Int, minute: Int, daysFromNow: Int) {
        val cal = Calendar.getInstance().apply {
            if (daysFromNow > 0) add(Calendar.DAY_OF_YEAR, daysFromNow)
            if (hour in 0..23) {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, if (minute in 0..59) minute else 0)
            }
        }
        val i = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, cal.timeInMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, cal.timeInMillis + 3600_000L)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(i)
    }

    fun composeEmail(ctx: Context, to: String, subject: String, body: String) {
        val i = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:" + Uri.encode(to))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(i)
    }

    fun openMaps(ctx: Context, destination: String, navigate: Boolean) {
        val uri = if (navigate) {
            Uri.parse("google.navigation:q=" + Uri.encode(destination))
        } else {
            Uri.parse("geo:0,0?q=" + Uri.encode(destination))
        }
        val i = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(i)
        } catch (e: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=" + Uri.encode(destination)))
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(fallback)
        }
    }
}