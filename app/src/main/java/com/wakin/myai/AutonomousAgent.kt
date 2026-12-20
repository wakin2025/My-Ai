package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

// এক জায়গা থেকে সব ফাইল মডেল নেবে এবং যেটা কাজ করবে সেটা মনে রাখবে
object ModelManager {
    private const val PREFS = "myai"
    private const val KEY_FAST = "working_fast_model"
    private const val KEY_THINK = "working_think_model"

    private val FAST_MODELS = listOf(
        "gemini-3.1-flash-lite",
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite"
    )

    private val THINK_MODELS = listOf(
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite",
        "gemini-3.1-flash-lite",
        "gemini-2.5-flash"
    )

    fun getModels(ctx: Context, think: Boolean = false): List<String> {
        val base = if (think) THINK_MODELS else FAST_MODELS
        val key = if (think) KEY_THINK else KEY_FAST
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null)
        if (saved.isNullOrBlank() || saved !in base) return base
        return listOf(saved) + base.filter { it != saved }
    }

    fun markWorking(ctx: Context, model: String, think: Boolean = false) {
        val key = if (think) KEY_THINK else KEY_FAST
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, model).apply()
    }
}

// Multi-API Key Rotation + 60s Rate-Limit Cooldown Manager
object ApiKeyManager {
    private const val PREFS = "myai"
    private const val KEY_PREF = "key"
    private const val COOLDOWN_MS = 60_000L
    private val cooldownUntil = ConcurrentHashMap<String, Long>()

    fun getKeys(ctx: Context): List<String> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PREF, "") ?: ""
        return raw.split(",", "\n", ";")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun getPrimaryKey(ctx: Context): String {
        val keys = getKeys(ctx)
        if (keys.isEmpty()) return ""
        val now = System.currentTimeMillis()
        val fresh = keys.firstOrNull { k ->
            cooldownUntil.entries.none { it.key.startsWith("$k|") && it.value > now }
        }
        return fresh ?: keys.first()
    }

    fun markRateLimited(key: String, model: String) {
        cooldownUntil["$key|$model"] = System.currentTimeMillis() + COOLDOWN_MS
    }

    fun getActivePairs(ctx: Context, think: Boolean = false): List<Pair<String, String>> {
        val keys = getKeys(ctx)
        val models = ModelManager.getModels(ctx, think)
        if (keys.isEmpty()) return emptyList()

        val now = System.currentTimeMillis()
        val ready = ArrayList<Pair<String, String>>()
        val cooling = ArrayList<Pair<String, String>>()

        // আগে working model-এর সাথে সব key ঘুরাবে, তারপর পরের model-এ যাবে
        for (m in models) {
            for (k in keys) {
                val until = cooldownUntil["$k|$m"] ?: 0L
                if (now >= until) {
                    ready.add(Pair(k, m))
                } else {
                    cooling.add(Pair(k, m))
                }
            }
        }
        return if (ready.isNotEmpty()) ready + cooling else cooling
    }
}

object NaboAgent {

    private val handler = Handler(Looper.getMainLooper())
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    @Volatile var running = false
    @Volatile private var currentGoal = ""
    @Volatile private var stepCount = 0
    @Volatile private var appCtx: Context? = null
    @Volatile private var lastApiError = ""
    @Volatile private var lastActionSig = ""
    @Volatile private var sameActionStreak = 0

    private const val MAX_STEPS = 50
    private val stepHistory = ArrayList<String>()

    private data class UiElement(
        val id: Int,
        val role: String,
        val label: String,
        val bounds: Rect,
        val node: AccessibilityNodeInfo
    )

