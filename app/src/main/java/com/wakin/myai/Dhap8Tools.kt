package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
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
        SocialMsgTask.arm(platformKey, chosenPkg, target.trim().removePrefix("@"), message.trim())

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
    private var retryScheduled = false

    fun arm(plat: String, pkg: String, target: String, msg: String) {
        platform = plat
        targetPkg = pkg
        targetName = target
        messageText = msg
        step = if (plat == "instagram") "OPEN_DM" else "OPEN_SEARCH"
        val now = System.currentTimeMillis()
        nextActionAt = now + 1200L
        until = now + 35_000L
        retryScheduled = false
    }

    fun isActive() = step.isNotEmpty() && System.currentTimeMillis() < until

    fun clear() {
        step = ""
        platform = ""
        targetPkg = ""
        targetName = ""
        messageText = ""
        until = 0L
        retryScheduled = false
    }

    private fun scheduleNextTick(service: AccessibilityService, handler: Handler, delayMs: Long) {
        if (!isActive() || retryScheduled) return
        retryScheduled = true
        handler.postDelayed({
            retryScheduled = false
            if (!isActive()) return@postDelayed
            val freshRoot = service.rootInActiveWindow
            if (freshRoot != null) {
                handle(service, freshRoot, handler)
            } else {
                scheduleNextTick(service, handler, 500L)
            }
        }, maxOf(250L, delayMs))
    }

    fun handle(service: AccessibilityService, root: AccessibilityNodeInfo, handler: Handler) {
        if (!isActive()) return
        val pkg = root.packageName?.toString() ?: ""
        if (pkg != targetPkg) {
            scheduleNextTick(service, handler, 600L)
            return
        }
        val now = System.currentTimeMillis()
        if (now < nextActionAt) {
            scheduleNextTick(service, handler, (nextActionAt - now) + 120L)
            return
        }

        val dm = service.resources.displayMetrics
        val screenH = dm.heightPixels
        val screenW = dm.widthPixels

        when (step) {
            "OPEN_DM" -> {
                if (findSearchBoxOrBtn(root, 0, screenH) != null && isInstagramDmScreen(root)) {
                    step = "OPEN_SEARCH"
                    nextActionAt = now + 350L
                    scheduleNextTick(service, handler, 450L)
                    return
                }
                val dmBtn = findNodeByHints(
                    root,
                    listOf("message", "messages", "messenger", "direct", "chat", "মেসেজ"),
                    0,
                    maxY = (screenH * 0.25f).toInt()
                )
                if (dmBtn != null) {
                    clickNodeOrTap(service, dmBtn)
                    step = "OPEN_SEARCH"
                    nextActionAt = now + 1100L
                    scheduleNextTick(service, handler, 1200L)
                } else {
                    scheduleNextTick(service, handler, 600L)
                }
            }

            "OPEN_SEARCH" -> {
                val edit = findTopEditable(root, 0, screenH)
                if (edit != null) {
                    step = "TYPE_TARGET"
                    nextActionAt = now + 250L
                    scheduleNextTick(service, handler, 350L)
                    return
                }
                val searchBtn = findSearchBoxOrBtn(root, 0, screenH)
                if (searchBtn != null) {
                    clickNodeOrTap(service, searchBtn)
                    step = "TYPE_TARGET"
                    nextActionAt = now + 800L
                    scheduleNextTick(service, handler, 900L)
                } else {
                    scheduleNextTick(service, handler, 600L)
                }
            }

            "TYPE_TARGET" -> {
                val edit = findTopEditable(root, 0, screenH)
                if (edit != null) {
                    if (setText(edit, targetName)) {
                        step = "CLICK_TARGET"
                        nextActionAt = now + 1200L
                        scheduleNextTick(service, handler, 1300L)
                    } else {
                        scheduleNextTick(service, handler, 500L)
                    }
                } else {
                    step = "OPEN_SEARCH"
                    nextActionAt = now + 400L
                    scheduleNextTick(service, handler, 500L)
                }
            }

            "CLICK_TARGET" -> {
                val row = findMatchingChatRow(root, targetName, 0, screenH, screenW)
                if (row != null) {
                    val r = Rect()
                    row.getBoundsInScreen(r)
                    // প্রোফাইল ছবি (বাম পাশে) এড়িয়ে সরাসরি চ্যাটের নামের ওপর (৫৫% ডানে) ট্যাপ করবে
                    if (Build.VERSION.SDK_INT >= 24 && r.height() > 15) {
                        tap(service, screenW * 0.55f, r.centerY().toFloat())
                    } else {
                        row.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    step = "TYPE_MSG"
                    nextActionAt = now + 1100L
                    scheduleNextTick(service, handler, 1200L)
                } else {
                    scheduleNextTick(service, handler, 600L)
                }
            }

            "TYPE_MSG" -> {
                val msgBox = findBottomEditable(root, 0, screenH)
                if (msgBox != null) {
                    if (setText(msgBox, messageText)) {
                        step = "CLICK_SEND"
                        nextActionAt = now + 500L
                        scheduleNextTick(service, handler, 600L)
                    } else {
                        scheduleNextTick(service, handler, 500L)
                    }
                } else {
                    scheduleNextTick(service, handler, 600L)
                }
            }

            "CLICK_SEND" -> {
                val sendBtn = findSendButton(root, 0, screenH)
                if (sendBtn != null) {
                    clear()
                    handler.postDelayed({
                        clickNodeOrTap(service, sendBtn)
                    }, 150)
                } else {
                    scheduleNextTick(service, handler, 500L)
                }
            }
        }
    }

    private fun tap(service: AccessibilityService, x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < 24) return
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 70L))
            .build()
        service.dispatchGesture(g, null, null)
    }

    private fun clickNodeOrTap(service: AccessibilityService, node: AccessibilityNodeInfo) {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.width() > 10 && r.height() > 10) {
            tap(service, r.centerX().toFloat(), r.centerY().toFloat())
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
        screenH: Int,
        screenW: Int
    ): AccessibilityNodeInfo? {
        if (n == null || depth > 25 || target.isBlank()) return null
        val q = target.trim().lowercase(Locale.ROOT)
        val firstWord = q.split(" ").firstOrNull { it.length >= 2 } ?: q
        if (!n.isEditable && n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
            val isAvatar = id.contains("photo") || id.contains("avatar") || id.contains("picture") ||
                id.contains("profile_image") || (r.right < screenW * 0.25f)

            if (!isAvatar && r.top > screenH * 0.16f && r.bottom < screenH * 0.85f) {
                val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val matched = t.contains(q) || d.contains(q) ||
                    (firstWord.length >= 3 && (t.contains(firstWord) || d.contains(firstWord)))
                if (matched) return n
            }
        }
        for (i in 0 until n.childCount) {
            val res = findMatchingChatRow(n.getChild(i), target, depth + 1, screenH, screenW)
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