package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

object NaboAgent {

    private val handler = Handler(Looper.getMainLooper())

    @Volatile var running = false
    @Volatile private var currentGoal = ""
    @Volatile private var stepCount = 0
    @Volatile private var appCtx: Context? = null
    @Volatile private var lastApiError = ""

    private const val MAX_STEPS = 16
    private val stepHistory = ArrayList<String>()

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
        showToast("Nabo Agent shuru: ${cleanGoal.take(35)}")
        logNote("Agent Started: $cleanGoal")
        handler.postDelayed({ runNextStep() }, 700L)
    }

    fun stop(reason: String = "Stopped by user") {
        if (!running) return
        running = false
        handler.removeCallbacksAndMessages(null)
        showToast("Nabo Agent: $reason")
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
            handler.postDelayed({ runNextStep() }, 900L)
            return
        }

        val currentPkg = root.packageName?.toString() ?: "unknown"
        val elements = collectInteractiveElements(root)
        val uiDump = buildUiDump(currentPkg, elements)

        val apiKey = ctx.getSharedPreferences("myai", Context.MODE_PRIVATE)
            .getString("key", "")?.trim() ?: ""
        if (apiKey.isEmpty()) {
            stop("API Key nai")
            return
        }

        thread {
            val decision = askBrain(apiKey, currentGoal, stepCount, uiDump, stepHistory)
            handler.post {
                if (!running) return@post
                if (decision == null) {
                    val err = lastApiError.ifEmpty { "AI response error" }
                    logNote("Agent Step $stepCount Error:$err")
                    if (stepCount >= 3) {
                        stop("AI Error: $err")
                        return@post
                    }
                    handler.postDelayed({ runNextStep() }, 1800L)
                    return@post
                }
                executeDecision(ctx, service, elements, decision)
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

        var nextDelay = 1400L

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
                nextDelay = 1900L
            }

            "click" -> {
                val id = obj.optInt("id", -1)
                val target = elements.firstOrNull { it.id == id }
                if (target != null) {
                    clickOrTap(service, target.node, target.bounds)
                } else {
                    stepHistory.add("Note: Element #$id not found on screen")
                }
                nextDelay = 1500L
            }

            "tap" -> {
                val dm = service.resources.displayMetrics
                val x = obj.optDouble("x", -1.0).toFloat()
                val y = obj.optDouble("y", -1.0).toFloat()
                if (x in 0f..dm.widthPixels.toFloat() && y in 0f..dm.heightPixels.toFloat()) {
                    tap(service, x, y)
                }
                nextDelay = 1400L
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
                        }, 350L)
                    }
                } else {
                    stepHistory.add("Note: Input box #$id not found")
                }
                nextDelay = 1500L
            }

            "scroll_down" -> {
                swipe(service, 0.50f, 0.78f, 0.50f, 0.24f)
                nextDelay = 1200L
            }

            "scroll_up" -> {
                swipe(service, 0.50f, 0.26f, 0.50f, 0.78f)
                nextDelay = 1200L
            }

            "back" -> {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                nextDelay = 1200L
            }

            "home" -> {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                nextDelay = 1200L
            }

            "wait" -> {
                nextDelay = obj.optLong("ms", 2000L).coerceIn(800L, 5000L)
            }

            else -> {
                nextDelay = 1200L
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
        history: List<String>
    ): JSONObject? {
        val histText = if (history.isEmpty()) "None yet" else history.joinToString("\n")
        val prompt = """
You are Nabo's autonomous Android phone agent brain.
Your job: Think step-by-step and complete the user's goal on their Android phone without stopping until the goal is truly finished.

USER GOAL: "$goal"
CURRENT STEP: $step / $MAX_STEPS
PREVIOUS STEPS TAKEN:
$histText

CURRENT SCREEN ELEMENTS:
$uiDump

RULES:
1. Think carefully about what is currently on the screen.
2. If an AD, popup, "Skip", "Skip Ad", "Close", "Dismiss", "Not now", or "X" button appears, click it immediately to clear the obstacle.
3. If you entered the wrong page or got stuck, use "back" or try a different approach.
4. If the user asked to play a song/video on YouTube:
   - First open YouTube if not already in YouTube.
   - Click Search, type the corrected song name with submit=true (or click a search suggestion).
   - Click the matching video (avoid Sponsored/Ad items).
   - Once the video player is open and playing (and no skippable ad is blocking it), return "done".
5. If you see the task is completely finished, return "done".
6. Return ONLY ONE compact JSON object (no markdown, no extra text):
- {"thought":"short reasoning","action":"open_app","app":"youtube|whatsapp|instagram|messenger|facebook|chrome|settings|..."}
- {"thought":"short reasoning","action":"click","id":5}
- {"thought":"short reasoning","action":"type","id":3,"text":"exact text to type","submit":true}
- {"thought":"short reasoning","action":"scroll_down"}
- {"thought":"short reasoning","action":"scroll_up"}
- {"thought":"short reasoning","action":"back"}
- {"thought":"short reasoning","action":"home"}
- {"thought":"short reasoning","action":"wait","ms":2000}
- {"thought":"short reasoning","action":"done","message":"Short confirmation in user's language"}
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
                conn.connectTimeout = 12000
                conn.readTimeout = 20000
                conn.doOutput = true

                val body = JSONObject()
                    .put("generationConfig", JSONObject().put("temperature", 0.2).put("maxOutputTokens", 300))
                    .put(
                        "contents",
                        JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
                    )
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

    private fun buildUiDump(pkg: String, elements: List<UiElement>): String {
        val sb = StringBuilder()
        sb.append("Package: ").append(pkg).append("\n")
        for (e in elements) {
            sb.append("[${e.id}] (${e.role}) \"${e.label}\" @(${e.bounds.centerX()},${e.bounds.centerY()})\n")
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
            .addStroke(GestureDescription.StrokeDescription(p, 0L, 70L))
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
            .addStroke(GestureDescription.StrokeDescription(p, 0L, 280L))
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