package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

object VancedHelper {

    private var lastAdClick = 0L
    private var lastVideoClick = 0L

    private val AD_DISMISS_LABELS = listOf(
        "skip ad", "skip ads", "skip", "close ad", "close",
        "dismiss", "no thanks", "not now", "✕", "×"
    )

    fun tryDismissAd(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val now = System.currentTimeMillis()
        if (now - lastAdClick < 1200L) return false

        val found = findNode(root) { n ->
            val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
            val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
            (t in AD_DISMISS_LABELS || d in AD_DISMISS_LABELS) && (n.isClickable || n.parent?.isClickable == true)
        }
        if (found != null) {
            lastAdClick = now
            return clickNodeOrParent(found)
        }
        return false
    }

    fun tryPlayFirstResult(service: AccessibilityService, root: AccessibilityNodeInfo?, song: String): Boolean {
        if (root == null) return false
        val now = System.currentTimeMillis()
        if (now - lastVideoClick < 2500L) return false

        val keys = song.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 3 }
        val videoNode = findNode(root) { n ->
            val txt = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase(Locale.ROOT)
            if (txt.isBlank()) return@findNode false
            if (txt.contains("sponsored") || txt.contains("play now") || txt.contains("install") || txt.startsWith("ad ")) {
                return@findNode false
            }
            val looksLikeVideo = txt.contains("views") || txt.contains("ago") || txt.contains("minutes") || txt.contains("seconds")
            val matchesSong = keys.isEmpty() || keys.any { txt.contains(it) }
            looksLikeVideo && matchesSong && (n.isClickable || n.parent?.isClickable == true)
        }

        if (videoNode != null) {
            lastVideoClick = now
            if (clickNodeOrParent(videoNode)) return true
        }

        val dm = service.resources.displayMetrics
        val x = dm.widthPixels * 0.50f
        val y = dm.heightPixels * 0.25f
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