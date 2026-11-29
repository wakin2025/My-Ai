package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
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
        return "App ($appShort):$lastText"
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