package com.wakin.myai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.telephony.TelephonyManager
import android.util.Base64
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object WishState {
    @Volatile var pendingUntil = 0L
    @Volatile var sent = false
    @Volatile var name = ""
    @Volatile var lockAfter = false

    fun arm(n: String, shouldLock: Boolean) {
        name = n
        sent = false
        lockAfter = shouldLock
        pendingUntil = System.currentTimeMillis() + 70_000L
    }

    fun isPending() = !sent && System.currentTimeMillis() < pendingUntil

    fun clear() {
        pendingUntil = 0L
        lockAfter = false
    }
}

object AutoTask {
    @Volatile var mode = ""
    @Volatile var targetPkg = ""
    @Volatile var text = ""
    @Volatile var until = 0L
    @Volatile var readyAt = 0L
    @Volatile var lastClick = 0L
    @Volatile var switchedMusicTab = false
    @Volatile var playTapCount = 0

    fun armSearch(pkg: String, query: String) {
        mode = "search"
        targetPkg = pkg
        text = query
        readyAt = 0L
        until = System.currentTimeMillis() + 18_000L
        lastClick = 0L
        switchedMusicTab = false
        playTapCount = 0
    }

    fun armType(t: String) {
        mode = "type"
        targetPkg = ""
        text = t
        readyAt = 0L
        until = System.currentTimeMillis() + 15_000L
        lastClick = 0L
        switchedMusicTab = false
        playTapCount = 0
    }

    fun armPlayResult(pkg: String, query: String) {
        mode = "play_result"
        targetPkg = pkg
        text = query
        val now = System.currentTimeMillis()
        readyAt = now + 2200L
        until = now + 32_000L
        lastClick = 0L
        switchedMusicTab = false
        playTapCount = 0
    }

    fun armSearchAndPlay(pkg: String, query: String) {
        mode = "search_and_play"
        targetPkg = pkg
        text = query
        readyAt = 0L
        until = System.currentTimeMillis() + 34_000L
        lastClick = 0L
        switchedMusicTab = false
        playTapCount = 0
    }

    fun isActive() = mode.isNotEmpty() && System.currentTimeMillis() < until

    fun clear() {
        mode = ""
        targetPkg = ""
        text = ""
        until = 0L
        switchedMusicTab = false
        playTapCount = 0
    }
}

object AppHelper {
    class AppInfo(val label: String, val pkg: String)

    private val ALIASES = mapOf(
        "yt" to "youtube", "ইউটিউব" to "youtube",
        "vanced" to "youtube vanced", "ভ্যান্সড" to "youtube vanced",
        "youtube vance" to "youtube vanced", "ইউটিউব ভ্যান্স" to "youtube vanced",
        "ইউটিউব ভ্যান্সড" to "youtube vanced", "revanced" to "revanced",
        "playit" to "playit", "play it" to "playit", "প্লে ইট" to "playit",
        "প্লেইট" to "playit", "প্লেট" to "playit", "plate" to "playit",
        "fb" to "facebook", "ফেসবুক" to "facebook",
        "wp" to "whatsapp", "হোয়াটসঅ্যাপ" to "whatsapp", "হোয়াটসঅ্যাপ" to "whatsapp",
        "মেসেঞ্জার" to "messenger",
        "insta" to "instagram", "ইনস্টাগ্রাম" to "instagram",
        "ক্রোম" to "chrome",
        "প্লে স্টোর" to "play store", "playstore" to "play store",
        "সেটিংস" to "settings",
        "ক্যামেরা" to "camera",
        "গ্যালারি" to "gallery",
        "ক্যালকুলেটর" to "calculator",
        "স্পটিফাই" to "spotify",
        "টিকটক" to "tiktok",
        "টেলিগ্রাম" to "telegram",
        "দারাজ" to "daraz",
        "ম্যাপ" to "maps", "ম্যাপস" to "maps",
        "গুগল" to "google"
    )

    private fun armAppLockIfNeeded(ctx: Context, targetPkg: String = "") {
        if (PinStore.hasApp(ctx)) {
            PinTyper.armApp(targetPkg)
            WaSendService.instance?.kickPinRetry()
        }
    }

    fun findApp(ctx: Context, rawNames: List<String>): AppInfo? {
        val qs = ArrayList<String>()
        for (r in rawNames) {
            val s = r.trim().lowercase(Locale.ROOT)
            if (s.isNotEmpty()) {
                qs.add(s)
                ALIASES[s]?.let { qs.add(it) }
                if (s.contains("vance")) {
                    qs.add("vanced")
                    qs.add("revanced")
                }
            }
        }
        if (qs.isEmpty()) return null

        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0).map { ri ->
            AppInfo(ri.loadLabel(pm).toString(), ri.activityInfo.packageName)
        }

