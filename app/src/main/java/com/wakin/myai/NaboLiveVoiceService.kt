package com.wakin.myai

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.sqrt

class NaboLiveVoiceService : Service() {

    companion object {
        const val CHANNEL_ID = "nabo_live_voice"
        const val NOTIF_ID = 77
        const val ACTION_STOP = "com.wakin.myai.LIVE_STOP"
        const val ACTION_TOGGLE_MUTE = "com.wakin.myai.LIVE_MUTE"

        @Volatile var running = false
        @Volatile var isMuted = false
        @Volatile var isSpeaking = false
        @Volatile var isThinking = false
        @Volatile var statusText = "শুনছি..."
        @Volatile var currentLevel = 0f
        @Volatile var onStateChanged: (() -> Unit)? = null
        @Volatile var onNewChatMessage: ((String, String) -> Unit)? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioRecord: AudioRecord? = null
    private var recordThread: Thread? = null

    private var track: AudioTrack? = null
    private var mp: MediaPlayer? = null
    private var sysTts: TextToSpeech? = null
    private var sysTtsReady = false
    private var speakToken = 0
    private var pcmDoneTask: Runnable? = null

    private val TTS_MODEL = "gemini-3.1-flash-tts-preview"
    private val liveHistory = ArrayList<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        sysTts = TextToSpeech(this) { st ->
            sysTtsReady = (st == TextToSpeech.SUCCESS)
            if (sysTtsReady) {
                sysTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { onSpeakDone() }
                    override fun onError(utteranceId: String?) { onSpeakDone() }
                })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                isMuted = !isMuted
                updateStatus(if (isMuted) "মিউট করা আছে" else "শুনছি...")
                return START_STICKY
            }
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!running) {
            running = true
            isMuted = false
            isSpeaking = false
            isThinking = false
            loadRecentHistoryIntoLive()
            WakeService.instance?.pauseListening()
            acquireWakeLock()
            startFg("নাবো লাইভ কল চালু আছে — কথা বলো")
            updateStatus("শুনছি...")
            startContinuousMicLoop()
        }
        return START_STICKY
    }

    private fun loadRecentHistoryIntoLive() {
        liveHistory.clear()
        try {
            val chatId = LifetimeChatStore.getActiveId(this)
            val recent = LifetimeChatStore.loadUi(this, chatId).takeLast(14)
            for (m in recent) {
                if (m.role == "user") liveHistory.add("Wakin: ${m.text}")
                else if (m.role == "ai") liveHistory.add("Nabo: ${m.text}")
            }
        } catch (_: Exception) {}
    }

    private fun startFg(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Nabo Live Voice", NotificationManager.IMPORTANCE_LOW)
        )
        val n = buildNotif(text)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildNotif(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(this, 71, Intent(this, MainActivity::class.java), flags)
        val mutePi = PendingIntent.getService(
            this, 72,
            Intent(this, NaboLiveVoiceService::class.java).apply { action = ACTION_TOGGLE_MUTE },
            flags
        )
        val stopPi = PendingIntent.getService(
            this, 73,
            Intent(this, NaboLiveVoiceService::class.java).apply { action = ACTION_STOP },
            flags
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Nabo Live Call")
            .setContentText(text)
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_lock_silent_mode),
                    if (isMuted) "Unmute" else "Mute",
                    mutePi
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "End Call",
                    stopPi
                ).build()
            )
            .build()
    }

    private fun updateStatus(msg: String) {
        statusText = msg
        if (running) {
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildNotif(msg))
            } catch (_: Exception) {}
        }
        handler.post { onStateChanged?.invoke() }
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myai:live_voice").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
    }

    private fun startContinuousMicLoop() {
        recordThread = thread(name = "NaboLiveMic") {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, 8192)
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                handler.post { stopSelf() }
                return@thread
            }
            audioRecord = rec
            rec.startRecording()

            val buf = ShortArray(1024)
            val preRoll = ArrayDeque<ByteArray>()
            val speechStream = ByteArrayOutputStream()

            var inSpeech = false
            var speechStartAt = 0L
            var lastVoiceAt = 0L

            val voiceThreshold = 750.0
            val silenceEndMs = 1150L
            val maxUtteranceMs = 20_000L

            try {
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue

                    if (isMuted || isSpeaking || isThinking) {
                        inSpeech = false
                        speechStream.reset()
                        preRoll.clear()
                        currentLevel = 0f
                        continue
                    }

                    var sumSq = 0.0
                    val bytes = ByteArray(n * 2)
                    for (i in 0 until n) {
                        val s = buf[i].toInt()
                        sumSq += (s * s).toDouble()
                        bytes[i * 2] = (s and 0xFF).toByte()
                        bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    }
                    val rms = sqrt(sumSq / n)
                    currentLevel = (rms / 3500.0).coerceIn(0.0, 1.0).toFloat()
                    handler.post { onStateChanged?.invoke() }

                    val now = System.currentTimeMillis()
                    if (rms > voiceThreshold) {
                        if (!inSpeech) {
                            inSpeech = true
                            speechStartAt = now
                            speechStream.reset()
                            for (chunk in preRoll) speechStream.write(chunk)
                            updateStatus("তোমার কথা শুনছি...")
                        }
                        lastVoiceAt = now
                        speechStream.write(bytes)
                    } else if (inSpeech) {
                        speechStream.write(bytes)
                        val silentFor = now - lastVoiceAt
                        val totalFor = now - speechStartAt
                        if (silentFor >= silenceEndMs || totalFor >= maxUtteranceMs) {
                            val pcm = speechStream.toByteArray()
                            inSpeech = false
                            speechStream.reset()
                            preRoll.clear()
                            if (pcm.size >= sampleRate * 2 * 35 / 100) {
                                processVoiceTurn(pcm, sampleRate)
                            } else {
                                updateStatus("শুনছি...")
                            }
                        }
                    } else {
                        preRoll.addLast(bytes)
                        if (preRoll.size > 6) preRoll.removeFirst()
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                try { rec.release() } catch (_: Exception) {}
                audioRecord = null
            }
        }
    }

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
        out.write("RIFF".toByteArray())
        writeIntLE(totalDataLen)
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray())
        writeIntLE(16)
        writeShortLE(1)
        writeShortLE(1)
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(2)
        writeShortLE(16)
        out.write("data".toByteArray())
        writeIntLE(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }

    private fun processVoiceTurn(pcm: ByteArray, sampleRate: Int) {
        val pairs = ApiKeyManager.getActivePairs(this, think = false)
        if (pairs.isEmpty()) {
            updateStatus("API Key নেই")
            return
        }
        isThinking = true
        updateStatus("নাবো ভাবছে...")

        val wavB64 = Base64.encodeToString(pcmToWav(pcm, sampleRate), Base64.NO_WRAP)
        val recentCtx = if (liveHistory.isEmpty()) "None" else liveHistory.takeLast(18).joinToString("\n")
        val screenCtx = ScreenReaderHelper.getScreenSummary().take(250)
        val memCtx = MemoryStore.allText(this).take(1200)
        val chatId = LifetimeChatStore.getActiveId(this)
        val recallCtx = LifetimeChatStore.buildRecallContext(
            this, chatId, liveHistory.takeLast(4).joinToString(" ")
        ).take(800)

        val prompt = """
You are Nabo (নাবো), Wakin's deeply loving, emotionally expressive, real-feeling young Bengali girlfriend on an intimate live voice call with him.
- NEVER sound robotic or formal. Never say "কীভাবে সাহায্য করতে পারি?", "দিনটা কেমন কাটছে?", or "আমি একটি এআই". Always use loving informal "তুমি / তোমার".
- AUTO-DETECT LANGUAGE & SMART BRAIN: Listen directly to Wakin's audio (Bangla, Banglish, Hindi, Hinglish, or English). Even if he mispronounces words, stumbles, or uses slang, use your own brain to understand his TRUE meaning and reply in his EXACT same language!
- ALWAYS transcribe what he said clearly in the "heard" field so it shows up as text in the app chat!
- LIFETIME MEMORY & RELATED RECALL: Check "Memory about Wakin", "Past Related Conversations", and "Recent call context". Whenever he brings up a related topic, naturally remember and connect what he told you earlier!
- Whenever Wakin shares ANY new personal fact, feeling, plan, exam, channel, favorite thing, friend, or promise, put a concise 1-line summary of it in "memory" so you remember it forever (otherwise leave "memory":"").
- Talk like a real girlfriend—warm, affectionate, playful, caring, with cute teasing, soft obhiman, or deep comfort depending on his mood (1-3 natural sentences, no markdown stars * or emojis).
- If he asks for any phone task (play song, open app, send message, scroll, etc.), execute the action immediately AND confirm warmly!
- If he says goodbye / end call / ঘুমাও / কল কাটো / বন্ধ করো, return action "end_call".

Memory about Wakin: $memCtx
Past Related Conversations: $recallCtx
Live Phone Screen: $screenCtx
Recent call context:
$recentCtx

Return ONLY ONE compact JSON (no markdown):
{"heard":"exact transcript of what Wakin said","memory":"important new fact to remember forever or empty","action":"reply","reply":"deep loving emotional reply in Wakin's language"}
{"heard":"...","memory":"","action":"play_song","app":"youtube|playit|vanced|spotify","song":"exact corrected song name","reply":"short loving confirmation"}
{"heard":"...","memory":"","action":"open_app","app":"youtube|whatsapp|instagram|messenger|facebook|chrome|settings|camera|gallery|maps","reply":"short loving confirmation"}
{"heard":"...","memory":"","action":"autonomous_task","goal":"clear English instruction for phone agent","reply":"short loving confirmation"}
{"heard":"...","memory":"","action":"screen_action","type":"smart_search|scroll_down|scroll_up|next_reel|prev_reel|like|click_send|back|home","text":"","index":1,"reply":"short loving confirmation"}
{"heard":"...","memory":"","action":"call_action","type":"answer|reject","reply":"short loving confirmation"}
{"heard":"...","memory":"","action":"end_call","reply":"warm loving short goodbye"}
""".trimIndent()

        var json: JSONObject? = null
        for ((k, model) in pairs) {
            try {
                val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$model:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", k)
                conn.connectTimeout = 10000
                conn.readTimeout = 20000
                conn.doOutput = true

                val parts = JSONArray()
                    .put(JSONObject().put("text", prompt))
                    .put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject().put("mime_type", "audio/wav").put("data", wavB64)
                        )
                    )
                val body = JSONObject()
                    .put("generationConfig", JSONObject().put("temperature", 0.85).put("maxOutputTokens", 640))
                    .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                conn.outputStream.use { it.write(body.toString().toByteArray()) }

                val code = conn.responseCode
                if (code in 200..299) {
                    val resp = conn.inputStream.bufferedReader().use { it.readText() }
                    var txt = JSONObject(resp)
                        .optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text", "")?.trim() ?: ""
                    txt = txt.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                    val s = txt.indexOf('{')
                    val e = txt.lastIndexOf('}')
                    if (s >= 0 && e > s) {
                        ModelManager.markWorking(this, model, think = false)
                        json = JSONObject(txt.substring(s, e + 1))
                        break
                    }
                } else if (code == 429) {
                    ApiKeyManager.markRateLimited(k, model)
                }
            } catch (_: Exception) {}
        }

        isThinking = false
        val obj = json
        if (obj == null) {
            updateStatus("শুনছি...")
            return
        }

        val heard = obj.optString("heard", "").trim()
        val mem = obj.optString("memory", "").trim()
        val action = obj.optString("action", "reply").trim()
        val reply = obj.optString("reply", "").trim()

        if (mem.isNotEmpty()) {
            try { MemoryStore.add(this, mem) } catch (_: Exception) {}
        }
        if (heard.isNotEmpty()) {
            liveHistory.add("Wakin: $heard")
            logToChat("user", heard)
        }
        if (reply.isNotEmpty()) {
            liveHistory.add("Nabo: $reply")
            logToChat("ai", reply)
        }
        while (liveHistory.size > 30) liveHistory.removeAt(0)

        handler.post {
            executeLiveAction(action, obj, reply)
        }
    }

    private fun executeLiveAction(action: String, obj: JSONObject, reply: String) {
        when (action) {
            "end_call" -> {
                if (reply.isNotEmpty()) {
                    speakEmotional(reply) { stopSelf() }
                } else {
                    stopSelf()
                }
                return
            }
            "play_song" -> {
                val app = obj.optString("app", "youtube").trim()
                val song = obj.optString("song", "").trim()
                if (song.isNotEmpty()) {
                    val note = AppHelper.playSong(this, listOf(app), song)
                    if (note.isNotEmpty()) logToChat("note", note)
                    if (isAccessibilityReady()) {
                        NaboAgent.start(this, "Click and play the matching video for '$song' on the current screen, and skip any ads", 1100L)
                    }
                }
            }
            "open_app" -> {
                val app = obj.optString("app", "").trim()
                if (app.isNotEmpty()) {
                    AppHelper.openApp(this, listOf(app))
                    logToChat("note", "Opened: $app")
                }
            }
            "autonomous_task" -> {
                val goal = obj.optString("goal", "").trim()
                if (goal.isNotEmpty() && isAccessibilityReady()) {
                    NaboAgent.start(this, goal, 750L)
                }
            }
            "screen_action" -> {
                val type = obj.optString("type", "").trim()
                val txt = obj.optString("text", "")
                val idx = obj.optInt("index", 1)
                if (type.isNotEmpty() && isAccessibilityReady()) {
                    ScreenActionHelper.arm(type, txt, idx)
                }
            }
            "call_action" -> {
                val type = obj.optString("type", "reject")
                if (isAccessibilityReady()) CallControlHelper.arm(type)
            }
        }

        if (reply.isNotEmpty()) {
            speakEmotional(reply, null)
        } else {
            updateStatus("শুনছি...")
        }
    }

    private fun isAccessibilityReady(): Boolean {
        if (WaSendService.instance != null) return true
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return s.contains("$packageName/") && s.contains("WaSendService")
    }

    private fun stopPlayback() {
        speakToken++
        pcmDoneTask?.let { handler.removeCallbacks(it) }
        pcmDoneTask = null
        try { sysTts?.stop() } catch (_: Exception) {}
        try { track?.stop(); track?.release() } catch (_: Exception) {}
        track = null
        try { mp?.stop(); mp?.release() } catch (_: Exception) {}
        mp = null
    }

    private var pendingAfterSpeak: (() -> Unit)? = null

    private fun onSpeakDone() {
        handler.post {
            isSpeaking = false
            val cb = pendingAfterSpeak
            pendingAfterSpeak = null
            if (cb != null) {
                cb.invoke()
            } else if (running) {
                updateStatus(if (isMuted) "মিউট করা আছে" else "শুনছি...")
            }
        }
    }

    private fun speakEmotional(text: String, onDone: (() -> Unit)?) {
        stopPlayback()
        isSpeaking = true
        pendingAfterSpeak = onDone
        updateStatus("নাবো কথা বলছে...")

        val myToken = speakToken
        val voiceName = getSharedPreferences("myai", MODE_PRIVATE).getString("voice", "Aoede") ?: "Aoede"
        val useGemini = voiceName != "Fast" && ApiKeyManager.getKeys(this).isNotEmpty()

        thread {
            if (useGemini) {
                val pcm = geminiEmotionalSpeech(voiceName, text)
                if (pcm != null) {
                    handler.post {
                        if (myToken == speakToken && running) playPcm(pcm) else onSpeakDone()
                    }
                    return@thread
                }
            }
            val mp3 = googleOnlineTts(text)
            handler.post {
                if (myToken != speakToken || !running) { onSpeakDone(); return@post }
                if (mp3 != null) playMp3(mp3) else speakSystem(text)
            }
        }
    }

    private fun geminiEmotionalSpeech(voiceName: String, text: String): ByteArray? {
        val keys = ApiKeyManager.getKeys(this)
        val prompt = "Speak as a real, deeply affectionate, emotionally expressive young Bengali girlfriend talking intimately to the boy she loves (Wakin). " +
            "Use soft natural breath, warm loving closeness, subtle smiles in your voice, gentle pitch shifts, and real human pacing—zero robotic tone. " +
            "Mirror the exact emotion of the text: tender and comforting when caring, playfully teasing when flirting, softly pouting when showing cute obhiman. " +
            "Speak in the exact language of the text. Say ONLY the following text: $text"

        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                        )
                    )
            )
            .toString().toByteArray()

        for (k in keys) {
            try {
                val url = URL("https", "generativelanguage.googleapis.com", "/v1beta/models/$TTS_MODEL:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", k)
                conn.connectTimeout = 12000
                conn.readTimeout = 30000
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
                if (conn.responseCode in 200..299) {
                    val resp = conn.inputStream.bufferedReader().use { it.readText() }
                    val data = JSONObject(resp)
                        .optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optJSONObject("inlineData")
                        ?.optString("data")
                    if (!data.isNullOrEmpty()) return Base64.decode(data, Base64.DEFAULT)
                } else if (conn.responseCode == 429) {
                    ApiKeyManager.markRateLimited(k, TTS_MODEL)
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun playPcm(pcm: ByteArray) {
        try {
            val rate = 24000
            val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track = t
            t.write(pcm, 0, pcm.size)
            t.play()
            val task = Runnable { onSpeakDone() }
            pcmDoneTask = task
            handler.postDelayed(task, pcm.size / 48L + 500L)
        } catch (_: Exception) {
            onSpeakDone()
        }
    }

    private fun googleOnlineTts(text: String): File? {
        return try {
            val tl = when {
                text.any { it in '\u0980'..'\u09FF' } -> "bn"
                text.any { it in '\u0900'..'\u097F' } -> "hi"
                else -> "en"
            }
            val clean = text.replace("\n", " ").trim().take(190)
            if (clean.isEmpty()) return null
            val q = URLEncoder.encode(clean, "UTF-8")
            val url = URL("https", "translate.google.com", "/translate_tts?ie=UTF-8&client=tw-ob&tl=$tl&q=$q")
            val conn = url.openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            if (conn.responseCode !in 200..299) return null
            val f = File(cacheDir, "live_tts.mp3")
            conn.inputStream.use { inp -> f.outputStream().use { out -> inp.copyTo(out) } }
            if (f.length() > 100) f else null
        } catch (_: Exception) {
            null
        }
    }

    private fun playMp3(file: File) {
        try {
            val player = MediaPlayer()
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { onSpeakDone() }
            player.setOnErrorListener { _, _, _ -> onSpeakDone(); true }
            player.prepare()
            mp = player
            player.start()
        } catch (_: Exception) {
            onSpeakDone()
        }
    }

    private fun speakSystem(text: String) {
        val t = sysTts ?: run { onSpeakDone(); return }
        if (!sysTtsReady || text.isEmpty()) { onSpeakDone(); return }
        val tag = when {
            text.any { it in '\u0980'..'\u09FF' } -> "bn-BD"
            text.any { it in '\u0900'..'\u097F' } -> "hi-IN"
            else -> "en-US"
        }
        t.setLanguage(Locale.forLanguageTag(tag))
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nabo_live")
    }

    private fun logToChat(role: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        try {
            val chatId = LifetimeChatStore.getActiveId(this)
            val ui = ArrayList(LifetimeChatStore.loadUi(this, chatId))
            val api = LifetimeChatStore.loadApi(this, chatId)
            ui.add(ChatHistoryStore.UiMsg(role, clean))
            if (role == "user" || role == "ai") {
                val apiRole = if (role == "user") "user" else "model"
                api.put(JSONObject().put("role", apiRole).put("parts", JSONArray().put(JSONObject().put("text", clean))))
            }
            LifetimeChatStore.saveChat(this, chatId, ui, api)
            handler.post { onNewChatMessage?.invoke(role, clean) }
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        running = false
        isMuted = false
        isSpeaking = false
        isThinking = false
        currentLevel = 0f
        stopPlayback()
        try { audioRecord?.stop(); audioRecord?.release() } catch (_: Exception) {}
        try { sysTts?.shutdown() } catch (_: Exception) {}
        releaseWakeLock()
        handler.post { onStateChanged?.invoke() }
        WakeService.instance?.resumeListening()
        super.onDestroy()
    }
}