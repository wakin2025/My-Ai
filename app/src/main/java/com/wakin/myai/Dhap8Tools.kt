package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

object SocialMsgHelper {
    fun start(ctx: Context, rawPlatform: String, target: String, message: String): String {
        val p = rawPlatform.trim().lowercase(Locale.ROOT)
        val pkgs = when {
            p.contains("insta") || p.contains("ইনস্টা") || p.contains("ig") ->
                listOf("com.instagram.android")
            p.contains("mess") || p.contains("মেসেঞ্জার") || p.contains("fb") ->
                listOf("com.facebook.orca", "com.facebook.mlite")
            else ->
                listOf("com.whatsapp", "com.whatsapp.w4b")
        }

        val pm = ctx.packageManager
        var chosenPkg = ""
        var launch: Intent? = null
        for (pkg in pkgs) {
            val i = pm.getLaunchIntentForPackage(pkg)
            if (i != null) {
                chosenPkg = pkg
                launch = i
                break
            }
        }
        if (launch == null || chosenPkg.isEmpty()) return ""

        val platformKey = when {
            chosenPkg.contains("instagram") -> "instagram"
            chosenPkg.contains("facebook") -> "messenger"
            else -> "whatsapp"
        }

        if (PinStore.hasApp(ctx)) PinTyper.armApp()
        SocialMsgTask.arm(platformKey, chosenPkg, target.trim(), message.trim())

        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        ctx.startActivity(launch)
        return "$platformKey -> $target: $message"
    }
}

object SocialMsgTask {
    @Volatile var platform = ""
    @Volatile var targetPkg = ""
    @Volatile var targetName = ""
    @Volatile var messageText = ""
    @Volatile var step = "" // OPEN_DM -> OPEN_SEARCH -> TYPE_TARGET -> CLICK_TARGET -> TYPE_MSG -> CLICK_SEND
    @Volatile var until = 0L
    @Volatile var nextActionAt = 0L

    fun arm(plat: String, pkg: String, target: String, msg: String) {
        platform = plat
        targetPkg = pkg
        targetName = target
        messageText = msg
        step = if (plat == "instagram") "OPEN_DM" else "OPEN_SEARCH"
        val now = System.currentTimeMillis()
        nextActionAt = now + 1500L
        until = now + 35_000L
    }

    fun isActive() = step.isNotEmpty() && System.currentTimeMillis() < until

    fun clear() {
        step = ""
        platform = ""
        targetPkg = ""
        targetName = ""
        messageText = ""
        until = 0L
    }

    fun handle(service: AccessibilityService, root: AccessibilityNodeInfo, handler: Handler) {
        if (!isActive()) return
        val pkg = root.packageName?.toString() ?: ""
        if (pkg != targetPkg) return
        val now = System.currentTimeMillis()
        if (now < nextActionAt) return

        val screenH = service.resources.displayMetrics.heightPixels

        when (step) {
            "OPEN_DM" -> {
                // Instagram-e age DM/Messages screen-e jabe
                if (findSearchBoxOrBtn(root, 0, screenH) != null && isInstagramDmScreen(root)) {
                    step = "OPEN_SEARCH"
                    nextActionAt = now + 400L
                    return
                }
                val dmBtn = findNodeByHints(
                    root,
                    listOf("message", "messages", "messenger", "direct", "chat", "মেসেজ"),
                    0,
                    maxY = (screenH * 0.25f).toInt()
                )
                if (dmBtn != null) {
                    dmBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    step = "OPEN_SEARCH"
                    nextActionAt = now + 1300L
                }
            }

            "OPEN_SEARCH" -> {
                val edit = findTopEditable(root, 0, screenH)
                if (edit != null) {
                    step = "TYPE_TARGET"
                    nextActionAt = now + 300L
                    return
                }
                val searchBtn = findSearchBoxOrBtn(root, 0, screenH)
                if (searchBtn != null) {
                    searchBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    step = "TYPE_TARGET"
                    nextActionAt = now + 900L
                }
            }

            "TYPE_TARGET" -> {
                val edit = findTopEditable(root, 0, screenH)
                if (edit != null) {
                    if (setText(edit, targetName)) {
                        step = "CLICK_TARGET"
                        nextActionAt = now + 1400L
                    }
                } else {
                    step = "OPEN_SEARCH"
                    nextActionAt = now + 500L
                }
            }

            "CLICK_TARGET" -> {
                val row = findMatchingChatRow(root, targetName, 0, screenH)
                if (row != null) {
                    row.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    step = "TYPE_MSG"
                    nextActionAt = now + 1200L
                }
            }

            "TYPE_MSG" -> {
                val msgBox = findBottomEditable(root, 0, screenH)
                if (msgBox != null) {
                    if (setText(msgBox, messageText)) {
                        step = "CLICK_SEND"
                        nextActionAt = now + 600L
                    }
                }
            }

            "CLICK_SEND" -> {
                val sendBtn = findSendButton(root, 0, screenH)
                if (sendBtn != null) {
                    clear()
                    handler.postDelayed({
                        sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }, 150)
                }
            }
        }
    }

