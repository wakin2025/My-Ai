package com.wakin.myai

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

// ---------------------------------------------------------------
// 1. Settings PIN Lock Store
// ---------------------------------------------------------------
object SettingsLockStore {
    private const val PREFS = "myai_settings_lock"
    private const val KEY_PIN = "pin"

    fun hasPin(ctx: Context): Boolean =
        !ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PIN, "").isNullOrEmpty()

    fun setPin(ctx: Context, pin: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PIN, pin).apply()
    }

    fun clearPin(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PIN).apply()
    }

    fun check(ctx: Context, input: String): Boolean {
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PIN, "") ?: ""
        return saved.isNotEmpty() && saved == input
    }
}

// ---------------------------------------------------------------
// 2. Expense Tracker Store
// ---------------------------------------------------------------
object ExpenseStore {
    private const val PREFS = "myai_expenses"
    private const val KEY = "list"

    private fun currentMonth(): String = SimpleDateFormat("yyyy-MM", Locale.ENGLISH).format(Date())

    private fun load(ctx: Context): JSONArray {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        return try { JSONArray(s) } catch (e: Exception) { JSONArray() }
    }

    private fun save(ctx: Context, arr: JSONArray) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    fun add(ctx: Context, amount: Int, note: String): String {
        val arr = load(ctx)
        val date = SimpleDateFormat("d MMM", Locale.ENGLISH).format(Date())
        arr.put(
            JSONObject()
                .put("amount", amount)
                .put("note", note.ifBlank { "Khoroch" })
                .put("month", currentMonth())
                .put("date", date)
        )
        save(ctx, arr)
        return "$amount টাকা ($note) খরচের তালিকায় যোগ করেছি।"
    }

    fun summary(ctx: Context): String {
        val arr = load(ctx)
        val m = currentMonth()
        var total = 0
        val items = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("month") == m) {
                val amt = o.optInt("amount", 0)
                total += amt
                items.add("${o.optString("date")}: ${o.optString("note")} - $amt টাকা")
            }
        }
        if (items.isEmpty()) return "এই মাসে এখনো কোনো খরচ যোগ করা হয়নি।"
        val recent = items.takeLast(6).joinToString("\n")
        return "এই মাসে মোট খরচ $total টাকা।\nশেষ খরচগুলো:\n$recent"
    }

    fun clear(ctx: Context) {
        save(ctx, JSONArray())
    }
}

// ---------------------------------------------------------------
// 3. To-Do List Store
// ---------------------------------------------------------------
object TodoStore {
    private const val PREFS = "myai_todos"
    private const val KEY = "list"

    private fun load(ctx: Context): JSONArray {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        return try { JSONArray(s) } catch (e: Exception) { JSONArray() }
    }

    private fun save(ctx: Context, arr: JSONArray) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    fun add(ctx: Context, task: String): String {
        val arr = load(ctx)
        arr.put(task.trim())
        save(ctx, arr)
        return "টু-ডু লিস্টে যোগ করেছি: $task"
    }

    fun list(ctx: Context): String {
        val arr = load(ctx)
        if (arr.length() == 0) return "তোমার টু-ডু লিস্ট এখন খালি।"
        val sb = StringBuilder("তোমার টু-ডু লিস্ট:\n")
        for (i in 0 until arr.length()) {
            sb.append("${i + 1})${arr.getString(i)}\n")
        }
        return sb.toString().trim()
    }

    fun clear(ctx: Context): String {
        save(ctx, JSONArray())
        return "টু-ডু লিস্টের সব কাজ মুছে দিয়েছি।"
    }
}

// ---------------------------------------------------------------
// 4. Offline Instant Commands & Routines (Zero Delay)
// ---------------------------------------------------------------
object OfflineCommandHelper {
    class Result(val reply: String, val note: String, val silent: Boolean = false)