    fun start(ctx: Context, goal: String, initialDelayMs: Long = 750L) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return
        appCtx = ctx.applicationContext
        currentGoal = cleanGoal
        stepCount = 0
        lastApiError = ""
        lastActionSig = ""
        sameActionStreak = 0
        stepHistory.clear()
        running = true
        handler.removeCallbacksAndMessages(null)
        showToast("Nabo Turbo: ${cleanGoal.take(35)}")
        logNote("Agent Started: $cleanGoal")
        handler.postDelayed({ runNextStep() }, initialDelayMs)
    }

    fun stop(reason: String = "Stopped by user") {
        if (!running) return
        running = false
        handler.removeCallbacksAndMessages(null)
        showToast("Nabo: $reason")
        logNote("Agent Finished: $reason")
    }

    private fun isScreenOn(ctx: Context): Boolean {
        return try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isInteractive
        } catch (_: Exception) {
            true
        }
    }

    private fun runNextStep() {
        if (!running) return
        val ctx = appCtx ?: run { stop("No context"); return }

        if (!isScreenOn(ctx)) {
            stop("Screen off")
            return
        }

        val service = WaSendService.instance
        if (service == null) {
            stop("Accessibility (MyAI) chalu nai! Settings theke ON koro.")
            return
        }

        if (stepCount >= MAX_STEPS) {
            stop("Max steps ($MAX_STEPS) reached")
            return
        }
        stepCount++

        val root = service.rootInActiveWindow
        if (root == null) {
            handler.postDelayed({ runNextStep() }, 550L)
            return
        }

        val currentPkg = root.packageName?.toString() ?: "unknown"
        val elements = collectInteractiveElements(root)

        val fastAd = findInstantAdSkip(elements)
        if (fastAd != null) {
            clickOrTap(service, fastAd.node, fastAd.bounds)
            stepHistory.add("Step $stepCount [fast_skip_ad]: Skipped '${fastAd.label}'")
            handler.postDelayed({ runNextStep() }, 500L)
            return
        }

        val dm = service.resources.displayMetrics
        val uiDump = buildUiDump(currentPkg, dm.widthPixels, dm.heightPixels, elements)

        if (ApiKeyManager.getKeys(ctx).isEmpty()) {
            stop("API Key nai")
            return
        }

        val interactiveCount = elements.count { it.role == "button" || it.role == "input" }
        val prevFailed = stepHistory.lastOrNull()?.startsWith("Note:") == true
        val needsVision = (interactiveCount < 4) || prevFailed

        val runBrain: (String?) -> Unit = { b64Image ->
            if (running) {
                thread {
                    val decision = askBrain(ctx, currentGoal, stepCount, uiDump, stepHistory, b64Image)
                    handler.post {
                        if (!running) return@post
                        if (decision == null) {
                            val err = lastApiError.ifEmpty { "AI response error" }
                            logNote("Agent Step $stepCount Error: $err")
                            if (stepCount >= 4) {
                                stop("AI Error: $err")
                                return@post
                            }
                            handler.postDelayed({ runNextStep() }, 1000L)
                            return@post
                        }
                        executeDecision(ctx, service, elements, decision)
                    }
                }
            }
        }

        if (needsVision) {
            captureCompactScreenshot(service, runBrain)
        } else {
            runBrain(null)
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
        handler.postDelayed(timeoutTask, 1000L)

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
                                        val targetW = 360
                                        val scale = targetW.toFloat() / soft.width.toFloat()
                                        val targetH = maxOf(1, (soft.height * scale).toInt())
                                        val scaled = Bitmap.createScaledBitmap(soft, targetW, targetH, true)
                                        soft.recycle()
                                        val baos = ByteArrayOutputStream()
                                        scaled.compress(Bitmap.CompressFormat.JPEG, 50, baos)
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
        stepHistory.add("Step $stepCount [$action]: $thought")
        if (stepHistory.size > 10) stepHistory.removeAt(0)

        // Stuck guard: একই অ্যাকশন পরপর ৪ বার রিপিট হলে অটো থামবে
        val sig = "$action|${obj.optInt("id", -1)}|${obj.optString("app", "")}|${obj.optString("text", "")}"
        if (action != "scroll_down" && action != "scroll_up" && action != "wait" && sig == lastActionSig) {
            sameActionStreak++
            if (sameActionStreak >= 4) {
                stop("Same action repeated, stopped to save API")
                return
            }
        } else {
            lastActionSig = sig
            sameActionStreak = 0
        }

        var nextDelay = 600L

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
                nextDelay = 1150L
            }

            "click" -> {
                val id = obj.optInt("id", -1)
                val target = elements.firstOrNull { it.id == id }
                if (target != null) {
                    clickOrTap(service, target.node, target.bounds)
                } else {
                    stepHistory.add("Note: Element #$id not found on screen")
                }
                nextDelay = 600L
            }

            "tap" -> {
                val dm = service.resources.displayMetrics
                val x = obj.optDouble("x", -1.0).toFloat()
                val y = obj.optDouble("y", -1.0).toFloat()
                if (x in 0f..dm.widthPixels.toFloat() && y in 0f..dm.heightPixels.toFloat()) {
                    tap(service, x, y)
                }
                nextDelay = 600L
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
                        }, 180L)
                    }
                } else {
                    stepHistory.add("Note: Input box #$id not found")
                }
                nextDelay = 650L
            }

            "scroll_down" -> {
                swipe(service, 0.50f, 0.78f, 0.50f, 0.24f)
                nextDelay = 500L
            }

            "scroll_up" -> {
                swipe(service, 0.50f, 0.26f, 0.50f, 0.78f)
                nextDelay = 500L
            }

            "back" -> {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                nextDelay = 500L
            }

            "home" -> {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                nextDelay = 500L
            }

            "wait" -> {
                nextDelay = obj.optLong("ms", 1000L).coerceIn(500L, 3000L)
            }

            else -> {
                nextDelay = 600L
            }
        }

        if (running) {
            handler.postDelayed({ runNextStep() }, nextDelay)
        }
    }

    private fun askBrain(
        ctx: Context,
        goal: String,
        step: Int,
        uiDump: String,
        history: List<String>,
        screenshotB64: String?
    ): JSONObject? {
        val histText = if (history.isEmpty()) "None" else history.joinToString("\n")
        val prompt = """
Fast autonomous Android agent. Complete USER GOAL in minimum steps.
GOAL: "$goal" | STEP: $step/$MAX_STEPS
HISTORY:
$histText
SCREEN:
$uiDump
RULES:
- Skip/Close any AD or popup immediately.
- If wrong screen/stuck, use "back".
- YouTube: open YouTube -> click Search -> type corrected song with submit=true -> click matching video (skip Sponsored) -> once playing, return "done".
- Return ONLY ONE compact JSON (no markdown):
{"thought":"short","action":"open_app","app":"youtube|whatsapp|..."}
{"thought":"short","action":"click","id":5}
{"thought":"short","action":"tap","x":540,"y":960}
{"thought":"short","action":"type","id":3,"text":"exact text","submit":true}
{"thought":"short","action":"scroll_down"|"scroll_up"|"back"|"home"}
{"thought":"short","action":"wait","ms":1000}
{"thought":"short","action":"done","message":"short reply in user's language"}
""".trimIndent()

        val pairs = ApiKeyManager.getActivePairs(ctx, think = false)
        for ((apiKey, model) in pairs) {
            try {
                val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$model:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", apiKey)
                conn.connectTimeout = 8000
                conn.readTimeout = 14000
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
                    .put("generationConfig", JSONObject().put("temperature", 0.1).put("maxOutputTokens", 512))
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
                        ModelManager.markWorking(ctx, model, think = false)
                        return JSONObject(text.substring(s, e + 1))
                    }
                    lastApiError = "Invalid JSON from $model"
                } else {
                    if (code == 429) ApiKeyManager.markRateLimited(apiKey, model)
                    val errText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    lastApiError = "HTTP $code ($model):${errText.take(80)}"
                }
            } catch (e: Exception) {
                lastApiError = "${e.javaClass.simpleName}:${e.message?.take(60)}"
            }
        }
        return null
    }

    private fun collectInteractiveElements(root: AccessibilityNodeInfo): List<UiElement> {
        val list = ArrayList<UiElement>()
        var nextId = 1

        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 20 || list.size >= 40) return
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
                    }.replace("\n", " ").take(55)

                    val isInput = n.isEditable
                    val isBtn = n.isClickable
                    if (isInput || (isBtn && label.isNotEmpty()) || (!isBtn && label.length >= 3 && depth <= 10)) {
                        val role = when {
                            isInput -> "input"
                            isBtn -> "button"
                            else -> "text"
                        }
                        if (isInput || isBtn || list.size < 32) {
                            list.add(UiElement(nextId++, role, label.ifEmpty { "input_box" }, r, n))
                        }
                    }
                }
            }
            for (i in 0 until n.childCount) {
                walk(n.getChild(i), depth + 1)
                if (list.size >= 40) break
            }
        }
        walk(root, 0)
        return list
    }

    private fun buildUiDump(pkg: String, screenW: Int, screenH: Int, elements: List<UiElement>): String {
        val sb = StringBuilder()
        sb.append("Pkg:").append(pkg).append(" ${screenW}x${screenH}\n")
        for (e in elements) {
            sb.append("[${e.id}](${e.role})\"${e.label}\"@${e.bounds.centerX()},${e.bounds.centerY()}\n")
        }
        return sb.toString()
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
            .addStroke(GestureDescription.StrokeDescription(p, 0L, 55L))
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
            .addStroke(GestureDescription.StrokeDescription(p, 0L, 220L))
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