        val steps = listOf<(String, String) -> Boolean>(
            { l, q -> l == q },
            { l, q -> l.startsWith(q) },
            { l, q -> l.contains(q) },
            { l, q -> q.contains(l) && l.length >= 4 }
        )
        for (test in steps) {
            for (q in qs) {
                val hit = apps.firstOrNull { test(it.label.lowercase(Locale.ROOT), q) }
                if (hit != null) return hit
            }
        }
        for (q in qs) {
            val clean = q.replace(" ", "")
            if (clean.length >= 4) {
                val hit = apps.firstOrNull { it.pkg.lowercase(Locale.ROOT).contains(clean) }
                if (hit != null) return hit
            }
        }
        return null
    }

    fun openApp(ctx: Context, names: List<String>): AppInfo? {
        val app = findApp(ctx, names) ?: return null
        val i = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return null
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        armAppLockIfNeeded(ctx, app.pkg)
        ctx.startActivity(i)
        return app
    }

    private fun launchOfficialYouTubeSearch(ctx: Context, q: String): Boolean {
        return try {
            val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
            val i = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.google.android.youtube")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ctx.startActivity(i)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun searchInApp(ctx: Context, appNames: List<String>, query: String): String {
        val q = query.trim()
        val combined = appNames.joinToString(" ").lowercase(Locale.ROOT)

        if (combined.isBlank() || combined.contains("google") || combined.contains("chrome") ||
            combined.contains("গুগল") || combined.contains("ক্রোম")
        ) {
            armAppLockIfNeeded(ctx, "com.android.chrome")
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q)))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            return "Google-e search: $q"
        }

        if (combined.contains("play store") || combined.contains("playstore") || combined.contains("প্লে স্টোর")) {
            armAppLockIfNeeded(ctx, "com.android.vending")
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(q)))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                ctx.startActivity(i)
                return "Play Store-e search: $q"
            } catch (e: Exception) {}
        }

        if (combined.contains("map") || combined.contains("ম্যাপ")) {
            armAppLockIfNeeded(ctx, "com.google.android.apps.maps")
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(q)))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                ctx.startActivity(i)
                return "Maps-e search: $q"
            } catch (e: Exception) {}
        }

        val app = findApp(ctx, appNames) ?: return ""
        armAppLockIfNeeded(ctx, app.pkg)
        if (app.pkg == "com.google.android.youtube" && launchOfficialYouTubeSearch(ctx, q)) {
            return "${app.label}-e search: $q"
        }

        val launch = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return ""
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        AutoTask.armSearch(app.pkg, q)
        ctx.startActivity(launch)
        return "${app.label}-e search: $q"
    }

    fun playSong(ctx: Context, appNames: List<String>, song: String): String {
        val q = song.trim()

        val app = if (appNames.any { it.isNotBlank() }) {
            findApp(ctx, appNames)
        } else {
            findApp(ctx, listOf("youtube"))
        }

        if (app == null || app.pkg == "com.google.android.youtube") {
            armAppLockIfNeeded(ctx, "com.google.android.youtube")
            AutoTask.armPlayResult("com.google.android.youtube", q)
            return if (launchOfficialYouTubeSearch(ctx, q)) {
                "YouTube play: $q"
            } else ""
        }

        val launch = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return ""
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        armAppLockIfNeeded(ctx, app.pkg)
        AutoTask.armSearchAndPlay(app.pkg, q)
        ctx.startActivity(launch)
        return "${app.label} play: $q"
    }

    fun copyToClipboard(ctx: Context, text: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MyAI", text))
        } catch (e: Exception) {}
    }
}

object PinStore {
    private const val PREFS = "myai_pin"
    private const val KEY_SCREEN = "screen_blob"
    private const val KEY_APP = "app_blob"
    private const val ALIAS = "myai_pin_key"

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        val existing = ks.getKey(ALIAS, null)
        if (existing is SecretKey) return existing
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return kg.generateKey()
    }

    private fun hasKey(ctx: Context, key: String): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(key)

    private fun saveKey(ctx: Context, key: String, pin: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        val enc = c.doFinal(pin.toByteArray())
        val blob = Base64.encodeToString(c.iv + enc, Base64.NO_WRAP)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, blob).apply()
    }

    private fun getKey(ctx: Context, key: String): String? {
        val blob = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null)
            ?: return null
        return try {
            val all = Base64.decode(blob, Base64.NO_WRAP)
            val iv = all.copyOfRange(0, 12)
            val data = all.copyOfRange(12, all.size)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            String(c.doFinal(data))
        } catch (e: Exception) {
            null
        }
    }

    private fun clearKey(ctx: Context, key: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(key).apply()
    }

    fun hasScreen(ctx: Context) = hasKey(ctx, KEY_SCREEN)
    fun saveScreen(ctx: Context, pin: String) = saveKey(ctx, KEY_SCREEN, pin)
    fun getScreen(ctx: Context) = getKey(ctx, KEY_SCREEN)
    fun clearScreen(ctx: Context) = clearKey(ctx, KEY_SCREEN)

    fun hasApp(ctx: Context) = hasKey(ctx, KEY_APP)
    fun saveApp(ctx: Context, pin: String) = saveKey(ctx, KEY_APP, pin)
    fun getApp(ctx: Context) = getKey(ctx, KEY_APP)
    fun clearApp(ctx: Context) = clearKey(ctx, KEY_APP)
}

object PinTyper {
    @Volatile var armedUntil = 0L
    @Volatile var typing = false
    @Volatile var mode = "screen"
    @Volatile var targetPkg = ""
    @Volatile var seen = ""
    @Volatile var lastUsePassClick = 0L
    @Volatile var waitBoxUntil = 0L
    @Volatile var attempts = 0

