package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.concurrent.thread

object NaboAgent {

    private val handler = Handler(Looper.getMainLooper())
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    @Volatile var running = false
    @Volatile private var currentGoal = ""
    @Volatile private var stepCount = 0
    @Volatile private var appCtx: Context? = null
    @Volatile private var lastApiError = ""

    private const val MAX_STEPS = 18
    private val stepHistory = ArrayList<String>()

    // লাইভ ফ্লোটিং স্ট্যাটাস পিল
    private var pillView: View? = null
    private var pillText: TextView? = null
    private var pillWm: WindowManager? = null

    private data class UiElement(
        val id: Int,
        val role: String,
        val label: String,
        val bounds: Rect,
        val node: AccessibilityNodeInfo
    )

    fun start(ctx: Context, goal: String) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return
        appCtx = ctx.applicationContext
        currentGoal = cleanGoal
        stepCount = 0
        lastApiError = ""
        stepHistory.clear()
        running = true
        handler.removeCallbacksAndMessages(null)
        showStatusPill("Thinking: ${cleanGoal.take(32)}...")
        logNote("Agent Started: $cleanGoal")
        handler.postDelayed({ runNextStep() }, 450L)
    }

    fun stop(reason: String = "Stopped by user") {
        if (!running) {
            removeStatusPill()
            return
        }
        running = false
        handler.removeCallbacksAndMessages(null)
        removeStatusPill()
        showToast("Nabo: $reason")
        logNote("Agent Finished: $reason")
    }

    private fun runNextStep() {
        if (!running) return
        val ctx = appCtx ?: run { stop("No context"); return }
        val service = WaSendService.instance
        if (service == null) {
            stop("Accessibility (MyAI) chalu nai! Settings theke ON koro.")
            return
        }

        if (stepCount >= MAX_STEPS) {
            stop("Max steps reached")
            return
        }
        stepCount++

        val root = service.rootInActiveWindow
        if (root == null) {
            handler.postDelayed({ runNextStep() }, 650L)
            return
        }

        val currentPkg = root.packageName?.toString() ?: "unknown"
        val elements = collectInteractiveElements(root)

        // ১) হাইব্রিড ফাস্ট-পাথ: স্ক্রিনে Skip Ad দেখলেই ০ সেকেন্ডে লোকালি কেটে দেবে
        val fastAd = findInstantAdSkip(elements)
        if (fastAd != null) {
            updateStatusPill("Skipping Ad...")
            clickOrTap(service, fastAd.node, fastAd.bounds)
            stepHistory.add("Step $stepCount [fast_skip_ad]: Skipped '${fastAd.label}'")
            handler.postDelayed({ runNextStep() }, 700L)
            return
        }

        val dm = service.resources.displayMetrics
        val uiDump = buildUiDump(currentPkg, dm.widthPixels, dm.heightPixels, elements)

        val apiKey = ctx.getSharedPreferences("myai", Context.MODE_PRIVATE)
            .getString("key", "")?.trim() ?: ""
        if (apiKey.isEmpty()) {
            stop("API Key nai")
            return
        }

        updateStatusPill("Step $stepCount: Seeing screen...")

        // ২) স্ক্রিনশট ভিশন (Android 11+ এ ছবি তুলে AI-কে দেখাবে, নাহলে টেক্সট-অনলি চলবে)
        captureCompactScreenshot(service) { b64Image ->
            if (!running) return@captureCompactScreenshot
            updateStatusPill("Step $stepCount: Thinking...")
            thread {
                val decision = askBrain(apiKey, currentGoal, stepCount, uiDump, stepHistory, b64Image)
                handler.post {
                    if (!running) return@post
                    if (decision == null) {
                        val err = lastApiError.ifEmpty { "AI response error" }
                        logNote("Agent Step $stepCount Error:$err")
                        if (stepCount >= 3) {
                            stop("AI Error: $err")
                            return@post
                        }
                        handler.postDelayed({ runNextStep() }, 1200L)
                        return@post
                    }
                    executeDecision(ctx, service, elements, decision)
                }
            }
        }
    }

    private fun findInstantAdSkip(elements: List<UiElement>): UiElement? {
        for (e in elements) {
            if (e.role != "button") continue
            val low = e.label.trim().lowercase(Locale.ROOT)
            if (low == "skip" || low == "skip ad" || low == "skip ads" ||
                low.startsWith("skip ad") || low == "close ad" || low == "বিজ্ঞাপন এড়িয়ে যান"
            ) {
                return e
            }
        }
        return null
    }

    private fun captureCompactScreenshot(service: AccessibilityService, onDone: (String?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onDone(null)
            return
        }
        var replied = false
        val timeoutTask = Runnable {
            if (!replied) {
                replied = true
                onDone(null)
            }
        }
        handler.postDelayed(timeoutTask, 1400L)

        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        var encoded: String? = null
                        try {
                            val hb = screenshot.hardwareBuffer
                            val cs = screenshot.colorSpace
                            try {
                                val hwBmp = Bitmap.wrapHardwareBuffer(hb, cs)
                                if (hwBmp != null) {
                                    val soft = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                                    hwBmp.recycle()
                                    if (soft != null) {
                                        val targetW = 420
                                        val scale = targetW.toFloat() / soft.width.toFloat()
                                        val targetH = maxOf(1, (soft.height * scale).toInt())
                                        val scaled = Bitmap.createScaledBitmap(soft, targetW, targetH, true)
                                        soft.recycle()
                                        val baos = ByteArrayOutputStream()
                                        scaled.compress(Bitmap.CompressFormat.JPEG, 58, baos)
                                        scaled.recycle()
                                        encoded = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                                    }
                                }
                            } finally {
                                hb.close()
                            }
                        } catch (_: Exception) {}

                        handler.post {
                            handler.removeCallbacks(timeoutTask)
                            if (!replied) {
                                replied = true
                                onDone(encoded)
                            }
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        handler.post {
                            handler.removeCallbacks(timeoutTask)
                            if (!replied) {
                                replied = true
                                onDone(null)
                            }
                        }
                    }
                }
            )
        } catch (_: Exception) {
            handler.removeCallbacks(timeoutTask)
            if (!replied) {
                replied = true
                onDone(null)
            }
        }
    }

    private fun executeDecision(
        ctx: Context,
        service: AccessibilityService,
        elements: List<UiElement>,
        obj: JSONObject
    ) {
        val thought = obj.optString("thought", "").trim()
        val action = obj.optString("action", "").trim().lowercase(Locale.ROOT)
        stepHistory.add("Step $stepCount [$action]:$thought")
        if (stepHistory.size > 10) stepHistory.removeAt(0)

        if (thought.isNotEmpty()) {
            updateStatusPill(thought.take(42))
        }

        var nextDelay = 800L

        when (action) {
            "done" -> {
                val msg = obj.optString("message", "Task complete!")
                stop(msg)
                return
            }

            "open_app" -> {
                val appName = obj.optString("app", "").trim()
                if (appName.isNotEmpty()) {
                    val opened = AppHelper.openApp(ctx, listOf(appName))
                    if (opened == null) {
                        stepHistory.add("Note: App '$appName' not found")
                    }
                }
                nextDelay = 1250L
            }

            "click" -> {
                val id = obj.optInt("id", -1)
                val target = elements.firstOrNull { it.id == id }
                if (target != null) {
                    clickOrTap(service, target.node, target.bounds)
                } else {
                    stepHistory.add("Note: Element #$id not found on screen")
                }
                nextDelay = 850L
            }

            "tap" -> {
                val dm = service.resources.displayMetrics
                val x = obj.optDouble("x", -1.0).toFloat()
                val y = obj.optDouble("y", -1.0).toFloat()
                if (x in 0f..dm.widthPixels.toFloat() && y in 0f..dm.heightPixels.toFloat()) {
                    tap(service, x, y)
                }
                nextDelay = 850L
            }

            "type" -> {
                val id = obj.optInt("id", -1)
                val text = obj.optString("text", "")
                val submit = obj.optBoolean("submit", false)
                val target = elements.firstOrNull { it.id == id }?.node
                    ?: service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: elements.firstOrNull { it.role == "input" }?.node
                if (target != null && text.isNotEmpty()) {
                    setEditText(ctx, target, text)
                    if (submit && Build.VERSION.SDK_INT >= 30) {
                        handler.postDelayed({
                            target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        }, 250L)
                    }
                } else {
                    stepHistory.add("Note: Input box #$id not found")
                }
                nextDelay = 900L
            }

            "scroll_down" -> {
                swipe(service, 0.50f, 0.78f, 0.50f, 0.24f)
                nextDelay = 750L
            }

            "scroll_up" -> {
                swipe(service, 0.50f, 0.26f, 0.50f, 0.78f)
                nextDelay = 750L
            }

            "back" -> {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                nextDelay = 750L
            }

            "home" -> {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                nextDelay = 750L
            }

            "wait" -> {
                nextDelay = obj.optLong("ms", 1500L).coerceIn(600L, 4000L)
            }

            else -> {
                nextDelay = 800L
            }
        }

        if (running) {
            handler.postDelayed({ runNextStep() }, nextDelay)
        }
    }

    private fun askBrain(
        apiKey: String,
        goal: String,
        step: Int,
        uiDump: String,
        history: List<String>,
        screenshotB64: String?
    ): JSONObject? {
        val histText = if (history.isEmpty()) "None yet" else history.joinToString("\n")
        val prompt = """
You are Nabo's high-intelligence autonomous Android phone agent.
You can SEE the current screen (both the screenshot image if attached AND the interactive UI elements list with exact coordinates).
Think deeply, carefully, and fast step-by-step until the USER GOAL is 100% completed.

USER GOAL: "$goal"
CURRENT STEP: $step / $MAX_STEPS
PREVIOUS STEPS TAKEN:
$histText

CURRENT SCREEN ELEMENTS:
$uiDump

CRITICAL RULES:
1. Analyze what is visually on screen right now and what the next best step is.
2. If an AD, popup, "Skip", "Skip Ad", "Close", "Dismiss", "Not now", or "X" button is blocking the screen, click or tap it immediately.
3. If you entered the wrong screen or got stuck, use "back" or try a smarter path.
4. For YouTube / Music:
   - Open YouTube if not already inside it.
   - Click Search, type the exact corrected song/video name with submit=true (or click a search suggestion).
   - Click or tap the matching video (ignore Sponsored/Ad items).
   - Once the video player is open and playing (and no skippable ad is blocking), return "done".
5. If an icon/thumbnail/button has no ID in the list, use "tap" with exact pixel (x, y) coordinates based on the screen size.
6. Return ONLY ONE compact JSON object (no markdown, no extra text):
- {"thought":"brief clear reasoning","action":"open_app","app":"youtube|whatsapp|instagram|messenger|facebook|chrome|settings|..."}
- {"thought":"brief clear reasoning","action":"click","id":5}
- {"thought":"brief clear reasoning","action":"tap","x":540,"y":960}
- {"thought":"brief clear reasoning","action":"type","id":3,"text":"exact text in requested language/script","submit":true}
- {"thought":"brief clear reasoning","action":"scroll_down"}
- {"thought":"brief clear reasoning","action":"scroll_up"}
- {"thought":"brief clear reasoning","action":"back"}
- {"thought":"brief clear reasoning","action":"home"}
- {"thought":"brief clear reasoning","action":"wait","ms":1500}
- {"thought":"brief clear reasoning","action":"done","message":"Short confirmation in user's language"}
""".trimIndent()

        val models = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
            "gemini-3.1-flash-lite"
        )
        for (model in models) {
            try {
                val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$model:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", apiKey)
                conn.connectTimeout = 10000
                conn.readTimeout = 18000
                conn.doOutput = true

                val parts = JSONArray().put(JSONObject().put("text", prompt))
                if (!screenshotB64.isNullOrEmpty()) {
                    parts.put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject()
                                .put("mime_type", "image/jpeg")
                                .put("data", screenshotB64)
                        )
                    )
                }

                val body = JSONObject()
                    .put("generationConfig", JSONObject().put("temperature", 0.15).put("maxOutputTokens", 280))
                    .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                conn.outputStream.use { it.write(body.toString().toByteArray()) }

                val code = conn.responseCode
                if (code in 200..299) {
                    val resp = conn.inputStream.bufferedReader().use { it.readText() }
                    var text = JSONObject(resp)
                        .optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text", "")?.trim() ?: ""
                    text = text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                    val s = text.indexOf('{')
                    val e = text.lastIndexOf('}')
                    if (s >= 0 && e > s) {
                        return JSONObject(text.substring(s, e + 1))
                    }
                    lastApiError = "Invalid JSON from $model"
                } else {
                    val errText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    lastApiError = "HTTP $code ($model): ${errText.take(80)}"
                }
            } catch (e: Exception) {
                lastApiError = "${e.javaClass.simpleName}: ${e.message?.take(60)}"
            }
        }
        return null
    }

    private fun collectInteractiveElements(root: AccessibilityNodeInfo): List<UiElement> {
        val list = ArrayList<UiElement>()
        var nextId = 1

        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 22 || list.size >= 55) return
            if (n.isVisibleToUser) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 15 && r.height() > 15) {
                    val txt = (n.text?.toString() ?: "").trim()
                    val desc = (n.contentDescription?.toString() ?: "").trim()
                    val label = when {
                        txt.isNotEmpty() && desc.isNotEmpty() && txt != desc -> "$txt ($desc)"
                        txt.isNotEmpty() -> txt
                        desc.isNotEmpty() -> desc
                        else -> ""
                    }.replace("\n", " ").take(75)

                    val isInput = n.isEditable
                    val isBtn = n.isClickable
                    if (isInput || (isBtn && label.isNotEmpty()) || (!isBtn && label.length >= 3 && depth <= 12)) {
                        val role = when {
                            isInput -> "input"
                            isBtn -> "button"
                            else -> "text"
                        }
                        if (isInput || isBtn || list.size < 45) {
                            list.add(UiElement(nextId++, role, label.ifEmpty { "input_box" }, r, n))
                        }
                    }
                }
            }
            for (i in 0 until n.childCount) {
                walk(n.getChild(i), depth + 1)
                if (list.size >= 55) break
            }
        }
        walk(root, 0)
        return list
    }

    private fun buildUiDump(pkg: String, screenW: Int, screenH: Int, elements: List<UiElement>): String {
        val sb = StringBuilder()
        sb.append("Package: ").append(pkg).append(" | Screen: ${screenW}x${screenH}\n")
        for (e in elements) {
            sb.append("[${e.id}] (${e.role}) \"${e.label}\" @(${e.bounds.centerX()},${e.bounds.centerY()})\n")
        }
        return sb.toString()
    }

    private fun showStatusPill(status: String) {
        val ctx = appCtx ?: return
        handler.post {
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(ctx)) {
                Toast.makeText(ctx, "Nabo: $status", Toast.LENGTH_SHORT).show()
                return@post
            }
            if (pillView != null) {
                pillText?.text = "🧠 $status"
                return@post
            }
            try {
                val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                pillWm = wm
                val d = ctx.resources.displayMetrics.density
                fun dp(v: Int) = (v * d).toInt()

                val box = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(7), dp(8), dp(7))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(22).toFloat()
                        setColor(Color.parseColor("#E6111827"))
                        setStroke(dp(1), Color.parseColor("#38BDF8"))
                    }
                }

                val tv = TextView(ctx).apply {
                    text = "🧠 $status"
                    textSize = 12.5f
                    setTextColor(Color.WHITE)
                    maxLines = 1
                }
                pillText = tv
                box.addView(tv)

                val stopBtn = TextView(ctx).apply {
                    text = "✕ STOP"
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    setPadding(dp(9), dp(4), dp(9), dp(4))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(Color.parseColor("#DC2626"))
                    }
                    setOnClickListener { stop("Stopped by user") }
                }
                box.addView(
                    stopBtn,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(dp(10), 0, 0, 0) }
                )

                val type = if (Build.VERSION.SDK_INT >= 26) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(34)
                }
                wm.addView(box, lp)
                pillView = box
            } catch (_: Exception) {
                Toast.makeText(ctx, "Nabo: $status", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateStatusPill(status: String) {
        handler.post {
            if (pillText != null) {
                pillText?.text = "🧠 $status"
            } else {
                showStatusPill(status)
            }
        }
    }

    private fun removeStatusPill() {
        handler.post {
            try {
                pillView?.let { pillWm?.removeView(it) }
            } catch (_: Exception) {}
            pillView = null
            pillText = null
        }
    }

    private fun clickOrTap(service: AccessibilityService, node: AccessibilityNodeInfo, bounds: Rect) {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        var cur = node.parent
        var up = 0
        while (cur != null && up < 3) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            cur = cur.parent
            up++
        }
        tap(service, bounds.centerX().toFloat(), bounds.centerY().toFloat())
    }

    private fun setEditText(ctx: Context, edit: AccessibilityNodeInfo, text: String) {
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            try {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Nabo", text))
                edit.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } catch (_: Exception) {}
        }
    }

    private fun tap(service: AccessibilityService, x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < 24) return
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0L, 65L))
            .build()
        service.dispatchGesture(g, null, null)
    }

    private fun swipe(service: AccessibilityService, x1f: Float, y1f: Float, x2f: Float, y2f: Float) {
        if (Build.VERSION.SDK_INT < 24) return
        val dm = service.resources.displayMetrics
        val p = Path().apply {
            moveTo(dm.widthPixels * x1f, dm.heightPixels * y1f)
            lineTo(dm.widthPixels * x2f, dm.heightPixels * y2f)
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0L, 260L))
            .build()
        service.dispatchGesture(g, null, null)
    }

    private fun showToast(msg: String) {
        val ctx = appCtx ?: return
        handler.post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun logNote(text: String) {
        val ctx = appCtx ?: return
        try {
            val chatId = LifetimeChatStore.getActiveId(ctx)
            val ui = ArrayList(LifetimeChatStore.loadUi(ctx, chatId))
            val api = LifetimeChatStore.loadApi(ctx, chatId)
            ui.add(ChatHistoryStore.UiMsg("note", text))
            LifetimeChatStore.saveChat(ctx, chatId, ui, api)
        } catch (_: Exception) {}
    }
}