    private fun isInstagramDmScreen(root: AccessibilityNodeInfo): Boolean {
        val sb = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 10 || sb.length > 400) return
            n.text?.let { sb.append(it).append(" ") }
            n.contentDescription?.let { sb.append(it).append(" ") }
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        walk(root, 0)
        val txt = sb.toString().lowercase(Locale.ROOT)
        return txt.contains("primary") || txt.contains("requests") || txt.contains("messages") || txt.contains("notes")
    }

    private fun findSearchBoxOrBtn(n: AccessibilityNodeInfo?, depth: Int, screenH: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < screenH * 0.35f) {
                val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                val match = t.contains("search") || t.contains("খুঁজুন") ||
                    d.contains("search") || d.contains("খুঁজুন") ||
                    id.contains("search")
                if (match) {
                    val c = clickable(n)
                    if (c != null) return c
                }
            }
        }
        for (i in 0 until n.childCount) {
            val res = findSearchBoxOrBtn(n.getChild(i), depth + 1, screenH)
            if (res != null) return res
        }
        return null
    }

    private fun findNodeByHints(
        n: AccessibilityNodeInfo?,
        hints: List<String>,
        depth: Int,
        maxY: Int
    ): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top in 0..maxY) {
                val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                if (hints.any { h -> t.contains(h) || d.contains(h) }) {
                    val c = clickable(n)
                    if (c != null) return c
                }
            }
        }
        for (i in 0 until n.childCount) {
            val res = findNodeByHints(n.getChild(i), hints, depth + 1, maxY)
            if (res != null) return res
        }
        return null
    }

    private fun findTopEditable(n: AccessibilityNodeInfo?, depth: Int, screenH: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isEditable && n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < screenH * 0.35f) return n
        }
        for (i in 0 until n.childCount) {
            val res = findTopEditable(n.getChild(i), depth + 1, screenH)
            if (res != null) return res
        }
        return null
    }

    private fun findBottomEditable(n: AccessibilityNodeInfo?, depth: Int, screenH: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isEditable && n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top > screenH * 0.40f) return n
        }
        for (i in 0 until n.childCount) {
            val res = findBottomEditable(n.getChild(i), depth + 1, screenH)
            if (res != null) return res
        }
        return null
    }

    private fun findMatchingChatRow(
        n: AccessibilityNodeInfo?,
        target: String,
        depth: Int,
        screenH: Int
    ): AccessibilityNodeInfo? {
        if (n == null || depth > 25 || target.isBlank()) return null
        val q = target.trim().lowercase(Locale.ROOT)
        val firstWord = q.split(" ").firstOrNull { it.length >= 2 } ?: q
        if (!n.isEditable && n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top > screenH * 0.16f && r.bottom < screenH * 0.85f) {
                val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val matched = t.contains(q) || d.contains(q) ||
                    (firstWord.length >= 3 && (t.contains(firstWord) || d.contains(firstWord)))
                if (matched) {
                    val c = clickable(n)
                    if (c != null && !c.isEditable) return c
                }
            }
        }
        for (i in 0 until n.childCount) {
            val res = findMatchingChatRow(n.getChild(i), target, depth + 1, screenH)
            if (res != null) return res
        }
        return null
    }

    private fun findSendButton(n: AccessibilityNodeInfo?, depth: Int, screenH: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isVisibleToUser && !n.isEditable) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top > screenH * 0.40f) {
                val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                val isSend = t == "send" || t == "পাঠান" ||
                    d == "send" || d == "send message" || d.contains("send") || d.contains("পাঠান") ||
                    id.endsWith(":id/send") || id.contains("send_button")
                if (isSend) {
                    val c = clickable(n)
                    if (c != null) return c
                }
            }
        }
        for (i in 0 until n.childCount) {
            val res = findSendButton(n.getChild(i), depth + 1, screenH)
            if (res != null) return res
        }
        return null
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun clickable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var c = n
        var depth = 0
        while (c != null && depth < 5) {
            if (c.isClickable) return c
            c = c.parent
            depth++
        }
        return null
    }
}