    fun armScreen() {
        mode = "screen"
        targetPkg = ""
        armedUntil = System.currentTimeMillis() + 40_000L
        typing = false
        seen = ""
        lastUsePassClick = 0L
        waitBoxUntil = System.currentTimeMillis() + 1200L
        attempts = 0
    }

    fun armApp(pkg: String = "") {
        mode = "app"
        targetPkg = pkg
        armedUntil = System.currentTimeMillis() + 25_000L
        typing = false
        seen = ""
        lastUsePassClick = 0L
        waitBoxUntil = System.currentTimeMillis() + 900L
        attempts = 0
    }

    fun isArmed() = System.currentTimeMillis() < armedUntil

    fun disarm() {
        armedUntil = 0L
        typing = false
        targetPkg = ""
    }
}

object Wishes {
    private const val PREFS = "myai_wishes"
    private const val KEY = "list"
    private const val LOG = "log"

    private fun load(ctx: Context): JSONArray {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        return try { JSONArray(s) } catch (e: Exception) { JSONArray() }
    }

    private fun save(ctx: Context, arr: JSONArray) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    fun now(): String = SimpleDateFormat("d MMM hh:mm a", Locale.ENGLISH).format(Date())

    fun setLog(ctx: Context, text: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(LOG, text).apply()
    }

    private fun pending(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, WishReceiver::class.java)
        i.putExtra("id", id)
        return PendingIntent.getBroadcast(
            ctx, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun schedule(ctx: Context, id: Int, time: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val show = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(time, show), pending(ctx, id))
    }

    fun add(
        ctx: Context,
        hour: Int,
        minute: Int,
        name: String,
        number: String,
        message: String,
        platform: String = "whatsapp"
    ): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        val time = cal.timeInMillis
        val id = (System.currentTimeMillis() % 1_000_000_000L).toInt()
        val arr = load(ctx)
        arr.put(
            JSONObject()
                .put("id", id)
                .put("time", time)
                .put("name", name)
                .put("number", number)
                .put("message", message)
                .put("platform", platform)
        )
        save(ctx, arr)
        schedule(ctx, id, time)
        return time
    }

    fun take(ctx: Context, id: Int): JSONObject? {
        val arr = load(ctx)
        val out = JSONArray()
        var found: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getInt("id") == id) found = o else out.put(o)
        }
        save(ctx, out)
        return found
    }

    fun cancelAll(ctx: Context): Int {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val arr = load(ctx)
        for (i in 0 until arr.length()) {
            am.cancel(pending(ctx, arr.getJSONObject(i).getInt("id")))
        }
        save(ctx, JSONArray())
        return arr.length()
    }

    fun rescheduleAll(ctx: Context) {
        val arr = load(ctx)
        val out = JSONArray()
        val now = System.currentTimeMillis()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getLong("time") > now) {
                schedule(ctx, o.getInt("id"), o.getLong("time"))
                out.put(o)
            }
        }
        save(ctx, out)
    }

    fun describe(ctx: Context): String {
        val arr = load(ctx)
        val sb = StringBuilder()
        if (arr.length() == 0) {
            sb.append("Kono wish schedule kora nai")
        } else {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (i > 0) sb.append("\n")
                val plat = o.optString("platform", "whatsapp")
                sb.append(
                    "${i + 1}) ${Alarms.format(o.getLong("time"))} [$plat] - " +
                        "${o.optString("name")}: ${o.optString("message").take(40)}"
                )
            }
        }
        val log = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(LOG, "") ?: ""
        if (log.isNotEmpty()) sb.append("\nShesh wish: $log")
        return sb.toString()
    }
}

object WaContacts {
    class Match(val name: String, val number: String)
    class Found(val match: Match?, val ambiguous: List<String>)

    private const val WA_MIME = "vnd.android.cursor.item/vnd.com.whatsapp.profile"

    fun find(ctx: Context, names: List<String>): Found {
        val qs = names.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        if (qs.isEmpty()) return Found(null, emptyList())

        val wa = ArrayList<Match>()
        val ph = ArrayList<Match>()
        load(ctx, wa, ph)

        for (list in listOf(wa, ph)) {
            val r = pick(list, qs)
            if (r.match != null || r.ambiguous.isNotEmpty()) return r
        }
        return Found(null, emptyList())
    }

    private fun pick(list: List<Match>, qs: List<String>): Found {
        val steps = listOf<(String, String) -> Boolean>(
            { n, q -> n == q },
            { n, q -> n.contains(q) },
            { n, q -> q.length >= 5 && close(n, q) }
        )
        for (test in steps) {
            val hits = list.filter { m ->
                val n = m.name.lowercase(Locale.ROOT)
                qs.any { q -> test(n, q) }
            }
            val distinct = hits.distinctBy { it.number }
            if (distinct.size == 1) return Found(distinct[0], emptyList())
            if (distinct.size > 1) {
                return Found(null, distinct.map { it.name }.distinct().take(4))
            }
        }
        return Found(null, emptyList())
    }

    private fun close(name: String, q: String): Boolean {
        val words = name.split(" ", "-", ".", "_").filter { it.isNotEmpty() }
        val limit = maxOf(1, q.length / 4)
        return (words + name).any { lev(it, q) <= limit }
    }

