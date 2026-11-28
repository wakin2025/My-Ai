package com.wakin.myai

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------------------------------------------------------
// 1. Dark / Light Theme Store
// ---------------------------------------------------------------
object ThemeStore {
    private const val PREFS = "myai_theme"
    private const val KEY_DARK = "is_dark"

    fun isDark(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DARK, true)

    fun toggle(ctx: Context): Boolean {
        val next = !isDark(ctx)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DARK, next).apply()
        return next
    }
}

// ---------------------------------------------------------------
// 2. Chat History Persistence (App bondho korleo chat thakbe)
// ---------------------------------------------------------------
object ChatHistoryStore {
    private const val PREFS = "myai_chat_history"
    private const val KEY_UI = "ui_messages"
    private const val KEY_API = "api_history"

    class UiMsg(val role: String, val text: String)

    fun saveUi(ctx: Context, list: List<UiMsg>) {
        val arr = JSONArray()
        val trimmed = if (list.size > 80) list.takeLast(80) else list
        for (m in trimmed) {
            arr.put(JSONObject().put("r", m.role).put("t", m.text))
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_UI, arr.toString()).apply()
    }

    fun loadUi(ctx: Context): MutableList<UiMsg> {
        val out = ArrayList<UiMsg>()
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_UI, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(UiMsg(o.optString("r", "note"), o.optString("t", "")))
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun saveApiHistory(ctx: Context, history: JSONArray) {
        val out = JSONArray()
        val start = maxOf(0, history.length() - 30)
        for (i in start until history.length()) {
            out.put(history.get(i))
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_API, out.toString()).apply()
    }

    fun loadApiHistory(ctx: Context): JSONArray {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_API, "[]") ?: "[]"
        return try { JSONArray(raw) } catch (e: Exception) { JSONArray() }
    }

    fun clearAll(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}

// ---------------------------------------------------------------
// 3. Instant WhatsApp & SMS Sender
// ---------------------------------------------------------------
object InstantMsgHelper {
    fun sendWhatsAppNow(ctx: Context, name: String, number: String, message: String): Boolean {
        WishState.arm(name, false)
        if (PinStore.hasApp(ctx)) PinTyper.armApp()
        val uri = Uri.parse("https://wa.me/$number?text=" + Uri.encode(message))
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try {
                val i = Intent(Intent.ACTION_VIEW, uri).apply {
                    setPackage(pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(i)
                return true
            } catch (e: Exception) {
            }
        }
        return false
    }

    fun sendSmsNow(ctx: Context, number: String, message: String): Boolean {
        return try {
            val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(i)
            true
        } catch (e: Exception) {
            false
        }
    }
}

// ---------------------------------------------------------------
// 4. Device Status (Battery & Silent / Vibrate / Ring Mode)
// ---------------------------------------------------------------
object DeviceStatusHelper {
    fun getBatteryInfo(ctx: Context): String {
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return "ব্যাটারির তথ্য পাওয়া যায়নি।"
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val chText = if (charging) "এখন চার্জ হচ্ছে।" else "চার্জে লাগানো নেই।"
        return if (pct >= 0) "ফোনের ব্যাটারি এখন $pct পার্সেন্ট, $chText" else "ব্যাটারির তথ্য পাওয়া যায়নি।"
    }

    fun setRingerMode(ctx: Context, mode: String): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val target = when (mode.lowercase(Locale.ROOT)) {
            "silent", "mute" -> AudioManager.RINGER_MODE_SILENT
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        if (target == AudioManager.RINGER_MODE_SILENT && Build.VERSION.SDK_INT >= 23 &&
            !nm.isNotificationPolicyAccessGranted
        ) {
            try {
                val i = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (e: Exception) {
            }
            return "সাইলেন্ট মোড করার জন্য Do Not Disturb পারমিশন চালু করো।"
        }
        return try {
            am.ringerMode = target
            when (target) {
                AudioManager.RINGER_MODE_SILENT -> "ফোন সাইলেন্ট মোডে দেওয়া হয়েছে।"
                AudioManager.RINGER_MODE_VIBRATE -> "ফোন ভাইব্রেট মোডে দেওয়া হয়েছে।"
                else -> "ফোন রিং মোডে দেওয়া হয়েছে।"
            }
        } catch (e: Exception) {
            "রিংগার মোড পরিবর্তন করা যায়নি।"
        }
    }
}

// ---------------------------------------------------------------
// 5. Morning Briefing (Date + Weather + Alarms + Notifications)
// ---------------------------------------------------------------
object MorningBriefingHelper {
    fun build(ctx: Context, city: String = "Bhairab"): String {
        val dateStr = SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(Date())
        val sb = StringBuilder()
        sb.append("শুভ সকাল! আজ $dateStr। ")
        val weather = try { WeatherHelper.get(city) } catch (e: Exception) { "" }
        if (weather.isNotEmpty()) {
            sb.append("$city এর আবহাওয়া এখন $weather। ")
        }
        val alarms = Alarms.describe(ctx)
        if (alarms.isNotEmpty() && !alarms.contains("nai", ignoreCase = true)) {
            sb.append("তোমার অ্যালার্ম বা টাস্ক: ${alarms.replace("\n", ", ")}। ")
        }
        val notifs = try { NotifStore.readSummary(ctx) } catch (e: Exception) { "" }
        if (notifs.isNotEmpty()) {
            sb.append("নতুন নোটিফিকেশন: ${notifs.take(150)}।")
        } else {
            sb.append("কোনো নতুন মেসেজ নেই। দিনটা সুন্দর কাটুক!")
        }
        return sb.toString()
    }
}