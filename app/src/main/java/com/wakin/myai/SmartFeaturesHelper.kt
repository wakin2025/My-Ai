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
import kotlin.math.abs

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
    @Volatile var extraText = ""
    @Volatile var targetIndex = 1
    @Volatile var pendingUntil = 0L
    @Volatile var readyAt = 0L
    @Volatile var stage = 0

    private val seenItems = LinkedHashSet<String>()
    @Volatile private var scrollCount = 0
    @Volatile private var noNewScrolls = 0
    @Volatile private var tickScheduled = false

    fun arm(action: String, text: String = "", index: Int = 1, extra: String = "") {
        pendingAction = action.trim().lowercase(Locale.ROOT)
        commentText = text.trim()
        extraText = extra.trim()
        targetIndex = maxOf(1, index)
        val now = System.currentTimeMillis()
        readyAt = now + 450L
        pendingUntil = now + 22_000L
        stage = 0
        seenItems.clear()
        scrollCount = 0
        noNewScrolls = 0
        tickScheduled = false
    }

    fun isPending(): Boolean = pendingAction.isNotEmpty() && System.currentTimeMillis() < pendingUntil

    fun clear() {
        pendingAction = ""
        commentText = ""
        extraText = ""
        targetIndex = 1
        pendingUntil = 0L
        stage = 0
        seenItems.clear()
        scrollCount = 0
        noNewScrolls = 0
        tickScheduled = false
    }

    private fun scheduleTick(service: AccessibilityService, handler: Handler, delayMs: Long) {
        if (!isPending() || tickScheduled) return
        tickScheduled = true
        handler.postDelayed({
            tickScheduled = false
            if (!isPending()) return@postDelayed
            val fresh = service.rootInActiveWindow
            if (fresh != null) {
                tryHandle(service, fresh, handler)
            } else {
                scheduleTick(service, handler, 500L)
            }
        }, maxOf(250L, delayMs))
    }

    fun tryHandle(service: AccessibilityService, root: AccessibilityNodeInfo?, handler: Handler): Boolean {
        if (!isPending() || root == null) return false
        val pkg = root.packageName?.toString() ?: return false
        if (pkg == service.packageName || pkg.contains("systemui")) {
            scheduleTick(service, handler, 500L)
            return false
        }

        val now = System.currentTimeMillis()
        if (now < readyAt) {
            scheduleTick(service, handler, (readyAt - now) + 100L)
            return true
        }

        val dm = service.resources.displayMetrics
        val screenH = dm.heightPixels
        val screenW = dm.widthPixels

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
                    clickAndTapNode(service, btn)
                    return true
                }
                scheduleTick(service, handler, 600L)
                return false
            }

            "open_search" -> {
                val edit = findTopEditable(root, 0, screenH)
                if (edit != null) {
                    clear()
                    edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return true
                }
                if (triggerSearchOpen(service, root, pkg, screenW, screenH)) {
                    clear()
                    return true
                }
                scheduleTick(service, handler, 600L)
                return false
            }

            // সার্চ বার বন্ধ থাকলে খুলবে, আর লেখা থাকলে সাবমিট করবে
            "smart_search" -> {
                val edit = findTopEditable(root, 0, screenH)
                if (edit != null) {
                    val cur = (edit.text?.toString() ?: "").trim()
                    val curLow = cur.lowercase(Locale.ROOT)
                    val isPlaceholder = cur.isEmpty() || curLow == "search" ||
                        curLow.startsWith("search ") || curLow.contains("ask meta ai") || curLow == "খুঁজুন"
                    if (!isPlaceholder) {
                        clear()
                        submitActiveSearch(service, root, edit)
                        return true
                    }
                    clear()
                    edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return true
                }
                if (triggerSearchOpen(service, root, pkg, screenW, screenH)) {
                    clear()
                    return true
                }
                scheduleTick(service, handler, 600L)
                return false
            }

            "type_text" -> {
                val edit = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && it.isVisibleToUser }
                    ?: findTopEditable(root, 0, screenH)
                    ?: findBottomEditable(root, 0, screenH)
                    ?: findEditable(root, 0)
                if (edit != null) {
                    if (setEditText(service, edit, commentText)) {
                        clear()
                        return true
                    }
                }
                // যদি এখনো সার্চ বার খোলা না থাকে, আগে সার্চ আইকনে ক্লিক করে তারপর লিখবে
                if (stage == 0 && triggerSearchOpen(service, root, pkg, screenW, screenH)) {
                    stage = 1
                    readyAt = System.currentTimeMillis() + 850L
                    scheduleTick(service, handler, 950L)
                    return true
                }
                scheduleTick(service, handler, 500L)
                return false
            }

            "submit_search" -> {
                val edit = findTopEditable(root, 0, screenH)
                clear()
                submitActiveSearch(service, root, edit)
                return true
            }

            // ১ থেকে যেকোনো নাম্বার (৫, ১০, ১০০...) পর্যন্ত স্ক্রল করে ক্লিক করবে
            "click_nth" -> {
                val visible = collectVisibleListItems(root, (screenH * 0.14f).toInt(), (screenH * 0.90f).toInt())
                var addedNew = 0
                for ((sig, node) in visible) {
                    if (seenItems.add(sig)) {
                        addedNew++
                        if (seenItems.size == targetIndex) {
                            clear()
                            clickAndTapNode(service, node)
                            return true
                        }
                    }
                }

                if (addedNew == 0) noNewScrolls++ else noNewScrolls = 0
                if (noNewScrolls >= 5 || scrollCount >= targetIndex + 18) {
                    clear()
                    return false
                }
                scrollCount++
                pendingUntil = System.currentTimeMillis() + 20_000L
                readyAt = System.currentTimeMillis() + 900L
                swipe(service, 0.50f, 0.78f, 0.50f, 0.24f)
                scheduleTick(service, handler, 950L)
                return true
            }

            // WhatsApp / Instagram / Messenger-এ যেকোনো নামের চ্যাট খোলা (এবং চাইলে মেসেজ লেখা)
            "open_chat", "chat_and_type" -> {
                val wantType = (pendingAction == "chat_and_type")
                when (stage) {
                    0 -> {
                        val row = findMatchingChatRow(root, commentText, 0, screenH, screenW)
                        if (row != null) {
                            tapChatRow(service, row, screenW)
                            if (wantType) {
                                stage = 3
                                readyAt = System.currentTimeMillis() + 1100L
                                scheduleTick(service, handler, 1200L)
                            } else {
                                clear()
                            }
                            return true
                        }
                        if (pkg.contains("instagram")) {
                            val dmBtn = findButton(
                                root,
                                listOf("message", "messages", "messenger", "direct", "chat", "মেসেজ"),
                                listOf("like", "comment", "share"),
                                0
                            )
                            if (dmBtn != null && findSearchTrigger(root, 0, screenH) == null) {
                                clickAndTapNode(service, dmBtn)
                                readyAt = System.currentTimeMillis() + 1100L
                                scheduleTick(service, handler, 1200L)
                                return true
                            }
                        }
                        val edit = findTopEditable(root, 0, screenH)
                        if (edit != null) {
                            stage = 1
                            readyAt = System.currentTimeMillis() + 250L
                            scheduleTick(service, handler, 350L)
                            return true
                        }
                        if (triggerSearchOpen(service, root, pkg, screenW, screenH)) {
                            stage = 1
                            readyAt = System.currentTimeMillis() + 850L
                            scheduleTick(service, handler, 950L)
                            return true
                        }
                        scheduleTick(service, handler, 600L)
                        return false
                    }
                    1 -> {
                        val edit = findTopEditable(root, 0, screenH)
                        if (edit != null && setEditText(service, edit, commentText)) {
                            stage = 2
                            readyAt = System.currentTimeMillis() + 1200L
                            scheduleTick(service, handler, 1300L)
                            return true
                        }
                        scheduleTick(service, handler, 500L)
                        return false
                    }
                    2 -> {
                        val row = findMatchingChatRow(root, commentText, 0, screenH, screenW)
                        if (row != null) {
                            tapChatRow(service, row, screenW)
                            if (wantType) {
                                stage = 3
                                readyAt = System.currentTimeMillis() + 1100L
                                scheduleTick(service, handler, 1200L)
                            } else {
                                clear()
                            }
                            return true
                        }
                        scheduleTick(service, handler, 600L)
                        return false
                    }
                    3 -> {
                        val msgBox = findBottomEditable(root, 0, screenH) ?: findEditable(root, 0)
                        if (msgBox != null && setEditText(service, msgBox, extraText)) {
                            clear()
                            return true
                        }
                        scheduleTick(service, handler, 600L)
                        return false
                    }
                }
            }

            "click_send" -> {
                val sendBtn = findSendButton(root, 0, screenH)
                if (sendBtn != null) {
                    clear()
                    clickAndTapNode(service, sendBtn)
                    return true
                }
                scheduleTick(service, handler, 500L)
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
                    clickAndTapNode(service, btn)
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
                    setEditText(service, edit, clip)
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
                    clickAndTapNode(service, btn)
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
                        clickAndTapNode(service, cBtn)
                        scheduleTick(service, handler, 1150L)
                        return true
                    }
                    return false
                }
                if (stage == 1) {
                    val edit = findEditable(root, 0) ?: return false
                    if (setEditText(service, edit, commentText)) {
                        stage = 2
                        readyAt = System.currentTimeMillis() + 700L
                        scheduleTick(service, handler, 850L)
                        return true
                    }
                    return false
                }
                if (stage == 2) {
                    val postBtn = findButton(root, listOf("post", "send", "পোস্ট", "পাঠান"), listOf("cancel", "close"), 0)
                    if (postBtn != null) {
                        clear()
                        clickAndTapNode(service, postBtn)
                        return true
                    }
                    clear()
                    return true
                }
            }
        }
        return false
    }

    private fun triggerSearchOpen(
        service: AccessibilityService,
        root: AccessibilityNodeInfo,
        pkg: String,
        screenW: Int,
        screenH: Int
    ): Boolean {
        val btn = findSearchTrigger(root, 0, screenH)
        if (btn != null) {
            val r = Rect()
            btn.getBoundsInScreen(r)
            btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (Build.VERSION.SDK_INT >= 24 && r.width() > 8 && r.height() > 8) {
                tap(service, r.centerX().toFloat(), r.centerY().toFloat())
            }
            return true
        }
        // YouTube-এর টপ-রাইট সার্চ আইকনের ফলব্যাক কো-অর্ডিনেট
        if (Build.VERSION.SDK_INT >= 24 && (pkg.contains("youtube") || pkg.contains("vanced"))) {
            tap(service, screenW * 0.87f, screenH * 0.085f)
            return true
        }
        return false
    }

    private fun submitActiveSearch(service: AccessibilityService, root: AccessibilityNodeInfo, edit: AccessibilityNodeInfo?) {
        if (edit != null && Build.VERSION.SDK_INT >= 30) {
            if (edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return
            }
        }
        val items = collectVisibleListItems(root, 180, 760)
        if (items.isNotEmpty()) {
            clickAndTapNode(service, items[0].second)
            return
        }
        val btn = findButton(root, listOf("search", "go", "done", "খুঁজুন"), listOf("voice", "clear"), 0)
        if (btn != null) clickAndTapNode(service, btn)
    }

    private fun collectVisibleListItems(
        root: AccessibilityNodeInfo,
        minTop: Int,
        maxBottom: Int
    ): List<Pair<String, AccessibilityNodeInfo>> {
        val raw = ArrayList<Triple<Int, String, AccessibilityNodeInfo>>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 22) return
            if (n.isVisibleToUser && n.isClickable && !n.isEditable) {
                val r = Rect()
                n.getBoundsInScreen(r)
                val label = collectShortLabel(n, 0).lowercase(Locale.ROOT)
                val isAd = label.contains("sponsored") || label.contains("install") ||
                    label.contains("showing results") || label.contains("search instead") ||
                    label.contains("explore(ad)")
                if (!isAd && r.top >= minTop && r.bottom <= maxBottom && r.width() > 240 && r.height() in 70..950) {
                    if (raw.none { abs(it.first - r.top) < 65 }) {
                        val sig = label.ifBlank { "row_${scrollCount}_${r.top}_${r.height()}" }.take(80)
                        raw.add(Triple(r.top, sig, n))
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        raw.sortBy { it.first }
        return raw.map { Pair(it.second, it.third) }
    }

    private fun collectShortLabel(n: AccessibilityNodeInfo?, depth: Int): String {
        if (n == null || depth > 4) return ""
        val sb = StringBuilder()
        n.text?.let { if (it.isNotBlank()) sb.append(it).append(" ") }
        n.contentDescription?.let { if (it.isNotBlank()) sb.append(it).append(" ") }
        if (sb.length < 60) {
            for (i in 0 until n.childCount) {
                val sub = collectShortLabel(n.getChild(i), depth + 1)
                if (sub.isNotEmpty()) sb.append(sub).append(" ")
                if (sb.length >= 80) break
            }
        }
        return sb.toString().trim()
    }

    private fun findSearchTrigger(n: AccessibilityNodeInfo?, depth: Int, screenH: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < screenH * 0.35f) {
                val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                val isVoiceOrClear = d.contains("voice") || d.contains("clear")
                val match = !isVoiceOrClear && (
                    t.contains("search") || t.contains("খুঁজুন") || t.contains("ask meta ai") ||
                        d.contains("search") || d.contains("খুঁজুন") || id.contains("search")
                    )
                if (match) {
                    val c = clickableParent(n)
                    if (c != null) return c
                }
            }
        }
        for (i in 0 until n.childCount) {
            val res = findSearchTrigger(n.getChild(i), depth + 1, screenH)
            if (res != null) return res
        }
        return null
    }

    private fun findTopEditable(n: AccessibilityNodeInfo?, depth: Int, screenH: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isEditable && n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < screenH * 0.38f) return n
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
        val q = target.trim().removePrefix("@").lowercase(Locale.ROOT)
        val firstWord = q.split(" ").firstOrNull { it.length >= 2 } ?: q
        if (!n.isEditable && n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
            val isAvatar = id.contains("photo") || id.contains("avatar") || id.contains("picture") ||
                id.contains("profile_image") || (r.right < screenW * 0.25f)
            if (!isAvatar && r.top > screenH * 0.14f && r.bottom < screenH * 0.88f) {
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

    private fun tapChatRow(service: AccessibilityService, row: AccessibilityNodeInfo, screenW: Int) {
        val r = Rect()
        row.getBoundsInScreen(r)
        if (Build.VERSION.SDK_INT >= 24 && r.height() > 15) {
            tap(service, screenW * 0.55f, r.centerY().toFloat())
        } else {
            clickAndTapNode(service, row)
        }
    }

    private fun findSendButton(n: AccessibilityNodeInfo?, depth: Int, screenH: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isVisibleToUser && !n.isEditable) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top > screenH * 0.35f) {
                val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
                val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                val isSend = t == "send" || t == "পাঠান" ||
                    d == "send" || d == "send message" || d.contains("send") || d.contains("পাঠান") ||
                    id.endsWith(":id/send") || id.contains("send_button")
                if (isSend) {
                    val c = clickableParent(n)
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

    private fun setEditText(ctx: Context, edit: AccessibilityNodeInfo, text: String): Boolean {
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        // ফলব্যাক: ক্লিপবোর্ড পেস্ট
        return try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Nabo", text))
            edit.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Exception) {
            false
        }
    }

    private fun clickableParent(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = n
        var up = 0
        while (cur != null && up < 5) {
            if (cur.isClickable) return cur
            cur = cur.parent
            up++
        }
        return n
    }

    private fun tap(service: AccessibilityService, x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < 24) return
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 70L))
            .build()
        service.dispatchGesture(g, null, null)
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

    private fun clickAndTapNode(service: AccessibilityService, node: AccessibilityNodeInfo) {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (Build.VERSION.SDK_INT >= 24 && rect.width() > 10 && rect.height() > 10) {
            tap(service, rect.centerX().toFloat(), rect.centerY().toFloat())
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
                return clickableParent(n)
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