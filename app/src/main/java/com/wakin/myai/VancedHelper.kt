package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

object VancedHelper {

    private var lastAdClick = 0L
    private var lastVideoClick = 0L

    private val ALWAYS_AD_LABELS = listOf(
        "skip ad", "skip ads", "skip video", "close ad",
        "dismiss ad", "no thanks", "not now"
    )

    private val CONTEXT_AD_LABELS = listOf(
        "skip", "close", "dismiss", "✕", "×", "x"
    )

    fun tryDismissAd(service: AccessibilityService, root: AccessibilityNodeInfo?, targetPkg: String = ""): Boolean {
        if (root == null) return false
        val pkg = root.packageName?.toString() ?: ""
        if (pkg == service.packageName || pkg.contains("launcher") || pkg.contains("systemui")) return false

        val now = System.currentTimeMillis()
        if (now - lastAdClick < 550L) return false

        // অ্যাডের কারণে ভুল করে Play Store খুলে গেলে সাথে সাথে Back চাপবে
        if (targetPkg.isNotEmpty() && targetPkg != "com.android.vending" && pkg == "com.android.vending") {
            lastAdClick = now
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            return true
        }

        // ১) সরাসরি Skip Ad / Close Ad বাটন খুঁজবে
        val directAdBtn = findNode(root) { n ->
            if (!n.isVisibleToUser) return@findNode false
            val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
            val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
            if (d.contains("miniplayer") || d.contains("clear")) return@findNode false
            (t in ALWAYS_AD_LABELS || d in ALWAYS_AD_LABELS) && (n.isClickable || n.parent?.isClickable == true)
        }
        if (directAdBtn != null) {
            lastAdClick = now
            return clickNodeOrParent(directAdBtn)
        }

        // ২) স্ক্রিনে যদি Ad / Sponsored / Explore(AD) লেখা থাকে, তাহলে Close/X/Skip বাটন কাটবে
        val screenHasAd = hasAdMarker(root, 0)
        if (screenHasAd) {
            val ctxBtn = findNode(root) { n ->
                if (!n.isVisibleToUser) return@findNode false
                val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
                if (d.contains("miniplayer") || d.contains("clear") || d.contains("search")) return@findNode false
                val isClose = (t in CONTEXT_AD_LABELS || d in CONTEXT_AD_LABELS)
                isClose && (n.isClickable || n.parent?.isClickable == true)
            }
            if (ctxBtn != null) {
                lastAdClick = now
                return clickNodeOrParent(ctxBtn)
            }
        }
        return false
    }

    private fun hasAdMarker(n: AccessibilityNodeInfo?, depth: Int): Boolean {
        if (n == null || depth > 14) return false
        val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
        val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
        val s = "$t $d"
        if (s.contains("sponsored") || s.contains("explore(ad)") || s.contains("reward granted") ||
            s.contains("ad ·") || s.contains("ad •") || s.contains("install now") || s.contains("google ads")
        ) {
            return true
        }
        for (i in 0 until n.childCount) {
            if (hasAdMarker(n.getChild(i), depth + 1)) return true
        }
        return false
    }

    fun tryPlayFirstResult(service: AccessibilityService, root: AccessibilityNodeInfo?, song: String): Boolean {
        if (root == null) return false
        val now = System.currentTimeMillis()
        if (now - lastVideoClick < 2000L) return false

        val keys = song.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 2 }

        // ১) ম্যাচ করা ভিডিও নোড খুঁজবে
        val videoNode = findNode(root) { n ->
            if (!n.isVisibleToUser || n.isEditable) return@findNode false
            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (rect.top < 240 || rect.bottom > 1800) return@findNode false
            val txt = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase(Locale.ROOT)
            if (txt.isBlank()) return@findNode false
            if (txt.contains("shorts") || txt.contains("sponsored") || txt.contains("play now") ||
                txt.contains("install") || txt.contains("explore(ad)") || txt.startsWith("ad ")
            ) {
                return@findNode false
            }
            val looksLikeVideo = txt.contains("views") || txt.contains("ago") || txt.contains("minutes") ||
                txt.contains("seconds") || txt.contains("official") || txt.contains("audio") || txt.contains("video")
            val matchesSong = keys.isEmpty() || keys.any { txt.contains(it) }
            looksLikeVideo && matchesSong && (n.isClickable || n.parent?.isClickable == true)
        }

        if (videoNode != null) {
            lastVideoClick = now
            if (clickNodeOrParent(videoNode)) return true
        }

        // ২) সার্চ রেজাল্ট পেজে থাকলে প্রথম ভিডিওর জায়গায় ট্যাপ করবে (Home পেজে করবে না)
        val isSearchScreen = findNode(root) { n ->
            val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
            val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
            (keys.isNotEmpty() && keys.any { t.contains(it) }) || d.contains("clear") || d.contains("navigate up")
        } != null

        if (!isSearchScreen || Build.VERSION.SDK_INT < 24) return false

        val dm = service.resources.displayMetrics
        val x = dm.widthPixels * 0.50f
        val y = dm.heightPixels * 0.30f
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        lastVideoClick = now
        service.dispatchGesture(gesture, null, null)
        return true
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable) return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun findNode(root: AccessibilityNodeInfo, pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (pred(root)) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val hit = findNode(child, pred)
            if (hit != null) return hit
        }
        return null
    }
}