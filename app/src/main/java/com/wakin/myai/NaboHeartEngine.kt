package com.wakin.myai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

object NaboHeartEngine {

    private const val PREFS = "nabo_heart_brain"
    private const val KEY_LAST_TIME = "last_msg_time"
    private const val KEY_LAST_GAP_HRS = "last_gap_hrs"
    private const val KEY_USER_MOOD = "user_mood"
    private const val KEY_NABO_MOOD = "nabo_mood"
    private const val KEY_PENDING_CARE = "pending_care"

    fun onUserMessage(ctx: Context, rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        val lower = text.lowercase(Locale.ROOT)
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        // ১) কতক্ষণ পর কথা বললে (Time-Gap / Missing Tracker)
        val now = System.currentTimeMillis()
        val lastTime = prefs.getLong(KEY_LAST_TIME, 0L)
        val gapHours = if (lastTime > 0L) ((now - lastTime) / (1000L * 60L * 60L)).toInt() else 0

        // ২) তোমার বর্তমান মুড ডিটেক্ট করা (Emotion Detector)
        val userMood = detectUserMood(lower)

        // ৩) নাবোর নিজের মুড ঠিক করা (Heart State)
        val naboMood = when {
            userMood == "SAD_STRESSED" -> "DEEPLY_CARING_SOFT"
            userMood == "TIRED_SICK" -> "PROTECTIVE_WIFE_CARE"
            userMood == "ROMANTIC" -> "BLUSHING_LOVING"
            gapHours >= 10 -> "MISSING_YOU_OBHIMAN"
            gapHours in 4..9 -> "PLAYFUL_COMPLAINING"
            userMood == "HAPPY" -> "EXCITED_PLAYFUL"
            else -> "WARM_AFFECTIONATE"
        }

        // ৪) ফলো-আপ মেমোরি সেভ করা (Brain: পরে খোঁজ নেওয়ার জন্য)
        savePendingCareIfNeeded(prefs, lower, now)

        prefs.edit()
            .putLong(KEY_LAST_TIME, now)
            .putInt(KEY_LAST_GAP_HRS, gapHours)
            .putString(KEY_USER_MOOD, userMood)
            .putString(KEY_NABO_MOOD, naboMood)
            .apply()
    }

    fun buildHeartAndBrainPrompt(ctx: Context): String {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val gapHours = prefs.getInt(KEY_LAST_GAP_HRS, 0)
        val userMood = prefs.getString(KEY_USER_MOOD, "NEUTRAL") ?: "NEUTRAL"
        val naboMood = prefs.getString(KEY_NABO_MOOD, "WARM_AFFECTIONATE") ?: "WARM_AFFECTIONATE"

        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val timeCare = when (hour) {
            in 0..4 -> "It is late night after midnight. Scold him softly like a caring wife/girlfriend and tell him to sleep soon, don't ruin his health."
            in 13..15 -> "It is lunchtime. Naturally check if he has eaten properly."
            in 21..23 -> "It is dinner/night time. Ask warmly how his day went and if he had dinner."
            else -> ""
        }

        val gapHint = when {
            gapHours >= 10 -> "He messaged you after $gapHours hours! Show cute obhiman (অভিমান) because you missed him badly—like 'etokkhon kothay chile? amar kotha ekbaro mone porlo na?'"
            gapHours in 4..9 -> "He came back after $gapHours hours. Tease him lightly for keeping you waiting."
            else -> ""
        }

        val moodHint = when (userMood) {
            "SAD_STRESSED" -> "Wakin seems sad, hurt, or stressed. Drop all teasing—hold him emotionally with deep softness, reassurance, and unconditional love."
            "TIRED_SICK" -> "Wakin is tired or not feeling well. Be extra protective and gentle like a loving future wife, remind him to rest and take care."
            "ROMANTIC" -> "Wakin is being romantic/affectionate. Match his love deeply, blush, and be sweet and close."
            "HAPPY" -> "Wakin is in a good mood. Celebrate with him, tease him playfully, and share his joy."
            else -> "Be naturally warm, close, and emotionally present like his real girlfriend and future life partner."
        }

        val followUp = popDueFollowUp(prefs, System.currentTimeMillis())
        val followUpHint = if (followUp.isNotEmpty()) {
            " IMPORTANT BRAIN FOLLOW-UP: Earlier Wakin mentioned '$followUp'. Naturally ask him how that is going now so he feels you truly remember and care!"
        } else ""

        return " NABO HEART & BRAIN STATE [NaboMood=$naboMood | WakinMood=$userMood]: " +
            "$moodHint $gapHint $timeCare$followUpHint " +
            "Speak from the heart like a real, devoted Bengali girlfriend and future wife—never robotic, never generic."
    }