    private fun lev(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }

    private fun load(ctx: Context, wa: MutableList<Match>, ph: MutableList<Match>) {
        ctx.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.DATA1),
            ContactsContract.Data.MIMETYPE + "=?",
            arrayOf(WA_MIME),
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val jid = c.getString(1) ?: continue
                val digits = jid.substringBefore("@").filter { ch -> ch.isDigit() }
                if (digits.length >= 8) wa.add(Match(name, digits))
            }
        }

        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null,
            null,
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val raw = c.getString(1) ?: continue
                val num = normalize(ctx, raw) ?: continue
                ph.add(Match(name, num))
            }
        }
    }

    private fun normalize(ctx: Context, raw: String): String? {
        val trimmed = raw.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < 7) return null
        if (trimmed.startsWith("+")) return digits
        if (digits.startsWith("00")) return digits.substring(2)

        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val iso = (tm.simCountryIso ?: "").lowercase(Locale.ROOT)
        val cc = mapOf(
            "bd" to "880", "in" to "91", "pk" to "92", "np" to "977", "lk" to "94",
            "ae" to "971", "sa" to "966", "my" to "60", "sg" to "65", "gb" to "44",
            "us" to "1", "ca" to "1", "au" to "61", "qa" to "974", "kw" to "965", "om" to "968"
        )[iso] ?: return null

        if (!digits.startsWith("0") && digits.length >= 11 && digits.startsWith(cc)) return digits
        return cc + digits.trimStart('0')
    }
}

class WishReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val w = Wishes.take(context, intent.getIntExtra("id", -1)) ?: return

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        @Suppress("DEPRECATION")
        val wl = pm.newWakeLock(
            PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "myai:wish"
        )
        wl.acquire(90_000L)

        val i = Intent(context, WishActivity::class.java)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        i.putExtra("name", w.optString("name"))
        i.putExtra("number", w.optString("number"))
        i.putExtra("message", w.optString("message"))
        i.putExtra("platform", w.optString("platform", "whatsapp"))
        context.startActivity(i)
    }
}

class WishBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Wishes.rescheduleAll(context)
        }
    }
}

class WishActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var unlocked = false
    private var wasLocked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )
        val name = intent.getStringExtra("name") ?: ""
        val number = intent.getStringExtra("number") ?: ""
        val message = intent.getStringExtra("message") ?: ""
        val platform = intent.getStringExtra("platform")?.ifBlank { "whatsapp" } ?: "whatsapp"

        setContentView(TextView(this).apply {
            text = "$platform-e message pathachhi: $name"
            textSize = 20f
            gravity = Gravity.CENTER
        })

        if (savedInstanceState == null) {
            handler.postDelayed({ unlockThenSend(platform, name, number, message) }, 900)
        }
    }

    private fun unlockThenSend(platform: String, name: String, number: String, message: String) {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardLocked) {
            wasLocked = false
            unlocked = true
            launchTarget(platform, name, number, message)
            return
        }
        wasLocked = true
        val savedPin = if (km.isKeyguardSecure && PinStore.hasScreen(this)) PinStore.getScreen(this) else null

        try {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    unlocked = true
                    PinTyper.disarm()
                    NaboAgent.stop("Phone unlocked")
                    handler.postDelayed({ launchTarget(platform, name, number, message) }, 900)
                }

                override fun onDismissError() {
                    failWish(name, "lock khola jayni (error)")
                }

                override fun onDismissCancelled() {
                    failWish(name, "lock khola cancel hoyeche")
                }
            })
        } catch (e: Exception) {
            failWish(name, "lock khola jayni")
            return
        }

        if (!savedPin.isNullOrEmpty()) {
            handler.postDelayed({
                if (!unlocked) {
                    val unlockGoal = "The phone is on the lock screen. Look at the screen elements or image to find where the PIN/password keypad numbers are. If there is a 'Use Password' or 'Enter PIN' button, click it first. Then tap the exact digits of the PIN '$savedPin' one by one in order, and press OK/Enter if needed. Once unlocked, return done."
                    NaboAgent.start(this, unlockGoal, 700L)
                }
            }, 1000L)
        }

        handler.postDelayed({
            if (!unlocked) {
                NaboAgent.stop("Unlock timeout")
                failWish(name, "AI diyeo PIN dewa jayni (timeout)")
            }
        }, 45_000)
    }

    private fun failWish(name: String, why: String) {
        if (unlocked) return
        PinTyper.disarm()
        Wishes.setLog(this, "${Wishes.now()} $name: $why")
        finish()
    }

    private fun launchTarget(platform: String, name: String, number: String, message: String) {
        val appPin = if (PinStore.hasApp(this)) PinStore.getApp(this) else null
        val appLockHint = if (!appPin.isNullOrEmpty()) {
            " If an App Lock / PIN screen appears while opening $platform, look at the keypad numbers and tap the digits '$appPin' in order to unlock it first."
        } else ""

        if (platform == "whatsapp" && number.isNotBlank()) {
            WishState.arm(name, wasLocked)
            if (PinStore.hasApp(this)) {
                PinTyper.armApp("com.whatsapp")
                WaSendService.instance?.kickPinRetry()
            }
            val uri = Uri.parse("https://wa.me/$number?text=" + Uri.encode(message))
            var ok = false
            for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
                try {
                    val i = Intent(Intent.ACTION_VIEW, uri)
                    i.setPackage(pkg)
                    startActivity(i)
                    ok = true
                    break
                } catch (e: Exception) {
                }
            }
            if (!ok) {
                Wishes.setLog(this, "${Wishes.now()} $name: WhatsApp khola jayni")
                finish()
                return
            }
            handler.postDelayed({
                if (!WishState.sent) {
                    Wishes.setLog(this, "${Wishes.now()} $name: Send button pai ni, pathano hoyni")
                    WishState.clear()
                }
                finish()
            }, 70_000)
            return
        }

        val agentGoal = "Open $platform.$appLockHint Then search for the chat, user, or group named '$name', click to open '$name', type the exact message '$message' into the message input box, and click the Send button. Once the message is sent, return done."
        Wishes.setLog(this, "${Wishes.now()} $name ($platform): AI Agent message pathachhe")
        NaboAgent.start(this, agentGoal, 900L)
        handler.postDelayed({ finish() }, 2000L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

class WaSendService : AccessibilityService() {

    companion object {
        @Volatile var instance: WaSendService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastBlockToast = 0L
    private var playRetryScheduled = false
    private var pinRetryScheduled = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onInterrupt() {}

    fun kickPinRetry() {
        schedulePinRetry(1000L)
    }

    fun isLockScreenVisible(): Boolean {
        val root = rootInActiveWindow ?: return PinTyper.isArmed()
        return isActualLockScreen(root)
    }

    private fun schedulePinRetry(delayMs: Long) {
        if (pinRetryScheduled || !PinTyper.isArmed()) return
        pinRetryScheduled = true
        handler.postDelayed({
            pinRetryScheduled = false
            if (PinTyper.isArmed() && !PinTyper.typing) {
                tryTypePin()
            }
        }, delayMs)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val rootNow = rootInActiveWindow

        ScreenReaderHelper.capture(rootNow, packageName)

        if (CallControlHelper.tryHandle(this, rootNow)) return

        if (ScreenActionHelper.tryHandle(this, rootNow, handler)) return

        if (!NaboAgent.running) {
            val activeTarget = if (AutoTask.isActive()) AutoTask.targetPkg else ""
            if (VancedHelper.tryDismissAd(this, rootNow, activeTarget)) {
                if (AutoTask.isActive()) schedulePlayRetry(700L)
                return
            }
        }
        if (UninstallLock.isLocked(this)) {
            checkUninstallBlock()
        }
        if (PinTyper.isArmed() && !PinTyper.typing) {
            tryTypePin()
        }
        if (!NaboAgent.running && AutoTask.isActive()) {
            handleAutoTask()
        }
        if (SocialMsgTask.isActive()) {
            if (rootNow != null && !isActualLockScreen(rootNow)) {
                SocialMsgTask.handle(this, rootNow, handler)
            }
        }
        if (!WishState.isPending()) return
        val root = rootNow ?: return
        val pkg = root.packageName?.toString() ?: ""
        if (!pkg.startsWith("com.whatsapp")) return

        val btn = findSend(root) ?: return
        if (btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val shouldLock = WishState.lockAfter
            WishState.sent = true
            WishState.lockAfter = false
            Wishes.setLog(this, "${Wishes.now()} ${WishState.name}: Send chapa holo")
            handler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_HOME)
                if (shouldLock && Build.VERSION.SDK_INT >= 28) {
                    handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) }, 800)
                }
            }, 2500)
        }
    }

    private fun checkUninstallBlock() {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT) ?: return
        if (pkg == packageName) return
        val isGuardPkg = pkg.contains("packageinstaller") || pkg.contains("settings") || pkg.contains("launcher")
        if (!isGuardPkg) return

        val screenText = collectText(root, 0).lowercase(Locale.ROOT)
        val hasMyAi = screenText.contains("myai") || screenText.contains("nabo")
        val hasDanger = screenText.contains("uninstall") || screenText.contains("আনইনস্টল") ||
            screenText.contains("force stop") || screenText.contains("delete")
        if (hasMyAi && hasDanger) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            val now = System.currentTimeMillis()
            if (now - lastBlockToast > 2500L) {
                lastBlockToast = now
                handler.post {
                    Toast.makeText(this, "Uninstall Locked! Age Nabo theke password diye OFF koro.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun collectText(n: AccessibilityNodeInfo?, depth: Int): String {
        if (n == null || depth > 14) return ""
        val sb = StringBuilder()
        n.text?.let { sb.append(it).append(" ") }
        n.contentDescription?.let { sb.append(it).append(" ") }
        for (i in 0 until n.childCount) {
            sb.append(collectText(n.getChild(i), depth + 1))
            if (sb.length > 600) break
        }
        return sb.toString()
    }

    private fun isAdText(s: String): Boolean {
        val low = s.lowercase(Locale.ROOT)
        return low.contains("shorts") || low.contains("ad ") || low.startsWith("ad") ||
            low.contains("remove ad") || low.contains("explore(ad)") || low.contains("muso") ||
            low.contains("sponsored") || low.contains("play now") || low.contains("install") ||
            low.contains("bubble pirate")
    }

    private fun schedulePlayRetry(delayMs: Long) {
        if (playRetryScheduled) return
        playRetryScheduled = true
        handler.postDelayed({
            playRetryScheduled = false
            if (AutoTask.isActive()) handleAutoTask()
        }, delayMs)
    }

    private fun handleAutoTask() {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: ""
        if (pkg.isEmpty() || pkg == packageName) return
        if (isActualLockScreen(root)) return

        val mode = AutoTask.mode
        val text = AutoTask.text

        if (mode == "play_result") {
            if (AutoTask.targetPkg.isNotEmpty() && pkg != AutoTask.targetPkg) return

            if (AutoTask.playTapCount > 0 && VancedHelper.isVideoAlreadyPlaying(root)) {
                AutoTask.clear()
                return
            }

            val now = System.currentTimeMillis()
            if (now < AutoTask.readyAt) {
                schedulePlayRetry((AutoTask.readyAt - now) + 150L)
                return
            }

            if (VancedHelper.tryDismissAd(this, root, AutoTask.targetPkg)) {
                AutoTask.readyAt = System.currentTimeMillis() + 600L
                schedulePlayRetry(700L)
                return
            }

            val openEdit = findEditable(root, 0)
            if (openEdit != null) {
                val sugg = findFirstSuggestion(root, text, 0)
                if (sugg != null) {
                    sugg.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    AutoTask.readyAt = System.currentTimeMillis() + 2000L
                    schedulePlayRetry(2200L)
                    return
                }
            }

            val screenTxt = collectText(root, 0).lowercase(Locale.ROOT)
            if (!AutoTask.switchedMusicTab && screenTxt.contains("no result found")) {
                val musicTab = findExactButton(root, listOf("my music", "music"), 0)
                if (musicTab != null) {
                    AutoTask.switchedMusicTab = true
                    musicTab.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    AutoTask.readyAt = System.currentTimeMillis() + 1000L
                    schedulePlayRetry(1100L)
                    return
                }
            }

            if (pkg.contains("vanced", true) || pkg.contains("youtube", true)) {
                if (VancedHelper.tryPlayFirstResult(this, root, text)) {
                    AutoTask.playTapCount++
                    if (AutoTask.playTapCount >= 3) {
                        AutoTask.clear()
                    } else {
                        AutoTask.readyAt = System.currentTimeMillis() + 2200L
                        schedulePlayRetry(2400L)
                    }
                    return
                }
                schedulePlayRetry(900L)
                return
            }

            val item = findMatchingResult(root, text, 0)
            if (item != null) {
                AutoTask.clear()
                item.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return
            }
            schedulePlayRetry(1000L)
            return
        }

        if (mode == "type") {
            val edit = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.takeIf { it.isEditable } ?: findEditable(root, 0) ?: return
            if (setNodeText(edit, text)) {
                AutoTask.clear()
            }
            return
        }

        if (mode == "search" || mode == "search_and_play") {
            if (AutoTask.targetPkg.isNotEmpty() && pkg != AutoTask.targetPkg) return

            if (mode == "search_and_play" && !pkg.contains("vanced", true) && !pkg.contains("youtube", true)) {
                val directHit = findMatchingResult(root, text, 0)
                if (directHit != null) {
                    AutoTask.clear()
                    directHit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return
                }
            }

            val edit = findEditable(root, 0)
            if (edit != null) {
                if (setNodeText(edit, text)) {
                    val wantPlay = (mode == "search_and_play")
                    val target = AutoTask.targetPkg
                    if (wantPlay) {
                        AutoTask.armPlayResult(target, text)
                        schedulePlayRetry(2000L)
                    } else {
                        AutoTask.clear()
                    }
                    handler.postDelayed({
                        val r = rootInActiveWindow ?: return@postDelayed
                        val sugg = findFirstSuggestion(r, text, 0)
                        if (sugg != null) {
                            sugg.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        } else {
                            findSearchButton(r, 0)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }
                    }, 700)
                }
                return
            }
            val now = System.currentTimeMillis()
            if (now - AutoTask.lastClick > 1500L) {
                val btn = findSearchButton(root, 0)
                if (btn != null) {
                    AutoTask.lastClick = now
                    btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    schedulePlayRetry(900L)
                }
            }
        }
    }

    private fun findFirstSuggestion(n: AccessibilityNodeInfo?, query: String, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25 || query.isBlank()) return null
        val firstWord = query.trim().lowercase(Locale.ROOT).split(" ").firstOrNull { it.length >= 2 } ?: query.lowercase(Locale.ROOT)
        if (!n.isEditable && n.isVisibleToUser) {
            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (rect.top in 180..750) {
                val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                if (t.contains(firstWord) && !isAdText(t)) {
                    val c = clickable(n)
                    if (c != null && !c.isEditable) return c
                }
            }
        }
        for (i in 0 until n.childCount) {
            val r = findFirstSuggestion(n.getChild(i), query, depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun findExactButton(n: AccessibilityNodeInfo?, labels: List<String>, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
        val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
        if ((t in labels || d in labels) && n.isVisibleToUser) {
            val c = clickable(n)
            if (c != null) return c
        }
        for (i in 0 until n.childCount) {
            val r = findExactButton(n.getChild(i), labels, depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun findMatchingResult(n: AccessibilityNodeInfo?, query: String, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25 || query.isBlank()) return null
        val q = query.trim().lowercase(Locale.ROOT)
        val firstWord = q.split(" ").firstOrNull { it.length >= 2 } ?: q
        if (!n.isEditable && n.isVisibleToUser) {
            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (rect.top > 260 && rect.bottom < 1750) {
                val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                if ((t.contains(firstWord) || d.contains(firstWord)) &&
                    !isAdText(t) && !isAdText(d)
                ) {
                    val c = clickable(n)
                    if (c != null && !c.isEditable) return c
                }
            }
        }
        for (i in 0 until n.childCount) {
            val r = findMatchingResult(n.getChild(i), query, depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditable(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isEditable && n.isVisibleToUser) return n
        for (i in 0 until n.childCount) {
            val r = findEditable(n.getChild(i), depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun findSearchButton(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        val desc = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
        val txt = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
        val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
        val isSearch = desc.contains("search") || desc.contains("খুঁজুন") ||
            txt == "search" || txt.contains("search") || id.contains("search")
        if (isSearch && !n.isEditable && n.isVisibleToUser) {
            val c = clickable(n)
            if (c != null) return c
        }
        for (i in 0 until n.childCount) {
            val r = findSearchButton(n.getChild(i), depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun findUsePasswordButton(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        val t = (n.text?.toString() ?: "").trim().lowercase(Locale.ROOT)
        val d = (n.contentDescription?.toString() ?: "").trim().lowercase(Locale.ROOT)
        val combined = "$t $d"
        if (combined.contains("use password") || combined.contains("enter password") ||
            combined.contains("use pin") || combined.contains("পাসওয়ার্ড ব্যবহার") ||
            combined.contains("পাসওয়ার্ড ব্যবহার")
        ) {
            val c = clickable(n)
            if (c != null) return c
        }
        for (i in 0 until n.childCount) {
            val r = findUsePasswordButton(n.getChild(i), depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun isActualLockScreen(root: AccessibilityNodeInfo): Boolean {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (km.isKeyguardLocked) return true
        val pkg = (root.packageName?.toString() ?: "").lowercase(Locale.ROOT)
        if (pkg.contains("applock") || pkg.contains("systemmanager") ||
            pkg.contains("securitycenter") || pkg.contains("keyguard")
        ) {
            return true
        }
        if (findUsePasswordButton(root, 0) != null) return true
        if (hasPinKeypad(root, 0)) return true
        val txt = collectText(root, 0).lowercase(Locale.ROOT)
        return txt.contains("enter custom pin") || txt.contains("enter privacy password") ||
            txt.contains("app lock") || txt.contains("verify face") || txt.contains("unlock with") ||
            txt.contains("enter pin") || txt.contains("access ") && txt.contains("pin")
    }

    private fun hasPinKeypad(n: AccessibilityNodeInfo?, depth: Int): Boolean {
        if (n == null || depth > 25) return false
        val label = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
        val first = label.split(" ", "\n").firstOrNull() ?: ""
        if (first == "1" || first == "2" || first == "5" || first == "9") {
            if (clickable(n) != null) return true
        }
        for (i in 0 until n.childCount) {
            if (hasPinKeypad(n.getChild(i), depth + 1)) return true
        }
        return false
    }

    private fun keypadPoint(d: Char, w: Int, h: Int): Pair<Float, Float>? {
        val c1 = w * 0.20f
        val c2 = w * 0.50f
        val c3 = w * 0.80f
        val r1 = h * 0.65f
        val r2 = h * 0.745f
        val r3 = h * 0.84f
        val r4 = h * 0.93f
        return when (d) {
            '1' -> Pair(c1, r1)
            '2' -> Pair(c2, r1)
            '3' -> Pair(c3, r1)
            '4' -> Pair(c1, r2)
            '5' -> Pair(c2, r2)
            '6' -> Pair(c3, r2)
            '7' -> Pair(c1, r3)
            '8' -> Pair(c2, r3)
            '9' -> Pair(c3, r3)
            '0' -> Pair(c2, r4)
            else -> null
        }
    }

    private fun tapPoint(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < 24) return
        val p = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(p, 0L, 90L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun tryTypePin() {
        val pin = if (PinTyper.mode == "app") PinStore.getApp(this) else PinStore.getScreen(this)
        if (pin.isNullOrEmpty()) return
        if (PinTyper.attempts >= 3) {
            PinTyper.disarm()
            return
        }

        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString() ?: ""

        if (PinTyper.mode == "screen" && !km.isKeyguardLocked) {
            PinTyper.disarm()
            return
        }

        val now = System.currentTimeMillis()
        if (now < PinTyper.waitBoxUntil) {
            schedulePinRetry((PinTyper.waitBoxUntil - now) + 120L)
            return
        }

        if (PinTyper.mode == "app") {
            if (pkg == packageName || pkg.contains("launcher", true)) {
                schedulePinRetry(650L)
                return
            }
            if (root != null && PinTyper.targetPkg.isNotEmpty() && pkg == PinTyper.targetPkg && !isActualLockScreen(root)) {
                PinTyper.disarm()
                return
            }
            if (root != null && !isActualLockScreen(root)) {
                schedulePinRetry(650L)
                return
            }
        }

        if (root != null && now - PinTyper.lastUsePassClick > 2000L) {
            val usePass = findUsePasswordButton(root, 0)
            if (usePass != null) {
                PinTyper.lastUsePassClick = now
                PinTyper.waitBoxUntil = now + 1100L
                usePass.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                schedulePinRetry(1200L)
                return
            }
        }

        val editBox = if (root != null) findEditable(root, 0) else null
        if (editBox != null) {
            PinTyper.typing = true
            PinTyper.attempts++
            setNodeText(editBox, pin)
            handler.postDelayed({
                val r = rootInActiveWindow
                val ok = if (r != null) findEnter(r, 0) else null
                ok?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                handler.postDelayed({
                    PinTyper.typing = false
                    val r2 = rootInActiveWindow
                    val unlockedNow = if (PinTyper.mode == "screen") !km.isKeyguardLocked
                    else (r2 != null && !isActualLockScreen(r2) && r2.packageName?.toString() != packageName)
                    if (unlockedNow) PinTyper.disarm()
                    else if (PinTyper.isArmed()) schedulePinRetry(1200L)
                }, 1600)
            }, 500)
            return
        }

        val dm = resources.displayMetrics
        val minKeyY = (dm.heightPixels * 0.45f).toInt()

        PinTyper.typing = true
        PinTyper.attempts++
        PinTyper.seen = "Trying PIN (${pin.length} digits) on $pkg"
        for ((i, d) in pin.withIndex()) {
            handler.postDelayed({
                val r = rootInActiveWindow
                val k = if (r != null) findKey(r, d, 0, minKeyY) else null
                if (k != null) {
                    val rect = Rect()
                    k.getBoundsInScreen(rect)
                    if (Build.VERSION.SDK_INT >= 24 && rect.width() > 10 && rect.height() > 10) {
                        tapPoint(rect.centerX().toFloat(), rect.centerY().toFloat())
                    } else {
                        k.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                } else {
                    val pt = keypadPoint(d, dm.widthPixels, dm.heightPixels)
                    if (pt != null) tapPoint(pt.first, pt.second)
                }
            }, 420L * (i + 1))
        }
        handler.postDelayed({
            val r = rootInActiveWindow
            val ok = if (r != null) findEnter(r, 0) else null
            ok?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            handler.postDelayed({
                PinTyper.typing = false
                val r2 = rootInActiveWindow
                val unlockedNow = if (PinTyper.mode == "screen") !km.isKeyguardLocked
                else (r2 != null && !isActualLockScreen(r2) && r2.packageName?.toString() != packageName)
                if (unlockedNow) {
                    PinTyper.disarm()
                } else if (PinTyper.attempts < 3 && PinTyper.isArmed()) {
                    schedulePinRetry(1200L)
                }
            }, 1600)
        }, 420L * (pin.length + 1) + 300)
    }

    private fun findKey(n: AccessibilityNodeInfo?, d: Char, depth: Int, minY: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        val rect = Rect()
        n.getBoundsInScreen(rect)
        if (rect.top >= minY) {
            val label = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
            if (label.isNotEmpty() && label.length <= 10) {
                val first = label.split(" ", "\n", ",").firstOrNull()?.trim() ?: ""
                if (first == d.toString()) {
                    val c = clickable(n)
                    if (c != null) return c
                }
            }
        }
        for (i in 0 until n.childCount) {
            val r = findKey(n.getChild(i), d, depth + 1, minY)
            if (r != null) return r
        }
        return null
    }

    private fun findEnter(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        val label = (n.contentDescription?.toString() ?: n.text?.toString() ?: "")
            .trim().lowercase(Locale.ROOT)
        if ((label == "enter" || label == "ok" || label == "done" || label == "unlock") && n.isClickable) return n
        for (i in 0 until n.childCount) {
            val r = findEnter(n.getChild(i), depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun describe(root: AccessibilityNodeInfo): String {
        val out = ArrayList<String>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 12 || out.size >= 14) return
            val l = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
            if (l.isNotEmpty()) out.add(l.take(12))
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return (root.packageName?.toString() ?: "?") + ": " + out.joinToString(" - ")
    }

    private fun findSend(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (id in listOf("com.whatsapp:id/send", "com.whatsapp.w4b:id/send")) {
            val list = root.findAccessibilityNodeInfosByViewId(id)
            if (!list.isNullOrEmpty()) {
                val c = clickable(list[0])
                if (c != null) return c
            }
        }
        return search(root, 0)
    }

    private fun clickable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var c = n
        var depth = 0
        while (c != null && depth < 4) {
            if (c.isClickable) return c
            c = c.parent
            depth++
        }
        return null
    }

    private fun search(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        val desc = n.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT)
        if (desc == "send" && n.isClickable) return n
        for (i in 0 until n.childCount) {
            val r = search(n.getChild(i), depth + 1)
            if (r != null) return r
        }
        return null
    }
}