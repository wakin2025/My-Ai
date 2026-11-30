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
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

object ScreenReaderHelper {

    @Volatile var lastPkg = ""
    @Volatile var lastText = ""
    @Volatile var lastUpdated = 0L
    @Volatile private var lastCaptureAt = 0L

    fun capture(root: AccessibilityNodeInfo?, myPkg: String) {
        if (root == null) return
        val pkg = root.packageName?.toString() ?: return
        val lowPkg = pkg.lowercase(Locale.ROOT)
        if (pkg == myPkg || lowPkg.contains("launcher") || lowPkg.contains("systemui") ||
            lowPkg.contains("inputmethod") || lowPkg.contains("keyboard") || lowPkg.contains("ridmik")
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastCaptureAt < 900L) return
        lastCaptureAt = now

        val lines = LinkedHashSet<String>()
        collectVisibleText(root, lines, 0)
        val joined = lines.joinToString(" | ").trim()
        if (joined.length >= 10) {
            lastPkg = pkg
            lastText = joined.take(1800)
            lastUpdated = now
        }
    }

    fun getScreenSummary(): String {
        if (lastText.isBlank()) return ""
        val ageSec = (System.currentTimeMillis() - lastUpdated) / 1000L
        if (ageSec > 300L) return ""
        val appShort = lastPkg.substringAfterLast('.')
        return "App ($appShort): $lastText"
    }

    private fun collectVisibleText(n: AccessibilityNodeInfo?, out: LinkedHashSet<String>, depth: Int) {
        if (n == null || depth > 16 || out.size >= 45) return
        if (n.isVisibleToUser) {
            val t = (n.text?.toString() ?: "").trim()
            if (t.length >= 2) out.add(t.take(120))
            val d = (n.contentDescription?.toString() ?: "").trim()
            if (d.length >= 3 && d != t) out.add(d.take(120))
        }
        for (i in 0 until n.childCount) {
            collectVisibleText(n.getChild(i), out, depth + 1)
            if (out.size >= 45) break
        }
    }
}

object ScreenActionHelper {

    @Volatile var pendingAction = ""
    @Volatile var commentText = ""
    @Volatile var targetIndex = 1
    @Volatile var pendingUntil = 0L
    @Volatile var readyAt = 0L
    @Volatile var stage = 0

    fun arm(action: String, text: String = "", index: Int = 1) {
        pendingAction = action.trim().lowercase(Locale.ROOT)
        commentText = text.trim()
        targetIndex = maxOf(1, index)
        val now = System.currentTimeMillis()
        readyAt = now + 450L
        pendingUntil = now + 15_000L
        stage = 0
    }

    fun isPending(): Boolean = pendingAction.isNotEmpty() && System.currentTimeMillis() < pendingUntil

    fun clear() {
        pendingAction = ""
        commentText = ""
        targetIndex = 1
        pendingUntil = 0L
        stage = 0
    }