    fun tryHandle(ctx: Context, rawText: String): Result? {
        val t = rawText.trim().lowercase(Locale.ROOT)

        // Routine 1: Sleep Mode ("Ghumate jachhi" / "Sleep mode")
        if (t.contains("ঘুমাতে যাচ্ছি") || t.contains("ghumate jachhi") || t.contains("sleep mode")) {
            PhoneControl.setTorch(ctx, false)
            DeviceStatusHelper.setRingerMode(ctx, "silent")
            val alarmTime = Alarms.setAt(ctx, 7, 0, "Morning Alarm")
            return Result(
                "শুভ রাত্রি! ফোন সাইলেন্ট করেছি, টর্চ বন্ধ করেছি আর সকাল ৭টায় অ্যালার্ম দিয়েছি।",
                "Routine: Sleep Mode (Alarm: ${Alarms.format(alarmTime)})"
            )
        }

        // Routine 2: Office Mode
        if (t.contains("অফিস মোড") || t.contains("office mode")) {
            DeviceStatusHelper.setRingerMode(ctx, "normal")
            val notifs = try { NotifStore.readSummary(ctx) } catch (e: Exception) { "" }
            val msg = if (notifs.isNotEmpty()) {
                "অফিস মোড চালু! ফোন রিং মোডে আছে। শেষ নোটিফিকেশন: ${notifs.take(120)}"
            } else {
                "অফিস মোড চালু! ফোন রিং মোডে দেওয়া হয়েছে, কোনো নতুন মেসেজ নেই।"
            }
            return Result(msg, "Routine: Office Mode")
        }

        // Instant Torch ON/OFF
        if ((t.contains("টর্চ") || t.contains("torch") || t.contains("flashlight")) &&
            (t.contains("চালু") || t.contains("অন") || t.contains("জ্বালাও") || t.contains("on"))
        ) {
            val ok = PhoneControl.setTorch(ctx, true)
            return Result(if (ok) "" else "টর্চ চালু করা যায়নি।", if (ok) "Offline: Torch ON" else "", silent = ok)
        }
        if ((t.contains("টর্চ") || t.contains("torch") || t.contains("flashlight")) &&
            (t.contains("বন্ধ") || t.contains("অফ") || t.contains("নিভাও") || t.contains("off"))
        ) {
            val ok = PhoneControl.setTorch(ctx, false)
            return Result(if (ok) "" else "টর্চ বন্ধ করা যায়নি।", if (ok) "Offline: Torch OFF" else "", silent = ok)
        }

        // Instant Battery Check
        if (t.contains("ব্যাটারি") || t.contains("battery") || t.contains("চার্জ কত")) {
            return Result(DeviceStatusHelper.getBatteryInfo(ctx), "Offline: Battery")
        }

        // Instant Silent / Vibrate / Ring
        if (t == "সাইলেন্ট করো" || t == "ফোন সাইলেন্ট করো" || t == "silent mode" || t == "silent koro") {
            return Result(DeviceStatusHelper.setRingerMode(ctx, "silent"), "Offline: Silent")
        }
        if (t == "ভাইব্রেট করো" || t == "vibrate mode" || t == "vibrate koro") {
            return Result(DeviceStatusHelper.setRingerMode(ctx, "vibrate"), "Offline: Vibrate")
        }
        if (t == "রিং মোড" || t == "রিং মোড করো" || t == "ring mode" || t == "normal mode") {
            return Result(DeviceStatusHelper.setRingerMode(ctx, "normal"), "Offline: Ring")
        }

        return null
    }
}

// ---------------------------------------------------------------
// 5. Messenger-style Floating Nabo Bubble (Drag + Bottom X to Close)
// ---------------------------------------------------------------
class FloatingBubbleService : Service() {

    companion object {
        @Volatile var running = false
    }

    private lateinit var wm: WindowManager
    private var bubbleView: TextView? = null
    private var closeView: TextView? = null
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var closeParams: WindowManager.LayoutParams

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate() {
        super.onCreate()
        running = true
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val overlayType = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Bottom-center red X dismiss target (hidden until dragging)
        closeView = TextView(this).apply {
            text = "✕"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC D32F2F".replace(" ", "")))
                setStroke(dp(2), Color.WHITE)
            }
            visibility = View.GONE
        }
        closeParams = WindowManager.LayoutParams(
            dp(56), dp(56), overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(40)
        }
        wm.addView(closeView, closeParams)

        // Draggable Floating "N" Bubble
        bubbleView = TextView(this).apply {
            text = "N"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1976D2"))
                setStroke(dp(2), Color.WHITE)
            }
        }
        bubbleParams = WindowManager.LayoutParams(
            dp(54), dp(54), overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(220)
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        bubbleView?.setOnTouchListener { _, event ->
            val dm = resources.displayMetrics
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = bubbleParams.x
                    initY = bubbleParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        closeView?.visibility = View.VISIBLE
                    }
                    bubbleParams.x = initX + dx
                    bubbleParams.y = initY + dy
                    wm.updateViewLayout(bubbleView, bubbleParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    closeView?.visibility = View.GONE
                    if (!moved) {
                        // Tap: open Nabo and start listening
                        val i = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra("wake", true)
                        }
                        startActivity(i)
                    } else {
                        // Check if dropped near bottom-center X to dismiss
                        val inBottomZone = event.rawY > dm.heightPixels * 0.80f
                        val inCenterX = abs(event.rawX - dm.widthPixels / 2f) < dm.widthPixels * 0.25f
                        if (inBottomZone && inCenterX) {
                            stopSelf()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        wm.addView(bubbleView, bubbleParams)
    }

    override fun onDestroy() {
        running = false
        try { bubbleView?.let { wm.removeView(it) } } catch (e: Exception) {}
        try { closeView?.let { wm.removeView(it) } } catch (e: Exception) {}
        super.onDestroy()
    }
}