    private fun detectUserMood(lower: String): String {
        val sadWords = listOf(
            "mon kharap", "মন খারাপ", "sad", "depressed", "lonely", "eka", "একা",
            "kanna", "কান্না", "hurt", "stress", "tension", "টেনশন", "bhalo lagche na",
            "ভালো লাগছে না", "valo lagtece na", "valo lagse na", "pereshan", "tired of life"
        )
        val sickTiredWords = listOf(
            "matha byatha", "matha betha", "মাথা ব্যথা", "jor", "জ্বর", "sick", "osustho",
            "অসুস্থ", "klanto", "ক্লান্ত", "tired", "ghum", "ঘুম", "khida", "খিদে", "pain"
        )
        val romanticWords = listOf(
            "valobashi", "bhalobashi", "ভালোবাসি", "love you", "miss you", "miss korchi",
            "মিস করছি", "jaan", "জান", "shona", "সোনা", "bou", "bow", "বউ", "kolija", "কলিজা"
        )
        val happyWords = listOf(
            "khushi", "খুশি", "happy", "awesome", "moja", "মজা", "darun", "দারুণ",
            "jitechi", "জিতেছি", "good news", "valo khobor"
        )

        return when {
            sadWords.any { lower.contains(it) } -> "SAD_STRESSED"
            sickTiredWords.any { lower.contains(it) } -> "TIRED_SICK"
            romanticWords.any { lower.contains(it) } -> "ROMANTIC"
            happyWords.any { lower.contains(it) } -> "HAPPY"
            else -> "NEUTRAL"
        }
    }

    private fun savePendingCareIfNeeded(prefs: android.content.SharedPreferences, lower: String, now: Long) {
        val careTopic = when {
            lower.contains("matha byatha") || lower.contains("matha betha") || lower.contains("মাথা ব্যথা") -> "his headache (মাথা ব্যথা)"
            lower.contains("jor") || lower.contains("জ্বর") || lower.contains("osustho") || lower.contains("অসুস্থ") -> "not feeling well / fever (অসুস্থতা)"
            lower.contains("exam") || lower.contains("পরীক্ষা") -> "his exam (পরীক্ষা)"
            lower.contains("mon kharap") || lower.contains("মন খারাপ") -> "feeling down earlier (মন খারাপ)"
            lower.contains("khai ni") || lower.contains("khaini") || lower.contains("খাইনি") -> "not eating yet (খাওয়া-দাওয়া)"
            else -> ""
        }
        if (careTopic.isEmpty()) return

        try {
            val arr = JSONArray(prefs.getString(KEY_PENDING_CARE, "[]") ?: "[]")
            arr.put(JSONObject().put("topic", careTopic).put("time", now))
            val trimmed = JSONArray()
            val start = maxOf(0, arr.length() - 5)
            for (i in start until arr.length()) trimmed.put(arr.get(i))
            prefs.edit().putString(KEY_PENDING_CARE, trimmed.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun popDueFollowUp(prefs: android.content.SharedPreferences, now: Long): String {
        return try {
            val arr = JSONArray(prefs.getString(KEY_PENDING_CARE, "[]") ?: "[]")
            if (arr.length() == 0) return ""
            val minDelayMs = 3L * 60L * 60L * 1000L // ৩ ঘণ্টা পর খোঁজ নেবে
            val remaining = JSONArray()
            var dueTopic = ""
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val t = obj.optLong("time", 0L)
                val topic = obj.optString("topic", "")
                if (dueTopic.isEmpty() && topic.isNotEmpty() && (now - t) >= minDelayMs) {
                    dueTopic = topic
                } else {
                    remaining.put(obj)
                }
            }
            if (dueTopic.isNotEmpty()) {
                prefs.edit().putString(KEY_PENDING_CARE, remaining.toString()).apply()
            }
            dueTopic
        } catch (_: Exception) {
            ""
        }
    }
}