    fun tryHandle(service: AccessibilityService, root: AccessibilityNodeInfo?, handler: Handler): Boolean {
        if (!isPending() || root == null) return false
        val pkg = root.packageName?.toString() ?: return false
        if (pkg == service.packageName || pkg.contains("systemui")) return false

        val now = System.currentTimeMillis()
        if (now < readyAt) {
            handler.postDelayed({
                if (isPending()) tryHandle(service, service.rootInActiveWindow, handler)
            }, (readyAt - now) + 100L)
            return true
        }

        when (pendingAction) {
            "open_reels" -> {
                val btn = findButton(
                    root,
                    listOf("reels", "reel", "রিলস", "রিল", "video", "ভিডিও"),
                    listOf("create", "add", "comment", "share", "like"),
                    0
                )
                if (btn != null) {
                    clear()
                    clickNode(service, btn)
                    return true
                }
                return false
            }
            "open_search" -> {
                val btn = findButton(root, listOf("search", "খুঁজুন", "সার্চ"), listOf("voice", "clear"), 0)
                if (btn != null) {
                    clear()
                    clickNode(service, btn)
                    return true
                }
                return false
            }
            "type_text" -> {
                val edit = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                    ?: findEditable(root, 0) ?: return false
                edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, commentText)
                }
                if (edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    clear()
                    return true
                }
                return false
            }
            "submit_search" -> {
                val sugg = findNthItem(root, 1, 180, 750)
                if (sugg != null) {
                    clear()
                    clickNode(service, sugg)
                    return true
                }
                val btn = findButton(root, listOf("search", "go", "done", "খুঁজুন"), listOf("voice", "clear"), 0)
                if (btn != null) {
                    clear()
                    clickNode(service, btn)
                    return true
                }
                clear()
                return true
            }
            "click_nth" -> {
                val item = findNthItem(root, targetIndex, 240, 1850)
                if (item != null) {
                    clear()
                    clickNode(service, item)
                    return true
                }
                return false
            }
            "click_call" -> {
                val btn = findButton(
                    root,
                    listOf("voice call", "audio call", "call", "কল", "video call"),
                    listOf("end", "reject", "decline", "missed"),
                    0
                )
                if (btn != null) {
                    clear()
                    clickNode(service, btn)
                    return true
                }
                return false
            }
            "copy_screen" -> {
                val txt = ScreenReaderHelper.lastText
                if (txt.isNotBlank()) {
                    try {
                        val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Nabo", txt))
                    } catch (_: Exception) {}
                }
                clear()
                return true
            }
            "paste_text" -> {
                val edit = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                    ?: findEditable(root, 0) ?: return false
                val clip = try {
                    val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.primaryClip?.getItemAt(0)?.coerceToText(service)?.toString() ?: ""
                } catch (_: Exception) { "" }
                if (clip.isNotEmpty()) {
                    edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, clip)
                    }
                    edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }
                clear()
                return true
            }
            "scroll_down", "next_reel" -> {
                clear()
                swipe(service, 0.50f, 0.78f, 0.50f, 0.22f)
                return true
            }
            "scroll_up", "prev_reel" -> {
                clear()
                swipe(service, 0.50f, 0.25f, 0.50f, 0.78f)
                return true
            }
            "back" -> {
                clear()
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                return true
            }
            "home" -> {
                clear()
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                return true
            }
            "like" -> {
                val btn = findButton(root, listOf("like", "লাইক"), listOf("unlike", "liked", "dislike", "comment", "share"), 0)
                if (btn != null) {
                    clear()
                    clickNode(service, btn)
                    return true
                }
                clear()
                doubleTapCenter(service)
                return true
            }
            "comment" -> {
                if (stage == 0) {
                    val cBtn = findButton(root, listOf("comment", "comments", "কমেন্ট", "মন্তব্য"), listOf("like", "share"), 0)
                    if (cBtn != null) {
                        stage = 1
                        readyAt = System.currentTimeMillis() + 1000L
                        clickNode(service, cBtn)
                        handler.postDelayed({
                            if (isPending()) tryHandle(service, service.rootInActiveWindow, handler)
                        }, 1150L)
                        return true
                    }
                    return false
                }
                if (stage == 1) {
                    val edit = findEditable(root, 0) ?: return false
                    edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, commentText)
                    }
                    if (edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        stage = 2
                        readyAt = System.currentTimeMillis() + 700L
                        handler.postDelayed({
                            if (isPending()) tryHandle(service, service.rootInActiveWindow, handler)
                        }, 850L)
                        return true
                    }
                    return false
                }
                if (stage == 2) {
                    val postBtn = findButton(root, listOf("post", "send", "পোস্ট", "পাঠান"), listOf("cancel", "close"), 0)
                    if (postBtn != null) {
                        clear()
                        clickNode(service, postBtn)
                        return true
                    }
                    clear()
                    return true
                }
            }
        }
        return false
    }

    private fun findNthItem(root: AccessibilityNodeInfo, index: Int, minTop: Int, maxBottom: Int): AccessibilityNodeInfo? {
        val items = ArrayList<Pair<Int, AccessibilityNodeInfo>>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 20) return
            if (n.isVisibleToUser && n.isClickable && !n.isEditable) {
                val r = Rect()
                n.getBoundsInScreen(r)
                val label = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase(Locale.ROOT)
                val isAd = label.contains("sponsored") || label.contains("install") || label.contains("showing results")
                if (!isAd && r.top >= minTop && r.bottom <= maxBottom && r.width() > 260 && r.height() in 70..750) {
                    if (items.none { kotlin.math.abs(it.first - r.top) < 60 }) {
                        items.add(Pair(r.top, n))
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        items.sortBy { it.first }
        return items.getOrNull(index - 1)?.second
    }

    private fun swipe(service: AccessibilityService, x1f: Float, y1f: Float, x2f: Float, y2f: Float) {
        if (Build.VERSION.SDK_INT < 24) return
        val dm = service.resources.displayMetrics
        val path = Path().apply {
            moveTo(dm.widthPixels * x1f, dm.heightPixels * y1f)
            lineTo(dm.widthPixels * x2f, dm.heightPixels * y2f)
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 280L))
            .build()
        service.dispatchGesture(g, null, null)
    }

    private fun doubleTapCenter(service: AccessibilityService) {
        if (Build.VERSION.SDK_INT < 24) return
        val dm = service.resources.displayMetrics
        val x = dm.widthPixels * 0.50f
        val y = dm.heightPixels * 0.45f
        val p1 = Path().apply { moveTo(x, y) }
        val p2 = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, 50L))
            .addStroke(GestureDescription.StrokeDescription(p2, 120L, 50L))
            .build()
        service.dispatchGesture(g, null, null)
    }

    private fun clickNode(service: AccessibilityService, node: AccessibilityNodeInfo) {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (Build.VERSION.SDK_INT >= 24 && rect.width() > 10 && rect.height() > 10) {
            val path = Path().apply { moveTo(rect.centerX().toFloat(), rect.centerY().toFloat()) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 70L))
                .build()
            service.dispatchGesture(g, null, null)
        }
    }

    private fun findButton(
        n: AccessibilityNodeInfo?,
        wants: List<String>,
        bans: List<String>,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (n == null || depth > 22) return null
        if (n.isVisibleToUser && !n.isEditable) {
            val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
            val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
            val combined = "$t $d"
            if (bans.none { combined.contains(it) } && wants.any { t == it || d == it || d.startsWith(it) || t.startsWith(it) }) {
                var cur: AccessibilityNodeInfo? = n
                var up = 0
                while (cur != null && up < 4) {
                    if (cur.isClickable) return cur
                    cur = cur.parent
                    up++
                }
                return n
            }
        }
        for (i in 0 until n.childCount) {
            val hit = findButton(n.getChild(i), wants, bans, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    private fun findEditable(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 22) return null
        if (n.isEditable && n.isVisibleToUser) return n
        for (i in 0 until n.childCount) {
            val hit = findEditable(n.getChild(i), depth + 1)
            if (hit != null) return hit
        }
        return null
    }
}

object CallControlHelper {

    @Volatile var pendingAction = ""
    @Volatile var pendingUntil = 0L

    private val REJECT_LABELS = listOf(
        "decline", "reject", "end call", "end", "hang up", "dismiss",
        "কাটুন", "কেটে দিন", "রিজেক্ট"
    )

    private val ANSWER_LABELS = listOf(
        "answer", "accept", "pick up", "receive",
        "গ্রহণ", "ধরুন", "রিসিভ"
    )

    fun arm(action: String) {
        pendingAction = action.lowercase(Locale.ROOT)
        pendingUntil = System.currentTimeMillis() + 12_000L
    }

    fun isPending(): Boolean = pendingAction.isNotEmpty() && System.currentTimeMillis() < pendingUntil

    fun clear() {
        pendingAction = ""
        pendingUntil = 0L
    }

    fun tryHandle(service: AccessibilityService, root: AccessibilityNodeInfo?): Boolean {
        if (!isPending() || root == null) return false
        val labels = if (pendingAction.contains("answer") || pendingAction.contains("accept")) {
            ANSWER_LABELS
        } else {
            REJECT_LABELS
        }
        val btn = findCallButton(root, labels, 0) ?: return false
        clear()
        val rect = Rect()
        btn.getBoundsInScreen(rect)
        if (!btn.performAction(AccessibilityNodeInfo.ACTION_CLICK) && Build.VERSION.SDK_INT >= 24 && rect.width() > 20) {
            val path = Path().apply { moveTo(rect.centerX().toFloat(), rect.centerY().toFloat()) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 70L))
                .build()
            service.dispatchGesture(g, null, null)
        }
        return true
    }

    private fun findCallButton(n: AccessibilityNodeInfo?, labels: List<String>, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 18) return null
        if (n.isVisibleToUser) {
            val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
            val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
            if (labels.any { t == it || d == it || d.contains(it) }) {
                var cur: AccessibilityNodeInfo? = n
                var up = 0
                while (cur != null && up < 4) {
                    if (cur.isClickable) return cur
                    cur = cur.parent
                    up++
                }
                return n
            }
        }
        for (i in 0 until n.childCount) {
            val hit = findCallButton(n.getChild(i), labels, depth + 1)
            if (hit != null) return hit
        }
        return null
    }
}