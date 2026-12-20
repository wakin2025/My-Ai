package com.wakin.myai

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

object NaboLicenseManager {

    // এখানে তোমার Google Apps Script-এর /exec লিংক বসাও
    private const val SCRIPT_URL = "https://script.google.com/macros/s/YOUR_DEPLOY_ID/exec"

    // তোমার নিজের ফোনের Device ID এখানে বসালে তোমার ফোন কখনোই লক হবে না (Global OFF থাকলেও!)
    private val OWNER_DEVICE_IDS = setOf<String>(
        // "তোমার_DEVICE_ID"
    )

    private const val PREFS = "nabo_license"
    private const val KEY_FALLBACK_ID = "fallback_id"
    private const val KEY_LAST_ALLOWED = "last_allowed"
    private const val KEY_LAST_EXPIRY = "last_expiry"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_LAST_MSG = "last_msg"
    private const val OFFLINE_GRACE_MS = 24L * 60L * 60L * 1000L // ২৪ ঘণ্টা অফলাইন গ্রেস

    private var lockDialog: AlertDialog? = null
    @Volatile private var checking = false

    fun getDeviceId(ctx: Context): String {
        val androidId = try {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        } catch (_: Exception) {
            ""
        }
        if (androidId.length >= 6 && androidId != "9774d56d682e549c") {
            return androidId
        }
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_FALLBACK_ID, "") ?: ""
        if (saved.isNotEmpty()) return saved
        val fresh = UUID.randomUUID().toString().replace("-", "").take(16)
        prefs.edit().putString(KEY_FALLBACK_ID, fresh).apply()
        return fresh
    }

    fun checkAccess(activity: Activity, force: Boolean = false) {
        if (!SCRIPT_URL.startsWith("https://") || SCRIPT_URL.contains("YOUR_DEPLOY_ID")) {
            return
        }
        val devId = getDeviceId(activity)
        if (devId in OWNER_DEVICE_IDS) {
            dismissDialog()
            return
        }
        if (checking && !force) return
        checking = true

        val appCtx = activity.applicationContext
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val androidVer = Build.VERSION.RELEASE ?: ""
        val appVer = try {
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }

        thread(name = "NaboLicenseCheck") {
            try {
                val query = "device_id=" + URLEncoder.encode(devId, "UTF-8") +
                    "&model=" + URLEncoder.encode(model, "UTF-8") +
                    "&android=" + URLEncoder.encode(androidVer, "UTF-8") +
                    "&app_ver=" + URLEncoder.encode(appVer, "UTF-8")
                val resp = httpGetFollowRedirects("$SCRIPT_URL?$query")
                val obj = JSONObject(resp)
                val allowed = obj.optBoolean("allowed", false)
                val expiry = obj.optString("expiry", "").trim()
                val msg = obj.optString("message", "অ্যাপটি এখন বন্ধ আছে। ওয়াকিনের সাথে যোগাযোগ করো।").trim()

                val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                prefs.edit()
                    .putBoolean(KEY_LAST_ALLOWED, allowed)
                    .putString(KEY_LAST_EXPIRY, expiry)
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                    .putString(KEY_LAST_MSG, msg)
                    .apply()

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (allowed) {
                        dismissDialog()
                    } else {
                        stopRunningServices(appCtx)
                        showLockDialog(activity, devId, msg, expiry)
                    }
                }
            } catch (_: Exception) {
                val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val lastAllowed = prefs.getBoolean(KEY_LAST_ALLOWED, false)
                val lastExpiry = prefs.getString(KEY_LAST_EXPIRY, "") ?: ""
                val lastCheck = prefs.getLong(KEY_LAST_CHECK, 0L)
                val lastMsg = prefs.getString(KEY_LAST_MSG, "অ্যাক্টিভেট করতে ইন্টারনেট চালু করে আবার চেষ্টা করো।") ?: ""
                val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(Date())
                val withinGrace = (System.currentTimeMillis() - lastCheck) in 0L..OFFLINE_GRACE_MS
                val notExpired = lastExpiry.isEmpty() || todayStr <= lastExpiry

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (lastAllowed && withinGrace && notExpired) {
                        dismissDialog()
                    } else {
                        val offlineText = if (lastCheck == 0L) {
                            "প্রথমবার অ্যাপ চালু করতে ইন্টারনেট অন করে 'আবার চেক করো' চাপো।"
                        } else {
                            "$lastMsg\n(ইন্টারনেট সংযোগ চেক করে আবার চেষ্টা করো।)"
                        }
                        showLockDialog(activity, devId, offlineText, lastExpiry)
                    }
                }
            } finally {
                checking = false
            }
        }
    }

    private fun httpGetFollowRedirects(startUrl: String): String {
        var currentUrl = startUrl
        repeat(4) {
            val conn = URL(currentUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 10000
            conn.readTimeout = 12000
            val code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location") ?: throw Exception("Redirect error")
                conn.disconnect()
                currentUrl = loc
            } else {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                conn.disconnect()
                if (code !in 200..299) throw Exception("HTTP $code")
                return text
            }
        }
        throw Exception("Too many redirects")
    }

    private fun stopRunningServices(ctx: Context) {
        try { ctx.stopService(Intent(ctx, WakeService::class.java)) } catch (_: Exception) {}
        try { ctx.stopService(Intent(ctx, NaboTaskService::class.java)) } catch (_: Exception) {}
        try { ctx.stopService(Intent(ctx, NaboLiveVoiceService::class.java)) } catch (_: Exception) {}
    }

    private fun showLockDialog(activity: Activity, devId: String, message: String, expiry: String) {
        dismissDialog()
        val d = { v: Int -> (v * activity.resources.displayMetrics.density).toInt() }

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(d(22), d(24), d(22), d(20))
            setBackgroundColor(Color.parseColor("#0B0F17"))
        }

        val title = TextView(activity).apply {
            text = "🔒 Nabo অ্যাক্সেস লক"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        box.addView(title)

        val msgTv = TextView(activity).apply {
            text = message
            textSize = 14.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            setPadding(0, d(14), 0, d(12))
        }
        box.addView(msgTv)

        val idBox = TextView(activity).apply {
            text = if (expiry.isNotEmpty()) "Device ID: $devId\nমেয়াদ: $expiry" else "Device ID: $devId"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
            gravity = Gravity.CENTER
            setPadding(d(12), d(10), d(12), d(10))
            background = GradientDrawable().apply {
                cornerRadius = d(12).toFloat()
                setColor(Color.parseColor("#1E293B"))
            }
        }
        box.addView(idBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, 0, d(14))
        })

        fun makeBtn(label: String, colorHex: String, onClick: () -> Unit): TextView =
            TextView(activity).apply {
                text = label
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(d(14), d(11), d(14), d(11))
                background = GradientDrawable().apply {
                    cornerRadius = d(14).toFloat()
                    setColor(Color.parseColor(colorHex))
                }
                setOnClickListener { onClick() }
            }

        val copyBtn = makeBtn("Device ID কপি করো", "#334155") {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Nabo Device ID", devId))
            Toast.makeText(activity, "Device ID কপি হয়েছে!", Toast.LENGTH_SHORT).show()
        }
        box.addView(copyBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, 0, d(8))
        })

        val retryBtn = makeBtn("আবার চেক করো", "#2563EB") {
            Toast.makeText(activity, "চেক করা হচ্ছে...", Toast.LENGTH_SHORT).show()
            checkAccess(activity, force = true)
        }
        box.addView(retryBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, 0, d(8))
        })

        val exitBtn = makeBtn("অ্যাপ বন্ধ করো", "#DC2626") {
            dismissDialog()
            activity.finishAffinity()
        }
        box.addView(exitBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        lockDialog = AlertDialog.Builder(activity)
            .setView(box)
            .setCancelable(false)
            .create()
        lockDialog?.show()
    }

    fun dismissDialog() {
        try {
            if (lockDialog?.isShowing == true) lockDialog?.dismiss()
        } catch (_: Exception) {}
        lockDialog = null
    }
}